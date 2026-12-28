/*
 * Copyright (c) 2026, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */
package com.tangosol.coherence.component.net.management;

import com.tangosol.coherence.component.net.Member;
import com.tangosol.coherence.component.net.memberSet.actualMemberSet.ServiceMemberSet;
import com.tangosol.coherence.component.util.daemon.queueProcessor.service.Grid;
import com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.InvocationService;
import com.tangosol.coherence.component.util.safeService.SafeInvocationService;

import java.net.InetAddress;
import java.util.Collections;
import javax.management.remote.JMXServiceURL;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Tests management publication when the service detaches during shutdown.
 *
 * @author Aleksandar Seovic  2026.12.28
 * @since 27.01
 */
public class ConnectorLifecycleTest
    {
    @Test
    public void shouldHaveNoSeniorWithoutAService()
        {
        assertNull(new Connector().getDynamicSenior());
        }

    @Test
    public void shouldHaveNoSeniorAfterInternalServiceDetaches()
        {
        Connector connector = new Connector();
        SafeInvocationService service = mock(SafeInvocationService.class);
        connector.setService(service);

        assertNull(connector.getDynamicSenior());
        verify(service, never()).getRunningService();
        }

    @Test
    public void shouldIgnorePublishAfterConnectorDetaches() throws Exception
        {
        Connector connector = new Connector();
        connector.setService(mock(SafeInvocationService.class));
        connector.setService(null);
        assertIgnored(connector);
        }

    @Test
    public void shouldIgnorePublishAfterInternalServiceDetaches() throws Exception
        {
        Connector connector = new Connector();
        SafeInvocationService service = mock(SafeInvocationService.class);
        connector.setService(service);
        assertIgnored(connector);
        verify(service, never()).getRunningService();
        }

    @Test
    public void shouldTolerateDetachmentDuringLookup() throws Exception
        {
        Connector connector = new Connector();
        SafeInvocationService service = mock(SafeInvocationService.class);
        connector.setService(service);
        when(service.getService()).thenAnswer(invocation ->
            {
            connector.setService(null);
            return null;
            });
        assertIgnored(connector);
        verify(service, never()).getRunningService();
        }

    @Test
    public void shouldPublishFromSeniorAfterReattachment() throws Exception
        {
        Connector connector = new Connector();
        connector.setService(null);
        assertNull(connector.getDynamicSenior());
        SafeInvocationService service = mock(SafeInvocationService.class);
        final Member member = new Member();
        member.setId(1);
        final ServiceMemberSet members = new ServiceMemberSet();
        members.add(member);
        members.setServiceJoinTime(1, 1L);
        Grid grid = new InvocationService(null, null, false)
            {
            @Override
            public Member getThisMember()
                {
                return member;
                }

            @Override
            public ServiceMemberSet getServiceMemberSet()
                {
                return members;
                }
            };
        when(service.getService()).thenReturn(grid);
        connector.setService(service);
        connector.setManagingDynamic(true);

        assertSame(member, connector.getDynamicSenior());
        Connector$Publish publish = publish(member);
        connector.onPublish(publish);
        assertEquals(publish.getJMXServiceURL(), connector.getJmxServiceUrl());
        assertEquals(publish.getListenAddresses(), connector.getJmxListenAddresses());
        verify(service, never()).getRunningService();
        }

    private static void assertIgnored(Connector connector) throws Exception
        {
        JMXServiceURL original = new JMXServiceURL("service:jmx:rmi://127.0.0.1:9000");
        connector.setJmxServiceUrl(original);
        connector.setJmxListenAddresses(Collections.emptySet());
        Member member = new Member();
        member.setId(1);
        connector.onPublish(publish(member));
        assertSame(original, connector.getJmxServiceUrl());
        assertEquals(Collections.emptySet(), connector.getJmxListenAddresses());
        }

    private static Connector$Publish publish(Member member) throws Exception
        {
        Connector$Publish publish = new Connector$Publish();
        publish.setInvocationSender(member);
        publish.setJMXServiceURL(new JMXServiceURL("service:jmx:rmi://127.0.0.1:9001"));
        publish.setListenAddresses(Collections.singleton(InetAddress.getLoopbackAddress()));
        return publish;
        }
    }
