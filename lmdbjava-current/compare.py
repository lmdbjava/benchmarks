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

"""Compares the refs of one run-compare.sh run with the first (the base), as a markdown table.

Usage: python3 compare.py results/<run>

For each benchmark and parameter set: the base's score, and for every other ref its score and
change from the base. Scores are the mean of all fork means over every round. A change is marked
with * when both refs have at least three forks and every fork mean of the ref lies outside the
range of the base's fork means: with two forks each, unchanged code is marked one time in three.
Full runs give six forks per ref; quick runs give two, so are never marked. With -prof gc,
allocation per operation follows.
"""
import json
import math
import os
import statistics
import sys
from collections import defaultdict


def fmt(x):
    """Plain numbers: whole numbers from 1,000 up, four significant digits below."""
    if math.isnan(x):
        return "-"
    if abs(x) >= 1000:
        return "{:,.0f}".format(x)
    return "{:.4g}".format(x)


def main(run):
    manifest = json.load(open(os.path.join(run, "manifest.json")))
    labels = [r["label"] for r in manifest["refs"]]
    base = labels[0]
    forks = defaultdict(lambda: defaultdict(list))
    alloc = defaultdict(lambda: defaultdict(list))
    units, modes = {}, {}
    for name in sorted(os.listdir(run)):
        if not name.endswith(".json") or name == "manifest.json":
            continue
        label = name[:-5].split("-", 1)[1]
        for r in json.load(open(os.path.join(run, name))):
            params = ", ".join("%s=%s" % kv for kv in sorted(r.get("params", {}).items()))
            key = (r["benchmark"].replace("org.lmdbjava.bench.", ""), params)
            units[key] = r["primaryMetric"]["scoreUnit"]
            modes[key] = r["mode"]
            for fork in r["primaryMetric"]["rawData"]:
                forks[key][label].append(statistics.mean(fork))
            norm = r.get("secondaryMetrics", {}).get("gc.alloc.rate.norm")
            if norm:
                alloc[key][label].append(norm["score"])

    others = labels[1:]
    head = ["Benchmark", "Params", "Unit", base]
    for label in others:
        head += [label, "Change"]
    has_alloc = any(alloc.values())
    if has_alloc:
        head.append("Alloc B/op (" + " → ".join(labels) + ")")
    def fork_counts(label):
        counts = sorted({len(d[label]) for d in forks.values() if label in d})
        if not counts:
            return "%s 0" % label
        if len(counts) == 1:
            return "%s %d" % (label, counts[0])
        return "%s %d-%d (varies by benchmark)" % (label, counts[0], counts[-1])

    print("Mode: %s; forks per ref: %s; JMH options: %s" % (
        manifest["mode"], ", ".join(fork_counts(l) for l in labels),
        " ".join(manifest["jmh"]) or "(all benchmarks)"))
    print()
    print("| " + " | ".join(head) + " |")
    print("|" + "|".join("---:" if h not in ("Benchmark", "Params", "Unit") else "---" for h in head) + "|")
    for key in sorted(forks):
        d = forks[key]
        if base not in d:
            continue
        b = statistics.mean(d[base])
        row = [key[0], key[1], units[key], fmt(b)]
        for label in others:
            if label not in d:
                row += ["-", "-"]
                continue
            v = statistics.mean(d[label])
            if not b:
                row += [fmt(v), "-"]
                continue
            apart = (min(len(d[label]), len(d[base])) >= 3
                     and (max(d[label]) < min(d[base]) or min(d[label]) > max(d[base])))
            change = (v - b) / b * 100
            row += [fmt(v), "%+.1f%%%s" % (change, " *" if apart else "")]
        if has_alloc:
            row.append(" → ".join(
                fmt(statistics.mean(alloc[key][l])) if alloc[key].get(l) else "-" for l in labels))
        print("| " + " | ".join(row) + " |")
    print()
    lower = sorted({m for m in modes.values() if m != "thrpt"})
    print("Lower is better for modes %s; higher for thrpt. * = with at least three forks each, "
          "every fork mean of the ref lies outside the range of %s's fork means." % (
              ", ".join(lower) or "-", base))


if __name__ == "__main__":
    if len(sys.argv) != 2:
        sys.exit(__doc__)
    main(sys.argv[1])
