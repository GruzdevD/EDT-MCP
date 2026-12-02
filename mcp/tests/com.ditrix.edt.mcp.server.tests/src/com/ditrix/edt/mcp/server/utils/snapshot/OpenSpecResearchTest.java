package com.ditrix.edt.mcp.server.utils.snapshot;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;
import static org.junit.Assume.assumeTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import org.eclipse.jgit.api.Git;
import org.eclipse.jgit.lib.PersonIdent;
import org.eclipse.jgit.revwalk.RevWalk;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import com.google.gson.JsonParser;

public class OpenSpecResearchTest
{
    private static final String REF = "refs/heads/main";
    @Rule public TemporaryFolder fixture = new TemporaryFolder();

    @Test public void preservesTheCanonicalDesignCommitMessages() throws Exception
    {
        assertEquals("[APP-1] design example", OpenSpecDesign.message("[APP-1] ", "example", null));
        for (String reason : List.of("committee not-required", "confluence page + committee required",
            "committee approved"))
        {
            assertEquals("[APP-1] design example: " + reason, OpenSpecDesign.message("[APP-1] ", "example", reason));
        }
        assertThrows(IOException.class, () -> OpenSpecDesign.message("", "example", "anything"));
    }

    @Test public void readsOptionalTypedArtifactsAndNestedDeltaFromAnExactCommit() throws Exception
    {
        var root = fixture.newFolder().toPath();
        var change = Files.createDirectories(root.resolve("openspec/changes/example"));
        try (var git = Git.init().setInitialBranch("main").setDirectory(root.toFile()).call())
        {
            var who = new PersonIdent("Fixture", "fixture@example.invalid");
            Files.writeString(change.resolve("proposal.md"), "baseline");
            Files.writeString(change.resolve("design.md"), "design to approve");
            git.add().addFilepattern(".").call();
            var before = git.commit().setMessage("ordinary design").setAuthor(who).setCommitter(who).call();
            for (String name : List.of("concept", "architecture", "datamodel"))
            {
                Files.writeString(change.resolve(name + ".md"), name);
            }
            var spec = Files.createDirectories(change.resolve("specs/accounting/registers")).resolve("spec.md");
            Files.writeString(spec, "nested spec");
            git.add().addFilepattern(".").call();
            var after = git.commit().setMessage("documented design").setAuthor(who).setCommitter(who).call();
            var repo = git.getRepository();
            try (var revisions = new RevWalk(repo))
            {
                String prefix = ChangeArtifacts.prefix("example");
                var old = new ChangeArtifacts.Committed(repo, revisions.parseCommit(before), prefix);
                var current = new ChangeArtifacts.Committed(repo, revisions.parseCommit(after), prefix);
                var q = query("example", before.name());
                assertFalse(ChangeArtifacts.result(q, null, null, old).toJson().contains("architecture"));
                q = query("example", after.name());
                String listing = ChangeArtifacts.result(q, null, null, current).toJson();
                for (String name : List.of("concept", "architecture", "datamodel"))
                {
                    assertTrue(listing.contains(name));
                    assertArrayEquals(bytes(name), current.bytes(new ChangeArtifacts.Key(name, null).relative()));
                }
                assertTrue(listing.contains("accounting/registers"));
                assertArrayEquals(bytes("nested spec"), current.bytes(
                    new ChangeArtifacts.Key("delta", "accounting/registers").relative()));
                assertThrows(IOException.class, () -> new ChangeArtifacts.Key("delta", "accounting/../other").relative());
                var design = new ChangeArtifacts.Key("design", null);
                String gitBlob = repo.resolve(after.name() + ":" + prefix + "design.md").name();
                assertEquals(gitBlob, ChangeArtifacts.revision(q, design, current.bytes(design.relative())).gitBlobId());
            }
        }
    }

