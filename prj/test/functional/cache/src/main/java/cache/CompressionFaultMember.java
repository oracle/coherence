/*
 * Copyright (c) 2026, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */
package cache;

import com.tangosol.coherence.component.net.Cluster;
import com.tangosol.coherence.component.util.SafeCluster;
import com.tangosol.coherence.component.util.safeService.SafeCacheService;
import com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.partitionedService.PartitionedCache;
import com.tangosol.internal.net.cache.CompressedLocalCache;
import com.tangosol.internal.net.cache.ValueCompression;
import com.tangosol.internal.net.cache.ValueCompression.StoredValue;
import com.tangosol.io.BinaryDeltaCompressor;
import com.tangosol.io.DecoratedBinaryDeltaCompressor;
import com.tangosol.io.DecorationOnlyDeltaCompressor;
import com.tangosol.io.ReadBuffer;
import com.tangosol.io.pof.ConfigurablePofContext;
import com.tangosol.io.pof.PortableObject;
import com.tangosol.io.pof.PofReader;
import com.tangosol.io.pof.PofWriter;
import com.tangosol.persistence.journal.CompressedJournalMap;
import com.tangosol.net.CacheFactory;
import com.tangosol.net.NamedCache;
import com.tangosol.net.CacheService.CacheAction;
import com.tangosol.util.Binary;
import com.tangosol.util.BinaryEntry;
import com.tangosol.util.ExternalizableHelper;
import com.tangosol.util.InvocableMap;
import com.tangosol.util.processor.AbstractProcessor;
import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.io.IOException;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.concurrent.atomic.AtomicInteger;
import jdk.jfr.Event;
import jdk.jfr.Name;
import jdk.jfr.Recording;

