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
import static org.lmdbjava.bench.realworld.Account.BE_INT;
import static org.lmdbjava.bench.realworld.Account.BE_LONG;
import static org.lmdbjava.bench.realworld.Account.BE_SHORT;
import static org.lmdbjava.bench.realworld.Account.COUNT;
import static org.lmdbjava.bench.realworld.Account.MISS;
import static org.lmdbjava.bench.realworld.Account.STATUS;
import static org.lmdbjava2.DbiFlags.MDB_CREATE;
import static org.lmdbjava2.DbiFlags.MDB_DUPFIXED;
import static org.lmdbjava2.DbiFlags.MDB_DUPSORT;
import static org.lmdbjava2.EnvFlags.MDB_NOSYNC;
import static org.lmdbjava2.EnvFlags.MDB_NOTLS;
import static org.lmdbjava2.EnvFlags.MDB_WRITEMAP;
import static org.lmdbjava2.GetOp.MDB_SET;
import static org.lmdbjava2.GetOp.MDB_SET_KEY;
import static org.lmdbjava2.PutFlags.MDB_APPEND;
import static org.lmdbjava2.PutFlags.MDB_CURRENT;
import static org.lmdbjava2.SeekOp.MDB_NEXT_DUP;

import java.io.File;
import java.lang.foreign.Arena;
import java.lang.foreign.MemorySegment;
import java.util.UUID;
import java.util.zip.CRC32;
import org.lmdbjava2.Cursor;
import org.lmdbjava2.CursorIterable;
import org.lmdbjava2.Dbi;
import org.lmdbjava2.DbiFlagSet;
import org.lmdbjava2.Entry;
import org.lmdbjava2.Env;
import org.lmdbjava2.EnvFlagSet;
import org.lmdbjava2.KeyRange;
import org.lmdbjava2.PutFlagSet;
import org.lmdbjava2.Txn;

/**
 * The workloads on org.lmdbjava2, written as the library is meant to be used.
 *
 * <ul>
 *   <li>Keys are native segments allocated once per thread from the environment's shared arena and
 *       rewritten for each request ({@link Keys}); variable-length keys are slices of one buffer.
 *   <li>Lookups read through the {@link Entry} that {@link Dbi#find} returns, and scans through
 *       {@link CursorIterable.KeyVal} and {@link Cursor}: <code>val(layout, offset)</code> creates
 *       nothing.
 *   <li>Values are written in place with <code>reserve</code>, also for the counter update
 *       (<code>MDB_CURRENT</code> on the cursor that found it).
 *   <li>The secondary index is built with one {@link Cursor#putMultiple} per category.
 * </ul>
 */
public class New implements Store {

  /** Largest key LMDB accepts by default. */
  static final int MAX_KEY = 511;

  final Arena arena = Arena.ofShared();
  Env env;
  final Dbi[] dbis = new Dbi[Table.values().length];

  /** The writing thread's keys and staging buffers: one write transaction at a time. */
  private Keys writerKeys;

  private MemorySegment counterVal;
  private MemorySegment ids;

  @Override
  public void open(final File dir, final long mapSize) {
    env =
        Env.builder()
            .arena(arena)
            .mapSize(mapSize)
            .maxDbs(MAX_DBS)
            .maxReaders(MAX_READERS)
            .filePermissions(POSIX_MODE)
            .flags(EnvFlagSet.of(MDB_NOTLS, MDB_NOSYNC, MDB_WRITEMAP))
            .open(dir.toPath());
    for (final Table t : Table.values()) {
      dbis[t.ordinal()] =
          t == Table.INDEX
              ? env.dbiBuilder()
                  .name(t.dbName)
                  .defaultComparator()
                  .flags(DbiFlagSet.of(MDB_CREATE, MDB_DUPSORT, MDB_DUPFIXED))
                  .open()
              : env.dbiBuilder()
                  .name(t.dbName)
                  .defaultComparator()
                  .flags(MDB_CREATE)
                  .open();
    }
    writerKeys = new Keys(arena);
    counterVal = arena.allocate(Long.BYTES);
  }

  final Dbi dbi(final Table t) {
    return dbis[t.ordinal()];
  }

  @Override
  public void load(final Table table, final Data data) {
    switch (table) {
      case LONG -> ingest(data.accounts, identity(data.num), true);
      case STRING -> loadSorted(Table.STRING, data, data.stringOrder, i -> data.stringKeys[i]);
      case UUID -> loadSorted(Table.UUID, data, data.uuidOrder, i -> Data.uuidBytes(data.uuids[i]));
      case INDEX -> buildIndex(data.categoryIds);
      case COUNTERS -> {
        try (Txn txn = env.txnWrite()) {
          try (Cursor c = dbi(Table.COUNTERS).openCursor(txn)) {
            for (int i = 0; i < data.num; i++) {
              counterVal.set(BE_LONG, 0, Data.initialCounter(i));
              c.put(writerKeys.id(2L * i), counterVal, MDB_APPEND);
            }
          }
          txn.commit();
        }
      }
    }
  }

