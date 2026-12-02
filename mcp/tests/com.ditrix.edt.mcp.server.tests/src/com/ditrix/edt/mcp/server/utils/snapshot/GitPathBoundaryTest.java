package com.ditrix.edt.mcp.server.utils.snapshot;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import java.io.IOException;
import java.nio.file.Files;

import org.eclipse.jgit.api.Git;
import org.eclipse.jgit.dircache.DirCacheEditor;
import org.eclipse.jgit.dircache.DirCacheEntry;
import org.eclipse.jgit.lib.FileMode;
import org.eclipse.jgit.lib.PersonIdent;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

public class GitPathBoundaryTest
{
    @Rule public TemporaryFolder fixture = new TemporaryFolder();

    @Test public void findsHeadAliasesIndexAliasesAndParentGitlinks() throws Exception
    {
        var root = fixture.newFolder().toPath();
        var tracked = Files.createDirectories(root.resolve("OpenSpec/.AutoPilot/Evidence/Example"));
        Files.writeString(tracked.resolve("RAW-HEAD.json"), "head");
        try (var git = Git.init().setInitialBranch("main").setDirectory(root.toFile()).call())
        {
            var who = new PersonIdent("Fixture", "fixture@example.invalid");
            git.add().addFilepattern(".").call();
            var head = git.commit().setMessage("base").setAuthor(who).setCommitter(who).call();
            var repo = git.getRepository();
            var cache = repo.lockDirCache();
            try
            {
                var editor = cache.editor();
                editor.add(new DirCacheEditor.PathEdit("OPENspec/.AUTOpiLot/External") {
                    @Override public void apply(DirCacheEntry entry)
                    {
                        entry.setFileMode(FileMode.GITLINK);
                        entry.setObjectId(head);
                    }
                });
                assertTrue(editor.commit());
            }
            finally
            {
                cache.unlock();
            }
            assertTrue(GitPathBoundary.tracked(repo, "openspec/.autopilot/evidence/example/raw-head.json"));
            assertTrue(GitPathBoundary.tracked(repo, "openspec/.autopilot/evidence/example"));
            assertTrue(GitPathBoundary.tracked(repo, "openspec/.autopilot/external/some-result/assumptions.md"));
            assertFalse(GitPathBoundary.tracked(repo, "openspec/.autopilot/evidence/example/free.json"));
            assertFalse(GitPathBoundary.tracked(repo, "openspec/.autopilot/external-result"));
            assertThrows(IOException.class, () -> GitPathBoundary.tracked(repo, "openspec/../.git"));
        }
    }
}
