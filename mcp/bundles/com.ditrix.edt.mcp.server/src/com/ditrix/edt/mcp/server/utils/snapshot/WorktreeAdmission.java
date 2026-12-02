package com.ditrix.edt.mcp.server.utils.snapshot;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;

import org.eclipse.jgit.lib.Constants;
import org.eclipse.jgit.lib.FileMode;
import org.eclipse.jgit.lib.Repository;
import org.eclipse.jgit.revwalk.RevWalk;
import org.eclipse.jgit.revwalk.RevTree;
import org.eclipse.jgit.treewalk.TreeWalk;

import com.ditrix.edt.mcp.server.protocol.GsonProvider;
import com.ditrix.edt.mcp.server.protocol.McpProtocolHandler;
import com.ditrix.edt.mcp.server.protocol.ToolResult;

/** A read-only observation and a serialized mutation use the same local replacement-lock namespace. */
final class WorktreeAdmission
{
    private static final String LOCK_PARENT = "harness-replacement";
    private static final int LIMIT = 8192;
    private static final Pattern TICKET = Pattern.compile("[A-Z][A-Z0-9]+-[0-9]+");
    private static final String ARCHIVE_DIRECTORY = "openspec/changes/archive";
    private static final Pattern ARCHIVED_NAME = Pattern.compile("[0-9]{4}-[0-9]{2}-[0-9]{2}-[a-z0-9][a-z0-9-]{0,127}");
    private static final Pattern ARCHIVE_SUBJECT = Pattern.compile(
        "^(?:(?:\\[([A-Z][A-Z0-9]+-[0-9]+)\\]|([A-Z][A-Z0-9]+-[0-9]+):) )?archive ([a-z0-9][a-z0-9-]{0,127})(?:$|:)");

    private WorktreeAdmission() { }

    @FunctionalInterface
    interface CheckedSupplier<T> { T get() throws IOException; }

    static final class Conflict extends IOException
    {
        private static final long serialVersionUID = 1L;
        private final String status;

        Conflict(String status)
        {
            super("The worktree is not ready for a preparatory write: " + status + ".");
            this.status = status;
        }

        String status() { return status; }
    }

    static ToolResult preflight(Repository repo, String ticket, String ownerKey) throws IOException
    {
        return preflight(repo, null, ticket, ownerKey);
    }

    static ToolResult preflight(Repository repo, String alias, String ticket, String ownerKey) throws IOException
    {
        var tag = ownerKey == null ? null : ownerTag(ownerKey);
        return ToolResult.success().put("status", observe(repo, alias, ticket, tag, null));
    }

    static <T> T run(Repository repo, String ticket, CheckedSupplier<T> action) throws IOException
    {
        return guard(repo, null, ticket, null, null, true, action);
    }

    static <T> T runOwned(Repository repo, String ticket, String ownerKey, String runId,
        CheckedSupplier<T> action) throws IOException
    {
        return runOwned(repo, null, ticket, ownerKey, runId, action);
    }

    static <T> T runOwned(Repository repo, String alias, String ticket, String ownerKey, String runId,
        CheckedSupplier<T> action) throws IOException
    {
        if (!HarnessRun.uuid(runId)) { throw SnapshotSourcePolicy.denied(); }
        return guard(repo, alias, ticket, ownerTag(ownerKey), runId, false, action);
    }

    static <T> T runStart(Repository repo, String alias, String ownerKey, String runId, CheckedSupplier<T> action)
        throws IOException
    {
        return guard(repo, alias, null, ownerTag(ownerKey), runId, true, action);
    }

    private static <T> T guard(Repository repo, String alias, String ticket, ChangeTransition.OwnerTag tag, String runId,
        boolean allowClear, CheckedSupplier<T> action) throws IOException
    {
        WindowsSourceTree tree = WindowsSourceTree.load();
        Path root = repo.getWorkTree().toPath().toAbsolutePath().normalize();
        if (!root.resolve(".git").equals(repo.getDirectory().toPath().toAbsolutePath().normalize()))
        {
            throw new Conflict("unknown");
        }
        try (var worktree = tree.openProject(root.toString()); var git = worktree.gitWriteDirectory())
        {
            var ran = new boolean[1];
            try
            {
                return tree.withReplacementNamespace(git, namespace -> {
                    String status = inspect(tree, repo, git, namespace, alias, ticket, tag, runId);
                    if (!(allowClear && "clear".equals(status)) && !(runId != null && "owned".equals(status)))
                    {
                        throw new Conflict("clear".equals(status) ? "incomplete" : status);
                    }
                    ran[0] = true;
                    return action.get();
                });
            }
            catch (IOException | RuntimeException e)
            {
                if (ran[0] || e instanceof Conflict && !"unknown".equals(((Conflict) e).status()))
                {
                    throw e;
                }
                String now = observe(repo, alias, ticket, tag, runId);
                var unavailable = new Conflict("clear".equals(now) || "owned".equals(now) ? "unknown" : now);
                unavailable.initCause(e);
                throw unavailable;
            }
        }
    }

