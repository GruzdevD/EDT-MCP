/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils.snapshot;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.BitSet;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Collections;
import java.util.regex.Pattern;

import org.eclipse.jgit.lib.ObjectId;
import org.eclipse.jgit.lib.Repository;
import org.eclipse.jgit.revwalk.RevCommit;
import org.eclipse.jgit.revwalk.RevWalk;

import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.utils.snapshot.SnapshotSourcePolicy.Access;

/** Resolves a bounded commit graph rooted at the exact authorized ref. */
public final class ProjectReviewHistory
{
    public static final int MAX_COMMITS = 4096;
    private static final int MAX_PHASES = 128;

    private ProjectReviewHistory() { }

    record Phase(String sha, String treeId, List<String> parents, String phase) { }
    record Range(String fromSha, String toSha) { }
    record DesignRelation(String designSha, List<String> designParents, String firstBuildSha, String relation) { }

    public static ToolResult resolve(String repoId, String project, String branch, String change, String expected)
        throws IOException
    {
        if (change == null || !change.matches("[a-z0-9][a-z0-9-]{0,127}")
            || expected != null && !ObjectId.isId(expected))
        {
            throw new IOException("Expected a change ID and an optional full commit SHA.");
        }
        return withRepository(repoId, project, branch, (repo, scope) -> resolve(repo, scope.grant().review(), branch, change, expected))
            .put("repoId", repoId).put("projectName", project).put("branch", branch).put("changeId", change);
    }

    @FunctionalInterface
    interface ScopedRead<T>
    {
        T read(Repository repository, SnapshotSourcePolicy.ScopedProject project) throws IOException;
    }

    static <T> T withRepository(String repoId, String project, String branch,
        ScopedRead<T> reader) throws IOException
    {
        Access access = SnapshotSourcePolicy.require(project, List.of());
        ReviewScope grant = requireScope(access, repoId, branch);
        Path root = Path.of(grant.workTree());
        T result = null;
        CommitReachability.Pending pending = null;
        try
        {
            result = ProjectSourceManifest.readRepository(access.tree(), root,
                repo -> reader.read(repo, access.projects().get(0)));
        }
        catch (ChangeArtifactWriter.Conflict e)
        {
            throw e;
        }
        catch (WorktreeAdmission.Conflict e)
        {
            throw e;
        }
        catch (CommitReachability.Pending e)
        {
            pending = e;
        }
        catch (IOException | RuntimeException e)
        {
            throw new IOException("Authorized repository data is unavailable.");
        }
        Access current = SnapshotSourcePolicy.require(project, List.of());
        SnapshotSourcePolicy.requireGrantScope(List.of(access.projects().get(0).grant()),
            List.of(current.projects().get(0).grant()), false);
        if (!grant.equals(requireScope(current, repoId, branch)))
        {
            throw SnapshotSourcePolicy.denied();
        }
        if (pending != null)
        {
            throw pending;
        }
        return result;
    }

    static ReviewScope requireScope(Access access, String repoId, String branch) throws IOException
    {
        var project = access.projects().get(0);
        var grant = project.grant().review();
        if (grant == null || !grant.repoId().equals(repoId) || !grant.branches().contains(branch)
            || !project.location().startsWith(Path.of(grant.workTree())))
        {
            throw SnapshotSourcePolicy.denied();
        }
        Path root = Path.of(grant.workTree());
        for (Path dir = project.location(); !dir.equals(root); dir = dir.getParent())
        {
            try (var child = access.tree().openProject(dir.toString()); var nested = child.childIfPresent(".git"))
            {
                if (nested != null) { throw SnapshotSourcePolicy.denied(); }
            }
        }
        return grant;
    }

    static ToolResult resolve(Repository repo, ReviewScope scope, String branch, String change, String expected) throws IOException
    {
        ChangeArtifacts.require(scope, branch, change, "read");
        return resolve(repo, branch, change, expected);
    }

    static ToolResult resolve(Repository repo, String branch, String change, String expected) throws IOException
    {
        var ref = repo.exactRef(branch);
        if (ref == null || ref.isSymbolic() || ref.getObjectId() == null)
        {
            return incomplete(ToolResult.success(), "branch_unavailable");
        }
        var response = ToolResult.success().put("observedHead", ref.getObjectId().name());
        if (!repo.getObjectDatabase().getShallowCommits().isEmpty())
        {
            return incomplete(response, "shallow_history");
        }
        var key = new IndexKey(repo.getDirectory().getCanonicalPath(), ref.getObjectId().name(), change);
        HistoryIndex index;
        synchronized (INDEXES)
        {
            index = INDEXES.get(key);
            if (index == null)
            {
                if (INDEXES.size() >= 8)
                {
                    INDEXES.remove(INDEXES.keySet().iterator().next());
                }
                index = new HistoryIndex(change);
                INDEXES.put(key, index);
            }
        }
        return index.resolve(repo, ref.getObjectId(), response, expected);
    }

    private record IndexKey(String repository, String head, String change) { }
    private static final Map<IndexKey, HistoryIndex> INDEXES = new LinkedHashMap<>(16, 0.75f, true);

    private static final class Frame
    {
        final RevCommit commit;
        final String phase;
        int nextParent;
        int latestBuild = -1;
        final BitSet designAncestors = new BitSet();

        Frame(RevCommit commit, String phase)
        {
            this.commit = commit;
            this.phase = phase;
            commit.disposeBody();
        }
    }

