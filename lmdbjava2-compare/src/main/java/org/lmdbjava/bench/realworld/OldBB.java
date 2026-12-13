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

import static java.nio.ByteBuffer.allocateDirect;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.lmdbjava.DbiFlags.MDB_CREATE;
import static org.lmdbjava.DbiFlags.MDB_DUPFIXED;
import static org.lmdbjava.DbiFlags.MDB_DUPSORT;
import static org.lmdbjava.EnvFlags.MDB_NOSYNC;
import static org.lmdbjava.EnvFlags.MDB_NOTLS;
import static org.lmdbjava.EnvFlags.MDB_WRITEMAP;
import static org.lmdbjava.GetOp.MDB_SET;
import static org.lmdbjava.GetOp.MDB_SET_KEY;
import static org.lmdbjava.PutFlags.MDB_APPEND;
import static org.lmdbjava.PutFlags.MDB_CURRENT;
import static org.lmdbjava.PutFlags.MDB_MULTIPLE;
import static org.lmdbjava.SeekOp.MDB_NEXT_DUP;
import static org.lmdbjava.bench.realworld.Account.AMOUNT;
import static org.lmdbjava.bench.realworld.Account.COUNT;
import static org.lmdbjava.bench.realworld.Account.MISS;
import static org.lmdbjava.bench.realworld.Account.STATUS;

import java.io.File;
import java.nio.ByteBuffer;
import java.util.UUID;
import java.util.zip.CRC32;
import org.lmdbjava.Cursor;
import org.lmdbjava.CursorIterable;
import org.lmdbjava.Dbi;
import org.lmdbjava.Env;
import org.lmdbjava.KeyRange;
import org.lmdbjava.PutFlagSet;
import org.lmdbjava.Txn;

/**
 * The workloads on org.lmdbjava with {@link ByteBuffer}s and the default proxy ({@link
 * Env#create()}), written as that library is best used: direct key buffers allocated once per
 * thread and rewritten with absolute puts, values read with absolute gets on the buffer the
 * library returns (one reused buffer per transaction or cursor), values written in place with
 * <code>reserve</code>, and the index built with <code>putMultiple</code>.
 */
public final class OldBB implements Store {

  static final int MAX_KEY = 511;

  Env<ByteBuffer> env;
  @SuppressWarnings("unchecked")
  final Dbi<ByteBuffer>[] dbis = new Dbi[Table.values().length];

  private Keys writerKeys;
  private ByteBuffer counterVal;
  private ByteBuffer ids;

  @Override
  public void open(final File dir, final long mapSize) {
    env =
        Env.create()
            .setMapSize(mapSize)
            .setMaxDbs(MAX_DBS)
            .setMaxReaders(MAX_READERS)
            .setFilePermissions(POSIX_MODE)
            .setEnvFlags(MDB_NOTLS, MDB_NOSYNC, MDB_WRITEMAP)
            .open(dir.toPath());
    for (final Table t : Table.values()) {
      dbis[t.ordinal()] =
          t == Table.INDEX
              ? env.createDbi()
                  .setDbName(t.dbName)
                  .withDefaultComparator()
                  .setDbiFlags(MDB_CREATE, MDB_DUPSORT, MDB_DUPFIXED)
                  .open()
              : env.createDbi()
                  .setDbName(t.dbName)
                  .withDefaultComparator()
                  .setDbiFlags(MDB_CREATE)
                  .open();
    }
    writerKeys = new Keys();
    counterVal = allocateDirect(Long.BYTES);
  }

  Dbi<ByteBuffer> dbi(final Table t) {
    return dbis[t.ordinal()];
  }

  @Override
  public void load(final Table table, final Data data) {
    switch (table) {
      case LONG -> ingest(data.accounts, New.identity(data.num), true);
      case STRING -> loadSorted(Table.STRING, data, data.stringOrder, i -> data.stringKeys[i]);
      case UUID -> loadSorted(Table.UUID, data, data.uuidOrder, i -> Data.uuidBytes(data.uuids[i]));
      case INDEX -> buildIndex(data.categoryIds);
      case COUNTERS -> {
        try (Txn<ByteBuffer> txn = env.txnWrite()) {
          try (Cursor<ByteBuffer> c = dbi(Table.COUNTERS).openCursor(txn)) {
            for (int i = 0; i < data.num; i++) {
              counterVal.putLong(0, Data.initialCounter(i));
              c.put(writerKeys.id(2L * i), counterVal, MDB_APPEND);
            }
          }
          txn.commit();
        }
      }
    }
  }

