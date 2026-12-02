#!/usr/bin/env python3
"""UT-05: static-hold variance of the calibrated flex signals.

Reads normalized takes (`*_norm.csv`, feature spec v3: flex1..flex5 already scaled with the
two-point calibration, open hand = 0, tight fist = 1, so 0.02 = 2 % of the open-to-fist range).
For each take and finger: mean, SD, min, max over the rows with glove_valid = 1.

    python tests/tools/static_hold.py <folder or _norm.csv> [...] [--max-sd 0.02]
           [--skip-sec 0.0] [--out ut05.csv]

Pass (proposed, to be agreed before testing): SD <= --max-sd for every finger in every take.
Takes whose glove_valid is 0 everywhere (no two-point calibration) are reported and skipped.
Standard library only.
"""
import argparse
import csv
import statistics
import sys
from pathlib import Path

FLEX = [f"flex{i}" for i in range(1, 6)]


def files_from(paths):
    out = []
    for p in map(Path, paths):
        if p.is_dir():
            out += sorted(p.rglob("*_norm.csv"))
        elif p.suffix == ".csv":
            out.append(p)
    return out


def main():
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("paths", nargs="+")
    ap.add_argument("--max-sd", type=float, default=0.02)
    ap.add_argument("--skip-sec", type=float, default=0.0, help="ignore the first N seconds of each take")
    ap.add_argument("--out")
    a = ap.parse_args()

    files = files_from(a.paths)
    if not files:
        sys.exit("no _norm.csv files found")
    rows, skipped = [], []
    for f in files:
        with open(f, newline="", encoding="utf-8") as fh:
            data = list(csv.DictReader(fh))
        missing = [c for c in ["t", "glove_valid"] + FLEX if c not in (data[0] if data else {})]
        if missing:
            skipped.append((f, f"missing columns {missing}"))
            continue
        keep = [r for r in data if r["glove_valid"] in ("1", "1.0") and float(r["t"]) >= a.skip_sec]
        if len(keep) < 2:
            skipped.append((f, "glove_valid = 0 (no two-point calibration?)"))
            continue
        for c in FLEX:
            v = [float(r[c]) for r in keep]
            sd = statistics.stdev(v)
            rows.append({"file": str(f), "finger": c, "n_rows": len(v), "mean": statistics.fmean(v),
                         "sd": sd, "sd_pct_of_range": 100 * sd, "min": min(v), "max": max(v),
                         "pass": sd <= a.max_sd})

    for f, why in skipped:
        print(f"skip {f}: {why}")
    if not rows:
        sys.exit("nothing to analyse")
    print(f"{'take':45s} {'finger':6s} {'N':>4s} {'mean':>8s} {'SD':>8s} {'SD %':>6s}  result")
    for r in rows:
        print(f"{Path(r['file']).name[:45]:45s} {r['finger']:6s} {r['n_rows']:4d} {r['mean']:8.4f} "
              f"{r['sd']:8.4f} {r['sd_pct_of_range']:6.2f}  {'pass' if r['pass'] else 'FAIL'}")
    print("\nper finger over all takes (SD):")
    for c in FLEX:
        sds = [r["sd"] for r in rows if r["finger"] == c]
        if sds:
            print(f"  {c}: N {len(sds)} takes, mean SD {statistics.fmean(sds):.4f}, "
                  f"spread {statistics.stdev(sds) if len(sds) > 1 else 0:.4f}, worst {max(sds):.4f}")
    n_fail = sum(not r["pass"] for r in rows)
    print(f"\n{'PASS' if n_fail == 0 else 'FAIL'}: {len(rows) - n_fail}/{len(rows)} finger-takes with SD <= {a.max_sd}")
    if a.out:
        with open(a.out, "w", newline="", encoding="utf-8") as fh:
            w = csv.DictWriter(fh, fieldnames=list(rows[0]))
            w.writeheader()
            w.writerows(rows)
        print(f"wrote {a.out}")
    sys.exit(1 if n_fail else 0)


if __name__ == "__main__":
    main()