    @Test public void discoversAnIntentWithoutClientStateAndGatesExploreBeforeProposal() throws Exception
    {
        assumeTrue(System.getProperty("os.name").startsWith("Windows"));
        var root = fixture.newFolder().toPath();
        var changes = Files.createDirectories(root.resolve("openspec/changes"));
        Files.writeString(root.resolve("openspec/config.yaml"), "schema: spec-driven\n");
        try (var git = Git.init().setInitialBranch("main").setDirectory(root.toFile()).call())
        {
            var who = new PersonIdent("Fixture", "fixture@example.invalid");
            git.add().addFilepattern(".").call();
            git.commit().setMessage("base").setAuthor(who).setCommitter(who).call();
            var repo = git.getRepository();
            var metadata = repo.getDirectory().toPath();
            var grant = new ReviewScope("app", root.toString(), Set.of(REF), Set.of(),
                Map.of("example", Set.of("create", "read", "write"), "other", Set.of("create")));
            UUID id = UUID.randomUUID();
            String digest = OpenSpecIntent.digest("app", "Base", REF, "example", id);
            var intent = new OpenSpecIntent.Intent("app", "Base", REF, "example", id.toString(), digest, "person", false);
            var q = new OpenSpecIntent.Request("app", "Base", REF, "read", null, null, null, null, null);
            assertTrue(OpenSpecIntent.save(repo, id, intent).toJson().contains("pending"));
            try (var reloaded = new org.eclipse.jgit.storage.file.FileRepositoryBuilder()
                .setGitDir(repo.getDirectory()).setWorkTree(root.toFile()).build())
            {
                assertEquals(intent, OpenSpecIntent.read(reloaded, id));
                assertTrue(OpenSpecIntent.discover(reloaded, grant, q, ignored -> "person").toJson().contains(id.toString()));
                assertFalse(OpenSpecIntent.discover(reloaded, grant, q, ignored -> "foreign").toJson().contains(id.toString()));
                var foreign = new OpenSpecIntent.Request("app", "Base", "refs/heads/foreign", "read", null, null,
                    null, null, null);
                assertFalse(OpenSpecIntent.discover(reloaded, grant, foreign, ignored -> "person").toJson().contains(id.toString()));
                assertThrows(IOException.class, () -> OpenSpecIntent.complete(reloaded, id, intent));
                UUID anotherId = UUID.randomUUID();
                var another = new OpenSpecIntent.Intent("app", "Base", REF, "other", anotherId.toString(),
                    OpenSpecIntent.digest("app", "Base", REF, "other", anotherId), "person", false);
                OpenSpecIntent.save(reloaded, anotherId, another);
                assertTrue(OpenSpecIntent.discover(reloaded, grant, q, ignored -> "person").toJson().contains("ambiguous"));

                var tree = WindowsSourceTree.load();
                byte[] binding = bytes("app\n" + REF + "\nexample\nperson");
                try (var ch = tree.openProject(changes.toString());
                    var receipts = tree.openRepositoryDirectory(metadata, metadata.resolve("openspec-creates"), true, false))
                {
                    tree.createScaffold(ch, "example", bytes("schema: spec-driven"), receipts, id + ".receipt",
                        binding, grant.managedFile(REF, "example"), grant.managedBinding(REF, "example"));
                }
                OpenSpecScaffold.requireCreateReceipt(reloaded, "app", REF, "example", id, "person");
                assertThrows(IOException.class, () -> OpenSpecScaffold.requireCreateReceipt(reloaded, "app",
                    "refs/heads/foreign", "example", id, "person"));
                assertTrue(OpenSpecScaffold.create(reloaded, grant, "example", id, "person").toJson().contains("created"));
                assertTrue(OpenSpecScaffold.create(reloaded, grant, "example", UUID.randomUUID(), "person").toJson().contains("name_conflict"));
                var disk = new ChangeArtifacts.Disk(tree, reloaded, changes.resolve("example"));
                var key = new ChangeArtifacts.Key("exploreSummary", null);
                try (var directory = disk.open(disk.change(), false, false))
                {
                    assertTrue(ChangeArtifacts.authorizedScaffold(grant, query("example", null), directory));
                    assertFalse(ChangeArtifacts.authorizedScaffold(grant,
                        new ChangeArtifacts.Query("app", "Base", "refs/heads/foreign", "example", null), directory));
                    assertFalse(Files.exists(disk.change().resolve("proposal.md")));
                }
                var write = new ChangeArtifactWriter.Request(query("example", null), key, "create", "absent", null, "unused");
                ChangeArtifactWriter.writeAt(disk, write, bytes("research first"));
                var first = JsonParser.parseString(ChangeArtifacts.result(query("example", null), key, null, disk)
                    .toJson()).getAsJsonObject();
                assertNotNull(first.getAsJsonObject("artifact").get("digest"));
                assertThrows(ChangeArtifactWriter.Conflict.class, () -> ChangeArtifactWriter.writeAt(disk, write, bytes("wrong")));
                assertArrayEquals(bytes("research first"), disk.bytes("explore-summary.md"));
                assertFalse(Files.exists(disk.change().resolve("proposal.md")));
                assertTrue(OpenSpecIntent.complete(reloaded, id, intent).toJson().contains("completed"));
                assertTrue(OpenSpecIntent.complete(reloaded, id, intent.complete()).toJson().contains("completed"));
            }
        }
    }

