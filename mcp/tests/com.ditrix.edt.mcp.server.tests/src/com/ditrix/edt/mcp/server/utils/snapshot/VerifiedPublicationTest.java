package com.ditrix.edt.mcp.server.utils.snapshot;

import static org.junit.Assert.*;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.eclipse.jgit.api.Git;
import org.eclipse.jgit.lib.ObjectId;
import org.eclipse.jgit.lib.PersonIdent;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import com.google.gson.JsonParser;

public class VerifiedPublicationTest
{
    @Rule public TemporaryFolder fixture = new TemporaryFolder();

    @Test public void publishesOnlyTheExpectedFastForwardAndReconcilesLostResponse() throws Exception
    {
        String branch = "refs/heads/main";
        try (var remote = Git.init().setBare(true).setDirectory(fixture.newFolder("remote.git")).call();
            var local = Git.init().setInitialBranch("main").setDirectory(fixture.newFolder("work")).call())
        {
            String uri = remote.getRepository().getDirectory().toURI().toString();
            var repo = local.getRepository();
            var config = repo.getConfig();
            config.setString("remote","origin","url",uri);
            config.save();
            var author = new PersonIdent("Fixture","fixture@example.invalid");
            var first = local.commit().setSign(false).setAllowEmpty(true).setAuthor(author).setCommitter(author).setMessage("first").call();
            var next = local.commit().setSign(false).setAllowEmpty(true).setAuthor(author).setCommitter(author).setMessage("next").call();
            var none = ObjectId.zeroId();
            assertThrows(java.io.IOException.class, () -> VerifiedPublication.send(repo,branch,"origin",uri,first,none,
                () -> { throw SnapshotSourcePolicy.denied(); }));
            assertNull(remote.getRepository().resolve(branch));
            assertEquals("published",status(VerifiedPublication.send(repo,branch,"origin",uri,first,none)));
            assertEquals("published",status(VerifiedPublication.send(repo,branch,"origin",uri,first,none)));
            assertEquals("conflict",status(VerifiedPublication.send(repo,branch,"origin",uri,next,none)));
            assertEquals("published",status(VerifiedPublication.send(repo,branch,"origin",uri,next,first)));
            assertEquals("conflict",status(VerifiedPublication.send(repo,branch,"origin",uri,first,next)));
            assertEquals(next.name(),remote.getRepository().resolve(branch).name());
            assertThrows(java.io.IOException.class, () -> VerifiedPublication.send(repo,branch,"origin",uri + "-changed",first,next));
            var revoked = new ReviewScope("repo",repo.getWorkTree().getPath(),java.util.Set.of(branch));
            assertThrows(java.io.IOException.class, () -> VerifiedPublication.destination(revoked,branch,"origin"));
        }
    }

