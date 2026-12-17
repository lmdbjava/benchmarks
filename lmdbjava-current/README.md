# Benchmarks of the Current LmdbJava API

Per-operation and iterator benchmarks that use the API of LmdbJava master, such as `Env.dbiBuilder()`, `Dbi.forEach`, `Dbi.stream` and prefix ranges.
The root suite must compile against every release `run-vers.sh` tests, so these live in their own module, which the root build does not include.

`run-compare.sh` builds LmdbJava from any branch, tag or commit and compares refs on these benchmarks.
This is how to measure a pending LmdbJava pull request: compare `master` with its branch.

## Benchmarks

| Class | Measures |
|---|---|
| `LmdbJavaOps` | Transactions (read open and close, reset and renew, write abort), `Dbi.get` hit and miss, `Dbi.put`, cursor open, seek, next, prev, `keyVal` and put, and walking every entry with `CursorIterable`, `forEach`, `stream` and a cursor |
| `LmdbJavaOpsMore` | Bounded ranges with the Java and the native (`mdb_cmp`) comparator, DUPSORT positioning and `Cursor.count()`, and call sites that have seen several buffer types |
| `LmdbJavaOpsEdge` | Databases with a Java callback comparator, values of 100 to 1,000 bytes (jnr-ffi copies `byte[]` values over 256 bytes differently), `MDB_REVERSEKEY` ranges, and transactions on short-lived threads |
| `LmdbJavaStopKey` | The per-entry stop key check of `CursorIterable`, by how the database is opened, for ranges of 1, 10 and 100 entries, half the database, and all of it |
| `LmdbJavaPrefixStop` | Prefix ranges, forward and backward, by prefix length and entries per prefix (10 to 1,000, around LmdbJava's prefix address threshold of 128) |

Most benchmarks take a `proxy` parameter for the buffer type: `ByteBuffer`, Agrona `DirectBuffer`, `byte[]` or Netty `ByteBuf`; `LmdbJavaStopKey` uses `ByteBuffer`.
Times are per operation, or per call for whole ranges.

`LmdbJavaOps`, `LmdbJavaOpsMore` and `LmdbJavaOpsEdge` leave LmdbJava's optional checks on; set `JVM_EXTRA=-Dlmdbjava.disable.checks=true` to measure without them.
`LmdbJavaStopKey` turns them off, as the root suite does.

## Comparing LmdbJava Refs

```bash
# Check every benchmark runs (1 fork, no warmup)
./run-compare.sh smoke master

# Compare master with a pull request's branch on one class
./run-compare.sh full master perf-prefix-address -- LmdbJavaPrefixStop

# Pinned to four physical cores, selected benchmarks and parameters
CORES=8,10,12,14 ./run-compare.sh full master my-branch -- 'LmdbJavaOps\.(dbiGet|dbiPut)' -p proxy=ByteBuffer
```

| Mode | JMH options | Use |
|---|---|---|
| `smoke` | `-f 1 -wi 0 -i 1 -r 1s`, stops at the first error | Checking every benchmark runs |
| `quick` | `-f 1 -wi 2 -i 3`, 1 s iterations, two rounds | An indication: one fork can mislead |
| `full` | `-f 3 -wi 3 -i 5`, 1 s iterations, `-prof gc`, two rounds | Evidence for a change |

Quick and full runs measure the refs in the order given, then in reverse (base, branch, branch, base), so drift during the run affects every ref alike.
Running every benchmark in full takes many hours; name the classes or methods a change affects.

Each ref is fetched from `LMDBJAVA_REPO` (default: the LmdbJava repository on GitHub; a local clone also works), installed into a Maven repository under `build/m2` (or `MAVEN_REPO`) as `org.lmdbjava:lmdbjava:bench-<commit>`, and this module is built against it.
Builds are kept under `build/` and reused while a ref's commit and this module's sources are unchanged.

Results go to `results/<date>-<mode>/`: JSON and a log per ref and round, `manifest.json`, and `summary.md`, a table comparing every ref with the first.
A change is marked `*` when both refs have at least three forks and every fork of that ref lies outside the range of the base's forks; full runs give six forks per ref, quick runs two, so quick runs are never marked.
To build the table again, run `python3 compare.py results/<run>`.

The machine matters as much as the run: close other work, and set `CORES` to separate physical cores (on many machines SMT siblings are numbered adjacently).
