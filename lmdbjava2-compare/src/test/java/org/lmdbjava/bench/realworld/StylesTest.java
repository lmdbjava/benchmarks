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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.File;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;
import java.util.zip.CRC32;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInfo;

/**
 * Runs every workload in every style on the same seeded data and checks that all styles return the
 * same results and leave the same database contents, and that these match a plain Java model of
 * the data. Both libraries run with their checks on.
 */
class StylesTest {

  private static final int NUM = 5_000;
  private static final String[] STYLES = {"OldBB", "OldAgrona", "New", "NewNaive"};
  private static final int BATCH = Lookup.BATCH;

  private static Data data;

  @BeforeAll
  static void generate() {
    data = new Data(NUM);
  }

  /**
   * Opens each style's store on a fresh directory, loads and checks the tables, runs the work and
   * returns each style's result.
   */
  private static <R> Map<String, R> eachStyle(
      final TestInfo info, final Function<Store, R> work, final Table... tables) {
    final Map<String, R> results = new LinkedHashMap<>();
    final File root =
        new File(World.benchRoot(), "realworld-test/" + info.getTestMethod().orElseThrow().getName());
    World.rmdir(root);
    for (final String style : STYLES) {
      final File dir = new File(root, style);
      assertTrue(dir.mkdirs());
      final Store store = World.store(style);
      store.open(dir, Store.mapSize(NUM));
      try {
        for (final Table t : tables) {
          store.load(t, data);
          assertEquals(data.expected(t), store.check(t), style + " load " + t);
        }
        results.put(style, work.apply(store));
      } finally {
        store.close();
      }
    }
    World.rmdir(root);
    return results;
  }

  /** Asserts every style's result equals the expected one. */
  private static <R> void assertAll(final R expected, final Map<String, R> results) {
    results.forEach((style, r) -> assertEquals(expected, r, style));
  }

  private static <R> List<R> perReader(final Store store, final Function<Store.Reader, List<R>> f) {
    try (Store.Reader r = store.reader()) {
      return f.apply(r);
    }
  }

  @Test
  void everyTableLoads(final TestInfo info) {
    final Map<String, List<Check>> results =
        eachStyle(
            info,
            s -> Arrays.stream(Table.values()).map(s::check).toList(),
            Table.values());
    assertAll(Arrays.stream(Table.values()).map(data::expected).toList(), results);
  }

  // Lookups

  private static long modelDigest(final Account a) {
    return a == null ? Account.MISS : Account.digest(a.count(), a.amount(), a.status());
  }

  private static <K> List<Long> modelLookups(final K[] keys, final Map<K, Account> byKey) {
    final List<Long> out = new ArrayList<>();
    for (int from = 0; from < Data.REQUESTS; from += BATCH) {
      long acc = 0;
      for (int i = from; i < from + BATCH; i++) {
        acc += modelDigest(byKey.get(keys[i]));
      }
      out.add(acc);
    }
    return out;
  }

  @Test
  void lookupLong(final TestInfo info) {
    final Long[] ids = Arrays.stream(data.lookupIds).boxed().toArray(Long[]::new);
    final Map<Long, Account> byId = new HashMap<>();
    for (final Account a : data.accounts) {
      byId.put(a.id(), a);
    }
    final List<Long> expected = modelLookups(ids, byId);
    assertTrue(expected.stream().anyMatch(v -> v != 0));
    assertAll(
        expected,
        eachStyle(
            info,
            s ->
                perReader(
                    s,
                    r -> {
                      final List<Long> out = new ArrayList<>();
                      for (int from = 0; from < Data.REQUESTS; from += BATCH) {
                        out.add(r.lookupLong(data.lookupIds, from, BATCH));
                      }
                      return out;
                    }),
            Table.LONG));
  }

  @Test
  void lookupString(final TestInfo info) {
    final ByteBuffer[] keys =
        Arrays.stream(data.lookupStrings).map(ByteBuffer::wrap).toArray(ByteBuffer[]::new);
    final Map<ByteBuffer, Account> byKey = new HashMap<>();
    for (int i = 0; i < NUM; i++) {
      byKey.put(ByteBuffer.wrap(data.stringKeys[i]), data.accounts[i]);
    }
    final List<Long> expected = modelLookups(keys, byKey);
    assertAll(
        expected,
        eachStyle(
            info,
            s ->
                perReader(
                    s,
                    r -> {
                      final List<Long> out = new ArrayList<>();
                      for (int from = 0; from < Data.REQUESTS; from += BATCH) {
                        out.add(r.lookupString(data.lookupStrings, from, BATCH));
                      }
                      return out;
                    }),
            Table.STRING));
  }

