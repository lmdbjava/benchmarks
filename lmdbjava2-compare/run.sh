#!/bin/bash
#
# Copyright © 2016-2026 The LmdbJava Open Source Project
#
# Licensed under the Apache License, Version 2.0 (the "License");
# you may not use this file except in compliance with the License.
# You may obtain a copy of the License at
#
#     http://www.apache.org/licenses/LICENSE-2.0
#
# Unless required by applicable law or agreed to in writing, software
# distributed under the License is distributed on an "AS IS" BASIS,
# WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
# See the License for the specific language governing permissions and
# limitations under the License.
#

# Times org.lmdbjava (jnr-ffi, ByteBuffer) against org.lmdbjava2 (FFM, MemorySegment) on the same
# workloads. The two are separate jars: org.lmdbjava is built from $OLD_REF (default master) and
# org.lmdbjava2 from the checked-out lmdbjava2 branch.
#
# Usage: ./run.sh [smoketest|benchmark] [JMH include regex] [extra JMH options]
#
#   smoketest  num=1000, -wi 0 -i 1 -f 1 -r 1s, fails on the first error;
#              writes results/smoketest-<commit>-<date>.json
#   benchmark  (default) -f 3 -wi 3 -i 5, iteration times from each class's annotations,
#              -prof gc, pinned with taskset -c $CORES (default 2-9, or 2-19 when the regex
#              names the realworld package, whose benchmarks run up to 8 threads);
#              writes results/compare-<commit>-<date>.json and .log
#
# Environment:
#   LMDBJAVA  lmdbjava2 checkout to build, such as a clone of the lmdbjava repository on the
#             lmdbjava2-standalone branch (required)
#   OLD_REF   git ref of the org.lmdbjava code, exported from the same repository (default master)
#   CORES     cores to pin the benchmark JVMs to with taskset (default 2-9; 2-19 for realworld:
#             8 benchmark threads plus JMH, JIT and GC threads need more than 8). The defaults
#             suit a 32-thread machine whose SMT siblings are numbered adjacently, where 2-19 is 9
#             physical cores; choose cores for your own machine
#   DB_DIR    where the benchmark databases go (default ~/.cache/lmdbjava2-compare/db). Keep it on
#             a local disk: on a VM's shared filesystem (virtiofs, 9p, NFS) page faults on the
#             memory map go to the host, which made writes about 5 times slower and gave the
#             writer 5 ms stalls
#   SKIP_BUILD=1  reuse the installed jar and target/benchmarks.jar
#
# The regex defaults to every benchmark here. Examples:
#   ./run.sh smoketest
#   ./run.sh benchmark 'Ops(Old|New)'
#   CORES=4-11 ./run.sh benchmark 'Standard' -p num=100000
#   ./run.sh benchmark 'org.lmdbjava.bench.realworld'
#   ./run.sh benchmark 'realworld.Lookup' -p key=LONG -p style=OldBB,New

set -euo pipefail

MODE="${1:-benchmark}"
INCLUDE="${2:-org.lmdbjava.bench.compare.}"
shift $(($# > 2 ? 2 : $#))

HERE="$(cd "$(dirname "$0")" && pwd)"
LMDBJAVA="${LMDBJAVA:?set LMDBJAVA to an lmdbjava2 checkout, such as the lmdbjava2-standalone branch}"
case "$INCLUDE" in
  *realworld*) CORES="${CORES:-2-19}" ;;
  *) CORES="${CORES:-2-9}" ;;
esac
export PATH="$HOME/.sdkman/candidates/maven/current/bin:$PATH"

OLD_REF="${OLD_REF:-master}"
COMMIT="$(git -C "$LMDBJAVA" rev-parse --short HEAD)"
OLD_COMMIT="$(git -C "$LMDBJAVA" rev-parse --short "$OLD_REF")"
DATE="$(date +%Y%m%d-%H%M%S)"

