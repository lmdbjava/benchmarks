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

import static java.util.concurrent.TimeUnit.MICROSECONDS;
import static java.util.concurrent.TimeUnit.NANOSECONDS;
import static java.util.concurrent.TimeUnit.SECONDS;
import static org.lmdbjava.bench.compare.Layouts.BE_INT;
import static org.lmdbjava.bench.compare.Layouts.LE_INT;
import static org.lmdbjava2.GetOp.MDB_SET_KEY;
import static org.lmdbjava2.GetOp.MDB_SET_RANGE;
import static org.lmdbjava2.PutFlags.MDB_APPEND;

import java.lang.foreign.Arena;
import java.lang.foreign.MemorySegment;
import org.lmdbjava2.Cursor;
import org.lmdbjava2.CursorIterable;
import org.lmdbjava2.CursorIterable.KeyVal;
import org.lmdbjava2.Dbi;
import org.lmdbjava2.Env;
import org.lmdbjava2.Txn;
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
import org.openjdk.jmh.infra.BenchmarkParams;

/**
 * Single operations on org.lmdbjava2 with {@link MemorySegment}s: {@link OpsOld} call for call.
 * The database is opened with the default comparator.
 */
@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(NANOSECONDS)
@Fork(
    value = 1,
    jvmArgsAppend = {
      "-Dlmdbjava.disable.checks=true",
      "--enable-native-access=ALL-UNNAMED",
      "--add-opens=java.base/java.nio=ALL-UNNAMED",
      "--add-exports=java.base/sun.nio.ch=ALL-UNNAMED",
      "--sun-misc-unsafe-memory-access=allow"
    })
@Warmup(iterations = 3, time = 1, timeUnit = SECONDS)
@Measurement(iterations = 5, time = 2, timeUnit = SECONDS)
public class OpsNew {

  /** Reads a key and value as {@link OpsOld#consume} does: two big-endian ints. */
  static int consume(final MemorySegment key, final MemorySegment val) {
    return key.get(BE_INT, 0) ^ val.get(BE_INT, 0);
  }

  @Benchmark
  public int getHit(final Reader r) {
    return r.db.find(r.txn, r.key(r.nextHit())).val().get(BE_INT, 0);
  }

  @Benchmark
  public int getMiss(final Reader r) {
    return r.db.find(r.txn, r.key(r.nextMiss())) == null ? 0 : 1;
  }

  @Benchmark
  public boolean putOverwrite(final Writer w) {
    final int k = w.nextHit();
    final boolean put = w.db.put(w.txn, w.key(k), w.val(k));
    w.tick();
    return put;
  }

  @Benchmark
  public boolean putAppend(final Writer w) {
    final int k = w.appendKey++;
    final boolean put = w.db.put(w.txn, w.key(k), w.val(k), MDB_APPEND);
    w.tick();
    return put;
  }

  @Benchmark
  public void txnReadBeginClose(final Db d) {
    try (Txn txn = d.env.txnRead()) {
      // Nothing: the begin and close are timed
    }
  }

  @Benchmark
  public void txnResetRenew(final Reader r) {
    r.txn.reset();
    r.txn.renew();
  }

  @Benchmark
  public void txnWriteCommitOnePut(final Db d) {
    final int k = d.nextHit();
    try (Txn txn = d.env.txnWrite()) {
      d.db.put(txn, d.key(k), d.val(k));
      txn.commit();
    }
  }

  @Benchmark
  public void cursorOpenClose(final Reader r) {
    try (Cursor c = r.db.openCursor(r.txn)) {
      // Nothing: the open and close are timed
    }
  }

  @Benchmark
  public int cursorFirst(final Reader r) {
    r.cursor.first();
    return consume(r.cursor.key(), r.cursor.val());
  }

  @Benchmark
  @OutputTimeUnit(MICROSECONDS)
  public long cursorNextAll(final Reader r) {
    final Cursor c = r.cursor;
    long sum = 0;
    if (c.first()) {
      do {
        sum += consume(c.key(), c.val());
      } while (c.next());
    }
    return sum;
  }

  @Benchmark
  @OutputTimeUnit(MICROSECONDS)
  public long cursorPrevAll(final Reader r) {
    final Cursor c = r.cursor;
    long sum = 0;
    if (c.last()) {
      do {
        sum += consume(c.key(), c.val());
      } while (c.prev());
    }
    return sum;
  }

  @Benchmark
  public int cursorSetKey(final Reader r) {
    r.cursor.get(r.key(r.nextHit()), MDB_SET_KEY);
    return consume(r.cursor.key(), r.cursor.val());
  }

