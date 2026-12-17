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

# Compares LmdbJava git refs (branches, tags or commits) on the benchmarks in this module.
#
# Usage: ./run-compare.sh smoke|quick|full <base ref> [<ref>...] [-- <JMH options and regex>]
#
#   smoke  -f 1 -wi 0 -i 1 -r 1s, stops at the first error: checks every benchmark runs
#   quick  -f 1 -wi 2 -i 3, 1 s iterations, in two rounds: an indication only
#   full   -f 3 -wi 3 -i 5, 1 s iterations, -prof gc, in two rounds
#
# Two rounds measure the refs in the order given, then reversed (base, branch, branch, base), so
# drift over the run affects every ref alike and each ref gets forks in both positions.
#
# Each ref is exported from $LMDBJAVA_REPO, installed into the local Maven repository as
# org.lmdbjava:lmdbjava:bench-<commit>, and this module is built against it. Builds are reused
# while the commit and this module's sources are unchanged. Results go to results/<date>-<mode>/, with summary.md comparing
# every ref with the first.
#
# Environment:
#   LMDBJAVA_REPO  repository to fetch refs from: a URL or a local clone
#                  (default https://github.com/lmdbjava/lmdbjava.git). Give commits as full
#                  40-character IDs: a remote cannot be fetched by an abbreviated one
#   MAVEN_REPO     local Maven repository to install into and build from (default: Maven's own)
#   CORES          cores to pin the benchmark JVMs to with taskset, such as 8,10,12,14 (default:
#                  unpinned). Choose separate physical cores: on many machines SMT siblings are
#                  numbered adjacently
#   JVM_EXTRA      more options for the benchmark JVMs, such as -Dlmdbjava.disable.checks=true
#                  (not -jvmArgsAppend after --, which would replace the module options below)
#
# Examples:
#   ./run-compare.sh smoke master
#   ./run-compare.sh full master perf-prefix-address -- LmdbJavaPrefixStop
#   CORES=8,10,12,14 ./run-compare.sh full master perf-keyval-keep -- 'LmdbJavaOps\.(iterate|cursorKeyVal)'
#   ./run-compare.sh quick master my-branch -- LmdbJavaOpsEdge -p proxy=byte[]

set -euo pipefail

usage() {
  sed -n '/^# Usage:/,/^# Examples:/p' "$0" | sed 's/^# \{0,1\}//' | sed '$d'
  exit 1
}

