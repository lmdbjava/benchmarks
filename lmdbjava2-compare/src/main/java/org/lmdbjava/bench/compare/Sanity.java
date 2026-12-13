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

import java.lang.reflect.Field;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.openjdk.jmh.annotations.Benchmark;
import org.openjdk.jmh.annotations.Param;
import org.openjdk.jmh.infra.Blackhole;

/**
 * Checks, outside JMH, that each Old/New pair does the same work: runs every benchmark method of
 * both sides on small databases and compares what they read. The states also check their databases
 * against the generated data at setup, as they do in every JMH trial.
 *
 * <p>Usage: <code>java --enable-native-access=ALL-UNNAMED -Dlmdbjava.disable.checks=true -cp
 * benchmarks.jar org.lmdbjava.bench.compare.Sanity [num]</code>
 */
public final class Sanity {

  private static final Blackhole BH =
      new Blackhole(
          "Today's password is swordfish. I understand instantiating Blackholes directly is"
              + " dangerous.");

  private static int failures;

  private Sanity() {}

  public static void main(final String[] args) throws Exception {
    // Before either library's Env loads
    System.setProperty("lmdbjava.disable.checks", "true");
    final int num = args.length > 0 ? Integer.parseInt(args[0]) : 5_000;
    Common.requireChecksDisabled();

    for (final boolean intKey : new boolean[] {true, false}) {
      for (final boolean sequential : new boolean[] {true, false}) {
        for (final boolean valRandom : new boolean[] {false, true}) {
          standard(num, intKey, sequential, valRandom);
        }
      }
    }
    for (final boolean intKey : new boolean[] {true, false}) {
      cursorIterable(num, intKey);
    }
    ops(num);
    originalTxnValIsEmpty(num);

    if (failures > 0) {
      System.out.println("FAILED: " + failures + " mismatches");
      System.exit(1);
    }
    System.out.println("Sanity checks passed");
  }

  /** Runs the standard suite's methods on both sides and compares the hashes they compute. */
  private static void standard(
      final int num, final boolean intKey, final boolean sequential, final boolean valRandom)
      throws Exception {
    final Map<String, Object> params =
        Map.of(
            "num", num, "intKey", intKey, "sequential", sequential, "valRandom", valRandom);
    final String label = "Standard " + params;
    final Map<String, Long> old =
        standardSide(new StandardOld(), StandardOld.Reader.class, StandardOld.Writer.class, params);
    final Map<String, Long> neu =
        standardSide(new StandardNew(), StandardNew.Reader.class, StandardNew.Writer.class, params);
    compare(label, old, neu);
    // readCrc hashes keys then values in order, as the setup check does
    final StandardOld.Reader probe = newState(StandardOld.Reader.class, params);
    probe.keys = Common.keys(num, sequential);
    probe.keySize = intKey ? Integer.BYTES : Common.STRING_KEY_LENGTH;
    final long expected = probe.expected().crc();
    require(label + " readCrc against the generated data", expected, old.get("readCrc"));
  }

  private static Map<String, Long> standardSide(
      final Object bench,
      final Class<?> readerClass,
      final Class<?> writerClass,
      final Map<String, Object> params)
      throws Exception {
    final Map<String, Long> out = new LinkedHashMap<>();
    final String side = bench.getClass().getSimpleName();
    final Object reader = newState(readerClass, params);
    call(reader, "init", "sanity-" + side + "-reader");
    for (final Method m : benchmarks(bench.getClass())) {
      if (m.getParameterTypes()[0] != readerClass) {
        continue;
      }
      m.invoke(bench, reader, BH);
      switch (m.getName()) {
        case "readCrc" -> out.put(m.getName(), ((java.util.zip.Checksum) get(reader, "crc")).getValue());
        case "readXxh64" ->
            out.put(
                m.getName(),
                ((net.jpountz.xxhash.StreamingXXHash64) get(reader, "xxh")).getValue());
        default -> out.put(m.getName(), 0L);
      }
    }
    call(reader, "teardown");
    final Object writer = newState(writerClass, params);
    for (int i = 0; i < 2; i++) {
      call(writer, "init", "sanity-" + side + "-writer");
      bench.getClass().getMethod("write", writerClass, Blackhole.class).invoke(bench, writer, BH);
      // The first teardown checks what was written against the generated data
      call(writer, "teardown");
    }
    out.put("write", 0L);
    return out;
  }

