/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils.snapshot;

import java.io.IOException;
import java.time.Duration;
import java.util.ArrayDeque;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.eclipse.jgit.lib.ObjectId;
import org.eclipse.jgit.lib.Repository;
import org.eclipse.jgit.revwalk.RevWalk;

import com.ditrix.edt.mcp.server.protocol.ToolResult;

/** Bounded proof that an exact ref reaches the requested commits. No open Git handles survive a page. */
public final class CommitReachability
{
    static final int PORTION = 4096;
    static final int LIMIT = 8192;
    private static final int MAX_CONTINUATIONS = 64;
    private static final long TTL = Duration.ofMinutes(10).toNanos();
    private static final Map<String, Walk> WALKS = new LinkedHashMap<>(16, 0.75f, true);

    private CommitReachability()
    {
    }

    private record Scope(String repo, String ref, List<ObjectId> wanted, String request) { }

    record Proof(String status, String observedHead, int visited, String cursor)
    {
        boolean found()
        {
            return "reachable".equals(status);
        }

        ToolResult describe(ToolResult result)
        {
            return result.put("complete", false).put("reason", status).put("observedHead", observedHead)
                .put("historyVisited", visited).put("historyLimit", LIMIT).put("historyCursor", cursor);
        }
    }

    public static final class Pending extends IOException
    {
        private static final long serialVersionUID = 1L;
        private final Proof proof;
        private final String repoId;
        private final String projectName;
        private final String branch;
        private final String sha;

        Pending(Proof proof, BuildReview.Dependency source)
        {
            super("Commit reachability is incomplete: " + proof.status());
            this.proof = proof;
            repoId = source.repoId();
            projectName = source.projectName();
            branch = source.branch();
            sha = source.commitSha();
        }

        public ToolResult result()
        {
            return proof.describe(ToolResult.success()).put("repoId", repoId).put("projectName", projectName)
                .put("branch", branch).put("commitSha", sha);
        }
    }

    static Proof prove(Repository repo, String branch, List<String> targets, String request, String cursor)
        throws IOException
    {
        repo.getRefDatabase().refresh();
        var ref = repo.exactRef(branch);
        if (ref == null || ref.isSymbolic() || ref.getObjectId() == null)
        {
            return new Proof("branch_unavailable", null, 0, null);
        }
        ObjectId head = ref.getObjectId().copy();
        String observedHead = head.name();
        if (!repo.getObjectDatabase().getShallowCommits().isEmpty())
        {
            return new Proof("shallow_history", observedHead, 0, null);
        }
        var scope = new Scope(repo.getDirectory().getCanonicalPath(), branch,
            targets.stream().map(ObjectId::fromString).distinct().toList(), request);
        Walk crawl;
        synchronized (WALKS)
        {
            long now = System.nanoTime();
            WALKS.values().removeIf(walk -> now - walk.expiresAt >= 0);
            crawl = cursor == null ? new Walk(scope, head, now + TTL) : WALKS.get(cursor);
            if (crawl == null || !scope.equals(crawl.scope))
            {
                return new Proof("history_cursor_invalid", observedHead, 0, null);
            }
            if (!head.equals(crawl.head))
            {
                return new Proof("observed_head_changed", observedHead, 0, null);
            }
        }
        Proof result = crawl.advance(repo);
        repo.getRefDatabase().refresh();
        var latest = repo.exactRef(branch);
        if (latest == null || latest.isSymbolic() || !head.equals(latest.getObjectId()))
        {
            return new Proof("observed_head_changed", latest == null || latest.getObjectId() == null ? null
                : latest.getObjectId().name(), 0, null);
        }
        if (result.cursor() != null)
        {
            synchronized (WALKS)
            {
                if (!WALKS.containsKey(crawl.cursor) && WALKS.size() >= MAX_CONTINUATIONS)
                {
                    WALKS.remove(WALKS.keySet().iterator().next());
                }
                WALKS.put(crawl.cursor, crawl);
            }
        }
        return result;
    }

    private static final class Walk
    {
        final Scope scope;
        final ObjectId head;
        final long expiresAt;
        final String cursor = UUID.randomUUID().toString();
        final ArrayDeque<ObjectId> pending = new ArrayDeque<>();
        final HashSet<ObjectId> discovered = new HashSet<>();
        final HashSet<ObjectId> remaining;
        int visited;
        boolean overflow;
        String status;

        Walk(Scope scope, ObjectId head, long expiresAt)
        {
            this.scope = scope;
            this.head = head;
            this.expiresAt = expiresAt;
            remaining = new HashSet<>(scope.wanted());
            pending.add(head);
            discovered.add(head);
        }

        synchronized Proof advance(Repository repo) throws IOException
        {
            if (status == null)
            {
                try (var walk = new RevWalk(repo))
                {
                    int end = Math.min(visited + PORTION, LIMIT);
                    while (visited < end && !pending.isEmpty() && !remaining.isEmpty())
                    {
                        ObjectId id = pending.removeFirst();
                        var commit = walk.parseCommit(id);
                        visited++;
                        remaining.remove(id);
                        for (int i = commit.getParentCount() - 1; i >= 0; i--)
                        {
                            ObjectId parent = commit.getParent(i).copy();
                            if (!discovered.contains(parent))
                            {
                                if (discovered.size() == LIMIT)
                                {
                                    overflow = true;
                                }
                                else
                                {
                                    discovered.add(parent);
                                    pending.addFirst(parent);
                                }
                            }
                        }
                        commit.disposeBody();
                    }
                }
                catch (org.eclipse.jgit.errors.MissingObjectException | org.eclipse.jgit.errors.IncorrectObjectTypeException e)
                {
                    status = "history_unavailable";
                }
                if (status == null)
                {
                    if (remaining.isEmpty()) { status = "reachable"; }
                    else if (visited >= LIMIT && (overflow || !pending.isEmpty())) { status = "history_limit"; }
                    else if (pending.isEmpty()) { status = overflow ? "history_limit" : "unreachable"; }
                }
                if (status != null)
                {
                    pending.clear();
                    discovered.clear();
                    remaining.clear();
                }
            }
            String next = status == null ? "history_in_progress" : status;
            return new Proof(next, head.name(), visited, status == null ? cursor : null);
        }
    }
}
