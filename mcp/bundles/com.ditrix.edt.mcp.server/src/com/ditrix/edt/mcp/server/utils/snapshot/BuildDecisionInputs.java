/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitrixNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils.snapshot;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

import org.eclipse.jgit.lib.Repository;

import com.ditrix.edt.mcp.server.utils.snapshot.BuildReview.DecisionInput;
import com.ditrix.edt.mcp.server.utils.snapshot.WindowsSourceTree.Directory;
import com.ditrix.edt.mcp.server.utils.snapshot.WindowsSourceTree.Handle;

/** Pins decision documents independently of the files selected for the commit. */
final class BuildDecisionInputs implements AutoCloseable
{
    private static final List<String> REQUIRED = List.of("proposal", "design", "tasks", "iterationLog",
        "designReview", "metadataReview", "buildReview");
    private static final Map<String, String> ABSENCE = Map.of("designReview", "noTopLevelMetadata",
        "metadataReview", "metadataNotApplicable", "metadataPlan", "metadataNotApplicable",
        "buildReview", "preExternalReview");

    private final BuildReview review;
    private final ChangeArtifacts.Query query;
    private final ChangeArtifacts.Disk disk;
    private final List<Handle> pins = new ArrayList<>();
    private int deltaEntries;
    private long bytes;

    BuildDecisionInputs(WindowsSourceTree tree, Repository repo, String branch, BuildReview review) throws IOException
    {
        this.review = review;
        query = new ChangeArtifacts.Query(review.repoId(), review.projectName(), branch, review.changeId(), null);
        disk = new ChangeArtifacts.Disk(tree, repo, repo.getWorkTree().toPath().resolve(ChangeArtifacts.prefix(review.changeId())));
    }

    void verify() throws IOException
    {
        List<DecisionInput> documents = review.decisionInputs();
        if (documents == null)
        {
            throw new IOException("Step 5 requires explicit decision inputs.");
        }
        Map<String, DecisionInput> coordinates = new LinkedHashMap<>();
        for (DecisionInput document : documents)
        {
            String path = key(document).relative();
            if (coordinates.putIfAbsent(path, document) != null)
            {
                throw new IOException("Duplicate Step 5 decision input: " + path);
            }
        }
        for (String required : REQUIRED)
        {
            String path = new ChangeArtifacts.Key(required, null).relative();
            if (!coordinates.containsKey(path))
            {
                throw new IOException("Missing Step 5 decision input: " + path);
            }
        }
        Set<String> deltas = new TreeSet<>();
        String specs = "specs/";
        collectDeltas(specs, deltas, 0);
        for (String entry : deltas)
        {
            if (!coordinates.containsKey(entry))
            {
                throw new IOException("Missing Step 5 delta: " + entry);
            }
        }
        if (deltas.isEmpty())
        {
            throw new IOException("Step 5 requires the current change's delta specs.");
        }
        byte[] journal = bytes("iteration-log.md");
        if (journal == null)
        {
            throw ProjectCommitPlan.stale();
        }
        String log = StandardCharsets.UTF_8.newDecoder().decode(java.nio.ByteBuffer.wrap(journal)).toString();
        for (var entry : coordinates.entrySet())
        {
            String path = entry.getKey();
            DecisionInput input = entry.getValue();
            byte[] data = "iteration-log.md".equals(path) ? journal : bytes(path);
            if (input.revision() == null)
            {
                String reason = ABSENCE.get(input.kind());
                if (reason == null || !reason.equals(input.absentReason()) || data != null
                    || !recorded(log, input.journalEvidence())
                    || "designReview".equals(input.kind()) && !recorded(log, input.consentEvidence())
                    || input.consentEvidence() != null && !recorded(log, input.consentEvidence()))
                {
                    throw new IOException("Invalid Step 5 absence for " + path);
                }
            }
            else if (data == null || input.absentReason() != null || input.journalEvidence() != null
                || input.consentEvidence() != null
                || !input.revision().equals(ChangeArtifacts.revision(query, key(input), data).revision()))
            {
                throw ProjectCommitPlan.stale();
            }
        }
    }

    private static ChangeArtifacts.Key key(DecisionInput document)
    {
        return new ChangeArtifacts.Key(document.kind(), document.itemId());
    }

    private static boolean recorded(String log, String evidence)
    {
        return evidence != null && !evidence.isBlank() && log.contains(evidence);
    }

    private byte[] bytes(String relative) throws IOException
    {
        Path file = disk.change().resolve(relative);
        Directory parent = keep(disk.open(file.getParent(), false, true));
        if (parent == null)
        {
            return null;
        }
        var pin = keep(parent.pinFileIfPresent(file.getFileName().toString()));
        if (pin == null)
        {
            return null;
        }
        byte[] data = pin.read(ChangeArtifacts.MAX_BYTES);
        bytes += data.length;
        if (bytes > 8L * 1024 * 1024)
        {
            throw new IOException("Step 5 decision inputs exceed the total byte limit.");
        }
        return data;
    }

    private void collectDeltas(String prefix, Set<String> deltas, int depth) throws IOException
    {
        if (depth > 16)
        {
            throw new IOException("Step 5 delta directory exceeds the depth limit.");
        }
        Directory directory = keep(disk.open(disk.change().resolve(prefix), false, true));
        if (directory == null)
        {
            return;
        }
        for (var entry : directory.entries(ChangeArtifacts.MAX_ITEMS))
        {
            if (entry.reparsePoint() || ++deltaEntries > ChangeArtifacts.MAX_ITEMS)
            {
                throw new IOException("Step 5 delta catalog cannot be captured safely within its entry limit.");
            }
            if (entry.directory())
            {
                if (!ChangeArtifacts.validId(entry.name()))
                {
                    throw new IOException("Step 5 delta catalog contains an unsupported capability segment.");
                }
                collectDeltas(prefix + entry.name() + "/", deltas, depth + 1);
            }
            else if ("spec.md".equals(entry.name()))
            {
                deltas.add(prefix + entry.name());
            }
        }
    }

    private <T extends Handle> T keep(T handle)
    {
        if (handle != null)
        {
            pins.add(handle);
        }
        return handle;
    }

    @Override
    public void close()
    {
        for (int i = pins.size() - 1; i >= 0; i--)
        {
            pins.get(i).close();
        }
    }
}
