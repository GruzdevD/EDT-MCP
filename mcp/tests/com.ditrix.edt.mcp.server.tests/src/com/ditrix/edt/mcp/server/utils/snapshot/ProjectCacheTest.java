package com.ditrix.edt.mcp.server.utils.snapshot;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertThrows;
import static org.junit.Assume.assumeTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.UUID;

import org.eclipse.jgit.api.Git;
import org.eclipse.jgit.lib.PersonIdent;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

public class ProjectCacheTest
{
    @Rule public TemporaryFolder fixture = new TemporaryFolder();

    @Test public void readsLegacyStringsAndBindsRevisionToTheSelectedKey() throws Exception
    {
        var prior = ProjectCache.current(request("absent"), bytes("{\"demo\":\"Base\"}"));
        var current = ProjectCache.current(request("absent"), bytes("{\"demo\":{\"edtProject\":\"Base\"},\"other\":\"Keep\"}"));
        assertEquals("Base", prior.value().get("edtProject").getAsString());
        assertEquals(prior.revision(), current.revision());
        assertThrows(IOException.class, () -> ProjectCache.validatePatch(request("absent"),
            object("{\"route\":{\"branch\":\"refs/heads/foreign\"}}")));
        assertThrows(IOException.class, () -> ProjectCache.validatePatch(request("absent"),
            object("{\"consumerConfigs\":[{\"name\":\"only one field\"}]}")));
        assertThrows(IOException.class, () -> ProjectCache.current(request("absent"),
            bytes("{\"demo\":{\"memo\":\"" + "A".repeat(ProjectCache.ENTRY_LIMIT) + "\"}}")));
        assertThrows(IOException.class, () -> ProjectCache.current(request("absent"),
            new byte[ProjectCache.FILE_LIMIT + 1]));
        assertThrows(IOException.class, () -> ProjectCache.current(request("absent"),
            new byte[] {(byte) 0xc3, (byte) 0x28}));
    }

