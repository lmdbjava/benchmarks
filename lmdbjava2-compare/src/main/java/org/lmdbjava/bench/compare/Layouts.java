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

import static java.lang.foreign.ValueLayout.JAVA_INT_UNALIGNED;
import static java.nio.ByteOrder.BIG_ENDIAN;
import static java.nio.ByteOrder.LITTLE_ENDIAN;

import java.lang.foreign.ValueLayout;

/** Int layouts matching the byte orders the {@link java.nio.ByteBuffer} side reads and writes. */
final class Layouts {

  /** A big-endian int, as a {@link java.nio.ByteBuffer} reads by default. */
  static final ValueLayout.OfInt BE_INT = JAVA_INT_UNALIGNED.withOrder(BIG_ENDIAN);

  /** A little-endian int, as the old side's key buffers are written. */
  static final ValueLayout.OfInt LE_INT = JAVA_INT_UNALIGNED.withOrder(LITTLE_ENDIAN);

  private Layouts() {}
}
