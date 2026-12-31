/*
 * Copyright (c) 2026, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */
package net;

import com.oracle.coherence.testing.SystemPropertyResource;

import com.tangosol.coherence.component.util.SafeService;
import com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.partitionedService.PartitionedCache;

import com.tangosol.net.CacheFactory;
import com.tangosol.net.Coherence;
import com.tangosol.net.CoherenceConfiguration;
import com.tangosol.net.NamedCache;
import com.tangosol.net.SessionConfiguration;

import com.tangosol.util.ObservableMap;
import com.tangosol.util.listener.SimpleMapListener;
import com.tangosol.util.processor.NumberIncrementor;

import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.locks.LockSupport;

import org.junit.Test;

import static org.junit.Assert.*;

/**
 * Hold a real worker's backing-map callback across service shutdown. The callback
 * must finish while ownership is intact, before storage listeners are removed.
 *
 * @author Aleks Seovic  2026.12.31
 * @since 27.01
 */
@SuppressWarnings({"rawtypes", "unchecked"})
public class WorkerShutdownTests
    {
    @Test
    public void shouldDrainUpdateBeforeMemberClose() throws Exception
        {
        verifyShutdown(false, false);
        }

    @Test
    public void shouldDrainUpdateBeforeServiceStopAndRestart() throws Exception
        {
        verifyShutdown(true, false);
        }

    @Test
    public void shouldDrainVirtualUpdateBeforeMemberClose() throws Exception
        {
        verifyShutdown(false, true);
        }

    @Test
    public void shouldDrainVirtualUpdateBeforeServiceStopAndRestart() throws Exception
        {
        verifyShutdown(true, true);
        }

    private void verifyShutdown(boolean restart, boolean virtual) throws Exception
        {
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch completed = new CountDownLatch(1);
        AtomicBoolean release = new AtomicBoolean();
        AtomicBoolean retainedOwnership = new AtomicBoolean();
        AtomicBoolean stoppedWorkers = new AtomicBoolean();
        ExecutorService callers = Executors.newFixedThreadPool(2);
        try (SystemPropertyResource cluster = new SystemPropertyResource("coherence.cluster", "worker-shutdown-" + UUID.randomUUID());
             SystemPropertyResource host = new SystemPropertyResource("coherence.localhost", "127.0.0.1");
             SystemPropertyResource wka = new SystemPropertyResource("coherence.wka", "127.0.0.1");
             SystemPropertyResource storage = new SystemPropertyResource("coherence.distributed.localstorage", "true");
             SystemPropertyResource management = new SystemPropertyResource("coherence.management", "all");
             SystemPropertyResource http = new SystemPropertyResource("coherence.management.http", "none");
             Coherence member = Coherence.clusterMember(CoherenceConfiguration.builder()
                     .withSession(SessionConfiguration.builder().withConfigUri(virtual
                             ? "worker-shutdown-virtual-cache-config.xml" : "worker-shutdown-cache-config.xml").build())
                     .build()))
            {
            member.start().get(90, TimeUnit.SECONDS);
            NamedCache<String, Integer> cache = member.getSession().getCache("shutdown");
            cache.put("key", 0);
            PartitionedCache service = (PartitionedCache) ((SafeService) cache.getCacheService()).getService();
            assertEquals(virtual, service.getDaemonPool() instanceof
                    com.tangosol.coherence.component.util.daemon.queueProcessor.Service.VirtualDaemonPool);
            ObservableMap map = (ObservableMap) service.getBackingMapManager().getContext().getBackingMap("shutdown");

            // listeners run newest first, while LocalCache still holds its mutation monitor
            map.addMapListener(new SimpleMapListener<>().addUpdateHandler(event ->
                {
                int partition = service.getBackingMapManager().getContext().getKeyPartition(event.getKey());
                entered.countDown();
                long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(20);
                while (!release.get() && service.getDaemonPool().isStarted()
                        && service.getPartitionOwner(partition) != null && System.nanoTime() < deadline)
                    {
                    LockSupport.parkNanos(TimeUnit.MILLISECONDS.toNanos(1));
                    // stop interrupts the worker; let the already-started callback finish
                    Thread.interrupted();
                    }
                stoppedWorkers.set(!service.getDaemonPool().isStarted());
                retainedOwnership.set(service.getPartitionOwner(partition) != null);
                completed.countDown();
                }).synchronous());

            Future<?> update = callers.submit(() -> cache.invoke("key",
                    new NumberIncrementor<String, Integer, Integer>((String) null, 1, false)));
            assertTrue("worker did not enter backing-map notification", entered.await(30, TimeUnit.SECONDS));
            Future<?> stop = callers.submit(() ->
                {
                if (restart)
                    {
                    service.stop();
                    }
                else
                    {
                    member.close();
                    }
                });
            stop.get(30, TimeUnit.SECONDS);
            assertTrue("callback did not finish", completed.await(5, TimeUnit.SECONDS));
            assertTrue("ownership revoked before worker notification completed", retainedOwnership.get());
            assertTrue("worker pool was not stopped before storage release", stoppedWorkers.get());
            try
                {
                update.get(10, TimeUnit.SECONDS);
                }
            catch (ExecutionException expected)
                {
                // service departure may fail the caller after its local update completed
                assertTrue(expected.getCause() instanceof RuntimeException);
                }
            assertFalse(service.isRunning());
            if (restart)
                {
                NamedCache<String, Integer> restarted = member.getSession().getCache("shutdown");
                restarted.put("restarted", 2);
                assertEquals(Integer.valueOf(2), restarted.get("restarted"));
                PartitionedCache replacement = (PartitionedCache) ((SafeService) restarted.getCacheService()).getService();
                assertNotSame(service, replacement);
                assertTrue(replacement.isRunning());
                assertTrue(replacement.getDaemonPool().isStarted());
                }
            }
        finally
            {
            release.set(true);
            callers.shutdownNow();
            CacheFactory.shutdown();
            assertTrue("caller threads did not stop", callers.awaitTermination(30, TimeUnit.SECONDS));
            }
        }
    }
