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

import static java.nio.ByteBuffer.allocateDirect;
import static java.util.concurrent.TimeUnit.MILLISECONDS;
import static java.util.concurrent.TimeUnit.SECONDS;
import static org.openjdk.jmh.annotations.Level.Trial;
import static org.openjdk.jmh.annotations.Mode.SampleTime;
import static org.openjdk.jmh.annotations.Scope.Benchmark;
import static org.lmdbjava.ByteBufferProxy.PROXY_OPTIMAL;
import static org.lmdbjava.ByteBufferProxy.PROXY_SAFE;

import java.nio.ByteBuffer;
import java.util.zip.CRC32;
import org.lmdbjava.CursorIterable;
import org.lmdbjava.CursorIterable.KeyVal;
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
import org.openjdk.jmh.infra.BenchmarkParams;
import org.openjdk.jmh.infra.Blackhole;

/**
 * {@link CursorIterable} over each {@link KeyRange} type on org.lmdbjava, ported from the
 * benchmarks repository's <code>LmdbJavaCursorIterable</code>; {@link CursorIterableNew} is its
 * org.lmdbjava2 pair.
 */
@OutputTimeUnit(MILLISECONDS)
@Fork(
    value = 1,
    jvmArgsAppend = {
      "-Dlmdbjava.disable.checks=true",
      "--enable-native-access=ALL-UNNAMED",
      "--add-opens=java.base/java.nio=ALL-UNNAMED",
      "--add-exports=java.base/sun.nio.ch=ALL-UNNAMED",
      "--sun-misc-unsafe-memory-access=allow"
    })
@Warmup(iterations = 3, time = 5, timeUnit = SECONDS)
@Measurement(iterations = 3, time = 5, timeUnit = SECONDS)
@BenchmarkMode(SampleTime)
public class CursorIterableOld {

  @Benchmark
  public void all(final Reader r, final Blackhole bh) {
    test(r, bh, KeyRange.all());
  }

  @Benchmark
  public void allBackward(final Reader r, final Blackhole bh) {
    test(r, bh, KeyRange.allBackward());
  }

  @Benchmark
  public void atLeast(final Reader r, final Blackhole bh) {
    test(r, bh, KeyRange.atLeast(r.minKey));
  }

  @Benchmark
  public void atLeastBackward(final Reader r, final Blackhole bh) {
    test(r, bh, KeyRange.atLeastBackward(r.maxKey));
  }

  @Benchmark
  public void atMost(final Reader r, final Blackhole bh) {
    test(r, bh, KeyRange.atMost(r.maxKey));
  }

  @Benchmark
  public void atMostBackward(final Reader r, final Blackhole bh) {
    test(r, bh, KeyRange.atMostBackward(r.minKey));
  }

  @Benchmark
  public void closed(final Reader r, final Blackhole bh) {
    test(r, bh, KeyRange.closed(r.minKey, r.maxKey));
  }

  @Benchmark
  public void closedBackward(final Reader r, final Blackhole bh) {
    test(r, bh, KeyRange.closedBackward(r.maxKey, r.minKey));
  }

  @Benchmark
  public void closedOpen(final Reader r, final Blackhole bh) {
    test(r, bh, KeyRange.closedOpen(r.minKey, r.maxKey));
  }

  @Benchmark
  public void closedOpenBackward(final Reader r, final Blackhole bh) {
    test(r, bh, KeyRange.closedOpenBackward(r.maxKey, r.minKey));
  }

  @Benchmark
  public void greaterThan(final Reader r, final Blackhole bh) {
    test(r, bh, KeyRange.greaterThan(r.minKey));
  }

  @Benchmark
  public void greaterThanBackward(final Reader r, final Blackhole bh) {
    test(r, bh, KeyRange.greaterThanBackward(r.maxKey));
  }

  @Benchmark
  public void lessThan(final Reader r, final Blackhole bh) {
    test(r, bh, KeyRange.lessThan(r.maxKey));
  }

  @Benchmark
  public void lessThanBackward(final Reader r, final Blackhole bh) {
    test(r, bh, KeyRange.lessThanBackward(r.minKey));
  }

  @Benchmark
  public void open(final Reader r, final Blackhole bh) {
    test(r, bh, KeyRange.open(r.minKey, r.maxKey));
  }

  @Benchmark
  public void openBackward(final Reader r, final Blackhole bh) {
    test(r, bh, KeyRange.openBackward(r.maxKey, r.minKey));
  }

  @Benchmark
  public void openClosed(final Reader r, final Blackhole bh) {
    test(r, bh, KeyRange.openClosed(r.minKey, r.maxKey));
  }

  @Benchmark
  public void openClosedBackward(final Reader r, final Blackhole bh) {
    test(r, bh, KeyRange.openClosedBackward(r.maxKey, r.minKey));
  }

