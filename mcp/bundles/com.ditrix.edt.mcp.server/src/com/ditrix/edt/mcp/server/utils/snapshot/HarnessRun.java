package com.ditrix.edt.mcp.server.utils.snapshot;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import com.ditrix.edt.mcp.server.protocol.GsonProvider;
import com.ditrix.edt.mcp.server.protocol.McpProtocolHandler;
import com.ditrix.edt.mcp.server.protocol.ToolResult;

/** One run per worktree; the public documents and private revision receipt advance together. */
public final class HarnessRun
{
    private static final int LIMIT = ChangeArtifacts.MAX_BYTES;
    private static final String LEDGER = "remote-run.json";
    private HarnessRun() { }
    public record Request(String op,String id,String change,String file,String revision,String event,String base64) { }
    record Run(String id,String owner,String branch,String change,long revision,String event,String fingerprint,Map<String,String> documents) { }

    public static ToolResult execute(String repoId,String project,String branch,String ownerKey,Request q) throws IOException
    {
        if (ownerKey == null || !ownerKey.matches("[0-9a-f]{64}")) { throw SnapshotSourcePolicy.denied(); }
        return ProjectReviewHistory.withRepository(repoId,project,branch,(repo,scope) -> {
            var grant = scope.grant().review();
            if (!branch.equals(repo.getFullBranch()) || !grant.runBranches().contains(branch)) { throw SnapshotSourcePolicy.denied(); }
            if (q.change() != null) { ChangeArtifacts.require(grant,branch,q.change(),"coordinate"); }
            var client = McpProtocolHandler.currentAuthenticatedClient();
            return operate(WindowsSourceTree.load(),repo.getWorkTree().toPath(),repo.getDirectory().toPath(),branch,q,grant,
                file -> {
                    String path = "openspec/.autopilot/" + file;
                    if (repo.readDirCache().getEntry(path) != null || repo.resolve("HEAD:" + path) != null
                        || file.startsWith("edt-errors/") && !HarnessBootstrap.ignored(repo.getWorkTree().toPath(),path))
                    { throw SnapshotSourcePolicy.denied(); }
                },id -> ProjectSourceManifest.contentIdOf((ReviewEvidence.owner(client,UUID.fromString(id)) + ":" + ownerKey).getBytes(StandardCharsets.US_ASCII)));
        });
    }

    @FunctionalInterface interface VerifyFile { void check(String file) throws IOException; }

