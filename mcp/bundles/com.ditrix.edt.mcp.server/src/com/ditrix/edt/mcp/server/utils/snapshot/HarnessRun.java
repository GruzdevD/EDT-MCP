package com.ditrix.edt.mcp.server.utils.snapshot;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.regex.Pattern;

import org.eclipse.jgit.lib.Repository;

import com.ditrix.edt.mcp.server.protocol.GsonProvider;
import com.ditrix.edt.mcp.server.protocol.McpProtocolHandler;
import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.google.gson.JsonParser;
import com.sun.jna.Pointer;

/** One run per worktree. A mutation and its replay receipt advance in one NTFS transaction. */
public final class HarnessRun
{
    private static final int LIMIT = ChangeArtifacts.MAX_BYTES;
    private static final int MAX_EVENTS = 1024;
    static final int CLOSED_INDEX_LIMIT = 64 * 1024;
    private static final Duration RETENTION = Duration.ofDays(7);
    private static final Pattern CHANGE_SECTION = Pattern.compile("(?ms)^## Change[ \\t]*\\R(.*?)(?=^## |\\z)");
    private static final String STATE = "state.md";
    static final String LEDGER = "remote-run.json";
    private static final String INTENT = "create-intent.json";
    private static final String PREVIOUS_RUNS = "harness-runs";
    // TxF reserves short-name aliases during a rename. Keep fresh storage separate from harness-replacement.
    private static final String RUNS = "mcp-run-state";

    private HarnessRun() { }

    public record Request(String op, String id, String change, String file, String revision, String event,
        String base64, String generation)
    {
        public Request(String op, String id, String change, String file, String revision, String event, String base64)
        {
            this(op, id, change, file, revision, event, base64, null);
        }
    }

    record Run(String id, String owner, String branch, String change, long revision, String event, String fingerprint,
        Map<String, String> documents, String repoId, String generation, long retainUntil)
    {
        boolean modern() { return generation != null; }
    }

    record CreateIntent(String changeId, String operationId, String requestDigest) { }
    private record Event(String fingerprint, Run run) { }
    private record ClosedCandidate(String runId, long retainUntil) { }
    private record IndexUpdate(String file, byte[] before, byte[] after) { }

    private static final class ClosedIndexLimit extends IOException
    {
        private static final long serialVersionUID = 1L;
    }

    @FunctionalInterface
    interface VerifyFile { void check(String file) throws IOException; }

    @FunctionalInterface
    interface VerifyBind { void check(CreateIntent intent) throws IOException; }

    @FunctionalInterface
    interface GuardMutation
    {
        void apply(Pointer tx, String change, List<String> files, WorktreeAdmission.CheckedSupplier<Void> write)
            throws IOException;
    }

