/*
 * Copyright (c) 2000, 2026, Oracle and/or its affiliates.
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
import jakarta.persistence.metamodel.Attribute.PersistentAttributeType;
import jakarta.persistence.metamodel.IdentifiableType;
import jakarta.persistence.metamodel.ManagedType;
import jakarta.persistence.metamodel.Metamodel;
import jakarta.persistence.metamodel.SingularAttribute;

import java.lang.reflect.Field;
import java.lang.reflect.InaccessibleObjectException;
import java.lang.reflect.Member;
import java.lang.reflect.Method;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;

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
 * Loads bypass the provider second-level cache. {@code loadAll} reads the
 * requested ids in chunks of 1000 and still bypasses that cache. A one-key
 * {@code loadAll} uses {@code find}. A factory created here requests
 * shared-cache mode {@code NONE}. An already open factory is reused as-is.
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

    /**
     * Load the requested ids. Missing keys are omitted. A null key fails
     * as {@code find} fails. Duplicate keys collapse to one entry.
     *
     * @param colKeys  the keys to load; this collection is not modified
     *
     * @return the entities that were found, keyed by the first equal key
     */
    @Override
    public Map<K, V> loadAll(Collection<? extends K> colKeys)
        {
        EntityManager em = getEntityManager();
        try
            {
            Map<K, V> mapResult = new HashMap<>();
            List<K>   listKeys  = distinctKeys(em, colKeys);
            if (listKeys.isEmpty())
                {
                return mapResult;
                }
            if (listKeys.size() == 1)
                {
                K oKey   = listKeys.get(0);
                V oValue = findBypass(em, oKey);
                if (oValue != null)
                    {
                    mapResult.put(oKey, oValue);
                    }
                return mapResult;
                }
            try
                {
                for (List<K> listChunk : chunks(listKeys, LOAD_CHUNK))
                    {
                    mapResult.putAll(queryBypass(em, listChunk));
                    }
                }
            catch (IdMembersInaccessible e)
                {
                // A later chunk must not mix query rows with finds.
                if (!mapResult.isEmpty())
                    {
                    throw e;
                    }
                log("Cannot read id member " + e.getMember().getName() + " on "
                        + m_sEntityClass.getName() + ": " + e.getCause());
                for (K oKey : listKeys)
                    {
                    V oValue = findBypass(em, oKey);
                    if (oValue != null)
                        {
                        mapResult.put(oKey, oValue);
                        }
                    }
                }
            return mapResult;
            }
        finally
            {
            em.close();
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
     * Load one chunk without reading or filling the provider shared cache.
     * The list is not modified.
     *
     * @param em        the entity manager for this call
     * @param listKeys  one or more distinct, non-null keys
     *
     * @return rows that exist, keyed by the caller's key instance
     */
    @SuppressWarnings("unchecked")
    protected Map<K, V> queryBypass(EntityManager em, List<K> listKeys)
        {
        IdentifiableType<?> identifiable = em.getMetamodel().entity(m_sEntityClass);
        // isId(), not getId(getIdType()): a primitive id's attribute type
        // and the boxed id type are not the same class.
        rejectWrongType(em, listKeys, identifiable.getIdType().getJavaType());

        CriteriaBuilder builder   = em.getCriteriaBuilder();
        CriteriaQuery<V> criteria = builder.createQuery((Class<V>) m_sEntityClass);
        Root<V> root              = criteria.from((Class<V>) m_sEntityClass);
        criteria.select(root);
        criteria.where(idPredicate(builder, root, em.getMetamodel(), identifiable, listKeys));

        TypedQuery<V> query = em.createQuery(criteria);
        for (Map.Entry<String, Object> entry : BYPASS_HINTS.entrySet())
            {
            query.setHint(entry.getKey(), entry.getValue());
            }
        query.setFlushMode(FlushModeType.COMMIT);
        return rowsByRequestedKey(em, listKeys, query.getResultList());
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

    /**
     * Map of all shared entity manager factories for all persistence units.
     */
    protected static final Map<String, EntityManagerFactory> s_mapFactories = new HashMap<>();

    /**
     * Maximum keys in one load query. Oracle rejects an {@code IN} list
     * longer than this ({@code ORA-01795}). Composite ids use the same cap.
     */
    protected static final int LOAD_CHUNK = 1000;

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

    /**
     * First instance of each non-null key, in iterator order. A null key
     * is passed to {@link #findBypass} and is not queried.
     *
     * @param em       the entity manager for this call
     * @param colKeys  the caller's keys; not modified
     *
     * @return distinct keys, possibly empty
     */
    private List<K> distinctKeys(EntityManager em, Collection<? extends K> colKeys)
        {
        List<K> listKeys = new ArrayList<>();
        HashSet<K> setSeen = new HashSet<>();
        for (K oKey : colKeys)
            {
            if (oKey == null)
                {
                findBypass(em, null);
                throw new IllegalStateException("find of a null key returned");
                }
            if (setSeen.add(oKey))
                {
                listKeys.add(oKey);
                }
            }
        return listKeys;
        }

    /**
     * Consecutive copies of at most {@code cChunk} keys. The input is not
     * sorted and is not modified.
     *
     * @param listKeys  distinct keys
     * @param cChunk    maximum keys in one copy
     *
     * @return non-empty chunks
     */
    private static <K> List<List<K>> chunks(List<K> listKeys, int cChunk)
        {
        List<List<K>> listChunks = new ArrayList<>();
        for (int i = 0; i < listKeys.size(); i += cChunk)
            {
            int nEnd = Math.min(i + cChunk, listKeys.size());
            listChunks.add(new ArrayList<>(listKeys.subList(i, nEnd)));
            }
        return listChunks;
        }

    /**
     * A key whose type is not the id fails the same way {@code find} fails.
     * A successful find of such a key is not queried.
     *
     * @param em        the entity manager for this call
     * @param listKeys  distinct non-null keys
     * @param clzKey    boxed id type from {@code getIdType()}
     */
    private void rejectWrongType(EntityManager em, List<K> listKeys, Class<?> clzKey)
        {
        for (K oKey : listKeys)
            {
            if (!clzKey.isInstance(oKey))
                {
                V oValue = findBypass(em, oKey);
                throw new IllegalStateException("find of key type " + oKey.getClass().getName()
                        + " returned " + (oValue == null ? "null" : oValue.getClass().getName()));
                }
            }
        }

    /**
     * Predicate for one chunk. A simple id is {@code IN}. An id class or an
     * embedded id is a disjunction of basic-attribute comparisons.
     * <p>
     * An embedded id is detected from {@code isId()} before
     * {@code hasSingleIdAttribute()}. EclipseLink 3.0.4 reports that flag
     * false when the embeddable type is also an id class in the same unit,
     * and {@code getIdClassAttributes()} then throws.
     */
    private Predicate idPredicate(CriteriaBuilder builder, Root<?> root, Metamodel metamodel,
            IdentifiableType<?> identifiable, List<K> listKeys)
        {
        SingularAttribute<?, ?> attrEmbedded = onlyEmbeddedId(identifiable);
        if (attrEmbedded != null)
            {
            return embeddedPredicate(builder, root, metamodel, attrEmbedded, listKeys);
            }
        if (identifiable.hasSingleIdAttribute())
            {
            SingularAttribute<?, ?> attrId = singleIdAttribute(identifiable);
            if (attrId.getPersistentAttributeType() != PersistentAttributeType.BASIC)
                {
                throw new IllegalArgumentException("Id attribute " + attrId.getName() + " is "
                        + attrId.getPersistentAttributeType());
                }
            return root.get(attrId.getName()).in(listKeys);
            }
        return idClassPredicate(builder, root, metamodel, identifiable, listKeys);
        }

    /**
     * The embedded id attribute, or null when the id is not embedded.
     * More than one {@code isId()} attribute alongside an embedded id is
     * not a shape this loader can query.
     */
    private static SingularAttribute<?, ?> onlyEmbeddedId(IdentifiableType<?> identifiable)
        {
        SingularAttribute<?, ?> attrEmbedded = null;
        int cId = 0;
        for (SingularAttribute<?, ?> attr : identifiable.getSingularAttributes())
            {
            if (!attr.isId())
                {
                continue;
                }
            cId++;
            if (attr.getPersistentAttributeType() == PersistentAttributeType.EMBEDDED)
                {
                attrEmbedded = attr;
                }
            }
        if (attrEmbedded == null)
            {
            return null;
            }
        if (cId != 1)
            {
            throw new IllegalArgumentException("Id attribute " + attrEmbedded.getName() + " is EMBEDDED");
            }
        return attrEmbedded;
        }

    /**
     * The one {@code isId()} attribute. Zero or more than one is a mapping
     * this loader will not guess.
     */
    private static SingularAttribute<?, ?> singleIdAttribute(IdentifiableType<?> identifiable)
        {
        SingularAttribute<?, ?> attrId = null;
        for (SingularAttribute<?, ?> attr : identifiable.getSingularAttributes())
            {
            if (!attr.isId())
                {
                continue;
                }
            if (attrId != null)
                {
                throw new IllegalArgumentException("More than one id attribute on "
                        + identifiable.getJavaType().getName());
                }
            attrId = attr;
            }
        if (attrId == null)
            {
            throw new IllegalArgumentException("No id attribute on "
                    + identifiable.getJavaType().getName());
            }
        return attrId;
        }

    /**
     * {@code OR} of per-key {@code AND}s on the id-class attributes.
     * Attribute names are sorted so the SQL parameter order is stable.
     */
    private Predicate idClassPredicate(CriteriaBuilder builder, Root<?> root, Metamodel metamodel,
            IdentifiableType<?> identifiable, List<K> listKeys)
        {
        List<SingularAttribute<?, ?>> listIds = new ArrayList<>(identifiable.getIdClassAttributes());
        listIds.sort(Comparator.comparing(Attribute::getName));
        if (listIds.isEmpty())
            {
            throw new IllegalArgumentException("No id class attributes on "
                    + identifiable.getJavaType().getName());
            }
        Class<?> clzId = identifiable.getIdType().getJavaType();
        List<Member> listMembers = new ArrayList<>();
        for (SingularAttribute<?, ?> attrId : listIds)
            {
            requireBasic(attrId);
            listMembers.add(memberOnIdClass(metamodel, clzId, attrId.getName()));
            }
        List<Predicate> listOr = new ArrayList<>();
        for (K oKey : listKeys)
            {
            List<Predicate> listAnd = new ArrayList<>();
            for (int i = 0; i < listIds.size(); i++)
                {
                SingularAttribute<?, ?> attrId = listIds.get(i);
                listAnd.add(comparePart(builder, root.get(attrId.getName()),
                        readMember(oKey, listMembers.get(i))));
                }
            listOr.add(andAll(builder, listAnd));
            }
        return orAll(builder, listOr);
        }

    /**
     * {@code OR} of per-key {@code AND}s on the embeddable's basic attributes.
     * The path is the embedded id, not an object comparison.
     */
    private Predicate embeddedPredicate(CriteriaBuilder builder, Root<?> root, Metamodel metamodel,
            SingularAttribute<?, ?> attrEmbedded, List<K> listKeys)
        {
        ManagedType<?> embeddable = metamodel.embeddable(attrEmbedded.getJavaType());
        List<SingularAttribute<?, ?>> listParts = new ArrayList<>();
        for (SingularAttribute<?, ?> part : embeddable.getSingularAttributes())
            {
            listParts.add(part);
            }
        listParts.sort(Comparator.comparing(Attribute::getName));
        if (listParts.isEmpty())
            {
            throw new IllegalArgumentException("No attributes on embedded id " + attrEmbedded.getName());
            }
        List<Member> listMembers = new ArrayList<>();
        for (SingularAttribute<?, ?> part : listParts)
            {
            requireBasic(part);
            Member member = part.getJavaMember();
            if (member == null)
                {
                throw new IllegalArgumentException("No member for id attribute " + part.getName());
                }
            listMembers.add(member);
            }
        List<Predicate> listOr = new ArrayList<>();
        for (K oKey : listKeys)
            {
            List<Predicate> listAnd = new ArrayList<>();
            for (int i = 0; i < listParts.size(); i++)
                {
                Path<?> path = root.get(attrEmbedded.getName()).get(listParts.get(i).getName());
                listAnd.add(comparePart(builder, path, readMember(oKey, listMembers.get(i))));
                }
            listOr.add(andAll(builder, listAnd));
            }
        return orAll(builder, listOr);
        }

    /**
     * An id part that is not basic would be dropped from the predicate and
     * could match the wrong rows.
     */
    private static void requireBasic(SingularAttribute<?, ?> attr)
        {
        if (attr.getPersistentAttributeType() != PersistentAttributeType.BASIC)
            {
            throw new IllegalArgumentException("Id attribute " + attr.getName()
                    + " is " + attr.getPersistentAttributeType());
            }
        }

    /**
     * Java member of one id-class part. A managed id class uses its
     * metamodel member. Otherwise the declared field of that name.
     */
    private static Member memberOnIdClass(Metamodel metamodel, Class<?> clzId, String sName)
        {
        Member member;
        try
            {
            member = metamodel.managedType(clzId).getSingularAttribute(sName).getJavaMember();
            }
        catch (IllegalArgumentException eNotManaged)
            {
            try
                {
                member = clzId.getDeclaredField(sName);
                }
            catch (NoSuchFieldException eNoField)
                {
                throw new IllegalArgumentException(
                        "No field " + sName + " on id class " + clzId.getName(), eNoField);
                }
            }
        if (member == null)
            {
            throw new IllegalArgumentException(
                    "No member " + sName + " on id class " + clzId.getName());
            }
        return member;
        }

    /**
     * {@code equal(null)} is not {@code IS NULL} on EclipseLink 3.0.4.
     */
    private static Predicate comparePart(CriteriaBuilder builder, Path<?> path, Object oPart)
        {
        if (oPart == null)
            {
            return builder.isNull(path);
            }
        return builder.equal(path, oPart);
        }

    /**
     * Read one id part. Only a module boundary falls back to {@code find}.
     * A missing member or an access failure fails the load.
     */
    private static Object readMember(Object oTarget, Member member)
        {
        try
            {
            if (member instanceof Method)
                {
                Method method = (Method) member;
                method.setAccessible(true);
                return method.invoke(oTarget);
                }
            Field field = (Field) member;
            field.setAccessible(true);
            return field.get(oTarget);
            }
        catch (InaccessibleObjectException | SecurityException e)
            {
            throw new IdMembersInaccessible(member, e);
            }
        catch (ReflectiveOperationException e)
            {
            throw new IllegalArgumentException("Cannot read " + member, e);
            }
        }

    private static Predicate andAll(CriteriaBuilder builder, List<Predicate> listAnd)
        {
        if (listAnd.size() == 1)
            {
            return listAnd.get(0);
            }
        return builder.and(listAnd.toArray(new Predicate[0]));
        }

    private static Predicate orAll(CriteriaBuilder builder, List<Predicate> listOr)
        {
        if (listOr.size() == 1)
            {
            return listOr.get(0);
            }
        return builder.or(listOr.toArray(new Predicate[0]));
        }

    /**
     * Put each row under the key the caller passed. An id that was not
     * requested means the predicate was wider than the chunk.
     */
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
                        "loadAll returned an id that was not requested: " + id);
                }
            mapResult.put(oKey, oValue);
            }
        return mapResult;
        }

    /**
     * {@code setAccessible} failed. {@code loadAll} may fall back to
     * {@code find} only when no chunk has been merged yet.
     */
    private static final class IdMembersInaccessible
            extends RuntimeException
        {
        private IdMembersInaccessible(Member member, RuntimeException cause)
            {
            super(cause);
            m_member = member;
            }

        private Member getMember()
            {
            return m_member;
            }

        private final Member m_member;
        }
    }
