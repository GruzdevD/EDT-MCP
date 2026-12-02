package com.ditrix.edt.mcp.server.utils.snapshot;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.eclipse.jgit.lib.Repository;
import com.ditrix.edt.mcp.server.protocol.McpProtocolHandler;
import com.ditrix.edt.mcp.server.protocol.ToolResult;

final class OpenSpecScaffold
{
    private OpenSpecScaffold() { }
    static ToolResult create(ChangeArtifacts.Query q,UUID operationId) throws IOException
    {
        return ProjectReviewHistory.withRepository(q.repoId(),q.projectName(),q.branch(),(repo,scope) -> {
            ReviewScope grant = scope.grant().review();
            ChangeArtifacts.require(grant,q.branch(),q.changeId(),"create");
            if (!grant.contextBranches().contains(q.branch()) || !q.branch().equals(repo.getFullBranch()))
            { throw SnapshotSourcePolicy.denied(); }
            if (grant.intentBranches().contains(q.branch()))
            {
                return ToolResult.success().put("status", "intent_required");
            }
            String owner = ReviewEvidence.owner(McpProtocolHandler.currentAuthenticatedClient(),operationId);
            return create(repo,grant,q.changeId(),operationId,owner);
        });
    }

    static ToolResult create(Repository repo,ReviewScope grant,String change,UUID id,String owner) throws IOException
    {
        return create(repo, grant, change, id, owner, () -> { });
    }

    static ToolResult create(Repository repo,ReviewScope grant,String change,UUID id,String owner,
        ProjectCommitExecution.Check authorizer) throws IOException
    {
        Path root = repo.getWorkTree().toPath();
        var tree = WindowsSourceTree.load();
        Path git = repo.getDirectory().toPath();
        byte[] binding = receiptBinding(grant.repoId(), repo.getFullBranch(), change, owner);
        String receipt = id + ".receipt";
        Path openspecPath = root.resolve("openspec");
        Path changesPath = openspecPath.resolve("changes");
        try (var openspec = tree.openRepositoryDirectory(root, openspecPath, false, false);
            var changes = openspec.childIfPresent("changes");
            var receipts = tree.openRepositoryDirectory(git,git.resolve("openspec-creates"),true,false))
        {
            if (changes != null) { changes.requireNoRepository(); }
            byte[] saved = receipts.readIfPresent(receipt,65536);
            if (saved != null)
            {
                if (!Arrays.equals(binding,saved)) { return outcome(change,id,"request_conflict"); }
                // An old create receipt already authenticates the original branch and caller.
                String managed = grant.managedFile(repo.getFullBranch(),change);
                if (receipts.readIfPresent(managed,2048) == null)
                {
                    byte[] value = grant.managedBinding(repo.getFullBranch(),change);
                    tree.replace(receipts,managed,true,2048,ignored -> value);
                }
                return outcome(change,id,"created");
            }
            try (var existing = changes == null ? null : changes.childIfPresent(change))
            {
                if (existing != null)
                {
                    return outcome(change,id,"name_conflict");
                }
            }
            try (var archive = changes == null ? null : changes.childIfPresent("archive"))
            {
                if (archive != null) { archive.requireNoRepository(); }
                if (archive != null && archive.entries(4096).stream().anyMatch(entry ->
                    entry.name().matches("[0-9]{4}-[0-9]{2}-[0-9]{2}-" + java.util.regex.Pattern.quote(change))))
                { return outcome(change,id,"name_conflict"); }
            }
            if (receipts.readIfPresent(grant.managedFile(repo.getFullBranch(),change),2048) != null) { return outcome(change,id,"name_conflict"); }
            String gitPath = "openspec/changes/" + change;
            if (GitPathBoundary.tracked(repo, gitPath)) { return outcome(change,id,"name_conflict"); }
            Map<String,byte[]> inputs = OpenSpecContext.captureContext(repo,grant,"");
            try (var workspace = new OpenSpecContext.Workspace(inputs))
            {
                var result = workspace.run(List.of("new","change",change,"--json"));
                if (result.code() != 0) { return outcome(change,id,"scaffold_failed"); }
                Path created = workspace.project.resolve(ChangeArtifacts.prefix(change));
                try (var children = Files.list(created))
                {
                    if (!children.map(p -> p.getFileName().toString()).toList().equals(List.of(".openspec.yaml")))
                    { return outcome(change,id,"unsupported_scaffold"); }
                }
                byte[] metadata = Files.readAllBytes(created.resolve(".openspec.yaml"));
                authorizer.run();
                if (GitPathBoundary.tracked(repo, gitPath)) { return outcome(change,id,"name_conflict"); }
                // A clone can omit an empty changes directory. Create it under the pinned OpenSpec root.
                try (var destination = tree.openRepositoryDirectory(root, changesPath, true, false))
                {
                    tree.createScaffold(destination,change,metadata,receipts,receipt,binding,
                        grant.managedFile(repo.getFullBranch(),change),grant.managedBinding(repo.getFullBranch(),change));
                }
                return outcome(change,id,"created");
            }
        }
    }
    static boolean hasCreateReceipt(Repository repo, String repoId, String branch, String change, UUID id, String owner)
        throws IOException
    {
        Path git = repo.getDirectory().toPath();
        var tree = WindowsSourceTree.load();
        try (var receipts = tree.openRepositoryDirectory(git, git.resolve("openspec-creates"), false, true))
        {
            byte[] saved = receipts == null ? null : receipts.readIfPresent(id + ".receipt", 65536);
            if (saved == null) { return false; }
            if (!Arrays.equals(saved, receiptBinding(repoId, branch, change, owner)))
            {
                throw SnapshotSourcePolicy.denied();
            }
            return true;
        }
    }

    static void requireCreateReceipt(Repository repo, String repoId, String branch, String change, UUID id, String owner)
        throws IOException
    {
        if (!hasCreateReceipt(repo, repoId, branch, change, id, owner))
        {
            throw SnapshotSourcePolicy.denied();
        }
    }

    private static byte[] receiptBinding(String repoId, String branch, String change, String owner)
    {
        return (repoId + "\n" + branch + "\n" + change + "\n" + owner).getBytes(StandardCharsets.UTF_8);
    }

    static ToolResult outcome(String change,UUID id,String status)
    { return ToolResult.success().put("changeId",change).put("operationId",id.toString()).put("status",status); }
}
