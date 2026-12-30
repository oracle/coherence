/*
 * Copyright (c) 2026, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */
package cache;

import com.tangosol.io.pof.PofReader;
import com.tangosol.io.pof.PofWriter;
import com.tangosol.io.pof.PortableObject;
import com.tangosol.net.NamedCache;
import com.tangosol.util.Binary;
import com.tangosol.util.BinaryEntry;
import com.tangosol.util.ExternalizableHelper;
import com.tangosol.util.InvocableMap;
import com.tangosol.util.MapTrigger;
import com.tangosol.util.NullImplementation;
import com.tangosol.util.extractor.PofExtractor;
import com.tangosol.util.extractor.PofUpdater;
import com.tangosol.util.filter.EqualsFilter;
import java.io.IOException;
import java.util.Arrays;
import java.util.Map;
import java.util.Random;
import java.util.Set;

/** Shared data and correctness checks for functional tests and the real-path benchmark. */
public class StreamingReadModel
    {
    public static class Document implements PortableObject
        {
        public Document() {}
        public Document(int value, byte[] bytes) {first = last = value; body = bytes;}
        public void readExternal(PofReader in) throws IOException
            {first = in.readInt(0); body = in.readByteArray(1); last = in.readInt(2);}
        public void writeExternal(PofWriter out) throws IOException
            {out.writeInt(0, first); out.writeBinary(1, new Binary(body)); out.writeInt(2, last);}
        public int first;
        public byte[] body;
        public int last;
        }

    public static class Operation implements InvocableMap.EntryProcessor<Integer, Document, Integer>, PortableObject
        {
        public Operation() {}
        public Operation(String op, int next) {operation = op; value = next;}
        public Integer process(InvocableMap.Entry<Integer, Document> entry)
            {
            BinaryEntry binary = (BinaryEntry) entry;
            return switch (operation)
                {
                case "FIRST" -> (Integer) new PofExtractor(Integer.class, 0).extractFromEntry(entry);
                case "LAST" -> (Integer) new PofExtractor(Integer.class, 2).extractFromEntry(entry);
                case "OBJECT" -> entry.getValue().first;
                case "SET_FIRST", "SET_LAST" ->
                    {
                    new PofUpdater(operation.equals("SET_FIRST") ? 0 : 2).updateEntry(entry, value);
                    yield value;
                    }
                case "STATE" ->
                    {
                    int before = (Integer) new PofExtractor(Integer.class, 0).extractFromEntry(entry);
                    Document object = entry.getValue();
                    check(object.first == before, "object after POF");
                    Binary original = binary.getBinaryValue();
                    new PofUpdater(0).updateEntry(entry, value);
                    check(((MapTrigger.Entry) entry).getOriginalValue() instanceof Document, "original object");
                    check(binary.getOriginalBinaryValue().equals(original), "original bytes");
                    check(entry.getValue().first == value, "updated object");
                    check((Integer) new PofExtractor(Integer.class, 0).extractOriginalFromEntry((MapTrigger.Entry) entry) == before,
                            "original POF");
                    yield before;
                    }
                default -> throw new IllegalArgumentException(operation);
                };
            }
        public void readExternal(PofReader in) throws IOException {operation = in.readString(0); value = in.readInt(1);}
        public void writeExternal(PofWriter out) throws IOException {out.writeString(0, operation); out.writeInt(1, value);}
        String operation;
        int value;
        }

    public static class Loader extends com.tangosol.net.cache.AbstractCacheLoader<Integer, Document>
        {
        public Document load(Integer key) {return key == -999 ? new Document(999, payload(16320)) : null;}
        }

    public static byte[] payload(int size)
        {
        byte[] body = new byte[size];
        new Random(211).nextBytes(body);
        for (int at = 0; at < size; at += 65536)
            {
            int half = Math.min(65536, size - at) / 2;
            System.arraycopy(body, at, body, at + half, half);
            }
        return body;
        }

    public static void exercise(NamedCache<Integer, Document> cache)
        {
        cache.clear();
        byte[] body = payload(262016);
        for (int k = 0; k < 64; k++) cache.put(k, new Document(1000 + k, body));
        for (int k = 0; k < 64; k++)
            {
            Document doc = cache.get(k);
            check(doc.first == 1000 + k && doc.last == 1000 + k && Arrays.equals(body, doc.body), "GET " + k);
            check(cache.invoke(k, new Operation("FIRST", 0)) == 1000 + k, "first POF");
            check(cache.invoke(k, new Operation("LAST", 0)) == 1000 + k, "last POF");
            check(cache.invoke(k, new Operation("STATE", 100000 + k)) == 1000 + k, "entry state");
            cache.invoke(k, new Operation("SET_LAST", 200000 + k));
            doc = cache.get(k);
            check(doc.first == 100000 + k && doc.last == 200000 + k && Arrays.equals(body, doc.body), "update " + k);
            }
        var extractor = new PofExtractor(Integer.class, 0);
        cache.addIndex(extractor, false, null);
        check(cache.keySet(new EqualsFilter(extractor, 100007)).equals(Set.of(7)), "index rebuild");
        cache.invoke(7, new Operation("SET_FIRST", 777777));
        check(cache.keySet(new EqualsFilter(extractor, 100007)).isEmpty(), "old index");
        check(cache.keySet(new EqualsFilter(extractor, 777777)).equals(Set.of(7)), "updated index");
        cache.removeIndex(extractor);
        check(cache.getAll(Set.of(0, 1, 2)).size() == 3, "getAll fallback");
        NamedCache<Binary, Binary> raw = cache.getCacheService().ensureCache(cache.getCacheName(), NullImplementation.getClassLoader());
        var serializer = cache.getCacheService().getSerializer();
        Binary bytes = raw.get(ExternalizableHelper.toBinary(0, serializer));
        Document value = ExternalizableHelper.fromBinary(bytes, serializer);
        check(value.first == 100000 && Arrays.equals(body, value.body), "binary view");
        check(cache.get(-999) == null, "missing GET");
        cache.remove(0);
        check(cache.get(0) == null, "removed GET");
        }

    public static void check(boolean condition, String message)
        {if (!condition) throw new AssertionError(message);}
    }
