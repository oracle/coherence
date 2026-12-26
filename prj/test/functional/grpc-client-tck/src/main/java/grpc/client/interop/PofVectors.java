/*
 * Copyright (c) 2000, 2026, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */
package grpc.client.interop;

import com.oracle.coherence.io.json.genson.Genson;

import com.tangosol.io.Evolvable;
import com.tangosol.io.pof.ConfigurablePofContext;
import com.tangosol.util.Binary;
import com.tangosol.util.BinaryWriteBuffer;
import com.tangosol.util.ExternalizableHelper;
import com.tangosol.util.MapEvent;
import com.tangosol.util.ObservableHashMap;
import com.tangosol.util.filter.MapEventFilter;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Generate the wire examples for non-Java gRPC clients without starting a cluster.
 * Run with the pinned libraries using fixtures/pof/generate.py.
 *
 * @author Aleks Seovic  2026.12.26
 * @since 27.01
 */
public final class PofVectors
    {
    private PofVectors()
        {
        }

    public static void main(String[] args) throws IOException
        {
        if (args.length != 1)
            {
            throw new IllegalArgumentException("Expected an output file");
            }
        var context = new ConfigurablePofContext("coherence-pof-config.xml");
        var vectors = vectors(context);
        var pack    = Map.of("vectors", vectors, "invalid", invalid(context), "view", view(context, vectors),
                "portable", PortableWriterVectors.generate());
        Files.writeString(Path.of(args[0]), new Genson().serialize(pack));
        }

    private static List<Map<String, Object>> vectors(ConfigurablePofContext context) throws IOException
        {
        var vectors = new ArrayList<Map<String, Object>>();
        for (var example : WireExamples.examples())
            {
            vectors.add(encode(context, example));
            }

        var v1 = PortableFixtures.context(context, 1);
        var v2 = PortableFixtures.context(context, 2);
        vectors.add(encode(v1, new WireExamples.Example("composite-key", "CompositeKey",
                PortableFixtures.key(), Map.of("tenant", "west", "id", "9007199254740993"), true)));
        vectors.add(encode(v1, new WireExamples.Example("account-v1", "Account",
                PortableFixtures.valueV1(), Map.of("owner", "Ada", "balance", "42"), true)));
        vectors.add(encode(v2, new WireExamples.Example("account-v2", "Account",
                PortableFixtures.valueV2(), Map.of("owner", "Ada", "balance", "42", "currency", "EUR"), true)));
        vectors.add(encode(v2, new WireExamples.Example("account-v2-after-v1-edit", "Account",
                PortableFixtures.verifyEvolution(v1, v2),
                Map.of("owner", "Ada", "balance", "43", "currency", "EUR"), true)));
        return vectors;
        }

    private static Map<String, Object> encode(ConfigurablePofContext context, WireExamples.Example example)
            throws IOException
        {
        // serialize the root independently so a framing change cannot silently change both expectations
        Object            value  = example.input();
        BinaryWriteBuffer buffer = new BinaryWriteBuffer(64);
        context.serialize(buffer.getBufferOutput(), value);
        Binary raw    = buffer.toBinary();
        Binary framed = ExternalizableHelper.toBinary(value, context);
        if (framed.length() != raw.length() + 1 || framed.byteAt(0) != ExternalizableHelper.FMT_EXT
                || !raw.equals(framed.toBinary(1, raw.length())))
            {
            throw new IllegalStateException("Unexpected external framing for " + example.id());
            }

        Object decoded = ExternalizableHelper.fromBinary(framed, context);
        if (example.canonical() && !framed.equals(ExternalizableHelper.toBinary(decoded, context)))
            {
            throw new IllegalStateException("Non-reproducible encoding for " + example.id());
            }
        WireExamples.verify(example, decoded);

        Map<String, Object> vector = new LinkedHashMap<>();
        vector.put("id", example.id());
        vector.put("type", example.type());
        if (value != null && context.isUserType(value))
            {
            vector.put("typeId", context.getUserTypeIdentifier(value));
            vector.put("version", decoded instanceof Evolvable e ? e.getDataVersion() : 0);
            }
        vector.put("value", example.semantic());
        vector.put("canonical", example.canonical());
        vector.put("rawHex", HexFormat.of().formatHex(raw.toByteArray()));
        vector.put("framedHex", HexFormat.of().formatHex(framed.toByteArray()));
        return vector;
        }

    private static List<Map<String, String>> invalid(ConfigurablePofContext context)
        {
        var cases = List.of(
                Map.of("id", "missing-marker", "framedHex", "4101", "error", "framing"),
                Map.of("id", "double-framed-integer", "type", "Integer", "framedHex", "15154101", "error", "framing"),
                Map.of("id", "missing-root", "framedHex", "15", "error", "truncated"),
                Map.of("id", "incomplete-int", "framedHex", "1541", "error", "truncated"),
                Map.of("id", "incomplete-string", "framedHex", "154e0241", "error", "truncated"));
        for (var entry : cases)
            {
            byte[] bytes = HexFormat.of().parseHex(entry.get("framedHex"));
            if (bytes[0] != ExternalizableHelper.FMT_EXT)
                {
                if (!"framing".equals(entry.get("error")))
                    {
                    throw new IllegalStateException("Missing marker in " + entry.get("id"));
                    }
                continue;
                }
            try
                {
                context.deserialize(new Binary(bytes, 1, bytes.length - 1).getBufferInput());
                throw new IllegalStateException("Java accepted " + entry.get("id"));
                }
            catch (IOException expected)
                {
                // malformed POF must fail
                }
            }
        return cases;
        }

    private static Map<String, Object> view(ConfigurablePofContext context, List<Map<String, Object>> vectors)
        {
        var remove = filter(context, vectors, "map-event-remove-gt10");
        var upsert = filter(context, vectors, "map-event-upsert-gt10");
        var source = new ObservableHashMap<String, Integer>();
        var events = new ArrayList<Map<String, Object>>();
        for (Integer oldValue : new Integer[] {null, 9, 11})
            {
            for (Integer newValue : new Integer[] {null, 8, 12})
                {
                if (oldValue == null && newValue == null)
                    {
                    continue;
                    }
                int id = oldValue == null ? MapEvent.ENTRY_INSERTED
                        : newValue == null ? MapEvent.ENTRY_DELETED : MapEvent.ENTRY_UPDATED;
                var event = new MapEvent<>(source, id, "k", oldValue, newValue);
                boolean fRemove = remove.evaluate(event);
                boolean fUpsert = upsert.evaluate(event);
                if (fRemove && fUpsert)
                    {
                    throw new IllegalStateException("Both subscriptions matched " + event);
                    }
                Map<String, Object> row = new LinkedHashMap<>();
                row.put("old", oldValue);
                row.put("new", newValue);
                row.put("action", fRemove ? "remove" : fUpsert ? "upsert" : "ignore");
                events.add(row);
                }
            }
        return Map.of("predicate", "gt10", "events", events,
                "masks", Map.of("remove", remove.getEventMask(), "upsert", upsert.getEventMask()));
        }

    private static MapEventFilter<String, Integer> filter(ConfigurablePofContext context,
            List<Map<String, Object>> vectors, String id)
        {
        var vector = vectors.stream().filter(v -> id.equals(v.get("id"))).findFirst().orElseThrow();
        var bytes  = HexFormat.of().parseHex((String) vector.get("framedHex"));
        return ExternalizableHelper.fromBinary(new Binary(bytes), context);
        }
    }
