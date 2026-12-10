/*
 * Copyright (c) 2026, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */
package com.tangosol.internal.util;

import org.junit.Test;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.security.AccessControlContext;
import java.security.AccessControlException;
import java.security.AccessController;
import java.security.AllPermission;
import java.security.CodeSource;
import java.security.Permission;
import java.security.PermissionCollection;
import java.security.Permissions;
import java.security.Policy;
import java.security.PrivilegedExceptionAction;
import java.security.ProtectionDomain;
import java.util.Collections;
import java.util.Enumeration;
import java.util.PropertyPermission;
import java.util.concurrent.TimeUnit;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

/**
 * Cold component initialization without granting the caller configuration access.
 *
 * @author phf  2026.10.24
 * @since 26.10
 */
public class DaemonsSecurityManagerTest
    {
    @Test
    public void shouldInitializeComponentFromRestrictedCaller() throws Exception
        {
        String classPath = System.getProperty("surefire.test.class.path", System.getProperty("java.class.path"));
        Process process = new ProcessBuilder(new File(System.getProperty("java.home"), "bin/java").toString(),
                "-Dtangosol.coherence.cluster=daemons-security-" + System.nanoTime(),
                "-cp", classPath, Probe.class.getName()).redirectErrorStream(true).start();
        try
            {
            assertTrue("cold-initialization probe timed out", process.waitFor(30, TimeUnit.SECONDS));
            ByteArrayOutputStream output = new ByteArrayOutputStream();
            InputStream stream = process.getInputStream();
            byte[] buffer = new byte[4096];
            int count;
            while ((count = stream.read(buffer)) != -1)
                {
                output.write(buffer, 0, count);
                }
            assertEquals(new String(output.toByteArray(), StandardCharsets.UTF_8), 0, process.exitValue());
            }
        finally
            {
            if (process.isAlive())
                {
                process.destroyForcibly();
                }
            }
        }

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
                    return !(permission instanceof RuntimePermission
                            && permission.getName().equals("modifyThread"))
                            && !(permission instanceof PropertyPermission
                            && (permission.getName().equals("coherence.daemonpool.debug")
                            || permission.getName().equals("tangosol.coherence.daemonpool.debug")));
                    }
                };
            AccessControlContext context = new AccessControlContext(
                    new ProtectionDomain[] {new ProtectionDomain(null, callerPermissions)});
            AccessController.doPrivileged((PrivilegedExceptionAction<Void>) () ->
                {
                assertCallerRemainsRestricted();
                Class.forName("com.tangosol.internal.util.Daemons");
                assertCallerRemainsRestricted();
                return null;
                }, context);
            }

        private static void assertCallerRemainsRestricted()
            {
            assertDenied(new RuntimePermission("modifyThread"));
            assertDenied(new PropertyPermission("coherence.daemonpool.debug", "read"));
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
