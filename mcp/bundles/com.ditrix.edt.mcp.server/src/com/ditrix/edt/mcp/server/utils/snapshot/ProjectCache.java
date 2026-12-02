package com.ditrix.edt.mcp.server.utils.snapshot;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;

import org.eclipse.jgit.lib.Repository;

import com.ditrix.edt.mcp.server.protocol.GsonProvider;
import com.ditrix.edt.mcp.server.protocol.McpProtocolHandler;
import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

/** One typed resolver entry, with a CAS and receipt in the same NTFS transaction. */
public final class ProjectCache
{
    static final int FILE_LIMIT = 256 * 1024;
    static final int ENTRY_LIMIT = 32 * 1024;
    private static final int RECEIPT_LIMIT = 2 * ENTRY_LIMIT;
    private static final String FILE = ".project-cache.json";
    private static final String GIT_PATH = "openspec/" + FILE;
    private static final String RECEIPTS = "openspec-cache-receipts";

    public record Request(String repoId, String projectName, String branch, String projectKey, String operation,
        String expectedRevision, String operationId, String entry, String ownerKey, String runId) { }

    record Entry(JsonObject value, String digest, String revision) { }
    private record Receipt(String owner, String requestDigest, Entry entry) { }

    private ProjectCache() { }

    public static ToolResult execute(Request request) throws IOException
    {
        boolean read = "read".equals(request.operation());
        if (!validKey(request.projectKey()) || !read && !"update".equals(request.operation())
            || read && (request.entry() != null || request.expectedRevision() != null || request.operationId() != null
                || request.ownerKey() != null || request.runId() != null)
            || (request.ownerKey() == null) != (request.runId() == null))
        {
            throw new IOException("Invalid project cache request.");
        }
        if (!read && (request.entry() == null || request.expectedRevision() == null || request.operationId() == null
            || !request.expectedRevision().matches("(?:absent|[0-9a-f]{64})")))
        {
            throw new IOException("Cache update requires entry, expectedRevision, and operationId.");
        }
        if (!read && request.entry().getBytes(StandardCharsets.UTF_8).length > ENTRY_LIMIT)
        {
            return status("entry_too_large");
        }
        return ProjectReviewHistory.withRepository(request.repoId(), request.projectName(), request.branch(), (repo, scoped) -> {
            ReviewScope grant = scoped.grant().review();
            if (!request.branch().equals(repo.getFullBranch()) || !(read ? grant.cacheRead() : grant.cacheWrite())
                || request.runId() != null && !grant.runBranches().contains(request.branch()))
            {
                throw SnapshotSourcePolicy.denied();
            }
            if (read)
            {
                return read(repo, request);
            }
            UUID id = OpenSpecIntent.uuid(request.operationId());
            var patch = JsonParser.parseString(request.entry()).getAsJsonObject();
            validatePatch(request, patch);
            String owner = ReviewEvidence.owner(McpProtocolHandler.currentAuthenticatedClient(), id);
            String requestDigest = hash(List.of(address(request), request.expectedRevision(), canonical(patch)));
            ToolResult previous = replay(repo, request, id, owner, requestDigest);
            if (previous != null)
            {
                return previous;
            }
            var coordinatedUpdate = (WorktreeAdmission.CheckedSupplier<ToolResult>) () -> {
                var access = SnapshotSourcePolicy.require(request.projectName(), List.of());
                if (!grant.equals(ProjectReviewHistory.requireScope(access, request.repoId(), request.branch())))
                {
                    throw SnapshotSourcePolicy.denied();
                }
                return update(repo, request, id, owner, requestDigest, patch);
            };
            String ticket = OpenSpecIntent.ticket(request.branch());
            try
            {
                return request.runId() == null ? WorktreeAdmission.run(repo, ticket, coordinatedUpdate)
                    : WorktreeAdmission.runOwned(repo, request.repoId(), ticket, request.ownerKey(), request.runId(),
                        coordinatedUpdate);
            }
            catch (WorktreeAdmission.Conflict blocked)
            {
                return ToolResult.error(blocked.getMessage()).put("status", blocked.status());
            }
        });
    }

    static ToolResult read(Repository repo, Request request) throws IOException
    {
        String unsafe = visibility(repo, request.branch());
        if (unsafe != null)
        {
            return status(unsafe);
        }
        Path root = repo.getWorkTree().toPath();
        var tree = WindowsSourceTree.load();
        try (var directory = tree.openRepositoryDirectory(root, root.resolve("openspec"), false, false))
        {
            Entry entry = current(request, readCache(directory));
            return entry == null ? status("absent").put("revision", "absent") : response(request, "present", entry);
        }
        catch (CacheLimit limit)
        {
            return status(limit.status);
        }
    }

