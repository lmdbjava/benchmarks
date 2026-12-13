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

import static java.nio.charset.StandardCharsets.US_ASCII;
import static java.nio.charset.StandardCharsets.UTF_8;

import java.nio.ByteBuffer;
import java.util.Arrays;
import java.util.SplittableRandom;
import java.util.UUID;
import java.util.zip.CRC32;

/**
 * The seeded data every style stores and queries, so all styles (which run in different forks) see
 * the same entries and the same sequence of requests.
 *
 * <p>There are <code>num</code> accounts with the even ids 0, 2, ... 2(num - 1); odd ids are
 * misses. Each account is also stored under a string key (<code>tenant-042/user-0001234-abc</code>,
 * 24 to 34 bytes, in {@value #TENANTS} tenants) and a random UUID. Request sequences ({@value
 * #REQUESTS} long, a power of two) are precomputed: lookups hit about 90% of the time.
 */
public final class Data {

  /** Seed of every generator. */
  static final long SEED = 42;

  /** Length of each precomputed request sequence: a power of two. */
  static final int REQUESTS = 1 << 16;

  /** Tenants the string keys fall in: a prefix scan reads about 1% of them. */
  static final int TENANTS = 100;

  /** Average ids per category of the secondary index. */
  static final int IDS_PER_CATEGORY = 1_000;

  /** Lookups that miss: one in ten. */
  static final int MISS_EVERY = 10;

  private static final String[] WORDS = {
    "Ada", "Björn", "Chiara", "Dmitri", "Élodie", "Farah", "Gustavo", "Hana", "Ivan", "Józef",
    "Kwame", "Lucía", "Mateo", "Noor", "Oskar", "Priya", "Quentin", "Rosa", "Søren", "Tomás",
    "Uma", "Vera", "Wei", "Xavier", "Yara", "Zoë", "Lovelace", "Okafor", "Nakamura", "García",
    "Müller", "O'Brien", "Kowalski", "Haddad", "Fernández", "Andersson", "Ng", "Rossi"
  };

  final int num;

  /** Accounts by index: account i has id 2i. */
  final Account[] accounts;

  /** String key of each account, UTF-8. */
  final byte[][] stringKeys;

  /** UUID key of each account. */
  final UUID[] uuids;

  /** Account indexes in the order of their string keys, and of their UUID keys. */
  final int[] stringOrder;

  final int[] uuidOrder;

  /** A random permutation of the account indexes, for the random-order ingest. */
  final int[] shuffled;

  /** Lookup requests, about 90% present. */
  final long[] lookupIds;

  final byte[][] lookupStrings;
  final UUID[] lookupUuids;

  /** Updated accounts for the small transactions, each with an existing id. */
  final Account[] updates;

  /** Random account indexes where range scans start. */
  final int[] rangeStarts;

  /** Random tenant prefixes, such as <code>tenant-042/</code>. */
  final byte[][] prefixes;

  /** Secondary index: ids of each category, ascending. */
  final long[][] categoryIds;

  /** Random categories to query. */
  final int[] queryCategories;

  /** Random present ids whose counters are incremented. */
  final long[] counterIds;

  /**
   * Generates the data.
   *
   * @param num number of accounts
   */
  public Data(final int num) {
    if (num < 2) {
      throw new IllegalArgumentException("num " + num);
    }
    this.num = num;
    final SplittableRandom rnd = new SplittableRandom(SEED);
    accounts = new Account[num];
    stringKeys = new byte[num][];
    uuids = new UUID[num];
    final StringBuilder sb = new StringBuilder(48);
    for (int i = 0; i < num; i++) {
      accounts[i] = account(rnd, 2L * i, sb);
      stringKeys[i] = stringKey(rnd, i, sb);
      uuids[i] = new UUID(rnd.nextLong(), rnd.nextLong());
    }
    stringOrder = order((a, b) -> Arrays.compareUnsigned(stringKeys[a], stringKeys[b]));
    uuidOrder = order((a, b) -> Arrays.compareUnsigned(uuidBytes(uuids[a]), uuidBytes(uuids[b])));
    shuffled = new int[num];
    for (int i = 0; i < num; i++) {
      shuffled[i] = i;
    }
    for (int i = num - 1; i > 0; i--) {
      final int j = rnd.nextInt(i + 1);
      final int t = shuffled[i];
      shuffled[i] = shuffled[j];
      shuffled[j] = t;
    }

    lookupIds = new long[REQUESTS];
    lookupStrings = new byte[REQUESTS][];
    lookupUuids = new UUID[REQUESTS];
    updates = new Account[REQUESTS];
    rangeStarts = new int[REQUESTS];
    prefixes = new byte[REQUESTS][];
    counterIds = new long[REQUESTS];
    for (int r = 0; r < REQUESTS; r++) {
      final int i = rnd.nextInt(num);
      final boolean miss = rnd.nextInt(MISS_EVERY) == 0;
      lookupIds[r] = miss ? 2L * rnd.nextInt(num) + 1 : 2L * i;
      if (miss) {
        // Sorts among the keys of the same tenant
        lookupStrings[r] = Arrays.copyOf(stringKeys[i], stringKeys[i].length + 1);
        lookupStrings[r][stringKeys[i].length] = '!';
        lookupUuids[r] = new UUID(rnd.nextLong(), rnd.nextLong());
      } else {
        lookupStrings[r] = stringKeys[i];
        lookupUuids[r] = uuids[i];
      }
      updates[r] = account(rnd, 2L * rnd.nextInt(num), sb);
      rangeStarts[r] = rnd.nextInt(num);
      prefixes[r] = tenant(rnd.nextInt(TENANTS)).getBytes(US_ASCII);
      counterIds[r] = 2L * rnd.nextInt(num);
    }

    final int categories = Math.max(1, num / IDS_PER_CATEGORY);
    final int[] counts = new int[categories];
    final int[] category = new int[num];
    for (int i = 0; i < num; i++) {
      category[i] = rnd.nextInt(categories);
      counts[category[i]]++;
    }
    categoryIds = new long[categories][];
    for (int c = 0; c < categories; c++) {
      categoryIds[c] = new long[counts[c]];
      counts[c] = 0;
    }
    for (int i = 0; i < num; i++) {
      final int c = category[i];
      categoryIds[c][counts[c]++] = 2L * i;
    }
    queryCategories = new int[REQUESTS];
    for (int r = 0; r < REQUESTS; r++) {
      queryCategories[r] = rnd.nextInt(categories);
    }
  }

