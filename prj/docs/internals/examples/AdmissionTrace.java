/*
 * Copyright (c) 2000, 2026, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */

import com.tangosol.coherence.component.net.Message;
import com.tangosol.coherence.component.util.SafeCluster;
import com.tangosol.coherence.component.util.SafeService;
import com.tangosol.coherence.component.util.daemon.queueProcessor.service.Grid;
import com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.ClusterService;
import com.tangosol.net.CacheFactory;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/** One peer in the isolated three-member admission example. See run_peers.py. */
public class AdmissionTrace
    {
    public static void main(String[] args) throws Exception
        {
        String name = args[0];
        var cluster = (SafeCluster) CacheFactory.ensureCluster();
        var seniorService = cluster.getRunningCluster().getClusterService();
        try
            {
            System.out.println("CLUSTER " + cluster.getLocalMember().getId());
            if (name.equals("C"))
                {
                // Wait until A has stopped processing cache service messages.
                System.in.read();
                Thread.ofPlatform().daemon().start(() -> watch(seniorService));
                }

            var cache = CacheFactory.<String, String>getCache("trial");
            var grid  = (Grid) ((SafeService) cache.getCacheService()).getRunningService();
            cache.put(name, "ready");
            int clusterSenior = seniorService.getClusterOldestMember().getId();
            int serviceSenior = grid.getServiceOldestMember().getId();
            System.out.printf("UP %s %s cluster=%d service=%d%n",
                    name, grid.getServiceName(), clusterSenior, serviceSenior);
            if (name.equals("C"))
                {
                if (clusterSenior != 2 || serviceSenior != 2 || !"ready".equals(cache.get(name)))
                    {
                    throw new AssertionError("Check the new seniors and cache contents");
                    }
                System.out.println("RECOVERED");
                return;
                }

            System.in.read();
            if (name.equals("A"))
                {
                var hold = new CountDownLatch(1);
                Message wait = new Message()
                    {
                    @Override
                    public void onReceived()
                        {
                        System.out.println("BLOCKED " + Thread.currentThread().getName());
                        try
                            {
                            if (!hold.await(25, TimeUnit.SECONDS))
                                {
                                System.out.println("EXPIRED");
                                }
                            }
                        catch (InterruptedException e)
                            {
                            Thread.currentThread().interrupt();
                            }
                        }
                    };
                wait.setService(grid);
                wait.setFromMember(grid.getThisMember());
                grid.getQueue().add(wait);
                grid.getQueue().flush();
                var members = seniorService.getServiceInfo(grid.getServiceName()).getMemberSet();
                while (!members.contains(3) || !members.isServiceJoining(3))
                    {
                    Thread.sleep(10);
                    }
                System.out.println("JOINING 3");
                System.in.read();
                hold.countDown();
                }
            }
        finally
            {
            CacheFactory.shutdown();
            }
        }

    private static void watch(ClusterService service)
        {
        var polls = service.getPollArray();
        long last = -1;
        try
            {
            while (true)
                {
                for (long i = polls.getFirstIndex(); i <= polls.getLastIndex(); i++)
                    {
                    if (i != last && polls.get(i) instanceof ClusterService.ServiceJoinRequest.Poll poll
                            && !poll.isClosed() && !poll.getRemainingMemberSet().isEmpty())
                        {
                        System.out.println("PENDING " + i + " to " + poll.getRemainingMemberSet().getFirstId());
                        last = i;
                        }
                    }
                Thread.sleep(1);
                }
            }
        catch (InterruptedException e)
            {
            Thread.currentThread().interrupt();
            }
        }
    }
