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

# Times lmdbjava's jnr-ffi bindings against the lmdbjava2 FFM bindings, call by call.
#
# Usage: ./run.sh <lmdbjava checkout on the lmdbjava2-bindings branch> [extra JMH options]
# Builds that checkout's jar, installs it as org.lmdbjava:lmdbjava-ffm-experiment:<commit>,
# builds the benchmark against it and writes results/bindings-<commit>.json.

set -euo pipefail

CHECKOUT="${1:?lmdbjava checkout}"
shift
HERE="$(cd "$(dirname "$0")" && pwd)"
COMMIT="$(git -C "$CHECKOUT" rev-parse --short HEAD)"

(cd "$CHECKOUT" && mvn -q -B package -DskipTests -Dfmt.skip -Dlicense.skip=true -Dmaven.javadoc.skip=true -Dgpg.skip)
mvn -q -B install:install-file -Dfile="$CHECKOUT/target/lmdbjava-0.10.0-SNAPSHOT.jar" \
  -DgroupId=org.lmdbjava -DartifactId=lmdbjava-ffm-experiment -Dversion="$COMMIT" \
  -Dpackaging=jar -DgeneratePom=true
(cd "$HERE" && mvn -q -B package -Dlmdbjava.ffm.version="$COMMIT")

mkdir -p "$HERE/results"
java -jar "$HERE/target/benchmarks.jar" Bindings -rf json -rff "$HERE/results/bindings-$COMMIT.json" "$@"
