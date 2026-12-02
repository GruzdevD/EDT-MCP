package com.ditrix.edt.mcp.server.utils.snapshot;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.FutureTask;
import java.util.regex.Pattern;
import org.eclipse.jgit.lib.Repository;
import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.constructor.SafeConstructor;
import com.ditrix.edt.mcp.server.protocol.GsonProvider;
import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.google.gson.JsonParser;

/** Read the granted OpenSpec inputs into a private bounded workspace for the standalone CLI. */
public final class OpenSpecContext
{
    private static final int FILE_LIMIT = 512 * 1024;
    private static final int TOTAL_LIMIT = 32 * 1024 * 1024;
    private static final ProjectSnapshotPages PAGES = new ProjectSnapshotPages();
    private OpenSpecContext() { }
    public record Query(String repoId,String project,String branch,String view,String change,String path,String artifact,String cursor) { }
    record FileRow(String path,String revision,int bytes) { }

    public static ToolResult inspect(Query q) throws IOException
    {
        return ProjectReviewHistory.withRepository(q.repoId(),q.project(),q.branch(),(repo,project) -> {
            ReviewScope grant = project.grant().review();
            if (!grant.contextBranches().contains(q.branch()) || !q.branch().equals(repo.getFullBranch()))
            { throw SnapshotSourcePolicy.denied(); }
            return inspect(repo,grant,q);
        });
    }

    static ToolResult inspect(Repository repo,ReviewScope grant,Query q) throws IOException
    {
        var inputs = capture(repo,grant,q.change());
        var result = ToolResult.success().put("repoId",q.repoId()).put("branch",q.branch()).put("observedHead",repo.resolve("HEAD").name());
        if ("discovery".equals(q.view()) || "read".equals(q.view()))
        {
            var rows = inputs.entrySet().stream().map(e -> new FileRow(e.getKey(),ProjectSourceManifest.contentIdOf(e.getValue()),e.getValue().length)).toList();
            String binding = GsonProvider.toJson(Arrays.asList("openspec-context",q.repoId(),q.project(),q.branch(),q.change(),
                q.view(),q.path(),grant,rows));
            int start = q.cursor() == null ? 0 : PAGES.decode(q.cursor(),binding);
            if ("discovery".equals(q.view()))
            {
                int end = Math.min(rows.size(),start + ProjectVersionReader.PAGE_ROWS);
                result.put("files",rows.subList(start,end)).put("canPrepareIgnore",grant.ignoreBranches().contains(q.branch()))
                    .put("changePrefixes",grant.changePrefixes() == null ? Map.of() : grant.changePrefixes())
                    .put("compareRemotes",grant.compareTargets().getOrDefault(q.branch(),Map.of()).keySet())
                    .put("publishRemotes",grant.publishTargets().getOrDefault(q.branch(),Map.of()).keySet());
                return finish(result,binding,end,rows.size());
            }
            if (q.path() == null || !inputs.containsKey(q.path())) { throw SnapshotSourcePolicy.denied(); }
            byte[] content = inputs.get(q.path());
            int end = Math.min(content.length,start + ProjectVersionReader.PAGE_BYTES);
            result.put("path",q.path()).put("revision",ProjectSourceManifest.contentIdOf(content)).put("byteOffset",start)
                .put("base64",Base64.getEncoder().encodeToString(Arrays.copyOfRange(content,start,end)));
            return finish(result,binding,end,content.length);
        }
        boolean baseSpecs = "validate".equals(q.view()) && q.change() == null;
        if (!baseSpecs) { ChangeArtifacts.require(grant,q.branch(),q.change(),"read"); }
        List<String> command = switch (q.view())
        {
            case "status" -> List.of("status","--change",q.change(),"--json");
            case "instructions" -> {
                if (!ChangeArtifacts.validId(q.artifact())) { throw SnapshotSourcePolicy.denied(); }
                yield List.of("instructions",q.artifact(),"--change",q.change(),"--json");
            }
            case "validate" -> baseSpecs ? List.of("validate","--specs","--strict","--json")
                : List.of("validate",q.change(),"--type","change","--strict","--json");
            default -> throw SnapshotSourcePolicy.denied();
        };
        try (var workspace = new Workspace(inputs))
        {
            if ("validate".equals(q.view()) && !baseSpecs)
            {
                Path changes = workspace.project.resolve("openspec/changes");
                Path active = changes.resolve(q.change());
                if (!Files.exists(active) && Files.isDirectory(changes.resolve("archive")))
                {
                    try (var names = Files.list(changes.resolve("archive")))
                    {
                        var matches = names.filter(p -> p.getFileName().toString().matches(
                            "[0-9]{4}-[0-9]{2}-[0-9]{2}-" + Pattern.quote(q.change()))).toList();
                        if (matches.size() == 1) { Files.move(matches.get(0),active); }
                    }
                }
            }
            var output = workspace.run(command);
            return result.put("complete",true).put("exitCode",output.code()).put("data",JsonParser.parseString(output.text()));
        }
    }

