/*
 * Copyright (c) 2027, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */
package com.tangosol.util.processor;

import com.tangosol.io.ExternalizableLite;
import com.tangosol.io.ExternalizableLiteSerializer;
import com.tangosol.io.ExternalizableType;
import com.tangosol.io.pof.PofReader;
import com.tangosol.io.pof.PofSerializer;
import com.tangosol.io.pof.PofWriter;

import com.tangosol.util.ExternalizableHelper;
import com.tangosol.util.InvocableMap.Entry;
import com.tangosol.util.InvocableMap.EntryProcessor;
import com.tangosol.util.InvocableMapHelper;

import java.io.DataInput;
import java.io.DataOutput;
import java.io.IOException;

import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * Immutable decorator used by the characteristic factories in
 * {@link com.tangosol.util.Processors}.
 *
 * @param <K>  the key type
 * @param <V>  the value type
 * @param <R>  the result type
 * @author Aleks Seovic  2027.01.01
 * @since 27.01
 */
@ExternalizableType(serializer = CharacteristicProcessor.Serializer.class)
public final class CharacteristicProcessor<K, V, R>
        implements EntryProcessor<K, V, R>, ExternalizableLite
    {
    private CharacteristicProcessor(EntryProcessor<K, V, R> processor, int flags)
        {
        f_processor = Objects.requireNonNull(processor);
        f_flags     = flags;
        }

    /**
     * Apply additional flags without nesting characteristic decorators.
     *
     * @param processor  the original processor
     * @param flags      the additional flags
     * @param <K>        the key type
     * @param <V>        the value type
     * @param <R>        the result type
     * @return the processor with the requested characteristics
     */
    public static <K, V, R> EntryProcessor<K, V, R> with(EntryProcessor<K, V, R> processor, int flags)
        {
        int current = InvocableMapHelper.getProcessorCharacteristics(processor);
        if ((current & flags) == flags)
            {
            return processor;
            }
        if (processor instanceof CharacteristicProcessor<K, V, R> decorated)
            {
            flags    |= decorated.f_flags;
            processor = decorated.f_processor;
            }
        CharacteristicProcessor<K, V, R> result = new CharacteristicProcessor<>(processor, flags);
        InvocableMapHelper.getProcessorCharacteristics(result);
        return result;
        }

    /**
     * @return the decorated processor
     */
    public EntryProcessor<K, V, R> getProcessor()
        {
        return f_processor;
        }

    @Override
    public int characteristics()
        {
        return f_processor.characteristics() | f_flags;
        }

    @Override
    public R process(Entry<K, V> entry)
        {
        return f_processor.process(entry);
        }

    @Override
    public Map<K, R> processAll(Set<? extends Entry<K, V>> entries)
        {
        return f_processor.processAll(entries);
        }

    /**
     * Construct an immutable decorator with either Coherence serializer.
     */
    public static class Serializer
            implements ExternalizableLiteSerializer<CharacteristicProcessor<?, ?, ?>>,
                       PofSerializer<CharacteristicProcessor<?, ?, ?>>
        {
        @Override
        public void serialize(DataOutput out, CharacteristicProcessor<?, ?, ?> value) throws IOException
            {
            ExternalizableHelper.writeObject(out, value.f_processor);
            out.writeInt(value.f_flags);
            }

        @Override
        public CharacteristicProcessor<?, ?, ?> deserialize(DataInput in) throws IOException
            {
            return new CharacteristicProcessor<>(ExternalizableHelper.readObject(in), in.readInt());
            }

        @Override
        public void serialize(PofWriter out, CharacteristicProcessor<?, ?, ?> value) throws IOException
            {
            out.writeObject(0, value.f_processor);
            out.writeInt(1, value.f_flags);
            out.writeRemainder(null);
            }

        @Override
        public CharacteristicProcessor<?, ?, ?> deserialize(PofReader in) throws IOException
            {
            EntryProcessor<?, ?, ?> processor = in.readObject(0);
            int flags = in.readInt(1);
            in.readRemainder();
            return new CharacteristicProcessor<>(processor, flags);
            }
        }

    private final EntryProcessor<K, V, R> f_processor;
    private final int f_flags;
    }
