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
import static java.nio.ByteOrder.LITTLE_ENDIAN;
import static java.nio.charset.StandardCharsets.US_ASCII;
import static java.util.concurrent.TimeUnit.MILLISECONDS;
import static java.util.concurrent.TimeUnit.SECONDS;
import static org.lmdbjava.ByteBufferProxy.PROXY_OPTIMAL;
import static org.lmdbjava.ByteBufferProxy.PROXY_SAFE;
import static org.lmdbjava.GetOp.MDB_SET_KEY;
import static org.lmdbjava.PutFlags.MDB_APPEND;
import static org.lmdbjava.SeekOp.MDB_FIRST;
import static org.lmdbjava.SeekOp.MDB_LAST;
import static org.lmdbjava.SeekOp.MDB_NEXT;
import static org.lmdbjava.SeekOp.MDB_PREV;
import static org.openjdk.jmh.annotations.Level.Invocation;
import static org.openjdk.jmh.annotations.Level.Trial;
import static org.openjdk.jmh.annotations.Mode.SampleTime;
import static org.openjdk.jmh.annotations.Scope.Benchmark;

import java.nio.ByteBuffer;
import net.jpountz.xxhash.StreamingXXHash64;
import net.jpountz.xxhash.XXHashFactory;
import org.lmdbjava.Cursor;
import org.lmdbjava.PutFlagSet;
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
 * The standard suite on org.lmdbjava with {@link ByteBuffer}s, ported from the benchmarks
 * repository's <code>LmdbJavaByteBuffer</code>; {@link StandardNew} is its org.lmdbjava2 pair.
 *
 * <p>One change from the original: the reads take the current key and value from the cursor, not
 * from the read transaction. In org.lmdbjava a cursor has its own key and value holder, so the
 * original's <code>txn.key()</code> and <code>txn.val()</code> never saw what the cursor read (they
 * are empty buffers), and readCrc and readXxh64 hashed nothing.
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
public class StandardOld {

  @Benchmark
  public void readCrc(final Reader r, final Blackhole bh) {
    r.crc.reset();
    bh.consume(r.c.seek(MDB_FIRST));
    do {
      r.crc.update(r.c.key());
      r.crc.update(r.c.val());
    } while (r.c.seek(MDB_NEXT));
    bh.consume(r.crc.getValue());
  }

  @Benchmark
  public void readKey(final Reader r, final Blackhole bh) {
    for (final int key : r.keys) {
      r.rwKey.clear();
      if (r.intKey) {
        r.rwKey.putInt(key).flip();
      } else {
        final byte[] str = r.padKey(key).getBytes(US_ASCII);
        r.rwKey.put(str, 0, str.length).flip();
      }
      bh.consume(r.c.get(r.rwKey, MDB_SET_KEY));
      bh.consume(r.c.val());
    }
  }

  @Benchmark
  public void readRev(final Reader r, final Blackhole bh) {
    bh.consume(r.c.seek(MDB_LAST));
    do {
      bh.consume(r.c.val());
    } while (r.c.seek(MDB_PREV));
  }

  @Benchmark
  public void readSeq(final Reader r, final Blackhole bh) {
    bh.consume(r.c.seek(MDB_FIRST));
    do {
      bh.consume(r.c.val());
    } while (r.c.seek(MDB_NEXT));
  }

  @Benchmark
  public void readXxh64(final Reader r, final Blackhole bh) {
    r.xxh.reset();
    bh.consume(r.c.seek(MDB_FIRST));
    do {
      final ByteBuffer key = r.c.key();
      final ByteBuffer val = r.c.val();
      final int keyLen = key.remaining();
      final int valLen = val.remaining();
      key.get(r.keyBytes, 0, keyLen);
      val.get(r.valBytes, 0, valLen);
      r.xxh.update(r.keyBytes, 0, keyLen);
      r.xxh.update(r.valBytes, 0, valLen);
    } while (r.c.seek(MDB_NEXT));
    bh.consume(r.xxh.getValue());
  }

  @Benchmark
  public void write(final Writer w, final Blackhole bh) {
    w.write();
  }

  @State(Benchmark)
  public static class LmdbJava extends CommonOld {

    ByteBuffer rwKey;
    ByteBuffer rwVal;

    @Override
    public void setup(final String id, final boolean sync) {
      super.setup(id, sync);
      rwKey = allocateDirect(keySize).order(LITTLE_ENDIAN);
      rwVal = allocateDirect(valSize);
    }

    void write() {
      try (Txn<ByteBuffer> tx = env.txnWrite(); ) {
        try (Cursor<ByteBuffer> c = db.openCursor(tx); ) {
          final PutFlagSet flags = sequential ? MDB_APPEND : PutFlagSet.EMPTY;
          final int rndByteMax = RND_MB.length - valSize;
          int rndByteOffset = 0;
          for (final int key : keys) {
            rwKey.clear();
            rwVal.clear();
            if (intKey) {
              rwKey.putInt(key).flip();
            } else {
              final byte[] str = padKey(key).getBytes(US_ASCII);
              rwKey.put(str, 0, str.length).flip();
            }
            if (valRandom) {
              rwVal.put(RND_MB, rndByteOffset, valSize).flip();
              rndByteOffset += valSize;
              if (rndByteOffset >= rndByteMax) {
                rndByteOffset = 0;
              }
            } else {
              rwVal.putInt(key);
              rwVal.position(valSize);
              rwVal.flip();
            }
            c.put(rwKey, rwVal, flags);
          }
        }
        tx.commit();
      }
    }
  }

  @State(Benchmark)
  public static class Reader extends LmdbJava {

    Cursor<ByteBuffer> c;

    /** Whether the byte buffer accessor is safe or not. */
    @Param("false")
    boolean forceSafe;

    byte[] keyBytes;
    Txn<ByteBuffer> txn;
    byte[] valBytes;
    StreamingXXHash64 xxh;

    @Setup(Trial)
    public void setup(final BenchmarkParams b) {
      init(b.id());
    }

    void init(final String id) {
      bufferProxy = forceSafe ? PROXY_SAFE : PROXY_OPTIMAL;
      super.setup(id, false);
      super.write();
      check(env, db).require(expected(), "StandardOld");
      keyBytes = new byte[keySize];
      valBytes = new byte[valSize];
      txn = env.txnRead();
      c = db.openCursor(txn);
      xxh = XXHashFactory.fastestJavaInstance().newStreamingHash64(0);
    }

    @TearDown(Trial)
    @Override
    public void teardown() {
      c.close();
      txn.abort();
      super.teardown();
    }
  }

  @State(Benchmark)
  public static class Writer extends LmdbJava {

    /** Whether <code>MDB_NOSYNC</code> is used. */
    @Param("false")
    boolean sync;

    private boolean checked;

    @Setup(Invocation)
    public void setup(final BenchmarkParams b) {
      init(b.id());
    }

    void init(final String id) {
      bufferProxy = PROXY_OPTIMAL;
      super.setup(id, sync);
    }

    /** Checks what the first write of each trial wrote, then closes. */
    @TearDown(Invocation)
    @Override
    public void teardown() {
      if (!checked) {
        check(env, db).require(expected(), "StandardOld write");
        checked = true;
      }
      super.teardown();
    }
  }
}
