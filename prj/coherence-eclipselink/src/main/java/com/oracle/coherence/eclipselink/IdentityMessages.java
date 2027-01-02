/*
 * Copyright (c) 2027, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */
package com.oracle.coherence.eclipselink;

import org.eclipse.persistence.descriptors.ClassDescriptor;

import org.eclipse.persistence.internal.sessions.ObjectChangeSet;
import org.eclipse.persistence.internal.sessions.UnitOfWorkChangeSet;

import org.eclipse.persistence.sessions.Session;
import org.eclipse.persistence.sessions.coordination.MergeChangeSetCommand;
import org.eclipse.persistence.sessions.serializers.JavaSerializer;

/**
 * Copies a merge command down to primary-key identity before it is published.
 */
final class IdentityMessages
    {
    /**
     * Tests set this to force the replacement serialize to fail.
     * The field is cleared when the failure is thrown.
     */
    static volatile Exception serializeFailure;

    private IdentityMessages()
        {
        }

    /**
     * Return the bytes to publish. Merge commands are rewritten. Any other command is returned unchanged.
     */
    static byte[] prepare(byte[] original, Session session)
            throws Exception
        {
        Object command = JavaSerializer.deserializeRemoteCommand(JavaSerializer.instance, original, session);
        if (!(command instanceof MergeChangeSetCommand merge))
            {
            return original;
            }
        MergeChangeSetCommand replacement = copy(merge);
        Exception failure = serializeFailure;
        if (failure != null)
            {
            serializeFailure = null;
            throw failure;
            }
        Object serialized = JavaSerializer.serializeRemote(JavaSerializer.instance, replacement, session);
        if (!(serialized instanceof byte[] bytes))
            {
            throw new IllegalStateException("JavaSerializer did not return a byte array");
            }
        return bytes;
        }

    private static MergeChangeSetCommand copy(MergeChangeSetCommand source)
        {
        MergeChangeSetCommand replacement = new MergeChangeSetCommand();
        replacement.setServiceId(source.getServiceId());
        UnitOfWorkChangeSet incoming = source.getChangeSet(null);
        UnitOfWorkChangeSet outgoing = new UnitOfWorkChangeSet();
        if (incoming != null)
            {
            for (ObjectChangeSet change : incoming.getAllChangeSets().values())
                {
                ObjectChangeSet stripped = copyOne(change, false);
                outgoing.getAllChangeSets().put(stripped, stripped);
                }
            for (ObjectChangeSet change : incoming.getDeletedObjects().values())
                {
                ObjectChangeSet stripped = copyOne(change, true);
                outgoing.getDeletedObjects().put(stripped, stripped);
                }
            }
        replacement.setChangeSet(outgoing);
        return replacement;
        }

    private static ObjectChangeSet copyOne(ObjectChangeSet source, boolean deleted)
        {
        ObjectChangeSet copy = new ObjectChangeSet();
        copy.setId(source.getId());
        copy.setClassName(source.getClassName());
        copy.setClassType(source.getClassType());
        copy.setSynchronizationType(ClassDescriptor.INVALIDATE_CHANGED_OBJECTS);
        copy.setIsNew(false);
        copy.setShouldBeDeleted(deleted || source.shouldBeDeleted());
        return copy;
        }
    }
