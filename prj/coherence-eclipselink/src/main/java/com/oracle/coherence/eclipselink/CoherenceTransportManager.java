/*
 * Copyright (c) 2027, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */
package com.oracle.coherence.eclipselink;

import com.tangosol.net.CacheFactory;
import com.tangosol.net.Coherence;

import com.tangosol.run.xml.XmlElement;

import java.util.Collection;
import java.util.Map;

import java.util.concurrent.CompletionException;

import org.eclipse.persistence.internal.sessions.AbstractSession;

import org.eclipse.persistence.internal.sessions.coordination.RemoteConnection;

import org.eclipse.persistence.sessions.coordination.CommandProcessor;
import org.eclipse.persistence.sessions.coordination.DiscoveryManager;
import org.eclipse.persistence.sessions.coordination.RemoteCommandManager;
import org.eclipse.persistence.sessions.coordination.broadcast.BroadcastTransportManager;
import org.eclipse.persistence.sessions.serializers.JavaSerializer;
import org.eclipse.persistence.sessions.serializers.Serializer;

/**
 * EclipseLink cache-coordination transport. Operators select it with
 * {@code eclipselink.cache.coordination.protocol}.
 * <p>
 * Commits publish identity invalidations on a Coherence topic. Find and JPQL stay on the local cache.
 */
