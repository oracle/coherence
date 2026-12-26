/*
 * Copyright (c) 2000, 2026, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */
package grpc.client.interop.recovery;

import grpc.client.interop.conversion.LiveMemberFixture;

import com.tangosol.net.ConfigurableCacheFactory;
import com.tangosol.net.NamedCache;

import java.util.Objects;
import java.util.TreeMap;

/**
 * Java writer and reference queries for external recovery tests.
 *
 * @author Aleks Seovic  2026.12.26
 * @since 27.01
 */
public final class RecoveryCommands
    {
    private final ConfigurableCacheFactory m_factory;

    public RecoveryCommands(ConfigurableCacheFactory factory)
        {
        m_factory = Objects.requireNonNull(factory);
        }

    public static void main(String[] args) throws Exception
        {
        LiveMemberFixture.run((factory, line) -> "INTEROP RECOVERY " + new RecoveryCommands(factory).execute(line));
        }

    /** Execute a recovery command against a named distributed POF cache. */
    public String execute(String line)
        {
        String[] words = Objects.requireNonNull(line).trim().split("\\s+");
        if (words.length < 2 || !"recovery".equals(words[0]))
            {
            throw new IllegalArgumentException("Expected: recovery <cache> <command> ...");
            }
        if (words.length == 2 && "help".equals(words[1]))
            {
            return "recovery <cache> put <key> <int> | get <key> | remove <key> | query <threshold> | clear | truncate | destroy | size";
            }
        if (words.length < 3)
            {
            throw new IllegalArgumentException("Expected: recovery <cache> <command> ...");
            }
        String cacheName = words[1];
        String command = words[2];
        if (!cacheName.startsWith("pof-recovery-"))
            {
            throw new IllegalArgumentException("Cache must start with pof-recovery-");
            }
        NamedCache<String, Integer> cache = m_factory.ensureCache(cacheName, null);
        var reference = new InteropReferenceCache(cache, new InteropBarriers());
        return switch (command)
            {
            case "put" ->
                {
                require(words, 5);
                Integer old = cache.put(words[3], Integer.valueOf(words[4]));
                yield "old=" + old;
                }
            case "get" ->
                {
                require(words, 4);
                yield String.valueOf(cache.get(words[3]));
                }
            case "remove", "delete" ->
                {
                require(words, 4);
                yield String.valueOf(cache.remove(words[3]));
                }
            case "query" ->
                {
                require(words, 4);
                int threshold = Integer.parseInt(words[3]);
                yield new TreeMap<>(reference.queryGreaterThan(threshold)).toString();
                }
            case "clear" ->
                {
                cache.clear();
                yield "cleared";
                }
            case "truncate" ->
                {
                cache.truncate();
                yield "truncated";
                }
            case "destroy" ->
                {
                cache.destroy();
                yield "destroyed";
                }
            case "size" -> String.valueOf(cache.size());
            default -> throw new IllegalArgumentException("Unknown recovery command: " + command);
            };
        }

    private static void require(String[] words, int count)
        {
        if (words.length != count)
            {
            throw new IllegalArgumentException("Wrong number of arguments");
            }
        }
    }
