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
package org.lmdbjava.bench;

import static java.util.concurrent.TimeUnit.NANOSECONDS;
import static org.lmdbjava.DbiFlags.MDB_CREATE;
import static org.lmdbjava.DbiFlags.MDB_DUPSORT;
import static org.lmdbjava.EnvFlags.MDB_NOSYNC;
import static org.lmdbjava.GetOp.MDB_SET_KEY;
import static org.openjdk.jmh.annotations.Level.Trial;
import static org.openjdk.jmh.annotations.Mode.AverageTime;
import static org.openjdk.jmh.annotations.Scope.Benchmark;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.Iterator;
import java.util.SplittableRandom;
import java.util.stream.Stream;
import org.lmdbjava.Cursor;
import org.lmdbjava.CursorIterable;
import org.lmdbjava.Dbi;
import org.lmdbjava.DbiBuilder;
import org.lmdbjava.Env;
import org.lmdbjava.KeyRange;
import org.lmdbjava.Txn;
import org.openjdk.jmh.annotations.Benchmark;
import org.openjdk.jmh.annotations.BenchmarkMode;
import org.openjdk.jmh.annotations.Fork;
import org.openjdk.jmh.annotations.Measurement;
import org.openjdk.jmh.annotations.OperationsPerInvocation;
import org.openjdk.jmh.annotations.OutputTimeUnit;
import org.openjdk.jmh.annotations.Param;
import org.openjdk.jmh.annotations.Setup;
import org.openjdk.jmh.annotations.State;
import org.openjdk.jmh.annotations.TearDown;
import org.openjdk.jmh.annotations.Warmup;
import org.openjdk.jmh.infra.Blackhole;

/**
 * Paths {@link LmdbJavaOps} does not cover: bounded ranges with the Java and the native (mdb_cmp)
 * comparator, DUPSORT positioning and {@code Cursor.count()}, and call sites that have seen several
 * proxies (megamorphic profiles), as in an application that uses more than one buffer type.
 *
 * <p>Like {@link LmdbJavaOps} this leaves {@code lmdbjava.disable.checks} to the command line.
 * Keys are 4-byte big-endian ints and values {@link LmdbJavaOps#VAL_SIZE} bytes unless noted.
 */
@BenchmarkMode(AverageTime)
@OutputTimeUnit(NANOSECONDS)
@Fork(3)
@Warmup(iterations = 5, time = 1)
@Measurement(iterations = 5, time = 1)
@SuppressWarnings({"rawtypes", "unchecked"})
public class LmdbJavaOpsMore {

  static final int NUM = LmdbJavaOps.NUM;
  static final int RANGE = 1_000;
  static final int DUP_KEYS = 1_000;
  private static final int ORDER_MASK = (1 << 16) - 1;
  private static final String[] PROXIES = {"ByteBuffer", "DirectBuffer", "byte[]", "ByteBuf"};

  /** An environment in a temporary directory, with helpers shared by the states below. */
  static final class Store {
    final LmdbJavaOps.Kind kind;
    final Path dir;
    final Env env;

    Store(final String proxy) throws IOException {
      kind = LmdbJavaOps.Kind.of(proxy);
      dir = Files.createTempDirectory("lmdbjava-ops-more");
      env =
          Env.create(kind.proxy())
              .setMapSize(1L << 30)
              .setMaxDbs(1)
              .setEnvFlags(MDB_NOSYNC)
              .open(dir);
    }

    /** Opens "db" with the default (Java) or the native (mdb_cmp) comparator. */
    Dbi dbi(final boolean nativeComparator, final boolean dupsort) {
      final DbiBuilder.Stage2 named = env.createDbi().setDbName("db");
      final DbiBuilder.Stage3 withComparator =
          nativeComparator ? named.withNativeComparator() : named.withDefaultComparator();
      return (dupsort
              ? withComparator.setDbiFlags(MDB_CREATE, MDB_DUPSORT)
              : withComparator.setDbiFlags(MDB_CREATE))
          .open();
    }

    /** Writes keys 0 to {@code count} - 1 with full-size values. */
    void fill(final Dbi db, final int count) {
      final Object k = kind.allocate(Integer.BYTES);
      final Object v = kind.allocate(LmdbJavaOps.VAL_SIZE);
      try (Txn txn = env.txnWrite()) {
        for (int i = 0; i < count; i++) {
          db.put(txn, kind.putInt(k, i), LmdbJavaOps.Base.fullValue(kind.putInt(v, i)));
        }
        txn.commit();
      }
    }

    void close() throws IOException {
      env.close();
      try (Stream<Path> files = Files.walk(dir)) {
        files.sorted(Comparator.reverseOrder()).forEach(LmdbJavaOpsMore::delete);
      }
    }
  }

