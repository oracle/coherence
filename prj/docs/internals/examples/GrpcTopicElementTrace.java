/*
 * Copyright (c) 2000, 2026, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */

import com.google.protobuf.Timestamp;

import com.oracle.coherence.grpc.TopicHelper;
import com.oracle.coherence.grpc.messages.topic.v1.TopicElement;

import com.tangosol.internal.net.topic.impl.paged.model.PageElement;
import com.tangosol.internal.net.topic.impl.paged.model.PagedPosition;
import com.tangosol.io.DefaultSerializer;

import java.time.Instant;

/** Check one simple receive conversion independently of stream and storage state. */
public class GrpcTopicElementTrace
    {
    public static void main(String[] args)
        {
        var expected = Instant.ofEpochMilli(1_700_000_000_123L);
        var position = new PagedPosition(4, 2);
        var element = TopicElement.newBuilder()
                .setChannel(1)
                .setPosition(TopicHelper.toProtobufPosition(position))
                .setTimestamp(Timestamp.newBuilder()
                        .setSeconds(expected.getEpochSecond())
                        .setNanos(expected.getNano()))
                .build();

        var binary = TopicHelper.fromProtobufTopicElement(element);
        var decoded = PageElement.fromBinary(binary, new DefaultSerializer());
        if (decoded.getChannel() != 1 || !position.equals(decoded.getPosition()))
            {
            throw new AssertionError("Channel or position changed");
            }
        System.out.println("Expected " + expected + ", decoded " + decoded.getTimestamp());
        if (!expected.equals(decoded.getTimestamp()))
            {
            throw new AssertionError("Topic element timestamp changed");
            }
        }
    }