    static ToolResult update(Repository repo, Request request, UUID id, String owner, String requestDigest,
        JsonObject patch) throws IOException
    {
        String unsafe = visibility(repo, request.branch());
        if (unsafe != null)
        {
            return status(unsafe);
        }
        ToolResult previous = replay(repo, request, id, owner, requestDigest);
        if (previous != null)
        {
            return previous;
        }
        WindowsSourceTree tree = WindowsSourceTree.load();
        Path root = repo.getWorkTree().toPath(), git = repo.getDirectory().toPath();
        try (var directory = tree.openRepositoryDirectory(root, root.resolve("openspec"), false, false))
        {
            byte[] before = readCache(directory);
            JsonObject cache = parse(before);
            Entry existing = current(request, before);
            if (!(existing == null ? "absent" : existing.revision()).equals(request.expectedRevision()))
            {
                return status("revision_conflict");
            }
            JsonObject updated = merge(existing == null ? new JsonObject() : existing.value().deepCopy(), patch);
            requireText(updated.get("edtProject"), 255);
            Entry entry = entry(request, updated);
            cache.add(request.projectKey(), updated);
            byte[] next = json(cache);
            if (next.length > FILE_LIMIT)
            {
                return status("cache_too_large");
            }
            Path ref = git.resolve(request.branch());
            try (var work = tree.openProject(root.toString()); var metadata = work.gitWriteDirectory();
                var refDirectory = tree.openRepositoryDirectory(git, ref.getParent(), true, false);
                var receipts = tree.openRepositoryDirectory(git, git.resolve(RECEIPTS), true, false))
            {
                return tree.transaction(tx -> {
                    try (var head = tree.reserve(tx, metadata, "HEAD.lock");
                        var index = tree.reserve(tx, metadata, "index.lock");
                        var packed = tree.reserve(tx, metadata, "packed-refs.lock");
                        var branch = tree.reserve(tx, refDirectory, ref.getFileName() + ".lock"))
                    {
                        String latest = visibility(repo, request.branch());
                        if (latest != null)
                        {
                            return status(latest);
                        }
                        tree.write(tx, directory, FILE, before == null, FILE_LIMIT, actual -> {
                            if (!Arrays.equals(before, actual)) { throw new ChangeArtifactWriter.Conflict(); }
                            return next;
                        });
                        byte[] bytes = json(new Receipt(owner, requestDigest, entry));
                        tree.write(tx, receipts, id + ".json", true, RECEIPT_LIMIT, ignored -> bytes);
                        return response(request, "updated", entry);
                    }
                });
            }
        }
        catch (CacheLimit limit)
        {
            return status(limit.status);
        }
    }

    static ToolResult replay(Repository repo, Request request, UUID id, String owner, String requestDigest)
        throws IOException
    {
        Path git = repo.getDirectory().toPath();
        WindowsSourceTree tree = WindowsSourceTree.load();
        try (var receipts = tree.openRepositoryDirectory(git, git.resolve(RECEIPTS), false, true))
        {
            byte[] raw = receipts == null ? null : receipts.readIfPresent(id + ".json", RECEIPT_LIMIT);
            if (raw == null) { return null; }
            var receipt = GsonProvider.fromJson(new String(raw, StandardCharsets.UTF_8), Receipt.class);
            if (!owner.equals(receipt.owner()) || !requestDigest.equals(receipt.requestDigest()))
            {
                return status("request_conflict");
            }
            return response(request, "updated", receipt.entry());
        }
    }

    private static boolean validKey(String key)
    {
        return key != null && !key.isBlank() && key.length() <= 255
            && key.chars().noneMatch(ch -> Character.isISOControl(ch));
    }

    private static String visibility(Repository repo, String branch) throws IOException
    {
        repo.getRefDatabase().refresh();
        if (!branch.equals(repo.getFullBranch())) { throw SnapshotSourcePolicy.denied(); }
        if (repo.resolve("HEAD^{tree}") == null) { throw SnapshotSourcePolicy.denied(); }
        if (GitPathBoundary.tracked(repo, GIT_PATH))
        {
            return "tracked";
        }
        return HarnessBootstrap.ignored(repo.getWorkTree().toPath(), GIT_PATH) ? null : "not_ignored";
    }

    private static byte[] readCache(WindowsSourceTree.Directory directory) throws IOException
    {
        try
        {
            return directory.readIfPresent(FILE, FILE_LIMIT);
        }
        catch (IOException failure)
        {
            // A read rejected by the native file handle is a closed path. It must not create a replacement.
            throw new CacheLimit("cache_unavailable_or_too_large");
        }
    }

    static Entry current(Request request, byte[] bytes) throws IOException
    {
        if (bytes != null && bytes.length > FILE_LIMIT)
        {
            throw new CacheLimit("cache_too_large");
        }
        JsonElement value = parse(bytes).get(request.projectKey());
        if (value == null) { return null; }
        if (value.isJsonPrimitive() && value.getAsJsonPrimitive().isString())
        {
            JsonObject old = new JsonObject();
            old.add("edtProject", value);
            return entry(request, old);
        }
        if (!value.isJsonObject())
        {
            throw new IOException("The selected project cache entry is invalid.");
        }
        return entry(request, value.getAsJsonObject());
    }

