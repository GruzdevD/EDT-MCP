/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils.snapshot;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;

import org.eclipse.jgit.api.Git;
import org.eclipse.jgit.lib.CommitBuilder;
import org.eclipse.jgit.lib.Constants;
import org.eclipse.jgit.lib.ObjectId;
import org.eclipse.jgit.lib.PersonIdent;
import org.eclipse.jgit.lib.Repository;
import org.eclipse.jgit.lib.TreeFormatter;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

public class CommitReachabilityTest
{
    @Rule
    public TemporaryFolder temp = new TemporaryFolder();
    private static final String REF = "refs/heads/main";

    @Test
    public void resumesAt4097WithASeparateTerminalLimitAt8193() throws Exception
    {
        try (Git git = Git.init().setInitialBranch("main").setDirectory(temp.newFolder()).call())
        {
            Repository repo = git.getRepository();
            List<ObjectId> history = history(repo, CommitReachability.LIMIT + 1);
            ObjectId head = history.get(history.size() - 1);
            update(repo, head);
            String wanted = history.get(history.size() - CommitReachability.PORTION - 1).name();
            var first = CommitReachability.prove(repo, REF, List.of(wanted), "version", null);
            assertEquals("history_in_progress", first.status());
            assertEquals(4096, first.visited());
            assertEquals(head.name(), first.observedHead());
            assertNotNull(first.cursor());
            assertEquals("history_cursor_invalid",
                CommitReachability.prove(repo, REF, List.of(wanted), "other request", first.cursor()).status());
            var second = CommitReachability.prove(repo, REF, List.of(wanted), "version", first.cursor());
            assertTrue(second.found());
            assertEquals(4097, second.visited());

            List<String> oldest = List.of(history.get(0).name());
            var limited = CommitReachability.prove(repo, REF, oldest, "version", null);
            limited = CommitReachability.prove(repo, REF, oldest, "version", limited.cursor());
            assertEquals("history_limit", limited.status());
            assertEquals(8192, limited.visited());
            assertNull(limited.cursor());

            update(repo, history.get(history.size() - 2));
            assertEquals("observed_head_changed",
                CommitReachability.prove(repo, REF, List.of(wanted), "version", first.cursor()).status());
        }
    }

    @Test
    public void distinguishesShallowFromAnUnreachableKnownCommit() throws Exception
    {
        try (Git git = Git.init().setInitialBranch("main").setDirectory(temp.newFolder()).call())
        {
            Repository repo = git.getRepository();
            List<ObjectId> history = history(repo, 3);
            update(repo, history.get(1));
            assertEquals("unreachable",
                CommitReachability.prove(repo, REF, List.of(history.get(2).name()), "version", null).status());
            Files.writeString(repo.getDirectory().toPath().resolve("shallow"), history.get(1).name() + "\n");
            try (var reopened = org.eclipse.jgit.storage.file.FileRepositoryBuilder.create(repo.getDirectory()))
            {
                assertEquals("shallow_history",
                    CommitReachability.prove(reopened, REF, List.of(history.get(0).name()), "version", null).status());
            }
        }
    }

    private static List<ObjectId> history(Repository repo, int length) throws Exception
    {
        var commits = new ArrayList<ObjectId>();
        var identity = new PersonIdent("Fixture", "fixture@example.invalid");
        try (var objects = repo.newObjectInserter())
        {
            ObjectId blob = objects.insert(Constants.OBJ_BLOB, new byte[] {1, 2, 3});
            var tree = new TreeFormatter();
            tree.append("module.bsl", org.eclipse.jgit.lib.FileMode.REGULAR_FILE, blob);
            ObjectId treeId = objects.insert(tree);
            for (int i = 0; i < length; i++)
            {
                var commit = new CommitBuilder();
                commit.setTreeId(treeId);
                if (i > 0) { commit.setParentId(commits.get(i - 1)); }
                commit.setAuthor(identity);
                commit.setCommitter(identity);
                commit.setMessage("fixture " + i);
                commits.add(objects.insert(commit));
            }
            objects.flush();
        }
        return commits;
    }

    private static void update(Repository repo, ObjectId id) throws Exception
    {
        var update = repo.updateRef(REF);
        update.setNewObjectId(id);
        update.setForceUpdate(true);
        var result = update.update();
        assertTrue(java.util.EnumSet.of(org.eclipse.jgit.lib.RefUpdate.Result.NEW,
            org.eclipse.jgit.lib.RefUpdate.Result.FORCED, org.eclipse.jgit.lib.RefUpdate.Result.FAST_FORWARD)
            .contains(result));
    }
}
