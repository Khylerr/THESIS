#!/usr/bin/env python3
"""Analyse an app timing log (Inference screen -> "Timing log" switch) for PT-06 and PT-07.

    python tests/tools/app_timing_stats.py <testlog folder> [--stat p95] [--mode live]
           [--min-minutes 5] [--max-frame-drop-pct 5] [--json summary.json]

The folder is Android/data/com.aisla.app/files/testlog/<yyyyMMdd_HHmmss>/ copied off the phone:
  MSYS_NO_PATHCONV=1 "$LOCALAPPDATA/Android/Sdk/platform-tools/adb.exe" pull \\
      /sdcard/Android/data/com.aisla.app/files/testlog/<name> tests/PT-06/<date>_<label>/

PT-06 (latency, SO4): per shown result, ms from the newest input to the result being drawn:
  capture_to_analyzer  camera exposure -> frame reaches the app (CameraX; not in the SO4 breakdown)
  vision               frame conversion + MediaPipe                      SO4 "vision preprocessing" <= 30
  glove_delay_above_min glove sample delay above the smallest seen (NOT absolute; see BLE RTT/2)
  wait                 input ready -> inference starts (live mode runs every 300 ms)
  build / model        4 s window sync+normalize / the model itself
  inference            build + model                                     SO4 "model inference" <= 200
  render               result ready -> first draw of the screen            SO4 "output rendering" <= 50
  total                camera exposure (glove-only models: glove sample) -> drawn   SO4 total <= 350
  sensor acquisition   BLE one-way estimate = round trip / 2 from meta.json  SO4 "sensor" <= 20
PT-07 (5-min run): duration, camera frames dropped (estimated from exposure-time gaps at the camera's
nominal fps), interruptions > 1 s, glove packets lost, app pauses, whether the log was closed normally.
Limits are the SO4 numbers; which statistic must meet them (--stat, default p95) is a proposal that
the team must agree before testing. Standard library only.
"""
import argparse
import csv
import json
import re
import statistics
import sys
from pathlib import Path

SO4 = {"vision": 30.0, "inference": 200.0, "render": 50.0, "total": 350.0, "sensor": 20.0}
COMPONENTS = ["capture_to_analyzer", "vision", "glove_delay_above_min", "wait", "build", "model",
              "inference", "render", "total"]


def describe(v):
    v = sorted(x for x in v if x is not None)
    if not v:
        return None
    q = statistics.quantiles(v, n=20, method="inclusive") if len(v) > 1 else [v[0]] * 19
    return {"n": len(v), "mean": statistics.fmean(v), "sd": statistics.stdev(v) if len(v) > 1 else 0.0,
            "median": statistics.median(v), "p95": q[18], "min": v[0], "max": v[-1]}


def num(s):
    try:
        return float(s) if s not in ("", None) else None
    except ValueError:
        return None


def read_csv(p):
    if not p.exists():
        return []
    with open(p, newline="", encoding="utf-8") as f:
        return list(csv.DictReader(f))


