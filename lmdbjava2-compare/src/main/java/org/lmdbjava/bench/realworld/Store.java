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

import java.io.File;
import java.util.UUID;

/**
 * One style's code for every workload: an environment with the {@link Table}s open, written by one
 * thread at a time, and a {@link Reader} for each thread that reads.
 *
 * <p>Every implementation opens its environment with the same settings ({@link #MAX_READERS},
 * <code>MDB_NOTLS</code>, <code>MDB_NOSYNC</code>, <code>MDB_WRITEMAP</code>) and returns the same
 * results for the same requests, which the tests check.
 */
public interface Store extends AutoCloseable {

  /** Reader slots: room for every benchmark thread. */
  int MAX_READERS = 64;

  /** Named databases. */
  int MAX_DBS = Table.values().length;

  /** POSIX mode of the database files. */
  int POSIX_MODE = 0664;

  /**
   * Map size for <code>num</code> accounts in every table at once, with room to rewrite them.
   *
   * @param num accounts
   * @return bytes
   */
  static long mapSize(final int num) {
    return Math.max(256L << 20, (long) num * 2_048);
  }

  /**
   * Opens the environment in a directory and every table in it.
   *
   * @param dir directory, which must exist
   * @param mapSize map size in bytes
   */
  void open(File dir, long mapSize);

  /**
   * Loads a table from the data, in key order, in one write transaction. Setup only.
   *
   * @param table the table
   * @param data the data
   */
  void load(Table table, Data data);

  /**
   * Reads a table in a new read transaction. Setup and tests only.
   *
   * @param table the table
   * @return its count and CRC32 of keys and values in order
   */
  Check check(Table table);

  /**
   * Empties a table. Setup only.
   *
   * @param table the table
   */
  void clear(Table table);

  /**
   * Bulk load: stores accounts in {@link Table#LONG} in one write transaction.
   *
   * @param accounts the accounts
   * @param order indexes of the accounts in the order to store them
   * @param append whether the order is the key order, so <code>MDB_APPEND</code> may be used
   */
  void ingest(Account[] accounts, int[] order, boolean append);

  /**
   * Small transaction: stores <code>n</code> accounts in {@link Table#LONG}, replacing what is
   * there, and commits.
   *
   * @param accounts accounts to store
   * @param from index of the first
   * @param n number to store
   */
  void upsert(Account[] accounts, int from, int n);

  /**
   * Builds {@link Table#INDEX} in one write transaction, each category's ids in one put.
   *
   * @param categoryIds ids of each category, ascending
   */
  void buildIndex(long[][] categoryIds);

  /**
   * Read-modify-write: in one write transaction, increments the counters of <code>n</code> ids in
   * {@link Table#COUNTERS}.
   *
   * @param ids ids, all present
   * @param from index of the first
   * @param n number to increment
   * @return the sum of the new counter values
   */
  long increment(long[] ids, int from, int n);

  /**
   * Returns a reader for the calling thread, with a reset read transaction that each request
   * renews and resets.
   *
   * @return the reader, which must be closed
   */
  Reader reader();

  @Override
  void close();

  /** One thread's read requests. Each runs in the reader's renewed read transaction. */
  interface Reader extends AutoCloseable {

    /**
     * Looks up accounts by id and digests three fields of each one found.
     *
     * @param ids ids
     * @param from index of the first
     * @param n number to look up
     * @return the sum of {@link Account#digest} of each hit and {@link Account#MISS} of each miss
     */
    long lookupLong(long[] ids, int from, int n);

    /**
     * As {@link #lookupLong}, by UTF-8 string key.
     *
     * @param keys keys
     * @param from index of the first
     * @param n number to look up
     * @return as {@link #lookupLong}
     */
    long lookupString(byte[][] keys, int from, int n);

    /**
     * As {@link #lookupLong}, by UUID.
     *
     * @param keys keys
     * @param from index of the first
     * @param n number to look up
     * @return as {@link #lookupLong}
     */
    long lookupUuid(UUID[] keys, int from, int n);

    /**
     * Sums the count field of the open accounts (status not 0) with ids from <code>startId</code>
     * to <code>stopId</code> inclusive.
     *
     * @param startId first id
     * @param stopId last id
     * @return entries read times 2^32 plus the sum
     */
    long rangeScan(long startId, long stopId);

    /**
     * As {@link #rangeScan}, over the accounts whose string key starts with <code>prefix</code>.
     *
     * @param prefix the prefix
     * @return as {@link #rangeScan}
     */
    long prefixScan(byte[] prefix);

    /**
     * Reads every id of a category of {@link Table#INDEX}.
     *
     * @param category the category
     * @return ids read times 2^32 plus their sum
     */
    long indexQuery(int category);

    @Override
    void close();
  }
}
