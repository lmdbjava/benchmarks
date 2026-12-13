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
import org.openjdk.jmh.annotations.Scope;
import org.openjdk.jmh.annotations.Setup;
import org.openjdk.jmh.annotations.State;
import org.openjdk.jmh.annotations.TearDown;
import org.openjdk.jmh.annotations.Warmup;
import org.openjdk.jmh.infra.BenchmarkParams;

/**
 * Secondary index: a <code>MDB_DUPSORT</code>, <code>MDB_DUPFIXED</code> table mapping each
 * category to the ids of its accounts (about {@value Data#IDS_PER_CATEGORY} each, 8-byte
 * big-endian).
 *
 * <ul>
 *   <li><code>query</code>: every id of a random category, in a renewed read transaction:
 *       <code>MDB_SET</code> then <code>MDB_NEXT_DUP</code> on the reader's renewed cursor.
 *   <li><code>build</code>: the whole index in one write transaction, one <code>putMultiple
 *       </code> per category. The table is emptied before each call, untimed, and checked after
 *       each iteration.
 * </ul>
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
@Warmup(iterations = 3, time = 2, timeUnit = SECONDS)
@Measurement(iterations = 5, time = 2, timeUnit = SECONDS)
public class Index {

  @Benchmark
  @OutputTimeUnit(MICROSECONDS)
  public long query(final Query s) {
    return s.reader.indexQuery(s.data.queryCategories[s.take(1)]);
  }

  @Benchmark
  @OutputTimeUnit(MILLISECONDS)
  public void build(final Build s) {
    s.store.buildIndex(s.data.categoryIds);
  }

  /** The index loaded. */
  @State(Scope.Benchmark)
  public static class Query extends World {

    Store.Reader reader;

    @Setup(Level.Trial)
    public void setup(final BenchmarkParams b) {
      open(b, Table.INDEX);
      reader = reader();
    }
  }

  /** An empty index. */
  @State(Scope.Benchmark)
  public static class Build extends World {

    @Setup(Level.Trial)
    public void setup(final BenchmarkParams b) {
      open(b);
    }

    @Setup(Level.Invocation)
    public void empty() {
      store.clear(Table.INDEX);
    }

    @TearDown(Level.Iteration)
    public void verify() {
      check(Table.INDEX);
    }
  }
}
