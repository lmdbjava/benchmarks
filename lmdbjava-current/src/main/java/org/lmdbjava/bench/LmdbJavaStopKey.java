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

import static java.nio.ByteBuffer.allocateDirect;
import static java.util.concurrent.TimeUnit.MICROSECONDS;
import static org.lmdbjava.ByteBufferProxy.PROXY_OPTIMAL;
import static org.lmdbjava.DbiFlags.MDB_CREATE;
import static org.lmdbjava.Env.DISABLE_CHECKS_PROP;
import static org.lmdbjava.EnvFlags.MDB_NOSYNC;
import static org.lmdbjava.EnvFlags.MDB_WRITEMAP;
import static org.openjdk.jmh.annotations.Level.Trial;
import static org.openjdk.jmh.annotations.Mode.AverageTime;
import static org.openjdk.jmh.annotations.Scope.Benchmark;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.stream.Stream;
import org.lmdbjava.CursorIterable;
import org.lmdbjava.CursorIterable.KeyVal;
import org.lmdbjava.Dbi;
import org.lmdbjava.Env;
import org.lmdbjava.KeyRange;
import org.lmdbjava.Txn;
import org.openjdk.jmh.annotations.Benchmark;
import org.openjdk.jmh.annotations.BenchmarkMode;
import org.openjdk.jmh.annotations.Fork;
import org.openjdk.jmh.annotations.Measurement;
import org.openjdk.jmh.annotations.OutputTimeUnit;
import org.openjdk.jmh.annotations.Param;
import org.openjdk.jmh.annotations.Setup;
import org.openjdk.jmh.annotations.State;
import org.openjdk.jmh.annotations.TearDown;
import org.openjdk.jmh.annotations.Warmup;
import org.openjdk.jmh.infra.Blackhole;

/**
 * Cost of the per-entry stop-key check in {@link CursorIterable}, by how the database was opened.
 * Every range except {@code all} visits half the keys.
 *
 * <p>The environment matches the root suite's LmdbJava benchmarks: {@code MDB_WRITEMAP} and {@code
 * MDB_NOSYNC}, with LmdbJava's optional checks off.
 */
@OutputTimeUnit(MICROSECONDS)
@Fork(value = 1, warmups = 0)
@Warmup(iterations = 3, time = 1)
@Measurement(iterations = 5, time = 1)
@BenchmarkMode(AverageTime)
public class LmdbJavaStopKey {

  @Benchmark
  public void all(final Reader r, final Blackhole bh) {
    r.run(bh, KeyRange.all());
  }

  @Benchmark
  public void atLeast(final Reader r, final Blackhole bh) {
    r.run(bh, KeyRange.atLeast(r.mid));
  }

  @Benchmark
  public void atMost(final Reader r, final Blackhole bh) {
    r.run(bh, KeyRange.atMost(r.mid));
  }

  @Benchmark
  public void closed(final Reader r, final Blackhole bh) {
    r.run(bh, KeyRange.closed(r.min, r.mid));
  }

  @Benchmark
  public void closedBackward(final Reader r, final Blackhole bh) {
    r.run(bh, KeyRange.closedBackward(r.mid, r.min));
  }

  /** One entry: the fixed cost of an iterate call with a stop key. */
  @Benchmark
  public void closedOne(final Reader r, final Blackhole bh) {
    r.run(bh, KeyRange.closed(r.mid, r.mid));
  }

  @Benchmark
  public void closedTen(final Reader r, final Blackhole bh) {
    r.run(bh, KeyRange.closed(r.mid, r.midPlus9));
  }

  @Benchmark
  public void closedHundred(final Reader r, final Blackhole bh) {
    r.run(bh, KeyRange.closed(r.mid, r.midPlus99));
  }

  /** How the database is opened, which decides how range bounds are compared. */
  public enum Open {
    /** Deprecated {@code Env.openDbi(name, flags)}: null comparator. */
    openDbi,
    /** {@code withNativeComparator()}: bounds compared by {@code mdb_cmp}. */
    nativeCmp,
    /** {@code withDefaultComparator()}: bounds compared by the proxy's Java comparator. */
    defaultCmp
  }

  static {
    System.setProperty(DISABLE_CHECKS_PROP, "true");
  }

  @State(Benchmark)
  public static class Reader {

    @Param("1000000")
    int num;

    @Param("100")
    int valSize;

    @Param({"openDbi", "nativeCmp", "defaultCmp"})
    Open open;

    /** Zero bytes before each 4-byte big-endian int key, so every comparison scans them. */
    @Param({"0", "60"})
    int keyPad;

    Path dir;
    Env<ByteBuffer> env;
    Dbi<ByteBuffer> db;
    Txn<ByteBuffer> txn;
    ByteBuffer min;
    ByteBuffer mid;
    ByteBuffer midPlus9;
    ByteBuffer midPlus99;

    private ByteBuffer key(final int value) {
      final ByteBuffer buffer = allocateDirect(keyPad + Integer.BYTES);
      buffer.position(keyPad);
      buffer.putInt(value).flip();
      return buffer;
    }

    @Setup(Trial)
    public void setup() throws IOException {
      dir = Files.createTempDirectory("lmdbjava-stopkey");
      env =
          Env.create(PROXY_OPTIMAL)
              .setMapSize(num * (keyPad + Integer.BYTES + valSize + 64L) * 2L + (1L << 20))
              .setMaxDbs(1)
              .setMaxReaders(2)
              .open(dir.toFile(), MDB_WRITEMAP, MDB_NOSYNC);
      db = open();
      min = key(1);
      mid = key(num / 2);
      midPlus9 = key(num / 2 + 9);
      midPlus99 = key(num / 2 + 99);
      write();
      txn = env.txnRead();
    }

    @SuppressWarnings("deprecation")
    private Dbi<ByteBuffer> open() {
      switch (open) {
        case openDbi:
          return env.openDbi("db", MDB_CREATE);
        case nativeCmp:
          return env.createDbi()
              .setDbName("db")
              .withNativeComparator()
              .setDbiFlags(MDB_CREATE)
              .open();
        case defaultCmp:
          return env.createDbi()
              .setDbName("db")
              .withDefaultComparator()
              .setDbiFlags(MDB_CREATE)
              .open();
        default:
          throw new IllegalStateException("Unknown open " + open);
      }
    }

    private void write() {
      final ByteBuffer val = allocateDirect(valSize);
      try (Txn<ByteBuffer> tx = env.txnWrite()) {
        for (int i = 1; i <= num; i++) {
          val.clear();
          val.putInt(0, i);
          db.put(tx, key(i), val);
        }
        tx.commit();
      }
    }

    void run(final Blackhole bh, final KeyRange<ByteBuffer> range) {
      try (CursorIterable<ByteBuffer> it = db.iterate(txn, range)) {
        for (final KeyVal<ByteBuffer> kv : it) {
          bh.consume(kv.key());
          bh.consume(kv.val());
        }
      }
    }

    @TearDown(Trial)
    public void teardown() throws IOException {
      txn.abort();
      env.close();
      try (Stream<Path> files = Files.walk(dir)) {
        files.sorted(Comparator.reverseOrder()).forEach(Reader::delete);
      }
    }

    private static void delete(final Path path) {
      try {
        Files.delete(path);
      } catch (final IOException e) {
        throw new UncheckedIOException(e);
      }
    }
  }
}
