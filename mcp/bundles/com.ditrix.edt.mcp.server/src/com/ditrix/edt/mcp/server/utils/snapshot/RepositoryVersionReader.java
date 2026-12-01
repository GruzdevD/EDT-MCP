package com.ditrix.edt.mcp.server.utils.snapshot;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.List;

import org.eclipse.jgit.lib.Constants;
import org.eclipse.jgit.lib.FileMode;
import org.eclipse.jgit.lib.Repository;
import org.eclipse.jgit.revwalk.RevCommit;
import org.eclipse.jgit.treewalk.EmptyTreeIterator;
import org.eclipse.jgit.treewalk.TreeWalk;
import org.eclipse.jgit.treewalk.filter.TreeFilter;

import com.ditrix.edt.mcp.server.protocol.GsonProvider;
import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.utils.snapshot.ProjectSourceManifest.Version;
import com.ditrix.edt.mcp.server.utils.snapshot.ProjectVersionReader.Query;

/** Repository-relative coordinates are resolved in immutable Git trees only. */
final class RepositoryVersionReader
{
    private RepositoryVersionReader() { }

    record Change(String oldPath, String newPath, String beforeBlob, String afterBlob, int oldMode, int newMode) { }

    static ToolResult read(ProjectSnapshotPages pages, Query q, Repository repo, ReviewScope scope,
        RevCommit target, RevCommit base, String policy) throws IOException
    {
        ToolResult result = ToolResult.success().put("repoId", q.repoId()).put("projectName", q.projectName())
            .put("branch", q.branch()).put("scope", "repository").put("side", "commit")
            .put("commitSha", target.name()).put("treeId", target.getTree().name());
        if (base != null) { result.put("baseSha", base.name()); }
        boolean inventory = "diff".equals(q.view()) && q.fileId() == null;
        boolean addressed = q.fileId() != null && ("content".equals(q.view()) || "diff".equals(q.view()));
        if (q.literal() != null || !(inventory && scope.repositoryInventory() || addressed && scope.repositoryContent()))
        {
            return result.put("complete", false).put("reason", "scope_unavailable");
        }
        String binding = GsonProvider.toJson(Arrays.asList("repository", policy, q.repoId(), q.projectName(),
            q.branch(), target.name(), base == null ? null : base.name(), q.view(), q.fileId()));
        int start = q.cursor() == null ? 0 : pages.decode(q.cursor(), binding);
        if (inventory)
        {
            return changes(pages, repo, target, base, binding, start, result);
        }
        String path = q.fileId();
        if (path.isBlank() || path.length() > 4096) { throw new IOException("Invalid Git path."); }
        Version after = version(repo, target, path);
        if ("content".equals(q.view()))
        {
            if (after == null) { return result.put("complete", false).put("reason", "file_absent"); }
            byte[] bytes = after.bytes();
            int end = Math.min(bytes.length, start + ProjectVersionReader.PAGE_BYTES);
            result.put("path", path).put("bytes", bytes.length).put("contentId", after.contentId())
                .put("byteOffset", start).put("base64", Base64.getEncoder().encodeToString(Arrays.copyOfRange(bytes, start, end)));
            return finish(pages, binding, result, end == bytes.length ? -1 : end);
        }
        Version before = version(repo, base, path);
        if (before == null && after == null) { return result.put("complete", false).put("reason", "file_absent"); }
        var patch = ProjectSnapshotPages.patch("comparison", before, after, false);
        return result.put("path", path).put("entries", List.of(patch)).put("complete", patch.complete());
    }

    private static ToolResult changes(ProjectSnapshotPages pages, Repository repo, RevCommit target, RevCommit base,
        String binding, int start, ToolResult result) throws IOException
    {
        var rows = new ArrayList<Change>();
        try (var trees = new TreeWalk(repo))
        {
            if (base == null) { trees.addTree(new EmptyTreeIterator()); }
            else { trees.addTree(base.getTree()); }
            trees.addTree(target.getTree());
            trees.setFilter(TreeFilter.ANY_DIFF);
            trees.setRecursive(true);
            int position = 0;
            while (trees.next())
            {
                if (position >= ProjectSourceManifest.MAX_DIRECTORY_ENTRIES)
                {
                    return result.put("complete", false).put("reason", "entry_limit");
                }
                if (position++ < start) { continue; }
                if (rows.size() == ProjectVersionReader.PAGE_ROWS)
                {
                    return finish(pages, binding, result.put("entries", rows), position - 1);
                }
                String path = trees.getPathString();
                if (!Arrays.equals(trees.getRawPath(), Constants.encode(path)))
                {
                    return result.put("complete", false).put("reason", "unsupported_path_encoding");
                }
                int oldMode = trees.getRawMode(0);
                int newMode = trees.getRawMode(1);
                rows.add(new Change(oldMode == 0 ? null : path, newMode == 0 ? null : path,
                    oldMode == 0 ? null : trees.getObjectId(0).name(), newMode == 0 ? null : trees.getObjectId(1).name(),
                    oldMode, newMode));
            }
        }
        return finish(pages, binding, result.put("entries", rows), -1);
    }

    private static Version version(Repository repo, RevCommit commit, String path) throws IOException
    {
        if (commit == null) { return null; }
        try (var tree = TreeWalk.forPath(repo, path, commit.getTree()))
        {
            if (tree == null) { return null; }
            FileMode mode = tree.getFileMode(0);
            if (mode != FileMode.REGULAR_FILE && mode != FileMode.EXECUTABLE_FILE)
            {
                throw new IOException("Unsupported repository entry.");
            }
            return new Version(repo.open(tree.getObjectId(0), Constants.OBJ_BLOB).getCachedBytes(ProjectVersionReader.FILE_BYTES));
        }
    }

    private static ToolResult finish(ProjectSnapshotPages pages, String binding, ToolResult result, int next)
    {
        result.put("complete", next < 0);
        return next < 0 ? result : result.put("nextCursor", pages.encode(next, binding));
    }
}
