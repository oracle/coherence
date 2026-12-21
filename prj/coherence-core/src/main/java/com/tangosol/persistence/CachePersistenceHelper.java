/*
 * Copyright (c) 2000, 2026, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */
package com.tangosol.persistence;

import com.oracle.coherence.common.base.Logger;

import com.oracle.coherence.persistence.FatalAccessException;
import com.oracle.coherence.persistence.PersistenceEnvironment;
import com.oracle.coherence.persistence.PersistenceException;
import com.oracle.coherence.persistence.PersistenceTools;
import com.oracle.coherence.persistence.PersistentStore;

import com.tangosol.coherence.config.builder.PersistenceEnvironmentParamBuilder;
import com.tangosol.coherence.config.scheme.AbstractServiceScheme;
import com.tangosol.coherence.config.scheme.ServiceScheme;

import com.tangosol.internal.net.cluster.ClusterDependencies;
import com.tangosol.internal.net.service.ServiceDependencies;
import com.tangosol.internal.net.service.grid.PartitionedServiceDependencies;
import com.tangosol.internal.net.service.grid.PersistenceDependencies;
import com.tangosol.io.SerializationRole;

import com.tangosol.io.ByteArrayReadBuffer;
import com.tangosol.io.ByteArrayWriteBuffer;
import com.tangosol.io.FileHelper;
import com.tangosol.io.MultiBufferReadBuffer;
import com.tangosol.io.ReadBuffer;
import com.tangosol.io.ReadBuffer.BufferInput;
import com.tangosol.io.Serializer;
import com.tangosol.io.WriteBuffer;
import com.tangosol.io.WriteBuffer.BufferOutput;

import com.tangosol.net.CacheFactory;
import com.tangosol.net.Cluster;
import com.tangosol.net.ConfigurableCacheFactory;
import com.tangosol.net.ExtensibleConfigurableCacheFactory;
import com.tangosol.net.Member;
import com.tangosol.net.PartitionedService;

import com.tangosol.net.internal.QuorumInfo;

import com.tangosol.net.management.Registry;

import com.tangosol.net.partition.PartitionSet;
import com.tangosol.net.partition.VersionAwareMapListener;

import com.tangosol.persistence.bdb.BerkeleyDBEnvironment;
import com.tangosol.persistence.bdb.BerkeleyDBManager;

import com.tangosol.util.Base;
import com.tangosol.util.Binary;
import com.tangosol.util.Converter;
import com.tangosol.util.ConverterCollections;
import com.tangosol.util.ExternalizableHelper;
import com.tangosol.util.Filter;
import com.tangosol.util.LongArray;
import com.tangosol.util.MapEvent;
import com.tangosol.util.NullImplementation;
import com.tangosol.util.SparseArray;

import com.sleepycat.bind.tuple.TupleInput;
import com.sleepycat.bind.tuple.TupleOutput;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileNotFoundException;
import java.io.FileOutputStream;
import java.io.FileReader;
import java.io.IOException;
import java.io.Reader;

import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.Set;

/**
 * Static helper methods used in the persistence of a partitioned cache.
 *
 * @author rhl 2012.08.15
 *
 * @apiNote this helper is intended for internal use only
 */
