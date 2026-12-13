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
package org.lmdbjava.bench.compare;

import static java.lang.Integer.BYTES;
import static java.lang.System.getProperty;
import static java.lang.System.out;
import static java.nio.charset.StandardCharsets.US_ASCII;
import static jnr.posix.POSIXFactory.getPOSIX;
import static org.openjdk.jmh.annotations.Scope.Benchmark;

import java.io.File;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.zip.CRC32;
import jnr.posix.FileStat;
import jnr.posix.POSIX;
import org.agrona.collections.IntHashSet;
import org.apache.commons.math3.random.BitsStreamGenerator;
import org.apache.commons.math3.random.MersenneTwister;
import org.openjdk.jmh.annotations.Param;
import org.openjdk.jmh.annotations.State;

/**
 * Common JMH {@link State} superclass of the standard suite, ported from the benchmarks repository's
 * <code>Common</code> and shared by the org.lmdbjava and org.lmdbjava2 sides, so both get the same
 * keys and values.
 *
 * <p>Differences from the original: the random generator is seeded, so the two sides (which run in
 * different forks) get the same keys; the scratch directory is under {@link #BENCH_ROOT} rather
 * than <code>java.io.tmpdir</code>; setup takes a plain id, so {@link Sanity} can run it outside
 * JMH.
 */
@State(Benchmark)
public class Common {

  /** System property naming the directory the databases are created under. */
  public static final String DIR_PROP = "lmdbjava.bench.dir";

  /** Seed of every generator, so both sides and every fork see the same data. */
  static final long SEED = 42;

  static final byte[] RND_MB = new byte[1_048_576];
  static final int STRING_KEY_LENGTH = 16;
  private static final POSIX POSIX = getPOSIX();
  private static final int S_BLKSIZE = 512; // from sys/stat.h
  static final File BENCH_ROOT;
  private static final File TMP_BENCH;

  File compact;

  CRC32 crc;

  /**
   * Keys are always an integer, however they are actually stored as integers (taking 4 bytes) or as
   * zero-padded 16 byte strings. Storing keys as integers offers a major performance gain.
   */
  @Param("true")
  boolean intKey;

  /** Determined during {@link #setup(String)} based on {@link #intKey} value. */
  int keySize;

  /** Keys in designated (random/sequential) order. */
  int[] keys;

  /** Number of entries to read/write to the database. */
  @Param("1000000")
  int num;

  /**
   * Whether the keys are to be inserted into the database in sequential order (and in the
   * "readKeys" case, read back in that order). For LMDB, sequential inserts use <code>MDB_APPEND
   * </code> and offer a major performance gain. If this field is false, the append flag will not be
   * used and the keys will instead be inserted (and read back via "readKeys") in a random order.
   */
  @Param("true")
  boolean sequential;

  File tmp;

  /**
   * Whether the values contain random bytes or are simply the same as the key. If true, the random
   * bytes are obtained sequentially from a 1 MB random byte buffer.
   */
  @Param("false")
  boolean valRandom;

  /** Number of bytes in each value. */
  @Param("100")
  int valSize;

  static {
    // Both org.lmdbjava and org.lmdbjava2 read this property once, when their Env class loads
    System.setProperty("lmdbjava.disable.checks", "true");
    new MersenneTwister(SEED).nextBytes(RND_MB);
    BENCH_ROOT = benchRoot();
    TMP_BENCH = new File(BENCH_ROOT, "lmdbjava-benchmark-scratch");
  }

  /**
   * Returns the directory databases go under: {@value #DIR_PROP}, or <code>target/db</code> under
   * the working directory.
   *
   * @return the directory
   */
  static File benchRoot() {
    final String dir = getProperty(DIR_PROP);
    return dir != null ? new File(dir) : new File(getProperty("user.dir"), "target/db");
  }

  /** Fails unless both libraries run with their checks disabled, as the original suite does. */
  static void requireChecksDisabled() {
    if (org.lmdbjava.Env.SHOULD_CHECK || org.lmdbjava2.Env.SHOULD_CHECK) {
      throw new IllegalStateException(
          "Run with -Dlmdbjava.disable.checks=true: org.lmdbjava checks "
              + org.lmdbjava.Env.SHOULD_CHECK
              + ", org.lmdbjava2 checks "
              + org.lmdbjava2.Env.SHOULD_CHECK);
    }
  }

  public void setup(final String id) {
    requireChecksDisabled();
    keySize = intKey ? BYTES : STRING_KEY_LENGTH;
    crc = new CRC32();
    keys = keys(num, sequential);
    rmdir(TMP_BENCH);
    tmp = create(id, "");
    compact = create(id, "-compacted");
  }

  /**
   * Generates the keys the original suite does, from a seeded generator.
   *
   * @param num number of keys
   * @param sequential 0 to num - 1 in order, or distinct non-negative random ints
   * @return the keys
   */
  static int[] keys(final int num, final boolean sequential) {
    final BitsStreamGenerator rnd = new MersenneTwister(SEED);
    final IntHashSet set = new IntHashSet(num);
    final int[] keys = new int[num];
    for (int i = 0; i < num; i++) {
      if (sequential) {
        keys[i] = i;
      } else {
        while (true) {
          int candidateKey = rnd.nextInt();
          if (candidateKey < 0) {
            candidateKey *= -1;
          }
          if (!set.contains(candidateKey)) {
            set.add(candidateKey);
            keys[i] = candidateKey;
            break;
          }
        }
      }
    }
    return keys;
  }

