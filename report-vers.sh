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

set -euo pipefail

# Pure HTML report generator for LmdbJava version regression testing

# Source common functions
source "$(dirname "$0")/report-common.sh"

DATA_DIR="target/benchmark-vers"
WORK_DIR="target/benchmark"

# Check prerequisites
JSON_COUNT=$(find "$DATA_DIR" -name "out-version-*.json" -o -name "out-branch-*.json" 2>/dev/null | wc -l)
if [ $JSON_COUNT -lt 2 ]; then
  echo "ERROR: Need at least 2 version benchmark result files in $DATA_DIR"
  exit 1
fi

echo "Found ${JSON_COUNT} version benchmark results"

# Get system info
CPU_MODEL=$(get_cpu_info)
CPU_COUNT=$(get_cpu_count)
RAM_GIB=$(get_total_ram_gib)
KERNEL=$(get_kernel)
JAVA_TAG=$(get_java_version)

FIRST_FILE=$(find "$DATA_DIR" \( -name "out-version-*.json" -o -name "out-branch-*.json" \) 2>/dev/null | head -1)
BENCH_DATE=$(stat -c %y "$FIRST_FILE" | cut -d' ' -f1)
BENCH_MODE=$(get_benchmark_mode "$FIRST_FILE")

mkdir -p "$WORK_DIR"
cp "$DATA_DIR"/out-*.json "$WORK_DIR/" 2>/dev/null || true

cd "$WORK_DIR"

# Build version list
VERSIONS=()
for f in out-version-*.json out-branch-*.json; do
  [ -f "$f" ] || continue
  VERSION=$(echo "$f" | sed 's/out-version-\(.*\)\.json/\1/' | sed 's/out-branch-\(.*\)\.json/branch-\1/')
  VERSIONS+=("$VERSION")
done

echo "Processing benchmarks and generating chart..."

AGRONA_BENCHES=(readKey write readXxh64 readSeq readRev readCrc)
RANGE_BENCHES=(all allBackward atLeast atLeastBackward atMost atMostBackward
  closed closedBackward closedOpen closedOpenBackward greaterThan
  greaterThanBackward lessThan lessThanBackward open openBackward openClosed
  openClosedBackward)

version_file() {
  if [[ "$1" == branch-* ]]; then
    echo "out-$1.json"
  else
    echo "out-version-$1.json"
  fi
}

version_label() {
  if [[ "$1" == branch-* ]]; then
    echo "$(echo "$1" | sed 's/branch-\([^#]*\)#.*/\1/' | cut -c1-6)#$(echo "$1" | sed 's/.*#\(.*\)/\1/')"
  else
    echo "$1"
  fi
}