    private static ToolResult finish(ToolResult result,String binding,int end,int count)
    {
        result.put("complete",end == count);
        return end == count ? result : result.put("nextCursor",PAGES.encode(end,binding));
    }

    static Map<String,byte[]> capture(Repository repo,ReviewScope grant,String selected) throws IOException
    {
        if (selected != null) { ChangeArtifacts.require(grant,repo.getFullBranch(),selected,"read"); }
        return captureContext(repo,grant,selected);
    }
    static Map<String,byte[]> captureContext(Repository repo,ReviewScope grant,String selected) throws IOException
    {
        var tree = WindowsSourceTree.load();
        Path root = repo.getWorkTree().toPath();
        var files = new TreeMap<String,byte[]>();
        try (var dir = tree.openRepositoryDirectory(root,root.resolve("openspec"),false,false))
        {
            collect(dir,"",files,new int[2],grant,repo.getFullBranch(),selected);
        }
        return files;
    }

    private static void collect(WindowsSourceTree.Directory dir,String prefix,Map<String,byte[]> files,int[] budget,
        ReviewScope grant,String branch,String selected) throws IOException
    {
        dir.requireNoRepository();
        for (var entry : dir.entries(4096))
        {
            String path = prefix + entry.name();
            if (prefix.isEmpty() && !List.of("changes","specs","schemas","config.yaml","config.yml").contains(path)) { continue; }
            if ("changes/".equals(prefix) && !"archive".equals(entry.name()) || "changes/archive/".equals(prefix))
            {
                String id = entry.name();
                if ("changes/archive/".equals(prefix))
                {
                    if (!id.matches("[0-9]{4}-[0-9]{2}-[0-9]{2}-.+")) { continue; }
                    id = id.substring(11);
                }
                if (selected != null && !selected.equals(id) || !grant.allows(branch,id,"read")) { continue; }
            }
            if (entry.name().equals(".DS_Store") && !prefix.startsWith("changes/")) { continue; }
            if (entry.reparsePoint() || ++budget[0] > 8192 || path.length() > 512 || !WindowsSourceTree.isComponent(entry.name()))
            { throw new IOException("OpenSpec context exceeds authorized coverage."); }
            if (entry.directory())
            {
                try (var child = dir.child(entry.name())) { collect(child,path + "/",files,budget,grant,branch,selected); }
            }
            else
            {
                byte[] data = dir.readIfPresent(entry.name(),FILE_LIMIT);
                if (data == null || (budget[1] += data.length) > TOTAL_LIMIT) { throw new IOException("OpenSpec context exceeds limits."); }
                files.put(path,data);
            }
        }
    }

    record Output(int code,String text,String diagnostics) { }
    static final class Workspace implements AutoCloseable
    {
        final Path root;
        final Path project;
        Workspace(Map<String,byte[]> inputs) throws IOException
        {
            root = Files.createTempDirectory("edt-openspec-");
            project = root.resolve("project");
            try
            {
                Path spec = Files.createDirectories(project.resolve("openspec"));
                Files.createDirectories(spec.resolve("changes"));
                var names = new java.util.HashMap<String,String>();
                for (var e : inputs.entrySet())
                {
                    checkWorkspaceName(e.getKey(),names);
                    Path dest = spec.resolve(e.getKey()).normalize();
                    if (!dest.startsWith(spec)) { throw SnapshotSourcePolicy.denied(); }
                    checkConfiguration(e.getKey(),e.getValue());
                    Files.createDirectories(dest.getParent());
                    Files.write(dest,e.getValue());
                }
            }
            catch (IOException | RuntimeException failure) { close(); throw failure; }
        }

        private static void checkWorkspaceName(String path, Map<String,String> names) throws IOException
        {
            StringBuilder prefix = new StringBuilder();
            for (String part : path.split("/",-1))
            {
                if (!ProjectSourceManifest.safeBuildComponent(part) || ".git".equalsIgnoreCase(part))
                { throw SnapshotSourcePolicy.denied(); }
                if (!prefix.isEmpty()) { prefix.append('/'); }
                String original = prefix.append(part).toString();
                String prior = names.putIfAbsent(original.toLowerCase(java.util.Locale.ROOT),original);
                if (prior != null && !prior.equals(original))
                { throw new IOException("OpenSpec inputs contain ambiguous Windows paths."); }
            }
        }