  /** A fixed pseudo-random sequence of ints in [0, bound). */
  static int[] order(final int bound) {
    final SplittableRandom random = new SplittableRandom(42);
    final int[] order = new int[ORDER_MASK + 1];
    for (int i = 0; i < order.length; i++) {
      order[i] = random.nextInt(bound);
    }
    return order;
  }

  // ---- Bounded ranges: Java comparator vs native mdb_cmp ----

  /** {@link #NUM} entries and a read transaction; ranges of {@link #RANGE} entries. */
  @State(Benchmark)
  public static class Ranges {
    @Param({"ByteBuffer", "DirectBuffer", "byte[]", "ByteBuf"})
    String proxy;

    @Param({"java", "native"})
    String comparator;

    Store store;
    Dbi db;
    Txn txn;
    Object start;
    Object stop;
    int[] order;
    int next;

    @Setup(Trial)
    public void setup() throws IOException {
      store = new Store(proxy);
      db = store.dbi("native".equals(comparator), false);
      store.fill(db, NUM);
      start = store.kind.allocate(Integer.BYTES);
      stop = store.kind.allocate(Integer.BYTES);
      order = order(NUM - RANGE);
      txn = store.env.txnRead();
    }

    KeyRange nextClosed() {
      final int s = order[next++ & ORDER_MASK];
      return KeyRange.closed(store.kind.putInt(start, s), store.kind.putInt(stop, s + RANGE - 1));
    }

    @TearDown(Trial)
    public void teardown() throws IOException {
      txn.close();
      store.close();
    }
  }

  /**
   * A closed range of {@link #RANGE} entries, reported per entry. Each entry is compared with the
   * stop key, by the Java comparator or by a JNI call to mdb_cmp. Iterator setup (~275 ns) adds
   * about 0.3 ns per entry.
   */
  @Benchmark
  @OperationsPerInvocation(RANGE)
  public void rangeClosed(final Ranges r, final Blackhole bh) {
    try (CursorIterable<?> it = r.db.iterate(r.txn, r.nextClosed())) {
      for (final CursorIterable.KeyVal<?> kv : it) {
        bh.consume(kv.val());
      }
    }
  }

  // ---- DUPSORT: positioning past duplicates, and count() ----

  /**
   * A DUPSORT database of {@link #DUP_KEYS} keys, each with {@code dups} 4-byte values, a read
   * transaction, and a cursor positioned on a middle key.
   */
  @State(Benchmark)
  public static class Dups {
    @Param({"ByteBuffer", "DirectBuffer", "byte[]", "ByteBuf"})
    String proxy;

    @Param({"1", "64", "1024"})
    int dups;

    Store store;
    Dbi db;
    Txn txn;
    Cursor cursor;
    Object key;
    int[] order;
    int next;

    @Setup(Trial)
    public void setup() throws IOException {
      store = new Store(proxy);
      db = store.dbi(false, true);
      final Object k = store.kind.allocate(Integer.BYTES);
      final Object v = store.kind.allocate(Integer.BYTES);
      try (Txn w = store.env.txnWrite()) {
        for (int i = 0; i < DUP_KEYS; i++) {
          for (int j = 0; j < dups; j++) {
            db.put(w, store.kind.putInt(k, i), store.kind.putInt(v, j));
          }
        }
        w.commit();
      }
      key = store.kind.allocate(Integer.BYTES);
      order = order(DUP_KEYS - 1);
      txn = store.env.txnRead();
      cursor = db.openCursor(txn);
      cursor.get(store.kind.putInt(key, DUP_KEYS / 2), MDB_SET_KEY);
    }

    Object nextKey() {
      return store.kind.putInt(key, order[next++ & ORDER_MASK]);
    }

    @TearDown(Trial)
    public void teardown() throws IOException {
      cursor.close();
      txn.close();
      store.close();
    }
  }

  /** Number of duplicates at the cursor's position. */
  @Benchmark
  public long cursorCount(final Dups d) {
    return d.cursor.count();
  }

  /**
   * First entry of an exclusive forward range starting on a key with {@code dups} duplicates. The
   * iterator steps past every duplicate of the start key before it returns.
   */
  @Benchmark
  public Object dupGreaterThanFirst(final Dups d) {
    return first(d.db, d.txn, KeyRange.greaterThan(d.nextKey()));
  }

  /** Control for {@link #dupGreaterThanFirst}: an inclusive start needs no stepping. */
  @Benchmark
  public Object dupAtLeastFirst(final Dups d) {
    return first(d.db, d.txn, KeyRange.atLeast(d.nextKey()));
  }

