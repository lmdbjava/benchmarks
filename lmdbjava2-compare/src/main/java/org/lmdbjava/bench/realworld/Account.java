/*
 * Copyright © 2016-2026 The LmdbJava Open Source Project
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package org.lmdbjava.bench.realworld;

import static java.lang.foreign.ValueLayout.JAVA_BYTE;
import static java.lang.foreign.ValueLayout.JAVA_DOUBLE_UNALIGNED;
import static java.lang.foreign.ValueLayout.JAVA_INT_UNALIGNED;
import static java.lang.foreign.ValueLayout.JAVA_LONG_UNALIGNED;
import static java.lang.foreign.ValueLayout.JAVA_SHORT_UNALIGNED;
import static java.nio.ByteOrder.BIG_ENDIAN;
import static java.nio.charset.StandardCharsets.UTF_8;

import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;
import java.nio.ByteBuffer;
import org.agrona.MutableDirectBuffer;
import org.lmdbjava2.Reserved;

/**
 * The record every workload stores: an account, encoded big-endian as below and read back by
 * decoding two or three fields, never the whole record.
 *
 * <pre>
 * offset size field
 *      0    8 id         long
 *      8    4 count      int
 *     12    8 amount     double
 *     20    8 timestamp  long
 *     28    2 status     short (0 = closed)
 *     30    2 name size  short, bytes of UTF-8
 *     32    n name       UTF-8, up to 80 bytes, so values are 70 to 112 bytes (93 on average)
 * </pre>
 *
 * <p>This class holds the layout and one encoder per buffer type, so every style writes the same
 * bytes. The name is encoded with {@link String#getBytes}, as most code does, in every style.
 *
 * @param id account id, also the long key
 * @param count a counter, summed by the scans
 * @param amount a balance
 * @param timestamp last change, epoch milliseconds
 * @param status 0 for a closed account
 * @param name holder's name
 */
public record Account(
    long id, int count, double amount, long timestamp, short status, String name) {

  static final int ID = 0;
  static final int COUNT = 8;
  static final int AMOUNT = 12;
  static final int TIMESTAMP = 20;
  static final int STATUS = 28;
  static final int NAME_SIZE = 30;
  static final int NAME = 32;

  /** Largest encoded record. */
  static final int MAX_SIZE = NAME + 80;

  /** What a lookup adds to its result for a key that is not found. */
  static final long MISS = -1;

  /** The value layouts of the encoding, for {@link MemorySegment}s and lmdbjava2 entries. */
  static final ValueLayout.OfShort BE_SHORT = JAVA_SHORT_UNALIGNED.withOrder(BIG_ENDIAN);

  static final ValueLayout.OfInt BE_INT = JAVA_INT_UNALIGNED.withOrder(BIG_ENDIAN);
  static final ValueLayout.OfLong BE_LONG = JAVA_LONG_UNALIGNED.withOrder(BIG_ENDIAN);
  static final ValueLayout.OfDouble BE_DOUBLE = JAVA_DOUBLE_UNALIGNED.withOrder(BIG_ENDIAN);

  /**
   * What a lookup returns for one account it found: a digest of the three fields it reads.
   *
   * @param count the count field
   * @param amount the amount field
   * @param status the status field
   * @return the digest
   */
  static long digest(final int count, final double amount, final short status) {
    return 31L * count + status + Double.doubleToRawLongBits(amount);
  }

  /**
   * Returns the encoded size.
   *
   * @param nameBytes the name's UTF-8 bytes
   * @return the size in bytes
   */
  static int size(final byte[] nameBytes) {
    return NAME + nameBytes.length;
  }

  /**
   * Encodes this account into a byte array, the reference the checks compare databases with.
   *
   * @return the encoded bytes
   */
  byte[] encode() {
    final byte[] n = name.getBytes(UTF_8);
    final ByteBuffer b = ByteBuffer.allocate(size(n));
    encode(b, n);
    return b.array();
  }

  /**
   * Writes this account at the start of a buffer with absolute puts, and sets the buffer's limit to
   * the encoded size.
   *
   * @param b buffer, big-endian, with room for {@link #MAX_SIZE} bytes
   * @param nameBytes the name's UTF-8 bytes
   */
  void encode(final ByteBuffer b, final byte[] nameBytes) {
    b.putLong(ID, id)
        .putInt(COUNT, count)
        .putDouble(AMOUNT, amount)
        .putLong(TIMESTAMP, timestamp)
        .putShort(STATUS, status)
        .putShort(NAME_SIZE, (short) nameBytes.length)
        .put(NAME, nameBytes)
        .limit(size(nameBytes));
  }

  /**
   * Writes this account at the start of an Agrona buffer.
   *
   * @param b buffer
   * @param nameBytes the name's UTF-8 bytes
   */
  void encode(final MutableDirectBuffer b, final byte[] nameBytes) {
    b.putLong(ID, id, BIG_ENDIAN);
    b.putInt(COUNT, count, BIG_ENDIAN);
    b.putDouble(AMOUNT, amount, BIG_ENDIAN);
    b.putLong(TIMESTAMP, timestamp, BIG_ENDIAN);
    b.putShort(STATUS, status, BIG_ENDIAN);
    b.putShort(NAME_SIZE, (short) nameBytes.length, BIG_ENDIAN);
    b.putBytes(NAME, nameBytes);
  }

  /**
   * Writes this account at the start of a segment.
   *
   * @param s segment with room for the encoded size
   * @param nameBytes the name's UTF-8 bytes
   */
  void encode(final MemorySegment s, final byte[] nameBytes) {
    s.set(BE_LONG, ID, id);
    s.set(BE_INT, COUNT, count);
    s.set(BE_DOUBLE, AMOUNT, amount);
    s.set(BE_LONG, TIMESTAMP, timestamp);
    s.set(BE_SHORT, STATUS, status);
    s.set(BE_SHORT, NAME_SIZE, (short) nameBytes.length);
    MemorySegment.copy(nameBytes, 0, s, JAVA_BYTE, NAME, nameBytes.length);
  }

  /**
   * Writes this account into space lmdbjava2 reserved for it.
   *
   * @param r reserved space of the encoded size
   * @param nameBytes the name's UTF-8 bytes
   */
  void encode(final Reserved r, final byte[] nameBytes) {
    r.set(BE_LONG, ID, id)
        .set(BE_INT, COUNT, count)
        .set(BE_DOUBLE, AMOUNT, amount)
        .set(BE_LONG, TIMESTAMP, timestamp)
        .set(BE_SHORT, STATUS, status)
        .set(BE_SHORT, NAME_SIZE, (short) nameBytes.length)
        .copyFrom(nameBytes, 0, NAME, nameBytes.length);
  }
}
