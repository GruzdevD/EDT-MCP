package com.ditrix.edt.mcp.server.utils.snapshot;

import static org.junit.Assert.*;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.eclipse.jgit.api.Git;
import org.eclipse.jgit.lib.PersonIdent;
import org.junit.Assume;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import com.google.gson.JsonParser;

public class OpenSpecContextTest
{
    @Rule public TemporaryFolder fixture = new TemporaryFolder();
    @Test public void discoveryFiltersChangesAndReadsActualOpenSpecStatus() throws Exception
    {
        Assume.assumeTrue(System.getProperty("os.name").startsWith("Windows"));
        String cli = System.getProperty("edt.mcp.openspec.executable");
        Assume.assumeTrue(cli != null && Files.isRegularFile(Path.of(cli)));
        Path root = fixture.newFolder().toPath();
        try (var git = Git.init().setInitialBranch("main").setDirectory(root.toFile()).call())
        {
            String branch = "refs/heads/main";
            var who = new PersonIdent("Test","test@example.invalid");
            git.commit().setSign(false).setAllowEmpty(true).setAuthor(who).setCommitter(who).setMessage("base").call();
            var grant = new ReviewScope("repo",root.toString(),Set.of(branch),Set.of(),Map.of("demo",Set.of("read")));
            var specs = Files.createDirectories(root.resolve("openspec/specs/example"));
            Files.writeString(specs.resolve("spec.md"),"ordinary base spec");
            Files.writeString(root.resolve("openspec/config.yaml"),"schema: spec-driven\n");
            for (String name : List.of("demo","hidden","archive/2026-12-01-demo"))
            {
                Path dir = Files.createDirectories(root.resolve("openspec/changes").resolve(name));
                Files.writeString(dir.resolve(".openspec.yaml"),"schema: spec-driven\n");
                Files.writeString(dir.resolve("proposal.md"),"# Demo");
            }
            var inputs = OpenSpecContext.capture(git.getRepository(),grant,null);
            assertTrue(inputs.containsKey("changes/archive/2026-12-01-demo/proposal.md"));
            assertFalse(inputs.containsKey("changes/hidden/proposal.md"));
            var q = new OpenSpecContext.Query("repo","Base",branch,"read",null,"specs/example/spec.md",null,null);
            assertTrue(OpenSpecContext.inspect(git.getRepository(),grant,q).toJson().contains("base64"));
            for (String view : List.of("status","instructions","validate"))
            {
                q = new OpenSpecContext.Query("repo","Base",branch,view,"demo",null,"proposal",null);
                var result = JsonParser.parseString(OpenSpecContext.inspect(git.getRepository(),grant,q).toJson()).getAsJsonObject();
                assertTrue(result.get("data").isJsonObject());
                if (!view.equals("validate")) { assertEquals(0,result.get("exitCode").getAsInt()); }
            }
            assertThrows(java.io.IOException.class,() -> OpenSpecContext.capture(git.getRepository(),grant,"hidden"));
        }
    }
}