  private static Object first(final Dbi db, final Txn txn, final KeyRange range) {
    try (CursorIterable<?> it = db.iterate(txn, range)) {
      final Iterator<? extends CursorIterable.KeyVal<?>> i = it.iterator();
      return i.hasNext() ? i.next().key() : null;
    }
  }

  // ---- Megamorphic call sites ----

  /**
   * ByteBuffer with {@link #NUM} entries. With {@code profile = mega}, setup first runs gets,
   * puts, cursor moves and iteration through the DirectBuffer, byte[] and Netty proxies, so the
   * shared call sites in LmdbJava (proxy in/out, comparators) have seen four receiver types before
   * the measured code is compiled.
   */
  @State(Benchmark)
  public static class Polluted {
    @Param({"mono", "mega"})
    String profile;

    Store store;
    Dbi db;
    Txn txn;
    Object key;
    Object start;
    Object stop;
    int[] order;
    int next;

    @Setup(Trial)
    public void setup() throws IOException {
      if ("mega".equals(profile)) {
        for (final String p : PROXIES) {
          if (!"ByteBuffer".equals(p)) {
            pollute(p);
          }
        }
      }
      store = new Store("ByteBuffer");
      db = store.dbi(false, false);
      store.fill(db, NUM);
      key = store.kind.allocate(Integer.BYTES);
      start = store.kind.allocate(Integer.BYTES);
      stop = store.kind.allocate(Integer.BYTES);
      order = order(NUM - RANGE);
      txn = store.env.txnRead();
    }

    /** Exercises the shared call sites through one proxy, enough for them to record its type. */
    private static void pollute(final String proxy) throws IOException {
      final Store s = new Store(proxy);
      try {
        final Dbi d = s.dbi(false, false);
        s.fill(d, RANGE);
        final Object k = s.kind.allocate(Integer.BYTES);
        final Object k2 = s.kind.allocate(Integer.BYTES);
        long sink = 0;
        for (int round = 0; round < 200; round++) {
          try (Txn t = s.env.txnRead()) {
            for (final CursorIterable.KeyVal<?> kv : (CursorIterable<?>) d.iterate(t)) {
              sink += kv.key() == null ? 0 : 1;
            }
            try (CursorIterable<?> it =
                d.iterate(t, KeyRange.closed(s.kind.putInt(k, 10), s.kind.putInt(k2, 500)))) {
              for (final CursorIterable.KeyVal<?> kv : it) {
                sink += kv.val() == null ? 0 : 1;
              }
            }
            for (int i = 0; i < RANGE; i++) {
              sink += d.get(t, s.kind.putInt(k, i)) == null ? 0 : 1;
            }
            try (Cursor c = d.openCursor(t)) {
              c.first();
              while (c.next()) {
                sink += c.key() == null ? 0 : 1;
              }
            }
          }
        }
        if (sink == 42) {
          System.out.println(sink);
        }
      } finally {
        s.close();
      }
    }

    Object nextKey() {
      return store.kind.putInt(key, order[next++ & ORDER_MASK]);
    }

    KeyRange nextClosed() {
      final int s = order[next++ & ORDER_MASK];
      return KeyRange.closed(store.kind.putInt(start, s), store.kind.putInt(stop, s + RANGE - 1));
    }

    @TearDown(Trial)
    public void teardown() throws IOException {
      txn.close();
      store.close();
    }
  }

  /** Whole-database iteration, per entry, with mono- or megamorphic call sites. */
  @Benchmark
  @OperationsPerInvocation(NUM)
  public void pollutedIterateAll(final Polluted p, final Blackhole bh) {
    try (CursorIterable<?> it = p.db.iterate(p.txn)) {
      for (final CursorIterable.KeyVal<?> kv : it) {
        bh.consume(kv.val());
      }
    }
  }

  /** A closed range of {@link #RANGE} entries, per entry, with mono- or megamorphic call sites. */
  @Benchmark
  @OperationsPerInvocation(RANGE)
  public void pollutedRangeClosed(final Polluted p, final Blackhole bh) {
    try (CursorIterable<?> it = p.db.iterate(p.txn, p.nextClosed())) {
      for (final CursorIterable.KeyVal<?> kv : it) {
        bh.consume(kv.val());
      }
    }
  }

  /** A random get, with mono- or megamorphic call sites. */
  @Benchmark
  public Object pollutedDbiGet(final Polluted p) {
    return p.db.get(p.txn, p.nextKey());
  }

  private static void delete(final Path path) {
    try {
      Files.delete(path);
    } catch (final IOException e) {
      throw new UncheckedIOException(e);
    }
  }
}
