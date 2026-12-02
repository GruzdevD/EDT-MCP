package com.ditrix.edt.mcp.server.utils.snapshot;

import java.io.IOException;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

import org.eclipse.jgit.lib.ObjectId;

import com.ditrix.edt.mcp.server.protocol.McpProtocolHandler;
import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.utils.snapshot.ProjectCommitJournal.ArchiveMatch;
import com.ditrix.edt.mcp.server.utils.snapshot.ProjectCommitJournal.Receipt;

/** Archive receipts are addressable after the working change has moved. */
final class ArchiveReceipts
{
    private ArchiveReceipts() { }

    static ToolResult lookup(ChangeArtifacts.Query q, UUID planId, String commitSha) throws IOException
    {
        if (commitSha != null && !ObjectId.isId(commitSha))
        {
            throw new IOException("Archive receipt lookup requires a full commit SHA.");
        }
        return ProjectReviewHistory.withRepository(q.repoId(),q.projectName(),q.branch(),(repo,scope) -> {
            var grant = scope.grant().review();
            require(grant,q.branch(),q.changeId());
            var client = McpProtocolHandler.currentAuthenticatedClient();
            try (var journal = ProjectCommitJournal.open(ReviewEvidence.state().resolve("project-commits"),Clock.systemUTC()))
            {
                byte[] secret = journal.ownershipSecret();
                var matches = journal.discoverArchives(q,grant.workTree(),planId,commitSha,id -> client.journalOwnerTag(secret,id));
                return lookupResult(q,journal,matches);
            }
        });
    }

    static ToolResult lookupResult(ChangeArtifacts.Query q, ProjectCommitJournal journal, List<ArchiveMatch> matches)
    {
        var current = matches.stream().filter(match -> !journal.expired(match.receipt())).toList();
        if (current.size() > 1)
        {
            return ToolResult.error("Multiple archive receipts match. Specify operationId or an unambiguous commitSha.")
                .put("status","ambiguous").put("matches",current.stream()
                    .map(match -> java.util.Map.of("planId",match.planId(),"commitSha",match.receipt().prepared().commit())).toList());
        }
        if (current.isEmpty())
        {
            return matches.isEmpty()
                ? ToolResult.error("No matching authorized archive receipt.").put("status","unavailable")
                : expired();
        }
        var match = current.get(0);
        return describe(q,match.planId(),match.receipt());
    }

    static void require(ReviewScope grant, String branch, String changeId) throws IOException
    {
        ChangeArtifacts.require(grant,branch,changeId,"archive");
        ChangeArtifacts.require(grant,branch,changeId,"read");
        if (!grant.contextBranches().contains(branch)) { throw SnapshotSourcePolicy.denied(); }
    }

    static ToolResult expired()
    {
        return ToolResult.error("The archive receipt has expired.").put("status","expired");
    }

    static ToolResult describe(ChangeArtifacts.Query q, UUID planId, Receipt receipt)
    {
        var commit = receipt.prepared();
        return ToolResult.success().put("status","committed").put("repoId",q.repoId()).put("branch",q.branch())
            .put("projectName",q.projectName()).put("changeId",q.changeId()).put("planId",planId.toString())
            .put("commitSha",commit.commit()).put("parentSha",commit.parent()).put("treeId",commit.tree())
            .put("validationReceiptId",receipt.scope().archive().validationReceiptId())
            .put("retainUntil",Instant.ofEpochMilli(receipt.expiresAt()).toString());
    }
}