  @Benchmark
  public int cursorSetRange(final Reader r) {
    r.cursor.get(r.key(r.nextMiss()), MDB_SET_RANGE);
    return consume(r.cursor.key(), r.cursor.val());
  }

  @Benchmark
  @OutputTimeUnit(MICROSECONDS)
  public long iterateAll(final Reader r) {
    long sum = 0;
    try (CursorIterable ci = r.db.iterate(r.txn)) {
      for (final KeyVal kv : ci) {
        sum += consume(kv.key(), kv.val());
      }
    }
    return sum;
  }

  /** As {@link #cursorNextAll}, reading through the cursor's segment-free accessors. */
  @Benchmark
  @OutputTimeUnit(MICROSECONDS)
  public long cursorNextAllRaw(final Reader r) {
    final Cursor c = r.cursor;
    long sum = 0;
    if (c.first()) {
      do {
        sum += c.key(BE_INT, 0) ^ c.val(BE_INT, 0);
      } while (c.next());
    }
    return sum;
  }

  /** As {@link #iterateAll}, reading through the entry's segment-free accessors. */
  @Benchmark
  @OutputTimeUnit(MICROSECONDS)
  public long iterateAllRaw(final Reader r) {
    long sum = 0;
    try (CursorIterable ci = r.db.iterate(r.txn)) {
      for (final KeyVal kv : ci) {
        sum += kv.key(BE_INT, 0) ^ kv.val(BE_INT, 0);
      }
    }
    return sum;
  }

  @Benchmark
  public long dbiStat(final Reader r) {
    return r.db.stat(r.txn).entries;
  }

  /** An environment with the {@link OpsData} database loaded and checked. */
  @State(Scope.Benchmark)
  public static class Db {

    /** Entries in the database. */
    @Param("100000")
    int num;

    /** Bytes in each value. */
    @Param("100")
    int valSize;

    OpsData data;
    Arena arena;
    Env env;
    Dbi db;
    MemorySegment key;
    MemorySegment val;
    private int next;

    @Setup(Level.Trial)
    public void setup(final BenchmarkParams b) {
      open(b.id());
    }

    void open(final String id) {
      Common.requireChecksDisabled();
      data = new OpsData(num, valSize, id);
      arena = Arena.ofShared();
      env = CommonNew.openEnv(arena, data.dir, data.mapSize(), true, false);
      db = CommonNew.openDbi(env, "db", true);
      key = arena.allocate(Integer.BYTES);
      val = arena.allocate(valSize);
      try (Txn txn = env.txnWrite()) {
        for (int i = 0; i < num; i++) {
          db.put(txn, key(2 * i), val(2 * i), MDB_APPEND);
        }
        txn.commit();
      }
      CommonNew.check(env, db).require(data.expected(), "OpsNew");
    }

    final MemorySegment key(final int k) {
      key.set(LE_INT, 0, k);
      return key;
    }

    final MemorySegment val(final int k) {
      val.set(BE_INT, 0, k);
      return val;
    }

    final int nextHit() {
      return data.hits[next++ & (OpsData.RANDOM_KEYS - 1)];
    }

    final int nextMiss() {
      return data.misses[next++ & (OpsData.RANDOM_KEYS - 1)];
    }

    @TearDown(Level.Trial)
    public void teardown() {
      close();
    }

    void close() {
      CommonNew.close(env, arena);
      data.delete();
    }
  }

  /** A {@link Db} with a read transaction and a cursor on it open. */
  @State(Scope.Benchmark)
  public static class Reader extends Db {

    Txn txn;
    Cursor cursor;

    @Override
    void open(final String id) {
      super.open(id);
      txn = env.txnRead();
      cursor = db.openCursor(txn);
    }

    @Override
    void close() {
      cursor.close();
      txn.close();
      super.close();
    }
  }

  /**
   * A {@link Db} with a write transaction open, which the put benchmarks abort and begin again
   * every {@link OpsData#BATCH} puts, so it never grows past that.
   */
  @State(Scope.Benchmark)
  public static class Writer extends Db {

    Txn txn;
    int appendKey;
    private int puts;

    @Setup(Level.Iteration)
    public void begin() {
      txn = env.txnWrite();
      appendKey = data.firstAppendKey();
      puts = 0;
    }

    final void tick() {
      if (++puts == OpsData.BATCH) {
        end();
        begin();
      }
    }

    @TearDown(Level.Iteration)
    public void end() {
      txn.close();
    }
  }
}
