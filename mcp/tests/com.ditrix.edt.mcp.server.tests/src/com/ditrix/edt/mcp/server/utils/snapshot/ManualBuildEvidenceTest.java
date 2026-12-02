/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitrixNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils.snapshot;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;
import static org.junit.Assume.assumeTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Base64;
import java.util.UUID;

import org.eclipse.jgit.api.Git;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

public class ManualBuildEvidenceTest
{
    @Rule
    public TemporaryFolder temp = new TemporaryFolder();

    @Test
    public void preservesExactFilesAndIndexAndRotatesOnlyTheOldestDiagnostic() throws Exception
    {
        assumeTrue(System.getProperty("os.name").startsWith("Windows"));
        String gitProperty = "edt.mcp.git.executable";
        String previousGit = System.getProperty(gitProperty);
        var lookup = new ProcessBuilder("where.exe", "git.exe").start();
        String binary = new String(lookup.getInputStream().readAllBytes(), StandardCharsets.UTF_8).lines()
            .findFirst().orElseThrow();
        assertEquals(0, lookup.waitFor());
        System.setProperty(gitProperty, binary);
        var root = temp.newFolder().toPath();
        try (Git git = Git.init().setDirectory(root.toFile()).call())
        {
            Files.writeString(root.resolve(".gitignore"), "/openspec/.autopilot/\n");
            Files.writeString(root.resolve("tracked.txt"), "initial");
            git.add().addFilepattern(".").call();
            git.commit().setMessage("baseline").setAuthor("Fixture", "fixture@example.invalid")
                .setCommitter("Fixture", "fixture@example.invalid").call();
            Files.writeString(root.resolve("tracked.txt"), "staged separately");
            git.add().addFilepattern("tracked.txt").call();
            var repo = git.getRepository();
            var q = new ChangeArtifacts.Query("r", "Project", repo.getFullBranch(), "feature", null);
            byte[] index = Files.readAllBytes(repo.getIndexFile().toPath());
            byte[] content = "Протокол\r\n".getBytes(StandardCharsets.UTF_8);
            Clock clock = Clock.fixed(Instant.parse("2026-01-01T10:00:00Z"), ZoneOffset.UTC);
            var tree = WindowsSourceTree.load();
            var raw = new ManualBuildEvidence.Key("raw", "baseline");
            var first = request(q, raw);
            var receipt = write(tree, repo, first, content, clock);
            var read = json(ManualBuildEvidence.readAt(WindowsSourceTree.load(), repo, q, raw, clock).toJson());
            assertArrayEquals(content, Base64.getDecoder().decode(read.get("base64").getAsString()));
            assertEquals(ProjectSourceManifest.contentIdOf(content),
                read.getAsJsonObject("material").get("digest").getAsString());
            assertEquals(receipt, write(tree, repo, first, content, clock));
            assertThrows(ChangeArtifactWriter.Conflict.class, () -> write(tree, repo, request(q, raw), content, clock));
            assertThrows(ChangeArtifactWriter.Conflict.class, () -> write(tree, repo, first, new byte[] {1}, clock));
            assertEquals("retention_expired", json(ManualBuildEvidence.readAt(tree, repo, q, raw,
                Clock.offset(clock, Duration.ofDays(7))).toJson()).get("reason").getAsString());

            var probe = new ManualBuildEvidence.Key("probe", "first");
            write(tree, repo, request(q, probe), new byte[] {0, 1, 2}, clock);
            ManualBuildEvidence.Write last = null;
            for (String id : new String[] {"20260101-100001", "20260101-100002", "20260101-100003"})
            {
                last = request(q, new ManualBuildEvidence.Key("diagnostic", id));
                write(tree, repo, last, content, clock);
            }
            write(tree, repo, last, content, clock);
            assertFalse(Files.exists(root.resolve(new ManualBuildEvidence.Key("diagnostic", "20260101-100001").file(q.changeId()))));
            assertTrue(Files.exists(root.resolve(probe.file(q.changeId()))));
            assertTrue(Files.exists(root.resolve(raw.file(q.changeId()))));
            assertFalse(Files.exists(root.resolve("openspec/.autopilot/state.md")));
            assertArrayEquals(index, Files.readAllBytes(repo.getIndexFile().toPath()));

            var competingRefLock = repo.getDirectory().toPath().resolve(q.branch() + ".lock");
            var blocked = new ManualBuildEvidence.Key("raw", "branch-update");
            Files.writeString(competingRefLock, "independent Git ref update");
            try
            {
                assertThrows(IOException.class, () -> write(tree, repo, request(q, blocked), content, clock));
                assertFalse(Files.exists(root.resolve(blocked.file(q.changeId()))));
                assertEquals("independent Git ref update", Files.readString(competingRefLock));
                assertArrayEquals(index, Files.readAllBytes(repo.getIndexFile().toPath()));
            }
            finally
            {
                Files.delete(competingRefLock);
            }

            var tracked = new ManualBuildEvidence.Key("raw", "tracked");
            var trackedPath = tracked.file(q.changeId());
            // The native file opens are case-insensitive even when the Git index records a different case.
            String trackedAlias = trackedPath.replace("openspec/", "OpenSpec/").replace("raw-tracked", "RAW-Tracked");
            Files.write(root.resolve(trackedPath), content);
            try (var inserter = repo.newObjectInserter())
            {
                var blob = inserter.insert(org.eclipse.jgit.lib.Constants.OBJ_BLOB, content);
                inserter.flush();
                var cache = repo.lockDirCache();
                try
                {
                    var edit = cache.editor();
                    edit.add(new org.eclipse.jgit.dircache.DirCacheEditor.PathEdit(trackedAlias) {
                        @Override
                        public void apply(org.eclipse.jgit.dircache.DirCacheEntry entry)
                        {
                            entry.setFileMode(org.eclipse.jgit.lib.FileMode.REGULAR_FILE);
                            entry.setObjectId(blob);
                        }
                    });
                    assertTrue(edit.commit());
                }
                finally
                {
                    cache.unlock();
                }
            }
            byte[] staged = Files.readAllBytes(repo.getIndexFile().toPath());
            assertThrows(IOException.class, () -> write(tree, repo, request(q, tracked), content, clock));
            assertArrayEquals(staged, Files.readAllBytes(repo.getIndexFile().toPath()));
            git.commit().setMessage("Track in HEAD").setAuthor("Fixture", "fixture@example.invalid")
                .setCommitter("Fixture", "fixture@example.invalid").call();
            git.rm().setCached(true).addFilepattern(trackedAlias).call();
            byte[] stagedDeletion = Files.readAllBytes(repo.getIndexFile().toPath());
            assertThrows(IOException.class, () -> write(tree, repo, request(q, tracked), content, clock));
            assertArrayEquals(stagedDeletion, Files.readAllBytes(repo.getIndexFile().toPath()));

            Files.writeString(root.resolve(".gitignore"), "");
            var denied = assertThrows(IOException.class,
                () -> write(tree, repo, request(q, new ManualBuildEvidence.Key("raw", "unignored")), content, clock));
            assertTrue(denied.getMessage().contains("ignored"));
            assertArrayEquals(stagedDeletion, Files.readAllBytes(repo.getIndexFile().toPath()));
        }
        finally
        {
            if (previousGit == null) { System.clearProperty(gitProperty); }
            else { System.setProperty(gitProperty, previousGit); }
        }
    }

