/*
 * Copyright (c) 2026, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */
package cache;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import jdk.jfr.consumer.RecordingFile;
import jdk.jfr.consumer.RecordedMethod;

/** Strict optional JDK 25 method-trace check; positive controls on every member. */
public class CompressionMetricsTrace
    {
    public static void main(String[] args) throws Exception {verify(Path.of(args[0]));}
    public static void verify(Path root) throws Exception
        {
        StringBuilder csv = new StringBuilder("member,phase,encode,decode,block,logical\n");
        int[] totals = new int[3];
        for (int member = 0; member < 3; member++)
            {
            var events = RecordingFile.readAllEvents(root.resolve(member + ".jfr"));
            events.sort(Comparator.comparing(e -> e.getStartTime()));
            Map<String, int[]> counts = new LinkedHashMap<>(); String phase = null;
            for (var event : events)
                {
                String type = event.getEventType().getName();
                if (type.equals("jdk.DataLoss")) throw new AssertionError("JFR event loss");
                if (type.equals("coherence.CompressionMetricsPhase"))
                    {
                    phase = event.getString("label");
                    if (counts.putIfAbsent(phase, new int[4]) != null) throw new AssertionError("duplicate phase");
                    }
                if (phase == null || phase.equals("done") || !type.equals("jdk.MethodTrace")) continue;
                RecordedMethod method = event.getValue("method");
                int index = switch(method.getName())
                    {case "encode" -> 0; case "decode" -> 1; case "decodeReadBlock" -> 2; case "logical" -> 3; default -> throw new AssertionError(method);};
                if (event.getStackTrace() == null) throw new AssertionError("no codec stack");
                counts.get(phase)[index]++;
                }
            for (String name : List.of("seed", "collect", "reads", "collect-read", "project", "collect-project", "reset", "reads-reset", "project-reset", "collect-reset", "done"))
                if (!counts.containsKey(name)) throw new AssertionError("missing phase " + name);
            for (var entry : counts.entrySet())
                {
                int[] values = entry.getValue(); String name = entry.getKey();
                csv.append(member).append(',').append(name);
                for (int value : values) csv.append(',').append(value); csv.append('\n');
                if (name.startsWith("collect") || name.equals("reset"))
                    {for (int value : values) if (value != 0) throw new AssertionError("management invoked codec " + entry.getKey());}
                }
            int[] seed = counts.get("seed"), read = counts.get("reads"), project = counts.get("project");
            if (seed[0] <= 0 || seed[1] != 0 || seed[2] != 0 || read[0] != 0
                    || read[1] != 0 || read[2] != seed[0] || project[0] != 0
                    || project[1] != seed[0] || project[2] != seed[0] || project[3] < seed[0]
                    || !java.util.Arrays.equals(read, counts.get("reads-reset"))
                    || !java.util.Arrays.equals(project, counts.get("project-reset")))
                throw new AssertionError("missing or unexpected codec controls " + csv);
            totals[0] += seed[0]; totals[1] += read[2]; totals[2] += project[1];
            }
        if (!java.util.Arrays.equals(totals, new int[]{90,90,90})) throw new AssertionError("wrong cluster totals");
        Files.writeString(root.resolve("trace.csv"), csv);
        }
    }
