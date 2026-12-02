package com.ditrix.edt.mcp.server.utils.snapshot;

import java.io.IOException;

import org.eclipse.jgit.dircache.DirCacheIterator;
import org.eclipse.jgit.lib.FileMode;
import org.eclipse.jgit.lib.Repository;
import org.eclipse.jgit.revwalk.RevWalk;
import org.eclipse.jgit.treewalk.TreeWalk;

/** Matches paths the way the case-insensitive Windows file opens treat their coordinates. */
final class GitPathBoundary
{
    private GitPathBoundary() { }

    static boolean tracked(Repository repo, String gitPath) throws IOException
    {
        if (gitPath == null) { throw SnapshotSourcePolicy.denied(); }
        String[] parts = gitPath.split("/", -1);
        for (String part : parts)
        {
            if (!WindowsSourceTree.isComponent(part) || ".".equals(part) || "..".equals(part)
                || ".git".equalsIgnoreCase(part))
            {
                throw SnapshotSourcePolicy.denied();
            }
        }
        var head = repo.resolve("HEAD^{tree}");
        try (var paths = new TreeWalk(repo); var revisions = new RevWalk(repo))
        {
            paths.addTree(new DirCacheIterator(repo.readDirCache()));
            if (head != null) { paths.addTree(revisions.parseTree(head)); }
            while (paths.next())
            {
                int depth = paths.getDepth();
                if (!paths.getNameString().equalsIgnoreCase(parts[depth]))
                {
                    continue;
                }
                if (depth == parts.length - 1)
                {
                    return true;
                }
                for (int i = 0; i < paths.getTreeCount(); i++)
                {
                    FileMode mode = paths.getFileMode(i);
                    if (mode != FileMode.MISSING && mode != FileMode.TREE)
                    {
                        // A tracked file, symlink or gitlink cannot be treated as a plain parent directory.
                        return true;
                    }
                }
                if (paths.isSubtree()) { paths.enterSubtree(); }
            }
        }
        return false;
    }
}
