/*
 * Copyright (c) 2027, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */
package com.oracle.coherence.eclipselink;

import com.tangosol.net.Coherence;

import com.tangosol.net.topic.NamedTopic;
import com.tangosol.net.topic.Subscriber;

import java.nio.charset.StandardCharsets;

import java.util.UUID;

import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.LockSupport;

import org.eclipse.persistence.internal.sessions.AbstractSession;

import org.eclipse.persistence.descriptors.ClassDescriptor;
import org.eclipse.persistence.descriptors.RelationalDescriptor;

import org.eclipse.persistence.mappings.DirectToFieldMapping;

import org.eclipse.persistence.platform.database.H2Platform;

import org.eclipse.persistence.queries.ReadObjectQuery;

import org.eclipse.persistence.sessions.DatabaseLogin;
import org.eclipse.persistence.sessions.DatabaseSession;
import org.eclipse.persistence.sessions.Project;
import org.eclipse.persistence.sessions.UnitOfWork;

import org.eclipse.persistence.sessions.coordination.RemoteCommandManager;

import org.eclipse.persistence.tools.schemaframework.SchemaManager;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.condition.DisabledIfSystemProperty;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

/**
 * One in-process member, two EclipseLink sessions, and the default topic scheme.
 */
@Timeout(value = 180, unit = TimeUnit.SECONDS)
@DisabledIfSystemProperty(named = "coherence.eclipselink.skipClusterTest", matches = "true")
class CoherenceTransportManagerClusterIT
    {
    private static final String SENTINEL = "do-not-publish-this-salary";

    private static final String CHANNEL = "orders-it";

    private static final String URL = "jdbc:h2:mem:eclipselink-coord;DB_CLOSE_DELAY=-1";

    private static DatabaseSession sessionA;

    private static DatabaseSession sessionB;

    @AfterAll
    static void stop()
        {
        if (sessionA != null)
            {
            sessionA.logout();
            }
        if (sessionB != null)
            {
            sessionB.logout();
            }
        Coherence.closeAll();
        }

    @Test
    void remoteSessionDropsIdentityAfterCommit()
            throws Exception
        {
        String cluster = "eclipselink-" + UUID.randomUUID();
        sessionA = openSession(cluster);
        new SchemaManager(sessionA).replaceDefaultTables();
        sessionB = openSession(cluster);

        sessionA.setShouldPropagateChanges(false);
        UnitOfWork insert = sessionA.acquireUnitOfWork();
        Employee created = new Employee();
        created.setId(7L);
        created.setSalary("old");
        insert.registerNewObject(created);
        insert.commit();

        ReadObjectQuery query = new ReadObjectQuery(Employee.class);
        query.setSelectionId(7L);
        sessionB.executeQuery(query);
        assertTrue(sessionB.getIdentityMapAccessor().isValid(7L, Employee.class));

        NamedTopic<byte[]> topic = Coherence.getInstance().getSession().getTopic(CHANNEL);
        Subscriber<byte[]> extra = topic.createSubscriber();
        try
            {
            sessionA.setShouldPropagateChanges(true);
            UnitOfWork update = sessionA.acquireUnitOfWork();
            Employee working = (Employee) update.executeQuery(query);
            working.setSalary(SENTINEL);
            update.commit();

            Subscriber.Element<byte[]> element = extra.receive().get(30, TimeUnit.SECONDS);
            String text = new String(element.getValue(), StandardCharsets.ISO_8859_1);
            assertFalse(text.contains(SENTINEL));
            element.commit();
            }
        finally
            {
            extra.close();
            }

        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(30);
        while (sessionB.getIdentityMapAccessor().isValid(7L, Employee.class))
            {
            if (System.nanoTime() > deadline)
                {
                fail("session B still has a valid cache key");
                }
            LockSupport.parkNanos(TimeUnit.MILLISECONDS.toNanos(20));
            }
        assertTrue(sessionA.getIdentityMapAccessor().isValid(7L, Employee.class));

        RemoteCommandManager managerA = (RemoteCommandManager) sessionA.getCommandManager();
        CoherenceRemoteConnection first = (CoherenceRemoteConnection)
                ((CoherenceTransportManager) managerA.getTransportManager()).currentConnection();
        first.closePublisher();
        UnitOfWork failed = sessionA.acquireUnitOfWork();
        Employee againWorking = (Employee) failed.executeQuery(query);
        againWorking.setSalary("second");
        failed.commit();
        assertFalse(first.isActive());
        UnitOfWork again = sessionA.acquireUnitOfWork();
        Employee working = (Employee) again.executeQuery(query);
        working.setSalary("third");
        again.commit();
        CoherenceRemoteConnection replacement = (CoherenceRemoteConnection)
                ((CoherenceTransportManager) managerA.getTransportManager()).currentConnection();
        assertNotSame(first, replacement);
        assertTrue(replacement.isActive());
        }

    private static DatabaseSession openSession(String cluster)
        {
        RelationalDescriptor descriptor = new RelationalDescriptor();
        descriptor.setJavaClass(Employee.class);
        descriptor.setTableName("EMPLOYEE");
        descriptor.addPrimaryKeyFieldName("EMPLOYEE.ID");
        descriptor.setCacheSynchronizationType(ClassDescriptor.SEND_OBJECT_CHANGES);
        DirectToFieldMapping id = new DirectToFieldMapping();
        id.setAttributeName("id");
        id.setFieldName("EMPLOYEE.ID");
        descriptor.addMapping(id);
        DirectToFieldMapping salary = new DirectToFieldMapping();
        salary.setAttributeName("salary");
        salary.setFieldName("EMPLOYEE.SALARY");
        descriptor.addMapping(salary);

        Project project = new Project();
        project.addDescriptor(descriptor);
        DatabaseLogin login = new DatabaseLogin();
        login.usePlatform(new H2Platform());
        login.setDriverClass(org.h2.Driver.class);
        login.setConnectionString(URL);
        login.setUserName("sa");
        login.setPassword("");
        project.setLogin(login);
        DatabaseSession session = project.createDatabaseSession();
        session.setProperty(CoherenceTransportManager.CLUSTER_PROPERTY, cluster);
        session.setShouldPropagateChanges(false);
        RemoteCommandManager rcm = new RemoteCommandManager((AbstractSession) session);
        rcm.setChannel(CHANNEL);
        rcm.setShouldPropagateAsynchronously(false);
        new CoherenceTransportManager(rcm);
        session.login();
        return session;
        }
    }
