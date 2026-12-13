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
 * Ingest: accounts encoded from {@link Account} records into the id table.
 *
 * <ul>
 *   <li><code>bulkLoad</code>: all <code>num</code> accounts in one write transaction into the
 *       emptied table, in key order with <code>MDB_APPEND</code> (<code>order=SORTED</code>) or in
 *       random order (<code>RANDOM</code>). The table is emptied before each call, untimed, and
 *       checked after each iteration.
 *   <li><code>smallTxn</code>: a write transaction replacing <code>puts</code> existing accounts,
 *       then commit, as a service applying single updates or small batches does.
 * </ul>
 *
 * <p>Every environment has <code>MDB_NOSYNC</code> (and <code>MDB_WRITEMAP</code>), so commits do
 * not wait for the disk.
 */
@BenchmarkMode(Mode.AverageTime)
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
public class Ingest {

  @Benchmark
  @OutputTimeUnit(MILLISECONDS)
  @Warmup(iterations = 3, time = 5, timeUnit = SECONDS)
  @Measurement(iterations = 5, time = 5, timeUnit = SECONDS)
  public void bulkLoad(final Bulk s) {
    s.store.ingest(s.data.accounts, s.order, s.append);
  }

  @Benchmark
  @OutputTimeUnit(MICROSECONDS)
  @Warmup(iterations = 3, time = 2, timeUnit = SECONDS)
  @Measurement(iterations = 5, time = 2, timeUnit = SECONDS)
  public void smallTxn(final Small s) {
    s.store.upsert(s.data.updates, s.take(s.puts), s.puts);
  }

  /** An empty id table and the order to load it in. */
  @State(Scope.Benchmark)
  public static class Bulk extends World {

    /** SORTED: key order with <code>MDB_APPEND</code>; RANDOM: a random permutation. */
    @Param({"SORTED", "RANDOM"})
    public String keyOrder;

    int[] order;
    boolean append;

    @Setup(Level.Trial)
    public void setup(final BenchmarkParams b) {
      open(b);
      append = keyOrder.equals("SORTED");
      order = append ? New.identity(num) : data.shuffled;
    }

    @Setup(Level.Invocation)
    public void empty() {
      store.clear(Table.LONG);
    }

    @TearDown(Level.Iteration)
    public void verify() {
      check(Table.LONG);
    }
  }

  /** The id table loaded. */
  @State(Scope.Benchmark)
  public static class Small extends World {

    /** Puts per transaction. */
    @Param({"1", "10"})
    public int puts;

    @Setup(Level.Trial)
    public void setup(final BenchmarkParams b) {
      open(b, Table.LONG);
    }
  }
}
