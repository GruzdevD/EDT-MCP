/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils.snapshot;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.channels.OverlappingFileLockException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.UUID;

import com.ditrix.edt.mcp.server.protocol.GsonProvider;
import com.ditrix.edt.mcp.server.utils.snapshot.ProjectCommitExecution.Prepared;
import com.ditrix.edt.mcp.server.utils.snapshot.SnapshotSourcePolicy.Grant;

/** Process-persistent receipts in the trusted plugin state directory. */
final class ProjectCommitJournal implements AutoCloseable
{
    private static final int MAX_BYTES = 2 * 1024 * 1024;
    private static final int MAX_ENTRIES = 64;
    private static final Duration RESULT_TTL = Duration.ofMinutes(10);
    private static final Duration ARCHIVE_TTL = Duration.ofDays(7);

    enum Phase { PREPARED, PUBLISHED, COMMITTED }

    record ArchiveRoute(String repoId, String projectName, String changeId, String validationReceiptId)
    {
        boolean matches(ChangeArtifacts.Query q)
        {
            return repoId.equals(q.repoId()) && projectName.equals(q.projectName()) && changeId.equals(q.changeId());
        }
    }

    record Scope(String workTree, List<Grant> grants, List<Grant> selected, BuildReview build,boolean atomicPhase,
        ArchiveRoute archive)
    {
        Scope(String workTree,List<Grant> grants,List<Grant> selected,BuildReview build,boolean atomicPhase)
        {
            this(workTree,grants,selected,build,atomicPhase,null);
        }

        Scope(String workTree,List<Grant> grants,List<Grant> selected,BuildReview build)
        {
            this(workTree,grants,selected,build,false);
        }

        Scope(String workTree, List<Grant> grants, List<Grant> selected)
        {
            this(workTree, grants, selected, null);
        }

        Duration retention() { return build == null && archive == null ? RESULT_TTL : ARCHIVE_TTL; }
    }

    record Receipt(String owner, Scope scope, Prepared prepared, Phase phase, long expiresAt)
    {
        Receipt transition(Phase next, Clock clock)
        {
            return new Receipt(owner, scope, prepared, next, clock.instant().plus(scope.retention()).toEpochMilli());
        }
    }

    private final Path root;
    private final FileChannel channel;
    private final FileLock lock;
    private final Clock clock;

    private ProjectCommitJournal(Path root, FileChannel channel, FileLock lock, Clock clock)
    {
        this.root = root;
        this.channel = channel;
        this.lock = lock;
        this.clock = clock;
    }

    static ProjectCommitJournal open(Path root, Clock clock) throws IOException
    {
        Files.createDirectories(root);
        FileChannel channel = FileChannel.open(root.resolve("journal.lock"), StandardOpenOption.WRITE,
            StandardOpenOption.CREATE);
        boolean acquired = false;
        try
        {
            FileLock lock = channel.tryLock();
            if (lock == null)
            {
                throw busy();
            }
            acquired = true;
            return new ProjectCommitJournal(root, channel, lock, clock);
        }
        catch (OverlappingFileLockException e)
        {
            throw busy();
        }
        finally
        {
            if (!acquired)
            {
                channel.close();
            }
        }
    }

    private static IOException busy()
    {
        return new IOException("A project commit is in progress. Retry the same plan shortly.");
    }

    byte[] ownershipSecret() throws IOException
    {
        Path key = root.resolve("owner.key");
        if (Files.notExists(key))
        {
            byte[] secret = new byte[32];
            new SecureRandom().nextBytes(secret);
            replace(key, secret);
        }
        if (Files.size(key) != 32)
        {
            throw new IOException("The project commit journal is unavailable.");
        }
        return Files.readAllBytes(key);
    }

    Receipt find(UUID id, String owner) throws IOException
    {
        Receipt receipt = read(path(id));
        if (receipt == null)
        {
            return null;
        }
        if (!sameOwner(receipt,owner) || expired(receipt))
        {
            throw new IOException("The commit plan is unavailable. Request a new preview.");
        }
        return receipt;
    }

    Receipt findArchive(UUID id, String owner) throws IOException
    {
        Receipt receipt = read(path(id));
        if (receipt == null || receipt.scope().archive() == null) { return null; }
        if (!sameOwner(receipt,owner)) { throw SnapshotSourcePolicy.denied(); }
        return receipt;
    }

