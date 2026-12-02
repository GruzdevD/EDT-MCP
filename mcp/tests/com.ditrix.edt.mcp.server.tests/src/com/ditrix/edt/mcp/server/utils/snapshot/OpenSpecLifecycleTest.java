package com.ditrix.edt.mcp.server.utils.snapshot;

import static org.junit.Assert.*;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.eclipse.jgit.api.Git;
import org.eclipse.jgit.lib.PersonIdent;
import org.junit.Assume;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

public class OpenSpecLifecycleTest
{
    @Rule public TemporaryFolder fixture = new TemporaryFolder();
    @Test public void onlyLivePreviewsConsumeQuota() throws Exception
    {
        Path plans = fixture.newFolder("plans").toPath();
        try (var journal = ProjectCommitJournal.open(fixture.newFolder("journal-quota").toPath(),java.time.Clock.systemUTC()))
        {
            for (int n=0; n<128; n++)
            {
                Path expired = Files.createFile(plans.resolve(UUID.randomUUID() + ".preview"));
                Files.setLastModifiedTime(expired,java.nio.file.attribute.FileTime.fromMillis(System.currentTimeMillis()-310000));
                Files.createFile(plans.resolve(UUID.randomUUID() + ".done"));
            }
            Path recovering = Files.createFile(plans.resolve(UUID.randomUUID() + ".confirm"));
            Files.setLastModifiedTime(recovering,java.nio.file.attribute.FileTime.fromMillis(0));
            OpenSpecLifecycle.prune(plans,journal);
            assertTrue(Files.exists(recovering));
            for (int n=0; n<128; n++) { Files.createFile(plans.resolve(UUID.randomUUID()+".preview")); }
            assertThrows(java.io.IOException.class,() -> OpenSpecLifecycle.prune(plans,journal));
        }
    }
    @Test public void derivesTicketExactlyLikeTheHarness()
    {
        for (String b : List.of("bugfix/ABC-123","hotfix/ABC-123-extra","feature-ABC-123","chore/ABC-123","ABC-123/topic"))
        { assertEquals("[ABC-123] ",OpenSpecLifecycle.ticketPrefix(b)); }
        assertEquals("",OpenSpecLifecycle.ticketPrefix("feature/cleanup"));
    }
    @Test public void prefixActionsApplyOnlyToServerCreatedChanges() throws Exception
    {
        Assume.assumeTrue(System.getProperty("os.name").startsWith("Windows"));
        String cli = System.getProperty("edt.mcp.openspec.executable");
        Assume.assumeTrue(cli != null && Files.isRegularFile(Path.of(cli)));
        Path root = fixture.newFolder("prefix-repo").toPath();
        try (var git = Git.init().setInitialBranch("main").setDirectory(root.toFile()).call())
        {
            Files.createDirectories(root.resolve("openspec/changes/auto-existing"));
            var config = Map.of("review",Map.of("repoId","app","branches",List.of("refs/heads/main"),"workTree",root.toString(),
                "changes",Map.of("auto-explicit",List.of("read")),"changePrefixes",Map.of("auto-",List.of("create","read","write"))));
            var scope = ReviewScope.configured(com.google.gson.JsonParser.parseString(
                com.ditrix.edt.mcp.server.protocol.GsonProvider.toJson(config)).getAsJsonObject());
            assertFalse(scope.allows("refs/heads/main","auto-existing","read"));
            assertFalse(scope.allows("refs/heads/main","auto-explicit","create"));
            assertFalse(scope.allows("refs/heads/main","outside","create"));
            assertTrue(scope.allows("refs/heads/main","auto-new","create"));
            assertFalse(scope.allows("refs/heads/main","auto-new","write"));
            assertTrue(OpenSpecScaffold.create(git.getRepository(),scope,"auto-new",UUID.randomUUID(),"owner")
                .toJson().contains("\"created\""));
            assertTrue(scope.allows("refs/heads/main","auto-new","write"));
            assertFalse(scope.allows("refs/heads/other","auto-new","write"));
            assertFalse(scope.allows("refs/heads/main","auto-new","archive"));
        }
    }
    @Test public void exactDesignAndArchiveIncludeTwoSpecsAndPreserveForeignIndex() throws Exception
    {
        Assume.assumeTrue(System.getProperty("os.name").startsWith("Windows"));
        String cli = System.getProperty("edt.mcp.openspec.executable");
        Assume.assumeTrue(cli != null && Files.isRegularFile(Path.of(cli)));
        Path root = fixture.newFolder("repo").toPath();
        var tree = WindowsSourceTree.load();
        var branch = "refs/heads/main";
        var query = new ChangeArtifacts.Query("app","Base",branch,"demo",null);
        var review = new ReviewScope("app",root.toString(),Set.of(branch),Set.of(),Map.of("demo",Set.of("read","include","archive","create")));
        var grant = new SnapshotSourcePolicy.Grant("Base",root.toString(),Set.of("bsl"),false,Set.of(branch),true,review);
        try (var git = Git.init().setInitialBranch("main").setDirectory(root.toFile()).call())
        {
            var repo = git.getRepository();
            var config = repo.getConfig();
            config.setString("user",null,"name","Test"); config.setString("user",null,"email","test@example.invalid");
            config.save();
            Files.createDirectories(root.resolve("openspec/changes"));
            Files.writeString(root.resolve("openspec/config.yaml"),"schema: spec-driven\n");
            git.add().addFilepattern(".").call();
            git.commit().setSign(false).setMessage("base").call();
            UUID request = UUID.randomUUID();
            assertTrue(OpenSpecScaffold.create(repo,review,"demo",request,"owner").toJson().contains("\"created\""));
            assertTrue(OpenSpecScaffold.create(repo,review,"demo",request,"owner").toJson().contains("\"created\""));
            assertTrue(OpenSpecScaffold.create(repo,review,"demo",UUID.randomUUID(),"owner").toJson().contains("name_conflict"));
            Path change = root.resolve("openspec/changes/demo");
            Files.writeString(change.resolve("proposal.md"),"## Why\nImprove remote use.\n## What Changes\nAdd capabilities.\n## Impact\nEDT\n");
            Files.writeString(change.resolve("tasks.md"),"## 1. Test\n- [x] 1.1 Finish\n");
            Files.writeString(change.resolve("design.md"),"## Decisions\nUse remote.\n");
            String logText = "Approved committee document: https://docs.example.invalid/spaces/test/pages/1\n";
            Files.writeString(change.resolve("iteration-log.md"),logText);
            for (String cap : List.of("one","two"))
            {
                Path dir = Files.createDirectories(change.resolve("specs").resolve(cap));
                Files.writeString(dir.resolve("spec.md"),"## Purpose\nThe remote consumer can review and confirm this capability using verified immutable versions.\n\n## ADDED Requirements\n\n### Requirement: Remote " + cap
                    + "\nThe system SHALL preserve the confirmed version.\n\n#### Scenario: Read the version\n- **WHEN** a client reads it\n- **THEN** the confirmed version is returned.\n");
            }
            assertEquals("design-visual.md",new ChangeArtifacts.Key("designVisual",null).relative());
            assertEquals("explore-summary.md",new ChangeArtifacts.Key("exploreSummary",null).relative());
            Files.writeString(root.resolve(".gitignore"),"openspec/.autopilot/\n");
            String rawName = "metadata-raw-one.json";
            byte[] raw = "{}".getBytes(java.nio.charset.StandardCharsets.UTF_8);
            Files.write(change.resolve(rawName),raw);
            git.add().addFilepattern("openspec/changes/demo/" + rawName).call();
            String digest = ProjectSourceManifest.contentIdOf(raw);
            if (System.getProperty("edt.mcp.git.executable") == null)
            { System.setProperty("edt.mcp.git.executable","C:/Program Files/Git/cmd/git.exe"); }
            for (int retry = 0; retry < 2; retry++)
            {
                var moved = ProjectSourceManifest.withCommitRepository(tree,root,(repository,release) ->
                    OpenSpecEvidence.move(repository,"demo",rawName,digest,release));
                assertTrue(moved.toJson().contains("relocated"));
            }
            assertArrayEquals(raw,Files.readAllBytes(root.resolve("openspec/.autopilot/evidence/demo").resolve(rawName)));
            assertNull(repo.readDirCache().getEntry("openspec/changes/demo/" + rawName));
            Files.writeString(root.resolve("foreign.txt"),"staged");
            git.add().addFilepattern("foreign.txt").call();
            var before = OpenSpecContext.capture(repo,review,"demo");
            var design = OpenSpecLifecycle.prepare(query,"design",repo,grant,"owner");
            var designPlan = OpenSpecPhasePlan.plan(repo,grant,branch,design.message(),before,design.paths()).plan();
            var log = fixture.newFolder("journal").toPath();
            commit(tree,root,grant,designPlan,log);
            var archive = OpenSpecPhasePlan.archive(before,"demo");
            var prepared = OpenSpecLifecycle.prepare(query,"archive",repo,grant,"owner");
            String path = "specs/one/spec.md";
            var page = com.google.gson.JsonParser.parseString(OpenSpecLifecycle.readPreview(repo,prepared,path,0).toJson()).getAsJsonObject();
            assertArrayEquals(archive.next().get(path),java.util.Base64.getDecoder().decode(page.get("base64").getAsString()));
            assertThrows(java.io.IOException.class,() -> OpenSpecLifecycle.readPreview(repo,prepared,"../foreign.txt",0));
            Files.writeString(change.resolve("design.md"),"concurrent edit");
            assertThrows(java.io.IOException.class,() -> OpenSpecLifecycle.applyArchive(tree,repo,"demo",archive,"archive.receipt","owner"));
            assertTrue(Files.exists(change));
            Files.write(change.resolve("design.md"),before.get("changes/demo/design.md"));
            OpenSpecLifecycle.applyArchive(tree,repo,"demo",archive,"archive.receipt","owner");
            assertFalse(Files.exists(change));
            var after = OpenSpecContext.capture(repo,review,"demo");
            assertEquals(prepared.after(),OpenSpecPhasePlan.digest(after));
            var archivePlan = OpenSpecPhasePlan.plan(repo,grant,branch,prepared.message(),after,prepared.paths()).plan();
            UUID archiveId = UUID.randomUUID();
            Path saved = fixture.getRoot().toPath().resolve("archive-plan.json");
            Files.writeString(saved,com.ditrix.edt.mcp.server.protocol.GsonProvider.toJson(prepared));
            Path args = saved.resolveSibling("crash.args");
            Files.writeString(args,"-cp\n\"" + System.getProperty("java.class.path").replace('\\','/')
                + "\"\n" + getClass().getName() + "\n\"" + root.toString().replace('\\','/') + "\"\n\""
                + log.toString().replace('\\','/') + "\"\n\"" + saved.toString().replace('\\','/') + "\"\n" + archiveId);
            Process child = new ProcessBuilder(Path.of(System.getProperty("java.home"),"bin","java.exe").toString(),"@" + args)
                .redirectErrorStream(true).start();
            String output = new String(child.getInputStream().readAllBytes(),java.nio.charset.StandardCharsets.UTF_8);
            assertEquals(output,79,child.waitFor());
            assertEquals(prepared.parent(),repo.resolve("HEAD").name());
            for (String lock : List.of("HEAD.lock","index.lock","packed-refs.lock","refs/heads/main.lock"))
            { assertFalse(Files.exists(repo.getDirectory().toPath().resolve(lock))); }
            ProjectCommitExecution.Prepared committed;
            try (var recovery = ProjectCommitJournal.open(log,java.time.Clock.systemUTC()))
            {
                var receipt = recovery.find(archiveId,"owner");
                assertEquals(ProjectCommitJournal.Phase.PREPARED,receipt.phase());
                // Concurrent commits outside the selected paths require a new immutable parent and new consent.
                String foreignParent = git.commit().setOnly("openspec/config.yaml").setAllowEmpty(true).setSign(false)
                    .setMessage("Intervening operator commit").call().name();
                var updated = OpenSpecLifecycle.replanArchive(repo,grant,prepared,after,"archive.receipt","owner","owner-2");
                assertEquals(foreignParent,updated.parent());
                // Restore the fixture's original reference to test replay of the durable PREPARED SHA separately.
                var restore = repo.updateRef(branch);
                restore.setExpectedOldObjectId(org.eclipse.jgit.lib.ObjectId.fromString(foreignParent));
                restore.setNewObjectId(org.eclipse.jgit.lib.ObjectId.fromString(prepared.parent()));
                restore.setForceUpdate(true);
                assertEquals(org.eclipse.jgit.lib.RefUpdate.Result.FORCED,restore.update());
                committed = ProjectSourceManifest.withCommitRepository(tree,root,(repository,release) ->
                    PhaseCommitTransaction.commit(repository,archivePlan,release,tree,() -> {},
                        recovery.resume(archiveId,receipt),receipt.prepared()));
                assertEquals(receipt.prepared().commit(),committed.commit());
            }
            assertEquals(prepared.tree(),committed.tree());
            assertEquals(committed.commit(),repo.resolve("HEAD").name());
            assertEquals(committed.commit(),repo.getReflogReader(branch).getLastEntry().getNewId().name());
            assertEquals(Set.of("foreign.txt"),git.status().call().getAdded());
            for (String cap : List.of("one","two")) { assertNotNull(repo.resolve("HEAD:openspec/specs/" + cap + "/spec.md")); }
            String archivePath = "HEAD:openspec/changes/archive/" + prepared.destination() + "/";
            assertNull(repo.resolve(archivePath + rawName));
            byte[] committedLog = repo.open(repo.resolve(archivePath + "iteration-log.md")).getBytes();
            assertArrayEquals(logText.getBytes(java.nio.charset.StandardCharsets.UTF_8),committedLog);
            assertEquals(0,prepared.validation().change().exitCode());
            assertEquals(0,prepared.validation().specs().exitCode());
            assertTrue(OpenSpecScaffold.create(repo,review,"demo",request,"owner").toJson().contains("\"created\""));
            assertFalse(Files.exists(change));
        }
    }
    public static void main(String[] args) throws Exception
    {
        Path root = Path.of(args[0]);
        var preview = com.ditrix.edt.mcp.server.protocol.GsonProvider.fromJson(Files.readString(Path.of(args[2])),OpenSpecPhasePlan.Preview.class);
        var scope = new ReviewScope("app",root.toString(),Set.of(preview.branch()),Set.of(),Map.of("demo",Set.of("read")));
        var grant = new SnapshotSourcePolicy.Grant("Base",root.toString(),Set.of("bsl"),false,Set.of(preview.branch()),true,scope);
        var tree = WindowsSourceTree.load();
        try (var journal = ProjectCommitJournal.open(Path.of(args[1]),java.time.Clock.systemUTC()))
        {
            ProjectSourceManifest.withCommitRepository(tree,root,(repo,release) -> {
                var files = OpenSpecContext.capture(repo,scope,"demo");
                var plan = OpenSpecPhasePlan.plan(repo,grant,preview.branch(),preview.message(),files,preview.paths()).plan();
                var writer = journal.begin(UUID.fromString(args[3]),"owner",new ProjectCommitJournal.Scope(root.toString(),List.of(grant),List.of(grant)));
                return PhaseCommitTransaction.commit(repo,plan,release,tree,() -> Runtime.getRuntime().halt(79),writer,null);
            });
        }
    }

    private static ProjectCommitExecution.Prepared commit(WindowsSourceTree tree,Path root,SnapshotSourcePolicy.Grant grant,
        ProjectCommitPlan.Plan plan,Path directory) throws Exception
    {
        try (var journal = ProjectCommitJournal.open(directory,java.time.Clock.systemUTC()))
        {
            var recorder = journal.begin(UUID.randomUUID(),"owner",new ProjectCommitJournal.Scope(root.toString(),List.of(grant),List.of(grant)));
            return ProjectSourceManifest.withCommitRepository(tree,root,(repo,release) -> PhaseCommitTransaction.commit(repo,plan,
                release,tree,() -> {},recorder,null));
        }
    }
}
