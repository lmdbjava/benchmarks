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
import static java.nio.ByteOrder.LITTLE_ENDIAN;
import static java.util.concurrent.TimeUnit.NANOSECONDS;
import static org.lmdbjava.DbiFlags.MDB_CREATE;
import static org.lmdbjava.DbiFlags.MDB_REVERSEKEY;
import static org.openjdk.jmh.annotations.Level.Iteration;
import static org.openjdk.jmh.annotations.Level.Trial;
import static org.openjdk.jmh.annotations.Mode.AverageTime;
import static org.openjdk.jmh.annotations.Scope.Benchmark;

import io.netty.buffer.ByteBuf;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.concurrent.atomic.AtomicReference;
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
 * Paths left after {@link LmdbJavaOpsMore}: databases with a Java callback comparator (LMDB calls
 * back into Java for every key comparison), byte[] values above jnr's 256-byte transient limit,
 * {@code MDB_REVERSEKEY} ranges, and transactions opened on short-lived threads.
 *
 * <p>Like {@link LmdbJavaOps} this leaves {@code lmdbjava.disable.checks} to the command line.
 */
@BenchmarkMode(AverageTime)
@OutputTimeUnit(NANOSECONDS)
@Fork(3)
@Warmup(iterations = 5, time = 1)
@Measurement(iterations = 5, time = 1)
@SuppressWarnings({"rawtypes", "unchecked"})
public class LmdbJavaOpsEdge {

  static final int NUM = LmdbJavaOps.NUM;
  static final int RANGE = LmdbJavaOpsMore.RANGE;
  private static final int ORDER_MASK = (1 << 16) - 1;

  /** Makes exactly {@code size} bytes of a value buffer readable. */
  static Object sized(final Object v, final int size) {
    if (v instanceof ByteBuf) {
      ((ByteBuf) v).writerIndex(size);
    } else if (v instanceof ByteBuffer) {
      ((ByteBuffer) v).clear().limit(size);
    }
    return v;
  }

  /** Writes keys 0 to {@code count} - 1 with values of {@code size} bytes. */
  static void fill(final LmdbJavaOpsMore.Store s, final Dbi db, final int count, final int size) {
    final Object k = s.kind.allocate(Integer.BYTES);
    final Object v = s.kind.allocate(size);
    try (Txn txn = s.env.txnWrite()) {
      for (int i = 0; i < count; i++) {
        db.put(txn, s.kind.putInt(k, i), sized(s.kind.putInt(v, i), size));
      }
      txn.commit();
    }
  }

  // ---- Callback comparator: LMDB calls Java for every key comparison ----

  /**
   * {@link #NUM} entries in a database opened with {@code withCallbackComparator}, using the
   * proxy's own comparator, so the order matches the default and only the call path differs.
   */
  @State(Benchmark)
  public abstract static class CallbackBase {
    @Param({"ByteBuffer", "DirectBuffer", "byte[]", "ByteBuf"})
    String proxy;

    LmdbJavaOpsMore.Store store;
    Dbi db;
    Object key;
    Object start;
    Object stop;
    Object val;
    int[] order;
    int next;

    void open() throws IOException {
      store = new LmdbJavaOpsMore.Store(proxy);
      db =
          store
              .env
              .createDbi()
              .setDbName("db")
              .withCallbackComparator(flags -> store.kind.proxy().getComparator(flags))
              .setDbiFlags(MDB_CREATE)
              .open();
      fill(store, db, NUM, LmdbJavaOps.VAL_SIZE);
      key = store.kind.allocate(Integer.BYTES);
      start = store.kind.allocate(Integer.BYTES);
      stop = store.kind.allocate(Integer.BYTES);
      val = sized(store.kind.putInt(store.kind.allocate(LmdbJavaOps.VAL_SIZE), -1),
          LmdbJavaOps.VAL_SIZE);
      order = LmdbJavaOpsMore.order(NUM - RANGE);
    }

    Object nextKey() {
      return store.kind.putInt(key, order[next++ & ORDER_MASK]);
    }

    KeyRange nextClosed() {
      final int s = order[next++ & ORDER_MASK];
      return KeyRange.closed(store.kind.putInt(start, s), store.kind.putInt(stop, s + RANGE - 1));
    }
  }

