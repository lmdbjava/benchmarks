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

/**
 * The named databases of the real-world environment. Every style opens all of them, with the same
 * flags.
 */
public enum Table {
  /** Accounts by 8-byte big-endian id. */
  LONG("accounts_by_id"),
  /** Accounts by UTF-8 string key. */
  STRING("accounts_by_name"),
  /** Accounts by 16-byte UUID. */
  UUID("accounts_by_uuid"),
  /**
   * Secondary index: 4-byte big-endian category to 8-byte big-endian ids, <code>MDB_DUPSORT
   * </code> and <code>MDB_DUPFIXED</code>.
   */
  INDEX("ids_by_category"),
  /** 8-byte big-endian id to an 8-byte big-endian counter. */
  COUNTERS("counters");

  final String dbName;

  Table(final String dbName) {
    this.dbName = dbName;
  }
}
