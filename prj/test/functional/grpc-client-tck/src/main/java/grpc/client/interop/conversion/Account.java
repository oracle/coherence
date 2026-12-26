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

import java.io.IOException;
import java.io.ObjectInputStream;
import java.io.ObjectOutputStream;
import java.io.Serial;
import java.io.Serializable;
import java.util.Objects;

/**
 * Application value with the same indexed fields and data version as the S1 account.
 *
 * @author Aleks Seovic  2026.12.26
 * @since 27.01
 */
public final class Account extends AbstractEvolvable implements EvolvablePortableObject, Serializable
    {
    @Serial
    private static final long serialVersionUID = 1L;

    private String owner;
    private long   balance;
    private String currency;

    public Account()
        {
        }

    public Account(String owner, long balance, String currency)
        {
        this.owner    = owner;
        this.balance  = balance;
        this.currency = currency;
        }

    @Override
    public int getImplVersion()
        {
        return 2;
        }

    public String getOwner()
        {
        return owner;
        }

    public long getBalance()
        {
        return balance;
        }

    public String getCurrency()
        {
        return currency;
        }

    @Override
    public void readExternal(PofReader in) throws IOException
        {
        CodecCounters.pofRead();
        owner    = in.readString(0);
        balance  = in.readLong(1);
        currency = in.readString(2);
        }

    @Override
    public void writeExternal(PofWriter out) throws IOException
        {
        CodecCounters.pofWrite();
        out.writeString(0, owner);
        out.writeLong(1, balance);
        out.writeString(2, currency);
        }

    @Serial
    private void readObject(ObjectInputStream in) throws IOException, ClassNotFoundException
        {
        CodecCounters.javaRead();
        in.defaultReadObject();
        }

    @Serial
    private void writeObject(ObjectOutputStream out) throws IOException
        {
        CodecCounters.javaWrite();
        out.defaultWriteObject();
        }

    @Override
    public boolean equals(Object other)
        {
        return other instanceof Account that && balance == that.balance
                && Objects.equals(owner, that.owner) && Objects.equals(currency, that.currency);
        }

    @Override
    public int hashCode()
        {
        return Objects.hash(owner, balance, currency);
        }

    @Override
    public String toString()
        {
        return "Account{" + owner + ", " + balance + ", " + currency + '}';
        }
    }
