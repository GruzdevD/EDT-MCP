/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitrixNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils.snapshot;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import com.ditrix.edt.mcp.server.protocol.GsonProvider;
import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.utils.snapshot.ProjectSourceManifest.Version;
import com.ditrix.edt.mcp.server.utils.snapshot.ProjectVersionReader.Query;
import com.ditrix.edt.mcp.server.utils.snapshot.RepositoryWorkTreeSnapshot.Entry;
import com.ditrix.edt.mcp.server.utils.snapshot.RepositoryWorkTreeSnapshot.Manifest;
import com.ditrix.edt.mcp.server.utils.snapshot.RepositoryWorkTreeSnapshot.Side;

/** Separate grants for repository inventory and addressable bytes from a retained worktree. */
final class RepositorySnapshotReader
{
    private RepositorySnapshotReader()
    {
    }

    record SideInfo(boolean present, Integer mode, String blobId, String contentId, Integer bytes) { }

    record Row(String fileId, String path, boolean staged, boolean unstaged, boolean untracked, boolean headToDisk,
        boolean trackedHeadToDisk,
        SideInfo head, SideInfo index, SideInfo disk) { }

    static Map<String, Object> describe(Manifest manifest)
    {
        return Map.of("profile", RepositoryWorkTreeSnapshot.PROFILE, "repoId", manifest.repoId(),
            "branch", manifest.ref(), "parentSha", manifest.parentSha(), "excludes", List.of("openspec/"),
            "untrackedPolicy", "nonIgnored");
    }

    static String gateId(UUID snapshotId, Manifest manifest)
    {
        String identity = snapshotId + ":" + manifest.repoId() + ":" + manifest.fingerprint();
        return ProjectSourceManifest.contentIdOf(identity.getBytes(StandardCharsets.UTF_8));
    }

    static ToolResult read(ProjectSnapshotPages pages, Query query, Manifest manifest, ReviewScope scope)
        throws IOException
    {
        boolean inventory = ("manifest".equals(query.view()) || "diff".equals(query.view())) && query.fileId() == null;
        boolean addressed = ("content".equals(query.view()) || "diff".equals(query.view())) && query.fileId() != null;
        if (query.literal() != null || !inventory && !addressed)
        {
            throw new IOException("Repository snapshots support inventory, addressed content and addressed diff.");
        }
        if (inventory && !scope.repositoryInventory() || addressed && !scope.repositoryContent())
        {
            throw SnapshotSourcePolicy.denied();
        }
        String binding = GsonProvider.toJson(Arrays.asList("repositorySnapshot", query.snapshotId(), query.repoId(),
            query.projectName(), manifest.ref(), manifest.fingerprint(), query.side(), query.view(), query.fileId(),
            scope.repositoryInventory(), scope.repositoryContent()));
        int start = query.cursor() == null ? 0 : pages.decode(query.cursor(), binding);
        ToolResult result = ToolResult.success().put("repoId", query.repoId()).put("projectName", query.projectName())
            .put("snapshotId", query.snapshotId().toString()).put("scope", "repository").put("side", query.side())
            .put("branch", manifest.ref());
        if (inventory)
        {
            if (start > manifest.entries().size())
            {
                throw new IOException("Invalid repository inventory position.");
            }
            int end = Math.min(start + ProjectVersionReader.PAGE_ROWS, manifest.entries().size());
            List<Row> rows = new ArrayList<>(end - start);
            for (Entry entry : manifest.entries().subList(start, end))
            {
                rows.add(new Row(entry.path(), entry.path(), entry.staged(), entry.unstaged(), entry.untracked(), entry.headToDisk(),
                    entry.trackedHeadToDisk(), info(entry.head()), info(entry.index()), info(entry.disk())));
            }
            result.put("entries", rows);
            return finish(pages, binding, result, end, manifest.entries().size());
        }
        String path = query.fileId();
        if (path.length() > 4096 || !path.equals(RepositoryWorkTreeSnapshot.gitPath(path.getBytes(StandardCharsets.UTF_8))))
        {
            throw new IOException("Invalid repository snapshot fileId.");
        }
        Entry entry = manifest.entries().stream().filter(item -> item.path().equals(path)).findFirst().orElse(null);
        if (entry == null)
        {
            return result.put("complete", false).put("reason", "file_unavailable");
        }
        Side side = switch (query.side())
        {
            case "head" -> entry.head();
            case "index" -> entry.index();
            case "disk" -> entry.disk();
            default -> throw new IOException("Expected HEAD, index or disk for a repository snapshot.");
        };
        result.put("path", path).put("fileId", path);
        if ("diff".equals(query.view()))
        {
            if ("head".equals(query.side()))
            {
                throw new IOException("Repository snapshot diff compares HEAD to index or disk.");
            }
            Side head = entry.head();
            String kind = "head_" + query.side();
            var delta = Entry.different(head, side)
                ? ProjectSnapshotPages.patch(kind, content(head), content(side), false)
                : new ProjectSnapshotPages.Delta(kind, "unchanged", "", true, null);
            return result.put("entries", List.of(delta)).put("patchComplete", delta.complete())
                .put("complete", delta.complete());
        }
        if (side == null)
        {
            return result.put("complete", true).put("present", false);
        }
        byte[] bytes = side.content().bytes();
        if (start > bytes.length)
        {
            throw new IOException("Invalid repository content offset.");
        }
        int end = Math.min(start + ProjectVersionReader.PAGE_BYTES, bytes.length);
        result.put("present", true).put("mode", side.mode()).put("blobId", side.blob().name())
            .put("contentId", side.content().contentId()).put("bytes", bytes.length).put("byteOffset", start)
            .put("base64", Base64.getEncoder().encodeToString(Arrays.copyOfRange(bytes, start, end)));
        return finish(pages, binding, result, end, bytes.length);
    }

    private static Version content(Side side)
    {
        return side == null ? null : side.content();
    }

    private static SideInfo info(Side side)
    {
        return side == null ? new SideInfo(false, null, null, null, null)
            : new SideInfo(true, side.mode(), side.blob().name(), side.content().contentId(), side.content().size());
    }

    private static ToolResult finish(ProjectSnapshotPages pages, String binding, ToolResult result, int end, int length)
    {
        result.put("complete", end == length);
        return end == length ? result : result.put("nextCursor", pages.encode(end, binding));
    }
}
