# org.lmdbjava against org.lmdbjava2

JMH benchmarks that run the same workloads through two libraries:

- **Old**: LmdbJava (`org.lmdbjava`), jnr-ffi bindings, `ByteBuffer` keys and values
  (`PROXY_OPTIMAL`), built from the lmdbjava repository's `master`.
- **New**: lmdbjava2 (`org.lmdbjava2`), Java 22 Foreign Function and Memory bindings,
  `MemorySegment` keys and values, databases opened with `withDefaultComparator()`, built from the
  lmdbjava repository's `lmdbjava2-standalone` branch.

lmdbjava2's [performance page](https://github.com/lmdbjava/lmdbjava/blob/lmdbjava2-standalone/docs/performance.md)
reports the `realworld` results; `results/` holds that run's JMH output.

The `realworld` package (see [Real-world workloads](#real-world-workloads)) adds application-shaped
workloads, each written in four styles.

Both sides use the same native LMDB, the same environment settings (map size, max readers, flags,
file mode), the same seeded data, and consume what they read in the same way. Both run with
`-Dlmdbjava.disable.checks=true`, which both libraries read. Each benchmark is a class pair
`<Suite>Old` / `<Suite>New` with the same method names and parameters.

## Suites

| Suite | Port of | Mode | What it times |
|---|---|---|---|
| `Standard` | `LmdbJavaByteBuffer`, `CommonLmdbJava`, `Common` | sample, ms | `write` (one txn, cursor puts of `num` entries, `MDB_APPEND` when sequential); `readKey` (`MDB_SET_KEY` per key in insert order); `readSeq`, `readRev` (cursor scan); `readCrc`, `readXxh64` (scan hashing keys and values) |
| `CursorIterable` | `LmdbJavaCursorIterable` | sample, ms | `Dbi.iterate` over each of the 18 `KeyRange` types |
| `Ops` | new | avgt, ns (µs for full scans) | `getHit`, `getMiss`, `putOverwrite`, `putAppend`, `txnReadBeginClose`, `txnResetRenew`, `txnWriteCommitOnePut`, `cursorOpenClose`, `cursorFirst`, `cursorNextAll`, `cursorPrevAll`, `cursorSetKey`, `cursorSetRange`, `iterateAll`, `dbiStat` |

`Standard` and `CursorIterable` keep the original parameters (`num=1000000`, `intKey`,
`sequential`, `valRandom`, `valSize=100`, `writeMap`, and `sync` for `write`). The Old side's
`forceSafe` has no New counterpart (org.lmdbjava2 has no buffer proxies).

`Ops` loads `num=100000` entries with even 4-byte `MDB_INTEGERKEY` keys and `valSize=100` byte
values, so odd keys are misses inside the key range (`getMiss`, `cursorSetRange`). Random keys come
from a fixed sequence of 65,536. The put benchmarks reuse one write transaction, aborting and
beginning it every 10,000 puts. Each benchmark returns what it read (key and value read as two ints)
so JMH consumes it.

Changes from the original suite, all applied to both sides:

- The reads take the current key and value from the cursor. The original read `txn.key()` and
  `txn.val()`, which in org.lmdbjava are the transaction's own holder, not the cursor's, so they
  were empty buffers and `readCrc` and `readXxh64` hashed nothing. `Sanity` shows this.
- The random keys and random value bytes come from a seeded generator, so both sides (which run in
  different forks) get the same data.
- Databases go under `target/db` (or `-Dlmdbjava.bench.dir`), not `java.io.tmpdir`.

Known oddity kept from the original: the CursorIterable suite writes big-endian int keys into an
`MDB_INTEGERKEY` database (the default `intKey=true`), so LMDB orders them by their little-endian
value and the bounded ranges cover only part of the data. Both sides see exactly the same entries.

## Real-world workloads

Package `org.lmdbjava.bench.realworld`. Each workload is written four times, once per style, in
one class per style that implements `Store` (`OldBB.java`, `OldAgrona.java`, `New.java`,
`NewNaive.java`), so the same workload can be read side by side as migration-guide material. The
JMH classes take the style as the `style` parameter, so each style is a separately named result.

### Styles

| Style | Library | How it is written |
|---|---|---|
| `OldBB` | org.lmdbjava, `Env.create()` (`ByteBuffer`, `PROXY_OPTIMAL`) | Direct key buffers allocated once per thread and rewritten with absolute puts; values read with absolute gets on the buffer the library returns; values written in place with `reserve`; index built with `putMultiple` |
| `OldAgrona` | org.lmdbjava, `Env.create(PROXY_DB)` (Agrona `DirectBuffer`) | `UnsafeBuffer` keys allocated once per thread, variable-length keys as a view wrapped to the key's length over one backing buffer; big-endian gets; values encoded into a reused staging buffer and `put` (as `LmdbJavaAgrona` does: `reserve` returns a read-only `DirectBuffer`); `putMultiple` |
| `New` | org.lmdbjava2, idiomatic | Native key segments allocated once per thread from the environment's shared arena, variable-length keys sliced from one buffer; lookups through the `Entry` that `Dbi.find` returns and scans through `KeyVal`/`Cursor` with `val(layout, offset)`, so reads create nothing; values written in place with `reserve` (the counter update with `reserve(..., MDB_CURRENT)` on the cursor that found it); `putMultiple` |
| `NewNaive` | org.lmdbjava2, careless port | What the migration guide says not to do: a confined `Arena` per request (or per put) and `allocateFrom` for each key; values read through `val()` segments from `find` and decoded into an object; scans reading each value as a segment; values built in a fresh segment and copied by `put`; the index built with one put per id; the counter update as `find` then `put` |

All styles store the same bytes and return the same results (the tests check this). Shared by all:
`Data` (seeded data and request sequences), `Account` (the record, its layout and an encoder per
buffer type), `Table` (the named databases).

Environment, for every style: map size `max(256 MiB, num * 2 KiB)`, `MDB_NOTLS`, `MDB_NOSYNC`,
`MDB_WRITEMAP`, 64 readers, every database opened with `withDefaultComparator()`. `MDB_NOSYNC`
keeps commits from waiting on the disk, so write workloads time the libraries rather than fsync;
`MDB_NOTLS` lets a read transaction move between threads, as a JMH thread state or a thread pool
may. Forks run with `-Dlmdbjava.disable.checks=true` and `-Dagrona.disable.bounds.checks=true`.

### Data

`num` accounts (default 1,000,000; `-p num=` to change), each an `Account` record encoded
big-endian: `long id`, `int count`, `double amount`, `long timestamp`, `short status`, then a
UTF-8 name of up to 80 bytes, so values are 70 to 112 bytes (93 on average). Workloads decode
two or three fields, never the whole record. Account `i` has id `2i`, so odd ids are misses. Each
account is stored under three keys in three tables: its id (8-byte big-endian), a string key such
as `tenant-042/user-0001234-xkq` (24 to 34 bytes UTF-8, in 100 tenants) and a random UUID (16
bytes). Request sequences of 65,536 are precomputed from a fixed seed; lookups hit about 90%.
Every trial checks each table it loads (count and CRC32 of keys and values in order) against the
data, and the bulk benchmarks check the table after every iteration.

### Workloads

| Class | Benchmark | Params | Threads | Mode | What it models |
|---|---|---|---|---|---|
| `Lookup` | `threads1`, `threads4`, `threads8` | `key=LONG,STRING,UUID` | 1, 4, 8 | thrpt, lookups/µs | A lookup service: each thread serves batches of 64 random point lookups, each batch in its read transaction renewed for the batch and reset after (`renew`/`reset`), reading count, amount and status of each account found |
| `Ingest` | `bulkLoad` | `keyOrder=SORTED,RANDOM` | 1 | avgt, ms | Loading all `num` accounts from records in one write transaction into the emptied table, in key order with `MDB_APPEND` or in random order. The table is emptied before each call, untimed |
| `Ingest` | `smallTxn` | `puts=1,10` | 1 | avgt, µs | A service applying updates: a write transaction replacing 1 or 10 existing accounts, then commit |
| `Scan` | `range` | `percent=1,10` | 1 | avgt, µs | A report over a closed id range (`KeyRange.closed`) of 1% or 10% of the accounts, summing `count` of the open ones, in a renewed read transaction |
| `Scan` | `prefix` | | 1 | avgt, µs | The same over one tenant's accounts by string-key prefix (`KeyRange.prefix`), about 1% |
| `Index` | `query` | | 1 | avgt, µs | A secondary index (`MDB_DUPSORT`, `MDB_DUPFIXED`, category to 8-byte ids, about 1,000 per category): read every id of a random category with `MDB_SET` then `MDB_NEXT_DUP` on a renewed cursor |
| `Index` | `build` | | 1 | avgt, ms | Building that index in one write transaction, one `putMultiple` per category. Emptied before each call, untimed |
| `Counters` | `increment` | `increments=100` | 1 | avgt, µs | Read-modify-write: one write transaction that finds, increments and writes back 100 random 8-byte counters, then commits |
| `Mixed` | `mixed` (`read`, `write`) | | 4 readers + 1 writer | thrpt, ops/ms | Readers serving lookup batches by id (as `Lookup`) while one writer commits transactions of 10 updates (as `smallTxn`) to the same table; reader and writer throughput reported separately |
| `Mixed` | `latency` (`readLatency`, `writeLatency`) | | 4 + 1 | sample, µs | The same, sampling the time of each reader batch and writer transaction for percentiles |

### Running

```
export LMDBJAVA=/path/to/lmdbjava    # a checkout of the lmdbjava2-standalone branch
./run.sh smoketest 'org.lmdbjava.bench.realworld'    # num=1000: checks everything runs
./run.sh benchmark 'org.lmdbjava.bench.realworld'    # pinned to CORES, default 2-19
./run.sh benchmark 'realworld.Lookup' -p key=LONG -p style=OldBB,New
```

`Lookup.threads8` runs 8 benchmark threads, and the JIT, GC and JMH threads need cores too, so
`run.sh` pins realworld runs to `2-19` unless `CORES` is set. On the 32-thread machine the
published results come from, whose SMT siblings are numbered adjacently, that is 9 physical cores;
set `CORES` to suit your own machine.

The databases go in `~/.cache/lmdbjava2-compare/db` unless `DB_DIR` is set. Keep them on a local
disk: on a shared or network filesystem, such as a virtual machine's virtiofs, writes were several
times slower and the writer stalled for milliseconds at a time. The full `benchmark` run of the package is 84
benchmarks; with 3 forks of 3 warmup and 5 measurement iterations (2 s, 5 s for `bulkLoad`) plus
setup of 1,000,000 accounts per fork, it takes about two hours.

### Tests

`mvn -q test` runs `StylesTest`: every workload in every style on the same seeded data (5,000
accounts), with both libraries' checks on. It checks that every style returns the same results
(lookup digests, scan sums, index ids, counter sums) and leaves the same database contents (bulk
loads in both orders, small transactions, index build, counters), and that these equal a plain Java
model of the data. It also runs readers against a committing writer in each style.

## Checks

Every trial checks its database after loading (count and CRC32 of all keys and values in order)
against the generated data, and the `write` benchmarks check the first write of each trial.
`Sanity` (run by `run.sh` before JMH) runs every benchmark method of both sides on small databases
and compares what they read: hashes, range counts and checksums, and the sums of the single
operations' results.

## Running

```
./run.sh smoketest                 # num=1000, one 1 s iteration, one fork: checks everything runs
./run.sh benchmark                 # -f 3 -wi 3 -i 5 -prof gc, pinned to CORES (default 2-9)
CORES=10-17 ./run.sh benchmark 'Ops(Old|New)'
./run.sh benchmark 'Standard' -p num=100000 -r 10s
```

`run.sh` builds two jars and installs each under its commit: `org.lmdbjava` from `$OLD_REF`
(default `master`, exported with `git archive` into `target/old-src`) as
`org.lmdbjava:lmdbjava-bench-old:<commit>`, and `org.lmdbjava2` from `$LMDBJAVA` (an lmdbjava2
checkout, required) as `org.lmdbjava:lmdbjava2-bench:<commit>`. It builds this module
against both, runs `Sanity`, then JMH. The second argument is a JMH include regex; anything after it goes to JMH.
`SKIP_BUILD=1` reuses what was built last.

Iteration times come from the class annotations: 5 s warmup and measurement iterations for
`Standard` and `CursorIterable`, 1 s warmup and 2 s measurement for `Ops`. Pass `-w`/`-r` to
override.

Results go to `results/compare-<commit>-<date>.json` (`smoketest-…` for smoke tests) with the JMH
log and the rendered report next to it.

## Report

```
python3 report.py results/compare-<commit>-<date>.json
```

prints a Markdown table per suite pairing Old and New for each benchmark and parameter set: score
and error of each side, New/Old ratio, whether lower or higher is better for the mode, a verdict
(`~` when the error intervals overlap), and `gc.alloc.rate.norm` (bytes per operation) of each side
when run with `-prof gc`.

Realworld results get a table per workload class: a row per benchmark (or group member),
parameters and thread count, a column per style (score ± error), the ratios New/OldBB,
New/OldAgrona and NewNaive/New, and bytes per operation of each style. For `thrpt` a ratio above 1
is faster; for `avgt` and `sample`, below 1. Sample-time rows are followed by rows for the 50th,
99th and 99.9th percentiles. JMH measures allocation of a group (`Mixed`) only as a whole, so its
member rows have no bytes per operation.
