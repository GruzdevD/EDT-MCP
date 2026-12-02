/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitrixNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils.snapshot;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.NavigableMap;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;

import org.eclipse.jgit.dircache.DirCacheEntry;
import org.eclipse.jgit.lib.Constants;
import org.eclipse.jgit.lib.FileMode;
import org.eclipse.jgit.lib.ObjectId;
import org.eclipse.jgit.lib.ObjectInserter;
import org.eclipse.jgit.lib.ObjectReader;
import org.eclipse.jgit.lib.Repository;
import org.eclipse.jgit.revwalk.RevWalk;
import org.eclipse.jgit.treewalk.TreeWalk;

import com.ditrix.edt.mcp.server.utils.git.GitRepositoryResolver;
import com.ditrix.edt.mcp.server.utils.snapshot.ProjectSourceManifest.Budget;
import com.ditrix.edt.mcp.server.utils.snapshot.ProjectSourceManifest.MetadataPins;
import com.ditrix.edt.mcp.server.utils.snapshot.ProjectSourceManifest.Rules;
import com.ditrix.edt.mcp.server.utils.snapshot.ProjectSourceManifest.Version;
import com.ditrix.edt.mcp.server.utils.snapshot.WindowsSourceTree.Directory;
import com.ditrix.edt.mcp.server.utils.snapshot.WindowsSourceTree.Handle;
import com.ditrix.edt.mcp.server.utils.snapshot.WindowsSourceTree.NamespaceWatch;

/** Git sides of the Step 5 worktree manifest. Paths are relative to the repository root. */
final class RepositoryWorkTreeSnapshot
{
    static final String PROFILE = "step5";
    static final String EXCLUDED_DIRECTORY = "openspec";

    record GitFile(int mode, ObjectId blob) { }

    record GitState(String ref, ObjectId head, NavigableMap<String, GitFile> committed,
        NavigableMap<String, GitFile> staged)
    {
        Set<String> trackedPaths()
        {
            Set<String> paths = new TreeSet<>(committed.keySet());
            paths.addAll(staged.keySet());
            return paths;
        }
    }

    record Side(int mode, ObjectId blob, Version content)
    {
        GitFile identity()
        {
            return new GitFile(mode, blob);
        }
    }

    record Entry(String path, Side head, Side index, Side disk, boolean untracked)
    {
        boolean staged()
        {
            return different(head, index);
        }

        boolean unstaged()
        {
            return different(index, disk);
        }

        boolean headToDisk()
        {
            return different(head, disk);
        }

        boolean trackedHeadToDisk()
        {
            return different(head, index == null ? null : disk);
        }

        static boolean different(Side first, Side second)
        {
            if (first == null || second == null)
            {
                return first != second;
            }
            return !first.identity().equals(second.identity());
        }
    }

    record Manifest(String repoId, Path workTree, String ref, String parentSha, String fingerprint,
        List<Entry> entries)
    {
        Manifest
        {
            entries = List.copyOf(entries);
        }
    }

    private RepositoryWorkTreeSnapshot()
    {
    }

    static Manifest capture(WindowsSourceTree tree, ReviewScope scope, String ref) throws IOException
    {
        return capture(tree, scope, ref, manifest -> manifest);
    }

    @FunctionalInterface
    interface WhilePinned<T>
    {
        T read(Manifest manifest) throws IOException;
    }

    static <T> T capture(WindowsSourceTree tree, ReviewScope scope, String ref, WhilePinned<T> action) throws IOException
    {
        Path root = Path.of(scope.workTree());
        Budget budget = new Budget();
        try (Directory directory = tree.openProject(root.toString());
            NamespaceWatch watch = directory.watchNames(true);
            Directory gitDirectory = directory.child(".git");
            MetadataPins metadata = new MetadataPins(gitDirectory, budget);
            Repository repo = GitRepositoryResolver.openSnapshotWorkTree(root.toFile());
            DiskCapture disk = new DiskCapture(budget, repo, readGit(repo, ref, budget)))
        {
            disk.pinRef(gitDirectory, ref);
            Rules rules = disk.globalRules(tree, root, gitDirectory);
            disk.scan(directory, "", rules, false, 0);
            List<Entry> entries = changes(disk.git, disk.files, disk.untracked, repo, budget);
            String fingerprint = disk.fingerprint(entries);
            T result = action.read(new Manifest(scope.repoId(), root, ref, disk.git.head().name(), fingerprint, entries));
            if (!disk.git.equals(readGit(repo, ref, budget)))
            {
                throw changed();
            }
            disk.requireExternalNamesUnchanged();
            watch.requireUnchanged();
            return result;
        }
    }

