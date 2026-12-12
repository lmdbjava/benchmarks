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
package org.lmdbjava.bench.ffm;

import static java.lang.foreign.ValueLayout.ADDRESS;
import static java.lang.foreign.ValueLayout.JAVA_INT;
import static java.lang.foreign.ValueLayout.JAVA_INT_UNALIGNED;
import static java.lang.foreign.ValueLayout.JAVA_LONG;
import static java.nio.ByteOrder.BIG_ENDIAN;
import static java.util.concurrent.TimeUnit.NANOSECONDS;
import static java.util.concurrent.TimeUnit.SECONDS;

import java.io.IOException;
import java.lang.foreign.Arena;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.SplittableRandom;
import java.util.stream.Stream;
import org.lmdbjava.JnrOps;
import org.lmdbjava2.internal.Library;
import org.openjdk.jmh.annotations.Benchmark;
import org.openjdk.jmh.annotations.BenchmarkMode;
import org.openjdk.jmh.annotations.Fork;
import org.openjdk.jmh.annotations.Level;
import org.openjdk.jmh.annotations.Measurement;
import org.openjdk.jmh.annotations.Mode;
import org.openjdk.jmh.annotations.OutputTimeUnit;
import org.openjdk.jmh.annotations.Param;
import org.openjdk.jmh.annotations.Scope;
import org.openjdk.jmh.annotations.Setup;
import org.openjdk.jmh.annotations.State;
import org.openjdk.jmh.annotations.TearDown;
import org.openjdk.jmh.annotations.Warmup;

/**
 * Times single LMDB calls through lmdbjava's jnr-ffi bindings and through the lmdbjava2 Foreign
 * Function and Memory bindings, with and without the critical (no thread-state transition) handles.
 *
 * <p>Each binding opens its own environment with its own copy of the native library, so the two
 * LMDB copies never share an environment in one process. The map is small enough to stay in memory,
 * so reads never page-fault: that is the case critical calls are meant for.
 */
@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(NANOSECONDS)
@Warmup(iterations = 3, time = 2, timeUnit = SECONDS)
@Measurement(iterations = 5, time = 2, timeUnit = SECONDS)
@Fork(
    value = 2,
    jvmArgsAppend = {"--enable-native-access=ALL-UNNAMED", "-Xmx1g"})
@State(Scope.Thread)
public class Bindings {

  public static final int MDB_NOSUBDIR = 0x4000;
  public static final int MDB_RDONLY = 0x2_0000;
  public static final int MDB_NOTLS = 0x20_0000;
  public static final int MDB_FIRST = 0;
  public static final int MDB_NEXT = 8;
  public static final int MDB_NOTFOUND = -30_798;
  public static final int VALUE_BYTES = 100;
  static final int RANDOM_KEYS = 1 << 16;
  static final ValueLayout.OfInt BE_INT = JAVA_INT_UNALIGNED.withOrder(BIG_ENDIAN);

  /** <code>jnr</code>, <code>ffm</code> or <code>ffmCritical</code>. */
  @Param({"jnr", "ffm", "ffmCritical"})
  public String binding;

  @Param({"100000"})
  public int entries;

  private Ops ops;
  private Path dir;
  private int[] keys;
  private int next;

  /** One binding's view of an environment with a read transaction and a cursor open. */
  public interface Ops extends AutoCloseable {
    int get(int key);

    int cursorNext();

    int txnBeginAbort();

    int cmp(int a, int b);

    @Override
    void close();
  }

  @Setup(Level.Trial)
  public void setup() throws IOException {
    dir = Files.createTempDirectory("lmdbjava2-bindings-bench");
    final Path file = dir.resolve("data.mdb");
    ops =
        switch (binding) {
          case "jnr" -> new JnrOps(file, entries);
          case "ffm" -> new Ffm(file, entries, false);
          case "ffmCritical" -> new Ffm(file, entries, true);
          default -> throw new IllegalArgumentException(binding);
        };
    final SplittableRandom random = new SplittableRandom(42);
    keys = new int[RANDOM_KEYS];
    for (int i = 0; i < keys.length; i++) {
      keys[i] = random.nextInt(entries);
    }
  }

  @TearDown(Level.Trial)
  public void tearDown() throws IOException {
    ops.close();
    try (Stream<Path> files = Files.walk(dir)) {
      for (final Path p : files.sorted(Comparator.reverseOrder()).toList()) {
        Files.delete(p);
      }
    }
  }

  private int nextKey() {
    return keys[next++ & (RANDOM_KEYS - 1)];
  }

  /** <code>mdb_get</code> of a random present key. */
  @Benchmark
  public int get() {
    return ops.get(nextKey());
  }

  /** <code>mdb_cursor_get</code> with <code>MDB_NEXT</code>, wrapping to the first entry. */
  @Benchmark
  public int cursorNext() {
    return ops.cursorNext();
  }

