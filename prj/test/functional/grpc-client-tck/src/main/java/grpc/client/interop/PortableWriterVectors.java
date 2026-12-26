/*
 * Copyright (c) 2000, 2026, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */
package grpc.client.interop;

import com.tangosol.io.pof.PofReader;
import com.tangosol.io.pof.PofWriter;
import com.tangosol.io.pof.PortableObject;
import com.tangosol.io.pof.PortableObjectSerializer;
import com.tangosol.io.pof.SimplePofContext;
import com.tangosol.util.ExternalizableHelper;

import java.io.IOException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;

/**
 * Generate indexed property writes and their canonical frames for non-Java clients.
 *
 * @author Aleks Seovic  2026.12.26
 * @since 27.01
 */
final class PortableWriterVectors
    {
    private static final int TYPE_ID = 10003;

    private PortableWriterVectors()
        {
        }

    @SuppressWarnings("unchecked") // PortableObjectSerializer implements the raw PofSerializer interface
    static Map<String, Object> generate()
        {
        var context = new SimplePofContext();
        context.registerUserType(TYPE_ID, Sample.class, new PortableObjectSerializer(TYPE_ID));
        var vectors = new ArrayList<Map<String, Object>>();
        add(context, vectors, "long-compact",
                call("writeLong", 0, "1"), call("writeLong", 1, "0"), call("writeLong", 2, "-2"),
                call("writeLong", 3, "-1"), call("writeLong", 4, "1"), call("writeLong", 5, "22"),
                call("writeLong", 6, "23"));
        add(context, vectors, "first-nonzero-index",
                call("writeLong", 3, "1"), call("writeInt", 4, "0"), call("writeString", 5, null),
                call("writeBoolean", 6, false), call("writeLong", 7, "1"));
        add(context, vectors, "int-zero-and-bounds",
                call("writeInt", 0, "0"), call("writeInt", 1, "0"), call("writeInt", 2, "-1"),
                call("writeInt", 3, "1"), call("writeInt", 4, "22"), call("writeInt", 5, "23"),
                call("writeInt", 6, "-2147483648"), call("writeInt", 7, "2147483647"));
        add(context, vectors, "long-zero-and-bounds",
                call("writeLong", 0, "0"), call("writeLong", 1, "-9223372036854775808"),
                call("writeLong", 2, "9223372036854775807"), call("writeLong", 3, "9007199254740993"));
        add(context, vectors, "first-false",
                call("writeBoolean", 0, false), call("writeBoolean", 1, false), call("writeBoolean", 2, true));
        add(context, vectors, "first-true", call("writeBoolean", 2, true), call("writeBoolean", 3, true));
        add(context, vectors, "null-and-empty",
                call("writeString", 0, null), call("writeString", 1, null), call("writeString", 2, ""),
                call("writeString", 3, "EUR"));
        return Map.of("typeId", TYPE_ID, "version", 0, "vectors", vectors);
        }

    private static Object[] call(String method, int index, Object value)
        {
        return new Object[] {method, index, value};
        }

    private static void add(SimplePofContext context, List<Map<String, Object>> vectors, String id, Object[]... calls)
        {
        var sample = new Sample(calls);
        var framed = ExternalizableHelper.toBinary(sample, context);
        vectors.add(Map.of("id", id, "calls", calls, "framedHex", HexFormat.of().formatHex(framed.toByteArray())));
        }

    private record Sample(Object[][] calls) implements PortableObject
        {
        @Override
        public void readExternal(PofReader in)
            {
            throw new UnsupportedOperationException("Write-only fixture");
            }

        @Override
        public void writeExternal(PofWriter out) throws IOException
            {
            for (Object[] call : calls)
                {
                int index = (int) call[1];
                switch ((String) call[0])
                    {
                    case "writeInt" -> out.writeInt(index, Integer.parseInt((String) call[2]));
                    case "writeLong" -> out.writeLong(index, Long.parseLong((String) call[2]));
                    case "writeBoolean" -> out.writeBoolean(index, (boolean) call[2]);
                    case "writeString" -> out.writeString(index, (String) call[2]);
                    default -> throw new IllegalArgumentException("Unknown call " + call[0]);
                    }
                }
            }
        }
    }
