/*
 * Copyright (c) 2000, 2026, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */

package com.oracle.coherence.common.collections;

import com.oracle.coherence.common.base.Holder;
import com.oracle.coherence.common.base.Nullable;
import com.oracle.coherence.common.base.SimpleHolder;

import com.tangosol.util.Base;
import com.tangosol.util.Filter;
import com.tangosol.util.MapEvent;
import com.tangosol.util.MapListener;
import com.tangosol.util.MapListenerSupport;
import com.tangosol.util.ObservableMap;

import java.util.AbstractCollection;
import java.util.AbstractMap.SimpleEntry;
import java.util.AbstractSet;
import java.util.Collection;
import java.util.Iterator;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

import java.util.function.BiFunction;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.function.Supplier;

/**
 * An {@link ObservableMap} implementation that extends the
 * {@link NullableConcurrentMap}.
 * <p>
 * This map implements the {@link ObservableMap} interface, meaning it provides
 * event notifications to all registered listeners for each insert, update and
 * delete.
 * Mutations through its collection views use the same notification path as
 * direct map mutations. Notifications are synchronous and occur within the
 * atomic mutation, before the new mapping is published. Listeners should use
 * the event's old and new values rather than re-reading the map, and must not
 * perform mutating reentrant calls on this map.
 *
 * @since 24.03
 * @author Aleks Seovic  2024.01.12
 */
