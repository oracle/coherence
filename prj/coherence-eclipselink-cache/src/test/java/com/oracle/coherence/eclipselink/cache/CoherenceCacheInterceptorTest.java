/*
 * Copyright (c) 2000, 2027, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */
package com.oracle.coherence.eclipselink.cache;

import com.tangosol.net.CacheService;
import com.tangosol.net.NamedCache;
import com.tangosol.net.ServiceInfo;

import com.tangosol.net.cache.NearCache;
import com.tangosol.net.cache.WrapperNamedCache;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.ObjectInputStream;
import java.io.ObjectOutputStream;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Enumeration;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import java.lang.reflect.Proxy;

import org.eclipse.persistence.config.CacheIsolationType;
import org.eclipse.persistence.config.ReferenceMode;

import org.eclipse.persistence.descriptors.ClassDescriptor;
import org.eclipse.persistence.descriptors.DescriptorEvent;
import org.eclipse.persistence.descriptors.DescriptorEventListener;
import org.eclipse.persistence.descriptors.DescriptorEventManager;
import org.eclipse.persistence.descriptors.FetchGroupManager;

import org.eclipse.persistence.descriptors.invalidation.TimeToLiveCacheInvalidationPolicy;

import org.eclipse.persistence.exceptions.ValidationException;

import org.eclipse.persistence.internal.descriptors.ObjectBuilder;

import org.eclipse.persistence.internal.helper.ConcurrencyManager;
import org.eclipse.persistence.internal.helper.DeferredLockManager;
import org.eclipse.persistence.internal.helper.InvalidObject;

import org.eclipse.persistence.internal.identitymaps.CacheKey;
import org.eclipse.persistence.internal.identitymaps.IdentityMap;

import org.eclipse.persistence.internal.indirection.QueryBasedValueHolder;

import org.eclipse.persistence.internal.sessions.AbstractSession;
import org.eclipse.persistence.internal.sessions.DatabaseSessionImpl;
import org.eclipse.persistence.internal.sessions.IdentityMapAccessor;
import org.eclipse.persistence.internal.sessions.UnitOfWorkImpl;

import org.eclipse.persistence.queries.DatabaseQuery;
import org.eclipse.persistence.queries.FetchGroup;
import org.eclipse.persistence.queries.FetchGroupTracker;
import org.eclipse.persistence.queries.ReadObjectQuery;

import org.eclipse.persistence.sessions.DatabaseLogin;
import org.eclipse.persistence.sessions.DatabaseRecord;
import org.eclipse.persistence.sessions.Project;
import org.eclipse.persistence.sessions.Session;

import org.eclipse.persistence.sessions.interceptors.CacheKeyInterceptor;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * CoherenceCacheInterceptor tests. None of these start a cluster.
 */