  /** Iterates every range on both sides and compares the entries each saw. */
  private static void cursorIterable(final int num, final boolean intKey) throws Exception {
    final Map<String, Object> params = Map.of("num", num, "intKey", intKey);
    final String label = "CursorIterable " + params;
    final Map<String, Long> old = new LinkedHashMap<>();
    final Map<String, Long> neu = new LinkedHashMap<>();

    final CursorIterableOld.Reader o = newState(CursorIterableOld.Reader.class, params);
    o.init("sanity-CursorIterableOld");
    final CursorIterableOld ob = new CursorIterableOld();
    for (final var e : CursorIterableOld.ranges(o).entrySet()) {
      final Common.Check c = CursorIterableOld.check(o, e.getValue());
      old.put(e.getKey() + ".count", c.count());
      old.put(e.getKey() + ".crc", c.crc());
      CursorIterableOld.class
          .getMethod(e.getKey(), CursorIterableOld.Reader.class, Blackhole.class)
          .invoke(ob, o, BH);
    }
    o.teardown();

    final CursorIterableNew.Reader n = newState(CursorIterableNew.Reader.class, params);
    n.init("sanity-CursorIterableNew");
    final CursorIterableNew nb = new CursorIterableNew();
    for (final var e : CursorIterableNew.ranges(n).entrySet()) {
      final Common.Check c = CursorIterableNew.check(n, e.getValue());
      neu.put(e.getKey() + ".count", c.count());
      neu.put(e.getKey() + ".crc", c.crc());
      CursorIterableNew.class
          .getMethod(e.getKey(), CursorIterableNew.Reader.class, Blackhole.class)
          .invoke(nb, n, BH);
    }
    n.teardown();

    final List<String> benchNames =
        benchmarks(CursorIterableOld.class).stream().map(Method::getName).toList();
    require(label + " ranges cover every benchmark", benchNames.size(), old.size() / 2);
    compare(label, old, neu);
    System.out.println("  " + label + " counts " + counts(old));
  }

  private static Map<String, Long> counts(final Map<String, Long> m) {
    final Map<String, Long> out = new LinkedHashMap<>();
    m.forEach(
        (k, v) -> {
          if (k.endsWith(".count")) {
            out.put(k.substring(0, k.length() - 6), v);
          }
        });
    return out;
  }

  /** Runs each single-operation benchmark on both sides and compares the sum of its results. */
  private static void ops(final int num) throws Exception {
    final Map<String, Object> params = Map.of("num", num);
    // Past OpsData.BATCH, so the put benchmarks abort and begin their transaction
    final int calls = OpsData.BATCH * 2 + 7;
    final Map<String, Long> old = opsSide(new OpsOld(), params, calls);
    final Map<String, Long> neu = opsSide(new OpsNew(), params, calls);
    final List<String> oldNames = new ArrayList<>(old.keySet());
    final List<String> newNames = new ArrayList<>(neu.keySet());
    require("Ops benchmark names", oldNames, newNames);
    compare("Ops " + params, old, neu);
  }

  private static Map<String, Long> opsSide(
      final Object bench, final Map<String, Object> params, final int calls) throws Exception {
    final Map<String, Long> out = new LinkedHashMap<>();
    final String side = bench.getClass().getSimpleName();
    for (final Method m : benchmarks(bench.getClass())) {
      final Object state = newState(m.getParameterTypes()[0], params);
      call(state, "open", "sanity-" + side + "-" + m.getName());
      final boolean writer = state.getClass().getSimpleName().equals("Writer");
      if (writer) {
        call(state, "begin");
      }
      long sum = 0;
      for (int i = 0; i < calls; i++) {
        final Object r = m.invoke(bench, state);
        sum += switch (r) {
          case null -> 0;
          case Integer v -> v;
          case Long v -> v;
          case Boolean v -> v ? 1 : 0;
          default -> throw new IllegalStateException("Unexpected result " + r);
        };
      }
      if (writer) {
        call(state, "end");
      }
      call(state, "close");
      out.put(m.getName(), sum);
    }
    return out;
  }

