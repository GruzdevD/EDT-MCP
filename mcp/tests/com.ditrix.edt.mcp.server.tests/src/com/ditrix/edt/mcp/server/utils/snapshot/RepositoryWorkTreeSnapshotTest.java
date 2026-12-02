/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitrixNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils.snapshot;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;
import static org.junit.Assume.assumeTrue;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;

import org.eclipse.jgit.api.Git;
import org.eclipse.jgit.lib.ObjectId;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import com.ditrix.edt.mcp.server.utils.snapshot.ProjectVersionReader.Query;
import com.ditrix.edt.mcp.server.utils.snapshot.RepositoryWorkTreeSnapshot.Entry;
import com.ditrix.edt.mcp.server.utils.snapshot.RepositoryWorkTreeSnapshot.Side;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

public class RepositoryWorkTreeSnapshotTest
{
    @Rule
    public TemporaryFolder temp = new TemporaryFolder();

    @Before
    public void requireWindows()
    {
        assumeTrue(System.getProperty("os.name").startsWith("Windows"));
    }

    @Test
    public void keepsThreeVersionsAndOnlyExcludesRootOpenSpecAndIgnoredUntrackedFiles() throws Exception
    {
        Path root = temp.newFolder().toPath();
        try (Git git = init(root))
        {
            for (String path : List.of("project/reverted.bsl", "project/partial.bsl", "project/staged.bsl", "analyzer.ini",
                "config/old.ini", "tracked.ignored", "restored.ignored", "openspec/design.md", "sub/openspec/visible.md"))
            {
                write(root, path, "A");
            }
            commit(git);
            write(root, ".gitignore", "*.IGNORED\n");
            write(root, "helper.ignored", "helper");
            write(root, "tracked.ignored", "B");
            write(root, "project/reverted.bsl", "B");
            write(root, "project/partial.bsl", "B");
            write(root, "project/staged.bsl", "B");
            write(root, ".ci/new.yml", "disabled: true");
            Files.createDirectories(root.resolve("new-config"));
            Files.move(root.resolve("config/old.ini"), root.resolve("new-config/old.ini"));
            git.add().addFilepattern("project").addFilepattern(".ci").addFilepattern("new-config").call();
            git.rm().addFilepattern("config/old.ini").call();
            git.rm().addFilepattern("restored.ignored").call();
            write(root, "restored.ignored", "A");
            Files.delete(root.resolve("analyzer.ini"));
            write(root, "project/reverted.bsl", "A");
            write(root, "project/partial.bsl", "C");
            write(root, "project/untracked.bsl", "new");
            write(root, "openspec/design.md", "exclude");
            write(root, "sub/openspec/visible.md", "include");

            var manifest = RepositoryWorkTreeSnapshot.capture(WindowsSourceTree.load(), scope(root, true, true),
                git.getRepository().getFullBranch());
            var entries = manifest.entries().stream().collect(Collectors.toMap(Entry::path, Function.identity()));
            assertEquals(Set.of(".gitignore", ".ci/new.yml", "project/reverted.bsl", "project/partial.bsl",
                "project/staged.bsl", "project/untracked.bsl", "analyzer.ini", "config/old.ini", "new-config/old.ini",
                "tracked.ignored", "restored.ignored", "sub/openspec/visible.md"), entries.keySet());
            assertSides(entries.get("project/reverted.bsl"), "A", "B", "A");
            assertSides(entries.get("project/partial.bsl"), "A", "B", "C");
            assertSides(entries.get("project/staged.bsl"), "A", "B", "B");
            assertSides(entries.get("analyzer.ini"), "A", "A", null);
            assertSides(entries.get("config/old.ini"), "A", null, null);
            assertSides(entries.get("new-config/old.ini"), null, "A", "A");
            assertSides(entries.get(".ci/new.yml"), null, "disabled: true", "disabled: true");
            assertTrue(entries.get("project/untracked.bsl").untracked());
            assertFalse(entries.get("project/staged.bsl").unstaged());
            assertFalse(entries.get("project/reverted.bsl").headToDisk());
            assertSides(entries.get("restored.ignored"), "A", null, "A");
            assertFalse(entries.get("restored.ignored").untracked());
            assertTrue(entries.get("restored.ignored").trackedHeadToDisk());
            assertEquals(nativeGit(root, "rev-parse", "HEAD:tracked.ignored").strip(),
                entries.get("tracked.ignored").head().blob().name());
            var tracked = entries.values().stream().filter(Entry::trackedHeadToDisk)
                .map(Entry::path).collect(Collectors.toSet());
            assertEquals(Set.copyOf(nativeGit(root, "diff", "--no-renames", "HEAD", "--name-only",
                "--", ".", ":(exclude)openspec/").lines().toList()), tracked);
            assertEquals(Set.copyOf(nativeGit(root, "ls-files", "--others", "--exclude-standard",
                "--", ".", ":(exclude)openspec/").lines().toList()), entries.values().stream()
                .filter(Entry::untracked).map(Entry::path).collect(Collectors.toSet()));
        }
    }

