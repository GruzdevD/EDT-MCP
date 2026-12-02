package com.ditrix.edt.mcp.server.utils.snapshot;

import static org.junit.Assert.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Base64;
import java.util.Map;
import java.util.Set;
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

    @Test
    public void retainsModernEventsAndClosedDocumentsForSevenDays() throws Exception
    {
        Assume.assumeTrue(System.getProperty("os.name").startsWith("Windows"));
        Path root = fixture.newFolder("modern").toPath();
        Files.createDirectory(root.resolve(".git"));
        var clock = Clock.fixed(Instant.parse("2026-12-02T07:00:00Z"), ZoneOffset.UTC);
        String run = UUID.randomUUID().toString();
        String generation = UUID.randomUUID().toString();
        String startText = "## Change\n\n## Roles\nplanner=plan executor=exec driver=d runner=r\n## Budgets\nrounds=3\n";
        var start = new HarnessRun.Request("start", run, null, "state.md", "absent", UUID.randomUUID().toString(),
            encode(startText), generation);
        var accepted = operateAt(root, start, "owner", clock, true);
        assertEquals(generation, accepted.get("generation").getAsString());
        assertEquals(start.event(), accepted.get("operationId").getAsString());
        var state = new HarnessRun.Request("read", null, null, "state.md", null, null, null);
        assertEquals(start.base64(), operateAt(root, state, "owner", clock, true).get("base64").getAsString());

        var beforeIntent = new HarnessRun.Request("bind", run, "demo", "state.md", "0", UUID.randomUUID().toString(),
            encode("## Change\ndemo\n"), generation);
        assertEquals("create_intent_required", operateAt(root, beforeIntent, "owner", clock, true).get("status").getAsString());
        String create = UUID.randomUUID().toString();
        var saveIntent = mutation("save", run, null, "create-intent.json", 0, generation,
            "{\"changeId\":\"demo\",\"operationId\":\"" + create + "\",\"requestDigest\":\"" + "a".repeat(64) + "\"}");
        assertEquals(1, operateAt(root, saveIntent, "owner", clock, true).get("revision").getAsInt());
        var bind = mutation("bind", run, "demo", "state.md", 1, generation, "## Change\ndemo\n");
        assertEquals(2, operateAt(root, bind, "owner", clock, true).get("revision").getAsInt());
        assertEquals(accepted, operateAt(root, start, "owner", clock, true));
        assertEquals("revision_conflict", operateAt(root, mutation("save", run, "demo", "checkpoint.json", 2,
            UUID.randomUUID().toString(), "{}"), "owner", clock, true).get("status").getAsString());
        assertThrows(java.io.IOException.class, () -> operateAt(root, state, "owner", clock, false));
        var checkpoint = mutation("save", run, "demo", "checkpoint.json", 2, generation, "{\"phase\":\"design-stop\"}\r\n");
        assertEquals(3, operateAt(root, checkpoint, "owner", clock, true).get("revision").getAsInt());
        var audit = new HarnessRun.Request("read", null, null, null, null, checkpoint.event(), null);
        assertEquals(3, operateAt(root, audit, "owner", clock, true).get("revision").getAsInt());
        var handoff = mutation("save", run, "demo", "handoffs/design.md", 3, generation, "# exact\r\nПлан\n");
        assertEquals(4, operateAt(root, handoff, "owner", clock, true).get("revision").getAsInt());
        assertEquals(3, operateAt(root, checkpoint, "owner", clock, true).get("revision").getAsInt());
        assertEquals(5, operateAt(root, mutation("save", run, "demo", "assumptions.md", 4, generation, "Assumption\n"),
            "owner", clock, true).get("revision").getAsInt());
        assertEquals(6, operateAt(root, mutation("save", run, "demo", "final-report.md", 5, generation,
            "Confirmed archive abc\n"), "owner", clock, true).get("revision").getAsInt());
        var finish = mutation("finish", run, "demo", null, 6, generation, null);
        var closed = operateAt(root, finish, "owner", clock, true);
        assertEquals(run, closed.get("resultId").getAsString());
        assertEquals("2026-12-09T07:00:00Z", closed.get("retainUntil").getAsString());
        var next = new HarnessRun.Request("start", UUID.randomUUID().toString(), null, "state.md", "absent",
            UUID.randomUUID().toString(), start.base64(), UUID.randomUUID().toString());
        assertEquals(0, operateAt(root, next, "other", clock, true).get("revision").getAsInt());
        assertEquals(closed, operateAt(root, finish, "owner", clock, true));
        var discover = new HarnessRun.Request("discoverClosed", null, "demo", null, null, null, null);
        var read = new HarnessRun.Request("read", run, null, "handoffs/design.md", null, null, null);
        assertEquals(closed, operateAt(root, discover, "owner", clock, true));
        assertEquals(handoff.base64(), operateAt(root, read, "owner", clock, true).get("base64").getAsString());
        assertEquals("foreign_run", operateAt(root, read, "other", clock, true).get("status").getAsString());
        assertThrows(java.io.IOException.class, () -> operateAt(root, read, "owner", clock, false));
        assertEquals("expired", operateAt(root, read, "owner", Clock.offset(clock, Duration.ofDays(7)), true)
            .get("status").getAsString());
    }

    @Test
    public void legacyStateStopsBeforeCreatingALedger() throws Exception
    {
        Assume.assumeTrue(System.getProperty("os.name").startsWith("Windows"));
        Path root = fixture.newFolder("legacy").toPath();
        Files.createDirectory(root.resolve(".git"));
        var state = Files.createDirectories(root.resolve("openspec/.autopilot")).resolve("state.md");
        byte[] bytes = "Legacy\r\n## Change\r\ndemo\r\n".getBytes(StandardCharsets.UTF_8);
        Files.write(state, bytes);
        var start = new HarnessRun.Request("start", UUID.randomUUID().toString(), null, "state.md", "absent",
            UUID.randomUUID().toString(), encode("## Change\n\n"), UUID.randomUUID().toString());
        var outcome = operateAt(root, start, "owner", Clock.systemUTC(), true);
        assertEquals("existing_state", outcome.get("status").getAsString());
        assertEquals("legacy_migration_required", outcome.get("reason").getAsString());
        assertArrayEquals(bytes, Files.readAllBytes(state));
        assertFalse(Files.exists(root.resolve(".git/harness-runs")));
        assertFalse(Files.exists(root.resolve(".git/mcp-run-state")));
    }

    @Test
    public void lateRevocationRollsBackEveryMutatingRunAction() throws Exception
    {
        Assume.assumeTrue(System.getProperty("os.name").startsWith("Windows"));
        Path root = fixture.newFolder("revocation").toPath();
        Path git = Files.createDirectory(root.resolve(".git"));
        var tree = WindowsSourceTree.load();
        var clock = Clock.systemUTC();
        var grant = new ReviewScope("app", root.toString(), Set.of("refs/heads/main"), Set.of(),
            Map.of("demo", Set.of("coordinate")));
        Path ledger = HarnessRun.ledgerPath(tree, git).resolve(HarnessRun.LEDGER);
        Path state = root.resolve("openspec/.autopilot/state.md");
        String run = UUID.randomUUID().toString();
        String generation = UUID.randomUUID().toString();
        var start = new HarnessRun.Request("start", run, null, "state.md", "absent",
            UUID.randomUUID().toString(), encode("## Change\n\n"), generation);
        var intent = mutation("save", run, null, "create-intent.json", 0, generation,
            "{\"changeId\":\"demo\",\"operationId\":\"" + UUID.randomUUID() + "\",\"requestDigest\":\"" + "a".repeat(64) + "\"}");
        var bind = mutation("bind", run, "demo", "state.md", 1, generation, "## Change\ndemo\n");
        var checkpoint = mutation("save", run, "demo", "checkpoint.json", 2, generation, "{}");
        var assumptions = mutation("save", run, "demo", "assumptions.md", 3, generation, "fixture");
        var report = mutation("save", run, "demo", "final-report.md", 4, generation, "final report");
        var handoff = mutation("save", run, "demo", "handoffs/design.md", 5, generation, "# Design");
        var finish = mutation("finish", run, "demo", null, 6, generation, null);
        for (var request : java.util.List.of(start, intent, bind, checkpoint, assumptions, report, handoff, finish))
        {
            byte[] before = Files.exists(ledger) ? Files.readAllBytes(ledger) : null;
            byte[] beforeState = Files.exists(state) ? Files.readAllBytes(state) : null;
            var entered = new java.util.concurrent.atomic.AtomicBoolean();
            assertThrows(java.io.IOException.class, () -> HarnessRun.operate(tree, root, git, "refs/heads/main",
                request, grant, file -> { }, id -> "owner", saved -> { }, clock,
                (tx, change, files, write) -> {
                    assertEquals(request.change(), change);
                    write.get();
                    entered.set(true);
                    throw SnapshotSourcePolicy.denied();
                }));
            assertTrue(entered.get());
            assertArrayEquals(before, Files.exists(ledger) ? Files.readAllBytes(ledger) : null);
            assertArrayEquals(beforeState, Files.exists(state) ? Files.readAllBytes(state) : null);
            var applied = operateAt(root, request, "owner", clock, true);
            assertEquals("finish".equals(request.op()) ? "finished" : "bound", applied.get("status").getAsString());
        }
    }

    @Test
    public void discoveryUsesABoundedOwnerAndChangeIndexInsteadOfScanningTheLedger() throws Exception
    {
        Assume.assumeTrue(System.getProperty("os.name").startsWith("Windows"));
        Path root = fixture.newFolder("closed-index").toPath();
        Path git = Files.createDirectory(root.resolve(".git"));
        var clock = Clock.fixed(Instant.parse("2026-12-02T07:00:00Z"), ZoneOffset.UTC);
        String first = closeLegacy(root, clock);
        Path ledger = HarnessRun.ledgerPath(WindowsSourceTree.load(), git);
        for (int i = 0; i < 4100; i++) { Files.createFile(ledger.resolve("unrelated-" + i)); }
        var discover = new HarnessRun.Request("discoverClosed", null, "demo", null, null, null, null);
        assertEquals(first, operateAt(root, discover, "owner", clock, true).get("runId").getAsString());
        var later = Clock.offset(clock, Duration.ofDays(1));
        String second = closeLegacy(root, later);
        assertEquals("ambiguous", operateAt(root, discover, "owner", later, true).get("status").getAsString());
        var firstExpired = Clock.offset(clock, Duration.ofDays(7));
        assertEquals(second, operateAt(root, discover, "owner", firstExpired, true).get("runId").getAsString());
        var bothExpired = Clock.offset(clock, Duration.ofDays(8));
        assertEquals("expired", operateAt(root, discover, "owner", bothExpired, true).get("status").getAsString());
    }

    @Test
    public void branchDiscoveryFiltersRevokedNewerChangesBeforeSelectingTheEarlierResult() throws Exception
    {
        Assume.assumeTrue(System.getProperty("os.name").startsWith("Windows"));
        Path root = fixture.newFolder("closed-authorization").toPath();
        Files.createDirectory(root.resolve(".git"));
        var clock = Clock.fixed(Instant.parse("2026-12-02T07:00:00Z"), ZoneOffset.UTC);
        String earliest = closeLegacy(root, clock, "earliest");
        closeLegacy(root, Clock.offset(clock, Duration.ofDays(1)), "newer");
        var latestClock = Clock.offset(clock, Duration.ofDays(2));
        closeLegacy(root, latestClock, "latest");
        var discover = new HarnessRun.Request("discoverClosed", null, null, null, null, null, null);
        assertEquals("ambiguous", operateAt(root, discover, "owner", latestClock, Set.of("earliest", "latest"))
            .get("status").getAsString());
        assertEquals(earliest, operateAt(root, discover, "owner", latestClock, Set.of("earliest"))
            .get("runId").getAsString());
        assertEquals("absent", operateAt(root, discover, "owner", latestClock, Set.of())
            .get("status").getAsString());
    }

    @Test
    public void aFullDiscoveryIndexPreservesTheActiveRunWithoutDroppingAnyLiveCandidate() throws Exception
    {
        Assume.assumeTrue(System.getProperty("os.name").startsWith("Windows"));
        Path root = fixture.newFolder("closed-quota").toPath();
        Path git = Files.createDirectory(root.resolve(".git"));
        var clock = Clock.fixed(Instant.parse("2026-12-02T07:00:00Z"), ZoneOffset.UTC);
        closeLegacy(root, clock);
        Path ledger = HarnessRun.ledgerPath(WindowsSourceTree.load(), git);
        Path branchIndex;
        try (var files = Files.list(ledger.resolve("closed-index")))
        {
            branchIndex = files.findFirst().orElseThrow().resolve("branch.json");
        }
        long deadline = clock.instant().plus(Duration.ofDays(7)).toEpochMilli();
        String template = "{\"runId\":\"%s\",\"retainUntil\":" + deadline + "}";
        int rowWithComma = template.formatted(UUID.randomUUID()).length() + 1;
        var full = new java.util.StringJoiner(",", "[", "]");
        for (int i = 0; i < (HarnessRun.CLOSED_INDEX_LIMIT - 1) / rowWithComma; i++)
        {
            full.add(template.formatted(UUID.randomUUID()));
        }
        byte[] fullIndex = full.toString().getBytes(StandardCharsets.UTF_8);
        assertTrue(fullIndex.length <= HarnessRun.CLOSED_INDEX_LIMIT);
        assertTrue(fullIndex.length + rowWithComma > HarnessRun.CLOSED_INDEX_LIMIT);
        Files.write(branchIndex, fullIndex);
        String id = UUID.randomUUID().toString();
        var start = new HarnessRun.Request("start", id, null, "state.md", "absent",
            UUID.randomUUID().toString(), encode("## Change\n\n"));
        assertEquals(0, operateAt(root, start, "owner", clock, true).get("revision").getAsInt());
        Path active = ledger.resolve(HarnessRun.LEDGER);
        Path state = root.resolve("openspec/.autopilot/state.md");
        byte[] oldActive = Files.readAllBytes(active);
        byte[] oldState = Files.readAllBytes(state);
        var finish = mutation("finish", id, null, null, 0, null, null);
        assertEquals("discovery_limit", operateAt(root, finish, "owner", clock, true).get("status").getAsString());
        assertArrayEquals(oldActive, Files.readAllBytes(active));
        assertArrayEquals(oldState, Files.readAllBytes(state));
        assertArrayEquals(fullIndex, Files.readAllBytes(branchIndex));
        assertFalse(Files.exists(ledger.resolve(id + ".finished")));
        assertFalse(Files.exists(ledger.resolve(id).resolve("results")));
    }

    private String closeLegacy(Path root, Clock clock) throws Exception
    {
        return closeLegacy(root, clock, "demo");
    }

    private String closeLegacy(Path root, Clock clock, String change) throws Exception
    {
        String id = UUID.randomUUID().toString();
        var start = new HarnessRun.Request("start", id, null, "state.md", "absent",
            UUID.randomUUID().toString(), encode("## Change\n\n"));
        var coordinate = Set.of(change);
        assertEquals(0, operateAt(root, start, "owner", clock, coordinate).get("revision").getAsInt());
        var bind = mutation("save", id, change, "state.md", 0, null, "## Change\n" + change + "\n");
        assertEquals(1, operateAt(root, bind, "owner", clock, coordinate).get("revision").getAsInt());
        var finish = mutation("finish", id, change, null, 1, null, null);
        assertEquals("finished", operateAt(root, finish, "owner", clock, coordinate).get("status").getAsString());
        return id;
    }

    private static HarnessRun.Request mutation(String op, String run, String change, String file, int revision,
        String generation, String text)
    {
        return new HarnessRun.Request(op, run, change, file, Integer.toString(revision), UUID.randomUUID().toString(),
            text == null ? null : encode(text), generation);
    }

    private JsonObject operateAt(Path root, HarnessRun.Request q, String owner, Clock clock, boolean coordinate)
        throws Exception
    {
        return operateAt(root, q, owner, clock, coordinate ? Set.of("demo") : Set.of());
    }

    private JsonObject operateAt(Path root, HarnessRun.Request q, String owner, Clock clock, Set<String> coordinate)
        throws Exception
    {
        var scope = new java.util.HashMap<String, Set<String>>();
        coordinate.forEach(change -> scope.put(change, Set.of("coordinate")));
        var grant = new ReviewScope("app", root.toString(), Set.of("refs/heads/main"), Set.of(),
            scope);
        var result = HarnessRun.operate(WindowsSourceTree.load(), root, root.resolve(".git"), "refs/heads/main", q, grant,
            file -> { }, id -> owner, intent -> assertTrue(coordinate.contains(intent.changeId())), clock);
        return JsonParser.parseString(result.toJson()).getAsJsonObject();
    }
}
