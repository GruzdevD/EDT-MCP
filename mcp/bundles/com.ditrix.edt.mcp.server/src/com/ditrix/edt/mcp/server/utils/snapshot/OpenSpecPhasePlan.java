package com.ditrix.edt.mcp.server.utils.snapshot;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import org.eclipse.jgit.dircache.DirCache;
import org.eclipse.jgit.lib.*;
import org.eclipse.jgit.revwalk.RevWalk;
import org.eclipse.jgit.treewalk.TreeWalk;
import com.ditrix.edt.mcp.server.protocol.GsonProvider;
import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.utils.snapshot.ProjectSourceManifest.Entry;
import com.ditrix.edt.mcp.server.utils.snapshot.ProjectSourceManifest.Project;
import com.ditrix.edt.mcp.server.utils.snapshot.ProjectSourceManifest.Version;
import com.ditrix.edt.mcp.server.utils.snapshot.SnapshotSourcePolicy.Grant;

/** Deterministic selected tree. Stored plans pin source revisions, the selected index and the archive destination. */
final class OpenSpecPhasePlan
{
    record Preview(String repoId,String project,String branch,String change,String phase,String parent,String tree,
        String message,String before,String after,String destination,List<String> paths,String index,long expires,String owner,
        boolean atomicGit,String archiveMarker,String markerOwner,ArchiveValidation.Receipt validation)
    {
        Preview(String repoId,String project,String branch,String change,String phase,String parent,String tree,
            String message,String before,String after,String destination,List<String> paths,String index,long expires,
            String owner,boolean atomicGit,String archiveMarker,String markerOwner)
        {
            this(repoId,project,branch,change,phase,parent,tree,message,before,after,destination,paths,index,expires,
                owner,atomicGit,archiveMarker,markerOwner,null);
        }

        boolean matchesInputs(Map<String,byte[]> inputs,boolean applied)
        {
            return (applied ? after : before).equals(digest(inputs));
        }
    }
    record Material(ProjectCommitPlan.Plan plan,String index,List<String> paths) { }
    record Archive(String destination,Map<String,byte[]> docs,Map<String,byte[]> base,Map<String,byte[]> next,Map<String,byte[]> output) { }
    private OpenSpecPhasePlan() { }

    static String digest(Map<String,byte[]> files)
    {
        var hashes = new TreeMap<String,String>();
        files.forEach((key,value) -> hashes.put(key,ProjectSourceManifest.contentIdOf(value)));
        return ProjectSourceManifest.contentIdOf(GsonProvider.toJson(hashes).getBytes(StandardCharsets.UTF_8));
    }

    static Archive archive(Map<String,byte[]> inputs,String change) throws IOException
    {
        String prefix = "changes/" + change + "/";
        var docs = new TreeMap<String,byte[]>();
        for (var entry : inputs.entrySet())
        {
            if (entry.getKey().startsWith(prefix))
            {
                String relative = entry.getKey().substring(prefix.length());
                if (temporaryEvidence(relative)) { throw new IOException("Remove temporary evidence before archive."); }
                docs.put(relative,entry.getValue());
            }
        }
        if (!docs.containsKey(".openspec.yaml")) { throw SnapshotSourcePolicy.denied(); }
        var output = new TreeMap<>(inputs);
        try (var workspace = new OpenSpecContext.Workspace(inputs))
        {
            // The source and the selected Git output are checked separately by ArchiveValidation.
            var receipt = workspace.run(List.of("archive",change,"--yes","--no-validate","--json"));
            Path spec = workspace.project.resolve("openspec");
            if (receipt.code() != 0 || Files.exists(spec.resolve(prefix))) { throw new IOException("OpenSpec archive validation failed."); }
            String dest;
            try (var children = Files.list(spec.resolve("changes/archive")))
            {
                var candidates = children.map(p -> p.getFileName().toString()).filter(n ->
                    n.matches("[0-9]{4}-[0-9]{2}-[0-9]{2}-" + java.util.regex.Pattern.quote(change))
                        && inputs.keySet().stream().noneMatch(f -> f.startsWith("changes/archive/" + n + "/"))).toList();
                if (candidates.size() != 1) { throw new IOException("Ambiguous archive directory."); }
                dest = candidates.get(0);
            }
            var archived = readFiles(spec.resolve("changes/archive").resolve(dest));
            if (!digest(archived).equals(digest(docs))) { throw new IOException("Unexpected changes to archived documents."); }
            docs.forEach((name,bytes) -> { output.remove(prefix + name); output.put("changes/archive/" + dest + "/" + name,bytes); });
            var next = new TreeMap<String,byte[]>();
            var before = new TreeMap<String,byte[]>();
            var specs = readFiles(spec.resolve("specs"));
            for (var entry : specs.entrySet())
            {
                String path = "specs/" + entry.getKey();
                if (!Arrays.equals(inputs.get(path),entry.getValue()))
                {
                    if (!path.matches("specs/(?:[a-z0-9][a-z0-9-]*/)+spec\\.md")) { throw SnapshotSourcePolicy.denied(); }
                    before.put(path,inputs.get(path));
                    next.put(path,entry.getValue());
                    output.put(path,entry.getValue());
                }
            }
            if (inputs.keySet().stream().anyMatch(p -> p.startsWith("specs/") && !specs.containsKey(p.substring(6))))
            { throw new IOException("Unexpected removal of base specification."); }
            return new Archive(dest,docs,before,next,output);
        }
    }

