package com.ditrix.edt.mcp.server.utils.snapshot;

import static org.junit.Assert.*;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import org.eclipse.jgit.api.Git;
import org.eclipse.jgit.lib.PersonIdent;
import org.junit.Assume;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

public class ArchiveValidationTest
{
    @Rule public TemporaryFolder fixture = new TemporaryFolder();

    private static final String VALID_BASE = """
        # Existing

        ## Purpose
        The remote consumer verifies immutable revisions before publishing approved changes.

        ## Requirements

        ### Requirement: Existing scope
        The server SHALL verify the granted scope.

        #### Scenario: Read scope
        - **WHEN** an authorized client reads the scope
        - **THEN** the server returns the permitted revision.
        """;

    private static final String DELTA = """
        ## Purpose
        The remote consumer can review and confirm this capability using verified immutable versions.

        ## ADDED Requirements

        ### Requirement: Proposed scope
        The system SHALL preserve the confirmed version.

        #### Scenario: Read the version
        - **WHEN** a client reads it
        - **THEN** the confirmed version is returned.
        """;

    @Test public void rejectsWindowsAliasesWhenMaterializingStrictInputs() throws Exception
    {
        byte[] value = "content".getBytes(StandardCharsets.UTF_8);
        assertThrows(IOException.class,() -> {
            try (var workspace = new OpenSpecContext.Workspace(java.util.Map.of(
                "specs/Feature/spec.md",value,"specs/feature/note.md",value))) { }
        });
        assertThrows(IOException.class,() -> {
            try (var workspace = new OpenSpecContext.Workspace(java.util.Map.of("specs/aux/spec.md",value))) { }
        });
    }

