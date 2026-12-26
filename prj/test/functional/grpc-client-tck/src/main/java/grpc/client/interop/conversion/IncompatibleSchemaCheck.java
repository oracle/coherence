/*
 * Copyright (c) 2000, 2026, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */
package grpc.client.interop.conversion;

import com.tangosol.io.AbstractEvolvable;
import com.tangosol.io.pof.EvolvablePortableObject;
import com.tangosol.io.pof.PofReader;
import com.tangosol.io.pof.PofWriter;
import com.tangosol.io.pof.PortableObjectSerializer;
import com.tangosol.io.pof.SimplePofContext;
import com.tangosol.util.Binary;
import com.tangosol.util.ExternalizableHelper;

import java.io.IOException;
import java.util.HexFormat;

/**
 * Demonstrate that matching POF type identifiers and bytes do not establish schema compatibility.
 *
 * @author Aleks Seovic  2026.12.26
 * @since 27.01
 */
public final class IncompatibleSchemaCheck
    {
    private static final int ACCOUNT_TYPE_ID = 10002;

    private IncompatibleSchemaCheck()
        {
        }

    public static void main(String[] args)
        {
        SimplePofContext expectedContext = context(Account.class);
        SimplePofContext swappedContext  = context(SwappedAccount.class);
        Account expected = new Account("Ada", 42L, "EUR");

        Binary bytes = ExternalizableHelper.toBinary(expected, expectedContext);
        Object roundTrip = ExternalizableHelper.fromBinary(bytes, expectedContext);
        CodecCounters.reset();
        Object mismatched = ExternalizableHelper.fromBinary(bytes, swappedContext);

        if (expectedContext.getUserTypeIdentifier(expected) != ACCOUNT_TYPE_ID
                || swappedContext.getUserTypeIdentifier(new SwappedAccount()) != ACCOUNT_TYPE_ID)
            {
            throw new AssertionError("contexts do not share POF type id " + ACCOUNT_TYPE_ID);
            }
        if (!(roundTrip instanceof Account good) || !expected.equals(good))
            {
            throw new AssertionError("reference mapping did not round trip: " + roundTrip);
            }
        if (!(mismatched instanceof SwappedAccount bad)
                || !"EUR".equals(bad.owner) || !"Ada".equals(bad.currency) || bad.balance != 42L)
            {
            throw new AssertionError("swapped mapping did not produce the expected semantic mismatch: " + mismatched);
            }
        if (bad.getDataVersion() != expected.getImplVersion())
            {
            throw new AssertionError("mismatched mapping did not accept the same data version");
            }
        if (!CodecCounters.snapshot().equals(new CodecCounters.Snapshot(0, 0, 0, 0)))
            {
            throw new AssertionError("alternate mapping unexpectedly used the Account codec hooks");
            }

        System.out.println("typeId=" + ACCOUNT_TYPE_ID + " version=" + expected.getImplVersion());
        System.out.println("bytes=" + HexFormat.of().formatHex(bytes.toByteArray()));
        System.out.println("correct=" + roundTrip);
        System.out.println("swapped=" + mismatched);
        System.out.println("codecCounts=" + CodecCounters.snapshot());
        System.out.println("The same bytes and accepted type/version decode to different field meanings.");
        }

    @SuppressWarnings({"unchecked", "rawtypes"})
    private static SimplePofContext context(Class<?> type)
        {
        SimplePofContext context = new SimplePofContext();
        context.registerUserType(ACCOUNT_TYPE_ID, (Class) type, new PortableObjectSerializer(ACCOUNT_TYPE_ID));
        return context;
        }

    /** Same type id and version with owner and currency assigned to reversed POF indexes. */
    public static final class SwappedAccount extends AbstractEvolvable implements EvolvablePortableObject
        {
        private String owner;
        private long balance;
        private String currency;

        public SwappedAccount()
            {
            }

        @Override
        public int getImplVersion()
            {
            return 2;
            }

        @Override
        public void readExternal(PofReader in) throws IOException
            {
            currency = in.readString(0);
            balance = in.readLong(1);
            owner = in.readString(2);
            }

        @Override
        public void writeExternal(PofWriter out) throws IOException
            {
            out.writeString(0, currency);
            out.writeLong(1, balance);
            out.writeString(2, owner);
            }

        @Override
        public String toString()
            {
            return "SwappedAccount{" + owner + ", " + balance + ", " + currency + '}';
            }
        }
    }
