/*
 * Copyright (c) 2026, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */
package com.tangosol.internal.util;

import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.security.AccessControlContext;
import java.security.AccessControlException;
import java.security.AccessController;
import java.security.AllPermission;
import java.security.CodeSource;
import java.security.Permission;
import java.security.PermissionCollection;
import java.security.Permissions;
import java.security.Policy;
import java.security.PrivilegedAction;
import java.security.ProtectionDomain;
import java.util.Collections;
import java.util.Enumeration;
import java.util.PropertyPermission;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ForkJoinPool;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * Cold-initialization coverage for the library-owned pool under a restricted caller.
 *
 * @author phf  2026.10.24
 * @since 26.10
 */
class DaemonsSecurityManagerTest
    {
    @Test
    void shouldInitializePoolWithoutGrantingCallerThreadPermissions() throws Exception
        {
        runProbe(2, false);
        }

    @Test
    void shouldKeepPoolDisabledWhenParallelismIsZero() throws Exception
        {
        runProbe(0, false);
        }

    @Test
    void shouldReadPoolConfigurationWithoutGrantingCallerPropertyPermissions() throws Exception
        {
        runProbe(2, true);
        }

    @Test
    void shouldInitializePoolFromVirtualThread() throws Exception
        {
        runProbe(2, true, true);
        }

    @Test
    void shouldKeepPoolDisabledFromVirtualThread() throws Exception
        {
        runProbe(0, true, true);
        }

    private void runProbe(int parallelism, boolean restrictProperty) throws Exception
        {
        runProbe(parallelism, restrictProperty, false);
        }

    private void runProbe(int parallelism, boolean restrictProperty, boolean virtual) throws Exception
        {
        int version = Runtime.version().feature();
        assumeTrue(version >= 17 && version < 24, "requires an available SecurityManager");
        assumeTrue(!virtual || version >= 21, "requires virtual threads");
        String classPath = System.getProperty("surefire.test.class.path", System.getProperty("java.class.path"));
        Process process = new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                "-Djava.security.manager=allow", "-Dcoherence.forkjoinpool.parallelism=" + parallelism,
                "-Dcoherence.cluster=daemons-security-" + System.nanoTime(),
                "-cp", classPath, Probe.class.getName(), Integer.toString(parallelism), Boolean.toString(restrictProperty),
                Boolean.toString(virtual))
                .redirectErrorStream(true).start();
        try
            {
            assertTrue(process.waitFor(30, TimeUnit.SECONDS), "cold-initialization probe timed out");
            String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
            assertEquals(0, process.exitValue(), output);
            }
        finally
            {
            if (process.isAlive())
                {
                process.destroyForcibly();
                }
            }
        }

    @SuppressWarnings("removal")
    public static class Probe
        {
        public static void main(String[] args) throws Exception
            {
            Policy.setPolicy(new Policy()
                {
                @Override
                public PermissionCollection getPermissions(CodeSource source)
                    {
                    Permissions permissions = new Permissions();
                    permissions.add(new AllPermission());
                    return permissions;
                    }

                @Override
                public PermissionCollection getPermissions(ProtectionDomain domain)
                    {
                    return getPermissions(domain.getCodeSource());
                    }
                });
            System.setSecurityManager(new SecurityManager());
            if (System.getSecurityManager() == null)
                {
                throw new AssertionError("SecurityManager was not installed");
                }

            if (args.length > 2 && Boolean.parseBoolean(args[2]))
                {
                CompletableFuture<Void> result = new CompletableFuture<>();
                Thread thread = (Thread) Thread.class.getMethod("startVirtualThread", Runnable.class)
                        .invoke(null, (Runnable) () ->
                    {
                    try
                        {
                        assertCallerRemainsRestricted(true);
                        assertPool(Integer.parseInt(args[0]));
                        assertCallerRemainsRestricted(true);
                        result.complete(null);
                        }
                    catch (Throwable failure)
                        {
                        result.completeExceptionally(failure);
                        }
                    });
                thread.join();
                result.get();
                return;
                }

            PermissionCollection callerPermissions = new PermissionCollection()
                {
                @Override
                public void add(Permission permission) {}

                @Override
                public Enumeration<Permission> elements()
                    {
                    return Collections.emptyEnumeration();
                    }

                @Override
                public boolean implies(Permission permission)
                    {
                    return !(permission instanceof RuntimePermission
                            && permission.getName().equals("modifyThread"))
                            && !(Boolean.parseBoolean(args[1]) && permission instanceof PropertyPermission
                            && (permission.getName().equals("coherence.forkjoinpool.parallelism")
                            || permission.getName().equals("coherence.daemonpool.debug")));
                    }
                };
            AccessControlContext context = new AccessControlContext(
                    new ProtectionDomain[] {new ProtectionDomain(null, callerPermissions)});
            AccessController.doPrivileged((PrivilegedAction<Void>) () ->
                {
                assertCallerRemainsRestricted(Boolean.parseBoolean(args[1]));
                assertPool(Integer.parseInt(args[0]));
                assertCallerRemainsRestricted(Boolean.parseBoolean(args[1]));
                return null;
                }, context);
            }

        private static void assertPool(int parallelism)
            {
            ForkJoinPool pool = Daemons.forkJoinPool();
            if (parallelism == 0 ? pool != null : pool == null || pool.getParallelism() != parallelism)
                {
                throw new AssertionError("unexpected shared pool for parallelism " + parallelism);
                }
            }

        private static void assertCallerRemainsRestricted(boolean restrictProperty)
            {
            assertDenied(new RuntimePermission("modifyThread"));
            if (restrictProperty)
                {
                assertDenied(new PropertyPermission("coherence.forkjoinpool.parallelism", "read"));
                assertDenied(new PropertyPermission("coherence.daemonpool.debug", "read"));
                }
            }

        private static void assertDenied(Permission permission)
            {
            try
                {
                AccessController.checkPermission(permission);
                throw new AssertionError("caller unexpectedly acquired " + permission);
                }
            catch (AccessControlException expected)
                {
                if (!expected.getPermission().equals(permission))
                    {
                    throw expected;
                    }
                }
            }
        }
    }
