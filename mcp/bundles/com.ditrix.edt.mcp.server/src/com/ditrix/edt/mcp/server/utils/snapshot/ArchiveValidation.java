package com.ditrix.edt.mcp.server.utils.snapshot;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;
import java.util.UUID;

import org.eclipse.jgit.lib.Constants;
import org.eclipse.jgit.lib.FileMode;
import org.eclipse.jgit.lib.ObjectId;
import org.eclipse.jgit.lib.Repository;
import org.eclipse.jgit.treewalk.TreeWalk;

import com.ditrix.edt.mcp.server.protocol.GsonProvider;
import com.ditrix.edt.mcp.server.protocol.ToolResult;

/** Strict OpenSpec checks over the captured active change and the immutable candidate Git tree. */
final class ArchiveValidation
{
    private static final int FILE_LIMIT = 512 * 1024;
    private static final int TOTAL_LIMIT = 32 * 1024 * 1024;
    private static final int DIAGNOSTICS_LIMIT = 32 * 1024;
    private static final int FILES_LIMIT = 8192;

    record Check(int exitCode, String diagnostics) { }

    record Receipt(String receiptId, String repoId, String projectName, String branch, String changeId,
        UUID planId, String parentSha, String treeId, String journalRevision, String inputsDigest,
        Check change, Check specs)
    {
        boolean passed()
        {
            return change.exitCode() == 0 && specs.exitCode() == 0;
        }

        void require(UUID id, String supplied, OpenSpecPhasePlan.Preview plan) throws IOException
        {
            if (!id.equals(planId) || !Objects.equals(receiptId, supplied) || !repoId.equals(plan.repoId())
                || !projectName.equals(plan.project()) || !branch.equals(plan.branch()) || !changeId.equals(plan.change())
                || !parentSha.equals(plan.parent()) || !treeId.equals(plan.tree()) || !passed())
            {
                throw new IOException("Successful strict validation for this exact archive plan is required.");
            }
        }
    }

    /** The transformer could not produce a tree; report the source check and omit plan coordinates. */
    static final class Rejected extends IOException
    {
        private static final long serialVersionUID = 1L;
        private final Check change;

        Rejected(Check change, IOException cause)
        {
            super("Strict validation failed before an archive tree could be prepared.", cause);
            this.change = change;
        }

        ToolResult result()
        {
            return ToolResult.error(getMessage()).put("status", "validation_failed").put("changeValidation", change);
        }
    }

    private ArchiveValidation() { }

    static Check change(Map<String, byte[]> active, String change) throws IOException
    {
        return check(active, List.of("validate", change, "--type", "change", "--strict", "--json"));
    }

    static Receipt create(ChangeArtifacts.Query q, UUID planId, String parent, String tree,
        Map<String, byte[]> active, Repository repo, Check change) throws IOException
    {
        Map<String, byte[]> future = futureSpecs(repo, ObjectId.fromString(tree));
        Check specs = check(future, List.of("validate", "--specs", "--strict", "--json"));
        String journalRevision = journalRevision(q, active);
        String inputsDigest = hash(List.of(OpenSpecPhasePlan.digest(active), OpenSpecPhasePlan.digest(future)));
        String id = hash(List.of(q.repoId(), q.projectName(), q.branch(), q.changeId(), planId, parent, tree,
            journalRevision, inputsDigest, change, specs));
        return new Receipt(id, q.repoId(), q.projectName(), q.branch(), q.changeId(), planId, parent, tree,
            journalRevision, inputsDigest, change, specs);
    }

    static String journalRevision(ChangeArtifacts.Query q, Map<String, byte[]> active) throws IOException
    {
        byte[] journal = active.get("changes/" + q.changeId() + "/iteration-log.md");
        return journal == null ? "absent" : ChangeArtifacts.revision(q,
            new ChangeArtifacts.Key("iterationLog", null), journal).revision();
    }

    private static Check check(Map<String, byte[]> files, List<String> invocation) throws IOException
    {
        try (var workspace = new OpenSpecContext.Workspace(files))
        {
            var output = workspace.run(invocation);
            String diagnostics = output.text().strip();
            if (!output.diagnostics().isBlank())
            {
                diagnostics = (diagnostics + "\n" + output.diagnostics().strip()).strip();
            }
            if (diagnostics.length() > DIAGNOSTICS_LIMIT)
            {
                diagnostics = diagnostics.substring(0, DIAGNOSTICS_LIMIT) + "\n[diagnostics truncated]";
            }
            return new Check(output.code(), diagnostics);
        }
    }

    private static Map<String, byte[]> futureSpecs(Repository repo, ObjectId tree) throws IOException
    {
        Map<String, byte[]> files = new TreeMap<>();
        long total = 0;
        try (var walk = new TreeWalk(repo))
        {
            walk.addTree(tree);
            walk.setRecursive(true);
            walk.setFilter(org.eclipse.jgit.treewalk.filter.PathFilter.create("openspec"));
            while (walk.next())
            {
                String name = walk.getPathString();
                if (!name.startsWith("openspec/")) { throw SnapshotSourcePolicy.denied(); }
                String path = name.substring("openspec/".length());
                if (!path.startsWith("specs/") && !path.startsWith("schemas/")
                    && !path.equals("config.yaml") && !path.equals("config.yml")) { continue; }
                if (walk.getFileMode(0) != FileMode.REGULAR_FILE || path.length() > 512
                    || Arrays.stream(path.split("/", -1)).anyMatch(part ->
                        !WindowsSourceTree.isComponent(part) || part.equals(".") || part.equals(".."))
                    || files.size() >= FILES_LIMIT)
                {
                    throw new IOException("Archive specification tree is outside validation coverage.");
                }
                byte[] bytes = repo.open(walk.getObjectId(0), Constants.OBJ_BLOB).getCachedBytes(FILE_LIMIT);
                total += bytes.length;
                if (total > TOTAL_LIMIT)
                {
                    throw new IOException("Archive specification tree exceeds validation limits.");
                }
                files.put(path, bytes);
            }
        }
        return files;
    }

    private static String hash(Object data)
    {
        return ProjectSourceManifest.contentIdOf(GsonProvider.toJson(data).getBytes(StandardCharsets.UTF_8));
    }
}
