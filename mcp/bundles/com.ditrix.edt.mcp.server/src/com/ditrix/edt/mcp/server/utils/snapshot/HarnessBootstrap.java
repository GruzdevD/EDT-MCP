package com.ditrix.edt.mcp.server.utils.snapshot;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import org.eclipse.jgit.lib.NullProgressMonitor;
import org.eclipse.jgit.lib.ObjectId;
import org.eclipse.jgit.lib.Repository;
import org.eclipse.jgit.revwalk.RevWalk;
import org.eclipse.jgit.transport.RemoteConfig;
import org.eclipse.jgit.transport.URIish;
import com.ditrix.edt.mcp.server.protocol.ToolResult;

public final class HarnessBootstrap
{
    private static final String AUTO = "openspec/.autopilot/";
    private static final String CACHE = "openspec/.project-cache.json";
    private HarnessBootstrap() { }

    public static ToolResult run(String alias,String project,String branch,String operation,String remote) throws IOException
    {
        return run(alias, project, branch, operation, remote, null, null);
    }

    public static ToolResult run(String alias, String project, String branch, String operation, String remote,
        String ticket, String ownerKey) throws IOException
    {
        return ProjectReviewHistory.withRepository(alias,project,branch,(repo,scope) -> {
            if (!branch.equals(repo.getFullBranch())) { throw SnapshotSourcePolicy.denied(); }
            var grant = scope.grant().review();
            if ("preflight".equals(operation) && remote == null)
            {
                return WorktreeAdmission.preflight(repo, alias, ticket, ownerKey);
            }
            if (ownerKey != null || ticket != null && !"ignore".equals(operation))
            {
                throw SnapshotSourcePolicy.denied();
            }
            if ("compare".equals(operation))
            {
                if (remote == null) { throw SnapshotSourcePolicy.denied(); }
                String target = grant.compareTargets().getOrDefault(branch, Map.of()).get(remote);
                if (target == null) { throw SnapshotSourcePolicy.denied(); }
                return compare(repo,branch,remote,target);
            }
            if (!"ignore".equals(operation) || remote != null || !grant.ignoreBranches().contains(branch))
            { throw SnapshotSourcePolicy.denied(); }
            String executable = System.getProperty("edt.mcp.git.executable");
            if (executable == null || !Path.of(executable).isAbsolute() || !Files.isRegularFile(Path.of(executable)))
            { return ToolResult.success().put("status","git_unavailable"); }
            try
            {
                return WorktreeAdmission.run(repo, ticket, () -> ignore(repo, Path.of(executable)));
            }
            catch (WorktreeAdmission.Conflict conflict)
            {
                return ToolResult.success().put("status", conflict.status());
            }
        });
    }

    static ToolResult compare(Repository repo,String branch,String remote,String target) throws IOException
    {
        URIish uri;
        try
        {
            var urls = new RemoteConfig(repo.getConfig(),remote).getURIs();
            if (urls.size() != 1 || !urls.get(0).equals(new URIish(target)) || urls.get(0).getPass() != null)
            { throw SnapshotSourcePolicy.denied(); }
            uri = urls.get(0);
        }
        catch (java.net.URISyntaxException e) { throw SnapshotSourcePolicy.denied(); }
        var localRef = repo.exactRef(branch);
        if (localRef == null || localRef.isSymbolic()) { throw SnapshotSourcePolicy.denied(); }
        var local = localRef.getObjectId();
        var result = ToolResult.success().put("localSha",local.name());
        try (var t = VerifiedPublication.transport(repo,uri); var connection = t.openFetch())
        {
            var ref = connection.getRef(branch);
            if (ref == null) { return result.put("status","remote_branch_absent"); }
            ObjectId tip = ref.getObjectId();
            result.put("remoteSha",tip.name());
            if (!repo.hasObject(tip))
            {
                try { connection.fetch(NullProgressMonitor.INSTANCE,List.of(ref),Set.of(local)); }
                finally { for (var lock : connection.getPackLocks()) { lock.unlock(); } }
            }
            if (!repo.getObjectDatabase().getShallowCommits().isEmpty()) { return result.put("status","shallow_history"); }
            int ahead = count(repo,local,tip);
            int behind = count(repo,tip,local);
            if (ahead < 0 || behind < 0) { return result.put("status","comparison_limit"); }
            return result.put("status","compared").put("ahead",ahead).put("behind",behind);
        }
        catch (IOException unavailable) { return result.put("status","remote_unavailable"); }
    }

    private static int count(Repository repo,ObjectId from,ObjectId exclude) throws IOException
    {
        try (var walk = new RevWalk(repo))
        {
            walk.markStart(walk.parseCommit(from));
            walk.markUninteresting(walk.parseCommit(exclude));
            int n = 0;
            while (walk.next() != null) { if (++n > 100000) { return -1; } }
            return n;
        }
    }