  /** <code>mdb_txn_begin</code> of a read transaction then <code>mdb_txn_abort</code>. */
  @Benchmark
  public int txnBeginAbort() {
    return ops.txnBeginAbort();
  }

  /** <code>mdb_cmp</code> of two random keys. */
  @Benchmark
  public int cmp() {
    return ops.cmp(nextKey(), nextKey());
  }

  /**
   * Throws if an LMDB call failed.
   *
   * @param rc result code
   * @param call function name
   */
  public static void check(final int rc, final String call) {
    if (rc != 0) {
      throw new IllegalStateException(call + " returned " + rc);
    }
  }

  /** Through the lmdbjava2 FFM bindings, normal or critical handles for the reads. */
  static final class Ffm implements Ops {
    private final Arena arena = Arena.ofShared();
    private final boolean critical;
    private final MemorySegment slot = arena.allocate(8);
    private final MemorySegment keyBytes = arena.allocate(4);
    private final MemorySegment keyBBytes = arena.allocate(4);
    private final MemorySegment key = val(keyBytes);
    private final MemorySegment keyB = val(keyBBytes);
    private final MemorySegment data = arena.allocate(Library.MDB_VAL);
    private final MemorySegment cursorKey = arena.allocate(Library.MDB_VAL);
    private final long env;
    private final int dbi;
    private final long txn;
    private final long cursor;

    Ffm(final Path file, final int entries, final boolean critical) {
      this.critical = critical;
      check(Library.mdb_env_create(slot), "mdb_env_create");
      env = slot.get(JAVA_LONG, 0);
      check(Library.mdb_env_set_mapsize(env, 256L << 20), "mdb_env_set_mapsize");
      check(Library.mdb_env_set_maxreaders(env, 8), "mdb_env_set_maxreaders");
      final MemorySegment path = arena.allocateFrom(file.toString());
      check(Library.mdb_env_open(env, path, MDB_NOSUBDIR | MDB_NOTLS, 0664), "mdb_env_open");
      check(Library.mdb_txn_begin(env, 0, 0, slot), "mdb_txn_begin");
      final long write = slot.get(JAVA_LONG, 0);
      check(Library.mdb_dbi_open(write, MemorySegment.NULL, 0, slot), "mdb_dbi_open");
      dbi = slot.get(JAVA_INT, 0);
      final MemorySegment value = val(arena.allocate(VALUE_BYTES));
      for (int i = 0; i < entries; i++) {
        keyBytes.set(BE_INT, 0, i);
        check(Library.mdb_put(write, dbi, key, value, 0), "mdb_put");
      }
      check(Library.mdb_txn_commit(write), "mdb_txn_commit");
      check(Library.mdb_txn_begin(env, 0, MDB_RDONLY, slot), "mdb_txn_begin");
      txn = slot.get(JAVA_LONG, 0);
      check(Library.mdb_cursor_open(txn, dbi, slot), "mdb_cursor_open");
      cursor = slot.get(JAVA_LONG, 0);
    }

    private MemorySegment val(final MemorySegment bytes) {
      final MemorySegment val = arena.allocate(Library.MDB_VAL);
      val.set(JAVA_LONG, Library.MV_SIZE, bytes.byteSize());
      val.set(ADDRESS, Library.MV_DATA, bytes);
      return val;
    }

    @Override
    public int get(final int k) {
      keyBytes.set(BE_INT, 0, k);
      final int rc =
          critical
              ? Library.mdb_get_critical(txn, dbi, key, data)
              : Library.mdb_get(txn, dbi, key, data);
      return rc + (int) data.get(JAVA_LONG, Library.MV_SIZE);
    }

    @Override
    public int cursorNext() {
      int rc = cursorGet(MDB_NEXT);
      if (rc == MDB_NOTFOUND) {
        rc = cursorGet(MDB_FIRST);
      }
      return rc + (int) data.get(JAVA_LONG, Library.MV_SIZE);
    }

    private int cursorGet(final int op) {
      return critical
          ? Library.mdb_cursor_get_critical(cursor, cursorKey, data, op)
          : Library.mdb_cursor_get(cursor, cursorKey, data, op);
    }

    @Override
    public int txnBeginAbort() {
      // Blocking calls have no critical handle, so both FFM variants time the same call
      final int rc = Library.mdb_txn_begin(env, 0, MDB_RDONLY, slot);
      Library.mdb_txn_abort(slot.get(JAVA_LONG, 0));
      return rc;
    }

    @Override
    public int cmp(final int a, final int b) {
      keyBytes.set(BE_INT, 0, a);
      keyBBytes.set(BE_INT, 0, b);
      return critical
          ? Library.mdb_cmp_critical(txn, dbi, key, keyB)
          : Library.mdb_cmp(txn, dbi, key, keyB);
    }

    @Override
    public void close() {
      Library.mdb_cursor_close(cursor);
      Library.mdb_txn_abort(txn);
      Library.mdb_env_close(env);
      arena.close();
    }
  }
}
