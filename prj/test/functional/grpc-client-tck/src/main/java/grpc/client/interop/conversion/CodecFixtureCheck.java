/*
 * Copyright (c) 2000, 2026, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */
package grpc.client.interop.conversion;

import com.tangosol.io.DefaultSerializer;
import com.tangosol.io.pof.ConfigurablePofContext;
import com.tangosol.util.Binary;
import com.tangosol.util.ExternalizableHelper;

import java.util.HexFormat;

/**
 * Executable assertions for the real POF and Java Account conversion hooks.
 *
 * @author Aleks Seovic  2026.12.26
 * @since 27.01
 */
public final class CodecFixtureCheck
    {
    private static final DefaultSerializer JAVA = new DefaultSerializer();

    private CodecFixtureCheck()
        {
        }

    public static void main(String[] args)
        {
        ConfigurablePofContext pof = new ConfigurablePofContext("grpc/client/interop/conversion/pof-config.xml");
        Account original = new Account("Ada", 42L, "EUR");
        CodecCounters.reset();
        Binary canonicalPof = ExternalizableHelper.toBinary(original, pof);
        check("15929c0102004e0341646101422a024e0345555240".equals(HexFormat.of().formatHex(canonicalPof.toByteArray())),
                "POF bytes differ from pinned Account v2 vector: " + canonicalPof);
        expect(new CodecCounters.Snapshot(0, 1, 0, 0));

        CodecCounters.reset();
        Account decodedPof = ExternalizableHelper.fromBinary(canonicalPof, pof);
        Binary pofAgain = ExternalizableHelper.toBinary(decodedPof, pof);
        check(original.equals(decodedPof) && canonicalPof.equals(pofAgain), "POF round trip changed value or bytes");
        expect(new CodecCounters.Snapshot(1, 1, 0, 0));

        CodecCounters.reset();
        Binary canonicalJava = ExternalizableHelper.toBinary(original, JAVA);
        Account decodedJava = ExternalizableHelper.fromBinary(canonicalJava, JAVA);
        Binary javaAgain = ExternalizableHelper.toBinary(decodedJava, JAVA);
        check(original.equals(decodedJava) && canonicalJava.equals(javaAgain), "Java round trip changed value or bytes");
        expect(new CodecCounters.Snapshot(0, 0, 1, 2));

        CodecCounters.reset();
        Binary convertedJava = ExternalizableHelper.toBinary(
                ExternalizableHelper.fromBinary(canonicalPof, pof), JAVA);
        check(canonicalJava.equals(convertedJava), "POF-to-Java conversion changed canonical Java bytes");
        expect(new CodecCounters.Snapshot(1, 0, 0, 1));

        CodecCounters.reset();
        Binary convertedPof = ExternalizableHelper.toBinary(
                ExternalizableHelper.fromBinary(canonicalJava, JAVA), pof);
        check(canonicalPof.equals(convertedPof), "Java-to-POF conversion changed canonical POF bytes");
        expect(new CodecCounters.Snapshot(0, 1, 1, 0));

        CodecCounters.reset();
        expect(new CodecCounters.Snapshot(0, 0, 0, 0));
        System.out.println("Verified application codec counters and the S1 account bytes");
        }

    private static void expect(CodecCounters.Snapshot expected)
        {
        CodecCounters.Snapshot actual = CodecCounters.snapshot();
        check(expected.equals(actual), "Expected counters " + expected + " but got " + actual);
        }

    private static void check(boolean condition, String message)
        {
        if (!condition)
            {
            throw new AssertionError(message);
            }
        }
    }
