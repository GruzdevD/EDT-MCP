package com.ditrix.edt.mcp.server.utils.snapshot;

import java.io.IOException;
import java.nio.file.Path;
import java.util.Arrays;
import org.eclipse.jgit.lib.Repository;
import com.ditrix.edt.mcp.server.protocol.ToolResult;

/** Moves a checked temporary file out of a change without overwriting another run's evidence. */
public final class OpenSpecEvidence
{
    private OpenSpecEvidence() { }

    public static ToolResult relocate(ChangeArtifacts.Query query,String path,String digest) throws IOException
    {
        if (query.commitSha() != null || path == null || path.length() > 512 || digest == null
            || !digest.matches("[a-f0-9]{64}") || !OpenSpecPhasePlan.temporaryEvidence(path)
            || Arrays.stream(path.split("/",-1)).anyMatch(n -> !WindowsSourceTree.isComponent(n) || n.equalsIgnoreCase(".git")))
        { throw SnapshotSourcePolicy.denied(); }
        var access = SnapshotSourcePolicy.require(query.projectName(),java.util.List.of());
        var grant = ProjectReviewHistory.requireScope(access,query.repoId(),query.branch());
        if (!grant.contextBranches().contains(query.branch())) { throw SnapshotSourcePolicy.denied(); }
        ChangeArtifacts.require(grant,query.branch(),query.changeId(),"archive");
        ChangeArtifacts.require(grant,query.branch(),query.changeId(),"read");
        return ProjectSourceManifest.withCommitRepository(access.tree(),Path.of(grant.workTree()),(repo,release) -> {
            if (!query.branch().equals(repo.getFullBranch())) { throw SnapshotSourcePolicy.denied(); }
            return move(repo,query.changeId(),path,digest,release);
        });
    }

    static ToolResult move(Repository repo,String change,String path,String digest,Runnable release) throws IOException
    {
        var tree = WindowsSourceTree.load();
        Path root = repo.getWorkTree().toPath();
        String source = ChangeArtifacts.prefix(change) + path;
        String dest = "openspec/.autopilot/evidence/" + change + "/" + path;
        Path from = root.resolve(source), to = root.resolve(dest);
        if (!HarnessBootstrap.ignored(root,dest) || repo.readDirCache().getEntry(dest) != null || repo.resolve("HEAD:" + dest) != null)
        { throw new IOException("Evidence destination must be untracked and ignored by Git."); }
        // A staged-only artifact must leave the index as well. Keep a different staged revision intact.
        var cache = repo.readDirCache();
        try (var work = tree.openProject(root.toString()); var meta = work.gitWriteDirectory())
        {
            var staged = cache.getEntry(source);
            if (cache.hasUnmergedPaths() || cache.getEntry(dest) != null) { throw new ChangeArtifactWriter.Conflict(); }
            if (staged != null && (!staged.getFileMode().equals(org.eclipse.jgit.lib.FileMode.REGULAR_FILE)
                || !ProjectSourceManifest.contentIdOf(repo.open(staged.getObjectId()).getCachedBytes(512*1024)).equals(digest)))
            { throw new ChangeArtifactWriter.Conflict(); }
            byte[] before = meta.readIfPresent("index",PhaseCommitTransaction.INDEX_LIMIT);
            var edits = java.util.List.of(new ProjectCommitPlan.Edit(source,org.eclipse.jgit.lib.FileMode.MISSING,null));
            byte[] next = staged == null ? before : PhaseCommitTransaction.editIndex(repo,before,edits);
            release.run();
            tree.transaction(tx -> {
                try (var indexLock = tree.reserve(tx,meta,"index.lock"); var headLock = tree.reserve(tx,meta,"HEAD.lock"))
                {
                    if (!Arrays.equals(before,meta.readIfPresent("index",PhaseCommitTransaction.INDEX_LIMIT))
                        || !HarnessBootstrap.ignored(root,dest) || repo.resolve("HEAD:" + dest) != null)
                    { throw new ChangeArtifactWriter.Conflict(); }
                    moveFile(tree,tx,root,from,to,digest);
                    if (staged != null)
                    {
                        tree.write(tx,meta,"index",false,PhaseCommitTransaction.INDEX_LIMIT,current -> {
                            if (!Arrays.equals(before,current)) { throw new ChangeArtifactWriter.Conflict(); }
                            return next;
                        });
                    }
                }
                return null;
            });
            return ToolResult.success().put("status","relocated").put("path",dest);
        }
    }

    private static void moveFile(WindowsSourceTree tree,com.sun.jna.Pointer tx,Path root,Path from,Path to,String digest) throws IOException
    {
        int limit = 512*1024;
        try (var src = tree.openRepositoryDirectory(root,from.getParent(),false,true);
            var dst = tree.openRepositoryDirectory(root,to.getParent(),true,false))
        {
            String name = from.getFileName().toString();
            byte[] existing = dst.readIfPresent(name,limit);
            if (src == null || src.readIfPresent(name,limit) == null)
            {
                if (existing != null && ProjectSourceManifest.contentIdOf(existing).equals(digest)) { return; }
                throw new ChangeArtifactWriter.Conflict();
            }
            tree.deleteChecked(tx,src,name,limit,bytes -> {
                if (!ProjectSourceManifest.contentIdOf(bytes).equals(digest)) { throw new ChangeArtifactWriter.Conflict(); }
                return tree.write(tx,dst,name,existing == null,limit,prior -> {
                    if (prior != null && !Arrays.equals(bytes,prior)) { throw new ChangeArtifactWriter.Conflict(); }
                    return bytes;
                });
            });
        }
    }
}
