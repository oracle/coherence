/*
 * Copyright (c) 2026, 2027, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */
package com.oracle.coherence.grpc.proxy.common.cache;

import com.google.protobuf.ByteString;
import com.oracle.coherence.grpc.messages.cache.v1.QueryPageDefinition;
import com.oracle.coherence.grpc.messages.cache.v1.QueryPageRequest;
import com.oracle.coherence.grpc.messages.cache.v1.QueryPageResponse;

import io.grpc.Status;

import com.tangosol.util.Base;
import com.tangosol.util.Binary;

import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;
import java.util.function.LongSupplier;

/**
 * Connection-local query state. Selection runs outside the registry monitor so
 * release, cache invalidation and sibling operations do not wait for a scan.
 * Only a complete staged page is committed; observer delivery occurs afterward.
 *
 * @author Aleks Seovic  2026.12.31
 * @since 27.01
 */
final class QueryPageRegistry implements AutoCloseable
    {
    QueryPageRegistry()
        {
        this(Base::getSafeTimeMillis, System::currentTimeMillis, true);
        }

    QueryPageRegistry(LongSupplier clock, LongSupplier wallClock, boolean scheduleExpiry)
        {
        f_clock = clock;
        f_wallClock = wallClock;
        f_scheduleExpiry = scheduleExpiry;
        }

    CompletableFuture<QueryPageResponse> fetch(int cacheId, Object identity, QueryPageRequest request,
            Function<Fetch, CompletableFuture<Page>> select)
        {
        Cursor cursor;
        Fetch fetch;
        ByteString input;
        synchronized (this)
            {
            expire();
            ensureOpen();
            if (request.hasOpen())
                {
                QueryPageDefinition definition = request.getOpen();
                validate(definition);
                cursor = f_cursors.get(definition.getQueryId());
                if (cursor == null)
                    {
                    long active = f_cursors.values().stream().filter(c -> c.m_live || c.m_busy).count();
                    if (active >= MAX_ACTIVE || f_cursors.size() >= MAX_IDS)
                        {
                        throw Status.RESOURCE_EXHAUSTED.withDescription("Ordered query cursor limit reached")
                                .asRuntimeException();
                        }
                    cursor = new Cursor(cacheId, identity, definition, f_clock.getAsLong() + LIFETIME_MILLIS,
                            f_wallClock.getAsLong() + LIFETIME_MILLIS);
                    f_cursors.put(definition.getQueryId(), cursor);
                    if (f_scheduleExpiry)
                        {
                        f_expirations.add(EXPIRY.schedule(this::expire, LIFETIME_MILLIS, TimeUnit.MILLISECONDS));
                        }
                    }
                check(cursor, cacheId, identity);
                if (!definition.equals(cursor.m_definition))
                    {
                    throw Status.INVALID_ARGUMENT.withDescription("Query ID is already bound to different controls")
                            .asRuntimeException();
                    }
                input = ByteString.EMPTY;
                }
            else if (request.hasContinuation() && request.getContinuation().size() == 16)
                {
                input = request.getContinuation();
                cursor = f_cursors.values().stream()
                        .filter(c -> c.m_live && (input.equals(c.m_input) || input.equals(c.m_next)))
                        .findFirst().orElseThrow(() -> Status.INVALID_ARGUMENT.withDescription("Unknown or expired continuation").asRuntimeException());
                check(cursor, cacheId, identity);
                }
            else
                {
                throw Status.INVALID_ARGUMENT.withDescription("Expected an open request or a 16-byte continuation")
                        .asRuntimeException();
                }
            if (cursor.m_busy)
                {
                throw Status.FAILED_PRECONDITION.withDescription("A fetch is already active for this query")
                        .asRuntimeException();
                }
            if (cursor.m_response != null && input.equals(cursor.m_input))
                {
                return CompletableFuture.completedFuture(cursor.m_response);
                }
            if (cursor.m_response != null && (input.isEmpty() || !input.equals(cursor.m_next)))
                {
                throw Status.INVALID_ARGUMENT.withDescription("This query operation is no longer replayable")
                        .asRuntimeException();
                }
            cursor.m_busy = true;
            fetch = new Fetch(cursor.m_definition, cursor.m_anchor, cursor.m_response == null ? 0
                    : cursor.m_response.getOrdinal() + 1, cursor.f_expiresAt, newToken());
            }

        Cursor selected = cursor;
        CompletableFuture<Page> selection;
        try
            {
            selection = java.util.Objects.requireNonNull(select.apply(fetch));
            }
        catch (Throwable error)
            {
            synchronized (this)
                {
                selected.m_busy = false;
                }
            return CompletableFuture.failedFuture(error);
            }
        return selection.thenApply(page ->
            {
            synchronized (this)
                {
                expire();
                ensureOpen();
                check(selected, cacheId, identity);
                QueryPageResponse response = page.response;
                if (!response.getQueryId().equals(fetch.definition.getQueryId())
                        || response.getOrdinal() != fetch.ordinal
                        || response.getExpiresAtMillis() != fetch.expiresAt
                        || response.getRowLimit() != fetch.definition.getRowLimit()
                        || response.getByteLimit() != fetch.definition.getByteLimit()
                        || response.getSerializedSize() > fetch.definition.getByteLimit()
                        || response.getEntriesCount() > fetch.definition.getRowLimit()
                        || response.getEnd() != response.getContinuation().isEmpty()
                        || !response.getEnd() && !response.getContinuation().equals(fetch.nextToken))
                    {
                    throw new IllegalStateException("Invalid staged ordered query page");
                    }
                selected.m_response = response;
                selected.m_input = input;
                selected.m_next = response.getContinuation();
                selected.m_anchor = page.anchor == null ? null : page.anchor.clone();
                return response;
                }
            }).whenComplete((response, error) ->
            {
            synchronized (this)
                {
                selected.m_busy = false;
                }
            });
        }

    synchronized void release(int cacheId, ByteString id)
        {
        ensureOpen();
        if (id.size() != 16)
            {
            throw Status.INVALID_ARGUMENT.withDescription("Query ID must contain 16 bytes").asRuntimeException();
            }
        Cursor cursor = f_cursors.get(id);
        if (cursor == null)
            {
            // A release may overtake an admitted open on the shared channel.
            // Retain a bounded tombstone so the delayed open cannot restart it.
            if (f_cursors.size() >= MAX_IDS)
                {
                throw Status.RESOURCE_EXHAUSTED.withDescription("Ordered query ID limit reached").asRuntimeException();
                }
            cursor = new Cursor(cacheId, null, null, 0, 0);
            f_cursors.put(id, cursor);
            }
        if (cursor != null)
            {
            if (cursor.f_cacheId != cacheId)
                {
                throw Status.INVALID_ARGUMENT.withDescription("Query belongs to a different cache")
                        .asRuntimeException();
                }
            cursor.invalidate();
            }
        }

    synchronized void invalidate(int cacheId)
        {
        f_cursors.values().stream().filter(c -> c.f_cacheId == cacheId).forEach(Cursor::invalidate);
        }

    synchronized void expire()
        {
        long now = f_clock.getAsLong();
        f_cursors.values().stream().filter(c -> now >= c.f_deadline).forEach(Cursor::invalidate);
        }

    @Override
    public synchronized void close()
        {
        m_closed = true;
        f_cursors.values().forEach(Cursor::invalidate);
        f_cursors.clear();
        f_expirations.forEach(f -> f.cancel(false));
        f_expirations.clear();
        }

    private void ensureOpen()
        {
        if (m_closed)
            {
            throw Status.FAILED_PRECONDITION.withDescription("Query connection is closed").asRuntimeException();
            }
        }

    private void check(Cursor cursor, int cacheId, Object identity)
        {
        if (!cursor.m_live)
            {
            throw Status.FAILED_PRECONDITION.withDescription("Query expired, was released, or its cache was invalidated")
                    .asRuntimeException();
            }
        if (cursor.f_cacheId != cacheId || cursor.m_identity != identity)
            {
            if (cursor.f_cacheId == cacheId)
                {
                cursor.invalidate();
                }
            throw Status.INVALID_ARGUMENT.withDescription("Query belongs to a different cache incarnation")
                    .asRuntimeException();
            }
        }

    static void validate(QueryPageDefinition definition)
        {
        if (definition.getQueryId().size() != 16 || definition.getSerializedSize() > MAX_CONTROL_BYTES
                || definition.getRowLimit() < 1 || definition.getRowLimit() > 1000
                || definition.getByteLimit() < 256 || definition.getByteLimit() > MAX_PAGE_BYTES
                || definition.getTimeoutMillis() < 1 || definition.getTimeoutMillis() > 30_000
                || definition.getTargetValue() < 1 || definition.getTargetValue() > 3
                || definition.getTargetValue() == 3 && !definition.hasComparator()
                || !definition.getUnknownFields().asMap().isEmpty())
            {
            throw Status.INVALID_ARGUMENT.withDescription("Invalid ordered query controls or limits")
                    .asRuntimeException();
            }
        }

    private ByteString newToken()
        {
        while (true)
            {
            UUID uuid = UUID.randomUUID();
            ByteString token = ByteString.copyFrom(ByteBuffer.allocate(16)
                    .putLong(uuid.getMostSignificantBits()).putLong(uuid.getLeastSignificantBits()).array());
            if (f_cursors.values().stream().noneMatch(c -> token.equals(c.m_input) || token.equals(c.m_next)))
                {
                return token;
                }
            }
        }

    static final class Fetch
        {
        Fetch(QueryPageDefinition definition, Binary[] anchor, long ordinal, long expiresAt, ByteString token)
            {
            this.definition = definition;
            this.anchor = anchor == null ? null : anchor.clone();
            this.ordinal = ordinal;
            this.expiresAt = expiresAt;
            nextToken = token;
            }

        final QueryPageDefinition definition;
        final Binary[] anchor;
        final long ordinal;
        final long expiresAt;
        final ByteString nextToken;
        }

    static final class Page
        {
        Page(QueryPageResponse response, Binary[] anchor)
            {
            this.response = response;
            this.anchor = anchor;
            }

        final QueryPageResponse response;
        final Binary[] anchor;
        }

    private static final class Cursor
        {
        Cursor(int cacheId, Object identity, QueryPageDefinition definition, long deadline, long expiresAt)
            {
            f_cacheId = cacheId;
            m_identity = identity;
            m_definition = definition;
            f_deadline = deadline;
            f_expiresAt = expiresAt;
            }

        void invalidate()
            {
            m_live = false;
            m_identity = null;
            m_definition = null;
            m_response = null;
            m_anchor = null;
            m_input = ByteString.EMPTY;
            m_next = ByteString.EMPTY;
            }

        final int f_cacheId;
        final long f_deadline;
        final long f_expiresAt;
        Object m_identity;
        QueryPageDefinition m_definition;
        QueryPageResponse m_response;
        Binary[] m_anchor;
        ByteString m_input = ByteString.EMPTY;
        ByteString m_next = ByteString.EMPTY;
        boolean m_live = true;
        boolean m_busy;
        }

    static final int MAX_ACTIVE = 8;
    static final int MAX_IDS = 128;
    static final int MAX_CONTROL_BYTES = 64 * 1024;
    static final int MAX_PAGE_BYTES = 1024 * 1024;
    static final long LIFETIME_MILLIS = 120_000;

    private static final ScheduledExecutorService EXPIRY = Executors.newSingleThreadScheduledExecutor(r ->
        {
        Thread thread = new Thread(r, "GrpcQueryExpiry");
        thread.setDaemon(true);
        return thread;
        });

    private final Map<ByteString, Cursor> f_cursors = new HashMap<>();
    private final List<ScheduledFuture<?>> f_expirations = new ArrayList<>();
    private final LongSupplier f_clock;
    private final LongSupplier f_wallClock;
    private final boolean f_scheduleExpiry;
    private boolean m_closed;
    }