    public static ToolResult execute(String repoId, String project, String branch, String ownerKey, Request q)
        throws IOException
    {
        var tag = WorktreeAdmission.ownerTag(ownerKey);
        var principal = McpProtocolHandler.currentAuthenticatedClient();
        validate(q);
        return ProjectReviewHistory.withRepository(repoId, project, branch, (repo, scope) -> {
            var grant = scope.grant().review();
            if (!branch.equals(repo.getFullBranch()) || !grant.runBranches().contains(branch))
            {
                throw SnapshotSourcePolicy.denied();
            }
            if (q.change() != null) { ChangeArtifacts.require(grant, branch, q.change(), "coordinate"); }
            var tree = WindowsSourceTree.load();
            Path root = repo.getWorkTree().toPath();
            Path git = repo.getDirectory().toPath();
            VerifyFile safeDestination = file -> {
                String path = "openspec/.autopilot/" + file;
                if (GitPathBoundary.tracked(repo, path)
                    || (q.generation() != null || file.startsWith("edt-errors/")) && !HarnessBootstrap.ignored(root, path))
                {
                    throw SnapshotSourcePolicy.denied();
                }
            };
            VerifyFile authority = change -> {
                var access = SnapshotSourcePolicy.require(project, List.of());
                var current = ProjectReviewHistory.requireScope(access, repoId, branch);
                repo.getRefDatabase().refresh();
                if (!principal.equals(access.client()) || !grant.equals(current)
                    || !branch.equals(repo.getFullBranch()) || !current.runBranches().contains(branch))
                {
                    throw SnapshotSourcePolicy.denied();
                }
                requireCoordinate(current, branch, change);
            };
            GuardMutation guard = (tx, change, files, write) -> {
                Path ref = git.resolve(branch);
                try (var worktree = tree.openProject(root.toString()); var metadata = worktree.gitWriteDirectory();
                    var refDirectory = tree.openRepositoryDirectory(git, ref.getParent(), true, false);
                    var head = tree.reserve(tx, metadata, "HEAD.lock");
                    var index = tree.reserve(tx, metadata, "index.lock");
                    var packed = tree.reserve(tx, metadata, "packed-refs.lock");
                    var branchLock = tree.reserve(tx, refDirectory, ref.getFileName() + ".lock"))
                {
                    authority.check(change);
                    for (String file : files) { safeDestination.check(file); }
                    write.get();
                    authority.check(change);
                }
            };
            VerifyBind scaffold = intent -> {
                UUID id = UUID.fromString(intent.operationId());
                if (!OpenSpecIntent.digest(repoId, project, branch, intent.changeId(), id).equals(intent.requestDigest()))
                {
                    throw new ChangeArtifactWriter.Conflict();
                }
                OpenSpecScaffold.requireCreateReceipt(repo, repoId, branch, intent.changeId(), id,
                    ReviewEvidence.owner(McpProtocolHandler.currentAuthenticatedClient(), id));
            };
            WorktreeAdmission.CheckedSupplier<ToolResult> operation = () -> operate(tree, root, git, branch, q,
                grant, safeDestination, tag, scaffold, Clock.systemUTC(), guard);
            if (!"start".equals(q.op())) { return operation.get(); }
            try
            {
                return WorktreeAdmission.runStart(repo, repoId, ownerKey, q.id(), operation);
            }
            catch (WorktreeAdmission.Conflict conflict)
            {
                if ("incomplete".equals(conflict.status()) && legacy(tree, root, git))
                {
                    return legacyStop();
                }
                return status(conflict.status());
            }
        });
    }

    /** Keep both the ledger and the intent immutable until scaffold creation has become durable. */
    static <T> T withPendingCreate(Repository repo, String repoId, String branch, String ownerKey, String runId,
        String change, String operationId, String requestDigest, WorktreeAdmission.CheckedSupplier<T> action)
        throws IOException
    {
        var tree = WindowsSourceTree.load();
        Path root = repo.getWorkTree().toPath();
        Path git = repo.getDirectory().toPath();
        var tag = WorktreeAdmission.ownerTag(ownerKey);
        if (!uuid(runId) || !branch.equals(repo.getFullBranch())) { throw SnapshotSourcePolicy.denied(); }
        try (var ledger = tree.openRepositoryDirectory(git, ledgerPath(tree, git), false, false);
            var active = ledger.pinFileIfPresent(LEDGER);
            var auto = tree.openRepositoryDirectory(root, root.resolve("openspec/.autopilot"), false, false);
            var pending = auto.pinFileIfPresent(INTENT);
            var state = auto.pinFileIfPresent(STATE))
        {
            if (active == null || pending == null || state == null) { throw SnapshotSourcePolicy.denied(); }
            Run run = from(active.read(LIMIT), Run.class);
            if (!owns(run, repoId, branch, runId, tag) || run.change() != null)
            {
                throw SnapshotSourcePolicy.denied();
            }
            checkedBytes(state.read(LIMIT), run.documents().get(STATE));
            var intent = parseIntent(checkedBytes(pending.read(LIMIT), run.documents().get(INTENT)));
            if (!intent.equals(new CreateIntent(change, operationId, requestDigest)))
            {
                throw new ChangeArtifactWriter.Conflict();
            }
            return action.get();
        }
    }

    static ToolResult operate(WindowsSourceTree tree, Path root, Path git, String branch, Request q, ReviewScope grant,
        VerifyFile verifyFile, ChangeTransition.OwnerTag tag) throws IOException
    {
        return operate(tree, root, git, branch, q, grant, verifyFile, tag, intent -> { }, Clock.systemUTC());
    }

    static ToolResult operate(WindowsSourceTree tree, Path root, Path git, String branch, Request q, ReviewScope grant,
        VerifyFile verifyFile, ChangeTransition.OwnerTag tag, VerifyBind verifyBind, Clock clock) throws IOException
    {
        return operate(tree, root, git, branch, q, grant, verifyFile, tag, verifyBind, clock,
            (tx, change, files, write) -> write.get());
    }

