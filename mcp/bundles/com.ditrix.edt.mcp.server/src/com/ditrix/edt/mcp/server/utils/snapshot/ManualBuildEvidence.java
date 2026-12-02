/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitrixNew)
 * Licensed under AGPL-3.0-or-later
 */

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

import org.eclipse.jgit.lib.Repository;

import com.ditrix.edt.mcp.server.protocol.GsonProvider;
import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.transport.HttpTransport.AuthenticatedClient;

/** Manual evidence has durable receipts without acquiring or updating an autonomous run. */
public final class ManualBuildEvidence
{
    private static final int FILE_LIMIT = ChangeArtifacts.MAX_BYTES;
    private static final int LEDGER_LIMIT = ChangeArtifacts.MAX_BYTES;
    private static final int SCOPE_BYTES = 16 * 1024 * 1024;
    private static final int MAX_FILES = 128;
    private static final Duration RETENTION = Duration.ofDays(7);
    private static final String MANIFEST = "materials.json";

    public record Key(String kind, String itemId)
    {
        String file(String changeId) throws IOException
        {
            if ("diagnostic".equals(kind) && itemId != null && itemId.matches("[0-9]{8}-[0-9]{6}"))
            {
                return "openspec/.autopilot/edt-errors/errors-" + changeId + "-" + itemId + ".txt";
            }
            if (!List.of("raw", "probe", "checkpoint").contains(kind) || !ChangeArtifacts.validId(itemId))
            {
                throw new IOException("Expected a typed manual evidence kind and itemId.");
            }
            return "openspec/.autopilot/evidence/" + changeId + "/" + kind + "-" + itemId + ".json";
        }
    }

    public record Write(ChangeArtifacts.Query query, Key key, String expectedRevision, String operationId,
        String base64, String ownerKey, String generation, String coordinateRevision) { }

    record Material(String kind, String itemId, String path, String revision, String digest, int bytes, long retainUntil) { }
    record Receipt(String owner, String requestDigest, Material material) { }

    private ManualBuildEvidence()
    {
    }

    public static ToolResult write(Write request) throws IOException
    {
        var q = request.query();
        if (!ChangeArtifacts.validId(q.changeId()) || request.expectedRevision() == null || request.base64() == null
            || request.base64().length() > ((FILE_LIMIT + 2) / 3) * 4 || request.operationId() == null)
        {
            throw SnapshotSourcePolicy.denied();
        }
        UUID operationId = UUID.fromString(request.operationId());
        if (!operationId.toString().equals(request.operationId()))
        {
            throw SnapshotSourcePolicy.denied();
        }
        String relative = request.key().file(q.changeId());
        byte[] payload = Base64.getDecoder().decode(request.base64());
        if (payload.length > FILE_LIMIT)
        {
            throw new IOException("Manual evidence exceeds the file byte limit.");
        }
        boolean checkpoint = "checkpoint".equals(request.key().kind());
        if (checkpoint && (request.ownerKey() == null || !request.ownerKey().matches("[a-f0-9]{64}"))
            || !checkpoint && (request.ownerKey() != null || request.generation() != null || request.coordinateRevision() != null))
        {
            throw SnapshotSourcePolicy.denied();
        }
        var access = SnapshotSourcePolicy.require(q.projectName(), List.of());
        var grant = ProjectReviewHistory.requireScope(access, q.repoId(), q.branch());
        ChangeArtifacts.require(grant, q.branch(), q.changeId(), "report");
        if (checkpoint)
        {
            ChangeArtifacts.require(grant, q.branch(), q.changeId(), "coordinate");
        }
        String owner = ReviewEvidence.owner(access.client(), operationId);
        return ProjectSourceManifest.withCommitRepository(access.tree(), Path.of(grant.workTree()), (repo, release) -> {
            requireChange(access.tree(), repo, q);
            return store(access.tree(), repo, request, relative, payload, owner, access.client(), Clock.systemUTC(),
                () -> {
                    var now = SnapshotSourcePolicy.require(q.projectName(), List.of());
                    var current = ProjectReviewHistory.requireScope(now, q.repoId(), q.branch());
                    if (!grant.equals(current)) { throw SnapshotSourcePolicy.denied(); }
                    ChangeArtifacts.require(current, q.branch(), q.changeId(), "report");
                    if (checkpoint) { ChangeArtifacts.require(current, q.branch(), q.changeId(), "coordinate"); }
                });
        });
    }