  private void loadSorted(
      final Table table,
      final Data data,
      final int[] order,
      final java.util.function.IntFunction<byte[]> key) {
    try (Txn<ByteBuffer> txn = env.txnWrite()) {
      try (Cursor<ByteBuffer> c = dbi(table).openCursor(txn)) {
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
    try (Txn<ByteBuffer> txn = env.txnRead();
        CursorIterable<ByteBuffer> it = dbi(table).iterate(txn)) {
      for (final CursorIterable.KeyVal<ByteBuffer> kv : it) {
        crc.update(kv.key().duplicate());
        crc.update(kv.val().duplicate());
        count++;
      }
    }
    return new Check(count, crc.getValue());
  }

  @Override
  public void clear(final Table table) {
    try (Txn<ByteBuffer> txn = env.txnWrite()) {
      dbi(table).drop(txn);
      txn.commit();
    }
  }

  @Override
  public void ingest(final Account[] accounts, final int[] order, final boolean append) {
    final PutFlagSet flags = append ? MDB_APPEND : PutFlagSet.EMPTY;
    try (Txn<ByteBuffer> txn = env.txnWrite()) {
      try (Cursor<ByteBuffer> c = dbi(Table.LONG).openCursor(txn)) {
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
    final Dbi<ByteBuffer> db = dbi(Table.LONG);
    try (Txn<ByteBuffer> txn = env.txnWrite()) {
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
    try (Txn<ByteBuffer> txn = env.txnWrite()) {
      try (Cursor<ByteBuffer> c = dbi(Table.INDEX).openCursor(txn)) {
        for (int cat = 0; cat < categoryIds.length; cat++) {
          final long[] catIds = categoryIds[cat];
          final ByteBuffer vals = idBuffer(catIds.length);
          for (final long id : catIds) {
            vals.putLong(id);
          }
          vals.flip();
          c.putMultiple(writerKeys.category(cat), vals, catIds.length, MDB_MULTIPLE);
        }
      }
      txn.commit();
    }
  }

  /** Returns the writer's id buffer, cleared, with room for <code>n</code> longs. */
  private ByteBuffer idBuffer(final int n) {
    final int bytes = n * Long.BYTES;
    if (ids == null || ids.capacity() < bytes) {
      ids = allocateDirect(Math.max(bytes, 64 * 1024));
    }
    return ids.clear();
  }

  @Override
  public long increment(final long[] counterIds, final int from, final int n) {
    long sum = 0;
    try (Txn<ByteBuffer> txn = env.txnWrite()) {
      try (Cursor<ByteBuffer> c = dbi(Table.COUNTERS).openCursor(txn)) {
        for (int i = from; i < from + n; i++) {
          final ByteBuffer key = writerKeys.id(counterIds[i]);
          if (!c.get(key, MDB_SET_KEY)) {
            throw new IllegalStateException("No counter " + counterIds[i]);
          }
          final long next = c.val().getLong(0) + 1;
          // Same size, so LMDB rewrites the value where it lies
          c.reserve(key, Long.BYTES, MDB_CURRENT).putLong(0, next);
          sum += next;
        }
      }
      txn.commit();
    }
    return sum;
  }

  @Override
  public Reader reader() {
    return new OldReader();
  }

  @Override
  public void close() {
    env.close();
  }

  /** One thread's direct key buffers, allocated once and rewritten with absolute puts. */
  static final class Keys {
    private final ByteBuffer id = allocateDirect(Long.BYTES);
    private final ByteBuffer stopId = allocateDirect(Long.BYTES);
    private final ByteBuffer uuid = allocateDirect(16);
    private final ByteBuffer category = allocateDirect(Integer.BYTES);
    private final ByteBuffer bytes = allocateDirect(MAX_KEY);

    ByteBuffer id(final long v) {
      return id.putLong(0, v);
    }

    ByteBuffer stopId(final long v) {
      return stopId.putLong(0, v);
    }

    ByteBuffer uuid(final UUID u) {
      return uuid.putLong(0, u.getMostSignificantBits()).putLong(8, u.getLeastSignificantBits());
    }

    ByteBuffer category(final int c) {
      return category.putInt(0, c);
    }

    /** The key's bytes from position 0, limited to its length. */
    ByteBuffer bytes(final byte[] b) {
      return bytes.clear().put(b).flip();
    }
  }

  static long digest(final ByteBuffer v) {
    return Account.digest(v.getInt(COUNT), v.getDouble(AMOUNT), v.getShort(STATUS));
  }

  final class OldReader implements Reader {
    private final Keys keys = new Keys();
    private final Txn<ByteBuffer> txn;
    private final Cursor<ByteBuffer> indexCursor;

    OldReader() {
      txn = env.txnRead();
      indexCursor = dbi(Table.INDEX).openCursor(txn);
      txn.reset();
    }

    @Override
    public long lookupLong(final long[] lookupIds, final int from, final int n) {
      final Dbi<ByteBuffer> db = dbi(Table.LONG);
      txn.renew();
      try {
        long acc = 0;
        for (int i = from; i < from + n; i++) {
          final ByteBuffer v = db.get(txn, keys.id(lookupIds[i]));
          acc += v == null ? MISS : digest(v);
        }
        return acc;
      } finally {
        txn.reset();
      }
    }

    @Override
    public long lookupString(final byte[][] lookupKeys, final int from, final int n) {
      final Dbi<ByteBuffer> db = dbi(Table.STRING);
      txn.renew();
      try {
        long acc = 0;
        for (int i = from; i < from + n; i++) {
          final ByteBuffer v = db.get(txn, keys.bytes(lookupKeys[i]));
          acc += v == null ? MISS : digest(v);
        }
        return acc;
      } finally {
        txn.reset();
      }
    }

    @Override
    public long lookupUuid(final UUID[] lookupKeys, final int from, final int n) {
      final Dbi<ByteBuffer> db = dbi(Table.UUID);
      txn.renew();
      try {
        long acc = 0;
        for (int i = from; i < from + n; i++) {
          final ByteBuffer v = db.get(txn, keys.uuid(lookupKeys[i]));
          acc += v == null ? MISS : digest(v);
        }
        return acc;
      } finally {
        txn.reset();
      }
    }

    @Override
    public long rangeScan(final long startId, final long stopId) {
      final KeyRange<ByteBuffer> range = KeyRange.closed(keys.id(startId), keys.stopId(stopId));
      txn.renew();
      try {
        return sumOpen(dbi(Table.LONG), range);
      } finally {
        txn.reset();
      }
    }

    @Override
    public long prefixScan(final byte[] prefix) {
      final KeyRange<ByteBuffer> range = KeyRange.prefix(keys.bytes(prefix));
      txn.renew();
      try {
        return sumOpen(dbi(Table.STRING), range);
      } finally {
        txn.reset();
      }
    }

    private long sumOpen(final Dbi<ByteBuffer> db, final KeyRange<ByteBuffer> range) {
      long entries = 0;
      long sum = 0;
      try (CursorIterable<ByteBuffer> it = db.iterate(txn, range)) {
        for (final CursorIterable.KeyVal<ByteBuffer> kv : it) {
          entries++;
          final ByteBuffer v = kv.val();
          if (v.getShort(STATUS) != 0) {
            sum += v.getInt(COUNT);
          }
        }
      }
      return (entries << 32) + sum;
    }

    @Override
    public long indexQuery(final int category) {
      txn.renew();
      try {
        final Cursor<ByteBuffer> c = indexCursor;
        c.renew(txn);
        long n = 0;
        long sum = 0;
        if (c.get(keys.category(category), MDB_SET)) {
          do {
            sum += c.val().getLong(0);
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
