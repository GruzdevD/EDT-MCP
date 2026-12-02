package com.ditrix.edt.mcp.server.utils.snapshot;

import static org.junit.Assert.*;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Base64;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import org.eclipse.jgit.api.Git;
import org.junit.Assume;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import com.google.gson.JsonParser;

public class WorktreeAdmissionTest
{
    @Rule public final TemporaryFolder fixture = new TemporaryFolder();

    @Test
    public void nativeMkdirCannotAcquireEitherAnExistingOrMissingLockParentDuringWrite() throws Exception
    {
        requireWindows();
        for (boolean exists : new boolean[] {false, true})
        {
            Path root = fixture.newFolder().toPath();
            try (var git = fixtureGit(root))
            {
                Path parent = root.resolve(".git/harness-replacement");
                if (exists) { Files.createDirectory(parent); }
                Path target = root.resolve(".gitignore");
                WorktreeAdmission.run(git.getRepository(), null, () -> {
                    // Invoke the Git for Windows mkdir used by the local harness, outside the TxF transaction.
                    if (!exists) { assertNotEquals(0, mkdir(parent)); }
                    assertNotEquals(0, mkdir(parent.resolve("demo.lock")));
                    var tree = WindowsSourceTree.load();
                    try (var directory = tree.openProject(root.toString()))
                    {
                        tree.replace(directory, ".gitignore", true, 4096, old -> "ignored\n".getBytes(StandardCharsets.UTF_8));
                    }
                    return null;
                });
                assertEquals("ignored\n", Files.readString(target));
                assertEquals(exists, Files.isDirectory(parent));
                var tree = WindowsSourceTree.load();
                WorktreeAdmission.run(git.getRepository(), null, () -> {
                    String runId = UUID.randomUUID().toString();
                    String branch = git.getRepository().getFullBranch();
                    var run = new HarnessRun.Request("start", runId, null, "state.md", "absent",
                        UUID.randomUUID().toString(), Base64.getEncoder().encodeToString("## Change\n\n"
                            .getBytes(StandardCharsets.UTF_8)), UUID.randomUUID().toString());
                    var receipt = HarnessRun.operate(tree, root, root.resolve(".git"), branch, run,
                        new ReviewScope("app", root.toString(), java.util.Set.of(branch)), file -> { }, id -> "owner");
                    assertEquals("bound", status(receipt));
                    return null;
                });
                if (!exists) { assertEquals(0, mkdir(parent)); }
                assertEquals(0, mkdir(parent.resolve("demo.lock")));
            }
        }
    }

    @Test
    public void aLocalWinnerAfterClearProtectsTheEntirePreparatoryWrite() throws Exception
    {
        requireWindows();
        Path root = fixture.newFolder("local-first").toPath();
        try (var git = fixtureGit(root))
        {
            var repo = git.getRepository();
            assertEquals("clear", status(WorktreeAdmission.preflight(repo, null, null)));
            Path parent = Files.createDirectory(root.resolve(".git/harness-replacement"));
            Path lock = parent.resolve("unselected-change.lock");
            assertEquals(0, mkdir(lock));
            String owner = "{\"version\":1,\"owner_session_id\":\"local\",\"replacement_id\":"
                + "\"b6739fe7-b2aa-4227-97df-e0aab8e13f7a\",\"purpose\":\"initial\"}";
            byte[] index = Files.readAllBytes(repo.getIndexFile().toPath());
            assertEquals("incomplete", status(WorktreeAdmission.preflight(repo, null, null)));
            Files.writeString(lock.resolve("owner.json"), owner);
            for (String operation : new String[] {".gitignore", "cache", "intent", "state"})
            {
                var conflict = assertThrows(WorktreeAdmission.Conflict.class,
                    () -> WorktreeAdmission.run(repo, null, () -> Files.writeString(root.resolve(operation), "forbidden")));
                assertEquals("foreign", conflict.status());
                assertFalse(Files.exists(root.resolve(operation)));
            }
            assertEquals(owner, Files.readString(lock.resolve("owner.json")));
            assertArrayEquals(index, Files.readAllBytes(repo.getIndexFile().toPath()));
        }
    }

    @Test
    public void onlyOneRemoteWriterCanHoldTheNamespaceAndArchivedTicketIsVisible() throws Exception
    {
        requireWindows();
        Path root = fixture.newFolder("two-remote").toPath();
        try (var git = fixtureGit(root))
        {
            var repo = git.getRepository();
            var executor = Executors.newSingleThreadExecutor();
            var inside = new CountDownLatch(1);
            var release = new CountDownLatch(1);
            try
            {
                var winner = executor.submit(() -> WorktreeAdmission.run(repo, null, () -> {
                    inside.countDown();
                    try
                    {
                        if (!release.await(15, TimeUnit.SECONDS)) { throw new IOException("Test wait expired"); }
                    }
                    catch (InterruptedException e)
                    {
                        Thread.currentThread().interrupt();
                        throw new IOException(e);
                    }
                    return "mutated";
                }));
                assertTrue(inside.await(15, TimeUnit.SECONDS));
                assertEquals("unknown", assertThrows(WorktreeAdmission.Conflict.class,
                    () -> WorktreeAdmission.run(repo, null, () -> "forbidden")).status());
                release.countDown();
                assertEquals("mutated", winner.get(15, TimeUnit.SECONDS));
            }
            finally
            {
                release.countDown();
                executor.shutdownNow();
            }
            git.commit().setMessage("[UMFO-8] archive earlier").setAllowEmpty(true)
                .setAuthor("Fixture", "fixture@example.invalid").setCommitter("Fixture", "fixture@example.invalid").call();
            assertEquals("archived_conflict", status(WorktreeAdmission.preflight(repo, "UMFO-8", null)));
            assertEquals("clear", status(WorktreeAdmission.preflight(repo, "UMFO-9", null)));
            assertEquals("unknown", status(WorktreeAdmission.preflight(repo, null, null)));
        }
    }

