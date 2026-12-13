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
 * A table's entry count and CRC32 of its keys and values in LMDB's order, to check that every style
 * stores the same entries.
 *
 * @param count entries
 * @param crc CRC32 of each key's then value's bytes, in cursor order
 */
public record Check(long count, long crc) {

  /**
   * Throws unless this matches the expected check.
   *
   * @param expected the expected check
   * @param what what is checked, for the message
   */
  void require(final Check expected, final String what) {
    if (!equals(expected)) {
      throw new IllegalStateException(what + ": found " + this + ", expected " + expected);
    }
  }
}