    private static Entry entry(Request request, JsonObject value) throws IOException
    {
        byte[] bytes = json(canonical(value));
        if (bytes.length > ENTRY_LIMIT)
        {
            throw new CacheLimit("entry_too_large");
        }
        String digest = ProjectSourceManifest.contentIdOf(bytes);
        return new Entry(value, digest, hash(List.of(address(request), digest)));
    }

    static JsonObject merge(JsonObject old, JsonObject patch)
    {
        for (var field : patch.entrySet())
        {
            JsonElement prior = old.get(field.getKey());
            JsonElement next = field.getValue();
            if (prior != null && prior.isJsonObject() && next.isJsonObject())
            {
                merge(prior.getAsJsonObject(), next.getAsJsonObject());
            }
            else
            {
                old.add(field.getKey(), next.deepCopy());
            }
        }
        return old;
    }

    static void validatePatch(Request request, JsonObject patch) throws IOException
    {
        if (patch.size() == 0 || !Set.of("edtProject", "route", "smokeSubsystem", "confluence", "consumerConfigs",
            "contractPages").containsAll(patch.keySet()))
        {
            throw new IOException("The update must contain known project cache fields.");
        }
        for (var item : patch.entrySet())
        {
            JsonElement field = item.getValue();
            switch (item.getKey())
            {
                case "edtProject" -> requireText(field, 255);
                case "route" -> {
                    var route = textObject(field, Set.of("repoId", "branch", "projectName"));
                    for (var coordinate : Map.of("repoId", request.repoId(), "branch", request.branch(),
                        "projectName", request.projectName()).entrySet())
                    {
                        if (route.has(coordinate.getKey())
                            && !coordinate.getValue().equals(route.get(coordinate.getKey()).getAsString()))
                        {
                            throw new IOException("Cached route differs from the authorized worktree.");
                        }
                    }
                }
                case "smokeSubsystem" -> {
                    if (!field.isJsonNull()) { textObject(field, Set.of("added", "modified", "controlled")); }
                }
                case "confluence" -> textObject(field, Set.of("spaceKey", "rootId"));
                case "consumerConfigs" -> textList(field, Set.of("name", "edtProject"));
                case "contractPages" -> textList(field, Set.of("system", "page"));
                default -> throw new IOException("Unrecognized project cache field.");
            }
        }
    }

    private static JsonObject textObject(JsonElement value, Set<String> fields) throws IOException
    {
        if (!value.isJsonObject() || !fields.containsAll(value.getAsJsonObject().keySet()))
        {
            throw new IOException("Invalid project cache object fields.");
        }
        JsonObject object = value.getAsJsonObject();
        for (var entry : object.entrySet()) { requireText(entry.getValue(), 2048); }
        return object;
    }

    private static void textList(JsonElement value, Set<String> fields) throws IOException
    {
        if (!value.isJsonArray() || value.getAsJsonArray().size() > 128)
        {
            throw new IOException("Invalid project cache list.");
        }
        for (var element : value.getAsJsonArray())
        {
            if (!textObject(element, fields).keySet().equals(fields))
            {
                throw new IOException("Incomplete project cache list entry.");
            }
        }
    }

    private static void requireText(JsonElement value, int max) throws IOException
    {
        if (value == null || !value.isJsonPrimitive() || !value.getAsJsonPrimitive().isString()
            || value.getAsString().isBlank() || value.getAsString().length() > max
            || value.getAsString().chars().anyMatch(Character::isISOControl))
        {
            throw new IOException("Project cache values require bounded nonempty strings.");
        }
    }

    private static JsonObject parse(byte[] bytes) throws IOException
    {
        return bytes == null ? new JsonObject()
            : JsonParser.parseString(StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString())
                .getAsJsonObject();
    }

    private static Object canonical(JsonElement value)
    {
        if (value.isJsonObject())
        {
            var sorted = new TreeMap<String, Object>();
            value.getAsJsonObject().entrySet().forEach(entry -> sorted.put(entry.getKey(), canonical(entry.getValue())));
            return sorted;
        }
        if (value.isJsonArray())
        {
            var list = new java.util.ArrayList<Object>();
            value.getAsJsonArray().forEach(element -> list.add(canonical(element)));
            return list;
        }
        return value;
    }

    private static List<String> address(Request request)
    {
        return List.of(request.repoId(), request.projectName(), request.branch(), request.projectKey());
    }

    private static byte[] json(Object value)
    {
        return GsonProvider.toJson(value).getBytes(StandardCharsets.UTF_8);
    }

    private static String hash(Object value)
    {
        return ProjectSourceManifest.contentIdOf(json(value));
    }

    private static ToolResult response(Request request, String status, Entry entry)
    {
        return status(status).put("repoId", request.repoId()).put("projectName", request.projectName())
            .put("branch", request.branch()).put("projectKey", request.projectKey())
            .put("operationId", request.operationId()).put("entry", entry.value())
            .put("digest", entry.digest()).put("revision", entry.revision());
    }

    private static ToolResult status(String value)
    {
        return ToolResult.success().put("status", value);
    }

    private static final class CacheLimit extends IOException
    {
        private static final long serialVersionUID = 1L;
        final String status;

        CacheLimit(String status) { this.status = status; }
    }
}
