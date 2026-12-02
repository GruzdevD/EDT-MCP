package com.ditrix.edt.mcp.server.utils.snapshot;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import org.eclipse.jgit.lib.Repository;

import com.ditrix.edt.mcp.server.protocol.GsonProvider;
import com.ditrix.edt.mcp.server.protocol.McpProtocolHandler;
import com.ditrix.edt.mcp.server.protocol.ToolResult;

/** Durable manual create intent, or a create authenticated by an active run's checkpoint. */
public final class OpenSpecIntent
{
    private static final int LIMIT = 4096;
    private static final int MAX_INTENTS = 4096;
    private static final String DIRECTORY = "openspec-intents";

    public record Request(String repoId, String projectName, String branch, String operation, String changeId,
        String operationId, String requestDigest, String runId, String ownerKey) { }

    record Intent(String repoId, String projectName, String branch, String changeId, String operationId,
        String requestDigest, String owner, boolean completed)
    {
        Intent complete()
        {
            return new Intent(repoId, projectName, branch, changeId, operationId, requestDigest, owner, true);
        }
    }

    @FunctionalInterface
    interface Owner
    {
        String of(UUID id) throws IOException;
    }

    private OpenSpecIntent() { }

    public static ToolResult execute(Request request) throws IOException
    {
        if (request.operation() == null || !Set.of("digest", "save", "read", "create", "complete").contains(request.operation())
            || (request.runId() == null) != (request.ownerKey() == null)
            || request.runId() != null && !"create".equals(request.operation()))
        {
            throw new IOException("Invalid OpenSpec intent operation.");
        }
        boolean discovery = "read".equals(request.operation()) && request.operationId() == null;
        if (discovery && (request.changeId() != null || request.requestDigest() != null)
            || !discovery && !ChangeArtifacts.validId(request.changeId()))
        {
            throw new IOException("Supply a complete create intent coordinate, or read pending intents by worktree.");
        }
        return ProjectReviewHistory.withRepository(request.repoId(), request.projectName(), request.branch(), (repo, scoped) -> {
            var grant = scoped.grant().review();
            requireRoute(repo, grant, request);
            var client = McpProtocolHandler.currentAuthenticatedClient();
            Owner owners = id -> ReviewEvidence.owner(client, id);
            if (discovery)
            {
                return discover(repo, grant, request, owners);
            }
            ChangeArtifacts.require(grant, request.branch(), request.changeId(), "create");
            UUID id = uuid(request.operationId());
            String digest = digest(request.repoId(), request.projectName(), request.branch(), request.changeId(), id);
            if ("digest".equals(request.operation()))
            {
                if (request.requestDigest() != null) { throw new IOException("Digest calculation takes a create coordinate."); }
                return outcome("digest", request.changeId(), id, digest);
            }
            if (!"read".equals(request.operation()) && !digest.equals(request.requestDigest()))
            {
                return outcome("request_conflict", request.changeId(), id, digest);
            }
            String owner = owners.of(id);
            var intent = new Intent(request.repoId(), request.projectName(), request.branch(), request.changeId(), id.toString(),
                digest, owner, false);
            try
            {
                return dispatch(repo, grant, request, id, intent);
            }
            catch (WorktreeAdmission.Conflict blocked)
            {
                return ToolResult.error(blocked.getMessage()).put("status", blocked.status());
            }
        });
    }

