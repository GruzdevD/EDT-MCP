package com.ditrix.edt.mcp.server.utils.snapshot;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import org.eclipse.jgit.dircache.DirCache;
import org.eclipse.jgit.lib.ObjectId;
import org.eclipse.jgit.lib.PersonIdent;
import org.eclipse.jgit.lib.Repository;
import org.eclipse.jgit.revwalk.RevWalk;
import com.ditrix.edt.mcp.server.utils.snapshot.ProjectCommitExecution.Prepared;

/** Atomically publish the loose ref, its two reflogs and selected index edits on supported NTFS worktrees. */
final class PhaseCommitTransaction
{
    static final int INDEX_LIMIT = 32 * 1024 * 1024;
    private PhaseCommitTransaction() { }

    static Prepared commit(Repository repo,ProjectCommitPlan.Plan plan,Runnable release,WindowsSourceTree tree,
        ProjectCommitExecution.Check authorize,ProjectCommitExecution.Journal journal,Prepared resume) throws IOException
    {
        var selection = plan.selection();
        Path root = repo.getWorkTree().toPath(), git = repo.getDirectory().toPath();
        Path branchFile = git.resolve(selection.branch());
        var identity = new PersonIdent(repo);
        try (var work = tree.openProject(root.toString()); var meta = work.gitWriteDirectory();
            var refs = tree.openRepositoryDirectory(git,branchFile.getParent(),true,false);
            var pinned = new ProjectCommitSources(tree,plan.changes()))
        {
            ProjectCommitPolicy.requireRepository(repo,selection);
            byte[] before = meta.readIfPresent("index",INDEX_LIMIT);
            var index = repo.readDirCache();
            ProjectCommitPolicy.requireIndex(index,plan);
            ObjectId commit = resume == null ? ProjectCommitExecution.writeCommit(repo,plan,identity) : ObjectId.fromString(resume.commit());
            var prepared = new Prepared(selection.branch(),selection.parent().name(),commit.name(),plan.tree().name(),
                ProjectCommitExecution.describeIndexChanges(index,plan.edits()));
            if (resume != null)
            {
                try (var walk = new RevWalk(repo))
                {
                    var saved = walk.parseCommit(commit);
                    if (!prepared.equals(resume) || saved.getParentCount() != 1 || !saved.getParent(0).equals(selection.parent())
                        || !saved.getTree().equals(plan.tree()) || !saved.getFullMessage().equals(plan.message()))
                    { throw ProjectCommitPlan.stale(); }
                }
            }
            byte[] next = editIndex(repo,before,plan.edits());
            release.run();
            String name = branchFile.getFileName().toString();
            tree.transaction(tx -> {
                try (var headLock = tree.reserve(tx,meta,"HEAD.lock"); var indexLock = tree.reserve(tx,meta,"index.lock");
                    var packedLock = tree.reserve(tx,meta,"packed-refs.lock"); var refLock = tree.reserve(tx,refs,name + ".lock"))
                {
                    repo.getRefDatabase().refresh();
                    ProjectCommitPolicy.requireRepository(repo,selection);
                    byte[] oldRef = refs.readIfPresent(name,256);
                    if (oldRef != null && !new String(oldRef,StandardCharsets.US_ASCII).strip().equals(prepared.parent()))
                    { throw ProjectCommitPlan.stale(); }
                    tree.write(tx,refs,name,oldRef == null,256,current -> {
                        if (!Arrays.equals(oldRef,current)) { throw ProjectCommitPlan.stale(); }
                        return (prepared.commit()+"\n").getBytes(StandardCharsets.US_ASCII);
                    });
                    tree.write(tx,meta,"index",before == null,INDEX_LIMIT,current -> {
                        if (!Arrays.equals(before,current)) { throw ProjectCommitPlan.stale(); }
                        return next;
                    });
                    boolean logs = repo.getConfig().getBoolean("core",null,"logallrefupdates",true);
                    String line = prepared.parent()+" "+prepared.commit()+" "+identity.toExternalString()+"\tcommit (EDT MCP)\n";
                    for (String ref : java.util.List.of("HEAD",prepared.branch()))
                    {
                        Path log = git.resolve("logs").resolve(ref);
                        try (var dir = tree.openRepositoryDirectory(git,log.getParent(),logs,!logs))
                        {
                            if (dir == null) { continue; }
                            String file = log.getFileName().toString();
                            byte[] old = dir.readIfPresent(file,INDEX_LIMIT);
                            if (logs || old != null)
                            {
                                tree.write(tx,dir,file,old == null,INDEX_LIMIT,current -> {
                                    if (!Arrays.equals(old,current)) { throw ProjectCommitPlan.stale(); }
                                    byte[] suffix = line.getBytes(StandardCharsets.UTF_8);
                                    if (old == null) { return suffix; }
                                    byte[] all = Arrays.copyOf(old,old.length+suffix.length);
                                    System.arraycopy(suffix,0,all,old.length,suffix.length);
                                    return all;
                                });
                            }
                        }
                    }
                    pinned.checkDeletedPaths();
                    journal.prepare(prepared);
                    authorize.run();
                }
                return null;
            });
            repo.getRefDatabase().refresh();
            journal.published();
            journal.finish();
            return prepared;
        }
    }

    static byte[] editIndex(Repository repo,byte[] original,java.util.List<ProjectCommitPlan.Edit> edits) throws IOException
    {
        Path temp = Files.createTempDirectory("edt-phase-index-");
        Path file = temp.resolve("index");
        try
        {
            if (original != null) { Files.write(file,original); }
            DirCache cache = DirCache.lock(file.toFile(),repo.getFS());
            try
            {
                ProjectCommitPlan.apply(cache,edits);
                cache.write();
                if (!cache.commit()) { throw ProjectCommitPlan.stale(); }
            }
            finally { cache.unlock(); }
            return Files.readAllBytes(file);
        }
        finally { Files.deleteIfExists(temp.resolve("index.lock")); Files.deleteIfExists(file); Files.deleteIfExists(temp); }
    }
}