    static ToolResult store(WindowsSourceTree tree, Repository repo, Write request, String relative, byte[] payload,
        String owner, AuthenticatedClient client, Clock clock, ProjectCommitExecution.Check authorizer) throws IOException
    {
        Path git = repo.getDirectory().toPath();
        Path root = repo.getWorkTree().toPath();
        Path target = root.resolve(relative);
        String name = target.getFileName().toString();
        String digest = ProjectSourceManifest.contentIdOf(payload);
        String operationDigest = hash(Arrays.asList(relative, request.expectedRevision(), digest, request.generation(),
            request.coordinateRevision(), request.ownerKey()));
        try (var ledger = tree.openRepositoryDirectory(git, ledgerPath(git, request.query()), true, false);
            var work = tree.openProject(root.toString()); var metadata = work.gitWriteDirectory())
        {
            String receiptName = request.operationId() + ".json";
            byte[] saved = ledger.readIfPresent(receiptName, FILE_LIMIT);
            if (saved != null)
            {
                var previous = GsonProvider.fromJson(new String(saved, StandardCharsets.UTF_8), Receipt.class);
                if (!owner.equals(previous.owner()) || !operationDigest.equals(previous.requestDigest()))
                {
                    throw new ChangeArtifactWriter.Conflict();
                }
                authorizer.run();
                return receipt(request.operationId(), previous.material());
            }
            requireIgnored(repo, request.query().branch(), relative);
            byte[] prior = ledger.readIfPresent(MANIFEST, LEDGER_LIMIT);
            var manifest = manifest(prior);
            Material former = manifest.get(relative);
            if (!Objects.equals(former == null ? "absent" : former.revision(), request.expectedRevision()))
            {
                throw new ChangeArtifactWriter.Conflict();
            }
            var material = new Material(request.key().kind(), request.key().itemId(), relative,
                hash(List.of(request.operationId(), operationDigest)), digest, payload.length,
                clock.instant().plus(RETENTION).toEpochMilli());
            manifest.put(relative, material);
            List<Material> retired = new ArrayList<>();
            if ("diagnostic".equals(material.kind()))
            {
                var diagnostics = manifest.values().stream().filter(entry -> "diagnostic".equals(entry.kind()))
                    .sorted(Comparator.comparingLong(Material::retainUntil).thenComparing(Material::itemId)).toList();
                for (int i = 0; i < diagnostics.size() - 2; i++)
                {
                    Material entry = diagnostics.get(i);
                    if (entry.equals(material)) { throw new ChangeArtifactWriter.Conflict(); }
                    requireIgnored(repo, request.query().branch(), entry.path());
                    manifest.remove(entry.path());
                    retired.add(entry);
                }
            }
            if (manifest.size() > MAX_FILES || manifest.values().stream().mapToLong(Material::bytes).sum() > SCOPE_BYTES)
            {
                throw new IOException("Manual build evidence exceeds the change quota.");
            }
            byte[] next = encode(manifest.values());
            Path folder = target.getParent();
            Path ref = git.resolve(request.query().branch());
            try (var directory = tree.openRepositoryDirectory(root, folder, true, false);
                var refDirectory = tree.openRepositoryDirectory(git, ref.getParent(), true, false))
            {
                WindowsSourceTree.TxAction<ToolResult> update = tx -> {
                    try (var head = tree.reserve(tx, metadata, "HEAD.lock");
                        var index = tree.reserve(tx, metadata, "index.lock");
                        var packed = tree.reserve(tx, metadata, "packed-refs.lock");
                        var branch = tree.reserve(tx, refDirectory, ref.getFileName() + ".lock"))
                    {
                        authorizer.run();
                        requireIgnored(repo, request.query().branch(), relative);
                        for (Material retiring : retired)
                        {
                            requireIgnored(repo, request.query().branch(), retiring.path());
                            tree.deleteChecked(tx, directory, Path.of(retiring.path()).getFileName().toString(),
                                FILE_LIMIT, bytes -> verified(bytes, retiring));
                        }
                        tree.write(tx, directory, name, former == null, FILE_LIMIT, bytes -> {
                            if (former != null) { verified(bytes, former); }
                            return payload;
                        });
                        tree.write(tx, ledger, MANIFEST, prior == null, LEDGER_LIMIT, bytes -> {
                            if (!Arrays.equals(prior, bytes)) { throw new ChangeArtifactWriter.Conflict(); }
                            return next;
                        });
                        tree.write(tx, ledger, receiptName, true, FILE_LIMIT,
                            bytes -> encode(new Receipt(owner, operationDigest, material)));
                        authorizer.run();
                    }
                    return receipt(request.operationId(), material);
                };
                if ("checkpoint".equals(material.kind()))
                {
                    return ChangeTransition.withCheckpointOwner(tree, git, request.query().changeId(),
                        request.generation(), request.coordinateRevision(), generation -> ProjectSourceManifest.contentIdOf(
                            (ReviewEvidence.owner(client, UUID.fromString(generation)) + ":" + request.ownerKey())
                                .getBytes(StandardCharsets.US_ASCII)), update);
                }
                return tree.transaction(update);
            }
        }
    }