def main():
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("folder")
    ap.add_argument("--stat", default="p95", choices=["mean", "median", "p95", "max"],
                    help="statistic that must meet the SO4 limits (proposal: p95)")
    ap.add_argument("--mode", choices=["live", "take", "all"], default="live")
    ap.add_argument("--camera-fps", type=float, help="nominal camera fps (default: from meta.json, else 30)")
    ap.add_argument("--min-minutes", type=float, help="PT-07: log must cover at least this long")
    ap.add_argument("--max-frame-drop-pct", type=float, help="PT-07: camera frame drop limit (SO4: 5)")
    ap.add_argument("--json", help="summary path (default <folder>/summary.json)")
    a = ap.parse_args()
    d = Path(a.folder)

    meta = json.loads((d / "meta.json").read_text(encoding="utf-8")) if (d / "meta.json").exists() else {}
    frames = read_csv(d / "frames.csv")
    preds = read_csv(d / "predictions.csv")
    status = read_csv(d / "status.csv")
    events = read_csv(d / "events.csv")
    if not (frames or preds or status):
        sys.exit(f"no timing log in {d}")

    s = {"folder": str(d), "meta": {k: meta.get(k) for k in
         ["log_version", "started_local", "ended_local", "closed", "app_version_name", "apk_installed_local",
          "device_manufacturer", "device_model", "android_release", "model_id", "mode", "camera_lens",
          "camera_fps_range", "glove_calibration"]}}
    checks = []

    # ---- run length, interruptions ----
    t_all = [num(r["t_s"]) for r in status] + [num(r["t_s"]) for r in events]
    t_all = [t for t in t_all if t is not None]
    duration = (max(t_all) - min(t_all)) if t_all else 0.0
    ev = [r["event"] for r in events]
    s["run"] = {"duration_s": duration, "closed_normally": bool(meta.get("closed")) and "log_stop" in ev,
                "screen_hidden": ev.count("screen_hidden"), "pauses": ev.count("pause"),
                "model_changes": ev.count("model"), "mode_changes": ev.count("mode"),
                "status_rows_not_ready": sum(1 for r in status if r["ready"] == "0"),
                "status_rows": len(status)}

    # ---- camera frames ----
    fps_nom = a.camera_fps
    if fps_nom is None:
        m = re.search(r"(\d+)\D+(\d+)", str(meta.get("camera_fps_range") or ""))
        fps_nom = float(m.group(2)) if m else 30.0
    if frames:
        t = [num(r["t_frame_s"]) for r in frames]
        gaps = [b - a_ for a_, b in zip(t, t[1:])]
        small = [g for g in gaps if g <= 1.0]
        dropped = sum(max(0, round(g * fps_nom) - 1) for g in small)
        interruptions = [g for g in gaps if g > 1.0]
        dropped_all = dropped + sum(max(0, round(g * fps_nom) - 1) for g in interruptions)
        span = (t[-1] - t[0]) if len(t) > 1 else 0.0
        s["frames"] = {
            "n": len(frames), "fps": (len(frames) - 1) / span if span > 0 else None, "nominal_fps": fps_nom,
            "dropped_est": dropped, "drop_pct": 100 * dropped / (len(frames) + dropped),
            "interruptions_over_1s": len(interruptions), "interruption_s": sum(interruptions),
            "drop_pct_incl_interruptions": 100 * dropped_all / (len(frames) + dropped_all),
            "hand_detected_pct": 100 * sum(r["hand"] == "1" for r in frames) / len(frames),
            "timestamp_fallback_frames": sum(r["timestamp_fallback"] == "1" for r in frames),
            "vision_ms": describe([num(r["vision_ms"]) for r in frames]),
            "mediapipe_ms": describe([num(r["mediapipe_ms"]) for r in frames]),
            "convert_ms": describe([num(r["convert_ms"]) for r in frames]),
            "capture_to_done_ms": describe([num(r["capture_to_done_ms"]) for r in frames]),
        }

    # ---- glove counters (status rows) ----
    gl = [r for r in status if r["glove_packets"] not in ("", None)]
    if gl:
        first, last = gl[0], gl[-1]
        pk = int(last["glove_packets"]) - int(first["glove_packets"])
        dr = int(last["glove_dropped"]) - int(first["glove_dropped"])
        s["glove"] = {"packets": pk, "dropped": dr, "bad": int(last["glove_bad"]) - int(first["glove_bad"]),
                      "loss_pct": 100 * dr / (pk + dr) if pk + dr > 0 else None,
                      "reconnects": len({r["glove_connection_id"] for r in gl}) - 1,
                      "rows_not_live": sum(1 for r in gl if r["glove_live"] == "0")}
    for key in ("ble_rtt_start", "ble_rtt_end"):
        if isinstance(meta.get(key), dict):
            s.setdefault("ble", {})[key] = meta[key]

    # ---- results (PT-06) ----
    sel = [r for r in preds if r["shown"] == "1" and (a.mode == "all" or r["mode"] == a.mode)]
    s["results"] = {"n_logged": len(preds), "n_shown_selected": len(sel),
                    "n_not_drawn": sum(1 for r in sel if r["t_drawn_s"] == ""),
                    "n_no_prediction": sum(1 for r in sel if r["label"] == "")}
    t_ui = sorted(num(r["t_ui_s"]) for r in sel if num(r["t_ui_s"]) is not None)
    if len(t_ui) > 1:
        s["results"]["max_gap_between_results_s"] = max(b - a_ for a_, b in zip(t_ui, t_ui[1:]))
    s["latency_ms"] = {c: describe([num(r[f"{c}_ms"]) for r in sel]) for c in COMPONENTS}

    # ---- print ----
    r = s["run"]
    print(f"{d.name}: {s['meta'].get('device_model')} | model {s['meta'].get('model_id')} | app "
          f"{s['meta'].get('app_version_name')} (installed {s['meta'].get('apk_installed_local')})")
    print(f"run: {duration / 60:.2f} min, closed normally: {r['closed_normally']}, app hidden {r['screen_hidden']}x, "
          f"paused {r['pauses']}x, not ready in {r['status_rows_not_ready']}/{r['status_rows']} status rows")
    if "frames" in s:
        f = s["frames"]
        print(f"camera: {f['n']} frames, {f['fps']:.2f} fps (nominal {f['nominal_fps']:.0f}); dropped ~{f['dropped_est']} "
              f"= {f['drop_pct']:.2f} %; {f['interruptions_over_1s']} interruption(s) > 1 s "
              f"({f['interruption_s']:.1f} s; {f['drop_pct_incl_interruptions']:.2f} % incl. them); hand in "
              f"{f['hand_detected_pct']:.1f} % of frames")
    if "glove" in s:
        g = s["glove"]
        loss = f"{g['loss_pct']:.2f} %" if g["loss_pct"] is not None else "n/a"
        print(f"glove: {g['packets']} packets, {g['dropped']} lost ({loss}), {g['bad']} malformed, "
              f"{g['reconnects']} reconnect(s), not live in {g['rows_not_live']} status rows")
    for k, v in s.get("ble", {}).items():
        print(f"{k}: median RTT {v.get('median_ms')} ms, p95 {v.get('p95_ms')} ms, one-way est {v.get('one_way_est_ms')} ms (n {v.get('n')})")
    print(f"results ({a.mode}, shown): {len(sel)} of {len(preds)} logged; not drawn {s['results']['n_not_drawn']}; "
          f"max gap {s['results'].get('max_gap_between_results_s', float('nan')):.2f} s")
    print(f"{'component (ms)':24s} {'N':>5s} {'mean':>8s} {'SD':>8s} {'median':>8s} {'p95':>8s} {'max':>8s}")
    for c in COMPONENTS:
        v = s["latency_ms"][c]
        if v:
            print(f"{c:24s} {v['n']:5d} {v['mean']:8.1f} {v['sd']:8.1f} {v['median']:8.1f} {v['p95']:8.1f} {v['max']:8.1f}")

    # ---- checks ----
    def check(label, ok):
        checks.append({"check": label, "pass": ok})
        print(f"  {'PASS' if ok else 'FAIL' if ok is False else 'n/a '}  {label}")

    print(f"checks (SO4 limits on the {a.stat}):")
    for c in ("vision", "inference", "render", "total"):
        v = s["latency_ms"][c]
        check(f"{c} {a.stat} <= {SO4[c]:.0f} ms ({v[a.stat]:.1f})" if v else f"{c}: no data",
              (v[a.stat] <= SO4[c]) if v else None)
    ow = [v.get("one_way_est_ms") for v in s.get("ble", {}).values() if isinstance(v.get("one_way_est_ms"), (int, float))]
    check(f"sensor (BLE one-way est, worst of start/end) <= {SO4['sensor']:.0f} ms ({max(ow) if ow else 'n/a'})",
          (max(ow) <= SO4["sensor"]) if ow else None)
    if a.min_minutes is not None:
        check(f"run >= {a.min_minutes} min ({duration / 60:.2f})", duration >= 60 * a.min_minutes)
        check("log closed normally (no crash / kill)", r["closed_normally"])
        check("app never left the screen", r["screen_hidden"] == 0)
    if a.max_frame_drop_pct is not None and "frames" in s:
        f = s["frames"]
        check(f"camera frame drop <= {a.max_frame_drop_pct} % ({f['drop_pct_incl_interruptions']:.2f} % incl. interruptions)",
              f["drop_pct_incl_interruptions"] <= a.max_frame_drop_pct)
    s["checks"] = checks
    s["stat"] = a.stat

    out = Path(a.json) if a.json else d / "summary.json"
    out.write_text(json.dumps(s, indent=2), encoding="utf-8")
    print(f"wrote {out}")
    sys.exit(1 if any(c["pass"] is False for c in checks) else 0)


if __name__ == "__main__":
    main()