    private static byte[] bytes(String text) { return text.getBytes(StandardCharsets.UTF_8); }

    @Test public void preparesDesignWithTheApprovedBlobBeforeAndAfterCommitteeReasons() throws Exception
    {
        assumeTrue(System.getProperty("os.name").startsWith("Windows"));
        var root = fixture.newFolder().toPath();
        var change = Files.createDirectories(root.resolve("openspec/changes/example"));
        Files.writeString(root.resolve("openspec/config.yaml"), "schema: spec-driven\n");
        Files.writeString(change.resolve(".openspec.yaml"), "schema: spec-driven\n");
        Files.writeString(change.resolve("proposal.md"), "proposal");
        try (var git = Git.init().setInitialBranch("main").setDirectory(root.toFile()).call())
        {
            var who = new PersonIdent("Fixture", "fixture@example.invalid");
            git.add().addFilepattern(".").call();
            var parent = git.commit().setMessage("through research").setAuthor(who).setCommitter(who).call();
            byte[] design = bytes("# Approved design\n");
            Files.write(change.resolve("design.md"), design);
            var review = new ReviewScope("app", root.toString(), Set.of(REF), Set.of(),
                Map.of("example", Set.of("read", "include")));
            var grant = new SnapshotSourcePolicy.Grant("Base", root.toString(), Set.of(), false, Set.of(REF), true, review);
            var query = query("example", null);
            String hash = ChangeArtifacts.revision(query, new ChangeArtifacts.Key("design", null), design).gitBlobId();
            var ordinary = OpenSpecLifecycle.prepare(query, "design", git.getRepository(), grant, "fixture");
            assertEquals("design example", ordinary.message());
            assertEquals(parent.name(), ordinary.parent());
            for (String reason : List.of("committee not-required", "confluence page + committee required",
                "committee approved"))
            {
                var repeated = OpenSpecLifecycle.prepare(query, "design", git.getRepository(), grant, "fixture", reason);
                assertEquals("design example: " + reason, repeated.message());
                assertEquals(ordinary.tree(), repeated.tree());
                var read = JsonParser.parseString(OpenSpecLifecycle.readPreview(git.getRepository(), repeated,
                    "changes/example/design.md", 0).toJson()).getAsJsonObject();
                assertEquals(hash, read.get("blobId").getAsString());
                assertArrayEquals(design, java.util.Base64.getDecoder().decode(read.get("base64").getAsString()));
            }
        }
    }

