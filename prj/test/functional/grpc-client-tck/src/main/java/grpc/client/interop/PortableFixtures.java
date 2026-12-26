/*
 * Copyright (c) 2000, 2026, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */
package grpc.client.interop;

import com.tangosol.io.AbstractEvolvable;
import com.tangosol.io.pof.ConfigurablePofContext;
import com.tangosol.io.pof.EvolvablePortableObject;
import com.tangosol.io.pof.PofReader;
import com.tangosol.io.pof.PofSerializer;
import com.tangosol.io.pof.PofWriter;
import com.tangosol.util.ExternalizableHelper;

import java.io.IOException;
import java.util.Map;

/**
 * Portable types and compatibility checks used by the offline interop fixtures.
 *
 * @author Aleks Seovic  2026.12.26
 * @since 27.01
 */
final class PortableFixtures
    {
    private static final int TYPE_ID_KEY     = 10001;
    private static final int TYPE_ID_ACCOUNT = 10002;
    private static final long ACCOUNT_ID     = 9007199254740993L;

    private PortableFixtures()
        {
        }

    static ConfigurablePofContext context(ConfigurablePofContext platform, int version)
        {
        var context = new ConfigurablePofContext("grpc/client/interop/pof-config-v" + version + ".xml");
        // check the unmodified platform registry before resolving the fixture classes
        for (int id : new int[] {TYPE_ID_KEY, TYPE_ID_ACCOUNT})
            {
            try
                {
                String name = platform.getClassName(id);
                require(name == null, "POF type ID " + id + " is already assigned to " + name);
                }
            catch (IllegalArgumentException ignored)
                {
                // unknown IDs are available for application types
                }
            }
        Class<?> account = version == 1 ? AccountV1.class : AccountV2.class;
        require(context.getUserTypeIdentifier(CompositeKey.class) == TYPE_ID_KEY, "Incorrect key ID");
        require(context.getUserTypeIdentifier(account) == TYPE_ID_ACCOUNT, "Incorrect account ID");
        return context;
        }

    static CompositeKey key()
        {
        return new CompositeKey("west", ACCOUNT_ID);
        }

    static AccountV1 valueV1()
        {
        return new AccountV1("Ada", 42L);
        }

    static AccountV2 valueV2()
        {
        return new AccountV2("Ada", 42L, "EUR");
        }

    static AccountV2 verifyEvolution(ConfigurablePofContext v1, ConfigurablePofContext v2)
        {
        AccountV2 defaulted = ExternalizableHelper.fromBinary(ExternalizableHelper.toBinary(valueV1(), v1), v2);
        require(defaulted.currency == null, "Missing currency must default to null");

        AccountV1 old = ExternalizableHelper.fromBinary(ExternalizableHelper.toBinary(valueV2(), v2), v1);
        require("Ada".equals(old.owner) && old.balance == 42L, "v1 did not read v2 common fields");
        require(old.getDataVersion() == 2 && old.getFutureData() != null && old.getFutureData().length() > 0,
                "v1 did not retain v2 future fields");
        old.balance = 43L;

        var bytes = ExternalizableHelper.toBinary(old, v1);
        AccountV2 updated = ExternalizableHelper.fromBinary(bytes, v2);
        require(updated.balance == 43L && "EUR".equals(updated.currency) && updated.getDataVersion() == 2,
                "v1 edit lost the new balance, future currency or data version");
        require(bytes.equals(ExternalizableHelper.toBinary(updated, v2)), "v1 and v2 writers disagree");
        return updated;
        }

    static Map<String, String> fields(AccountV1 account)
        {
        String balance = Long.toString(account.balance);
        return account instanceof AccountV2 v2
                ? Map.of("owner", account.owner, "balance", balance, "currency", v2.currency)
                : Map.of("owner", account.owner, "balance", balance);
        }

    private static void require(boolean condition, String message)
        {
        if (!condition)
            {
            throw new IllegalStateException(message);
            }
        }

    /** Immutable POF key with stable field indexes 0 and 1. */
    public record CompositeKey(String tenant, long id)
        {
        }

    /** Serializer for the immutable record key. */
    public static final class CompositeKeySerializer implements PofSerializer<CompositeKey>
        {
        @Override
        public void serialize(PofWriter out, CompositeKey key) throws IOException
            {
            out.writeString(0, key.tenant());
            out.writeLong(1, key.id());
            out.writeRemainder(null);
            }

        @Override
        public CompositeKey deserialize(PofReader in) throws IOException
            {
            CompositeKey key = new CompositeKey(in.readString(0), in.readLong(1));
            in.readRemainder();
            return key;
            }
        }

    /** Version 1 reader that preserves fields written by newer versions. */
    public static class AccountV1 extends AbstractEvolvable implements EvolvablePortableObject
        {
        String owner;
        long   balance;

        public AccountV1()
            {
            }

        AccountV1(String owner, long balance)
            {
            this.owner   = owner;
            this.balance = balance;
            }

        @Override
        public int getImplVersion()
            {
            return 1;
            }

        @Override
        public void readExternal(PofReader in) throws IOException
            {
            owner   = in.readString(0);
            balance = in.readLong(1);
            }

        @Override
        public void writeExternal(PofWriter out) throws IOException
            {
            out.writeString(0, owner);
            out.writeLong(1, balance);
            }
        }

    /** Version 2 account with currency at stable field index 2. */
    public static final class AccountV2 extends AccountV1
        {
        private String currency;

        public AccountV2()
            {
            }

        AccountV2(String owner, long balance, String currency)
            {
            super(owner, balance);
            this.currency = currency;
            }

        @Override
        public int getImplVersion()
            {
            return 2;
            }

        @Override
        public void readExternal(PofReader in) throws IOException
            {
            super.readExternal(in);
            currency = in.readString(2);
            }

        @Override
        public void writeExternal(PofWriter out) throws IOException
            {
            super.writeExternal(out);
            out.writeString(2, currency);
            }
        }
    }
