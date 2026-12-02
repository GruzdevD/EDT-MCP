package com.ditrix.edt.mcp.server.utils.snapshot;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.util.*;
import org.eclipse.jgit.lib.Repository;
import com.ditrix.edt.mcp.server.protocol.GsonProvider;
import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.utils.ConsentPreview;
import com.ditrix.edt.mcp.server.utils.DestructiveConsentGate;
import com.ditrix.edt.mcp.server.utils.snapshot.OpenSpecPhasePlan.*;
import com.ditrix.edt.mcp.server.utils.snapshot.SnapshotSourcePolicy.Access;
import com.ditrix.edt.mcp.server.utils.snapshot.SnapshotSourcePolicy.Grant;

public final class OpenSpecLifecycle
{
    private OpenSpecLifecycle() { }
    public static ToolResult execute(ChangeArtifacts.Query q,String operation,String phase,String id,String path,int offset) throws IOException
    {
        return execute(q,operation,phase,id,path,offset,null,null,null);
    }

    public static ToolResult execute(ChangeArtifacts.Query q,String operation,String phase,String id,String path,int offset,
        String validationReceiptId,String commitSha,String designReason) throws IOException
    {
        if (q.commitSha() != null || !ChangeArtifacts.validId(q.changeId())) { throw SnapshotSourcePolicy.denied(); }
        boolean lookup = "receipt".equals(operation) && "archive".equals(phase);
        if (commitSha != null && !lookup || validationReceiptId != null && !("confirm".equals(operation) && "archive".equals(phase))
            || designReason != null && !("preview".equals(operation) && "design".equals(phase)))
        { throw SnapshotSourcePolicy.denied(); }
        if (lookup)
        {
            return ArchiveReceipts.lookup(q,id == null ? null : UUID.fromString(id),commitSha);
        }
        if ("create".equals(operation)) { return OpenSpecScaffold.create(q,UUID.fromString(id)); }
        boolean preview = "preview".equals(operation);
        boolean read = "read".equals(operation);
        boolean replan = "replan".equals(operation);
        if (!preview && !read && !replan && !"confirm".equals(operation) || !("design".equals(phase) || "archive".equals(phase)))
        { throw SnapshotSourcePolicy.denied(); }
        UUID planId = preview ? UUID.randomUUID() : UUID.fromString(id);
        Access access = access(q,phase,!preview && !read);
        Grant grant = access.projects().get(0).grant();
        Path root = Path.of(grant.review().workTree());
        Path state = ReviewEvidence.state();
        Path plans = Files.createDirectories(state.resolve("openspec-plans"));
        // The same process/file lock serializes previews, confirmations and Git recovery receipts.
        try (var journal = ProjectCommitJournal.open(state.resolve("project-commits"),Clock.systemUTC()))
        {
            String owner = access.client().journalOwnerTag(journal.ownershipSecret(),planId);
            if ("confirm".equals(operation) && "archive".equals(phase))
            {
                var stored = journal.findArchive(planId,owner);
                if (stored != null)
                {
                    var coordinates = stored.scope().archive();
                    if (!coordinates.matches(q) || !stored.prepared().branch().equals(q.branch())
                        || !stored.scope().workTree().equalsIgnoreCase(root.toString())
                        || !coordinates.validationReceiptId().equals(validationReceiptId))
                    { throw SnapshotSourcePolicy.denied(); }
                    if (journal.expired(stored)) { return ArchiveReceipts.expired(); }
                    if (stored.phase() == ProjectCommitJournal.Phase.COMMITTED)
                    {
                        verify(q,phase,grant);
                        return ArchiveReceipts.describe(q,planId,stored);
                    }
                }
            }
            Path legacy = plans.resolve(planId + ".json");
            Path pending = Files.exists(legacy) ? legacy : plans.resolve(planId + ".preview");
            Path recovery = plans.resolve(planId + ".confirm");
            Path done = plans.resolve(planId + ".done");
            Path file = Files.exists(done) ? done : Files.exists(recovery) ? recovery : pending;
            return ProjectSourceManifest.withCommitRepository(access.tree(),root,(repo,release) -> {
                if (!q.branch().equals(repo.getFullBranch())) { throw SnapshotSourcePolicy.denied(); }
                if (preview)
                {
                    prune(plans,journal);
                    try
                    {
                        Preview record = prepare(q,phase,repo,grant,owner,planId,designReason);
                        ProjectCommitJournal.replace(file,GsonProvider.toJson(record).getBytes(java.nio.charset.StandardCharsets.UTF_8));
                        return prepared(planId,record);
                    }
                    catch (ArchiveValidation.Rejected rejected) { return rejected.result(); }
                }
                if (!Files.isRegularFile(file) || Files.size(file) > 1024*1024) { throw SnapshotSourcePolicy.denied(); }
                Preview record = GsonProvider.fromJson(Files.readString(file),Preview.class);
                if (!owner.equals(record.owner()) || !q.changeId().equals(record.change()) || !q.branch().equals(record.branch())
                    || !q.repoId().equals(record.repoId()) || !q.projectName().equals(record.project()) || !phase.equals(record.phase()))
                { throw SnapshotSourcePolicy.denied(); }
                if (read)
                {
                    if (record.expires() < System.currentTimeMillis()) { throw ProjectCommitPlan.stale(); }
                    return readPreview(repo,record,path,offset);
                }
                var receipt = journal.find(planId,owner);
                if (file.equals(done) && receipt == null) { throw ProjectCommitPlan.stale(); }
                if ("archive".equals(phase) && !replan)
                {
                    if (record.validation() == null && (receipt == null || receipt.phase() != ProjectCommitJournal.Phase.COMMITTED))
                    { return ToolResult.error("Preview the archive again to obtain strict validation.").put("status","repreview_required"); }
                    if (record.validation() != null) { record.validation().require(planId,validationReceiptId,record); }
                }
                if (receipt != null)
                {
                    boolean complete = receipt.phase() == ProjectCommitJournal.Phase.COMMITTED;
                    if (!complete && receipt.prepared().commit().equals(repo.resolve("HEAD").name()))
                    {
                        // New phase plans publish ref, reflogs and index together. Legacy receipts may need index recovery.
                        complete = record.atomicGit() || ProjectCommitExecution.recover(repo,receipt.prepared(),release)
                            == ProjectCommitExecution.Recovery.COMMITTED;
                        if (complete) { journal.finish(planId,receipt); }
                    }
                    if (!complete && receipt.scope().atomicPhase())
                    {
                        try (var walk = new org.eclipse.jgit.revwalk.RevWalk(repo))
                        {
                            complete = walk.isMergedInto(walk.parseCommit(org.eclipse.jgit.lib.ObjectId.fromString(receipt.prepared().commit())),
                                walk.parseCommit(repo.resolve("HEAD")));
                            if (complete) { journal.finish(planId,receipt); }
                        }
                    }
                    if (complete) { markDone(file,done); }
                    if (complete && receipt.scope().archive() != null)
                    {
                        return ArchiveReceipts.describe(q,planId,journal.findArchive(planId,owner));
                    }
                    if (complete || receipt.phase() != ProjectCommitJournal.Phase.PREPARED
                        || !receipt.scope().atomicPhase() && !record.parent().equals(repo.resolve("HEAD").name())) { return result(planId,receipt.prepared(),complete); }
                    // PREPARED at the original parent: verify the post-archive worktree and resume the exact object.

                }
                Map<String,byte[]> inputs = OpenSpecContext.capture(repo,grant.review(),q.changeId());
                Path git = repo.getDirectory().toPath();
                String marker = record.archiveMarker() == null ? planId + ".receipt" : record.archiveMarker();
                String markerOwner = record.markerOwner() == null ? owner : record.markerOwner();
                boolean applied;
                try (var saved = access.tree().openRepositoryDirectory(git,git.resolve("openspec-archives"),false,true))
                { applied = saved != null && Arrays.equals(saved.readIfPresent(marker,256),markerOwner.getBytes(java.nio.charset.StandardCharsets.US_ASCII)); }
                if (!record.parent().equals(repo.resolve("HEAD").name()) && applied)
                {
                    if (!replan) { return ToolResult.success().put("status","repreview_required").put("planId",planId.toString()); }
                    if (!record.after().equals(OpenSpecPhasePlan.digest(inputs))) { throw ProjectCommitPlan.stale(); }
                    UUID fresh = UUID.randomUUID();
                    prune(plans,journal);
                    Preview updated = replanArchive(repo,grant,record,inputs,marker,markerOwner,
                        access.client().journalOwnerTag(journal.ownershipSecret(),fresh),fresh);
                    ProjectCommitJournal.replace(plans.resolve(fresh + ".preview"),GsonProvider.toJson(updated).getBytes(java.nio.charset.StandardCharsets.UTF_8));
                    if (receipt != null && receipt.scope().atomicPhase()) { journal.supersede(planId,receipt); }
                    return prepared(fresh,updated);
                }
                if (!record.parent().equals(repo.resolve("HEAD").name()) && !applied && receipt != null && receipt.scope().atomicPhase())
                {
                    journal.supersede(planId,receipt);
                    return ToolResult.success().put("status","repreview_required").put("planId",planId.toString());
                }
                if (replan) { throw ProjectCommitPlan.stale(); }
                if (!record.parent().equals(repo.resolve("HEAD").name())
                    || !record.matchesInputs(inputs,applied)
                    || (!applied || record.archiveMarker() != null && file.equals(pending)) && receipt == null && record.expires() < System.currentTimeMillis()) { throw ProjectCommitPlan.stale(); }
                Archive archive = !applied && phase.equals("archive") ? OpenSpecPhasePlan.archive(inputs,q.changeId()) : null;
                var output = archive == null ? inputs : archive.output();
                var material = OpenSpecPhasePlan.plan(repo,grant,q.branch(),record.message(),output,record.paths());
                if (!record.tree().equals(material.plan().tree().name()) || !record.index().equals(material.index())
                    || !record.after().equals(OpenSpecPhasePlan.digest(output))) { throw ProjectCommitPlan.stale(); }
                var summary = new ConsentPreview("Confirm " + phase + " commit",record.branch() + " | " + record.tree(),
                    record.paths().size(),record.paths().stream().limit(10).toList());
                var decision = DestructiveConsentGate.getInstance().requireConsent("confirm_project_commit",summary);
                if (decision != DestructiveConsentGate.ConsentDecision.ALLOW)
                { throw new IOException(DestructiveConsentGate.consentDeniedMessage(decision,"confirm_project_commit")); }
                verify(q,phase,grant);
                if ("archive".equals(phase))
                {
                    // Consent can take time. Check the full pinned OpenSpec input set again before
                    // moving any working files or opening the durable commit journal.
                    var live = OpenSpecContext.capture(repo,grant.review(),q.changeId());
                    if (!record.matchesInputs(live,applied))
                    { throw ProjectCommitPlan.stale(); }
                }
                var plan = material.plan();
                var archiveScope = record.validation() == null ? null : new ProjectCommitJournal.ArchiveRoute(
                    q.repoId(),q.projectName(),q.changeId(),record.validation().receiptId());
                var scope = new ProjectCommitJournal.Scope(root.toString(),List.of(grant),List.of(grant),null,true,archiveScope);
                var writer = receipt == null ? journal.begin(planId,owner,scope) : journal.resume(planId,receipt);
                if (file.equals(pending)) { Files.move(pending,recovery,java.nio.file.StandardCopyOption.ATOMIC_MOVE); }
                if (archive != null) { applyArchive(access.tree(),repo,q.changeId(),archive,marker,owner); }
                var committed = PhaseCommitTransaction.commit(repo,plan,release,access.tree(),
                    () -> verify(q,phase,grant),writer,receipt == null ? null : receipt.prepared());
                markDone(recovery,done);
                if (archiveScope != null)
                {
                    return ArchiveReceipts.describe(q,planId,journal.findArchive(planId,owner));
                }
                return result(planId,committed,true);
            });
        }
    }

