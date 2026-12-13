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

import static java.lang.foreign.ValueLayout.JAVA_BYTE;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.lmdbjava.bench.realworld.Account.AMOUNT;
import static org.lmdbjava.bench.realworld.Account.BE_DOUBLE;
import static org.lmdbjava.bench.realworld.Account.BE_INT;
import static org.lmdbjava.bench.realworld.Account.BE_LONG;
import static org.lmdbjava.bench.realworld.Account.BE_SHORT;
import static org.lmdbjava.bench.realworld.Account.COUNT;
import static org.lmdbjava.bench.realworld.Account.MISS;
import static org.lmdbjava.bench.realworld.Account.STATUS;
import static org.lmdbjava2.PutFlags.MDB_APPEND;

import java.lang.foreign.Arena;
import java.lang.foreign.MemorySegment;
import java.util.UUID;
import org.lmdbjava2.CursorIterable;
import org.lmdbjava2.Dbi;
import org.lmdbjava2.Entry;
import org.lmdbjava2.KeyRange;
import org.lmdbjava2.PutFlagSet;
import org.lmdbjava2.Txn;

/**
 * The workloads on org.lmdbjava2 as a careless port from org.lmdbjava might write them: what the
 * migration guide says not to do. Results are the same as {@link New}'s; only the code differs.
 *
 * <ul>
 *   <li>A confined arena per request (or per put) to allocate the key, with <code>allocateFrom
 *       </code>, instead of a reused key buffer: a <code>malloc</code> and <code>free</code> each.
 *   <li>Values read through the segments {@link Dbi#get} and {@link CursorIterable.KeyVal#val()}
 *       return, decoded into an object; scans through {@link Dbi#stream} instead of a loop.
 *   <li>Values built in a fresh segment and copied by <code>put</code>, instead of
 *       <code>reserve</code>; the index built with one put per id instead of <code>putMultiple
 *       </code>; the counter update as a get and a put.
 * </ul>
 *
 * <p>Environment setup, loading and checks are {@link New}'s: they are not timed.
 */
public final class NewNaive extends New {

  /** The three fields a lookup reads, decoded into an object as a port often does. */
  record Summary(int count, double amount, short status) {

    static Summary of(final MemorySegment v) {
      return new Summary(v.get(BE_INT, COUNT), v.get(BE_DOUBLE, AMOUNT), v.get(BE_SHORT, STATUS));
    }

    long digest() {
      return Account.digest(count, amount, status);
    }
  }

  @Override
  public void ingest(final Account[] accounts, final int[] order, final boolean append) {
    final Dbi db = dbi(Table.LONG);
    final PutFlagSet flags = append ? MDB_APPEND : PutFlagSet.EMPTY;
    try (Txn txn = env.txnWrite()) {
      for (final int i : order) {
        put(db, txn, accounts[i], flags);
      }
      txn.commit();
    }
  }

  private static void put(final Dbi db, final Txn txn, final Account a, final PutFlagSet flags) {
    try (Arena arena = Arena.ofConfined()) {
      final byte[] name = a.name().getBytes(UTF_8);
      final MemorySegment val = arena.allocate(Account.size(name));
      a.encode(val, name);
      db.put(txn, arena.allocateFrom(BE_LONG, a.id()), val, flags);
    }
  }

  @Override
  public void upsert(final Account[] accounts, final int from, final int n) {
    final Dbi db = dbi(Table.LONG);
    try (Txn txn = env.txnWrite()) {
      for (int i = from; i < from + n; i++) {
        put(db, txn, accounts[i], PutFlagSet.EMPTY);
      }
      txn.commit();
    }
  }

  @Override
  public void buildIndex(final long[][] categoryIds) {
    final Dbi db = dbi(Table.INDEX);
    try (Txn txn = env.txnWrite()) {
      for (int cat = 0; cat < categoryIds.length; cat++) {
        for (final long id : categoryIds[cat]) {
          try (Arena arena = Arena.ofConfined()) {
            db.put(txn, arena.allocateFrom(BE_INT, cat), arena.allocateFrom(BE_LONG, id));
          }
        }
      }
      txn.commit();
    }
  }