    static ToolResult operate(WindowsSourceTree tree, Path root, Path git, String branch, Request q, ReviewScope grant,
        VerifyFile verifyFile, ChangeTransition.OwnerTag tag, VerifyBind verifyBind, Clock clock, GuardMutation guard)
        throws IOException
    {
        validate(q);
        boolean start = "start".equals(q.op());
        boolean read = "read".equals(q.op());
        boolean finish = "finish".equals(q.op());
        boolean bind = "bind".equals(q.op());
        String alias = grant.repoId();
        // Legacy local state is assessed before creating any part of the server ledger.
        if (legacy(tree, root, git)) { return legacyStop(); }
        Path runs = ledgerPath(tree, git);
        try (var ledger = tree.openRepositoryDirectory(git, runs, start, !start))
        {
            if (ledger == null) { return status("absent"); }
            if ("discoverClosed".equals(q.op()))
            {
                return discoverClosed(tree, git, ledger, alias, branch, q.change(), grant, tag, clock);
            }
            if (q.id() != null)
            {
                Run closed = from(ledger.readIfPresent(q.id() + ".finished", LIMIT), Run.class);
                if (closed != null)
                {
                    return useClosed(tree, git, alias, branch, grant, q, tag, clock, closed);
                }
            }
            byte[] bytes = ledger.readIfPresent(LEDGER, LIMIT);
            Run old = from(bytes, Run.class);
            if (old == null && !start) { return status("absent"); }
            if (old != null)
            {
                if (!owns(old, alias, branch, q.id(), tag)) { return status("foreign_run"); }
                requireCoordinate(grant, branch, old.change());
                if (q.change() != null && old.change() != null && !q.change().equals(old.change()))
                {
                    return status("change_conflict");
                }
            }
            if (q.change() != null) { requireCoordinate(grant, branch, q.change()); }
            if (read)
            {
                return readActive(tree, root, git, q, old);
            }
            String fingerprint = fingerprint(q);
            Event prior = old == null ? null : findEvent(tree, git, old.id(), q.event());
            if (prior != null && (old.modern() || q.event().equals(old.event())))
            {
                requireCoordinate(grant, branch, prior.run().change());
                return fingerprint.equals(prior.fingerprint()) ? describe(prior.run()) : status("revision_conflict");
            }
            if (prior == null && old != null && old.repoId() == null && q.event().equals(old.event()) && q.base64() != null)
            {
                String legacyFingerprint = GsonProvider.toJson(Arrays.asList(q.op(), q.change(), q.file(), q.revision(),
                    digest(payload(q.base64()))));
                return legacyFingerprint.equals(old.fingerprint()) ? describe(old) : status("revision_conflict");
            }
            if (old != null && (start || !Long.toString(old.revision()).equals(q.revision())
                || !Objects.equals(old.generation(), q.generation())))
            {
                return status("revision_conflict");
            }
            if (finish)
            {
                return finish(tree, root, git, ledger, alias, old, bytes, q, fingerprint, verifyFile, clock, guard, tag);
            }
            String change = old != null && old.change() != null ? old.change() : q.change();
            if (old != null && old.change() == null && change != null)
            {
                if (old.modern() && !bind || !STATE.equals(q.file())) { return status("state_required"); }
                if (bind && !old.modern()) { return status("revision_conflict"); }
            }
            else if (bind)
            {
                return status("change_conflict");
            }
            if (!validFile(q.file(), change)) { throw SnapshotSourcePolicy.denied(); }
            byte[] payload = payload(q.base64());
            if (STATE.equals(q.file()) && !hasChange(payload, change)) { return status("change_conflict"); }
            if (INTENT.equals(q.file()))
            {
                if (old == null || old.change() != null || !old.modern())
                {
                    return status("change_conflict");
                }
                parseIntent(payload);
            }
            if ("checkpoint.json".equals(q.file()))
            {
                JsonParser.parseString(new String(payload, StandardCharsets.UTF_8)).getAsJsonObject();
            }
            verifyFile.check(q.file());
            return save(tree, root, git, ledger, branch, alias, bytes, old, q, tag, verifyFile, verifyBind,
                fingerprint, payload, change, bind, guard);
        }
    }

