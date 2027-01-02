/*
 * Copyright (c) 2027, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */
package processor;

import com.tangosol.net.CacheFactory;
import com.tangosol.net.NamedCache;

import java.util.Arrays;
import java.util.Collection;
import java.util.HashSet;
import java.util.Set;
import java.util.UUID;

import org.junit.AfterClass;
import org.junit.BeforeClass;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.junit.runners.Parameterized;

import static org.junit.Assert.*;

/**
 * Equality of live key-set views from distinct caches.
 *
 * @author as  2027.01.02
 * @since 27.01
 */
@RunWith(Parameterized.class)
public class ConverterSetEqualityTests
    {
    @Parameterized.Parameters(name = "{0}-{1}")
    public static Collection<Object[]> parameters()
        {
        return Arrays.asList(new Object[][] {{"java", false}, {"java", true}, {"pof", false}, {"pof", true}});
        }

    public ConverterSetEqualityTests(String serializer, boolean strings)
        {
        m_sSerializer = serializer;
        m_fStrings = strings;
        }

    @BeforeClass
    public static void startup()
        {
        System.setProperty("coherence.cluster", System.getProperty("coherence.cluster", "gh288-" + UUID.randomUUID()));
        System.setProperty("coherence.localhost", "127.0.0.1");
        System.setProperty("coherence.wka", "127.0.0.1");
        System.setProperty("coherence.ttl", "0");
        System.setProperty("coherence.cacheconfig", "converter-set-cache-config.xml");
        }

    @AfterClass
    public static void shutdown()
        {
        CacheFactory.shutdown();
        }

    @Test
    public void shouldCompareEmptyViews() {exercise(0);}

    @Test
    public void shouldComparePopulatedViews() {exercise(1);}

    @Test
    public void shouldRejectDifferentKeysWithSameCardinality() {exercise(2);}

    @Test
    public void shouldSupportHashBasedSetLookup() {exercise(3);}

    private void exercise(int mode)
        {
        NamedCache<Object, String> first = CacheFactory.getCache(m_sSerializer + "-first");
        NamedCache<Object, String> second = CacheFactory.getCache(m_sSerializer + "-second");
        try
            {
            first.clear();
            second.clear();
            if (mode != 0)
                {
                for (int i = 1; i <= 3; ++i)
                    {
                    first.put(key(i), "first");
                    second.put(key(mode == 2 ? i + 1 : i), "second");
                    }
                }
            Set<Object> a = first.keySet();
            Set<Object> b = second.keySet();
            assertEquals(mode != 2, a.equals(b));
            assertEquals(mode != 2, b.equals(a));
            if (mode != 2)
                {
                Set<Object> plain = new HashSet<>(a);
                assertTrue(a.equals(plain));
                assertTrue(plain.equals(a));
                assertEquals(plain.hashCode(), a.hashCode());
                assertEquals(a.hashCode(), b.hashCode());
                if (mode == 3)
                    {
                    Set<Set<Object>> outer = new HashSet<>();
                    outer.add(a);
                    assertTrue(outer.contains(b));
                    assertTrue(outer.contains(plain));
                    }
                }
            }
        finally
            {
            first.destroy();
            second.destroy();
            }
        }

    private Object key(int n) {return m_fStrings ? "key-" + n : Integer.valueOf(n);}

    private final String m_sSerializer;
    private final boolean m_fStrings;
    }
