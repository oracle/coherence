/*
 * Copyright (c) 2026, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */
package com.tangosol.internal.management.resources;

import com.tangosol.internal.http.HttpRequest;
import com.tangosol.internal.http.Response;
import com.tangosol.net.management.MBeanAccessor;
import com.tangosol.net.management.MBeanAccessor.QueryBuilder;

import org.junit.Test;

import java.net.URI;
import java.util.Map;
import java.util.UUID;

import static org.junit.Assert.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/**
 * Explicit drain routes validate requests and preserve management authorization.
 *
 * @author Aleks Seovic  2026.11.06
 * @since 27.01
 */
public class MemberDrainResourceTest
    {
    @Test
    public void shouldReturnAcceptedOperationIdentity()
        {
        Resource resource = new Resource();
        String id = UUID.randomUUID().toString();
        resource.body = Map.of("timeoutMillis", 1000, "requestId", id);
        when(resource.accessor.invoke(any(), eq("startDrain"), any(), any())).thenReturn(Map.of("node", Map.of("id", id)));
        Response response = resource.startDrain(request());
        assertEquals(202, response.getStatus().getStatusCode());
        assertEquals(Map.of("id", id), response.getEntity());
        assertEquals("http://localhost/members/1/drain/" + id, response.getHeaders().getFirst("Location"));
        }

    @Test
    public void shouldLinkToTheSameOperationAfterResumeOrCancellation()
        {
        for (String action : new String[] {"resume", "cancel"})
            {
            Resource resource = new Resource();
            HttpRequest request = request();
            String id = request.getFirstPathParameter("drainId");
            String location = "http://localhost/members/1/drain/" + id;
            when(request.getRequestURI()).thenReturn(URI.create(location + "/" + action));
            when(resource.accessor.invoke(any(), eq(action + "Drain"), any(), any()))
                    .thenReturn(Map.of("node", Map.of("id", id)));
            Response response = "resume".equals(action) ? resource.resumeDrain(request) : resource.cancelDrain(request);
            assertEquals(202, response.getStatus().getStatusCode());
            assertEquals(location, response.getHeaders().getFirst("Location"));
            }
        }

    @Test
    public void shouldRejectInvalidRequestBeforeInvokingManagement()
        {
        for (Object timeout : new Object[] {0L, -1L, 0.5, "1000", 700000000L})
            {
            Resource resource = new Resource();
            resource.body = Map.of("timeoutMillis", timeout);
            assertEquals(400, resource.startDrain(request()).getStatus().getStatusCode());
            verifyNoInteractions(resource.accessor);
            }
        }

    @Test
    public void shouldRejectNullOrNonStringRequestIdentity()
        {
        for (Object identity : new Object[] {null, 123, "invalid"})
            {
            Resource resource = new Resource();
            resource.body = new java.util.HashMap<>();
            resource.body.put("requestId", identity);
            assertEquals(400, resource.startDrain(request()).getStatus().getStatusCode());
            verifyNoInteractions(resource.accessor);
            }
        }

    @Test
    public void shouldReturnNotFoundForAnUnknownOperation()
        {
        Resource resource = new Resource();
        when(resource.accessor.invoke(any(), eq("getDrainStatus"), any(), any()))
                .thenReturn(Map.of("node", Map.of("error", "NOT_FOUND")));
        assertEquals(404, resource.getDrainStatus(request()).getStatus().getStatusCode());
        }

    @Test
    public void shouldPreserveReadOnlyOrAuthorizationDenial()
        {
        Resource resource = new Resource();
        when(resource.accessor.invoke(any(), eq("cancelDrain"), any(), any()))
                .thenThrow(new SecurityException("read-only"));
        assertEquals(403, resource.cancelDrain(request()).getStatus().getStatusCode());
        }

    @Test
    public void shouldReportInvalidResumeStateAsConflict()
        {
        Resource resource = new Resource();
        when(resource.accessor.invoke(any(), eq("resumeDrain"), any(), any()))
                .thenThrow(new IllegalStateException("attempt is not paused"));
        assertEquals(409, resource.resumeDrain(request()).getStatus().getStatusCode());
        }

    @Test
    public void shouldKeepGenericOperationAllowlistRestricted()
        {
        Resource resource = new Resource();
        HttpRequest request = request();
        when(request.getFirstPathParameter("operationName")).thenReturn("startDrain");
        assertEquals(404, resource.executeOperation(request).getStatus().getStatusCode());
        verifyNoInteractions(resource.accessor);
        }

    @Test
    public void shouldRejectAnAmbiguousMemberBeforeMutation()
        {
        Resource resource = new Resource();
        when(resource.accessor.queryKeys(any())).thenReturn(java.util.Set.of("one", "two"));
        assertEquals(409, resource.startDrain(request()).getStatus().getStatusCode());
        verify(resource.accessor, never()).invoke(any(), any(), any(), any());
        }

    private static HttpRequest request()
        {
        HttpRequest request = mock(HttpRequest.class);
        when(request.getRequestURI()).thenReturn(URI.create("http://localhost/members/1/drain"));
        when(request.getBaseURI()).thenReturn(URI.create("http://localhost/"));
        when(request.getFirstPathParameter("drainId")).thenReturn(UUID.randomUUID().toString());
        return request;
        }

    private static class Resource extends ClusterMemberResource
        {
        @Override
        protected Map<String, Object> getJsonBody(HttpRequest request) { return body; }
        @Override
        protected MBeanAccessor ensureBeanAccessor(HttpRequest request) { return accessor; }
        @Override
        protected QueryBuilder getQuery(HttpRequest request, String member)
            {
            return new QueryBuilder().withBaseQuery("type=Node").withMember("1");
            }
        Resource()
            {
            when(accessor.queryKeys(any())).thenReturn(java.util.Set.of("node"));
            }
        Map<String, Object> body = Map.of();
        final MBeanAccessor accessor = mock(MBeanAccessor.class);
        }
    }
