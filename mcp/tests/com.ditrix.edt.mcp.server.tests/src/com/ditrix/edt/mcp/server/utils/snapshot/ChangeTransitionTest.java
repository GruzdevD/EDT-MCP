package com.ditrix.edt.mcp.server.utils.snapshot;

import static org.junit.Assert.*;
import java.nio.file.Files;
import java.nio.file.Path;
import java.io.File;
import java.net.URI;
import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.Properties;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.FutureTask;
import org.junit.Assume;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.eclipse.core.runtime.FileLocator;
import org.osgi.framework.FrameworkUtil;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

public class ChangeTransitionTest
{
    @Rule public TemporaryFolder fixture = new TemporaryFolder();
    private Path git;
    private final String generation = UUID.randomUUID().toString();
    private final String change = "review-rate";

    @Before public void setup() throws Exception
    {
        Assume.assumeTrue(System.getProperty("os.name").startsWith("Windows"));
        git = fixture.newFolder(".git").toPath();
        Files.createDirectories(git.resolve("harness-replacement"));
    }

    private JsonObject call(String op,String client,String revision,String checkpoint) throws Exception
    {
        var request = new ChangeTransition.Request(op,"session",generation,"initial",revision,checkpoint);
        return JsonParser.parseString(ChangeTransition.operate(WindowsSourceTree.load(),git,change,request,
            id -> client).toJson()).getAsJsonObject();
    }

    @Test public void resumesDurableSaveAndReleaseAndRejectsForeignOrStaleWriter() throws Exception
    {
        assertEquals("active",call("acquire","alice",null,null).get("status").getAsString());
        String checkpoint = "{\"execution_session_id\":\"executor\"}";
        assertEquals(1,call("save","alice","0",checkpoint).get("revision").getAsInt());
        assertEquals(1,call("save","alice","0",checkpoint).get("revision").getAsInt());
        assertEquals("revision_conflict",call("save","alice","0","{}").get("status").getAsString());
        assertEquals("foreign_lock",call("release","bob","1",null).get("status").getAsString());
        var fresh = call("read","alice",null,null);
        assertEquals("executor",fresh.getAsJsonObject("checkpoint").get("execution_session_id").getAsString());
        assertEquals("released",call("release","alice","1",null).get("status").getAsString());
        assertFalse(Files.exists(git.resolve("harness-replacement/review-rate.lock")));
        assertEquals("released",call("release","alice","1",null).get("status").getAsString());
        assertEquals("generation_used",call("acquire","alice",null,null).get("status").getAsString());
    }

    @Test public void localMkdirAndServerAcquireHaveExactlyOneWinner() throws Exception
    {
        var start = new CountDownLatch(1);
        var lock = git.resolve("harness-replacement/review-rate.lock");
        var local = new FutureTask<Boolean>(() -> {
            start.await();
            try { Files.createDirectory(lock); return true; }
            catch (java.nio.file.FileAlreadyExistsException lost) { return false; }
        });
        new Thread(local).start();
        start.countDown();
        var result = call("acquire","alice",null,null);
        boolean won = local.get();
        assertEquals(won ? "incomplete_lock" : "active", result.get("status").getAsString());
        if (!won) { call("release","alice","0",null); Files.createDirectory(lock); }
        Files.writeString(lock.resolve("owner.json"),"{\"version\":2}");
        assertEquals("incomplete_lock",call("release","alice","0",null).get("status").getAsString());
        assertTrue(Files.exists(lock.resolve("owner.json")));
    }

    @Test public void newJvmRecoversCheckpointAfterWriterExitsBeforeAcknowledgement() throws Exception
    {
        var args = fixture.getRoot().toPath().resolve("recovery.args");
        Files.writeString(args, "-cp\n\"" + recoveryClassPath().replace('\\','/')
            + "\"\n" + getClass().getName() + "\n\"" + git.toString().replace('\\','/') + "\"\n" + generation);
        Process child = new ProcessBuilder(Path.of(System.getProperty("java.home"),"bin","java.exe").toString(),
            "@" + args).redirectErrorStream(true).start();
        String output = new String(child.getInputStream().readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
        assertEquals(output,0,child.waitFor());
        assertEquals(1,call("save","alice","0","{\"step\":4}").get("revision").getAsInt());
        assertEquals(4,call("read","alice",null,null).getAsJsonObject("checkpoint").get("step").getAsInt());
        assertEquals("released",call("release","alice","1",null).get("status").getAsString());
    }

    private static String recoveryClassPath() throws Exception
    {
        var host = FrameworkUtil.getBundle(ChangeTransitionTest.class);
        if (host == null)
        {
            return System.getProperty("java.class.path");
        }
        var fragment = Arrays.stream(host.getBundleContext().getBundles())
            .filter(bundle -> "com.ditrix.edt.mcp.server.tests".equals(bundle.getSymbolicName()))
            .findFirst().orElseThrow();
        Set<String> entries = new LinkedHashSet<>();
        for (var bundle : java.util.List.of(host, fragment, FrameworkUtil.getBundle(JsonObject.class),
            FrameworkUtil.getBundle(com.sun.jna.Native.class),
            FrameworkUtil.getBundle(org.eclipse.jgit.lib.AnyObjectId.class)))
        {
            entries.add(FileLocator.getBundleFileLocation(bundle).orElseThrow().getAbsolutePath());
        }
        // Tycho launches the fragment from its source directory and adds the compiled classes in osgi.dev.
        String development = host.getBundleContext().getProperty("osgi.dev");
        if (development != null && development.startsWith("file:"))
        {
            Properties paths = new Properties();
            try (var input = URI.create(development).toURL().openStream())
            {
                paths.load(input);
            }
            Path fragmentRoot = FileLocator.getBundleFileLocation(fragment).orElseThrow().toPath();
            for (String output : paths.getProperty(fragment.getSymbolicName(), "").split(","))
            {
                if (!output.isBlank())
                {
                    entries.add(fragmentRoot.resolve(output.trim()).toString());
                }
            }
        }
        return String.join(File.pathSeparator, entries);
    }

    public static void main(String[] args) throws Exception
    {
        Path git = Path.of(args[0]);
        String id = args[1];
        var acquire = new ChangeTransition.Request("acquire","session",id,"initial",null,null);
        var save = new ChangeTransition.Request("save","session",id,"initial","0","{\"step\":4}");
        var tree = WindowsSourceTree.load();
        ChangeTransition.operate(tree,git,"review-rate",acquire,key -> "alice");
        ChangeTransition.operate(tree,git,"review-rate",save,key -> "alice");
    }
}