  @Test
  void lookupUuid(final TestInfo info) {
    final Map<UUID, Account> byKey = new HashMap<>();
    for (int i = 0; i < NUM; i++) {
      byKey.put(data.uuids[i], data.accounts[i]);
    }
    final List<Long> expected = modelLookups(data.lookupUuids, byKey);
    assertAll(
        expected,
        eachStyle(
            info,
            s ->
                perReader(
                    s,
                    r -> {
                      final List<Long> out = new ArrayList<>();
                      for (int from = 0; from < Data.REQUESTS; from += BATCH) {
                        out.add(r.lookupUuid(data.lookupUuids, from, BATCH));
                      }
                      return out;
                    }),
            Table.UUID));
  }

  @Test
  void lookupHitRate() {
    final long hits = Arrays.stream(data.lookupIds).filter(id -> id % 2 == 0).count();
    final double rate = (double) hits / Data.REQUESTS;
    assertTrue(rate > 0.88 && rate < 0.92, "hit rate " + rate);
  }

  // Scans

  private static long modelSum(final Iterable<Account> accounts) {
    long entries = 0;
    long sum = 0;
    for (final Account a : accounts) {
      entries++;
      if (a.status() != 0) {
        sum += a.count();
      }
    }
    return (entries << 32) + sum;
  }

  @Test
  void rangeScan(final TestInfo info) {
    final int requests = 200;
    final List<Long> expected = new ArrayList<>();
    for (final int percent : new int[] {1, 10}) {
      final int span = data.span(percent);
      for (int r = 0; r < requests; r++) {
        final int first = (int) (data.rangeStart(r, span) / 2);
        expected.add(modelSum(Arrays.asList(data.accounts).subList(first, first + span)));
      }
    }
    assertAll(
        expected,
        eachStyle(
            info,
            s ->
                perReader(
                    s,
                    rd -> {
                      final List<Long> out = new ArrayList<>();
                      for (final int percent : new int[] {1, 10}) {
                        final int span = data.span(percent);
                        for (int r = 0; r < requests; r++) {
                          final long start = data.rangeStart(r, span);
                          out.add(rd.rangeScan(start, start + 2L * (span - 1)));
                        }
                      }
                      return out;
                    }),
            Table.LONG));
  }

  @Test
  void prefixScan(final TestInfo info) {
    final int requests = 200;
    final List<Long> expected = new ArrayList<>();
    for (int r = 0; r < requests; r++) {
      final byte[] prefix = data.prefixes[r];
      final List<Account> matching = new ArrayList<>();
      for (int i = 0; i < NUM; i++) {
        final byte[] k = data.stringKeys[i];
        if (k.length >= prefix.length
            && Arrays.equals(k, 0, prefix.length, prefix, 0, prefix.length)) {
          matching.add(data.accounts[i]);
        }
      }
      assertTrue(!matching.isEmpty());
      expected.add(modelSum(matching));
    }
    assertAll(
        expected,
        eachStyle(
            info,
            s ->
                perReader(
                    s,
                    rd -> {
                      final List<Long> out = new ArrayList<>();
                      for (int r = 0; r < requests; r++) {
                        out.add(rd.prefixScan(data.prefixes[r]));
                      }
                      return out;
                    }),
            Table.STRING));
  }

  // Secondary index

  @Test
  void indexQuery(final TestInfo info) {
    final List<Long> expected = new ArrayList<>();
    for (final long[] ids : data.categoryIds) {
      expected.add(((long) ids.length << 32) + Arrays.stream(ids).sum());
    }
    expected.add(0L); // a category that is not there
    assertAll(
        expected,
        eachStyle(
            info,
            s ->
                perReader(
                    s,
                    r -> {
                      final List<Long> out = new ArrayList<>();
                      for (int c = 0; c <= data.categoryIds.length; c++) {
                        out.add(r.indexQuery(c));
                      }
                      return out;
                    }),
            Table.INDEX));
  }

  @Test
  void indexBuild(final TestInfo info) {
    assertAll(
        data.expected(Table.INDEX),
        eachStyle(
            info,
            s -> {
              s.clear(Table.INDEX);
              assertEquals(0, s.check(Table.INDEX).count());
              s.buildIndex(data.categoryIds);
              return s.check(Table.INDEX);
            }));
  }

