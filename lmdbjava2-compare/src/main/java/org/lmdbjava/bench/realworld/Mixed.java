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
package org.lmdbjava.bench.realworld;

import static java.util.concurrent.TimeUnit.MICROSECONDS;
import static java.util.concurrent.TimeUnit.MILLISECONDS;
import static java.util.concurrent.TimeUnit.SECONDS;

import org.openjdk.jmh.annotations.Benchmark;
import org.openjdk.jmh.annotations.BenchmarkMode;
import org.openjdk.jmh.annotations.Fork;
import org.openjdk.jmh.annotations.Group;
import org.openjdk.jmh.annotations.GroupThreads;
import org.openjdk.jmh.annotations.Level;
import org.openjdk.jmh.annotations.Measurement;
import org.openjdk.jmh.annotations.Mode;
import org.openjdk.jmh.annotations.OutputTimeUnit;
import org.openjdk.jmh.annotations.Scope;
import org.openjdk.jmh.annotations.Setup;
import org.openjdk.jmh.annotations.State;
import org.openjdk.jmh.annotations.Warmup;
import org.openjdk.jmh.infra.BenchmarkParams;
import org.openjdk.jmh.infra.ThreadParams;

/**
 * Mixed concurrency: {@value #READERS} reader threads serve lookup batches by id, each in its read
 * transaction renewed per batch (as {@link Lookup}), while one writer thread commits small
 * transactions of {@value #WRITES} account updates (as {@link Ingest#smallTxn}) to the same table.
 *
 * <p><code>mixed</code> reports throughput: reader batches and writer transactions per
 * millisecond, as the group's <code>read</code> and <code>write</code> results. <code>latency
 * </code> samples the time of each reader batch and each writer transaction, for percentiles.
 */
@Fork(
    value = 1,
    jvmArgsAppend = {
      "-Dlmdbjava.disable.checks=true",
      "-Dagrona.disable.bounds.checks=true",
      "--enable-native-access=ALL-UNNAMED",
      "--add-opens=java.base/java.nio=ALL-UNNAMED",
      "--add-exports=java.base/sun.nio.ch=ALL-UNNAMED",
      "--sun-misc-unsafe-memory-access=allow"
    })
@Warmup(iterations = 3, time = 2, timeUnit = SECONDS)
@Measurement(iterations = 5, time = 2, timeUnit = SECONDS)
public class Mixed {

  /** Reader threads. */
  static final int READERS = 4;

  /** Updates per writer transaction. */
  static final int WRITES = 10;

  @Benchmark
  @Group("mixed")
  @GroupThreads(READERS)
  @BenchmarkMode(Mode.Throughput)
  @OutputTimeUnit(MILLISECONDS)
  public long read(final Db db, final Session s) {
    return s.batch(db);
  }

  @Benchmark
  @Group("mixed")
  @GroupThreads(1)
  @BenchmarkMode(Mode.Throughput)
  @OutputTimeUnit(MILLISECONDS)
  public void write(final Db db) {
    db.store.upsert(db.data.updates, db.take(WRITES), WRITES);
  }

  @Benchmark
  @Group("latency")
  @GroupThreads(READERS)
  @BenchmarkMode(Mode.SampleTime)
  @OutputTimeUnit(MICROSECONDS)
  public long readLatency(final Db db, final Session s) {
    return s.batch(db);
  }

  @Benchmark
  @Group("latency")
  @GroupThreads(1)
  @BenchmarkMode(Mode.SampleTime)
  @OutputTimeUnit(MICROSECONDS)
  public void writeLatency(final Db db) {
    db.store.upsert(db.data.updates, db.take(WRITES), WRITES);
  }

  /** The id table loaded, shared by the readers and the writer. */
  @State(Scope.Group)
  public static class Db extends World {

    @Setup(Level.Trial)
    public void setup(final BenchmarkParams b) {
      open(b, Table.LONG);
    }
  }

  /** One reader thread's reader and position in the request sequence. */
  @State(Scope.Thread)
  public static class Session {
    Store.Reader reader;
    int next;

    @Setup(Level.Trial)
    public void setup(final Db db, final ThreadParams t) {
      reader = db.reader();
      next = (t.getThreadIndex() * (Data.REQUESTS / 8)) & (Data.REQUESTS - 1);
    }

    long batch(final Db db) {
      final int from = next;
      next = (from + Lookup.BATCH) & (Data.REQUESTS - 1);
      return reader.lookupLong(db.data.lookupIds, from, Lookup.BATCH);
    }
  }
}
