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

import java.io.File;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.SplittableRandom;
import java.util.zip.CRC32;

/**
 * The single-operation suite's data, shared by {@link OpsOld} and {@link OpsNew}.
 *
 * <p>The database holds <code>num</code> entries with the even keys 0, 2, ... 2(num - 1), stored
 * as 4-byte little-endian <code>MDB_INTEGERKEY</code> keys, and values of <code>valSize</code>
 * bytes that start with the key as a big-endian int and are zero after it. Odd keys are therefore
 * misses that lie inside the key range, so <code>MDB_SET_RANGE</code> on one moves to the next
 * key. Both sides read each key and value they touch as two big-endian ints and fold them into the
 * result (see <code>consume</code>), so neither side's reads can be elided and both do the same
 * work.
 */
final class OpsData {

  /** Puts in one write transaction before the put benchmarks abort it and begin another. */
  static final int BATCH = 10_000;

  /** Length of the precomputed random key sequences: a power of two. */
  static final int RANDOM_KEYS = 1 << 16;

  final int num;
  final int valSize;

  /** Random present (even) keys. */
  final int[] hits;

  /** Random absent (odd) keys, each below the last key so <code>MDB_SET_RANGE</code> finds one. */
  final int[] misses;

  final File dir;

  OpsData(final int num, final int valSize, final String id) {
    if (num < 2) {
      throw new IllegalArgumentException("num must be at least 2");
    }
    this.num = num;
    this.valSize = valSize;
    final SplittableRandom random = new SplittableRandom(Common.SEED);
    hits = new int[RANDOM_KEYS];
    misses = new int[RANDOM_KEYS];
    for (int i = 0; i < RANDOM_KEYS; i++) {
      hits[i] = 2 * random.nextInt(num);
      misses[i] = 2 * random.nextInt(num - 1) + 1;
    }
    final File root = new File(Common.BENCH_ROOT, "lmdbjava-ops-scratch");
    Common.rmdir(root);
    dir = new File(root, id);
    if (!dir.mkdirs()) {
      throw new IllegalStateException("Cannot mkdir " + dir);
    }
  }

  /** Map size: room for the entries plus every append batch, with slack. */
  long mapSize() {
    return Math.max(64L << 20, (long) (num + BATCH) * (valSize + 64) * 4);
  }

  /** The first key the append benchmark puts: after every stored key. */
  int firstAppendKey() {
    return 2 * num;
  }

  /** Removes the database directory. */
  void delete() {
    Common.rmdir(dir.getParentFile());
  }

  /**
   * Returns the check the loaded database must pass: count, and CRC32 of keys and values in order.
   *
   * @return the expected check
   */
  Common.Check expected() {
    final CRC32 c = new CRC32();
    final ByteBuffer k = ByteBuffer.allocate(Integer.BYTES).order(ByteOrder.LITTLE_ENDIAN);
    final ByteBuffer v = ByteBuffer.allocate(valSize);
    for (int i = 0; i < num; i++) {
      k.clear();
      k.putInt(2 * i).flip();
      v.clear();
      v.putInt(0, 2 * i);
      c.update(k);
      c.update(v);
    }
    return new Common.Check(num, c.getValue());
  }
}