    @Test public void recoversAnArchiveTheNextDayAndPublishesItsExactSha() throws Exception
    {
        String branch = "refs/heads/main";
        var start = Clock.fixed(Instant.parse("2026-12-02T10:00:00Z"),ZoneOffset.UTC);
        var journalPath = fixture.newFolder("journal").toPath();
        UUID archiveId = UUID.randomUUID();
        try (var remote = Git.init().setBare(true).setDirectory(fixture.newFolder("archive.git")).call();
            var local = Git.init().setInitialBranch("main").setDirectory(fixture.newFolder("work-archive")).call())
        {
            var repo = local.getRepository();
            String root = repo.getWorkTree().getPath();
            String uri = remote.getRepository().getDirectory().toURI().toString();
            repo.getConfig().setString("remote","origin","url",uri);
            repo.getConfig().save();
            var author = new PersonIdent("Fixture","fixture@example.invalid");
            var parent = local.commit().setSign(false).setAllowEmpty(true).setAuthor(author).setCommitter(author).setMessage("base").call();
            var archived = local.commit().setSign(false).setAllowEmpty(true).setAuthor(author).setCommitter(author).setMessage("archive demo").call();
            var identity = new ProjectCommitExecution.Prepared(branch,parent.name(),archived.name(),archived.getTree().name(),List.of());
            var q = new ChangeArtifacts.Query("app","Base",branch,"demo",null);
            var route = new ProjectCommitJournal.ArchiveRoute("app","Base","demo","validation");
            var scope = new ProjectCommitJournal.Scope(root,List.of(),List.of(),null,true,route);
            try (var journal = ProjectCommitJournal.open(journalPath,start))
            {
                record(journal,archiveId,scope,identity);
            }

            try (var journal = ProjectCommitJournal.open(journalPath,Clock.offset(start,Duration.ofDays(1))))
            {
                assertTrue(journal.discoverArchives(q,root,null,null,id -> "new-owner").isEmpty());
                var found = journal.discoverArchives(q,root,null,null,id -> "owner");
                var recovered = JsonParser.parseString(ArchiveReceipts.lookupResult(q,journal,found).toJson()).getAsJsonObject();
                assertEquals(archiveId.toString(),recovered.get("planId").getAsString());
                assertEquals(parent.name(),recovered.get("parentSha").getAsString());
                assertEquals(archived.getTree().name(),recovered.get("treeId").getAsString());
                assertEquals(archived.name(),recovered.get("commitSha").getAsString());
                assertEquals("2026-12-09T10:00:00Z",recovered.get("retainUntil").getAsString());
                assertEquals("validation",recovered.get("validationReceiptId").getAsString());

                var none = ObjectId.zeroId();
                // Drop the first result as a client would after a lost response, then reconcile by SHA.
                VerifiedPublication.send(repo,branch,"origin",uri,archived,none);
                assertEquals("published",status(VerifiedPublication.send(repo,branch,"origin",uri,archived,none)));
                assertEquals(archived.name(),remote.getRepository().resolve(branch).name());
                assertEquals(archived.name(),repo.resolve(branch).name());

                UUID duplicate = UUID.randomUUID();
                record(journal,duplicate,scope,identity);
                assertEquals("ambiguous",status(ArchiveReceipts.lookupResult(q,journal,
                    journal.discoverArchives(q,root,null,archived.name(),id -> "owner"))));
                assertEquals("committed",status(ArchiveReceipts.lookupResult(q,journal,
                    journal.discoverArchives(q,root,archiveId,archived.name(),id -> "owner"))));
                var revoked = new ReviewScope("app",root,Set.of(branch));
                assertThrows(java.io.IOException.class,() -> VerifiedPublication.destination(revoked,branch,"origin"));
                assertThrows(java.io.IOException.class,() -> VerifiedPublication.send(repo,branch,"origin",uri,archived,none,
                    () -> { throw SnapshotSourcePolicy.denied(); }));
            }
            try (var journal = ProjectCommitJournal.open(journalPath,Clock.offset(start,Duration.ofDays(7))))
            {
                assertEquals("expired",status(ArchiveReceipts.lookupResult(q,journal,
                    journal.discoverArchives(q,root,archiveId,archived.name(),id -> "owner"))));
                assertTrue(journal.expired(journal.findArchive(archiveId,"owner")));
                assertThrows(java.io.IOException.class,() -> journal.find(archiveId,"owner"));
            }
            String unavailable = fixture.getRoot().toPath().resolve("missing.git").toUri().toString();
            repo.getConfig().setString("remote","origin","url",unavailable);
            assertEquals("unknown",status(VerifiedPublication.send(repo,branch,"origin",unavailable,archived,ObjectId.zeroId())));
        }
    }

    private static void record(ProjectCommitJournal journal, UUID id, ProjectCommitJournal.Scope scope,
        ProjectCommitExecution.Prepared identity) throws Exception
    {
        var recorder = journal.begin(id,"owner",scope);
        recorder.prepare(identity);
        recorder.published();
        recorder.finish();
    }

    private static String status(com.ditrix.edt.mcp.server.protocol.ToolResult result)
    {
        return JsonParser.parseString(result.toJson()).getAsJsonObject().get("status").getAsString();
    }
}
