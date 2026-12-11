/*
 * Copyright (c) 2000, 2026, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */
package com.tangosol.io.pof;


import com.tangosol.util.Binary;
import com.tangosol.util.LongArray;

import java.io.IOException;

import java.math.BigDecimal;
import java.math.BigInteger;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.OffsetDateTime;
import java.time.OffsetTime;
import java.time.ZonedDateTime;

import java.util.Collection;
import java.util.Date;
import java.util.Map;

import java.util.function.IntFunction;


/**
* The PofReader interface provides the capability of reading a set of
* non-primitive Java types ("user types") from a POF stream as an ordered
* sequence of indexed properties.
* <p>
* See {@link PofWriter} for a complete description of the POF user type
* serialization format.
*
* @author cp/jh  2006.07.13
*
* @see PofContext
* @see PofWriter
*
* @since Coherence 3.2
*/
public interface PofReader
    {
    // ----- versioning helper ----------------------------------------------

    /**
     * Return a {@code PofReader} that will only attempt to read properties
     * from the wrapped {@code PofReader} if the data version of this reader is
     * greater or equal to the specified implementation version.
     *
     * @param nImplVersion  the maximum implementation version to read
     *
     * @return a version-aware {@code PofReader}
     */
    default PofReader version(int nImplVersion)
        {
        return new VersionedPofReader(this, nImplVersion);
        }

    // ----- primitive value support ----------------------------------------

    /**
    * Read a <tt>boolean</tt> property from the POF stream.
    *
    * @param iProp  the property index to read
    *
    * @return the <tt>boolean</tt> property value, or zero if no value was
    *         available in the POF stream
    *
    * @throws IllegalStateException  if the POF stream has already
    *         advanced past the desired property
    * @throws IOException  if an I/O error occurs
    */
    public boolean readBoolean(int iProp)
            throws IOException;

    /**
    * Read a <tt>byte</tt> property from the POF stream.
    *
    * @param iProp  the property index to read
    *
    * @return the <tt>byte</tt> property value, or zero if no value was
    *         available in the POF stream
    *
    * @throws IllegalStateException  if the POF stream has already
    *         advanced past the desired property
    * @throws IOException  if an I/O error occurs
    */
    public byte readByte(int iProp)
            throws IOException;

    /**
    * Read a <tt>char</tt> property from the POF stream.
    *
    * @param iProp  the property index to read
    *
    * @return the <tt>char</tt> property value, or zero if no value was
    *         available in the POF stream
    *
    * @throws IllegalStateException  if the POF stream has already
    *         advanced past the desired property
    * @throws IOException  if an I/O error occurs
    */
    public char readChar(int iProp)
            throws IOException;

    /**
    * Read a <tt>short</tt> property from the POF stream.
    *
    * @param iProp  the property index to read
    *
    * @return the <tt>short</tt> property value, or zero if no value was
    *         available in the POF stream
    *
    * @throws IllegalStateException  if the POF stream has already
    *         advanced past the desired property
    * @throws IOException  if an I/O error occurs
    */
    public short readShort(int iProp)
            throws IOException;

    /**
    * Read a <tt>int</tt> property from the POF stream.
    *
    * @param iProp  the property index to read
    *
    * @return the <tt>int</tt> property value, or zero if no value was
    *         available in the POF stream
    *
    * @throws IllegalStateException  if the POF stream has already
    *         advanced past the desired property
    * @throws IOException  if an I/O error occurs
    */
    public int readInt(int iProp)
            throws IOException;

    /**
    * Read a <tt>long</tt> property from the POF stream.
    *
    * @param iProp  the property index to read
    *
    * @return the <tt>long</tt> property value, or zero if no value was
    *         available in the POF stream
    *
    * @throws IllegalStateException  if the POF stream has already
    *         advanced past the desired property
    * @throws IOException  if an I/O error occurs
    */
    public long readLong(int iProp)
            throws IOException;

    /**
    * Read a <tt>float</tt> property from the POF stream.
    *
    * @param iProp  the property index to read
    *
    * @return the <tt>float</tt> property value, or zero if no value was
    *         available in the POF stream
    *
    * @throws IllegalStateException  if the POF stream has already
    *         advanced past the desired property
    * @throws IOException  if an I/O error occurs
    */
    public float readFloat(int iProp)
            throws IOException;

    /**
    * Read a <tt>double</tt> property from the POF stream.
    *
    * @param iProp  the property index to read
    *
    * @return the <tt>double</tt> property value, or zero if no value was
    *         available in the POF stream
    *
    * @throws IllegalStateException  if the POF stream has already
    *         advanced past the desired property
    * @throws IOException  if an I/O error occurs
    */
    public double readDouble(int iProp)
            throws IOException;


    // ----- primitive array support ----------------------------------------

    /**
    * Read a <tt>boolean[]</tt> property from the POF stream.
    *
    * @param iProp  the property index to read
    *
    * @return the <tt>boolean[]</tt> property value; may be null
    *
    * @throws IllegalStateException  if the POF stream has already
    *         advanced past the desired property
    * @throws IOException  if an I/O error occurs
    */
    public boolean[] readBooleanArray(int iProp)
            throws IOException;

    /**
    * Read a <tt>byte[]</tt> property from the POF stream.
    *
    * @param iProp  the property index to read
    *
    * @return the <tt>byte[]</tt> property value; may be null
    *
    * @throws IllegalStateException  if the POF stream has already
    *         advanced past the desired property
    * @throws IOException  if an I/O error occurs
    */
    public byte[] readByteArray(int iProp)
            throws IOException;

    /**
    * Read a <tt>char[]</tt> property from the POF stream.
    *
    * @param iProp  the property index to read
    *
    * @return the <tt>char[]</tt> property value; may be null
    *
    * @throws IllegalStateException  if the POF stream has already
    *         advanced past the desired property
    * @throws IOException  if an I/O error occurs
    */
    public char[] readCharArray(int iProp)
            throws IOException;

    /**
    * Read a <tt>short[]</tt> property from the POF stream.
    *
    * @param iProp  the property index to read
    *
    * @return the <tt>short[]</tt> property value; may be null
    *
    * @throws IllegalStateException  if the POF stream has already
    *         advanced past the desired property
    * @throws IOException  if an I/O error occurs
    */
    public short[] readShortArray(int iProp)
            throws IOException;

    /**
    * Read a <tt>int[]</tt> property from the POF stream.
    *
    * @param iProp  the property index to read
    *
    * @return the <tt>int[]</tt> property value; may be null
    *
    * @throws IllegalStateException  if the POF stream has already
    *         advanced past the desired property
    * @throws IOException  if an I/O error occurs
    */
    public int[] readIntArray(int iProp)
            throws IOException;

    /**
    * Read a <tt>long[]</tt> property from the POF stream.
    *
    * @param iProp  the property index to read
    *
    * @return the <tt>long[]</tt> property value; may be null
    *
    * @throws IllegalStateException  if the POF stream has already
    *         advanced past the desired property
    * @throws IOException  if an I/O error occurs
    */
    public long[] readLongArray(int iProp)
            throws IOException;

    /**
    * Read a <tt>float[]</tt> property from the POF stream.
    *
    * @param iProp  the property index to read
    *
    * @return the <tt>float[]</tt> property value; may be null
    *
    * @throws IllegalStateException  if the POF stream has already
    *         advanced past the desired property
    * @throws IOException  if an I/O error occurs
    */
    public float[] readFloatArray(int iProp)
            throws IOException;

    /**
    * Read a <tt>double[]</tt> property from the POF stream.
    *
    * @param iProp  the property index to read
    *
    * @return the <tt>double[]</tt> property value; may be null
    *
    * @throws IllegalStateException  if the POF stream has already
    *         advanced past the desired property
    * @throws IOException  if an I/O error occurs
    */
    public double[] readDoubleArray(int iProp)
            throws IOException;


    // ----- object value support -------------------------------------------

    /**
    * Read a <tt>BigInteger</tt> from the POF stream.
    *
    * @param iProp  the property index to read
    *
    * @return the <tt>BigInteger</tt> property value, or null if no value was
    *         available in the POF stream
    *
    * @throws IllegalStateException  if the POF stream has already
    *         advanced past the desired property
    * @throws IOException  if an I/O error occurs
    */
    public BigInteger readBigInteger(int iProp)
            throws IOException;

    /**
    * Read a <tt>RawQuad</tt> from the POF stream.
    *
    * @param iProp  the property index to read
    *
    * @return the <tt>RawQuad</tt> property value, or null if no value
    *         was available in the POF stream
    *
    * @throws IllegalStateException  if the POF stream has already
    *         advanced past the desired property
    * @throws IOException  if an I/O error occurs
    */
    public RawQuad readRawQuad(int iProp)
            throws IOException;

    /**
    * Read a <tt>BigDecimal</tt> from the POF stream.
    *
    * @param iProp  the property index to read
    *
    * @return the <tt>BigDecimal</tt> property value, or null if no value was
    *         available in the POF stream
    *
    * @throws IllegalStateException  if the POF stream has already
    *         advanced past the desired property
    * @throws IOException  if an I/O error occurs
    */
    public BigDecimal readBigDecimal(int iProp)
            throws IOException;

    /**
    * Read a <tt>Binary</tt> from the POF stream.
    *
    * @param iProp  the property index to read
    *
    * @return the <tt>Binary</tt> property value, or null if no value was
    *         available in the POF stream
    *
    * @throws IllegalStateException  if the POF stream has already
    *         advanced past the desired property
    * @throws IOException  if an I/O error occurs
    */
    public Binary readBinary(int iProp)
            throws IOException;

    /**
    * Read a <tt>String</tt> from the POF stream.
    *
    * @param iProp  the property index to read
    *
    * @return the <tt>String</tt> property value, or null if no value was
    *         available in the POF stream
    *
    * @throws IllegalStateException  if the POF stream has already
    *         advanced past the desired property
    * @throws IOException  if an I/O error occurs
    */
    public String readString(int iProp)
            throws IOException;

    /**
    * Read a <tt>java.util.Date</tt> from the POF stream.
    *
    * @param iProp  the property index to read
    *
    * @return the <tt>Date</tt> property value, or null if no value was
    *         available in the POF stream
    *
    * @throws IllegalStateException  if the POF stream has already
    *         advanced past the desired property
    * @throws IOException  if an I/O error occurs
    */
    public Date readDate(int iProp)
            throws IOException;

    /**
    * Read a <tt>java.time.LocalDate</tt> from the POF stream.
    *
    * @param iProp  the property index to read
    *
    * @return the <tt>LocalDate</tt> property value, or null if no value was
    *         available in the POF stream
    *
    * @throws IllegalStateException  if the POF stream has already
    *         advanced past the desired property
    * @throws IOException  if an I/O error occurs
    */
    public LocalDate readLocalDate(int iProp)
            throws IOException;

    /**
    * Read a <tt>java.time.LocalDateTime</tt> from the POF stream.
    *
    * @param iProp  the property index to read
    *
    * @return the <tt>LocalDateTime</tt> property value, or null if no value was
    *         available in the POF stream
    *
    * @throws IllegalStateException  if the POF stream has already
    *         advanced past the desired property
    * @throws IOException  if an I/O error occurs
    */
    public LocalDateTime readLocalDateTime(int iProp)
            throws IOException;

    /**
    * Read a <tt>java.time.LocalTime</tt> from the POF stream.
    *
    * @param iProp  the property index to read
    *
    * @return the <tt>LocalTime</tt> property value, or null if no value was
    *         available in the POF stream
    *
    * @throws IllegalStateException  if the POF stream has already
    *         advanced past the desired property
    * @throws IOException  if an I/O error occurs
    */
    public LocalTime readLocalTime(int iProp)
            throws IOException;

    /**
    * Read a <tt>java.time.OffsetDateTime</tt> from the POF stream.
    *
    * @param iProp  the property index to read
    *
    * @return the <tt>OffsetDateTime</tt> property value, or null if no value was
    *         available in the POF stream
    *
    * @throws IllegalStateException  if the POF stream has already
    *         advanced past the desired property
    * @throws IOException  if an I/O error occurs
    */
    public OffsetDateTime readOffsetDateTime(int iProp)
            throws IOException;

    /**
    * Read a <tt>java.time.OffsetTime</tt> from the POF stream.
    *
    * @param iProp  the property index to read
    *
    * @return the <tt>OffsetTime</tt> property value, or null if no value was
    *         available in the POF stream
    *
    * @throws IllegalStateException  if the POF stream has already
    *         advanced past the desired property
    * @throws IOException  if an I/O error occurs
    */
    public OffsetTime readOffsetTime(int iProp)
            throws IOException;

    /**
    * Read a <tt>java.time.ZonedDateTime</tt> from the POF stream.
    *
    * @param iProp  the property index to read
    *
    * @return the <tt>ZonedDateTime</tt> property value, or null if no value was
    *         available in the POF stream
    *
    * @throws IllegalStateException  if the POF stream has already
    *         advanced past the desired property
    * @throws IOException  if an I/O error occurs
    */
    public default ZonedDateTime readZonedDateTime(int iProp)
            throws IOException
        {
        OffsetDateTime value = readOffsetDateTime(iProp);
        return value == null ? null : value.toZonedDateTime();
        }

    /**
    * Read a <tt>RawDate</tt> from the POF stream. The {@link RawDate} class
    * contains the raw date information that was carried in the POF stream.
    *
    * @param iProp  the property index to read
    *
    * @return the <tt>RawDate</tt> property value, or null if no value was
    *         available in the POF stream
    *
    * @throws IllegalStateException  if the POF stream has already
    *         advanced past the desired property
    * @throws IOException  if an I/O error occurs
    */
    public RawDate readRawDate(int iProp)
            throws IOException;

    /**
    * Read a <tt>RawTime</tt> from the POF stream. The {@link RawTime} class
    * contains the raw time information that was carried in the POF stream,
    * including raw timezone information.
    *
    * @param iProp  the property index to read
    *
    * @return the <tt>RawTime</tt> property value, or null if no value was
    *         available in the POF stream
    *
    * @throws IllegalStateException  if the POF stream has already
    *         advanced past the desired property
    * @throws IOException  if an I/O error occurs
    */
    public RawTime  readRawTime(int iProp)
            throws IOException;

    /**
    * Read a <tt>RawDateTime</tt> from the POF stream.  The {@link
    * RawDateTime} class contains the raw date and time information that was
    * carried in the POF stream, including raw timezone information.
    *
    * @param iProp  the property index to read
    *
    * @return the <tt>RawDateTime</tt> property value, or null if no value
    *         was available in the POF stream
    *
    * @throws IllegalStateException  if the POF stream has already
    *         advanced past the desired property
    * @throws IOException  if an I/O error occurs
    */
    public RawDateTime readRawDateTime(int iProp)
            throws IOException;

    /**
    * Read a <tt>RawYearMonthInterval</tt> from the POF stream. The {@link
    * RawYearMonthInterval} class contains the raw year-month interval
    * information that was carried in the POF stream.
    *
    * @param iProp  the property index to read
    *
    * @return the <tt>RawYearMonthInterval</tt> property value, or null if no
    *         value was available in the POF stream
    *
    * @throws IllegalStateException  if the POF stream has already
    *         advanced past the desired property
    * @throws IOException  if an I/O error occurs
    */
    public RawYearMonthInterval readRawYearMonthInterval(int iProp)
            throws IOException;

    /**
    * Read a <tt>RawTimeInterval</tt> from the POF stream. The {@link
    * RawTimeInterval} class contains the raw time interval information that
    * was carried in the POF stream.
    *
    * @param iProp  the property index to read
    *
    * @return the <tt>RawTimeInterval</tt> property value, or null if no
    *         value was available in the POF stream
    *
    * @throws IllegalStateException  if the POF stream has already
    *         advanced past the desired property
    * @throws IOException  if an I/O error occurs
    */
    public RawTimeInterval readRawTimeInterval(int iProp)
            throws IOException;

    /**
    * Read a <tt>RawDayTimeInterval</tt> from the POF stream. The {@link
    * RawDayTimeInterval} class contains the raw year-month interval
    * information that was carried in the POF stream.
    *
    * @param iProp  the property index to read
    *
    * @return the <tt>RawDayTimeInterval</tt> property value, or null if no
    *         value was available in the POF stream
    *
    * @throws IllegalStateException  if the POF stream has already
    *         advanced past the desired property
    * @throws IOException  if an I/O error occurs
    */
    public RawDayTimeInterval readRawDayTimeInterval(int iProp)
            throws IOException;

    /**
    * Read a property of any type, including a user type, from the POF
    * stream.
    *
    * @param <T>    the object type
    * @param iProp  the property index to read
    *
    * @return the <tt>Object</tt> value; may be null
    *
    * @throws IllegalStateException  if the POF stream has already
    *         advanced past the desired property
    * @throws IOException  if an I/O error occurs
    */
    public <T> T readObject(int iProp)
            throws IOException;

    // ----- collections support --------------------------------------------

    /**
    * Read an array of object values.
    *
    * @param iProp  the property index to read
    * @param ao     the optional array to use to store the values, or to use
    *               as a typed template for creating an array to store the
    *               values, following the documentation for
    *               {@link java.util.Collection#toArray(Object[]) Collection.toArray()}
    *
    * @return an array of object values, or null if no array is passed and
    *         there is no array data in the POF stream
    *
    * @throws IllegalStateException  if the POF stream has already
    *         advanced past the desired property
    * @throws IOException  if an I/O error occurs
    */
    @Deprecated
    public Object[] readObjectArray(int iProp, Object[] ao)
            throws IOException;

    /**
    * Read an array of values.
    *
    * @param <T>       the value type
    * @param iProp     the property index to read
    * @param supplier  the supplier to use to create the array, typically an
     *                 array constructor reference (i.e. {@code String[]::new})
    *
    * @return an array of object values, or an empty array if there
    *         is no array data in the POF stream
    *
    * @throws IllegalStateException  if the POF stream has already
    *         advanced past the desired property
    * @throws IOException  if an I/O error occurs
    */
    public <T> T[] readArray(int iProp, IntFunction<T[]> supplier)
            throws IOException;

    /**
    * Read a LongArray of object values.
    *
    * @param <T>    the object value type
    * @param iProp  the property index to read
    * @param array  the optional LongArray object to use to store the values
    *
    * @return a LongArray of object values, or null if no LongArray is passed
    *         and there is no array data in the POF stream
    *
    * @throws IllegalStateException  if the POF stream has already
    *         advanced past the desired property
    * @throws IOException  if an I/O error occurs
    */
    public <T> LongArray<T> readLongArray(int iProp, LongArray<T> array)
            throws IOException;

    /**
    * Read a <tt>Collection</tt> of object values from the POF stream.
    *
    * @param <T>    the object value type
    * @param <C>    the collection type
    * @param iProp  the property index to read
    * @param coll   the optional Collection to use to store the values
    *
    * @return a Collection of object values, or null if no Collection is
    *         passed and there is no collection data in the POF stream
    *
    * @throws IllegalStateException  if the POF stream has already
    *         advanced past the desired property
    * @throws IOException  if an I/O error occurs
    */
    public <T, C extends Collection<T>> C readCollection(int iProp, C coll)
            throws IOException;

    /**
    * Read a <tt>Map</tt> of key/value pairs from the POF stream.
    *
    * @param <K>    the key type
    * @param <V>    the value type
    * @param <M>    the map type
    * @param iProp  the property index to read
    * @param map    the optional Map to initialize
    *
    * @return a Map of key/value pairs object values, or null if no Map is
    *         passed and there is no key/value data in the POF stream
    *
    * @throws IllegalStateException  if the POF stream has already
    *         advanced past the desired property
    * @throws IOException  if an I/O error occurs
    */
    public <K, V, M extends Map<K, V>> M readMap(int iProp, M map)
            throws IOException;

    // ----- application defaults -------------------------------------------

    /**
     * Read a property with an application-supplied fallback.
     * <p>
     * The fallback is returned by a versioned reader when the property was
     * introduced after the data version. An ordinary reader retains its
     * normal primitive decoding, including zero and false values.
     *
     * @param iProp         the property index
     * @param defaultValue  the fallback value
     *
     * @return the decoded value or the fallback as described above
     *
     * @throws IOException if an I/O error occurs
     * @since 26.10
     */
    default boolean readBoolean(int iProp, boolean defaultValue) throws IOException
        {
        return readBoolean(iProp);
        }

    /**
     * Read a property with an application-supplied fallback.
     * <p>
     * The fallback is returned by a versioned reader when the property was
     * introduced after the data version. An ordinary reader retains its
     * normal primitive decoding, including zero and false values.
     *
     * @param iProp         the property index
     * @param defaultValue  the fallback value
     *
     * @return the decoded value or the fallback as described above
     *
     * @throws IOException if an I/O error occurs
     * @since 26.10
     */
    default byte readByte(int iProp, byte defaultValue) throws IOException
        {
        return readByte(iProp);
        }

    /**
     * Read a property with an application-supplied fallback.
     * <p>
     * The fallback is returned by a versioned reader when the property was
     * introduced after the data version. An ordinary reader retains its
     * normal primitive decoding, including zero and false values.
     *
     * @param iProp         the property index
     * @param defaultValue  the fallback value
     *
     * @return the decoded value or the fallback as described above
     *
     * @throws IOException if an I/O error occurs
     * @since 26.10
     */
    default char readChar(int iProp, char defaultValue) throws IOException
        {
        return readChar(iProp);
        }

    /**
     * Read a property with an application-supplied fallback.
     * <p>
     * The fallback is returned by a versioned reader when the property was
     * introduced after the data version. An ordinary reader retains its
     * normal primitive decoding, including zero and false values.
     *
     * @param iProp         the property index
     * @param defaultValue  the fallback value
     *
     * @return the decoded value or the fallback as described above
     *
     * @throws IOException if an I/O error occurs
     * @since 26.10
     */
    default short readShort(int iProp, short defaultValue) throws IOException
        {
        return readShort(iProp);
        }

    /**
     * Read a property with an application-supplied fallback.
     * <p>
     * The fallback is returned by a versioned reader when the property was
     * introduced after the data version. An ordinary reader retains its
     * normal primitive decoding, including zero and false values.
     *
     * @param iProp         the property index
     * @param defaultValue  the fallback value
     *
     * @return the decoded value or the fallback as described above
     *
     * @throws IOException if an I/O error occurs
     * @since 26.10
     */
    default int readInt(int iProp, int defaultValue) throws IOException
        {
        return readInt(iProp);
        }

    /**
     * Read a property with an application-supplied fallback.
     * <p>
     * The fallback is returned by a versioned reader when the property was
     * introduced after the data version. An ordinary reader retains its
     * normal primitive decoding, including zero and false values.
     *
     * @param iProp         the property index
     * @param defaultValue  the fallback value
     *
     * @return the decoded value or the fallback as described above
     *
     * @throws IOException if an I/O error occurs
     * @since 26.10
     */
    default long readLong(int iProp, long defaultValue) throws IOException
        {
        return readLong(iProp);
        }

    /**
     * Read a property with an application-supplied fallback.
     * <p>
     * The fallback is returned by a versioned reader when the property was
     * introduced after the data version. An ordinary reader retains its
     * normal primitive decoding, including zero and false values.
     *
     * @param iProp         the property index
     * @param defaultValue  the fallback value
     *
     * @return the decoded value or the fallback as described above
     *
     * @throws IOException if an I/O error occurs
     * @since 26.10
     */
    default float readFloat(int iProp, float defaultValue) throws IOException
        {
        return readFloat(iProp);
        }

    /**
     * Read a property with an application-supplied fallback.
     * <p>
     * The fallback is returned by a versioned reader when the property was
     * introduced after the data version. An ordinary reader retains its
     * normal primitive decoding, including zero and false values.
     *
     * @param iProp         the property index
     * @param defaultValue  the fallback value
     *
     * @return the decoded value or the fallback as described above
     *
     * @throws IOException if an I/O error occurs
     * @since 26.10
     */
    default double readDouble(int iProp, double defaultValue) throws IOException
        {
        return readDouble(iProp);
        }

    /**
     * Read a property with an application-supplied fallback.
     * <p>
     * The fallback is returned when the decoded value is null, including
     * when the property is absent or excluded by a versioned reader.
     *
     * @param iProp         the property index
     * @param defaultValue  the fallback value
     *
     * @return the decoded value or the fallback as described above
     *
     * @throws IOException if an I/O error occurs
     * @since 26.10
     */
    default boolean[] readBooleanArray(int iProp, boolean[] defaultValue) throws IOException
        {
        boolean[] value = readBooleanArray(iProp);
        return value == null ? defaultValue : value;
        }

    /**
     * Read a property with an application-supplied fallback.
     * <p>
     * The fallback is returned when the decoded value is null, including
     * when the property is absent or excluded by a versioned reader.
     *
     * @param iProp         the property index
     * @param defaultValue  the fallback value
     *
     * @return the decoded value or the fallback as described above
     *
     * @throws IOException if an I/O error occurs
     * @since 26.10
     */
    default byte[] readByteArray(int iProp, byte[] defaultValue) throws IOException
        {
        byte[] value = readByteArray(iProp);
        return value == null ? defaultValue : value;
        }

    /**
     * Read a property with an application-supplied fallback.
     * <p>
     * The fallback is returned when the decoded value is null, including
     * when the property is absent or excluded by a versioned reader.
     *
     * @param iProp         the property index
     * @param defaultValue  the fallback value
     *
     * @return the decoded value or the fallback as described above
     *
     * @throws IOException if an I/O error occurs
     * @since 26.10
     */
    default char[] readCharArray(int iProp, char[] defaultValue) throws IOException
        {
        char[] value = readCharArray(iProp);
        return value == null ? defaultValue : value;
        }

    /**
     * Read a property with an application-supplied fallback.
     * <p>
     * The fallback is returned when the decoded value is null, including
     * when the property is absent or excluded by a versioned reader.
     *
     * @param iProp         the property index
     * @param defaultValue  the fallback value
     *
     * @return the decoded value or the fallback as described above
     *
     * @throws IOException if an I/O error occurs
     * @since 26.10
     */
    default short[] readShortArray(int iProp, short[] defaultValue) throws IOException
        {
        short[] value = readShortArray(iProp);
        return value == null ? defaultValue : value;
        }

    /**
     * Read a property with an application-supplied fallback.
     * <p>
     * The fallback is returned when the decoded value is null, including
     * when the property is absent or excluded by a versioned reader.
     *
     * @param iProp         the property index
     * @param defaultValue  the fallback value
     *
     * @return the decoded value or the fallback as described above
     *
     * @throws IOException if an I/O error occurs
     * @since 26.10
     */
    default int[] readIntArray(int iProp, int[] defaultValue) throws IOException
        {
        int[] value = readIntArray(iProp);
        return value == null ? defaultValue : value;
        }

    /**
     * Read a property with an application-supplied fallback.
     * <p>
     * The fallback is returned when the decoded value is null, including
     * when the property is absent or excluded by a versioned reader.
     *
     * @param iProp         the property index
     * @param defaultValue  the fallback value
     *
     * @return the decoded value or the fallback as described above
     *
     * @throws IOException if an I/O error occurs
     * @since 26.10
     */
    default long[] readLongArrayOrDefault(int iProp, long[] defaultValue) throws IOException
        {
        long[] value = readLongArray(iProp);
        return value == null ? defaultValue : value;
        }

    /**
     * Read a property with an application-supplied fallback.
     * <p>
     * The fallback is returned when the decoded value is null, including
     * when the property is absent or excluded by a versioned reader.
     *
     * @param iProp         the property index
     * @param defaultValue  the fallback value
     *
     * @return the decoded value or the fallback as described above
     *
     * @throws IOException if an I/O error occurs
     * @since 26.10
     */
    default float[] readFloatArray(int iProp, float[] defaultValue) throws IOException
        {
        float[] value = readFloatArray(iProp);
        return value == null ? defaultValue : value;
        }

    /**
     * Read a property with an application-supplied fallback.
     * <p>
     * The fallback is returned when the decoded value is null, including
     * when the property is absent or excluded by a versioned reader.
     *
     * @param iProp         the property index
     * @param defaultValue  the fallback value
     *
     * @return the decoded value or the fallback as described above
     *
     * @throws IOException if an I/O error occurs
     * @since 26.10
     */
    default double[] readDoubleArray(int iProp, double[] defaultValue) throws IOException
        {
        double[] value = readDoubleArray(iProp);
        return value == null ? defaultValue : value;
        }

    /**
     * Read a property with an application-supplied fallback.
     * <p>
     * The fallback is returned when the decoded value is null, including
     * when the property is absent or excluded by a versioned reader.
     *
     * @param iProp         the property index
     * @param defaultValue  the fallback value
     *
     * @return the decoded value or the fallback as described above
     *
     * @throws IOException if an I/O error occurs
     * @since 26.10
     */
    default BigInteger readBigInteger(int iProp, BigInteger defaultValue) throws IOException
        {
        BigInteger value = readBigInteger(iProp);
        return value == null ? defaultValue : value;
        }

    /**
     * Read a property with an application-supplied fallback.
     * <p>
     * The fallback is returned when the decoded value is null, including
     * when the property is absent or excluded by a versioned reader.
     *
     * @param iProp         the property index
     * @param defaultValue  the fallback value
     *
     * @return the decoded value or the fallback as described above
     *
     * @throws IOException if an I/O error occurs
     * @since 26.10
     */
    default RawQuad readRawQuad(int iProp, RawQuad defaultValue) throws IOException
        {
        RawQuad value = readRawQuad(iProp);
        return value == null ? defaultValue : value;
        }

    /**
     * Read a property with an application-supplied fallback.
     * <p>
     * The fallback is returned when the decoded value is null, including
     * when the property is absent or excluded by a versioned reader.
     *
     * @param iProp         the property index
     * @param defaultValue  the fallback value
     *
     * @return the decoded value or the fallback as described above
     *
     * @throws IOException if an I/O error occurs
     * @since 26.10
     */
    default BigDecimal readBigDecimal(int iProp, BigDecimal defaultValue) throws IOException
        {
        BigDecimal value = readBigDecimal(iProp);
        return value == null ? defaultValue : value;
        }

    /**
     * Read a property with an application-supplied fallback.
     * <p>
     * The fallback is returned when the decoded value is null, including
     * when the property is absent or excluded by a versioned reader.
     *
     * @param iProp         the property index
     * @param defaultValue  the fallback value
     *
     * @return the decoded value or the fallback as described above
     *
     * @throws IOException if an I/O error occurs
     * @since 26.10
     */
    default Binary readBinary(int iProp, Binary defaultValue) throws IOException
        {
        Binary value = readBinary(iProp);
        return value == null ? defaultValue : value;
        }

    /**
     * Read a property with an application-supplied fallback.
     * <p>
     * The fallback is returned when the decoded value is null, including
     * when the property is absent or excluded by a versioned reader.
     *
     * @param iProp         the property index
     * @param defaultValue  the fallback value
     *
     * @return the decoded value or the fallback as described above
     *
     * @throws IOException if an I/O error occurs
     * @since 26.10
     */
    default String readString(int iProp, String defaultValue) throws IOException
        {
        String value = readString(iProp);
        return value == null ? defaultValue : value;
        }

    /**
     * Read a property with an application-supplied fallback.
     * <p>
     * The fallback is returned when the decoded value is null, including
     * when the property is absent or excluded by a versioned reader.
     *
     * @param iProp         the property index
     * @param defaultValue  the fallback value
     *
     * @return the decoded value or the fallback as described above
     *
     * @throws IOException if an I/O error occurs
     * @since 26.10
     */
    default Date readDate(int iProp, Date defaultValue) throws IOException
        {
        Date value = readDate(iProp);
        return value == null ? defaultValue : value;
        }

    /**
     * Read a property with an application-supplied fallback.
     * <p>
     * The fallback is returned when the decoded value is null, including
     * when the property is absent or excluded by a versioned reader.
     *
     * @param iProp         the property index
     * @param defaultValue  the fallback value
     *
     * @return the decoded value or the fallback as described above
     *
     * @throws IOException if an I/O error occurs
     * @since 26.10
     */
    default LocalDate readLocalDate(int iProp, LocalDate defaultValue) throws IOException
        {
        LocalDate value = readLocalDate(iProp);
        return value == null ? defaultValue : value;
        }

    /**
     * Read a property with an application-supplied fallback.
     * <p>
     * The fallback is returned when the decoded value is null, including
     * when the property is absent or excluded by a versioned reader.
     *
     * @param iProp         the property index
     * @param defaultValue  the fallback value
     *
     * @return the decoded value or the fallback as described above
     *
     * @throws IOException if an I/O error occurs
     * @since 26.10
     */
    default LocalDateTime readLocalDateTime(int iProp, LocalDateTime defaultValue) throws IOException
        {
        LocalDateTime value = readLocalDateTime(iProp);
        return value == null ? defaultValue : value;
        }

    /**
     * Read a property with an application-supplied fallback.
     * <p>
     * The fallback is returned when the decoded value is null, including
     * when the property is absent or excluded by a versioned reader.
     *
     * @param iProp         the property index
     * @param defaultValue  the fallback value
     *
     * @return the decoded value or the fallback as described above
     *
     * @throws IOException if an I/O error occurs
     * @since 26.10
     */
    default LocalTime readLocalTime(int iProp, LocalTime defaultValue) throws IOException
        {
        LocalTime value = readLocalTime(iProp);
        return value == null ? defaultValue : value;
        }

    /**
     * Read a property with an application-supplied fallback.
     * <p>
     * The fallback is returned when the decoded value is null, including
     * when the property is absent or excluded by a versioned reader.
     *
     * @param iProp         the property index
     * @param defaultValue  the fallback value
     *
     * @return the decoded value or the fallback as described above
     *
     * @throws IOException if an I/O error occurs
     * @since 26.10
     */
    default OffsetDateTime readOffsetDateTime(int iProp, OffsetDateTime defaultValue) throws IOException
        {
        OffsetDateTime value = readOffsetDateTime(iProp);
        return value == null ? defaultValue : value;
        }

    /**
     * Read a property with an application-supplied fallback.
     * <p>
     * The fallback is returned when the decoded value is null, including
     * when the property is absent or excluded by a versioned reader.
     *
     * @param iProp         the property index
     * @param defaultValue  the fallback value
     *
     * @return the decoded value or the fallback as described above
     *
     * @throws IOException if an I/O error occurs
     * @since 26.10
     */
    default OffsetTime readOffsetTime(int iProp, OffsetTime defaultValue) throws IOException
        {
        OffsetTime value = readOffsetTime(iProp);
        return value == null ? defaultValue : value;
        }

    /**
     * Read a property with an application-supplied fallback.
     * <p>
     * The fallback is returned when the decoded value is null, including
     * when the property is absent or excluded by a versioned reader.
     *
     * @param iProp         the property index
     * @param defaultValue  the fallback value
     *
     * @return the decoded value or the fallback as described above
     *
     * @throws IOException if an I/O error occurs
     * @since 26.10
     */
    default RawDate readRawDate(int iProp, RawDate defaultValue) throws IOException
        {
        RawDate value = readRawDate(iProp);
        return value == null ? defaultValue : value;
        }

    /**
     * Read a property with an application-supplied fallback.
     * <p>
     * The fallback is returned when the decoded value is null, including
     * when the property is absent or excluded by a versioned reader.
     *
     * @param iProp         the property index
     * @param defaultValue  the fallback value
     *
     * @return the decoded value or the fallback as described above
     *
     * @throws IOException if an I/O error occurs
     * @since 26.10
     */
    default RawTime readRawTime(int iProp, RawTime defaultValue) throws IOException
        {
        RawTime value = readRawTime(iProp);
        return value == null ? defaultValue : value;
        }

    /**
     * Read a property with an application-supplied fallback.
     * <p>
     * The fallback is returned when the decoded value is null, including
     * when the property is absent or excluded by a versioned reader.
     *
     * @param iProp         the property index
     * @param defaultValue  the fallback value
     *
     * @return the decoded value or the fallback as described above
     *
     * @throws IOException if an I/O error occurs
     * @since 26.10
     */
    default RawDateTime readRawDateTime(int iProp, RawDateTime defaultValue) throws IOException
        {
        RawDateTime value = readRawDateTime(iProp);
        return value == null ? defaultValue : value;
        }

    /**
     * Read a property with an application-supplied fallback.
     * <p>
     * The fallback is returned when the decoded value is null, including
     * when the property is absent or excluded by a versioned reader.
     *
     * @param iProp         the property index
     * @param defaultValue  the fallback value
     *
     * @return the decoded value or the fallback as described above
     *
     * @throws IOException if an I/O error occurs
     * @since 26.10
     */
    default RawYearMonthInterval readRawYearMonthInterval(int iProp, RawYearMonthInterval defaultValue) throws IOException
        {
        RawYearMonthInterval value = readRawYearMonthInterval(iProp);
        return value == null ? defaultValue : value;
        }

    /**
     * Read a property with an application-supplied fallback.
     * <p>
     * The fallback is returned when the decoded value is null, including
     * when the property is absent or excluded by a versioned reader.
     *
     * @param iProp         the property index
     * @param defaultValue  the fallback value
     *
     * @return the decoded value or the fallback as described above
     *
     * @throws IOException if an I/O error occurs
     * @since 26.10
     */
    default RawTimeInterval readRawTimeInterval(int iProp, RawTimeInterval defaultValue) throws IOException
        {
        RawTimeInterval value = readRawTimeInterval(iProp);
        return value == null ? defaultValue : value;
        }

    /**
     * Read a property with an application-supplied fallback.
     * <p>
     * The fallback is returned when the decoded value is null, including
     * when the property is absent or excluded by a versioned reader.
     *
     * @param iProp         the property index
     * @param defaultValue  the fallback value
     *
     * @return the decoded value or the fallback as described above
     *
     * @throws IOException if an I/O error occurs
     * @since 26.10
     */
    default RawDayTimeInterval readRawDayTimeInterval(int iProp, RawDayTimeInterval defaultValue) throws IOException
        {
        RawDayTimeInterval value = readRawDayTimeInterval(iProp);
        return value == null ? defaultValue : value;
        }

    /**
     * Read an object, returning the fallback when the result is null.
     *
     * @param <T>           the value type
     * @param iProp         the property index
     * @param defaultValue  the fallback value
     * @return the decoded value, or the fallback for an absent or null value
     * @throws IOException if an I/O error occurs
     * @since 26.10
     */
    default <T> T readObject(int iProp, T defaultValue) throws IOException
        {
        T value = readObject(iProp);
        return value == null ? defaultValue : value;
        }

    /**
     * Read a zoned date-time with a fallback for an absent or null value.
     *
     * @param iProp         the property index
     * @param defaultValue  the fallback value
     * @return the decoded value or the fallback
     * @throws IOException if an I/O error occurs
     * @since 26.10
     */
    default ZonedDateTime readZonedDateTime(int iProp, ZonedDateTime defaultValue) throws IOException
        {
        ZonedDateTime value = readZonedDateTime(iProp);
        return value == null ? defaultValue : value;
        }

    /**
     * Read values into the supplied template with a separate fallback.
     * A versioned reader returns the fallback without modifying the template
     * when the property was introduced after the data version. Otherwise the
     * existing template read is used, with a fallback for a null result.
     *
     * @param iProp         the property index
     * @param ao            the existing read method's template or factory
     * @param defaultValue  the fallback value
     * @return the decoded values or the fallback
     * @throws IOException if an I/O error occurs
     * @since 26.10
     */
    @Deprecated
    default Object[] readObjectArray(int iProp, Object[] ao, Object[] defaultValue) throws IOException
        {
        Object[] value = readObjectArray(iProp, ao);
        return value == null ? defaultValue : value;
        }

    /**
     * Read values into the supplied template with a separate fallback.
     * A versioned reader returns the fallback without modifying the template
     * when the property was introduced after the data version. Otherwise the
     * existing template read is used, with a fallback for a null result.
     *
     * @param iProp         the property index
     * @param supplier      the existing read method's template or factory
     * @param defaultValue  the fallback value
     * @return the decoded values or the fallback
     * @throws IOException if an I/O error occurs
     * @since 26.10
     */
    default <T> T[] readArray(int iProp, IntFunction<T[]> supplier, T[] defaultValue) throws IOException
        {
        T[] value = readArray(iProp, supplier);
        return value == null ? defaultValue : value;
        }

    /**
     * Read values into the supplied template. Return the fallback for an
     * absent or null property, including a property excluded by version.
     * An encoded empty container uses the supplied template, or returns an
     * empty container when the template is null.
     *
     * @implSpec Readers whose two-argument read returns the template for a
     *           null or absent property must override this method to distinguish
     *           those cases from an encoded empty container.
     *
     * @param iProp         the property index
     * @param array         the existing read method's template or factory
     * @param defaultValue  the fallback value
     * @return the decoded values or the fallback
     * @throws IOException if an I/O error occurs
     * @since 26.10
     */
    default <T> LongArray<T> readLongArray(int iProp, LongArray<T> array, LongArray<T> defaultValue) throws IOException
        {
        LongArray<T> value = readLongArray(iProp, array);
        return value == null ? defaultValue : value;
        }

    /**
     * Read values into the supplied template. Return the fallback for an
     * absent or null property, including a property excluded by version.
     * An encoded empty collection uses the supplied template. When the template
     * is null, the reader chooses the collection implementation.
     *
     * @implSpec Readers whose two-argument read returns the template for a
     *           null or absent property must override this method to distinguish
     *           those cases from an encoded empty container.
     *
     * @param iProp         the property index
     * @param coll          the existing read method's template or factory
     * @param defaultValue  the fallback value
     * @return the decoded values or the fallback
     * @throws IOException if an I/O error occurs
     * @since 26.10
     */
    default <T> Collection<T> readCollection(int iProp, Collection<T> coll, Collection<T> defaultValue) throws IOException
        {
        Collection<T> value = readCollection(iProp, coll);
        return value == null ? defaultValue : value;
        }

    /**
     * Read values into the supplied template. Return the fallback for an
     * absent or null property, including a property excluded by version.
     * An encoded empty map uses the supplied template. When the template
     * is null, the reader chooses the map implementation.
     *
     * @implSpec Readers whose two-argument read returns the template for a
     *           null or absent property must override this method to distinguish
     *           those cases from an encoded empty container.
     *
     * @param iProp         the property index
     * @param map           the existing read method's template or factory
     * @param defaultValue  the fallback value
     * @return the decoded values or the fallback
     * @throws IOException if an I/O error occurs
     * @since 26.10
     */
    default <K, V> Map<K, V> readMap(int iProp, Map<K, V> map, Map<K, V> defaultValue) throws IOException
        {
        Map<K, V> value = readMap(iProp, map);
        return value == null ? defaultValue : value;
        }

    // ----- POF user type support ------------------------------------------

    /**
    * Return the PofContext object used by this PofReader to deserialize user
    * types from a POF stream.
    *
    * @return the PofContext object that contains user type meta-data
    */
    public PofContext getPofContext();

    /**
    * Configure the PofContext object used by this PofReader to deserialize
    * user types from a POF stream.
    * <p>
    * Note: this is an advanced method that should be used with care. For
    * example, if this method is being used to switch to another PofContext
    * mid-POF stream, it is important to eventually restore the original
    * PofContext. For example:
    * <pre>
    * PofContext ctxOrig = reader.getPofContext();
    * try
    *     {
    *     // switch to another PofContext
    *     PofContext ctxNew = ...;
    *     reader.setContext(ctxNew);
    *
    *     // read POF data using the reader
    *     }
    * finally
    *     {
    *     // restore the original PofContext
    *     reader.setPofContext(ctxOrig);
    *     }
    * </pre>
    *
    * @param ctx  the new PofContext; must not be null
    */
    public void setPofContext(PofContext ctx);

    /**
    * Determine the user type that is currently being parsed.
    *
    * @return the user type information, or -1 if the PofReader is not
    *         currently parsing a user type
    */
    public int getUserTypeId();

    /**
    * Determine the version identifier of the user type that is currently
    * being parsed.
    *
    * @return  the integer version ID read from the POF stream; always
    *          non-negative
    *
    * @throws IllegalStateException  if no user type is being parsed
    */
    public int getVersionId();

    /**
    * Register an identity for a newly created user type instance.
    * <p>
    * If identity/reference types are enabled, an identity is used to
    * uniquely identify a user type instance within a POF stream. The
    * identity immediately proceeds the instance value in the POF stream and
    * can be used later in the stream to reference the instance.
    * <p>
    * PofSerializer implementations must call this method with the user
    * type instance instantiated during deserialization prior to reading any
    * properties of the instance which are user type instances themselves.
    *
    * @param o  the object to register the identity for
    *
    * @see PofSerializer#deserialize(PofReader)
    *
    * @since Coherence 3.7.1
    */
    public void registerIdentity(Object o);

    /**
    * Obtain a PofReader that can be used to read a set of properties from a
    * single property of the current user type. The returned PofReader is
    * only valid from the time that it is returned until the next call is
    * made to this PofReader.
    *
    * @param iProp  the property index to read from
    *
    * @return a PofReader that reads its contents from  a single property of
    *         this PofReader
    *
    * @throws IllegalStateException  if the POF stream has already
    *         advanced past the desired property or if no user
    *         type is being parsed.
    * @throws IOException  if an I/O error occurs
    *
    * @since Coherence 3.6
    */
    public PofReader createNestedPofReader(int iProp)
            throws IOException;

    /**
    * Read all remaining indexed properties of the current user type from the
    * POF stream. As part of reading in a user type, this method must be
    * called by the PofSerializer that is reading the user type, or the read
    * position within the POF stream will be corrupted.
    * <p>
    * Subsequent calls to the various <tt>readXYZ</tt> methods of this
    * interface will fail after this method is called.
    *
    * @return a Binary object containing zero or more indexed properties in
    *         binary POF encoded form
    *
    * @throws IllegalStateException  if no user type is being parsed
    * @throws IOException  if an I/O error occurs
    */
    public Binary readRemainder()
            throws IOException;
    }
