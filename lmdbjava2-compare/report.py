#!/usr/bin/env python3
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
"""Renders a JMH JSON result of this module as Markdown, pairing each Old benchmark with its New pair.

Usage: report.py results/compare-<commit>-<date>.json [more.json ...]

Benchmarks of org.lmdbjava.bench.realworld are rendered separately (see realworld()): one row per
workload, parameters and thread count, with a column per style.

A benchmark pairs with the one of the same suite (class name without its Old/New suffix), method,
mode and parameters. Parameters that only one side has (forceSafe) are left out of the pairing and
shown in the Params column. Ratio is New/Old; "better" says whether lower or higher scores are
better for the mode. Verdict is "~" when the two score +- error intervals overlap, and
"no error" when neither side has an error (a single measurement iteration).
"""

import json
import re
import math
import sys
from collections import defaultdict

LOWER_IS_BETTER = {"avgt": True, "sample": True, "ss": True, "thrpt": False}
SIDES = ("Old", "New")


def num(x):
    if x is None:
        return math.nan
    if isinstance(x, str):
        return math.nan if x.lower() == "nan" else float(x)
    return float(x)


def fmt(x):
    if math.isnan(x):
        return "-"
    if x == 0:
        return "0"
    mag = abs(x)
    if mag >= 1000:
        return f"{x:,.0f}"
    if mag >= 1:
        return f"{x:.3g}" if mag < 100 else f"{x:.1f}"
    return f"{x:.3g}"


def alloc(entry):
    for name, metric in (entry.get("secondaryMetrics") or {}).items():
        if name.lstrip("·") == "gc.alloc.rate.norm":
            return num(metric.get("score"))
    return math.nan


def split(benchmark):
    """org.x.StandardOld.readCrc -> ('Standard', 'Old', 'readCrc'), or None if not a pair member."""
    cls, _, method = benchmark.rpartition(".")
    simple = cls.rpartition(".")[2]
    for side in SIDES:
        if simple.endswith(side):
            return simple[: -len(side)], side, method
    return None


def load(paths):
    entries = []
    for path in paths:
        with open(path, encoding="utf-8") as f:
            entries.extend(json.load(f))
    return entries


def main(paths):
    entries = load(paths)
    real = [e for e in entries if e["benchmark"].startswith(REALWORLD)]
    entries = [e for e in entries if not e["benchmark"].startswith(REALWORLD)]
    if paths:
        print(f"# org.lmdbjava (Old) against org.lmdbjava2 (New): {', '.join(paths)}")
    if entries:
        micro(entries)
    if real:
        realworld(real)


def micro(entries):
    # Parameter names each side of each suite has
    names = defaultdict(lambda: {s: set() for s in SIDES})
    parsed = []
    for e in entries:
        s = split(e["benchmark"])
        if s is None:
            continue
        suite, side, method = s
        params = e.get("params") or {}
        names[suite][side].update(params)
        parsed.append((suite, side, method, e, params))

    groups = defaultdict(lambda: {s: [] for s in SIDES})
    varying = defaultdict(lambda: defaultdict(set))
    for suite, side, method, e, params in parsed:
        common = names[suite]["Old"] & names[suite]["New"]
        key = (suite, method, e["mode"], tuple(sorted((k, v) for k, v in params.items() if k in common)))
        groups[key][side].append(e)
        for k, v in params.items():
            varying[suite][k].add(v)

    out = []
    current = None
    for key in sorted(groups):
        suite, method, mode, common = key
        if suite != current:
            current = suite
            fixed = {k: next(iter(v)) for k, v in varying[suite].items() if len(v) == 1}
            out.append("")
            out.append(f"## {suite}")
            out.append("")
            if fixed:
                out.append("Fixed params: " + ", ".join(f"{k}={v}" for k, v in sorted(fixed.items())))
                out.append("")
            out.append(
                "| Benchmark | Params | Mode | Unit | Old | Old ± | New | New ± | New/Old | Better | Verdict"
                " | Old B/op | New B/op |"
            )
            out.append("|---|---|---|---|--:|--:|--:|--:|--:|---|---|--:|--:|")
        olds = groups[key]["Old"] or [None]
        news = groups[key]["New"] or [None]
        for o in olds:
            for n in news:
                out.append(row(suite, method, mode, o, n, varying[suite]))
    print("\n".join(out))


def row(suite, method, mode, o, n, varying):
    def metric(e):
        if e is None:
            return math.nan, math.nan, "", math.nan
        pm = e["primaryMetric"]
        return num(pm.get("score")), num(pm.get("scoreError")), pm.get("scoreUnit", ""), alloc(e)

    os_, oe, ou, oa = metric(o)
    ns, ne, nu, na = metric(n)
    unit = ou or nu
    shown = {}
    for e in (o, n):
        if e is not None:
            for k, v in (e.get("params") or {}).items():
                if len(varying[k]) > 1:
                    shown[k] = v
    params = ", ".join(f"{k}={v}" for k, v in sorted(shown.items())) or "-"
    lower = LOWER_IS_BETTER.get(mode, True)
    ratio = ns / os_ if os_ and not math.isnan(os_) and not math.isnan(ns) else math.nan
    verdict = "-"
    if math.isnan(oe) and math.isnan(ne):
        verdict = "no error"  # a single measurement iteration: no interval to compare
    elif not math.isnan(ratio):
        e1 = 0.0 if math.isnan(oe) else oe
        e2 = 0.0 if math.isnan(ne) else ne
        overlap = (os_ - e1) <= (ns + e2) and (ns - e2) <= (os_ + e1) and (e1 or e2)
        if overlap:
            verdict = "~"
        else:
            new_better = ns < os_ if lower else ns > os_
            verdict = "New" if new_better else "Old"
    return (
        f"| {method} | {params} | {mode} | {unit} | {fmt(os_)} | {fmt(oe)} | {fmt(ns)} | {fmt(ne)} |"
        f" {fmt(ratio) if not math.isnan(ratio) else '-'} | {'lower' if lower else 'higher'} | {verdict}"
        f" | {fmt(oa)} | {fmt(na)} |"
    )


