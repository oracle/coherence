/*
 * Copyright (c) 2027, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */
package com.oracle.coherence.eclipselink;

import com.tangosol.internal.net.topic.impl.paged.model.PagedPosition;

import java.io.IOException;

import java.lang.reflect.Field;

import java.nio.charset.StandardCharsets;

import java.util.ArrayList;
import java.util.List;

import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import org.eclipse.persistence.descriptors.ClassDescriptor;
import org.eclipse.persistence.descriptors.RelationalDescriptor;

import org.eclipse.persistence.exceptions.CommunicationException;

import org.eclipse.persistence.internal.sessions.AbstractSession;
import org.eclipse.persistence.internal.sessions.DirectToFieldChangeRecord;
import org.eclipse.persistence.internal.sessions.ObjectChangeSet;
import org.eclipse.persistence.internal.sessions.UnitOfWorkChangeSet;

import org.eclipse.persistence.sessions.DatabaseSession;
import org.eclipse.persistence.sessions.Project;

import org.eclipse.persistence.sessions.coordination.CommandManager;
import org.eclipse.persistence.sessions.coordination.CommandProcessor;
import org.eclipse.persistence.sessions.coordination.MergeChangeSetCommand;
import org.eclipse.persistence.sessions.coordination.RemoteCommandManager;
import org.eclipse.persistence.sessions.coordination.ServiceId;

import org.eclipse.persistence.sessions.serializers.JavaSerializer;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

/**
 * Connection behavior with an in-memory topic. No cluster is started.
 */
