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
import static java.nio.ByteOrder.BIG_ENDIAN;
import static java.util.concurrent.TimeUnit.NANOSECONDS;
import static org.lmdbjava.ByteArrayProxy.PROXY_BA;
import static org.lmdbjava.ByteBufProxy.PROXY_NETTY;
import static org.lmdbjava.ByteBufferProxy.PROXY_OPTIMAL;
import static org.lmdbjava.DbiFlags.MDB_CREATE;
import static org.lmdbjava.DirectBufferProxy.PROXY_DB;
import static org.lmdbjava.EnvFlags.MDB_NOSYNC;
import static org.lmdbjava.GetOp.MDB_SET_KEY;
import static org.lmdbjava.GetOp.MDB_SET_RANGE;
import static org.openjdk.jmh.annotations.Level.Iteration;
import static org.openjdk.jmh.annotations.Level.Trial;
import static org.openjdk.jmh.annotations.Mode.AverageTime;
import static org.openjdk.jmh.annotations.Scope.Benchmark;

import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.SplittableRandom;
import java.util.stream.Stream;
import org.agrona.DirectBuffer;
import org.agrona.MutableDirectBuffer;
import org.agrona.concurrent.UnsafeBuffer;
import org.lmdbjava.BufferProxy;
import org.lmdbjava.Cursor;
import org.lmdbjava.CursorIterable;
import org.lmdbjava.Dbi;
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
 * Per-operation costs of the LmdbJava API, for each buffer proxy.
 *
 * <p>Unlike the root suite's LmdbJava benchmarks this does not set {@code
 * lmdbjava.disable.checks}: run with {@code JVM_EXTRA=-Dlmdbjava.disable.checks=true
 * ./run-compare.sh ...} to measure with checks off. Each fork uses one proxy, as a real application
 * would, so call sites stay monomorphic.
 *
 * <p>Keys are the even 4-byte big-endian ints 0 to 2 * ({@link #NUM} - 1), so the odd ints between
 * them are misses spread through the key range, and values are 100 bytes. Lookups use a fixed
 * pseudo-random order. Benchmarks that walk the whole database report time per entry.
 */
@BenchmarkMode(AverageTime)
@OutputTimeUnit(NANOSECONDS)
@Fork(3)
@Warmup(iterations = 5, time = 1)
@Measurement(iterations = 5, time = 1)
public class LmdbJavaOps {

  static final int NUM = 100_000;
  static final int VAL_SIZE = 100;
  private static final int ORDER_MASK = (1 << 16) - 1;

  /** Creates and fills buffers of one proxy's type. */
  abstract static class Kind<T> {
    abstract BufferProxy<T> proxy();

    abstract T allocate(int size);

    /** Sets {@code buffer} to hold exactly the 4-byte big-endian {@code value}. */
    abstract T putInt(T buffer, int value);

    static Kind<?> of(final String name) {
      switch (name) {
        case "ByteBuffer":
          return new Kind<ByteBuffer>() {
            BufferProxy<ByteBuffer> proxy() {
              return PROXY_OPTIMAL;
            }

            ByteBuffer allocate(final int size) {
              return allocateDirect(size).order(BIG_ENDIAN);
            }

            ByteBuffer putInt(final ByteBuffer b, final int value) {
              b.clear();
              b.putInt(0, value).limit(Integer.BYTES);
              return b;
            }
          };
        case "DirectBuffer":
          return new Kind<DirectBuffer>() {
            BufferProxy<DirectBuffer> proxy() {
              return PROXY_DB;
            }

            DirectBuffer allocate(final int size) {
              return new UnsafeBuffer(allocateDirect(size));
            }

            DirectBuffer putInt(final DirectBuffer b, final int value) {
              ((MutableDirectBuffer) b).putInt(0, value, BIG_ENDIAN);
              return b;
            }
          };
        case "byte[]":
          return new Kind<byte[]>() {
            BufferProxy<byte[]> proxy() {
              return PROXY_BA;
            }

            byte[] allocate(final int size) {
              return new byte[size];
            }

            byte[] putInt(final byte[] b, final int value) {
              b[0] = (byte) (value >>> 24);
              b[1] = (byte) (value >>> 16);
              b[2] = (byte) (value >>> 8);
              b[3] = (byte) value;
              return b;
            }
          };
        case "ByteBuf":
          return new Kind<ByteBuf>() {
            BufferProxy<ByteBuf> proxy() {
              return PROXY_NETTY;
            }

            ByteBuf allocate(final int size) {
              return Unpooled.directBuffer(size);
            }

            ByteBuf putInt(final ByteBuf b, final int value) {
              return b.clear().writeInt(value);
            }
          };
        default:
          throw new IllegalArgumentException("Unknown proxy " + name);
      }
    }
  }

  /**
   * An environment holding {@link #NUM} entries and a reusable key buffer. Subclasses open their
   * transaction after {@link #open()} and close it before {@link #close()}, so the environment is
   * never closed with a transaction open.
   */
  @State(Benchmark)
  @SuppressWarnings({"rawtypes", "unchecked"})
  public abstract static class Base {
    @Param({"ByteBuffer", "DirectBuffer", "byte[]", "ByteBuf"})
    String proxy;

    Kind kind;
    Path dir;
    Env env;
    Dbi db;
    Object key;
    Object val;
    int[] order;
    int next;

    void open() throws IOException {
      kind = Kind.of(proxy);
      dir = Files.createTempDirectory("lmdbjava-ops");
      env =
          Env.create(kind.proxy())
              .setMapSize(NUM * 512L + (64L << 20))
              .setMaxDbs(1)
              .setEnvFlags(MDB_NOSYNC)
              .open(dir);
      db = env.createDbi().setDbName("db").withDefaultComparator().setDbiFlags(MDB_CREATE).open();
      key = kind.allocate(Integer.BYTES);
      val = fullValue(kind.putInt(kind.allocate(VAL_SIZE), -1));
      final Object v = kind.allocate(VAL_SIZE);
      try (Txn txn = env.txnWrite()) {
        for (int i = 0; i < NUM; i++) {
          db.put(txn, kind.putInt(key, 2 * i), fullValue(kind.putInt(v, i)));
        }
        txn.commit();
      }
      final SplittableRandom random = new SplittableRandom(42);
      order = new int[ORDER_MASK + 1];
      for (int i = 0; i < order.length; i++) {
        order[i] = random.nextInt(NUM);
      }
    }

    /** Makes all {@link #VAL_SIZE} bytes of a value buffer readable. */
    static Object fullValue(final Object v) {
      if (v instanceof ByteBuf) {
        ((ByteBuf) v).writerIndex(VAL_SIZE);
      } else if (v instanceof ByteBuffer) {
        ((ByteBuffer) v).limit(VAL_SIZE);
      }
      return v;
    }

    /** The next key in the lookup order, written into {@link #key}. */
    Object nextKey() {
      return kind.putInt(key, 2 * order[next++ & ORDER_MASK]);
    }

    /** The absent key just after the next key in the lookup order, written into {@link #key}. */
    Object nextMissingKey() {
      return kind.putInt(key, 2 * order[next++ & ORDER_MASK] + 1);
    }

    void close() throws IOException {
      env.close();
      try (Stream<Path> files = Files.walk(dir)) {
        files.sorted(Comparator.reverseOrder()).forEach(LmdbJavaOps::delete);
      }
    }
  }

  /** The environment alone, for benchmarks that make their own transactions. */
  @State(Benchmark)
  public static class Db extends Base {
    @Setup(Trial)
    public void setup() throws IOException {
      open();
    }

    @TearDown(Trial)
    public void teardown() throws IOException {
      close();
    }
  }

  /** A read-only transaction and cursor held for the whole trial. */
  @State(Benchmark)
  @SuppressWarnings({"rawtypes", "unchecked"})
  public static class Reader extends Base {
    Txn txn;
    Cursor cursor;

    @Setup(Trial)
    public void setup() throws IOException {
      open();
      txn = env.txnRead();
      cursor = db.openCursor(txn);
      cursor.first();
    }

    @TearDown(Trial)
    public void teardown() throws IOException {
      cursor.close();
      txn.close();
      close();
    }
  }

  /** A write transaction per iteration, aborted so the database never grows. */
  @State(Benchmark)
  @SuppressWarnings({"rawtypes", "unchecked"})
  public static class Writer extends Base {
    Txn txn;
    Cursor cursor;

    @Setup(Trial)
    public void setup() throws IOException {
      open();
    }

    @Setup(Iteration)
    public void begin() {
      txn = env.txnWrite();
      cursor = db.openCursor(txn);
    }

    @TearDown(Iteration)
    public void end() {
      cursor.close();
      txn.abort();
    }

    @TearDown(Trial)
    public void teardown() throws IOException {
      close();
    }
  }

  private static void delete(final Path path) {
    try {
      Files.delete(path);
    } catch (final IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  // ---- Transactions ----

  @Benchmark
  public void txnReadClose(final Db db) {
    db.env.txnRead().close();
  }

  @Benchmark
  public void txnResetRenew(final Reader r) {
    r.txn.reset();
    r.txn.renew();
  }

  @Benchmark
  public void txnWriteAbort(final Db db) {
    try (Txn<?> txn = db.env.txnWrite()) {
      txn.abort();
    }
  }

  // ---- Dbi ----

  @Benchmark
  @SuppressWarnings("unchecked")
  public Object dbiGet(final Reader r) {
    return r.db.get(r.txn, r.nextKey());
  }

  @Benchmark
  @SuppressWarnings("unchecked")
  public Object dbiGetMiss(final Reader r) {
    return r.db.get(r.txn, r.nextMissingKey());
  }

  @Benchmark
  @SuppressWarnings("unchecked")
  public boolean dbiPut(final Writer w) {
    return w.db.put(w.txn, w.nextKey(), w.val);
  }

  // ---- Cursor ----

  @Benchmark
  public void cursorOpenClose(final Reader r) {
    r.db.openCursor(r.txn).close();
  }

  @Benchmark
  @SuppressWarnings("unchecked")
  public boolean cursorGetSetKey(final Reader r) {
    return r.cursor.get(r.nextKey(), MDB_SET_KEY);
  }

  @Benchmark
  @SuppressWarnings("unchecked")
  public boolean cursorGetSetRange(final Reader r) {
    return r.cursor.get(r.nextKey(), MDB_SET_RANGE);
  }

  @Benchmark
  public boolean cursorNext(final Reader r) {
    return r.cursor.next() || r.cursor.first();
  }

  @Benchmark
  public boolean cursorPrev(final Reader r) {
    return r.cursor.prev() || r.cursor.last();
  }

  @Benchmark
  public void cursorKeyVal(final Reader r, final Blackhole bh) {
    bh.consume(r.cursor.key());
    bh.consume(r.cursor.val());
  }

  @Benchmark
  @SuppressWarnings("unchecked")
  public boolean cursorPut(final Writer w) {
    return w.cursor.put(w.nextKey(), w.val);
  }

  // ---- Iteration ----

  /** Fixed cost of a range iteration: create, position on one entry, close. */
  @Benchmark
  @SuppressWarnings("unchecked")
  public boolean iterateOne(final Reader r) {
    final Object k = r.nextKey();
    try (CursorIterable it = r.db.iterate(r.txn, KeyRange.closed(k, k))) {
      return it.iterator().hasNext();
    }
  }

  @Benchmark
  @OperationsPerInvocation(NUM)
  @SuppressWarnings("unchecked")
  public void iterateAll(final Reader r, final Blackhole bh) {
    try (CursorIterable<Object> it = r.db.iterate(r.txn)) {
      for (final CursorIterable.KeyVal<Object> kv : it) {
        bh.consume(kv.val());
      }
    }
  }

  @Benchmark
  @OperationsPerInvocation(NUM)
  @SuppressWarnings("unchecked")
  public void forEachAll(final Reader r, final Blackhole bh) {
    r.db.forEach(r.txn, (k, v) -> bh.consume(v));
  }

  @Benchmark
  @OperationsPerInvocation(NUM)
  @SuppressWarnings("unchecked")
  public void streamAll(final Reader r, final Blackhole bh) {
    try (Stream<CursorIterable.KeyVal<Object>> s = r.db.stream(r.txn)) {
      s.forEach(kv -> bh.consume(kv.val()));
    }
  }

  @Benchmark
  @OperationsPerInvocation(NUM)
  public void cursorWalk(final Reader r, final Blackhole bh) {
    boolean found = r.cursor.first();
    while (found) {
      bh.consume(r.cursor.val());
      found = r.cursor.next();
    }
  }

  @Benchmark
  @SuppressWarnings("unchecked")
  public Object keyRangeClosed(final Db db) {
    return KeyRange.closed(db.key, db.val);
  }
}