  /**
   * Shows that the original suite's <code>txn.val()</code> does not see what the cursor read: in
   * org.lmdbjava a cursor has its own key and value holder.
   */
  private static void originalTxnValIsEmpty(final int num) throws Exception {
    final StandardOld.Reader r = newState(StandardOld.Reader.class, Map.of("num", num));
    r.init("sanity-txn-val");
    r.c.seek(org.lmdbjava.SeekOp.MDB_FIRST);
    System.out.println(
        "  Original suite's txn.val() after a cursor read holds "
            + r.txn.val().remaining()
            + " bytes; the cursor's val() holds "
            + r.c.val().remaining());
    r.teardown();
  }

  private static void compare(
      final String label, final Map<String, Long> old, final Map<String, Long> neu) {
    require(label + " names", old.keySet(), neu.keySet());
    for (final var e : old.entrySet()) {
      require(label + " " + e.getKey(), e.getValue(), neu.get(e.getKey()));
    }
    System.out.println("ok " + label + ": " + old.size() + " results match");
  }

  private static void require(final String what, final Object expected, final Object actual) {
    if (!Objects.equals(expected, actual)) {
      failures++;
      System.out.println("MISMATCH " + what + ": old/expected " + expected + ", new " + actual);
    }
  }

  private static List<Method> benchmarks(final Class<?> c) {
    final List<Method> out = new ArrayList<>();
    for (final Method m : c.getMethods()) {
      if (m.isAnnotationPresent(Benchmark.class)) {
        out.add(m);
      }
    }
    out.sort(Comparator.comparing(Method::getName));
    return out;
  }

  /** Creates a state with each {@link Param} at its first declared value, or as given. */
  @SuppressWarnings("unchecked")
  private static <T> T newState(final Class<?> c, final Map<String, Object> params)
      throws Exception {
    final var ctor = c.getDeclaredConstructor();
    ctor.setAccessible(true);
    final Object state = ctor.newInstance();
    for (Class<?> k = c; k != Object.class; k = k.getSuperclass()) {
      for (final Field f : k.getDeclaredFields()) {
        final Param p = f.getAnnotation(Param.class);
        if (p == null) {
          continue;
        }
        f.setAccessible(true);
        final Object given = params.get(f.getName());
        final String value = given != null ? given.toString() : p.value()[0];
        if (f.getType() == int.class) {
          f.setInt(state, Integer.parseInt(value));
        } else if (f.getType() == boolean.class) {
          f.setBoolean(state, Boolean.parseBoolean(value));
        } else {
          f.set(state, value);
        }
      }
    }
    return (T) state;
  }

  private static Object get(final Object target, final String field) throws Exception {
    for (Class<?> k = target.getClass(); k != Object.class; k = k.getSuperclass()) {
      try {
        final Field f = k.getDeclaredField(field);
        f.setAccessible(true);
        return f.get(target);
      } catch (final NoSuchFieldException e) {
        // Look in the superclass
      }
    }
    throw new NoSuchFieldException(field);
  }

  /** Calls the most derived method of this name and arity, as a virtual call would. */
  private static Object call(final Object target, final String name, final Object... args)
      throws Exception {
    for (Class<?> k = target.getClass(); k != Object.class; k = k.getSuperclass()) {
      for (final Method m : k.getDeclaredMethods()) {
        if (m.getName().equals(name)
            && m.getParameterCount() == args.length
            && (args.length == 0 || m.getParameterTypes()[0] == args[0].getClass())) {
          m.setAccessible(true);
          try {
            return m.invoke(target, args);
          } catch (final InvocationTargetException e) {
            if (e.getCause() instanceof Exception x) {
              throw x;
            }
            throw e;
          }
        }
      }
    }
    throw new NoSuchMethodException(name + Arrays.toString(args));
  }
}
