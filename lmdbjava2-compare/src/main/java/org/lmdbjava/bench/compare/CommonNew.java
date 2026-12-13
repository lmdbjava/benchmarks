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

import static org.lmdbjava2.DbiFlags.MDB_CREATE;
import static org.lmdbjava2.DbiFlags.MDB_INTEGERKEY;
import static org.lmdbjava2.EnvFlags.MDB_NOSYNC;
import static org.lmdbjava2.EnvFlags.MDB_WRITEMAP;
import static org.openjdk.jmh.annotations.Scope.Benchmark;

import java.io.File;
import java.lang.foreign.Arena;
import java.util.HashSet;
import java.util.Set;
import java.util.zip.CRC32;
import org.lmdbjava2.Cursor;
import org.lmdbjava2.Dbi;
import org.lmdbjava2.DbiFlags;
import org.lmdbjava2.Env;
import org.lmdbjava2.EnvFlags;
import org.lmdbjava2.Txn;
import org.openjdk.jmh.annotations.Param;
import org.openjdk.jmh.annotations.State;

/**
 * The org.lmdbjava2 (Foreign Function and Memory, {@link java.lang.foreign.MemorySegment}) side's
 * {@link State} members: the same environment and database as {@link CommonOld}, opened through
 * org.lmdbjava2 with its default comparator.
 */
@State(Benchmark)
public class CommonNew extends Common {

  Arena arena;
  Dbi db;
  Env env;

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

  /**
   * Opens an environment with the settings {@link CommonOld#openEnv} uses.
   *
   * @param arena shared arena for the environment
   * @param dir directory
   * @param mapSize map size in bytes
   * @param writeMap whether to use <code>MDB_WRITEMAP</code>
   * @param sync whether to sync, else <code>MDB_NOSYNC</code>
   * @return the environment
   */
  static Env openEnv(
      final Arena arena,
      final File dir,
      final long mapSize,
      final boolean writeMap,
      final boolean sync) {
    return Env.create(arena)
        .setMapSize(mapSize)
        .setMaxDbs(1)
        .setMaxReaders(2)
        .setFilePermissions(CommonOld.POSIX_MODE)
        .setEnvFlags(envFlags(writeMap, sync))
        .open(dir.toPath());
  }

  /**
   * Opens a database with the default comparator.
   *
   * @param env environment
   * @param name name
   * @param intKey whether to add <code>MDB_INTEGERKEY</code>
   * @return the database
   */
  static Dbi openDbi(final Env env, final String name, final boolean intKey) {
    return env.createDbi()
        .setDbName(name)
        .withDefaultComparator()
        .setDbiFlags(dbiFlags(intKey))
        .open();
  }

  public void setup(final String id, final boolean sync) {
    super.setup(id);
    arena = Arena.ofShared();
    env = openEnv(arena, tmp, CommonOld.mapSize(num, valSize), writeMap, sync);
    db = openDbi(env, "db", intKey);
  }

  /**
   * Scans the database with a cursor in a new read transaction.
   *
   * @param env environment
   * @param db database
   * @return its entry count and CRC32 of keys and values in order
   */
  static Check check(final Env env, final Dbi db) {
    final CRC32 c = new CRC32();
    long count = 0;
    try (Txn txn = env.txnRead();
        Cursor cursor = db.openCursor(txn)) {
      if (cursor.first()) {
        do {
          c.update(cursor.key().asByteBuffer());
          c.update(cursor.val().asByteBuffer());
          count++;
        } while (cursor.next());
      }
    }
    return new Check(count, c.getValue());
  }

  /** Closes the environment, then its arena. */
  static void close(final Env env, final Arena arena) {
    env.close();
    arena.close();
  }

  @Override
  public void teardown() {
    reportSpaceBeforeClose();
    close(env, arena);
    super.teardown();
  }
}
