/*
 * Copyright (c) 2000, 2026, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */

import com.tangosol.net.CacheFactory;
import com.tangosol.util.Filter;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.TimeUnit;

import javax.management.ObjectName;

/** Run three loopback JVMs to compare local and delegated queries after owner exit. */
public class ManagementTrace
    {
    public static void main(String[] args) throws Exception
        {
        String role = args[0];
        Path   dir  = Path.of(args[1]);
        try
            {
            var cluster = CacheFactory.ensureCluster();
            var id      = Integer.toString(cluster.getLocalMember().getId());
            var proxy   = cluster.getManagement().getMBeanServerProxy();
            System.out.println(role + " member " + id + " gateway " + proxy.getClass().getSimpleName());
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(60);
            if (!role.equals("client"))
                {
                Files.writeString(dir.resolve(role), id);
                while (!Files.exists(dir.resolve(role + ".stop")) && System.nanoTime() < deadline)
                    {
                    Thread.sleep(100);
                    }
                return;
                }

            var owner = Files.readString(dir.resolve("owner"));
            Filter<ObjectName> filter = name -> id.equals(name.getKeyProperty("nodeId"));
            var local = proxy.local().queryNames("type=Node,*", filter);
            System.out.println("Local " + local);
            if (local.size() != 1)
                {
                throw new AssertionError("Expected one local Node");
                }

            String query = "Coherence:type=Node,nodeId=" + owner + ",*";
            for (int count : new int[]{1, 0})
                {
                var result = proxy.queryNames(query, null);
                while (result.size() != count)
                    {
                    if (System.nanoTime() >= deadline)
                        {
                        throw new AssertionError("Expected " + count + " names, found " + result);
                        }
                    Thread.sleep(100);
                    result = proxy.queryNames(query, null);
                    }
                System.out.println("Delegated " + query + " returned " + result);
                if (count == 1)
                    {
                    Files.writeString(dir.resolve("owner.stop"), "stop");
                    }
                }
            if (!proxy.local().queryNames("type=Node,*", filter).equals(local))
                {
                throw new AssertionError("Local result changed");
                }
            }
        finally
            {
            CacheFactory.shutdown();
            }
        }
    }