    @Test public void checksTheSourceAndTheExactFutureTreeBoundToThePlan() throws Exception
    {
        Assume.assumeTrue(System.getProperty("os.name").startsWith("Windows"));
        String cli = System.getProperty("edt.mcp.openspec.executable");
        Assume.assumeTrue(cli != null && Files.isRegularFile(Path.of(cli)));
        Path root = fixture.newFolder("repo").toPath();
        String branch = "refs/heads/main";
        var q = new ChangeArtifacts.Query("app","Base",branch,"demo",null);
        var review = new ReviewScope("app",root.toString(),Set.of(branch),Set.of(),
            java.util.Map.of("demo",Set.of("read","include","archive")));
        var grant = new SnapshotSourcePolicy.Grant("Base",root.toString(),Set.of("bsl"),false,Set.of(branch),true,review);
        var author = new PersonIdent("Fixture","fixture@example.invalid");
        try (var git = Git.init().setInitialBranch("main").setDirectory(root.toFile()).call())
        {
            var repo = git.getRepository();
            Path base = root.resolve("openspec/specs/existing/spec.md");
            write(root,"openspec/config.yaml","schema: spec-driven\n");
            write(root,"openspec/specs/existing/spec.md",VALID_BASE);
            git.add().addFilepattern(".").call();
            var parent = git.commit().setSign(false).setAuthor(author).setCommitter(author).setMessage("base").call();
            write(root,"openspec/changes/demo/.openspec.yaml","schema: spec-driven\n");
            write(root,"openspec/changes/demo/proposal.md","## Why\nArchive validated material.\n## What Changes\nAdd requirements.\n");
            write(root,"openspec/changes/demo/tasks.md","## 1. Do work\n- [x] 1.1 Finish\n");
            write(root,"openspec/changes/demo/specs/proposed/spec.md",DELTA);
            String journal = "Confluence: https://docs.example.invalid/old\n";
            write(root,"openspec/changes/demo/iteration-log.md",journal);
            UUID first = UUID.randomUUID();
            var preliminary = OpenSpecLifecycle.prepare(q,"archive",repo,grant,"owner",first,null);
            var oldReceipt = preliminary.validation();
            assertTrue(oldReceipt.change().diagnostics(), oldReceipt.passed());
            assertEquals(first,oldReceipt.planId());
            assertEquals(parent.name(),oldReceipt.parentSha());
            assertEquals(preliminary.tree(),oldReceipt.treeId());
            assertEquals(ChangeArtifacts.revision(q,new ChangeArtifacts.Key("iterationLog",null),
                journal.getBytes(StandardCharsets.UTF_8)).revision(),oldReceipt.journalRevision());
            oldReceipt.require(first,oldReceipt.receiptId(),preliminary);
            String before = repo.resolve("HEAD").name();

            write(root,"openspec/changes/demo/iteration-log.md",journal.replace("/old","/new"));
            UUID amended = UUID.randomUUID();
            var finalPlan = OpenSpecLifecycle.prepare(q,"archive",repo,grant,"owner",amended,null);
            assertTrue(finalPlan.validation().passed());
            assertNotEquals(preliminary.before(),finalPlan.before());
            assertNotEquals(preliminary.tree(),finalPlan.tree());
            assertNotEquals(oldReceipt.inputsDigest(),finalPlan.validation().inputsDigest());
            assertThrows(IOException.class,() -> finalPlan.validation().require(amended,oldReceipt.receiptId(),finalPlan));
            assertThrows(IOException.class,() -> finalPlan.validation().require(amended,null,finalPlan));
            assertThrows(IOException.class,() -> finalPlan.validation().require(first,finalPlan.validation().receiptId(),finalPlan));

            var immutable = OpenSpecContext.capture(repo,review,"demo");
            assertFalse(preliminary.matchesInputs(immutable,false));
            assertTrue(finalPlan.matchesInputs(immutable,false));
            String archiveJournal = finalPlan.paths().stream().filter(path ->
                path.startsWith("changes/archive/") && path.endsWith("/iteration-log.md")).findFirst().orElseThrow();
            var page = com.google.gson.JsonParser.parseString(
                OpenSpecLifecycle.readPreview(repo,finalPlan,archiveJournal,0).toJson()).getAsJsonObject();
            assertEquals(journal.replace("/old","/new"),new String(java.util.Base64.getDecoder()
                .decode(page.get("base64").getAsString()),StandardCharsets.UTF_8));
            for (String path : List.of("changes/demo/specs/proposed/spec.md","specs/existing/spec.md"))
            {
                var amendedInputs = new java.util.TreeMap<>(immutable);
                amendedInputs.put(path,"Different revision\n".getBytes(StandardCharsets.UTF_8));
                assertFalse(finalPlan.matchesInputs(amendedInputs,false));
            }
            var badChange = new java.util.TreeMap<>(immutable);
            badChange.put("changes/demo/specs/proposed/spec.md","Missing requirements\n".getBytes(StandardCharsets.UTF_8));
            var badSourceCheck = ArchiveValidation.change(badChange,"demo");
            var sourceFailed = ArchiveValidation.create(q,amended,before,finalPlan.tree(),badChange,repo,badSourceCheck);
            assertNotEquals(0,sourceFailed.change().exitCode());
            assertEquals(0,sourceFailed.specs().exitCode());
            assertThrows(IOException.class,() -> sourceFailed.require(amended,sourceFailed.receiptId(),finalPlan));

            // An invalid unrelated specification committed in the candidate parent must fail even
            // when the operator has already repaired that path on disk.
            Files.writeString(base,"# Existing\n\n## Purpose\nTODO\n");
            git.add().addFilepattern("openspec/specs/existing/spec.md").call();
            var badParent = git.commit().setSign(false).setAuthor(author).setCommitter(author).setMessage("invalid base").call();
            Files.writeString(base,VALID_BASE);
            UUID invalid = UUID.randomUUID();
            var baseFailed = OpenSpecLifecycle.prepare(q,"archive",repo,grant,"owner",invalid,null);
            assertEquals(baseFailed.validation().change().diagnostics(),0,baseFailed.validation().change().exitCode());
            assertNotEquals(0,baseFailed.validation().specs().exitCode());
            assertThrows(IOException.class,() -> baseFailed.validation().require(invalid,baseFailed.validation().receiptId(),baseFailed));
            assertEquals(badParent.name(),repo.resolve("HEAD").name());
            assertTrue(Files.isDirectory(root.resolve("openspec/changes/demo")));
            assertFalse(Files.exists(root.resolve("openspec/changes/archive")));
        }
    }

    private static void write(Path root,String relative,String content) throws IOException
    {
        Path path = root.resolve(relative);
        Files.createDirectories(path.getParent());
        Files.writeString(path,content);
    }
}
