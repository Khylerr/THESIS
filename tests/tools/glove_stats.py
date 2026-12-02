#!/usr/bin/env python3
"""Analyse a glove_log.py folder (and optionally a USB serial timing log) for the SO1 tests.

    python tests/tools/glove_stats.py <log folder> [--min-rate 50] [--max-oneway-p95 20]
           [--serial-log serial.txt] [--json summary.json]

Reports, per connected segment and in total:
  - sampling rate on the glove's own clock: seq steps / (last t_ms - first t_ms)   (UT-03)
    and the received rate (packets that arrived - 1) / same time; the gap is lost packets
  - device interval mean / SD / max, host inter-arrival mean / SD / max
  - lost packets from seq gaps (the firmware counts seq even while disconnected, so gaps
    across a reconnect are reported as reconnect time, not as loss)                (UT-03, IT-01)
  - malformed packets, flag bits: MPU ok, calibrated, saturation per finger        (UT-02, IT-01, EH-03)
  - per-channel range (max - min) so "all axes respond" can be checked              (UT-02)
  - PING/PONG round trip and one-way = RTT / 2: N, mean, SD, median, p95, max       (PT-01 b)
  - disconnect -> reconnect times                                                    (EH-01)
--serial-log: a copy of the USB serial monitor with the firmware's PRINT_TIMING_US lines
  ("[TIMING] read_us:<n> notify_us:<n>"): read time N, mean, SD, p95, max         (PT-01 a)
Standard library only.
"""
import argparse
import csv
import json
import re
import statistics
import sys
from pathlib import Path

CHANNELS = ["f1", "f2", "f3", "f4", "f5", "acc_x", "acc_y", "acc_z", "gyro_x", "gyro_y", "gyro_z"]


def describe(v):
    v = sorted(v)
    if not v:
        return None
    # 95th percentile, linear interpolation between ranks (same as numpy's default)
    p95 = statistics.quantiles(v, n=20, method="inclusive")[18] if len(v) > 1 else v[0]
    return {"n": len(v), "mean": statistics.fmean(v), "sd": statistics.stdev(v) if len(v) > 1 else 0.0,
            "median": statistics.median(v), "p95": p95, "min": v[0], "max": v[-1]}


def fmt(d, unit=""):
    if not d:
        return "n/a"
    return (f"N {d['n']}, mean {d['mean']:.3f}{unit}, SD {d['sd']:.3f}, median {d['median']:.3f}, "
            f"p95 {d['p95']:.3f}, min {d['min']:.3f}, max {d['max']:.3f}{unit}")


def read_csv(p):
    if not p.exists():
        return []
    with open(p, newline="", encoding="utf-8") as f:
        return list(csv.DictReader(f))