    private static String observe(Repository repo, String alias, String ticket, ChangeTransition.OwnerTag tag, String runId)
    {
        try
        {
            var tree = WindowsSourceTree.load();
            try (var git = tree.openProject(repo.getDirectory().getAbsolutePath()))
            {
                return inspect(tree, repo, git, null, alias, ticket, tag, runId);
            }
        }
        catch (IOException | RuntimeException e)
        {
            return "unknown";
        }
    }

    static ChangeTransition.OwnerTag ownerTag(String ownerKey) throws IOException
    {
        var client = McpProtocolHandler.currentAuthenticatedClient();
        if (client == null || ownerKey == null || !ownerKey.matches("[0-9a-f]{64}"))
        {
            throw SnapshotSourcePolicy.denied();
        }
        return id -> ProjectSourceManifest.contentIdOf((ReviewEvidence.owner(client, UUID.fromString(id)) + ":" + ownerKey)
            .getBytes(StandardCharsets.US_ASCII));
    }

    private static String inspect(WindowsSourceTree tree, Repository repo, WindowsSourceTree.Directory git,
        WindowsSourceTree.ReplacementNamespace namespace, String alias, String ticket, ChangeTransition.OwnerTag tag, String runId)
        throws IOException
    {
        String local = namespace == null ? observeLocks(git, tag, runId) : inspectLocks(namespace, tag, runId);
        if (!"clear".equals(local) && !"owned".equals(local))
        {
            return local;
        }
        Path root = repo.getWorkTree().toPath();
        byte[] state;
        String change = null;
        try (var auto = tree.openRepositoryDirectory(root, root.resolve("openspec/.autopilot"), false, true))
        {
            state = auto == null ? null : auto.readIfPresent("state.md", ChangeArtifacts.MAX_BYTES);
        }
        try (var ledger = git.childIfPresent(HarnessRun.ledgerPath(tree, repo.getDirectory().toPath()).getFileName().toString()))
        {
            byte[] bytes = ledger == null ? null : ledger.readIfPresent(HarnessRun.LEDGER, ChangeArtifacts.MAX_BYTES);
            if (bytes != null)
            {
                var run = GsonProvider.fromJson(new String(bytes, StandardCharsets.UTF_8), HarnessRun.Run.class);
                if (run == null || !HarnessRun.uuid(run.id()) || run.owner() == null || state == null
                    || run.documents() == null || !ProjectSourceManifest.contentIdOf(state).equals(run.documents().get("state.md")))
                {
                    return "incomplete";
                }
                if (tag == null || runId != null && !runId.equals(run.id())
                    || alias != null && run.repoId() != null && !alias.equals(run.repoId())
                    || !java.util.Objects.equals(repo.getFullBranch(), run.branch()) || !run.owner().equals(tag.forId(run.id())))
                {
                    return "foreign";
                }
                local = "owned";
                change = run.change();
            }
            else if (state != null)
            {
                return "incomplete";
            }
        }
        String archive = archiveStatus(repo, ticket, change);
        return archive == null ? local : archive;
    }

    private static String observeLocks(WindowsSourceTree.Directory git, ChangeTransition.OwnerTag tag, String runId)
        throws IOException
    {
        try (var parent = git.childIfPresent(LOCK_PARENT))
        {
            if (parent == null) { return "clear"; }
            return inspectLocks(new WindowsSourceTree.ReplacementNamespace() {
                @Override
                public java.util.List<WindowsSourceTree.Entry> entries() throws IOException { return parent.entries(4096); }

                @Override
                public byte[] owner(String name) throws IOException
                {
                    try (var lock = parent.child(name))
                    {
                        return lock.readIfPresent("owner.json", 4096);
                    }
                }

                @Override
                public byte[] receipt(String name) throws IOException { return parent.readIfPresent(name, ChangeArtifacts.MAX_BYTES); }
            }, tag, runId);
        }
    }

