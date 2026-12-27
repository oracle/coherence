/*
 * Copyright (c) 2000, 2026, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */

package com.tangosol.coherence.component.util;

import com.tangosol.coherence.component.util.safeService.SafeCacheService;
import com.tangosol.net.NamedCache;
import com.tangosol.util.AbstractMapListener;
import com.tangosol.util.Filter;
import com.tangosol.util.MapEvent;
import com.tangosol.util.MapListener;
import com.tangosol.util.MapListenerSupport;
import com.tangosol.util.Listeners;
import com.tangosol.util.filter.EqualsFilter;
import com.tangosol.util.filter.MapEventFilter;
import com.tangosol.util.extractor.IdentityExtractor;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * Regression tests for filter listener recovery after concurrent proxy cleanup.
 */
@SuppressWarnings({"rawtypes", "unchecked"})
public class SafeNamedCacheListenerRecoveryTest
    {
    @Test
    public void shouldKeepReplacementLiteListenerAfterOldRemovalCompletes() throws Exception
        {
        SafeCacheService service = mock(SafeCacheService.class);
        NamedCache       cache   = mock(NamedCache.class);
        MapListenerSupport delegateListeners = new MapListenerSupport();

        when(service.isRunning()).thenReturn(true);
        when(cache.isActive()).thenReturn(true);

        SafeNamedCache safeCache = new SafeNamedCache();
        safeCache.setCacheName("listener-recovery");
        safeCache.setClassLoader(getClass().getClassLoader());
        safeCache.setSafeCacheService(service);
        safeCache.setInternalNamedCache(cache);

        Filter<String> valueFilter = new EqualsFilter<>(IdentityExtractor.INSTANCE, "match");
        Filter<MapEvent<String, String>> fullFilter = new MapEventFilter<>(
                MapEventFilter.E_INSERTED | MapEventFilter.E_UPDATED_ENTERED | MapEventFilter.E_UPDATED_WITHIN,
                valueFilter);
        Filter<MapEvent<String, String>> liteFilter = new MapEventFilter<>(
                MapEventFilter.E_UPDATED_LEFT | MapEventFilter.E_DELETED, valueFilter);

        Listener oldLite       = new Listener(1);
        Listener replacement  = new Listener(2);
        Listener fullControl  = new Listener(3);

        CountDownLatch removeEntered        = new CountDownLatch(1);
        CountDownLatch allowRemove          = new CountDownLatch(1);
        CountDownLatch replacementAddCalled = new CountDownLatch(1);
        CountDownLatch replacementStarted   = new CountDownLatch(1);
        CountDownLatch replacementReturned  = new CountDownLatch(1);
        AtomicInteger  cLiteAdds            = new AtomicInteger();
        AtomicBoolean  registrationAtReturn = new AtomicBoolean();

        doAnswer(invocation ->
            {
            MapListener listener = invocation.getArgument(0);
            Filter      filter   = invocation.getArgument(1);
            boolean     fLite    = invocation.getArgument(2);

            if (filter.equals(liteFilter) && cLiteAdds.incrementAndGet() > 1)
                {
                replacementAddCalled.countDown();
                }
            delegateListeners.addListenerWithCheck(listener, filter, fLite);
            return null;
            }).when(cache).addMapListener(any(MapListener.class), any(Filter.class), anyBoolean());

        doAnswer(invocation ->
            {
            MapListener listener = invocation.getArgument(0);
            Filter      filter   = invocation.getArgument(1);

            if (filter.equals(liteFilter))
                {
                removeEntered.countDown();
                if (!allowRemove.await(5, TimeUnit.SECONDS))
                    {
                    throw new AssertionError("gated underlying listener removal was not released");
                    }
                }
            delegateListeners.removeListenerWithCheck(listener, filter);
            return null;
            }).when(cache).removeMapListener(any(MapListener.class), any(Filter.class));

        safeCache.addMapListener(oldLite, liteFilter, true);
        safeCache.addMapListener(fullControl, fullFilter, false);

        assertEquals(2, listenerCount(delegateListeners, liteFilter) + listenerCount(delegateListeners, fullFilter));
        assertTrue(delegateListeners.containsStandardListeners(fullFilter));
        assertFalse(delegateListeners.containsStandardListeners(liteFilter));

        ExecutorService executor = Executors.newFixedThreadPool(2);
        try
            {
            Future<?> remove = executor.submit(() -> safeCache.removeMapListener(oldLite, liteFilter));
            assertTrue("old filter removal did not reach the delegate",
                    removeEntered.await(2, TimeUnit.SECONDS));

            Future<?> add = executor.submit(() ->
                {
                replacementStarted.countDown();
                safeCache.addMapListener(replacement, liteFilter, true);
                registrationAtReturn.set(delegateListeners.getListeners(liteFilter) != null
                        && delegateListeners.getListeners(liteFilter).listeners().length == 1
                        && delegateListeners.getListeners(liteFilter).listeners()[0] == safeCache);
                replacementReturned.countDown();
                });
            assertTrue(replacementStarted.await(2, TimeUnit.SECONDS));

            // The replacement must remain behind the old delegate removal. A
            // duplicate singleton registration here would be removed by the old
            // call after this add had already returned.
            assertFalse("replacement add returned before old delegate removal completed",
                    replacementReturned.await(200, TimeUnit.MILLISECONDS));
            assertFalse("replacement was delegated while old registration remained",
                    replacementAddCalled.await(200, TimeUnit.MILLISECONDS));

            allowRemove.countDown();
            remove.get(5, TimeUnit.SECONDS);
            add.get(5, TimeUnit.SECONDS);
            }
        finally
            {
            allowRemove.countDown();
            executor.shutdownNow();
            }

        assertTrue("replacement add returned without an underlying filter registration", registrationAtReturn.get());
        assertEquals(2, listenerCount(delegateListeners, liteFilter) + listenerCount(delegateListeners, fullFilter));
        assertNotNull(delegateListeners.getListeners(liteFilter));
        assertEquals(1, delegateListeners.getListeners(liteFilter).listeners().length);
        assertSame(safeCache, delegateListeners.getListeners(liteFilter).listeners()[0]);
        assertNotNull(delegateListeners.getListeners(fullFilter));
        assertEquals(1, delegateListeners.getListeners(fullFilter).listeners().length);
        assertEquals(2, cLiteAdds.get());

        // Full mask 0x29 remains a separate control registration and receives
        // inserted, entered, and within events while lite mask 0x14 receives
        // left and deleted events through its replacement registration.
        fire(delegateListeners, cache, MapEvent.ENTRY_INSERTED, null, "match");
        fire(delegateListeners, cache, MapEvent.ENTRY_UPDATED, "outside", "match");
        fire(delegateListeners, cache, MapEvent.ENTRY_UPDATED, "match", "match");
        fire(delegateListeners, cache, MapEvent.ENTRY_UPDATED, "match", "outside");
        fire(delegateListeners, cache, MapEvent.ENTRY_DELETED, "match", null);

        assertTrue("full control events were not delivered", fullControl.awaitEvents(2, TimeUnit.SECONDS));
        assertTrue("replacement lite events were not delivered", replacement.awaitEvents(2, TimeUnit.SECONDS));
        assertEquals(0, oldLite.events.size());
        assertEquals(3, fullControl.events.size());
        assertEquals(2, replacement.events.size());
        assertEquals(MapEvent.ENTRY_INSERTED, fullControl.events.get(0).getId());
        assertEquals(MapEvent.ENTRY_UPDATED, fullControl.events.get(1).getId());
        assertEquals(MapEvent.ENTRY_UPDATED, fullControl.events.get(2).getId());
        assertEquals(MapEvent.ENTRY_UPDATED, replacement.events.get(0).getId());
        assertEquals(MapEvent.ENTRY_DELETED, replacement.events.get(1).getId());
        assertEquals("outside", fullControl.events.get(1).getOldValue());
        assertEquals("match", fullControl.events.get(1).getNewValue());
        }

    @Test
    public void shouldKeepFullReplacementAfterOldRemovalCompletes() throws Exception
        {
        SafeCacheService service = mock(SafeCacheService.class);
        NamedCache       cache   = mock(NamedCache.class);
        MapListenerSupport delegateListeners = new MapListenerSupport();
        when(service.isRunning()).thenReturn(true);
        when(cache.isActive()).thenReturn(true);

        SafeNamedCache safeCache = createSafeCache(service, cache);
        Filter<MapEvent<String, String>> filter = new MapEventFilter<>(MapEventFilter.E_ALL,
                new EqualsFilter<>(IdentityExtractor.INSTANCE, "match"));
        Listener oldLite = new Listener(0);
        Listener replacement = new Listener(2);
        CountDownLatch removeEntered = new CountDownLatch(1);
        CountDownLatch allowRemove = new CountDownLatch(1);
        CountDownLatch replacementStarted = new CountDownLatch(1);
        CountDownLatch replacementReturned = new CountDownLatch(1);
        AtomicInteger cAdds = new AtomicInteger();

        doAnswer(invocation ->
            {
            cAdds.incrementAndGet();
            delegateListeners.addListenerWithCheck(invocation.getArgument(0),
                    (Filter) invocation.getArgument(1), invocation.getArgument(2));
            return null;
            }).when(cache).addMapListener(any(MapListener.class), any(Filter.class), anyBoolean());

        doAnswer(invocation ->
            {
            Filter currentFilter = (Filter) invocation.getArgument(1);
            if (currentFilter.equals(filter))
                {
                removeEntered.countDown();
                if (!allowRemove.await(5, TimeUnit.SECONDS))
                    {
                    throw new AssertionError("gated removal was not released");
                    }
                }
            delegateListeners.removeListenerWithCheck(invocation.getArgument(0), currentFilter);
            return null;
            }).when(cache).removeMapListener(any(MapListener.class), any(Filter.class));

        safeCache.addMapListener(oldLite, filter, true);
        assertFalse(delegateListeners.containsStandardListeners(filter));
        ExecutorService executor = Executors.newFixedThreadPool(2);
        try
            {
            Future<?> remove = executor.submit(() -> safeCache.removeMapListener(oldLite, filter));
            assertTrue("old listener removal did not reach the delegate",
                    removeEntered.await(2, TimeUnit.SECONDS));
            Future<?> add = executor.submit(() ->
                {
                replacementStarted.countDown();
                safeCache.addMapListener(replacement, filter, false);
                replacementReturned.countDown();
                });
            assertTrue("full replacement was not attempted", replacementStarted.await(2, TimeUnit.SECONDS));
            assertFalse("full replacement passed an in-flight removal",
                    replacementReturned.await(200, TimeUnit.MILLISECONDS));
            allowRemove.countDown();
            remove.get(5, TimeUnit.SECONDS);
            add.get(5, TimeUnit.SECONDS);
            }
        finally
            {
            allowRemove.countDown();
            executor.shutdownNow();
            }

        assertTrue("replacement did not upgrade the delegate to full",
                delegateListeners.containsStandardListeners(filter));
        assertEquals(1, listenerCount(delegateListeners, filter));
        assertSame(safeCache, delegateListeners.getListeners(filter).listeners()[0]);
        assertEquals(2, cAdds.get());
        fire(delegateListeners, cache, MapEvent.ENTRY_INSERTED, null, "match");
        fire(delegateListeners, cache, MapEvent.ENTRY_UPDATED, "match", "match");
        assertTrue("full replacement missed old/new events", replacement.awaitEvents(2, TimeUnit.SECONDS));
        assertEquals(2, replacement.events.size());
        assertEquals(MapEvent.ENTRY_INSERTED, replacement.events.get(0).getId());
        assertNull(replacement.events.get(0).getOldValue());
        assertEquals("match", replacement.events.get(0).getNewValue());
        assertEquals(MapEvent.ENTRY_UPDATED, replacement.events.get(1).getId());
        assertEquals("match", replacement.events.get(1).getOldValue());
        assertEquals("match", replacement.events.get(1).getNewValue());
        assertEquals(0, oldLite.events.size());
        }

    @Test
    public void shouldReleaseFilterTransitionAfterDelegateAddFails() throws Exception
        {
        SafeCacheService service = mock(SafeCacheService.class);
        NamedCache       cache   = mock(NamedCache.class);
        MapListenerSupport delegateListeners = new MapListenerSupport();
        when(service.isRunning()).thenReturn(true);
        when(cache.isActive()).thenReturn(true);

        SafeNamedCache safeCache = createSafeCache(service, cache);
        Filter<MapEvent<String, String>> filter = new MapEventFilter<>(MapEventFilter.E_ALL,
                new EqualsFilter<>(IdentityExtractor.INSTANCE, "match"));
        Listener failed = new Listener(0);
        Listener retry = new Listener(1);
        AtomicInteger cAdds = new AtomicInteger();

        doAnswer(invocation ->
            {
            if (cAdds.incrementAndGet() == 1)
                {
                throw new IllegalStateException("deliberate first registration failure");
                }
            delegateListeners.addListenerWithCheck(invocation.getArgument(0), (Filter) invocation.getArgument(1),
                    invocation.getArgument(2));
            return null;
            }).when(cache).addMapListener(any(MapListener.class), any(Filter.class), anyBoolean());

        try
            {
            safeCache.addMapListener(failed, filter, false);
            throw new AssertionError("first add unexpectedly succeeded");
            }
        catch (IllegalStateException expected)
            {
            assertEquals("deliberate first registration failure", expected.getMessage());
            }

        safeCache.addMapListener(retry, filter, false);
        assertEquals(2, cAdds.get());
        assertTrue(delegateListeners.containsStandardListeners(filter));
        fire(delegateListeners, cache, MapEvent.ENTRY_INSERTED, null, "match");
        assertTrue(retry.awaitEvents(2, TimeUnit.SECONDS));
        assertEquals(1, retry.events.size());
        }

    @Test
    public void shouldUpgradeLiteRegistrationWhenFullListenerIsAdded() throws Exception
        {
        SafeCacheService service = mock(SafeCacheService.class);
        NamedCache       cache   = mock(NamedCache.class);
        MapListenerSupport delegateListeners = new MapListenerSupport();
        when(service.isRunning()).thenReturn(true);
        when(cache.isActive()).thenReturn(true);

        SafeNamedCache safeCache = createSafeCache(service, cache);
        Filter<MapEvent<String, String>> filter = new MapEventFilter<>(MapEventFilter.E_ALL,
                new EqualsFilter<>(IdentityExtractor.INSTANCE, "match"));
        Listener lite = new Listener(1);
        Listener full = new Listener(1);
        AtomicInteger cAdds = new AtomicInteger();
        AtomicInteger cRemoves = new AtomicInteger();
        doAnswer(invocation ->
            {
            cAdds.incrementAndGet();
            delegateListeners.addListenerWithCheck(invocation.getArgument(0), (Filter) invocation.getArgument(1),
                    invocation.getArgument(2));
            return null;
            }).when(cache).addMapListener(any(MapListener.class), any(Filter.class), anyBoolean());
        doAnswer(invocation ->
            {
            cRemoves.incrementAndGet();
            delegateListeners.removeListenerWithCheck(invocation.getArgument(0), (Filter) invocation.getArgument(1));
            return null;
            }).when(cache).removeMapListener(any(MapListener.class), any(Filter.class));

        safeCache.addMapListener(lite, filter, true);
        assertFalse(delegateListeners.containsStandardListeners(filter));
        safeCache.addMapListener(full, filter, false);
        assertTrue("full listener did not upgrade delegate registration",
                delegateListeners.containsStandardListeners(filter));

        fire(delegateListeners, cache, MapEvent.ENTRY_INSERTED, null, "match");
        assertTrue(lite.awaitEvents(2, TimeUnit.SECONDS));
        assertTrue(full.awaitEvents(2, TimeUnit.SECONDS));
        assertEquals(1, lite.events.size());
        assertEquals(1, full.events.size());

        safeCache.removeMapListener(lite, filter);
        assertTrue("removing lite listener removed the full registration",
                delegateListeners.containsStandardListeners(filter));
        safeCache.removeMapListener(full, filter);
        assertEquals(0, listenerCount(delegateListeners, filter));
        assertTrue(cAdds.get() >= 2);
        assertTrue(cRemoves.get() >= 1);
        }

    @Test
    public void shouldAllowOrdinaryListenerToRemoveItselfFromRegistrationCallback() throws Exception
        {
        SafeCacheService service = mock(SafeCacheService.class);
        NamedCache       cache   = mock(NamedCache.class);
        MapListenerSupport delegateListeners = new MapListenerSupport();
        when(service.isRunning()).thenReturn(true);
        when(cache.isActive()).thenReturn(true);

        SafeNamedCache safeCache = createSafeCache(service, cache);
        Filter<String> valueFilter = new EqualsFilter<>(IdentityExtractor.INSTANCE, "match");
        Filter<MapEvent<String, String>> filter = new MapEventFilter<>(MapEventFilter.E_INSERTED, valueFilter);
        CountDownLatch callback = new CountDownLatch(1);
        Listener listener = new Listener(1)
            {
            @Override
            public void entryInserted(MapEvent event)
                {
                super.entryInserted(event);
                safeCache.removeMapListener(this, filter);
                callback.countDown();
                }
            };

        doAnswer(invocation ->
            {
            delegateListeners.addListenerWithCheck(invocation.getArgument(0), (Filter) invocation.getArgument(1),
                    invocation.getArgument(2));
            // A cache is allowed to deliver a priming event before its add call
            // returns. The listener callback re-enters SafeNamedCache to remove
            // itself, exercising ordinary asynchronous listener transitions.
            fire(delegateListeners, cache, MapEvent.ENTRY_INSERTED, null, "match");
            return null;
            }).when(cache).addMapListener(any(MapListener.class), any(Filter.class), anyBoolean());
        doAnswer(invocation ->
            {
            delegateListeners.removeListenerWithCheck(invocation.getArgument(0), (Filter) invocation.getArgument(1));
            return null;
            }).when(cache).removeMapListener(any(MapListener.class), any(Filter.class));

        ExecutorService executor = Executors.newSingleThreadExecutor();
        try
            {
            Future<?> add = executor.submit(() -> safeCache.addMapListener(listener, filter, false));
            add.get(2, TimeUnit.SECONDS);
            assertTrue("reentrant callback did not run", callback.await(2, TimeUnit.SECONDS));
            }
        finally
            {
            executor.shutdownNow();
            }
        assertEquals(0, listenerCount(delegateListeners, filter));
        }

    @Test
    public void shouldReleaseTransitionWhenWaitingAddIsInterrupted() throws Exception
        {
        SafeCacheService service = mock(SafeCacheService.class);
        NamedCache       cache   = mock(NamedCache.class);
        MapListenerSupport delegateListeners = new MapListenerSupport();
        when(service.isRunning()).thenReturn(true);
        when(cache.isActive()).thenReturn(true);

        SafeNamedCache safeCache = createSafeCache(service, cache);
        Filter<MapEvent<String, String>> filter = new MapEventFilter<>(MapEventFilter.E_ALL,
                new EqualsFilter<>(IdentityExtractor.INSTANCE, "match"));
        Listener oldListener = new Listener(0);
        Listener interrupted = new Listener(0);
        Listener retry = new Listener(1);
        CountDownLatch removeEntered = new CountDownLatch(1);
        CountDownLatch allowRemove = new CountDownLatch(1);
        CountDownLatch waiterStarted = new CountDownLatch(1);
        AtomicBoolean interruptRestored = new AtomicBoolean();

        doAnswer(invocation ->
            {
            delegateListeners.addListenerWithCheck(invocation.getArgument(0), (Filter) invocation.getArgument(1),
                    invocation.getArgument(2));
            return null;
            }).when(cache).addMapListener(any(MapListener.class), any(Filter.class), anyBoolean());
        doAnswer(invocation ->
            {
            removeEntered.countDown();
            if (!allowRemove.await(5, TimeUnit.SECONDS))
                {
                throw new AssertionError("gated removal was not released");
                }
            delegateListeners.removeListenerWithCheck(invocation.getArgument(0), (Filter) invocation.getArgument(1));
            return null;
            }).when(cache).removeMapListener(any(MapListener.class), any(Filter.class));

        safeCache.addMapListener(oldListener, filter, false);
        ExecutorService executor = Executors.newFixedThreadPool(3);
        try
            {
            Future<?> remove = executor.submit(() -> safeCache.removeMapListener(oldListener, filter));
            assertTrue(removeEntered.await(2, TimeUnit.SECONDS));

            AtomicReference<Thread> waiterThread = new AtomicReference<>();
            Future<?> waitingAdd = executor.submit(() ->
                {
                waiterThread.set(Thread.currentThread());
                waiterStarted.countDown();
                try
                    {
                    safeCache.addMapListener(interrupted, filter, false);
                    throw new AssertionError("interrupted add unexpectedly succeeded");
                    }
                catch (RuntimeException expected)
                    {
                    interruptRestored.set(Thread.currentThread().isInterrupted());
                    }
                });
            assertTrue(waiterStarted.await(2, TimeUnit.SECONDS));
            Thread thread = waiterThread.get();
            assertNotNull(thread);
            awaitBlocked(thread);
            thread.interrupt();
            waitingAdd.get(2, TimeUnit.SECONDS);
            assertTrue("interrupt status was not restored", interruptRestored.get());

            allowRemove.countDown();
            remove.get(5, TimeUnit.SECONDS);
            safeCache.addMapListener(retry, filter, false);
            fire(delegateListeners, cache, MapEvent.ENTRY_INSERTED, null, "match");
            assertTrue(retry.awaitEvents(2, TimeUnit.SECONDS));
            }
        finally
            {
            allowRemove.countDown();
            executor.shutdownNow();
            }
        assertEquals(1, listenerCount(delegateListeners, filter));
        }

    @Test
    public void shouldNotLeakTransitionWhenListenersAreReleasedDuringDelegateAdd() throws Exception
        {
        SafeCacheService service = mock(SafeCacheService.class);
        NamedCache       cache   = mock(NamedCache.class);
        MapListenerSupport delegateListeners = new MapListenerSupport();
        when(service.isRunning()).thenReturn(true);
        when(cache.isActive()).thenReturn(true);

        SafeNamedCache safeCache = createSafeCache(service, cache);
        Filter<String> filter = new EqualsFilter<>(IdentityExtractor.INSTANCE, "match");
        Listener first = new Listener(0);
        Listener retry = new Listener(1);
        CountDownLatch addEntered = new CountDownLatch(1);
        CountDownLatch allowAdd = new CountDownLatch(1);

        doAnswer(invocation ->
            {
            delegateListeners.addListenerWithCheck(invocation.getArgument(0), (Filter) invocation.getArgument(1),
                    invocation.getArgument(2));
            if (addEntered.getCount() > 0)
                {
                addEntered.countDown();
                if (!allowAdd.await(5, TimeUnit.SECONDS))
                    {
                    throw new AssertionError("gated add was not released");
                    }
                }
            return null;
            }).when(cache).addMapListener(any(MapListener.class), any(Filter.class), anyBoolean());
        doAnswer(invocation ->
            {
            delegateListeners.removeListenerWithCheck(invocation.getArgument(0), (Filter) invocation.getArgument(1));
            return null;
            }).when(cache).removeMapListener(any(MapListener.class), any(Filter.class));

        ExecutorService executor = Executors.newFixedThreadPool(2);
        try
            {
            Future<?> add = executor.submit(() -> safeCache.addMapListener(first, filter, false));
            assertTrue(addEntered.await(2, TimeUnit.SECONDS));
            // releaseListeners is the existing lifecycle path and bypasses the
            // ordinary filter transition API. This only checks that a pending
            // add does not leave a transition lock behind after it completes.
            safeCache.releaseListeners();
            allowAdd.countDown();
            add.get(5, TimeUnit.SECONDS);
            }
        finally
            {
            allowAdd.countDown();
            executor.shutdownNow();
            }

        // The listener support was cleared by releaseListeners. A new ordinary
        // add must be able to acquire the filter transition and complete.
        safeCache.addMapListener(retry, filter, false);
        assertEquals(1, listenerCount(delegateListeners, filter));
        }

    private static int listenerCount(MapListenerSupport support, Filter filter)
        {
        Listeners listeners = support.getListeners(filter);
        return listeners == null ? 0 : listeners.listeners().length;
        }

    private static void awaitBlocked(Thread thread) throws InterruptedException
        {
        long lDeadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(2);
        while (System.nanoTime() < lDeadline)
            {
            Thread.State state = thread.getState();
            if (state == Thread.State.WAITING || state == Thread.State.TIMED_WAITING)
                {
                return;
                }
            Thread.yield();
            }
        throw new AssertionError("add caller did not wait on the in-flight filter transition");
        }

    private static void fire(MapListenerSupport support, NamedCache cache, int nId, Object oOld, Object oNew)
        {
        support.fireEvent(new MapEvent(cache, nId, "key", oOld, oNew), true);
        }

    private static SafeNamedCache createSafeCache(SafeCacheService service, NamedCache cache)
        {
        when(cache.getCacheService()).thenReturn(service);
        SafeNamedCache safeCache = new SafeNamedCache();
        safeCache.setCacheName("listener-recovery");
        safeCache.setClassLoader(SafeNamedCacheListenerRecoveryTest.class.getClassLoader());
        safeCache.setSafeCacheService(service);
        safeCache.setInternalNamedCache(cache);
        return safeCache;
        }

    private static class Listener
            extends AbstractMapListener
        {
        private Listener(int cExpectedEvents)
            {
            f_latch = new CountDownLatch(cExpectedEvents);
            }

        protected boolean awaitEvents(long cTimeout, TimeUnit unit) throws InterruptedException
            {
            return f_latch.await(cTimeout, unit);
            }

        private void record(MapEvent event)
            {
            events.add(event);
            f_latch.countDown();
            }

        @Override
        public void entryInserted(MapEvent event)
            {
            record(event);
            }

        @Override
        public void entryUpdated(MapEvent event)
            {
            record(event);
            }

        @Override
        public void entryDeleted(MapEvent event)
            {
            record(event);
            }

        private final CountDownLatch f_latch;

        protected final List<MapEvent> events = new CopyOnWriteArrayList<>();
        }
    }
