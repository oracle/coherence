/*
 * Copyright (c) 2026, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */
package com.tangosol.io.journal2;

import com.tangosol.io.FileHelper;
import com.tangosol.util.Binary;

import java.io.File;
import java.lang.reflect.Field;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import static org.junit.Assert.*;

/**
 * Regression coverage for batch scratch sizing and the journal wire image.
 *
 * @author Aleks Seovic  2026.12.31
 * @since 27.01
 */
public class PartitionJournalBatchTest
    {
    @Before
    public void setup() throws Exception
        {
        m_dir = FileHelper.createTempDir();
        }

    @After
    public void cleanup()
        {
        for (PartitionJournal journal : m_journals)
            {
            journal.close();
            }
        FileHelper.deleteDirSilent(m_dir);
        }

    @Test
    public void shouldAllocateOnlyActualBatchBytes() throws Exception
        {
        PartitionJournal journal = journal("small", new PartitionJournalConfig());
        List<PartitionJournal.AppendRequest> requests = stores(16, 31, 65);
        long[] tickets = journal.appendBatch(requests);
        int bytes = 0;
        for (int i = 0; i < requests.size(); i++)
            {
            PartitionJournal.AppendRequest request = requests.get(i);
            bytes += JournalEntry.createStoreEntry(request.getKey(), request.getValue()).remaining();
            assertEquals(request.getValue().toBinary(), journal.read(tickets[i]).toBinary());
            }
        assertEquals("small batches must not retain the configured full write block", bytes, scratch(journal).length);
        }

    @Test
    public void shouldReuseScratchForSmallerBatch() throws Exception
        {
        PartitionJournal journal = journal("reuse", new PartitionJournalConfig());
        journal.appendBatch(stores(400, 400, 400));
        byte[] buffer = scratch(journal);
        List<PartitionJournal.AppendRequest> requests = stores(16);
        long[] tickets = journal.appendBatch(requests);
        assertSame(buffer, scratch(journal));
        assertEquals(requests.get(0).getValue().toBinary(), journal.read(tickets[0]).toBinary());
        }

    @Test
    public void shouldGrowScratchWithoutCorruptingEntries() throws Exception
        {
        PartitionJournal journal = journal("grow", new PartitionJournalConfig());
        journal.appendBatch(stores(16));
        byte[] initial = scratch(journal);
        List<PartitionJournal.AppendRequest> requests = stores(20, 4096, 8192, 31);
        long[] tickets = journal.appendBatch(requests);
        assertTrue(scratch(journal).length > initial.length);
        for (int i = 0; i < tickets.length; i++)
            {
            assertEquals(requests.get(i).getValue().toBinary(), journal.read(tickets[i]).toBinary());
            }
        }

    @Test
    public void shouldNotAllocateScratchForEmptyOrStreamingBatch() throws Exception
        {
        PartitionJournal journal = journal("direct", new PartitionJournalConfig());
        assertEquals(0, journal.appendBatch(Collections.emptyList()).length);
        assertNull(scratch(journal));
        List<PartitionJournal.AppendRequest> requests = stores(40 * 1024);
        long[] tickets = journal.appendBatch(requests);
        assertNull(scratch(journal));
        assertEquals(requests.get(0).getValue().toBinary(), journal.read(tickets[0]).toBinary());
        }

    @Test
    public void shouldPreserveBytesAndTicketsAcrossBatchBoundaries() throws Exception
        {
        PartitionJournal batch = journal("batch", boundaryConfig());
        PartitionJournal single = journal("single", boundaryConfig());
        List<PartitionJournal.AppendRequest> requests = new ArrayList<>();
        for (int i = 0; i < 40; i++)
            {
            requests.addAll(stores(20, 80, 170));
            requests.add(new PartitionJournal.AppendRequest(JournalEntry.TYPE_ERASE,
                    new Binary(new byte[] {(byte) i}), null));
            requests.add(new PartitionJournal.AppendRequest(JournalEntry.TYPE_ERASE_EXTENT, null, null));
            }
        long[] expected = new long[requests.size()];
        for (int i = 0; i < requests.size(); i++)
            {
            PartitionJournal.AppendRequest request = requests.get(i);
            expected[i] = single.append(request.getType(), request.getKey(), request.getValue());
            }
        assertArrayEquals(expected, batch.appendBatch(requests));
        assertTrue("must cross a file boundary", batch.getFiles().size() > 1);
        int files = batch.getFiles().size();
        assertEquals(files, single.getFiles().size());
        batch.close();
        single.close();
        for (int id = 1; id <= files; id++)
            {
            assertArrayEquals("file " + id,
                    Files.readAllBytes(JournalUtils.toJournalFile(new File(m_dir, "single"), id).toPath()),
                    Files.readAllBytes(JournalUtils.toJournalFile(new File(m_dir, "batch"), id).toPath()));
            }
        batch.open();
        for (int i = 0; i < requests.size(); i++)
            {
            if (requests.get(i).getType() == JournalEntry.TYPE_STORE)
                {
                assertEquals(requests.get(i).getValue().toBinary(), batch.read(expected[i]).toBinary());
                }
            else
                {
                assertEquals(PersistentTicket.TICKET_NONE, expected[i]);
                }
            }
        }

    private static PartitionJournalConfig boundaryConfig()
        {
        return new PartitionJournalConfig().setBlockSize(256).setBufferedAppendThreshold(128)
                .setMaximumFileSize(4096);
        }

    private PartitionJournal journal(String name, PartitionJournalConfig config) throws Exception
        {
        PartitionJournal journal = new PartitionJournal(new File(m_dir, name), config);
        m_journals.add(journal);
        journal.open();
        return journal;
        }

    private static List<PartitionJournal.AppendRequest> stores(int... sizes)
        {
        List<PartitionJournal.AppendRequest> requests = new ArrayList<>();
        for (int i = 0; i < sizes.length; i++)
            {
            byte[] value = new byte[sizes[i]];
            Arrays.fill(value, (byte) (i + 17));
            requests.add(new PartitionJournal.AppendRequest(JournalEntry.TYPE_STORE,
                    new Binary(new byte[] {(byte) i}), new Binary(value)));
            }
        return requests;
        }

    private static byte[] scratch(PartitionJournal journal) throws Exception
        {
        Field field = PartitionJournal.class.getDeclaredField("m_abBufferedEntry");
        field.setAccessible(true);
        return (byte[]) field.get(journal);
        }

    private File m_dir;
    private final List<PartitionJournal> m_journals = new ArrayList<>();
    }