public class CoherenceCacheInterceptorTest
    {
    @AfterEach
    void clearThreadState()
        {
        CoherenceCacheEventListener.clearPending();
        HeldWriteLocks.clear();
        ConcurrencyManager.removeDeferredLockManager(Thread.currentThread());
        }

    @Test
    void primaryKeyInLocalMapDoesNotCallGrid()
        {
        Probe probe = newProbe(Sample.class);
        Sample entity = new Sample();
        probe.stub.seed(1L, entity);
        FakeCache fake = fake(probe);

        CacheKey key = probe.getCacheKey(1L, false);

        assertNotNull(key);
        assertSame(entity, key.getObject());
        assertSame(probe.stub.cacheKey(1L), ((CacheKeyInterceptor) key).getWrappedCacheKey());
        assertEquals(0, fake.calls());
        }

    @Test
    void gridHitFillsLocalMapWithCurrentReadTime()
        {
        Probe probe = newProbe(Sample.class);
        Sample entity = new Sample();
        FakeCache fake = fake(probe);
        fake.store(1L, entity);
        long before = System.currentTimeMillis();

        CacheKey key = probe.getCacheKey(1L, false);
        long after = System.currentTimeMillis();

        assertNotNull(key);
        assertSame(entity, key.getObject());
        assertSame(entity, probe.get(1L));
        assertEquals(0, probe.stub.putCount);
        assertEquals(0, probe.stub.cacheKey(1L).getDepth());
        long readTime = probe.stub.cacheKey(1L).getReadTime();
        assertNotEquals(0L, readTime);
        assertTrue(readTime >= before && readTime <= after);
        assertEquals(1, fake.gets);
        assertEquals(0, fake.puts);
        assertEquals("eclipselink." + Sample.class.getName(), probe.obtainedName);
        }

    @Test
    void absentInBothPlacesReturnsNull()
        {
        Probe probe = newProbe(Sample.class);

        assertNull(probe.getCacheKey(4L, false));
        assertEquals(1, fake(probe).gets);
        assertEquals(0, probe.stub.putCount);
        }

    @Test
    void acquireLockOnGridHitFillsLocalWithoutPutting()
        {
        Probe probe = newProbe(Sample.class);
        Sample entity = new Sample();
        fake(probe).store(7L, entity);

        CacheKey lock = probe.acquireLock(7L, false, false);

        assertLockedTarget(probe, lock, 7L, entity, true);
        assertEquals(0, fake(probe).puts);
        assertEquals(0, probe.stub.putCount);
        long readTime = ((CacheKeyInterceptor) lock).getWrappedCacheKey().getReadTime();
        assertNotEquals(0L, readTime);
        lock.release();
        }

    @Test
    void acquireLockWhenGridGetThrowsReturnsTargetLock()
        {
        Probe probe = newProbe(Sample.class);
        fake(probe).getFailure = new IllegalStateException("serializer");

        CacheKey lock = assertDoesNotThrow(() -> probe.acquireLock(8L, false, false));

        assertLockedTarget(probe, lock, 8L, null, true);
        lock.release();
        }

    @Test
    void acquireLockWhenClusterCheckThrowsReturnsTargetLock()
        {
        Probe probe = newProbe(Sample.class);
        probe.clusterFailure = new RuntimeException("init");

        CacheKey lock = assertDoesNotThrow(() -> probe.acquireLock(8L, false, false));

        assertLockedTarget(probe, lock, 8L, null, true);
        assertFalse(probe.obtainCalled);
        lock.release();
        }

    @Test
    void putAndRemoveUpdateBothLayers()
        {
        Probe probe = newProbe(Sample.class);
        Sample entity = new Sample();
        FakeCache fake = fake(probe);

        CacheKey key = probe.put(3L, entity, null, 5L);
        assertNotNull(key);
        assertSame(entity, probe.stub.object(3L));
        assertSame(entity, fake.value(3L));

        probe.remove(3L, entity);

        assertFalse(probe.stub.contains(3L));
        assertFalse(fake.has(3L));
        assertEquals(1, fake.removes);
        }

    @Test
    void keysAndPrefetchDoNotCallGrid()
        {
        Probe probe = newProbe(Sample.class);
        probe.stub.seed(1L, new Sample());
        FakeCache fake = fake(probe);

        probe.keys();
        probe.cloneKeys();
        probe.keys(true);
        probe.elements();
        probe.getAllCacheKeysFromIdentityMapWithEntityPK(
                new Object[] {1L, 2L}, probe.stub.descriptor, null);

        assertEquals(0, fake.calls());
        }

    @Test
    void getAllUsesOneCallForLocalMisses()
        {
        Probe probe = newProbe(Sample.class);
        Sample first = new Sample();
        Sample second = new Sample();
        FakeCache fake = fake(probe);
        fake.store(1L, first);
        fake.store(2L, second);
        long before = System.currentTimeMillis();

        Map<Object, Object> loaded = probe.getAllFromIdentityMapWithEntityPK(
                new Object[] {1L, 2L}, probe.stub.descriptor, null);
        long after = System.currentTimeMillis();

        assertEquals(1, fake.getAllCalls);
        assertEquals(0, fake.gets);
        assertEquals(0, fake.puts);
        assertEquals(0, probe.stub.putCount);
        assertEquals(0, probe.stub.readTimes.size());
        long firstRead = probe.stub.cacheKey(1L).getReadTime();
        long secondRead = probe.stub.cacheKey(2L).getReadTime();
        assertNotEquals(0L, firstRead);
        assertNotEquals(0L, secondRead);
        assertTrue(firstRead >= before && firstRead <= after);
        assertTrue(secondRead >= before && secondRead <= after);
        Set<Object> ids = new HashSet<Object>();
        ids.add(1L);
        ids.add(2L);
        assertEquals(ids, new HashSet<Object>(fake.lastGetAll));
        assertSame(first, loaded.get(1L));
        assertSame(second, loaded.get(2L));
        assertSame(first, probe.stub.object(1L));
        assertSame(second, probe.stub.object(2L));
        }

    @Test
    void postBuildAndPostMergePublishAfterParentRelease()
        {
        Harness built = harness(Sample.class);
        Sample shared = new Sample();
        built.stub.seed(1L, shared);
        assertSharedMap(built);
        CacheKey locked = built.probe.acquireLock(1L, false, false);
        assertLockedTarget(built.probe, locked, 1L, shared, true);
        built.fake.beforePut = () -> assertEquals(0, built.stub.cacheKey(1L).getDepth());

        fire(built, DescriptorEventManager.PostBuildEvent, shared, selection(1L));
        assertTrue(CoherenceCacheEventListener.isPending(shared));
        assertEquals(0, built.fake.puts);

        locked.release();
        assertEquals(1, built.fake.puts);
        assertSame(shared, built.fake.value(1L));
        assertFalse(CoherenceCacheEventListener.isPending(shared));

        Harness merged = harness(Tracked.class);
        Tracked original = new Tracked();
        merged.stub.seed(2L, original);
        assertSharedMap(merged);
        ReadObjectQuery query = selection(2L);
        query.setFetchGroup(new FetchGroup("row"));
        merged.fake.beforePut = () -> assertEquals(0, merged.stub.cacheKey(2L).getDepth());
        fire(merged, DescriptorEventManager.PostMergeEvent, original, query);
        assertTrue(CoherenceCacheEventListener.isPending(original));
        assertEquals(0, merged.fake.puts);

        releaseLocked(merged, 2L);
        assertEquals(1, merged.fake.puts);
        assertSame(original, merged.fake.value(2L));
        }

    @Test
    void unitOfWorkCloneAndMissingInstanceAreNotPublished()
        {
        Harness harness = harness(Sample.class);
        Sample shared = new Sample();
        Sample clone = new Sample();
        harness.stub.seed(1L, shared);

        fire(harness, DescriptorEventManager.PostBuildEvent, clone, selection(1L));
        assertFalse(CoherenceCacheEventListener.isPending(clone));
        assertFalse(CoherenceCacheEventListener.isPending(shared));
        releaseLocked(harness, 1L);
        assertEquals(0, harness.fake.puts);

        Sample missing = new Sample();
        fire(harness, DescriptorEventManager.PostBuildEvent, missing, selection(9L));
        assertFalse(CoherenceCacheEventListener.isPending(missing));
        harness.stub.seed(9L, missing);
        releaseLocked(harness, 9L);
        assertEquals(0, harness.fake.puts);
        }

    @Test
    @Timeout(10)
    void deferredLockPublishesChildAndParentOnOutermostRelease()
        {
        DatabaseSessionImpl parent = newParent();
        UnitOfWorkImpl unitOfWork = new UnitOfWorkImpl(parent, ReferenceMode.HARD);
        ConcurrentMap<Class<?>, IdentityMap> maps = new ConcurrentHashMap<Class<?>, IdentityMap>();
        Harness parentHarness = attach(parent, unitOfWork, descriptorFor(ParentEntity.class), maps);
        Harness childHarness = attach(parent, unitOfWork, descriptorFor(ChildEntity.class), maps);
        ParentEntity parentEntity = new ParentEntity();
        ChildEntity childEntity = new ChildEntity();
        parentHarness.stub.seed(1L, parentEntity);
        childHarness.stub.seed(2L, childEntity);

        CacheKey parentRaw = parentHarness.stub.cacheKey(1L);
        CacheKey childRaw = childHarness.stub.cacheKey(2L);
        parentRaw.acquireDeferredLock();
        childRaw.acquireDeferredLock();
        fire(parentHarness, DescriptorEventManager.PostBuildEvent, parentEntity, selection(1L));
        fire(childHarness, DescriptorEventManager.PostBuildEvent, childEntity, selection(2L));
        assertTrue(CoherenceCacheEventListener.isPending(parentEntity));
        assertTrue(CoherenceCacheEventListener.isPending(childEntity));
        assertEquals(0, parentHarness.fake.puts);
        assertEquals(0, childHarness.fake.puts);

        int childDepth = childRaw.getDepth();
        assertTrue(childDepth > 0);
        childHarness.probe.getCacheKey(2L, false).releaseDeferredLock();
        assertEquals(childDepth, childRaw.getDepth());
        assertEquals(0, parentHarness.fake.puts);
        assertEquals(0, childHarness.fake.puts);

        Runnable depthCheck = () ->
            {
            assertEquals(0, parentRaw.getDepth());
            assertEquals(0, childRaw.getDepth());
            };
        parentHarness.fake.beforePut = depthCheck;
        childHarness.fake.beforePut = depthCheck;
        parentHarness.probe.getCacheKey(1L, false).releaseDeferredLock();
        assertEquals(0, parentRaw.getDepth());
        assertEquals(1, childHarness.fake.puts);
        assertEquals(1, parentHarness.fake.puts);
        assertSame(childEntity, childHarness.fake.value(2L));
        assertSame(parentEntity, parentHarness.fake.value(1L));
        }

    @Test
    void releaseSwallowsGridPutFailure()
        {
        Harness harness = harness(Sample.class);
        Sample entity = new Sample();
        harness.stub.seed(1L, entity);
        CacheKey locked = harness.probe.acquireLock(1L, false, false);
        assertLockedTarget(harness.probe, locked, 1L, entity, true);
        fire(harness, DescriptorEventManager.PostBuildEvent, entity, selection(1L));
        harness.fake.putFailure = new IllegalStateException("put");
        harness.fake.beforePut = () -> assertEquals(0, harness.stub.cacheKey(1L).getDepth());

        assertDoesNotThrow(locked::release);
        assertEquals(1, harness.fake.puts);
        assertSame(entity, harness.stub.object(1L));
        }

    @Test
    void fullEntityPublishesWhenFetchGroupManagerIsAbsent()
        {
        GuardDescriptor descriptor = new GuardDescriptor();
        descriptor.setJavaClass(Sample.class);
        Harness harness = harness(descriptor);
        Sample entity = new Sample();
        harness.stub.seed(1L, entity);
        fire(harness, DescriptorEventManager.PostBuildEvent, entity, selection(1L));

        releaseLocked(harness, 1L);

        assertFalse(descriptor.partialCalled);
        assertEquals(1, harness.fake.puts);
        assertSame(entity, harness.fake.value(1L));
        }

    @Test
    void partialPublishLeavesThePreviousGridValue()
        {
        PartialManager partial = new PartialManager();
        partial.partial = true;
        Harness blocked = harness(descriptorFor(Sample.class));
        blocked.descriptor.setFetchGroupManager(partial);
        blocked.fake.store(1L, "full");
        Sample entity = new Sample();
        blocked.stub.seed(1L, entity);
        fire(blocked, DescriptorEventManager.PostBuildEvent, entity, selection(1L));
        releaseLocked(blocked, 1L);
        assertTrue(partial.calls > 0);
        assertEquals(0, blocked.fake.puts);
        assertEquals("full", blocked.fake.value(1L));

        PartialManager complete = new PartialManager();
        complete.partial = false;
        Harness unmarked = harness(descriptorFor(Tracked.class));
        unmarked.descriptor.setFetchGroupManager(complete);
        unmarked.fake.store(2L, "full");
        Tracked tracker = new Tracked();
        unmarked.stub.seed(2L, tracker);
        ReadObjectQuery query = selection(2L);
        query.setFetchGroup(new FetchGroup("partial"));
        fire(unmarked, DescriptorEventManager.PostBuildEvent, tracker, query);
        releaseLocked(unmarked, 2L);
        assertTrue(complete.calls > 0);
        assertEquals(0, unmarked.fake.puts);
        assertEquals("full", unmarked.fake.value(2L));
        }

    @Test
    void cloneReturnsInterceptorWithoutAnotherListener()
        {
        Harness harness = harness(Sample.class);
        int before = listenerCount(harness.descriptor);

        Object cloned = harness.probe.clone();

        assertTrue(cloned instanceof CoherenceCacheInterceptor);
        CoherenceCacheInterceptor copy = (CoherenceCacheInterceptor) cloned;
        assertNotSame(harness.stub, copy.getTargetIdenttyMap());
        assertSame(harness.stub.lastClone, copy.getTargetIdenttyMap());
        assertEquals(before, listenerCount(harness.descriptor));
        assertEquals(1, before);
        }

    @Test
    void releaseRemovesListenerOnlyForCurrentMap()
        {
        Harness harness = harness(Sample.class);
        assertEquals(1, listenerCount(harness.descriptor));

        harness.probe.release();
        assertEquals(0, listenerCount(harness.descriptor));

        Probe second = new Probe(new Stub(harness.descriptor), harness.parent);
        assertEquals(1, listenerCount(harness.descriptor));
        Object cloned = second.clone();
        ((CoherenceCacheInterceptor) cloned).release();
        assertEquals(1, listenerCount(harness.descriptor));
        }

    @Test
    void gridGetFailureReturnsNull()
        {
        Probe probe = newProbe(Sample.class);
        fake(probe).getFailure = new IllegalStateException("serializer");

        assertDoesNotThrow(() -> assertNull(probe.getCacheKey(1L, false)));
        assertEquals(0, probe.stub.putCount);
        }

    @Test
    void gridPutFailureKeepsLocalEntity()
        {
        Probe probe = newProbe(Sample.class);
        Sample entity = new Sample();
        fake(probe).putFailure = new IllegalStateException("serializer");

        CacheKey key = assertDoesNotThrow(() -> probe.put(1L, entity, null, 1L));

        assertNotNull(key);
        assertSame(entity, probe.stub.object(1L));
        assertEquals(1, fake(probe).puts);
        assertFalse(fake(probe).has(1L));
        }

    @Test
    void clusterNotRunningSkipsObtainCache()
        {
        Probe probe = newProbe(Sample.class);
        probe.running = false;

        assertNull(probe.getCacheKey(1L, false));
        CacheKey lock = probe.acquireLock(1L, false, false);

        assertLockedTarget(probe, lock, 1L, null, true);
        assertFalse(probe.obtainCalled);
        lock.release();
        }

    @Test
    void lazyValueHolderRoundTripThrows()
            throws Exception
        {
        DatabaseSessionImpl session = newParent();
        ReadObjectQuery query = new ReadObjectQuery();
        assertSame(session, session.getRootSession(query));
        QueryBasedValueHolder holder =
                new QueryBasedValueHolder(query, new DatabaseRecord(), session);

        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        ObjectOutputStream out = new ObjectOutputStream(bytes);
        out.writeObject(holder);
        out.close();
        ObjectInputStream in = new ObjectInputStream(new ByteArrayInputStream(bytes.toByteArray()));
        QueryBasedValueHolder copy = (QueryBasedValueHolder) in.readObject();
        in.close();

        ValidationException thrown = assertThrows(ValidationException.class, copy::getValue);
        assertEquals(ValidationException.INSTANTIATING_VALUEHOLDER_WITH_NULL_SESSION, thrown.getErrorCode());
        }

    @Test
    void nullPrimaryKeyDoesNotCallGrid()
        {
        NullHostileStub stub = new NullHostileStub(descriptorFor(Sample.class));
        Probe probe = new Probe(stub, null);
        probe.cache = new FakeCache();

        assertDoesNotThrow(() ->
            {
            assertNull(probe.get(null));
            assertNull(probe.getCacheKey(null, false));
            assertFalse(probe.containsKey(null));
            assertNull(probe.put(null, new Sample(), null, 1L));
            assertNull(probe.remove((Object) null, null));
            assertNull(probe.acquireLock(null, false, false));
            assertNull(probe.acquireLockNoWait(null, false));
            assertNull(probe.acquireLockWithWait(null, false, 1));
            assertNull(probe.acquireDeferredLock(null, false));
            assertNull(probe.acquireReadLockOnCacheKey(null));
            assertNull(probe.acquireReadLockOnCacheKeyNoWait(null));
            });

        assertEquals(0, fake(probe).calls());
        assertFalse(probe.obtainCalled);
        assertEquals(0, stub.putCount);
        }

    @Test
    void nullDescriptorSkipsGrid()
        {
        Stub stub = new Stub(null);
        Probe probe = new Probe(stub, null);
        probe.cache = new FakeCache();

        assertNull(probe.getCacheKey(1L, false));
        CacheKey lock = probe.acquireLock(1L, false, false);

        assertNotNull(lock);
        assertFalse(probe.obtainCalled);
        }

    @Test
    void nullAndInvalidObjectAreNotWritten()
        {
        Probe probe = newProbe(Sample.class);
        FakeCache fake = fake(probe);

        probe.put(1L, InvalidObject.instance, null, 1L);
        probe.put(2L, null, null, 1L);

        assertEquals(0, fake.puts);
        assertSame(InvalidObject.instance, probe.stub.object(1L));
        assertTrue(probe.stub.contains(2L));
        assertNull(probe.stub.object(2L));
        }

    @Test
    void nearCacheUsesBackCacheOnly()
        {
        Probe probe = newProbe(Sample.class);
        Sample entity = new Sample();
        FakeCache back = new FakeCache();
        back.store(1L, entity);
        ObservedNear near = new ObservedNear(back);
        probe.cache = near;

        CacheKey key = probe.getCacheKey(1L, false);
        int reads = near.backCacheCalls;

        assertNotNull(key);
        assertSame(entity, key.getObject());
        assertEquals(1, back.gets);
        assertEquals(0, back.puts);
        assertTrue(reads >= 1);
        assertSame(entity, probe.stub.object(1L));

        probe.getCacheKey(2L, false);
        assertEquals(reads, near.backCacheCalls);
        assertEquals(2, back.gets);
        }

    @Test
    void removeFailureLeavesLocalEntryRemoved()
        {
        Probe probe = newProbe(Sample.class);
        Sample entity = new Sample();
        probe.stub.seed(1L, entity);
        FakeCache fake = fake(probe);
        fake.store(1L, entity);
        fake.removeFailure = new IllegalStateException("remove");

        assertDoesNotThrow(() -> probe.remove(1L, entity));

        assertFalse(probe.stub.contains(1L));
        assertTrue(fake.has(1L));
        assertEquals(1, fake.removes);
        }

    @Test
    void containsKeyDoesNotFillFromGrid()
        {
        Probe probe = newProbe(Sample.class);
        Sample local = new Sample();
        probe.stub.seed(1L, local);
        assertTrue(probe.containsKey(1L));
        assertEquals(0, fake(probe).calls());

        Sample remote = new Sample();
        fake(probe).store(2L, remote);
        assertTrue(probe.containsKey(2L));
        assertEquals(1, fake(probe).containsCalls);
        assertEquals(0, fake(probe).gets);
        assertEquals(0, probe.stub.putCount);
        assertNull(probe.stub.cacheKey(2L));
        }

    @Test
    void disabledOrIsolatedCacheSkipsGrid()
        {
        Harness disabled = harness(Sample.class);
        disabled.parent.setProperty(CoherenceCacheInterceptor.PROP_ENABLED, Boolean.FALSE);
        assertNull(disabled.probe.getCacheKey(1L, false));
        assertFalse(disabled.probe.obtainCalled);

        Probe isolated = newProbe(Sample.class);
        isolated.stub.descriptor.getCachePolicy().setCacheIsolation(CacheIsolationType.ISOLATED);
        assertNull(isolated.getCacheKey(1L, false));
        assertFalse(isolated.obtainCalled);
        }

    @Test
    void sessionPropertyReplacesCacheName()
        {
        Harness harness = harness(Sample.class);
        harness.parent.setProperty(
                CoherenceCacheInterceptor.PROP_CACHE_PREFIX + Sample.class.getName(), "custom-orders");

        assertNull(harness.probe.getCacheKey(1L, false));

        assertEquals("custom-orders", harness.probe.obtainedName);
        }

    @Test
    void nullObjectKeyIsALocalHit()
        {
        Probe probe = newProbe(Sample.class);
        probe.stub.seed(1L, null);

        CacheKey key = probe.getCacheKey(1L, false);

        assertNotNull(key);
        assertNull(key.getObject());
        assertSame(probe.stub.cacheKey(1L), ((CacheKeyInterceptor) key).getWrappedCacheKey());
        assertEquals(0, fake(probe).calls());
        }

    @Test
    void armDoesNotEnumerateKeysWhileWriteLockIsHeld()
        {
        DatabaseSessionImpl parent = newParent();
        UnitOfWorkImpl unitOfWork = new UnitOfWorkImpl(parent, ReferenceMode.HARD);
        ClassDescriptor descriptor = descriptorFor(Sample.class);
        KeysLockStub stub = new KeysLockStub(descriptor);
        Probe probe = new Probe(stub, parent);
        probe.cache = new FakeCache();
        ConcurrentMap<Class<?>, IdentityMap> maps = new ConcurrentHashMap<Class<?>, IdentityMap>();
        maps.put(Sample.class, probe);
        install(parent, maps);
        Sample entity = new Sample();
        stub.seed(1L, entity);
        CacheKey locked = probe.acquireLock(1L, false, false);
        Harness harness = new Harness();
        harness.parent = parent;
        harness.unitOfWork = unitOfWork;
        harness.descriptor = descriptor;
        harness.stub = stub;
        harness.probe = probe;
        harness.fake = fake(probe);
        harness.listener = listenerOf(descriptor);

        fire(harness, DescriptorEventManager.PostBuildEvent, entity, selection(1L));

        assertEquals(0, stub.keysCalls);
        assertTrue(CoherenceCacheEventListener.isPending(entity));
        locked.release();
        }

    @Test
    void firstReleaseWaitsUntilEveryWriteLockIsClear()
        {
        Harness harness = harness(Sample.class);
        Sample first = new Sample();
        Sample second = new Sample();
        harness.stub.seed(1L, first);
        harness.stub.seed(2L, second);
        CacheKey lock1 = harness.probe.acquireLock(1L, false, false);
        CacheKey lock2 = harness.probe.acquireLock(2L, false, false);
        fire(harness, DescriptorEventManager.PostBuildEvent, first, selection(1L));
        fire(harness, DescriptorEventManager.PostBuildEvent, second, selection(2L));
        harness.fake.beforePut = () ->
            {
            assertEquals(0, harness.stub.cacheKey(1L).getDepth());
            assertEquals(0, harness.stub.cacheKey(2L).getDepth());
            };

        lock1.release();

        assertEquals(0, harness.fake.puts);
        assertEquals(0, harness.stub.cacheKey(1L).getDepth());
        assertTrue(harness.stub.cacheKey(2L).getDepth() > 0);

        lock2.release();

        assertEquals(2, harness.fake.puts);
        assertEquals(0, harness.stub.cacheKey(2L).getDepth());
        }

    @Test
    void transitionToDeferredLockRegistersTheRawKey()
        {
        Probe probe = newProbe(Sample.class);
        Sample entity = new Sample();
        probe.stub.seed(1L, entity);
        CacheKey locked = probe.acquireLock(1L, false, false);
        CacheKey raw = ((CacheKeyInterceptor) locked).getWrappedCacheKey();

        locked.transitionToDeferredLock();

        DeferredLockManager manager = ConcurrencyManager.getDeferredLockManager(Thread.currentThread());
        assertNotNull(manager);
        boolean sawRaw = false;
        boolean sawWrapper = false;
        for (Object active : manager.getActiveLocks())
            {
            if (active == raw)
                {
                sawRaw = true;
                }
            if (active == locked)
                {
                sawWrapper = true;
                }
            }
        assertTrue(sawRaw);
        assertFalse(sawWrapper);
        locked.releaseDeferredLock();
        }

    @Test
    @Timeout(10)
    void outermostDeferredReleasePublishesChildWhenParentIsOnAnotherThread()
            throws Exception
        {
        DatabaseSessionImpl parent = newParent();
        UnitOfWorkImpl unitOfWork = new UnitOfWorkImpl(parent, ReferenceMode.HARD);
        ConcurrentMap<Class<?>, IdentityMap> maps = new ConcurrentHashMap<Class<?>, IdentityMap>();
        Harness parentHarness = attach(parent, unitOfWork, descriptorFor(ParentEntity.class), maps);
        Harness childHarness = attach(parent, unitOfWork, descriptorFor(ChildEntity.class), maps);
        ParentEntity parentEntity = new ParentEntity();
        ChildEntity childEntity = new ChildEntity();
        parentHarness.stub.seed(1L, parentEntity);
        childHarness.stub.seed(2L, childEntity);
        CacheKey parentRaw = parentHarness.stub.cacheKey(1L);
        CountDownLatch started = new CountDownLatch(1);
        CountDownLatch releaseParent = new CountDownLatch(1);
        Thread owner = new Thread(() ->
            {
            parentRaw.acquireDeferredLock();
            started.countDown();
            try
                {
                releaseParent.await();
                }
            catch (InterruptedException interrupted)
                {
                Thread.currentThread().interrupt();
                }
            parentRaw.releaseDeferredLock();
            });
        owner.start();
        assertTrue(started.await(5, TimeUnit.SECONDS));
        try
            {
            CacheKey childRaw = childHarness.stub.cacheKey(2L);
            childRaw.acquireDeferredLock();
            fire(childHarness, DescriptorEventManager.PostBuildEvent, childEntity, selection(2L));
            childHarness.fake.beforePut = () -> assertEquals(0, childRaw.getDepth());

            childHarness.probe.getCacheKey(2L, false).releaseDeferredLock();

            assertEquals(1, childHarness.fake.puts);
            assertSame(childEntity, childHarness.fake.value(2L));
            assertEquals(0, parentHarness.fake.puts);
            assertTrue(parentRaw.getDepth() > 0);
            assertFalse(CoherenceCacheEventListener.isPending(childEntity));
            }
        finally
            {
            releaseParent.countDown();
            owner.join(5000);
            }
        }

    @Test
    void lockMethodsFillAGridHit()
        {
        Probe probe = newProbe(Sample.class);
        FakeCache fake = fake(probe);
        Sample deferred = new Sample();
        Sample waiting = new Sample();
        Sample noWait = new Sample();
        Sample read = new Sample();
        Sample readNoWait = new Sample();
        fake.store(1L, deferred);
        fake.store(2L, waiting);
        fake.store(3L, noWait);
        fake.store(4L, read);
        fake.store(5L, readNoWait);

        CacheKey deferredLock = probe.acquireDeferredLock(1L, false);
        assertLockedTarget(probe, deferredLock, 1L, deferred, true);
        assertEquals(0, fake.puts);
        deferredLock.releaseDeferredLock();

        CacheKey waited = probe.acquireLockWithWait(2L, false, 1);
        assertLockedTarget(probe, waited, 2L, waiting, true);
        waited.release();

        CacheKey quick = probe.acquireLockNoWait(3L, false);
        assertLockedTarget(probe, quick, 3L, noWait, true);
        assertNotEquals(0L, ((CacheKeyInterceptor) quick).getWrappedCacheKey().getReadTime());
        quick.release();

        CacheKey readLock = probe.acquireReadLockOnCacheKey(4L);
        assertLockedTarget(probe, readLock, 4L, read, false);
        readLock.releaseReadLock();

        CacheKey readQuick = probe.acquireReadLockOnCacheKeyNoWait(5L);
        assertLockedTarget(probe, readQuick, 5L, readNoWait, false);
        assertEquals(0, fake.puts);
        assertEquals(0, probe.stub.putCount);
        readQuick.releaseReadLock();
        }

    @Test
    void noWaitLockDoesNotThrowWhenGridGetThrows()
        {
        Probe probe = newProbe(Sample.class);
        fake(probe).getFailure = new IllegalStateException("serializer");

        CacheKey write = assertDoesNotThrow(() -> probe.acquireLockNoWait(3L, false));
        CacheKey read = assertDoesNotThrow(() -> probe.acquireReadLockOnCacheKeyNoWait(4L));

        assertLockedTarget(probe, write, 3L, null, true);
        assertLockedTarget(probe, read, 4L, null, false);
        write.release();
        read.releaseReadLock();
        }

    @Test
    void noWaitLockDoesNotReplaceAnExistingKey()
        {
        Probe probe = newProbe(Sample.class);
        Sample builder = new Sample();
        probe.stub.seed(1L, builder);
        fake(probe).store(1L, new Sample());

        CacheKey lock = probe.acquireLockNoWait(1L, false);

        assertLockedTarget(probe, lock, 1L, builder, true);
        assertEquals(0, probe.stub.putCount);
        assertEquals(0, fake(probe).gets);
        lock.release();
        }

    @Test
    void postRefreshPublishesUnlessTheFetchGroupIsUnmarked()
        {
        Harness refreshed = harness(Sample.class);
        Sample entity = new Sample();
        refreshed.stub.seed(1L, entity);
        refreshed.fake.beforePut = () -> assertEquals(0, refreshed.stub.cacheKey(1L).getDepth());
        fire(refreshed, DescriptorEventManager.PostRefreshEvent, entity, selection(1L));
        assertEquals(0, refreshed.fake.puts);
        releaseLocked(refreshed, 1L);
        assertEquals(1, refreshed.fake.puts);
        assertSame(entity, refreshed.fake.value(1L));

        Harness unmarked = harness(Tracked.class);
        Tracked tracker = new Tracked();
        unmarked.stub.seed(2L, tracker);
        ReadObjectQuery query = selection(2L);
        query.setFetchGroup(new FetchGroup("partial"));
        fire(unmarked, DescriptorEventManager.PostRefreshEvent, tracker, query);
        releaseLocked(unmarked, 2L);
        assertEquals(0, unmarked.fake.puts);
        }

    @Test
    void invalidatedLocalKeyIsOmittedFromBulkLoad()
        {
        Probe probe = newProbe(Sample.class);
        Sample fresh = new Sample();
        Sample stale = new Sample();
        probe.stub.seed(1L, fresh, System.currentTimeMillis());
        probe.stub.seed(2L, stale, 1L);
        probe.stub.descriptor.setCacheInvalidationPolicy(new TimeToLiveCacheInvalidationPolicy(1000));
        fake(probe).store(1L, new Sample());
        fake(probe).store(2L, new Sample());

        Map<Object, Object> loaded = probe.getAllFromIdentityMapWithEntityPK(
                new Object[] {1L, 2L}, probe.stub.descriptor, null);

        assertSame(fresh, loaded.get(1L));
        assertFalse(loaded.containsKey(2L));
        assertEquals(0, fake(probe).getAllCalls);
        assertEquals(0, fake(probe).gets);
        }

    @Test
    void gridReadIsSkippedWhileThisThreadHoldsAWriteLock()
        {
        Probe probe = newProbe(Sample.class);
        Sample held = new Sample();
        probe.stub.seed(1L, held);
        fake(probe).store(2L, new Sample());
        CacheKey lock = probe.acquireLock(1L, false, false);

        assertNull(probe.getCacheKey(2L, false));

        assertEquals(0, fake(probe).gets);
        assertEquals(0, fake(probe).calls());
        lock.release();
        }

    @Test
    void wrongRuntimeClassIsNotInstalled()
        {
        Probe probe = newProbe(Sample.class);
        fake(probe).store(1L, "not-a-sample");

        assertNull(probe.getCacheKey(1L, false));

        assertEquals(1, fake(probe).gets);
        assertEquals(0, fake(probe).puts);
        assertEquals(0, probe.stub.putCount);
        assertNull(probe.stub.cacheKey(1L));
        }

    @Test
    void releaseFailureClearsPendingRecords()
        {
        Harness harness = harness(Sample.class);
        Sample entity = new Sample();
        ThrowingKey raw = new ThrowingKey(1L);
        raw.setObject(entity);
        harness.stub.insert(raw);
        fire(harness, DescriptorEventManager.PostBuildEvent, entity, selection(1L));
        assertTrue(CoherenceCacheEventListener.isPending(entity));
        raw.acquire();
        CacheKey wrapped = harness.probe.getCacheKey(1L, false);

        assertThrows(IllegalStateException.class, wrapped::release);

        assertFalse(CoherenceCacheEventListener.isPending(entity));
        }

    @Test
    void deferredReleaseWaitsForAnActiveWriteLockOnThisThread()
        {
        Harness harness = harness(Sample.class);
        Sample first = new Sample();
        Sample second = new Sample();
        harness.stub.seed(1L, first);
        harness.stub.seed(2L, second);
        CacheKey lock1 = harness.probe.acquireLock(1L, false, false);
        CacheKey lock2 = harness.probe.acquireDeferredLock(2L, false);
        fire(harness, DescriptorEventManager.PostBuildEvent, second, selection(2L));
        harness.fake.beforePut = () ->
            {
            assertEquals(0, harness.stub.cacheKey(1L).getDepth());
            assertEquals(0, harness.stub.cacheKey(2L).getDepth());
            };

        lock2.releaseDeferredLock();

        assertEquals(0, harness.fake.puts);
        assertTrue(CoherenceCacheEventListener.isPending(second));
        assertTrue(harness.stub.cacheKey(1L).getDepth() > 0);
        assertEquals(0, harness.stub.cacheKey(2L).getDepth());

        lock1.release();

        assertEquals(1, harness.fake.puts);
        assertSame(second, harness.fake.value(2L));
        assertEquals(0, harness.stub.cacheKey(1L).getDepth());
        assertEquals(0, harness.stub.cacheKey(2L).getDepth());
        assertFalse(CoherenceCacheEventListener.isPending(second));
        }

    @Test
    @Timeout(10)
    void noWaitFillKeepsAnInstanceSeededByAnotherThread()
            throws Exception
        {
        RaceStub stub = new RaceStub(descriptorFor(Sample.class));
        Probe probe = new Probe(stub, null);
        probe.cache = new FakeCache();
        Sample seeded = new Sample();
        Sample gridValue = new Sample();
        fake(probe).store(1L, gridValue);
        int putsBefore = stub.putCount;
        CountDownLatch done = new CountDownLatch(1);
        Object[] found = new Object[1];
        Throwable[] failure = new Throwable[1];
        Thread filler = new Thread(() ->
            {
            try
                {
                CacheKey key = probe.getCacheKey(1L, false);
                found[0] = key == null ? null : key.getObject();
                }
            catch (Throwable thrown)
                {
                failure[0] = thrown;
                }
            finally
                {
                done.countDown();
                }
            });
        CacheKey raw = null;
        filler.start();
        try
            {
            assertTrue(stub.entered.await(5, TimeUnit.SECONDS));
            stub.seed(1L, seeded);
            raw = stub.cacheKey(1L);
            raw.acquire();
            stub.release.countDown();
            assertTrue(done.await(5, TimeUnit.SECONDS));
            }
        finally
            {
            stub.release.countDown();
            if (raw != null && raw.getDepth() > 0
                    && raw.getActiveThread() == Thread.currentThread())
                {
                raw.release();
                }
            filler.join(5000);
            }
        assertNull(failure[0]);
        assertSame(seeded, found[0]);
        assertSame(seeded, stub.object(1L));
        assertNotSame(gridValue, stub.object(1L));
        assertEquals(putsBefore, stub.putCount);
        }

    @Test
    void disabledPropertyPerformsNoGridGetOnNoWaitLock()
        {
        Harness harness = harness(Sample.class);
        harness.parent.setProperty(CoherenceCacheInterceptor.PROP_ENABLED, "false");
        harness.fake.store(1L, new Sample());

        CacheKey lock = harness.probe.acquireLockNoWait(1L, false);

        assertLockedTarget(harness.probe, lock, 1L, null, true);
        assertEquals(0, harness.fake.gets);
        assertEquals(0, harness.fake.calls());
        assertFalse(harness.probe.obtainCalled);
        lock.release();
        }

    @Test
    void getAllSkipsGridWhileThisThreadHoldsAWriteLock()
        {
        Probe probe = newProbe(Sample.class);
        Sample held = new Sample();
        probe.stub.seed(1L, held);
        fake(probe).store(2L, new Sample());
        CacheKey lock = probe.acquireLock(1L, false, false);

        Map<Object, Object> loaded = probe.getAllFromIdentityMapWithEntityPK(
                new Object[] {1L, 2L}, probe.stub.descriptor, null);

        assertSame(held, loaded.get(1L));
        assertFalse(loaded.containsKey(2L));
        assertEquals(0, fake(probe).getAllCalls);
        assertEquals(0, fake(probe).gets);
        lock.release();
        }

    @Test
    void containsKeySkipsGridWhileThisThreadHoldsAWriteLock()
        {
        Probe probe = newProbe(Sample.class);
        Sample held = new Sample();
        probe.stub.seed(1L, held);
        fake(probe).store(2L, new Sample());
        CacheKey lock = probe.acquireLock(1L, false, false);

        assertFalse(probe.containsKey(2L));

        assertEquals(0, fake(probe).containsCalls);
        assertEquals(0, fake(probe).calls());
        lock.release();
        }

    @Test
    void postMergeExtractsPrimaryKeyWhenSelectionIdIsNull()
        {
        KeyDescriptor descriptor = new KeyDescriptor();
        DatabaseSessionImpl parent = newParent();
        UnitOfWorkImpl unitOfWork = new UnitOfWorkImpl(parent, ReferenceMode.HARD);
        KeysLockStub stub = new KeysLockStub(descriptor);
        Probe probe = new Probe(stub, parent);
        probe.cache = new FakeCache();
        ConcurrentMap<Class<?>, IdentityMap> maps = new ConcurrentHashMap<Class<?>, IdentityMap>();
        maps.put(WithId.class, probe);
        install(parent, maps);
        WithId entity = new WithId();
        entity.id = Long.valueOf(4L);
        stub.seed(entity.id, entity);
        Harness harness = new Harness();
        harness.parent = parent;
        harness.unitOfWork = unitOfWork;
        harness.descriptor = descriptor;
        harness.stub = stub;
        harness.probe = probe;
        harness.fake = fake(probe);
        harness.listener = listenerOf(descriptor);
        assertNotNull(harness.listener);
        ReadObjectQuery query = new ReadObjectQuery();
        assertNull(query.getSelectionId());
        harness.fake.beforePut = () -> assertEquals(0, stub.cacheKey(entity.id).getDepth());

        fire(harness, DescriptorEventManager.PostMergeEvent, entity, query);

        assertEquals(0, stub.keysCalls);
        assertTrue(CoherenceCacheEventListener.isPending(entity));
        assertEquals(0, harness.fake.puts);

        releaseLocked(harness, entity.id);

        assertEquals(0, stub.keysCalls);
        assertEquals(1, harness.fake.puts);
        assertSame(entity, harness.fake.value(entity.id));
        }

    @Test
    void obtainCacheReceivesTheDescriptorClassLoader()
        {
        Probe probe = newProbe(Sample.class);
        assertNull(probe.getCacheKey(1L, false));
        assertTrue(probe.obtainCalled);
        assertSame(Sample.class.getClassLoader(), probe.obtainedLoader);

        Probe bootstrap = newProbe(Integer.class);
        assertNull(bootstrap.getCacheKey(1L, false));
        assertTrue(bootstrap.obtainCalled);
        assertNull(Integer.class.getClassLoader());
        assertNull(bootstrap.obtainedLoader);
        }

    @Test
    void readNoWaitInsertsTheGridHitBeforeTakingTheReadLock()
        {
        OrphanReadStub stub = new OrphanReadStub(descriptorFor(Sample.class));
        Probe probe = new Probe(stub, null);
        probe.cache = new FakeCache();
        Sample entity = new Sample();
        fake(probe).store(1L, entity);

        CacheKey read = probe.acquireReadLockOnCacheKeyNoWait(1L);

        CacheKey stored = stub.cacheKey(1L);
        assertNotNull(stored);
        assertSame(entity, stored.getObject());
        assertSame(stored, ((CacheKeyInterceptor) read).getWrappedCacheKey());
        assertEquals(0, stored.getDepth());
        assertTrue(stored.getNumberOfReaders() > 0);
        assertEquals(1, fake(probe).gets);
        assertEquals(0, stub.putCount);

        CacheKey again = probe.getCacheKey(1L, false);

        assertSame(stored, ((CacheKeyInterceptor) again).getWrappedCacheKey());
        assertSame(entity, again.getObject());
        assertTrue(((CacheKeyInterceptor) again).getWrappedCacheKey().getNumberOfReaders() > 0);
        assertEquals(1, fake(probe).gets);
        read.releaseReadLock();
        }

    @Test
    void fillCallsUpdateAccessOnlyWhenItSetsTheObject()
        {
        AccessStub stub = new AccessStub(descriptorFor(Sample.class));
        Probe probe = new Probe(stub, null);
        probe.cache = new FakeCache();
        Sample entity = new Sample();
        fake(probe).store(1L, entity);

        CacheKey filled = probe.getCacheKey(1L, false);

        assertSame(entity, filled.getObject());
        assertEquals(1, stub.created.accessCalls);
        assertEquals(0, stub.created.getDepth());
        assertEquals(0, stub.putCount);

        AccessKey present = new AccessKey(2L);
        Sample already = new Sample();
        present.setObject(already);
        stub.insert(present);

        CacheKey lock = probe.acquireLockNoWait(2L, false);

        assertSame(already, lock.getObject());
        assertEquals(0, present.accessCalls);
        lock.release();

        Sample third = new Sample();
        fake(probe).store(3L, third);
        CacheKey write = probe.acquireLockNoWait(3L, false);
        AccessKey written = (AccessKey) ((CacheKeyInterceptor) write).getWrappedCacheKey();
        assertSame(third, written.getObject());
        assertEquals(1, written.accessCalls);
        write.release();
        }

    @Test
    @Timeout(10)
    void fillDoesNotReplaceASeededObjectWhenTheNoWaitLockIsAcquired()
            throws Exception
        {
        RaceStub stub = new RaceStub(descriptorFor(Sample.class));
        Probe probe = new Probe(stub, null);
        probe.cache = new FakeCache();
        Sample seeded = new Sample();
        Sample gridValue = new Sample();
        fake(probe).store(1L, gridValue);
        CountDownLatch done = new CountDownLatch(1);
        Throwable[] failure = new Throwable[1];
        Thread filler = new Thread(() ->
            {
            try
                {
                probe.getCacheKey(1L, false);
                }
            catch (Throwable thrown)
                {
                failure[0] = thrown;
                }
            finally
                {
                done.countDown();
                }
            });
        filler.start();
        assertTrue(stub.entered.await(5, TimeUnit.SECONDS));
        stub.seed(1L, seeded);
        CacheKey raw = stub.cacheKey(1L);
        raw.acquire();
        raw.release();
        assertEquals(0, raw.getDepth());
        stub.release.countDown();
        assertTrue(done.await(5, TimeUnit.SECONDS));
        filler.join(5000);
        assertNull(failure[0]);
        assertSame(seeded, stub.object(1L));
        assertNotSame(gridValue, stub.object(1L));
        assertEquals(0, stub.cacheKey(1L).getDepth());
        assertEquals(0, stub.putCount);
        }

    @Test
    void noWaitGridGetSeesAnUnlockedKey()
        {
        Probe probe = newProbe(Sample.class);
        Sample entity = new Sample();
        FakeCache fake = fake(probe);
        fake.store(3L, entity);
        fake.beforeGet = () ->
            {
            CacheKey key = probe.stub.cacheKey(3L);
            if (key != null && key.getDepth() > 0)
                {
                throw new IllegalStateException("grid get while cache key is locked");
                }
            };

        CacheKey lock = probe.acquireLockNoWait(3L, false);

        assertEquals(1, fake.gets);
        assertLockedTarget(probe, lock, 3L, entity, true);
        lock.release();
        }

    @Test
    void noWaitLockDoesNotInstallAWrongClass()
        {
        Probe probe = newProbe(Sample.class);
        fake(probe).store(1L, "not-a-sample");

        CacheKey lock = probe.acquireLockNoWait(1L, false);

        assertLockedTarget(probe, lock, 1L, null, true);
        assertEquals(0, fake(probe).puts);
        assertNull(probe.stub.object(1L));
        lock.release();
        }

    @Test
    void publishReadyPutsBackARecordThisThreadStillOwns()
        {
        Harness harness = harness(Sample.class);
        Sample owned = new Sample();
        harness.stub.seed(1L, owned);
        harness.stub.seed(2L, new Sample());
        CacheKey ownedRaw = harness.stub.cacheKey(1L);
        ownedRaw.acquire();
        CacheKey deferred = harness.probe.acquireDeferredLock(2L, false);
        fire(harness, DescriptorEventManager.PostBuildEvent, owned, selection(1L));
        try
            {
            deferred.releaseDeferredLock();

            assertEquals(0, harness.fake.puts);
            assertTrue(CoherenceCacheEventListener.isPending(owned));
            assertTrue(ownedRaw.getDepth() > 0);
            assertSame(Thread.currentThread(), ownedRaw.getActiveThread());
            assertFalse(HeldWriteLocks.holdsWriteLock());
            }
        finally
            {
            if (ownedRaw.getDepth() > 0
                    && ownedRaw.getActiveThread() == Thread.currentThread())
                {
                ownedRaw.release();
                }
            }
        }

    @Test
    @Timeout(10)
    void publishReadyDoesNotPutARecordAnotherThreadHolds()
            throws Exception
        {
        Harness harness = harness(Sample.class);
        Sample parent = new Sample();
        Sample child = new Sample();
        harness.stub.seed(1L, parent);
        harness.stub.seed(2L, child);
        CacheKey parentRaw = harness.stub.cacheKey(1L);
        CountDownLatch started = new CountDownLatch(1);
        CountDownLatch releaseParent = new CountDownLatch(1);
        Thread owner = new Thread(() ->
            {
            parentRaw.acquire();
            started.countDown();
            try
                {
                releaseParent.await();
                }
            catch (InterruptedException interrupted)
                {
                Thread.currentThread().interrupt();
                }
            if (parentRaw.getDepth() > 0)
                {
                parentRaw.release();
                }
            });
        owner.start();
        assertTrue(started.await(5, TimeUnit.SECONDS));
        try
            {
            fire(harness, DescriptorEventManager.PostBuildEvent, parent, selection(1L));
            fire(harness, DescriptorEventManager.PostBuildEvent, child, selection(2L));
            CacheKey deferred = harness.probe.acquireDeferredLock(2L, false);
            harness.fake.beforePut = () ->
                {
                assertEquals(0, harness.stub.cacheKey(2L).getDepth());
                assertTrue(parentRaw.getDepth() > 0);
                };

            deferred.releaseDeferredLock();

            assertEquals(1, harness.fake.puts);
            assertSame(child, harness.fake.value(2L));
            assertFalse(harness.fake.has(1L));
            assertFalse(CoherenceCacheEventListener.isPending(parent));
            assertTrue(parentRaw.getDepth() > 0);
            assertSame(owner, parentRaw.getActiveThread());
            assertFalse(HeldWriteLocks.holdsWriteLock());
            }
        finally
            {
            releaseParent.countDown();
            owner.join(5000);
            }
        }

    // ----- helpers --------------------------------------------------------

    private static Probe newProbe(Class<?> type)
        {
        Stub stub = new Stub(descriptorFor(type));
        Probe probe = new Probe(stub, null);
        probe.cache = new FakeCache();
        return probe;
        }

    private static FakeCache fake(Probe probe)
        {
        return (FakeCache) probe.cache;
        }

    private static ClassDescriptor descriptorFor(Class<?> type)
        {
        ClassDescriptor descriptor = new ClassDescriptor();
        descriptor.setJavaClass(type);
        return descriptor;
        }

    private static DatabaseSessionImpl newParent()
        {
        Project project = new Project();
        project.setLogin(new DatabaseLogin());
        return new DatabaseSessionImpl(project);
        }

    private static Harness harness(Class<?> type)
        {
        return harness(descriptorFor(type));
        }

    private static Harness harness(ClassDescriptor descriptor)
        {
        DatabaseSessionImpl parent = newParent();
        UnitOfWorkImpl unitOfWork = new UnitOfWorkImpl(parent, ReferenceMode.HARD);
        return attach(parent, unitOfWork, descriptor, new ConcurrentHashMap<Class<?>, IdentityMap>());
        }

    @SuppressWarnings("unchecked")
    private static Harness attach(DatabaseSessionImpl parent, UnitOfWorkImpl unitOfWork,
            ClassDescriptor descriptor, ConcurrentMap<Class<?>, IdentityMap> maps)
        {
        Stub stub = new Stub(descriptor);
        Probe probe = new Probe(stub, parent);
        probe.cache = new FakeCache();
        maps.put(descriptor.getJavaClass(), probe);
        parent.getIdentityMapAccessorInstance().getIdentityMapManager().setIdentityMaps(
                (ConcurrentMap) maps);
        Harness harness = new Harness();
        harness.parent = parent;
        harness.unitOfWork = unitOfWork;
        harness.descriptor = descriptor;
        harness.stub = stub;
        harness.probe = probe;
        harness.fake = (FakeCache) probe.cache;
        harness.listener = listenerOf(descriptor);
        assertNotNull(harness.listener);
        return harness;
        }

    private static void assertSharedMap(Harness harness)
        {
        IdentityMapAccessor parentAccessor = harness.parent.getIdentityMapAccessorInstance();
        assertSame(harness.probe, parentAccessor.getIdentityMap(harness.descriptor, true));
        IdentityMapAccessor unitAccessor = harness.unitOfWork.getIdentityMapAccessorInstance();
        IdentityMap unitMap = unitAccessor.getIdentityMap(harness.descriptor, true);
        assertFalse(unitMap instanceof CoherenceCacheInterceptor);
        }

    private static void fire(Harness harness, int code, Object entity, DatabaseQuery query)
        {
        DescriptorEvent event = new DescriptorEvent(entity);
        event.setEventCode(code);
        event.setSession(harness.unitOfWork);
        event.setDescriptor(harness.descriptor);
        if (query != null)
            {
            event.setQuery(query);
            }
        if (code == DescriptorEventManager.PostMergeEvent)
            {
            harness.listener.postMerge(event);
            }
        else if (code == DescriptorEventManager.PostRefreshEvent)
            {
            harness.listener.postRefresh(event);
            }
        else
            {
            harness.listener.postBuild(event);
            }
        }

    private static ReadObjectQuery selection(Object id)
        {
        ReadObjectQuery query = new ReadObjectQuery();
        query.setSelectionId(id);
        return query;
        }

    private static void assertLockedTarget(Probe probe, CacheKey returned, Object id, Object entity,
            boolean writeLock)
        {
        assertTrue(returned instanceof CacheKeyInterceptor);
        CacheKey raw = ((CacheKeyInterceptor) returned).getWrappedCacheKey();
        assertSame(probe.stub.cacheKey(id), raw);
        if (entity == null)
            {
            assertNull(returned.getObject());
            }
        else
            {
            assertSame(entity, returned.getObject());
            }
        if (writeLock)
            {
            assertTrue(raw.getDepth() > 0);
            }
        else
            {
            assertTrue(raw.getNumberOfReaders() > 0);
            }
        }

    @SuppressWarnings("unchecked")
    private static void install(DatabaseSessionImpl session, ConcurrentMap<Class<?>, IdentityMap> maps)
        {
        session.getIdentityMapAccessorInstance().getIdentityMapManager().setIdentityMaps((ConcurrentMap) maps);
        }

    private static void releaseLocked(Harness harness, Object id)
        {
        CacheKey raw = harness.stub.cacheKey(id);
        assertNotNull(raw);
        raw.acquire();
        CacheKey wrapped = harness.probe.getCacheKey(id, false);
        wrapped.release();
        }

    private static CoherenceCacheEventListener listenerOf(ClassDescriptor descriptor)
        {
        List<DescriptorEventListener> listeners = descriptor.getEventManager().getEventListeners();
        if (listeners == null)
            {
            return null;
            }
        for (int i = 0; i < listeners.size(); i++)
            {
            if (listeners.get(i) instanceof CoherenceCacheEventListener)
                {
                return (CoherenceCacheEventListener) listeners.get(i);
                }
            }
        return null;
        }

    private static int listenerCount(ClassDescriptor descriptor)
        {
        List<DescriptorEventListener> listeners = descriptor.getEventManager().getEventListeners();
        int count = 0;
        if (listeners == null)
            {
            return 0;
            }
        for (int i = 0; i < listeners.size(); i++)
            {
            if (listeners.get(i) instanceof CoherenceCacheEventListener)
                {
                count++;
                }
            }
        return count;
        }

    // ----- fakes ----------------------------------------------------------

    static final class Probe
            extends CoherenceCacheInterceptor
        {
        Probe(Stub stub, AbstractSession session)
            {
            super(stub, session);
            this.stub = stub;
            }

        @Override
        protected boolean clusterIsRunning()
            {
            if (clusterFailure != null)
                {
                throw clusterFailure;
                }
            return running;
            }

        @Override
        protected NamedCache<Object, Object> obtainCache(String name, ClassLoader loader)
            {
            obtainCalled = true;
            obtainedName = name;
            obtainedLoader = loader;
            return cache;
            }

        final Stub stub;

        boolean running = true;

        RuntimeException clusterFailure;

        boolean obtainCalled;

        String obtainedName;

        ClassLoader obtainedLoader;

        NamedCache<Object, Object> cache;
        }

    static final class Harness
        {
        DatabaseSessionImpl parent;

        UnitOfWorkImpl unitOfWork;

        ClassDescriptor descriptor;

        Stub stub;

        Probe probe;

        FakeCache fake;

        CoherenceCacheEventListener listener;
        }

    static final class FakeCache
            extends WrapperNamedCache<Object, Object>
        {
        FakeCache()
            {
            super("eclipselink-test");
            service = stubService();
            }

        @Override
        public CacheService getCacheService()
            {
            return service;
            }

        @Override
        public String getCacheName()
            {
            return "eclipselink-test";
            }

        void store(Object key, Object value)
            {
            values.put(key, value);
            }

        Object value(Object key)
            {
            return values.get(key);
            }

        boolean has(Object key)
            {
            return values.containsKey(key);
            }

        int calls()
            {
            return gets + puts + removes + getAllCalls + containsCalls
                    + keySetCalls + entrySetCalls + valuesCalls + sizeCalls;
            }

        @Override
        public Object get(Object key)
            {
            gets++;
            if (beforeGet != null)
                {
                beforeGet.run();
                }
            if (getFailure != null)
                {
                throw getFailure;
                }
            return values.get(key);
            }

        @Override
        public Object put(Object key, Object value)
            {
            puts++;
            if (beforePut != null)
                {
                beforePut.run();
                }
            if (putFailure != null)
                {
                throw putFailure;
                }
            return values.put(key, value);
            }

        @Override
        public Set<Object> keySet()
            {
            keySetCalls++;
            return values.keySet();
            }

        @Override
        public Set<Map.Entry<Object, Object>> entrySet()
            {
            entrySetCalls++;
            return values.entrySet();
            }

        @Override
        public Collection<Object> values()
            {
            valuesCalls++;
            return values.values();
            }

        @Override
        public int size()
            {
            sizeCalls++;
            return values.size();
            }

        @Override
        public Object remove(Object key)
            {
            removes++;
            if (removeFailure != null)
                {
                throw removeFailure;
                }
            return values.remove(key);
            }

        @Override
        public boolean containsKey(Object key)
            {
            containsCalls++;
            return values.containsKey(key);
            }

        @Override
        public Map<Object, Object> getAll(Collection<? extends Object> keys)
            {
            getAllCalls++;
            lastGetAll = new ArrayList<Object>(keys);
            if (getFailure != null)
                {
                throw getFailure;
                }
            Map<Object, Object> result = new HashMap<Object, Object>();
            for (Object key : keys)
                {
                if (values.containsKey(key))
                    {
                    result.put(key, values.get(key));
                    }
                }
            return result;
            }

        final Map<Object, Object> values = new HashMap<Object, Object>();

        Collection<?> lastGetAll;

        int gets;

        int puts;

        int removes;

        int getAllCalls;

        int containsCalls;

        int keySetCalls;

        int entrySetCalls;

        int valuesCalls;

        int sizeCalls;

        Runnable beforeGet;

        Runnable beforePut;

        RuntimeException getFailure;

        RuntimeException putFailure;

        RuntimeException removeFailure;

        private final CacheService service;

        private static CacheService stubService()
            {
            ClassLoader loader = CacheService.class.getClassLoader();
            ServiceInfo info = (ServiceInfo) Proxy.newProxyInstance(loader,
                    new Class[] {ServiceInfo.class},
                    (proxy, method, args) -> answer(proxy, method.getName(), method.getReturnType()));
            return (CacheService) Proxy.newProxyInstance(loader,
                    new Class[] {CacheService.class},
                    (proxy, method, args) ->
                        {
                        if ("getInfo".equals(method.getName()))
                            {
                            return info;
                            }
                        return answer(proxy, method.getName(), method.getReturnType());
                        });
            }

        private static Object answer(Object proxy, String name, Class<?> type)
            {
            if ("toString".equals(name))
                {
                return "stub-service";
                }
            if ("hashCode".equals(name))
                {
                return System.identityHashCode(proxy);
                }
            if ("equals".equals(name))
                {
                return false;
                }
            if ("getServiceName".equals(name))
                {
                return "EclipseLinkCache";
                }
            if (type == boolean.class)
                {
                return false;
                }
            if (type == int.class || type == short.class || type == byte.class)
                {
                return 0;
                }
            if (type == long.class)
                {
                return 0L;
                }
            if (type == float.class)
                {
                return 0f;
                }
            if (type == double.class)
                {
                return 0d;
                }
            if (type == char.class)
                {
                return '\0';
                }
            return null;
            }
        }

    static final class ObservedNear
            extends NearCache<Object, Object>
        {
        ObservedNear(NamedCache<Object, Object> back)
            {
            super(new HashMap<Object, Object>(), back);
            delegate = back;
            backCacheCalls = 0;
            }

        @Override
        public NamedCache<Object, Object> getBackCache()
            {
            backCacheCalls++;
            if (delegate != null)
                {
                return delegate;
                }
            return super.getBackCache();
            }

        int backCacheCalls;

        NamedCache<Object, Object> delegate;
        }

    static class Stub
            implements IdentityMap
        {
        Stub(ClassDescriptor descriptor)
            {
            this.descriptor = descriptor;
            }

        void seed(Object primaryKey, Object entity)
            {
            seed(primaryKey, entity, 0L);
            }

        void seed(Object primaryKey, Object entity, long readTime)
            {
            CacheKey key = new CacheKey(primaryKey);
            key.setObject(entity);
            key.setReadTime(readTime);
            entries.put(primaryKey, key);
            }

        void insert(CacheKey key)
            {
            entries.put(key.getKey(), key);
            }

        Collection<CacheKey> cachedKeys()
            {
            return entries.values();
            }

        CacheKey cacheKey(Object primaryKey)
            {
            return entries.get(primaryKey);
            }

        Object object(Object primaryKey)
            {
            CacheKey key = entries.get(primaryKey);
            return key == null ? null : key.getObject();
            }

        boolean contains(Object primaryKey)
            {
            return entries.containsKey(primaryKey);
            }

        private CacheKey ensure(Object primaryKey)
            {
            CacheKey key = entries.get(primaryKey);
            if (key == null)
                {
                key = new CacheKey(primaryKey);
                entries.put(primaryKey, key);
                }
            return key;
            }

        @Override
        public CacheKey acquireDeferredLock(Object primaryKey, boolean isCacheCheckComplete)
            {
            CacheKey key = ensure(primaryKey);
            key.acquireDeferredLock();
            return key;
            }

        @Override
        public CacheKey acquireLock(Object primaryKey, boolean forMerge, boolean isCacheCheckComplete)
            {
            CacheKey key = ensure(primaryKey);
            key.acquire();
            return key;
            }

        @Override
        public CacheKey acquireLockNoWait(Object primaryKey, boolean forMerge)
            {
            CacheKey key = ensure(primaryKey);
            return key.acquireNoWait() ? key : null;
            }

        @Override
        public CacheKey acquireLockWithWait(Object primaryKey, boolean forMerge, int wait)
            {
            return acquireLock(primaryKey, forMerge, false);
            }

        @Override
        public CacheKey acquireReadLockOnCacheKey(Object primaryKey)
            {
            CacheKey key = ensure(primaryKey);
            key.acquireReadLock();
            return key;
            }

        @Override
        public CacheKey acquireReadLockOnCacheKeyNoWait(Object primaryKey)
            {
            CacheKey key = ensure(primaryKey);
            return key.acquireReadLockNoWait() ? key : null;
            }

        @Override
        public Object clone()
            {
            Stub copy = new Stub(descriptor);
            copy.entries.putAll(entries);
            lastClone = copy;
            return copy;
            }

        @Override
        @SuppressWarnings("rawtypes")
        public void collectLocks(HashMap map)
            {
            }

        @Override
        public boolean containsKey(Object primaryKey)
            {
            return entries.containsKey(primaryKey);
            }

        @Override
        public Enumeration elements()
            {
            List<Object> objects = new ArrayList<Object>();
            for (CacheKey key : entries.values())
                {
                objects.add(key.getObject());
                }
            return Collections.enumeration(objects);
            }

        @Override
        public Object get(Object primaryKey)
            {
            return object(primaryKey);
            }

        @Override
        public Map<Object, Object> getAllFromIdentityMapWithEntityPK(Object[] primaryKeys,
                ClassDescriptor descriptor, AbstractSession session)
            {
            Map<Object, Object> result = new LinkedHashMap<Object, Object>();
            if (primaryKeys == null)
                {
                return result;
                }
            for (Object primaryKey : primaryKeys)
                {
                Object entity = object(primaryKey);
                if (entity != null)
                    {
                    result.put(primaryKey, entity);
                    }
                }
            return result;
            }

        @Override
        public Map<Object, CacheKey> getAllCacheKeysFromIdentityMapWithEntityPK(Object[] primaryKeys,
                ClassDescriptor descriptor, AbstractSession session)
            {
            Map<Object, CacheKey> result = new LinkedHashMap<Object, CacheKey>();
            if (primaryKeys == null)
                {
                return result;
                }
            for (Object primaryKey : primaryKeys)
                {
                CacheKey key = entries.get(primaryKey);
                if (key != null)
                    {
                    result.put(primaryKey, key);
                    }
                }
            return result;
            }

        @Override
        public CacheKey getCacheKey(Object primaryKey, boolean forLock)
            {
            return entries.get(primaryKey);
            }

        @Override
        public CacheKey getCacheKeyForLock(Object primaryKey)
            {
            return entries.get(primaryKey);
            }

        @Override
        public Class getDescriptorClass()
            {
            return descriptor == null ? null : descriptor.getJavaClass();
            }

        @Override
        public ClassDescriptor getDescriptor()
            {
            return descriptor;
            }

        @Override
        public int getMaxSize()
            {
            return maxSize;
            }

        @Override
        public int getSize()
            {
            return entries.size();
            }

        @Override
        public int getSize(Class type, boolean includeSubclasses)
            {
            return entries.size();
            }

        @Override
        public Object getWrapper(Object primaryKey)
            {
            return wrappers.get(primaryKey);
            }

        @Override
        public Object getWriteLockValue(Object primaryKey)
            {
            CacheKey key = entries.get(primaryKey);
            return key == null ? null : key.getWriteLockValue();
            }

        @Override
        public Enumeration<CacheKey> keys()
            {
            return Collections.enumeration(new ArrayList<CacheKey>(entries.values()));
            }

        @Override
        public Enumeration<CacheKey> cloneKeys()
            {
            return keys();
            }

        @Override
        public Enumeration<CacheKey> keys(boolean checkReadLocks)
            {
            return keys();
            }

        @Override
        public void lazyRelationshipLoaded(Object entity,
                org.eclipse.persistence.indirection.ValueHolderInterface valueHolder,
                org.eclipse.persistence.mappings.ForeignReferenceMapping mapping)
            {
            }

        @Override
        public CacheKey put(Object primaryKey, Object entity, Object writeLockValue, long readTime)
            {
            putCount++;
            lastReadTime = readTime;
            readTimes.add(Long.valueOf(readTime));
            CacheKey key = new CacheKey(primaryKey);
            key.setObject(entity);
            key.setWriteLockValue(writeLockValue);
            key.setReadTime(readTime);
            entries.put(primaryKey, key);
            return key;
            }

        @Override
        public void release()
            {
            entries.clear();
            }

        @Override
        public Object remove(Object primaryKey, Object entity)
            {
            CacheKey key = entries.remove(primaryKey);
            return key == null ? null : key.getObject();
            }

        @Override
        public Object remove(CacheKey cacheKey)
            {
            if (cacheKey == null)
                {
                return null;
                }
            return remove(cacheKey.getKey(), null);
            }

        @Override
        public void updateMaxSize(int size)
            {
            maxSize = size;
            }

        @Override
        public void setDescriptor(ClassDescriptor descriptor)
            {
            this.descriptor = descriptor;
            }

        @Override
        public void setWrapper(Object primaryKey, Object wrapper)
            {
            wrappers.put(primaryKey, wrapper);
            }

        @Override
        public void setWriteLockValue(Object primaryKey, Object writeLockValue)
            {
            CacheKey key = ensure(primaryKey);
            key.setWriteLockValue(writeLockValue);
            }

        @Override
        public String toString()
            {
            return "StubIdentityMap";
            }

        ClassDescriptor descriptor;

        int putCount;

        long lastReadTime;

        final List<Long> readTimes = new ArrayList<Long>();

        Stub lastClone;

        private int maxSize = 100;

        private final Map<Object, CacheKey> entries = new LinkedHashMap<Object, CacheKey>();

        private final Map<Object, Object> wrappers = new HashMap<Object, Object>();
        }

    static final class GuardDescriptor
            extends ClassDescriptor
        {
        @Override
        public boolean hasFetchGroupManager()
            {
            return false;
            }

        @Override
        public FetchGroupManager getFetchGroupManager()
            {
            partialCalled = true;
            return super.getFetchGroupManager();
            }

        boolean partialCalled;
        }

    static final class PartialManager
            extends FetchGroupManager
        {
        @Override
        public boolean isPartialObject(Object object)
            {
            calls++;
            return partial;
            }

        boolean partial;

        int calls;
        }

    static final class Sample
        {
        }

    static final class WithId
        {
        Long id;
        }

    /**
     * Descriptor whose builder returns {@link WithId#id}. The protected
     * setter avoids {@code ClassDescriptor.initialize}.
     */
    static final class KeyDescriptor
            extends ClassDescriptor
        {
        KeyDescriptor()
            {
            setJavaClass(WithId.class);
            setObjectBuilder(new ObjectBuilder(this)
                {
                @Override
                public Object extractPrimaryKeyFromObject(Object domainObject, AbstractSession session)
                    {
                    if (domainObject instanceof WithId)
                        {
                        return ((WithId) domainObject).id;
                        }
                    return null;
                    }
                });
            }
        }

    static final class ParentEntity
        {
        }

    static final class ChildEntity
        {
        }

    static final class Tracked
            implements FetchGroupTracker
        {
        @Override
        public FetchGroup _persistence_getFetchGroup()
            {
            return fetchGroup;
            }

        @Override
        public void _persistence_setFetchGroup(FetchGroup group)
            {
            fetchGroup = group;
            }

        @Override
        public boolean _persistence_isAttributeFetched(String attribute)
            {
            return fetchGroup == null;
            }

        @Override
        public void _persistence_resetFetchGroup()
            {
            fetchGroup = null;
            }

        @Override
        public boolean _persistence_shouldRefreshFetchGroup()
            {
            return false;
            }

        @Override
        public void _persistence_setShouldRefreshFetchGroup(boolean refresh)
            {
            }

        @Override
        public Session _persistence_getSession()
            {
            return null;
            }

        @Override
        public void _persistence_setSession(Session session)
            {
            }

        private FetchGroup fetchGroup;
        }

    static final class KeysLockStub
            extends Stub
        {
        KeysLockStub(ClassDescriptor descriptor)
            {
            super(descriptor);
            }

        @Override
        public Enumeration<CacheKey> keys()
            {
            return keys(true);
            }

        @Override
        public Enumeration<CacheKey> keys(boolean checkReadLock)
            {
            keysCalls++;
            if (checkReadLock)
                {
                for (CacheKey key : new ArrayList<CacheKey>(cachedKeys()))
                    {
                    key.checkReadLock();
                    }
                }
            return Collections.enumeration(new ArrayList<CacheKey>(cachedKeys()));
            }

        int keysCalls;
        }

    /**
     * Holds {@code acquireLockNoWait} until the test seeds and locks the key.
     */
    static final class RaceStub
            extends Stub
        {
        RaceStub(ClassDescriptor descriptor)
            {
            super(descriptor);
            }

        @Override
        public CacheKey acquireLockNoWait(Object primaryKey, boolean forMerge)
            {
            entered.countDown();
            try
                {
                release.await(5, TimeUnit.SECONDS);
                }
            catch (InterruptedException interrupted)
                {
                Thread.currentThread().interrupt();
                }
            return super.acquireLockNoWait(primaryKey, forMerge);
            }

        final CountDownLatch entered = new CountDownLatch(1);

        final CountDownLatch release = new CountDownLatch(1);
        }

    /**
     * Read no-wait returns a new key and does not store it, matching
     * {@code AbstractIdentityMap} when {@code getCacheKey} is null.
     */
    static final class OrphanReadStub
            extends Stub
        {
        OrphanReadStub(ClassDescriptor descriptor)
            {
            super(descriptor);
            }

        @Override
        public CacheKey acquireReadLockOnCacheKeyNoWait(Object primaryKey)
            {
            CacheKey existing = getCacheKey(primaryKey, false);
            if (existing != null)
                {
                return super.acquireReadLockOnCacheKeyNoWait(primaryKey);
                }
            CacheKey orphan = new CacheKey(primaryKey);
            orphan.acquireReadLock();
            return orphan;
            }
        }

    static final class AccessKey
            extends CacheKey
        {
        AccessKey(Object primaryKey)
            {
            super(primaryKey);
            }

        @Override
        public void updateAccess()
            {
            accessCalls++;
            }

        int accessCalls;
        }

    /**
     * Installs an {@link AccessKey} so a fill can show {@code updateAccess}.
     */
    static final class AccessStub
            extends Stub
        {
        AccessStub(ClassDescriptor descriptor)
            {
            super(descriptor);
            }

        @Override
        public CacheKey acquireLockNoWait(Object primaryKey, boolean forMerge)
            {
            if (cacheKey(primaryKey) == null)
                {
                created = new AccessKey(primaryKey);
                insert(created);
                }
            return super.acquireLockNoWait(primaryKey, forMerge);
            }

        AccessKey created;
        }

    /**
     * Storage that rejects a null key the way {@code FullIdentityMap} does.
     */
    static final class NullHostileStub
            extends Stub
        {
        NullHostileStub(ClassDescriptor descriptor)
            {
            super(descriptor);
            }

        @Override
        public CacheKey getCacheKey(Object primaryKey, boolean forLock)
            {
            return map.get(primaryKey);
            }

        @Override
        public boolean containsKey(Object primaryKey)
            {
            return map.containsKey(primaryKey);
            }

        @Override
        public Object get(Object primaryKey)
            {
            CacheKey key = map.get(primaryKey);
            return key == null ? null : key.getObject();
            }

        @Override
        public CacheKey put(Object primaryKey, Object entity, Object writeLockValue, long readTime)
            {
            putCount++;
            CacheKey key = new CacheKey(primaryKey);
            key.setObject(entity);
            map.put(primaryKey, key);
            return key;
            }

        @Override
        public Object remove(Object primaryKey, Object entity)
            {
            CacheKey key = map.remove(primaryKey);
            return key == null ? null : key.getObject();
            }

        @Override
        public CacheKey acquireLock(Object primaryKey, boolean forMerge, boolean isCacheCheckComplete)
            {
            return map.get(primaryKey);
            }

        @Override
        public CacheKey acquireLockNoWait(Object primaryKey, boolean forMerge)
            {
            return map.get(primaryKey);
            }

        @Override
        public CacheKey acquireLockWithWait(Object primaryKey, boolean forMerge, int wait)
            {
            return map.get(primaryKey);
            }

        @Override
        public CacheKey acquireDeferredLock(Object primaryKey, boolean isCacheCheckComplete)
            {
            return map.get(primaryKey);
            }

        @Override
        public CacheKey acquireReadLockOnCacheKey(Object primaryKey)
            {
            return map.get(primaryKey);
            }

        @Override
        public CacheKey acquireReadLockOnCacheKeyNoWait(Object primaryKey)
            {
            return map.get(primaryKey);
            }

        private final ConcurrentHashMap<Object, CacheKey> map = new ConcurrentHashMap<Object, CacheKey>();
        }

    static final class ThrowingKey
            extends CacheKey
        {
        ThrowingKey(Object primaryKey)
            {
            super(primaryKey);
            }

        @Override
        public void release()
            {
            throw new IllegalStateException("release");
            }
        }
    }