    static boolean temporaryEvidence(String relative)
    {
        return relative.equals(".DS_Store") || relative.endsWith("/.DS_Store") || relative.matches("(?i)(?:.*/)?(?:metadata-raw-.*|metadata-init-probe|.*-external[0-9]+.*|.*\\.readable)\\.json")
            || Arrays.asList(relative.split("/")).contains("edt-errors");
    }

    private static Map<String,byte[]> readFiles(Path dir) throws IOException
    {
        var result = new TreeMap<String,byte[]>();
        if (!Files.isDirectory(dir)) { return result; }
        try (var stream = Files.walk(dir))
        {
            for (var path : stream.filter(Files::isRegularFile).limit(8193).toList())
            {
                if (result.size() >= 8192 || Files.size(path) > 512*1024) { throw SnapshotSourcePolicy.denied(); }
                result.put(dir.relativize(path).toString().replace('\\','/'),Files.readAllBytes(path));
            }
        }
        return result;
    }

    static List<String> designPaths(Repository repo,String change,Map<String,byte[]> inputs) throws IOException
    {
        String prefix = "changes/" + change + "/";
        var paths = new TreeSet<String>();
        inputs.keySet().stream().filter(p -> p.startsWith(prefix)).forEach(paths::add);
        try (var trees = new TreeWalk(repo))
        {
            trees.addTree(repo.resolve("HEAD^{tree}")); trees.setRecursive(true);
            trees.setFilter(org.eclipse.jgit.treewalk.filter.PathFilter.create("openspec/" + prefix.substring(0,prefix.length()-1)));
            while (trees.next())
            {
                if (paths.size() > 8192) { throw SnapshotSourcePolicy.denied(); }
                paths.add(trees.getPathString().substring("openspec/".length()));
            }
        }
        return List.copyOf(paths);
    }

    static Material plan(Repository repo,Grant grant,String branch,String message,Map<String,byte[]> output,List<String> paths) throws IOException
    {
        Path root = repo.getWorkTree().toPath();
        ObjectId parent = repo.resolve("HEAD");
        var project = new Project(grant.name(),branch,parent.name(),List.of(),false,null,root);
        var entries = new ArrayList<ProjectCommitPlan.SelectedEntry>();
        var indexValues = new TreeMap<String,String>();
        DirCache index = repo.readDirCache();
        try (var walk = new RevWalk(repo))
        {
            var head = walk.parseCommit(parent).getTree();
            for (String path : paths)
            {
                String gitPath = "openspec/" + path;
                Version before = null;
                try (var tree = TreeWalk.forPath(repo,gitPath,head))
                {
                    if (tree != null)
                    {
                        if (tree.getFileMode(0) != FileMode.REGULAR_FILE) { throw SnapshotSourcePolicy.denied(); }
                        before = blob(repo,tree.getObjectId(0));
                    }
                }
                byte[] after = output.get(path);
                if (Arrays.equals(before == null ? null : before.bytes(),after)) { continue; }
                var staged = index.getEntry(gitPath);
                Version indexed = staged == null ? null : blob(repo,staged.getObjectId());
                var e = new Entry(gitPath,before,indexed,after == null ? null : new Version(after));
                UUID id = UUID.nameUUIDFromBytes(gitPath.getBytes(StandardCharsets.UTF_8));
                entries.add(new ProjectCommitPlan.SelectedEntry(id,project,grant,e,gitPath,true));
                indexValues.put(gitPath,indexed == null ? "absent" : indexed.contentId());
            }
        }
        if (entries.isEmpty() || entries.size() > 1024) { throw new IOException("Phase commit has no eligible selection or exceeds limits."); }
        var selection = new ProjectCommitPlan.Selection(root,branch,parent,ProjectSnapshotCapture.ModelStatus.UNKNOWN,List.copyOf(entries),Map.of());
        return new Material(ProjectCommitPolicy.preview(repo,selection,List.of(grant),message),
            ProjectSourceManifest.contentIdOf(GsonProvider.toJson(indexValues).getBytes(StandardCharsets.UTF_8)),List.copyOf(paths));
    }
    private static Version blob(Repository repo,ObjectId id) throws IOException
    { return new Version(repo.open(id,Constants.OBJ_BLOB).getCachedBytes(512*1024)); }
}