/** Three-process fault fixture; control stays on stdin while TCMP is isolated. */
@SuppressWarnings({"rawtypes", "unchecked"})
public class CompressionFaultMember
    {
    public static void main(String[] args) throws Exception
        {
        new CompressionFaultMember().run();
        }

    private void run() throws Exception
        {
        try (Recording recording = new Recording())
            {
            recording.enable("coherence.CompressionFaultPhase");
            recording.enable("jdk.DataLoss");
            recording.enable("jdk.MethodTrace").with("filter",
                    "com.tangosol.internal.net.cache.ValueCompression::encode;"
                    + "com.tangosol.internal.net.cache.ValueCompression::decode;"
                    + "com.tangosol.internal.net.cache.ValueCompression::decodeReadBlock;"
                    + "com.tangosol.internal.net.cache.ValueCompression::serialize;"
                    + "cache.CompressionFaultMember$TaggedDelta::extractDelta;"
                    + "cache.CompressionFaultMember$TaggedDelta::applyDelta;"
                    + "com.tangosol.internal.net.cache.StoredValueTransfer$ExpiryDelta::applyExpiry")
                    .with("threshold", "0 ms").withStackTrace();
            recording.setDestination(Path.of(System.getProperty("fault.jfr")));
            recording.start();
            CacheFactory.ensureCluster();
            cluster = ((SafeCluster) CacheFactory.getCluster()).getCluster();
            for (int generation = 0; generation <= 3; generation++)
                for (int key = 0; key < COUNT; key++)
                    {
                    Binary binary = ExternalizableHelper.toBinary(value(key, generation), POF);
                    logical.put(generation * COUNT + key, binary);
                    frames.put(generation * COUNT + key, ValueCompression.ENABLED.store(binary));
                    }
            reply("cluster-ready " + cluster.getLocalMember().getId());
            try (var input = new BufferedReader(new InputStreamReader(System.in)))
                {
                for (String line; (line = input.readLine()) != null; )
                    {
                    String[] fields = line.split(" ");
                    switch (fields[0])
                        {
                        case "bootstrap" -> reply(CacheFactory.getCluster().getMemberSet().size() + " "
                                + (CacheFactory.getCluster().getService("CompressionFault") != null));
                        case "start" -> {connect(); reply("ready " + cluster.getLocalMember().getId());}
                        case "phase" -> {Phase phase = new Phase(); phase.label = fields[1]; phase.commit(); reply("ok");}
                        case "state" -> reply(state());
                        case "activated" -> reply(Boolean.toString(service.getJournalActivation().canWrite(service.getStorage(cache.getCacheName()).getCacheId())));
                        case "seed" -> {cache.putAll(values(0)); reply("ok");}
                        case "update" -> {cache.invokeAll(values(0).keySet(), new Mutation(Integer.parseInt(fields[1]), 0)); reply("ok");}
                        case "same-default" -> {cache.invokeAll(values(0).keySet(), new Mutation(Integer.parseInt(fields[1]), 3)); reply("ok");}
                        case "put" ->
                            {
                            int generation = Integer.parseInt(fields[1]), before = Integer.parseInt(fields[2]);
                            for (int key = 0; key < COUNT; key++)
                                require(Arrays.equals(value(key, before), cache.put(key, value(key, generation))), "wrong returned value " + key);
                            reply("ok");
                            }
                        case "touch" -> {cache.invokeAll(values(0).keySet(), new Mutation(0, 1)); reply("ok");}
                        case "erase" -> {cache.invokeAll(List.of(0, 1), new Mutation(0, 2)); reply("ok");}
                        case "copies" -> reply(copies(Integer.parseInt(fields[1]), Boolean.parseBoolean(fields[2]), fields.length > 3 && Boolean.parseBoolean(fields[3])));
                        case "get" -> {verify(Integer.parseInt(fields[1]), Boolean.parseBoolean(fields[2])); reply("ok");}
                        case "counts" -> reply(TaggedDelta.extracted + " " + TaggedDelta.applied + " " + TaggedDelta.errors);
                        case "block" -> {block(true); reply("ok");}
                        case "heal" -> {block(false); reply("ok");}
                        case "fenced" -> reply(Boolean.toString(!service.isRunning() || !service.getActionPolicy().isAllowed(service, CacheAction.WRITE)));
                        case "rejoin" -> {connect(); reply("ready " + cluster.getLocalMember().getId());}
                        case "quit" -> {reply("ok"); return;}
                        default -> throw new IllegalArgumentException(line);
                        }
                    }
                }
            finally {block(false); CacheFactory.shutdown(); recording.stop();}
            }
        }

    private void connect()
        {
        cache = CacheFactory.getCache(System.getProperty("fault.cache"));
        service = (PartitionedCache) ((SafeCacheService) cache.getCacheService()).getService();
        cluster = ((SafeCluster) CacheFactory.getCluster()).getCluster();
        require(((com.tangosol.internal.net.service.grid.GridDependencies) service.getDependencies()).getReliableTransport().equals("datagram"), "not using datagram transport");
        }

    private void block(boolean blocked)
        {
        if (cluster != null)
            {
            var sockets = new java.util.HashSet<com.tangosol.coherence.component.net.socket.UdpSocket>();
            sockets.add(cluster.getPublisher().getUdpSocketUnicast());
            sockets.add(cluster.getPublisher().getUdpSocketMulticast());
            sockets.add(cluster.getPointListener().getUdpSocket());
            sockets.add(cluster.getPreferredListener().getUdpSocket());
            sockets.add(cluster.getUdpBroadcastListener().getUdpSocket());
            sockets.add(cluster.getTcpBroadcastListener().getUdpSocket());
            for (var socket : sockets)
                if (socket != null)
                    {
                    socket.setTxDebugDropRate(blocked ? 100000 : 0);
                    socket.setRxDebugDropRate(blocked ? 100000 : 0);
                    }
            }
        }

    private String state()
        {
        int members = service.isRunning() ? service.getOwnershipEnabledMembers().size() : 0;
        int pending = service.isRunning() ? service.calculateUnbalanced() : -1;
        int owned = 0;
        if (service.isRunning())
            for (int key = 0; key < COUNT; key++) if (service.isPrimaryOwner(service.getKeyPartition(internal(key)))) owned++;
        return members + " " + pending + " " + owned + " " + cluster.getLocalMember().getId();
        }

    private String copies(int generation, boolean erased, boolean expiring)
        {
        var storage = service.getStorage(cache.getCacheName());
        boolean custom = System.getProperty("fault.cache").endsWith("custom");
        boolean compressed = Boolean.parseBoolean(System.getProperty("fault.compressed"));
        if (custom) require(storage.getWritePolicy() == null, "custom compressor advertised producer support");
        int count = 0, encoded = 0;
        for (int key = 0; key < COUNT; key++)
            {
            Binary binary = internal(key); int partition = service.getKeyPartition(binary);
            boolean primary = service.isPrimaryOwner(partition);
            Object copy; long expiry = 0;
            if (primary)
                {
                var heap = storage.getConfigurableCacheMap(partition);
                if (storage.getBackingMapInternal() instanceof CompressedJournalMap journal)
                    {
                    copy = journal.snapshot(binary, false);
                    if (copy != null) expiry = ExternalizableHelper.decodeExpiry(((StoredValue) copy).binary());
                    }
                else if (heap instanceof CompressedLocalCache compressedHeap)
                    {
                    var snapshot = compressedHeap.snapshot(binary); copy = snapshot == null ? null : snapshot.value();
                    expiry = snapshot == null ? 0 : snapshot.expiryMillis();
                    if (expiry > 0) expiry = service.getClusterService().calcTimestamp(expiry);
                    }
                else
                    {
                    var entry = heap.getCacheEntry(binary); copy = entry == null ? null : entry.getValue();
                    expiry = entry == null ? 0 : entry.getExpiryMillis();
                    if (expiry > 0) expiry = service.getClusterService().calcTimestamp(expiry);
                    }
                }
            else
                {
                copy = storage.getBackupMap().get(binary);
                if (copy != null) expiry = ExternalizableHelper.decodeExpiry(copy instanceof StoredValue stored ? stored.binary() : (Binary) copy);
                }
            if (erased && key < 2)
                {if (copy != null) return "pending erased " + key; continue;}
            if (copy == null) return "pending missing " + key;
            long remaining = expiry - service.getCluster().getTimeMillis();
            if (expiring ? remaining < 500000 || remaining > 610000 : expiry > 0) return "pending expiry " + key + " " + expiry;
            Binary expected = logical.get(generation * COUNT + key);
            if (copy instanceof StoredValue stored)
                {
                require(primary || !custom, "custom backup retained a stored frame");
                var reference = frames.get(generation * COUNT + key);
                if (stored.isCompressed() != reference.isCompressed()
                        || !ExternalizableHelper.getUndecorated(stored.binary()).equals(reference.binary())) return "pending stored " + key;
                if (stored.isCompressed()) encoded++;
                }
            else if (!ExternalizableHelper.getUndecorated((Binary) copy).equals(expected)) return "pending logical " + key;
            else require(!compressed || !primary, "compressed primary lost stored representation");
            count++;
            }
        require(TaggedDelta.errors.get() == 0, "invalid custom compressor input");
        return "verified " + count + " " + encoded;
        }

    private void verify(int generation, boolean erased)
        {
        require(cache.size() == COUNT - (erased ? 2 : 0), "size mismatch");
        for (int key = 0; key < COUNT; key++)
            require(Arrays.equals(erased && key < 2 ? null : value(key, generation), cache.get(key)), "incorrect value " + key);
        }

    private Binary internal(int key) {return (Binary) service.getBackingMapManager().getContext().getKeyToInternalConverter().convert(key);}
    private static Map<Integer, byte[]> values(int generation)
        {var values = new LinkedHashMap<Integer, byte[]>(); for (int key = 0; key < COUNT; key++) values.put(key, value(key, generation)); return values;}
    static byte[] value(int key, int generation)
        {
        byte[] data = new byte[key % 3 == 0 ? 8 : 8192];
        if (generation == 2 && key % 3 == 1) new Random(key).nextBytes(data);
        else Arrays.fill(data, (byte) (generation + 1));
        data[0] = (byte) key; return data;
        }
    static void require(boolean condition, String message) {if (!condition) throw new AssertionError(message);}
    static void reply(String value) {System.out.println("FAULT " + value); System.out.flush();}

    public static class Mutation extends AbstractProcessor<Integer, byte[], Object> implements PortableObject
        {
        public Mutation() {}
        Mutation(int generation, int action) {this.generation = generation; this.action = action;}
        public Object process(InvocableMap.Entry<Integer, byte[]> entry)
            {
            if (action == 1) ((BinaryEntry) entry).expire(600000L);
            else if (action == 2) entry.remove(false);
            else {entry.setValue(value(entry.getKey(), generation), false); ((BinaryEntry) entry).expire(action == 3 ? 0L : -1L);}
            return null;
            }
        public void readExternal(PofReader in) throws IOException {generation = in.readInt(0); action = in.readInt(1);}
        public void writeExternal(PofWriter out) throws IOException {out.writeInt(0, generation); out.writeInt(1, action);}
        private int generation, action;
        }

    /** A custom envelope around genuine logical deltas, including null-base replacements. */
    public static class TaggedDelta extends DecorationOnlyDeltaCompressor
        {
        public ReadBuffer extractDelta(ReadBuffer before, ReadBuffer after)
            {
            extracted.incrementAndGet(); validate(before); validate(after);
            ReadBuffer delta = delegate.extractDelta(before, after);
            if (delta == null) return null;
            byte[] bytes = new byte[delta.length() + 1]; bytes[0] = 42;
            delta.copyBytes(0, delta.length(), bytes, 1); return new Binary(bytes);
            }
        public ReadBuffer applyDelta(ReadBuffer before, ReadBuffer delta)
            {
            applied.incrementAndGet();
            if (delta.byteAt(0) != 42) {errors.incrementAndGet(); throw new IllegalArgumentException("Missing custom delta envelope");}
            ReadBuffer result = delegate.applyDelta(before, delta.getReadBuffer(1, delta.length() - 1)); validate(result); return result;
            }
        private void validate(ReadBuffer value)
            {
            if (value != null && value.length() != 0)
                {
                try {require(ExternalizableHelper.fromBinary(ExternalizableHelper.getUndecorated(value).toBinary(), POF) instanceof byte[], "nonlogical custom input");}
                catch (RuntimeException | AssertionError error) {errors.incrementAndGet(); throw error;}
                }
            }
        private final DecoratedBinaryDeltaCompressor delegate = new DecoratedBinaryDeltaCompressor(new BinaryDeltaCompressor());
        static final AtomicInteger extracted = new AtomicInteger(), applied = new AtomicInteger(), errors = new AtomicInteger();
        }

    @Name("coherence.CompressionFaultPhase")
    @jdk.jfr.StackTrace(false)
    public static class Phase extends Event {String label;}
    static final int COUNT = 24;
    static final ConfigurablePofContext POF = new ConfigurablePofContext("compression-fault-pof.xml");
    private final Map<Integer, Binary> logical = new LinkedHashMap<>();
    private final Map<Integer, StoredValue> frames = new LinkedHashMap<>();
    private NamedCache<Integer, byte[]> cache;
    private PartitionedCache service;
    private Cluster cluster;
    }
