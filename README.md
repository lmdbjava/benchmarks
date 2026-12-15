[![Library Benchmarks](https://github.com/lmdbjava/benchmarks/workflows/Library%20Benchmarks/badge.svg)](https://github.com/lmdbjava/benchmarks/actions)
[![Version Benchmarks](https://github.com/lmdbjava/benchmarks/workflows/Version%20Benchmarks/badge.svg)](https://github.com/lmdbjava/benchmarks/actions)
[![LMDB Benchmarks](https://github.com/lmdbjava/benchmarks/workflows/LMDB%20Benchmarks/badge.svg)](https://github.com/lmdbjava/benchmarks/actions)
[![License](https://img.shields.io/hexpm/l/plug.svg?maxAge=2592000)](http://www.apache.org/licenses/LICENSE-2.0.txt)

# LmdbJava Benchmarks

**Just want the latest results?**

- **Library Comparisons**: [Full Benchmark](https://libraries-benchmark.lmdbjava.org) | [Smoketest](https://libraries-smoketest.lmdbjava.org)
- **Version Regressions**: [Full Benchmark](https://versions-benchmark.lmdbjava.org) | [Smoketest](https://versions-smoketest.lmdbjava.org)
- **LMDB Benchmarks**: [Full Benchmark](https://lmdb-benchmark.lmdbjava.org) | [Smoketest](https://lmdb-smoketest.lmdbjava.org)
- **Historical**: [2016 Results](https://github.com/lmdbjava/benchmarks/blob/master/results/20160710/README.md)

This is a [JMH](http://openjdk.java.net/projects/code-tools/jmh/) benchmark
of open source, embedded, memory-mapped, key-value stores available from Java:

* [LmdbJava](https://github.com/lmdbjava/lmdbjava) (with fast `ByteBuffer`, safe
  `ByteBuffer` and an [Agrona](https://github.com/real-logic/Agrona) buffer)
* [Lightweight Java Game Library](https://github.com/LWJGL/lwjgl3/) (LMDB API)
* [RocksDB](http://rocksdb.org/)
* [MVStore](http://h2database.com/html/mvstore.html) (pure Java)
* [MapDB](http://www.mapdb.org/) (pure Java)

The benchmark itself is adapted from LMDB's
[db_bench_mdb.cc](http://lmdb.tech/bench/microbench/db_bench_mdb.cc), which in
turn is adapted from
[LevelDB's benchmark](https://github.com/google/leveldb/blob/master/db/db_bench.cc).

The benchmark includes:

* Writing data (via each library's plain put, as LMDB's cursor put with
  `MDB_APPEND` is slower since LMDB 0.9.19 per
  [ITS#10406](https://bugs.openldap.org/show_bug.cgi?id=10406))
* Reading all data via each key
* Reading all data via a reverse iterator
* Reading all data via a forward iterator
* Reading all data via a forward iterator and computing a CRC32 (via JDK API)
* Reading all data via a forward iterator and computing a XXH64 hash

Byte arrays (`byte[]`) are always used for the keys and values, avoiding any
serialization library overhead. For those libraries that support compression,
it is disabled in the benchmark. In general any special library features that
decrease latency (eg batch modes, disable auto-commit, disable journals,
hint at expected data sizes etc) were used. While we have tried to be fair and
consistent, some libraries offer non-obvious tuning settings or usage patterns
that might further reduce their latency. We do not claim we have exhausted
every tuning option every library exposes, but pull requests are most welcome.

## Build

Clone this repository and build:

```bash
mvn clean package
```

## Usage

This benchmark uses POSIX calls to accurately determine consumed disk space and
only depends on Linux-specific native library wrappers where a range of such
wrappers exists. Operation on non-Linux operating systems is unsupported.

### Running Benchmarks

#### Library Comparison Benchmarks

Use the `run-libs.sh` script to compare different key-value store libraries:

```bash
# Quick smoke test (1K entries, fast verification)
./run-libs.sh smoketest

# Full benchmark using 25% of system RAM (default)
./run-libs.sh benchmark

# Full benchmark using 50% of system RAM
./run-libs.sh benchmark 50
```

The benchmark auto-scales based on available RAM and caps at 1 million entries.
Results are written to `target/benchmark-libs/`.

**File handle limit:** Benchmark mode requires at least 1 million file handles for RocksDB LSM operations:

```bash
ulimit -n 1000000
./run-libs.sh benchmark
```

The script will check and abort if the limit is too low.

**Resumption:** The script skips completed runs by checking for existing result files. For a fresh run, remove the output directory:

```bash
rm -rf target/benchmark-libs
./run-libs.sh benchmark
```

**Long-running benchmarks:** For multi-hour benchmarks, redirect output to a log file and monitor with `tail`:

```bash
# Start the benchmark with output redirected
./run-libs.sh benchmark > log.txt 2>&1

# Monitor progress in another terminal
tail -f log.txt
```

#### Version Regression Testing

Use the `run-vers.sh` script to test LmdbJava performance across versions:

```bash
# Quick smoke test (1K entries, fast verification)
./run-vers.sh smoketest

# Indicative comparison (1M entries, three short forks)
./run-vers.sh quick

# Full benchmark using 25% of system RAM (default)
./run-vers.sh benchmark

# Full benchmark using 50% of system RAM
./run-vers.sh benchmark 50
```

This tests selected LmdbJava versions from Maven Central plus current development branches to identify performance regressions.
Results are written to `target/benchmark-vers/`.

**Resumption:** The script skips completed versions by checking for existing result files. For a fresh run, remove the output directory:

```bash
rm -rf target/benchmark-vers
./run-vers.sh benchmark
```

#### LMDB Benchmarks

Use the `run-lmdb.sh` script to test LmdbJava (master) performance across different LMDB library versions:

```bash
# Quick smoke test (1K entries, fast verification)
./run-lmdb.sh smoketest

# Full benchmark using 25% of system RAM (default)
./run-lmdb.sh benchmark

# Full benchmark using 50% of system RAM
./run-lmdb.sh benchmark 50
```

This tests LmdbJava master against LMDB library versions 0.9.17-0.9.38 to isolate LMDB native library performance characteristics from LmdbJava wrapper code.
Results are written to `target/benchmark-lmdb/`.

**Resumption:** The script skips completed LMDB versions by checking for existing result files. For a fresh run, remove the output directory:

```bash
rm -rf target/benchmark-lmdb
./run-lmdb.sh benchmark
```

#### Current API and Branch Comparisons

The [`lmdbjava-current`](lmdbjava-current/README.md) module holds per-operation and iterator benchmarks that need the API of LmdbJava master, so the root build, which must compile against older releases, does not include it.
Its `run-compare.sh` builds LmdbJava from any branch, tag or commit and compares them, for example `master` against a pull request's branch:

```bash
cd lmdbjava-current
./run-compare.sh full master perf-prefix-address -- LmdbJavaPrefixStop
```

#### Running All Benchmark Suites

Use the `run-all.sh` script to run all three benchmark suites sequentially (designed for overnight runs):

```bash
# Run all benchmarks using 25% of system RAM (default)
./run-all.sh

# Run all benchmarks using 50% of system RAM
./run-all.sh 50
```

This will run LMDB library comparison, library comparison and version regression benchmarks, all in full benchmark mode with 120s iterations. Expect several hours of runtime depending on your system.

### Generating Reports

After running library comparison benchmarks, generate a comprehensive report:

```bash
./report-libs.sh
```

After running version regression tests, generate a version comparison report:

```bash
./report-vers.sh
```

After running LMDB benchmarks, generate an LMDB performance report:

```bash
./report-lmdb.sh
```

Reports generate:
- `target/benchmark/index.html` - Pure HTML report with embedded SVG charts
- Various SVG chart files

### Publishing Reports

After generating a report, you can publish it to Cloudflare Pages:

```bash
export CLOUDFLARE_API_TOKEN="your-token"
export CLOUDFLARE_ACCOUNT_ID="your-account-id"
./publish-results.sh
```

The script automatically detects:
- **Type**: Library comparison or version regression (from README heading)
- **Mode**: Smoketest (3s) or benchmark (120s) (from smoketest warning)

Reports are published to:
- [libraries-smoketest.lmdbjava.org](https://libraries-smoketest.lmdbjava.org) - Fast daily library verification
- [libraries-benchmark.lmdbjava.org](https://libraries-benchmark.lmdbjava.org) - Full library comparison analysis
- [versions-smoketest.lmdbjava.org](https://versions-smoketest.lmdbjava.org) - Fast daily version monitoring
- [versions-benchmark.lmdbjava.org](https://versions-benchmark.lmdbjava.org) - Full version regression analysis

**Workflow for curated reports:**
1. Run full benchmarks: `./run-all.sh` (or individually with `./run-lmdb.sh benchmark`, `./run-libs.sh benchmark` and `./run-vers.sh benchmark`)
2. Generate reports: `./report-lmdb.sh`, `./report-libs.sh` and `./report-vers.sh`
3. Review and edit commentary in report scripts if needed, then re-run
4. Publish: `./publish-results.sh` (run once after each report generation)

### Performance Bisection

The `run-bisect.sh` script uses bisection to find the commit that introduced a performance regression:

```bash
./run-bisect.sh
```

Configure the bisection by editing variables at the top of the script:
- `START_COMMIT`: Known good commit (full hash)
- `END_COMMIT`: Known bad commit (full hash)
- `BENCHMARK_NAME`: Full benchmark qualifier (eg `LmdbJavaAgrona.write`)
- `MAX_BISECTIONS`: Maximum bisection iterations (default 10)

The script:
- Tests endpoint commits to confirm regression
- Bisects the commit range at 50% intervals
- Uses distance-based decision making (closer to good or bad endpoint)
- Uses the system LMDB library (`/usr/lib/liblmdb.so`) for all tests
- Caches built JARs and benchmark results to avoid rebuilding
- Generates a summary report with an asterisk marking the regression commit

Results are saved in `bisect/results/` with a chronologically-sorted summary report showing scores and percentage changes. To re-run with fresh benchmarks, delete `bisect/results/*.json`.

### Development Testing

The `run-dev.sh` script enables rapid testing of local LmdbJava changes without full bisection overhead:

```bash
./run-dev.sh
```

This script:
- Builds LmdbJava from `dev/lmdbjava/` (clone or symlink your working copy here)
- Patches the benchmark pom.xml to use the local SNAPSHOT version
- Runs a quick benchmark (10K entries, 3s runtime by default)
- Saves results to `dev/output/` with commit hash and timestamp

To match full bisection configuration, edit the script and change:
- `JMH_RUNTIME=30` (30 second iterations)
- `NUM_ENTRIES=1000000` (1 million entries)

Use this for iterative development and verification of performance fixes before committing.

## Version Management

Update all dependency and plugin versions:

```bash
mvn versions:update-properties
```

## Support

Issues are disabled for this repository. Please report any issues or questions
on the [LmdbJava issue tracker](https://github.com/lmdbjava/lmdbjava/issues).

## Contributing

Contributions are welcome! Please see the LmdbJava project's
[Contributing Guidelines](https://github.com/lmdbjava/lmdbjava/blob/master/CONTRIBUTING.md).

## License

This project is licensed under the
[Apache License, Version 2.0](http://www.apache.org/licenses/LICENSE-2.0.html).
