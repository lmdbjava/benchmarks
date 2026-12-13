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
import org.openjdk.jmh.annotations.Warmup;
import org.openjdk.jmh.infra.BenchmarkParams;

/**
 * Scans, each in a renewed read transaction, summing the count field of the open accounts (two
 * fields read per entry).
 *
 * <ul>
 *   <li><code>range</code>: a closed range of ids covering <code>percent</code>% of the accounts,
 *       starting at a random id.
 *   <li><code>prefix</code>: the accounts of one random tenant, by string-key prefix: about 1%.
 * </ul>
 */
@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(MICROSECONDS)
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
public class Scan {

  @Benchmark
  public long range(final Range s) {
    final long start = s.data.rangeStart(s.take(1), s.span);
    return s.reader.rangeScan(start, start + 2L * (s.span - 1));
  }

  @Benchmark
  public long prefix(final Prefix s) {
    return s.reader.prefixScan(s.data.prefixes[s.take(1)]);
  }

  /** The id table loaded. */
  @State(Scope.Benchmark)
  public static class Range extends World {

    /** Percent of the accounts each scan reads. */
    @Param({"1", "10"})
    public int percent;

    int span;
    Store.Reader reader;

    @Setup(Level.Trial)
    public void setup(final BenchmarkParams b) {
      open(b, Table.LONG);
      span = data.span(percent);
      reader = reader();
    }
  }

  /** The string-key table loaded. */
  @State(Scope.Benchmark)
  public static class Prefix extends World {

    Store.Reader reader;

    @Setup(Level.Trial)
    public void setup(final BenchmarkParams b) {
      open(b, Table.STRING);
      reader = reader();
    }
  }
}