        Output run(List<String> command) throws IOException
        {
            String configured = System.getProperty("edt.mcp.openspec.executable");
            if (configured == null || !Path.of(configured).isAbsolute() || !Files.isRegularFile(Path.of(configured)))
            { throw new IOException("OpenSpec executable unavailable."); }
            var args = new ArrayList<String>();
            args.add(configured);
            args.addAll(command);
            var child = new ProcessBuilder(args).directory(project.toFile());
            var env = child.environment();
            String system = env.get("SystemRoot");
            env.clear();
            env.put("SystemRoot",system);
            for (String key : List.of("HOME","USERPROFILE","APPDATA","LOCALAPPDATA","TEMP","TMP","XDG_CONFIG_HOME","XDG_DATA_HOME"))
            { env.put(key,root.toString()); }
            env.put("OPENSPEC_TELEMETRY","0");
            var process = child.start();
            try
            {
                process.getOutputStream().close();
                var stdout = read(process.getInputStream(),"OpenSpec output");
                var stderr = read(process.getErrorStream(),"OpenSpec diagnostics");
                byte[] bytes = stdout.get(30,TimeUnit.SECONDS);
                byte[] problems = stderr.get(5,TimeUnit.SECONDS);
                if (bytes.length > FILE_LIMIT || problems.length > FILE_LIMIT || !process.waitFor(5,TimeUnit.SECONDS))
                { throw new IOException("OpenSpec output unavailable."); }
                return new Output(process.exitValue(),normalize(bytes),normalize(problems));
            }
            catch (InterruptedException e) { Thread.currentThread().interrupt(); throw new IOException("OpenSpec interrupted."); }
            catch (java.util.concurrent.ExecutionException | java.util.concurrent.TimeoutException e)
            { throw new IOException("OpenSpec execution unavailable."); }
            finally { process.destroyForcibly(); }
        }

        private static FutureTask<byte[]> read(java.io.InputStream stream,String name)
        {
            var reader = new FutureTask<byte[]>(() -> {
                try (stream) { return stream.readNBytes(FILE_LIMIT + 1); }
            });
            var thread = new Thread(reader,name);
            thread.setDaemon(true);
            thread.start();
            return reader;
        }

        private String normalize(byte[] bytes)
        {
            String text = new String(bytes,StandardCharsets.UTF_8);
            return removePath(removePath(text,project),root);
        }

        private static String removePath(String text,Path path)
        {
            String original = path.toString();
            return text.replace(original.replace("\\","\\\\"),".")
                .replace(original.replace('\\','/'),".").replace(original,".");
        }

        @Override public void close() throws IOException
        {
            try (var entries = Files.walk(root))
            {
                for (Path p : entries.sorted(Comparator.reverseOrder()).toList()) { Files.delete(p); }
            }
        }
    }

    private static void checkConfiguration(String name,byte[] data) throws IOException
    {
        boolean config = name.equals("config.yaml") || name.equals("config.yml");
        boolean schema = name.startsWith("schemas/") && name.endsWith("/schema.yaml");
        if (!config && !schema && !name.endsWith("/.openspec.yaml")) { return; }
        var yaml = new Yaml(new SafeConstructor(new LoaderOptions()));
        Object parsed = yaml.load(new String(data,StandardCharsets.UTF_8));
        if (!(parsed instanceof Map<?,?> map) || map.containsKey("store") || map.containsKey("schema") && !ChangeArtifacts.validId(String.valueOf(map.get("schema"))))
        { throw new IOException("OpenSpec schema or store outside granted scope."); }
        if (schema)
        {
            if (!(map.get("artifacts") instanceof List<?> items)) { throw SnapshotSourcePolicy.denied(); }
            for (Object item : items)
            {
                if (!(item instanceof Map<?,?> artifact)) { throw SnapshotSourcePolicy.denied(); }
                safePattern(artifact.get("generates"));
                safePattern(artifact.get("template"));
            }
            if (map.get("apply") instanceof Map<?,?> apply && apply.containsKey("tracks")) { safePattern(apply.get("tracks")); }
        }
    }
    private static void safePattern(Object value) throws IOException
    {
        if (!(value instanceof String path) || !Pattern.matches("[A-Za-z0-9_.*-]+(/[A-Za-z0-9_.*-]+)*",path)
            || Arrays.asList(path.split("/")).contains("..")) { throw SnapshotSourcePolicy.denied(); }
    }
}