if [ "${SKIP_BUILD:-0}" != 1 ]; then
  # org.lmdbjava from $OLD_REF, exported into target/ so no checkout changes
  OLD_SRC="$HERE/target/old-src"
  echo "Building org.lmdbjava $OLD_COMMIT ($OLD_REF) in $OLD_SRC"
  rm -rf "$OLD_SRC" && mkdir -p "$OLD_SRC"
  git -C "$LMDBJAVA" archive "$OLD_REF" | tar -x -C "$OLD_SRC"
  (cd "$OLD_SRC" && mvn -q -B package -DskipTests -Dfmt.skip -Dlicense.skip=true -Dmaven.javadoc.skip=true -Dgpg.skip -Dbuildnumber.skip=true)
  mvn -q -B install:install-file -Dfile="$(ls "$OLD_SRC"/target/lmdbjava-*.jar | grep -v -e sources -e javadoc | head -1)" \
    -DgroupId=org.lmdbjava -DartifactId=lmdbjava-bench-old -Dversion="$OLD_COMMIT" \
    -Dpackaging=jar -DgeneratePom=true

  echo "Building org.lmdbjava2 $COMMIT in $LMDBJAVA"
  (cd "$LMDBJAVA" && mvn -q -B package -DskipTests -Dfmt.skip -Dlicense.skip=true -Dmaven.javadoc.skip=true -Dgpg.skip)
  mvn -q -B install:install-file -Dfile="$(ls "$LMDBJAVA"/target/lmdbjava2-*.jar | grep -v -e sources -e javadoc | head -1)" \
    -DgroupId=org.lmdbjava -DartifactId=lmdbjava2-bench -Dversion="$COMMIT" \
    -Dpackaging=jar -DgeneratePom=true

  (cd "$HERE" && mvn -q -B package -Dlmdbjava.old.version="$OLD_COMMIT" -Dlmdbjava2.version="$COMMIT")
fi

# Databases go in $DB_DIR; the extracted native libraries and JMH's own files stay under target/,
# not /tmp. JMH forks inherit these host JVM options.
DB_DIR="${DB_DIR:-$HOME/.cache/lmdbjava2-compare/db}"
mkdir -p "$HERE/results" "$DB_DIR" "$HERE/target/tmp"
echo "Databases in $DB_DIR ($(stat -f -c %T "$DB_DIR"))"
JVM_OPTS=(
  --enable-native-access=ALL-UNNAMED
  --add-opens=java.base/java.nio=ALL-UNNAMED
  --add-exports=java.base/sun.nio.ch=ALL-UNNAMED
  --sun-misc-unsafe-memory-access=allow
  -Dlmdbjava.disable.checks=true
  -Djava.io.tmpdir="$HERE/target/tmp"
  -Dlmdbjava.bench.dir="$DB_DIR"
)
JAR="$HERE/target/benchmarks.jar"

echo "Sanity checks"
java "${JVM_OPTS[@]}" -cp "$JAR" org.lmdbjava.bench.compare.Sanity

case "$MODE" in
  smoketest)
    OUT="$HERE/results/smoketest-$COMMIT-$DATE"
    java "${JVM_OPTS[@]}" -jar "$JAR" "$INCLUDE" \
      -wi 0 -i 1 -f 1 -r 1s -p num=1000 -foe true -prof gc \
      -rf json -rff "$OUT.json" "$@" 2>&1 | tee "$OUT.log"
    ;;
  benchmark)
    OUT="$HERE/results/compare-$COMMIT-$DATE"
    echo "Pinned to cores $CORES; results in $OUT.json"
    taskset -c "$CORES" java "${JVM_OPTS[@]}" -jar "$JAR" "$INCLUDE" \
      -f 3 -wi 3 -i 5 -prof gc \
      -rf json -rff "$OUT.json" "$@" 2>&1 | tee "$OUT.log"
    ;;
  *)
    echo "Usage: $0 [smoketest|benchmark] [JMH include regex] [extra JMH options]" >&2
    exit 1
    ;;
esac

python3 "$HERE/report.py" "$OUT.json" > "$OUT.md"
echo "Report: $OUT.md"