    private static String inspectLocks(WindowsSourceTree.ReplacementNamespace namespace,
        ChangeTransition.OwnerTag tag, String runId) throws IOException
    {
        String outcome = "clear";
        for (var entry : namespace.entries())
        {
            String name = entry.name();
            if (!name.toLowerCase(Locale.ROOT).endsWith(".lock")) { continue; }
            String change = name.substring(0, name.length() - 5);
            if (entry.reparsePoint() || !entry.directory() || !ChangeArtifacts.validId(change))
            {
                return "incomplete";
            }
            var owner = ChangeTransition.decodeOwner(namespace.owner(name));
            if (owner == null) { return "incomplete"; }
            if (tag == null || runId != null) { return "foreign"; }
            byte[] bytes = namespace.receipt(ChangeTransition.receipt(change, owner.replacement_id()));
            var state = bytes == null ? null : GsonProvider.fromJson(
                new String(bytes, StandardCharsets.UTF_8), ChangeTransition.State.class);
            if (state == null || !owner.equals(state.owner()) || !"active".equals(state.status())
                || !tag.forId(owner.replacement_id()).equals(state.clientTag()))
            {
                return "foreign";
            }
            outcome = "owned";
        }
        return outcome;
    }

    private static String archiveStatus(Repository repo, String ticket, String ownChange) throws IOException
    {
        String branch = repo.getFullBranch();
        if (branch == null || !branch.startsWith(Constants.R_HEADS)) { return "unknown"; }
        String prefix = OpenSpecLifecycle.ticketPrefix(Repository.shortenRefName(branch));
        if (!prefix.isEmpty())
        {
            String branchTicket = prefix.substring(1, prefix.length() - 2);
            if (ticket != null && !branchTicket.equals(ticket)) { return "ticket_mismatch"; }
            ticket = branchTicket;
        }
        if (ticket != null && !TICKET.matcher(ticket).matches()) { return "unknown"; }
        if (!repo.getObjectDatabase().getShallowCommits().isEmpty()) { return "unknown"; }
        var head = repo.resolve(Constants.HEAD);
        if (head == null) { return "unknown"; }
        boolean neutralBranch = prefix.isEmpty();
        boolean unattributedCommit = false;
        try (var walk = new RevWalk(repo))
        {
            var tip = walk.parseCommit(head);
            Set<String> unattributedDirectories = neutralBranch ? archiveDirectories(repo, tip.getTree()) : Set.of();
            walk.markStart(tip);
            int seen = 0;
            for (var commit : walk)
            {
                if (++seen > LIMIT) { return "unknown"; }
                var match = ARCHIVE_SUBJECT.matcher(commit.getShortMessage());
                if (!match.find()) { continue; }
                String archivedTicket = match.group(1) == null ? match.group(2) : match.group(1);
                String change = match.group(3);
                if (ticket != null && ticket.equals(archivedTicket) && !change.equals(ownChange))
                {
                    return "archived_conflict";
                }
                if (!neutralBranch) { continue; }
                if (ticket == null || archivedTicket == null)
                {
                    unattributedCommit = true;
                }
                else if (!unattributedDirectories.isEmpty())
                {
                    attributeDirectories(repo, walk, commit, change, unattributedDirectories);
                }
            }
            return unattributedCommit || !unattributedDirectories.isEmpty() ? "unknown" : null;
        }
    }

    private static Set<String> archiveDirectories(Repository repo, RevTree tree) throws IOException
    {
        var names = new HashSet<String>();
        try (var archive = TreeWalk.forPath(repo, ARCHIVE_DIRECTORY, tree))
        {
            if (archive == null) { return names; }
            if (!FileMode.TREE.equals(archive.getFileMode(0))) { return Set.of(ARCHIVE_DIRECTORY); }
            try (var children = new TreeWalk(repo))
            {
                children.addTree(archive.getObjectId(0));
                while (children.next())
                {
                    if (children.isSubtree())
                    {
                        if (names.size() >= LIMIT) { return Set.of(ARCHIVE_DIRECTORY); }
                        names.add(children.getNameString());
                    }
                }
            }
        }
        return names;
    }

    private static void attributeDirectories(Repository repo, RevWalk walk, org.eclipse.jgit.revwalk.RevCommit commit,
        String change, Set<String> unattributed) throws IOException
    {
        if (commit.getParentCount() > 1) { return; }
        var parent = commit.getParentCount() == 0 ? null : walk.parseCommit(commit.getParent(0)).getTree();
        for (var it = unattributed.iterator(); it.hasNext(); )
        {
            String name = it.next();
            if (name.length() != 11 + change.length() || !name.endsWith(change)
                || !ARCHIVED_NAME.matcher(name).matches()) { continue; }
            String path = ARCHIVE_DIRECTORY + "/" + name;
            try (var after = TreeWalk.forPath(repo, path, commit.getTree());
                var before = parent == null ? null : TreeWalk.forPath(repo, path, parent))
            {
                if (before == null && after != null && after.isSubtree()) { it.remove(); }
            }
        }
    }
}