    private static ToolResult save(WindowsSourceTree tree, Path root, Path git, WindowsSourceTree.Directory ledger,
        String branch, String alias, byte[] before, Run old, Request q, ChangeTransition.OwnerTag tag,
        VerifyFile verifyFile, VerifyBind verifyBind, String fingerprint, byte[] payload, String change, boolean bind,
        GuardMutation guard)
        throws IOException
    {
        Path auto = root.resolve("openspec/.autopilot");
        Path file = auto.resolve(q.file());
        Path events = eventsPath(tree, git, q.id());
        String name = file.getFileName().toString();
        boolean stateWrite = STATE.equals(q.file());
        try (var autoDir = tree.openRepositoryDirectory(root, auto, true, false);
            var pinnedState = old == null || stateWrite ? null : autoDir.pinFileIfPresent(STATE);
            var pinnedIntent = bind ? autoDir.pinFileIfPresent(INTENT) : null;
            var dir = tree.openRepositoryDirectory(root, file.getParent(), true, false);
            var receipts = tree.openRepositoryDirectory(git, events, true, false))
        {
            if (!stateWrite && (pinnedState == null || !matches(pinnedState.read(LIMIT), old.documents().get(STATE))))
            {
                return status("working_tree_conflict");
            }
            if (bind)
            {
                if (pinnedIntent == null) { return status("create_intent_required"); }
                var intent = parseIntent(checkedBytes(pinnedIntent.read(LIMIT), old.documents().get(INTENT)));
                if (!change.equals(intent.changeId())) { return status("change_conflict"); }
                verifyBind.check(intent);
            }
            byte[] disk = dir.readIfPresent(name, LIMIT);
            if (old == null && disk != null) { return legacyStop(); }
            if (old != null && !matches(disk, old.documents().get(q.file())))
            {
                return status("working_tree_conflict");
            }
            var documents = new LinkedHashMap<String, String>();
            if (old != null) { documents.putAll(old.documents()); }
            documents.put(q.file(), digest(payload));
            var retired = new LinkedHashMap<String, String>();
            if (q.file().startsWith("edt-errors/"))
            {
                if (!retireSnapshots(dir, change, q.file(), documents, retired, verifyFile))
                {
                    return status("working_tree_conflict");
                }
            }
            if (documents.size() > 512 || receipts.entries(MAX_EVENTS + 1).size() >= MAX_EVENTS)
            {
                return status("document_limit");
            }
            long revision = old == null ? 0 : old.revision() + 1;
            var next = new Run(q.id(), tag.forId(q.id()), branch, change, revision, q.event(), fingerprint,
                Map.copyOf(documents), alias, q.generation(), 0);
            var paths = new ArrayList<>(retired.keySet());
            paths.add(q.file());
            tree.transaction(tx -> {
                guard.apply(tx, change, paths, () -> {
                    for (var entry : retired.entrySet())
                    {
                        tree.deleteChecked(tx, dir, Path.of(entry.getKey()).getFileName().toString(), LIMIT,
                            data -> checkedBytes(data, entry.getValue()));
                    }
                    tree.write(tx, ledger, LEDGER, old == null, LIMIT, actual -> exchange(before, actual, json(next)));
                    tree.write(tx, dir, name, disk == null, LIMIT, actual -> exchange(disk, actual, payload));
                    tree.write(tx, receipts, eventFile(q.event()), true, LIMIT, actual -> json(new Event(fingerprint, next)));
                    return null;
                });
                return null;
            });
            return describe(next);
        }
    }

    private static boolean retireSnapshots(WindowsSourceTree.Directory dir, String change, String file,
        Map<String, String> documents, Map<String, String> retired, VerifyFile verifyFile) throws IOException
    {
        var snapshots = documents.keySet().stream().filter(name -> name.startsWith("edt-errors/") && validFile(name, change))
            .sorted().toList();
        for (var entry : dir.entries(4096))
        {
            String local = "edt-errors/" + entry.name();
            if (validFile(local, change) && !documents.containsKey(local)) { return false; }
        }
        for (int i = 0; i < snapshots.size() - 2; i++)
        {
            String oldest = snapshots.get(i);
            if (oldest.equals(file)) { return false; }
            verifyFile.check(oldest);
            retired.put(oldest, documents.remove(oldest));
        }
        return true;
    }

