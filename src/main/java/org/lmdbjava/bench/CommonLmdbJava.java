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
package org.lmdbjava.bench;

import static java.lang.Boolean.TRUE;
import static java.lang.System.setProperty;
import static org.lmdbjava.DbiFlags.MDB_CREATE;
import static org.lmdbjava.DbiFlags.MDB_INTEGERKEY;
import static org.lmdbjava.Env.DISABLE_CHECKS_PROP;
import static org.lmdbjava.Env.create;
import static org.lmdbjava.EnvFlags.MDB_NOSYNC;
import static org.lmdbjava.EnvFlags.MDB_WRITEMAP;
import static org.openjdk.jmh.annotations.Scope.Benchmark;

import java.io.IOException;
import java.lang.reflect.Method;
import java.util.HashSet;
import java.util.Set;

import org.lmdbjava.BufferProxy;
import org.lmdbjava.Dbi;
import org.lmdbjava.DbiFlags;
import org.lmdbjava.Env;
import org.lmdbjava.EnvFlags;
import org.openjdk.jmh.annotations.Param;
import org.openjdk.jmh.annotations.State;
import org.openjdk.jmh.infra.BenchmarkParams;

/**
 * Additional {@link State} members used by LmdbJava benchmarks.
 *
 * @param <T> buffer type
 */
@State(Benchmark)
public class CommonLmdbJava<T> extends Common {

  static final int POSIX_MODE = 664;

  BufferProxy<T> bufferProxy;
  Dbi<T> db;
  Env<T> env;

  /**
   * Whether {@link EnvFlags#MDB_WRITEMAP} is used.
   */
  @Param("true")
  boolean writeMap;

  static {
    setProperty(DISABLE_CHECKS_PROP, TRUE.toString());
  }

  static final DbiFlags[] dbiFlags(final boolean intKey) {
    final DbiFlags[] flags;
    if (intKey) {
      flags = new DbiFlags[]{MDB_CREATE, MDB_INTEGERKEY};
    } else {
      flags = new DbiFlags[]{MDB_CREATE};
    }
    return flags;
  }

  static final EnvFlags[] envFlags(final boolean writeMap, final boolean sync) {
    final Set<EnvFlags> envFlagSet = new HashSet<>();
    if (writeMap) {
      envFlagSet.add(MDB_WRITEMAP);
    }
    if (!sync) {
      envFlagSet.add(MDB_NOSYNC);
    }
    final EnvFlags[] envFlags = new EnvFlags[envFlagSet.size()];
    envFlagSet.toArray(envFlags);
    return envFlags;
  }

  static final long mapSize(final int num, final int valSize) {
    return num * ((long) valSize) * 32L / 10L;
  }

  public void setup(final BenchmarkParams b, final boolean sync) throws
      IOException {
    super.setup(b);
    final EnvFlags[] envFlags = envFlags(writeMap, sync);
    env = create(bufferProxy)
        .setMapSize(mapSize(num, valSize))
        .setMaxDbs(1)
        .setMaxReaders(2)
        .open(tmp, POSIX_MODE, envFlags);

    db = openDbi(env, dbiFlags(intKey));
  }

  /**
   * Opens the database the way each LmdbJava version recommends: the
   * {@code Env.dbiBuilder()} builder with its default comparator where it
   * exists, the {@code Env.createDbi()} builder of earlier 0.10 snapshots,
   * otherwise {@link Env#openDbi(String, DbiFlags...)}.
   */
  static <T> Dbi<T> openDbi(final Env<T> env, final DbiFlags[] flags) {
    final Dbi<T> built = openWithBuilder(env, flags, "dbiBuilder", "name",
                                         "defaultComparator", "flags");
    if (built != null) {
      return built;
    }
    final Dbi<T> created = openWithBuilder(env, flags, "createDbi",
                                           "setDbName", "withDefaultComparator",
                                           "setDbiFlags");
    return created != null ? created : env.openDbi("db", flags);
  }

  @SuppressWarnings("unchecked")
  private static <T> Dbi<T> openWithBuilder(final Env<T> env,
                                            final DbiFlags[] flags,
                                            final String start,
                                            final String name,
                                            final String comparator,
                                            final String setFlags) {
    final Method builderMethod;
    try {
      builderMethod = Env.class.getMethod(start);
    } catch (final NoSuchMethodException e) {
      return null;
    }
    try {
      final Object builder = builderMethod.invoke(env);
      final Object named = builder.getClass()
          .getMethod(name, String.class).invoke(builder, "db");
      final Object compared = named.getClass()
          .getMethod(comparator).invoke(named);
      final Object flagged = compared.getClass()
          .getMethod(setFlags, DbiFlags[].class)
          .invoke(compared, (Object) flags);
      return (Dbi<T>) flagged.getClass().getMethod("open").invoke(flagged);
    } catch (final ReflectiveOperationException e) {
      throw new IllegalStateException("Cannot open Dbi via " + start + "()", e);
    }
  }

  @Override
  public void teardown() throws IOException {
    reportSpaceBeforeClose();
    env.close();
    super.teardown();
  }
}
