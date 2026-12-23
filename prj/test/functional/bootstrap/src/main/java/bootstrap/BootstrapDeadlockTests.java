/*
 * Copyright (c) 2000, 2026, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */
package bootstrap;

import com.tangosol.net.Coherence;
import com.tangosol.net.CoherenceConfiguration;
import com.tangosol.net.events.CoherenceLifecycleEvent;
import com.tangosol.net.events.EventInterceptor;
import com.tangosol.net.events.annotation.CoherenceLifecycleEvents;
import com.tangosol.net.events.annotation.Interceptor;

import org.junit.jupiter.api.Test;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Test for COH-22665 (bug 32321299) where the bootstrap API deadlocks if
 * shutdown is called before start-up is complete.
 *
 * @author Jonathan Knight  2020.12.24
 */
public class BootstrapDeadlockTests
    {
    @Test
    public void shouldNotDeadlock() throws Exception
        {
        closeDuringStartup(false);
        }

    @Test
    public void shouldRejectRestartWhileDispatchingStopped() throws Exception
        {
        closeDuringStartup(true);
        }

    private void closeDuringStartup(boolean fWaitForStarted) throws Exception
        {
        RestartInterceptor     interceptor = new RestartInterceptor();
        CoherenceConfiguration cfg         = CoherenceConfiguration.builder()
                .withEventInterceptors(interceptor)
                .build();

        Coherence                    coherence = Coherence.clusterMember(cfg);
        CompletableFuture<Coherence> future    = coherence.start();
        try
            {
            if (fWaitForStarted)
                {
                // force the STARTED and STOPPED callbacks to overlap
                interceptor.f_entered.get(5, TimeUnit.MINUTES);
                }
            }
        finally
            {
            Coherence.closeAll();
            }

        future.get(5, TimeUnit.MINUTES);
        if (interceptor.f_entered.isDone())
            {
            assertTrue(interceptor.f_rejected.get(30, TimeUnit.SECONDS),
                    "start() must reject a closed instance before the STOPPED callback returns");
            }
        }

    @Interceptor(identifier = "Restart")
    @CoherenceLifecycleEvents
    public static class RestartInterceptor
            implements EventInterceptor<CoherenceLifecycleEvent>
        {
        @Override
        public void onEvent(CoherenceLifecycleEvent event)
            {
            if (event.getType() == CoherenceLifecycleEvent.Type.STARTED)
                {
                f_entered.complete(null);
                if (!f_stopped.completeOnTimeout(false, 30, TimeUnit.SECONDS).join())
                    {
                    f_rejected.complete(false);
                    return;
                    }
                try
                    {
                    event.getCoherence().start();
                    f_rejected.complete(false);
                    }
                catch (IllegalStateException expected)
                    {
                    f_rejected.complete(event.getCoherence().isClosed());
                    }
                }
            else if (event.getType() == CoherenceLifecycleEvent.Type.STOPPED)
                {
                f_stopped.complete(true);
                if (f_entered.isDone())
                    {
                    // release the shutdown thread on regression so the test can report the failure
                    f_rejected.completeOnTimeout(false, 30, TimeUnit.SECONDS).join();
                    }
                }
            }

        private final CompletableFuture<Void>    f_entered  = new CompletableFuture<>();
        private final CompletableFuture<Boolean> f_stopped  = new CompletableFuture<>();
        private final CompletableFuture<Boolean> f_rejected = new CompletableFuture<>();
        }
    }
