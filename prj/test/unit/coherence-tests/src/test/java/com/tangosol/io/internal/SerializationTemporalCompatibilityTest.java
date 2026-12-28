/*
 * Copyright (c) 2000, 2026, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */
package com.tangosol.io.internal;

import com.oracle.coherence.testing.util.CoherenceModeHelper;

import com.tangosol.internal.util.CoherenceMode;
import com.tangosol.io.DefaultSerializer;
import com.tangosol.io.SerializationRole;
import com.tangosol.io.pof.SimplePofContext;
import com.tangosol.util.Binary;
import com.tangosol.util.ExternalizableHelper;

import java.sql.Date;
import java.sql.Time;
import java.sql.Timestamp;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.OffsetDateTime;
import java.time.OffsetTime;
import java.time.ZoneOffset;
import java.util.Arrays;
import java.util.Collection;
import java.util.TimeZone;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.junit.runners.Parameterized;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/**
 * Legacy temporal compatibility through POF and Java serialization.
 *
 * @author as  2026.12.28
 */
@RunWith(Parameterized.class)
public class SerializationTemporalCompatibilityTest
    {
    @Parameterized.Parameters(name = "mode={0}, zone={1}")
    public static Collection<Object[]> parameters()
        {
        return Arrays.asList(new Object[][]
            {
            {null, "UTC"}, {"dev", "UTC"}, {"prod", "UTC"},
            {null, "America/New_York"}, {"dev", "America/New_York"}, {"prod", "America/New_York"}
            });
        }

    public SerializationTemporalCompatibilityTest(String sMode, String sZone)
        {
        f_sMode = sMode;
        f_sZone = sZone;
        }

    @Before
    public void configure()
        {
        m_sMode = System.getProperty("coherence.mode");
        m_sSecurityMode = System.getProperty(CoherenceMode.PROP_SECURITY_MODE);
        m_sAllowed = System.getProperty(SerializationAllowlist.PROP_SERIALIZATION_ALLOWED);
        m_zone = TimeZone.getDefault();
        restore("coherence.mode", f_sMode);
        restore(CoherenceMode.PROP_SECURITY_MODE, CoherenceMode.SECURITY_MODE_HARDENED);
        restore(SerializationAllowlist.PROP_SERIALIZATION_ALLOWED, null);
        TimeZone.setDefault(TimeZone.getTimeZone(f_sZone));
        CoherenceModeHelper.reset();
        }

    @After
    public void restore()
        {
        restore("coherence.mode", m_sMode);
        restore(CoherenceMode.PROP_SECURITY_MODE, m_sSecurityMode);
        restore(SerializationAllowlist.PROP_SERIALIZATION_ALLOWED, m_sAllowed);
        TimeZone.setDefault(m_zone);
        CoherenceModeHelper.reset();
        }

    @Test
    public void shouldPreserveDefaultLegacyPofMappings()
        {
        SimplePofContext pof = new SimplePofContext();
        assertFalse(pof.isPreferJavaTime());

        for (Object[] entry : values())
            {
            Binary binary = ExternalizableHelper.toBinary(entry[0], pof);
            Object legacy = ExternalizableHelper.fromBinary(binary, pof);
            assertValue(entry[1], legacy);
            assertJavaRoundTrip(legacy);
            }
        }

    @Test
    public void shouldPreserveOptInJavaTimeMappingsAndWireFormat()
        {
        SimplePofContext legacy = new SimplePofContext();
        SimplePofContext modern = new SimplePofContext();
        modern.setPreferJavaTime(true);

        for (Object[] entry : values())
            {
            Binary binary = ExternalizableHelper.toBinary(entry[0], legacy);
            assertEquals(binary, ExternalizableHelper.toBinary(entry[0], modern));
            Object value = ExternalizableHelper.fromBinary(binary, modern);
            assertValue(entry[0], value);
            assertJavaRoundTrip(value);
            }
        }

    @Test
    public void shouldPreserveLegacyNegativeHalfHourTimestamp()
        {
        OffsetDateTime original = OffsetDateTime.of(2000, 2, 29, 3, 4, 5, 123456789,
                ZoneOffset.ofHoursMinutes(-5, -30));
        SimplePofContext pof = new SimplePofContext();
        Object legacy = ExternalizableHelper.fromBinary(ExternalizableHelper.toBinary(original, pof), pof);
        assertValue(Timestamp.from(original.toInstant()), legacy);
        assertJavaRoundTrip(legacy);
        }

    @Test
    public void shouldReadLegacyValuesWithoutPofConversion()
        {
        for (Object[] entry : values())
            {
            assertJavaRoundTrip(entry[1]);
            }
        }

    @Test
    public void shouldReadLegacyTemporalArray()
        {
        java.util.Date[] original =
            {
            Date.valueOf("2000-02-29"), Time.valueOf("03:04:05"),
            Timestamp.valueOf("2000-02-29 03:04:05.123456789")
            };
        for (SerializationRole role : roles())
            {
            try (SerializationRole.Scope ignored = SerializationRole.setAndClose(role))
                {
                DefaultSerializer serializer = new DefaultSerializer();
                java.util.Date[] copy = ExternalizableHelper.fromBinary(
                        ExternalizableHelper.toBinary(original, serializer), serializer);
                assertEquals(original.length, copy.length);
                for (int i = 0; i < original.length; ++i)
                    {
                    assertValue(original[i], copy[i]);
                    }
                }
            }
        }

    @Test
    public void shouldAllowOnlyExactSqlTemporalClasses()
        {
        for (Class<?> clz : new Class<?>[] {Date.class, Time.class, Timestamp.class,
                Date[].class, Time[].class, Timestamp[].class})
            {
            assertTrue(clz.getName(), SerializationAllowlist.isAllowed(clz));
            }
        for (Class<?> clz : new Class<?>[] {OtherDate.class, OtherTime.class, OtherTimestamp.class,
                OtherDate[].class, java.sql.SQLException.class})
            {
            assertFalse(clz.getName(), SerializationAllowlist.isAllowed(clz));
            }
        }

    private static Object[][] values()
        {
        LocalDate date = LocalDate.of(2000, 2, 29);
        LocalTime time = LocalTime.of(3, 4, 5, 123456789);
        LocalDateTime dateTime = LocalDateTime.of(date, time);
        OffsetTime utcTime = time.atOffset(ZoneOffset.UTC);
        OffsetTime offsetTime = time.atOffset(ZoneOffset.ofHoursMinutes(5, 30));
        OffsetDateTime utcDateTime = dateTime.atOffset(ZoneOffset.UTC);
        OffsetDateTime offsetDateTime = dateTime.atOffset(ZoneOffset.ofHours(-5));

        // legacy SQL Time deliberately retains wall-clock seconds, not zone or nanos
        return new Object[][]
            {
            {date, Date.valueOf(date)},
            {time, Time.valueOf(time)},
            {utcTime, Time.valueOf(time)},
            {offsetTime, Time.valueOf(time)},
            {dateTime, Timestamp.valueOf(dateTime)},
            {utcDateTime, Timestamp.from(utcDateTime.toInstant())},
            {offsetDateTime, Timestamp.from(offsetDateTime.toInstant())}
            };
        }

    private static SerializationRole[] roles()
        {
        return new SerializationRole[]
            {SerializationRole.GRPC, SerializationRole.EXTEND_PROXY, SerializationRole.CLUSTER};
        }

    private static void assertJavaRoundTrip(Object original)
        {
        for (SerializationRole role : roles())
            {
            try (SerializationRole.Scope ignored = SerializationRole.setAndClose(role))
                {
                DefaultSerializer serializer = new DefaultSerializer();
                Object copy = ExternalizableHelper.fromBinary(
                        ExternalizableHelper.toBinary(original, serializer), serializer);
                assertValue(original, copy);
                }
            }
        }

    private static void assertValue(Object expected, Object actual)
        {
        assertEquals(expected.getClass(), actual.getClass());
        assertEquals(expected, actual);
        if (expected instanceof Timestamp)
            {
            assertEquals(((Timestamp) expected).getNanos(), ((Timestamp) actual).getNanos());
            }
        }

    private static void restore(String sName, String sValue)
        {
        if (sValue == null)
            {
            System.clearProperty(sName);
            }
        else
            {
            System.setProperty(sName, sValue);
            }
        }

    private static class OtherDate extends Date
        {
        OtherDate()
            {
            super(0L);
            }
        }

    private static class OtherTime extends Time
        {
        OtherTime()
            {
            super(0L);
            }
        }

    private static class OtherTimestamp extends Timestamp
        {
        OtherTimestamp()
            {
            super(0L);
            }
        }

    private final String f_sMode;
    private final String f_sZone;
    private String m_sMode;
    private String m_sSecurityMode;
    private String m_sAllowed;
    private TimeZone m_zone;
    }