    private static ToolResult dispatch(Repository repo, ReviewScope grant, Request request, UUID id, Intent desired)
        throws IOException
    {
        if ("create".equals(request.operation()) && request.runId() != null)
        {
            var create = (WorktreeAdmission.CheckedSupplier<ToolResult>) () -> HarnessRun.withPendingCreate(repo,
                desired.repoId(), desired.branch(), request.ownerKey(), request.runId(), desired.changeId(),
                desired.operationId(), desired.requestDigest(), () -> apply(repo, grant, id, desired,
                    () -> reauthorize(repo, grant, request)));
            return WorktreeAdmission.runOwned(repo, desired.repoId(), ticket(desired.branch()), request.ownerKey(),
                request.runId(), create);
        }
        Intent existing = read(repo, id);
        if (existing != null && !existing.equals(desired) && !existing.equals(desired.complete()))
        {
            return outcome("request_conflict", desired.changeId(), id, desired.requestDigest());
        }
        return switch (request.operation())
        {
            case "read" -> existing == null ? outcome("absent", desired.changeId(), id, desired.requestDigest())
                : result(existing);
            case "save" -> existing != null ? result(existing) : WorktreeAdmission.run(repo, ticket(desired.branch()), () -> {
                reauthorize(repo, grant, request);
                return save(repo, id, desired);
            });
            case "create" -> {
                if (existing == null) { yield outcome("intent_required", desired.changeId(), id, desired.requestDigest()); }
                if (OpenSpecScaffold.hasCreateReceipt(repo, desired.repoId(), desired.branch(), desired.changeId(), id,
                    desired.owner()))
                {
                    yield outcome("created", desired.changeId(), id, desired.requestDigest());
                }
                yield WorktreeAdmission.run(repo, ticket(desired.branch()),
                    () -> applyManual(repo, grant, id, desired, () -> reauthorize(repo, grant, request)));
            }
            case "complete" -> {
                if (existing == null) { yield outcome("intent_required", desired.changeId(), id, desired.requestDigest()); }
                reauthorize(repo, grant, request);
                yield complete(repo, id, existing);
            }
            default -> throw new IOException("Invalid OpenSpec intent operation.");
        };
    }

    private static void reauthorize(Repository repo, ReviewScope original, Request request) throws IOException
    {
        var access = SnapshotSourcePolicy.require(request.projectName(), List.of());
        var current = ProjectReviewHistory.requireScope(access, request.repoId(), request.branch());
        if (!original.equals(current))
        {
            throw SnapshotSourcePolicy.denied();
        }
        requireRoute(repo, current, request);
        ChangeArtifacts.require(current, request.branch(), request.changeId(), "create");
    }

    static void requireRoute(Repository repo, ReviewScope grant, Request request) throws IOException
    {
        if (!request.branch().equals(repo.getFullBranch()) || !grant.contextBranches().contains(request.branch())
            || !grant.intentBranches().contains(request.branch())
            || request.runId() != null && !grant.runBranches().contains(request.branch()))
        {
            throw SnapshotSourcePolicy.denied();
        }
    }

    static ToolResult applyManual(Repository repo, ReviewScope grant, UUID id, Intent desired,
        ProjectCommitExecution.Check authorizer) throws IOException
    {
        Path git = repo.getDirectory().toPath();
        var tree = WindowsSourceTree.load();
        try (var directory = tree.openRepositoryDirectory(git, git.resolve(DIRECTORY), false, false);
            var pin = directory.pinFileIfPresent(file(id)))
        {
            if (pin == null || !desired.equals(parse(pin.read(LIMIT))))
            {
                throw SnapshotSourcePolicy.denied();
            }
            return apply(repo, grant, id, desired, authorizer);
        }
    }

    private static ToolResult apply(Repository repo, ReviewScope grant, UUID id, Intent desired,
        ProjectCommitExecution.Check authorizer) throws IOException
    {
        return OpenSpecScaffold.create(repo, grant, desired.changeId(), id, desired.owner(), authorizer)
            .put("requestDigest", desired.requestDigest());
    }

    static ToolResult save(Repository repo, UUID id, Intent desired) throws IOException
    {
        WindowsSourceTree tree = WindowsSourceTree.load();
        Path git = repo.getDirectory().toPath();
        try (var directory = tree.openRepositoryDirectory(git, git.resolve(DIRECTORY), true, false))
        {
            Intent before = parse(directory.readIfPresent(file(id), LIMIT));
            if (before != null)
            {
                return before.equals(desired) || before.equals(desired.complete()) ? result(before)
                    : outcome("request_conflict", desired.changeId(), id, desired.requestDigest());
            }
            if (directory.entries(MAX_INTENTS + 1).size() >= MAX_INTENTS)
            {
                return outcome("intent_limit", desired.changeId(), id, desired.requestDigest());
            }
            tree.replace(directory, file(id), true, LIMIT, absent -> serialize(desired));
            return result(desired);
        }
    }