    @Test public void updatesOnlyTheChosenEntryAndReplaysItsOriginalReceipt() throws Exception
    {
        assumeTrue(System.getProperty("os.name").startsWith("Windows"));
        String property = "edt.mcp.git.executable";
        String originalGit = System.getProperty(property);
        var lookup = new ProcessBuilder("where.exe", "git.exe").start();
        var path = new String(lookup.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        assertEquals(0, lookup.waitFor());
        System.setProperty(property, path.lines().findFirst().orElseThrow());
        var root = fixture.newFolder().toPath();
        try (var git = Git.init().setInitialBranch("main").setDirectory(root.toFile()).call())
        {
            var openspec = Files.createDirectories(root.resolve("openspec"));
            var cache = openspec.resolve(".project-cache.json");
            Files.writeString(root.resolve(".gitignore"), "/openspec/.project-cache.json\n");
            Files.writeString(openspec.resolve("config.yaml"), "schema: spec-driven\n");
            var who = new PersonIdent("Fixture", "fixture@example.invalid");
            git.add().addFilepattern(".").call();
            git.commit().setMessage("base").setAuthor(who).setCommitter(who).call();
            Files.writeString(cache, "{\"demo\":{\"edtProject\":\"Base\",\"private\":true,"
                + "\"confluence\":{\"note\":\"keep\"}},\"other\":\"Keep\"}");
            var repo = git.getRepository();
            var index = Files.readAllBytes(repo.getIndexFile().toPath());
            var original = ProjectCache.current(request("absent"), Files.readAllBytes(cache));
            UUID operation = UUID.randomUUID();
            JsonObject patch = object("""
                {"route":{"repoId":"app","branch":"refs/heads/main","projectName":"Base"},
                 "smokeSubsystem":{"added":"Subsystem.Smoke"},
                 "consumerConfigs":[{"name":"Consumer","edtProject":"Ext"}],
                 "contractPages":[{"system":"Billing","page":"42"}],
                 "confluence":{"spaceKey":"DEMO","rootId":"17"}}
                """);
            var update = request(original.revision());
            var first = object(WorktreeAdmission.run(repo, null,
                () -> ProjectCache.update(repo, update, operation, "owner", "first", patch)).toJson());
            assertEquals("updated", status(first));
            var secondClient = object(ProjectCache.read(repo, request("absent")).toJson());
            assertEquals(first.get("digest"), secondClient.get("digest"));
            assertEquals(first.get("revision"), secondClient.get("revision"));
            var entry = secondClient.getAsJsonObject("entry");
            assertEquals("17", entry.getAsJsonObject("confluence").get("rootId").getAsString());
            assertEquals("keep", entry.getAsJsonObject("confluence").get("note").getAsString());
            assertEquals("Subsystem.Smoke", entry.getAsJsonObject("smokeSubsystem").get("added").getAsString());
            assertEquals("Ext", entry.getAsJsonArray("consumerConfigs").get(0).getAsJsonObject().get("edtProject").getAsString());
            assertEquals("42", entry.getAsJsonArray("contractPages").get(0).getAsJsonObject().get("page").getAsString());
            assertEquals("app", entry.getAsJsonObject("route").get("repoId").getAsString());
            assertEquals(true, entry.get("private").getAsBoolean());
            assertEquals("Keep", object(Files.readString(cache)).get("other").getAsString());

            var oldBytes = Files.readAllBytes(cache);
            assertEquals("revision_conflict", status(object(ProjectCache.update(repo, update, UUID.randomUUID(), "owner",
                "second", object("{\"edtProject\":\"Wrong\"}")).toJson())));
            assertArrayEquals(oldBytes, Files.readAllBytes(cache));
            var latest = request(first.get("revision").getAsString());
            assertEquals("updated", status(object(ProjectCache.update(repo, latest, UUID.randomUUID(), "owner", "third",
                object("{\"edtProject\":\"Next\"}")).toJson())));
            assertEquals(first, object(ProjectCache.replay(repo, update, operation, "owner", "first").toJson()));
            assertEquals("request_conflict", status(object(ProjectCache.replay(repo, update, operation, "owner", "changed").toJson())));
            assertEquals("request_conflict", status(object(ProjectCache.replay(repo, update, operation, "another", "first").toJson())));
            assertArrayEquals(index, Files.readAllBytes(repo.getIndexFile().toPath()));

            byte[] last = Files.readAllBytes(cache);
            JsonObject largeEntry = new JsonObject();
            largeEntry.addProperty("memo", "A".repeat(ProjectCache.ENTRY_LIMIT));
            var lastRevision = request(ProjectCache.current(request("absent"), last).revision());
            assertEquals("entry_too_large", status(object(ProjectCache.update(repo, lastRevision, UUID.randomUUID(),
                "owner", "entry-limit", largeEntry).toJson())));
            assertArrayEquals(last, Files.readAllBytes(cache));
            byte[] nearFileLimit = bytes("{\"demo\":\"Base\",\"other\":\"" + "Z".repeat(ProjectCache.FILE_LIMIT - 28) + "\"}");
            Files.write(cache, nearFileLimit);
            var nearRevision = request(ProjectCache.current(request("absent"), nearFileLimit).revision());
            assertEquals("cache_too_large", status(object(ProjectCache.update(repo, nearRevision, UUID.randomUUID(),
                "owner", "file-limit", patch).toJson())));
            assertArrayEquals(nearFileLimit, Files.readAllBytes(cache));
            assertArrayEquals(index, Files.readAllBytes(repo.getIndexFile().toPath()));
            Files.write(cache, last);

            Files.writeString(root.resolve(".gitignore"), "!/openspec/.project-cache.json\n");
            assertEquals("not_ignored", status(object(ProjectCache.update(repo, latest, UUID.randomUUID(), "owner", "fourth",
                object("{\"edtProject\":\"Other\"}")).toJson())));
            git.add().addFilepattern("openspec/.project-cache.json").call();
            assertEquals("tracked", status(object(ProjectCache.read(repo, request("absent")).toJson())));
            git.commit().setMessage("track cache").setAuthor(who).setCommitter(who).call();
            git.rm().setCached(true).addFilepattern("openspec/.project-cache.json").call();
            assertEquals("tracked", status(object(ProjectCache.read(repo, request("absent")).toJson())));
        }
        finally
        {
            if (originalGit == null) { System.clearProperty(property); }
            else { System.setProperty(property, originalGit); }
        }
    }

    private static ProjectCache.Request request(String revision)
    {
        return new ProjectCache.Request("app", "Base", "refs/heads/main", "demo", "update", revision,
            null, null, null, null);
    }

    private static byte[] bytes(String value) { return value.getBytes(StandardCharsets.UTF_8); }
    private static JsonObject object(String value) { return JsonParser.parseString(value).getAsJsonObject(); }
    private static String status(JsonObject result) { return result.get("status").getAsString(); }
}
