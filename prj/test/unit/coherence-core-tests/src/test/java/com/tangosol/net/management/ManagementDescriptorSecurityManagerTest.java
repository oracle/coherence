/*
 * Copyright (c) 2026, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */
package com.tangosol.net.management;

import javax.management.MBeanPermission;
import javax.management.MBeanServer;
import javax.management.MBeanServerFactory;
import javax.management.ObjectName;
import javax.management.StandardMBean;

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
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Enumeration;
import java.util.List;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * Management descriptor lookup while preserving caller attribute permissions.
 *
 * @author phf  2026.10.24
 * @since 26.10
 */
class ManagementDescriptorSecurityManagerTest
    {
    @Test
    void shouldReadAttributeWithoutGrantingMetadataPermission() throws Exception
        {
        runProbe("read");
        }

    @Test
    void shouldKeepCallerAttributePermissionEnforced() throws Exception
        {
        runProbe("denied-read");
        }

    @Test
    void shouldRejectMissingAttribute() throws Exception
        {
        runProbe("missing");
        }

    private void runProbe(String scenario) throws Exception
        {
        int version = Runtime.version().feature();
        assumeTrue(version >= 17 && version < 24, "requires an available SecurityManager");
        String classPath = System.getProperty("surefire.test.class.path", System.getProperty("java.class.path"));
        List<String> command = new ArrayList<>(Arrays.asList(
                Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                "-Dcoherence.security.mode=hardened",
                "-Dcoherence.cluster=management-descriptor-" + System.nanoTime(),
                "-Dtangosol.coherence.cluster=management-descriptor-" + System.nanoTime(),
                "-cp", classPath, Probe.class.getName(), scenario));
        if (version >= 17)
            {
            command.add(1, "-Djava.security.manager=allow");
            }
        Process process = new ProcessBuilder(command).redirectErrorStream(true).start();
        try
            {
            assertTrue(process.waitFor(30, TimeUnit.SECONDS), "management descriptor probe timed out");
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

            MBeanServer server = MBeanServerFactory.createMBeanServer();
            ObjectName name = new ObjectName("Coherence:type=TestPolicy");
            server.registerMBean(new StandardMBean(new TestBean(), TestBeanMBean.class), name);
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
                    return !(permission instanceof MBeanPermission &&
                            (permission.getActions().contains("getMBeanInfo")
                            || args[0].equals("denied-read") && permission.getActions().contains("getAttribute")));
                    }
                };
            AccessControlContext context = new AccessControlContext(
                    new ProtectionDomain[] {new ProtectionDomain(null, callerPermissions)});
            AccessController.doPrivileged((java.security.PrivilegedExceptionAction<Void>) () ->
                {
                assertCallerRemainsRestricted();
                boolean missing = args[0].equals("missing");
                try
                    {
                    ManagementInvocationPolicy.validateGetAttribute(server, name,
                            missing ? "Missing" : "Value", "test");
                    if (missing)
                        {
                        throw new AssertionError("missing attribute was accepted");
                        }
                    Object value = server.getAttribute(name, "Value");
                    if (args[0].equals("denied-read") || !Integer.valueOf(41).equals(value))
                        {
                        throw new AssertionError("attribute authorization changed");
                        }
                    }
                catch (AccessControlException expected)
                    {
                    if (!args[0].equals("denied-read")
                            || !expected.getPermission().getActions().equals("getAttribute"))
                        {
                        throw expected;
                        }
                    }
                catch (SecurityException expected)
                    {
                    if (!missing || !"Unsupported management invocation".equals(expected.getMessage()))
                        {
                        throw expected;
                        }
                    }
                assertCallerRemainsRestricted();
                return null;
                }, context);
            }

        private static void assertCallerRemainsRestricted()
            {
            assertDenied(new MBeanPermission("*", "getMBeanInfo"));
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
    public interface TestBeanMBean
        {
        int getValue();
        }

    public static class TestBean implements TestBeanMBean
        {
        public int getValue()
            {
            return 41;
            }
        }

    }