    private static ToolResult prepared(UUID id,Preview record)
    {
        boolean passed = record.validation() == null || record.validation().passed();
        ToolResult result = (passed ? ToolResult.success() : ToolResult.error("Strict archive validation failed."))
            .put("status",passed ? "prepared" : "validation_failed").put("planId",id.toString()).put("parentSha",record.parent())
            .put("treeId",record.tree()).put("paths",record.paths()).put("message",record.message()).put("expiresAt",record.expires());
        if (record.validation() != null) { result.put("validationReceipt",record.validation()); }
        return result;
    }

    static Preview replanArchive(Repository repo,Grant grant,Preview old,Map<String,byte[]> inputs,String marker,
        String markerOwner,String owner) throws IOException
    {
        return replanArchive(repo,grant,old,inputs,marker,markerOwner,owner,UUID.randomUUID());
    }

    private static Preview replanArchive(Repository repo,Grant grant,Preview old,Map<String,byte[]> inputs,String marker,
        String markerOwner,String owner,UUID planId) throws IOException
    {
        String parent = repo.resolve("HEAD").name();
        for (String path : old.paths())
        {
            String suffix = ":openspec/" + path;
            if (!Objects.equals(repo.resolve(old.parent()+suffix),repo.resolve(parent+suffix))) { throw ProjectCommitPlan.stale(); }
        }
        var material = OpenSpecPhasePlan.plan(repo,grant,old.branch(),old.message(),inputs,old.paths());
        persistTree(repo,material.plan());
        String tree = material.plan().tree().name();
        var q = new ChangeArtifacts.Query(old.repoId(),old.project(),old.branch(),old.change(),null);
        Map<String,byte[]> original = unarchiveInputs(repo,old,inputs);
        var validation = ArchiveValidation.create(q,planId,parent,tree,original,repo,ArchiveValidation.change(original,q.changeId()));
        return new Preview(old.repoId(),old.project(),old.branch(),old.change(),old.phase(),parent,tree,
            old.message(),old.before(),old.after(),old.destination(),old.paths(),material.index(),System.currentTimeMillis()+300000,
            owner,true,marker,markerOwner,validation);
    }

