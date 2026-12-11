/*
 * Copyright (c) 2026, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */
package com.tangosol.internal.util.extractor;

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
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * Cold reflection-policy initialization without granting the caller configuration access.
 *
 * @author phf  2026.10.24
 * @since 26.10
 */
class ReflectionAllowedFilterSecurityManagerTest
    {
    @Test
    void shouldInitializeDefaultPolicyFromRestrictedCaller() throws Exception
        {
        runProbe(false);
        }

    @Test
    void shouldHonorConfiguredRejectionsFromRestrictedCaller() throws Exception
        {
        runProbe(true);
        }

    private void runProbe(boolean configured) throws Exception
        {
        int version = Runtime.version().feature();
        assumeTrue(version >= 17 && version < 24, "requires an available SecurityManager");
        String classPath = System.getProperty("surefire.test.class.path", System.getProperty("java.class.path"));
        ProcessBuilder builder = new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                "-Djava.security.manager=allow", "-Dcoherence.reflect.filter=" + (configured ? "!java.lang.String;!java.lang.Runtime;*" : "!java.lang.Runtime;*"),
                "-Dcoherence.cluster=reflection-security-" + System.nanoTime(),
                "-cp", classPath, Probe.class.getName(), Boolean.toString(configured));
        if (!configured)
            {
            builder.command().removeIf(arg -> arg.startsWith("-Dcoherence.reflect.filter="));
            }
        Process process = builder.redirectErrorStream(true).start();
        try
            {
            assertTrue(process.waitFor(30, TimeUnit.SECONDS), "reflection-policy probe timed out");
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
        public static void main(String[] args)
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
                    return !(permission instanceof PropertyPermission
                            && permission.getName().equals("coherence.reflect.filter"));
                    }
                };
            AccessControlContext context = new AccessControlContext(
                    new ProtectionDomain[] {new ProtectionDomain(null, callerPermissions)});
            AccessController.doPrivileged((PrivilegedAction<Void>) () ->
                {
                assertCallerRemainsRestricted();
                ReflectionAllowedFilter filter = ReflectionAllowedFilter.INSTANCE;
                if (filter.evaluate(Runtime.class)
                        || filter.evaluate(String.class) == Boolean.parseBoolean(args[0]))
                    {
                    throw new AssertionError("reflection policy acceptance or rejection changed");
                    }
                assertCallerRemainsRestricted();
                return null;
                }, context);
            }

        private static void assertCallerRemainsRestricted()
            {
            assertDenied(new PropertyPermission("coherence.reflect.filter", "read"));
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