    @Test public void createsTheFirstScaffoldInACloneWithoutAnEmptyChangesDirectory() throws Exception
    {
        assumeTrue(System.getProperty("os.name").startsWith("Windows"));
        String executable = System.getProperty("edt.mcp.openspec.executable");
        assumeTrue(executable != null && Files.isRegularFile(Path.of(executable)));
        var root = fixture.newFolder().toPath();
        var specs = Files.createDirectories(root.resolve("openspec/specs"));
        Files.writeString(specs.getParent().resolve("config.yaml"), "schema: spec-driven\n");
        try (var git = Git.init().setInitialBranch("main").setDirectory(root.toFile()).call())
        {
            var who = new PersonIdent("Fixture", "fixture@example.invalid");
            git.add().addFilepattern(".").call();
            git.commit().setMessage("OpenSpec root").setAuthor(who).setCommitter(who).call();
            var grant = new ReviewScope("app", root.toString(), Set.of(REF), Set.of(), Map.of("example", Set.of("create")));
            UUID operation = UUID.randomUUID();
            assertFalse(Files.exists(specs.getParent().resolve("changes")));
            var repo = git.getRepository();
            var intent = new OpenSpecIntent.Intent("app", "Base", REF, "example", operation.toString(),
                OpenSpecIntent.digest("app", "Base", REF, "example", operation), "owner", false);
            assertTrue(WorktreeAdmission.run(repo, null, () -> OpenSpecIntent.save(repo, operation, intent))
                .toJson().contains("pending"));
            assertTrue(WorktreeAdmission.run(repo, null,
                () -> OpenSpecIntent.applyManual(repo, grant, operation, intent, () -> { })).toJson().contains("created"));
            assertTrue(Files.isRegularFile(specs.getParent().resolve("changes/example/.openspec.yaml")));
            OpenSpecScaffold.requireCreateReceipt(git.getRepository(), "app", REF, "example", operation, "owner");
        }
    }

    @Test public void rejectsCreateAndReceiptAccessWhenTheContextGrantIsAbsentOrRevoked() throws Exception
    {
        assumeTrue(System.getProperty("os.name").startsWith("Windows"));
        var root = fixture.newFolder().toPath();
        Files.createDirectories(root.resolve("openspec"));
        Files.writeString(root.resolve("openspec/config.yaml"), "schema: spec-driven\n");
        try (var git = Git.init().setInitialBranch("main").setDirectory(root.toFile()).call())
        {
            var who = new PersonIdent("Fixture", "fixture@example.invalid");
            git.add().addFilepattern(".").call();
            git.commit().setMessage("base").setAuthor(who).setCommitter(who).call();
            var repo = git.getRepository();
            var active = intentGrant(root, Set.of(REF));
            var revoked = intentGrant(root, Set.of());
            UUID id = UUID.randomUUID();
            String digest = OpenSpecIntent.digest("app", "Base", REF, "example", id);
            var request = new OpenSpecIntent.Request("app", "Base", REF, "create", "example", id.toString(),
                digest, null, null);
            assertThrows(IOException.class, () -> OpenSpecIntent.requireRoute(repo, revoked, request));
            assertFalse(Files.exists(repo.getDirectory().toPath().resolve("openspec-intents")));

            OpenSpecIntent.requireRoute(repo, active, request);
            OpenSpecIntent.save(repo, id, new OpenSpecIntent.Intent("app", "Base", REF, "example", id.toString(),
                digest, "owner", false));
            assertThrows(IOException.class, () -> OpenSpecIntent.requireRoute(repo, revoked, request));
            var receipts = new OpenSpecIntent.Request("app", "Base", REF, "read", "example", id.toString(),
                null, null, null);
            assertThrows(IOException.class, () -> OpenSpecIntent.requireRoute(repo, revoked, receipts));
            var runRequest = new OpenSpecIntent.Request("app", "Base", REF, "create", "example", id.toString(),
                digest, UUID.randomUUID().toString(), "a".repeat(64));
            OpenSpecIntent.requireRoute(repo, active, runRequest);
            assertThrows(IOException.class, () -> OpenSpecIntent.requireRoute(repo, revoked, runRequest));
            assertFalse(Files.exists(root.resolve("openspec/changes/example")));
            assertFalse(Files.exists(repo.getDirectory().toPath().resolve("openspec-creates")));
        }
    }

    private static ReviewScope intentGrant(Path root, Set<String> contextBranches)
    {
        return new ReviewScope("app", root.toString(), Set.of(REF), Set.of(), Map.of("example", Set.of("create")),
            Set.of(), false, false, Map.of(), contextBranches, Set.of(), Map.of(), Set.of(REF), Map.of(),
            false, false, Set.of(REF));
    }

    private static ChangeArtifacts.Query query(String change, String commit)
    {
        return new ChangeArtifacts.Query("app", "Base", REF, change, commit);
    }
}
