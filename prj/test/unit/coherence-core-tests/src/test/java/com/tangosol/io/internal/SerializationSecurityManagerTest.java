/*
 * Copyright (c) 2026, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */
package com.tangosol.io.internal;

import com.tangosol.util.ExternalizableHelper;
import com.tangosol.internal.util.security.SecurityConfig;

import java.io.FilePermission;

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
import java.security.ProtectionDomain;
import java.util.Collections;
import java.util.Enumeration;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.InvalidClassException;
import java.io.ObjectInputFilter;
import java.io.ObjectInputStream;
import java.io.ObjectOutputStream;
import java.io.SerializablePermission;
import java.security.PrivilegedExceptionAction;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * Library-owned serialization guards under a restricted caller.
 *
 * @author phf  2026.10.24
 * @since 26.10
 */
class SerializationSecurityManagerTest
    {
    @Test
    void shouldInitializeAllowlistWithoutGrantingCallerStackWalkerPermission() throws Exception
        {
        runProbe("cold-allowlist");
        }

    @Test
    void shouldInstallFilterWithoutGrantingCallerFilterPermission() throws Exception
        {
        runProbe("install-filter");
        }

    @Test
    void shouldRetainBridgeFilterRejection() throws Exception
        {
        runProbe("reject-filter");
        }

    @Test
    void shouldLoadMetadataWithoutGrantingCallerJarReadPermission() throws Exception
        {
        runProbe("schema-read");
        }

    private void runProbe(String scenario) throws Exception
        {
        int version = Runtime.version().feature();
        assumeTrue(version >= 17 && version < 24, "requires an available SecurityManager");
        String classPath = System.getProperty("surefire.test.class.path", System.getProperty("java.class.path"));
        Process process = new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                "-Djava.security.manager=allow", "-Dcoherence.security.mode=hardened",
                "-Dcoherence.cluster=serialization-security-" + System.nanoTime(),
                "-cp", classPath, Probe.class.getName(), scenario)
                .redirectErrorStream(true).start();
        try
            {
            assertTrue(process.waitFor(30, TimeUnit.SECONDS), "serialization probe timed out");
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
                            && permission.getName().equals("getStackWalkerWithClassReference"))
                            && !(permission instanceof SerializablePermission
                            && permission.getName().equals("serialFilter"))
                            && !(permission instanceof FilePermission && permission.getName().endsWith(".jar"));
                    }
                };
            AccessControlContext context = new AccessControlContext(
                    new ProtectionDomain[] {new ProtectionDomain(null, callerPermissions)});
            AccessController.doPrivileged((PrivilegedExceptionAction<Void>) () ->
                {
                assertCallerRemainsRestricted();
                if (args[0].equals("schema-read"))
                    {
                    if (!SecurityConfig.current().contains("com.tangosol.util.InvocableMap$EntryProcessor"))
                        {
                        throw new AssertionError("library security metadata was not loaded");
                        }
                    }
                else if (args[0].equals("cold-allowlist"))
                    {
                    if (!SerializationAllowlist.isAllowed(String.class)
                            || SerializationAllowlist.isAllowed(Runtime.class))
                        {
                        throw new AssertionError("allowlist acceptance or rejection changed");
                        }
                    }
                else
                    {
                    ByteArrayOutputStream bytes = new ByteArrayOutputStream();
                    try (ObjectOutputStream out = new ObjectOutputStream(bytes))
                        {
                        out.writeObject(new int[] {1, 2});
                        }
                    boolean reject = args[0].equals("reject-filter");
                    ObjectInputFilter filter = reject ? info -> ObjectInputFilter.Status.REJECTED : null;
                    try (ObjectInputStream in = ExternalizableHelper.newFilteredObjectInputStream(
                            new ByteArrayInputStream(bytes.toByteArray()), Probe.class.getClassLoader(), filter))
                        {
                        if (in.getObjectInputFilter() == null)
                            {
                            throw new AssertionError("serialization filter was not installed");
                            }
                        try
                            {
                            int[] value = (int[]) in.readObject();
                            if (reject || value.length != 2 || value[0] != 1 || value[1] != 2)
                                {
                                throw new AssertionError("serialization filter result changed");
                                }
                            }
                        catch (InvalidClassException expected)
                            {
                            if (!reject)
                                {
                                throw expected;
                                }
                            }
                        }
                    }
                assertCallerRemainsRestricted();
                return null;
                }, context);
            }

        private static void assertCallerRemainsRestricted()
            {
            assertDenied(new RuntimePermission("getStackWalkerWithClassReference"));
            assertDenied(new SerializablePermission("serialFilter"));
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