    private static ToolResult readActive(WindowsSourceTree tree, Path root, Path git, Request q, Run old) throws IOException
    {
        Path auto = root.resolve("openspec/.autopilot");
        try (var dir = tree.openRepositoryDirectory(root, auto, false, false);
            var state = dir.pinFileIfPresent(STATE))
        {
            byte[] stateBytes = state == null ? null : state.read(LIMIT);
            if (stateBytes == null || !matches(stateBytes, old.documents().get(STATE)))
            {
                return status("working_tree_conflict");
            }
            if (q.event() != null)
            {
                Event event = findEvent(tree, git, old.id(), q.event());
                return event == null ? status("absent") : describe(event.run());
            }
            if (q.file() == null) { return describe(old); }
            if (!validFile(q.file(), old.change())) { throw SnapshotSourcePolicy.denied(); }
            if (STATE.equals(q.file())) { return bytesResult(describe(old), stateBytes); }
            Path file = auto.resolve(q.file());
            try (var parent = tree.openRepositoryDirectory(root, file.getParent(), false, true))
            {
                byte[] bytes = parent == null ? null : parent.readIfPresent(file.getFileName().toString(), LIMIT);
                if (!matches(bytes, old.documents().get(q.file()))) { return status("working_tree_conflict"); }
                return bytes == null ? status("absent") : bytesResult(describe(old), bytes);
            }
        }
    }

    private static ToolResult finish(WindowsSourceTree tree, Path root, Path git, WindowsSourceTree.Directory ledger,
        String alias, Run old, byte[] expected, Request q, String fingerprint, VerifyFile verifyFile, Clock clock,
        GuardMutation guard, ChangeTransition.OwnerTag tag) throws IOException
    {
        if (!Objects.equals(q.change(), old.change())) { return status("revision_conflict"); }
        if (old.modern() && (!old.documents().containsKey("final-report.md") || !old.documents().containsKey("assumptions.md")
            || old.documents().keySet().stream().noneMatch(name -> name.startsWith("handoffs/"))))
        {
            return status("final_documents_required");
        }
        for (String file : old.documents().keySet()) { verifyFile.check(file); }
        var closed = new Run(old.id(), old.owner(), old.branch(), old.change(), old.revision(), q.event(), fingerprint,
            old.documents(), alias, old.generation(), clock.instant().plus(RETENTION).toEpochMilli());
        Path historyPath = ledgerPath(tree, git).resolve(old.id()).resolve("results");
        Path scopedIndex = closedIndex(tree, git, alias, old.branch(), tag);
        var updates = new ArrayList<IndexUpdate>(2);
        try (var discovery = tree.openRepositoryDirectory(git, scopedIndex, false, true))
        {
            updates.add(prepareIndex(discovery, null, closed, clock));
            if (old.change() != null) { updates.add(prepareIndex(discovery, old.change(), closed, clock)); }
        }
        catch (ClosedIndexLimit e)
        {
            return status("discovery_limit");
        }
        try (var history = tree.openRepositoryDirectory(git, historyPath, true, false);
            var discovery = tree.openRepositoryDirectory(git, scopedIndex, true, false))
        {
            tree.transaction(tx -> {
                guard.apply(tx, old.change(), List.copyOf(old.documents().keySet()), () -> {
                    for (var entry : old.documents().entrySet())
                    {
                        String file = entry.getKey();
                        if (!validFile(file, old.change())) { throw SnapshotSourcePolicy.denied(); }
                        Path source = root.resolve("openspec/.autopilot").resolve(file);
                        try (var dir = tree.openRepositoryDirectory(root, source.getParent(), false, false))
                        {
                            tree.deleteChecked(tx, dir, source.getFileName().toString(), LIMIT, bytes ->
                                tree.write(tx, history, fileKey(file), true, LIMIT, unused -> checkedBytes(bytes, entry.getValue())));
                        }
                    }
                    tree.deleteChecked(tx, ledger, LEDGER, LIMIT, bytes -> exchange(expected, bytes, bytes));
                    tree.write(tx, ledger, old.id() + ".finished", true, LIMIT, unused -> json(closed));
                    for (var index : updates)
                    {
                        tree.write(tx, discovery, index.file(), index.before() == null, CLOSED_INDEX_LIMIT,
                            actual -> exchange(index.before(), actual, index.after()));
                    }
                    return null;
                });
                return null;
            });
        }
        return closedResult(closed);
    }

