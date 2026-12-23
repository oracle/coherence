/*
 * Copyright (c) 2026, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */
package com.tangosol.coherence.component.net.management;

import com.tangosol.coherence.component.net.management.gateway.Remote;
import com.tangosol.coherence.component.net.management.model.localModel.ClusterNodeModel;
import com.tangosol.coherence.component.util.SafeCluster;

import com.tangosol.util.Filter;

import org.junit.Before;
import org.junit.Test;

import java.util.Arrays;
import java.util.HashSet;

import javax.management.ObjectName;

import static java.util.Collections.emptySet;
import static java.util.Collections.singleton;

import static org.junit.Assert.assertEquals;

/**
 * Tests MBean name queries on a remotely managed member.
 */
public class GatewayLocalQueryTest
    {
    @Before
    @SuppressWarnings("unchecked")
    public void setUp()
        {
        SafeCluster cluster = new SafeCluster();
        cluster.getSurrogateMember().setId(7);
        m_gateway.setCluster(cluster);
        m_gateway.getLocalModels().put(NODE, new ClusterNodeModel());
        m_gateway.getLocalModels().put("type=Node,nodeId=8", new ClusterNodeModel());
        }

    @Test
    public void shouldResolveLocalNodeWithoutRedispatching()
            throws Exception
        {
        assertEquals(singleton(NODE), m_gateway.queryNames("type=Node,nodeId=7,*", null));
        assertEquals(singleton(NODE), m_gateway.queryNames(new ObjectName(":nodeId=7,type=Node,*"), null));
        assertEquals(emptySet(), m_gateway.queryNames("type=Service,nodeId=7,*", null));
        }

    @Test
    public void shouldDelegateDomainQualifiedQueries()
        {
        assertDelegated("Coherence*:type=Node,nodeId=7,*");
        assertDelegated("Coherence:nodeId=7,type=Node,*");
        }

    @Test
    public void shouldOnlyResolvePropertyListPatternsForTheLocalNode()
        {
        assertDelegated("type=Node,nodeId=8,*");
        assertDelegated("type=Node,othernodeId=7,*");
        assertDelegated("type=Node,name=\"nodeId=7,other\",*");
        assertDelegated("nodeId=7,type=N*");
        }

    @Test
    public void shouldFilterEachMatchingObjectName()
        {
        Filter<ObjectName> filter = name -> "7".equals(name.getKeyProperty("nodeId"));

        assertEquals(singleton(NODE), m_gateway.local().queryNames("type=Node,*", filter));
        assertEquals(singleton(NODE), m_gateway.local().queryNames((String) null, filter));
        assertEquals(emptySet(), m_gateway.local().queryNames("type=Service,*", filter));
        }

    @Test
    public void shouldReturnAllLocalNamesWithoutAPatternOrFilter()
        {
        assertEquals(new HashSet<>(Arrays.asList(NODE, "type=Node,nodeId=8")),
                m_gateway.local().queryNames((String) null, null));
        }

    @Test
    public void shouldDelegateNullObjectName()
        {
        assertEquals(singleton(null), m_gateway.queryNames((ObjectName) null, null));
        }

    private void assertDelegated(String sPattern)
        {
        assertEquals(singleton(sPattern), m_gateway.queryNames(sPattern, null));
        }

    private static final String NODE = "type=Node,nodeId=7";

    // Echo the request pattern to distinguish delegated queries from local results.
    private final Remote m_gateway = new Remote()
        {
        @Override
        public Connector ensureRunningConnector()
            {
            return new Connector()
                {
                @Override
                public Object sendProxyRequest(Connector.InvokeRemote task)
                    {
                    return singleton(task.getQueryPattern());
                    }
                };
            }
        };
    }
