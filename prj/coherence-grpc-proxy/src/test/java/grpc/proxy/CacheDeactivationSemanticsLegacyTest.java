/*
 * Copyright (c) 2000, 2026, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */
package grpc.proxy;

import com.oracle.coherence.grpc.MapListenerResponse;
import com.oracle.coherence.grpc.proxy.MapListenerProxy;
import com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.partitionedService.partitionedCache.ViewMap;
import com.tangosol.net.grpc.GrpcDiagnosticsPolicy;
import com.tangosol.util.MapEvent;

import io.grpc.stub.StreamObserver;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Tests release and actual deactivation events delivered by the legacy v0 proxy.
 *
 * @author Aleks Seovic  2026.12.27
 * @since 27.01
 */
class CacheDeactivationSemanticsLegacyTest
    {
    @Test
    void shouldNotReportReleaseOrServiceShutdownAsDestroyed()
        {
        TestViewMap view = view("release-v0");
        RecordingObserver<MapListenerResponse> observer = new RecordingObserver<>();
        RecordingV0Proxy proxy = new RecordingV0Proxy(observer);
        view.getDeactivationListeners().add(proxy.getDeactivationListener());

        view.invalidate(false);

        assertFalse(view.isDestroyed());
        assertEquals(0, proxy.destroyCalls.get());
        assertTrue(observer.values.isEmpty());
        assertFalse(observer.completed);
        }

    @Test
    void shouldReportActualDestroy()
        {
        TestViewMap view = view("destroy-v0");
        RecordingObserver<MapListenerResponse> observer = new RecordingObserver<>();
        RecordingV0Proxy proxy = new RecordingV0Proxy(observer);
        view.getDeactivationListeners().add(proxy.getDeactivationListener());

        view.invalidate(true);

        assertTrue(view.isDestroyed());
        assertEquals(1, proxy.destroyCalls.get());
        }

    @Test
    void shouldStillReportTruncate()
        {
        TestViewMap view = view("truncate-v0");
        RecordingObserver<MapListenerResponse> observer = new RecordingObserver<>();
        RecordingV0Proxy proxy = new RecordingV0Proxy(observer);

        proxy.getDeactivationListener().entryUpdated(new MapEvent(view, MapEvent.ENTRY_UPDATED, null, null, null));

        assertEquals(1, observer.values.size());
        assertTrue(observer.values.get(0).hasTruncated());
        assertEquals("truncate-v0", observer.values.get(0).getTruncated().getCache());
        assertFalse(observer.completed);
        }

    private static TestViewMap view(String name)
        {
        return new TestViewMap(name);
        }

    private static class TestViewMap extends ViewMap
        {
        TestViewMap(String name)
            {
            super(null, null, true);
            setCacheName(name);
            }
        }

    private static class RecordingObserver<T> implements StreamObserver<T>
        {
        private final List<T> values = new ArrayList<>();
        private volatile boolean completed;

        @Override
        public synchronized void onNext(T value)
            {
            values.add(value);
            }

        @Override
        public void onError(Throwable error)
            {
            throw new AssertionError(error);
            }

        @Override
        public void onCompleted()
            {
            completed = true;
            }
        }

    private static class RecordingV0Proxy extends MapListenerProxy
        {
        private final AtomicInteger destroyCalls = new AtomicInteger();

        RecordingV0Proxy(StreamObserver<MapListenerResponse> observer)
            {
            super(null, observer, GrpcDiagnosticsPolicy.ERROR_DISCLOSURE_DIAGNOSTIC);
            }

        @Override
        protected void onCacheDestroyed(String cacheName)
            {
            destroyCalls.incrementAndGet();
            }
        }
    }