    record ArchiveMatch(UUID planId, Receipt receipt) { }

    @FunctionalInterface
    interface OwnerTag { String tag(UUID planId) throws IOException; }

    List<ArchiveMatch> discoverArchives(ChangeArtifacts.Query q, String workTree, UUID planId, String commitSha,
        OwnerTag owner) throws IOException
    {
        var matches = new java.util.ArrayList<ArchiveMatch>();
        try (var files = Files.newDirectoryStream(root, "*.json"))
        {
            for (Path file : files)
            {
                var receipt = read(file);
                if (receipt == null || receipt.phase() != Phase.COMMITTED || receipt.scope().archive() == null
                    || !receipt.scope().archive().matches(q) || !receipt.scope().workTree().equalsIgnoreCase(workTree)
                    || !receipt.prepared().branch().equals(q.branch())
                    || commitSha != null && !receipt.prepared().commit().equalsIgnoreCase(commitSha)) { continue; }
                String name = file.getFileName().toString();
                UUID id = UUID.fromString(name.substring(0,name.length() - 5));
                if ((planId == null || planId.equals(id)) && sameOwner(receipt,owner.tag(id)))
                {
                    matches.add(new ArchiveMatch(id,receipt));
                }
            }
        }
        return List.copyOf(matches);
    }

    private static boolean sameOwner(Receipt receipt,String owner)
    {
        return MessageDigest.isEqual(owner.getBytes(StandardCharsets.US_ASCII),
            receipt.owner().getBytes(StandardCharsets.US_ASCII));
    }

    java.util.List<Object> discover(ReviewEvidence.Request query,
        com.ditrix.edt.mcp.server.transport.HttpTransport.AuthenticatedClient client) throws IOException
    {
        var rows = new java.util.ArrayList<Object>();
        byte[] secret = ownershipSecret();
        try (var files = Files.newDirectoryStream(root,"*.json"))
        {
            for (Path file : files)
            {
                var receipt = read(file);
                if (receipt == null || expired(receipt) || receipt.scope().build() == null) { continue; }
                var build = receipt.scope().build();
                var prepared = receipt.prepared();
                if (!build.repoId().equals(query.repoId()) || !build.projectName().equals(query.projectName())
                    || !build.changeId().equals(query.changeId()) || !prepared.branch().equals(query.branch())) { continue; }
                String filename = file.getFileName().toString();
                UUID id = UUID.fromString(filename.substring(0,filename.length()-5));
                if (receipt.owner().equals(client.journalOwnerTag(secret,id)))
                {
                    var scope = receipt.scope();
                    var current = ProjectSnapshotService.requireCurrentAccess(scope.grants(),client,false);
                    var grant = current.projects().stream().filter(p -> build.projectName().equals(p.grant().name()))
                        .findFirst().orElseThrow(SnapshotSourcePolicy::denied).grant().review();
                    if (grant == null) { throw SnapshotSourcePolicy.denied(); }
                    grant.require(query.repoId(), Path.of(scope.workTree()), prepared.branch());
                    ChangeArtifacts.require(grant,query.branch(),query.changeId(),"evidence");
                    ChangeArtifacts.require(grant,query.branch(),query.changeId(),"read");
                    rows.add(java.util.Map.of("planId",id,"parent",prepared.parent(),"treeId",prepared.tree(),
                        "commitSha",prepared.commit(),"phase",receipt.phase(),"retainUntil",java.time.Instant.ofEpochMilli(receipt.expiresAt()).toString()));
                }
            }
        }
        return rows;
    }

    void finish(UUID id, Receipt receipt) throws IOException
    {
        save(id, receipt.transition(Phase.COMMITTED, clock));
    }

    ProjectCommitExecution.Journal begin(UUID id, String owner, Scope scope) throws IOException
    {
        prune(scope.workTree());
        if (!Files.notExists(path(id)))
        {
            throw new IOException("The commit plan already has a journal entry. Retry its confirmation.");
        }
        return new ProjectCommitExecution.Journal()
        {
            private Receipt receipt;

            @Override
            public void prepare(Prepared prepared) throws IOException
            {
                receipt = new Receipt(owner, scope, prepared, Phase.PREPARED,
                    clock.instant().plus(scope.retention()).toEpochMilli());
                save(id, receipt);
            }

            @Override
            public void discard() throws IOException
            {
                Files.delete(path(id));
            }

            @Override
            public void published() throws IOException
            {
                receipt = receipt.transition(Phase.PUBLISHED, clock);
                save(id, receipt);
            }

            @Override
            public void finish() throws IOException
            {
                ProjectCommitJournal.this.finish(id, receipt);
            }
        };
    }