    private static ToolResult useClosed(WindowsSourceTree tree, Path git, String alias, String branch, ReviewScope grant,
        Request q, ChangeTransition.OwnerTag tag, Clock clock, Run closed) throws IOException
    {
        if (!owns(closed, alias, branch, q.id(), tag)) { return status("foreign_run"); }
        requireCoordinate(grant, branch, closed.change());
        if (q.change() != null && !q.change().equals(closed.change())) { return status("change_conflict"); }
        if (expired(closed, clock)) { return status("expired"); }
        if ("finish".equals(q.op()))
        {
            return q.event().equals(closed.event()) && fingerprint(q).equals(closed.fingerprint())
                ? closedResult(closed) : status("revision_conflict");
        }
        if (!"read".equals(q.op())) { return status("run_closed"); }
        if (q.event() != null)
        {
            if (q.event().equals(closed.event())) { return closedResult(closed); }
            Event event = findEvent(tree, git, closed.id(), q.event());
            return event == null ? status("absent") : describe(event.run());
        }
        if (q.file() == null) { return closedResult(closed); }
        if (!validFile(q.file(), closed.change())) { throw SnapshotSourcePolicy.denied(); }
        String digest = closed.documents().get(q.file());
        if (digest == null) { return status("absent"); }
        Path saved = ledgerPath(tree, git).resolve(closed.id()).resolve("results");
        try (var dir = tree.openRepositoryDirectory(git, saved, false, false))
        {
            return bytesResult(closedResult(closed), checkedBytes(dir.readIfPresent(fileKey(q.file()), LIMIT), digest));
        }
    }

    private static ToolResult discoverClosed(WindowsSourceTree tree, Path git, WindowsSourceTree.Directory ledger,
        String alias, String branch, String change, ReviewScope grant, ChangeTransition.OwnerTag tag, Clock clock)
        throws IOException
    {
        var path = closedIndex(tree, git, alias, branch, tag);
        try (var discovery = tree.openRepositoryDirectory(git, path, false, true))
        {
            if (discovery == null) { return status("absent"); }
            var candidates = from(discovery.readIfPresent(indexName(change), CLOSED_INDEX_LIMIT), ClosedCandidate[].class);
            if (candidates == null) { return status("absent"); }
            Run matching = null;
            boolean expired = false;
            for (var candidate : candidates)
            {
                if (!uuid(candidate.runId())) { return status("unknown"); }
                Run run = from(ledger.readIfPresent(candidate.runId() + ".finished", LIMIT), Run.class);
                if (!owns(run, alias, branch, candidate.runId(), tag) || change != null && !change.equals(run.change())
                    || run.retainUntil() != candidate.retainUntil())
                {
                    return status("unknown");
                }
                if (run.change() != null && !grant.allows(branch, run.change(), "coordinate")) { continue; }
                if (clock.millis() >= candidate.retainUntil()) { expired = true; continue; }
                if (matching != null) { return status("ambiguous"); }
                matching = run;
            }
            return matching != null ? closedResult(matching) : status(expired ? "expired" : "absent");
        }
    }

    private static Path closedIndex(WindowsSourceTree tree, Path git, String alias, String branch,
        ChangeTransition.OwnerTag tag) throws IOException
    {
        var scope = UUID.nameUUIDFromBytes(("harness-run-discovery-v1\n" + alias + "\n" + branch)
            .getBytes(StandardCharsets.UTF_8));
        return ledgerPath(tree, git).resolve("closed-index").resolve(fileKey(tag.forId(scope.toString())));
    }

    private static String indexName(String change)
    {
        return change == null ? "branch.json" : fileKey(change) + ".json";
    }

    private static IndexUpdate prepareIndex(WindowsSourceTree.Directory directory, String change, Run closed, Clock clock)
        throws IOException
    {
        String name = indexName(change);
        byte[] existing = directory == null ? null : directory.readIfPresent(name, CLOSED_INDEX_LIMIT);
        var prior = from(existing, ClosedCandidate[].class);
        var next = new ArrayList<ClosedCandidate>();
        next.add(new ClosedCandidate(closed.id(), closed.retainUntil()));
        if (prior != null)
        {
            for (var candidate : prior)
            {
                if (!uuid(candidate.runId())) { throw new ChangeArtifactWriter.Conflict(); }
                if (candidate.retainUntil() > clock.millis() && !candidate.runId().equals(closed.id()))
                {
                    next.add(candidate);
                }
            }
        }
        next.sort(Comparator.comparingLong(ClosedCandidate::retainUntil).reversed());
        byte[] after = json(next);
        if (after.length > CLOSED_INDEX_LIMIT) { throw new ClosedIndexLimit(); }
        return new IndexUpdate(name, existing, after);
    }

