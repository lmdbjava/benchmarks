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

import static java.lang.System.getProperty;

import java.io.File;
import java.util.ArrayList;
import java.util.List;
import org.openjdk.jmh.annotations.Level;
import org.openjdk.jmh.annotations.Param;
import org.openjdk.jmh.annotations.Scope;
import org.openjdk.jmh.annotations.State;
import org.openjdk.jmh.annotations.TearDown;
import org.openjdk.jmh.infra.BenchmarkParams;

/**
 * The superclass of every real-world benchmark state: the style, the data, and the style's {@link
 * Store} opened on a fresh directory with the tables the benchmark needs loaded and checked
 * against the data.
 */
@State(Scope.Benchmark)
public class World {

  /** System property naming the directory the databases are created under. */
  public static final String DIR_PROP = "lmdbjava.bench.dir";

  /** The four ways of writing the workloads; see the README. */
  @Param({"OldBB", "OldAgrona", "New", "NewNaive"})
  public String style;

  /** Accounts in the tables. */
  @Param("1000000")
  public int num;

  Data data;
  Store store;
  private File dir;
  private final List<Store.Reader> readers = new ArrayList<>();
  private int next;

  /**
   * Creates a style's store.
   *
   * @param style the style's name
   * @return the store, not yet open
   */
  static Store store(final String style) {
    return switch (style) {
      case "OldBB" -> new OldBB();
      case "OldAgrona" -> new OldAgrona();
      case "New" -> new New();
      case "NewNaive" -> new NewNaive();
      default -> throw new IllegalArgumentException("Unknown style " + style);
    };
  }

  /**
   * Returns the directory databases go under: {@value #DIR_PROP}, or <code>target/db</code> under
   * the working directory.
   *
   * @return the directory
   */
  static File benchRoot() {
    final String d = getProperty(DIR_PROP);
    return d != null ? new File(d) : new File(getProperty("user.dir"), "target/db");
  }

  static void rmdir(final File file) {
    final File[] files = file.listFiles();
    if (files != null) {
      for (final File f : files) {
        rmdir(f);
      }
    }
    if (file.exists() && !file.delete()) {
      throw new IllegalStateException("Cannot delete " + file);
    }
  }

  /**
   * Generates the data, opens the store and loads and checks the tables.
   *
   * @param b the benchmark, whose id names the directory
   * @param tables tables to load
   */
  void open(final BenchmarkParams b, final Table... tables) {
    if (org.lmdbjava.Env.SHOULD_CHECK || org.lmdbjava2.Env.SHOULD_CHECK) {
      throw new IllegalStateException("Run with -Dlmdbjava.disable.checks=true");
    }
    final File root = new File(benchRoot(), "lmdbjava-realworld");
    rmdir(root);
    dir = new File(root, b.id());
    if (!dir.mkdirs()) {
      throw new IllegalStateException("Cannot mkdir " + dir);
    }
    data = new Data(num);
    store = store(style);
    store.open(dir, Store.mapSize(num));
    for (final Table t : tables) {
      store.load(t, data);
      check(t);
    }
  }

  /** Throws unless a table holds what the data says it should. */
  void check(final Table t) {
    store.check(t).require(data.expected(t), style + " " + t);
  }

  /**
   * Returns a new reader, closed with the store.
   *
   * @return the reader
   */
  Store.Reader reader() {
    final Store.Reader r = store.reader();
    synchronized (readers) {
      readers.add(r);
    }
    return r;
  }

  /**
   * Returns the index of the first of the next <code>n</code> requests: consecutive runs of the
   * precomputed sequences, starting again at 0 rather than running past their end.
   *
   * @param n requests
   * @return index of the first
   */
  final int take(final int n) {
    if (next + n > Data.REQUESTS) {
      next = 0;
    }
    final int from = next;
    next += n;
    return from;
  }

  @TearDown(Level.Trial)
  public void close() {
    for (final Store.Reader r : readers) {
      r.close();
    }
    readers.clear();
    store.close();
    rmdir(dir.getParentFile());
  }
}
