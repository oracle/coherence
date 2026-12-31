/*
 * Copyright (c) 2026, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */
package cache;

import com.tangosol.coherence.component.net.Message;
import com.tangosol.coherence.component.util.SafeService;
import com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.partitionedService.PartitionedCache;
import com.tangosol.internal.net.cache.ValueCompression.StoredValue;
import com.tangosol.internal.util.MessagePublisher;
import com.tangosol.net.CacheFactory;
import com.tangosol.net.Member;
import com.tangosol.net.NamedCache;
import com.tangosol.util.Binary;
import com.tangosol.util.ExternalizableHelper;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Arrays;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BooleanSupplier;
import java.util.function.Predicate;
import jdk.jfr.Configuration;
import jdk.jfr.Recording;

/**
 * Stop the primary after both backups saved the result and its reply was discarded.
 *
 * @author Aleks Seovic  2026.12.29
 * @since 27.01
 */
@SuppressWarnings({"rawtypes", "unchecked"})
public class CompressionRetryMember
    {
    public static void main(String[] args) throws Exception
        {
        Path dir=Path.of(args[0]); int ordinal=Integer.parseInt(args[1]);
        try (Recording recording=new Recording(Configuration.getConfiguration("profile")))
            {
            recording.enable("jdk.DataLoss");
            recording.enable("jdk.MethodTrace").with("filter",
                "com.tangosol.internal.net.cache.ValueCompression::encode;com.tangosol.internal.net.cache.ValueCompression::decode;com.tangosol.internal.net.cache.ValueCompression::decodeReadBlock")
                .withThreshold(Duration.ZERO).withStackTrace();
            recording.setDestination(dir.resolve(ordinal+".jfr")); recording.start();
            try
                {
                NamedCache<Integer,byte[]> cache=CacheFactory.getCache("pressure");
                PartitionedCache service=(PartitionedCache)((SafeService)cache.getCacheService()).getService();
                int local=service.getThisMember().getId();
                if (ordinal>=2 && Boolean.getBoolean("retry.delay.backup"))
                    delayBackupApplication(service,dir,ordinal);
                AtomicBoolean dropped=new AtomicBoolean();
                intercept(service, message ->
                    {
                    if (message instanceof PartitionedCache.Response response)
                        {
                        long poll=response.getToPollId() & 0xFFFFFFL;
                        if (Files.exists(dir.resolve("drop-"+local+"-"+poll)) && dropped.compareAndSet(false,true))
                            {mark(dir,"dropped",Long.toString(poll));return true;}
                        if (StackWalker.getInstance().walk(frames -> frames.anyMatch(f ->
                            f.getClassName().equals(PartitionedCache.class.getName()) && f.getMethodName().equals("postPriorResult"))))
                            mark(dir,"replayed",Integer.toString(local));
                        }
                    return false;
                    });
                mark(dir,"ready-"+ordinal,Integer.toString(local));
                await(() -> Files.exists(dir.resolve("ready-0")) && Files.exists(dir.resolve("ready-1")) && Files.exists(dir.resolve("ready-2")) && Files.exists(dir.resolve("ready-3")),"ready");
                await(() -> service.getOwnershipEnabledMembers().size()==3 && service.calculateUnbalanced()==0,"balance");
                if (ordinal>0)
                    {
                    await(() -> service.getOwnershipEnabledMembers().stream().allMatch(m ->
                        service.getStorage("pressure").canTransferStoredValues((com.tangosol.net.Member)m)),"stored negotiation");
                    mark(dir,"negotiated-"+ordinal,"");
                    }
                await(() -> Files.exists(dir.resolve("negotiated-1")) && Files.exists(dir.resolve("negotiated-2"))
                        && Files.exists(dir.resolve("negotiated-3")),"all negotiated");
                if (ordinal==0)
                    run(cache,service,dir);
                else
                    {
                    await(() -> Files.exists(dir.resolve("operation")),"operation");
                    String[] fields=Files.readString(dir.resolve("operation")).split(" ");
                    int key=Integer.parseInt(fields[1]); long suid=Long.parseLong(fields[0]);
                    await(() -> Files.exists(dir.resolve("dropped")),"discarded reply");
                    if (ordinal>=2)
                        {
                        // delivery can be acknowledged before the backup saves the result
                        await(() ->
                            {
                            boolean saved=hasSavedResult(service,key,suid);
                            if (!saved && Boolean.getBoolean("retry.delay.backup") && Files.exists(dir.resolve("held-"+ordinal)))
                                mark(dir,"checked-"+ordinal,"");
                            return saved;
                            },"saved backup result");
                        verifySaved(service,key,suid);
                        mark(dir,"backup-"+ordinal,"");
                        await(() -> Files.exists(dir.resolve("done")),"done");
                        }
                    else
                        {
                        await(() -> Files.exists(dir.resolve("leave")),"leave");
                        if (System.getProperty("retry.mode").equals("crash"))
                            {
                            recording.stop();
                            System.out.println("RETRY PASS primary halted after saved result");
                            System.out.flush(); Runtime.getRuntime().halt(0);
                            }
                        service.shutdown();
                        }
                    }
                System.out.println("RETRY PASS member="+ordinal);
                }
            finally
                {
                if (Boolean.getBoolean("retry.delay.backup")) mark(dir,"release-"+ordinal,"");
                CacheFactory.shutdown();
                if (recording.getState()==jdk.jfr.RecordingState.RUNNING) recording.stop();
                }
            }
        }

    private static void run(NamedCache<Integer,byte[]> cache, PartitionedCache service, Path dir) throws Exception
        {
        int victim=Integer.parseInt(Files.readString(dir.resolve("ready-1")));
        int key=java.util.stream.IntStream.range(0,10000).filter(k -> service.getPartitionOwner(service.getKeyPartition((Binary) service.getBackingMapManager().getContext().getKeyToInternalConverter().convert(k))).getId()==victim)
                .findFirst().orElseThrow();
        byte[] old=Boolean.getBoolean("retry.present") ? value(3) : null;
        // indexing needs the logical event on the primary, so its exact old result
        // can use the existing old-value marker; without an index it is explicit
        if (Boolean.getBoolean("retry.indexed")) cache.addIndex(CompressionPressureMember.Field.BUCKET,false,null);
        if (old!=null) cache.put(key,old);
        var attempts=new CopyOnWriteArrayList<long[]>();
        intercept(service,message ->
            {
            if (message instanceof PartitionedCache.PutRequest put)
                {
                long suid=put.getRequestContext().getRequestSUID();long poll=put.getFromPollId();
                if (attempts.isEmpty())
                    {
                    mark(dir,"drop-"+victim+"-"+(poll & 0xFFFFFFL),"");
                    mark(dir,"operation",suid+" "+key);
                    }
                attempts.add(new long[]{suid,poll});
                }
            return false;
            });
        FutureTask<byte[]> write=new FutureTask<>(() -> cache.put(key,value(5)));
        Thread.ofPlatform().daemon().start(write);
        await(() -> Files.exists(dir.resolve("dropped")) || write.isDone(),"response");
        require(!write.isDone(),"reply was not discarded");
        await(() -> Files.exists(dir.resolve("backup-2")) && Files.exists(dir.resolve("backup-3")),"both backup results");
        mark(dir,"leave","");
        require(Arrays.equals(old,write.get(90,TimeUnit.SECONDS)),"wrong retried old value");
        require(Arrays.equals(value(5),cache.get(key)),"wrong new value");
        require(attempts.size()>=2,"no retry");
        require(attempts.stream().allMatch(a -> a[0]==attempts.getFirst()[0]),"changed request SUID");
        require(attempts.getFirst()[1]!=attempts.getLast()[1],"poll not retried");
        await(() -> Files.exists(dir.resolve("replayed")),"saved result replay");
        mark(dir,"done","");
        }

    private static void verifySaved(PartitionedCache service,int key,long suid)
        {
        Binary bin=(Binary)service.getBackingMapManager().getContext().getKeyToInternalConverter().convert(key);
        var pending=service.getPendingResultInfo(suid);
        PartitionedCache.ResultInfo info;
        synchronized(pending) {info=(PartitionedCache.ResultInfo)pending.get(suid);}
        require(info!=null,"missing result");
        synchronized(info)
            {
            var map=(java.util.Map)info.getPartitionResultMap().get(service.getKeyPartition(bin));
            require(map!=null && map.containsKey(bin),"missing key result");
            Object result=map.get(bin);
            require(!Boolean.getBoolean("retry.present") ? result==null : Boolean.getBoolean("retry.indexed")
                    ? result instanceof StoredValue s && s.isCompressed() : result instanceof Binary,
                    "unexpected backup result representation: "+(result==null ? "null" : result.getClass().getName()+" compressed="+(result instanceof StoredValue s && s.isCompressed())));
            }
        }

    private static boolean hasSavedResult(PartitionedCache service,int key,long suid)
        {
        Binary bin=(Binary)service.getBackingMapManager().getContext().getKeyToInternalConverter().convert(key);
        var pending=service.getPendingResultInfo(suid);
        PartitionedCache.ResultInfo info;
        synchronized(pending) {info=(PartitionedCache.ResultInfo)pending.get(suid);}
        if (info==null) return false;
        synchronized(info)
            {
            var map=(java.util.Map)info.getPartitionResultMap().get(service.getKeyPartition(bin));
            // a saved null is a result too; only an absent key is still pending
            return map!=null && map.containsKey(bin);
            }
        }

    /** Hold application after forwarding the ordinary backup acknowledgement. */
    private static void delayBackupApplication(PartitionedCache service,Path dir,int ordinal)
        {
        MessagePublisher<Message,Member> original=service.getMessagePublisher();
        AtomicBoolean held=new AtomicBoolean();
        service.setMessagePublisher(new MessagePublisher<Message,Member>()
            {
            public boolean post(Message message)
                {
                if (message instanceof PartitionedCache.BackupSingleRequest backup
                        && backup.getRequestContext()!=null && Files.exists(dir.resolve("operation")))
                    {
                    try
                        {
                        long suid=Long.parseLong(Files.readString(dir.resolve("operation")).split(" ")[0]);
                        if (backup.getRequestContext().getRequestSUID()==suid)
                            mark(dir,"delay-"+backup.getToMemberSet().getFirstId()+"-"+(backup.getFromPollId() & 0xFFFFFFL),Long.toString(suid));
                        }
                    catch (java.io.IOException e) {throw new java.io.UncheckedIOException(e);}
                    }
                boolean posted=original.post(message);
                if (message instanceof com.tangosol.coherence.component.util.daemon.queueProcessor.service.Grid.Response response
                        && Files.exists(dir.resolve("delay-"+service.getThisMember().getId()+"-"+(response.getToPollId() & 0xFFFFFFL)))
                        && held.compareAndSet(false,true))
                    {
                    original.flush();
                    mark(dir,"held-"+ordinal,message.getClass().getName());
                    await(() -> Files.exists(dir.resolve("checked-"+ordinal)) || Files.exists(dir.resolve("release-"+ordinal)),
                            "saved-result check before application");
                    }
                return posted;
                }
            public void flush() {original.flush();}
            public long drainOverflow(Set<Member> members,long millis) throws InterruptedException {return original.drainOverflow(members,millis);}
            });
        }

    /** The pressure suite separately verifies store callbacks; this fixture holds queued versions. */
    public static class Store implements com.tangosol.net.cache.BinaryEntryStore
        {
        public void load(com.tangosol.util.BinaryEntry entry) {}
        public void loadAll(Set entries) {}
        public void store(com.tangosol.util.BinaryEntry entry) {}
        public void storeAll(Set entries) {}
        public void erase(com.tangosol.util.BinaryEntry entry) {}
        public void eraseAll(Set entries) {}
        }

    private static byte[] value(int marker) {byte[] b=new byte[262144];Arrays.fill(b,(byte)marker);return b;}
    private static void mark(Path dir,String name,String value)
        {
        try
            {
            Path temp=Files.createTempFile(dir,"mark-",".tmp");Files.writeString(temp,value);
            Files.move(temp,dir.resolve(name),java.nio.file.StandardCopyOption.REPLACE_EXISTING,java.nio.file.StandardCopyOption.ATOMIC_MOVE);
            }
        catch(java.io.IOException e) {throw new java.io.UncheckedIOException(e);}
        }
    private static void await(BooleanSupplier condition,String label)
        {
        long end=System.nanoTime()+TimeUnit.SECONDS.toNanos(90);
        while(!condition.getAsBoolean())
            {
            require(System.nanoTime()<end,"timeout "+label);
            try {Thread.sleep(20);} catch(InterruptedException e) {Thread.currentThread().interrupt();throw new AssertionError(e);}
            }
        }
    private static void require(boolean value,String reason) {if(!value)throw new AssertionError(reason);}
    private static void intercept(PartitionedCache service,Predicate<Message> discard)
        {
        MessagePublisher<Message,Member> original=service.getMessagePublisher();
        service.setMessagePublisher(new MessagePublisher<Message,Member>()
            {
            public boolean post(Message message) {return discard.test(message) || original.post(message);}
            public void flush() {original.flush();}
            public long drainOverflow(Set<Member> members,long millis) throws InterruptedException {return original.drainOverflow(members,millis);}
            });
        }
    }