  static int[] identity(final int n) {
    final int[] order = new int[n];
    for (int i = 0; i < n; i++) {
      order[i] = i;
    }
    return order;
  }

  private void loadSorted(
      final Table table,
      final Data data,
      final int[] order,
      final java.util.function.IntFunction<byte[]> key) {
    try (Txn txn = env.txnWrite()) {
      try (Cursor c = dbi(table).openCursor(txn)) {
        for (final int i : order) {
          final Account a = data.accounts[i];
          final byte[] name = a.name().getBytes(UTF_8);
          a.encode(c.reserve(writerKeys.bytes(key.apply(i)), Account.size(name), MDB_APPEND), name);
        }
      }
      txn.commit();
    }
  }

  @Override
  public Check check(final Table table) {
    final CRC32 crc = new CRC32();
    long count = 0;
    try (Txn txn = env.txnRead();
        CursorIterable it = dbi(table).iterate(txn)) {
      for (final CursorIterable.KeyVal kv : it) {
        crc.update(kv.key().asByteBuffer());
        crc.update(kv.val().asByteBuffer());
        count++;
      }
    }
    return new Check(count, crc.getValue());
  }

  @Override
  public void clear(final Table table) {
    try (Txn txn = env.txnWrite()) {
      dbi(table).drop(txn);
      txn.commit();
    }
  }

  @Override
  public void ingest(final Account[] accounts, final int[] order, final boolean append) {
    final PutFlagSet flags = append ? MDB_APPEND : PutFlagSet.EMPTY;
    try (Txn txn = env.txnWrite()) {
      try (Cursor c = dbi(Table.LONG).openCursor(txn)) {
        for (final int i : order) {
          final Account a = accounts[i];
          final byte[] name = a.name().getBytes(UTF_8);
          a.encode(c.reserve(writerKeys.id(a.id()), Account.size(name), flags), name);
        }
      }
      txn.commit();
    }
  }

  @Override
  public void upsert(final Account[] accounts, final int from, final int n) {
    final Dbi db = dbi(Table.LONG);
    try (Txn txn = env.txnWrite()) {
      for (int i = from; i < from + n; i++) {
        final Account a = accounts[i];
        final byte[] name = a.name().getBytes(UTF_8);
        a.encode(db.reserve(txn, writerKeys.id(a.id()), Account.size(name)), name);
      }
      txn.commit();
    }
  }

  @Override
  public void buildIndex(final long[][] categoryIds) {
    try (Txn txn = env.txnWrite()) {
      try (Cursor c = dbi(Table.INDEX).openCursor(txn)) {
        for (int cat = 0; cat < categoryIds.length; cat++) {
          final long[] catIds = categoryIds[cat];
          final MemorySegment vals = idBuffer(catIds.length);
          for (int j = 0; j < catIds.length; j++) {
            vals.setAtIndex(BE_LONG, j, catIds[j]);
          }
          c.putMultiple(writerKeys.category(cat), vals, Long.BYTES, catIds.length);
        }
      }
      txn.commit();
    }
  }

  /** Returns <code>n</code> longs of the writer's id buffer, which grows when needed. */
  private MemorySegment idBuffer(final int n) {
    final long bytes = (long) n * Long.BYTES;
    if (ids == null || ids.byteSize() < bytes) {
      ids = arena.allocate(Math.max(bytes, 64 * 1024));
    }
    return ids.asSlice(0, bytes);
  }

  @Override
  public long increment(final long[] counterIds, final int from, final int n) {
    long sum = 0;
    try (Txn txn = env.txnWrite()) {
      try (Cursor c = dbi(Table.COUNTERS).openCursor(txn)) {
        for (int i = from; i < from + n; i++) {
          final MemorySegment key = writerKeys.id(counterIds[i]);
          if (!c.get(key, MDB_SET_KEY)) {
            throw new IllegalStateException("No counter " + counterIds[i]);
          }
          final long next = c.val(BE_LONG, 0) + 1;
          // Same size, so LMDB rewrites the value where it lies
          c.reserve(key, Long.BYTES, MDB_CURRENT).set(BE_LONG, 0, next);
          sum += next;
        }
      }
      txn.commit();
    }
    return sum;
  }

  @Override
  public Reader reader() {
    return new NewReader();
  }

  @Override
  public void close() {
    env.close();
    arena.close();
  }

  /** Bytes of a cache line. */
  static final int CACHE_LINE = 64;