    /** Postorder gives each parent a verified build frontier before its children. No Git handles survive a request. */
    private static final class HistoryIndex
    {
        final Pattern design;
        final Pattern build;
        final ArrayDeque<Frame> pending = new ArrayDeque<>();
        final Map<ObjectId, Integer> completed = new HashMap<>();
        final Map<ObjectId, BitSet> designFrontier = new HashMap<>();
        final Map<String, String> relations = new HashMap<>();
        final List<Phase> phases = new ArrayList<>();
        final List<Range> deltas = new ArrayList<>();
        String reason;
        boolean finished;

        HistoryIndex(String change)
        {
            String prefix = "(?:(?:\\[[^\\]\\s]+\\]|[^:\\s]+:) )?";
            design = Pattern.compile(prefix + "design " + Pattern.quote(change) + "(?:: .+)?");
            build = Pattern.compile(prefix + "dev-build " + Pattern.quote(change));
        }

        void push(RevWalk walk, ObjectId id) throws IOException
        {
            RevCommit commit = walk.parseCommit(id);
            String subject = commit.getShortMessage();
            String phase = null;
            if (build.matcher(subject).matches())
            {
                phase = "dev-build";
            }
            else if (design.matcher(subject).matches())
            {
                phase = "design";
            }
            pending.push(new Frame(commit, phase));
        }

        synchronized ToolResult resolve(Repository repo, ObjectId head, ToolResult response, String expected) throws IOException
        {
            if (!finished)
            {
                try (var walk = new RevWalk(repo))
                {
                    if (pending.isEmpty())
                    {
                        push(walk, head);
                    }
                    for (int steps = 0; steps < MAX_COMMITS && !pending.isEmpty() && reason == null; steps++)
                    {
                        Frame frame = pending.peek();
                        if (frame.nextParent < frame.commit.getParentCount())
                        {
                            ObjectId parent = frame.commit.getParent(frame.nextParent);
                            Integer latest = completed.get(parent);
                            if (latest == null)
                            {
                                push(walk, parent);
                            }
                            else
                            {
                                frame.latestBuild = Math.max(frame.latestBuild, latest);
                                if (deltas.isEmpty())
                                {
                                    BitSet parentDesigns = designFrontier.get(parent);
                                    if (parentDesigns != null)
                                    {
                                        frame.designAncestors.or(parentDesigns);
                                    }
                                }
                                frame.nextParent++;
                            }
                        }
                        else
                        {
                            finishFrame(frame);
                        }
                    }
                }
                if (!pending.isEmpty() && reason == null)
                {
                    return incomplete(response, "index_in_progress");
                }
                finished = true;
                pending.clear();
                completed.clear();
                designFrontier.clear();
                Collections.reverse(phases);
            }
            if (reason != null)
            {
                return incomplete(response, reason);
            }
            response.put("phases", phases);
            if (deltas.isEmpty())
            {
                return incomplete(response, "build_missing");
            }
            String last = deltas.get(deltas.size() - 1).toSha();
            if (expected != null && !last.equalsIgnoreCase(expected))
            {
                return incomplete(response, "expected_final_mismatch");
            }
            String base = deltas.get(0).fromSha();
            String firstBuild = deltas.get(0).toSha();
            var designRelations = phases.stream().filter(phase -> "design".equals(phase.phase()))
                .map(phase -> new DesignRelation(phase.sha(), phase.parents(), firstBuild,
                    relations.getOrDefault(phase.sha(), "incomparable"))).toList();
            return response.put("complete", true).put("baseSha", base).put("finalSha", last)
                .put("range", new Range(base, last)).put("buildDeltas", deltas).put("designRelations", designRelations);
        }

        void finishFrame(Frame frame)
        {
            RevCommit commit = frame.commit;
            if (frame.phase != null)
            {
                if (phases.size() == MAX_PHASES)
                {
                    reason = "phase_limit";
                    return;
                }
                phases.add(new Phase(commit.name(), commit.getTree().name(),
                    Arrays.stream(commit.getParents()).map(RevCommit::name).toList(), frame.phase));
                if (frame.phase.equals("dev-build"))
                {
                    if (commit.getParentCount() != 1 || frame.latestBuild != deltas.size() - 1)
                    {
                        reason = "ambiguous_build_history";
                        return;
                    }
                    if (deltas.isEmpty())
                    {
                        for (int bit = frame.designAncestors.nextSetBit(0); bit >= 0;
                            bit = frame.designAncestors.nextSetBit(bit + 1))
                        {
                            relations.put(phases.get(bit).sha(), "ancestor");
                        }
                        designFrontier.clear();
                    }
                    frame.latestBuild = deltas.size();
                    deltas.add(new Range(commit.getParent(0).name(), commit.name()));
                }
                else if (deltas.isEmpty())
                {
                    frame.designAncestors.set(phases.size() - 1);
                }
                else if (frame.latestBuild >= 0)
                {
                    relations.put(commit.name(), "descendant");
                }
            }
            if (deltas.isEmpty() && !frame.designAncestors.isEmpty())
            {
                designFrontier.put(commit.copy(), frame.designAncestors);
            }
            completed.put(commit.copy(), frame.latestBuild);
            pending.pop();
        }
    }

    private static ToolResult incomplete(ToolResult response, String reason)
    {
        return response.put("complete", false).put("reason", reason);
    }
}
