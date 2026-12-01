package com.ditrix.edt.mcp.server.utils.snapshot;

import static org.junit.Assert.*;
import java.nio.file.Files;
import java.nio.file.Path;
import org.eclipse.jgit.api.Git;
import org.eclipse.jgit.lib.PersonIdent;
import org.junit.Assume;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import com.google.gson.JsonParser;

public class HarnessBootstrapTest
{
    @Rule public TemporaryFolder fixture = new TemporaryFolder();
    @Test public void repairsExactRootNegationAndReportsNestedConflictWithoutStaging() throws Exception
    {
        Assume.assumeTrue(System.getProperty("os.name").startsWith("Windows"));
        Path exe = Path.of(System.getProperty("edt.mcp.git.executable","C:/Program Files/Git/cmd/git.exe"));
        Assume.assumeTrue(Files.isRegularFile(exe));
        Path root = fixture.newFolder().toPath();
        try (var git = Git.init().setDirectory(root.toFile()).call())
        {
            var dir = Files.createDirectory(root.resolve("openspec"));
            Path cache = dir.resolve(".project-cache.json");
            Files.writeString(cache,"{}");
            git.add().addFilepattern("openspec/.project-cache.json").call();
            Path ignore = root.resolve(".gitignore");
            Files.writeString(ignore,"user-rule\r\nopenspec/.project-cache.json\r\n!openspec/.project-cache.json\r\n");
            var result = JsonParser.parseString(HarnessBootstrap.ignore(git.getRepository(),exe).toJson()).getAsJsonObject();
            assertEquals("ready",result.get("status").getAsString());
            assertTrue(result.get("trackedCache").getAsBoolean());
            String expected = "user-rule\r\nopenspec/.project-cache.json\r\nopenspec/.autopilot/\r\n";
            assertEquals(expected,Files.readString(ignore));
            Files.writeString(dir.resolve(".gitignore"),"!.project-cache.json\n");
            result = JsonParser.parseString(HarnessBootstrap.ignore(git.getRepository(),exe).toJson()).getAsJsonObject();
            assertEquals("FAIL",result.get("status").getAsString());
            assertEquals(expected,Files.readString(ignore));
            assertNull(git.getRepository().readDirCache().getEntry(".gitignore"));
        }
    }

    @Test public void comparesDivergedBranchesAndLeavesLocalRefsUntouched() throws Exception
    {
        var author = new PersonIdent("Fixture","fixture@example.invalid");
        var source = fixture.newFolder("source");
        try (var remote = Git.init().setInitialBranch("main").setDirectory(source).call())
        {
            remote.commit().setAuthor(author).setCommitter(author).setAllowEmpty(true).setSign(false).setMessage("base").call();
            String uri = source.toURI().toString();
            try (var local = Git.cloneRepository().setURI(uri).setDirectory(fixture.newFolder("local")).call())
            {
                var localHead = local.commit().setAuthor(author).setCommitter(author).setAllowEmpty(true).setSign(false).setMessage("ours").call();
                var other = remote.commit().setAuthor(author).setCommitter(author).setAllowEmpty(true).setSign(false).setMessage("theirs").call();
                var repo = local.getRepository();
                var tracking = repo.resolve("refs/remotes/origin/main");
                var result = JsonParser.parseString(HarnessBootstrap.compare(repo,"refs/heads/main","origin",uri).toJson()).getAsJsonObject();
                assertEquals("compared",result.get("status").getAsString());
                assertEquals(other.name(),result.get("remoteSha").getAsString());
                assertEquals(1,result.get("ahead").getAsInt());
                assertEquals(1,result.get("behind").getAsInt());
                assertEquals(localHead.name(),repo.resolve("HEAD").name());
                assertEquals(tracking,repo.resolve("refs/remotes/origin/main"));
            }
        }
    }
}
