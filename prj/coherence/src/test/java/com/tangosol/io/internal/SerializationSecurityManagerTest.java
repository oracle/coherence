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

import org.junit.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Paths;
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
import java.io.ObjectInputStream;
import java.io.ObjectOutputStream;
import java.io.SerializablePermission;
import java.security.PrivilegedExceptionAction;
import java.util.concurrent.TimeUnit;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;
import static org.junit.Assume.assumeTrue;

/**
 * Library-owned serialization guards under a restricted caller.
 *
 * @author phf  2026.10.24
 * @since 26.10
 */
public class SerializationSecurityManagerTest
    {
    @Test
    public void shouldInstallFilterWithoutGrantingCallerFilterPermission() throws Exception
        {
        runProbe("install-filter");
        }

    @Test
    public void shouldRetainBridgeFilterRejection() throws Exception
        {
        runProbe("reject-filter");
        }

    @Test
    public void shouldLoadMetadataWithoutGrantingCallerJarReadPermission() throws Exception
        {
        runProbe("schema-read");
        }

    private void runProbe(String scenario) throws Exception
        {
        int version = Integer.parseInt(System.getProperty("java.specification.version").replace("1.", ""));
        assumeTrue("requires an available SecurityManager", version >= 8 && version < 24);
        String classPath = System.getProperty("surefire.test.class.path", System.getProperty("java.class.path"));
        Process process = new ProcessBuilder(Paths.get(System.getProperty("java.home"), "bin", "java").toString(),
                "-Dcoherence.security.mode=hardened",
                "-Dcoherence.cluster=serialization-security-" + System.nanoTime(),
                "-Dtangosol.coherence.cluster=serialization-security-" + System.nanoTime(),
                "-cp", classPath, Probe.class.getName(), scenario)
                .redirectErrorStream(true).start();
        try
            {
            assertTrue("serialization probe timed out", process.waitFor(30, TimeUnit.SECONDS));
            String output = new String(readOutput(process.getInputStream()), StandardCharsets.UTF_8);
            assertEquals(output, 0, process.exitValue());
            }
        finally
            {
            if (process.isAlive())
                {
                process.destroyForcibly();
                }
            }
        }

    private static byte[] readOutput(java.io.InputStream stream) throws java.io.IOException
        {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        byte[] buffer = new byte[1024];
        int count;
        while ((count = stream.read(buffer)) != -1)
            {
            bytes.write(buffer, 0, count);
            }
        return bytes.toByteArray();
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
                    return Collections.enumeration(Collections.<Permission>emptyList());
                    }

                @Override
                public boolean implies(Permission permission)
                    {
                    return !(permission instanceof SerializablePermission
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
                else
                    {
                    ByteArrayOutputStream bytes = new ByteArrayOutputStream();
                    try (ObjectOutputStream out = new ObjectOutputStream(bytes))
                        {
                        out.writeObject(new int[] {1, 2});
                        }
                    boolean reject = args[0].equals("reject-filter");
                    Object filter = reject ? rejectingFilter() : null;
                    try (ObjectInputStream in = ExternalizableHelper.newFilteredObjectInputStream(
                            new ByteArrayInputStream(bytes.toByteArray()), Probe.class.getClassLoader(), filter))
                        {
                        if (objectInputFilter(in) == null)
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

        @SuppressWarnings({"unchecked", "rawtypes"})
        private static Object rejectingFilter() throws Exception
            {
            Class<?> filter = filterClass();
            Object rejected = Enum.valueOf((Class) Class.forName(filter.getName() + "$Status"), "REJECTED");
            return java.lang.reflect.Proxy.newProxyInstance(filter.getClassLoader(), new Class<?>[] {filter},
                    (proxy, method, args) ->
                        {
                        switch (method.getName())
                            {
                            case "checkInput": return rejected;
                            case "toString": return "rejecting filter";
                            case "hashCode": return System.identityHashCode(proxy);
                            case "equals": return proxy == args[0];
                            default: throw new AssertionError(method);
                            }
                        });
            }

        private static Class<?> filterClass() throws ClassNotFoundException
            {
            try
                {
                return Class.forName("java.io.ObjectInputFilter");
                }
            catch (ClassNotFoundException ignored)
                {
                return Class.forName("sun.misc.ObjectInputFilter");
                }
            }

        private static Object objectInputFilter(ObjectInputStream stream) throws Exception
            {
            Class<?> filter = filterClass();
            if (filter.getName().startsWith("java.io."))
                {
                return ObjectInputStream.class.getMethod("getObjectInputFilter").invoke(stream);
                }
            return Class.forName(filter.getName() + "$Config")
                    .getMethod("getObjectInputFilter", ObjectInputStream.class).invoke(null, stream);
            }

        private static void assertCallerRemainsRestricted()
            {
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
