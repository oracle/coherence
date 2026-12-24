/*
 * Copyright (c) 2000, 2026, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */

import com.tangosol.coherence.component.net.extend.Channel;
import com.tangosol.coherence.component.net.extend.Codec;
import com.tangosol.coherence.component.net.extend.messageFactory.NamedCacheFactory.MapEvent;
import com.tangosol.coherence.component.net.extend.messageFactory.NamedCacheFactory.PartialResponse;
import com.tangosol.coherence.component.net.extend.protocol.NamedCacheProtocol;
import com.tangosol.io.ByteArrayWriteBuffer;
import com.tangosol.io.DefaultSerializer;
import com.tangosol.net.messaging.Message;
import com.tangosol.util.Binary;

import java.io.IOException;
import java.util.Arrays;
import java.util.Objects;

/** Compare the same message bodies across the NamedCache factory range. */
public class ExtendCodecTrace
    {
    @SuppressWarnings("deprecation") // versions 2 and 3 carry one filter ID
    public static void main(String[] args) throws IOException
        {
        var protocol = NamedCacheProtocol.getInstance();
        var channel  = new Channel();
        channel.setSerializer(new DefaultSerializer());
        for (int version = 2; version <= 13; version++)
            {
            var factory = protocol.getMessageFactory(version);
            channel.setMessageFactory(factory);

            // exercise independent field gates, without dispatching a synthetic event
            var event = (MapEvent) factory.createMessage(MapEvent.TYPE_ID);
            long[] ids = {7L, 9L};
            event.setFilterId(7L);
            event.setFilterIds(ids);
            event.setTruncate(true);
            event.setPriming(true);
            event.setExpired(true);
            var copy = (MapEvent) roundTrip(channel, event);
            boolean filters = version < 4 ? copy.getFilterId() == 7L
                    : Arrays.equals(ids, copy.getFilterIds());
            if (!filters || copy.isTruncate() != (version >= 6)
                    || copy.isPriming() != (version >= 7) || copy.isExpired() != (version >= 9))
                {
                throw new AssertionError("Unexpected event fields at version " + version);
                }

            var reply = (PartialResponse) factory.createMessage(PartialResponse.TYPE_ID);
            var cookie = new Binary(new byte[]{1, 2});
            reply.setCookie(cookie);
            reply.setFilterCookie("page");
            var result = (PartialResponse) roundTrip(channel, reply);
            if (!cookie.equals(result.getCookie())
                    || !Objects.equals(version > 2 ? "page" : null, result.getFilterCookie()))
                {
                throw new AssertionError("Unexpected cookies at version " + version);
                }
            System.out.printf("v%d truncate=%b priming=%b expired=%b page=%s%n", version,
                    copy.isTruncate(), copy.isPriming(), copy.isExpired(), result.getFilterCookie());
            }
        }

    private static Message roundTrip(Channel channel, Message message) throws IOException
        {
        var codec  = new Codec();
        var buffer = new ByteArrayWriteBuffer(256);
        codec.encode(channel, message, buffer.getBufferOutput());
        return codec.decode(channel, buffer.getReadBuffer().getBufferInput());
        }
    }
