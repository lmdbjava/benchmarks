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

import static java.lang.foreign.ValueLayout.JAVA_BYTE;
import static java.nio.charset.StandardCharsets.US_ASCII;
import static java.util.concurrent.TimeUnit.MILLISECONDS;
import static java.util.concurrent.TimeUnit.SECONDS;
import static org.lmdbjava2.GetOp.MDB_SET_KEY;
import static org.lmdbjava2.PutFlags.MDB_APPEND;
import static org.lmdbjava2.SeekOp.MDB_FIRST;
import static org.lmdbjava2.SeekOp.MDB_LAST;
import static org.lmdbjava2.SeekOp.MDB_NEXT;
import static org.lmdbjava2.SeekOp.MDB_PREV;
import static org.openjdk.jmh.annotations.Level.Invocation;
import static org.openjdk.jmh.annotations.Level.Trial;
import static org.openjdk.jmh.annotations.Mode.SampleTime;
import static org.openjdk.jmh.annotations.Scope.Benchmark;

import java.lang.foreign.MemorySegment;
import net.jpountz.xxhash.StreamingXXHash64;
import net.jpountz.xxhash.XXHashFactory;
import org.lmdbjava2.Cursor;
import org.lmdbjava2.PutFlagSet;
import org.lmdbjava2.Txn;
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
 * The standard suite on org.lmdbjava2 with {@link MemorySegment}s: {@link StandardOld} written as
 * closely as the API allows. A {@link java.nio.ByteBuffer} read becomes the matching segment access
 * (<code>CRC32.update(segment.asByteBuffer())</code>, {@link MemorySegment#copy} into the same
 * arrays). StandardOld's <code>forceSafe</code> parameter has no counterpart, as org.lmdbjava2
 * has no buffer proxies.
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
public class StandardNew {

  @Benchmark
  public void readCrc(final Reader r, final Blackhole bh) {
    r.crc.reset();
    bh.consume(r.c.seek(MDB_FIRST));
    do {
      r.crc.update(r.c.key().asByteBuffer());
      r.crc.update(r.c.val().asByteBuffer());
    } while (r.c.seek(MDB_NEXT));
    bh.consume(r.crc.getValue());
  }

  @Benchmark
  public void readKey(final Reader r, final Blackhole bh) {
    for (final int key : r.keys) {
      final MemorySegment k = r.key(key);
      bh.consume(r.c.get(k, MDB_SET_KEY));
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
      final MemorySegment key = r.c.key();
      final MemorySegment val = r.c.val();
      final int keyLen = (int) key.byteSize();
      final int valLen = (int) val.byteSize();
      MemorySegment.copy(key, JAVA_BYTE, 0, r.keyBytes, 0, keyLen);
      MemorySegment.copy(val, JAVA_BYTE, 0, r.valBytes, 0, valLen);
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
  public static class LmdbJava extends CommonNew {

    MemorySegment rwKey;
    MemorySegment rwVal;

    @Override
    public void setup(final String id, final boolean sync) {
      super.setup(id, sync);
      rwKey = arena.allocate(keySize);
      rwVal = arena.allocate(valSize);
    }

    /** Writes a key into {@link #rwKey} as StandardOld writes it into its buffer. */
    final MemorySegment key(final int key) {
      if (intKey) {
        rwKey.set(Layouts.LE_INT, 0, key);
      } else {
        final byte[] str = padKey(key).getBytes(US_ASCII);
        MemorySegment.copy(str, 0, rwKey, JAVA_BYTE, 0, str.length);
      }
      return rwKey;
    }

    void write() {
      try (Txn tx = env.txnWrite(); ) {
        try (Cursor c = db.openCursor(tx); ) {
          final PutFlagSet flags = sequential ? MDB_APPEND : PutFlagSet.EMPTY;
          final int rndByteMax = RND_MB.length - valSize;
          int rndByteOffset = 0;
          for (final int key : keys) {
            final MemorySegment k = key(key);
            if (valRandom) {
              MemorySegment.copy(RND_MB, rndByteOffset, rwVal, JAVA_BYTE, 0, valSize);
              rndByteOffset += valSize;
              if (rndByteOffset >= rndByteMax) {
                rndByteOffset = 0;
              }
            } else {
              rwVal.set(Layouts.BE_INT, 0, key);
            }
            c.put(k, rwVal, flags);
          }
        }
        tx.commit();
      }
    }
  }

  @State(Benchmark)
  public static class Reader extends LmdbJava {

    Cursor c;
    byte[] keyBytes;
    Txn txn;
    byte[] valBytes;
    StreamingXXHash64 xxh;

    @Setup(Trial)
    public void setup(final BenchmarkParams b) {
      init(b.id());
    }

    void init(final String id) {
      super.setup(id, false);
      super.write();
      check(env, db).require(expected(), "StandardNew");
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
      super.setup(id, sync);
    }

    /** Checks what the first write of each trial wrote, then closes. */
    @TearDown(Invocation)
    @Override
    public void teardown() {
      if (!checked) {
        check(env, db).require(expected(), "StandardNew write");
        checked = true;
      }
      super.teardown();
    }
  }
}