public class CachePersistenceHelper
    {

    // ----- exception helpers ----------------------------------------------

    /**
     * Return a PersistenceException with the given cause. If the specified
     * cause is an instance of PersistenceException, the given throwable will
     * be returned as is; otherwise, a new PersistenceException will be
     * allocated and returned.
     *
     * @param eCause an optional cause
     *
     * @return a PersistenceException with the given cause
     */
    public static PersistenceException ensurePersistenceException(Throwable eCause)
        {
        return ensurePersistenceException(eCause, null);
        }

    /**
     * Return a PersistenceException with the given cause and detail message.
     * If the specified cause is an instance of PersistenceException and the
     * detail message is null, the given throwable will be returned as is;
     * otherwise, a new PersistenceException will be allocated and returned.
     *
     * @param eCause   an optional cause
     * @param sMessage an optional detail message
     *
     * @return a PersistenceException with the given cause and detail message
     */
    public static PersistenceException ensurePersistenceException(Throwable eCause, String sMessage)
        {
        PersistenceException e;
        if (sMessage == null && eCause instanceof PersistenceException)
            {
            e = (PersistenceException) eCause;
            }
        else if (sMessage == null && eCause == null)
            {
            e = new PersistenceException();
            }
        else if (eCause == null)
            {
            e = new PersistenceException(sMessage);
            }
        else if (sMessage == null)
            {
            e = new PersistenceException(eCause);
            }
        else
            {
            e = new PersistenceException(sMessage, eCause);
            }

        return e;
        }

    // ----- cache metadata support -----------------------------------------

    /**
     * Seal the specified PersistentStore on behalf of the specified service,
     * indicating that it is fully initialized and eligible to be recovered
     * from this point forward.
     *
     * @param store    the persistent store to seal
     * @param service  the partitioned service
     * @param oToken   batch token to use for the seal operation, or null
     *
     * @throws PersistenceException if the persistent store operations fail
     */
    public static void seal(PersistentStore<ReadBuffer> store,
                            PartitionedService service, Object oToken)
        {
        if (!store.isOpen())
            {
            return;
            }

        store.ensureExtent(META_EXTENT);

        boolean fCommit = false;
        if (oToken == null)
            {
            oToken  = store.begin();
            fCommit = true;
            }

        Binary binPartsCount = PersistenceMetadataCodec.encodePartitionCount(service.getPartitionCount());

        // prior to 12.2.1.1.0 the version was serialized as a string;
        // need to maintain it for backward compatibility
        Binary binServiceVersion = PersistenceMetadataCodec.encodePersistenceVersion(PERSISTENCE_VERSION);

        store.store(META_EXTENT, BINARY_PARTITION_COUNT, binPartsCount, oToken);
        store.store(META_EXTENT, BINARY_PERSISTENCE_VERSION, binServiceVersion, oToken);
        store.store(META_EXTENT, BINARY_SEAL, BINARY_SEAL, oToken);

        if (fCommit)
            {
            store.commit(oToken);
            }
        }

    /**
     * Remove a seal from a PersistentStore in active recovery context.
     *
     * @param store  the {@link PersistentStore store} the seal should be
     *               removed from
     */
    public static void unsealForActiveRecovery(PersistentStore<ReadBuffer> store)
        {
        if (!store.isOpen())
            {
            return;
            }

        Object oToken = store.begin();

        store.erase(META_EXTENT, BINARY_PARTITION_COUNT, oToken);
        store.erase(META_EXTENT, BINARY_PERSISTENCE_VERSION, oToken);
        store.erase(META_EXTENT, BINARY_SEAL, oToken);

        store.commit(oToken);
        }

    /**
     * Remove a seal from a PersistentStore in sparse snapshot recovery context.
     * Empty stores are accepted only when the caller has already established
     * sparse snapshot context from the snapshot root.
     *
     * @param store            the {@link PersistentStore store} the seal should be
     *                         removed from
     * @param fSparseSnapshot  true iff the snapshot root has been identified as sparse
     */
    public static void unsealForSnapshotRecovery(PersistentStore<ReadBuffer> store, boolean fSparseSnapshot)
        {
        if (isEmptySparseSnapshotStore(store, fSparseSnapshot))
            {
            return;
            }

        unsealForActiveRecovery(store);
        }

    /**
     * Return true if the specified store has been sealed.
     *
     * @param store  the persistent store to check
     *
     * @return true if the specified store has been sealed
     */
    public static boolean isSealed(PersistentStore<ReadBuffer> store)
        {
        return store.load(META_EXTENT, BINARY_SEAL) != null;
        }

    /**
     * Write the current membership information in raw format to the "META" extent.
     *
     * @param store    the store to write into
     * @param binInfo  the Binary object to write to the "META" extent
     */
    public static void writeQuorumRaw(PersistentStore<ReadBuffer> store, Binary binInfo)
        {
        store.ensureExtent(META_EXTENT);

        store.store(META_EXTENT, BINARY_QUORUM, binInfo, /*oToken*/ null);
        }

    /**
     * Write the current membership information to the "META" extent.
     *
     * Note: this method also {@link #seal seals} the store.
     *
     * @param store    the store to write into
     * @param service  the service for which the information is stored
     *
     * @return the Binary object that was written to the "META" extent
     */
    public static Binary writeQuorum(PersistentStore<ReadBuffer> store, PartitionedService service)
        {
        QuorumInfo info    = new QuorumInfo(service);
        Binary     binInfo = ExternalizableHelper.toBinary(info, serializer());

        writeQuorumRaw(store, binInfo);

        seal(store, service, null);

        Logger.log(() ->
                   {
                   Set<Member>   setMember = info.getMembers();
                   StringBuilder sb        = new StringBuilder("Wrote current membership to META extent for service " +
                                                               service.getInfo().getServiceName() + " memberSet size=");
                   if (setMember == null)
                       {
                       sb.append("0");
                       }
                   else
                       {
                       sb = sb.append(info.getMembers().size());
                       sb.append(" members=[");

                       boolean fFirst = true;
                       for (Member member : info.getMembers())
                           {
                           if (fFirst)
                               {
                               fFirst = false;
                               }
                           else
                               {
                               sb.append(",");
                               }
                           sb.append(member.getId());
                           }
                       sb.append("]");
                       }
                   return sb.toString();
                   }, Logger.FINER);
        return binInfo;
        }

    /**
     * Read the membership information in Binary format from the "META" extent.
     *
     * @param store  the store to read from
     *
     * @return the membership information in a Binary format
     */
    public static Binary readQuorumRaw(PersistentStore<ReadBuffer> store)
        {
        store.ensureExtent(META_EXTENT);

        ReadBuffer bufMembers = store.load(META_EXTENT, BINARY_QUORUM);

        return bufMembers == null ? null : bufMembers.toBinary();
        }

    /**
     * Read the membership information from the "META" extent.
     *
     * @param store  the store to read from
     *
     * @return the membership information
     */
    public static QuorumInfo readQuorum(PersistentStore<ReadBuffer> store)
        {
        Binary binMembers = readQuorumRaw(store);

        if (binMembers == null)
            {
            return null;
            }

        return readQuorum(binMembers);
        }

    /**
     * Read the membership information from its encoded form.
     *
     * @param binMembers  the encoded membership information
     *
     * @return the membership information
     */
    public static QuorumInfo readQuorum(Binary binMembers)
        {
        try (SerializationRole.Scope ignored = SerializationRole.setAndClose(SerializationRole.PERSISTENCE))
            {
            return PersistenceMetadataCodec.decodeQuorum(binMembers, serializer());
            }
        }

    /**
     * Validate the specified store in active recovery context.
     *
     * @param store    the persistent store to validate
     * @param service  the partitioned service
     *
     * @throws PersistenceException if the persistent store operations fail
     */
    public static void validateForActiveRecovery(PersistentStore store, PartitionedService service)
        {
        if (!store.isOpen())
            {
            return;
            }

        StringBuilder sb = new StringBuilder();
        try
            {
            String sConjunction  = "";
            int    cParts        = getPartitionCount(store);
            int    cPartsService = service.getPartitionCount();

            if (cParts != cPartsService)
                {
                sb.append("partition-count mismatch ").append(cParts).append("(persisted)")
                  .append(" != ").append(cPartsService).append("(service)");

                sConjunction = " and ";
                }
            if (!isSealed(store))
                {
                sb.append(sConjunction).append("store has not been sealed");
                }
            }
        catch (RuntimeException e)
            {
            Throwable tCause = e instanceof PersistenceException
                    ? e.getCause() : e;

            if (tCause instanceof IllegalArgumentException)
                {
                // missing meta extent thus throw a FatalAccessException (deleting
                // the store) and avoid a service restart
                sb.append("missing internal extent");
                }
            else
                {
                throw e;
                }
            }

        if (sb.length() > 0)
            {
            throw ensurePersistenceException(new FatalAccessException(sb.toString()));
            }
        }

    /**
     * Validate the specified store in sparse snapshot recovery context. Empty
     * stores are accepted only when the caller has already established sparse
     * snapshot context from the snapshot root.
     *
     * @param store            the persistent store to validate
     * @param service          the partitioned service
     * @param fSparseSnapshot  true iff the snapshot root has been identified as sparse
     *
     * @throws PersistenceException if the persistent store operations fail
     */
    public static void validateForSnapshotRecovery(PersistentStore store, PartitionedService service, boolean fSparseSnapshot)
        {
        if (isEmptySparseSnapshotStore(store, fSparseSnapshot))
            {
            return;
            }

        validateForActiveRecovery(store, service);
        }

    /**
     * Persist the specified cache names in the persistent store.
     *
     * @param store     the persistent store to store the cache names to
     * @param laCaches  the LongArray of cache names, indexed by cache-id
     *
     * @throws PersistenceException if the persistent store operations fail
     */
    public static void storeCacheNames(PersistentStore store, LongArray laCaches)
        {
        if (!store.isOpen())
            {
            return;
            }

        int          cCaches = laCaches.getSize();
        WriteBuffer  buf     = new ByteArrayWriteBuffer(cCaches * 100);
        BufferOutput out     = buf.getBufferOutput();

        try
            {
            out.writeInt(cCaches);
            for (LongArray.Iterator iter = laCaches.iterator(); iter.hasNext(); )
                {
                String sCache   = (String) iter.next();
                long   lCacheId = iter.getIndex();

                out.writeLong(lCacheId);
                out.writeSafeUTF(sCache);
                }
            }
        catch (IOException e)
            {
            throw Base.ensureRuntimeException(e);
            }

        store.ensureExtent(META_EXTENT);
        store.store(META_EXTENT, BINARY_CACHES, buf.getReadBuffer(), /*oToken*/ null);
        }

    /**
     * Return the cache names in active recovery context.
     *
     * @param store  the persistent store to load the cache names from
     *
     * @return a LongArray of cache names, indexed by the cache-id
     *
     * @throws PersistenceException if the persistent store operations fail
     */
    public static LongArray<String> getCacheNamesForActiveRecovery(PersistentStore<ReadBuffer> store)
        {
        LongArray<String> laCaches = new SparseArray<>();
        if (!store.isOpen())
            {
            return laCaches;
            }

        ReadBuffer bufVal = store.load(META_EXTENT, BINARY_CACHES);

        if (bufVal != null)
            {
            try
                {
                BufferInput in = bufVal.getBufferInput();
                int         c  = in.readInt();

                for (int i = 0; i < c; i++)
                    {
                    long   lCacheId = in.readLong();
                    String sCache   = in.readSafeUTF();

                    laCaches.set(lCacheId, sCache);
                    }
                }
            catch (IOException e)
                {
                throw Base.ensureRuntimeException(e);
                }
            }

        return laCaches;
        }

    /**
     * Return the cache names in sparse snapshot recovery context. Empty stores
     * are accepted only when the caller has already established sparse snapshot
     * context from the snapshot root.
     *
     * @param store            the persistent store to load the cache names from
     * @param fSparseSnapshot  true iff the snapshot root has been identified as sparse
     *
     * @return a LongArray of cache names, indexed by the cache-id
     *
     * @throws PersistenceException if the persistent store operations fail
     */
    public static LongArray<String> getCacheNamesForSnapshotRecovery(PersistentStore<ReadBuffer> store,
            boolean fSparseSnapshot)
        {
        if (isEmptySparseSnapshotStore(store, fSparseSnapshot))
            {
            return new SparseArray<>();
            }

        return getCacheNamesForActiveRecovery(store);
        }

    /**
     * Return true iff the specified store is an empty store in an established
     * sparse snapshot context.
     *
     * @param store            the persistent store to inspect
     * @param fSparseSnapshot  true iff the snapshot root has been identified as sparse
     *
     * @return true iff the store is open, sparse snapshot context is established,
     *         and the store has no extents
     */
    private static boolean isEmptySparseSnapshotStore(PersistentStore store, boolean fSparseSnapshot)
        {
        return fSparseSnapshot && store.isOpen() && store.extents().length == 0;
        }

    /**
     * Return the partition count that has been stored in the specified store.
     *
     * @param store  the persistent store to load the partition count from
     *
     * @return the partition count or -1 if the specified store does not contain
     *         a partition count
     */
    public static int getPartitionCount(PersistentStore<ReadBuffer> store)
        {
        ReadBuffer bufPartsCount = store.load(META_EXTENT, BINARY_PARTITION_COUNT);
        if (bufPartsCount == null)
            {
            return -1;
            }
        return PersistenceMetadataCodec.decodePartitionCount(bufPartsCount);
        }

    /**
     * Return the service version that has been stored in the specified store.
     *
     * @param store  the persistent store to load the service version from
     *
     * @return the service version or <tt>"&lt;none&gt;</tt> if the specified
     *         store does not contain a service version
     *
     * @deprecated use {@link #getPersistenceVersion(PersistentStore)} instead
     */
    @Deprecated
    public static String getServiceVersion(PersistentStore<ReadBuffer> store)
        {
        int nVersion = getPersistenceVersion(store);
        return nVersion == 0 ? "<none>" : String.valueOf(nVersion);
        }

    /**
     * Return the persistence version the provided store was written with.
     *
     * @param store  the persistent store to load the persistence version from
     *
     * @return the persistence version or {@code 0} if the specified
     *         store does not contain a persistence version
     */
    public static int getPersistenceVersion(PersistentStore<ReadBuffer> store)
        {
        ReadBuffer bufVersion = store.load(META_EXTENT, BINARY_PERSISTENCE_VERSION);

        return bufVersion == null ? 0 : PersistenceMetadataCodec.decodePersistenceVersion(bufVersion);
        }

    /**
     * Return true iff the specified partition-id is to be used to persist
     * (meta-)data that is logically "global".
     * <p>
     * In an ideal implementation, these (meta)-data would belong to a separate
     * partitioning-scheme of a single partition (and many replicas), however
     * today we "fake it" by artificially assigning them to a single well-known
     * partition.
     *
     * @param nPartition  the partition-id
     *
     * @return true iff the specified partition is to be used to persist global
     *              meta-data
     */
    public static boolean isGlobalPartitioningSchemePID(int nPartition)
        {
        // arbitrarily use PID 0, with no replicas
        return nPartition == 0;
        }

    /**
     * Return a PartitionSet that contains partitions to be used to persist
     * (meta-)data that is logically "global".
     *
     * @param service  the service for which the global partitions are requested
     *
     * @return the PartitionSet containing {@link #isGlobalPartitioningSchemePID
     *         global partition ids}
     */
    public static PartitionSet getGlobalPartitions(PartitionedService service)
        {
        // arbitrarily use PID 0, with no replicas
        PartitionSet parts =  new PartitionSet(service.getPartitionCount());
        parts.add(0);
        return parts;
        }

    /**
     * Delete the provided extent from the specified {@link PersistentStore
     * store} and all associated extents (meta extents).
     *
     * @param store      the PersistenceStore
     * @param lExtentId  the extent id
     */
    public static void deleteExtents(PersistentStore store, long lExtentId)
        {
        if (store.isOpen())
            {
            long lDelExtentId = lExtentId;

            for (int i = 0; i <= RESERVED_META_EXTENTS; ++i)
                {
                store.deleteExtent(lDelExtentId);

                lDelExtentId = -lExtentId - i;
                }
            }
        }

    /**
     * Move the old extent to the new extent in the specified {@link PersistentStore
     * store} including all associated extents (meta extents).
     *
     * @param store         the PersistenceStore
     * @param lOldExtentId  the old extent id
     * @param lNewExtentId  the new extent id
     */
    public static void moveExtents(PersistentStore store, long lOldExtentId, long lNewExtentId)
        {
        long[] alSrcExtentIds  = new long[RESERVED_META_EXTENTS + 1];
        long[] alDestExtentIds = new long[RESERVED_META_EXTENTS + 1];
        int    cMove           = 0;

        long lSrcExtent  = lOldExtentId;
        long lDestExtent = lNewExtentId;

        for (int i = 0; i <= RESERVED_META_EXTENTS; ++i)
            {
            if (store.containsExtent(lSrcExtent))
                {
                alSrcExtentIds[cMove]  = lSrcExtent;
                alDestExtentIds[cMove] = lDestExtent;
                ++cMove;
                }

            lSrcExtent  = -lOldExtentId - i;
            lDestExtent = -lNewExtentId - i;
            }

        if (cMove == 0)
            {
            return;
            }

        if (cMove < alSrcExtentIds.length)
            {
            long[] alSrcMove  = new long[cMove];
            long[] alDestMove = new long[cMove];

            System.arraycopy(alSrcExtentIds, 0, alSrcMove, 0, cMove);
            System.arraycopy(alDestExtentIds, 0, alDestMove, 0, cMove);

            alSrcExtentIds  = alSrcMove;
            alDestExtentIds = alDestMove;
            }

        store.moveExtents(alSrcExtentIds, alDestExtentIds);
        }

    // ----- persistence metadata support -----------------------------------

    /**
     * Read persistence metadata from the specified directory.
     *
     * @param fileDir  the directory to read metadata from
     *
     * @return the metadata
     *
     * @throws IOException on error reading the metadata file
     */
    public static Properties readMetadata(File fileDir)
            throws IOException
        {
        File            fileMeta = new File(fileDir, META_FILENAME);
        FileInputStream in       = new FileInputStream(fileMeta);
        try
            {
            Properties prop = new Properties();
            prop.load(in);
            return prop;
            }
        finally
            {
            try
                {
                in.close();
                }
            catch (IOException e)
                {
                Logger.finer("Error in reading metadata file: " + fileMeta.getCanonicalPath(), e);
                }
            }
        }

    /**
     * Write persistence metadata to the specified directory.
     *
     * @param fileDir  the directory to write metadata to
     * @param prop     the metadata to write
     *
     * @throws IOException on error writing the metadata file
     */
    public static void writeMetadata(File fileDir, Properties prop)
            throws IOException
        {
        // validate that the metadata is complete
        if (!isMetadataComplete(prop))
            {
            throw new IllegalArgumentException("incomplete metadata");
            }

        File fileMeta = new File(fileDir, META_FILENAME);
        File fileTemp = File.createTempFile(META_FILENAME, ".tmp", fileDir);
        try
            {
            try (FileOutputStream out = new FileOutputStream(fileTemp))
                {
                prop.store(out, null);
                }
            try
                {
                Files.move(fileTemp.toPath(), fileMeta.toPath(),
                        StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
                }
            catch (AtomicMoveNotSupportedException e)
                {
                Files.move(fileTemp.toPath(), fileMeta.toPath(), StandardCopyOption.REPLACE_EXISTING);
                }
            }
        finally
            {
            fileTemp.delete();
            }
        }

    /**
     * Read persistence metadata from the specified directory if present.
     *
     * @param fileDir  the directory to read metadata from
     *
     * @return the metadata, or {@code null} if no metadata file exists
     *
     * @throws IOException on error reading the metadata file
     */
    public static Properties readMetadataIfPresent(File fileDir)
            throws IOException
        {
        File fileMeta = new File(fileDir, META_FILENAME);
        return fileMeta.isFile() ? readMetadata(fileDir) : null;
        }

    /**
     * Return {@code true} if the provided metadata marks the snapshot as sparse.
     *
     * @param prop  the metadata to inspect
     *
     * @return {@code true} if the snapshot is sparse
     */
    public static boolean isSnapshotSparse(Properties prop)
        {
        return prop != null && Boolean.parseBoolean(prop.getProperty(META_SPARSE_SNAPSHOT, "false"));
        }

    /**
     * Return {@code true} if the specified local snapshot is marked as sparse.
     *
     * @param env        the persistence environment
     * @param sSnapshot  the snapshot name
     *
     * @return {@code true} if the specified local snapshot is sparse
     */
    public static boolean isLocalSnapshotSparse(PersistenceEnvironment env, String sSnapshot)
        {
        env = SafePersistenceWrappers.unwrap(env);
        if (!(env instanceof AbstractPersistenceEnvironment))
            {
            return false;
            }

        File       fileSnapshot = new File(((AbstractPersistenceEnvironment) env).getPersistenceSnapshotDirectory(),
                FileHelper.toFilename(sSnapshot));
        Properties props;
        try
            {
            props = readMetadataIfPresent(fileSnapshot);
            }
        catch (IOException e)
            {
            throw ensurePersistenceException(e, "Unable to read metadata for snapshot " + sSnapshot);
            }

        return isSnapshotSparse(props);
        }

    /**
     * Copy the metadata file from one directory to another.
     *
     * @param fileDirFrom  the directory to copy from
     * @param fileDirTo    the directory to copy to
     *
     * @throws IOException on copying the metadata
     */
    public static void copyMetadata(File fileDirFrom, File fileDirTo)
            throws IOException
        {
        FileHelper.copyFile(new File(fileDirFrom, CachePersistenceHelper.META_FILENAME),
                            new File(fileDirTo, CachePersistenceHelper.META_FILENAME));
        }

    /**
     * Determine if the given metadata in the {@link Properties} is complete.
     *
     * @param prop  the metadata to analyze
     *
     * @return true if the given metadata is complete; false otherwise
     */
    public static boolean isMetadataComplete(Properties prop)
        {
        return prop != null                                                 &&
               !prop.getProperty(META_IMPL_VERSION,    "").trim().isEmpty() &&
               !prop.getProperty(META_STORAGE_FORMAT,  "").trim().isEmpty() &&
               !prop.getProperty(META_STORAGE_VERSION, "").trim().isEmpty();
        }

    /**
     * Determine if the given metadata in the {@link Properties} is compatible
     * with the metadata supplied.
     *
     * @param prop             the metadata to analyze
     * @param nImplVersion     the impl version to compare
     * @param sStorageFormat   the storage format to compare
     * @param nStorageVersion  the storage version to compare
     *
     * @return true if the given metadata is compatible; false otherwise
     */
    public static boolean isMetadataCompatible(Properties prop, int nImplVersion,
            String sStorageFormat, int nStorageVersion)
        {
        // parse implementation version
        int nImplVersionExpect;
        try
            {
            nImplVersionExpect = Integer.valueOf(prop.getProperty(META_IMPL_VERSION));
            }
        catch (RuntimeException e)
            {
            nImplVersionExpect = -1;
            }

        // parse storage format
        String sStorageFormatExpect = prop.getProperty(META_STORAGE_FORMAT);

        // parse storage version
        int nStorageVersionExpect;
        try
            {
            nStorageVersionExpect = Integer.valueOf(prop.getProperty(META_STORAGE_VERSION));
            }
            catch (RuntimeException e)
            {
            nStorageVersionExpect = -1;
            }

        return nImplVersionExpect    <= nImplVersion    &&
               nStorageVersionExpect == nStorageVersion &&
               sStorageFormatExpect.equals(sStorageFormat);
        }

    // ----- listener support -----------------------------------------------

    /**
     * Return the extent identifier that contains listener registration
     * information for the cache with the given identifier.
     *
     * @param lCacheId  the cacheId
     *
     * @return the listener extent identifier
     */
    protected static long getListenerExtentId(long lCacheId)
        {
        assert lCacheId > 0L;
        return -lCacheId;
        }

    /**
     * Create a key representing a cache listener registration.
     *
     * @param lMemberId  the unique service-identifier of the listening member
     * @param lCacheId   the cache-id
     * @param binKey     the key to listen to
     *
     * @return a ReadBuffer representing the listener registration
     */
    protected static ReadBuffer createListenerRegistrationKey(long lMemberId, long lCacheId, Binary binKey)
        {
        WriteBuffer buf = new ByteArrayWriteBuffer(17);
        try
            {
            BufferOutput out = buf.getBufferOutput();

            out.writeByte(KEY_TYPE_LISTENER);
            out.writeLong(lMemberId);
            out.writeLong(lCacheId);
            }
        catch (IOException e)
            {
            throw Base.ensureRuntimeException(e);
            }

        return new MultiBufferReadBuffer(new ReadBuffer[] { buf.getReadBuffer(), binKey });
        }

    /**
     * Store the listener registration in the specified persistent store.
     *
     * @param store        the PersistentStore to store the listener registration
     * @param lCacheId     the cache-id
     * @param binKey       the key to listen on
     * @param lListenerId  the unique service-identifier of the listening member
     * @param fLite        true iff the listener expects "lite" events
     * @param oToken       batch token to use for the store operation, or null
     *
     * @throws PersistenceException if the persistent store operations fail
     */
    public static void registerListener(PersistentStore<ReadBuffer> store, long lCacheId,
                                        Binary binKey, long lListenerId, boolean fLite, Object oToken)
        {
        ReadBuffer bufListenerKey = createListenerRegistrationKey(lListenerId, lCacheId, binKey);

        long lExtentId = getListenerExtentId(lCacheId);
        store.ensureExtent(lExtentId);
        store.store(lExtentId, bufListenerKey, fLite ? BINARY_TRUE : BINARY_FALSE, oToken);
        }

    /**
     * Clear the listener registration from the specified persistent store.
     *
     * @param store        the persistent store
     * @param lCacheId     the cache-id
     * @param binKey       the key
     * @param lListenerId  the unique service-identifier of the listening member
     * @param oToken       batch token to use for the store operation, or null
     *
     * @throws PersistenceException if the persistent store operations fail
     */
    public static void unregisterListener(PersistentStore<ReadBuffer> store, long lCacheId,
                                          Binary binKey, long lListenerId, Object oToken)
        {
        ReadBuffer bufListenerKey = createListenerRegistrationKey(lListenerId, lCacheId, binKey);

        long lExtentId = getListenerExtentId(lCacheId);
        store.ensureExtent(lExtentId);
        store.erase(lExtentId, bufListenerKey, oToken);
        }

    /**
     * Clear all listener registrations for the specified cache from the
     * specified persistent store.
     *
     * @param store     the persistent store
     * @param lCacheId  the cache-id
     *
     * @throws PersistenceException if the persistent store operations fail
     */
    public static void unregisterListeners(PersistentStore<ReadBuffer> store, long lCacheId)
        {
        store.deleteExtent(getListenerExtentId(lCacheId));
        }

    /**
     * Return a DefaultSerializer, regardless of what the calling service is using.
     */
    private static Serializer serializer()
        {
        return ExternalizableHelper.ensureSerializer(NullImplementation.getClassLoader());
        }

    // ----- lock support ---------------------------------------------------

    /**
     * Return the extent identifier that contains lock registration
     * information for the cache with the given identifier.
     *
     * @param lCacheId  the cacheId
     *
     * @return the lock extent identifier
     */
    protected static long getLockExtentId(long lCacheId)
        {
        assert lCacheId > 0L;
        return -lCacheId - 1L;
        }

    /**
     * Create a key representing a cache entry lock.
     *
     * @param lHolderId        the unique service-identifier of the listening member
     * @param lHolderThreadId  the thread-id of the lock holder
     * @param lCacheId         the cache-id
     * @param binKey           the locked key
     *
     * @return a ReadBuffer representing the cache entry lock
     */
    protected static ReadBuffer createLockRegistrationKey(long lHolderId, long lHolderThreadId, long lCacheId, Binary binKey)
        {
        WriteBuffer buf = new ByteArrayWriteBuffer(25);
        try
            {
            BufferOutput out = buf.getBufferOutput();

            out.writeByte(KEY_TYPE_LOCK);
            out.writeLong(lHolderId);
            out.writeLong(lHolderThreadId);
            out.writeLong(lCacheId);
            }
        catch (IOException e)
            {
            throw Base.ensureRuntimeException(e);
            }

        return new MultiBufferReadBuffer(new ReadBuffer[] { buf.getReadBuffer(), binKey });
        }

    /**
     * Store the cache entry lock in the specified persistent store.
     *
     * @param store            the PersistentStore to store the lock
     * @param lCacheId         the cache-id
     * @param binKey           the locked key
     * @param lHolderId        the unique service-identifier of the lock holder
     * @param lHolderThreadId  the thread-id of the lock holder
     * @param oToken           batch token to use for the store operation, or null
     *
     * @throws PersistenceException if the persistent store operations fail
     */
    public static void registerLock(PersistentStore<ReadBuffer> store, long lCacheId,
                                    Binary binKey, long lHolderId, long lHolderThreadId,
                                    Object oToken)
        {
        ReadBuffer bufHolderKey = createLockRegistrationKey(lHolderId, lHolderThreadId, lCacheId, binKey);

        long lExtentId = getLockExtentId(lCacheId);
        store.ensureExtent(lExtentId);
        store.store(lExtentId, bufHolderKey, BINARY_TRUE, oToken);
        }

    /**
     * Clear the cache entry lock from the specified persistent store.
     *
     * @param store            the persistent store
     * @param lCacheId         the cache-id
     * @param binKey           the key
     * @param lHolderId        the unique service-identifier of the lock holder
     * @param lHolderThreadId  the thread-id of the lock holder
     * @param oToken           batch token to use for the store operation, or null
     *
     * @throws PersistenceException if the persistent store operations fail
     */
    public static void unregisterLock(PersistentStore<ReadBuffer> store, long lCacheId,
                                      Binary binKey, long lHolderId, long lHolderThreadId,
                                      Object oToken)
        {
        ReadBuffer bufHolderKey = createLockRegistrationKey(lHolderId, lHolderThreadId, lCacheId, binKey);

        long lExtentId = getLockExtentId(lCacheId);
        store.ensureExtent(lExtentId);
        store.erase(lExtentId, bufHolderKey, oToken);
        }

    /**
     * Clear all cache entry locks for the specified cache from the specified
     * persistent store.
     *
     * @param store     the persistent store
     * @param lCacheId  the cache-id
     *
     * @throws PersistenceException if the persistent store operations fail
     */
    public static void unregisterLocks(PersistentStore<ReadBuffer> store, long lCacheId)
        {
        store.deleteExtent(getLockExtentId(lCacheId));
        }

    // ----- index support --------------------------------------------------

    /**
     * Return the extent identifier that contains index registration
     * information for the cache with the given identifier.
     *
     * @param lCacheId  the cacheId
     *
     * @return the index extent identifier
     */
    protected static long getIndexExtentId(long lCacheId)
        {
        assert lCacheId > 0L;
        return -lCacheId - 2;
        }

    /**
     * Create a key representing an index registration.
     *
     * @param lCacheId      the cache-id
     * @param binExtractor  the index extractor
     *
     * @return a ReadBuffer representing the index registration
     */
    protected static ReadBuffer createIndexRegistrationKey(long lCacheId, Binary binExtractor)
        {
        WriteBuffer buf = new ByteArrayWriteBuffer(9);
        try
            {
            BufferOutput out = buf.getBufferOutput();

            out.writeByte(KEY_TYPE_INDEX);
            out.writeLong(lCacheId);
            }
        catch (IOException e)
            {
            throw Base.ensureRuntimeException(e);
            }

        return new MultiBufferReadBuffer(new ReadBuffer[] { buf.getReadBuffer(), binExtractor });
        }

    /**
     * Store the index registration in the specified persistent store.
     *
     * @param store          the persistent store
     * @param lCacheId       the cache id
     * @param binExtractor   the index extractor
     * @param binComparator  the index comparator
     * @param oToken         batch token to use for the store operation, or null
     *
     * @throws PersistenceException if the persistent store operations fail
     */
    public static void registerIndex(PersistentStore<ReadBuffer> store, long lCacheId,
                                     Binary binExtractor, Binary binComparator,
                                     Object oToken)
        {
        if (!store.isOpen())
            {
            return;
            }

        ReadBuffer bufIndex = createIndexRegistrationKey(lCacheId, binExtractor);

        long lExtentId = getIndexExtentId(lCacheId);
        store.ensureExtent(lExtentId);
        store.store(lExtentId, bufIndex, binComparator, oToken);
        }

    /**
     * Clear the index registration from the specified persistent store.
     *
     * @param store          the persistent store
     * @param lCacheId       the cache id
     * @param binExtractor   the index extractor
     * @param oToken         batch token to use for the store operation, or null
     *
     * @throws PersistenceException if the persistent store operations fail
     */
    public static void unregisterIndex(PersistentStore<ReadBuffer> store, long lCacheId,
                                       Binary binExtractor, Object oToken)
        {
        if (!store.isOpen())
            {
            return;
            }

        ReadBuffer bufIndex = createIndexRegistrationKey(lCacheId, binExtractor);

        long lExtentId = getIndexExtentId(lCacheId);
        store.ensureExtent(lExtentId);
        store.erase(lExtentId, bufIndex, oToken);
        }

    /**
     * Clear all index registrations for the specified cache from the specified
     * persistent store.
     *
     * @param store     the persistent store
     * @param lCacheId  the cache-id
     *
     * @throws PersistenceException if the persistent store operations fail
     */
    public static void unregisterIndices(PersistentStore<ReadBuffer> store, long lCacheId)
        {
        store.deleteExtent(getIndexExtentId(lCacheId));
        }

    // ----- trigger support --------------------------------------------------

    /**
     * Return the extent identifier that contains trigger registration
     * information for the cache with the given identifier.
     *
     * @param lCacheId  the cacheId
     *
     * @return the trigger extent identifier
     */
    protected static long getTriggerExtentId(long lCacheId)
        {
        assert lCacheId > 0L;
        return -lCacheId - 3;
        }

    /**
     * Create a key representing an trigger registration.
     *
     * @param lCacheId    the cache-id
     * @param binTrigger  the trigger
     *
     * @return a ReadBuffer representing the trigger registration
     */
    protected static ReadBuffer createTriggerRegistrationKey(long lCacheId, Binary binTrigger)
        {
        WriteBuffer buf = new ByteArrayWriteBuffer(9);
        try
            {
            BufferOutput out = buf.getBufferOutput();

            out.writeByte(KEY_TYPE_TRIGGER);
            out.writeLong(lCacheId);
            }
        catch (IOException e)
            {
            throw Base.ensureRuntimeException(e);
            }

        return new MultiBufferReadBuffer(new ReadBuffer[] { buf.getReadBuffer(), binTrigger });
        }

    /**
     * Store the trigger registration in the specified persistent store.
     *
     * @param store       the persistent store
     * @param lCacheId    the cache id
     * @param binTrigger  the trigger
     * @param oToken      batch token to use for the store operation, or null
     *
     * @throws PersistenceException if the persistent store operations fail
     */
    public static void registerTrigger(PersistentStore<ReadBuffer> store, long lCacheId,
                                       Binary binTrigger, Object oToken)
        {
        ReadBuffer bufTrigger = createTriggerRegistrationKey(lCacheId, binTrigger);

        long lExtentId = getTriggerExtentId(lCacheId);
        store.ensureExtent(lExtentId);
        store.store(lExtentId, bufTrigger, BINARY_TRUE, oToken);
        }

    /**
     * Clear the trigger registration from the specified persistent store.
     *
     * @param store       the persistent store
     * @param lCacheId    the cache id
     * @param binTrigger  the trigger
     * @param oToken      batch token to use for the store operation, or null
     *
     * @throws PersistenceException if the persistent store operations fail
     */
    public static void unregisterTrigger(PersistentStore<ReadBuffer> store, long lCacheId,
                                         Binary binTrigger, Object oToken)
        {
        ReadBuffer bufTrigger = createTriggerRegistrationKey(lCacheId, binTrigger);

        long lExtentId = getTriggerExtentId(lCacheId);
        store.ensureExtent(lExtentId);
        store.erase(lExtentId, bufTrigger, oToken);
        }

    /**
     * Clear all trigger registrations for the specified cache from the specified
     * persistent store.
     *
     * @param store     the persistent store
     * @param lCacheId  the cache-id
     *
     * @throws PersistenceException if the persistent store operations fail
     */
    public static void unregisterTriggers(PersistentStore<ReadBuffer> store, long lCacheId)
        {
        store.deleteExtent(getTriggerExtentId(lCacheId));
        }

    // ----- continuous aggregation support -------------------------------

    /**
     * Return the extent identifier containing continuous aggregation
     * definitions for the specified cache.
     *
     * @param lCacheId  the cache identifier
     *
     * @return the definition extent identifier
     */
    protected static long getContinuousAggregationExtentId(long lCacheId)
        {
        assert lCacheId > 0L;
        return -lCacheId - 4;
        }

    /**
     * Return the extent identifier containing continuous aggregation
     * partition-state checkpoints for the specified cache.
     *
     * @param lCacheId  the cache identifier
     *
     * @return the state extent identifier
     */
    protected static long getContinuousAggregationStateExtentId(long lCacheId)
        {
        assert lCacheId > 0L;
        return -lCacheId - 5;
        }

    /**
     * Create a continuous aggregation definition registration key.
     */
    protected static ReadBuffer createContinuousAggregationRegistrationKey(
            long lCacheId, int nFormat, Binary binDefinition)
        {
        WriteBuffer buf = new ByteArrayWriteBuffer(13);
        try
            {
            BufferOutput out = buf.getBufferOutput();
            out.writeByte(KEY_TYPE_CONTINUOUS_AGGREGATION);
            out.writeLong(lCacheId);
            out.writeInt(nFormat);
            }
        catch (IOException e)
            {
            throw Base.ensureRuntimeException(e);
            }

        return new MultiBufferReadBuffer(new ReadBuffer[] {buf.getReadBuffer(), binDefinition});
        }

    /**
     * Store a continuous aggregation definition registration.
     *
     * @param store          the persistent store
     * @param lCacheId       the cache identifier
     * @param nFormat        the definition format version
     * @param binDefinition  the serialized definition
     * @param oToken         the batch token, or {@code null}
     */
    public static void registerContinuousAggregation(PersistentStore<ReadBuffer> store,
            long lCacheId, int nFormat, Binary binDefinition, Object oToken)
        {
        if (!store.isOpen())
            {
            return;
            }

        long lExtentId = getContinuousAggregationExtentId(lCacheId);
        store.ensureExtent(lExtentId);
        store.store(lExtentId,
                createContinuousAggregationRegistrationKey(lCacheId, nFormat, binDefinition),
                BINARY_TRUE, oToken);
        }

    /**
     * Remove a continuous aggregation definition registration.
     *
     * @param store          the persistent store
     * @param lCacheId       the cache identifier
     * @param nFormat        the definition format version
     * @param binDefinition  the serialized definition
     * @param oToken         the batch token, or {@code null}
     */
    public static void unregisterContinuousAggregation(PersistentStore<ReadBuffer> store,
            long lCacheId, int nFormat, Binary binDefinition, Object oToken)
        {
        if (!store.isOpen())
            {
            return;
            }

        long lExtentId = getContinuousAggregationExtentId(lCacheId);
        store.ensureExtent(lExtentId);
        store.erase(lExtentId,
                createContinuousAggregationRegistrationKey(lCacheId, nFormat, binDefinition),
                oToken);
        }

    /**
     * Create a continuous aggregation partition-state checkpoint key.
     */
    protected static ReadBuffer createContinuousAggregationStateKey(long lCacheId,
            int nFormat, int nPartition, long lOwnershipVersion, long lDataVersion,
            Binary binDefinition)
        {
        WriteBuffer buf = new ByteArrayWriteBuffer(33);
        try
            {
            BufferOutput out = buf.getBufferOutput();
            out.writeByte(KEY_TYPE_CONTINUOUS_AGGREGATION_STATE);
            out.writeLong(lCacheId);
            out.writeInt(nFormat);
            out.writeInt(nPartition);
            out.writeLong(lOwnershipVersion);
            out.writeLong(lDataVersion);
            }
        catch (IOException e)
            {
            throw Base.ensureRuntimeException(e);
            }

        return new MultiBufferReadBuffer(new ReadBuffer[] {buf.getReadBuffer(), binDefinition});
        }

    /**
     * Store an exact continuous aggregation partition-state checkpoint.
     *
     * @param store              the persistent store
     * @param lCacheId           the cache identifier
     * @param nFormat            the state format version
     * @param nPartition         the partition identifier
     * @param lOwnershipVersion  the ownership version
     * @param lDataVersion       the logical data version
     * @param binDefinition      the serialized definition fingerprint
     * @param binState           the serialized state envelope
     * @param oToken             the batch token, or {@code null}
     */
    public static void registerContinuousAggregationState(PersistentStore<ReadBuffer> store,
            long lCacheId, int nFormat, int nPartition, long lOwnershipVersion,
            long lDataVersion, Binary binDefinition, Binary binState, Object oToken)
        {
        if (!store.isOpen())
            {
            return;
            }

        long lExtentId = getContinuousAggregationStateExtentId(lCacheId);
        store.ensureExtent(lExtentId);
        store.store(lExtentId, createContinuousAggregationStateKey(lCacheId, nFormat,
                nPartition, lOwnershipVersion, lDataVersion, binDefinition), binState, oToken);
        }

    /**
     * Delete every continuous aggregation state checkpoint for the specified
     * cache from a mutable persistent store.
     * <p>
     * Checkpoints recovered from an immutable partition snapshot are consumed
     * once and then removed from the active store. Otherwise later data-only
     * persistence writes could leave an old derived-state checkpoint beside
     * newer cache data.
     *
     * @param store     the persistent store
     * @param lCacheId  the cache identifier
     */
    public static void deleteContinuousAggregationStates(
            PersistentStore<ReadBuffer> store, long lCacheId)
        {
        if (store != null && store.isOpen())
            {
            store.deleteExtent(getContinuousAggregationStateExtentId(lCacheId));
            }
        }

    // ----- service resume support -----------------------------------------

    /**
     * Resume a service on a separate thread and wait for the resume to complete.
     *
     * @param cluster       the cluster to resume service for
     * @param sServiceName  the service to resume
     */
    public static void resumeService(final Cluster cluster, final String sServiceName)
        {
        // This is currently a temporary measure and will be removed once the solution
        // for COH-12164 is implemented.
        new Thread(() -> {cluster.resumeService(sServiceName);}).start();
        }

    // ----- tools support --------------------------------------------------

    /**
     * Return an implementation specific instance of {@link PersistenceTools} for
     * the given local snapshot directory.
     *
     * @param dirSnapshot  the snapshot directory to get tools for
     *
     * @return an implementation specific instance of PersistenceTools
     *
     * @throws PersistenceException if any errors
     */
    public static PersistenceTools getSnapshotPersistenceTools(File dirSnapshot)
        {
        return getSnapshotPersistenceTools(dirSnapshot, false);
        }

    /**
     * Return an implementation specific instance of {@link PersistenceTools} for
     * the given local snapshot directory.
     *
     * @param dirSnapshot  the snapshot directory to get tools for
     * @param validation   whether to enable snapshot validation
     *
     * @return an implementation specific instance of PersistenceTools
     *
     * @throws PersistenceException if any errors
     */
    public static PersistenceTools getSnapshotPersistenceTools(File dirSnapshot, boolean validation)
        {
        PersistenceTools tools;

        // determine all the valid directories
        if (dirSnapshot == null || !dirSnapshot.isDirectory() ||
            !dirSnapshot.canRead() || !dirSnapshot.canExecute())
            {
            throw ensurePersistenceException(new IllegalArgumentException(
                    "The directory " + dirSnapshot + " does not exist or can not be read"));
            }

        // find a list of directory that is not empty, it should always contain the stores for global partitions
        File[] aStores = dirSnapshot.listFiles((File file) ->
            {
            File[] aFiles = file.listFiles();

            String sDirName = file.getName();
            if (file.isDirectory() && !DEFAULT_LOCK_DIR.equals(sDirName) && aFiles.length > 0)
                {
                if (!GUIDHelper.validateGUID(sDirName))
                    {
                    throw new IllegalStateException("Unexpected directory (" + sDirName +
                            ") in snapshot directory: " + dirSnapshot.getAbsolutePath());
                    }
                return true;
                }
            return false;
            });

        if (aStores == null || aStores.length == 0)
            {
            throw ensurePersistenceException(new IllegalArgumentException("Directory " +
                    dirSnapshot.getAbsolutePath() + " does not contain any valid snapshot directories"));
            }

        // it appears we have a valid snapshot directory; read the metadata from
        // one of the stores and instantiate the appropriate manager
        try
            {
            Properties props = readMetadata(aStores[0]);

            String sPersistenceType = props.getProperty(META_STORAGE_FORMAT);

            if ("BDB".equals(sPersistenceType))
                {
                tools = new BerkeleyDBManager(dirSnapshot, null, null, validation).getPersistenceTools();
                }
            else
                {
                // In 12.2.1 we do not support this. See COH-12674
                throw new UnsupportedOperationException("Storage format " + sPersistenceType +
                        " not supported for tools");
                }
            }
        catch (IOException ioe)
            {
            throw ensurePersistenceException(ioe, "Error getting persistence tools for snapshot");
            }

        return tools;
        }

    /**
     * Return an implementation specific instance of PersistenceTools for
     * the given archived snapshot.
     *
     * @param eccf           ExtensibleConfigurableCacheFactory to use
     * @param sSnapshotName  the snapshot to get tools
     * @param sServiceName   the service name to get tools
     *
     * @return an implementation specific instance of PersistenceTools
     *
     * @throws PersistenceException if any errors
     */
    public static PersistenceTools getArchiverPersistenceTools(ExtensibleConfigurableCacheFactory eccf, String sSnapshotName,
                                                               String sServiceName)
        {
        PersistenceDependencies depsPersistence = getPersistenceDependencies(eccf, sServiceName);

        SnapshotArchiverFactory factory = depsPersistence.getArchiverFactory();

        if (factory == null)
            {
            throw new PersistenceException("Unable to find archiver for service " + sServiceName +
                        " in operational configuration");
            }

        SnapshotArchiver archiver = factory.createSnapshotArchiver(getClusterName(), sServiceName);

        return archiver.getPersistenceTools(sSnapshotName);
        }

    /**
     * Return the {@link PersistenceDependencies} for a given ccf and service name
     * using the current {@link ExtensibleConfigurableCacheFactory} without starting the services.
     *
     * @param eccf          ExtensibleConfigurableCacheFactory to use
     * @param sServiceName  the service name to use
     *
     * @return the PersistenceDependencies for the given ccf and service
     */
    private static PersistenceDependencies getPersistenceDependencies(ExtensibleConfigurableCacheFactory eccf,
                                                                     String sServiceName)
        {
        ServiceScheme scheme = eccf.getCacheConfig().findSchemeByServiceName(sServiceName);

        if (scheme != null)
            {
            ServiceDependencies depsService =
                    (ServiceDependencies) ((AbstractServiceScheme) scheme).getServiceDependencies();

            if (depsService instanceof PartitionedServiceDependencies &&
                    sServiceName.equals(scheme.getServiceName()))
                {
                PersistenceDependencies depsPersistence =
                        ((PartitionedServiceDependencies) depsService)
                                .getPersistenceDependencies();

                if (depsPersistence != null)
                    {
                    return depsPersistence;
                    }
                }
            }

        throw new IllegalArgumentException("Unable to find caching scheme for service " + sServiceName);
        }

    /**
     * Return the {@link PersistenceEnvironmentInfo} for a given cluster and service name
     * using the current {@link ConfigurableCacheFactory} without starting the services.
     *
     * @param eccf          ExtensibleConfigurableCacheFactory to use
     * @param sServiceName  the service name to use
     *
     * @return the PersistenceEnvironmentInfo for the given service and cluster
     */
    public static PersistenceEnvironmentInfo getEnvironmentInfo(ExtensibleConfigurableCacheFactory eccf,
                                                                String sServiceName)
        {
        PersistenceDependencies depsPersistence = getPersistenceDependencies(eccf, sServiceName);

        PersistenceEnvironmentParamBuilder bldr = (PersistenceEnvironmentParamBuilder)
                depsPersistence.getPersistenceEnvironmentBuilder();
        return bldr.getPersistenceEnvironmentInfo(getClusterName(), sServiceName);
        }

    /**
     * Return the cluster name without starting the cluster service.
     *
     * @return  the name of the cluster
     */
    protected static String getClusterName()
        {
        ClusterDependencies deps =
                (ClusterDependencies) CacheFactory.getCluster().getDependencies();

        if (deps == null)
            {
            throw new IllegalArgumentException("Unable to find cluster dependencies");
            }

        // do not use SafeCluster.getClusterName().  It unfortunately ensures cluster is running.
        // this should access all persistence info without starting cluster.
        return deps.getMemberIdentity().getClusterName();
        }

    /**
     * Validate that the supplied snapshot name is already a safe file name.
     *
     * @param sSnapshot  the snapshot name
     *
     * @return the validated snapshot name
     */
    public static String validateSnapshotName(String sSnapshot)
        {
        return PersistenceMetadataCodec.validateSnapshotName(sSnapshot);
        }

    // ----- recovery support -----------------------------------------------

    /**
     * Instantiate a {@link PersistentStore.Visitor visitor} for the PersistentStore
     * backed by the
     *
     * @param visitorCache  the cache visitor to delegate to
     *
     * @return a visitor for the PersistentStore
     */
    public static PersistentStore.Visitor<ReadBuffer> instantiatePersistenceVisitor(final Visitor visitorCache)
        {
        return (lExtentId, bufKey, bufValue) ->
                {
                try (SerializationRole.Scope ignored = SerializationRole.setAndClose(SerializationRole.PERSISTENCE))
                    {
                    if (lExtentId > 0L)
                        {
                        return visitorCache.visitCacheEntry(lExtentId,
                                bufKey.toBinary(), bufValue.toBinary());
                        }

                    if (META_EXTENT == lExtentId)
                        {
                        // completely internal to CachePersistenceHelper
                        return true;
                        }

                    BufferInput in = bufKey.getBufferInput();
                    try
                        {
                        switch (in.readByte())  // key type
                            {
                            case KEY_TYPE_LISTENER:
                                {
                                long    lListenerId = in.readLong();
                                long    lCacheId    = in.readLong();
                                boolean fLite       = Base.equals(bufValue, BINARY_TRUE);
                                int     cbHeader    = 17;

                                Binary  binCacheKey = bufKey.toBinary(cbHeader, bufKey.length() - cbHeader);

                                return visitorCache.visitListener(lCacheId, binCacheKey, lListenerId, fLite);
                                }

                            case KEY_TYPE_LOCK:
                                {
                                long   lHolderId = in.readLong();
                                long   lThreadId = in.readLong();
                                long   lCacheId  = in.readLong();
                                int    cbHeader  = 25;

                                Binary binCacheKey = bufKey.toBinary(cbHeader, bufKey.length() - cbHeader);

                                return visitorCache.visitLock(lCacheId, binCacheKey, lHolderId, lThreadId);
                                }

                            case KEY_TYPE_INDEX:
                                {
                                long lCacheId = in.readLong();
                                int  cbHeader = 9;

                                Binary binExtractor  = bufKey.toBinary(cbHeader, bufKey.length() - cbHeader);
                                Binary binComparator = bufValue.toBinary();

                                return visitorCache.visitIndex(lCacheId, binExtractor, binComparator);
                                }

                            case KEY_TYPE_TRIGGER:
                                {
                                long lCacheId = in.readLong();
                                int  cbHeader = 9;

                                Binary binTrigger = bufKey.toBinary(cbHeader, bufKey.length() - cbHeader);

                                return visitorCache.visitTrigger(lCacheId, binTrigger);
                                }

                            case KEY_TYPE_CONTINUOUS_AGGREGATION:
                                {
                                long lCacheId = in.readLong();
                                int  nFormat  = in.readInt();
                                int  cbHeader = 13;

                                Binary binDefinition = bufKey.toBinary(
                                        cbHeader, bufKey.length() - cbHeader);
                                return visitorCache.visitContinuousAggregation(
                                        lCacheId, nFormat, binDefinition);
                                }

                            case KEY_TYPE_CONTINUOUS_AGGREGATION_STATE:
                                {
                                long lCacheId          = in.readLong();
                                int  nFormat           = in.readInt();
                                int  nPartition        = in.readInt();
                                long lOwnershipVersion = in.readLong();
                                long lDataVersion      = in.readLong();
                                int  cbHeader          = 33;

                                Binary binDefinition = bufKey.toBinary(
                                        cbHeader, bufKey.length() - cbHeader);
                                return visitorCache.visitContinuousAggregationState(
                                        lCacheId, nFormat, nPartition, lOwnershipVersion,
                                        lDataVersion, binDefinition, bufValue.toBinary());
                                }

                            default:
                                return false;
                            }
                        }
                    catch (IOException e)
                        {
                        throw Base.ensureRuntimeException(e);
                        }
                    }
                };
        }

    /**
     * Obtain the PersistenceManagerMBean name for a given service.
     *
     * @param sService  the service name
     *
     * @return the MBean name
     */
    public static String getMBeanName(String sService)
        {
        return Registry.PERSISTENCE_SNAPSHOT_TYPE + ",service=" + sService + ","
             + Registry.KEY_RESPONSIBILITY + PersistenceManagerMBean.PERSISTENCE_COORDINATOR;
        }

    /**
     * Create a {@link PersistentStore.Visitor} that can read a PersistentStore
     * and populate the provided {@code mapEvents} with events that are larger
     * than the provided version (inclusive) and within the given set of keys.
     *
     * @param lExtentId    the extent id to interrogate
     * @param setKeys      a set of keys the MapEvent should be raised within
     * @param lVersion     the version that all events should be larger than (inclusive)
     * @param mapEvents    a Map to store the MapEvents
     * @param convKeyDown  a converter that can convert a version to a binary
     * @param convKeyUp    a converter that can convert a binary to a version
     * @param convDown     a converter that can convert an MapEvent to a binary
     * @param convUp       a converter that can convert an MapEvent to a binary
     *
     * @return a Visitor that can read a PersistentStore and populate
     *         the provided map of events
     */
    public static PersistentStore.Visitor<ReadBuffer> instantiateEventsVisitor(
                long lExtentId,
                Set setKeys,
                long lVersion,
                Map<Long, MapEvent> mapEvents,
                Converter<Long, ReadBuffer> convKeyDown,
                Converter<ReadBuffer, Long> convKeyUp,
                Converter<Object, ReadBuffer> convDown,
                Converter<ReadBuffer, Object> convUp)
        {
        return new PersistentStore.Visitor<ReadBuffer>()
            {
            @Override
            public boolean visit(long lExtentId, ReadBuffer bufVersion, ReadBuffer bufEvent)
                {
                long     lEventVersion = (Long) convKeyUp.convert(bufVersion.toBinary());
                MapEvent event         = (MapEvent) convUp.convert(bufEvent.toBinary());

                if (lEventVersion >= lVersion && setKeys.contains(event.getKey()))
                    {
                    mapEvents.put(lEventVersion, event);
                    }
                return true;
                }

            @Override
            public boolean visitExtent(long lExtentIdCurrent)
                {
                return lExtentIdCurrent == lExtentId;
                }

            @Override
            public ReadBuffer visitFromKey()
                {
                return lVersion == VersionAwareMapListener.ALL
                    ? null
                    : convKeyDown.convert(lVersion);
                }
            };
        }

    /**
     * Create a {@link PersistentStore.Visitor} that can read a PersistentStore
     * and populate the provided {@code mapEvents} with events that are larger
     * than the provided version (inclusive) and match the given {@link Filter}.
     *
     * @param lExtentId    the extent id to interrogate
     * @param filter       a Filter to test the MapEvents against
     * @param lVersion     the version that all events should be larger than (inclusive)
     * @param mapEvents    a Map to store the MapEvents
     * @param convKeyDown  a converter that can convert a version to a binary
     * @param convKeyUp    a converter that can convert a binary to a version
     * @param convDown     a converter that can convert an MapEvent to a binary
     * @param convUp       a converter that can convert an MapEvent to a binary
     *
     * @return a Visitor that can read a PersistentStore and populate
     *         the provided map of events
     */
    public static PersistentStore.Visitor<ReadBuffer> instantiateEventsVisitor(
                long lExtentId,
                Filter filter,
                long lVersion,
                Map<Long, MapEvent> mapEvents,
                Converter<Long, ReadBuffer> convKeyDown,
                Converter<ReadBuffer, Long> convKeyUp,
                Converter<Object, ReadBuffer> convDown,
                Converter<ReadBuffer, Object> convUp)
        {
        return new PersistentStore.Visitor<ReadBuffer>()
            {
            @Override
            public boolean visit(long lExtentId, ReadBuffer bufVersion, ReadBuffer bufEvent)
                {
                long     lEventVersion = (Long) convKeyUp.convert(bufVersion.toBinary());
                MapEvent event         = (MapEvent) convUp.convert(bufEvent.toBinary());

                MapEvent evtConv = ConverterCollections.getMapEvent(NullImplementation.getObservableMap(),
                        event, convUp, convUp);

                if (lEventVersion >= lVersion && (filter == null || filter.evaluate(evtConv)))
                    {
                    mapEvents.put(lEventVersion, event);
                    }
                return true;
                }

            @Override
            public boolean visitExtent(long lExtentIdCurrent)
                {
                return lExtentIdCurrent == lExtentId;
                }

            @Override
            public ReadBuffer visitFromKey()
                {
                return lVersion == VersionAwareMapListener.ALL
                    ? null
                    : convKeyDown.convert(lVersion);
                }
            };
        }

    public static void recordRecoveryStatus(PersistenceEnvironment env, String sSnapshot, boolean bRecoverySuccess, String sReason)
        {
        if (!(env instanceof BerkeleyDBEnvironment))
            {
            return;
            }

        File dirSnapshots = ((BerkeleyDBEnvironment) env).getPersistenceSnapshotDirectory();
        Properties props = new Properties();
        props.setProperty(RECOVERY_META_VERSION, "0");
        props.setProperty(RECOVERY_META_STATUS_PROPERTY,
                          bRecoverySuccess 
                          ? RECOVERY_STATUS_SUCCESS 
                          : String.format("%s: %s", RECOVERY_STATUS_FAILURE, sReason));
        try
            {
            writeRecoveryProperties(new File(dirSnapshots, sSnapshot), props);
            }
        catch (IOException e)
            {
            throw ensurePersistenceException(e, "Cannot write " + RECOVERY_META_FILENAME
                    + " for snapshot '" + sSnapshot + "'");
            }
        }

    /**
     * Write the recovery status in the snapshot directory and publish it once closed.
     *
     * @param dirSnapshot  the snapshot directory
     * @param props        the recovery status properties
     *
     * @throws IOException if the status cannot be written or published
     */
    static void writeRecoveryProperties(File dirSnapshot, Properties props)
            throws IOException
        {
        File fileMeta = new File(dirSnapshot, RECOVERY_META_FILENAME);
        File fileTemp = File.createTempFile(RECOVERY_META_FILENAME, ".tmp", dirSnapshot);
        try
            {
            try (FileOutputStream out = new FileOutputStream(fileTemp))
                {
                props.store(out, RECOVERY_META_HEADER);
                }
            try
                {
                Files.move(fileTemp.toPath(), fileMeta.toPath(),
                        StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
                }
            catch (AtomicMoveNotSupportedException e)
                {
                // Without atomic replacement, publish only if no previous status exists.
                try
                    {
                    Files.move(fileTemp.toPath(), fileMeta.toPath());
                    }
                catch (FileAlreadyExistsException existing)
                    {
                    e.addSuppressed(existing);
                    throw e;
                    }
                }
            }
        finally
            {
            fileTemp.delete();
            }
        }

    /**
     * Return snapshot status.
     *
     * @param env    the {@link PersistenceEnvironment} to query
     * @param sName  the snapshot name
     *
     * @return the snapshot status, or null if it is not possible
     * to obtain the status.
     */
    public static String getSnapshotStatus(PersistenceEnvironment env, String sName)
        {
        sName = validateSnapshotName(sName);

        if (!(env instanceof BerkeleyDBEnvironment))
            {
            return null;
            }

        File dirSnapshot = new File(((BerkeleyDBEnvironment) env).getPersistenceSnapshotDirectory(), sName);
        if (!dirSnapshot.isDirectory() || !dirSnapshot.canRead() || !dirSnapshot.canExecute())
            {
            return SNAPSHOT_STATUS_NOT_FOUND;
            }

        try
            {
            getSnapshotPersistenceTools(dirSnapshot).validate();
            }
        catch (RuntimeException e)
            {
            Throwable cause = e.getCause();
            return String.format("%s: %s", RECOVERY_STATUS_FAILURE, cause == null ? e.getMessage() : cause.getMessage());
            }
        return SNAPSHOT_STATUS_COMPLETED;
        }

    /**
     * Return recovery status for the given snapshot.
     *
     * @param env    the {@link PersistenceEnvironment} to query
     * @param sName  the snapshot name
     *
     * @return the snapshot recovery status, or null if it is not
     * possible to obtain the status.
     */
    public static String getSnapshotRecoveryStatus(PersistenceEnvironment env, String sName)
        {
        sName = validateSnapshotName(sName);

        if (!(env instanceof BerkeleyDBEnvironment))
            {
            return null;
            }

        File dirSnapshot = new File(((BerkeleyDBEnvironment) env).getPersistenceSnapshotDirectory(), sName);
        if (!dirSnapshot.isDirectory() || !dirSnapshot.canRead() || !dirSnapshot.canExecute())
            {
            return SNAPSHOT_STATUS_NOT_FOUND;
            }

        try (Reader reader = new FileReader(new File(dirSnapshot, RECOVERY_META_FILENAME)))
            {
            Properties props = new Properties();
            props.load(reader);
            return props.getProperty(RECOVERY_META_STATUS_PROPERTY);
            }
        catch (FileNotFoundException e)
            {
            return SNAPSHOT_STATUS_NOT_FOUND;
            }
        catch (IOException | RuntimeException e)
            {
            return String.format("%s: %s", RECOVERY_STATUS_FAILURE, e.getMessage());
            }
        }

    public static String[] getFailedSnapshots(PersistenceEnvironment env)
        {
        PersistenceEnvironment persistEnv = SafePersistenceWrappers.unwrap(env);
        if (!(persistEnv instanceof BerkeleyDBEnvironment))
            {
            return null;
            }

        // respond with list of failed snapshots
        File     dirSnapshots = ((BerkeleyDBEnvironment) persistEnv).getPersistenceSnapshotDirectory();
        String[] asSnapshots  = persistEnv.listSnapshots();

        List<String> asFailedSnapshots = new ArrayList<>();
        for (String sName : asSnapshots)
            {
            File dirSnapshot = new File(dirSnapshots, sName);
            try
                {
                PersistenceTools pt = getSnapshotPersistenceTools(dirSnapshot, true);
                try 
                    {
                    // Using reflection because the PersistenceTools interface wasn't updated,
                    // and BerkeleyDBManager returns an anonymous class as the PersistenceTools
                    // implementation, so casting isn't possible.
                    Method validate = pt.getClass().getMethod("validateWithPartitions");
                    validate.setAccessible(true);
                    String[] checkedPartitions = (String[]) validate.invoke(pt);
                    String validationResult = String.format("%s~~~[%s]", sName, String.join(",", checkedPartitions));
                    asFailedSnapshots.add(validationResult);
                    }
                catch (NoSuchMethodException e)
                    {
                    getSnapshotPersistenceTools(dirSnapshot, true).validate();
                    }
                catch (InvocationTargetException | IllegalAccessException e)
                    {
                    throw Base.ensureRuntimeException(e);
                    }
                }
            catch (RuntimeException e)
                {
                asFailedSnapshots.add(sName);
                }
            }
        return asFailedSnapshots.toArray(FAILED_SNAPSHOTS);
        }

    // ----- inner interface: Visitor -------------------------------------

    /**
     * The Visitor interface allows the "iteration" of the persisted contents
     * (and metadata) of a cache service in the style of the
     * <a href="http://en.wikipedia.org/wiki/Visitor_pattern">Visitor Pattern</a>.
     */
    public static interface Visitor
        {
        /**
         * Apply the visitor to the specified cache entry (key-value pair).
         *
         * @param lOldCacheId  the persisted cache-id
         * @param binKey       the cache key
         * @param binValue     the cache value
         *
         * @return false to terminate the iteration
         */
        public boolean visitCacheEntry(long lOldCacheId, Binary binKey, Binary binValue);

        /**
         * Apply the visitor to the specified cache entry listener.
         *
         * @param lOldCacheId  the persisted cache-id
         * @param binKey       the cache key
         * @param lListenerId  the service-unique identifier of the listening member
         * @param fLite        true iff the listener should receive "lite" events
         *
         * @return false to terminate the iteration
         */
        public boolean visitListener(long lOldCacheId, Binary binKey, long lListenerId, boolean fLite);

        /**
         * Apply the visitor to the specified cache entry lock.
         *
         * @param lOldCacheId      the persisted cache-id
         * @param binKey           the cache key
         * @param lHolderId        the service-unique identifier of the lock holder
         * @param lHolderThreadId  the thread-id of the lock holder
         *
         * @return false to terminate the iteration
         */
        public boolean visitLock(long lOldCacheId, Binary binKey, long lHolderId, long lHolderThreadId);

        /**
         * Apply the visitor to the specified cache index.
         *
         * @param lOldCacheId    the persisted cache-id
         * @param binExtractor   the index extractor
         * @param binComparator  the index comparator
         *
         * @return false to terminate the iteration
         */
        public boolean visitIndex(long lOldCacheId, Binary binExtractor, Binary binComparator);

        /**
         * Apply the visitor to the specified trigger.
         *
         * @param lOldCacheId  the persisted cache-id
         * @param binTrigger   the trigger
         *
         * @return false to terminate the iteration
         */
        public boolean visitTrigger(long lOldCacheId, Binary binTrigger);

        /**
         * Apply the visitor to a continuous aggregation definition.
         *
         * @param lOldCacheId    the persisted cache identifier
         * @param nFormat        the definition format version
         * @param binDefinition  the serialized definition
         *
         * @return false to terminate the iteration
         */
        public default boolean visitContinuousAggregation(long lOldCacheId,
                int nFormat, Binary binDefinition)
            {
            return true;
            }

        /**
         * Apply the visitor to a continuous aggregation partition-state
         * checkpoint.
         *
         * @param lOldCacheId       the persisted cache identifier
         * @param nFormat           the state format version
         * @param nPartition        the partition identifier
         * @param lOwnershipVersion the ownership version
         * @param lDataVersion      the logical data version
         * @param binDefinition     the definition fingerprint
         * @param binState          the serialized state envelope
         *
         * @return false to terminate the iteration
         */
        public default boolean visitContinuousAggregationState(long lOldCacheId,
                int nFormat, int nPartition, long lOwnershipVersion, long lDataVersion,
                Binary binDefinition, Binary binState)
            {
            return true;
            }
        }

    // ----- constants ----------------------------------------------------

    /**
     * A converter that converts from a Long to a ReadBuffer.
     *
     * Note: this intentionally uses BDB's serialized form of a long and *not*
     *       Coherence's form of a long.
     */
    public static final Converter<Long, ReadBuffer> LONG_CONVERTER_DOWN = LValue ->
            new ByteArrayReadBuffer(new TupleOutput(new byte[Long.SIZE]).writeLong(LValue.longValue()).getBufferBytes());

    /**
     * A converter that converts from a ReadBuffer to a Long.
     *
     * Note: this intentionally converts from a BDBs serialized form of a long
     *       and *not* Coherence's serialized form of a long.
     */
    public static final Converter<ReadBuffer, Long> LONG_CONVERTER_UP = buff ->
            new TupleInput(buff.toByteArray()).readLong();

    /**
     * A constant that suggests to a PersistentStore implementation to load
     * the last entry. This is expected to be used as a return from {@link
     * PersistentStore.Visitor#visitFromKey()}.
     */
    public static final ReadBuffer LAST_ENTRY = LONG_CONVERTER_DOWN.convert(VersionAwareMapListener.PRIMING);

    /**
     * Default persistence directory system property.
     */
    public static final String DEFAULT_BASE_DIR_PROPERTY = "coherence.distributed.persistence.base.dir";

    /**
     * Persistence metadata filename.
     */
    public static final String META_FILENAME = "meta.properties";

    /**
     * Persistence metadata property: implementation version.
     */
    public static final String META_IMPL_VERSION = "implementation.version";

    /**
     * Persistence metadata property: storage format.
     */
    public static final String META_STORAGE_FORMAT = "storage.format";

    /**
     * Persistence metadata property: storage version.
     */
    public static final String META_STORAGE_VERSION = "storage.version";

    /**
     * Persistence metadata property: partition count.
     */
    public static final String META_PARTITION_COUNT = "partition.count";

    /**
     * Persistence metadata property: service version.
     */
    public static final String META_SERVICE_VERSION = "service.version";

    /**
     * Persistence metadata property: sparse snapshot marker.
     */
    public static final String META_SPARSE_SNAPSHOT = "snapshot.sparse";

    /**
     * Persistence protocol version.
     */
    public static final int PERSISTENCE_VERSION = 14;

    /**
     * Default base persistence directory name.
     */
    public static final String DEFAULT_BASE_DIR = "coherence";

    /**
     * Default active directory name.
     */
    public static final String DEFAULT_ACTIVE_DIR = "active";

    /**
     * Default backup directory name.
     */
    public static final String DEFAULT_BACKUP_DIR = "backup";

    /**
     * Default events directory name.
     */
    public static final String DEFAULT_EVENTS_DIR = "events";

    /**
     * Default snapshot directory name.
     */
    public static final String DEFAULT_SNAPSHOT_DIR = "snapshots";

    /**
     * Default trash directory name.
     */
    public static final String DEFAULT_TRASH_DIR = "trash";

    /**
     * Default lock directory name.
     */
    public static final String DEFAULT_LOCK_DIR = ".lock";

    /**
     * The extent-id used to store cache metadata.
     */
    public static final long META_EXTENT = 0L;

    /**
     * Reserve a certain number of extents identifiers for holding metadata.
     */
    public static final int  RESERVED_META_EXTENTS = 8;

    /**
     * Listener metadata key type.
     */
    private static final byte KEY_TYPE_LISTENER = 0;

    /**
     * Lock metadata key type.
     */
    private static final byte KEY_TYPE_LOCK = 1;

    /**
     * Index metadata key type.
     */
    private static final byte KEY_TYPE_INDEX = 2;

    /**
     * Trigger metadata key type.
     */
    private static final byte KEY_TYPE_TRIGGER = 3;

    /**
     * Continuous aggregation definition metadata key type.
     */
    private static final byte KEY_TYPE_CONTINUOUS_AGGREGATION = 4;

    /**
     * Continuous aggregation partition-state metadata key type.
     */
    private static final byte KEY_TYPE_CONTINUOUS_AGGREGATION_STATE = 5;

    /**
     * The marker Binary used to seal a partition.
     */
    private static final Binary BINARY_SEAL =
            new Binary(new byte[] { 0x53, 0x45, 0x41, 0x4c }); // SEAL

    /**
     * The marker Binary used as a key for the membership quorum info.
     */
    private static final Binary BINARY_QUORUM =
            new Binary(new byte[] { 0x51, 0x55, 0x4F, 0x52, 0x55, 0x4D }); // QUORUM

    /**
     * The marker Binary used as the key for the service partition count.
     */
    private static final Binary BINARY_PARTITION_COUNT =
            new Binary(new byte[] { 0x50, 0x41, 0x52, 0x54, 0x49, 0x54, 0x49,
                                    0x4F, 0x4E, 0x5F, 0x43, 0x4F, 0x55, 0x4E, 0x54 }); // PARTITION_COUNT

    /**
     * The marker Binary used as the key for the persistence version.
     */
    private static final Binary BINARY_PERSISTENCE_VERSION =
            new Binary(new byte[] { 0x53, 0x45, 0x52, 0x56, 0x49, 0x43, 0x45,
                                    0x5F, 0x56, 0x45, 0x52, 0x53, 0x49, 0x4F, 0x4E}); // SERVICE_VERSION

    /**
     * The marker Binary used as the key for the cache-names.
     */
    private static final Binary BINARY_CACHES =
            new Binary(new byte[] { 0x43, 0x41, 0x43, 0x48, 0x45, 0x53 }); // CACHES

    /**
     * The marker Binary to represent a "true" binary value.
     */
    private static final Binary BINARY_TRUE = new Binary(new byte[] { 0x1 });

    /**
     * The marker Binary to represent a "false" binary value.
     */
    private static final Binary BINARY_FALSE = new Binary(new byte[] { 0x0 });

    /**
     * Avoid allocating immutable array of strings.
     */
    private static final String[] FAILED_SNAPSHOTS = new String[0];

    /**
     * The status to represent completed snapshot.
     */
    static final String SNAPSHOT_STATUS_COMPLETED = "Completed";

    /**
     * The status to represent missing snapshot.
     */
    static final String SNAPSHOT_STATUS_NOT_FOUND = "Not found";

    /**
     * Snapshot recovery status metadata filename.
     */
    static final String RECOVERY_META_FILENAME = "recovery.properties";

    /**
     * Snapshot recovery status metadata property: implementation version.
     */
    static final String RECOVERY_META_VERSION = "implementation.version";

    /**
     * Snapshot recovery status metadata property: header.
     */
    static final String RECOVERY_META_HEADER = "Recovery status";

    /**
     * Snapshot recovery status metadata property: recovery status.
     */
    static final String RECOVERY_META_STATUS_PROPERTY = "recovery";

    /**
     * Snapshot recovery status: success.
     */
    static final String RECOVERY_STATUS_SUCCESS = "Succeeded";

    /**
     * Snapshot recovery status: failure.
     */
    static final String RECOVERY_STATUS_FAILURE = "Failed";
    }