    @Test
    public void repositoryGrantsExcludeWindowsAliasesOfTheRootOpenSpecDirectory() throws Exception
    {
        Path root = temp.newFolder().toPath();
        try (Git git = init(root))
        {
            String privatePath = "OpenSpec/changes/private/design.md";
            String publicPath = "sub/openspec/visible.md";
            write(root, privatePath, "private HEAD");
            write(root, publicPath, "public HEAD");
            commit(git);
            write(root, privatePath, "private index");
            git.add().addFilepattern(privatePath).call();
            write(root, privatePath, "private disk");
            write(root, "OpenSpec/changes/private/notes.md", "private untracked");
            write(root, publicPath, "public disk");

            var grants = scope(root, true, true);
            var manifest = RepositoryWorkTreeSnapshot.capture(WindowsSourceTree.load(), grants,
                git.getRepository().getFullBranch());
            assertEquals(List.of(publicPath), manifest.entries().stream().map(Entry::path).toList());
            var pages = new ProjectSnapshotPages();
            UUID id = UUID.randomUUID();
            for (String side : List.of("head", "index", "disk"))
            {
                var content = read(pages, manifest, grants, id, side, "content", privatePath, null);
                assertEquals("file_unavailable", content.get("reason").getAsString());
                assertFalse(content.has("base64"));
            }
        }
    }

    @Test
    public void failsClosedForNormalizationNewNamesAndCaptureLimits() throws Exception
    {
        Path root = temp.newFolder().toPath();
        try (Git git = init(root))
        {
            write(root, "project/module.bsl", "A");
            commit(git);
            String ref = git.getRepository().getFullBranch();
            WindowsSourceTree tree = WindowsSourceTree.load();
            var scope = scope(root, true, true);

            git.getRepository().getConfig().setString("core", null, "autocrlf", "input");
            git.getRepository().getConfig().save();
            assertTrue(assertThrows(IOException.class, () -> RepositoryWorkTreeSnapshot.capture(tree, scope, ref))
                .getMessage().contains("normalization"));
            git.getRepository().getConfig().setString("core", null, "autocrlf", "false");
            git.getRepository().getConfig().save();

            var unstable = assertThrows(IOException.class, () -> RepositoryWorkTreeSnapshot.capture(tree, scope, ref, captured -> {
                assertThrows(IOException.class, () -> Files.move(root.resolve("project"), root.resolve("replaced")));
                write(root, "ci.yml", "new");
                return captured;
            }));
            assertTrue(unstable.getMessage().contains("namespace changed"));

            Files.write(root.resolve("large.bsl"), new byte[ProjectSourceManifest.MAX_FILE_BYTES + 1]);
            assertTrue(assertThrows(IOException.class, () -> RepositoryWorkTreeSnapshot.capture(tree, scope, ref))
                .getMessage().contains("size limit"));
        }
    }