    static GitState readGit(Repository repo, String ref, Budget budget) throws IOException
    {
        String branch = repo.getFullBranch();
        ObjectId head = repo.resolve(Constants.HEAD);
        if (!ref.equals(branch) || head == null || !head.equals(repo.resolve(ref)))
        {
            throw new IOException("Repository capture requires the permitted branch to be checked out with a commit.");
        }
        NavigableMap<String, GitFile> committed = new TreeMap<>();
        NavigableMap<String, GitFile> staged = new TreeMap<>();
        try (var revisions = new RevWalk(repo); var walk = new TreeWalk(repo))
        {
            walk.addTree(revisions.parseCommit(head).getTree());
            while (walk.next())
            {
                budget.checkTime();
                if (excluded(walk.getPathString(), walk.isSubtree()))
                {
                    continue;
                }
                String path = gitPath(walk.getRawPath());
                if (walk.isSubtree())
                {
                    walk.enterSubtree();
                }
                else
                {
                    committed.put(path, gitFile(walk.getFileMode(0), walk.getObjectId(0)));
                    budget.checkEntries(committed.size());
                }
            }
        }
        var index = repo.readDirCache();
        for (int position = 0; position < index.getEntryCount(); position++)
        {
            budget.checkTime();
            DirCacheEntry entry = index.getEntry(position);
            if (excluded(entry.getPathString(), FileMode.TREE.equals(entry.getFileMode())))
            {
                continue;
            }
            if (entry.getStage() != DirCacheEntry.STAGE_0 || entry.isAssumeValid()
                || entry.isSkipWorkTree() || entry.isIntentToAdd())
            {
                throw new IOException("The Git index contains unsupported entries for repository capture.");
            }
            staged.put(gitPath(entry.getRawPath()), gitFile(entry.getFileMode(), entry.getObjectId()));
            budget.checkEntries(staged.size());
        }
        GitState state = new GitState(branch, head, committed, staged);
        budget.checkEntries(state.trackedPaths().size());
        return state;
    }

    static List<Entry> changes(GitState git, Map<String, Side> disk, Set<String> untracked, Repository repo, Budget budget)
        throws IOException
    {
        Set<String> paths = git.trackedPaths();
        paths.addAll(disk.keySet());
        budget.checkEntries(paths.size());
        var entries = new ArrayList<Entry>();
        var blobs = new HashMap<ObjectId, Version>();
        try (var objects = repo.newObjectReader())
        {
            for (String path : paths)
            {
                budget.checkTime();
                GitFile head = git.committed().get(path);
                GitFile index = git.staged().get(path);
                Side working = disk.get(path);
                GitFile workingFile = working == null ? null : working.identity();
                if (!Objects.equals(head, index) || !Objects.equals(index, workingFile))
                {
                    entries.add(new Entry(path, materialize(head, working, objects, blobs, budget),
                        materialize(index, working, objects, blobs, budget), working, untracked.contains(path)));
                }
            }
        }
        return entries;
    }

    private static Side materialize(GitFile file, Side disk, ObjectReader objects,
        Map<ObjectId, Version> blobs, Budget budget) throws IOException
    {
        if (file == null)
        {
            return null;
        }
        Version version = disk != null && disk.blob().equals(file.blob()) ? disk.content() : blobs.get(file.blob());
        if (version == null)
        {
            version = budget.keep(objects.open(file.blob(), Constants.OBJ_BLOB).getBytes(budget.fileLimit()));
            blobs.put(file.blob(), version);
        }
        return new Side(file.mode(), file.blob(), version);
    }