public class ObservableNullableConcurrentMap<K, V>
        extends NullableConcurrentMap<K, V>
        implements ObservableMap<K, V>
    {
    // ----- constructors ---------------------------------------------------

    /**
     * Construct a new, empty map with the default initial table size (16).
     */
    public ObservableNullableConcurrentMap()
        {
        super();
        }

    /**
     * Construct a new, empty map with an initial table size
     * accommodating the specified number of elements without the need
     * to dynamically resize.
     *
     * @param cInitialCapacity  the initial capacity
     *
     * @throws IllegalArgumentException if the initial capacity is negative
     */
    public ObservableNullableConcurrentMap(int cInitialCapacity)
        {
        super(cInitialCapacity);
        }

    /**
     * Construct a new, empty map with an initial table size based on
     * the given number of elements ({@code initialCapacity}) and
     * initial table density ({@code loadFactor}).
     *
     * @param cInitialCapacity  the initial capacity
     * @param flLoadFactor      the load factor (table density)
     *
     * @throws IllegalArgumentException  if the initial capacity is negative
     *                                   or the load factor is non-positive
     */
    public ObservableNullableConcurrentMap(int cInitialCapacity, float flLoadFactor)
        {
        super(cInitialCapacity, flLoadFactor);
        }

    /**
     * Construct a new map with the same mappings as the given map.
     *
     * @param map  the map to construct this map from
     */
    public ObservableNullableConcurrentMap(Map<? extends K, ? extends V> map)
        {
        super(map);
        }

    // ----- Map interface --------------------------------------------------

    public V put(K key, V value)
        {
        return Nullable.get(putEntry(key, value));
        }

    public void putAll(Map<? extends K, ? extends V> map)
        {
        if (f_listenerSupport == null)
            {
            // called from parent constructor; events will not be dispatched
            super.putAll(map);
            }
        else
            {
            for (Entry<? extends K, ? extends V> e : map.entrySet())
                {
                put(e.getKey(), e.getValue());
                }
            }
        }

    public V putIfAbsent(K key, V value)
        {
        Holder<Boolean> fInserted = new SimpleHolder<>(false);

        Nullable<V> result = getMap().computeIfAbsent(Nullable.of(key), k ->
            {
            fInserted.set(true);
            dispatchEvent(() -> new MapEvent<>(this, MapEvent.ENTRY_INSERTED, key, null, value));
            return Nullable.of(value);
            });

        return fInserted.get() ? null : result.get();
        }

    public V remove(Object oKey)
        {
        return Nullable.get(removeEntry(oKey));
        }

    public boolean remove(Object key, Object value)
        {
        Holder<Boolean> result = new SimpleHolder<>(false);

        getMap().compute((Nullable<K>) Nullable.of(key), (k, v) ->
            {
            if (v != null && Objects.equals(v.get(), value))
                {
                result.set(true);
                dispatchEvent(() -> new MapEvent<>(this, MapEvent.ENTRY_DELETED, k.get(), v.get(), null));
                return null;
                }
            return v;
            });

        return result.get();
        }

    public void replaceAll(BiFunction<? super K, ? super V, ? extends V> function)
        {
        Objects.requireNonNull(function);

        for (K key : keySet())
            {
            getMap().computeIfPresent(Nullable.of(key), (k, v) ->
                {
                V value = function.apply(k.get(), v.get());
                dispatchEvent(() -> new MapEvent<>(this, MapEvent.ENTRY_UPDATED, k.get(), v.get(), value));
                return Nullable.of(value);
                });
            }
        }

    public boolean replace(K key, V oldValue, V newValue)
        {
        Holder<Boolean> result = new SimpleHolder<>(false);

        getMap().compute(Nullable.of(key), (k, v) ->
            {
            if (v != null && Objects.equals(v.get(), oldValue))
                {
                result.set(true);
                dispatchEvent(() -> new MapEvent<>(this, MapEvent.ENTRY_UPDATED, k.get(), v.get(), newValue));
                return Nullable.of(newValue);
                }
            return v;
            });

        return result.get();
        }

    public V replace(K key, V value)
        {
        Holder<V> result = new SimpleHolder<>();

        getMap().compute(Nullable.of(key), (k, v) ->
            {
            if (v != null)
                {
                result.set(v.get());
                dispatchEvent(() -> new MapEvent<>(this, MapEvent.ENTRY_UPDATED, k.get(), v.get(), value));
                return Nullable.of(value);
                }
            return v;
            });

        return result.get();
        }

    public V computeIfAbsent(K key, Function<? super K, ? extends V> mappingFunction)
        {
        Objects.requireNonNull(mappingFunction);

        return Nullable.get(
                getMap().computeIfAbsent(Nullable.of(key), k ->
                    {
                    V value = mappingFunction.apply(k.get());
                    if (value != null)
                        {
                        dispatchEvent(() -> new MapEvent<>(this, MapEvent.ENTRY_INSERTED, key, null, value));
                        return Nullable.of(value);
                        }
                    return null;
                    }
                ));
        }

    public V computeIfPresent(K key, BiFunction<? super K, ? super V, ? extends V> remappingFunction)
        {
        Objects.requireNonNull(remappingFunction);

        return Nullable.get(getMap().computeIfPresent(Nullable.of(key), (k, v) ->
            {
            V valueNew = remappingFunction.apply(k.get(), v.get());
            if (valueNew != null)
                {
                dispatchEvent(() -> new MapEvent<>(this, MapEvent.ENTRY_UPDATED, k.get(), v.get(), valueNew));
                return Nullable.of(valueNew);
                }
            else
                {
                dispatchEvent(() -> new MapEvent<>(this, MapEvent.ENTRY_DELETED, key, v.get(), null));
                }
            return null;
            }));
        }

    public V compute(K key, BiFunction<? super K, ? super V, ? extends V> remappingFunction)
        {
        Objects.requireNonNull(remappingFunction);

        return Nullable.get(getMap().compute(Nullable.of(key), (k, v) ->
            {
            V valueOld = Nullable.get(v);
            V valueNew = remappingFunction.apply(k.get(), valueOld);
            if (valueNew != null)
                {
                dispatchEvent(() -> new MapEvent<>(this, v == null
                                                         ? MapEvent.ENTRY_INSERTED
                                                         : MapEvent.ENTRY_UPDATED, key, valueOld, valueNew));
                return Nullable.of(valueNew);
                }
            else if (v != null)
                {
                dispatchEvent(() -> new MapEvent<>(this, MapEvent.ENTRY_DELETED, key, valueOld, null));
                }
            return null;
            }));
        }

    public V merge(K key, V value, BiFunction<? super V, ? super V, ? extends V> remappingFunction)
        {
        Objects.requireNonNull(value);
        Objects.requireNonNull(remappingFunction);

        return Nullable.get(getMap().compute(Nullable.of(key), (k, v) ->
            {
            V valueOld = Nullable.get(v);
            V valueNew = valueOld == null
                         ? value
                         : remappingFunction.apply(valueOld, value);
            if (valueNew != null)
                {
                dispatchEvent(() -> new MapEvent<>(this, v == null
                                                         ? MapEvent.ENTRY_INSERTED
                                                         : MapEvent.ENTRY_UPDATED, key, valueOld, valueNew));
                return Nullable.of(valueNew);
                }
            else
                {
                dispatchEvent(() -> new MapEvent<>(this, MapEvent.ENTRY_DELETED, key, valueOld, null));
                }
            return null;
            }));
        }

    /**
     * Remove everything from the cache, notifying any registered listeners.
     */
    public void clear()
        {
        for (K key : keySet())
            {
            remove(key);
            }
        }

    @Override
    public Set<K> keySet()
        {
        return new KeySet();
        }

    @Override
    public Collection<V> values()
        {
        return new Values();
        }

    @Override
    public Set<Entry<K, V>> entrySet()
        {
        return new EntrySet();
        }

    // ----- ObservableMap methods ------------------------------------------

    @SuppressWarnings("unchecked")
    @Override
    public void addMapListener(MapListener listener)
        {
        addMapListener(listener, (Filter) null, false);
        }

    @SuppressWarnings("unchecked")
    @Override
    public void removeMapListener(MapListener listener)
        {
        removeMapListener(listener, (Filter) null);
        }

    @Override
    public void addMapListener(MapListener<? super K, ? super V> listener, K key, boolean fLite)
        {
        Base.azzert(listener != null);

        f_listenerSupport.addListener(listener, key, fLite);
        }

    @Override
    public void removeMapListener(MapListener<? super K, ? super V> listener, K key)
        {
        Base.azzert(listener != null);

        f_listenerSupport.removeListener(listener, key);
        }

    @Override
    public void addMapListener(MapListener<? super K, ? super V> listener, Filter filter, boolean fLite)
        {
        Base.azzert(listener != null);

        f_listenerSupport.addListener(listener, filter, fLite);
        }

    @Override
    public void removeMapListener(MapListener<? super K, ? super V> listener, Filter filter)
        {
        Base.azzert(listener != null);

        f_listenerSupport.removeListener(listener, filter);
        }

    // ----- ObservableNullableConcurrentMap methods ------------------------

    /**
     * Removes all mappings from this map.
     * <p>
     * Note: the removal of entries caused by this truncate operation will not
     * be observable.
     */
    public void truncate()
        {
        super.clear();
        }

    // ----- collection-view helpers ---------------------------------------

    /**
     * Put an entry, retaining the distinction between no mapping and null.
     *
     * @param key    the key
     * @param value  the new value
     *
     * @return the wrapped previous value, or null if there was no mapping
     */
    private Nullable<V> putEntry(K key, V value)
        {
        Holder<Nullable<V>> result = new SimpleHolder<>();
        getMap().compute(Nullable.of(key), (k, v) ->
            {
            result.set(v);
            dispatchEvent(() -> new MapEvent<>(this, v == null
                    ? MapEvent.ENTRY_INSERTED : MapEvent.ENTRY_UPDATED, k.get(), Nullable.get(v), value));
            return Nullable.of(value);
            });
        return result.get();
        }

    /**
     * Remove an entry, retaining the distinction between no mapping and null.
     *
     * @param key  the key
     *
     * @return the wrapped previous value, or null if there was no mapping
     */
    @SuppressWarnings("unchecked")
    private Nullable<V> removeEntry(Object key)
        {
        Holder<Nullable<V>> result = new SimpleHolder<>();
        getMap().compute((Nullable<K>) Nullable.of(key), (k, v) ->
            {
            result.set(v);
            if (v != null)
                {
                dispatchEvent(() -> new MapEvent<>(this, MapEvent.ENTRY_DELETED, k.get(), v.get(), null));
                }
            return null;
            });
        return result.get();
        }

    /**
     * Create a weakly consistent view iterator with observable removal.
     *
     * @param converter  the entry projection
     * @param <T>        the projected type
     *
     * @return the iterator
     */
    private <T> Iterator<T> viewIterator(Function<Entry<Nullable<K>, Nullable<V>>, T> converter)
        {
        Iterator<Entry<Nullable<K>, Nullable<V>>> iterator = getMap().entrySet().iterator();
        return new Iterator<T>()
            {
            public boolean hasNext()
                {
                return iterator.hasNext();
                }

            public T next()
                {
                Entry<Nullable<K>, Nullable<V>> entry = iterator.next();
                m_key = entry.getKey();
                return converter.apply(entry);
                }

            public void remove()
                {
                if (m_key == null)
                    {
                    throw new IllegalStateException();
                    }
                ObservableNullableConcurrentMap.this.remove(m_key.get());
                m_key = null;
                }

            private Nullable<K> m_key;
            };
        }

    /**
     * Remove matching entries only while their observed values still match.
     * Evaluate user predicates outside the map's atomic mutation.
     *
     * @param predicate  the selection predicate
     *
     * @return true if any entry was removed
     */
    private boolean removeEntriesIf(Predicate<? super Entry<K, V>> predicate)
        {
        boolean fChanged = false;
        for (Entry<Nullable<K>, Nullable<V>> entry : getMap().entrySet())
            {
            K key = entry.getKey().get();
            V value = entry.getValue().get();
            if (predicate.test(new ObservableEntry(key, value)))
                {
                fChanged |= remove(key, value);
                }
            }
        return fChanged;
        }

    // ----- inner class: KeySet --------------------------------------------

    /**
     * Key view whose mutations notify listeners.
     */
    private class KeySet extends AbstractSet<K>
        {
        public int size()
            {
            return ObservableNullableConcurrentMap.this.size();
            }

        public boolean contains(Object key)
            {
            return containsKey(key);
            }

        public Iterator<K> iterator()
            {
            return viewIterator(e -> e.getKey().get());
            }

        public boolean add(K key)
            {
            Holder<Boolean> added = new SimpleHolder<>(false);
            getMap().computeIfAbsent(Nullable.of(key), k ->
                {
                added.set(true);
                dispatchEvent(() -> new MapEvent<>(ObservableNullableConcurrentMap.this,
                        MapEvent.ENTRY_INSERTED, k.get(), null, null));
                return Nullable.empty();
                });
            return added.get();
            }

        public boolean remove(Object key)
            {
            return removeEntry(key) != null;
            }

        public void clear()
            {
            ObservableNullableConcurrentMap.this.clear();
            }
        }

    // ----- inner class: Values --------------------------------------------

    /**
     * Values view whose mutations notify listeners.
     */
    private class Values extends AbstractCollection<V>
        {
        public int size()
            {
            return ObservableNullableConcurrentMap.this.size();
            }

        public boolean contains(Object value)
            {
            return containsValue(value);
            }

        public Iterator<V> iterator()
            {
            return viewIterator(e -> e.getValue().get());
            }

        public boolean add(V value)
            {
            throw new UnsupportedOperationException();
            }

        public boolean addAll(Collection<? extends V> values)
            {
            throw new UnsupportedOperationException();
            }

        public boolean remove(Object value)
            {
            for (Entry<Nullable<K>, Nullable<V>> entry : getMap().entrySet())
                {
                if (Objects.equals(value, entry.getValue().get())
                        && ObservableNullableConcurrentMap.this.remove(entry.getKey().get(), value))
                    {
                    return true;
                    }
                }
            return false;
            }

        public boolean removeIf(Predicate<? super V> predicate)
            {
            Objects.requireNonNull(predicate);
            return removeEntriesIf(e -> predicate.test(e.getValue()));
            }

        public boolean removeAll(Collection<?> values)
            {
            Objects.requireNonNull(values);
            return removeIf(values::contains);
            }

        public boolean retainAll(Collection<?> values)
            {
            Objects.requireNonNull(values);
            return removeIf(v -> !values.contains(v));
            }

        public void clear()
            {
            ObservableNullableConcurrentMap.this.clear();
            }
        }

    // ----- inner class: EntrySet ------------------------------------------

    /**
     * Entry view whose mutations notify listeners.
     */
    private class EntrySet extends AbstractSet<Entry<K, V>>
        {
        public int size()
            {
            return ObservableNullableConcurrentMap.this.size();
            }

        public Iterator<Entry<K, V>> iterator()
            {
            return viewIterator(e -> new ObservableEntry(e.getKey().get(), e.getValue().get()));
            }

        public boolean contains(Object value)
            {
            if (value instanceof Entry)
                {
                Entry<?, ?> entry = (Entry<?, ?>) value;
                Nullable<V> current = getMap().get(Nullable.of(entry.getKey()));
                return current != null && Objects.equals(current.get(), entry.getValue());
                }
            return false;
            }

        public boolean add(Entry<K, V> entry)
            {
            return putEntry(entry.getKey(), entry.getValue()) == null;
            }

        public boolean addAll(Collection<? extends Entry<K, V>> entries)
            {
            Objects.requireNonNull(entries);
            boolean fChanged = false;
            for (Entry<K, V> entry : entries)
                {
                if (entry != null)
                    {
                    fChanged |= add(entry);
                    }
                }
            return fChanged;
            }

        public boolean remove(Object value)
            {
            if (value instanceof Entry)
                {
                Entry<?, ?> entry = (Entry<?, ?>) value;
                return ObservableNullableConcurrentMap.this.remove(entry.getKey(), entry.getValue());
                }
            return false;
            }

        public boolean removeIf(Predicate<? super Entry<K, V>> predicate)
            {
            return removeEntriesIf(Objects.requireNonNull(predicate));
            }

        public boolean removeAll(Collection<?> entries)
            {
            Objects.requireNonNull(entries);
            return removeIf(entries::contains);
            }

        public boolean retainAll(Collection<?> entries)
            {
            Objects.requireNonNull(entries);
            return removeIf(e -> !entries.contains(e));
            }

        public void clear()
            {
            ObservableNullableConcurrentMap.this.clear();
            }
        }

    // ----- inner class: ObservableEntry -----------------------------------

    /**
     * Snapshot entry whose setValue method writes through with notification.
     */
    private class ObservableEntry extends SimpleEntry<K, V>
        {
        ObservableEntry(K key, V value)
            {
            super(key, value);
            }

        public V setValue(V value)
            {
            V previous = super.setValue(value);
            ObservableNullableConcurrentMap.this.put(getKey(), value);
            return previous;
            }
        }

    // ----- event dispatching ----------------------------------------------

    /**
     * Accessor for the MapListenerSupport for sub-classes.
     *
     * @return the MapListenerSupport, or null if there are no listeners
     */
    protected MapListenerSupport getMapListenerSupport()
        {
        return f_listenerSupport;
        }

    /**
     * Dispatch the passed event.
     *
     * @param evt a CacheEvent object
     */
    protected void dispatchEvent(Supplier<MapEvent<K, V>> evt)
        {
        if (!f_listenerSupport.isEmpty())
            {
            f_listenerSupport.fireEvent(evt.get(), false);
            }
        }

    // ----- data members ---------------------------------------------------

    /**
     * The MapListenerSupport object.
     */
    protected transient final MapListenerSupport f_listenerSupport = new MapListenerSupport();
    }
