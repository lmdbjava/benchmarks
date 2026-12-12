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
package org.lmdbjava;

import static org.lmdbjava.bench.ffm.Bindings.MDB_FIRST;
import static org.lmdbjava.bench.ffm.Bindings.MDB_NEXT;
import static org.lmdbjava.bench.ffm.Bindings.MDB_NOSUBDIR;
import static org.lmdbjava.bench.ffm.Bindings.MDB_NOTFOUND;
import static org.lmdbjava.bench.ffm.Bindings.MDB_NOTLS;
import static org.lmdbjava.bench.ffm.Bindings.MDB_RDONLY;
import static org.lmdbjava.bench.ffm.Bindings.VALUE_BYTES;
import static org.lmdbjava.bench.ffm.Bindings.check;

import java.nio.file.Path;
import jnr.ffi.Memory;
import jnr.ffi.Pointer;
import org.lmdbjava.bench.ffm.Bindings;

/** Through lmdbjava's jnr-ffi bindings, with direct memory so no argument is copied. */
public final class JnrOps implements Bindings.Ops {
  private final Library.Lmdb lib = Library.LIB;
  private final Pointer slot = Memory.allocateDirect(Library.RUNTIME, 8);
  private final Pointer key = val(4);
  private final Pointer keyB = val(4);
  private final Pointer data = Memory.allocateDirect(Library.RUNTIME, 16);
  private final Pointer cursorKey = Memory.allocateDirect(Library.RUNTIME, 16);
  private final long env;
  private final int dbi;
  private final long txn;
  private final long cursor;

  /**
   * Creates and fills an environment.
   *
   * @param file environment file
   * @param entries number of keys
   */
  public JnrOps(final Path file, final int entries) {
    check(lib.mdb_env_create(slot), "mdb_env_create");
    env = slot.getLong(0);
    check(lib.mdb_env_set_mapsize(env, 256L << 20), "mdb_env_set_mapsize");
    check(lib.mdb_env_set_maxreaders(env, 8), "mdb_env_set_maxreaders");
    check(lib.mdb_env_open(env, file.toString(), MDB_NOSUBDIR | MDB_NOTLS, 0664), "open");
    check(lib.mdb_txn_begin(env, 0, 0, slot), "mdb_txn_begin");
    final long write = slot.getLong(0);
    check(lib.mdb_dbi_open(write, null, 0, slot), "mdb_dbi_open");
    dbi = slot.getInt(0);
    final Pointer value = val(VALUE_BYTES);
    for (int i = 0; i < entries; i++) {
      setKey(key, i);
      check(lib.mdb_put(write, dbi, key, value, 0), "mdb_put");
    }
    check(lib.mdb_txn_commit(write), "mdb_txn_commit");
    check(lib.mdb_txn_begin(env, 0, MDB_RDONLY, slot), "mdb_txn_begin");
    txn = slot.getLong(0);
    check(lib.mdb_cursor_open(txn, dbi, slot), "mdb_cursor_open");
    cursor = slot.getLong(0);
  }

  private static Pointer val(final int size) {
    final Pointer bytes = Memory.allocateDirect(Library.RUNTIME, size);
    final Pointer val = Memory.allocateDirect(Library.RUNTIME, 16);
    val.putLong(0, size);
    val.putAddress(8, bytes.address());
    return val;
  }

  private static void setKey(final Pointer val, final int k) {
    val.getPointer(8).putInt(0, Integer.reverseBytes(k));
  }

  @Override
  public int get(final int k) {
    setKey(key, k);
    final int rc = lib.mdb_get(txn, dbi, key, data);
    return rc + (int) data.getLong(0);
  }

  @Override
  public int cursorNext() {
    int rc = lib.mdb_cursor_get(cursor, cursorKey, data, MDB_NEXT);
    if (rc == MDB_NOTFOUND) {
      rc = lib.mdb_cursor_get(cursor, cursorKey, data, MDB_FIRST);
    }
    return rc + (int) data.getLong(0);
  }

  @Override
  public int txnBeginAbort() {
    final int rc = lib.mdb_txn_begin(env, 0, MDB_RDONLY, slot);
    lib.mdb_txn_abort(slot.getLong(0));
    return rc;
  }

  @Override
  public int cmp(final int a, final int b) {
    setKey(key, a);
    setKey(keyB, b);
    return lib.mdb_cmp(txn, dbi, key, keyB);
  }

  @Override
  public void close() {
    lib.mdb_cursor_close(cursor);
    lib.mdb_txn_abort(txn);
    lib.mdb_env_close(env);
  }
}