    static ToolResult operate(WindowsSourceTree tree,Path root,Path git,String branch,Request q,ReviewScope grant,VerifyFile verifyFile,ChangeTransition.OwnerTag tag) throws IOException
    {
        boolean finish = "finish".equals(q.op());
        boolean start = "start".equals(q.op());
        boolean read = "read".equals(q.op());
        if (!start && !read && !finish && !"save".equals(q.op()) || !read && !uuid(q.id()) || !read && !uuid(q.event())
            || q.id() != null && !uuid(q.id()) || q.change() != null && !ChangeArtifacts.validId(q.change())
            || finish && (q.file() != null || q.base64() != null || q.revision() == null)
            || !read && !finish && (q.base64() == null || q.base64().length() > (LIMIT + 2) / 3 * 4)
            || start && (!"state.md".equals(q.file()) || q.change() != null || !"absent".equals(q.revision())))
        { throw SnapshotSourcePolicy.denied(); }
        try (var ledger = tree.openRepositoryDirectory(git,git.resolve("harness-runs"),start,!start))
        {
            byte[] bytes = ledger == null ? null : ledger.readIfPresent(LEDGER,LIMIT);
            Run old = bytes == null ? null : GsonProvider.fromJson(new String(bytes,StandardCharsets.UTF_8),Run.class);
            if (q.id() != null && ledger != null)
            {
                byte[] closed = ledger.readIfPresent(q.id() + ".finished",LIMIT);
                if (closed != null)
                {
                    var previous = GsonProvider.fromJson(new String(closed,StandardCharsets.UTF_8),Run.class);
                    if (!branch.equals(previous.branch()) || !previous.owner().equals(tag.forId(previous.id()))) { return status("foreign_run"); }
                    if (previous.change() != null) { ChangeArtifacts.require(grant,branch,previous.change(),"coordinate"); }
                    return finish && previous.event().equals(q.event()) && q.revision().equals(Long.toString(previous.revision()))
                        && Objects.equals(q.change(),previous.change()) ? status("finished") : status("run_closed");
                }
            }
            if (old == null && !start)
            {
                try (var dir = tree.openRepositoryDirectory(root,root.resolve("openspec/.autopilot"),false,true))
                { return status(dir != null && dir.readIfPresent("state.md",LIMIT) != null ? "existing_state" : "absent"); }
            }
            if (old != null && (!branch.equals(old.branch()) || !old.owner().equals(tag.forId(old.id()))
                || q.id() != null && !q.id().equals(old.id()))) { return status("foreign_run"); }
            if (old != null && old.change() != null) { ChangeArtifacts.require(grant,branch,old.change(),"coordinate"); }
            String change = old == null || old.change() == null ? q.change() : old.change();
            if (q.change() != null && !Objects.equals(q.change(),change)) { return status("change_conflict"); }
            if (finish)
            {
                if (!Objects.equals(q.change(),old.change()) || !Long.toString(old.revision()).equals(q.revision())) { return status("revision_conflict"); }
                for (String document : old.documents().keySet()) { verifyFile.check(document); }
                return finish(tree,root,git,ledger,old,bytes,q.event());
            }
            String file = q.file();
            if (old != null && !"state.md".equals(file))
            {
                try (var dir = tree.openRepositoryDirectory(root,root.resolve("openspec/.autopilot"),false,false))
                {
                    byte[] state = dir.readIfPresent("state.md",LIMIT);
                    if (state == null || !ProjectSourceManifest.contentIdOf(state).equals(old.documents().get("state.md")))
                    { return status("working_tree_conflict"); }
                }
            }
            if (read && file == null) { return describe(old); }
            if (!validFile(file,change)) { throw SnapshotSourcePolicy.denied(); }
            if (!read) { verifyFile.check(file); }
            Path target = root.resolve("openspec/.autopilot").resolve(file);
            try (var dir = tree.openRepositoryDirectory(root,target.getParent(),!read,read))
            {
                String name = target.getFileName().toString();
                byte[] disk = dir == null ? null : dir.readIfPresent(name,LIMIT);
                String digest = disk == null ? null : ProjectSourceManifest.contentIdOf(disk);
                if (old == null && disk != null) { return status("existing_state"); }
                if (old != null && !Objects.equals(digest,old.documents().get(file))) { return status("working_tree_conflict"); }
                if (read)
                {
                    return disk == null ? status("absent") : describe(old).put("base64",Base64.getEncoder().encodeToString(disk));
                }
                byte[] payload = Base64.getDecoder().decode(q.base64());
                if (payload.length > LIMIT) { throw SnapshotSourcePolicy.denied(); }
                if (file.equals("state.md"))
                {
                    var match = java.util.regex.Pattern.compile("(?ms)^## Change[ \\t]*\\R(.*?)(?=^## |\\z)")
                        .matcher(new String(payload,StandardCharsets.UTF_8));
                    if (!match.find() || !match.group(1).strip().equals(change == null ? "" : change) || match.find())
                    { return status("change_conflict"); }
                }
                String hash = ProjectSourceManifest.contentIdOf(payload);
                String fingerprint = GsonProvider.toJson(Arrays.asList(q.op(),q.change(),file,q.revision(),hash));
                if (old != null && q.event().equals(old.event()))
                { return fingerprint.equals(old.fingerprint()) ? describe(old) : status("revision_conflict"); }
                if (old != null && (start || !Long.toString(old.revision()).equals(q.revision()))) { return status("revision_conflict"); }
                if (q.change() != null && old != null && old.change() == null && !file.equals("state.md"))
                { return status("state_required"); }
                var docs = new LinkedHashMap<String,String>();
                if (old != null) { docs.putAll(old.documents()); }
                docs.put(file,hash);
                var retired = new LinkedHashMap<String,String>();
                if (file.startsWith("edt-errors/"))
                {
                    var snapshots = docs.keySet().stream().filter(f -> f.startsWith("edt-errors/") && validFile(f,change)).sorted().toList();
                    for (var entry : dir.entries(4096))
                    {
                        String local = "edt-errors/" + entry.name();
                        if (validFile(local,change) && !docs.containsKey(local)) { return status("working_tree_conflict"); }
                    }
                    for (int i = 0; i < snapshots.size()-2; i++)
                    {
                        String oldest = snapshots.get(i);
                        if (oldest.equals(file)) { return status("revision_conflict"); }
                        verifyFile.check(oldest);
                        retired.put(oldest,docs.remove(oldest));
                    }
                }
                if (docs.size() > 512) { return status("document_limit"); }
                Run next = new Run(q.id(),tag.forId(q.id()),branch,change,old == null ? 0 : old.revision()+1,q.event(),fingerprint,Map.copyOf(docs));
                tree.transaction(tx -> {
                    for (var entry : retired.entrySet())
                    {
                        tree.deleteChecked(tx,dir,entry.getKey().substring("edt-errors/".length()),LIMIT,data -> {
                            if (!ProjectSourceManifest.contentIdOf(data).equals(entry.getValue())) { throw new ChangeArtifactWriter.Conflict(); }
                            return data;
                        });
                    }
                    tree.write(tx,ledger,LEDGER,old == null,LIMIT,actual -> {
                        if (!Arrays.equals(bytes,actual)) { throw new ChangeArtifactWriter.Conflict(); }
                        return GsonProvider.toJson(next).getBytes(StandardCharsets.UTF_8);
                    });
                    return tree.write(tx,dir,name,disk == null,LIMIT,actual -> {
                        if (!Arrays.equals(actual,disk)) { throw new ChangeArtifactWriter.Conflict(); }
                        return payload;
                    });
                });
                return describe(next);
            }
        }
    }

