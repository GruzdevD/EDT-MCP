/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils.snapshot;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

import com.sun.jna.Memory;
import com.sun.jna.Native;
import com.sun.jna.Pointer;
import com.sun.jna.Structure;
import com.sun.jna.WString;
import com.sun.jna.ptr.IntByReference;
import com.sun.jna.ptr.PointerByReference;
import com.sun.jna.win32.StdCallLibrary;

/** Read-only, handle-relative Windows source access. Never falls back to a pathname read. */
final class WindowsSourceTree
{
    private static final int OBJ_CASE_INSENSITIVE = 0x40;
    private static final int OBJ_DONT_REPARSE = 0x1000;
    private static final int FILE_READ_DATA = 1; // FILE_LIST_DIRECTORY for directories
    private static final int FILE_TRAVERSE = 0x20;
    private static final int FILE_READ_ATTRIBUTES = 0x80;
    private static final int SYNCHRONIZE = 0x100000;
    private static final int FILE_SHARE_READ = 1;
    private static final int FILE_SHARE_WRITE = 2;
    private static final int OPEN_EXISTING = 3;
    private static final int FILE_OPEN = 1;
    private static final int STATUS_OBJECT_NAME_NOT_FOUND = 0xC0000034;
    private static final int FILE_DIRECTORY_FILE = 1;
    private static final int FILE_NON_DIRECTORY_FILE = 0x40;
    private static final int FILE_SYNCHRONOUS_IO_NONALERT = 0x20;
    private static final int FILE_OPEN_REPARSE_POINT = 0x200000;
    private static final int FILE_FLAG_BACKUP_SEMANTICS = 0x02000000;
    private static final int FILE_FLAG_OPEN_REPARSE_POINT = 0x00200000;
    private static final int FILE_ATTRIBUTE_DIRECTORY = 0x10;
    private static final int FILE_ATTRIBUTE_REPARSE_POINT = 0x400;
    private static final int FILE_TYPE_DISK = 1;
    private static final int DRIVE_REMOVABLE = 2;
    private static final int DRIVE_FIXED = 3;
    private static final int FILE_ID_BOTH_DIRECTORY_INFO = 10;
    private static final int FILE_ID_BOTH_DIRECTORY_RESTART_INFO = 11;
    private static final int ERROR_NO_MORE_FILES = 18;
    private static final int FILE_NOTIFY_CHANGE_NAMES_AND_ATTRIBUTES = 0x00000007;
    private static final int WAIT_TIMEOUT = 0x00000102;

    private final Kernel32 kernel;
    private final NtDll nt;

    private WindowsSourceTree(Kernel32 kernel, NtDll nt)
    {
        this.kernel = kernel;
        this.nt = nt;
    }

