/*
 * Copyright (c) 2000, 2027, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */
package com.oracle.coherence.jpa.jpatest;

import com.oracle.coherence.jpa.JpaCacheLoader;

import com.tangosol.net.cache.CacheLoader;
import com.tangosol.net.cache.CacheStore;

import com.tangosol.util.Base;

import data.persistence.CompoundPerson1;
import data.persistence.CompoundPerson2;
import data.persistence.DomainClassPolicy;
import data.persistence.Person;
import data.persistence.PersonId;

import org.eclipse.persistence.internal.jpa.EntityManagerImpl;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;

import jakarta.persistence.EntityManager;
import jakarta.persistence.EntityManagerFactory;
import jakarta.persistence.Persistence;
import jakarta.persistence.Query;

import static org.junit.Assert.*;

/**
* Abstract class for persistent CacheStore unit tests. JPA is used to create
* the initial data set.
*/
public abstract class AbstractPersistenceTest
        extends Base
    {
    // ----- test lifecycle -------------------------------------------------

    @Before
    public void setUp()
            throws Exception
        {
        initDomainClassPolicy();

        // create and use JPA to persist a sufficient amount of entity data
        m_emf = Persistence.createEntityManagerFactory(PERSISTENCE_UNIT);
        EntityManager em = m_emf.createEntityManager();
        try
            {
            em.getTransaction().begin();
            em.persist(new Person(1, "John Wayne"));
            em.persist(new Person(2, "Joe Strummer"));
            em.persist(new Person(3, "Count Basie"));
            em.persist(new CompoundPerson1(1, "1", "John Wayne"));
            em.persist(new CompoundPerson1(2, "2", "Joe Strummer"));
            em.persist(new CompoundPerson1(3, "3", "Count Basie"));
            em.persist(new CompoundPerson2(1, "1", "John Wayne"));
            em.persist(new CompoundPerson2(2, "2", "Joe Strummer"));
            em.persist(new CompoundPerson2(3, "3", "Count Basie"));
            em.getTransaction().commit();
            }
        finally
            {
            em.close();
            }
        }

    @After
    public void tearDown()
            throws Exception
        {
        // use JPA to clean up the entity data
        EntityManager em = m_emf.createEntityManager();
        try
            {
            em.getTransaction().begin();
            Query q = em.createQuery("DELETE FROM Person p");
            q.executeUpdate();
            Query q2 = em.createQuery("DELETE FROM CompoundPerson1 p");
            q2.executeUpdate();
            Query q3 = em.createQuery("DELETE FROM CompoundPerson2 p");
            q3.executeUpdate();
            em.getTransaction().commit();
            }
        finally
            {
            // need to clear the object cache because of bug #6006423
            ((EntityManagerImpl) em).getServerSession()
                    .getIdentityMapAccessor()
                    .initializeIdentityMaps();

            em.close();
            m_emf.close();
            }
        }


    // ----- test methods ---------------------------------------------------

    @Test
    public void testLoadUnitTest()
            throws Exception
        {
        Base.out("testLoadUnitTest begin");

        Object oPk = createPk(3);
        Object o   = getLoader().load(oPk);
        assertNotNull("Result should be a single non-null entity", o);
        assertEquals( "Result should have a PK of 3", oPk, getPkFromEntity(o));

        Base.out("testLoadUnitTest done");
        }

    @Test
    public void testLoadAllUnitTest()
            throws Exception
        {
        Base.out("testLoadAllUnitTest begin");

        Object     oPk2 = createPk(2);
        Object     oPk3 = createPk(3);
        Collection col  = new HashSet();
        col.add(oPk2);
        col.add(oPk3);

        Class<?> entity = newEntity(0, "").getClass();
        if (oPk2 instanceof PersonId)
            {
            Object decoy = entity == CompoundPerson1.class
                    ? new CompoundPerson1(2, "other", "Decoy")
                    : new CompoundPerson2(2, "other", "Decoy");
            getStore().store(new PersonId(2, "other"), decoy);
            col.add(new PersonId(2, null));
            }
        CountingLoader loader = new CountingLoader(entity);
        Map map = loader.loadAll(col);
        assertEquals(oPk2, getPkFromEntity(map.get(oPk2)));
        assertEquals(oPk3, getPkFromEntity(map.get(oPk3)));
        assertEquals("per-key finds", 0, loader.finds);
        assertEquals("Wrong number of results returned", 2, map.size());

        Base.out("testLoadAllUnitTest done");
        }

    @Test
    public void testBulkMissAndCacheIsolation()
        {
        Object key = createPk(4);
        Object other = createPk(2);
        Object entity = newEntity(4, "John Smith");
        getStore().store(key, entity);
        Class<?> type = entity.getClass();
        assertAbsentFromProviderCache(key);
        assertTrue(m_emf.getCache().contains(type, other));
        CountingLoader loader = new CountingLoader(type);
        Map values = loader.loadAll(Arrays.asList(key, other, key, createPk(5)));
        assertEquals(2, values.size());
        assertEquals(key, getPkFromEntity(values.get(key)));
        assertEquals(other, getPkFromEntity(values.get(other)));
        assertEquals(0, loader.finds);
        assertAbsentFromProviderCache(key);
        assertTrue(m_emf.getCache().contains(type, other));
        }

    @Test
    public void testLoadAcrossChunkBoundary()
        {
        CountingLoader loader = new CountingLoader(newEntity(0, "").getClass());
        Collection<Object> keys = new ArrayList<>();
        keys.add(createPk(1));
        for (int i = 4; i < 1003; i++)
            {
            keys.add(createPk(i));
            }
        keys.add(createPk(2));
        Map values = loader.loadAll(keys);
        assertEquals(2, values.size());
        assertEquals(createPk(1), getPkFromEntity(values.get(createPk(1))));
        assertEquals(createPk(2), getPkFromEntity(values.get(createPk(2))));
        assertEquals(0, loader.finds);
        }

    @Test
    public void testInvalidBulkKey()
        {
        for (Object invalid : new Object[] {null, "invalid"})
            {
            RuntimeException expected = assertThrows(RuntimeException.class, () -> getLoader().load(invalid));
            assertThrows(expected.getClass(), () -> getLoader().loadAll(Arrays.asList(createPk(1), invalid)));
            }
        }

    @Test
    public void testStoreUnitTest()
            throws Exception
        {
        Base.out("testStoreUnitTest begin");

        Object oPk = createPk(4);
        Object o   = newEntity(4, "John Smith");

        getStore().store(oPk, o);
        assertNotNull("Should return Person instance", getLoader().load(oPk));
        assertAbsentFromProviderCache(oPk);

        Base.out("testStoreUnitTest done");
        }

    @Test
    public void testStoreAllUnitTest()
            throws Exception
        {
        Base.out("testStoreAllUnitTest begin");

        HashMap map  = new HashMap();
        Object  oPk4 = createPk(4);
        Object  oPk5 = createPk(5);
        Object  oPk6 = createPk(6);
        map.put(oPk4, newEntity(4, "John Smith"));
        map.put(oPk5, newEntity(5, "Jim Cassidy"));
        map.put(oPk6, newEntity(6, "Brian Dowd"));
        getStore().storeAll(map);

        Object o = getLoader().load(oPk4);
        assertNotNull("Should return Person instance", o);
        assertEquals("Result should have a PK of 4", oPk4, getPkFromEntity(o));

        o = getLoader().load(oPk5);
        assertNotNull("Should return Person instance", o);
        assertEquals("Result should have a PK of 5", oPk5, getPkFromEntity(o));

        o = getLoader().load(oPk6);
        assertNotNull("Should return Person instance", o);
        assertEquals("Result should have a PK of 6", oPk6, getPkFromEntity(o));
        assertAbsentFromProviderCache(oPk4);
        assertAbsentFromProviderCache(oPk5);
        assertAbsentFromProviderCache(oPk6);

        Base.out("testStoreAllUnitTest done");
        }

    @Test
    public void testEraseUnitTest()
            throws Exception
        {
        Base.out("testEraseUnitTest begin");

        Object oPk1 = createPk(1);
        Object oPk2 = createPk(2);
        Object oPk3 = createPk(3);
        getStore().erase(oPk3);

        assertNotNull("Should not have been deleted", getLoader().load(oPk1));
        assertNotNull("Should not have been deleted", getLoader().load(oPk2));
        assertNull("Should have been deleted", getLoader().load(oPk3));

        Base.out("testEraseUnitTest done");
        }

    @Test
    public void testEraseAllUnitTest()
            throws Exception
        {
        Base.out("testEraseAllUnitTest begin");

        Collection col  = new HashSet();
        Object     oPk1 = createPk(1);
        Object     oPk2 = createPk(2);
        Object     oPk3 = createPk(3);
        col.add(oPk1);
        col.add(oPk2);
        getStore().eraseAll(col);

        assertNull("Should have been deleted", getLoader().load(oPk1));
        assertNull("Should have been deleted", getLoader().load(oPk2));
        assertNotNull("Should not have been deleted", getLoader().load(oPk3));

        Base.out("testEraseAllUnitTest done");
        }


    protected static class CountingLoader extends JpaCacheLoader<Object, Object>
        {
        CountingLoader(Class<?> entity)
            {
            super(entity.getSimpleName(), entity.getName(), PERSISTENCE_UNIT);
            }

        @Override
        protected Object findBypass(EntityManager em, Object key)
            {
            ++finds;
            return super.findBypass(em, key);
            }

        int finds;
        }

    // ----- helper methods -------------------------------------------------

    protected abstract void initDomainClassPolicy();

    protected Object createPk(int nId)
        {
        return getDomainPolicy().createPk(nId);
        }

    protected Object getPkFromEntity(Object o)
        {
        return getDomainPolicy().getPkFromEntity(o);
        }

    protected Object newEntity(int nId, String sName)
        {
        return getDomainPolicy().newEntity(nId, sName);
        }

    /**
     * The provider shared cache must not keep an id that the cache store
     * just wrote. Coherence is the shared cache for that id.
     *
     * @param oKey  the JPA id passed to the cache store
     */
    protected void assertAbsentFromProviderCache(Object oKey)
        {
        jakarta.persistence.Cache cache = m_emf.getCache();
        assertNotNull("provider cache", cache);
        assertFalse("provider cache should not contain " + oKey,
                cache.contains(newEntity(0, "").getClass(), oKey));
        }


    // ------ accessors -----------------------------------------------------

    protected DomainClassPolicy getDomainPolicy()
        {
        return m_policy;
        }

    protected CacheLoader getLoader()
        {
        return m_loader;
        }

    protected CacheStore getStore()
        {
        return m_store;
        }


    // ----- constants ------------------------------------------------------

    /**
    * See persistence.xml.
    */
    public static String PERSISTENCE_UNIT           = "TestUnit";

    /**
    * Entity names.
    */
    public static String ENTITY_PERSON              = "Person";
    public static String ENTITY_PERSON_ID_CLASS     = "CompoundPerson1";
    public static String ENTITY_PERSION_ID_EMBEDDED = "CompoundPerson2";


    // ----- data members ---------------------------------------------------

    protected EntityManagerFactory m_emf;
    protected DomainClassPolicy    m_policy;
    protected CacheLoader m_loader;
    protected CacheStore  m_store;
    }