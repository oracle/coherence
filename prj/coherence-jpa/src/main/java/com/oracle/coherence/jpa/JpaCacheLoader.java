/*
 * Copyright (c) 2000, 2027, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */
package com.oracle.coherence.jpa;

import com.tangosol.net.cache.CacheLoader;

import com.tangosol.util.Base;

import jakarta.persistence.CacheRetrieveMode;
import jakarta.persistence.CacheStoreMode;
import jakarta.persistence.EntityManager;
import jakarta.persistence.EntityManagerFactory;
import jakarta.persistence.FlushModeType;
import jakarta.persistence.Persistence;
import jakarta.persistence.PersistenceUnitUtil;
import jakarta.persistence.TypedQuery;

import jakarta.persistence.criteria.CriteriaBuilder;
import jakarta.persistence.criteria.CriteriaQuery;
import jakarta.persistence.criteria.Path;
import jakarta.persistence.criteria.Predicate;
import jakarta.persistence.criteria.Root;

import jakarta.persistence.metamodel.Attribute;
import jakarta.persistence.metamodel.EmbeddableType;
import jakarta.persistence.metamodel.EntityType;
import jakarta.persistence.metamodel.SingularAttribute;

import java.lang.invoke.MethodType;

import java.lang.reflect.AccessibleObject;
import java.lang.reflect.Field;
import java.lang.reflect.Member;
import java.lang.reflect.Method;

import java.util.ArrayList;