REALWORLD = "org.lmdbjava.bench.realworld."
STYLES = ("OldBB", "OldAgrona", "New", "NewNaive")
RATIOS = (("New", "OldBB"), ("New", "OldAgrona"), ("NewNaive", "New"))
PERCENTILES = ("50.0", "99.0", "99.9")


def cell(score, error):
    if math.isnan(score):
        return "-"
    return fmt(score) if math.isnan(error) else f"{fmt(score)} ± {fmt(error)}"


def realworld(entries):
    """One table per workload class: a row per method (or group member), parameters and threads.

    Each style is a column (score ± error), then the ratios New/OldBB, New/OldAgrona and
    NewNaive/New of the scores (for thrpt higher is better, else lower), then bytes
    allocated per operation of each style when run with -prof gc. A group benchmark (Mixed) gives a
    row per member method; JMH measures allocation only for the whole group, so those rows have no
    B/op.
    Sample-time rows are followed by rows for the 50th, 99th and 99.9th percentiles.
    """
    rows = defaultdict(dict)  # (class, name, params, threads, mode, unit) -> style -> (score, err, alloc)
    for e in entries:
        cls, _, method = e["benchmark"][len(REALWORLD):].rpartition(".")
        params = dict(e.get("params") or {})
        style = params.pop("style", "?")
        shown = ", ".join(f"{k}={v}" for k, v in sorted(params.items()) if k != "num")
        num_ = params.get("num", "-")
        mode = e["mode"]
        pm = e["primaryMetric"]
        # A group's member methods; not profiler metrics, nor sample mode's percentiles ("p0.50",
        # "read:p0.50"), which are read from each metric's scorePercentiles below
        members = {
            k: v
            for k, v in (e.get("secondaryMetrics") or {}).items()
            if re.fullmatch(r"[A-Za-z_]\w*", k) and not re.fullmatch(r"p\d.*", k)
        }
        metrics = [(method + ":" + k, v, math.nan) for k, v in sorted(members.items())]
        if not metrics:
            metrics = [(method, pm, alloc(e))]
        for name, m, a in metrics:
            unit = m.get("scoreUnit", pm.get("scoreUnit", ""))
            key = (cls, name, shown or "-", num_, e["threads"], mode, unit)
            rows[key][style] = (num(m.get("score")), num(m.get("scoreError")), a)
            if mode == "sample":
                for p in PERCENTILES:
                    v = num((m.get("scorePercentiles") or {}).get(p))
                    pkey = (cls, f"{name} p{p.rstrip('0').rstrip('.')}", shown or "-", num_, e["threads"], mode, unit)
                    rows[pkey][style] = (v, math.nan, math.nan)

    out = ["", "# Real-world workloads", ""]
    out.append(
        "Styles: OldBB (org.lmdbjava, ByteBuffer), OldAgrona (org.lmdbjava, Agrona DirectBuffer),"
        " New (org.lmdbjava2, idiomatic), NewNaive (org.lmdbjava2, careless port)."
        " Ratios compare scores: for thrpt above 1 is faster, for avgt and sample below 1 is faster."
    )
    current = None
    for key in sorted(rows, key=lambda k: (k[0], k[1].split(" ")[0], k[2], k[4], k[1])):
        cls, name, shown, num_, threads, mode, unit = key
        if cls != current:
            current = cls
            out += ["", f"## {cls}", ""]
            out.append(
                "| Benchmark | Params | num | Thr | Mode | Unit | "
                + " | ".join(STYLES)
                + " | "
                + " | ".join(f"{a}/{b}" for a, b in RATIOS)
                + " | "
                + " | ".join(f"{s} B/op" for s in STYLES)
                + " |"
            )
            out.append("|---|---|--:|--:|---|---|" + "--:|" * (2 * len(STYLES) + len(RATIOS)))
        by = rows[key]
        get = lambda s: by.get(s, (math.nan, math.nan, math.nan))
        cells = [cell(get(s)[0], get(s)[1]) for s in STYLES]
        ratios = []
        for a, b in RATIOS:
            x, y = get(a)[0], get(b)[0]
            ratios.append(fmt(x / y) if y and not math.isnan(x) and not math.isnan(y) else "-")
        allocs = [fmt(get(s)[2]) for s in STYLES]
        out.append(
            f"| {name} | {shown} | {num_} | {threads} | {mode} | {unit} | "
            + " | ".join(cells + ratios + allocs)
            + " |"
        )
    print("\n".join(out))


if __name__ == "__main__":
    if len(sys.argv) < 2:
        print(__doc__, file=sys.stderr)
        sys.exit(1)
    main(sys.argv[1:])