    private static ToolResult finish(WindowsSourceTree tree,Path root,Path git,WindowsSourceTree.Directory ledger,
        Run old,byte[] expected,String event) throws IOException
    {
        var closed = new Run(old.id(),old.owner(),old.branch(),old.change(),old.revision(),event,"finished",old.documents());
        try (var history = tree.openRepositoryDirectory(git,git.resolve("harness-runs").resolve(old.id()),true,false))
        {
            tree.transaction(tx -> {
                for (var entry : old.documents().entrySet())
                {
                    if (!validFile(entry.getKey(),old.change())) { throw SnapshotSourcePolicy.denied(); }
                    Path source = root.resolve("openspec/.autopilot").resolve(entry.getKey());
                    try (var dir = tree.openRepositoryDirectory(root,source.getParent(),false,false))
                    {
                        tree.deleteChecked(tx,dir,source.getFileName().toString(),LIMIT,bytes -> {
                            if (!ProjectSourceManifest.contentIdOf(bytes).equals(entry.getValue())) { throw new ChangeArtifactWriter.Conflict(); }
                            String key = ProjectSourceManifest.contentIdOf(entry.getKey().getBytes(StandardCharsets.UTF_8));
                            return tree.write(tx,history,key,true,LIMIT,unused -> bytes);
                        });
                    }
                }
                tree.deleteChecked(tx,ledger,LEDGER,LIMIT,b -> {
                    if (!Arrays.equals(expected,b)) { throw new ChangeArtifactWriter.Conflict(); }
                    return b;
                });
                return tree.write(tx,ledger,old.id() + ".finished",true,LIMIT,
                    unused -> GsonProvider.toJson(closed).getBytes(StandardCharsets.UTF_8));
            });
        }
        return status("finished");
    }

    private static boolean validFile(String path,String change)
    {
        if (path == null) { return false; }
        if (List.of("state.md","run-log.md","assumptions.md").contains(path)
            || path.matches("handoffs/(?:1c-)?(research|design|dev-build|archive)\\.md")) { return true; }
        if (path.startsWith("edt-errors/"))
        {
            return change != null && path.matches("edt-errors/errors-" + java.util.regex.Pattern.quote(change) + "-[0-9]{8}-[0-9]{6}\\.txt");
        }
        String prefix = "evidence/" + change + "/";
        return change != null && path.startsWith(prefix) && path.length() <= 240
            && Arrays.stream(path.substring(prefix.length()).split("/",-1))
                .allMatch(n -> n.matches("[A-Za-z0-9_-][A-Za-z0-9._-]{0,95}") && WindowsSourceTree.isComponent(n)
                    && !n.matches("(?i)(con|prn|aux|nul|com[1-9]|lpt[1-9])(\\..*)?"));
    }
    private static boolean uuid(String id)
    {
        try { return id != null && UUID.fromString(id).toString().equals(id); }
        catch (IllegalArgumentException e) { return false; }
    }
    private static ToolResult status(String value) { return ToolResult.success().put("status",value); }
    private static ToolResult describe(Run r)
    {
        return status("bound").put("runId",r.id()).put("changeId",r.change()).put("revision",r.revision())
            .put("documents",r.documents());
    }
}