    @Test
    public void pinsDecisionDocumentsEvenWhenNoneAreSelectedForCommit() throws Exception
    {
        Path root = temp.newFolder().toPath();
        try (Git git = init(root))
        {
            Path change = Files.createDirectories(root.resolve("openspec/changes/feature"));
            String ref = git.getRepository().getFullBranch();
            var query = new ChangeArtifacts.Query("repo", "Project", ref, "feature", null);
            List<BuildReview.DecisionInput> documents = new java.util.ArrayList<>();
            for (var key : List.of(new ChangeArtifacts.Key("proposal", null), new ChangeArtifacts.Key("design", null),
                new ChangeArtifacts.Key("tasks", null), new ChangeArtifacts.Key("iterationLog", null),
                new ChangeArtifacts.Key("delta", "domain/feature")))
            {
                String contents = "Fixture rationale.\nApproved by fixture operator.\n";
                write(change, key.relative(), contents);
                var rev = ChangeArtifacts.revision(query, key, contents.getBytes(java.nio.charset.StandardCharsets.UTF_8));
                documents.add(new BuildReview.DecisionInput(key.kind(), key.itemId(), rev.revision(), null, null, null));
            }
            documents.add(new BuildReview.DecisionInput("designReview", null, null, "noTopLevelMetadata",
                "Fixture rationale.", "Approved by fixture operator."));
            documents.add(new BuildReview.DecisionInput("metadataReview", null, null, "metadataNotApplicable",
                "Fixture rationale.", null));
            documents.add(new BuildReview.DecisionInput("buildReview", null, null, "preExternalReview",
                "Fixture rationale.", null));
            commit(git);
            var tree = WindowsSourceTree.load();
            for (String omitted : List.of("iterationLog", "designReview", "delta"))
            {
                var narrowed = documents.stream().filter(input -> !omitted.equals(input.kind())).toList();
                var review = new BuildReview("repo", "feature", "Project", List.of(), List.of(), "step5", null, narrowed);
                try (var decisions = new BuildDecisionInputs(tree, git.getRepository(), ref, review))
                {
                    assertTrue(assertThrows(IOException.class, decisions::verify).getMessage().contains("Missing Step 5"));
                }
            }
            var review = new BuildReview("repo", "feature", "Project", List.of(), List.of(), "step5", null, documents);
            try (var decisions = new BuildDecisionInputs(tree, git.getRepository(), ref, review))
            {
                decisions.verify();
            }
            write(change, "iteration-log.md", "Approval withdrawn.\n");
            try (var decisions = new BuildDecisionInputs(tree, git.getRepository(), ref, review))
            {
                assertTrue(assertThrows(IOException.class, decisions::verify).getMessage().contains("changed"));
            }
        }
    }

    @Test
    public void inventoryAndContentUseSeparatePermissionsAndBoundCursors() throws Exception
    {
        Path root = temp.newFolder().toPath();
        try (Git git = init(root))
        {
            write(root, "deleted.txt", "deleted");
            write(root, "big.txt", "old input\n".repeat(9000));
            commit(git);
            Files.delete(root.resolve("deleted.txt"));
            String changed = "new input\n".repeat(9000);
            write(root, "big.txt", changed);
            for (int i = 0; i < ProjectVersionReader.PAGE_ROWS; i++)
            {
                write(root, "untracked-" + i, "new");
            }
            var both = scope(root, true, true);
            var manifest = RepositoryWorkTreeSnapshot.capture(WindowsSourceTree.load(), both,
                git.getRepository().getFullBranch());
            var pages = new ProjectSnapshotPages();
            UUID id = UUID.randomUUID();
            var inventory = scope(root, true, false);
            var content = scope(root, false, true);

            var list = read(pages, manifest, inventory, id, "disk", "manifest", null, null);
            assertEquals(ProjectVersionReader.PAGE_ROWS, list.getAsJsonArray("entries").size());
            assertFalse(list.get("complete").getAsBoolean());
            assertFalse(list.toString().contains("patch"));
            String inventoryCursor = list.get("nextCursor").getAsString();
            assertThrows(IOException.class, () -> read(pages, manifest, content, id, "disk", "manifest", null, inventoryCursor));
            assertThrows(IOException.class, () -> read(pages, manifest, inventory, id, "disk", "diff", "big.txt", null));
            assertThrows(IOException.class, () -> read(pages, manifest, inventory, id, "disk", "content", "big.txt", null));
            assertTrue(read(pages, manifest, inventory, id, "disk", "manifest", null, inventoryCursor)
                .get("complete").getAsBoolean());

            var patch = read(pages, manifest, both, id, "disk", "diff", "big.txt", null);
            assertFalse(patch.get("patchComplete").getAsBoolean());
            assertFalse(read(pages, manifest, content, id, "disk", "content", "deleted.txt", null)
                .get("present").getAsBoolean());
            assertThrows(IOException.class, () -> read(pages, manifest, content, id, "disk", "content", "big.txt", inventoryCursor));

            var output = new ByteArrayOutputStream();
            String cursor = null;
            do
            {
                var page = read(pages, manifest, content, id, "disk", "content", "big.txt", cursor);
                assertEquals(page, read(pages, manifest, content, id, "disk", "content", "big.txt", cursor));
                assertEquals(output.size(), page.get("byteOffset").getAsInt());
                byte[] expected = changed.getBytes(java.nio.charset.StandardCharsets.UTF_8);
                assertEquals(expected.length, page.get("bytes").getAsInt());
                assertEquals(ProjectSourceManifest.contentIdOf(expected), page.get("contentId").getAsString());
                output.writeBytes(Base64.getDecoder().decode(page.get("base64").getAsString()));
                cursor = page.has("nextCursor") ? page.get("nextCursor").getAsString() : null;
            }
            while (cursor != null);
            assertArrayEquals(changed.getBytes(java.nio.charset.StandardCharsets.UTF_8), output.toByteArray());
            assertNotEquals(RepositorySnapshotReader.gateId(id, manifest),
                RepositorySnapshotReader.gateId(UUID.randomUUID(), manifest));

            var selection = new ProjectCommitPlan.Selection(root, manifest.ref(), ObjectId.fromString(manifest.parentSha()),
                ProjectSnapshotCapture.ModelStatus.UNKNOWN, List.of(), Map.of());
            var request = new BuildReview("repo", "change", "Project", List.of(), List.of(),
                "step5", RepositorySnapshotReader.gateId(id, manifest), List.of());
            assertTrue(assertThrows(IOException.class, () -> request.requireGate(id, null, selection))
                .getMessage().contains("full repository gate"));
            assertThrows(IOException.class, () -> request.requireGate(UUID.randomUUID(), manifest, selection));
            request.requireGate(id, manifest, selection);
        }
    }

