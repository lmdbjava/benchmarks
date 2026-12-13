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
package org.lmdbjava.bench.compare;

import static org.lmdbjava.DbiFlags.MDB_CREATE;
import static org.lmdbjava.DbiFlags.MDB_INTEGERKEY;
import static org.lmdbjava.EnvFlags.MDB_NOSYNC;
import static org.lmdbjava.EnvFlags.MDB_WRITEMAP;
import static org.openjdk.jmh.annotations.Scope.Benchmark;

import java.io.File;
import java.nio.ByteBuffer;
import java.util.HashSet;
import java.util.Set;
import java.util.zip.CRC32;
import org.lmdbjava.BufferProxy;
import org.lmdbjava.Cursor;
import org.lmdbjava.Dbi;
import org.lmdbjava.DbiFlags;
import org.lmdbjava.Env;
import org.lmdbjava.EnvFlags;
import org.lmdbjava.Txn;
import org.openjdk.jmh.annotations.Param;
import org.openjdk.jmh.annotations.State;

/**
 * The org.lmdbjava (jnr-ffi, {@link ByteBuffer}) side's {@link State} members, ported from the
 * benchmarks repository's <code>CommonLmdbJava</code>.
 */
@State(Benchmark)
public class CommonOld extends Common {

  static final int POSIX_MODE = 664;

  BufferProxy<ByteBuffer> bufferProxy;
  Dbi<ByteBuffer> db;
  Env<ByteBuffer> env;

  /** Whether {@link EnvFlags#MDB_WRITEMAP} is used. */
  @Param("true")
  boolean writeMap;

  static DbiFlags[] dbiFlags(final boolean intKey) {
    return intKey ? new DbiFlags[] {MDB_CREATE, MDB_INTEGERKEY} : new DbiFlags[] {MDB_CREATE};
  }

  static EnvFlags[] envFlags(final boolean writeMap, final boolean sync) {
    final Set<EnvFlags> envFlagSet = new HashSet<>();
    if (writeMap) {
      envFlagSet.add(MDB_WRITEMAP);
    }
    if (!sync) {
      envFlagSet.add(MDB_NOSYNC);
    }
    return envFlagSet.toArray(new EnvFlags[0]);
  }

  static long mapSize(final int num, final int valSize) {
    return num * ((long) valSize) * 32L / 10L;
  }

  /**
   * Opens an environment as the original suite does.
   *
   * @param proxy buffer proxy
   * @param dir directory
   * @param mapSize map size in bytes
   * @param writeMap whether to use <code>MDB_WRITEMAP</code>
   * @param sync whether to sync, else <code>MDB_NOSYNC</code>
   * @return the environment
   */
  static Env<ByteBuffer> openEnv(
      final BufferProxy<ByteBuffer> proxy,
      final File dir,
      final long mapSize,
      final boolean writeMap,
      final boolean sync) {
    return Env.create(proxy)
        .setMapSize(mapSize)
        .setMaxDbs(1)
        .setMaxReaders(2)
        .open(dir, POSIX_MODE, envFlags(writeMap, sync));
  }

  public void setup(final String id, final boolean sync) {
    super.setup(id);
    env = openEnv(bufferProxy, tmp, mapSize(num, valSize), writeMap, sync);
    db = env.openDbi("db", dbiFlags(intKey));
  }

  /**
   * Scans the database with a cursor in a new read transaction.
   *
   * @param env environment
   * @param db database
   * @return its entry count and CRC32 of keys and values in order
   */
  static Check check(final Env<ByteBuffer> env, final Dbi<ByteBuffer> db) {
    final CRC32 c = new CRC32();
    long count = 0;
    try (Txn<ByteBuffer> txn = env.txnRead();
        Cursor<ByteBuffer> cursor = db.openCursor(txn)) {
      if (cursor.first()) {
        do {
          c.update(cursor.key());
          c.update(cursor.val());
          count++;
        } while (cursor.next());
      }
    }
    return new Check(count, c.getValue());
  }

  @Override
  public void teardown() {
    reportSpaceBeforeClose();
    env.close();
    super.teardown();
  }
}
