/*
 * Copyright (c) 2026, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */
package cache;

import com.oracle.bedrock.runtime.coherence.CoherenceClusterMember;
import com.oracle.bedrock.runtime.concurrent.RemoteCallable;
import com.oracle.bedrock.testsupport.deferred.Eventually;
import com.oracle.coherence.testing.AbstractFunctionalTest;
import com.tangosol.coherence.component.util.SafeService;
import com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.partitionedService.PartitionedCache;
import com.tangosol.internal.net.cache.CompressedLocalCache;
import com.tangosol.internal.net.cache.ValueCompression.StoredValue;
import com.tangosol.net.CacheFactory;
import com.tangosol.net.NamedCache;
import com.tangosol.net.cache.AbstractCacheLoader;
import com.tangosol.net.cache.AbstractCacheStore;
import com.tangosol.net.cache.BinaryEntryStore;
import com.tangosol.net.cache.ReadWriteBackingMap;
import com.tangosol.net.partition.ObservableSplittingBackingCache;
import com.tangosol.util.Binary;
import com.tangosol.util.BinaryEntry;
import com.tangosol.util.ExternalizableHelper;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.TimeUnit;
import java.util.stream.IntStream;
import jdk.jfr.Event;
import jdk.jfr.Name;
import org.junit.BeforeClass;
import org.junit.Test;
import static com.oracle.bedrock.deferred.DeferredHelper.within;
import static org.hamcrest.Matchers.is;
import static org.junit.Assert.*;

