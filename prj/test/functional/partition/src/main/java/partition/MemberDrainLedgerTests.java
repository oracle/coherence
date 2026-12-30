/*
 * Copyright (c) 2026, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */
package partition;

import org.junit.Test;

import static org.junit.Assert.*;

/**
 * Regression coverage for bounded writes and ambiguous put outcomes.
 *
 * @author Aleks Seovic  2026.12.30
 * @since 27.01
 */
public class MemberDrainLedgerTests
    {
    @Test
    public void shouldBoundLedgerAndRetainLatestAcknowledgedValues()
        {
        MemberDrainLedger ledger = new MemberDrainLedger(4);
        for (int sequence = 0; sequence < 1000; sequence++)
            {
            ledger.attempt(sequence);
            ledger.acknowledge(sequence);
            assertEquals(Math.min(sequence + 1, 4), ledger.size());
            assertTrue(ledger.matches(sequence % 4, value(sequence), MemberDrainLedgerTests::value));
            if (sequence >= 4)
                {
                assertFalse(ledger.matches(sequence % 4, value(sequence - 4), MemberDrainLedgerTests::value));
                }
            }
        for (int sequence = 996; sequence < 1000; sequence++)
            {
            assertTrue(ledger.matches(sequence % 4, value(sequence), MemberDrainLedgerTests::value));
            }
        }

    @Test
    public void shouldRejectMissingOrCorruptAcknowledgedValues()
        {
        MemberDrainLedger ledger = new MemberDrainLedger(2);
        ledger.attempt(0);
        ledger.acknowledge(0);
        assertFalse(ledger.matches(0, null, MemberDrainLedgerTests::value));
        assertFalse(ledger.matches(0, "corrupt", MemberDrainLedgerTests::value));
        assertFalse(ledger.matches(0, value(2), MemberDrainLedgerTests::value));
        }

    @Test
    public void shouldNotCountUnacknowledgedWrites()
        {
        MemberDrainLedger ledger = new MemberDrainLedger(2);
        ledger.attempt(0);
        assertEquals(0, ledger.size());
        assertTrue(ledger.matches(0, null, MemberDrainLedgerTests::value));
        ledger.acknowledge(0);
        assertEquals(1, ledger.size());
        assertFalse(ledger.matches(0, null, MemberDrainLedgerTests::value));
        }

    @Test
    public void shouldAcceptOnlyPossibleOutcomesOfUnacknowledgedOverwrite()
        {
        MemberDrainLedger ledger = new MemberDrainLedger(2);
        ledger.attempt(0);
        ledger.acknowledge(0);
        ledger.attempt(2);
        assertEquals(1, ledger.size());
        assertTrue(ledger.matches(0, value(0), MemberDrainLedgerTests::value));
        assertTrue(ledger.matches(0, value(2), MemberDrainLedgerTests::value));
        assertFalse(ledger.matches(0, null, MemberDrainLedgerTests::value));
        assertFalse(ledger.matches(0, value(1), MemberDrainLedgerTests::value));
        assertFalse(ledger.matches(0, value(4), MemberDrainLedgerTests::value));
        ledger.attempt(2);
        ledger.acknowledge(2);
        assertFalse(ledger.matches(0, value(0), MemberDrainLedgerTests::value));
        assertTrue(ledger.matches(0, value(2), MemberDrainLedgerTests::value));
        }

    @Test
    public void shouldTrackEachCacheAcknowledgmentIndependently()
        {
        MemberDrainLedger probe = new MemberDrainLedger(2);
        MemberDrainLedger other = new MemberDrainLedger(2);
        for (MemberDrainLedger ledger : new MemberDrainLedger[] {probe, other})
            {
            ledger.attempt(0);
            ledger.acknowledge(0);
            ledger.attempt(2);
            }
        probe.acknowledge(2);
        assertFalse(probe.matches(0, value(0), MemberDrainLedgerTests::value));
        assertTrue(probe.matches(0, value(2), MemberDrainLedgerTests::value));
        assertTrue(other.matches(0, value(0), MemberDrainLedgerTests::value));
        assertTrue(other.matches(0, value(2), MemberDrainLedgerTests::value));
        assertFalse(other.matches(0, null, MemberDrainLedgerTests::value));
        other.acknowledge(2);
        assertFalse(other.matches(0, value(0), MemberDrainLedgerTests::value));
        }

    @Test(expected = IllegalStateException.class)
    public void shouldRejectAcknowledgmentWithoutMatchingAttempt()
        {
        MemberDrainLedger ledger = new MemberDrainLedger(2);
        ledger.attempt(0);
        ledger.acknowledge(2);
        }

    @Test(expected = IllegalArgumentException.class)
    public void shouldRejectEmptyDataset()
        {
        new MemberDrainLedger(0);
        }

    private static String value(int sequence)
        {
        return "ack-" + sequence;
        }
    }
