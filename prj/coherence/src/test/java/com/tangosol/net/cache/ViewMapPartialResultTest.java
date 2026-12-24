/*
 * Copyright (c) 2026, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */

package com.tangosol.net.cache;

import com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.partitionedService.PartitionedCache$BinaryMap;
import com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.partitionedService.PartitionedCache$ViewMap;
import com.tangosol.io.DefaultSerializer;
import com.tangosol.io.Serializer;
import com.tangosol.io.pof.ConfigurablePofContext;
import com.tangosol.net.RequestIncompleteException;
import com.tangosol.net.RequestTimeoutException;
import com.tangosol.util.Binary;
import com.tangosol.util.Converter;
import com.tangosol.util.ExternalizableHelper;

import org.junit.Test;

import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.HashSet;
import java.util.Set;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

public class ViewMapPartialResultTest
    {
    @Test
    public void shouldSerializeFailedKeys()
        {
        RequestIncompleteException failure =
                new RequestIncompleteException("Partial failure", new IllegalStateException("Processor failed"));
        failure.setPartialResult(Collections.singleton(ExternalizableHelper.toBinary("failed-key")));

        assertRoundTrip(failure, PartitionedCache$BinaryMap.RESPONSE_SET, Collections.singleton("failed-key"));
        }

    @Test
    public void shouldSerializePartialMap()
        {
        RequestTimeoutException failure =
                new RequestTimeoutException("Request timed out", new IllegalStateException("Processor failed"));
        failure.setPartialResult(Collections.singletonMap(ExternalizableHelper.toBinary("key"), ExternalizableHelper.toBinary("value")));

        assertRoundTrip(failure, PartitionedCache$BinaryMap.RESPONSE_MAP, Collections.singletonMap("key", "value"));
        }

    @Test
    public void shouldPreserveFailureWhenConversionFails()
        {
        RequestIncompleteException failure = new RequestIncompleteException("Partial failure");
        failure.setPartialResult(Collections.singleton("not binary"));

        new TestViewMap().convertPartialResult(failure, PartitionedCache$BinaryMap.RESPONSE_SET);
        assertNull(failure.getPartialResult());
        assertEquals("Partial failure", failure.getMessage());
        }

    private void assertRoundTrip(RequestIncompleteException failure, int responseType, Object expected)
        {
        new TestViewMap().convertPartialResult(failure, responseType);

        for (Serializer serializer : Arrays.asList(new DefaultSerializer(), new ConfigurablePofContext("coherence-pof-config.xml")))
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
                assertEquals(expected, new HashSet<>(values));
                }
            else
                {
                assertEquals(expected, actual);
                }
            }
        }

    private static class TestViewMap
            extends PartitionedCache$ViewMap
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