    private static Map<String,byte[]> unarchiveInputs(Repository repo,Preview old,Map<String,byte[]> inputs) throws IOException
    {
        String archived = "changes/archive/" + old.destination() + "/";
        String active = "changes/" + old.change() + "/";
        var original = new TreeMap<>(inputs);
        for (var entry : inputs.entrySet())
        {
            if (entry.getKey().startsWith(archived))
            {
                original.remove(entry.getKey());
                original.put(active + entry.getKey().substring(archived.length()),entry.getValue());
            }
        }
        for (String path : old.paths())
        {
            if (!path.startsWith("specs/")) { continue; }
            var priorBlob = repo.resolve(old.parent() + ":openspec/" + path);
            if (priorBlob == null) { original.remove(path); }
            else { original.put(path,repo.open(priorBlob,org.eclipse.jgit.lib.Constants.OBJ_BLOB).getCachedBytes(512*1024)); }
        }
        if (!old.before().equals(OpenSpecPhasePlan.digest(original))) { throw ProjectCommitPlan.stale(); }
        return original;
    }

    private static void markDone(Path file,Path done) throws IOException
    {
        if (!file.equals(done)) { Files.move(file,done,java.nio.file.StandardCopyOption.ATOMIC_MOVE); }
    }

    static Preview prepare(ChangeArtifacts.Query q,String phase,Repository repo,Grant grant,String owner) throws IOException
    {
        return prepare(q,phase,repo,grant,owner,UUID.randomUUID(),null);
    }

