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
            String owner = ReviewEvidence.owner(McpProtocolHandler.currentAuthenticatedClient(),operationId);
            return create(repo,grant,q.changeId(),operationId,owner);
        });
    }

    static ToolResult create(Repository repo,ReviewScope grant,String change,UUID id,String owner) throws IOException
    {
        Path root = repo.getWorkTree().toPath();
        var tree = WindowsSourceTree.load();
        Path git = repo.getDirectory().toPath();
        byte[] binding = (grant.repoId() + "\n" + repo.getFullBranch() + "\n" + change + "\n" + owner).getBytes(StandardCharsets.UTF_8);
        String receipt = id + ".receipt";
        try (var changes = tree.openRepositoryDirectory(root,root.resolve("openspec/changes"),false,false);
            var receipts = tree.openRepositoryDirectory(git,git.resolve("openspec-creates"),true,false))
        {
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
            try (var existing = changes.childIfPresent(change))
            {
                if (existing != null)
                {
                    return outcome(change,id,"name_conflict");
                }
            }
            try (var archive = changes.childIfPresent("archive"))
            {
                if (archive != null && archive.entries(4096).stream().anyMatch(entry ->
                    entry.name().matches("[0-9]{4}-[0-9]{2}-[0-9]{2}-" + java.util.regex.Pattern.quote(change))))
                { return outcome(change,id,"name_conflict"); }
            }
            if (receipts.readIfPresent(grant.managedFile(repo.getFullBranch(),change),2048) != null) { return outcome(change,id,"name_conflict"); }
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
                tree.createScaffold(changes,change,metadata,receipts,receipt,binding,grant.managedFile(repo.getFullBranch(),change),grant.managedBinding(repo.getFullBranch(),change));
                return outcome(change,id,"created");
            }
        }
    }
    private static ToolResult outcome(String change,UUID id,String status)
    { return ToolResult.success().put("changeId",change).put("operationId",id.toString()).put("status",status); }
}
