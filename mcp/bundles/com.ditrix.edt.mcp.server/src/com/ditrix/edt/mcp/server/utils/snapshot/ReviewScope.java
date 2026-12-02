/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils.snapshot;

import java.io.IOException;
import java.nio.file.Path;
import java.util.Set;
import java.util.Map;
import java.util.HashMap;
import java.util.HashSet;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

/** Optional server policy for versioned review, independent of ordinary snapshot access. */
record ReviewScope(String repoId, String workTree, Set<String> branches, Set<String> stageBranches,
    Map<String, Set<String>> changes, Set<String> perimeterPaths, boolean repositoryInventory, boolean repositoryContent,
    Map<String, Map<String,String>> publishTargets, Set<String> contextBranches, Set<String> ignoreBranches,
    Map<String,Map<String,String>> compareTargets, Set<String> runBranches, Map<String,Set<String>> changePrefixes,
    boolean cacheRead, boolean cacheWrite, Set<String> intentBranches)
{
    ReviewScope(String repoId, String workTree, Set<String> branches, Set<String> stageBranches,
        Map<String, Set<String>> changes, Set<String> perimeterPaths, boolean inventory, boolean content,
        Map<String, Map<String,String>> publishTargets, Set<String> contextBranches, Set<String> ignoreBranches,
        Map<String,Map<String,String>> compareTargets, Set<String> runBranches, Map<String,Set<String>> changePrefixes)
    {
        this(repoId, workTree, branches, stageBranches, changes, perimeterPaths, inventory, content, publishTargets,
            contextBranches, ignoreBranches, compareTargets, runBranches, changePrefixes, false, false, Set.of());
    }

    ReviewScope(String repoId, String workTree, Set<String> branches, Set<String> stageBranches,
        Map<String, Set<String>> changes, Set<String> perimeterPaths, boolean inventory, boolean content)
    {
        this(repoId,workTree,branches,stageBranches,changes,perimeterPaths,inventory,content,Map.of(),Set.of(),Set.of(),Map.of(),Set.of(),Map.of());
    }
    ReviewScope(String repoId, String workTree, Set<String> branches, Set<String> stageBranches,
        Map<String, Set<String>> changes, Set<String> perimeterPaths)
    {
        this(repoId, workTree, branches, stageBranches, changes, perimeterPaths, false, false);
    }
    ReviewScope(String repoId,String workTree,Set<String> branches,Set<String> stageBranches,Map<String,Set<String>> changes)
    {
        this(repoId,workTree,branches,stageBranches,changes,Set.of());
    }
    ReviewScope
    {
        perimeterPaths = perimeterPaths == null ? Set.of() : Set.copyOf(perimeterPaths);
        intentBranches = intentBranches == null ? Set.of() : Set.copyOf(intentBranches);
    }
    ReviewScope(String repoId, String workTree, Set<String> branches)
    {
        this(repoId, workTree, branches, Set.of(), Map.of());
    }
    static ReviewScope configured(JsonObject project) throws IOException
    {
        if (!project.has("review"))
        {
            return null;
        }
        JsonObject review = project.getAsJsonObject("review");
        String id = string(review, "repoId");
        String location = string(review, "workTree");
        if (!id.matches("[A-Za-z0-9][A-Za-z0-9_-]{0,63}") || !WindowsSourceTree.isDrivePath(location)
            || location.length() <= 3 || location.length() > 4096)
        {
            throw SnapshotSourcePolicy.denied();
        }
        for (String part : location.substring(3).split("\\\\", -1))
        {
            if (!WindowsSourceTree.isComponent(part))
            {
                throw SnapshotSourcePolicy.denied();
            }
        }
        var branches = SnapshotSourcePolicy.commitBranches(review.get("branches"));
        if (branches.isEmpty())
        {
            throw SnapshotSourcePolicy.denied();
        }
        Set<String> stage = SnapshotSourcePolicy.commitBranches(review.get("stageBranches"));
        if (!branches.containsAll(stage))
        {
            throw SnapshotSourcePolicy.denied();
        }
        var changes = actions(review,"changes");
        var paths = new java.util.TreeSet<String>();
        if (review.has("perimeterPaths"))
        {
            for (var item : review.getAsJsonArray("perimeterPaths"))
            {
                String path = item.getAsString();
                if (paths.size() >= 32 || path.length() > 256 || !paths.add(path)) { throw SnapshotSourcePolicy.denied(); }
                for (String part : path.split("/",-1))
                {
                    if (!WindowsSourceTree.isComponent(part) || part.equalsIgnoreCase(".git")) { throw SnapshotSourcePolicy.denied(); }
                }
            }
        }
        Set<String> contextBranches = SnapshotSourcePolicy.commitBranches(review.get("contextBranches"));
        Set<String> ignore = SnapshotSourcePolicy.commitBranches(review.get("ignoreBranches"));
        Set<String> runs = SnapshotSourcePolicy.commitBranches(review.get("runBranches"));
        Set<String> intents = SnapshotSourcePolicy.commitBranches(review.get("intentBranches"));
        if (!branches.containsAll(contextBranches) || !branches.containsAll(ignore) || !branches.containsAll(runs)
            || !contextBranches.containsAll(intents)) { throw SnapshotSourcePolicy.denied(); }
        return new ReviewScope(id, location, branches, stage, Map.copyOf(changes), paths,
            flag(review, "repositoryInventory"), flag(review, "repositoryContent"), targets(review,"publishTargets",branches),
            contextBranches,ignore,targets(review,"compareTargets",branches),runs,actions(review,"changePrefixes"),
            flag(review, "cacheRead"),flag(review, "cacheWrite"),intents);
    }

    boolean allows(String branch,String change,String permission) throws IOException
    {
        if (!ChangeArtifacts.validId(change)) { return false; }
        if (changes.containsKey(change)) { return changes.get(change).contains(permission); }
        if (changePrefixes == null || !changePrefixes.entrySet().stream()
            .filter(entry -> change.startsWith(entry.getKey()) && change.length() > entry.getKey().length())
            .max(java.util.Comparator.comparingInt(entry -> entry.getKey().length()))
            .map(entry -> entry.getValue().contains(permission)).orElse(false))
        { return false; }
        if ("create".equals(permission)) { return true; }
        return managed(branch, change);
    }

    boolean managed(String branch, String change) throws IOException
    {
        Path git = Path.of(workTree).resolve(".git");
        try (var receipts = WindowsSourceTree.load().openRepositoryDirectory(git,git.resolve("openspec-creates"),false,true))
        {
            return receipts != null && java.util.Arrays.equals(managedBinding(branch,change),receipts.readIfPresent(managedFile(branch,change),2048));
        }
    }

    String managedFile(String branch,String change)
    {
        return ProjectSourceManifest.contentIdOf(managedBinding(branch,change)) + ".managed";
    }

    byte[] managedBinding(String branch,String change)
    {
        return (repoId + "\n" + branch + "\n" + change).getBytes(java.nio.charset.StandardCharsets.UTF_8);
    }

    private static Map<String,Set<String>> actions(JsonObject review,String key) throws IOException
    {
        var changes = new HashMap<String, Set<String>>();
        if (review.has(key))
        {
            for (var entry : review.getAsJsonObject(key).entrySet())
            {
                if (changes.size() >= 128 || !ChangeArtifacts.validId(entry.getKey()))
                {
                    throw SnapshotSourcePolicy.denied();
                }
                var allowed = new HashSet<String>();
                for (JsonElement item : entry.getValue().getAsJsonArray())
                {
                    if (!item.isJsonPrimitive() || !item.getAsJsonPrimitive().isString()
                        || !Set.of("read", "write", "report", "append", "include", "evidence", "coordinate", "create", "archive").contains(item.getAsString())
                        || !allowed.add(item.getAsString()))
                    {
                        throw SnapshotSourcePolicy.denied();
                    }
                }
                changes.put(entry.getKey(), Set.copyOf(allowed));
            }
        }
        return Map.copyOf(changes);
    }

    private static Map<String,Map<String,String>> targets(JsonObject review,String key,Set<String> branches) throws IOException
    {
        var result = new HashMap<String,Map<String,String>>();
        if (review.has(key))
        {
            for (var target : review.getAsJsonObject(key).entrySet())
            {
                if (!branches.contains(target.getKey())) { throw SnapshotSourcePolicy.denied(); }
                var remotes = new HashMap<String,String>();
                for (var remote : target.getValue().getAsJsonObject().entrySet())
                {
                    String uri = remote.getValue().getAsString();
                    if (!remote.getKey().matches("[A-Za-z0-9_-]{1,64}") || uri.length() > 2048 || uri.isBlank())
                    { throw SnapshotSourcePolicy.denied(); }
                    remotes.put(remote.getKey(),uri);
                }
                result.put(target.getKey(),Map.copyOf(remotes));
            }
        }
        return Map.copyOf(result);
    }

    private static boolean flag(JsonObject review, String key) throws IOException
    {
        if (!review.has(key)) { return false; }
        JsonElement value = review.get(key);
        if (!value.isJsonPrimitive() || !value.getAsJsonPrimitive().isBoolean())
        {
            throw SnapshotSourcePolicy.denied();
        }
        return value.getAsBoolean();
    }

    private static String string(JsonObject object, String key) throws IOException
    {
        JsonElement value = object.get(key);
        if (value == null || !value.isJsonPrimitive() || !value.getAsJsonPrimitive().isString())
        {
            throw SnapshotSourcePolicy.denied();
        }
        return value.getAsString();
    }

    void require(String requestedRepo, Path actualRoot, String ref) throws IOException
    {
        if (!repoId.equals(requestedRepo) || !Path.of(workTree).equals(actualRoot) || !branches.contains(ref))
        {
            throw SnapshotSourcePolicy.denied();
        }
    }
}