    static Preview prepare(ChangeArtifacts.Query q,String phase,Repository repo,Grant grant,String owner,String designReason) throws IOException
    {
        return prepare(q,phase,repo,grant,owner,UUID.randomUUID(),designReason);
    }

    static Preview prepare(ChangeArtifacts.Query q,String phase,Repository repo,Grant grant,String owner,UUID planId,
        String designReason) throws IOException
    {
        Map<String,byte[]> before = OpenSpecContext.capture(repo,grant.review(),q.changeId());
        if (!before.containsKey("changes/" + q.changeId() + "/.openspec.yaml")) { throw SnapshotSourcePolicy.denied(); }
        ArchiveValidation.Check sourceCheck = "archive".equals(phase) ? ArchiveValidation.change(before,q.changeId()) : null;
        Archive archive;
        try { archive = sourceCheck == null ? null : OpenSpecPhasePlan.archive(before,q.changeId()); }
        catch (IOException failure)
        {
            if (sourceCheck != null && sourceCheck.exitCode() != 0) { throw new ArchiveValidation.Rejected(sourceCheck,failure); }
            throw failure;
        }
        Map<String,byte[]> after = archive == null ? before : archive.output();
        var paths = new TreeSet<>(OpenSpecPhasePlan.designPaths(repo,q.changeId(),before));
        if (archive != null)
        {
            for (var entry : archive.base().entrySet())
            {
                var id = repo.resolve("HEAD:openspec/" + entry.getKey());
                byte[] committed = id == null ? null : repo.open(id,org.eclipse.jgit.lib.Constants.OBJ_BLOB).getCachedBytes(512*1024);
                if (!Arrays.equals(committed,entry.getValue())) { throw ProjectCommitPlan.stale(); }
            }
            for (var name : archive.docs().keySet()) { paths.add("changes/archive/" + archive.destination() + "/" + name); }
            paths.addAll(archive.next().keySet());
        }
        String shortBranch = Repository.shortenRefName(q.branch());
        String prefix = ticketPrefix(shortBranch);
        String message = archive == null ? OpenSpecDesign.message(prefix,q.changeId(),designReason) : prefix + "archive " + q.changeId();
        var material = OpenSpecPhasePlan.plan(repo,grant,q.branch(),message,after,List.copyOf(paths));
        persistTree(repo,material.plan());
        String parent = material.plan().selection().parent().name();
        String treeId = material.plan().tree().name();
        var validation = archive == null ? null : ArchiveValidation.create(q,planId,parent,treeId,before,repo,sourceCheck);
        return new Preview(q.repoId(),q.projectName(),q.branch(),q.changeId(),phase,parent,treeId,
            message,OpenSpecPhasePlan.digest(before),OpenSpecPhasePlan.digest(after),archive == null ? null : archive.destination(),
            material.paths(),material.index(),System.currentTimeMillis()+300000,owner,true,null,null,validation);
    }