    static boolean excluded(String path, boolean directory)
    {
        int separator = path.indexOf('/');
        if (separator < 0)
        {
            return directory && EXCLUDED_DIRECTORY.equalsIgnoreCase(path);
        }
        return separator == EXCLUDED_DIRECTORY.length()
            && path.regionMatches(true, 0, EXCLUDED_DIRECTORY, 0, separator);
    }

    static String gitPath(byte[] bytes) throws IOException
    {
        String path = StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString();
        String[] components = path.split("/", -1);
        if (path.length() > 4096 || components.length > ProjectSourceManifest.MAX_DEPTH + 1)
        {
            throw new IOException("Repository capture exceeds its path length or depth limit.");
        }
        for (String part : components)
        {
            requireComponent(part);
        }
        return path;
    }

    static void requireComponent(String part) throws IOException
    {
        if (!ProjectSourceManifest.safeBuildComponent(part) || !StandardCharsets.UTF_8.newEncoder().canEncode(part)
            || part.equalsIgnoreCase(".git"))
        {
            throw new IOException("Repository scope contains an unsupported Git path or nested repository.");
        }
    }

    private static GitFile gitFile(FileMode mode, ObjectId blob) throws IOException
    {
        if (!FileMode.REGULAR_FILE.equals(mode) && !FileMode.EXECUTABLE_FILE.equals(mode))
        {
            throw new IOException("Repository scope contains an unsupported Git file mode.");
        }
        return new GitFile(mode.getBits(), blob);
    }

    private static IOException changed()
    {
        return new IOException("Repository HEAD, index, disk or ignore rules changed during capture. Retry the snapshot.");
    }

    private static final class DiskCapture implements AutoCloseable
    {
        private final Budget budget;
        private final Repository repo;
        private final GitState git;
        private final boolean ignoreCase;
        private final TreeSet<String> tracked;
        private final Map<String, String> stagedNames = new HashMap<>();
        private final Map<String, Side> files = new TreeMap<>();
        private final Set<String> untracked = new HashSet<>();
        private final Map<String, String> ignoreDigests = new TreeMap<>();
        private final List<Handle> pins = new ArrayList<>();
        private final List<NamespaceWatch> externalWatches = new ArrayList<>();
        private final ObjectInserter.Formatter formatter = new ObjectInserter.Formatter();
        private int diskEntries;

        DiskCapture(Budget budget, Repository repo, GitState git) throws IOException
        {
            this.budget = budget;
            this.repo = repo;
            this.git = git;
            var config = repo.getConfig();
            ignoreCase = config.getBoolean("core", "ignorecase", false);
            String crlf = config.getString("core", null, "autocrlf");
            if (crlf != null && !"false".equalsIgnoreCase(crlf) || config.getBoolean("core", "filemode", false)
                || config.getBoolean("core", "sparsecheckout", false) || config.getBoolean("core", "splitindex", false)
                || config.getString("core", null, "attributesfile") != null)
            {
                throw normalization();
            }
            tracked = new TreeSet<>();
            for (String path : git.trackedPaths())
            {
                if (path.substring(path.lastIndexOf('/') + 1).equalsIgnoreCase(".gitattributes"))
                {
                    throw normalization();
                }
                tracked.add(key(path));
            }
            for (String path : git.staged().keySet())
            {
                if (stagedNames.put(key(path), path) != null)
                {
                    throw new IOException("The Git index contains case-colliding paths.");
                }
            }
        }

        void pinRef(Directory gitDirectory, String ref) throws IOException
        {
            Directory parent = gitDirectory;
            String[] parts = ref.split("/");
            for (int i = 0; i + 1 < parts.length; i++)
            {
                parent = keep(parent.childIfPresent(parts[i]));
                if (parent == null)
                {
                    return; // A packed ref is already pinned by MetadataPins.
                }
            }
            keep(parent.pinFileIfPresent(parts[parts.length - 1]));
        }

        Rules globalRules(WindowsSourceTree tree, Path root, Directory gitDirectory) throws IOException
        {
            Path external = ProjectSourceManifest.globalIgnorePath(repo, root);
            byte[] global = external == null ? null : readExternal(tree, external);
            Rules rules = rules(null, "", "global", global);
            requireExternalAttributes(tree);
            Directory info = keep(gitDirectory.childIfPresent("info"));
            if (info != null && keep(info.pinFileIfPresent("attributes")) != null)
            {
                throw normalization();
            }
            byte[] exclude = info == null ? null : readPinned(info, "exclude", ProjectSourceManifest.MAX_RULE_BYTES);
            return rules(rules, "", "info/exclude", exclude);
        }

