/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils.snapshot;

import static org.junit.Assert.*;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;
import org.eclipse.jgit.storage.file.FileRepositoryBuilder;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

public class ProjectReviewHistoryTest
{
    @Rule public TemporaryFolder fixture = new TemporaryFolder();

    private String git(String... args) throws Exception
    {
        return gitExpecting(0, args);
    }

    private String gitExpecting(int exit, String... args) throws Exception
    {
        var cmd = new ArrayList<>(List.of("git", "-c", "user.name=Fixture", "-c", "user.email=test@example.invalid",
            "-c", "commit.gpgSign=false", "-c", "core.hooksPath=unused-hooks"));
        cmd.addAll(List.of(args));
        var process = new ProcessBuilder(cmd).directory(fixture.getRoot()).redirectErrorStream(true).start();
        String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8).trim();
        assertEquals(output, exit, process.waitFor());
        return output;
    }

    private String commit(String subject) throws Exception
    {
        git("commit", "--allow-empty", "-m", subject);
        return git("rev-parse", "HEAD");
    }

    private JsonObject result() throws Exception
    {
        try (var repo = new FileRepositoryBuilder().setGitDir(fixture.getRoot().toPath().resolve(".git").toFile()).build())
        {
            return JsonParser.parseString(ProjectReviewHistory.resolve(repo, "refs/heads/main", "fix-rate", null)
                .toJson()).getAsJsonObject();
        }
    }

    @Test
    public void classifiesDesignAgainstFirstBuildOnBothSidesOfAMerge() throws Exception
    {
        git("init", "-b", "main");
        commit("initial");
        git("branch", "side");
        String early = commit("design fix-rate");
        commit("ordinary before build");
        String first = commit("dev-build fix-rate");
        git("switch", "side");
        var root = fixture.getRoot().toPath();
        Files.writeString(root.resolve("side-design.md"), "changed on the side branch");
        git("add", "side-design.md");
        String side = commit("design fix-rate");
        git("switch", "main");
        git("merge", "--no-ff", "-m", "integrate design", "side");
        commit("ordinary after merge");
        String late = commit("design fix-rate");
        var review = result();
        var expected = java.util.Map.of(early, "ancestor", side, "incomparable", late, "descendant");
        var relations = review.getAsJsonArray("designRelations");
        assertEquals(expected.size(), relations.size());
        for (var item : relations)
        {
            var relation = item.getAsJsonObject();
            String design = relation.get("designSha").getAsString();
            String kind = expected.get(design);
            assertEquals(kind, relation.get("relation").getAsString());
            assertEquals(first, relation.get("firstBuildSha").getAsString());
            String parent = relation.getAsJsonArray("designParents").get(0).getAsString();
            assertEquals(git("rev-parse", design + "^"), parent);
            gitExpecting("ancestor".equals(kind) ? 0 : 1, "merge-base", "--is-ancestor", design, first);
            gitExpecting("descendant".equals(kind) ? 0 : 1, "merge-base", "--is-ancestor", first, design);
            if (design.equals(side))
            {
                assertEquals("side-design.md", git("diff", "--name-only", parent, design));
            }
        }
    }

    @Test
    public void rangeIncludesMergeButBuildDeltasUseTheirOwnParents() throws Exception
    {
        git("init", "-b", "main");
        String base = commit("[T] dev-build fix-rate-other");
        git("branch", "upstream");
        String first = commit("T: dev-build fix-rate");
        git("checkout", "upstream");
        commit("upstream");
        git("checkout", "main");
        git("merge", "--no-ff", "-m", "integrate", "upstream");
        String last = commit("[T] dev-build fix-rate");
        String head = commit("[T] design fix-rate");
        var review = result();
        assertTrue(review.get("complete").getAsBoolean());
        assertEquals(head, review.get("observedHead").getAsString());
        assertEquals(base, review.get("baseSha").getAsString());
        assertEquals(last, review.get("finalSha").getAsString());
        var deltas = review.getAsJsonArray("buildDeltas");
        assertEquals(2, deltas.size());
        for (int i = 0; i < 2; i++)
        {
            String build = i == 0 ? first : last;
            assertEquals(build, deltas.get(i).getAsJsonObject().get("toSha").getAsString());
            assertEquals(git("rev-parse", build + "^"), deltas.get(i).getAsJsonObject().get("fromSha").getAsString());
        }
        var phases = review.getAsJsonArray("phases");
        assertEquals(3, phases.size());
        assertEquals("design", phases.get(0).getAsJsonObject().get("phase").getAsString());
        assertEquals(git("rev-parse", head + "^{tree}"), phases.get(0).getAsJsonObject().get("treeId").getAsString());
    }

    @Test
    public void designFormsAfterBuildMatchOnlyTheRequestedChange() throws Exception
    {
        git("init", "-b", "main");
        commit("initial");
        String build = commit("dev-build fix-rate");
        var expected = new ArrayList<String>();
        expected.add(build);
        for (String prefix : List.of("", "[T] ", "T: "))
        {
            for (String suffix : List.of("", ": committee approved"))
            {
                expected.add(commit(prefix + "design fix-rate" + suffix));
            }
        }
        commit("design fix-rate-other: committee approved");
        commit("dev-build fix-rate: committee approved");
        var review = result();
        assertTrue(review.get("complete").getAsBoolean());
        assertEquals(build, review.get("finalSha").getAsString());
        var phases = review.getAsJsonArray("phases");
        assertEquals(expected.size(), phases.size());
        for (int i = 0; i < phases.size(); i++)
        {
            var phase = phases.get(i).getAsJsonObject();
            assertEquals(expected.get(expected.size() - 1 - i), phase.get("sha").getAsString());
            assertEquals(i == phases.size() - 1 ? "dev-build" : "design", phase.get("phase").getAsString());
        }
    }

    @Test
    public void readsRenameDeletionAndCallerOnlyFromTheRequestedGitTrees() throws Exception
    {
        var root = fixture.getRoot().toPath();
        var dir = Files.createDirectories(root.resolve("src"));
        git("init", "-b", "main");
        for (String file : List.of("Old.mdo", "Delete.bsl", "Caller.bsl"))
        {
            Files.writeString(dir.resolve(file), "unchanged " + file);
        }
        git("add", "src");
        String base = commit("base");
        git("mv", "src/Old.mdo", "src/New.mdo");
        git("rm", "src/Delete.bsl");
        String sha = commit("[T] dev-build fix-rate");
        Files.writeString(dir.resolve("Caller.bsl"), "changed in live tree");
        var grant = new SnapshotSourcePolicy.Grant("Base", root.toString(), java.util.Set.of("mdo", "bsl"));
        var scope = new SnapshotSourcePolicy.ScopedProject(org.mockito.Mockito.mock(
            org.eclipse.core.resources.IProject.class, org.mockito.Mockito.RETURNS_DEEP_STUBS), grant, root);
        try (var repo = new FileRepositoryBuilder().setGitDir(root.resolve(".git").toFile()).build();
            var walk = new org.eclipse.jgit.revwalk.RevWalk(repo))
        {
            var tree = ProjectCommitVersion.readTrees(repo, scope, "refs/heads/main", walk.parseCommit(repo.resolve(sha)),
                walk.parseCommit(repo.resolve(base)));
            var entries = tree.entries().stream().collect(java.util.stream.Collectors.toMap(
                ProjectSourceManifest.Entry::path, java.util.function.Function.identity()));
            assertNull(entries.get("src/Old.mdo").disk());
            assertNull(entries.get("src/Delete.bsl").disk());
            assertNull(entries.get("src/New.mdo").head());
            assertArrayEquals(entries.get("src/Old.mdo").head().bytes(), entries.get("src/New.mdo").disk().bytes());
            assertEquals(git("show", sha + ":src/Caller.bsl"),
                new String(entries.get("src/Caller.bsl").disk().bytes(), StandardCharsets.UTF_8));
        }
    }

    @Test
    public void perCommitEvidenceMatchesGitAcrossDesignMoveMergeAndRepair() throws Exception
    {
        git("init", "-b", "main");
        var root = fixture.getRoot().toPath();
        String original = "openspec/changes/fix-rate/design.md";
        Files.createDirectories(root.resolve(original).getParent());
        Files.writeString(root.resolve(original), "design");
        git("add", ".");
        String initial = commit("initial");
        git("branch", "upstream");
        git("mv", original, "outside.md");
        String design = commit("design fix-rate: committee approved");
        Files.writeString(root.resolve(".gitlab-ci.yml"), "test job");
        Files.writeString(root.resolve("module.bsl"), "// NOSONAR");
        git("add", ".");
        String first = commit("dev-build fix-rate");
        git("checkout", "upstream");
        Files.writeString(root.resolve("upstream-ci.yml"), "independent");
        git("add", ".");
        commit("upstream");
        git("checkout", "main");
        git("merge", "--no-ff", "-m", "merge upstream", "upstream");
        String merged = git("rev-parse", "HEAD");
        Files.writeString(root.resolve("module.bsl"), "// repaired");
        git("add", ".");
        String finalBuild = commit("dev-build fix-rate");
        try (var repo = new FileRepositoryBuilder().setGitDir(root.resolve(".git").toFile()).build();
            var walk = new org.eclipse.jgit.revwalk.RevWalk(repo))
        {
            var pages = new ProjectSnapshotPages();
            String branch = "refs/heads/main";
            var grant = new ReviewScope("app", root.toString(), java.util.Set.of(branch), java.util.Set.of(),
                java.util.Map.of(), java.util.Set.of(), true, true);
            for (var pair : List.of(List.of(initial, design), List.of(design, first), List.of(merged, finalBuild)))
            {
                var from = walk.parseCommit(repo.resolve(pair.get(0)));
                var to = walk.parseCommit(repo.resolve(pair.get(1)));
                var q = new ProjectVersionReader.Query("app","Base",null,"commit","repository","diff",
                    null,null,null,to.name(),from.name(),branch);
                var page = JsonParser.parseString(RepositoryVersionReader.read(pages, q, repo, grant, to, from, "").toJson())
                    .getAsJsonObject();
                assertTrue(page.get("complete").getAsBoolean());
                var paths = new java.util.TreeSet<String>();
                for (var row : page.getAsJsonArray("entries"))
                {
                    for (String key : List.of("oldPath","newPath"))
                    {
                        var path = row.getAsJsonObject().get(key);
                        if (path != null && !path.isJsonNull()) { paths.add(path.getAsString()); }
                    }
                }
                assertEquals(git("diff", "--no-renames", "--name-only", from.name(), to.name()).lines()
                    .collect(java.util.stream.Collectors.toSet()), paths);
                assertFalse(paths.contains("upstream-ci.yml"));
            }
            for (String sha : List.of(first, finalBuild))
            {
                var q = new ProjectVersionReader.Query("app","Base",null,"commit","repository","content",
                    "module.bsl",null,null,sha,null,branch);
                var page = JsonParser.parseString(RepositoryVersionReader.read(pages,q,repo,grant,
                    walk.parseCommit(repo.resolve(sha)),null,"").toJson()).getAsJsonObject();
                assertEquals(git("show",sha + ":module.bsl"), new String(java.util.Base64.getDecoder()
                    .decode(page.get("base64").getAsString()), StandardCharsets.UTF_8));
            }
        }
    }

    @Test
    public void repositoryInventoryPagesAreScopedAndContentRequiresItsOwnGrant() throws Exception
    {
        git("init", "-b", "main");
        String base = commit("initial");
        var root = fixture.getRoot().toPath();
        for (int i = 0; i <= ProjectVersionReader.PAGE_ROWS; i++)
        {
            Files.writeString(root.resolve("path-" + i), "marker");
        }
        git("add", ".");
        String target = commit("dev-build fix-rate");
        var pages = new ProjectSnapshotPages();
        try (var repo = new FileRepositoryBuilder().setGitDir(root.resolve(".git").toFile()).build();
            var walk = new org.eclipse.jgit.revwalk.RevWalk(repo))
        {
            var from = walk.parseCommit(repo.resolve(base));
            var to = walk.parseCommit(repo.resolve(target));
            String branch = "refs/heads/main";
            var denied = new ReviewScope("app", root.toString(), java.util.Set.of(branch));
            var scope = new ReviewScope("app", root.toString(), java.util.Set.of(branch), java.util.Set.of(),
                java.util.Map.of(), java.util.Set.of(), true, false);
            var query = new ProjectVersionReader.Query("app","Base",null,"commit","repository","diff",
                null,null,null,target,base,branch);
            var page = JsonParser.parseString(RepositoryVersionReader.read(pages, query, repo, scope, to, from, "one")
                .toJson()).getAsJsonObject();
            assertFalse(page.get("complete").getAsBoolean());
            assertEquals(ProjectVersionReader.PAGE_ROWS, page.getAsJsonArray("entries").size());
            var next = new ProjectVersionReader.Query("app","Base",null,"commit","repository","diff",
                null,null,page.get("nextCursor").getAsString(),target,base,branch);
            var last = JsonParser.parseString(RepositoryVersionReader.read(pages, next, repo, scope, to, from, "one")
                .toJson()).getAsJsonObject();
            assertTrue(last.get("complete").getAsBoolean());
            assertEquals(1, last.getAsJsonArray("entries").size());
            assertThrows(java.io.IOException.class, () -> RepositoryVersionReader.read(pages, next, repo, scope, to, from, "two"));
            var revoked = RepositoryVersionReader.read(pages, next, repo, denied, to, from, "two").toJson();
            assertTrue(revoked.contains("scope_unavailable"));
            assertFalse(revoked.contains("path-"));
            var file = new ProjectVersionReader.Query("app","Base",null,"commit","repository","content",
                "path-0",null,null,target,null,branch);
            assertTrue(RepositoryVersionReader.read(pages, file, repo, scope, to, null, "one").toJson().contains("scope_unavailable"));
        }
    }

    @Test
    public void indexesLongHistoryInSlicesAndSeparatesMovingRefs() throws Exception
    {
        git("init", "-b", "main");
        String initial = commit("initial");
        String branch = "refs/heads/main";
        try (var repo = new FileRepositoryBuilder().setGitDir(fixture.getRoot().toPath().resolve(".git").toFile()).build();
            var inserter = repo.newObjectInserter())
        {
            var builder = new org.eclipse.jgit.lib.CommitBuilder();
            builder.setTreeId(repo.resolve("HEAD^{tree}"));
            var author = new org.eclipse.jgit.lib.PersonIdent("fixture", "fixture@example.invalid");
            builder.setAuthor(author);
            builder.setCommitter(author);
            builder.setMessage("older history");
            var tip = repo.resolve("HEAD");
            for (int i = 0; i <= ProjectReviewHistory.MAX_COMMITS; i++)
            {
                builder.setParentId(tip);
                tip = inserter.insert(builder);
            }
            inserter.flush();
            git("update-ref", branch, tip.name(), initial);
            String base = commit("design fix-rate");
            commit("dev-build fix-rate");
            String last = commit("dev-build fix-rate");
            var partial = result();
            assertEquals("index_in_progress", partial.get("reason").getAsString());
            git("update-ref", branch, initial, last);
            assertEquals("build_missing", result().get("reason").getAsString());
            git("update-ref", branch, last, initial);
            for (int i = 0; i < 10 && !partial.get("complete").getAsBoolean(); i++)
            {
                partial = result();
            }
            assertTrue(partial.toString(), partial.get("complete").getAsBoolean());
            assertEquals(base, partial.get("baseSha").getAsString());
            assertEquals(2, partial.getAsJsonArray("buildDeltas").size());
            var mismatch = ProjectReviewHistory.resolve(repo, branch, "fix-rate", initial);
            assertEquals("expected_final_mismatch", JsonParser.parseString(mismatch.toJson())
                .getAsJsonObject().get("reason").getAsString());
        }
        Files.writeString(fixture.getRoot().toPath().resolve(".git/shallow"), initial + "\n");
        assertEquals("shallow_history", result().get("reason").getAsString());
    }

    @Test
    public void incomparableBuildsDoNotGetABase() throws Exception
    {
        git("init", "-b", "main");
        commit("initial");
        git("branch", "other");
        commit("[T] dev-build fix-rate");
        git("checkout", "other");
        commit("T: dev-build fix-rate");
        git("checkout", "main");
        git("merge", "--no-ff", "-m", "merge", "other");
        var result = result();
        assertFalse(result.get("complete").getAsBoolean());
        assertEquals("ambiguous_build_history", result.get("reason").getAsString());
        assertFalse(result.has("baseSha"));
    }

    @Test public void revokingChangeReadRetainsBranchButDeniesHistory() throws Exception
    {
        git("init","-b","main");
        git("commit","--allow-empty","-m","[RV] design known");
        String branch = "refs/heads/main";
        var allowed = new ReviewScope("app",fixture.getRoot().toString(),java.util.Set.of(branch),java.util.Set.of(),
            java.util.Map.of("known",java.util.Set.of("read")));
        var revoked = new ReviewScope("app",fixture.getRoot().toString(),java.util.Set.of(branch));
        try (var repo = new FileRepositoryBuilder().setGitDir(fixture.getRoot().toPath().resolve(".git").toFile()).build())
        {
            ProjectReviewHistory.resolve(repo,allowed,branch,"known",null);
            assertThrows(java.io.IOException.class, () -> ProjectReviewHistory.resolve(repo,revoked,branch,"known",null));
            assertThrows(java.io.IOException.class, () -> ProjectReviewHistory.resolve(repo,allowed,branch,"other",null));
        }
    }

}