    private static boolean expired(Run run, Clock clock)
    {
        return run.retainUntil() == 0 || clock.millis() >= run.retainUntil();
    }

    private static boolean legacy(WindowsSourceTree tree, Path root, Path git) throws IOException
    {
        try (var ledger = tree.openRepositoryDirectory(git, ledgerPath(tree, git), false, true))
        {
            if (ledger != null && ledger.readIfPresent(LEDGER, LIMIT) != null) { return false; }
            try (var dir = tree.openRepositoryDirectory(root, root.resolve("openspec/.autopilot"), false, true))
            {
                return dir != null && dir.readIfPresent(STATE, LIMIT) != null;
            }
        }
    }

    private static boolean owns(Run run, String alias, String branch, String id, ChangeTransition.OwnerTag tag)
        throws IOException
    {
        return run != null && uuid(run.id()) && branch.equals(run.branch())
            && (run.repoId() == null || alias.equals(run.repoId())) && (id == null || id.equals(run.id()))
            && tag.forId(run.id()).equals(run.owner());
    }

    private static void requireCoordinate(ReviewScope grant, String branch, String change) throws IOException
    {
        if (change != null) { ChangeArtifacts.require(grant, branch, change, "coordinate"); }
    }

    private static Event findEvent(WindowsSourceTree tree, Path git, String runId, String event) throws IOException
    {
        try (var dir = tree.openRepositoryDirectory(git, eventsPath(tree, git, runId), false, true))
        {
            return dir == null ? null : from(dir.readIfPresent(eventFile(event), LIMIT), Event.class);
        }
    }

    static Path ledgerPath(WindowsSourceTree tree, Path git) throws IOException
    {
        Path previous = git.resolve(PREVIOUS_RUNS);
        Path current = git.resolve(RUNS);
        try (var old = tree.openRepositoryDirectory(git, previous, false, true))
        {
            if (old == null) { return current; }
            try (var modern = tree.openRepositoryDirectory(git, current, false, true))
            {
                if (modern != null) { throw new WorktreeAdmission.Conflict("unknown"); }
                return previous;
            }
        }
    }

    private static Path eventsPath(WindowsSourceTree tree, Path git, String runId) throws IOException
    {
        return ledgerPath(tree, git).resolve(runId).resolve("events");
    }

    private static String eventFile(String event) { return event + ".json"; }
    private static String fileKey(String file) { return digest(file.getBytes(StandardCharsets.UTF_8)); }

    private static <T> T from(byte[] bytes, Class<T> type)
    {
        return bytes == null ? null : GsonProvider.fromJson(new String(bytes, StandardCharsets.UTF_8), type);
    }

    private static byte[] json(Object value) { return GsonProvider.toJson(value).getBytes(StandardCharsets.UTF_8); }

    private static byte[] exchange(byte[] before, byte[] actual, byte[] after) throws IOException
    {
        if (!Arrays.equals(before, actual)) { throw new ChangeArtifactWriter.Conflict(); }
        return after;
    }

    private static byte[] checkedBytes(byte[] bytes, String expectedDigest) throws IOException
    {
        if (bytes == null || !matches(bytes, expectedDigest)) { throw new ChangeArtifactWriter.Conflict(); }
        return bytes;
    }

    private static boolean matches(byte[] bytes, String expectedDigest)
    {
        return Objects.equals(bytes == null ? null : digest(bytes), expectedDigest);
    }

    private static String digest(byte[] content) { return ProjectSourceManifest.contentIdOf(content); }

    private static CreateIntent parseIntent(byte[] bytes) throws IOException
    {
        CreateIntent intent = from(bytes, CreateIntent.class);
        if (intent == null || !ChangeArtifacts.validId(intent.changeId()) || !uuid(intent.operationId())
            || intent.requestDigest() == null || !intent.requestDigest().matches("[a-f0-9]{64}"))
        {
            throw SnapshotSourcePolicy.denied();
        }
        return intent;
    }