def main():
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("folder")
    ap.add_argument("--min-rate", type=float, help="pass if the total device-clock rate >= this (Hz)")
    ap.add_argument("--max-oneway-p95", type=float, help="pass if p95 of RTT/2 <= this (ms)")
    ap.add_argument("--serial-log", help="USB serial capture with [TIMING] lines (PT-01 a)")
    ap.add_argument("--json", help="write the summary here (default: <folder>/summary.json)")
    a = ap.parse_args()
    folder = Path(a.folder)

    packets = read_csv(folder / "packets.csv")
    events = read_csv(folder / "events.csv")
    pings = read_csv(folder / "pings.csv")
    status = read_csv(folder / "status.csv")
    if not packets and not a.serial_log:
        sys.exit(f"no packets logged in {folder} (see its events.csv)")

    good = [p for p in packets if p["ok"] == "1"]
    malformed = len(packets) - len(good)
    connects = sorted(float(e["host_t"]) for e in events if e["event"] == "connected")
    disconnects = sorted(float(e["host_t"]) for e in events if e["event"] == "disconnected")

    # split packets into connected segments (by host time of each "connected" event)
    segments = [[] for _ in range(max(1, len(connects)))]
    for p in good:
        t = float(p["host_t"])
        i = max(0, sum(1 for c in connects if c <= t) - 1)
        segments[i].append(p)

    summary = {"folder": str(folder), "packets_total": len(packets), "packets_ok": len(good),
               "malformed": malformed, "segments": []}
    tot_n = tot_steps = tot_span = tot_lost = 0
    all_dev_dt, all_host_dt = [], []
    for k, seg in enumerate(segments):
        if len(seg) < 2:
            continue
        seq = [int(p["seq"]) for p in seg]
        tms = [int(p["t_ms"]) for p in seg]
        host = [float(p["host_t"]) for p in seg]
        seq_steps = sum((b - a_) & 0xFFFF for a_, b in zip(seq, seq[1:]))   # samples the glove made
        lost = seq_steps - (len(seg) - 1)
        dev_dt = [((b - a_) & 0xFFFFFFFF) for a_, b in zip(tms, tms[1:])]
        host_dt = [(b - a_) * 1000 for a_, b in zip(host, host[1:])]
        span_s = sum(dev_dt) / 1000
        sampled = seq_steps / span_s if span_s > 0 else float("nan")
        received = (len(seg) - 1) / span_s if span_s > 0 else float("nan")
        tot_steps += seq_steps
        tot_n += len(seg) - 1
        tot_span += span_s
        tot_lost += lost
        all_dev_dt += dev_dt
        all_host_dt += host_dt
        summary["segments"].append({"segment": k, "packets": len(seg), "device_span_s": span_s,
                                    "rate_hz_sampled": sampled, "rate_hz_received": received,
                                    "lost": lost, "lost_pct": 100 * lost / (len(seg) + lost)})
    rate_total = tot_steps / tot_span if tot_span > 0 else None
    summary.update({
        "rate_hz_sampled_total": rate_total,
        "rate_hz_received_total": tot_n / tot_span if tot_span > 0 else None,
        "lost_total": tot_lost,
        "lost_pct_total": 100 * tot_lost / (len(good) + tot_lost) if good else None,
        "device_interval_ms": describe(all_dev_dt),
        "host_interarrival_ms": describe(all_host_dt),
    })
    if good:
        flags = [int(p["flags"]) for p in good]
        summary["flags_frac"] = {"mpu_ok": sum(f & 1 for f in flags) / len(flags),
                                 "calibrated": sum((f >> 1) & 1 for f in flags) / len(flags)}
        summary["flags_frac"].update({f"saturated_f{i + 1}": sum((f >> (2 + i)) & 1 for f in flags) / len(flags)
                                      for i in range(5)})
        summary["channel_range"] = {c: max(int(p[c]) for p in good) - min(int(p[c]) for p in good)
                                    for c in CHANNELS}
    rtt = [float(p["rtt_ms"]) for p in pings]
    summary["rtt_ms"] = describe(rtt)
    summary["oneway_est_ms"] = describe([r / 2 for r in rtt])
    summary["reconnect_s"] = [round(min(c for c in connects if c > d) - d, 3)
                              for d in disconnects if any(c > d for c in connects)]
    summary["status_lines"] = [s["text"] for s in status if not s["text"].startswith("PONG")][:20]

    if a.serial_log:
        rx = re.compile(r"read_us:(\d+)\s+notify_us:(\d+)")
        read_us, notify_us = [], []
        for line in Path(a.serial_log).read_text(encoding="utf-8", errors="replace").splitlines():
            m = rx.search(line)
            if m:
                read_us.append(int(m.group(1)) / 1000)
                notify_us.append(int(m.group(2)) / 1000)
        summary["firmware_read_ms"] = describe(read_us)
        summary["firmware_notify_ms"] = describe(notify_us)

    # print
    print(f"packets: {len(packets)} ({malformed} malformed), segments: {len(summary['segments'])}")
    for s in summary["segments"]:
        print(f"  segment {s['segment']}: {s['packets']} packets over {s['device_span_s']:.2f} s device time:"
              f" sampled {s['rate_hz_sampled']:.3f} Hz, received {s['rate_hz_received']:.3f} Hz,"
              f" lost {s['lost']} ({s['lost_pct']:.2f} %)")
    if rate_total is not None:
        print(f"sampling rate (glove, device clock, all segments): {rate_total:.3f} Hz; received "
              f"{summary['rate_hz_received_total']:.3f} Hz; lost {tot_lost} ({summary['lost_pct_total']:.2f} %)")
    print(f"device interval: {fmt(summary['device_interval_ms'], ' ms')}")
    print(f"host inter-arrival: {fmt(summary['host_interarrival_ms'], ' ms')}")
    if good:
        print(f"flags: {json.dumps({k: round(v, 4) for k, v in summary['flags_frac'].items()})}")
        print(f"channel range (max-min, raw units): {summary['channel_range']}")
    print(f"round trip: {fmt(summary['rtt_ms'], ' ms')}")
    print(f"one-way (RTT/2): {fmt(summary['oneway_est_ms'], ' ms')}")
    if summary["reconnect_s"]:
        print(f"disconnect -> reconnect (s): {summary['reconnect_s']}")
    if a.serial_log:
        print(f"firmware read time: {fmt(summary['firmware_read_ms'], ' ms')}")
        print(f"firmware notify call: {fmt(summary['firmware_notify_ms'], ' ms')}")

    checks = []
    if a.min_rate is not None:
        checks.append((f"sampling rate >= {a.min_rate} Hz", rate_total is not None and rate_total >= a.min_rate))
    if a.max_oneway_p95 is not None:
        ow = summary["oneway_est_ms"]
        checks.append((f"p95 one-way <= {a.max_oneway_p95} ms", bool(ow) and ow["p95"] <= a.max_oneway_p95))
    for label, ok in checks:
        print(f"  {'PASS' if ok else 'FAIL'}  {label}")
    summary["checks"] = [{"check": l, "pass": ok} for l, ok in checks]

    out = Path(a.json) if a.json else folder / "summary.json"
    out.write_text(json.dumps(summary, indent=2), encoding="utf-8")
    print(f"wrote {out}")
    sys.exit(1 if any(not ok for _, ok in checks) else 0)


if __name__ == "__main__":
    main()