        private void requireExternalAttributes(WindowsSourceTree tree) throws IOException
        {
            String configHome = System.getenv("XDG_CONFIG_HOME");
            var home = repo.getFS().userHome();
            Path config = configHome != null && !configHome.isBlank() ? Path.of(configHome)
                : home == null ? null : home.toPath().resolve(".config");
            if (config != null && readExternal(tree, config.resolve("git/attributes").normalize()) != null)
            {
                throw normalization();
            }
            String disabled = System.getenv("GIT_ATTR_NOSYSTEM");
            var system = repo.getFS().getGitSystemConfig();
            if (system == null || disabled != null && Set.of("true", "yes", "on", "1")
                .contains(disabled.toLowerCase(Locale.ROOT)))
            {
                return;
            }
            byte[] bytes = readExternal(tree, system.toPath().resolveSibling("gitattributes").normalize());
            if (bytes != null)
            {
                String rules = StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString();
                for (String line : rules.lines().toList())
                {
                    String rule = line.strip();
                    // The Git for Windows defaults describe diff drivers only.
                    if (!rule.isEmpty() && !rule.startsWith("#")
                        && !rule.matches("[A-Za-z0-9_./*?-]+\\s+diff=[A-Za-z0-9_.-]+"))
                    {
                        throw normalization();
                    }
                }
            }
        }

        private byte[] readExternal(WindowsSourceTree tree, Path file) throws IOException
        {
            Path existing = file.getParent();
            Directory directory = null;
            while (directory == null && existing != null && existing.getParent() != null)
            {
                directory = keep(tree.openDirectoryIfPresent(existing.toString()));
                if (directory == null)
                {
                    existing = existing.getParent();
                }
            }
            if (directory == null)
            {
                throw WindowsSourceTree.unavailable();
            }
            NamespaceWatch watch = keep(directory.watchNames(false));
            externalWatches.add(watch);
            for (Path component : existing.relativize(file.getParent()))
            {
                if (component.toString().isEmpty())
                {
                    continue;
                }
                directory = keep(directory.childIfPresent(component.toString()));
                if (directory == null)
                {
                    return null;
                }
                watch = keep(directory.watchNames(false));
                externalWatches.add(watch);
            }
            return readPinned(directory, file.getFileName().toString(), ProjectSourceManifest.MAX_RULE_BYTES);
        }

        private Rules rules(Rules inherited, String prefix, String coordinate, byte[] bytes) throws IOException
        {
            if (bytes == null)
            {
                return inherited;
            }
            ignoreDigests.put(coordinate, ProjectSourceManifest.contentIdOf(bytes));
            if (ignoreCase)
            {
                String patterns = StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString();
                if (patterns.contains("[:"))
                {
                    throw new IOException("Repository ignore rules contain an unsupported case-insensitive pattern.");
                }
                bytes = key(patterns).getBytes(StandardCharsets.UTF_8);
            }
            return Rules.add(inherited, key(prefix), bytes);
        }