    static ToolResult complete(Repository repo, UUID id, Intent before) throws IOException
    {
        OpenSpecScaffold.requireCreateReceipt(repo, before.repoId(), before.branch(), before.changeId(), id, before.owner());
        if (before.completed()) { return result(before); }
        byte[] encoded = serialize(before.complete());
        Path git = repo.getDirectory().toPath();
        var tree = WindowsSourceTree.load();
        try (var directory = tree.openRepositoryDirectory(git, git.resolve(DIRECTORY), false, false))
        {
            tree.replace(directory, file(id), false, LIMIT, actual -> {
                if (Arrays.equals(actual, encoded)) { return actual; }
                if (!before.equals(parse(actual))) { throw new ChangeArtifactWriter.Conflict(); }
                return encoded;
            });
        }
        return result(before.complete());
    }

    static Intent read(Repository repo, UUID id) throws IOException
    {
        Path git = repo.getDirectory().toPath();
        var tree = WindowsSourceTree.load();
        try (var directory = tree.openRepositoryDirectory(git, git.resolve(DIRECTORY), false, true))
        {
            return directory == null ? null : parse(directory.readIfPresent(file(id), LIMIT));
        }
    }

    static ToolResult discover(Repository repo, ReviewScope grant, Request request, Owner owners) throws IOException
    {
        Path git = repo.getDirectory().toPath();
        var tree = WindowsSourceTree.load();
        try (var directory = tree.openRepositoryDirectory(git, git.resolve(DIRECTORY), false, true))
        {
            if (directory == null) { return ToolResult.success().put("status", "absent"); }
            var matches = new ArrayList<Intent>();
            for (var entry : directory.entries(MAX_INTENTS + 1))
            {
                String name = entry.name();
                if (!name.matches("[0-9a-f-]{36}\\.json")) { continue; }
                UUID id = uuid(name.substring(0, 36));
                var intent = parse(directory.readIfPresent(name, LIMIT));
                if (intent == null || intent.completed() || !request.repoId().equals(intent.repoId())
                    || !request.projectName().equals(intent.projectName()) || !request.branch().equals(intent.branch())
                    || !id.toString().equals(intent.operationId()) || !grant.allows(request.branch(), intent.changeId(), "create")
                    || !owners.of(id).equals(intent.owner()))
                {
                    continue;
                }
                matches.add(intent);
            }
            if (matches.size() == 1) { return result(matches.get(0)); }
            var outcome = ToolResult.success().put("status", matches.isEmpty() ? "absent" : "ambiguous");
            if (!matches.isEmpty())
            {
                outcome.put("intents", matches.stream().map(intent -> Map.of("changeId", intent.changeId(),
                    "operationId", intent.operationId(), "requestDigest", intent.requestDigest())).toList());
            }
            return outcome;
        }
    }

    static String digest(String repoId, String projectName, String branch, String change, UUID operationId)
    {
        return ProjectSourceManifest.contentIdOf(serialize(List.of("openspec-create/v1", repoId, projectName,
            branch, change, operationId.toString())));
    }

    static UUID uuid(String input) throws IOException
    {
        if (input == null || !input.matches("[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}"))
        {
            throw new IOException("Expected a canonical operation UUID.");
        }
        return UUID.fromString(input);
    }

    static String ticket(String branch)
    {
        String prefix = OpenSpecLifecycle.ticketPrefix(Repository.shortenRefName(branch));
        return prefix.isEmpty() ? null : prefix.substring(1, prefix.length() - 2);
    }

    private static String file(UUID id) { return id + ".json"; }

    private static Intent parse(byte[] raw)
    {
        return raw == null ? null : GsonProvider.fromJson(new String(raw, StandardCharsets.UTF_8), Intent.class);
    }

    private static byte[] serialize(Object value)
    {
        return GsonProvider.toJson(value).getBytes(StandardCharsets.UTF_8);
    }

    private static ToolResult result(Intent intent)
    {
        return ToolResult.success().put("status", intent.completed() ? "completed" : "pending")
            .put("changeId", intent.changeId()).put("operationId", intent.operationId())
            .put("requestDigest", intent.requestDigest());
    }

    private static ToolResult outcome(String status, String change, UUID id, String digest)
    {
        return ToolResult.success().put("status", status).put("changeId", change).put("operationId", id.toString())
            .put("requestDigest", digest);
    }
}