    @Test
    public void archivedTreeWithNoTicketCannotReturnClearOnANeutralBranch() throws Exception
    {
        requireWindows();
        Path root = fixture.newFolder("untagged-archive").toPath();
        try (var git = fixtureGit(root))
        {
            var repo = git.getRepository();
            assertEquals("clear", status(WorktreeAdmission.preflight(repo, null, null)));
            Path archived = Files.createDirectories(root.resolve("openspec/changes/archive/2026-12-02-earlier"));
            Files.writeString(archived.resolve("proposal.md"), "Earlier fixture");
            git.add().addFilepattern("openspec").call();
            git.commit().setMessage("Import existing records")
                .setAuthor("Fixture", "fixture@example.invalid").setCommitter("Fixture", "fixture@example.invalid").call();
            assertEquals("unknown", status(WorktreeAdmission.preflight(repo, null, null)));
            assertEquals("unknown", status(WorktreeAdmission.preflight(repo, "UMFO-9", null)));
            assertEquals("unknown", assertThrows(WorktreeAdmission.Conflict.class,
                () -> WorktreeAdmission.run(repo, "UMFO-9", () -> "must not write")).status());
        }
    }

    @Test
    public void neutralBranchRejectsExplicitTicketForUntaggedArchiveWhileExactConflictWins() throws Exception
    {
        requireWindows();
        Path root = fixture.newFolder("mixed-archive").toPath();
        try (var git = fixtureGit(root))
        {
            var repo = git.getRepository();
            Path other = Files.createDirectories(root.resolve("openspec/changes/archive/2026-12-02-earlier"));
            Files.writeString(other.resolve("proposal.md"), "Earlier known archive");
            git.add().addFilepattern("openspec").call();
            git.commit().setMessage("[UMFO-8] archive earlier")
                .setAuthor("Fixture", "fixture@example.invalid").setCommitter("Fixture", "fixture@example.invalid").call();
            assertEquals("clear", status(WorktreeAdmission.preflight(repo, "UMFO-9", null)));
            assertEquals("archived_conflict", status(WorktreeAdmission.preflight(repo, "UMFO-8", null)));
            git.commit().setMessage("archive untagged").setAllowEmpty(true)
                .setAuthor("Fixture", "fixture@example.invalid").setCommitter("Fixture", "fixture@example.invalid").call();
            assertEquals("unknown", status(WorktreeAdmission.preflight(repo, "UMFO-9", null)));
            assertEquals("archived_conflict", status(WorktreeAdmission.preflight(repo, "UMFO-8", null)));
        }
    }

    @Test
    public void explicitTicketCannotOverrideArchivedBranchOrWriteIgnoreRules() throws Exception
    {
        requireWindows();
        Path root = fixture.newFolder("canonical-ticket").toPath();
        try (var git = fixtureGit(root))
        {
            git.checkout().setCreateBranch(true).setName("feature/UMFO-8").call();
            git.commit().setMessage("[UMFO-8] archive earlier").setAllowEmpty(true)
                .setAuthor("Fixture", "fixture@example.invalid").setCommitter("Fixture", "fixture@example.invalid").call();
            var repo = git.getRepository();
            Path ignore = root.resolve(".gitignore");
            byte[] before = "# keep exact bytes\r\n".getBytes(StandardCharsets.UTF_8);
            Files.write(ignore, before);
            assertEquals("archived_conflict", status(WorktreeAdmission.preflight(repo, null, null)));
            assertEquals("archived_conflict", status(WorktreeAdmission.preflight(repo, "UMFO-8", null)));
            assertEquals("ticket_mismatch", status(WorktreeAdmission.preflight(repo, "UMFO-9", null)));
            var conflict = assertThrows(WorktreeAdmission.Conflict.class, () -> WorktreeAdmission.run(repo, "UMFO-9",
                () -> HarnessBootstrap.ignore(repo, root.resolve("unneeded-git.exe"))));
            assertEquals("ticket_mismatch", conflict.status());
            assertArrayEquals(before, Files.readAllBytes(ignore));
        }
    }

    private static int mkdir(Path target) throws IOException
    {
        var git = new ProcessBuilder("git", "--exec-path").start();
        Path executable = Path.of(new String(git.getInputStream().readAllBytes(), StandardCharsets.UTF_8).strip())
            .getParent().getParent().getParent().resolve("usr/bin/mkdir.exe");
        try
        {
            assertEquals(0, git.waitFor());
            var process = new ProcessBuilder(executable.toString(), "--", target.toString()).redirectErrorStream(true).start();
            process.getInputStream().readAllBytes();
            return process.waitFor();
        }
        catch (InterruptedException e)
        {
            Thread.currentThread().interrupt();
            throw new IOException(e);
        }
    }

    private static Git fixtureGit(Path root) throws Exception
    {
        var git = Git.init().setDirectory(root.toFile()).call();
        Files.writeString(root.resolve("initial.txt"), "fixture");
        git.add().addFilepattern("initial.txt").call();
        git.commit().setMessage("initial").setAuthor("Fixture", "fixture@example.invalid")
            .setCommitter("Fixture", "fixture@example.invalid").call();
        return git;
    }

    private static void requireWindows()
    {
        Assume.assumeTrue(System.getProperty("os.name").startsWith("Windows"));
    }

    private static String status(com.ditrix.edt.mcp.server.protocol.ToolResult result)
    {
        return JsonParser.parseString(result.toJson()).getAsJsonObject().get("status").getAsString();
    }
}
