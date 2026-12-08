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
import static java.nio.charset.StandardCharsets.US_ASCII;
import static java.util.concurrent.TimeUnit.MILLISECONDS;
import static org.lmdbjava.ByteBufferProxy.PROXY_OPTIMAL;
import static org.lmdbjava.ByteBufferProxy.PROXY_SAFE;
import static org.openjdk.jmh.annotations.Level.Trial;
import static org.openjdk.jmh.annotations.Mode.SampleTime;
import static org.openjdk.jmh.annotations.Scope.Benchmark;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.Arrays;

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
 * Iterates every {@link KeyRange} type over string keys.
 *
 * <p>String keys are used because their bytes sort identically under signed
 * and unsigned comparison, so every LmdbJava version iterates the same entries
 * (LmdbJava 0.9.x compares range bounds as signed bytes, see lmdbjava#249).
 */
@OutputTimeUnit(MILLISECONDS)
@Fork(value = 1, jvmArgsAppend = "-Dlmdbjava.disable.checks=true")
@Warmup(iterations = 3)
@Measurement(iterations = 3)
@BenchmarkMode(SampleTime)
public class LmdbJavaCursorIterable {

  @Benchmark
  public void all(final Reader r, final Blackhole bh) {
    iterate(r, bh, KeyRange.all());
  }

  @Benchmark
  public void allBackward(final Reader r, final Blackhole bh) {
    iterate(r, bh, KeyRange.allBackward());
  }

  @Benchmark
  public void atLeast(final Reader r, final Blackhole bh) {
    iterate(r, bh, KeyRange.atLeast(r.minKey));
  }

  @Benchmark
  public void atLeastBackward(final Reader r, final Blackhole bh) {
    iterate(r, bh, KeyRange.atLeastBackward(r.maxKey));
  }

  @Benchmark
  public void atMost(final Reader r, final Blackhole bh) {
    iterate(r, bh, KeyRange.atMost(r.maxKey));
  }

  @Benchmark
  public void atMostBackward(final Reader r, final Blackhole bh) {
    iterate(r, bh, KeyRange.atMostBackward(r.minKey));
  }

  @Benchmark
  public void closed(final Reader r, final Blackhole bh) {
    iterate(r, bh, KeyRange.closed(r.minKey, r.maxKey));
  }

  @Benchmark
  public void closedBackward(final Reader r, final Blackhole bh) {
    iterate(r, bh, KeyRange.closedBackward(r.maxKey, r.minKey));
  }

  @Benchmark
  public void closedOpen(final Reader r, final Blackhole bh) {
    iterate(r, bh, KeyRange.closedOpen(r.minKey, r.maxKey));
  }

  @Benchmark
  public void closedOpenBackward(final Reader r, final Blackhole bh) {
    iterate(r, bh, KeyRange.closedOpenBackward(r.maxKey, r.minKey));
  }

  @Benchmark
  public void greaterThan(final Reader r, final Blackhole bh) {
    iterate(r, bh, KeyRange.greaterThan(r.minKey));
  }

  @Benchmark
  public void greaterThanBackward(final Reader r, final Blackhole bh) {
    iterate(r, bh, KeyRange.greaterThanBackward(r.maxKey));
  }

  @Benchmark
  public void lessThan(final Reader r, final Blackhole bh) {
    iterate(r, bh, KeyRange.lessThan(r.maxKey));
  }

  @Benchmark
  public void lessThanBackward(final Reader r, final Blackhole bh) {
    iterate(r, bh, KeyRange.lessThanBackward(r.minKey));
  }

  @Benchmark
  public void open(final Reader r, final Blackhole bh) {
    iterate(r, bh, KeyRange.open(r.minKey, r.maxKey));
  }

  @Benchmark
  public void openBackward(final Reader r, final Blackhole bh) {
    iterate(r, bh, KeyRange.openBackward(r.maxKey, r.minKey));
  }

  @Benchmark
  public void openClosed(final Reader r, final Blackhole bh) {
    iterate(r, bh, KeyRange.openClosed(r.minKey, r.maxKey));
  }

  @Benchmark
  public void openClosedBackward(final Reader r, final Blackhole bh) {
    iterate(r, bh, KeyRange.openClosedBackward(r.maxKey, r.minKey));
  }

  private static void iterate(final Reader r, final Blackhole bh,
                              final KeyRange<ByteBuffer> range) {
    try (CursorIterable<ByteBuffer> ci = r.db.iterate(r.txn, range)) {
      for (final KeyVal<ByteBuffer> kv : ci) {
        bh.consume(kv.key());
        bh.consume(kv.val());
      }
    }
  }

  @State(Benchmark)
  public static class Reader extends CommonLmdbJava<ByteBuffer> {

    /**
     * Whether the byte buffer accessor is safe or not.
     */
    @Param("false")
    boolean forceSafe;

    ByteBuffer maxKey;
    ByteBuffer minKey;
    Txn<ByteBuffer> txn;

    @Setup(Trial)
    @Override
    public void setup(final BenchmarkParams b) throws IOException {
      if (intKey) {
        throw new IllegalStateException("Requires -p intKey=false");
      }
      bufferProxy = forceSafe ? PROXY_SAFE : PROXY_OPTIMAL;
      super.setup(b, false);
      write();
      minKey = key(Arrays.stream(keys).min().getAsInt());
      maxKey = key(Arrays.stream(keys).max().getAsInt());
      txn = env.txnRead();
      verify(KeyRange.closed(minKey, maxKey));
      verify(KeyRange.closedBackward(maxKey, minKey));
    }

    @TearDown(Trial)
    @Override
    public void teardown() throws IOException {
      txn.abort();
      super.teardown();
    }

    private ByteBuffer key(final int key) {
      return putKey(allocateDirect(keySize), key);
    }

    private ByteBuffer putKey(final ByteBuffer bb, final int key) {
      bb.clear();
      bb.put(padKey(key).getBytes(US_ASCII)).flip();
      return bb;
    }

    private void verify(final KeyRange<ByteBuffer> range) {
      int count = 0;
      try (CursorIterable<ByteBuffer> ci = db.iterate(txn, range)) {
        for (final KeyVal<ByteBuffer> ignored : ci) {
          count++;
        }
      }
      if (count != num) {
        throw new IllegalStateException(range.getType() + " iterated "
            + count + " of " + num + " entries");
      }
    }

    private void write() {
      final ByteBuffer rwKey = allocateDirect(keySize);
      final ByteBuffer val = allocateDirect(valSize);
      try (Txn<ByteBuffer> tx = env.txnWrite()) {
        for (final int key : keys) {
          val.clear();
          val.putInt(key);
          val.position(valSize);
          val.flip();
          db.put(tx, putKey(rwKey, key), val);
        }
        tx.commit();
      }
    }
  }
}