    @Test
    public void checkpointOwnerGuardKeepsTheRevisionAndOwnerStable() throws Exception
    {
        assumeTrue(System.getProperty("os.name").startsWith("Windows"));
        var root = temp.newFolder().toPath();
        try (var git = Git.init().setDirectory(root.toFile()).call())
        {
            var tree = WindowsSourceTree.load();
            var metadata = git.getRepository().getDirectory().toPath();
            String generation = UUID.randomUUID().toString();
            var request = new ChangeTransition.Request("acquire", "fixture-session", generation, "initial", null, null);
            var claim = json(ChangeTransition.operate(tree, metadata, "feature", request, id -> "fixture-tag").toJson());
            assertEquals("active", claim.get("status").getAsString());
            assertThrows(ChangeArtifactWriter.Conflict.class,
                () -> ChangeTransition.withCheckpointOwner(tree, metadata, "feature", generation, "1",
                    id -> "fixture-tag", tx -> "unexpected"));
            assertThrows(IOException.class, () -> ChangeTransition.withCheckpointOwner(tree, metadata, "feature",
                generation, "0", id -> "different-principal", tx -> "unexpected"));
            assertEquals("verified", ChangeTransition.withCheckpointOwner(tree, metadata, "feature", generation,
                "0", id -> "fixture-tag", tx -> "verified"));
            var read = new ChangeTransition.Request("read", null, generation, null, null, null);
            assertEquals(claim, json(ChangeTransition.operate(tree, metadata, "feature", read, id -> "fixture-tag").toJson()));
        }
    }

    private static ManualBuildEvidence.Write request(ChangeArtifacts.Query query, ManualBuildEvidence.Key key)
    {
        return new ManualBuildEvidence.Write(query, key, "absent", UUID.randomUUID().toString(),
            null, null, null, null);
    }

    private static String write(WindowsSourceTree tree, org.eclipse.jgit.lib.Repository repo, ManualBuildEvidence.Write request,
        byte[] content, Clock clock) throws IOException
    {
        return ManualBuildEvidence.store(tree, repo, request, request.key().file(request.query().changeId()), content,
            "fixture-owner", null, clock, () -> { }).toJson();
    }

    private static JsonObject json(String value)
    {
        return JsonParser.parseString(value).getAsJsonObject();
    }
}