    private static JsonObject read(ProjectSnapshotPages pages, RepositoryWorkTreeSnapshot.Manifest manifest,
        ReviewScope scope, UUID id, String side, String view, String file, String cursor) throws IOException
    {
        Query query = new Query(scope.repoId(), "Project", id, side, "repository", view, file, null, cursor);
        return JsonParser.parseString(RepositorySnapshotReader.read(pages, query, manifest, scope).toJson()).getAsJsonObject();
    }

    private static Git init(Path root) throws Exception
    {
        Git git = Git.init().setDirectory(root.toFile()).setInitialBranch("review").call();
        var config = git.getRepository().getConfig();
        config.setString("core", null, "autocrlf", "false");
        config.setBoolean("core", null, "filemode", false);
        config.setBoolean("core", null, "ignorecase", true);
        config.save();
        return git;
    }

    private static ReviewScope scope(Path root, boolean inventory, boolean content)
    {
        return new ReviewScope("repo", root.toString(), Set.of("refs/heads/review"), Set.of(), Map.of(), Set.of(),
            inventory, content);
    }

    private static void write(Path root, String path, String content) throws IOException
    {
        Path file = root.resolve(path);
        Files.createDirectories(file.getParent());
        Files.writeString(file, content);
    }

    private static void commit(Git git) throws Exception
    {
        git.add().addFilepattern(".").call();
        git.commit().setMessage("baseline").setAuthor("Fixture", "fixture@example.invalid")
            .setCommitter("Fixture", "fixture@example.invalid").call();
    }

    private static String nativeGit(Path root, String... args) throws Exception
    {
        var command = new java.util.ArrayList<>(List.of("git"));
        command.addAll(List.of(args));
        var process = new ProcessBuilder(command).directory(root.toFile()).redirectErrorStream(true).start();
        String output = new String(process.getInputStream().readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
        assertEquals(output, 0, process.waitFor());
        return output;
    }

    private static void assertSides(Entry entry, String head, String index, String disk)
    {
        assertEquals(head, text(entry.head()));
        assertEquals(index, text(entry.index()));
        assertEquals(disk, text(entry.disk()));
    }

    private static String text(Side side)
    {
        return side == null ? null : new String(side.content().bytes(), java.nio.charset.StandardCharsets.UTF_8);
    }
}