    static ToolResult ignore(Repository repo,Path executable) throws IOException
    {
        var tree = WindowsSourceTree.load();
        Path root = repo.getWorkTree().toPath();
        try (var parent = tree.openProject(root.toString()))
        {
            byte[] old = parent.readIfPresent(".gitignore",ChangeArtifacts.MAX_BYTES);
            byte[] next = rules(old,null);
            replace(tree,parent,old,next);
            var outcomes = new java.util.LinkedHashMap<String,String>();
            for (String rule : List.of(AUTO,CACHE))
            {
                String path = rule.equals(AUTO) ? AUTO + "state.md" : rule;
                String outcome = Arrays.equals(rules(old,null),old) || includes(old,rule) ? "present" : "added";
                if (check(executable,root,path,"-q").code() == 1)
                {
                    if (rule.equals(AUTO))
                    {
                        try (var dir = tree.openRepositoryDirectory(root,root.resolve(AUTO),true,false))
                        { /* Directory must exist for Git to diagnose a directory negation. */ }
                    }
                    String probe = rule.equals(AUTO) ? rule.substring(0,rule.length()-1) : rule;
                    var reason = check(executable,root,probe,"-v");
                    String pattern = "(?m)^\\.gitignore:[0-9]+:" + java.util.regex.Pattern.quote("!" + rule) + "\\t";
                    if (java.util.regex.Pattern.compile(pattern).matcher(reason.text()).find())
                    {
                        byte[] revised = rules(next,rule);
                        replace(tree,parent,next,revised);
                        next = revised;
                        outcome = "negation_removed";
                    }
                    if (check(executable,root,path,"-q").code() != 0) { outcome = "FAIL"; }
                }
                outcomes.put(rule,outcome);
            }
            return ToolResult.success().put("status",outcomes.containsValue("FAIL") ? "FAIL" : "ready")
                .put("rules",outcomes).put("trackedCache",repo.readDirCache().getEntry(CACHE) != null);
        }
    }

    private static boolean includes(byte[] data,String rule)
    {
        return data != null && new String(data,StandardCharsets.ISO_8859_1).lines().anyMatch(rule::equals);
    }

    private static byte[] rules(byte[] old,String removeNegation)
    {
        String original = old == null ? "" : new String(old,StandardCharsets.ISO_8859_1);
        String bom = original.startsWith("\u00ef\u00bb\u00bf") ? original.substring(0,3) : "";
        String text = original.substring(bom.length());
        String newline = text.contains("\r\n") ? "\r\n" : "\n";
        if (removeNegation != null)
        {
            text = text.replaceAll("(?m)^" + java.util.regex.Pattern.quote("!" + removeNegation) + "(?:\r?\n|\\z)","");
        }
        for (String rule : List.of(AUTO,CACHE))
        {
            if (text.lines().noneMatch(rule::equals))
            {
                if (!text.isEmpty() && !text.endsWith("\n")) { text += newline; }
                text += rule + newline;
            }
        }
        return (bom + text).getBytes(StandardCharsets.ISO_8859_1);
    }

    private static void replace(WindowsSourceTree tree,WindowsSourceTree.Directory parent,byte[] old,byte[] next) throws IOException
    {
        if (Arrays.equals(old,next)) { return; }
        tree.replace(parent,".gitignore",old == null,ChangeArtifacts.MAX_BYTES,actual -> {
            if (!Arrays.equals(actual,old)) { throw new ChangeArtifactWriter.Conflict(); }
            return next;
        });
    }

    static boolean ignored(Path root,String path) throws IOException
    {
        String executable = System.getProperty("edt.mcp.git.executable");
        if (executable == null || !Path.of(executable).isAbsolute()) { throw new IOException("Trusted Git executable required."); }
        return check(Path.of(executable),root,path,"-q").code() == 0;
    }

    private record Check(int code,String text) { }
    private static Check check(Path exe,Path root,String path,String option) throws IOException
    {
        var command = new ProcessBuilder(exe.toString(),"-C",root.toString(),"check-ignore",option,"--no-index","--",path)
            .redirectError(ProcessBuilder.Redirect.DISCARD);
        command.environment().keySet().removeIf(key -> key.startsWith("GIT_"));
        var child = command.start();
        try
        {
            if (!child.waitFor(5,TimeUnit.SECONDS) || child.exitValue() > 1) { throw WindowsSourceTree.unavailable(); }
            try (var stream = child.getInputStream())
            { return new Check(child.exitValue(),new String(stream.readNBytes(8192),StandardCharsets.UTF_8)); }
        }
        catch (InterruptedException e) { Thread.currentThread().interrupt(); throw WindowsSourceTree.unavailable(); }
        finally { child.destroyForcibly(); }
    }
}
