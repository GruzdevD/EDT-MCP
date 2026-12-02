package com.ditrix.edt.mcp.server.utils.snapshot;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Set;
import java.util.UUID;

import com.ditrix.edt.mcp.server.protocol.GsonProvider;
import com.ditrix.edt.mcp.server.protocol.McpProtocolHandler;
import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

/** Coordinates a harness transition at the common worktree lock. Revisions survive process restarts. */
public final class ChangeTransition
{
    private static final int LIMIT = 256 * 1024;
    private ChangeTransition() { }

    public record Request(String operation, String session, String generation, String purpose, String revision,
        String checkpoint) { }
    record Owner(int version, String owner_session_id, String replacement_id, String purpose) { }
    record State(Owner owner, String clientTag, long revision, String status, JsonObject checkpoint) { }

    public static ToolResult execute(ChangeArtifacts.Query q, Request r, String ownerKey) throws IOException
    {
        if (q.commitSha() != null || !ChangeArtifacts.validId(q.changeId()) || ownerKey == null || !ownerKey.matches("[0-9a-f]{64}"))
        { throw SnapshotSourcePolicy.denied(); }
        validate(r);
        return ProjectReviewHistory.withRepository(q.repoId(), q.projectName(), q.branch(), (repo, project) -> {
            ChangeArtifacts.require(project.grant().review(), q.branch(), q.changeId(), "coordinate");
            if (!q.branch().equals(repo.getFullBranch())) { throw SnapshotSourcePolicy.denied(); }
            var tree = WindowsSourceTree.load();
            Path root = repo.getWorkTree().toPath();
            try (var existing = tree.openRepositoryDirectory(root, root.resolve(ChangeArtifacts.prefix(q.changeId())), false, false))
            {
                if (existing.readIfPresent("proposal.md", ChangeArtifacts.MAX_BYTES) == null) { throw SnapshotSourcePolicy.denied(); }
                var client = McpProtocolHandler.currentAuthenticatedClient();
                if (client == null) { throw SnapshotSourcePolicy.denied(); }
                return operate(tree, repo.getDirectory().toPath(), q.changeId(), r,
                    id -> ProjectSourceManifest.contentIdOf((ReviewEvidence.owner(client, UUID.fromString(id))
                        + ":" + ownerKey).getBytes(StandardCharsets.US_ASCII)));
            }
        });
    }

    interface OwnerTag { String forId(String id) throws IOException; }

    static <T> T withCheckpointOwner(WindowsSourceTree tree, Path git, String change, String generation,
        String revision, OwnerTag tag, WindowsSourceTree.TxAction<T> action) throws IOException
    {
        if (!validGeneration(generation) || revision == null || !revision.matches("[0-9]{1,18}"))
        {
            throw SnapshotSourcePolicy.denied();
        }
        try (var parent = tree.openRepositoryDirectory(git, git.resolve("harness-replacement"), false, false);
            var lock = parent.child(change + ".lock");
            var owner = lock.pinFileIfPresent("owner.json");
            var ledger = parent.pinFileIfPresent(receipt(change, generation)))
        {
            if (owner == null || ledger == null)
            {
                throw SnapshotSourcePolicy.denied();
            }
            State state = GsonProvider.fromJson(new String(ledger.read(LIMIT), StandardCharsets.UTF_8), State.class);
            if (state == null || !"active".equals(state.status()) || !state.owner().equals(decodeOwner(owner.read(4096)))
                || !generation.equals(state.owner().replacement_id()) || !tag.forId(generation).equals(state.clientTag()))
            {
                throw SnapshotSourcePolicy.denied();
            }
            if (!Long.toString(state.revision()).equals(revision))
            {
                throw new ChangeArtifactWriter.Conflict();
            }
            return tree.transaction(action);
        }
    }

