package com.ditrix.edt.mcp.server.utils.snapshot;

import static org.junit.Assert.*;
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
    private static String status(com.ditrix.edt.mcp.server.protocol.ToolResult result)
    {
        return JsonParser.parseString(result.toJson()).getAsJsonObject().get("status").getAsString();
    }
}