  private static Account account(final SplittableRandom rnd, final long id, final StringBuilder sb) {
    sb.setLength(0);
    // Words up to 48 to 80 bytes of UTF-8
    final int target = 48 + rnd.nextInt(33);
    int bytes = 0;
    while (true) {
      final String w = WORDS[rnd.nextInt(WORDS.length)];
      final int wordBytes = w.getBytes(UTF_8).length + (sb.isEmpty() ? 0 : 1);
      if (bytes + wordBytes > target) {
        break;
      }
      if (!sb.isEmpty()) {
        sb.append(' ');
      }
      sb.append(w);
      bytes += wordBytes;
    }
    return new Account(
        id,
        rnd.nextInt(10_000),
        rnd.nextInt(100_000_000) / 100.0,
        1_700_000_000_000L + rnd.nextLong(100_000_000_000L),
        (short) rnd.nextInt(4),
        sb.toString());
  }

  private static String tenant(final int t) {
    return "tenant-" + (char) ('0' + t / 100) + (char) ('0' + t / 10 % 10) + (char) ('0' + t % 10)
        + '/';
  }

  private static byte[] stringKey(final SplittableRandom rnd, final int i, final StringBuilder sb) {
    sb.setLength(0);
    sb.append(tenant(rnd.nextInt(TENANTS))).append("user-");
    final String digits = Integer.toString(i);
    for (int p = digits.length(); p < 7; p++) {
      sb.append('0');
    }
    sb.append(digits).append('-');
    final int suffix = rnd.nextInt(11);
    for (int p = 0; p < suffix; p++) {
      sb.append((char) ('a' + rnd.nextInt(26)));
    }
    return sb.toString().getBytes(UTF_8);
  }

  private int[] order(final java.util.Comparator<Integer> cmp) {
    final Integer[] boxed = new Integer[num];
    for (int i = 0; i < num; i++) {
      boxed[i] = i;
    }
    Arrays.sort(boxed, cmp);
    final int[] out = new int[num];
    for (int i = 0; i < num; i++) {
      out[i] = boxed[i];
    }
    return out;
  }

  /**
   * Returns a UUID's 16 key bytes: most then least significant long, big-endian.
   *
   * @param u the UUID
   * @return the key bytes
   */
  static byte[] uuidBytes(final UUID u) {
    return ByteBuffer.allocate(16)
        .putLong(u.getMostSignificantBits())
        .putLong(u.getLeastSignificantBits())
        .array();
  }

  /**
   * Returns an 8-byte big-endian long.
   *
   * @param v the long
   * @return its bytes
   */
  static byte[] longBytes(final long v) {
    return ByteBuffer.allocate(Long.BYTES).putLong(v).array();
  }

  /**
   * Returns the number of accounts a range scan of <code>percent</code> percent reads.
   *
   * @param percent percent of the accounts
   * @return the span, at least 1
   */
  int span(final int percent) {
    return Math.max(1, (int) ((long) num * percent / 100));
  }

  /**
   * Returns the first id of a range scan over <code>span</code> accounts.
   *
   * @param r request number
   * @param span accounts in the range
   * @return the first id; the last is this plus 2(span - 1)
   */
  long rangeStart(final int r, final int span) {
    return 2L * (rangeStarts[r & (REQUESTS - 1)] % (num - span + 1));
  }

  /** Initial value of the counter of account <code>i</code>. */
  static long initialCounter(final int i) {
    return i % 1_000;
  }

  /**
   * Returns the check a freshly loaded table must pass, computed from this data alone.
   *
   * @param table the table
   * @return its count and CRC32 of keys and values in LMDB's order
   */
  Check expected(final Table table) {
    final CRC32 c = new CRC32();
    long count = 0;
    switch (table) {
      case LONG -> {
        for (final Account a : accounts) {
          c.update(longBytes(a.id()));
          c.update(a.encode());
          count++;
        }
      }
      case STRING -> {
        for (final int i : stringOrder) {
          c.update(stringKeys[i]);
          c.update(accounts[i].encode());
          count++;
        }
      }
      case UUID -> {
        for (final int i : uuidOrder) {
          c.update(uuidBytes(uuids[i]));
          c.update(accounts[i].encode());
          count++;
        }
      }
      case INDEX -> {
        for (int cat = 0; cat < categoryIds.length; cat++) {
          final byte[] k = ByteBuffer.allocate(Integer.BYTES).putInt(cat).array();
          for (final long id : categoryIds[cat]) {
            c.update(k);
            c.update(longBytes(id));
            count++;
          }
        }
      }
      case COUNTERS -> {
        for (int i = 0; i < num; i++) {
          c.update(longBytes(2L * i));
          c.update(longBytes(initialCounter(i)));
          count++;
        }
      }
    }
    return new Check(count, c.getValue());
  }
}
