/*
 * Copyright (c) 2026, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */

package com.tangosol.net.cache;

import com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.partitionedService.partitionedCache.BinaryMap;
import com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.partitionedService.partitionedCache.ViewMap;
import com.tangosol.io.DefaultSerializer;
import com.tangosol.io.Serializer;
import com.tangosol.io.pof.ConfigurablePofContext;
import com.tangosol.net.RequestIncompleteException;
import com.tangosol.net.RequestTimeoutException;
import com.tangosol.util.Binary;
import com.tangosol.util.Converter;
import com.tangosol.util.ExternalizableHelper;

import org.junit.Test;

import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.Assert.assertEquals;

public class ViewMapPartialResultTest
    {
    @Test
    public void shouldSerializeFailedKeys()
        {
        RequestIncompleteException failure =
                new RequestIncompleteException("Partial failure", new IllegalStateException("Processor failed"));
        failure.setPartialResult(Set.of(ExternalizableHelper.toBinary("failed-key")));

        assertRoundTrip(failure, BinaryMap.RESPONSE_SET, Set.of("failed-key"));
        }

    @Test
    public void shouldSerializePartialMap()
        {
        RequestTimeoutException failure =
                new RequestTimeoutException("Request timed out", new IllegalStateException("Processor failed"));
        failure.setPartialResult(Map.of(ExternalizableHelper.toBinary("key"), ExternalizableHelper.toBinary("value")));

        assertRoundTrip(failure, BinaryMap.RESPONSE_MAP, Map.of("key", "value"));
        }

    private void assertRoundTrip(RequestIncompleteException failure, int responseType, Object expected)
        {
        new TestViewMap().convertPartialResult(failure, responseType);

        for (Serializer serializer : List.of(new DefaultSerializer(), new ConfigurablePofContext("coherence-pof-config.xml")))
            {
            RequestIncompleteException restored =
                    ExternalizableHelper.fromBinary(ExternalizableHelper.toBinary(failure, serializer), serializer);
            assertEquals(failure.getClass(), restored.getClass());
            assertEquals(failure.getCause().getMessage(), restored.getCause().getMessage());
            Object actual = restored.getPartialResult();
            if (expected instanceof Set && actual instanceof Collection)
                {
                // POF can return a list for a collection of failed keys
                Collection<?> values = (Collection<?>) actual;
                assertEquals(((Set<?>) expected).size(), values.size());
                assertEquals(expected, Set.copyOf(values));
                }
            else
                {
                assertEquals(expected, actual);
                }
            }
        }

    private static class TestViewMap
            extends ViewMap
        {
        TestViewMap()
            {
            setFromBinaryConverter((Converter<Binary, Object>) ExternalizableHelper::fromBinary);
            setKeyToBinaryConverter((Converter<Object, Binary>) ExternalizableHelper::toBinary);
            }

        void convertPartialResult(RequestIncompleteException failure, int responseType)
            {
            processRequestIncomplete(failure, responseType);
            }
        }
    }
