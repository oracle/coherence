/*
 * Copyright (c) 2000, 2026, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */

package internals;

import com.tangosol.coherence.component.util.SafeService;
import com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.PartitionedService.DistributionPlanUpdate;
import com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.partitionedService.PartitionedCache;
import com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.partitionedService.partitionedCache.Storage;
import com.tangosol.internal.util.BMEventFabric.EventQueue;
import com.tangosol.net.CacheFactory;
import com.tangosol.net.NamedCache;
import com.tangosol.net.PartitionedService;
import com.tangosol.net.cache.CacheEvent;
import com.tangosol.net.cache.ConfigurableCacheMap;
import com.tangosol.net.partition.Ownership;
import com.tangosol.net.partition.PartitionEvent;
import com.tangosol.net.partition.PartitionSet;
import com.tangosol.net.partition.SimplePartitionKey;
import com.tangosol.util.InvocableMap;
import com.tangosol.util.MapEvent;
import com.tangosol.util.MapIndex;
import com.tangosol.util.extractor.IdentityExtractor;
import com.tangosol.util.listener.SimpleMapListener;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import java.util.stream.IntStream;

import static com.tangosol.net.partition.SimplePartitionKey.getPartitionKey;

/** Stop a disposable primary or move its partition with an update and eviction waiting on separate event rows. */
@SuppressWarnings("unchecked") // Storage exposes raw converters and indexes.
public class EventPromotionTrace
    {
    private static final String NAME = "event-promotion";
    private static final String READY = "Primary paused before publication";
    private static final String RETURNED = "Workers returned";
    private static final int PARTITIONS = 17;
    private static final CountDownLatch updated = new CountDownLatch(1);
    private static final CountDownLatch evicted = new CountDownLatch(1);
    private static final CountDownLatch release = new CountDownLatch(1);

    public static void main(String[] args) throws Exception
        {
        boolean child = args.length != 0 && args[0].equals("primary");
        boolean transfer = args.length != 0 && args[args.length - 1].equals("transfer");
        if (child)
            {
            check(args.length == 2 && Set.of("transfer", "crash").contains(args[1])
                    && System.getProperty("coherence.cluster", "").startsWith(NAME + "-"), "Run without arguments");
            }
        else
            {
            check(args.length == 0 || args.length == 1 && transfer, "Run without arguments or use transfer");
            System.setProperty("coherence.cluster", NAME + "-" + UUID.randomUUID());
            try (var socket = new DatagramSocket(0, InetAddress.getByName("127.0.0.1")))
                {
                System.setProperty("coherence.clusterport", Integer.toString(socket.getLocalPort()));
                }
            }
        System.setProperty("coherence.localhost", "127.0.0.1");
        System.setProperty("coherence.wka", "127.0.0.1");
        System.setProperty("coherence.profile", "thin");
        System.setProperty("coherence.member", child ? "primary" : "survivor");
        System.setProperty("coherence.distributed.localstorage", "true");
        System.setProperty("coherence.distributed.partitions", Integer.toString(PARTITIONS));
        System.setProperty("coherence.distributed.threads", "4");
        System.setProperty("coherence.distributed.request.timeout", "60s");
        System.setProperty("coherence.management", "none");
        System.setProperty("coherence.log.level", "2");
        System.setProperty("coherence.serialization.allowed", Change.class.getName());
        try
            {
            NamedCache<SimplePartitionKey, String> cache = CacheFactory.getCache(NAME);
            if (child)
                {
                var line = new BufferedReader(new InputStreamReader(System.in)).readLine();
                if (line != null)
                    {
                    contend(cache, Arrays.stream(line.split(" ")).mapToInt(Integer::parseInt).toArray(), true, transfer);
                    }
                }
            else
                {
                trace(cache, transfer);
                }
            }
        finally
            {
            CacheFactory.shutdown();
            }
        }

    private static void trace(NamedCache<SimplePartitionKey, String> cache, boolean transfer) throws Exception
        {
        var service = (PartitionedService) cache.getCacheService();
        var events = new LinkedBlockingQueue<String>();
        var listener = new SimpleMapListener<SimplePartitionKey, String>().addEventHandler(event ->
                events.add(event.getId() + " " + event.getOldValue() + " -> " + event.getNewValue()));
        var child = new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                "-Djava.io.tmpdir=" + System.getProperty("java.io.tmpdir"),
                "-cp", System.getProperty("java.class.path"),
                "-Dcoherence.cluster=" + System.getProperty("coherence.cluster"),
                "-Dcoherence.clusterport=" + System.getProperty("coherence.clusterport"),
                EventPromotionTrace.class.getName(), "primary", transfer ? "transfer" : "crash")
                .redirectError(ProcessBuilder.Redirect.INHERIT).start();
        try
            {
            var ready = new CountDownLatch(1);
            var resumed = new CountDownLatch(1);
            Thread.startVirtualThread(() ->
                {
                try (var reader = child.inputReader())
                    {
                    for (String s; (s = reader.readLine()) != null; )
                        {
                        System.out.println(s);
                        if (s.equals(RETURNED))
                            {
                            resumed.countDown();
                            }
                        if (s.equals(READY))
                            {
                            ready.countDown();
                            }
                        }
                    }
                catch (IOException e)
                    {
                    if (child.isAlive())
                        {
                        e.printStackTrace();
                        }
                    }
                });
            await("two owners per partition", () -> IntStream.range(0, PARTITIONS).allMatch(p ->
                    service.getPartitionOwner(p) != null && service.getBackupOwner(p, 1) != null));
            int[] parts = IntStream.range(0, PARTITIONS)
                    .filter(p -> "primary".equals(service.getPartitionOwner(p).getMemberName()))
                    .limit(3).toArray();
            check(parts.length == 3, "Need three primaries on the child");
            // The two helper partitions let separate workers enter without locking the target.
            var key = getPartitionKey(parts[0]);
            cache.addIndex(IdentityExtractor.INSTANCE(), false, null);
            cache.put(key, "blue");
            cache.addMapListener(listener, key, false);
            var storage = storage(cache);
            var binary = storage.getConverterKeyDown().convert(key);
            await("seed on backup", () -> "blue".equals(storage.getConverterUp().convert(storage.getBackupMap().get(binary))));
            long armed = System.nanoTime();
            var writer = child.outputWriter();
            writer.write("%d %d %d%n".formatted(parts[0], parts[1], parts[2]));
            writer.flush();
            await("two rows", () -> !child.isAlive() || ready.getCount() == 0);
            check(child.isAlive() && ready.getCount() == 0, "Child missed the trigger");
            check("primary".equals(service.getPartitionOwner(parts[0]).getMemberName())
                    && "survivor".equals(service.getBackupOwner(parts[0], 1).getMemberName())
                    && "blue".equals(storage.getConverterUp().convert(storage.getBackupMap().get(binary))),
                    "Owners or backup changed before failure");
            if (transfer)
                {
                var grid = storage.getService();
                var source = grid.getPrimaryOwner(parts[0]);
                var request = (DistributionPlanUpdate) grid.instantiateMessage("DistributionPlanUpdate");
                var mask = new PartitionSet(PARTITIONS);
                mask.add(parts[0]);
                var owners = new Ownership(1);
                owners.setOwner(0, grid.getThisMember().getId());
                owners.setOwner(1, source.getId());
                request.setTargetStrength(grid.getDistributionStrategy().getTargetStrength());
                request.setUpdateMap(Map.of(owners, mask));
                request.addToMember(grid.getThisMember());
                var received = new CountDownLatch(1);
                grid.addPartitionListener(event ->
                    {
                    if (event.getId() == PartitionEvent.PARTITION_RECEIVE_COMMIT
                            && event.getPartitionSet().contains(parts[0]))
                        {
                        System.out.println("Receive commit on " + Thread.currentThread().getName());
                        received.countDown();
                        }
                    });
                grid.send(request);
                await("receive commit", () -> received.getCount() == 0 && grid.isPrimaryOwner(parts[0]));
                checkIndex(storage, key, null);
                check(cache.get(key) == null && events.isEmpty(), "Expected an absent key at receive commit");
                writer.write("x");
                writer.flush();
                await("worker returns", () -> resumed.getCount() == 0 || !child.isAlive());
                check(resumed.getCount() == 0 && child.isAlive(), "Workers did not finish");
                check(cache.put(key, "gold") == null, "Expected a fresh insert after transfer");
                checkIndex(storage, key, "gold");
                await("listener insert", () -> events.contains("1 null -> gold"));
                check(List.copyOf(events).equals(List.of("1 null -> gold")), "Unexpected events " + events);
                System.out.println("New primary indexed gold, listener saw " + events);
                writer.write("y");
                writer.flush();
                check(child.waitFor(30, TimeUnit.SECONDS) && child.exitValue() == 0, "Child failed");
                return;
                }
            child.destroyForcibly().waitFor();
            check(System.nanoTime() - armed < Duration.ofSeconds(40).toNanos(), "Missed the worker hold window");
            await("promotion", () ->
                {
                var owner = service.getPartitionOwner(parts[0]);
                return owner != null && "survivor".equals(owner.getMemberName());
                });
            check("blue".equals(cache.get(key)), "Promoted value");
            checkIndex(storage, key, "blue");
            check(events.isEmpty(), "Unexpected event before promotion " + events);
            System.out.println("Promoted backup and index still hold blue");

            // Distinguish the two runs even if a listener callback arrives late.
            check("blue".equals(cache.put(key, "navy")), "Expected promoted blue");
            await("first update", () -> events.contains("2 blue -> navy"));
            check(events.size() == 1, "Unexpected event before control " + events);
            contend(cache, parts, false, false);
            check(cache.get(key) == null, "Expected eviction");
            checkIndex(storage, key, null);
            check(cache.put(key, "gold") == null, "Expected a fresh insert");
            checkIndex(storage, key, "gold");
            await("listener insert", () -> events.contains("1 null -> gold"));
            check(List.copyOf(events).equals(List.of("2 blue -> navy", "2 navy -> green",
                    "3 green -> null", "1 null -> gold")),
                    "Unexpected listener sequence " + events);
            System.out.println("Drained both rows and the column, listener saw " + events);
            cache.removeMapListener(listener, key);
            }
        finally
            {
            if (child.isAlive())
                {
                child.destroyForcibly().waitFor();
                }
            }
        }

    private static Storage storage(NamedCache<?, ?> cache)
        {
        var safe = (SafeService) cache.getCacheService();
        return ((PartitionedCache) safe.getRunningService()).getStorage(NAME);
        }

    private static void checkIndex(Storage storage, SimplePartitionKey key, String expected)
        {
        var index = storage.getIndexMap(key.getPartitionId()).get(IdentityExtractor.INSTANCE());
        var binary = storage.getConverterKeyDown().convert(key);
        check(expected == null
                ? index.get(binary) == MapIndex.NO_VALUE && index.getIndexContents().isEmpty()
                : expected.equals(index.get(binary)) && Map.of(expected, Set.of(binary)).equals(index.getIndexContents()),
                "Expected index value " + expected + ", found " + index.getIndexContents());
        }

    private static void contend(NamedCache<SimplePartitionKey, String> cache, int[] parts, boolean pause, boolean transfer) throws Exception
        {
        var storage = storage(cache);
        var key = storage.getConverterKeyDown().convert(getPartitionKey(parts[0]));
        try (var callers = Executors.newVirtualThreadPerTaskExecutor())
            {
            EventQueue column;
            EventQueue updateRow;
            EventQueue evictionRow;
            var transmitted = new CountDownLatch(1);
            var write = callers.submit(() -> cache.invoke(getPartitionKey(parts[1]), new Change(parts[0], false)));
            var evict = callers.submit(() -> cache.invoke(getPartitionKey(parts[2]), new Change(parts[0], true)));
            try
                {
                await("eviction", () -> evicted.getCount() == 0 || write.isDone() || evict.isDone());
                if (write.isDone())
                    {
                    write.get();
                    }
                if (evict.isDone())
                    {
                    evict.get();
                    }
                var status = (Storage.EntryStatus) storage.getEntryStatusMap().get(key);
                check(status != null && status.getEventQueue() != null, "Missing event column");
                column = status.getEventQueue();
                var a = column.getFirstEvent();
                check(a != null && a.getNextByKey() != null, "Missing update or eviction holder");
                var b = a.getNextByKey();
                updateRow = a.getThreadQueue();
                evictionRow = b.getThreadQueue();
                check(a.getEvent().getId() == MapEvent.ENTRY_UPDATED && b.getEvent().getId() == MapEvent.ENTRY_DELETED
                        && b.getEvent() instanceof CacheEvent<?, ?> deletion && deletion.isSynthetic() && !deletion.isExpired()
                        && updateRow != evictionRow && b.getNextByKey() == null && b.getPrevByKey() == a
                        && updateRow.getFirstEvent() == a && evictionRow.getFirstEvent() == b
                        && a.getEventId() < b.getEventId(), "Missing two-row trigger");
                check(!storage.getBackingMap().containsKey(key), "Expected local eviction");
                System.out.println("Observed update and eviction in two rows for partition " + parts[0]);
                if (pause)
                    {
                    checkIndex(storage, getPartitionKey(parts[0]), "blue");
                    if (transfer)
                        {
                        storage.getService().addPartitionListener(event ->
                            {
                            if (event.getId() == PartitionEvent.PARTITION_TRANSMIT_COMMIT
                                    && event.getPartitionSet().contains(parts[0]))
                                {
                                System.out.println("Transmit commit on " + Thread.currentThread().getName());
                                transmitted.countDown();
                                }
                            });
                        }
                    System.out.println(READY);
                    check(System.in.read() == 'x' && transfer, "Expected release after transfer");
                    await("transmit commit", () -> transmitted.getCount() == 0);
                    check(column.getFirstEvent() == a && a.getNextByKey() == b && b.getPrevByKey() == a
                            && updateRow.getFirstEvent() == a && evictionRow.getFirstEvent() == b,
                            "Holders changed before releasing the workers");
                    }
                }
            finally
                {
                release.countDown();
                }
            write.get();
            evict.get();
            if (transfer)
                {
                observe(storage, key, column, updateRow, evictionRow);
                System.out.println(RETURNED);
                check(System.in.read() == 'y', "Expected marker");
                await("marker on backup", () -> "gold".equals(storage.getConverterUp().convert(storage.getBackupMap().get(key))));
                check(storage.getPartitionedIndexMap().get(parts[0]) == null, "Former primary still has an index");
                System.out.println("Former primary has gold as backup and no partition index");
                observe(storage, key, column, updateRow, evictionRow);
                return;
                }
            check(column.isEmpty() && updateRow.isEmpty() && evictionRow.isEmpty(), "Incomplete drain");
            check(!storage.getEntryStatusMap().containsKey(key), "Target status still registered");
            }
        }

    // Report both outcomes so the same trace can check a later cleanup change.
    private static void observe(Storage storage, Object key, EventQueue column, EventQueue update, EventQueue eviction)
        {
        var a = update.getFirstEvent();
        var b = eviction.getFirstEvent();
        var status = (Storage.EntryStatus) storage.getEntryStatusMap().get(key);
        boolean linked = a != null && b != null && column.getFirstEvent() == a && a.getNextByKey() == b
                && b.getPrevByKey() == a && status != null && status.getEventQueue() == column;
        boolean drained = column.isEmpty() && update.isEmpty() && eviction.isEmpty() && status == null;
        check(linked || drained, "Partially detached event holders");
        System.out.println(linked ? "Both rows still linked to the registered status" : "Queues and status cleared");
        }

    public record Change(int target, boolean evict)
            implements InvocableMap.EntryProcessor<SimplePartitionKey, String, Void>
        {
        // Deliberately bypass enlistment to produce callbacks on two different workers.
        @Override
        @SuppressWarnings("deprecation")
        public Void process(InvocableMap.Entry<SimplePartitionKey, String> entry)
            {
            var binary = entry.asBinaryEntry();
            var context = binary.getContext();
            var key = context.getKeyToInternalConverter().convert(getPartitionKey(target));
            Map<Object, Object> map = (Map<Object, Object>) (Map<?, ?>) binary.getBackingMap();
            if (evict)
                {
                waitFor(updated);
                ((ConfigurableCacheMap) map).evict(key);
                evicted.countDown();
                }
            else
                {
                map.put(key, context.getValueToInternalConverter().convert("green"));
                updated.countDown();
                }
            System.out.println((evict ? "Eviction" : "Update") + " on " + Thread.currentThread().getName());
            waitFor(release);
            return null;
            }
        }

    private static void waitFor(CountDownLatch latch)
        {
        try
            {
            check(latch.await(60, TimeUnit.SECONDS), "Worker deadline");
            }
        catch (InterruptedException e)
            {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
            }
        }

    private static void await(String state, BooleanSupplier ready) throws InterruptedException
        {
        long start = System.nanoTime();
        while (!ready.getAsBoolean())
            {
            check(System.nanoTime() - start < Duration.ofSeconds(35).toNanos(), "Timed out waiting for " + state);
            Thread.sleep(50);
            }
        }

    private static void check(boolean condition, String reason)
        {
        if (!condition)
            {
            throw new AssertionError(reason);
            }
        }
    }