  /**
   * One thread's key buffers, allocated once and rewritten for each request. A key passed to
   * LMDB must be a native segment of exactly the key's size.
   *
   * <p>The buffers are slices of one allocation, aligned to and padded out to cache lines, so no
   * other thread's memory shares a cache line with them: small allocations from an arena lie next
   * to each other, and threads writing neighbouring keys would slow each other down.
   */
  static final class Keys {
    private final MemorySegment id;
    private final MemorySegment stopId;
    private final MemorySegment uuid;
    private final MemorySegment category;
    private final MemorySegment bytes;

    Keys(final Arena arena) {
      final long fixed = CACHE_LINE; // id, stopId, uuid and category: 36 bytes
      final long size = fixed + (MAX_KEY + CACHE_LINE - 1) / CACHE_LINE * CACHE_LINE;
      final MemorySegment all = arena.allocate(size, CACHE_LINE);
      id = all.asSlice(0, Long.BYTES);
      stopId = all.asSlice(8, Long.BYTES);
      uuid = all.asSlice(16, 16);
      category = all.asSlice(32, Integer.BYTES);
      bytes = all.asSlice(fixed, MAX_KEY);
    }

    MemorySegment id(final long v) {
      id.set(BE_LONG, 0, v);
      return id;
    }

    /** A second id key, for the end of a range. */
    MemorySegment stopId(final long v) {
      stopId.set(BE_LONG, 0, v);
      return stopId;
    }

    MemorySegment uuid(final UUID u) {
      uuid.set(BE_LONG, 0, u.getMostSignificantBits());
      uuid.set(BE_LONG, 8, u.getLeastSignificantBits());
      return uuid;
    }

    MemorySegment category(final int c) {
      category.set(BE_INT, 0, c);
      return category;
    }

    MemorySegment bytes(final byte[] b) {
      MemorySegment.copy(b, 0, bytes, JAVA_BYTE, 0, b.length);
      return bytes.asSlice(0, b.length);
    }
  }

  /** Reads three fields of an account that a lookup found. */
  static long digest(final Entry e) {
    return Account.digest(
        e.val(BE_INT, COUNT),
        Double.longBitsToDouble(e.val(BE_LONG, AMOUNT)),
        e.val(BE_SHORT, STATUS));
  }

  /**
   * A thread's read transaction, reset between requests, and its keys. The index cursor is renewed
   * with the transaction rather than opened per request.
   */
  final class NewReader implements Reader {
    private final Keys keys = new Keys(arena);
    private final Txn txn;
    private final Cursor indexCursor;

    NewReader() {
      txn = env.txnRead();
      indexCursor = dbi(Table.INDEX).openCursor(txn);
      txn.reset();
    }

    @Override
    public long lookupLong(final long[] lookupIds, final int from, final int n) {
      final Dbi db = dbi(Table.LONG);
      txn.renew();
      try {
        long acc = 0;
        for (int i = from; i < from + n; i++) {
          final Entry e = db.find(txn, keys.id(lookupIds[i]));
          acc += e == null ? MISS : digest(e);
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
          final Entry e = db.find(txn, keys.bytes(lookupKeys[i]));
          acc += e == null ? MISS : digest(e);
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
          final Entry e = db.find(txn, keys.uuid(lookupKeys[i]));
          acc += e == null ? MISS : digest(e);
        }
        return acc;
      } finally {
        txn.reset();
      }
    }

    @Override
    public long rangeScan(final long startId, final long stopId) {
      final KeyRange range = KeyRange.closed(keys.id(startId), keys.stopId(stopId));
      txn.renew();
      try {
        return sumOpen(dbi(Table.LONG), range);
      } finally {
        txn.reset();
      }
    }

    @Override
    public long prefixScan(final byte[] prefix) {
      final KeyRange range = KeyRange.prefix(keys.bytes(prefix));
      txn.renew();
      try {
        return sumOpen(dbi(Table.STRING), range);
      } finally {
        txn.reset();
      }
    }

    private long sumOpen(final Dbi db, final KeyRange range) {
      long entries = 0;
      long sum = 0;
      try (CursorIterable it = db.iterate(txn, range)) {
        for (final CursorIterable.KeyVal kv : it) {
          entries++;
          if (kv.val(BE_SHORT, STATUS) != 0) {
            sum += kv.val(BE_INT, COUNT);
          }
        }
      }
      return (entries << 32) + sum;
    }

    @Override
    public long indexQuery(final int category) {
      txn.renew();
      try {
        final Cursor c = indexCursor;
        c.renew(txn);
        long n = 0;
        long sum = 0;
        if (c.get(keys.category(category), MDB_SET)) {
          do {
            sum += c.val(BE_LONG, 0);
            n++;
          } while (c.seek(MDB_NEXT_DUP));
        }
        return (n << 32) + sum;
      } finally {
        txn.reset();
      }
    }

    @Override
    public void close() {
      indexCursor.close();
      txn.close();
    }
  }
}