        void scan(Directory directory, String prefix, Rules inherited, boolean parentIgnored, int depth)
            throws IOException
        {
            budget.checkTime();
            if (depth > ProjectSourceManifest.MAX_DEPTH)
            {
                throw new IOException("Repository capture exceeds the directory depth limit.");
            }
            var contents = directory.entries(ProjectSourceManifest.MAX_DIRECTORY_ENTRIES);
            if (contents.stream().anyMatch(item -> item.name().equalsIgnoreCase(".gitattributes")))
            {
                throw normalization();
            }
            Rules active = inherited;
            if (!parentIgnored)
            {
                active = rules(inherited, prefix, "worktree:" + prefix + ".gitignore",
                    readPinned(directory, ".gitignore", ProjectSourceManifest.MAX_RULE_BYTES));
            }
            Set<String> names = new HashSet<>();
            for (WindowsSourceTree.Entry item : contents)
            {
                budget.checkEntries(++diskEntries);
                String name = item.name();
                String path = prefix + name;
                if (prefix.isEmpty() && ".git".equals(name) || excluded(path, item.directory()))
                {
                    continue;
                }
                if (path.length() > 4096)
                {
                    throw new IOException("Repository capture exceeds the path length limit.");
                }
                requireComponent(name);
                if (!names.add(name.toLowerCase(Locale.ROOT)))
                {
                    throw new IOException("Repository scope contains case-colliding Windows paths.");
                }
                String key = key(path);
                boolean ignored = parentIgnored || active != null && active.ignores(key, item.directory());
                if (item.directory())
                {
                    String next = tracked.ceiling(key + "/");
                    if (!ignored || next != null && next.startsWith(key + "/"))
                    {
                        if (item.reparsePoint())
                        {
                            throw WindowsSourceTree.unavailable();
                        }
                        scan(keep(directory.child(name)), path + "/", active, ignored, depth + 1);
                    }
                }
                else if (!ignored || tracked.contains(key))
                {
                    if (item.reparsePoint())
                    {
                        throw WindowsSourceTree.unavailable();
                    }
                    byte[] bytes = readPinned(directory, name, budget.fileLimit());
                    if (bytes == null)
                    {
                        throw changed();
                    }
                    String coordinate = stagedNames.getOrDefault(key, path);
                    GitFile index = git.staged().get(coordinate);
                    if (index == null && !ignored)
                    {
                        untracked.add(coordinate);
                    }
                    int mode = index == null ? FileMode.REGULAR_FILE.getBits() : index.mode();
                    files.put(coordinate, new Side(mode, formatter.idFor(Constants.OBJ_BLOB, bytes), budget.keep(bytes)));
                }
            }
        }

        private String key(String path)
        {
            if (!ignoreCase)
            {
                return path;
            }
            StringBuilder result = new StringBuilder(path.length());
            for (int i = 0; i < path.length(); i++)
            {
                char ch = path.charAt(i);
                result.append(ch >= 'A' && ch <= 'Z' ? (char)(ch + 'a' - 'A') : ch);
            }
            return result.toString();
        }

        private byte[] readPinned(Directory directory, String name, int limit) throws IOException
        {
            var file = keep(directory.pinFileIfPresent(name));
            return file == null ? null : file.read(limit);
        }

        private <T extends Handle> T keep(T handle)
        {
            if (handle != null)
            {
                pins.add(handle);
            }
            return handle;
        }

        void requireExternalNamesUnchanged() throws IOException
        {
            for (NamespaceWatch watch : externalWatches)
            {
                watch.requireUnchanged();
            }
        }

        String fingerprint(List<Entry> entries)
        {
            var digest = ProjectSnapshotCapture.sha256();
            frame(digest, PROFILE);
            frame(digest, git.ref());
            frame(digest, git.head().name());
            frame(digest, Boolean.toString(ignoreCase));
            ignoreDigests.forEach((key, value) -> {
                frame(digest, key);
                frame(digest, value);
            });
            frame(digest, "entries");
            for (Entry entry : entries)
            {
                frame(digest, entry.path());
                frame(digest, sideIdentity(entry.head()));
                frame(digest, sideIdentity(entry.index()));
                frame(digest, sideIdentity(entry.disk()));
                frame(digest, Boolean.toString(entry.untracked()));
            }
            return HexFormat.of().formatHex(digest.digest());
        }

        @Override
        public void close()
        {
            formatter.close();
            for (int i = pins.size() - 1; i >= 0; i--)
            {
                pins.get(i).close();
            }
        }
    }

    private static String sideIdentity(Side side)
    {
        return side == null ? "" : side.mode() + ":" + side.content().contentId();
    }

    private static void frame(java.security.MessageDigest digest, String value)
    {
        byte[] bytes = value.getBytes(StandardCharsets.UTF_8);
        digest.update(ByteBuffer.allocate(Integer.BYTES).putInt(bytes.length).array());
        digest.update(bytes);
    }

    private static IOException normalization()
    {
        return new IOException("Unsupported Git normalization or executable mode for repository capture.");
    }
}
