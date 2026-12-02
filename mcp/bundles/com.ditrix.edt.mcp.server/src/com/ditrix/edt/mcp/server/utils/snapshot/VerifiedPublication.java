package com.ditrix.edt.mcp.server.utils.snapshot;

import java.io.IOException;
import java.time.Clock;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.eclipse.jgit.lib.NullProgressMonitor;
import org.eclipse.jgit.lib.ObjectId;
import org.eclipse.jgit.lib.Repository;
import org.eclipse.jgit.revwalk.RevWalk;
import org.eclipse.jgit.transport.CredentialsProvider;
import org.eclipse.jgit.transport.RemoteConfig;
import org.eclipse.jgit.transport.RemoteRefUpdate;
import org.eclipse.jgit.transport.Transport;
import org.eclipse.jgit.transport.URIish;
import com.ditrix.edt.mcp.server.protocol.McpProtocolHandler;
import com.ditrix.edt.mcp.server.protocol.ToolResult;

/** Publish a committed preview receipt to the explicitly pinned destination. */
public final class VerifiedPublication
{
    private VerifiedPublication() { }

    public static ToolResult publish(String repoId,String project,String branch,String remote,String sha,
        String expected,UUID planId) throws IOException
    {
        if (sha == null || !ObjectId.isId(sha) || expected == null || !(ObjectId.isId(expected) || expected.equals("absent")))
        { throw new IOException("Expected commit SHA and observed remote SHA or absent."); }
        return ProjectReviewHistory.withRepository(repoId,project,branch,(repo,scope) -> {
            var grant = scope.grant().review();
            String uri;
            try { uri = destination(grant,branch,remote); }
            catch (IOException revoked) { return ToolResult.error("Publication is not authorized.").put("status","denied"); }
            var client = McpProtocolHandler.currentAuthenticatedClient();
            ProjectCommitJournal.Receipt archive;
            try (var journal = ProjectCommitJournal.open(ReviewEvidence.state().resolve("project-commits"), Clock.systemUTC()))
            {
                String owner = client.journalOwnerTag(journal.ownershipSecret(),planId);
                archive = journal.findArchive(planId,owner);
                var receipt = archive == null ? journal.find(planId,owner) : archive;
                if (receipt == null || receipt.phase() != ProjectCommitJournal.Phase.COMMITTED
                    || !grant.workTree().equalsIgnoreCase(receipt.scope().workTree())
                    || !branch.equals(receipt.prepared().branch()) || !sha.equals(receipt.prepared().commit()))
                { throw SnapshotSourcePolicy.denied(); }
                if (archive != null)
                {
                    var route = archive.scope().archive();
                    if (!repoId.equals(route.repoId()) || !project.equals(route.projectName())) { throw SnapshotSourcePolicy.denied(); }
                    ArchiveReceipts.require(grant,branch,route.changeId());
                    if (journal.expired(archive)) { return ArchiveReceipts.expired(); }
                }
            }
            try
            {
                return send(repo,branch,remote,uri,ObjectId.fromString(sha),
                    expected.equals("absent") ? ObjectId.zeroId() : ObjectId.fromString(expected),() -> {
                        var current = ProjectReviewHistory.requireScope(SnapshotSourcePolicy.require(project,List.of()),repoId,branch);
                        if (!grant.equals(current)) { throw SnapshotSourcePolicy.denied(); }
                        if (archive != null)
                        {
                            ArchiveReceipts.require(current,branch,archive.scope().archive().changeId());
                            if (Clock.systemUTC().millis() >= archive.expiresAt()) { throw new ExpiredArchive(); }
                        }
                    });
            }
            catch (ExpiredArchive expired)
            {
                return ArchiveReceipts.expired();
            }
        });
    }

    private static final class ExpiredArchive extends IOException
    {
        private static final long serialVersionUID = 1L;
    }

    static String destination(ReviewScope grant, String branch, String remote) throws IOException
    {
        String uri = grant.publishTargets().getOrDefault(branch,Map.of()).get(remote);
        if (uri == null) { throw SnapshotSourcePolicy.denied(); }
        return uri;
    }

    static ToolResult send(Repository repo,String branch,String remote,String uri,ObjectId sha,ObjectId expected)
        throws IOException
    {
        return send(repo,branch,remote,uri,sha,expected,() -> {});
    }

    static ToolResult send(Repository repo,String branch,String remote,String uri,ObjectId sha,ObjectId expected,
        ProjectCommitExecution.Check authorize) throws IOException
    {
        URIish destination;
        try
        {
            var configured = new RemoteConfig(repo.getConfig(),remote);
            List<URIish> targets = configured.getPushURIs().isEmpty() ? configured.getURIs() : configured.getPushURIs();
            if (targets.size() != 1 || !targets.get(0).equals(new URIish(uri)) || targets.get(0).getPass() != null)
            { throw SnapshotSourcePolicy.denied(); }
            destination = targets.get(0);
        }
        catch (java.net.URISyntaxException invalid) { throw SnapshotSourcePolicy.denied(); }
        ToolResult result = ToolResult.success().put("branch",branch).put("remote",remote).put("commitSha",sha.name());
        try (var transport = transport(repo,destination); var connection = transport.openPush())
        {
            var ref = connection.getRef(branch);
            ObjectId observed = ref == null ? ObjectId.zeroId() : ref.getObjectId();
            if (sha.equals(observed))
            {
                authorize.run();
                return result.put("status","published").put("observedSha",sha.name());
            }
            if (!expected.equals(observed)) { return result.put("status","conflict").put("observedSha",observed.name()); }
            try (var walk = new RevWalk(repo))
            {
                if (!expected.equals(ObjectId.zeroId()) && (!repo.hasObject(expected)
                    || !walk.isMergedInto(walk.parseCommit(expected),walk.parseCommit(sha))))
                { return result.put("status","conflict").put("observedSha",observed.name()); }
            }
            var update = new RemoteRefUpdate(repo,sha.name(),sha,branch,false,null,expected);
            authorize.run();
            try { connection.push(NullProgressMonitor.INSTANCE,Map.of(branch,update)); }
            catch (IOException interrupted) { /* The receiver may already have published. Reconcile below. */ }
        }
        catch (org.eclipse.jgit.errors.TransportException unreachable) { return result.put("status","unknown"); }
        try (var transport = transport(repo,destination); var connection = transport.openPush())
        {
            var ref = connection.getRef(branch);
            ObjectId observed = ref == null ? ObjectId.zeroId() : ref.getObjectId();
            return result.put("status",sha.equals(observed) ? "published" : "conflict").put("observedSha",observed.name());
        }
        catch (IOException unreachable) { return result.put("status","unknown"); }
    }

    static Transport transport(Repository repo,URIish destination) throws IOException
    {
        var transport = Transport.open(repo,destination);
        transport.setTimeout(30);
        var credentials = CredentialsProvider.getDefault();
        if (credentials != null && !credentials.isInteractive()) { transport.setCredentialsProvider(credentials); }
        else { transport.setCredentialsProvider(null); }
        return transport;
    }
}
