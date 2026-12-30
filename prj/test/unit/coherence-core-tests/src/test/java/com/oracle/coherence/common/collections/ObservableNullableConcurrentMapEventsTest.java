/*
 * Copyright (c) 2026, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */

package com.oracle.coherence.common.collections;

import com.tangosol.util.Filter;
import com.tangosol.util.InvocableMapHelper;
import com.tangosol.util.MapEvent;
import com.tangosol.util.MapIndex;
import com.tangosol.util.ValueExtractor;
import com.tangosol.util.extractor.IdentityExtractor;
import com.tangosol.util.listener.SimpleMapListener;

import java.util.AbstractMap.SimpleEntry;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;

import org.junit.Test;

import static org.junit.Assert.*;

/**
 * Event and mutation-path regressions for the nullable concurrent map.
 *
 * @author Aleksandar Seovic  2026.12.30
 * @since 27.01
 */
public class ObservableNullableConcurrentMapEventsTest
    {
    @Test
    public void shouldNotifyKeySetMutations()
        {
        check("key add", m -> m.keySet().add("new"), 1);
        check("key add existing", m -> m.keySet().add("a"), 0);
        check("key add existing null", m -> m.keySet().add("nil"), 0);
        check("key addAll", m -> m.keySet().addAll(Arrays.asList("a", "new", "new2")), 2);
        check("key remove", m -> m.keySet().remove("a"), 1);
        check("key remove null value", m -> m.keySet().remove("nil"), 1);
        check("key remove null key", m -> m.keySet().remove(null), 1);
        check("key remove absent", m -> m.keySet().remove("absent"), 0);
        check("key removeAll small", m -> m.keySet().removeAll(Collections.singleton("a")), 1);
        check("key removeAll large", m -> m.keySet().removeAll(Arrays.asList("a", "b", "nil", null, "absent")), 4);
        check("key removeAll self", m -> m.keySet().removeAll(m.keySet()), 4);
        check("key retainAll", m -> m.keySet().retainAll(Arrays.asList("a", null)), 2);
        check("key retainAll self", m -> m.keySet().retainAll(m.keySet()), 0);
        check("key removeIf", m -> m.keySet().removeIf(k -> k == null || k.equals("nil")), 2);
        check("key removeIf false", m -> m.keySet().removeIf(k -> false), 0);
        check("key iterator", m -> { Iterator<String> i = m.keySet().iterator(); i.next(); i.remove(); return null; }, 1);
        check("key clear", m -> { m.keySet().clear(); return null; }, 4);
        }

    @Test
    public void shouldNotifyValuesMutations()
        {
        check("value remove", m -> m.values().remove("one"), 1);
        check("value remove null", m -> m.values().remove(null), 1);
        check("value remove absent", m -> m.values().remove("absent"), 0);
        check("value removeAll", m -> m.values().removeAll(Arrays.asList("one", null)), 3);
        check("value removeAll self", m -> m.values().removeAll(m.values()), 4);
        check("value retainAll", m -> m.values().retainAll(Collections.singleton("one")), 2);
        check("value retainAll self", m -> m.values().retainAll(m.values()), 0);
        check("value removeIf", m -> m.values().removeIf(v -> Objects.equals(v, "one")), 2);
        check("value removeIf false", m -> m.values().removeIf(v -> false), 0);
        check("value iterator", m -> { Iterator<String> i = m.values().iterator(); i.next(); i.remove(); return null; }, 1);
        check("value clear", m -> { m.values().clear(); return null; }, 4);
        }

    @Test
    public void shouldNotifyEntrySetMutations()
        {
        check("entry add", m -> m.entrySet().add(new SimpleEntry<>("new", "two")), 1);
        check("entry add null", m -> m.entrySet().add(new SimpleEntry<>("new", null)), 1);
        check("entry add existing", m -> m.entrySet().add(new SimpleEntry<>("a", "two")), 1);
        check("entry add existing null", m -> m.entrySet().add(new SimpleEntry<>("nil", "two")), 1);
        check("entry add equal", m -> m.entrySet().add(new SimpleEntry<>("a", "one")), 1);
        check("entry addAll", m -> m.entrySet().addAll(Arrays.asList(new SimpleEntry<>("a", "two"),
                null, new SimpleEntry<>("new", null))), 2);
        check("entry remove", m -> m.entrySet().remove(new SimpleEntry<>("a", "one")), 1);
        check("entry remove null value", m -> m.entrySet().remove(new SimpleEntry<>("nil", null)), 1);
        check("entry remove null key", m -> m.entrySet().remove(new SimpleEntry<>(null, "three")), 1);
        check("entry remove mismatch", m -> m.entrySet().remove(new SimpleEntry<>("a", "wrong")), 0);
        check("entry remove absent null", m -> m.entrySet().remove(new SimpleEntry<>("absent", null)), 0);
        check("entry remove wrong type", m -> m.entrySet().remove("a"), 0);
        check("entry removeAll", m -> m.entrySet().removeAll(Arrays.asList(
                new SimpleEntry<>("a", "one"), new SimpleEntry<>("nil", null))), 2);
        check("entry removeAll self", m -> m.entrySet().removeAll(m.entrySet()), 4);
        check("entry retainAll", m -> m.entrySet().retainAll(Collections.singleton(new SimpleEntry<>("a", "one"))), 3);
        check("entry retainAll self", m -> m.entrySet().retainAll(m.entrySet()), 0);
        check("entry removeIf", m -> m.entrySet().removeIf(e -> e.getValue() == null), 1);
        check("entry removeIf false", m -> m.entrySet().removeIf(e -> false), 0);
        check("entry iterator", m -> { Iterator<Map.Entry<String, String>> i = m.entrySet().iterator(); i.next(); i.remove(); return null; }, 1);
        check("entry clear", m -> { m.entrySet().clear(); return null; }, 4);
        }

    @Test
    @SuppressWarnings("unchecked")
    public void shouldNotifyEveryWriteThroughEntryPath()
        {
        check("iterator setValue", m -> m.entrySet().iterator().next().setValue("two"), 1);
        check("array setValue", m -> ((Map.Entry<String, String>) m.entrySet().toArray()[0]).setValue("two"), 1);
        check("typed array setValue", m -> m.entrySet().toArray(new Map.Entry[0])[0].setValue(null), 1);
        check("array generator setValue", m -> m.entrySet().toArray(Map.Entry[]::new)[0].setValue("two"), 1);
        check("stream setValue", m -> m.entrySet().stream().findFirst().get().setValue("two"), 1);
        check("parallel stream setValue", m -> { m.entrySet().parallelStream().forEach(e -> e.setValue("two")); return null; }, 4);
        check("spliterator setValue", m -> { m.entrySet().spliterator().forEachRemaining(e -> e.setValue("two")); return null; }, 4);
        check("iterator forEachRemaining", m -> { m.entrySet().iterator().forEachRemaining(e -> e.setValue("two")); return null; }, 4);
        check("collection forEach", m -> { m.entrySet().forEach(e -> e.setValue("two")); return null; }, 4);
        }

    @Test
    public void shouldNotifyDirectMutations()
        {
        check("put insert", m -> m.put("new", "two"), 1);
        check("put update", m -> m.put("a", "two"), 1);
        check("put equal", m -> m.put("a", "one"), 1);
        check("put null", m -> m.put("nil", null), 1);
        check("putAll", m -> { m.putAll(seed()); return null; }, 4);
        check("putIfAbsent insert", m -> m.putIfAbsent("new", null), 1);
        check("putIfAbsent existing null", m -> m.putIfAbsent("nil", "two"), 0);
        check("remove", m -> m.remove("a"), 1);
        check("remove null", m -> m.remove("nil"), 1);
        check("remove absent", m -> m.remove("absent"), 0);
        check("conditional remove null", m -> m.remove("nil", null), 1);
        check("conditional remove mismatch", m -> m.remove("a", "wrong"), 0);
        check("replace", m -> m.replace("a", "two"), 1);
        check("replace null", m -> m.replace("nil", "two"), 1);
        check("replace absent", m -> m.replace("absent", "two"), 0);
        check("conditional replace", m -> m.replace("nil", null, "two"), 1);
        check("conditional replace mismatch", m -> m.replace("a", "wrong", "two"), 0);
        check("replaceAll", m -> { m.replaceAll((k, v) -> "two"); return null; }, 4);
        check("clear", m -> { m.clear(); return null; }, 4);
        }

    @Test
    public void shouldNotifyComputeMutationsIncludingNullMappings()
        {
        check("computeIfAbsent insert", m -> m.computeIfAbsent("new", k -> "two"), 1);
        check("computeIfAbsent existing null", m -> m.computeIfAbsent("nil", k -> "two"), 0);
        check("computeIfAbsent null result", m -> m.computeIfAbsent("new", k -> null), 0);
        check("computeIfPresent update", m -> m.computeIfPresent("nil", (k, v) -> "two"), 1);
        check("computeIfPresent remove", m -> m.computeIfPresent("nil", (k, v) -> null), 1);
        check("computeIfPresent absent", m -> m.computeIfPresent("absent", (k, v) -> "two"), 0);
        check("compute insert", m -> m.compute("new", (k, v) -> "two"), 1);
        check("compute update", m -> m.compute("a", (k, v) -> "two"), 1);
        check("compute remove", m -> m.compute("a", (k, v) -> null), 1);
        check("compute absent null", m -> m.compute("absent", (k, v) -> null), 0);
        check("compute update null mapping", m -> m.compute("nil", (k, v) -> "two"), 1);
        check("compute delete null mapping", m -> m.compute("nil", (k, v) -> null), 1);
        }

    @Test
    public void shouldNotifyMergeMutationsIncludingNullMappings()
        {
        check("merge insert", m -> m.merge("new", "two", (a, b) -> b), 1);
        check("merge update", m -> m.merge("a", "two", (a, b) -> b), 1);
        check("merge delete", m -> m.merge("a", "two", (a, b) -> null), 1);
        check("merge null mapping", m -> m.merge("nil", "two", (a, b) -> b), 1);
        }

    @Test
    public void shouldPreserveNullResultsFromReplaceAll()
        {
        check("replaceAll null result", m -> { m.replaceAll((k, v) -> null); return null; }, 4);
        }

    @Test
    public void shouldPreserveIteratorAndEntryContracts()
        {
        ObservableNullableConcurrentMap<String, String> map = new ObservableNullableConcurrentMap<>();
        map.put("a", "old");
        List<MapEvent<? extends String, ? extends String>> events = listen(map);
        Iterator<Map.Entry<String, String>> iterator = map.entrySet().iterator();
        assertThrows(IllegalStateException.class, iterator::remove);
        Map.Entry<String, String> entry = iterator.next();
        map.put("a", "replacement");
        assertEquals("old", entry.getValue());
        assertEquals("old", entry.setValue("entry"));
        assertEquals("entry", entry.getValue());
        assertEquals(new SimpleEntry<>("a", "entry"), entry);
        assertEquals(new SimpleEntry<>("a", "entry").hashCode(), entry.hashCode());
        iterator.remove();
        assertThrows(IllegalStateException.class, iterator::remove);
        assertTrue(map.isEmpty());
        assertEquals(3, events.size());
        assertEquals("replacement", events.get(1).getOldValue());
        assertEquals("entry", events.get(2).getOldValue());
        assertEquals("entry", entry.setValue(null));
        assertTrue(map.containsKey("a"));
        assertNull(map.get("a"));
        assertEquals(MapEvent.ENTRY_INSERTED, events.get(3).getId());

        events.clear();
        map.getEntry("a").setValue("detached");
        assertNull(map.get("a"));
        assertTrue(events.isEmpty());
        }

    @Test
    public void shouldRejectUnsupportedAndInvalidMutationsWithoutEvents()
        {
        ObservableNullableConcurrentMap<String, String> map = new ObservableNullableConcurrentMap<>(seed());
        List<MapEvent<? extends String, ? extends String>> events = listen(map);
        assertThrows(UnsupportedOperationException.class, () -> map.values().add("new"));
        assertThrows(UnsupportedOperationException.class, () -> map.values().addAll(Collections.emptyList()));
        assertThrows(NullPointerException.class, () -> map.entrySet().add(null));
        assertThrows(NullPointerException.class, () -> map.keySet().removeIf(null));
        assertThrows(NullPointerException.class, () -> map.values().removeIf(null));
        assertThrows(NullPointerException.class, () -> map.entrySet().removeIf(null));
        assertThrows(IllegalArgumentException.class, () -> map.compute("a", (k, v) -> { throw new IllegalArgumentException(); }));
        assertEquals(seed(), map);
        assertTrue(events.isEmpty());
        map.truncate();
        assertTrue(map.isEmpty());
        assertTrue(events.isEmpty());
        }

    @Test
    public void shouldDeliverToFullLiteKeyAndFilterListenersOnCallingThread()
        {
        ObservableNullableConcurrentMap<String, String> map = new ObservableNullableConcurrentMap<>();
        List<MapEvent<? extends String, ? extends String>> full = listen(map);
        List<MapEvent<? extends String, ? extends String>> keyed = new ArrayList<>();
        List<MapEvent<? extends String, ? extends String>> filtered = new ArrayList<>();
        List<Thread> threads = new ArrayList<>();
        SimpleMapListener<String, String> keyListener = new SimpleMapListener<String, String>().addEventHandler(keyed::add);
        SimpleMapListener<String, String> filterListener = new SimpleMapListener<String, String>().addEventHandler(filtered::add);
        Filter<MapEvent<? extends String, ? extends String>> filter = e -> Objects.equals(e.getKey(), "a");
        map.addMapListener(keyListener, "a", true);
        map.addMapListener(filterListener, filter, false);
        map.addMapListener(new SimpleMapListener<String, String>().addEventHandler(e -> threads.add(Thread.currentThread())));
        map.keySet().add("a");
        map.entrySet().add(new SimpleEntry<>("a", "one"));
        map.values().remove("one");
        assertEquals(3, full.size());
        assertEquals(3, keyed.size());
        assertEquals(3, filtered.size());
        for (int i = 0; i < 3; i++)
            {
            assertEquals(full.get(i).getId(), keyed.get(i).getId());
            assertEquals(full.get(i).getKey(), keyed.get(i).getKey());
            assertEquals(full.get(i).getOldValue(), filtered.get(i).getOldValue());
            assertEquals(full.get(i).getNewValue(), filtered.get(i).getNewValue());
            assertSame(Thread.currentThread(), threads.get(i));
            }
        map.removeMapListener(keyListener, "a");
        map.removeMapListener(filterListener, filter);
        map.keySet().add("a");
        assertEquals(4, full.size());
        assertEquals(3, keyed.size());
        assertEquals(3, filtered.size());
        }

    @Test
    public void shouldKeepExistingListenerExceptionBehavior()
        {
        ObservableNullableConcurrentMap<String, String> map = new ObservableNullableConcurrentMap<>();
        map.addMapListener(new SimpleMapListener<String, String>().addEventHandler(e -> { throw new IllegalStateException("expected-listener-failure-40510992"); }));
        List<MapEvent<? extends String, ? extends String>> events = listen(map);
        map.keySet().add("a");
        map.entrySet().iterator().next().setValue("one");
        map.values().remove("one");
        assertEquals(3, events.size());
        assertTrue(map.isEmpty());
        }

    @Test
    public void shouldPreservePrePublicationReentrantReadTiming()
        {
        ObservableNullableConcurrentMap<String, String> map = new ObservableNullableConcurrentMap<>();
        List<String> observations = new ArrayList<>();
        map.addMapListener(new SimpleMapListener<String, String>().addEventHandler(e ->
            observations.add(e.getId() + ":" + map.containsKey(e.getKey()) + ":" + map.get(e.getKey()))));
        map.keySet().add("a");
        map.entrySet().iterator().next().setValue("one");
        map.keySet().remove("a");
        assertEquals(Arrays.asList("1:false:null", "2:true:null", "3:true:one"), observations);
        }

    @Test
    public void shouldAllowListenerRegistrationChangesDuringViewCallbacks()
        {
        ObservableNullableConcurrentMap<String, String> map = new ObservableNullableConcurrentMap<>();
        List<MapEvent<? extends String, ? extends String>> late = new ArrayList<>();
        SimpleMapListener<String, String> added = new SimpleMapListener<String, String>().addEventHandler(late::add);
        SimpleMapListener<String, String> first = new SimpleMapListener<>();
        first.addEventHandler(e ->
            {
            map.removeMapListener(first);
            map.addMapListener(added);
            });
        map.addMapListener(first);
        map.keySet().add("a");
        assertTrue(late.isEmpty());
        map.entrySet().iterator().next().setValue("one");
        map.keySet().remove("a");
        assertEquals(2, late.size());
        assertEquals(MapEvent.ENTRY_UPDATED, late.get(0).getId());
        assertEquals(MapEvent.ENTRY_DELETED, late.get(1).getId());
        }

    @Test
    public void shouldKeepAnAttachedIndexConsistent()
        {
        ObservableNullableConcurrentMap<String, String> map = new ObservableNullableConcurrentMap<>();
        Map<ValueExtractor, MapIndex> indexes = new HashMap<>();
        ValueExtractor extractor = IdentityExtractor.INSTANCE;
        map.put("a", "one");
        InvocableMapHelper.addIndex(extractor, false, null, map, indexes);
        MapIndex index = indexes.get(extractor);
        map.entrySet().iterator().next().setValue("two");
        assertEquals("two", index.get("a"));
        assertFalse(index.getIndexContents().containsKey("one"));
        assertEquals(Collections.singleton("a"), index.getIndexContents().get("two"));
        map.values().remove("two");
        assertTrue(index.getIndexContents().isEmpty());
        map.keySet().add("a");
        assertEquals(Collections.singleton("a"), index.getIndexContents().get(null));
        map.compute("a", (k, v) -> "three");
        assertFalse(index.getIndexContents().containsKey(null));
        assertEquals(Collections.singleton("a"), index.getIndexContents().get("three"));
        map.entrySet().clear();
        assertTrue(index.getIndexContents().isEmpty());
        InvocableMapHelper.removeIndex(extractor, map, indexes);
        assertTrue(indexes.isEmpty());
        }

    @Test
    public void shouldNotRemoveAReplacementAfterEntryPredicate() throws Exception
        {
        assertConditionalPredicateRemoval(false);
        }

    @Test
    public void shouldNotRemoveAReplacementAfterValuePredicate() throws Exception
        {
        assertConditionalPredicateRemoval(true);
        }

    @Test
    public void shouldPreservePerKeyEventsUnderConcurrentViewAndDirectWrites() throws Exception
        {
        ObservableNullableConcurrentMap<String, String> map = new ObservableNullableConcurrentMap<>();
        List<MapEvent<? extends String, ? extends String>> events = listen(map);
        ExecutorService executor = Executors.newFixedThreadPool(4);
        CountDownLatch start = new CountDownLatch(1);
        List<Future<?>> futures = new ArrayList<>();
        try
            {
            for (int worker = 0; worker < 4; worker++)
                {
                final int nWorker = worker;
                futures.add(executor.submit(() ->
                    {
                    await(start);
                    for (int i = 0; i < 2000; i++)
                        {
                        String key = i % 7 == 0 ? null : "key-" + (i % 16);
                        String value = nWorker + ":" + i;
                        switch (i % 6)
                            {
                            case 0: map.put(key, value); break;
                            case 1: map.keySet().add(key); break;
                            case 2: map.entrySet().add(new SimpleEntry<>(key, value)); break;
                            case 3: map.entrySet().remove(new SimpleEntry<>(key, null)); break;
                            case 4: map.keySet().remove(key); break;
                            default: map.compute(key, (k, v) -> value); break;
                            }
                        }
                    }));
                }
            start.countDown();
            for (Future<?> future : futures)
                {
                future.get(30, TimeUnit.SECONDS);
                }
            assertEquals(map, replay(Collections.emptyMap(), events));
            }
        finally
            {
            executor.shutdownNow();
            assertTrue(executor.awaitTermination(10, TimeUnit.SECONDS));
            }
        }

    private static void assertConditionalPredicateRemoval(boolean values) throws Exception
        {
        ObservableNullableConcurrentMap<String, String> map = new ObservableNullableConcurrentMap<>();
        map.put("a", "old");
        List<MapEvent<? extends String, ? extends String>> events = listen(map);
        CountDownLatch captured = new CountDownLatch(1);
        CountDownLatch replaced = new CountDownLatch(1);
        ExecutorService executor = Executors.newSingleThreadExecutor();
        try
            {
            Future<Boolean> removed = executor.submit(() ->
                {
                if (values)
                    {
                    return map.values().removeIf(v -> { captured.countDown(); await(replaced); return true; });
                    }
                return map.entrySet().removeIf(e -> { captured.countDown(); await(replaced); return true; });
                });
            assertTrue(captured.await(10, TimeUnit.SECONDS));
            map.put("a", "new");
            replaced.countDown();
            assertFalse(removed.get(10, TimeUnit.SECONDS));
            assertEquals("new", map.get("a"));
            assertEquals(1, events.size());
            }
        finally
            {
            replaced.countDown();
            executor.shutdownNow();
            assertTrue(executor.awaitTermination(10, TimeUnit.SECONDS));
            }
        }

    private static void await(CountDownLatch latch)
        {
        try
            {
            assertTrue(latch.await(10, TimeUnit.SECONDS));
            }
        catch (InterruptedException e)
            {
            Thread.currentThread().interrupt();
            throw new AssertionError(e);
            }
        }

    private static void check(String name, Function<NullableConcurrentMap<String, String>, Object> action, int count)
        {
        NullableConcurrentMap<String, String> reference = new NullableConcurrentMap<>(seed());
        ObservableNullableConcurrentMap<String, String> map = new ObservableNullableConcurrentMap<>(seed());
        List<MapEvent<? extends String, ? extends String>> events = listen(map);
        Object expected = action.apply(reference);
        Object actual = action.apply(map);
        assertEquals(name + " return", expected, actual);
        assertEquals(name + " mappings", reference, map);
        assertEquals(name + " count", count, events.size());
        assertEquals(name + " event replay", map, replay(seed(), events));
        }

    private static List<MapEvent<? extends String, ? extends String>> listen(ObservableNullableConcurrentMap<String, String> map)
        {
        List<MapEvent<? extends String, ? extends String>> events = Collections.synchronizedList(new ArrayList<>());
        map.addMapListener(new SimpleMapListener<String, String>().addEventHandler(events::add));
        return events;
        }

    private static Map<String, String> replay(Map<String, String> initial, List<MapEvent<? extends String, ? extends String>> events)
        {
        Map<String, String> replay = new HashMap<>(initial);
        for (MapEvent<? extends String, ? extends String> event : events)
            {
            String key = event.getKey();
            if (event.getId() == MapEvent.ENTRY_INSERTED)
                {
                assertFalse("insert existing " + key, replay.containsKey(key));
                assertNull(event.getOldValue());
                replay.put(key, event.getNewValue());
                }
            else
                {
                assertTrue("update/delete absent " + key, replay.containsKey(key));
                assertEquals("old value " + key, replay.get(key), event.getOldValue());
                if (event.getId() == MapEvent.ENTRY_UPDATED)
                    {
                    replay.put(key, event.getNewValue());
                    }
                else
                    {
                    assertEquals(MapEvent.ENTRY_DELETED, event.getId());
                    assertNull(event.getNewValue());
                    replay.remove(key);
                    }
                }
            }
        return replay;
        }

    private static Map<String, String> seed()
        {
        Map<String, String> seed = new HashMap<>();
        seed.put("a", "one");
        seed.put("b", "one");
        seed.put("nil", null);
        seed.put(null, "three");
        return seed;
        }
    }