    private static void persistTree(Repository repo,ProjectCommitPlan.Plan plan) throws IOException
    {
        // Store the immutable candidate tree so another request can inspect bytes before confirmation.
        try (var walk = new org.eclipse.jgit.revwalk.RevWalk(repo); var inserter = repo.newObjectInserter())
        {
            var tree = ProjectCommitPlan.readTree(walk,plan.selection().parent());
            for (var edit : plan.changes())
            {
                if (edit.blob() != null && !edit.blob().equals(inserter.insert(org.eclipse.jgit.lib.Constants.OBJ_BLOB,
                    edit.selected().source().disk().bytes()))) { throw ProjectCommitPlan.stale(); }
            }
            ProjectCommitPlan.apply(tree,plan.edits());
            if (!tree.writeTree(inserter).equals(plan.tree())) { throw ProjectCommitPlan.stale(); }
            inserter.flush();
        }

    }

    static ToolResult readPreview(Repository repo, Preview plan,String path,int offset) throws IOException
    {
        if (path == null || !plan.paths().contains(path) || offset < 0) { throw SnapshotSourcePolicy.denied(); }
        try (var entry = org.eclipse.jgit.treewalk.TreeWalk.forPath(repo,"openspec/" + path,org.eclipse.jgit.lib.ObjectId.fromString(plan.tree())))
        {
            var result = ToolResult.success().put("path",path).put("treeId",plan.tree());
            if (entry == null) { return result.put("status","deleted").put("complete",true); }
            byte[] bytes = repo.open(entry.getObjectId(0),org.eclipse.jgit.lib.Constants.OBJ_BLOB).getCachedBytes(512*1024);
            if (offset > bytes.length) { throw SnapshotSourcePolicy.denied(); }
            int end = Math.min(bytes.length,offset+16384);
            return result.put("status","content").put("blobId",entry.getObjectId(0).name()).put("offset",offset)
                .put("nextOffset",end).put("complete",end == bytes.length)
                .put("base64",Base64.getEncoder().encodeToString(Arrays.copyOfRange(bytes,offset,end)));
        }
    }