# Usage: score FILE CLASS BENCH INTKEY
score() {
  jq -r ".[] | select(.benchmark == \"org.lmdbjava.bench.$2.$3\") |
    select(.params.intKey == \"$4\") | select(.params.sequential == \"true\") |
    .primaryMetric.score" "$1" 2>/dev/null || echo ""
}

# Usage: write_dat CLASS BENCH INTKEY
write_dat() {
  > "vers-$2.dat"
  for VERSION in "${VERSIONS[@]}"; do
    FILE=$(version_file "$VERSION")
    [ -f "$FILE" ] || continue
    SCORE=$(score "$FILE" "$1" "$2" "$3")
    [ -n "$SCORE" ] && echo "\"$(version_label "$VERSION")\" ${SCORE}" >> "vers-$2.dat"
  done
}

echo "Processing benchmarks and generating charts..."

for BENCH in "${AGRONA_BENCHES[@]}"; do
  write_dat LmdbJavaAgrona "$BENCH" true
done
for BENCH in "${RANGE_BENCHES[@]}"; do
  write_dat LmdbJavaCursorIterable "$BENCH" false
done

cat > vers-multiplot.gnuplot <<'GNUPLOT'
set terminal svg size 1000,700 noenhanced
set output 'version-comparison.svg'
set style fill solid 0.25 border
set boxwidth 0.5
set grid y
set yrange [0:*]
set multiplot layout 2,3 title "LmdbJava Performance Regression Testing\nMilliseconds per Operation (Smaller is Better)"
set ylabel "ms / operation"
set xlabel ""
set xtics nomirror rotate by -270
set title "Read by Key"
plot 'vers-readKey.dat' using 2:xtic(1) with boxes lc rgb "#984ea3" notitle
set title "Write Entry"
plot 'vers-write.dat' using 2:xtic(1) with boxes lc rgb "#ff7f00" notitle
set title "Calculate xxHash64"
plot 'vers-readXxh64.dat' using 2:xtic(1) with boxes lc rgb "#4daf4a" notitle
set title "Iterate Sequentially"
plot 'vers-readSeq.dat' using 2:xtic(1) with boxes lc rgb "#377eb8" notitle
set title "Iterate Reverse"
plot 'vers-readRev.dat' using 2:xtic(1) with boxes lc rgb "#ffff33" notitle
set title "Calculate CRC32"
plot 'vers-readCrc.dat' using 2:xtic(1) with boxes lc rgb "#e41a1c" notitle
unset multiplot
GNUPLOT

gnuplot vers-multiplot.gnuplot

{
  cat <<'GNUPLOT'
set terminal svg size 1000,2100 noenhanced
set output 'range-comparison.svg'
set style fill solid 0.25 border
set boxwidth 0.5
set grid y
set yrange [0:*]
set multiplot layout 6,3 title "LmdbJava CursorIterable Key Ranges\nMilliseconds per Operation (Smaller is Better)"
set ylabel "ms / operation"
set xlabel ""
set xtics nomirror rotate by -270
GNUPLOT
  for BENCH in "${RANGE_BENCHES[@]}"; do
    echo "set title \"${BENCH}\""
    echo "plot 'vers-${BENCH}.dat' using 2:xtic(1) with boxes lc rgb \"#377eb8\" notitle"
  done
  echo "unset multiplot"
} > range-multiplot.gnuplot

gnuplot range-multiplot.gnuplot
rm -f vers-multiplot.gnuplot range-multiplot.gnuplot vers-*.dat

echo "Generating HTML report..."

# Generate pure HTML report
emit_html_header "LmdbJava Performance Regression Testing" > index.html
echo "  <h1>LmdbJava Performance Regression Testing</h1>" >> index.html
emit_smoketest_warning "$BENCH_MODE" >> index.html

cat >> index.html <<EOHTML

  <figure>
EOHTML

emit_img "version-comparison.svg" "LmdbJava Performance Regression Testing" >> index.html

cat >> index.html <<'EOHTML'
  </figure>

  <h2>Performance Analysis</h2>
  <p>The following tables show each benchmark ranked by performance, with percentage difference from the fastest version.
  <strong>Branch versions</strong> (e.g., <code>master#65df2ee</code>) are highlighted in bold.</p>

EOHTML

# Usage: emit_table TITLE CLASS BENCH INTKEY
emit_table() {
  echo "  <h3>$1</h3>" >> index.html
  echo "  <table>" >> index.html
  echo "    <thead><tr><th>Rank</th><th>Version</th><th>ms/op</th><th>vs Fastest</th></tr></thead>" >> index.html
  echo "    <tbody>" >> index.html

  local SCORES=()
  for VERSION in "${VERSIONS[@]}"; do
    FILE=$(version_file "$VERSION")
    [ -f "$FILE" ] || continue
    SCORE=$(score "$FILE" "$2" "$3" "$4")
    [ -n "$SCORE" ] && SCORES+=("$SCORE:$VERSION")
  done

  IFS=$'\n' SORTED=($(sort -t: -k1 -n <<<"${SCORES[*]}"))
  unset IFS
  FASTEST_SCORE=$(echo "${SORTED[0]}" | cut -d: -f1)

  RANK=1
  for ENTRY in "${SORTED[@]}"; do
    SCORE=$(echo "$ENTRY" | cut -d: -f1)
    VERSION=$(echo "$ENTRY" | cut -d: -f2)
    VERSION_DISPLAY=$(version_label "$VERSION")

    if [ "$RANK" -eq 1 ]; then
      DIFF="baseline"
    else
      DIFF="+$(awk -v score="$SCORE" -v fastest="$FASTEST_SCORE" 'BEGIN {printf "%.1f", ((score - fastest) / fastest * 100)}')%"
    fi
    if [[ "$VERSION" == branch-* ]]; then
      DIFF="<strong>${DIFF}</strong>"
    fi

    SCORE_FMT=$(printf "%.3f" "$SCORE")
    echo "      <tr><td>$RANK</td><td><code>$VERSION_DISPLAY</code></td><td>$SCORE_FMT</td><td>$DIFF</td></tr>" >> index.html
    ((RANK++))
  done

  echo "    </tbody>" >> index.html
  echo "  </table>" >> index.html
}

declare -A BENCH_NAMES
BENCH_NAMES[readKey]="Read by Key"
BENCH_NAMES[write]="Write Entry"
BENCH_NAMES[readXxh64]="Calculate xxHash64"
BENCH_NAMES[readSeq]="Iterate Sequentially"
BENCH_NAMES[readRev]="Iterate Reverse"
BENCH_NAMES[readCrc]="Calculate CRC32"

for BENCH in "${AGRONA_BENCHES[@]}"; do
  emit_table "${BENCH_NAMES[$BENCH]}" LmdbJavaAgrona "$BENCH" true
done

cat >> index.html <<'EOHTML'

  <h2>CursorIterable Key Ranges</h2>

  <figure>
EOHTML

emit_img "range-comparison.svg" "LmdbJava CursorIterable Key Ranges" >> index.html

cat >> index.html <<'EOHTML'
  </figure>

EOHTML

for BENCH in "${RANGE_BENCHES[@]}"; do
  emit_table "KeyRange.${BENCH}" LmdbJavaCursorIterable "$BENCH" false
done

cat >> index.html <<EOHTML

  <h2>Tested Versions</h2>
  <ul>
EOHTML

for v in "${VERSIONS[@]}"; do
  if [[ "$v" == branch-* ]]; then
    BRANCH_NAME=$(echo "$v" | sed 's/branch-\([^#]*\)#.*/\1/')
    GIT_REV=$(echo "$v" | sed 's/.*#\(.*\)/\1/')
    echo "    <li><a href=\"https://github.com/lmdbjava/lmdbjava/tree/${GIT_REV}\"><code>$v</code></a></li>" >> index.html
  else
    echo "    <li><a href=\"https://repo1.maven.org/maven2/org/lmdbjava/lmdbjava/${v}/\"><code>$v</code></a></li>" >> index.html
  fi
done

cat >> index.html <<EOHTML
  </ul>

  <h2>Test Configuration</h2>
  <p>The benchmark was executed on ${BENCH_DATE} using
  <a href="https://github.com/lmdbjava/benchmarks">LmdbJava Benchmarks</a>.</p>

  <p>All tests use the LmdbJava Agrona implementation with the following configuration:</p>

EOHTML

# Emit system environment without LmdbJava version (pass empty strings)
emit_system_environment "$CPU_MODEL" "$CPU_COUNT" "$RAM_GIB" "$KERNEL" "$JAVA_TAG" >> index.html

cat >> index.html <<'EOHTML'

  <h3>Benchmark Configuration</h3>
  <ul>
    <li><strong>Implementation:</strong> LmdbJava Agrona only</li>
    <li><strong>Test Profile:</strong> Run 4 sequential integer configuration (100-byte values)</li>
    <li><strong>Key Type:</strong> Sequential 32-bit integers</li>
    <li><strong>Value Size:</strong> 100 bytes</li>
    <li><strong>Access Pattern:</strong> Sequential</li>
    <li><strong>Benchmarks:</strong> All 6 operations (readCrc, readKey, readRev, readSeq, readXxh64, write)</li>
    <li><strong>Database Open:</strong> <code>Env.createDbi()</code> with <code>withDefaultComparator()</code> where available (0.10.0 and later), otherwise <code>Env.openDbi()</code></li>
    <li><strong>Key Ranges:</strong> <code>LmdbJavaCursorIterable</code> iterates all 18 <code>KeyRange</code> types over 16-byte zero-padded string keys, which sort identically under signed and unsigned comparison</li>
  </ul>
EOHTML

emit_html_footer >> index.html

echo ""
echo "Report generation complete!"
echo "Generated: $WORK_DIR/index.html, $WORK_DIR/version-comparison.svg and $WORK_DIR/range-comparison.svg"
echo ""
echo "Open $WORK_DIR/index.html in your browser to view the report."

cd - > /dev/null
