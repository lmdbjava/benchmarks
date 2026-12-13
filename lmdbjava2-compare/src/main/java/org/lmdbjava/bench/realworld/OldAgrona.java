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
import static java.nio.ByteOrder.BIG_ENDIAN;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.lmdbjava.DbiFlags.MDB_CREATE;
import static org.lmdbjava.DbiFlags.MDB_DUPFIXED;
import static org.lmdbjava.DbiFlags.MDB_DUPSORT;
import static org.lmdbjava.DirectBufferProxy.PROXY_DB;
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
import java.util.UUID;
import java.util.zip.CRC32;
import org.agrona.DirectBuffer;
import org.agrona.MutableDirectBuffer;
import org.agrona.concurrent.UnsafeBuffer;
import org.lmdbjava.Cursor;
import org.lmdbjava.CursorIterable;
import org.lmdbjava.Dbi;
import org.lmdbjava.Env;
import org.lmdbjava.KeyRange;
import org.lmdbjava.PutFlagSet;
import org.lmdbjava.Txn;

/**
 * The workloads on org.lmdbjava with Agrona {@link DirectBuffer}s ({@link
 * org.lmdbjava.DirectBufferProxy#PROXY_DB}), written as that library is best used: {@link
 * UnsafeBuffer} keys allocated once per thread, variable-length keys as a view wrapped over one
 * backing buffer to the key's length, values read with big-endian gets on the buffer the library
 * returns, and the index built with <code>putMultiple</code>.
 *
 * <p>Values are encoded into a reused staging buffer and copied by <code>put</code>, as the
 * benchmarks repository's <code>LmdbJavaAgrona</code> does: <code>reserve</code> returns a
 * read-only {@link DirectBuffer}, which would need a cast to write.
 */
public final class OldAgrona implements Store {

  static final int MAX_KEY = 511;

  Env<DirectBuffer> env;

  @SuppressWarnings("unchecked")
  final Dbi<DirectBuffer>[] dbis = new Dbi[Table.values().length];

  private Keys writerKeys;
  private final UnsafeBuffer val = new UnsafeBuffer(allocateDirect(Account.MAX_SIZE));
  private final UnsafeBuffer valView = new UnsafeBuffer(0, 0);
  private final UnsafeBuffer counterVal = new UnsafeBuffer(allocateDirect(Long.BYTES));
  private UnsafeBuffer ids;
  private final UnsafeBuffer idsView = new UnsafeBuffer(0, 0);

  @Override
  public void open(final File dir, final long mapSize) {
    env =
        Env.create(PROXY_DB)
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
  }

  Dbi<DirectBuffer> dbi(final Table t) {
    return dbis[t.ordinal()];
  }

  /** Encodes an account into the staging buffer and returns a view of its encoded bytes. */
  private DirectBuffer encode(final Account a) {
    final byte[] name = a.name().getBytes(UTF_8);
    a.encode(val, name);
    valView.wrap(val, 0, Account.size(name));
    return valView;
  }