    static WindowsSourceTree load() throws IOException
    {
        if (!System.getProperty("os.name", "").startsWith("Windows")) //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        {
            throw unavailable();
        }
        try
        {
            Kernel32 kernel = Native.load("kernel32", Kernel32.class); //$NON-NLS-1$
            NtDll nt = Native.load("ntdll", NtDll.class); //$NON-NLS-1$
            // Resolve the exports up front so a missing native entry point fails closed at admission.
            com.sun.jna.NativeLibrary.getInstance("ntdll").getFunction("NtCreateFile"); //$NON-NLS-1$ //$NON-NLS-2$
            return new WindowsSourceTree(kernel, nt);
        }
        catch (LinkageError | RuntimeException e)
        {
            throw unavailable();
        }
    }

    static IOException unavailable()
    {
        // Never include a path, the native error text, or a cause containing that text.
        return new IOException("Cannot safely open a local Windows snapshot source."); //$NON-NLS-1$
    }

    /** Drive letters only. UNC, drive-relative and Windows device namespace paths are not roots. */
    static boolean isDrivePath(String path)
    {
        if (path == null || path.length() < 3 || path.charAt(1) != ':' || path.charAt(2) != '\\')
        {
            return false;
        }
        char drive = path.charAt(0);
        return drive >= 'A' && drive <= 'Z' || drive >= 'a' && drive <= 'z';
    }

    /** Just one real component: never a namespace prefix, stream, separator, or relative hop. */
    static boolean isComponent(String name)
    {
        return name != null && !name.isEmpty() && name.length() <= 255
            && !name.endsWith(".") && !name.endsWith(" ") //$NON-NLS-1$ //$NON-NLS-2$
            && name.chars().noneMatch(c -> c < 32 || "\\/:*?\"<>|".indexOf(c) >= 0); //$NON-NLS-1$
    }

    Directory openProject(String path) throws IOException
    {
        return openDirectory(path, false);
    }

    Directory openDirectoryIfPresent(String path) throws IOException
    {
        return openDirectory(path, true);
    }

    Directory openRepositoryDirectory(java.nio.file.Path root, java.nio.file.Path target,
        boolean create, boolean allowMissing) throws IOException
    {
        if (!target.normalize().equals(target) || !target.startsWith(root)) { throw unavailable(); }
        Directory current = openProject(root.toString());
        boolean transferred = false;
        try
        {
            java.nio.file.Path path = root;
            for (var component : root.relativize(target))
            {
                String name = component.toString();
                if (name.isEmpty()) { continue; }
                path = path.resolve(component);
                Directory child = current.childIfPresent(name);
                if (child == null && create)
                {
                    try { java.nio.file.Files.createDirectory(path); }
                    catch (java.nio.file.FileAlreadyExistsException e) { /* Verify the winning directory below. */ }
                    child = current.child(name);
                }
                if (child == null)
                {
                    if (allowMissing) { return null; }
                    throw unavailable();
                }
                child.parentToClose = current;
                current = child;
                current.requireNoRepository();
            }
            transferred = true;
            return current;
        }
        finally { if (!transferred) { current.close(); } }
    }

    private Directory openDirectory(String path, boolean allowMissing) throws IOException
    {
        if (!isDrivePath(path) || path.length() <= 3)
        {
            throw unavailable();
        }
        String drive = path.substring(0, 3);
        int type = kernel.GetDriveTypeW(new WString(drive));
        char[] volume = new char[64];
        // A volume GUID is tied to a locally mounted volume, not an SMB mapping or a SUBST alias.
        if ((type != DRIVE_FIXED && type != DRIVE_REMOVABLE)
            || !kernel.GetVolumeNameForVolumeMountPointW(new WString(drive), volume, volume.length))
        {
            throw unavailable();
        }
        String volumeRoot = Native.toString(volume);
        if (!volumeRoot.startsWith("\\\\?\\Volume{") || !volumeRoot.endsWith("}\\") || volumeRoot.length() != 49 //$NON-NLS-1$ //$NON-NLS-2$
            || !volumeRoot.substring(11, 47).matches("[a-fA-F0-9-]{36}")) //$NON-NLS-1$
        {
            throw unavailable();
        }
        Pointer handle = kernel.CreateFileW(new WString(volumeRoot), FILE_READ_DATA | FILE_TRAVERSE
            | FILE_READ_ATTRIBUTES, FILE_SHARE_READ | FILE_SHARE_WRITE, null, OPEN_EXISTING,
            FILE_FLAG_BACKUP_SEMANTICS | FILE_FLAG_OPEN_REPARSE_POINT, null);
        Directory directory = new Directory(check(handle, true, null));
        boolean transferred = false;
        try
        {
            for (String name : path.substring(3).split("\\\\", -1)) //$NON-NLS-1$
            {
                Directory child = directory.child(name, allowMissing);
                if (child == null)
                {
                    return null;
                }
                child.parentToClose = directory;
                directory = child;
            }
            transferred = true;
            return directory;
        }
        catch (LinkageError | RuntimeException e)
        {
            throw unavailable();
        }
        finally
        {
            if (!transferred)
            {
                directory.close();
            }
        }
    }

    record Entry(String name, boolean directory, boolean reparsePoint) { }

    interface NamespaceWatch extends Handle
    {
        void requireUnchanged() throws IOException;
    }

    interface Handle extends AutoCloseable
    {
        @Override
        void close();
    }

    interface PinnedFile extends Handle
    {
        byte[] read(int maxBytes) throws IOException;
    }

    @FunctionalInterface
    interface Replacement
    {
        byte[] apply(byte[] previous) throws IOException;
    }

    /** Compare and replace through one exclusive transacted handle, including rollback on failure. */
    byte[] replace(Directory parent, String name, boolean create, int limit, Replacement replacement) throws IOException
    {
        return transaction(tx -> write(tx, parent, name, create, limit, replacement));
    }

    interface TxAction<T> { T apply(Pointer transaction) throws IOException; }

    <T> T transaction(TxAction<T> action) throws IOException
    {
        Ktm manager = Native.load("KtmW32", Ktm.class);
        Pointer tx = manager.CreateTransaction(null,null,0,0,0,15000,null);
        if (tx == null || Pointer.nativeValue(tx) == -1) { throw unavailable(); }
        boolean committed = false;
        try
        {
            T result = action.apply(tx);
            committed = manager.CommitTransaction(tx);
            if (!committed) { throw unavailable(); }
            return result;
        }
        finally
        {
            if (!committed) { manager.RollbackTransaction(tx); }
            kernel.CloseHandle(tx);
        }
    }

    private WString childPath(Directory dir,String name) throws IOException
    {
        if (!isComponent(name)) { throw unavailable(); }
        char[] path = new char[32768];
        int length = kernel.GetFinalPathNameByHandleW(dir.opened.handle,path,path.length,1);
        if (length < 1 || length >= path.length) { throw unavailable(); }
        return new WString(new String(path,0,length) + "\\" + name);
    }

    interface ReplacementNamespace
    {
        List<Entry> entries() throws IOException;
        byte[] owner(String lock) throws IOException;
        byte[] receipt(String name) throws IOException;
    }

    @FunctionalInterface
    interface ReplacementAction<T> { T apply(ReplacementNamespace namespace) throws IOException; }

    /** Reserve the actual mkdir namespace until the caller's mutation is durable. Always roll back the reservation. */
    <T> T withReplacementNamespace(Directory git, ReplacementAction<T> action) throws IOException
    {
        String name = "harness-replacement";
        boolean exists;
        try (var directory = git.childIfPresent(name))
        {
            exists = directory != null;
        }
        WString original = childPath(git, name);
        Ktm manager = Native.load("KtmW32", Ktm.class);
        // A finite deadline could release the reservation while the separately committed mutation is in flight.
        Pointer tx = manager.CreateTransaction(null, null, 0, 0, 0, 0, null);
        if (tx == null || Pointer.nativeValue(tx) == -1)
        {
            throw new WorktreeAdmission.Conflict("unknown");
        }
        try
        {
            WString guarded = original;
            boolean reserved;
            if (exists)
            {
                guarded = childPath(git, "edt-admission-" + java.util.UUID.randomUUID());
                reserved = kernel.MoveFileTransactedW(original, guarded, null, null, 0, tx);
            }
            else
            {
                reserved = kernel.CreateDirectoryTransactedW(null, original, null, tx);
            }
            if (!reserved)
            {
                throw new IOException("Replacement namespace " + (exists ? "rename" : "create")
                    + " failed with Win32 error " + Native.getLastError() + ".");
            }
            String path = guarded.toString();
            return action.apply(new ReplacementNamespace() {
                @Override
                public List<Entry> entries() throws IOException
                {
                    if (!exists) { return List.of(); }
                    try (var view = new Directory(txOpen(tx, new WString(path), true, git.opened.volume)))
                    {
                        return view.entries(4096);
                    }
                }

                @Override
                public byte[] owner(String lock) throws IOException
                {
                    if (!isComponent(lock)) { throw unavailable(); }
                    // The directory was seen in our transaction; validate it before traversing owner.json.
                    String directory = path + "\\" + lock;
                    try (var pinned = txOpen(tx, new WString(directory), true, git.opened.volume))
                    {
                        return txReadIfPresent(tx, new WString(directory + "\\owner.json"), pinned.volume, 4096);
                    }
                }

                @Override
                public byte[] receipt(String receipt) throws IOException
                {
                    if (!isComponent(receipt)) { throw unavailable(); }
                    return txReadIfPresent(tx, new WString(path + "\\" + receipt),
                        git.opened.volume, ChangeArtifacts.MAX_BYTES);
                }
            });
        }
        finally
        {
            try
            {
                manager.RollbackTransaction(tx);
            }
            finally
            {
                kernel.CloseHandle(tx);
            }
        }
    }

    byte[] write(Pointer tx,Directory parent,String name,boolean create,int limit,Replacement replacement) throws IOException
    {
        return write(tx,childPath(parent,name),parent.opened.volume,create,limit,replacement);
    }

    private byte[] write(Pointer tx,WString target,int volume,boolean create,int limit,Replacement replacement) throws IOException
    {
        Pointer handle = kernel.CreateFileTransactedW(target,0xc0000000,0,null,create ? 1 : OPEN_EXISTING,
            FILE_FLAG_OPEN_REPARSE_POINT,null,tx,null,null);
        if (handle == null || Pointer.nativeValue(handle) == -1)
        { throw new IOException("Artifact conflict or exclusive transactional access unavailable."); }
        try (Opened file = check(handle,false,volume))
        {
            byte[] result = replacement.apply(create ? null : file.read(limit));
            IntByReference count = new IntByReference();
            if (result.length > limit || !kernel.SetFilePointerEx(handle,0L,null,0)
                || !kernel.WriteFile(handle,result,result.length,count,null) || count.getValue() != result.length
                || !kernel.SetEndOfFile(handle)) { throw unavailable(); }
            return result;
        }
    }

    void createScaffold(Directory parent,String name,byte[] metadata,Directory receipts,String receipt,byte[] binding,String managedFile,byte[] managed) throws IOException
    {
        WString path = childPath(parent,name);
        transaction(tx -> {
            if (!kernel.CreateDirectoryTransactedW(null,path,null,tx)) { throw unavailable(); }
            write(tx,receipts,receipt,true,65536,ignored -> binding);
            write(tx,receipts,managedFile,true,2048,ignored -> managed);
            return write(tx,new WString(path + "\\.openspec.yaml"),parent.opened.volume,true,65536,ignored -> metadata);
        });
    }

    /** Rename a complete change and update its base specs and recovery receipt as one worktree transition. */
    void archive(Directory specRoot, Directory changes, Directory archive, Directory receipts, String receipt,
        byte[] binding, String change, String destination, java.util.Map<String,byte[]> documents,
        java.util.Map<String,byte[]> before, java.util.Map<String,byte[]> after) throws IOException
    {
        WString source = childPath(changes,change);
        WString target = childPath(archive,destination);
        int volume = changes.opened.volume;
        transaction(tx -> {
            var unseen = new java.util.HashSet<>(documents.keySet());
            moveArchive(tx,source.toString(),target.toString(),"",documents,unseen,volume);
            if (!unseen.isEmpty()) { throw unavailable(); }
            for (String path : after.keySet())
            {
                String[] components = path.split("/",-1);
                if (!"specs".equals(components[0]) || !"spec.md".equals(components[components.length-1])) { throw unavailable(); }
                writeSpec(tx,childPath(specRoot,components[0]).toString(),volume,components,1,before.get(path),after.get(path));
            }
            return write(tx,receipts,receipt,true,65536,ignored -> binding);
        });
    }

    private void writeSpec(Pointer tx,String directory,int volume,String[] names,int index,byte[] expected,byte[] next) throws IOException
    {
        WString path = new WString(directory);
        // CreateDirectoryTransacted also returns false for an existing directory; always validate its handle next.
        kernel.CreateDirectoryTransactedW(null,path,null,tx);
        try (var pinned = new Directory(txOpen(tx,path,true,volume)))
        {
            String name = names[index];
            if (!isComponent(name) || name.equalsIgnoreCase(".git")) { throw unavailable(); }
            String child = directory + "\\" + name;
            if (index + 1 < names.length) { writeSpec(tx,child,volume,names,index+1,expected,next); }
            else
            {
                write(tx,new WString(child),volume,expected == null,512*1024,actual -> {
                    if (!java.util.Arrays.equals(expected,actual)) { throw new ChangeArtifactWriter.Conflict(); }
                    return next;
                });
            }
        }
    }

    private void moveArchive(Pointer tx,String path,String target,String prefix,java.util.Map<String,byte[]> contents,
        java.util.Set<String> unseen,int volume) throws IOException
    {
        if (!kernel.CreateDirectoryTransactedW(null,new WString(target),null,tx)) { throw unavailable(); }
        try (var dir = new Directory(deletionHandle(path,true,volume,tx)))
        {
            for (var entry : dir.entries(4096))
            {
                String relative = prefix + entry.name();
                if (entry.reparsePoint() || entry.name().equalsIgnoreCase(".git") || relative.length() > 512)
                { throw unavailable(); }
                String child = path + "\\" + entry.name();
                if (entry.directory())
                {
                    moveArchive(tx,child,target + "\\" + entry.name(),relative + "/",contents,unseen,volume);
                }
                else
                {
                    if (!unseen.remove(relative)) { throw unavailable(); }
                    try (var file = deletionHandle(child,false,volume,tx))
                    {
                        byte[] bytes = file.read(512*1024);
                        if (!java.util.Arrays.equals(contents.get(relative),bytes)) { throw unavailable(); }
                        write(tx,new WString(target + "\\" + entry.name()),volume,true,512*1024,ignored -> bytes);
                        markDeleted(file);
                    }
                }
            }
            markDeleted(dir.opened);
        }
    }

    private Opened txOpen(Pointer tx,WString path,boolean directory,int volume) throws IOException
    {
        int flags = FILE_FLAG_OPEN_REPARSE_POINT | (directory ? FILE_FLAG_BACKUP_SEMANTICS : 0);
        return check(kernel.CreateFileTransactedW(path,0x80000000,FILE_SHARE_READ | FILE_SHARE_WRITE,null,OPEN_EXISTING,
            flags,null,tx,null,null),directory,volume);
    }

    private byte[] txReadIfPresent(Pointer tx, WString path, int volume, int limit) throws IOException
    {
        Pointer handle = kernel.CreateFileTransactedW(path, 0x80000000, FILE_SHARE_READ | FILE_SHARE_WRITE,
            null, OPEN_EXISTING, FILE_FLAG_OPEN_REPARSE_POINT, null, tx, null, null);
        if (handle == null || Pointer.nativeValue(handle) == -1)
        {
            int error = Native.getLastError();
            if (error == 2 || error == 3) { return null; } // FILE_NOT_FOUND, PATH_NOT_FOUND
            throw unavailable();
        }
        try (var file = check(handle, false, volume))
        {
            return file.read(limit);
        }
    }

    /** Delete only this exact owner record and its empty lock directory in one NTFS transaction. */
    void releaseLock(Directory parent, String name, byte[] expected) throws IOException
    {
        if (!isComponent(name)) { throw unavailable(); }
        char[] path = new char[32768];
        int length = kernel.GetFinalPathNameByHandleW(parent.opened.handle, path, path.length, 1);
        if (length < 1 || length >= path.length) { throw unavailable(); }
        String lock = new String(path, 0, length) + "\\" + name;
        Ktm manager = Native.load("KtmW32", Ktm.class);
        Pointer tx = manager.CreateTransaction(null, null, 0, 0, 0, 15000, null);
        if (tx == null || Pointer.nativeValue(tx) == -1) { throw unavailable(); }
        boolean committed = false;
        try
        {
            try (Opened dir = deletionHandle(lock, true, parent.opened.volume, tx))
            {
                try (Opened owner = deletionHandle(lock + "\\owner.json", false, dir.volume, tx))
                {
                    if (!java.util.Arrays.equals(expected, owner.read(4096))) { throw unavailable(); }
                    markDeleted(owner);
                }
                markDeleted(dir);
            }
            committed = manager.CommitTransaction(tx);
            if (!committed) { throw unavailable(); }
        }
        finally
        {
            if (!committed) { manager.RollbackTransaction(tx); }
            kernel.CloseHandle(tx);
        }
    }

    private Opened deletionHandle(String path, boolean directory, int volume, Pointer tx) throws IOException
    {
        int flags = FILE_FLAG_OPEN_REPARSE_POINT | (directory ? FILE_FLAG_BACKUP_SEMANTICS : 0);
        Pointer handle = kernel.CreateFileTransactedW(new WString(path), 0x80010000, 0, null, OPEN_EXISTING,
            flags, null, tx, null, null);
        if (handle == null || Pointer.nativeValue(handle) == -1) { throw unavailable(); }
        return check(handle, directory, volume);
    }

    Handle reserve(com.sun.jna.Pointer tx,Directory dir,String name) throws IOException
    {
        int flags = FILE_FLAG_OPEN_REPARSE_POINT | 0x04000000; // FILE_FLAG_DELETE_ON_CLOSE
        Pointer handle = kernel.CreateFileTransactedW(childPath(dir,name),0xc0010000,0,null,1,flags,null,tx,null,null);
        return check(handle,false,dir.opened.volume);
    }

    void deleteChecked(Pointer tx,Directory dir,String name,int limit,Replacement validate) throws IOException
    {
        try (var opened = deletionHandle(childPath(dir,name).toString(),false,dir.opened.volume,tx))
        {
            validate.apply(opened.read(limit));
            markDeleted(opened);
        }
    }

    private void markDeleted(Opened file) throws IOException
    {
        try (Memory disposition = new Memory(1))
        {
            disposition.setByte(0, (byte)1);
            if (!kernel.SetFileInformationByHandle(file.handle, 4, disposition, 1)) { throw unavailable(); }
        }
    }

    final class Directory implements Handle
    {
        private Opened opened;
        private Directory parentToClose;

        private Directory(Opened opened)
        {
            this.opened = opened;
        }

        Directory child(String name) throws IOException
        {
            return child(name, false);
        }

        Directory childIfPresent(String name) throws IOException
        {
            return child(name, true);
        }

        void requireNoRepository() throws IOException
        {
            // A gitfile, inaccessible entry or reparse point also fails this directory-only open.
            try (var nested = childIfPresent(".git"))
            {
                if (nested != null) { throw SnapshotSourcePolicy.denied(); }
            }
        }

        Directory gitWriteDirectory() throws IOException
        {
            // Atomic replacement of a child index requires write sharing on the parent directory.
            return new Directory(openChild(opened, ".git", true, false, FILE_SHARE_READ | FILE_SHARE_WRITE));
        }

        private Directory child(String name, boolean allowMissing) throws IOException
        {
            Opened child = openChild(opened, name, true, allowMissing);
            return child == null ? null : new Directory(child);
        }

        List<Entry> entries(int limit) throws IOException
        {
            List<Entry> entries = new ArrayList<>();
            try (Memory buffer = new Memory(65536))
            {
                int query = FILE_ID_BOTH_DIRECTORY_RESTART_INFO;
                while (true)
                {
                    if (!kernel.GetFileInformationByHandleEx(opened.handle, query, buffer, (int)buffer.size()))
                    {
                        if (Native.getLastError() == ERROR_NO_MORE_FILES)
                        {
                            return entries;
                        }
                        throw unavailable();
                    }
                    query = FILE_ID_BOTH_DIRECTORY_INFO;
                    // FILE_ID_BOTH_DIR_INFO.FileName starts at byte 104 (8-byte Win32 struct alignment).
                    long offset = 0;
                    long next;
                    do
                    {
                        next = Integer.toUnsignedLong(buffer.getInt(offset));
                        int attributes = buffer.getInt(offset + 56);
                        int size = buffer.getInt(offset + 60);
                        long end = next == 0 ? buffer.size() : offset + next;
                        if (size < 2 || size > 510 || (size & 1) != 0 || end > buffer.size()
                            || offset + 104 + size > end)
                        {
                            throw unavailable();
                        }
                        String name = new String(buffer.getByteArray(offset + 104, size), StandardCharsets.UTF_16LE);
                        if (!".".equals(name) && !"..".equals(name)) //$NON-NLS-1$ //$NON-NLS-2$
                        {
                            if (entries.size() >= limit)
                            {
                                throw new IOException("Snapshot source exceeds the directory entry limit."); //$NON-NLS-1$
                            }
                            entries.add(new Entry(name, (attributes & FILE_ATTRIBUTE_DIRECTORY) != 0,
                                (attributes & FILE_ATTRIBUTE_REPARSE_POINT) != 0));
                        }
                        offset += next;
                    } while (next != 0 && offset + 104 <= buffer.size());
                    if (next != 0)
                    {
                        throw unavailable();
                    }
                }
            }
            catch (LinkageError | RuntimeException e)
            {
                throw unavailable();
            }
        }

        byte[] read(String name, int maxBytes) throws IOException
        {
            return read(name, maxBytes, false);
        }

        byte[] readIfPresent(String name, int maxBytes) throws IOException
        {
            return read(name, maxBytes, true);
        }

        PinnedFile pinFileIfPresent(String name) throws IOException
        {
            return openChild(opened, name, false, true);
        }

        NamespaceWatch watchNames(boolean subtree) throws IOException
        {
            char[] fileSystem = new char[32];
            if (!kernel.GetVolumeInformationByHandleW(opened.handle, null, 0, null, null, null,
                fileSystem, fileSystem.length) || !"NTFS".equals(Native.toString(fileSystem)))
            {
                throw new IOException("Repository capture requires local NTFS name notifications.");
            }
            char[] path = new char[32768];
            int length = kernel.GetFinalPathNameByHandleW(opened.handle, path, path.length, 1);
            if (length <= 0 || length >= path.length)
            {
                throw unavailable();
            }
            // Namespace and reparse changes. Contents are protected separately by read-only sharing.
            Pointer watch = kernel.FindFirstChangeNotificationW(new WString(new String(path, 0, length)),
                subtree, FILE_NOTIFY_CHANGE_NAMES_AND_ATTRIBUTES);
            if (watch == null || Pointer.nativeValue(watch) == -1)
            {
                throw new IOException("Repository capture could not establish NTFS name notifications.");
            }
            return new NamespaceWatch()
            {
                @Override
                public void requireUnchanged() throws IOException
                {
                    if (kernel.WaitForSingleObject(watch, 0) != WAIT_TIMEOUT)
                    {
                        throw new IOException("Repository namespace changed during capture. Retry the snapshot.");
                    }
                }

                @Override
                public void close()
                {
                    kernel.FindCloseChangeNotification(watch);
                }
            };
        }

        private byte[] read(String name, int maxBytes, boolean allowMissing) throws IOException
        {
            try (Opened file = openChild(opened, name, false, allowMissing))
            {
                return file == null ? null : file.read(maxBytes);
            }
            catch (LinkageError | RuntimeException e)
            {
                throw unavailable();
            }
        }

        @Override
        public void close()
        {
            if (opened != null)
            {
                try
                {
                    opened.close();
                }
                finally
                {
                    opened = null;
                    if (parentToClose != null)
                    {
                        parentToClose.close();
                    }
                }
            }
        }
    }

    private Opened openChild(Opened parent, String name, boolean directory, boolean allowMissing) throws IOException
    {
        return openChild(parent, name, directory, allowMissing, FILE_SHARE_READ);
    }

    private Opened openChild(Opened parent, String name, boolean directory, boolean allowMissing, int sharing)
        throws IOException
    {
        if (parent == null || !isComponent(name))
        {
            throw unavailable();
        }
        byte[] bytes = name.getBytes(StandardCharsets.UTF_16LE);
        try (Memory chars = new Memory(bytes.length + 2L); Memory status = new Memory(2L * Native.POINTER_SIZE))
        {
            chars.clear();
            chars.write(0, bytes, 0, bytes.length);
            UnicodeString unicode = new UnicodeString();
            unicode.length = (short)bytes.length;
            unicode.maximumLength = (short)(bytes.length + 2);
            unicode.buffer = chars;
            unicode.write();
            ObjectAttributes attributes = new ObjectAttributes();
            attributes.length = attributes.size();
            attributes.root = parent.handle;
            attributes.name = unicode.getPointer();
            attributes.attributes = OBJ_CASE_INSENSITIVE | OBJ_DONT_REPARSE;
            PointerByReference result = new PointerByReference();
            int access = FILE_READ_ATTRIBUTES | FILE_READ_DATA | SYNCHRONIZE | (directory ? FILE_TRAVERSE : 0);
            int options = FILE_OPEN_REPARSE_POINT | FILE_SYNCHRONOUS_IO_NONALERT
                | (directory ? FILE_DIRECTORY_FILE : FILE_NON_DIRECTORY_FILE);
            int openStatus = nt.NtCreateFile(result, access, attributes, status, null, 0, sharing, FILE_OPEN,
                options, null, 0);
            if (allowMissing && openStatus == STATUS_OBJECT_NAME_NOT_FOUND)
            {
                return null;
            }
            if (openStatus != 0)
            {
                throw unavailable();
            }
            return check(result.getValue(), directory, parent.volume);
        }
        catch (LinkageError | RuntimeException e)
        {
            throw unavailable();
        }
    }

    private Opened check(Pointer handle, boolean directory, Integer expectedVolume) throws IOException
    {
        if (handle == null || Pointer.nativeValue(handle) == -1)
        {
            throw unavailable();
        }
        boolean accepted = false;
        try (Memory info = new Memory(52)) // BY_HANDLE_FILE_INFORMATION, all fields DWORD-aligned
        {
            if (kernel.GetFileType(handle) != FILE_TYPE_DISK || !kernel.GetFileInformationByHandle(handle, info))
            {
                throw unavailable();
            }
            int attributes = info.getInt(0);
            int volume = info.getInt(28);
            long size = ((long)info.getInt(32) << 32) | Integer.toUnsignedLong(info.getInt(36));
            if ((attributes & FILE_ATTRIBUTE_REPARSE_POINT) != 0
                || ((attributes & FILE_ATTRIBUTE_DIRECTORY) != 0) != directory
                || (expectedVolume != null && volume != expectedVolume)
                || (!directory && (info.getInt(40) != 1 || size < 0)))
            {
                throw unavailable();
            }
            Opened result = new Opened(handle, volume, size);
            accepted = true;
            return result;
        }
        finally
        {
            if (!accepted)
            {
                kernel.CloseHandle(handle);
            }
        }
    }

    private final class Opened implements PinnedFile
    {
        private final Pointer handle;
        private final int volume;
        private final long size;

        Opened(Pointer handle, int volume, long size)
        {
            this.handle = Objects.requireNonNull(handle);
            this.volume = volume;
            this.size = size;
        }

        @Override
        public byte[] read(int maxBytes) throws IOException
        {
            if (maxBytes < 0 || size > maxBytes)
            {
                throw new IOException("Snapshot source exceeds the file size limit."); //$NON-NLS-1$
            }
            try
            {
                byte[] buffer = new byte[8192];
                IntByReference count = new IntByReference();
                ByteArrayOutputStream content = new ByteArrayOutputStream((int)size);
                while (content.size() < size)
                {
                    int remaining = Math.min(buffer.length, (int)size - content.size());
                    if (!kernel.ReadFile(handle, buffer, remaining, count, null)
                        || count.getValue() <= 0 || count.getValue() > remaining)
                    {
                        throw unavailable();
                    }
                    content.write(buffer, 0, count.getValue());
                }
                return content.toByteArray();
            }
            catch (LinkageError | RuntimeException e)
            {
                throw unavailable();
            }
        }

        @Override
        public void close()
        {
            kernel.CloseHandle(handle);
        }
    }

    @Structure.FieldOrder({"length", "maximumLength", "buffer"}) //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
    public static final class UnicodeString extends Structure
    {
        public short length;
        public short maximumLength;
        public Pointer buffer;
    }

    @Structure.FieldOrder({"length", "root", "name", "attributes", "security", "quality"}) //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$ //$NON-NLS-6$
    public static final class ObjectAttributes extends Structure
    {
        public int length;
        public Pointer root;
        public Pointer name;
        public int attributes;
        public Pointer security;
        public Pointer quality;
    }

    interface NtDll extends StdCallLibrary
    {
        int NtCreateFile(PointerByReference handle, int access, ObjectAttributes attributes, Pointer status,
            Pointer allocationSize, int fileAttributes, int share, int disposition, int options, Pointer ea,
            int eaLength);
    }

    interface Kernel32 extends StdCallLibrary
    {
        boolean CreateDirectoryTransactedW(WString template,WString directory,Pointer security,Pointer transaction);
        boolean MoveFileTransactedW(WString from,WString to,Pointer progress,Pointer data,int flags,Pointer transaction);
        int GetFinalPathNameByHandleW(Pointer handle, char[] path, int size, int flags);
        Pointer CreateFileTransactedW(WString path, int access, int share, Pointer security, int disposition,
            int flags, Pointer template, Pointer transaction, Pointer miniVersion, Pointer extension);
        boolean WriteFile(Pointer handle, byte[] data, int size, IntByReference written, Pointer overlapped);
        boolean SetFilePointerEx(Pointer handle, long position, Pointer newPosition, int method);
        boolean SetEndOfFile(Pointer handle);
        boolean SetFileInformationByHandle(Pointer handle, int informationClass, Pointer information, int size);
        int GetDriveTypeW(WString root);
        boolean GetVolumeNameForVolumeMountPointW(WString root, char[] volume, int length);
        Pointer CreateFileW(WString name, int access, int share, Pointer security, int disposition, int flags,
            Pointer template);
        int GetFileType(Pointer handle);
        boolean GetVolumeInformationByHandleW(Pointer handle, char[] label, int labelSize, Pointer serial,
            Pointer maximumComponent, Pointer flags, char[] fileSystem, int fileSystemSize);
        Pointer FindFirstChangeNotificationW(WString path, boolean subtree, int filter);
        boolean FindCloseChangeNotification(Pointer handle);
        int WaitForSingleObject(Pointer handle, int milliseconds);
        boolean GetFileInformationByHandle(Pointer handle, Pointer information);
        boolean GetFileInformationByHandleEx(Pointer handle, int informationClass, Pointer information, int size);
        boolean ReadFile(Pointer handle, byte[] bytes, int size, IntByReference read, Pointer overlapped);
        boolean CloseHandle(Pointer handle);
    }

    interface Ktm extends StdCallLibrary
    {
        Pointer CreateTransaction(Pointer security, Pointer id, int options, int isolation, int flags, int timeout,
            WString description);
        boolean CommitTransaction(Pointer transaction);
        boolean RollbackTransaction(Pointer transaction);
    }
}