  /** A read transaction held for the trial. */
  @State(Benchmark)
  public static class CallbackRead extends CallbackBase {
    Txn txn;

    @Setup(Trial)
    public void setup() throws IOException {
      open();
      txn = store.env.txnRead();
    }

    @TearDown(Trial)
    public void teardown() throws IOException {
      txn.close();
      store.close();
    }
  }

  /** A write transaction per iteration, aborted and closed so the database never grows. */
  @State(Benchmark)
  public static class CallbackWrite extends CallbackBase {
    Txn txn;

    @Setup(Trial)
    public void setup() throws IOException {
      open();
    }

    @Setup(Iteration)
    public void begin() {
      txn = store.env.txnWrite();
    }

    @TearDown(Iteration)
    public void end() {
      txn.abort();
      txn.close();
    }

    @TearDown(Trial)
    public void teardown() throws IOException {
      store.close();
    }
  }

  /** A random get; LMDB calls the Java comparator at each level of the B-tree search. */
  @Benchmark
  public Object callbackDbiGet(final CallbackRead c) {
    return c.db.get(c.txn, c.nextKey());
  }

  /** A random overwrite; the search calls the Java comparator as for a get. */
  @Benchmark
  public boolean callbackDbiPut(final CallbackWrite c) {
    return c.db.put(c.txn, c.nextKey(), c.val);
  }

  /** A closed range of {@link #RANGE} entries, per entry; the stop test uses the same comparator. */
  @Benchmark
  @OperationsPerInvocation(RANGE)
  public void callbackRangeClosed(final CallbackRead c, final Blackhole bh) {
    try (CursorIterable<?> it = c.db.iterate(c.txn, c.nextClosed())) {
      for (final CursorIterable.KeyVal<?> kv : it) {
        bh.consume(kv.val());
      }
    }
  }

  // ---- Values above jnr's 256-byte transient limit ----

  /** {@link #NUM} entries with values of {@code valSize} bytes. */
  @State(Benchmark)
  public abstract static class LargeBase {
    @Param({"ByteBuffer", "byte[]"})
    String proxy;

    @Param({"100", "300", "1000"})
    int valSize;

    LmdbJavaOpsMore.Store store;
    Dbi db;
    Object key;
    Object val;
    int[] order;
    int next;

    void open() throws IOException {
      store = new LmdbJavaOpsMore.Store(proxy);
      db = store.dbi(false, false);
      fill(store, db, NUM, valSize);
      key = store.kind.allocate(Integer.BYTES);
      val = sized(store.kind.putInt(store.kind.allocate(valSize), -1), valSize);
      order = LmdbJavaOpsMore.order(NUM);
    }

    Object nextKey() {
      return store.kind.putInt(key, order[next++ & ORDER_MASK]);
    }
  }

  /** A read transaction held for the trial. */
  @State(Benchmark)
  public static class LargeRead extends LargeBase {
    Txn txn;

    @Setup(Trial)
    public void setup() throws IOException {
      open();
      txn = store.env.txnRead();
    }

    @TearDown(Trial)
    public void teardown() throws IOException {
      txn.close();
      store.close();
    }
  }

  /** A write transaction per iteration, aborted and closed. */
  @State(Benchmark)
  public static class LargeWrite extends LargeBase {
    Txn txn;

    @Setup(Trial)
    public void setup() throws IOException {
      open();
    }

    @Setup(Iteration)
    public void begin() {
      txn = store.env.txnWrite();
    }

    @TearDown(Iteration)
    public void end() {
      txn.abort();
      txn.close();
    }

    @TearDown(Trial)
    public void teardown() throws IOException {
      store.close();
    }
  }

  /** A random get returning a {@code valSize}-byte value. */
  @Benchmark
  public Object largeGet(final LargeRead l) {
    return l.db.get(l.txn, l.nextKey());
  }

  /** A random overwrite with a {@code valSize}-byte value. */
  @Benchmark
  public boolean largePut(final LargeWrite l) {
    return l.db.put(l.txn, l.nextKey(), l.val);
  }

  // ---- MDB_REVERSEKEY ranges ----

  /**
   * ByteBuffer, {@link #NUM} entries. {@code normal}: big-endian int keys, default comparator.
   * {@code reverse}: {@code MDB_REVERSEKEY} with little-endian int keys, so LMDB's reverse byte
   * order is numeric order; the range stop test then goes to mdb_cmp, because LmdbJava has no Java
   * reverse comparator.
   */
  @State(Benchmark)
  public static class Reverse {
    @Param({"normal", "reverse"})
    String keyOrder;