class CoherenceRemoteConnectionTest
    {
    private static final String SENTINEL = "do-not-publish-this-salary";

    private final List<CoherenceRemoteConnection> connections = new ArrayList<>();

    @AfterEach
    void closeConnections()
        {
        IdentityMessages.serializeFailure = null;
        for (CoherenceRemoteConnection connection : connections)
            {
            connection.close();
            }
        }

    @Test
    void publishedMergeDropsFieldValues()
            throws Exception
        {
        FakeLink link = new FakeLink();
        CoherenceRemoteConnection connection = connection(new RecordingProcessor(), link, false);
        byte[] original = mergeBytes(connection.getServiceId(), false);
        assertTrue(new String(original, StandardCharsets.ISO_8859_1).contains(SENTINEL));

        connection.executeCommand(original);

        assertEquals(1, link.published.size());
        byte[] published = link.published.get(0);
        assertFalse(new String(published, StandardCharsets.ISO_8859_1).contains(SENTINEL));
        MergeChangeSetCommand command = (MergeChangeSetCommand) JavaSerializer.deserializeRemoteCommand(
                JavaSerializer.instance, published, null);
        ObjectChangeSet change = command.getChangeSet(null).getAllChangeSets().values().iterator().next();
        assertEquals(ClassDescriptor.INVALIDATE_CHANGED_OBJECTS, change.getSynchronizationType());
        assertNull(change.getWriteLockValue());
        assertNull(change.getInitialWriteLockValue());
        assertFalse(change.isNew());
        Field changes = ObjectChangeSet.class.getDeclaredField("changes");
        changes.setAccessible(true);
        assertNull(changes.get(change));
        }

    @Test
    void deserializeFailurePublishesNothing()
        {
        FakeLink link = new FakeLink();
        CoherenceRemoteConnection connection = connection(new RecordingProcessor(), link, false);
        assertThrows(CommunicationException.class, () -> connection.executeCommand(new byte[] {1, 2, 3, 4}));
        assertTrue(link.published.isEmpty());
        }

    @Test
    void serializeFailurePublishesNothing()
        {
        FakeLink link = new FakeLink();
        CoherenceRemoteConnection connection = connection(new RecordingProcessor(), link, false);
        IdentityMessages.serializeFailure = new IOException("replacement");
        assertThrows(CommunicationException.class,
                () -> connection.executeCommand(mergeBytes(connection.getServiceId(), false)));
        assertTrue(link.published.isEmpty());
        }

    @Test
    void peerDropsTheCachedIdentity()
            throws Exception
        {
        DatabaseSession session = loggedInSession();
        Employee employee = new Employee();
        employee.setId(1L);
        employee.setSalary("kept-on-the-sender");
        session.getIdentityMapAccessor().putInIdentityMap(employee);
        assertTrue(session.getIdentityMapAccessor().isValid(1L, Employee.class));

        FakeLink incoming = new FakeLink();
        CoherenceRemoteConnection receiver = connection((AbstractSession) session, incoming, false);
        FakeLink outgoing = new FakeLink();
        outgoing.peer = incoming;
        CoherenceRemoteConnection sender = connection(new RecordingProcessor(), outgoing, false);
        ServiceId senderId = new ServiceId(RemoteCommandManager.DEFAULT_CHANNEL, "sender", null);

        sender.executeCommand(mergeBytes(senderId, false));

        assertTrue(incoming.commits.await(5, TimeUnit.SECONDS));
        assertFalse(session.getIdentityMapAccessor().isValid(1L, Employee.class));
        assertTrue(receiver.isActive());
        session.logout();
        }

    @Test
    void ownServiceIdIsCommittedAndNotApplied()
            throws Exception
        {
        DatabaseSession session = loggedInSession();
        Employee employee = new Employee();
        employee.setId(1L);
        employee.setSalary("local");
        session.getIdentityMapAccessor().putInIdentityMap(employee);

        FakeLink incoming = new FakeLink();
        CoherenceRemoteConnection receiver = connection((AbstractSession) session, incoming, false);
        FakeLink outgoing = new FakeLink();
        outgoing.peer = incoming;
        CoherenceRemoteConnection sender = connection(new RecordingProcessor(), outgoing, false);

        sender.executeCommand(mergeBytes(receiver.getServiceId(), false));

        assertTrue(incoming.commits.await(5, TimeUnit.SECONDS));
        assertTrue(session.getIdentityMapAccessor().isValid(1L, Employee.class));
        session.logout();
        }

    @Test
    void sealedPageIsNotAGap()
            throws Exception
        {
        assertInvalidations(new PagedPosition(0, 5), new PagedPosition(1, 0), 0);
        }

    @Test
    void newPageWithASkippedPrefixInvalidates()
            throws Exception
        {
        assertInvalidations(new PagedPosition(0, 5), new PagedPosition(1, 3), 1);
        }

    @Test
    void samePageOffsetJumpInvalidates()
            throws Exception
        {
        assertInvalidations(new PagedPosition(0, 5), new PagedPosition(0, 7), 1);
        }

    @Test
    void failedPublishReplacesTheConnectionWithoutRemoveOnError()
            throws Exception
        {
        RecordingProcessor processor = new RecordingProcessor();
        RemoteCommandManager rcm = new RemoteCommandManager(processor);
        MemoSource source = new MemoSource();
        CoherenceTransportManager manager = new CoherenceTransportManager(rcm, source);
        manager.setShouldRemoveConnectionOnError(false);
        rcm.initialize();

        CoherenceRemoteConnection first = (CoherenceRemoteConnection) manager.currentConnection();
        connections.add(first);
        source.links.get(0).failPublish = true;
        assertThrows(CommunicationException.class,
                () -> first.executeCommand(mergeBytes(first.getServiceId(), false)));
        assertFalse(first.isActive());
        assertTrue(source.links.get(0).published.isEmpty());

        manager.getConnectionsToExternalServicesForCommandPropagation();
        CoherenceRemoteConnection replacement = (CoherenceRemoteConnection) manager.currentConnection();
        connections.add(replacement);
        assertNotSame(first, replacement);
        waitUntil(() -> replacement.invalidationCount() == 1);
        assertEquals(0, source.links.get(source.links.size() - 1).published.size());

        manager.removeConnectionToExternalService(first);
        assertSame(replacement, manager.getConnectionsToExternalServices().get(rcm.getServiceId().getId()));
        int published = source.links.get(source.links.size() - 1).published.size();
        assertThrows(CommunicationException.class,
                () -> first.executeCommand(mergeBytes(first.getServiceId(), false)));
        assertEquals(published, source.links.get(source.links.size() - 1).published.size());

        replacement.executeCommand(mergeBytes(replacement.getServiceId(), false));
        assertEquals(1, source.links.get(source.links.size() - 1).published.size());
        assertNotNull(source.links.get(source.links.size() - 1).published.get(0));
        }

    private void assertInvalidations(PagedPosition first, PagedPosition second, int expected)
            throws Exception
        {
        FakeLink link = new FakeLink();
        CoherenceRemoteConnection connection = connection(new RecordingProcessor(), link, false);
        CountDownLatch latch = new CountDownLatch(2);
        link.inbound.add(delivery(first, latch));
        link.inbound.add(delivery(second, latch));
        assertTrue(latch.await(5, TimeUnit.SECONDS));
        assertEquals(expected, connection.invalidationCount());
        }

    private CoherenceRemoteConnection connection(CommandProcessor processor, FakeLink link, boolean repair)
        {
        RemoteCommandManager rcm;
        if (processor instanceof DatabaseSession session
                && session.getCommandManager() instanceof RemoteCommandManager existing)
            {
            rcm = existing;
            }
        else
            {
            rcm = new RemoteCommandManager(processor);
            }
        CoherenceTransportManager manager = new CoherenceTransportManager(rcm);
        manager.setTopicName("unit");
        CoherenceRemoteConnection connection = new CoherenceRemoteConnection(rcm, link, repair);
        connections.add(connection);
        return connection;
        }

    private static DatabaseSession loggedInSession()
        {
        RelationalDescriptor descriptor = new RelationalDescriptor();
        descriptor.setJavaClass(Employee.class);
        descriptor.setTableName("EMPLOYEE");
        descriptor.addPrimaryKeyFieldName("EMPLOYEE.ID");
        org.eclipse.persistence.mappings.DirectToFieldMapping id =
                new org.eclipse.persistence.mappings.DirectToFieldMapping();
        id.setAttributeName("id");
        id.setFieldName("EMPLOYEE.ID");
        descriptor.addMapping(id);
        org.eclipse.persistence.mappings.DirectToFieldMapping salary =
                new org.eclipse.persistence.mappings.DirectToFieldMapping();
        salary.setAttributeName("salary");
        salary.setFieldName("EMPLOYEE.SALARY");
        descriptor.addMapping(salary);
        Project project = new Project();
        project.addDescriptor(descriptor);
        org.eclipse.persistence.sessions.DatabaseLogin login = new org.eclipse.persistence.sessions.DatabaseLogin();
        login.usePlatform(new org.eclipse.persistence.platform.database.H2Platform());
        login.setDriverClass(org.h2.Driver.class);
        login.setConnectionString("jdbc:h2:mem:eclipselink-unit-" + System.nanoTime() + ";DB_CLOSE_DELAY=-1");
        login.setUserName("sa");
        login.setPassword("");
        project.setLogin(login);
        DatabaseSession session = project.createDatabaseSession();
        session.login();
        return session;
        }

    private static byte[] mergeBytes(ServiceId serviceId, boolean deleted)
        {
        RelationalDescriptor descriptor = new RelationalDescriptor();
        descriptor.setJavaClass(Employee.class);
        descriptor.setCacheSynchronizationType(ClassDescriptor.SEND_OBJECT_CHANGES);
        ObjectChangeSet change = new ObjectChangeSet(1L, descriptor, new Employee(), null, false);
        DirectToFieldChangeRecord record = new DirectToFieldChangeRecord(change);
        record.setAttribute("salary");
        record.setNewValue(SENTINEL);
        change.addChange(record);
        change.setSynchronizationType(ClassDescriptor.SEND_OBJECT_CHANGES);
        UnitOfWorkChangeSet unit = new UnitOfWorkChangeSet();
        if (deleted)
            {
            change.setShouldBeDeleted(true);
            unit.getDeletedObjects().put(change, change);
            }
        else
            {
            unit.getAllChangeSets().put(change, change);
            }
        MergeChangeSetCommand command = new MergeChangeSetCommand();
        command.setChangeSet(unit);
        command.setServiceId(serviceId);
        Object bytes = JavaSerializer.serializeRemote(JavaSerializer.instance, command, null);
        return (byte[]) bytes;
        }

    private static CoherenceRemoteConnection.Delivery delivery(PagedPosition position, CountDownLatch commits)
        {
        return new CoherenceRemoteConnection.Delivery(new byte[] {9}, 0, position, commits::countDown);
        }

    private static void waitUntil(java.util.function.BooleanSupplier condition)
            throws Exception
        {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (!condition.getAsBoolean())
            {
            if (System.nanoTime() > deadline)
                {
                fail("condition was not met");
                }
            java.util.concurrent.locks.LockSupport.parkNanos(TimeUnit.MILLISECONDS.toNanos(10));
            }
        }

    private static final class MemoSource
            implements CoherenceTransportManager.TopicSource
        {
        private final List<FakeLink> links = new ArrayList<>();

        @Override
        public CoherenceRemoteConnection.Link open(String topicName)
            {
            FakeLink link = new FakeLink();
            links.add(link);
            return link;
            }
        }

    private static final class FakeLink
            implements CoherenceRemoteConnection.Link
        {
        private final List<byte[]> published = new ArrayList<>();

        private final ArrayBlockingQueue<CoherenceRemoteConnection.Delivery> inbound = new ArrayBlockingQueue<>(16);

        private final CountDownLatch commits = new CountDownLatch(1);

        private final AtomicInteger offset = new AtomicInteger();

        private FakeLink peer;

        private volatile boolean failPublish;

        @Override
        public CompletableFuture<?> publish(byte[] payload)
            {
            if (failPublish)
                {
                return CompletableFuture.failedFuture(new IOException("publish failed"));
                }
            published.add(payload);
            if (peer != null)
                {
                peer.inbound.add(new CoherenceRemoteConnection.Delivery(
                        payload, 0, new PagedPosition(0, offset.getAndIncrement()), peer.commits::countDown));
                }
            return CompletableFuture.completedFuture(null);
            }

        @Override
        public boolean publisherActive()
            {
            return !failPublish;
            }

        @Override
        public void closePublisher()
            {
            }

        @Override
        public CoherenceRemoteConnection.Delivery receive()
                throws InterruptedException
            {
            return inbound.take();
            }

        @Override
        public void closeSubscriber()
            {
            }
        }

    private static final class RecordingProcessor
            implements CommandProcessor
        {
        private CommandManager manager;

        @Override
        public void processCommand(Object command)
            {
            }

        @Override
        public CommandManager getCommandManager()
            {
            return manager;
            }

        @Override
        public void setCommandManager(CommandManager commandManager)
            {
            manager = commandManager;
            }

        @Override
        public boolean shouldLogMessages(int logLevel)
            {
            return false;
            }

        @Override
        public void logMessage(int logLevel, String message)
            {
            }

        @Override
        public void incrementProfile(String counter)
            {
            }

        @Override
        public void updateProfile(String info, Object value)
            {
            }

        @Override
        public void startOperationProfile(String operationName)
            {
            }

        @Override
        public void endOperationProfile(String operationName)
            {
            }

        @Override
        public Object handleException(RuntimeException exception)
            {
            throw exception;
            }
        }
    }
