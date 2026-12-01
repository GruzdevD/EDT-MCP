package com.ditrix.edt.mcp.server.utils.snapshot;

import static org.junit.Assert.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Base64;
import java.util.UUID;
import org.junit.Assume;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

public class HarnessRunTest
{
    @Rule public TemporaryFolder fixture = new TemporaryFolder();
    private static String encode(String text) { return Base64.getEncoder().encodeToString(text.getBytes(StandardCharsets.UTF_8)); }
    @Test public void rediscoversRunAndExactHandoffWithoutClientFiles() throws Exception
    {
        Assume.assumeTrue(System.getProperty("os.name").startsWith("Windows"));
        Path root = fixture.newFolder("work").toPath();
        Files.createDirectory(root.resolve(".git"));
        String run = UUID.randomUUID().toString();
        var start = new HarnessRun.Request("start",run,null,"state.md","absent",UUID.randomUUID().toString(),encode("## Change\n\n"));
        assertEquals(0,operate(root,start,"driver").get("revision").getAsInt());
        var bind = new HarnessRun.Request("save",run,"demo","state.md","0",UUID.randomUUID().toString(),encode("## Change\ndemo\n"));
        assertEquals(1,operate(root,bind,"driver").get("revision").getAsInt());
        var handoff = new HarnessRun.Request("save",run,"demo","handoffs/design.md","1",UUID.randomUUID().toString(),encode("# Handoff\nстрока"));
        assertEquals(2,operate(root,handoff,"driver").get("revision").getAsInt());
        assertEquals(2,operate(root,handoff,"driver").get("revision").getAsInt());
        var discover = new HarnessRun.Request("read",null,null,null,null,null,null);
        assertEquals("foreign_run",operate(root,discover,"other").get("status").getAsString());
        assertEquals(run,operate(root,discover,"driver").get("runId").getAsString());
        assertEquals("revision_conflict",operate(root,bind,"driver").get("status").getAsString());
        var read = new HarnessRun.Request("read",null,null,"handoffs/design.md",null,null,null);
        assertEquals(handoff.base64(),operate(root,read,"driver").get("base64").getAsString());
        Files.writeString(root.resolve("openspec/.autopilot/handoffs/design.md"),"local correction");
        assertEquals("working_tree_conflict",operate(root,read,"driver").get("status").getAsString());
        Files.write(root.resolve("openspec/.autopilot/handoffs/design.md"),Base64.getDecoder().decode(handoff.base64()));
        for (int i = 0; i < 3; i++)
        {
            String file = "edt-errors/errors-demo-20261201-12000" + i + ".txt";
            var snapshot = new HarnessRun.Request("save",run,"demo",file,Integer.toString(2+i),UUID.randomUUID().toString(),encode("errors "+i));
            assertEquals(3+i,operate(root,snapshot,"driver").get("revision").getAsInt());
        }
        assertFalse(Files.exists(root.resolve("openspec/.autopilot/edt-errors/errors-demo-20261201-120000.txt")));
        Files.writeString(root.resolve("openspec/.autopilot/handoffs/design.md"),"local correction");
        var finish = new HarnessRun.Request("finish",run,"demo",null,"5",UUID.randomUUID().toString(),null);
        assertThrows(java.io.IOException.class,() -> operate(root,finish,"driver"));
        Files.write(root.resolve("openspec/.autopilot/handoffs/design.md"),Base64.getDecoder().decode(handoff.base64()));
        assertEquals("finished",operate(root,finish,"driver").get("status").getAsString());
        var next = new HarnessRun.Request("start",UUID.randomUUID().toString(),null,"state.md","absent",UUID.randomUUID().toString(),start.base64());
        assertEquals("bound",operate(root,next,"second").get("status").getAsString());
        assertEquals("finished",operate(root,finish,"driver").get("status").getAsString());
        assertEquals(next.id(),operate(root,discover,"second").get("runId").getAsString());
    }
    private JsonObject operate(Path root,HarnessRun.Request q,String client) throws Exception
    {
        return JsonParser.parseString(HarnessRun.operate(WindowsSourceTree.load(),root,root.resolve(".git"),
            "refs/heads/main",q,new ReviewScope("app",root.toString(),java.util.Set.of("refs/heads/main"),java.util.Set.of(),
                java.util.Map.of("demo",java.util.Set.of("coordinate"))),file -> {},id -> client).toJson()).getAsJsonObject();
    }
}