/** Exercise logical stores and physical replication through the real RWBM scheme. */
@SuppressWarnings({"rawtypes", "unchecked"})
public class ValueCompressionStoreTests extends AbstractFunctionalTest
    {
    static {mark(System.getProperty("test.store.phase", "startup"));}

    public ValueCompressionStoreTests() {super(CONFIG);}

    @BeforeClass
    public static void startup()
        {
        System.setProperty("coherence.distributed.localstorage", "true");
        System.setProperty("coherence.cacheconfig", CONFIG);
        AbstractFunctionalTest._startup();
        }

    @Test
    public void shouldPreserveStoreContractsAndPendingWorkOnPromotion() throws Exception
        {
        Path directory = Files.createTempDirectory("compression-store-");
        System.setProperty("test.store.directory", directory.toString());
        Properties properties = new Properties();
        properties.setProperty("test.store.directory", directory.toString());
        properties.setProperty("test.compression.partitioned", System.getProperty("test.compression.partitioned", "false"));
        properties.setProperty("test.compression.async", System.getProperty("test.compression.async", "false"));
        var peers = new ArrayList<CoherenceClusterMember>();
        boolean runningB = false, runningC = false;
        try
            {
            var loader = cache("loader");
            var b = startCacheServer("CompressionStore-B", "cache", CONFIG, properties);
            runningB = true; peers.add(b);
            b.invoke(new Action("ensure", "loader"));
            ready("loader", peers);
            balanced(loader);
            int[] loadedKeys = IntStream.rangeClosed(1, 6).toArray();
            for (int key : loadedKeys) {write("loader", key, value(key));}
            phase("loads", peers);
            assertArrayEquals(value(1), loader.get(1));
            assertEquals(5, loader.getAll(Arrays.stream(loadedKeys).filter(k -> k != 1).boxed().toList()).size());
            phase("inspect-loads", peers);
            check("loader", loadedKeys, 0, peers);
            phase("transfer", peers);
            properties.setProperty("test.store.phase", "transfer");
            var c = startCacheServer("CompressionStore-C", "cache", CONFIG, properties);
            runningC = true; peers.add(c);
            Eventually.assertDeferred(() -> service("loader").getOwnershipEnabledMembers().size(), is(3), within(60, TimeUnit.SECONDS));
            balanced(loader);
            phase("inspect-transfer", peers);
            check("loader", loadedKeys, 0, peers);

            for (String name : List.of("object", "modified", "behind", "behind-mutated", "behind-expiry", "worker", "worker-mutated", "coalesced"))
                {
                cache(name);
                for (var peer : peers) {peer.invoke(new Action("ensure", name));}
                ready(name, peers);
                }
            int[] keys = new int[6];
            int offset = 0;
            for (int id : new int[]{service("loader").getThisMember().getId(), b.getLocalMemberId(), c.getLocalMemberId()})
                {
                int[] owned = IntStream.range(10, 10000).filter(k -> service("loader").getKeyOwner(k).getId() == id).limit(2).toArray();
                for (int key : owned) {keys[offset++] = key;}
                }
            var values = new LinkedHashMap<Integer, byte[]>();
            for (int key : keys) {values.put(key, value(key));}
            phase("object-store", peers);
            cache("object").putAll(values);
            phase("inspect-object", peers);
            check("object", keys, 0, peers);
            for (int key : keys) {assertArrayEquals(value(key), read("object", key));}
            phase("modified-store", peers);
            cache("modified").putAll(values);
            phase("inspect-modified", peers);
            check("modified", keys, 1, peers);
            for (int key : keys) {assertArrayEquals(changed(value(key)), read("modified", key));}

            int[] binaryLoaded = IntStream.rangeClosed(10001, 10006).toArray();
            for (int key : binaryLoaded) {write("modified", key, value(key));}
            phase("binary-loads", peers);
            assertArrayEquals(value(10001), cache("modified").get(10001));
            assertEquals(5, cache("modified").getAll(Arrays.stream(binaryLoaded).filter(k -> k != 10001).boxed().toList()).size());
            phase("inspect-binary-loads", peers);
            check("modified", binaryLoaded, 0, peers);

            phase("worker", peers);
            for (String name : List.of("worker", "worker-mutated"))
                {
                for (int key : keys) {cache(name).put(key, value(key), 600_000L);}
                for (int key : keys)
                    {
                    byte[] expected = name.equals("worker") ? value(key) : changed(value(key));
                    Eventually.assertDeferred(() -> Arrays.equals(expected, read(name, key)), is(true), within(30, TimeUnit.SECONDS));
                    }
                flags(name, keys, false, peers);
                }
            phase("inspect-worker", peers);
            check("worker", keys, 0, peers);
            check("worker-mutated", keys, 1, peers);
            for (String name : List.of("worker", "worker-mutated"))
                {
                for (int key : keys)
                    {
                    long deadline = new Deadline(name, key).call();
                    assertTrue(deadline > CacheFactory.getCluster().getTimeMillis() + 500_000L);
                    deadlines(name, key, deadline, peers);
                    }
                }

            // hold two writes per owner until the explicit flush
            verifyCoalescing(keys, values, peers);

            // both queued keys are on B, whose sudden loss must replay pending work
            int put = keys[2], erase = keys[3];
            write("behind", erase, value(erase));
            assertArrayEquals(value(erase), cache("behind").get(erase));
            phase("queue", peers);
            cache("behind").put(put, value(put), 600_000L);
            cache("behind").remove(erase);
            cache("behind-mutated").put(put, value(put), 600_000L);
            cache("behind-expiry").put(put, value(put), 600_000L);
            phase("inspect-pending", peers);
            assertFalse(cache("behind").containsKey(erase));
            assertNull(cache("behind").get(erase));
            assertNull(read("behind", put));
            assertArrayEquals(value(erase), read("behind", erase));
            assertEquals("2", b.invoke(new Action("pending", "behind")));
            assertEquals("1", b.invoke(new Action("pending", "behind-mutated")));
            check("behind", new int[]{put}, 0, peers);
            check("behind-mutated", new int[]{put}, 0, peers);
            check("behind-expiry", new int[]{put}, 0, peers);
            for (var peer : peers)
                {
                Eventually.assertDeferred(() -> peer.invoke(new Tombstone(erase)), is("ok"), within(30, TimeUnit.SECONDS));
                }
            Eventually.assertDeferred(() -> new Tombstone(erase).call(), is("ok"), within(30, TimeUnit.SECONDS));
            flags("behind", new int[]{put}, true, peers);
            long deadline = new Deadline("behind", put).call();
            deadlines("behind", put, deadline, peers);

            phase("promotion", peers);
            dump(b, 2);
            stopCacheServer("CompressionStore-B", false); runningB = false; peers.remove(b);
            Eventually.assertDeferred(() -> service("loader").getOwnershipEnabledMembers().size(), is(2), within(60, TimeUnit.SECONDS));
            balanced(loader);
            phase("inspect-promotion", peers);
            check("behind", new int[]{put}, 0, peers);
            check("behind-mutated", new int[]{put}, 0, peers);
            check("behind-expiry", new int[]{put}, 0, peers);
            assertNull(cache("behind").get(erase));
            deadlines("behind", put, deadline, peers);
            assertEquals(2, Integer.parseInt(new Action("pending", "behind").call()) + Integer.parseInt(c.invoke(new Action("pending", "behind"))));
            assertNull(read("behind", put));
            assertArrayEquals(value(erase), read("behind", erase));
            phase("flush", peers);
            for (String name : List.of("behind", "behind-mutated", "behind-expiry"))
                {
                new Action("flush", name).call(); c.invoke(new Action("flush", name));
                }
            phase("inspect-flush", peers);
            assertArrayEquals(value(put), read("behind", put));
            assertArrayEquals(changed(value(put)), read("behind-mutated", put));
            assertNull(read("behind", erase));
            assertFalse(cache("behind").containsKey(erase));
            assertEquals(1, cache("behind").size());
            check("behind", new int[]{put}, 0, peers);
            check("behind-mutated", new int[]{put}, 1, peers);
            flags("behind", new int[]{put}, false, peers);
            flags("behind-expiry", new int[]{put}, false, peers);
            check("behind-expiry", new int[]{put}, 0, peers);
            long changedDeadline = new Deadline("behind-expiry", put).call();
            long remaining = changedDeadline - CacheFactory.getCluster().getTimeMillis();
            assertTrue("store expiry should be 300s, was " + remaining, remaining > 290_000L && remaining <= 300_000L);
            deadlines("behind-expiry", put, changedDeadline, peers);
            deadlines("behind", put, deadline, peers);
            for (String name : List.of("behind", "behind-mutated", "behind-expiry"))
                {
                assertEquals("0", new Action("pending", name).call());
                assertEquals("0", c.invoke(new Action("pending", name)));
                }
            phase("shutdown", peers); dump(c, 3);
            }
        finally
            {
            if (runningB)
                {
                try {dump(peers.get(0), 2);} finally {stopCacheServer("CompressionStore-B");}
                }
            if (runningC)
                {
                try {dump(peers.get(peers.size()-1), 3);} finally {stopCacheServer("CompressionStore-C");}
                }
            System.out.println("STORE_DIRECTORY " + directory);
            }
        }

    private static void verifyCoalescing(int[] keys, Map<Integer, byte[]> values,
                                         List<CoherenceClusterMember> peers)
        {
        var cache = cache("coalesced");
        var interim = new LinkedHashMap<Integer, byte[]>();
        var latest  = new LinkedHashMap<Integer, byte[]>();
        values.forEach((key, value) ->
            {
            interim.put(key, changed(changed(value)));
            latest.put(key, changed(value));
            });

        phase("lazy-insert", peers);
        cache.putAll(values);
        verifyPending(peers);
        flags("coalesced", keys, true, peers);

        phase("lazy-metadata", peers);
        flushCoalesced(peers);
        flags("coalesced", keys, false, peers);
        phase("inspect-seed", peers);
        check("coalesced", keys, 0, peers);

        phase("lazy-overwrite", peers);
        cache.putAll(interim);
        cache.putAll(latest);
        verifyPending(peers);
        flags("coalesced", keys, true, peers);
        for (int key : keys)
            {
            assertNull(read("coalesced", key));
            }

        phase("lazy-drain", peers);
        flushCoalesced(peers);
        flags("coalesced", keys, false, peers);
        phase("inspect-coalesced", peers);
        check("coalesced", keys, 1, peers);
        for (int key : keys)
            {
            assertArrayEquals(latest.get(key), read("coalesced", key));
            }
        }

    private static void verifyPending(List<CoherenceClusterMember> peers)
        {
        var pending = new Action("pending", "coalesced");
        assertEquals("2", pending.call());
        for (var peer : peers)
            {
            assertEquals("2", peer.invoke(pending));
            }
        }

    private static void flushCoalesced(List<CoherenceClusterMember> peers)
        {
        var flush = new Action("flush", "coalesced");
        flush.call();
        for (var peer : peers)
            {
            peer.invoke(flush);
            }
        }

    private static NamedCache<Integer, byte[]> cache(String name) {return CacheFactory.getCacheFactoryBuilder().getConfigurableCacheFactory(CONFIG, null).ensureCache("stores-" + name, null);}
    private static PartitionedCache service(String name) {return (PartitionedCache) ((SafeService) cache(name).getCacheService()).getService();}
    private static ReadWriteBackingMap map(String name) {return (ReadWriteBackingMap) service(name).getStorage("stores-" + name).getBackingMapInternal();}
    private static Binary key(String name, int key) {return (Binary) service(name).getBackingMapManager().getContext().getKeyToInternalConverter().convert(key);}
    private static CompressedLocalCache heap(String name, Binary key)
        {
        var inner = map(name).getInternalCache();
        return inner instanceof ObservableSplittingBackingCache split
                ? (CompressedLocalCache) split.getPartitionMap(service(name).getKeyPartition(key)) : (CompressedLocalCache) inner;
        }
    private static StoredValue stored(String name, int key)
        {
        var service = service(name); Binary binary = ValueCompressionStoreTests.key(name, key); int partition = service.getKeyPartition(binary);
        if (service.isPrimaryOwner(partition))
            {
            var snapshot = heap(name, binary).snapshot(binary);return snapshot == null ? null : snapshot.value();
            }
        Object value = service.getStorage("stores-" + name).getBackupMap().get(binary);
        return value == null ? null : value instanceof StoredValue stored ? stored : StoredValue.raw((Binary) value);
        }
    public record Inspect(String name, int[] keys, int changed) implements RemoteCallable<String>
        {
        public String call()
            {
            for (int key : keys)
                {
                StoredValue stored = stored(name, key);
                if (stored == null || !stored.isCompressed()) {return "missing compressed copy " + name + "/" + key;}
                byte[] expected = value(key); if (changed != 0) {expected = ValueCompressionStoreTests.changed(expected);}
                if (!Arrays.equals(expected, (byte[]) ExternalizableHelper.fromBinary(stored.logical()))) {return "wrong copy " + key;}
                }
            return "ok";
            }
        }
    public record Flags(String name, int[] keys, boolean pending) implements RemoteCallable<Boolean>
        {
        public Boolean call()
            {
            for (int key : keys)
                {
                StoredValue value = stored(name, key);
                if (value == null || ExternalizableHelper.isDecorated(value.binary(),
                        com.tangosol.net.BackingMapManagerContext.DECO_STORE) != pending)
                    {
                    return false;
                    }
                }
            return true;
            }
        }

    public record Deadline(String name, int key) implements RemoteCallable<Long>
        {
        public Long call()
            {
            var service = service(name);
            Binary binary = ValueCompressionStoreTests.key(name, key);
            if (service.isPrimaryOwner(service.getKeyPartition(binary)))
                {
                var snapshot = heap(name, binary).snapshot(binary);
                return snapshot == null ? -1L : snapshot.expiryMillis() == 0 ? 0L
                        : service.getClusterService().calcTimestamp(snapshot.expiryMillis());
                }
            StoredValue value = stored(name, key);
            return value == null ? -1L : ExternalizableHelper.decodeExpiry(value.binary());
            }
        }

    private static void flags(String name, int[] keys, boolean pending, List<CoherenceClusterMember> peers)
        {
        var action = new Flags(name, keys, pending);
        Eventually.assertDeferred(action::call, is(true), within(30, TimeUnit.SECONDS));
        for (var peer : peers)
            {
            Eventually.assertDeferred(() -> peer.invoke(action), is(true), within(30, TimeUnit.SECONDS));
            }
        }

    private static void deadlines(String name, int key, long expected, List<CoherenceClusterMember> peers)
        {
        var action = new Deadline(name, key);
        Eventually.assertDeferred(() -> Math.abs(action.call() - expected) <= 10L, is(true), within(30, TimeUnit.SECONDS));
        for (var peer : peers)
            {
            System.out.println("STORE_DEADLINE " + name + "/" + key + " member=" + peer.getLocalMemberId()
                    + " expected=" + expected + " actual=" + peer.invoke(action));
            Eventually.assertDeferred(() -> Math.abs(peer.invoke(action) - expected) <= 10L, is(true), within(30, TimeUnit.SECONDS));
            }
        }

    public record Tombstone(int key) implements RemoteCallable<String>
        {
        public String call()
            {
            StoredValue stored = stored("behind", key);
            Binary marker = stored == null ? null : ExternalizableHelper.undecorate(
                    ExternalizableHelper.undecorate(stored.binary(), ExternalizableHelper.DECO_EXPIRY),
                    ExternalizableHelper.DECO_BACKUP);
            return stored != null && !stored.isCompressed() && ReadWriteBackingMap.BIN_ERASE_PENDING.equals(marker)
                    ? "ok" : "missing tombstone";
            }
        }
    public record Action(String action, String name) implements RemoteCallable<String>
        {
        public String call()
            {
            if (action.equals("phase")) {mark(name); return "ok";}
            ReadWriteBackingMap map = map(name);
            if (action.equals("diagnostic"))
                {
                var svc=service(name);var storage=svc.getStorage("stores-"+name);
                return "outer="+map.getClass()+" inner="+map.getInternalCache().getClass()
                    +" supports="+map.supportsStoredTransfer()+" persistent="+storage.isPersistent()
                    +" backup="+storage.getBackupMap().getClass()+" counts="+svc.getBackupCount()+"/"+svc.getBackupCountOpt()
                    ;
                }
            if (action.equals("ready"))
                {
                var service = service(name);var storage=service.getStorage("stores-"+name);
                for (Object member : service.getOwnershipEnabledMembers())
                    {
                    if (!storage.canTransferStoredValues((com.tangosol.net.Member) member)) {return "waiting";}
                    }
                return "ok";
                }
            if (action.equals("flush")) {map.flush();}
            return action.equals("pending") ? String.valueOf(map.getPendingWrites()) : "ok";
            }
        }
    private static void balanced(NamedCache cache)
        {
        Eventually.assertDeferred(() -> service("loader").getOwnershipEnabledMembers().stream().allMatch(member ->
                service("loader").getOwnedPartitions((com.tangosol.net.Member) member).cardinality()
                    >= 257 / service("loader").getOwnershipEnabledMembers().size() - 1), is(true), within(30, TimeUnit.SECONDS));
        }
    private static void ready(String name, List<CoherenceClusterMember> peers)
        {
        var action = new Action("ready", name);
        System.out.println("STORE_SETUP "+new Action("diagnostic",name).call());
        for (var peer:peers) {System.out.println("STORE_SETUP "+peer.invoke(new Action("diagnostic",name)));}
        Eventually.assertDeferred(action::call, is("ok"), within(30, TimeUnit.SECONDS));
        for (var peer : peers) {Eventually.assertDeferred(() -> peer.invoke(action), is("ok"), within(30, TimeUnit.SECONDS));}
        }
    private static void check(String name, int[] keys, int changed, List<CoherenceClusterMember> peers)
        {
        var inspect = new Inspect(name, keys, changed);
        Eventually.assertDeferred(inspect::call, is("ok"), within(30, TimeUnit.SECONDS));
        for (var peer : peers) {Eventually.assertDeferred(() -> peer.invoke(inspect), is("ok"), within(30, TimeUnit.SECONDS));}
        }
    private static void phase(String label, List<CoherenceClusterMember> peers)
        {
        mark(label);for (var peer : peers) {peer.invoke(new Action("phase", label));}
        System.out.println("STORE_PHASE " + label);
        }
    private static void mark(String label) {var event = new StorePhase();event.label=label;event.commit();}
    @Name("coherence.StorePhase") public static class StorePhase extends Event {public String label;}
    private static void dump(CoherenceClusterMember member, int number)
        {
        String prefix = System.getProperty("test.compression.jfr");
        if (prefix != null) {assertTrue(member.invoke(new ValueCompressionTests.DumpRecording(prefix + "-" + number + ".jfr")));}
        }
    static byte[] value(int key) {byte[] value=new byte[65537];Arrays.fill(value,(byte)(key%80+1));return value;}
    static byte[] changed(byte[] value) {byte[] changed=value.clone();changed[0]++;return changed;}
    static Path file(String name,int key) {return Path.of(System.getProperty("test.store.directory"),name+"-"+key);}
    static byte[] read(String name,int key)
        {
        try {return Files.exists(file(name,key)) ? Files.readAllBytes(file(name,key)) : null;}
        catch(Exception e) {throw new IllegalStateException(e);}
        }
    static void write(String name,int key,byte[] value)
        {
        try {if(value==null) {Files.deleteIfExists(file(name,key));} else {Files.write(file(name,key),value);}}
        catch(Exception e) {throw new IllegalStateException(e);}
        }
    public static class Loader extends AbstractCacheLoader<Integer,byte[]>
        {
        protected final String name;
        public Loader(String name) {this.name=name.substring("stores-".length());}
        public byte[] load(Integer key) {return ValueCompressionStoreTests.read(name,key);}
        }
    public static class ObjectStore extends AbstractCacheStore<Integer,byte[]>
        {
        private final String name;
        public ObjectStore(String name) {this.name=name.substring("stores-".length());}
        public byte[] load(Integer key) {return ValueCompressionStoreTests.read(name,key);}
        public void store(Integer key,byte[] value) {write(name,key,value);}
        public void erase(Integer key) {write(name,key,null);}
        }
    public static class BinaryStore implements BinaryEntryStore<Integer,byte[]>
        {
        private final String name;
        public BinaryStore(String name) {this.name=name.substring("stores-".length());}
        public void load(BinaryEntry<Integer,byte[]> entry) {byte[] value=read(name,entry.getKey());if(value!=null) {entry.setValue(value);}}
        public void loadAll(Set<? extends BinaryEntry<Integer,byte[]>> entries) {entries.forEach(this::load);}
        public void store(BinaryEntry<Integer,byte[]> entry)
            {
            if (name.equals("coalesced"))
                {
                if (!entry.isPresent())
                    {
                    // a metadata-only callback should never project the queued value
                    entry.expire(300_000L);
                    return;
                    }
                int key = entry.getKey();
                assertArrayEquals(value(key), entry.getOriginalValue());
                assertArrayEquals(changed(value(key)), entry.getValue());
                assertSame(entry.getOriginalBinaryValue(), entry.getOriginalBinaryValue());
                assertSame(entry.getBinaryValue(), entry.getBinaryValue());
                }
            if (name.equals("behind-expiry"))
                {
                // a store may change only metadata without inspecting the value
                entry.expire(300_000L);
                return;
                }
            byte[] value=entry.getValue();
            if(name.equals("modified")||name.endsWith("mutated")) {value=changed(value);entry.setValue(value);}
            write(name,entry.getKey(),value);
            }
        public void storeAll(Set<? extends BinaryEntry<Integer,byte[]>> entries) {entries.forEach(this::store);}
        public void erase(BinaryEntry<Integer,byte[]> entry) {write(name,entry.getKey(),null);}
        public void eraseAll(Set<? extends BinaryEntry<Integer,byte[]>> entries) {entries.forEach(this::erase);}
        }
    private static final String CONFIG="value-compression-store-cache-config.xml";
    }
