/*
 * Copyright (c) 2026, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */
package persistence;

import com.tangosol.io.FileHelper;
import com.tangosol.io.journal2.PartitionJournalConfig;
import com.tangosol.persistence.journal.JournalPersistenceManager;
import com.tangosol.util.Binary;

import java.io.Closeable;
import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.junit.runners.Parameterized;

import static org.junit.Assert.*;

/**
 * Process-crash boundaries of file-level retirement and same-ID replacement.
 * These are process halts with intact disks, not power-loss simulations.
 *
 * @author Aleks Seovic  2026.12.27
 * @since 27.01
 */
@RunWith(Parameterized.class)
public class JournalRetirementRecoveryTests
    {
    public JournalRetirementRecoveryTests(String phase) {this.phase = phase;}

    @Parameterized.Parameters(name = "{0}")
    public static List<String> phases()
        {
        return List.of("before-marker", "after-marker", "after-file", "after-files",
                "after-detach", "after-reuse", "after-cleanup");
        }

    @Test
    public void shouldRecoverAfterProcessHalt() throws Exception
        {
        Path target = Files.createDirectories(Path.of("target", "test-output", "journal-retirement"));
        Path root = Files.createTempDirectory(target, "journal-retirement-" + phase + "-").toAbsolutePath();
        boolean passed = false;
        try
            {
            String classPath = System.getProperty("java.class.path") + File.pathSeparator
                    + System.getProperty("jdk.module.path", "");
            String java = new File(System.getProperty("java.home"),
                    System.getProperty("os.name").startsWith("Windows") ? "bin/java.exe" : "bin/java").getPath();
            Process process = new ProcessBuilder(java, "-cp", classPath,
                    "-Dcoherence.cluster=retirement-" + UUID.randomUUID(),
                    "-Dcoherence.log.level=3", Child.class.getName(), root.resolve("state").toString(), phase)
                    .redirectErrorStream(true).redirectOutput(root.resolve("child.log").toFile()).start();
            try
                {
                assertTrue("child timed out; see " + root, process.waitFor(60, TimeUnit.SECONDS));
                assertEquals("child failed; see " + root, HALT_CODE, process.exitValue());
                assertTrue(Files.readString(root.resolve("child.log")).contains("RETIREMENT_HALT " + phase));
                }
            finally
                {
                if (process.isAlive())
                    {
                    process.destroyForcibly();
                    assertTrue(process.waitFor(10, TimeUnit.SECONDS));
                    }
                }

            // preserve the unmodified crash state for independent older-binary qualification
            FileHelper.copyDir(root.resolve("state").toFile(), root.resolve("image").toFile());
            File backup = root.resolve("state/backup").toFile();
            JournalPersistenceManager recovered = new JournalPersistenceManager(backup, null, "recovered");
            try
                {
                boolean live = phase.equals("before-marker") || phase.equals("after-reuse")
                        || phase.equals("after-cleanup");
                assertEquals(phase, live ? 1 : 0, recovered.listStoreInfo().length);
                var store = recovered.open(ID, null);
                if (live)
                    {
                    assertEquals(phase, phase.equals("before-marker") ? OLD : NEW,
                            store.load(1, KEY).toBinary());
                    }
                else
                    {
                    assertEquals(phase, 0, store.extents().length);
                    store.ensureExtent(1);
                    assertNull(store.load(1, KEY));
                    store.store(1, KEY, NEW, null);
                    recovered.close(ID);
                    assertEquals(NEW, recovered.open(ID, null).load(1, KEY).toBinary());
                    }
                }
            finally {recovered.release();}
            System.out.println("RETIREMENT_RECOVERY_PASS phase=" + phase + " os=" + System.getProperty("os.name")
                    + " filesystem=" + Files.getFileStore(root).type() + " image=" + root.resolve("image"));
            passed = true;
            }
        finally
            {
            if (passed && !Boolean.getBoolean("test.retirement.keep")
                    && !System.getProperty("os.name").startsWith("Windows"))
                {
                FileHelper.deleteDirSilent(root.toFile());
                }
            else
                {
                System.out.println("RETIREMENT_IMAGE_PRESERVED " + root);
                }
            }
        }

    public static class Child
        {
        public static void main(String[] args) throws Exception
            {
            File root = new File(args[0]);
            String phase = args[1];
            CountDownLatch entered = new CountDownLatch(1), release = new CountDownLatch(1);
            File backup = new File(root, "backup");
            JournalPersistenceManager manager = new JournalPersistenceManager(backup, null, "crash-child")
                {
                @Override
                protected boolean isFileLevelRetirement() {return true;}

                @Override
                protected File createPromotionDirectory(String id) throws IOException
                    {
                    File work = super.createPromotionDirectory(id);
                    if (phase.equals("before-marker")) halt(phase);
                    return work;
                    }

                @Override
                protected void moveRetiredPath(File from, File to) throws IOException
                    {
                    boolean directory = from.equals(new File(backup, ID));
                    if (phase.equals("after-marker") || directory && phase.equals("after-files")) halt(phase);
                    super.moveRetiredPath(from, to);
                    if (!directory && phase.equals("after-file") || directory && phase.equals("after-detach"))
                        halt(phase);
                    }

                @Override
                protected void closeJournalFile(Closeable file) throws IOException
                    {
                    entered.countDown();
                    try
                        {
                        if (!release.await(45, TimeUnit.SECONDS)) throw new IOException("close gate timed out");
                        }
                    catch (InterruptedException e)
                        {
                        Thread.currentThread().interrupt();
                        throw new IOException(e);
                        }
                    file.close();
                    }
                };
            manager.setJournalConfig(new PartitionJournalConfig().setMaximumFileSize(64)
                    .setBlockSize(16).setCheckpointBytesThreshold(0));
            manager.enableAsyncClose(error -> {error.printStackTrace(); Runtime.getRuntime().halt(90);});
            var store = manager.open(ID, null);
            store.ensureExtent(1);
            store.ensureExtent(2);
            store.store(1, KEY, OLD, null);
            store.store(2, KEY, NEW, null);
            if (!entered.await(10, TimeUnit.SECONDS)) throw new AssertionError("no held append handle");
            if (!OLD.equals(store.load(1, KEY).toBinary())) throw new AssertionError("initial read");
            if (!manager.delete(ID, false)) throw new AssertionError("retirement failed");
            if (!manager.hasPendingCloses()) throw new AssertionError("close unexpectedly completed");
            var replacement = manager.open(ID, null);
            replacement.ensureExtent(1);
            if (replacement.load(1, KEY) != null) throw new AssertionError("old value reused");
            replacement.store(1, KEY, NEW, null);
            // completed file writes survive a process halt; this is not a power-loss test
            if (phase.equals("after-reuse")) halt(phase);
            release.countDown();
            long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
            while (manager.hasPendingCloses() && System.nanoTime() < end) Thread.sleep(10);
            if (manager.hasPendingCloses()) throw new AssertionError("cleanup did not finish");
            if (!NEW.equals(replacement.load(1, KEY).toBinary())) throw new AssertionError("replacement deleted");
            manager.close(ID);
            if (phase.equals("after-cleanup")) halt(phase);
            throw new AssertionError("phase not reached: " + phase);
            }

        private static void halt(String phase)
            {
            System.out.println("RETIREMENT_HALT " + phase);
            System.out.flush();
            Runtime.getRuntime().halt(HALT_CODE);
            }
        }

    private final String phase;
    private static final int HALT_CODE = 73;
    private static final String ID = "1-1-1-1";
    private static final Binary KEY = new Binary(new byte[] {1});
    private static final Binary OLD = new Binary(new byte[40]);
    private static final Binary NEW = new Binary(new byte[] {9});
    }