  public void reportSpaceBeforeClose() {
    if (tmp.getName().contains(".readKey-")) {
      reportSpaceUsed(tmp, "before-close");
    }
  }

  public void teardown() {
    // we only output for key, as all impls offer it and it should be fixed
    if (tmp.getName().contains(".readKey-")) {
      reportSpaceUsed(tmp, "after-close");
    }
    rmdir(TMP_BENCH);
  }

  protected void reportSpaceUsed(final File dir, final String desc) {
    final File[] files = dir.listFiles();
    if (files == null) {
      return;
    }
    long bytes = 0;
    for (final File f : files) {
      if (f.isDirectory()) {
        throw new UnsupportedOperationException("impl created directory");
      }
      final FileStat stat = POSIX.stat(f.getAbsolutePath());
      bytes += stat.blocks() * S_BLKSIZE;
    }
    out.println("\nBytes\t" + desc + "\t" + bytes + "\t" + dir.getName());
  }

  final String padKey(final int key) {
    final String skey = Integer.toString(key);
    return "0000000000000000".substring(0, 16 - skey.length()) + skey;
  }

  /**
   * Returns the count and checksum the database must hold once the suite's write has run, computed
   * from the generated data alone: the CRC32 of every key's then value's bytes in key order.
   *
   * @return the expected {@link Check}
   */
  Check expected() {
    final int[] written = keys;
    final byte[][] keyBytes = new byte[num][];
    for (int i = 0; i < num; i++) {
      keyBytes[i] = keyBytes(written[i]);
    }
    // LMDB orders MDB_INTEGERKEY keys numerically and others as unsigned bytes
    final Integer[] order = new Integer[num];
    for (int i = 0; i < num; i++) {
      order[i] = i;
    }
    if (intKey) {
      java.util.Arrays.sort(order, (a, b) -> Integer.compareUnsigned(written[a], written[b]));
    } else {
      java.util.Arrays.sort(order, (a, b) -> java.util.Arrays.compareUnsigned(keyBytes[a], keyBytes[b]));
    }
    // Values depend on the order the keys were written in
    final byte[][] valBytes = new byte[num][];
    final int rndByteMax = RND_MB.length - valSize;
    int rndByteOffset = 0;
    for (int i = 0; i < num; i++) {
      final byte[] v = new byte[valSize];
      if (valRandom) {
        System.arraycopy(RND_MB, rndByteOffset, v, 0, valSize);
        rndByteOffset += valSize;
        if (rndByteOffset >= rndByteMax) {
          rndByteOffset = 0;
        }
      } else {
        ByteBuffer.wrap(v).putInt(written[i]);
      }
      valBytes[i] = v;
    }
    final CRC32 c = new CRC32();
    for (final Integer i : order) {
      c.update(keyBytes[i]);
      c.update(valBytes[i]);
    }
    return new Check(num, c.getValue());
  }

  /**
   * Returns the check the CursorIterable suite's database must pass: keys and values 1 to num as
   * 4-byte big-endian ints, as that suite writes them, in LMDB's order.
   *
   * @return the expected {@link Check}
   */
  Check expectedCursorIterable() {
    final byte[][] kv = new byte[num][];
    for (int i = 0; i < num; i++) {
      kv[i] = ByteBuffer.allocate(BYTES).putInt(i + 1).array();
    }
    if (intKey) {
      // MDB_INTEGERKEY reads each key as a native (little-endian) unsigned int
      java.util.Arrays.sort(
          kv,
          (a, b) ->
              Integer.compareUnsigned(
                  ByteBuffer.wrap(a).order(ByteOrder.LITTLE_ENDIAN).getInt(),
                  ByteBuffer.wrap(b).order(ByteOrder.LITTLE_ENDIAN).getInt()));
    } else {
      java.util.Arrays.sort(kv, java.util.Arrays::compareUnsigned);
    }
    final CRC32 c = new CRC32();
    for (final byte[] k : kv) {
      c.update(k);
      c.update(k);
    }
    return new Check(num, c.getValue());
  }

  private byte[] keyBytes(final int key) {
    if (intKey) {
      return ByteBuffer.allocate(BYTES).order(ByteOrder.LITTLE_ENDIAN).putInt(key).array();
    }
    return padKey(key).getBytes(US_ASCII);
  }

  private File create(final String id, final String suffix) {
    final File f = new File(TMP_BENCH, id + suffix);
    if (!f.mkdirs()) {
      throw new IllegalStateException("Cannot mkdir " + f);
    }
    return f;
  }

  static void rmdir(final File file) {
    if (!file.exists()) {
      return;
    }
    if (file.isDirectory()) {
      final File[] files = file.listFiles();
      if (files == null) {
        return;
      }
      for (final File f : files) {
        rmdir(f);
      }
    }
    if (!file.delete()) {
      throw new IllegalStateException("Cannot delete " + file);
    }
  }

  /**
   * A database's entry count and CRC32 of its keys and values in order, to check that both sides
   * see the same entries.
   *
   * @param count entries
   * @param crc CRC32 of each key's then value's bytes, in cursor order
   */
  record Check(long count, long crc) {

    /** Throws unless this matches the expected check. */
    void require(final Check expected, final String what) {
      if (!equals(expected)) {
        throw new IllegalStateException(what + ": found " + this + ", expected " + expected);
      }
    }
  }
}