    static String ticketPrefix(String branch)
    {
        var match = java.util.regex.Pattern.compile("(?:feature|bugfix|hotfix|chore|refactor)[/-]([A-Z][A-Z0-9]+-[0-9]+)").matcher(branch);
        if (!match.find())
        {
            match = java.util.regex.Pattern.compile("^([A-Z][A-Z0-9]+-[0-9]+)[-/]").matcher(branch);
            if (!match.find()) { return ""; }
        }
        return "[" + match.group(1) + "] ";
    }

    static void applyArchive(WindowsSourceTree tree,Repository repo,String change,Archive a,String marker,String owner) throws IOException
    {
        Path root = repo.getWorkTree().toPath();
        Path git = repo.getDirectory().toPath();
        try (var spec = tree.openRepositoryDirectory(root,root.resolve("openspec"),false,false);
            var changes = spec.child("changes");
            var archive = tree.openRepositoryDirectory(root,root.resolve("openspec/changes/archive"),true,false);
            var receipts = tree.openRepositoryDirectory(git,git.resolve("openspec-archives"),true,false))
        {
            tree.archive(spec,changes,archive,receipts,marker,owner.getBytes(java.nio.charset.StandardCharsets.US_ASCII),
                change,a.destination(),a.docs(),a.base(),a.next());
        }
    }

    private static Access access(ChangeArtifacts.Query q,String phase,boolean write) throws IOException
    {
        Access access = SnapshotSourcePolicy.require(q.projectName(),List.of());
        var scope = ProjectReviewHistory.requireScope(access,q.repoId(),q.branch());
        var grant = access.projects().get(0).grant();
        ChangeArtifacts.require(scope,q.branch(),q.changeId(),phase.equals("archive") ? "archive" : "include");
        ChangeArtifacts.require(scope,q.branch(),q.changeId(),"read");
        if (!scope.contextBranches().contains(q.branch()) || !grant.commitBranches().contains(q.branch()) || write && !grant.commit())
        { throw SnapshotSourcePolicy.denied(); }
        return access;
    }
    private static void verify(ChangeArtifacts.Query q,String phase,Grant original) throws IOException
    { if (!access(q,phase,true).projects().get(0).grant().equals(original)) { throw SnapshotSourcePolicy.denied(); } }
    static void prune(Path plans,ProjectCommitJournal journal) throws IOException
    {
        try (var files = Files.list(plans))
        {
            int count = 0;
            for (Path path : files.toList())
            {
                long age = System.currentTimeMillis() - Files.getLastModifiedTime(path).toMillis();
                String name = path.getFileName().toString();
                if (name.endsWith(".preview") && age >= 300000) { Files.delete(path); continue; }
                if (name.endsWith(".json") && age >= 300000 && age < 7L*86400000) { continue; } // legacy applied plans may still be retried
                if (name.endsWith(".done") && age > 7L*86400000) { Files.delete(path); }
                else if (name.endsWith(".json") && age > 7L*86400000
                    && !journal.needsRecovery(UUID.fromString(name.substring(0,name.length()-5)))) { Files.delete(path); }
                else if ((name.endsWith(".json") || name.endsWith(".preview")) && age < 300000 && ++count >= 128) { throw new IOException("OpenSpec preview quota reached."); }
            }
        }
    }
    private static ToolResult result(UUID id,ProjectCommitExecution.Prepared commit,boolean complete)
    {
        return ToolResult.success().put("status",complete ? "committed" : "recovery_required").put("planId",id.toString())
            .put("commitSha",commit.commit()).put("parentSha",commit.parent()).put("treeId",commit.tree());
    }
}