import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * JPA implementation of the {@link CacheLoader} interface.
 * <p>
 * Use this class as a load-only implementation that uses any JPA
 * implementation to load entities from a data store. The entities must be
 * mapped to the data store and a JPA persistence unit configuration must
 * exist.
 * <p>
 * Use the {@link JpaCacheStore} class for a full load and store implementation.
 * <p>
 * {@link #loadAll} reads distinct ids in chunks of up to 1000. Single and
 * bulk loads bypass the provider shared cache. A factory created here
 * requests shared-cache mode {@code NONE}. An already open factory is
 * reused as-is.
 *
 * @author mlk 2007.04.20, jh 2007.05.18
 * @see JpaCacheStore
 */
public class JpaCacheLoader<K, V>
        extends Base
        implements CacheLoader<K, V>
    {
    // ----- constructors ---------------------------------------------------

    /**
     * Constructor which accepts an entity name, class name, and persistence
     * unit name.
     *
     * @param sEntityName      the JPA name of the entity
     * @param sEntityClassName the fully-qualified class name of the entity
     * @param sUnitName        the name of the persistence unit
     */
    public JpaCacheLoader(String sEntityName, String sEntityClassName, String sUnitName)
        {
        initialize(sEntityName, sEntityClassName, sUnitName, null);
        }

    /**
     * Constructor which accepts an entity name, class name, persistence unit
     * name, and classloader.
     *
     * @param sEntityName      the JPA name of the entity
     * @param sEntityClassName the fully-qualified class name of the entity
     * @param sUnitName        the name of the persistence unit
     * @param loader           the ClassLoader used to load the entity class
     */
    public JpaCacheLoader(String sEntityName, String sEntityClassName, String sUnitName, ClassLoader loader)
        {
        initialize(sEntityName, sEntityClassName, sUnitName, loader);
        }

    // ----- CacheLoader interface ------------------------------------------

    @SuppressWarnings({"unchecked"})
    @Override
    public V load(K oKey)
        {
        EntityManager em = getEntityManager();
        try
            {
            return findBypass(em, oKey);
            }
        finally
            {
            em.close();
            }
        }

    @Override
    public Map<K, V> loadAll(Collection<? extends K> colKeys)
        {
        Map<K, V> mapResult = new HashMap<>();
        Set<K>    setKeys   = new LinkedHashSet<>(colKeys);
        if (setKeys.isEmpty())
            {
            return mapResult;
            }

        EntityManager em = getEntityManager();
        try
            {
            if (setKeys.remove(null))
                {
                // Have the provider reject a null id before issuing any queries.
                findBypass(em, null);
                }

            if (setKeys.size() <= 1)
                {
                findEach(em, setKeys, mapResult);
                return mapResult;
                }

            List<K> batch = new ArrayList<>(Math.min(setKeys.size(), BATCH_SIZE));
            for (K key : setKeys)
                {
                batch.add(key);
                if (batch.size() == BATCH_SIZE)
                    {
                    mapResult.putAll(queryBypass(em, batch));
                    batch.clear();
                    }
                }
            if (!batch.isEmpty())
                {
                mapResult.putAll(queryBypass(em, batch));
                }
            return mapResult;
            }
        finally
            {
            em.close();
            }
        }

    /**
     * Read a chunk of distinct ids without consulting or populating the
     * provider shared cache. Resolve each row by id irrespective of row order.
     *
     * @param em         the entity manager for this call
     * @param keys       the ids in this chunk
     *
     * @return the matching rows indexed by the requested keys
     */
    @SuppressWarnings("unchecked")
    protected Map<K, V> queryBypass(EntityManager em, List<K> keys)
        {
        Class<V>         clz    = (Class<V>) m_sEntityClass;
        CriteriaBuilder  cb     = em.getCriteriaBuilder();
        CriteriaQuery<V> query  = cb.createQuery(clz);
        Root<V>          root   = query.from(clz);
        EntityType<V>    entity = root.getModel();
        Class<?>         idType = entity.getIdType() == null ? null : entity.getIdType().getJavaType();

        // Let find handle provider-specific coercions and invalid keys.
        if (idType != null && idType.isPrimitive())
            {
            idType = MethodType.methodType(idType).wrap().returnType();
            }

        Predicate predicate = idType != null && keys.stream().allMatch(idType::isInstance)
                ? matchIds(cb, root, keys, idType) : null;
        if (predicate == null)
            {
            Map<K, V> result = new HashMap<>();
            findEach(em, keys, result);
            return result;
            }

        TypedQuery<V> select = em.createQuery(query.select(root).where(predicate));
        select.setFlushMode(FlushModeType.COMMIT);
        BYPASS_HINTS.forEach(select::setHint);

        return rowsByRequestedKey(em, keys, select.getResultList());
        }

    // Keep the caller's keys, even when the provider constructs fresh ids.
    private Map<K, V> rowsByRequestedKey(EntityManager em, List<K> listKeys, List<V> listRows)
        {
        Map<Object, K> mapIndex = new HashMap<>();
        for (K oKey : listKeys)
            {
            mapIndex.putIfAbsent(oKey, oKey);
            }
        PersistenceUnitUtil util = em.getEntityManagerFactory().getPersistenceUnitUtil();
        Map<K, V> mapResult = new HashMap<>();
        for (V oValue : listRows)
            {
            Object id  = util.getIdentifier(oValue);
            K      oKey = mapIndex.get(id);
            if (oKey == null)
                {
                throw new IllegalStateException(
                        "The provider returned an id that was not requested");
                }
            mapResult.put(oKey, oValue);
            }
        return mapResult;
        }

    /**
     * Simple ids use IN. Match composite ids as complete tuples, never as
     * independent IN lists that would also match other combinations.
     */
    private Predicate matchIds(CriteriaBuilder cb, Root<V> root, List<K> keys, Class<?> idType)
        {
        EntityType<V>                         entity = root.getModel();
        Path<?>                               path   = root;
        Set<? extends SingularAttribute<?, ?>> parts;

        // EclipseLink may report false for an embedded id with multiple columns.
        List<? extends SingularAttribute<?, ?>> ids = entity.getSingularAttributes().stream()
                .filter(SingularAttribute::isId).toList();
        if (ids.size() == 1 && (entity.hasSingleIdAttribute() || ids.get(0).getType() instanceof EmbeddableType<?>))
            {
            SingularAttribute<?, ?> id = ids.get(0);
            path = root.get(id.getName());
            if (id.getPersistentAttributeType() == Attribute.PersistentAttributeType.BASIC)
                {
                return path.in(keys);
                }
            if (!(id.getType() instanceof EmbeddableType<?>))
                {
                return null;
                }
            parts = ((EmbeddableType<?>) id.getType()).getSingularAttributes();
            }
        else
            {
            parts = entity.getIdClassAttributes();
            }

        if (parts.isEmpty())
            {
            return null;
            }

        // An IdClass attribute describes the entity member, not the key
        // member. Resolve the corresponding field or property once per chunk.
        List<Predicate> alternatives = new ArrayList<>(keys.size());
        try
            {
            Map<Path<?>, AccessibleObject> readers = new LinkedHashMap<>();
            for (SingularAttribute<?, ?> part : parts)
                {
                if (part.getPersistentAttributeType() != Attribute.PersistentAttributeType.BASIC)
                    {
                    return null;
                    }
                AccessibleObject reader = keyReader(idType, part);
                if (reader == null || !reader.trySetAccessible())
                    {
                    return null;
                    }
                readers.put(path.get(part.getName()), reader);
                }

            for (K key : keys)
                {
                List<Predicate> terms = new ArrayList<>(readers.size());
                for (Map.Entry<Path<?>, AccessibleObject> entry : readers.entrySet())
                    {
                    AccessibleObject reader = entry.getValue();
                    Object value = reader instanceof Field
                            ? ((Field) reader).get(key) : ((Method) reader).invoke(key);
                    Path<?> column = entry.getKey();
                    terms.add(value == null ? column.isNull() : cb.equal(column, value));
                    }
                alternatives.add(cb.and(terms.toArray(new Predicate[0])));
                }
            }
        catch (ReflectiveOperationException | SecurityException e)
            {
            // Preserve provider support for ids that cannot be read here.
            return null;
            }
        return anyOf(cb, alternatives, 0, alternatives.size());
        }

    /**
     * Combine complete keys in a balanced tree. EclipseLink folds a single
     * varargs OR into a left-deep expression, which can exhaust the database
     * parser's stack for a full batch of composite keys.
     */
    private static Predicate anyOf(CriteriaBuilder cb, List<Predicate> predicates, int from, int to)
        {
        if (to - from <= 1)
            {
            return from == to ? cb.disjunction() : predicates.get(from);
            }

        int middle = (from + to) >>> 1;
        return cb.or(anyOf(cb, predicates, from, middle), anyOf(cb, predicates, middle, to));
        }

    private static AccessibleObject keyReader(Class<?> type, SingularAttribute<?, ?> part)
        {
        Member member = part.getJavaMember();
        for (Class<?> clz = type; clz != null; clz = clz.getSuperclass())
            {
            try
                {
                return member instanceof Method
                        ? clz.getDeclaredMethod(member.getName())
                        : clz.getDeclaredField(part.getName());
                }
            catch (NoSuchMethodException | NoSuchFieldException ignored)
                {
                // The member may be inherited.
                }
            }
        return null;
        }

    private void findEach(EntityManager em, Collection<K> keys, Map<K, V> mapResult)
        {
        for (K key : keys)
            {
            V value = findBypass(em, key);
            if (value != null)
                {
                mapResult.put(key, value);
                }
            }
        }


    // ----- helper methods -------------------------------------------------

    /**
     * Initialize this instance with the relevant metadata for the entity
     * being stored.
     *
     * @param sEntityName      the JPA name of the entity
     * @param sEntityClassName the fully-qualified class name of the entity
     * @param sUnitName        the name of the persistence unit
     * @param loader           the ClassLoader used to load the entity class
     */
    protected void initialize(String sEntityName, String sEntityClassName, String sUnitName, ClassLoader loader)
        {
        // non-null validity check
        if ((sEntityName == null) | (sEntityClassName == null) | (sUnitName == null))
            {
            throw new IllegalArgumentException("Entity name, fully-qualified entity"
                    + " class name, and persistence unit name must be specified");
            }
        this.m_sEntityName = sEntityName;

        // ensure that we have ClassLoader
        if (loader == null)
            {
            loader = getContextClassLoader();
            }

        try
            {
            this.m_sEntityClass = loader.loadClass(sEntityClassName);
            }
        catch (ClassNotFoundException e)
            {
            throw ensureRuntimeException(e, "Class " + sEntityClassName
                    + " could not be loaded");
            }

        // obtain the EntityManagerFactory
        synchronized (s_mapFactories)
            {
            m_emf = s_mapFactories.get(sUnitName);

            // if an EntityManagerFactory has not been created, do so and
            // store it for other instances to use
            if (m_emf == null)
                {
                Map<String, Object> mapProps = new HashMap<>();
                mapProps.put(SHARED_CACHE_MODE, "NONE");
                s_mapFactories.put(sUnitName,
                        m_emf = Persistence.createEntityManagerFactory(sUnitName, mapProps));
                }
            }
        }

    /**
     * Find one entity without reading or filling the provider shared cache.
     * Coherence is already the shared cache for this id.
     *
     * @param em    the entity manager for this call
     * @param oKey  the JPA primary key
     *
     * @return the database row, or null when it is absent
     */
    @SuppressWarnings("unchecked")
    protected V findBypass(EntityManager em, Object oKey)
        {
        return (V) em.find(m_sEntityClass, oKey, BYPASS_HINTS);
        }

    /**
     * Creates and returns an EntityManager. A new instance is created each
     * time this method is called.
     *
     * @return a new EntityManager to use for a subsequent operation
     */
    protected EntityManager getEntityManager()
        {
        return m_emf.createEntityManager();
        }

    // ----- constants ------------------------------------------------------

    /** Limit the number of expressions in an Oracle IN list. */
    private static final int BATCH_SIZE = 1000;

    /**
     * Map of all shared entity manager factories for all persistence units.
     */
    protected static final Map<String, EntityManagerFactory> s_mapFactories = new HashMap<>();

    /**
     * Standard hint map for {@link EntityManager#find(Class, Object, Map)}.
     * Retrieve mode prevents shared-cache reads; store mode prevents
     * populating the shared cache from the loaded row.
     */
    protected static final Map<String, Object> BYPASS_HINTS = bypassHints();

    /**
     * Property applied only when this class creates the factory. Providers
     * may reuse an already deployed persistence unit with its original settings.
     */
    protected static final String SHARED_CACHE_MODE = "jakarta.persistence.sharedCache.mode";

    // ----- data members ---------------------------------------------------

    /**
     * Name of the entity that this CacheLoader is managing.
     */
    protected String m_sEntityName;

    /**
     * The entity class that this CacheLoader is managing.
     */
    protected Class<?> m_sEntityClass;

    /**
     * The EntityManagerFactory from which EntityManager instances are obtained.
     */
    protected EntityManagerFactory m_emf;

    // ----- helpers --------------------------------------------------------

    /**
     * Build the unmodifiable find hint map.
     *
     * @return retrieve and store mode {@code BYPASS}
     */
    private static Map<String, Object> bypassHints()
        {
        Map<String, Object> mapHints = new HashMap<>();
        mapHints.put("jakarta.persistence.cache.retrieveMode", CacheRetrieveMode.BYPASS);
        mapHints.put("jakarta.persistence.cache.storeMode", CacheStoreMode.BYPASS);
        return Map.copyOf(mapHints);
        }
    }
