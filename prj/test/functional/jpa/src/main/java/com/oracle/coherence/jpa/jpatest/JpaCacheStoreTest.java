/*
 * Copyright (c) 2000, 2026, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */

package com.oracle.coherence.jpa.jpatest;

import com.oracle.coherence.jpa.JpaCacheLoader;
import com.oracle.coherence.jpa.JpaCacheStore;

import data.persistence.DomainClassPolicy;
import data.persistence.Person;

import org.junit.Before;
import org.junit.Test;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;

import java.util.Collection;
import java.util.HashSet;
import java.util.Map;

import jakarta.persistence.EntityManager;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

public class JpaCacheStoreTest
        extends AbstractPersistenceTest
    {
    // ----- test lifecycle -------------------------------------------------

    @Before
    public void setUp()
            throws Exception
        {
        super.setUp();
        m_loader = new JpaCacheLoader(ENTITY_PERSON, ENTITY_CLASS_NAME,
                PERSISTENCE_UNIT);
        m_store = new JpaCacheStore(ENTITY_PERSON, ENTITY_CLASS_NAME,
                PERSISTENCE_UNIT);
        }


    // ----- helper methods -------------------------------------------------

    protected void initDomainClassPolicy()
        {
        m_policy = new DomainClassPolicy.PersonClass();
        }

    /**
     * A JDBC write does not enter this persistence unit. {@code load} must
     * return that row, not the provider shared-cache copy.
     */
    @Test
    public void testLoadSeesJdbcUpdate()
            throws Exception
        {
        Object oPk = createPk(1);
        assertTrue(m_emf.getCache().contains(Person.class, oPk));

        updatePersonName(1, "Changed");

        assertTrue(m_emf.getCache().contains(Person.class, oPk));
        assertEquals("Changed", ((Person) getLoader().load(oPk)).getName());

        Collection col = new HashSet();
        col.add(oPk);
        Map map = getLoader().loadAll(col);
        Person person = (Person) map.get(oPk);
        assertNotNull(person);
        assertEquals("Changed", person.getName());
        }

    /**
     * {@code store} must drop the id from the provider cache, so a later
     * JDBC update is visible to {@code load}.
     */
    @Test
    public void testStoreThenJdbcUpdateIsVisible()
            throws Exception
        {
        Object oPk = createPk(4);
        getStore().store(oPk, newEntity(4, "John Smith"));
        assertFalse(m_emf.getCache().contains(Person.class, oPk));

        updatePersonName(4, "Changed");

        assertEquals("Changed", ((Person) getLoader().load(oPk)).getName());
        assertFalse(m_emf.getCache().contains(Person.class, oPk));
        }

    /**
     * An out-of-band delete leaves the shared-cache entry. {@code erase}
     * must evict that id even when {@code find} returns null.
     */
    @Test
    public void testEraseEvictsAfterJdbcDelete()
            throws Exception
        {
        Object oPk = createPk(1);
        assertTrue(m_emf.getCache().contains(Person.class, oPk));

        deletePerson(1);

        assertTrue(m_emf.getCache().contains(Person.class, oPk));
        getStore().erase(oPk);
        assertFalse(m_emf.getCache().contains(Person.class, oPk));
        assertNull(getLoader().load(oPk));
        }

    @Test
    public void testLoadAllSeesJdbcUpdateWithoutEvictingOtherKeys()
            throws Exception
        {
        Object key = createPk(1);
        Object other = createPk(2);
        assertTrue(m_emf.getCache().contains(Person.class, key));
        assertTrue(m_emf.getCache().contains(Person.class, other));
        updatePersonName(1, "Changed in bulk");
        assertTrue(m_emf.getCache().contains(Person.class, key));
        Map values = getLoader().loadAll(java.util.Arrays.asList(key));
        assertEquals("Changed in bulk", ((Person) values.get(key)).getName());
        assertTrue(m_emf.getCache().contains(Person.class, other));
        }

    /**
     * Two ids are one query. The JDBC name is returned, the neighbor is
     * left cached, and an unhinted find still sees the pre-update name.
     */
    @Test
    public void testLoadAllOfTwoKeysSeesJdbcUpdateWithoutRefreshingCache()
            throws Exception
        {
        Object key = createPk(1);
        Object other = createPk(2);
        assertTrue(m_emf.getCache().contains(Person.class, key));
        assertTrue(m_emf.getCache().contains(Person.class, other));
        updatePersonName(1, "Changed");
        assertTrue(m_emf.getCache().contains(Person.class, key));

        CountingLoader<Object, Object> loader = new CountingLoader<>(
                ENTITY_PERSON, ENTITY_CLASS_NAME, PERSISTENCE_UNIT);
        Map<Object, Object> values = loader.loadAll(java.util.Arrays.asList(key, other));
        assertEquals("Changed", ((Person) values.get(key)).getName());
        assertEquals("Joe Strummer", ((Person) values.get(other)).getName());
        assertEquals(0, loader.getFindCount());
        assertTrue(m_emf.getCache().contains(Person.class, key));
        assertTrue(m_emf.getCache().contains(Person.class, other));

        EntityManager em = m_emf.createEntityManager();
        try
            {
            assertEquals("John Wayne", em.find(Person.class, key).getName());
            }
        finally
            {
            em.close();
            }
        }

    /**
     * {@code store} evicts the new id. A later {@code loadAll} must not
     * put it back, and must not evict a seed.
     */
    @Test
    public void testLoadAllOfStoredIdDoesNotFillProviderCache()
            throws Exception
        {
        Object stored = createPk(4);
        Object seed = createPk(2);
        getStore().store(stored, newEntity(4, "John Smith"));
        assertFalse(m_emf.getCache().contains(Person.class, stored));
        assertTrue(m_emf.getCache().contains(Person.class, seed));

        Map values = getLoader().loadAll(java.util.Arrays.asList(stored, seed));
        assertEquals("John Smith", ((Person) values.get(stored)).getName());
        assertEquals("Joe Strummer", ((Person) values.get(seed)).getName());
        assertFalse(m_emf.getCache().contains(Person.class, stored));
        assertTrue(m_emf.getCache().contains(Person.class, seed));
        }

    /**
     * A key that is not the id fails with the same exception class as
     * {@code load}, and no map is returned.
     */
    @Test
    public void testLoadAllRejectsWrongKeyType()
        {
        Exception fromLoad = assertThrows(RuntimeException.class, () -> getLoader().load("nope"));
        Exception fromLoadAll = assertThrows(RuntimeException.class,
                () -> getLoader().loadAll(java.util.Arrays.asList("nope", createPk(2))));
        assertEquals(fromLoad.getClass(), fromLoadAll.getClass());
        }

    @Test
    public void testEraseAllEvictsMissingRowsWithoutEvictingOtherKeys()
            throws Exception
        {
        Object first = createPk(1);
        Object second = createPk(2);
        Object other = createPk(3);
        deletePerson(1);
        deletePerson(2);
        assertTrue(m_emf.getCache().contains(Person.class, first));
        assertTrue(m_emf.getCache().contains(Person.class, second));
        assertTrue(m_emf.getCache().contains(Person.class, other));
        getStore().eraseAll(java.util.Arrays.asList(first, second));
        assertFalse(m_emf.getCache().contains(Person.class, first));
        assertFalse(m_emf.getCache().contains(Person.class, second));
        assertTrue(m_emf.getCache().contains(Person.class, other));
        assertNull(getLoader().load(first));
        assertNull(getLoader().load(second));
        assertNotNull(getLoader().load(other));
        }

    /**
     * Update one {@code Person} row on the HSQL database named by
     * {@code persistence.xml}, without using this persistence unit.
     *
     * @param nId    primary key
     * @param sName  new name
     */
    protected void updatePersonName(int nId, String sName)
            throws Exception
        {
        Class.forName("org.hsqldb.jdbcDriver");
        try (Connection con = DriverManager.getConnection(
                "jdbc:hsqldb:mem:localdb", "sa", ""))
            {
            try (PreparedStatement stmt = con.prepareStatement(
                    "UPDATE Person SET m_sName = ? WHERE m_nId = ?"))
                {
                stmt.setString(1, sName);
                stmt.setInt(2, nId);
                assertEquals(1, stmt.executeUpdate());
                }
            }
        }

    /**
     * Delete one {@code Person} row on the HSQL database named by
     * {@code persistence.xml}, without using this persistence unit.
     *
     * @param nId  primary key
     */
    protected void deletePerson(int nId)
            throws Exception
        {
        Class.forName("org.hsqldb.jdbcDriver");
        try (Connection con = DriverManager.getConnection(
                "jdbc:hsqldb:mem:localdb", "sa", ""))
            {
            try (PreparedStatement stmt = con.prepareStatement(
                    "DELETE FROM Person WHERE m_nId = ?"))
                {
                stmt.setInt(1, nId);
                assertEquals(1, stmt.executeUpdate());
                }
            }
        }


    // ----- constants ------------------------------------------------------

    public static String ENTITY_CLASS_NAME = "data.persistence.Person";
    }