/*
 * Copyright (c) 2026, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */
package com.oracle.coherence.jpa.jpatest;

import com.oracle.coherence.jpa.JpaCacheLoader;
import com.oracle.coherence.jpa.JpaCacheStore;

import jakarta.persistence.Cache;
import jakarta.persistence.CacheRetrieveMode;
import jakarta.persistence.CacheStoreMode;
import jakarta.persistence.EntityManager;
import jakarta.persistence.EntityManagerFactory;
import jakarta.persistence.EntityTransaction;
import jakarta.persistence.Persistence;

import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;

import org.junit.Test;
import org.mockito.MockedStatic;

import static org.junit.Assert.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/**
 * Cache-store transaction boundaries and provider-cache isolation.
 */
@SuppressWarnings({"unchecked", "rawtypes"})
public class JpaCacheStoreCacheTest
    {
    @Test
    public void shouldBypassBothCacheModesForEveryFind()
        {
        Fixture f = new Fixture();
        when(f.em.find(eq(Object.class), any(), anyMap())).thenAnswer(call ->
            {
            Map hints = call.getArgument(2);
            assertEquals(CacheRetrieveMode.BYPASS, hints.get("jakarta.persistence.cache.retrieveMode"));
            assertEquals(CacheStoreMode.BYPASS, hints.get("jakarta.persistence.cache.storeMode"));
            return "row";
            });
        assertEquals("row", f.store.load(1));
        assertEquals(2, f.store.loadAll(Arrays.asList(1, 2)).size());
        f.store.erase(1);
        f.store.eraseAll(Arrays.asList(1, 2));
        verify(f.em, times(6)).find(eq(Object.class), any(), anyMap());
        verify(f.em, never()).find(any(Class.class), any());
        }

    @Test
    public void shouldEvictOnlyRequestedKeysAfterSuccessfulCommit()
        {
        for (int operation = 0; operation < 4; operation++)
            {
            Fixture f = new Fixture();
            AtomicBoolean committed = new AtomicBoolean();
            doAnswer(call -> { committed.set(true); return null; }).when(f.tx).commit();
            doAnswer(call -> { assertTrue(committed.get()); return null; })
                    .when(f.cache).evict(eq(Object.class), any());
            f.execute(operation);
            verify(f.cache).evict(Object.class, 1);
            if ((operation & 1) != 0)
                {
                verify(f.cache).evict(Object.class, 2);
                }
            verifyNoMoreInteractions(f.cache);
            verify(f.tx, never()).rollback();
            verify(f.em).close();
            }
        }

    @Test
    public void shouldNotEvictWhenCommitFails()
        {
        for (int operation = 0; operation < 4; operation++)
            {
            Fixture f = new Fixture();
            f.m_nOperation = operation;
            RuntimeException failure = new IllegalStateException("commit failed");
            doThrow(failure).when(f.tx).commit();
            when(f.tx.isActive()).thenReturn(true);
            assertSame(failure, assertThrows(RuntimeException.class, () -> f.execute(f.m_nOperation)));
            verify(f.tx).rollback();
            verifyNoInteractions(f.cache);
            verify(f.em).close();
            }
        }

    @Test
    public void shouldKeepCommittedOperationsSuccessfulWhenCacheEvictionFails()
        {
        for (int operation = 0; operation < 4; operation++)
            {
            Fixture f = new Fixture();
            doThrow(new IllegalStateException("cache unavailable")).when(f.cache).evict(Object.class, 1);
            f.execute(operation);
            verify(f.tx).commit();
            verify(f.tx, never()).rollback();
            if ((operation & 1) != 0)
                {
                verify(f.cache).evict(Object.class, 2);
                }
            verify(f.em).close();
            }
        }

    @Test
    public void shouldSupportProvidersWithoutASharedCache()
        {
        for (int operation = 0; operation < 4; operation++)
            {
            Fixture f = new Fixture();
            when(f.factory.getCache()).thenReturn(null);
            f.execute(operation);
            verify(f.tx).commit();
            verify(f.em).close();
            }
        }

    @Test
    public void shouldRequestNoSharedCacheOnlyWhenCreatingAFactory()
        {
        String unit = "cache-bypass-" + UUID.randomUUID();
        EntityManagerFactory factory = mock(EntityManagerFactory.class);
        try (MockedStatic<Persistence> persistence = mockStatic(Persistence.class))
            {
            persistence.when(() -> Persistence.createEntityManagerFactory(eq(unit), anyMap()))
                    .thenAnswer(call ->
                        {
                        Map properties = call.getArgument(1);
                        assertEquals("NONE", properties.get("jakarta.persistence.sharedCache.mode"));
                        assertEquals(1, properties.size());
                        return factory;
                        });
            new JpaCacheLoader<>("Entity", Object.class.getName(), unit);
            new JpaCacheLoader<>("Entity", Object.class.getName(), unit);
            persistence.verify(() -> Persistence.createEntityManagerFactory(eq(unit), anyMap()), times(1));
            persistence.verifyNoMoreInteractions();
            }
        finally
            {
            TestStore.forgetFactory(unit);
            }
        }

    private static class Fixture
        {
        Fixture()
            {
            when(factory.createEntityManager()).thenReturn(em);
            when(factory.getCache()).thenReturn(cache);
            when(em.getTransaction()).thenReturn(tx);
            store = new TestStore(factory);
            }

        void execute(int operation)
            {
            switch (operation)
                {
                case 0: store.store(1, "one"); break;
                case 1:
                    Map<Integer, Object> entries = new LinkedHashMap<>();
                    entries.put(1, "one");
                    entries.put(2, "two");
                    store.storeAll(entries);
                    break;
                case 2: store.erase(1); break;
                case 3: store.eraseAll(Arrays.asList(1, 2)); break;
                default: throw new AssertionError(operation);
                }
            }

        final EntityManagerFactory factory = mock(EntityManagerFactory.class);
        final EntityManager em = mock(EntityManager.class);
        final EntityTransaction tx = mock(EntityTransaction.class);
        final Cache cache = mock(Cache.class);
        final TestStore store;
        int m_nOperation;
        }

    private static class TestStore extends JpaCacheStore<Integer, Object>
        {
        TestStore(EntityManagerFactory factory)
            {
            super("Entity", Object.class.getName(), "fixture");
            m_emf = factory;
            m_sEntityClass = Object.class;
            }

        @Override
        protected void initialize(String entity, String type, String unit, ClassLoader loader)
            {
            // use a fixture factory without changing the shared factory registry
            }

        static void forgetFactory(String unit)
            {
            synchronized (s_mapFactories)
                {
                s_mapFactories.remove(unit);
                }
            }
        }
    }