[ $# -ge 2 ] || usage
MODE=$1
shift
REFS=()
while [ $# -gt 0 ] && [ "$1" != "--" ]; do
  REFS+=("$1")
  shift
done
[ $# -gt 0 ] && shift
JMH_ARGS=("$@")
[ ${#REFS[@]} -ge 1 ] || usage

case "$MODE" in
  smoke) ITER=(-f 1 -wi 0 -i 1 -r 1s -foe true); ROUNDS=1 ;;
  quick) ITER=(-f 1 -wi 2 -w 1s -i 3 -r 1s); ROUNDS=2 ;;
  full) ITER=(-f 3 -wi 3 -w 1s -i 5 -r 1s -prof gc); ROUNDS=2 ;;
  *) usage ;;
esac

HERE="$(cd "$(dirname "$0")" && pwd)"
BUILD="$HERE/build"
REPO="${LMDBJAVA_REPO:-https://github.com/lmdbjava/lmdbjava.git}"
mkdir -p "$BUILD/jars"

# The module system options LmdbJava's proxies and Netty need, for the JMH host and its forks
JVM_OPTS=(
  --add-opens java.base/java.lang=ALL-UNNAMED
  --add-opens java.base/java.lang.reflect=ALL-UNNAMED
  --add-opens java.base/java.nio=ALL-UNNAMED
  --add-exports java.base/jdk.internal.misc=ALL-UNNAMED
  --add-exports java.base/sun.nio.ch=ALL-UNNAMED
  --enable-native-access=ALL-UNNAMED
  -Dio.netty.noUnsafe=false
)
if [ -n "${JVM_EXTRA:-}" ]; then
  read -r -a EXTRA <<< "$JVM_EXTRA"
  JVM_OPTS+=("${EXTRA[@]}")
fi

if [ ! -d "$BUILD/lmdbjava.git" ]; then
  git init -q --bare "$BUILD/lmdbjava.git"
fi

# The module's own sources and pom, so a changed benchmark is never measured from an old jar
MODULE_HASH=$(cd "$HERE" && find pom.xml src -type f -print0 | sort -z | xargs -0 sha1sum | sha1sum | cut -c1-8)
# The local repository Maven really uses (settings.xml can move it), passed to every build
if [ -n "${MAVEN_REPO:-}" ]; then
  M2=$MAVEN_REPO
else
  M2=$(cd "$HERE" && mvn -q -B help:evaluate -Dexpression=settings.localRepository -DforceStdout)
fi
[ -d "$M2" ] || mkdir -p "$M2"

# Builds one ref; prints "<label> <commit> <jar>" and leaves the jar under build/jars/
build_ref() {
  local ref=$1 commit version src jar
  if ! git --git-dir="$BUILD/lmdbjava.git" fetch -q --depth 1 "$REPO" "$ref" >&2; then
    if [[ "$ref" =~ ^[0-9a-f]{7,39}$ ]]; then
      echo "Give commit $ref as its full 40-character ID" >&2
    fi
    return 1
  fi
  # The commit, also when the ref is an annotated tag
  commit=$(git --git-dir="$BUILD/lmdbjava.git" rev-parse --short=7 'FETCH_HEAD^{commit}')
  version="bench-$commit"
  jar="$BUILD/jars/$commit-$MODULE_HASH.jar"
  if [ ! -s "$M2/org/lmdbjava/lmdbjava/$version/lmdbjava-$version.jar" ]; then
    echo "Building LmdbJava $ref ($commit)" >&2
    src="$BUILD/src-$commit"
    rm -rf "$src"
    mkdir -p "$src"
    git --git-dir="$BUILD/lmdbjava.git" archive "$commit" | tar -x -C "$src"
    # The project's own version: the first <version> at the top level of the pom
    python3 - "$src/pom.xml" "$version" <<'EOF'
import re
import sys
path, version = sys.argv[1], sys.argv[2]
pom = open(path).read()
pom, n = re.subn(r"(?m)^  <version>[^<]+</version>", "  <version>%s</version>" % version, pom, count=1)
if n != 1:
    sys.exit("no top-level <version> in " + path)
open(path, "w").write(pom)
EOF
    (cd "$src" && mvn -q -B install -Dmaven.repo.local="$M2" -DskipTests -Dfmt.skip -Dlicense.skip=true \
      -Dmaven.javadoc.skip=true -Dgpg.skip -Dmaven.source.skip=true -Dbuildnumber.skip=true) >&2
    rm -rf "$src"
  fi
  if [ ! -s "$jar" ]; then
    echo "Building the benchmarks against LmdbJava $ref ($commit)" >&2
    (cd "$HERE" && mvn -q -B clean package -Dmaven.repo.local="$M2" -Dlmdbjava.version="$version") >&2
    cp "$HERE/target/benchmarks.jar" "$jar"
  fi
  # A ref given as a commit ID is labelled by the commit alone
  if [[ "$ref" =~ ^[0-9a-f]{40}$ ]]; then
    echo "$commit $commit $jar"
  else
    echo "${ref//\//_}@$commit $commit $jar"
  fi
}

LABELS=()
COMMITS=()
JARS=()
for ref in "${REFS[@]}"; do
  # A failure inside the process substitution would not stop the script, so check its output
  read -r label commit jar < <(build_ref "$ref") || true
  [ -n "${jar:-}" ] || { echo "Could not build LmdbJava $ref" >&2; exit 1; }
  # Labels name result files, so a ref given twice (an A/A check) or refs differing only by / and _
  # get their position added
  for seen in "${LABELS[@]}"; do
    if [ "$seen" = "$label" ]; then
      label="$label#$((${#LABELS[@]} + 1))"
      break
    fi
  done
  LABELS+=("$label")
  COMMITS+=("$commit")
  JARS+=("$jar")
done

OUT="$HERE/results/$(date +%Y%m%d-%H%M%S)-$MODE"
mkdir -p "$OUT"
python3 - "$OUT/manifest.json" "$MODE" "${CORES:-}" "${#REFS[@]}" "${REFS[@]}" "${LABELS[@]}" \
  "${COMMITS[@]}" -- "${JMH_ARGS[@]}" <<'EOF'
import json
import os
import sys
path, mode, cores, n = sys.argv[1], sys.argv[2], sys.argv[3], int(sys.argv[4])
rest = sys.argv[5:]
refs, labels, commits = rest[:n], rest[n:2 * n], rest[2 * n:3 * n]
jmh = rest[3 * n + 1:]
json.dump({"mode": mode, "cores": cores, "jmh": jmh, "jvm_extra": os.environ.get("JVM_EXTRA", ""),
           "refs": [{"ref": r, "label": l, "commit": c} for r, l, c in zip(refs, labels, commits)]},
          open(path, "w"), indent=2)
EOF

PIN=()
[ -n "${CORES:-}" ] && PIN=(taskset -c "$CORES")

# Round 1 in the order given; round 2, for quick and full runs, reversed
ORDER=()
for ((i = 0; i < ${#REFS[@]}; i++)); do ORDER+=("1:$i"); done
if [ "$ROUNDS" = 2 ]; then
  for ((i = ${#REFS[@]} - 1; i >= 0; i--)); do ORDER+=("2:$i"); done
fi

for step in "${ORDER[@]}"; do
  round=${step%%:*}
  i=${step#*:}
  name="$round-${LABELS[$i]}"
  echo "$(date +%H:%M:%S) $name"
  "${PIN[@]}" java "${JVM_OPTS[@]}" -jar "${JARS[$i]}" \
    -jvmArgsAppend "${JVM_OPTS[*]}" "${ITER[@]}" -rf json -rff "$OUT/$name.json" "${JMH_ARGS[@]}" \
    > "$OUT/$name.log" 2>&1 || { echo "  failed: see $OUT/$name.log" >&2; exit 1; }
done

python3 "$HERE/compare.py" "$OUT" | tee "$OUT/summary.md"
echo "Results: $OUT"
