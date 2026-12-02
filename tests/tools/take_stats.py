#!/usr/bin/env python3
"""Summarize recorded takes (the JSON next to each take CSV) for the test matrix.

Used by: UT-01 (flex calibration range), UT-03 cross-check (glove_hz), PT-01 cross-check (BLE
round trip), PT-02 (fps), PT-03/04/05 (detection rate), IT-02 (camera-glove sync), ST-01 (counts).

    python tests/tools/take_stats.py <folder or .json> [...] [--out takes.csv] [--json summary.json]
           [--min COL=VAL] [--max COL=VAL] [--min-mean COL=VAL] [--max-mean COL=VAL]
           [--min-pooled-detection 0.90]

--min/--max check EVERY take (worst case); --min-mean/--max-mean check the mean over takes.
Example (PT-02 + PT-03):  take_stats.py tests/PT-03/2026-12-05_A059 --min-mean fps=30
                                        --min-pooled-detection 0.90
Standard library only. Takes without a field show it empty and are left out of its stats.
"""
import argparse
import csv
import json
import math
import statistics
import sys
from pathlib import Path

COLUMNS = [
    # name, path in the take JSON
    ("fps", ("quality", "fps")),
    ("n_frames", ("quality", "n_frames")),
    ("detected_frac", ("quality", "detected_frac")),
    ("max_gap_sec", ("quality", "max_gap_sec")),
    ("vision_median_ms", ("quality", "vision_latency", "median_ms")),
    ("vision_p95_ms", ("quality", "vision_latency", "p95_ms")),
    ("vision_max_ms", ("quality", "vision_latency", "max_ms")),
    ("glove_hz", ("quality", "glove_hz")),
    ("glove_samples", ("quality", "glove_samples")),
    ("glove_packets_dropped", ("quality", "glove_packets_dropped")),
    ("glove_matched_frac", ("quality", "glove_matched_frac")),
    ("glove_max_abs_dt_ms", ("quality", "glove_max_abs_dt_ms")),
    ("glove_max_gap_sec", ("quality", "glove_max_gap_sec")),
    ("rtt_median_ms", ("glove", "round_trip_latency_session", "median_ms")),
    ("rtt_p95_ms", ("glove", "round_trip_latency_session", "p95_ms")),
    ("rtt_max_ms", ("glove", "round_trip_latency_session", "max_ms")),
    ("one_way_est_ms", ("glove", "round_trip_latency_session", "one_way_est_ms")),
    ("capture_to_analyzer_median_ms", ("camera", "capture_to_analyzer_ms", "median")),
]
TEXT = [
    ("file", None), ("platform", ("platform",)), ("device", ("device", "model")),
    ("signer", ("signer",)), ("sign", ("sign",)), ("rep", ("rep",)),
    ("saved", ("saved_local",)), ("has_flex_calibration", None),
]


def dig(d, path):
    for k in path:
        if not isinstance(d, dict) or k not in d:
            return None
        d = d[k]
    return d


def load(paths):
    files = []
    for p in map(Path, paths):
        if p.is_dir():
            files += sorted(p.rglob("*.json"))
        elif p.suffix == ".json":
            files.append(p)
    rows = []
    for f in files:
        try:
            d = json.loads(f.read_text(encoding="utf-8"))
        except (OSError, json.JSONDecodeError) as e:
            print(f"skip {f}: {e}", file=sys.stderr)
            continue
        if "quality" not in d:          # not a take JSON (e.g. a test meta.json)
            continue
        r = {"file": str(f)}
        for name, path in TEXT:
            if path:
                r[name] = dig(d, path)
        cal = d.get("flex_calibration") or {}
        r["has_flex_calibration"] = bool(cal.get("open") and cal.get("closed"))
        if r["has_flex_calibration"]:
            for i, (o, c) in enumerate(zip(cal["open"], cal["closed"]), 1):
                r[f"flex{i}_cal_range"] = c - o
        for name, path in COLUMNS:
            v = dig(d, path)
            r[name] = v if isinstance(v, (int, float)) and not isinstance(v, bool) else None
        if r["n_frames"] is not None and r["detected_frac"] is not None:
            r["detected_frames"] = r["detected_frac"] * r["n_frames"]
        rows.append(r)
    return rows


