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
import org.openjdk.jmh.annotations.OperationsPerInvocation;
import org.openjdk.jmh.annotations.OutputTimeUnit;
import org.openjdk.jmh.annotations.Param;
import org.openjdk.jmh.annotations.Scope;
import org.openjdk.jmh.annotations.Setup;
import org.openjdk.jmh.annotations.State;
import org.openjdk.jmh.annotations.Threads;
import org.openjdk.jmh.annotations.Warmup;
import org.openjdk.jmh.infra.BenchmarkParams;
import org.openjdk.jmh.infra.ThreadParams;

/**
 * Lookup service: random point lookups of accounts by id, string key or UUID, about 90% hits,
 * reading three fields of each account found. Each thread serves batches of {@value #BATCH}
 * lookups, each batch in its read transaction renewed for the batch and reset after it. Scores are
 * lookups per microsecond over all threads.
 */
@BenchmarkMode(Mode.Throughput)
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
public class Lookup {

  /** Lookups per read transaction. */
  static final int BATCH = 64;

  @Benchmark
  @Threads(1)
  @OperationsPerInvocation(BATCH)
  public long threads1(final Db db, final Session s) {
    return s.batch(db);
  }

  @Benchmark
  @Threads(4)
  @OperationsPerInvocation(BATCH)
  public long threads4(final Db db, final Session s) {
    return s.batch(db);
  }

  @Benchmark
  @Threads(8)
  @OperationsPerInvocation(BATCH)
  public long threads8(final Db db, final Session s) {
    return s.batch(db);
  }

  /** The store with the table of the key type loaded. */
  @State(Scope.Benchmark)
  public static class Db extends World {

    /** Key type: LONG (8-byte id), STRING (24 to 35 bytes) or UUID (16 bytes). */
    @Param({"LONG", "STRING", "UUID"})
    public String key;

    Table table;

    @Setup(Level.Trial)
    public void setup(final BenchmarkParams b) {
      table = Table.valueOf(key);
      open(b, table);
    }
  }

  /** One thread's reader and position in the request sequence. */
  @State(Scope.Thread)
  public static class Session {
    Store.Reader reader;
    int next;

    @Setup(Level.Trial)
    public void setup(final Db db, final ThreadParams t) {
      reader = db.reader();
      // Threads start at different places in the sequence
      next = (t.getThreadIndex() * (Data.REQUESTS / 8)) & (Data.REQUESTS - 1);
    }

    long batch(final Db db) {
      final int from = next;
      next = (from + BATCH) & (Data.REQUESTS - 1);
      return switch (db.table) {
        case LONG -> reader.lookupLong(db.data.lookupIds, from, BATCH);
        case STRING -> reader.lookupString(db.data.lookupStrings, from, BATCH);
        case UUID -> reader.lookupUuid(db.data.lookupUuids, from, BATCH);
        default -> throw new IllegalStateException();
      };
    }
  }
}