  @Override
  public void load(final Table table, final Data data) {
    switch (table) {
      case LONG -> ingest(data.accounts, New.identity(data.num), true);
      case STRING -> loadSorted(Table.STRING, data, data.stringOrder, i -> data.stringKeys[i]);
      case UUID -> loadSorted(Table.UUID, data, data.uuidOrder, i -> Data.uuidBytes(data.uuids[i]));
      case INDEX -> buildIndex(data.categoryIds);
      case COUNTERS -> {
        try (Txn<DirectBuffer> txn = env.txnWrite()) {
          try (Cursor<DirectBuffer> c = dbi(Table.COUNTERS).openCursor(txn)) {
            for (int i = 0; i < data.num; i++) {
              counterVal.putLong(0, Data.initialCounter(i), BIG_ENDIAN);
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
    try (Txn<DirectBuffer> txn = env.txnWrite()) {
      try (Cursor<DirectBuffer> c = dbi(table).openCursor(txn)) {
        for (final int i : order) {
          c.put(writerKeys.bytes(key.apply(i)), encode(data.accounts[i]), MDB_APPEND);
        }
      }
      txn.commit();
    }
  }

  @Override
  public Check check(final Table table) {
    final CRC32 crc = new CRC32();
    long count = 0;
    try (Txn<DirectBuffer> txn = env.txnRead();
        CursorIterable<DirectBuffer> it = dbi(table).iterate(txn)) {
      for (final CursorIterable.KeyVal<DirectBuffer> kv : it) {
        crc.update(bytes(kv.key()));
        crc.update(bytes(kv.val()));
        count++;
      }
    }
    return new Check(count, crc.getValue());
  }

  private static byte[] bytes(final DirectBuffer b) {
    final byte[] out = new byte[b.capacity()];
    b.getBytes(0, out);
    return out;
  }

  @Override
  public void clear(final Table table) {
    try (Txn<DirectBuffer> txn = env.txnWrite()) {
      dbi(table).drop(txn);
      txn.commit();
    }
  }

  @Override
  public void ingest(final Account[] accounts, final int[] order, final boolean append) {
    final PutFlagSet flags = append ? MDB_APPEND : PutFlagSet.EMPTY;
    try (Txn<DirectBuffer> txn = env.txnWrite()) {
      try (Cursor<DirectBuffer> c = dbi(Table.LONG).openCursor(txn)) {
        for (final int i : order) {
          final Account a = accounts[i];
          c.put(writerKeys.id(a.id()), encode(a), flags);
        }
      }
      txn.commit();
    }
  }

  @Override
  public void upsert(final Account[] accounts, final int from, final int n) {
    final Dbi<DirectBuffer> db = dbi(Table.LONG);
    try (Txn<DirectBuffer> txn = env.txnWrite()) {
      for (int i = from; i < from + n; i++) {
        final Account a = accounts[i];
        db.put(txn, writerKeys.id(a.id()), encode(a));
      }
      txn.commit();
    }
  }

  @Override
  public void buildIndex(final long[][] categoryIds) {
    try (Txn<DirectBuffer> txn = env.txnWrite()) {
      try (Cursor<DirectBuffer> c = dbi(Table.INDEX).openCursor(txn)) {
        for (int cat = 0; cat < categoryIds.length; cat++) {
          final long[] catIds = categoryIds[cat];
          final MutableDirectBuffer vals = idBuffer(catIds.length);
          for (int j = 0; j < catIds.length; j++) {
            vals.putLong(j * Long.BYTES, catIds[j], BIG_ENDIAN);
          }
          c.putMultiple(writerKeys.category(cat), vals, catIds.length, MDB_MULTIPLE);
        }
      }
      txn.commit();
    }
  }

  /** Returns a view of <code>n</code> longs of the writer's id buffer, which grows when needed. */
  private MutableDirectBuffer idBuffer(final int n) {
    final int bytes = n * Long.BYTES;
    if (ids == null || ids.capacity() < bytes) {
      ids = new UnsafeBuffer(allocateDirect(Math.max(bytes, 64 * 1024)));
    }
    idsView.wrap(ids, 0, bytes);
    return idsView;
  }

  @Override
  public long increment(final long[] counterIds, final int from, final int n) {
    long sum = 0;
    try (Txn<DirectBuffer> txn = env.txnWrite()) {
      try (Cursor<DirectBuffer> c = dbi(Table.COUNTERS).openCursor(txn)) {
        for (int i = from; i < from + n; i++) {
          final DirectBuffer key = writerKeys.id(counterIds[i]);
          if (!c.get(key, MDB_SET_KEY)) {
            throw new IllegalStateException("No counter " + counterIds[i]);
          }
          final long next = c.val().getLong(0, BIG_ENDIAN) + 1;
          counterVal.putLong(0, next, BIG_ENDIAN);
          c.put(key, counterVal, MDB_CURRENT);
          sum += next;
        }
      }
      txn.commit();
    }
    return sum;
  }

  @Override
  public Reader reader() {
    return new AgronaReader();
  }

  @Override
  public void close() {
    env.close();
  }

  /** One thread's key buffers, allocated once and rewritten for each request. */
  static final class Keys {
    private final UnsafeBuffer id = new UnsafeBuffer(allocateDirect(Long.BYTES));
    private final UnsafeBuffer stopId = new UnsafeBuffer(allocateDirect(Long.BYTES));
    private final UnsafeBuffer uuid = new UnsafeBuffer(allocateDirect(16));
    private final UnsafeBuffer category = new UnsafeBuffer(allocateDirect(Integer.BYTES));
    private final UnsafeBuffer bytes = new UnsafeBuffer(allocateDirect(MAX_KEY));
    private final UnsafeBuffer bytesView = new UnsafeBuffer(0, 0);

    DirectBuffer id(final long v) {
      id.putLong(0, v, BIG_ENDIAN);
      return id;
    }

    DirectBuffer stopId(final long v) {
      stopId.putLong(0, v, BIG_ENDIAN);
      return stopId;
    }

    DirectBuffer uuid(final UUID u) {
      uuid.putLong(0, u.getMostSignificantBits(), BIG_ENDIAN);
      uuid.putLong(8, u.getLeastSignificantBits(), BIG_ENDIAN);
      return uuid;
    }

    DirectBuffer category(final int c) {
      category.putInt(0, c, BIG_ENDIAN);
      return category;
    }

    /** A view of the key's bytes: LMDB takes a buffer's capacity as the key's size. */
    DirectBuffer bytes(final byte[] b) {
      bytes.putBytes(0, b);
      bytesView.wrap(bytes, 0, b.length);
      return bytesView;
    }
  }

  static long digest(final DirectBuffer v) {
    return Account.digest(
        v.getInt(COUNT, BIG_ENDIAN), v.getDouble(AMOUNT, BIG_ENDIAN), v.getShort(STATUS, BIG_ENDIAN));
  }

  final class AgronaReader implements Reader {
    private final Keys keys = new Keys();
    private final Txn<DirectBuffer> txn;
    private final Cursor<DirectBuffer> indexCursor;

    AgronaReader() {
      txn = env.txnRead();
      indexCursor = dbi(Table.INDEX).openCursor(txn);
      txn.reset();
    }

    @Override
    public long lookupLong(final long[] lookupIds, final int from, final int n) {
      final Dbi<DirectBuffer> db = dbi(Table.LONG);
      txn.renew();
      try {
        long acc = 0;
        for (int i = from; i < from + n; i++) {
          final DirectBuffer v = db.get(txn, keys.id(lookupIds[i]));
          acc += v == null ? MISS : digest(v);
        }
        return acc;
      } finally {
        txn.reset();
      }
    }

    @Override
    public long lookupString(final byte[][] lookupKeys, final int from, final int n) {
      final Dbi<DirectBuffer> db = dbi(Table.STRING);
      txn.renew();
      try {
        long acc = 0;
        for (int i = from; i < from + n; i++) {
          final DirectBuffer v = db.get(txn, keys.bytes(lookupKeys[i]));
          acc += v == null ? MISS : digest(v);
        }
        return acc;
      } finally {
        txn.reset();
      }
    }

    @Override
    public long lookupUuid(final UUID[] lookupKeys, final int from, final int n) {
      final Dbi<DirectBuffer> db = dbi(Table.UUID);
      txn.renew();
      try {
        long acc = 0;
        for (int i = from; i < from + n; i++) {
          final DirectBuffer v = db.get(txn, keys.uuid(lookupKeys[i]));
          acc += v == null ? MISS : digest(v);
        }
        return acc;
      } finally {
        txn.reset();
      }
    }

    @Override
    public long rangeScan(final long startId, final long stopId) {
      final KeyRange<DirectBuffer> range = KeyRange.closed(keys.id(startId), keys.stopId(stopId));
      txn.renew();
      try {
        return sumOpen(dbi(Table.LONG), range);
      } finally {
        txn.reset();
      }
    }

    @Override
    public long prefixScan(final byte[] prefix) {
      final KeyRange<DirectBuffer> range = KeyRange.prefix(keys.bytes(prefix));
      txn.renew();
      try {
        return sumOpen(dbi(Table.STRING), range);
      } finally {
        txn.reset();
      }
    }

    private long sumOpen(final Dbi<DirectBuffer> db, final KeyRange<DirectBuffer> range) {
      long entries = 0;
      long sum = 0;
      try (CursorIterable<DirectBuffer> it = db.iterate(txn, range)) {
        for (final CursorIterable.KeyVal<DirectBuffer> kv : it) {
          entries++;
          final DirectBuffer v = kv.val();
          if (v.getShort(STATUS, BIG_ENDIAN) != 0) {
            sum += v.getInt(COUNT, BIG_ENDIAN);
          }
        }
      }
      return (entries << 32) + sum;
    }

    @Override
    public long indexQuery(final int category) {
      txn.renew();
      try {
        final Cursor<DirectBuffer> c = indexCursor;
        c.renew(txn);
        long n = 0;
        long sum = 0;
        if (c.get(keys.category(category), MDB_SET)) {
          do {
            sum += c.val().getLong(0, BIG_ENDIAN);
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