    ProjectCommitExecution.Journal resume(UUID id,Receipt existing)
    {
        return new ProjectCommitExecution.Journal()
        {
            public void prepare(Prepared prepared) throws IOException
            {
                if (!existing.prepared().equals(prepared)) { throw ProjectCommitPlan.stale(); }
            }
            public void discard() { /* Keep the original receipt for another safe retry. */ }
            public void published() throws IOException { save(id,existing.transition(Phase.PUBLISHED,clock)); }
            public void finish() throws IOException { ProjectCommitJournal.this.finish(id,existing); }
        };
    }

    void supersede(UUID id,Receipt expected) throws IOException
    {
        if (!expected.scope().atomicPhase() || expected.phase() != Phase.PREPARED || !expected.equals(read(path(id))))
        { throw ProjectCommitPlan.stale(); }
        Files.delete(path(id));
    }

    boolean needsRecovery(UUID id) throws IOException
    {
        var receipt = read(path(id));
        return receipt != null && receipt.phase() != Phase.COMMITTED;
    }

    private void prune(String workTree) throws IOException
    {
        int count = 0;
        try (var files = Files.newDirectoryStream(root, "*.json"))
        {
            for (Path file : files)
            {
                Receipt receipt = read(file);
                if (receipt == null)
                {
                    continue;
                }
                if (expired(receipt))
                {
                    // Preserve an expired archive identity for one more retention window so retries
                    // and lookup can distinguish expiry from an unknown plan without renewing the receipt.
                    if (receipt.scope().archive() == null || clock.millis() - receipt.expiresAt() >= ARCHIVE_TTL.toMillis())
                    {
                        Files.delete(file);
                    }
                    continue;
                }
                if (!receipt.scope().atomicPhase() && receipt.phase() != Phase.COMMITTED && workTree.equalsIgnoreCase(receipt.scope().workTree()))
                {
                    throw new IOException("A previous project commit in this repository needs recovery. Retry its plan ID.");
                }
                if (++count >= MAX_ENTRIES)
                {
                    throw new IOException("The project commit journal is full. Retry after completed receipts expire.");
                }
            }
        }
    }

    boolean expired(Receipt receipt)
    {
        return receipt.phase() == Phase.COMMITTED && clock.millis() >= receipt.expiresAt();
    }

    private static Receipt read(Path path) throws IOException
    {
        if (Files.notExists(path))
        {
            return null;
        }
        if (Files.size(path) > MAX_BYTES)
        {
            throw unreadable();
        }
        try
        {
            Receipt receipt = GsonProvider.fromJson(Files.readString(path), Receipt.class);
            if (receipt == null || receipt.owner() == null || receipt.scope() == null || receipt.prepared() == null
                || receipt.phase() == null)
            {
                throw unreadable();
            }
            return receipt;
        }
        catch (RuntimeException e)
        {
            throw unreadable();
        }
    }

    private static IOException unreadable()
    {
        return new IOException("The project commit journal is unreadable. Ask the EDT administrator to verify it.");
    }

    private void save(UUID id, Receipt receipt) throws IOException
    {
        byte[] data = GsonProvider.toJson(receipt).getBytes(StandardCharsets.UTF_8);
        if (data.length > MAX_BYTES)
        {
            throw new IOException("The project commit journal entry exceeds its limit.");
        }
        replace(path(id), data);
    }

    static void replace(Path destination, byte[] data) throws IOException
    {
        Path temp = Files.createTempFile(destination.getParent(), "commit-", ".tmp");
        try
        {
            try (FileChannel out = FileChannel.open(temp, StandardOpenOption.WRITE))
            {
                ByteBuffer bytes = ByteBuffer.wrap(data);
                while (bytes.hasRemaining())
                {
                    out.write(bytes);
                }
                out.force(true);
            }
            Files.move(temp, destination, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        }
        finally
        {
            Files.deleteIfExists(temp);
        }
    }

    private Path path(UUID id)
    {
        return root.resolve(id + ".json");
    }

    @Override
    public void close() throws IOException
    {
        try (channel; lock)
        {
            // Close the lock before the channel.
        }
    }
}