  /**
   * Returns every range this suite iterates, by benchmark name, for {@link Sanity}.
   *
   * @param r reader
   * @return the ranges
   */
  static java.util.Map<String, KeyRange<ByteBuffer>> ranges(final Reader r) {
    final java.util.Map<String, KeyRange<ByteBuffer>> m = new java.util.LinkedHashMap<>();
    m.put("all", KeyRange.all());
    m.put("allBackward", KeyRange.allBackward());
    m.put("atLeast", KeyRange.atLeast(r.minKey));
    m.put("atLeastBackward", KeyRange.atLeastBackward(r.maxKey));
    m.put("atMost", KeyRange.atMost(r.maxKey));
    m.put("atMostBackward", KeyRange.atMostBackward(r.minKey));
    m.put("closed", KeyRange.closed(r.minKey, r.maxKey));
    m.put("closedBackward", KeyRange.closedBackward(r.maxKey, r.minKey));
    m.put("closedOpen", KeyRange.closedOpen(r.minKey, r.maxKey));
    m.put("closedOpenBackward", KeyRange.closedOpenBackward(r.maxKey, r.minKey));
    m.put("greaterThan", KeyRange.greaterThan(r.minKey));
    m.put("greaterThanBackward", KeyRange.greaterThanBackward(r.maxKey));
    m.put("lessThan", KeyRange.lessThan(r.maxKey));
    m.put("lessThanBackward", KeyRange.lessThanBackward(r.minKey));
    m.put("open", KeyRange.open(r.minKey, r.maxKey));
    m.put("openBackward", KeyRange.openBackward(r.maxKey, r.minKey));
    m.put("openClosed", KeyRange.openClosed(r.minKey, r.maxKey));
    m.put("openClosedBackward", KeyRange.openClosedBackward(r.maxKey, r.minKey));
    return m;
  }

  private void test(final Reader r, final Blackhole bh, final KeyRange<ByteBuffer> keyRange) {
    try (CursorIterable<ByteBuffer> cursorIterable = r.db.iterate(r.txn, keyRange)) {
      for (final KeyVal<ByteBuffer> kv : cursorIterable) {
        bh.consume(kv.key());
        bh.consume(kv.val());
      }
    }
  }

  /**
   * Iterates a range as the benchmarks do, for {@link Sanity}.
   *
   * @param r reader
   * @param keyRange range
   * @return count and CRC32 of the keys and values seen
   */
  static Common.Check check(final Reader r, final KeyRange<ByteBuffer> keyRange) {
    final CRC32 c = new CRC32();
    long count = 0;
    try (CursorIterable<ByteBuffer> cursorIterable = r.db.iterate(r.txn, keyRange)) {
      for (final KeyVal<ByteBuffer> kv : cursorIterable) {
        c.update(kv.key());
        c.update(kv.val());
        count++;
      }
    }
    return new Common.Check(count, c.getValue());
  }

  @State(Benchmark)
  public static class LmdbJava extends CommonOld {

    ByteBuffer rwKey;
    ByteBuffer rwVal;

    @Override
    public void setup(final String id, final boolean sync) {
      super.setup(id, sync);
      rwKey = allocateDirect(Integer.BYTES * 2);
      rwVal = allocateDirect(Long.BYTES);
    }

    void write() {
      try (Txn<ByteBuffer> tx = env.txnWrite()) {
        for (int i = 1; i <= num; i++) {
          rwKey.putInt(i);
          rwKey.flip();
          rwVal.putInt(i);
          rwVal.flip();
          db.put(tx, rwKey, rwVal);
        }
        tx.commit();
      }
    }
  }

  @State(Benchmark)
  public static class Reader extends LmdbJava {

    /** Whether the byte buffer accessor is safe or not. */
    @Param("false")
    boolean forceSafe;

    Txn<ByteBuffer> txn;

    ByteBuffer minKey;
    ByteBuffer maxKey;

    @Setup(Trial)
    public void setup(final BenchmarkParams b) {
      init(b.id());
    }

    void init(final String id) {
      bufferProxy = forceSafe ? PROXY_SAFE : PROXY_OPTIMAL;
      super.setup(id, false);

      minKey = ByteBuffer.allocateDirect(Integer.BYTES);
      minKey.putInt(1);
      minKey.flip();
      maxKey = ByteBuffer.allocateDirect(Integer.BYTES);
      maxKey.putInt(num);
      maxKey.flip();

      super.write();
      check(env, db).require(expectedCursorIterable(), "CursorIterableOld");
      txn = env.txnRead();
    }

    @TearDown(Trial)
    @Override
    public void teardown() {
      txn.abort();
      super.teardown();
    }
  }
}