def stats(values):
    v = [x for x in values if x is not None and not (isinstance(x, float) and math.isnan(x))]
    if not v:
        return None
    return {"n": len(v), "mean": statistics.fmean(v),
            "sd": statistics.stdev(v) if len(v) > 1 else 0.0,
            "min": min(v), "max": max(v)}


def parse_checks(items):
    out = []
    for it in items or []:
        col, _, val = it.partition("=")
        out.append((col, float(val)))
    return out


def main():
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("paths", nargs="+")
    ap.add_argument("--out", help="per-take CSV")
    ap.add_argument("--json", help="summary JSON")
    ap.add_argument("--min", action="append", help="COL=VAL, every take must be >= VAL")
    ap.add_argument("--max", action="append", help="COL=VAL, every take must be <= VAL")
    ap.add_argument("--min-mean", action="append", help="COL=VAL, mean over takes >= VAL")
    ap.add_argument("--max-mean", action="append", help="COL=VAL, mean over takes <= VAL")
    ap.add_argument("--min-pooled-detection", type=float,
                    help="detected frames / all frames over all takes must be >= this")
    a = ap.parse_args()

    rows = load(a.paths)
    if not rows:
        sys.exit("no take JSON files found")
    numeric = [c for c, _ in COLUMNS] + ["detected_frames"] + [f"flex{i}_cal_range" for i in range(1, 6)]
    summary = {c: stats([r.get(c) for r in rows]) for c in numeric}
    summary = {k: v for k, v in summary.items() if v}

    frames = sum(r["n_frames"] for r in rows if r.get("detected_frames") is not None)
    detected = sum(r["detected_frames"] for r in rows if r.get("detected_frames") is not None)
    pooled = detected / frames if frames else None

    print(f"{len(rows)} take(s); devices: {sorted({str(r.get('device')) for r in rows})}; "
          f"with flex calibration: {sum(r['has_flex_calibration'] for r in rows)}")
    print(f"{'metric':32s} {'N':>4s} {'mean':>10s} {'SD':>10s} {'min':>10s} {'max':>10s}")
    for c, s in summary.items():
        print(f"{c:32s} {s['n']:4d} {s['mean']:10.4g} {s['sd']:10.4g} {s['min']:10.4g} {s['max']:10.4g}")
    if pooled is not None:
        print(f"pooled detection rate: {detected:.0f} / {frames} frames = {pooled:.4f}")

    results = []
    def check(label, ok):
        results.append((label, ok))
        print(f"  {'PASS' if ok else 'FAIL'}  {label}")
    if any([a.min, a.max, a.min_mean, a.max_mean, a.min_pooled_detection is not None]):
        print("checks:")
    for col, val in parse_checks(a.min):
        s = summary.get(col)
        check(f"every take {col} >= {val} (worst {s['min'] if s else 'n/a'})", bool(s) and s["min"] >= val)
    for col, val in parse_checks(a.max):
        s = summary.get(col)
        check(f"every take {col} <= {val} (worst {s['max'] if s else 'n/a'})", bool(s) and s["max"] <= val)
    for col, val in parse_checks(a.min_mean):
        s = summary.get(col)
        check(f"mean {col} >= {val} (mean {s['mean'] if s else 'n/a'})", bool(s) and s["mean"] >= val)
    for col, val in parse_checks(a.max_mean):
        s = summary.get(col)
        check(f"mean {col} <= {val} (mean {s['mean'] if s else 'n/a'})", bool(s) and s["mean"] <= val)
    if a.min_pooled_detection is not None:
        check(f"pooled detection >= {a.min_pooled_detection} ({pooled})",
              pooled is not None and pooled >= a.min_pooled_detection)

    if a.out:
        cols = [c for c, _ in TEXT] + numeric
        with open(a.out, "w", newline="", encoding="utf-8") as f:
            w = csv.DictWriter(f, fieldnames=cols, extrasaction="ignore")
            w.writeheader()
            w.writerows(rows)
        print(f"wrote {a.out}")
    if a.json:
        Path(a.json).write_text(json.dumps({
            "inputs": a.paths, "n_takes": len(rows), "summary": summary,
            "pooled_detection": {"detected_frames": detected, "frames": frames, "rate": pooled},
            "checks": [{"check": l, "pass": ok} for l, ok in results],
        }, indent=2), encoding="utf-8")
        print(f"wrote {a.json}")
    sys.exit(1 if any(not ok for _, ok in results) else 0)


if __name__ == "__main__":
    main()
