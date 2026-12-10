/*
 * Copyright (c) 2026, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */
package com.tangosol.coherence.management.internal.resources;

import com.tangosol.net.management.MBeanAccessor.QueryBuilder;
import com.tangosol.net.management.MBeanServerProxy;

import com.tangosol.util.Filter;
import com.tangosol.util.filter.AlwaysFilter;

import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.Set;

import org.junit.Test;

import static org.hamcrest.CoreMatchers.is;
import static org.hamcrest.MatcherAssert.assertThat;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

public class AbstractManagementResourceTest
    {
    @Test
    public void shouldKeepOnlyNamesInTheSelectedDomainPartition()
        {
        assertThat(queryKeys(new QueryBuilder.EqualsValueFilter("Accounts")), is(Collections.singleton(ACCOUNTS)));
        }

    @Test
    public void shouldKeepOnlyUnpartitionedNamesWhenThePartitionIsAbsent()
        {
        assertThat(queryKeys(new QueryBuilder.NullValueFilter()), is(Collections.singleton(UNPARTITIONED)));
        }

    private Set<String> queryKeys(Filter<String> filter)
        {
        MBeanServerProxy proxy = mock(MBeanServerProxy.class);
        Set<String> setNames = new HashSet<>(Arrays.asList(ACCOUNTS, PAYMENTS, UNPARTITIONED));
        when(proxy.queryNames("Coherence:type=Cache,*", AlwaysFilter.INSTANCE()))
                .thenReturn(Collections.unmodifiableSet(setNames));

        QueryBuilder query = new QueryBuilder().withBaseQuery("Coherence:type=Cache")
                .withFilter(AbstractManagementResource.DOMAIN_PARTITION, filter);
        return new TestResource(proxy).queryKeys(query);
        }

    private static class TestResource
            extends AbstractManagementResource
        {
        private TestResource(MBeanServerProxy proxy)
            {
            m_mBeanServerProxy = proxy;
            }
        }

    private static final String ACCOUNTS      = "Coherence:type=Cache,name=customers,domainPartition=Accounts";
    private static final String PAYMENTS      = "Coherence:type=Cache,name=customers,domainPartition=Payments";
    private static final String UNPARTITIONED = "Coherence:type=Cache,name=customers";
    }