    private static String fingerprint(Request q) throws IOException
    {
        String content = q.base64() == null ? null : digest(payload(q.base64()));
        return digest(json(Arrays.asList(q.op(), q.id(), q.change(), q.file(), q.revision(), q.event(), q.generation(), content)));
    }

    private static byte[] payload(String base64) throws IOException
    {
        byte[] bytes = Base64.getDecoder().decode(base64);
        if (bytes.length > LIMIT) { throw SnapshotSourcePolicy.denied(); }
        return bytes;
    }

    private static boolean hasChange(byte[] bytes, String change)
    {
        var match = CHANGE_SECTION.matcher(new String(bytes, StandardCharsets.UTF_8));
        return match.find() && match.group(1).strip().equals(change == null ? "" : change) && !match.find();
    }

    private static void validate(Request q) throws IOException
    {
        if (q.op() == null || q.id() != null && !uuid(q.id()) || q.event() != null && !uuid(q.event())
            || q.generation() != null && !uuid(q.generation()) || q.change() != null && !ChangeArtifacts.validId(q.change()))
        {
            throw SnapshotSourcePolicy.denied();
        }
        boolean write = List.of("start", "save", "bind", "finish").contains(q.op());
        boolean statePayload = List.of("start", "save", "bind").contains(q.op());
        if (!write && !List.of("discoverClosed", "read").contains(q.op())
            || write && (q.id() == null || q.event() == null || q.revision() == null)
            || statePayload && (q.file() == null || q.base64() == null || q.base64().length() > ((LIMIT + 2) / 3) * 4)
            || "start".equals(q.op()) && (!STATE.equals(q.file()) || q.change() != null || !"absent".equals(q.revision()))
            || "bind".equals(q.op()) && (!STATE.equals(q.file()) || q.change() == null || q.generation() == null)
            || !statePayload && q.base64() != null || "finish".equals(q.op()) && q.file() != null
            || "discoverClosed".equals(q.op()) && (q.id() != null || q.file() != null || q.event() != null)
            || "read".equals(q.op()) && q.event() != null && q.file() != null)
        {
            throw SnapshotSourcePolicy.denied();
        }
    }

    private static boolean validFile(String path, String change)
    {
        if (path == null) { return false; }
        if (List.of(STATE, "run-log.md", "assumptions.md", "final-report.md", "checkpoint.json", INTENT).contains(path)
            || path.matches("handoffs/(?:1c-)?(research|design|dev-build|archive)\\.md")) { return true; }
        if (path.startsWith("edt-errors/"))
        {
            return change != null && path.matches("edt-errors/errors-" + Pattern.quote(change) + "-[0-9]{8}-[0-9]{6}\\.txt");
        }
        String prefix = "evidence/" + change + "/";
        return change != null && path.startsWith(prefix) && path.length() <= 240
            && Arrays.stream(path.substring(prefix.length()).split("/", -1))
                .allMatch(n -> n.matches("[A-Za-z0-9_-][A-Za-z0-9._-]{0,95}") && WindowsSourceTree.isComponent(n)
                    && !n.matches("(?i)(con|prn|aux|nul|com[1-9]|lpt[1-9])(\\..*)?"));
    }

    static boolean uuid(String id)
    {
        try { return id != null && UUID.fromString(id).toString().equals(id); }
        catch (IllegalArgumentException e) { return false; }
    }

    private static ToolResult legacyStop() { return status("existing_state").put("reason", "legacy_migration_required"); }
    private static ToolResult status(String value) { return ToolResult.success().put("status", value); }

    private static ToolResult bytesResult(ToolResult result, byte[] bytes)
    {
        return result.put("base64", Base64.getEncoder().encodeToString(bytes)).put("digest", digest(bytes));
    }

    private static ToolResult describe(Run run)
    {
        return runResult("bound", run);
    }

    private static ToolResult closedResult(Run run)
    {
        return runResult("finished", run).put("resultId", run.id())
            .put("retainUntil", Instant.ofEpochMilli(run.retainUntil()).toString());
    }

    private static ToolResult runResult(String status, Run run)
    {
        return status(status).put("runId", run.id()).put("changeId", run.change()).put("revision", run.revision())
            .put("generation", run.generation()).put("operationId", run.event()).put("documents", run.documents());
    }
}