  // Ingest

  @Test
  void bulkLoad(final TestInfo info) {
    final Check expected = data.expected(Table.LONG);
    assertAll(
        List.of(expected, expected),
        eachStyle(
            info,
            s -> {
              final List<Check> out = new ArrayList<>();
              s.ingest(data.accounts, New.identity(NUM), true);
              out.add(s.check(Table.LONG));
              s.clear(Table.LONG);
              s.ingest(data.accounts, data.shuffled, false);
              out.add(s.check(Table.LONG));
              return out;
            }));
  }

  private static Check checkOf(final Account[] accounts) {
    final CRC32 crc = new CRC32();
    for (final Account a : accounts) {
      crc.update(Data.longBytes(a.id()));
      crc.update(a.encode());
    }
    return new Check(accounts.length, crc.getValue());
  }

  @Test
  void smallTransactions(final TestInfo info) {
    final int[] sizes = {1, 10};
    final int txns = 300;
    final Account[] model = data.accounts.clone();
    int from = 0;
    for (final int n : sizes) {
      for (int t = 0; t < txns; t++) {
        for (int i = from; i < from + n; i++) {
          model[(int) (data.updates[i].id() / 2)] = data.updates[i];
        }
        from += n;
      }
    }
    final Check expected = checkOf(model);
    assertTrue(!expected.equals(data.expected(Table.LONG)));
    assertAll(
        expected,
        eachStyle(
            info,
            s -> {
              int f = 0;
              for (final int n : sizes) {
                for (int t = 0; t < txns; t++) {
                  s.upsert(data.updates, f, n);
                  f += n;
                }
              }
              return s.check(Table.LONG);
            },
            Table.LONG));
  }

  // Read-modify-write

  @Test
  void counters(final TestInfo info) {
    final int n = 100;
    final int txns = 200;
    final long[] model = new long[NUM];
    for (int i = 0; i < NUM; i++) {
      model[i] = Data.initialCounter(i);
    }
    final List<Long> expectedSums = new ArrayList<>();
    for (int t = 0; t < txns; t++) {
      long sum = 0;
      for (int i = t * n; i < (t + 1) * n; i++) {
        sum += ++model[(int) (data.counterIds[i] / 2)];
      }
      expectedSums.add(sum);
    }
    final CRC32 crc = new CRC32();
    for (int i = 0; i < NUM; i++) {
      crc.update(Data.longBytes(2L * i));
      crc.update(Data.longBytes(model[i]));
    }
    final Map<String, Object> expected =
        Map.of("sums", expectedSums, "check", new Check(NUM, crc.getValue()));
    assertAll(
        expected,
        eachStyle(
            info,
            s -> {
              final List<Long> sums = new ArrayList<>();
              for (int t = 0; t < txns; t++) {
                sums.add(s.increment(data.counterIds, t * n, n));
              }
              return Map.<String, Object>of("sums", sums, "check", s.check(Table.COUNTERS));
            },
            Table.COUNTERS));
  }

  // Mixed: readers see a consistent snapshot while a writer commits

  @Test
  void mixedReadersAndWriter(final TestInfo info) {
    final Map<String, Check> results =
        eachStyle(
            info,
            s -> {
              final List<Thread> threads = new ArrayList<>();
              final List<Throwable> errors = java.util.Collections.synchronizedList(new ArrayList<>());
              for (int t = 0; t < Mixed.READERS; t++) {
                final int offset = t * (Data.REQUESTS / 8);
                threads.add(
                    Thread.ofPlatform()
                        .start(
                            () -> {
                              try (Store.Reader r = s.reader()) {
                                for (int b = 0; b < 200; b++) {
                                  r.lookupLong(
                                      data.lookupIds,
                                      (offset + b * BATCH) & (Data.REQUESTS - 1),
                                      BATCH);
                                }
                              } catch (final Throwable e) {
                                errors.add(e);
                              }
                            }));
              }
              for (int t = 0; t < 100; t++) {
                s.upsert(data.updates, t * Mixed.WRITES, Mixed.WRITES);
              }
              for (final Thread th : threads) {
                try {
                  th.join();
                } catch (final InterruptedException e) {
                  throw new AssertionError(e);
                }
              }
              assertEquals(List.of(), errors);
              return s.check(Table.LONG);
            },
            Table.LONG);
    final Check first = results.values().iterator().next();
    assertAll(first, results);
  }
}