    LmdbJavaOpsMore.Store store;
    Dbi db;
    Txn txn;
    ByteBuffer start;
    ByteBuffer stop;
    int[] order;
    int next;

    @Setup(Trial)
    public void setup() throws IOException {
      store = new LmdbJavaOpsMore.Store("ByteBuffer");
      final boolean reverse = "reverse".equals(keyOrder);
      db =
          reverse
              ? store
                  .env
                  .createDbi()
                  .setDbName("db")
                  .withDefaultComparator()
                  .setDbiFlags(MDB_CREATE, MDB_REVERSEKEY)
                  .open()
              : store.dbi(false, false);
      final ByteBuffer k = keyBuffer();
      final ByteBuffer v = allocateDirect(LmdbJavaOps.VAL_SIZE);
      try (Txn<ByteBuffer> w = store.env.txnWrite()) {
        for (int i = 0; i < NUM; i++) {
          db.put(w, putKey(k, i), v.clear());
        }
        w.commit();
      }
      start = keyBuffer();
      stop = keyBuffer();
      order = LmdbJavaOpsMore.order(NUM - RANGE);
      txn = store.env.txnRead();
    }

    private ByteBuffer keyBuffer() {
      final ByteBuffer b = allocateDirect(Integer.BYTES);
      return "reverse".equals(keyOrder) ? b.order(LITTLE_ENDIAN) : b;
    }

    private static ByteBuffer putKey(final ByteBuffer b, final int value) {
      b.clear();
      b.putInt(0, value).limit(Integer.BYTES);
      return b;
    }

    KeyRange nextClosed() {
      final int s = order[next++ & ORDER_MASK];
      return KeyRange.closed(putKey(start, s), putKey(stop, s + RANGE - 1));
    }

    @TearDown(Trial)
    public void teardown() throws IOException {
      txn.close();
      store.close();
    }
  }

  /** A closed range of {@link #RANGE} entries, per entry, in normal or reverse key order. */
  @Benchmark
  @OperationsPerInvocation(RANGE)
  public void reverseKeyRangeClosed(final Reverse r, final Blackhole bh) {
    try (CursorIterable<?> it = r.db.iterate(r.txn, r.nextClosed())) {
      for (final CursorIterable.KeyVal<?> kv : it) {
        bh.consume(kv.val());
      }
    }
  }

  // ---- Transactions on short-lived threads ----

  /**
   * ByteBuffer, 1,000 entries. Each operation starts a new virtual or platform thread and joins
   * it, so LmdbJava's per-thread pools and transaction counter cell are always new. Subtract
   * {@link #freshThreadNoop} to get the cost of the transaction on a fresh thread.
   */
  @State(Benchmark)
  public static class Threads {
    @Param({"virtual", "platform"})
    String threadKind;

    LmdbJavaOpsMore.Store store;
    Env env;
    Thread.Builder builder;

    @Setup(Trial)
    public void setup() throws IOException {
      store = new LmdbJavaOpsMore.Store("ByteBuffer");
      fill(store, store.dbi(false, false), RANGE, LmdbJavaOps.VAL_SIZE);
      env = store.env;
      builder = "virtual".equals(threadKind) ? Thread.ofVirtual() : Thread.ofPlatform();
    }

    void run(final Runnable task) throws InterruptedException {
      final AtomicReference<Throwable> failure = new AtomicReference<>();
      builder
          .start(
              () -> {
                try {
                  task.run();
                } catch (final Throwable t) {
                  failure.set(t);
                }
              })
          .join();
      if (failure.get() != null) {
        throw new IllegalStateException(failure.get());
      }
    }

    @TearDown(Trial)
    public void teardown() throws IOException {
      store.close();
    }
  }

  /** Read transaction open and close on a new thread. */
  @Benchmark
  public void freshThreadTxnReadClose(final Threads t) throws InterruptedException {
    final Env env = t.env;
    t.run(() -> env.txnRead().close());
  }

  /** Control: start and join a new thread that does nothing. */
  @Benchmark
  public void freshThreadNoop(final Threads t) throws InterruptedException {
    t.run(() -> {});
  }
}
