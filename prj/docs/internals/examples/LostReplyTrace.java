/*
 * Copyright (c) 2000, 2026, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */

package internals;

import com.tangosol.coherence.component.net.Message;
import com.tangosol.coherence.component.util.SafeService;
import com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.PartitionedService;
import com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.partitionedService.PartitionedCache;
import com.tangosol.internal.util.MessagePublisher;
import com.tangosol.io.ReadBuffer;
import com.tangosol.net.CacheFactory;
import com.tangosol.net.Member;
import com.tangosol.net.NamedCache;
import com.tangosol.net.partition.PartitionEvent;
import com.tangosol.net.partition.SimplePartitionKey;
import com.tangosol.util.ExternalizableHelper;
import com.tangosol.util.InvocableMap;
import com.tangosol.util.extractor.IdentityExtractor;
import com.tangosol.util.listener.SimpleMapListener;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.BooleanSupplier;
import java.util.function.Predicate;

/** Discard one put reply in a disposable cluster. Run in a fresh JVM. */
public class LostReplyTrace
    {
    private static final int CHECK_BACKUP = 1;

    private record Attempt(long suid, long poll, int owner) {}

    public static void main(String[] args) throws Exception
        {
        boolean child = args.length == 3 && args[0].equals("storage");
        boolean pending = !child && args.length == 3 && args[2].equals("pending");
        boolean scheduled = pending || (!child && args.length == 3 && args[2].equals("scheduled"));
        if (!child && ((args.length != 2 && !scheduled) || (pending && !args[0].equals("transfer"))
                || !Set.of("transfer", "crash").contains(args[0])
                || !Set.of("present", "absent").contains(args[1])))
            {
            throw new IllegalArgumentException("Use LostReplyTrace transfer|crash present|absent [scheduled]"
                    + " or LostReplyTrace transfer present|absent pending");
            }

        System.setProperty("coherence.localhost", "127.0.0.1");
        System.setProperty("coherence.wka", "127.0.0.1");
        System.setProperty("coherence.profile", "thin");
        System.setProperty("coherence.serialization.allowed", CheckIndex.class.getName());
        System.setProperty("coherence.distributed.localstorage", Boolean.toString(child));
        System.setProperty("coherence.distributed.partitions", "17");
        System.setProperty("coherence.distributed.request.timeout", "60s");
        System.setProperty("coherence.management", "none");
        System.setProperty("coherence.log.level", "2");
        if (!child)
            {
            System.setProperty("coherence.distributed.asyncbackup", pending ? "300s" : scheduled ? "1s" : "false");
            System.setProperty("coherence.cluster", "lost-reply-" + UUID.randomUUID());
            try (var socket = new ServerSocket(0, 1, InetAddress.getLoopbackAddress()))
                {
                System.setProperty("coherence.clusterport", String.valueOf(socket.getLocalPort()));
                }
            }

        try
            {
            NamedCache<SimplePartitionKey, String> cache = CacheFactory.getCache("lost-reply");
            var service = (PartitionedCache) ((SafeService) cache.getCacheService()).getRunningService();
            if (child)
                {
                storage(service, Path.of(args[1]), Integer.parseInt(args[2]));
                }
            else
                {
                run(cache, service, scheduled, pending, args[0], args[1].equals("present") ? "blue" : null);
                }
            }
        finally
            {
            CacheFactory.shutdown();
            }
        }

    private static void storage(PartitionedCache service, Path dir, int caller) throws Exception
        {
        int local = service.getThisMember().getId();
        var dropped = new AtomicBoolean();
        var probed = new AtomicLong();
        service.addPartitionListener(event ->
            {
            if (dropped.get() && event.getId() == PartitionEvent.PARTITION_TRANSMIT_COMMIT)
                {
                event.getPartitionSet().forEach(p -> mark(dir, "sent-" + local + "-" + p));
                }
            });

        intercept(service, message ->
            {
            if (dropped.get() && service.isScheduledBackups()
                    && message instanceof PartitionedCache.TransferRequest transfer
                    && transfer.getStore() == 0 && transfer.getPartition() == 0
                    && "lost-reply".equals(transfer.getCacheName()))
                {
                var resource = transfer.getResource();
                expect(1, resource.length);
                boolean decorated = ExternalizableHelper.isDecorated(
                        (ReadBuffer) resource[0].getValue(), ExternalizableHelper.DECO_BACKUP);
                System.out.println("Transfer owner version=" + transfer.getOwners().getVersion()
                        + ", partition version=" + transfer.getPartitionVersion() + ", DECO_BACKUP=" + decorated);
                mark(dir, "decorated-" + local + "-" + decorated, Long.toString(transfer.getPartitionVersion()));
                }
            if (probed.get() != 0 && message instanceof PartitionedService.TransferResponse response
                    && response.getPrimaryPartitions() != null && response.getPrimaryPartitions().contains(0))
                {
                var control = service.getPartitionControl(0);
                var results = service.getPendingResultInfo(probed.get());
                boolean saved;
                synchronized (results)
                    {
                    saved = results.get(probed.get()) != null;
                    }
                System.out.println("Before TransferResponse on " + Thread.currentThread().getName()
                        + ": ownership=" + service.getOwnershipVersion(0)
                        + ", partition=" + control.getVersionCounter().get()
                        + ", scheduled=" + control.hasScheduledBackups() + ", saved=" + saved);
                if (saved && Thread.currentThread() == service.getThread())
                    {
                    mark(dir, "received-" + local + "-" + control.hasScheduledBackups(),
                            Long.toString(control.getVersionCounter().get()));
                    }
                }
            if (message instanceof PartitionedCache.Response response
                    && response.getResult() == PartitionedCache.Response.RESULT_SUCCESS
                    && response.getToMemberSet().contains(caller))
                {
                // RequestMessage keeps a nonzero sentinel above the 24 wire bits.
                long poll = response.getToPollId() & 0xFFFFFFL;
                if (Files.exists(dir.resolve("drop-" + local + "-" + poll)) && dropped.compareAndSet(false, true))
                    {
                    mark(dir, "dropped-" + local + "-" + poll);
                    return true;
                    }
                if (StackWalker.getInstance().walk(frames -> frames.anyMatch(frame ->
                        frame.getClassName().equals(PartitionedCache.class.getName())
                        && frame.getMethodName().equals("postPriorResult"))))
                    {
                    mark(dir, "replay-" + local + "-" + poll);
                    }
                }
            return false;
            });
        mark(dir, "ready-" + local);
        // probe only the scheduled backup and use EOF for orderly departure
        var commands = new DataInputStream(System.in);
        if (commands.read() == CHECK_BACKUP)
            {
            long suid = commands.readLong();
            checkBackup(service, suid, commands.readBoolean());
            probed.set(suid);
            mark(dir, "checked-" + local);
            commands.read();
            }
        service.shutdown();
        }

    @SuppressWarnings("unchecked")
    private static void checkBackup(PartitionedCache service, long suid, boolean pending) throws InterruptedException
        {
        expect(true, service.isScheduledBackups());
        var context = service.getBackingMapContext();
        Object key = context.getKeyToInternalConverter().convert(SimplePartitionKey.getPartitionKey(0));
        await("backup map", () -> service.getStorage("lost-reply") != null
                && service.getStorage("lost-reply").getBackupMap() != null);
        var storage = service.getStorage("lost-reply");
        if (pending)
            {
            expect(null, storage.getBackupMap().get(key));
            }
        else
            {
            await("scheduled value", () ->
                {
                Object value = storage.getBackupMap().get(key);
                return value != null && "green".equals(context.getValueFromInternalConverter().convert(value));
                });
            }
        var results = service.getPendingResultInfo(suid);
        synchronized (results)
            {
            expect(null, results.get(suid));
            }
        System.out.println((pending ? "Backup has no value or result for " : "Backup has green without result for ") + suid
                + ", partition version=" + service.getPartitionControl(0).getVersionCounter().get());
        }

    private static void run(NamedCache<SimplePartitionKey, String> cache, PartitionedCache service,
                            boolean scheduled, boolean pending, String mode, String old) throws Exception
        {
        Path dir = Files.createTempDirectory("lost-reply-");
        int caller = service.getThisMember().getId();
        try (var first = new Storage("first", dir, caller);
             var second = new Storage("second", dir, caller))
            {
            int partition = 0;
            var key = SimplePartitionKey.getPartitionKey(partition);
            await("primary and backup", () ->
                ready(dir, service.getPartitionOwner(partition)) && ready(dir, service.getBackupOwner(partition, 1)));
            cache.addIndex(IdentityExtractor.INSTANCE(), false, null);
            if (old != null)
                {
                cache.put(key, old);
                }
            var events = new CopyOnWriteArrayList<String>();
            var listener = new SimpleMapListener<SimplePartitionKey, String>()
                    .addEventHandler(e -> events.add(e.getOldValue() + " -> " + e.getNewValue()));
            cache.addMapListener(listener, key, false);

            Member primary = service.getPartitionOwner(partition);
            Member backup  = service.getBackupOwner(partition, 1);
            int owner = primary.getId();
            int version = service.getPartitionConfig(partition).getVersion();
            var victim = "first".equals(primary.getMemberName()) ? first : second;
            var attempts = new CopyOnWriteArrayList<Attempt>();
            var original = service.getMessagePublisher();
            intercept(service, message ->
                {
                if (message instanceof PartitionedCache.PutRequest request)
                    {
                    long poll = request.getFromPollId();
                    if (attempts.isEmpty())
                        {
                        mark(dir, "drop-" + owner + "-" + (poll & 0xFFFFFFL));
                        }
                    attempts.add(new Attempt(request.getRequestContext().getRequestSUID(), poll,
                            request.getToMemberSet().getFirstId()));
                    }
                return false;
                });

            var put = new FutureTask<>(() -> cache.put(key, "green"));
            Thread.ofPlatform().daemon().start(put);
            await("successful response", () -> put.isDone() || (!attempts.isEmpty()
                    && Files.exists(dir.resolve("dropped-" + owner + "-" + (attempts.getFirst().poll() & 0xFFFFFFL)))));
            if (put.isDone())
                {
                throw new AssertionError("Missed reply boundary: " + put.get() + " " + attempts);
                }
            expect(1, attempts.size());
            expect(owner, attempts.getFirst().owner());
            expect("green", cache.invoke(key, new CheckIndex()));
            await("event", () -> !events.isEmpty());
            expect(primary, service.getPartitionOwner(partition));
            expect(backup, service.getBackupOwner(partition, 1));
            expect(false, Files.exists(dir.resolve("sent-" + owner + "-" + partition)));
            expect(false, put.isDone());
            System.out.println("Applied and indexed, reply dropped: " + attempts + " events=" + events);

            if (scheduled)
                {
                var survivor = victim == first ? second : first;
                survivor.probe(attempts.getFirst().suid(), pending);
                var checked = dir.resolve("checked-" + backup.getId());
                await("backup without result", () -> Files.exists(checked) || !survivor.process.isAlive());
                expect(true, Files.exists(checked));
                expect(backup, service.getBackupOwner(partition, 1));
                expect(primary, service.getPartitionOwner(partition));
                expect(false, put.isDone());
                }
            victim.leave(mode);
            String result = put.get(60, TimeUnit.SECONDS);
            service.setMessagePublisher(original);
            System.out.println("Returned " + result + " after " + attempts);
            await("new primary", () -> backup.equals(service.getPartitionOwner(partition)));
            if (mode.equals("transfer"))
                {
                await("transfer commit", () -> Files.exists(dir.resolve("sent-" + owner + "-" + partition)));
                if (scheduled)
                    {
                    var sent = dir.resolve("decorated-" + owner + "-" + pending);
                    var received = dir.resolve("received-" + backup.getId() + "-" + pending);
                    expect(Long.parseLong(Files.readString(sent)) + 1, Long.parseLong(Files.readString(received)));
                    int current = service.getPartitionConfig(partition).getVersion();
                    expect(true, current > version);
                    System.out.println("Ownership version " + version + " -> " + current);
                    }
                }
            boolean replay = !scheduled || mode.equals("transfer");
            expect(replay ? old : "green", result);
            var retry = attempts.getLast();
            expect(backup.getId(), retry.owner());
            expect(true, attempts.size() >= 2);
            expect(1L, attempts.stream().map(Attempt::suid).distinct().count());
            expect((long) attempts.size(), attempts.stream().map(Attempt::poll).distinct().count());
            expect(replay, Files.exists(dir.resolve("replay-" + retry.owner() + "-" + (retry.poll() & 0xFFFFFFL))));
            expect("green", cache.invoke(key, new CheckIndex()));

            // the update to gold marks the end of the observation window
            expect("green", cache.put(key, "gold"));
            await("marker event", () -> events.contains("green -> gold"));
            expect(replay ? List.of(old + " -> green", "green -> gold")
                    : List.of(old + " -> green", "green -> green", "green -> gold"), events);
            cache.removeMapListener(listener, key);
            System.out.println(mode + " verified: " + (replay ? "replay" : "second put")
                    + " on " + backup.getMemberName()
                    + ", index green, events=" + events);
            }
        finally
            {
            try (var files = Files.list(dir))
                {
                for (Path file : files.toList())
                    {
                    Files.delete(file);
                    }
                }
            Files.delete(dir);
            }
        }

    public static class CheckIndex implements InvocableMap.EntryProcessor<SimplePartitionKey, String, String>
        {
        @Override
        public String process(InvocableMap.Entry<SimplePartitionKey, String> entry)
            {
            var binary = entry.asBinaryEntry();
            var index  = binary.getIndexMap().get(IdentityExtractor.INSTANCE);
            var values = index.getIndexContents();
            expect(Set.of("green"), values.keySet());
            expect(Set.of(binary.getBinaryKey()), values.get("green"));
            return entry.getValue();
            }
        }

    @SuppressWarnings("unchecked")
    private static void intercept(PartitionedCache service, Predicate<Message> discard)
        {
        MessagePublisher<Message, Member> publisher = service.getMessagePublisher();
        service.setMessagePublisher(new MessagePublisher<Message, Member>()
            {
            public boolean post(Message message)
                {
                return discard.test(message) || publisher.post(message);
                }

            public void flush()
                {
                publisher.flush();
                }

            public long drainOverflow(Set<Member> members, long millis) throws InterruptedException
                {
                return publisher.drainOverflow(members, millis);
                }
            });
        }

    private static boolean ready(Path dir, Member member)
        {
        return member != null && Files.exists(dir.resolve("ready-" + member.getId()));
        }

    private static void mark(Path dir, String name)
        {
        mark(dir, name, "");
        }

    private static void mark(Path dir, String name, String value)
        {
        try
            {
            Files.writeString(dir.resolve(name), value);
            }
        catch (IOException e)
            {
            throw new IllegalStateException(e);
            }
        }

    private static void await(String step, BooleanSupplier done) throws InterruptedException
        {
        long start = System.nanoTime();
        while (!done.getAsBoolean())
            {
            if (System.nanoTime() - start > TimeUnit.SECONDS.toNanos(40))
                {
                throw new AssertionError("Timed out waiting for " + step);
                }
            Thread.sleep(25);
            }
        }

    private static void expect(Object expected, Object actual)
        {
        if (!Objects.equals(expected, actual))
            {
            throw new AssertionError("Expected " + expected + ", got " + actual);
            }
        }

    private static class Storage implements AutoCloseable
        {
        Storage(String name, Path dir, int caller) throws IOException
            {
            process = new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                    "-cp", System.getProperty("java.class.path"),
                    "-Dcoherence.cluster=" + System.getProperty("coherence.cluster"),
                    "-Dcoherence.clusterport=" + System.getProperty("coherence.clusterport"),
                    "-Dcoherence.distributed.asyncbackup=" + System.getProperty("coherence.distributed.asyncbackup"),
                    "-Dcoherence.member=" + name, LostReplyTrace.class.getName(), "storage",
                    dir.toString(), Integer.toString(caller)).inheritIO()
                    .redirectInput(ProcessBuilder.Redirect.PIPE).start();
            }

        void probe(long suid, boolean pending) throws IOException
            {
            var commands = new DataOutputStream(process.getOutputStream());
            commands.writeByte(CHECK_BACKUP);
            commands.writeLong(suid);
            commands.writeBoolean(pending);
            commands.flush();
            }

        void leave(String mode) throws Exception
            {
            if (mode.equals("crash"))
                {
                process.destroyForcibly().waitFor();
                }
            else
                {
                process.getOutputStream().close();
                }
            }

        public void close() throws Exception
            {
            if (process.isAlive())
                {
                process.getOutputStream().close();
                if (!process.waitFor(10, TimeUnit.SECONDS))
                    {
                    process.destroyForcibly().waitFor();
                    }
                }
            }

        private final Process process;
        }
    }
