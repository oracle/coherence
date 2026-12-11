/*
 * Copyright (c) 2026, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */
package com.tangosol.io.pof.generator.fixtures;

import com.tangosol.io.pof.PofWriter;
import com.tangosol.io.pof.generator.PortableTypeDefaultsTest.PackageFinalGrand;
import com.tangosol.io.pof.generator.PortableTypeDefaultsTest.PackageMiddle;
import com.tangosol.io.pof.schema.annotation.PortableType;

/**
 * The same-signature method in the superclass is package-private.
 */
@PortableType(id = 2145)
public class PackageLeaf extends PackageMiddle
    {
    public int initial()
        {
        return 11;
        }

    public static class Shadow extends PackageFinalGrand
        {
        private void writeExternal(PofWriter out) {}
        }

    static class Token {}

    static class Recoverable extends RuntimeException {}

    public interface Recovery
        {
        default int calculate()
            {
            try { return read(); }
            catch (Recoverable ignored) { return -1; }
            }
        int read();
        }

    public interface PrivateTokenApi
        {
        private Token token() { return new Token(); }
        default int marker() { return token() == null ? 0 : read(); }
        int read();
        }

    public interface TokenApi
        {
        default Token token() { return null; }
        default boolean hasToken() { return token() != null; }
        }
    }