    public static ToolResult read(ChangeArtifacts.Query q, Key key) throws IOException
    {
        return ProjectReviewHistory.withRepository(q.repoId(), q.projectName(), q.branch(), (repo, project) -> {
            ChangeArtifacts.require(project.grant().review(), q.branch(), q.changeId(), "read");
            var tree = WindowsSourceTree.load();
            requireChange(tree, repo, q);
            return readAt(tree, repo, q, key, Clock.systemUTC());
        });
    }

    static ToolResult readAt(WindowsSourceTree tree, Repository repo, ChangeArtifacts.Query q, Key key, Clock clock)
        throws IOException
    {
        Path git = repo.getDirectory().toPath();
        try (var ledger = tree.openRepositoryDirectory(git, ledgerPath(git, q), false, true))
        {
            var entries = manifest(ledger == null ? null : ledger.readIfPresent(MANIFEST, LEDGER_LIMIT));
            Instant now = clock.instant();
            if (key == null)
            {
                return ToolResult.success().put("complete", true).put("entries", entries.values().stream()
                    .filter(material -> now.toEpochMilli() < material.retainUntil()).toList());
            }
            var material = entries.get(key.file(q.changeId()));
            if (material == null)
            {
                return ToolResult.success().put("complete", false).put("reason", "absent");
            }
            if (now.toEpochMilli() >= material.retainUntil())
            {
                return ToolResult.success().put("complete", false).put("reason", "retention_expired");
            }
            requireIgnored(repo, q.branch(), material.path());
            Path root = repo.getWorkTree().toPath();
            Path path = root.resolve(material.path());
            try (var dir = tree.openRepositoryDirectory(root, path.getParent(), false, false))
            {
                byte[] bytes = verified(dir.readIfPresent(path.getFileName().toString(), FILE_LIMIT), material);
                return ToolResult.success().put("complete", true).put("material", material)
                    .put("base64", Base64.getEncoder().encodeToString(bytes));
            }
        }
    }

    private static void requireChange(WindowsSourceTree tree, Repository repo, ChangeArtifacts.Query q) throws IOException
    {
        if (q.commitSha() != null || !q.branch().equals(repo.getFullBranch()))
        {
            throw SnapshotSourcePolicy.denied();
        }
        var disk = new ChangeArtifacts.Disk(tree, repo, repo.getWorkTree().toPath().resolve(ChangeArtifacts.prefix(q.changeId())));
        if (disk.bytes("proposal.md") == null)
        {
            throw SnapshotSourcePolicy.denied();
        }
    }

    private static void requireIgnored(Repository repo, String ref, String path) throws IOException
    {
        repo.getRefDatabase().refresh();
        if (!ref.equals(repo.getFullBranch()) || GitPathBoundary.tracked(repo, path)
            || !HarnessBootstrap.ignored(repo.getWorkTree().toPath(), path))
        {
            throw new IOException("Manual evidence destination must be untracked and ignored by Git.");
        }
    }

    private static Path ledgerPath(Path git, ChangeArtifacts.Query q)
    {
        return git.resolve("manual-build-evidence").resolve(hash(List.of(q.repoId(), q.branch(), q.changeId())));
    }

    private static LinkedHashMap<String, Material> manifest(byte[] bytes)
    {
        var manifest = new LinkedHashMap<String, Material>();
        if (bytes != null)
        {
            var values = GsonProvider.fromJson(new String(bytes, StandardCharsets.UTF_8), Material[].class);
            for (Material material : values) { manifest.put(material.path(), material); }
        }
        return manifest;
    }

    private static byte[] verified(byte[] bytes, Material material) throws IOException
    {
        if (bytes == null || bytes.length != material.bytes() || !ProjectSourceManifest.contentIdOf(bytes).equals(material.digest()))
        {
            throw new ChangeArtifactWriter.Conflict();
        }
        return bytes;
    }

    private static byte[] encode(Object value)
    {
        return GsonProvider.toJson(value).getBytes(StandardCharsets.UTF_8);
    }

    private static String hash(Object value)
    {
        return ProjectSourceManifest.contentIdOf(encode(value));
    }

    private static ToolResult receipt(String operationId, Material material)
    {
        return ToolResult.success().put("operationId", operationId).put("material", material);
    }
}