    static ToolResult operate(WindowsSourceTree tree, Path git, String change, Request r, OwnerTag tag) throws IOException
    {
        validate(r);
        if (!ChangeArtifacts.validId(change)) { throw SnapshotSourcePolicy.denied(); }
        Path parentPath = git.resolve("harness-replacement");
        boolean acquire = "acquire".equals(r.operation());
        String name = change + ".lock";
        try (var parent = tree.openRepositoryDirectory(git, parentPath, acquire, !acquire))
        {
            if (parent == null) { return status("absent"); }
            boolean created = false;
            if (acquire)
            {
                try (var prior = parent.childIfPresent(name))
                {
                    if (prior == null)
                    {
                        if (parent.readIfPresent(receipt(change, r.generation()), LIMIT) != null) { return status("generation_used"); }
                        try { Files.createDirectory(parentPath.resolve(name)); created = true; }
                        catch (FileAlreadyExistsException lostRace) { /* Inspect the winning lock below. */ }
                    }
                }
            }
            byte[] checkedOwner;
            State releasing;
            try (var lock = parent.childIfPresent(name))
            {
                checkedOwner = lock == null ? null : lock.readIfPresent("owner.json", 4096);
                Owner owner = decodeOwner(checkedOwner);
                if (created)
                {
                    owner = new Owner(1, r.session(), r.generation(), r.purpose());
                    var state = new State(owner, tag.forId(r.generation()), 0, "active", null);
                    tree.replace(parent, receipt(change,r.generation()), true, LIMIT, old -> bytes(state));
                    tree.replace(lock, "owner.json", true, 4096, old -> bytes(state.owner()));
                    return result(state);
                }
                if (lock != null && owner == null) { return status("incomplete_lock"); }
                String generation = r.generation() == null && owner != null ? owner.replacement_id() : r.generation();
                if (generation == null) { return status("absent"); }
                String filename = receipt(change, generation);
                byte[] stored = parent.readIfPresent(filename, LIMIT);
                if (stored == null) { return status(lock == null ? "absent" : "foreign_lock"); }
                State state = GsonProvider.fromJson(new String(stored, StandardCharsets.UTF_8), State.class);
                if (!tag.forId(generation).equals(state.clientTag()) || !state.owner().replacement_id().equals(generation))
                { return status("foreign_lock"); }
                if (!"read".equals(r.operation()) && (!state.owner().owner_session_id().equals(r.session())
                    || !state.owner().purpose().equals(r.purpose()))) { return status("foreign_lock"); }
                if (!state.owner().equals(owner))
                {
                    if ("releasing".equals(state.status()) && ("read".equals(r.operation()) || "release".equals(r.operation())
                        && state.revision() == Long.parseLong(r.revision()) + 1))
                    { return status("released").put("revision", state.revision()).put("checkpoint", state.checkpoint()); }
                    return status("foreign_lock");
                }
                if (acquire || "read".equals(r.operation())) { return result(state); }
                long revision = Long.parseLong(r.revision());
                JsonObject payload = r.checkpoint() == null ? null : JsonParser.parseString(r.checkpoint()).getAsJsonObject();
                boolean release = "release".equals(r.operation());
                State next = new State(state.owner(), state.clientTag(), revision + 1, release ? "releasing" : "active",
                    release ? state.checkpoint() : payload);
                if (!next.equals(state))
                {
                    if (!"active".equals(state.status()) || state.revision() != revision) { return status("revision_conflict"); }
                    tree.replace(parent, filename, false, LIMIT, previous -> {
                        if (!java.util.Arrays.equals(stored, previous)) { throw new ChangeArtifactWriter.Conflict(); }
                        return bytes(next);
                    });
                }
                if (!release) { return result(next); }
                releasing = next;
            }
            tree.releaseLock(parent, name, checkedOwner);
            return status("released").put("revision", releasing.revision()).put("checkpoint", releasing.checkpoint());
        }
    }

    private static void validate(Request r) throws IOException
    {
        if (r.operation() == null || !Set.of("read","acquire","save","release").contains(r.operation()))
        { throw SnapshotSourcePolicy.denied(); }
        boolean read = "read".equals(r.operation());
        if ((!read || r.generation() != null) && !validGeneration(r.generation())
            || !read && (!validSession(r.session()) || !validPurpose(r.purpose())))
        { throw SnapshotSourcePolicy.denied(); }
        boolean update = "release".equals(r.operation()) || "save".equals(r.operation());
        if (update != (r.revision() != null) || update && !r.revision().matches("0|[1-9][0-9]{0,16}")
            || "save".equals(r.operation()) != (r.checkpoint() != null)
            || r.checkpoint() != null && (r.checkpoint().length() > LIMIT / 2 || !JsonParser.parseString(r.checkpoint()).isJsonObject()))
        { throw SnapshotSourcePolicy.denied(); }
    }

    private static boolean validGeneration(String id)
    {
        try { return id != null && UUID.fromString(id).toString().equals(id); }
        catch (IllegalArgumentException invalid) { return false; }
    }
    private static boolean validSession(String id) { return id != null && id.matches("[A-Za-z0-9_-]{1,128}"); }
    private static boolean validPurpose(String purpose) { return "initial".equals(purpose) || "replacement".equals(purpose); }
    static Owner decodeOwner(byte[] data)
    {
        if (data == null) { return null; }
        try
        {
            JsonObject fields = JsonParser.parseString(new String(data, StandardCharsets.UTF_8)).getAsJsonObject();
            if (!fields.keySet().equals(Set.of("version","owner_session_id","replacement_id","purpose"))
                || !"1".equals(fields.get("version").toString())) { return null; }
            for (String field : Set.of("owner_session_id","replacement_id","purpose"))
            {
                if (!fields.get(field).isJsonPrimitive() || !fields.getAsJsonPrimitive(field).isString()) { return null; }
            }
            Owner owner = GsonProvider.get().fromJson(fields, Owner.class);
            return owner != null && owner.version() == 1 && validSession(owner.owner_session_id())
                && validGeneration(owner.replacement_id()) && validPurpose(owner.purpose()) ? owner : null;
        }
        catch (RuntimeException invalid) { return null; }
    }
    private static byte[] bytes(Object value) { return GsonProvider.toJson(value).getBytes(StandardCharsets.UTF_8); }
    static String receipt(String change, String generation) { return change + "." + generation + ".json"; }
    private static ToolResult status(String value) { return ToolResult.success().put("status", value); }
    private static ToolResult result(State state)
    {
        return status(state.status()).put("owner", state.owner()).put("revision", state.revision()).put("checkpoint", state.checkpoint());
    }
}
