/*
 * Copyright (c) 2026, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */
package com.tangosol.net.security;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import javax.security.auth.Subject;

import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.security.AccessControlException;
import java.security.AllPermission;
import java.security.CodeSource;
import java.security.PermissionCollection;
import java.security.Permissions;
import java.security.Policy;
import java.security.Principal;
import java.security.PrivilegedAction;
import java.security.PrivilegedExceptionAction;
import java.security.ProtectionDomain;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * Real-SecurityManager coverage for privileged actions, JAAS identity, and callback restrictions.
 *
 * @author phf  2026.10.24
 * @since 26.10
 */
class SecurityManagerSubjectBoundaryTest
    {
    @ParameterizedTest
    @ValueSource(strings = {"do-as", "privileged", "if-secure", "fallback", "runnable"})
    void shouldRunActionFromVirtualThread(String mode) throws Exception
        {
        runProbe("virtual-action", mode);
        }

    @ParameterizedTest
    @ValueSource(strings = {"do-as", "privileged", "if-secure", "fallback", "runnable"})
    void shouldRunSuppliedActionFromVirtualThread(String mode) throws Exception
        {
        runProbe("virtual-supplier", mode);
        }

    @ParameterizedTest
    @ValueSource(strings = {"do-as", "privileged", "if-secure", "fallback", "runnable"})
    void shouldPreserveSubjectForAction(String mode) throws Exception
        {
        runProbe("subject-action", mode);
        }

    @ParameterizedTest
    @ValueSource(strings = {"do-as", "privileged", "if-secure", "fallback", "runnable"})
    void shouldPreserveSubjectForSuppliedAction(String mode) throws Exception
        {
        runProbe("subject-supplier", mode);
        }

    @ParameterizedTest
    @ValueSource(strings = {"do-as", "privileged", "if-secure", "fallback", "runnable"})
    void shouldKeepUntrustedActionRestricted(String mode) throws Exception
        {
        runProbe("untrusted-action", mode);
        }

    @ParameterizedTest
    @ValueSource(strings = {"do-as", "privileged", "if-secure", "fallback", "runnable"})
    void shouldKeepUntrustedSuppliedActionRestricted(String mode) throws Exception
        {
        runProbe("untrusted-supplier", mode);
        }

    private void runProbe(String scenario, String mode) throws Exception
        {
        int version = Runtime.version().feature();
        assumeTrue(version >= 21 && version < 24, "requires an available SecurityManager");
        String classPath = System.getProperty("surefire.test.class.path", System.getProperty("java.class.path"));
        Process process = new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                "-Djava.security.manager=allow", "-Dcoherence.cluster=subject-boundary-" + System.nanoTime(),
                "-cp", classPath, Probe.class.getName(), scenario, mode).redirectErrorStream(true).start();
        try
            {
            assertTrue(process.waitFor(30, TimeUnit.SECONDS), "Subject boundary probe timed out");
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
                    if (source == null || source.getLocation() == null
                            || !source.getLocation().toString().startsWith("file:/security207-untrusted/"))
                        {
                        permissions.add(new AllPermission());
                        }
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
            var constructor = Class.forName("com.tangosol.net.security.SecurityManagerWrapperImpl")
                    .getDeclaredConstructor();
            constructor.setAccessible(true);
            SecurityManagerWrapper wrapper = (SecurityManagerWrapper) constructor.newInstance();
            String scenario = args[0];
            boolean supplied = scenario.endsWith("supplier");
            if (scenario.startsWith("virtual"))
                {
                CompletableFuture<Object> result = new CompletableFuture<>();
                Thread thread = (Thread) Thread.class.getMethod("startVirtualThread", Runnable.class)
                        .invoke(null, (Runnable) () ->
                    {
                    try
                        {
                        result.complete(invoke(wrapper, args[1], supplied, () -> "executed"));
                        }
                    catch (Throwable failure)
                        {
                        result.completeExceptionally(failure);
                        }
                    });
                thread.join();
                if (!"executed".equals(result.get()))
                    {
                    throw new AssertionError("virtual-thread action was not executed");
                    }
                }
            else if (scenario.startsWith("subject"))
                {
                Subject subject = new Subject(false, Set.of((Principal) () -> "test-user"), Set.of(), Set.of());
                Subject.doAs(subject, (PrivilegedExceptionAction<Void>) () ->
                    {
                    if (invoke(wrapper, args[1], supplied, wrapper::getCurrentSubject) != subject)
                        {
                        throw new AssertionError("authenticated Subject was lost");
                        }
                    return null;
                    });
                }
            else if (scenario.startsWith("untrusted"))
                {
                String name = RestrictedAction.class.getName();
                byte[] bytes;
                try (var stream = Probe.class.getClassLoader().getResourceAsStream(name.replace('.', '/') + ".class"))
                    {
                    bytes = stream.readAllBytes();
                    }
                CodeSource source = new CodeSource(URI.create("file:/security207-untrusted/").toURL(),
                        (java.security.cert.Certificate[]) null);
                ProtectionDomain domain = new ProtectionDomain(source, new Permissions());
                Class<?> actionClass = new ClassLoader(Probe.class.getClassLoader())
                    {
                    Class<?> defineAction()
                        {
                        return defineClass(name, bytes, 0, bytes.length, domain);
                        }
                    }.defineAction();
                @SuppressWarnings("unchecked")
                PrivilegedAction<Object> action = (PrivilegedAction<Object>) actionClass.getConstructor().newInstance();
                try
                    {
                    invoke(wrapper, args[1], supplied, action);
                    throw new AssertionError("untrusted callback unexpectedly read user.home");
                    }
                catch (RuntimeException failure)
                    {
                    Throwable cause = failure;
                    while (cause instanceof CompletionException && cause.getCause() != null)
                        {
                        cause = cause.getCause();
                        }
                    if (!(cause instanceof AccessControlException))
                        {
                        throw failure;
                        }
                    AccessControlException expected = (AccessControlException) cause;
                    if (!expected.getPermission().getName().equals("user.home"))
                        {
                        throw failure;
                        }
                    }
                }
            else
                {
                throw new AssertionError("unknown scenario " + scenario);
                }
            }

        private static <T> T invoke(SecurityManagerWrapper wrapper, String mode, boolean supplied,
                PrivilegedAction<T> action) throws Exception
            {
            if (mode.equals("privileged"))
                {
                return supplied ? wrapper.doPrivileged((PrivilegedExceptionAction<T>) action::run)
                        : wrapper.doPrivileged(action);
                }
            if (mode.equals("if-secure"))
                {
                return supplied ? wrapper.doIfSecure((PrivilegedExceptionAction<T>) action::run)
                        : wrapper.doIfSecure(action);
                }
            if (mode.equals("fallback"))
                {
                return supplied ? wrapper.doIfSecure((Supplier<PrivilegedAction<T>>) () -> action, () -> null)
                        : wrapper.doIfSecure(action, () -> null);
                }
            if (mode.equals("runnable"))
                {
                AtomicReference<T> result = new AtomicReference<>();
                PrivilegedAction<?> capture = () ->
                    {
                    result.set(action.run());
                    return null;
                    };
                if (supplied)
                    {
                    wrapper.doIfSecure((Supplier<PrivilegedAction<?>>) () -> capture, () -> {});
                    }
                else
                    {
                    wrapper.doIfSecure(capture, () -> {});
                    }
                return result.get();
                }
            return supplied
                    ? wrapper.doIfSecureInDoAsAction((Supplier<PrivilegedAction<T>>) () -> action, () -> null)
                    : wrapper.doIfSecureInDoAsAction(action, () -> null);
            }
        }

    public static class RestrictedAction implements PrivilegedAction<Object>
        {
        public RestrictedAction() {}

        @Override
        public Object run()
            {
            return System.getProperty("user.home");
            }
        }
    }