public class CoherenceTransportManager
        extends BroadcastTransportManager
    {
    /**
     * Optional persistence-unit property. When this module starts the cluster member, the value is
     * written into the cluster configuration before {@code start()}.
     */
    public static final String CLUSTER_PROPERTY = "eclipselink.cache.coordination.coherence.cluster";

    private static final Object CLUSTER_LOCK = new Object();

    private static final String CLUSTER_SYSTEM_PROPERTY = "coherence.cluster";

    private final TopicSource source;

    private boolean repairNext;

    public CoherenceTransportManager()
        {
        this.source = null;
        }

    public CoherenceTransportManager(RemoteCommandManager rcm)
        {
        super(rcm);
        this.source = null;
        }

    CoherenceTransportManager(RemoteCommandManager rcm, TopicSource source)
        {
        super(rcm);
        this.source = source;
        }

    @Override
    public DiscoveryManager createDiscoveryManager()
        {
        return null;
        }

    @Override
    public void createConnections()
        {
        requireJavaSerializer();
        if (source == null)
            {
            ensureMember(clusterName());
            }
        createLocalConnection();
        createExternalConnection();
        }

    @Override
    public void createLocalConnection()
        {
        synchronized (this)
            {
            if (localConnection instanceof CoherenceRemoteConnection existing && existing.isActive())
                {
                return;
                }
            boolean repair = repairNext;
            repairNext = false;
            try
                {
                setTopicName(rcm.getChannel());
                CoherenceRemoteConnection.Link link = source == null
                        ? CoherenceRemoteConnection.live(rcm.getChannel())
                        : source.open(rcm.getChannel());
                localConnection = new CoherenceRemoteConnection(rcm, link, repair);
                }
            catch (RuntimeException exception)
                {
                rcm.handleException(exception);
                }
            }
        }

    /**
     * Put the local connection into the propagation map unless a different live connection is already there.
     */
    public void createExternalConnection()
        {
        synchronized (this)
            {
            if (localConnection == null)
                {
                return;
                }
            String serviceId = rcm.getServiceId().getId();
            RemoteConnection current = connectionsToExternalServices.get(serviceId);
            if (current == null
                    || current == localConnection
                    || (current instanceof CoherenceRemoteConnection existing && !existing.isActive()))
                {
                connectionsToExternalServices.put(serviceId, localConnection);
                }
            }
        }

    @Override
    public Map<String, RemoteConnection> getConnectionsToExternalServicesForCommandPropagation()
        {
        if (!rcm.isStopped())
            {
            String serviceId = rcm.getServiceId().getId();
            RemoteConnection current;
            synchronized (this)
                {
                current = connectionsToExternalServices.get(serviceId);
                }
            if (!(current instanceof CoherenceRemoteConnection link) || !link.isActive())
                {
                createLocalConnection();
                createExternalConnection();
                }
            }
        return super.getConnectionsToExternalServicesForCommandPropagation();
        }

    @Override
    public void removeLocalConnection()
        {
        synchronized (this)
            {
            localConnection = null;
            repairNext = false;
            }
        }

    @Override
    public void removeConnectionToExternalService(RemoteConnection connection)
        {
        if (connection instanceof CoherenceRemoteConnection link)
            {
            retire(link);
            }
        else
            {
            super.removeConnectionToExternalService(connection);
            }
        }

    /**
     * Drop this connection when it is still the one stored for its service id.
     * A newer connection stored under that id is left in place.
     * The next connection created after a live connection is retired invalidates the local cache once.
     */
    RemoteConnection currentConnection()
        {
        return localConnection;
        }

    void retire(CoherenceRemoteConnection connection)
        {
        synchronized (this)
            {
            String serviceId = connection.getServiceId().getId();
            boolean live = false;
            if (connectionsToExternalServices.get(serviceId) == connection)
                {
                connectionsToExternalServices.remove(serviceId);
                live = true;
                }
            if (localConnection == connection)
                {
                localConnection = null;
                live = true;
                }
            if (live)
                {
                repairNext = true;
                }
            }
        if (connection.isActive())
            {
            connection.close();
            }
        }

    private void requireJavaSerializer()
        {
        Serializer serializer = rcm.getSerializer();
        if (!(serializer instanceof JavaSerializer))
            {
            throw new IllegalStateException(
                    "Coherence coordination accepts only JavaSerializer; other serializers skip the command filter");
            }
        }

    private String clusterName()
        {
        CommandProcessor processor = rcm.getCommandProcessor();
        if (processor instanceof AbstractSession session)
            {
            Object value = session.getProperty(CLUSTER_PROPERTY);
            if (value != null)
                {
                String text = value.toString().trim();
                if (!text.isEmpty())
                    {
                    return text;
                    }
                }
            }
        return null;
        }

    private static void ensureMember(String requestedCluster)
        {
        synchronized (CLUSTER_LOCK)
            {
            Collection<Coherence> instances = Coherence.getInstances();
            boolean defaultNamed = false;
            for (Coherence instance : instances)
                {
                if (Coherence.DEFAULT_NAME.equals(instance.getName()))
                    {
                    defaultNamed = true;
                    break;
                    }
                }
            if (instances.size() > 1 && !defaultNamed)
                {
                throw new IllegalStateException(
                        "More than one Coherence instance exists and none uses the default name");
                }
            Coherence coherence = Coherence.getInstance();
            boolean startHere = coherence == null || !coherence.isStarted();
            if (startHere)
                {
                String configured = System.getProperty(CLUSTER_SYSTEM_PROPERTY);
                if (configured != null && configured.isBlank())
                    {
                    configured = null;
                    }
                if (requestedCluster != null && configured != null && !configured.equals(requestedCluster))
                    {
                    throw new IllegalStateException("coherence.cluster is " + configured
                            + " which does not match " + CLUSTER_PROPERTY + "=" + requestedCluster);
                    }
                if (requestedCluster != null)
                    {
                    XmlElement cluster = CacheFactory.getClusterConfig();
                    cluster.getSafeElement("member-identity")
                            .getSafeElement("cluster-name")
                            .setString(requestedCluster);
                    CacheFactory.setServiceConfig("Cluster", cluster);
                    }
                }
            if (coherence == null)
                {
                coherence = Coherence.clusterMember();
                }
            if (startHere)
                {
                try
                    {
                    coherence.start().join();
                    }
                catch (CompletionException exception)
                    {
                    Throwable cause = exception.getCause() == null ? exception : exception.getCause();
                    if (cause instanceof RuntimeException runtime)
                        {
                        throw runtime;
                        }
                    throw exception;
                    }
                }
            if (requestedCluster != null && !requestedCluster.equals(coherence.getCluster().getClusterName()))
                {
                throw new IllegalStateException("Coherence cluster is " + coherence.getCluster().getClusterName()
                        + " which does not match " + CLUSTER_PROPERTY + "=" + requestedCluster);
                }
            }
        }

    /**
     * Supplies the publish and receive link. Tests pass a fake. Production uses a Coherence topic.
     */
    interface TopicSource
        {
        CoherenceRemoteConnection.Link open(String topicName);
        }
    }
