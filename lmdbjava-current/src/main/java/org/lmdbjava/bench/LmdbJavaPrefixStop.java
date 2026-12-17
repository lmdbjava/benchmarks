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

import static java.nio.ByteOrder.BIG_ENDIAN;
import static java.util.concurrent.TimeUnit.NANOSECONDS;
import static org.lmdbjava.ByteArrayProxy.PROXY_BA;
import static org.lmdbjava.ByteBufProxy.PROXY_NETTY;
import static org.lmdbjava.ByteBufferProxy.PROXY_OPTIMAL;
import static org.lmdbjava.DbiFlags.MDB_CREATE;
import static org.lmdbjava.DirectBufferProxy.PROXY_DB;
import static org.lmdbjava.EnvFlags.MDB_NOSYNC;
import static org.openjdk.jmh.annotations.Level.Trial;
import static org.openjdk.jmh.annotations.Mode.AverageTime;
import static org.openjdk.jmh.annotations.Scope.Benchmark;

import io.netty.buffer.Unpooled;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.SplittableRandom;
import java.util.stream.Stream;
import org.agrona.concurrent.UnsafeBuffer;
import org.lmdbjava.BufferProxy;
import org.lmdbjava.CursorIterable;
import org.lmdbjava.Dbi;
import org.lmdbjava.Env;
import org.lmdbjava.KeyRange;
import org.lmdbjava.Txn;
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
 * Prefix ranges, forward and backward, over each buffer type. Every key is a prefix of {@code
 * prefixLen} bytes, ending in a 2-byte group number, followed by a 4-byte big-endian sequence
 * number; each group holds {@code perPrefix} entries, {@link #NUM} in all. Each call iterates one
 * whole group, chosen from a fixed pseudo-random sequence, so the time is per group: divide by
 * {@code perPrefix} for the time per entry.
 *
 * <p>Every entry of a prefix range is tested for the prefix, unless the LmdbJava version ends long
 * prefix ranges by key address: it then finds the range's end once, past its address threshold,
 * and compares key addresses. The leading {@code prefixLen - 2} bytes are zero, so each test
 * compares all of them.
 */
@BenchmarkMode(AverageTime)
@OutputTimeUnit(NANOSECONDS)
@Fork(3)
@Warmup(iterations = 3, time = 1)
@Measurement(iterations = 5, time = 1)
@SuppressWarnings({"rawtypes", "unchecked"})
public class LmdbJavaPrefixStop {

  static final int NUM = 100_000;
  static final int VAL_SIZE = 100;
  private static final int ORDER_MASK = (1 << 16) - 1;

  @State(Benchmark)
  public static class Prefixes {
    @Param({"ByteBuffer", "DirectBuffer", "byte[]", "ByteBuf"})
    String proxy;

    /** Bytes in the prefix: a 2-byte group number, after any zero bytes. */
    @Param({"2", "32"})
    int prefixLen;

    /**
     * Entries per prefix. Where LmdbJava ends prefix ranges by key address (from lmdbjava/lmdbjava
     * #323), its default prefix threshold is 128 entries: 10 and 50 stay below it, 128 reaches it
     * just as the group ends (the worst case), 200 is near break-even, and 1000 is long.
     */
    @Param({"10", "50", "128", "200", "1000"})
    int perPrefix;

    Path dir;
    Env env;
    Dbi db;
    Txn txn;
    Object[] prefixes;
    int[] order;
    int next;

    @Setup(Trial)
    public void setup() throws IOException {
      dir = Files.createTempDirectory("lmdbjava-prefix-stop");
      env =
          Env.create(proxy())
              .setMapSize(1L << 30)
              .setMaxDbs(1)
              .setEnvFlags(MDB_NOSYNC)
              .open(dir);
      db = env.createDbi().setDbName("db").withDefaultComparator().setDbiFlags(MDB_CREATE).open();
      final int groups = NUM / perPrefix;
      final ByteBuffer key = ByteBuffer.allocate(prefixLen + Integer.BYTES).order(BIG_ENDIAN);
      final ByteBuffer val = ByteBuffer.allocate(VAL_SIZE);
      try (Txn tx = env.txnWrite()) {
        for (int g = 0; g < groups; g++) {
          for (int i = 0; i < perPrefix; i++) {
            key.putShort(prefixLen - 2, (short) g).putInt(prefixLen, g * perPrefix + i);
            val.putInt(0, i);
            // Setup only, so a new buffer for each put is fine
            db.put(tx, buffer(key.array().clone()), buffer(val.array().clone()));
          }
        }
        tx.commit();
      }
      prefixes = new Object[groups];
      for (int g = 0; g < groups; g++) {
        final byte[] p = new byte[prefixLen];
        p[prefixLen - 2] = (byte) (g >>> 8);
        p[prefixLen - 1] = (byte) g;
        prefixes[g] = buffer(p);
      }
      final SplittableRandom random = new SplittableRandom(42);
      order = new int[ORDER_MASK + 1];
      for (int i = 0; i < order.length; i++) {
        order[i] = random.nextInt(groups);
      }
      txn = env.txnRead();
    }

    Object nextPrefix() {
      return prefixes[order[next++ & ORDER_MASK]];
    }

    private Object buffer(final byte[] bytes) {
      switch (proxy) {
        case "ByteBuffer":
          final ByteBuffer bb = ByteBuffer.allocateDirect(bytes.length).order(BIG_ENDIAN);
          bb.put(bytes).flip();
          return bb;
        case "DirectBuffer":
          final UnsafeBuffer ub = new UnsafeBuffer(ByteBuffer.allocateDirect(bytes.length));
          ub.putBytes(0, bytes);
          return ub;
        case "byte[]":
          return bytes;
        case "ByteBuf":
          return Unpooled.directBuffer(bytes.length).writeBytes(bytes);
        default:
          throw new IllegalArgumentException("Unknown proxy " + proxy);
      }
    }

    private BufferProxy proxy() {
      switch (proxy) {
        case "ByteBuffer":
          return PROXY_OPTIMAL;
        case "DirectBuffer":
          return PROXY_DB;
        case "byte[]":
          return PROXY_BA;
        case "ByteBuf":
          return PROXY_NETTY;
        default:
          throw new IllegalArgumentException("Unknown proxy " + proxy);
      }
    }

    @TearDown(Trial)
    public void teardown() throws IOException {
      txn.close();
      env.close();
      try (Stream<Path> files = Files.walk(dir)) {
        files
            .sorted(Comparator.reverseOrder())
            .forEach(
                p -> {
                  try {
                    Files.delete(p);
                  } catch (final IOException e) {
                    throw new UncheckedIOException(e);
                  }
                });
      }
    }
  }

  @org.openjdk.jmh.annotations.Benchmark
  public void prefix(final Prefixes s, final Blackhole bh) {
    try (CursorIterable<?> it = s.db.iterate(s.txn, KeyRange.prefix(s.nextPrefix()))) {
      for (final CursorIterable.KeyVal<?> kv : it) {
        bh.consume(kv.key());
        bh.consume(kv.val());
      }
    }
  }

  @org.openjdk.jmh.annotations.Benchmark
  public void prefixBackward(final Prefixes s, final Blackhole bh) {
    try (CursorIterable<?> it = s.db.iterate(s.txn, KeyRange.prefixBackward(s.nextPrefix()))) {
      for (final CursorIterable.KeyVal<?> kv : it) {
        bh.consume(kv.key());
        bh.consume(kv.val());
      }
    }
  }
}