  @Override
  public long increment(final long[] counterIds, final int from, final int n) {
    final Dbi db = dbi(Table.COUNTERS);
    long sum = 0;
    try (Txn txn = env.txnWrite()) {
      for (int i = from; i < from + n; i++) {
        try (Arena arena = Arena.ofConfined()) {
          final MemorySegment key = arena.allocateFrom(BE_LONG, counterIds[i]);
          final Entry found = db.find(txn, key);
          final MemorySegment val = found == null ? null : found.val();
          if (val == null) {
            throw new IllegalStateException("No counter " + counterIds[i]);
          }
          final long next = val.get(BE_LONG, 0) + 1;
          db.put(txn, key, arena.allocateFrom(BE_LONG, next));
          sum += next;
        }
      }
      txn.commit();
    }
    return sum;
  }

  @Override
  public Reader reader() {
    return new NaiveReader();
  }

  /** Adds an entry to a scan's result as {@link Store.Reader#rangeScan} defines it. */
  private static long sumOpen(final CursorIterable.KeyVal kv) {
    final MemorySegment v = kv.val();
    return (1L << 32) + (v.get(BE_SHORT, STATUS) != 0 ? v.get(BE_INT, COUNT) : 0);
  }

  final class NaiveReader implements Reader {
    private final Txn txn;

    NaiveReader() {
      txn = env.txnRead();
      txn.reset();
    }

    private long lookup(final Dbi db, final MemorySegment key) {
      final Entry found = db.find(txn, key);
      return found == null ? MISS : Summary.of(found.val()).digest();
    }

    @Override
    public long lookupLong(final long[] lookupIds, final int from, final int n) {
      final Dbi db = dbi(Table.LONG);
      txn.renew();
      try {
        long acc = 0;
        for (int i = from; i < from + n; i++) {
          try (Arena arena = Arena.ofConfined()) {
            acc += lookup(db, arena.allocateFrom(BE_LONG, lookupIds[i]));
          }
        }
        return acc;
      } finally {
        txn.reset();
      }
    }

    @Override
    public long lookupString(final byte[][] lookupKeys, final int from, final int n) {
      final Dbi db = dbi(Table.STRING);
      txn.renew();
      try {
        long acc = 0;
        for (int i = from; i < from + n; i++) {
          try (Arena arena = Arena.ofConfined()) {
            acc += lookup(db, arena.allocateFrom(JAVA_BYTE, lookupKeys[i]));
          }
        }
        return acc;
      } finally {
        txn.reset();
      }
    }

    @Override
    public long lookupUuid(final UUID[] lookupKeys, final int from, final int n) {
      final Dbi db = dbi(Table.UUID);
      txn.renew();
      try {
        long acc = 0;
        for (int i = from; i < from + n; i++) {
          try (Arena arena = Arena.ofConfined()) {
            final MemorySegment key = arena.allocate(16);
            key.set(BE_LONG, 0, lookupKeys[i].getMostSignificantBits());
            key.set(BE_LONG, 8, lookupKeys[i].getLeastSignificantBits());
            acc += lookup(db, key);
          }
        }
        return acc;
      } finally {
        txn.reset();
      }
    }

    @Override
    public long rangeScan(final long startId, final long stopId) {
      txn.renew();
      try (Arena arena = Arena.ofConfined();
          CursorIterable it =
              dbi(Table.LONG)
                  .iterate(
                      txn,
                      KeyRange.closed(
                          arena.allocateFrom(BE_LONG, startId),
                          arena.allocateFrom(BE_LONG, stopId)))) {
        long sum = 0;
        for (final CursorIterable.KeyVal kv : it) {
          sum += sumOpen(kv);
        }
        return sum;
      } finally {
        txn.reset();
      }
    }

    @Override
    public long prefixScan(final byte[] prefix) {
      txn.renew();
      try (Arena arena = Arena.ofConfined();
          CursorIterable it =
              dbi(Table.STRING)
                  .iterate(txn, KeyRange.prefix(arena.allocateFrom(JAVA_BYTE, prefix)))) {
        long sum = 0;
        for (final CursorIterable.KeyVal kv : it) {
          sum += sumOpen(kv);
        }
        return sum;
      } finally {
        txn.reset();
      }
    }

    @Override
    public long indexQuery(final int category) {
      txn.renew();
      try (Arena arena = Arena.ofConfined()) {
        final MemorySegment key = arena.allocateFrom(BE_INT, category);
        try (CursorIterable it = dbi(Table.INDEX).iterate(txn, KeyRange.closed(key, key))) {
          long sum = 0;
          for (final CursorIterable.KeyVal kv : it) {
            sum += (1L << 32) + kv.val().get(BE_LONG, 0);
          }
          return sum;
        }
      } finally {
        txn.reset();
      }
    }

    @Override
    public void close() {
      txn.close();
    }
  }
}
