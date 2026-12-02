#!/usr/bin/env python3
"""Log the BLE glove stream to files for the SO1 tests (UT-02, UT-03, PT-01 b, IT-01, EH-01).

    python tests/tools/glove_log.py --out tests/UT-03/2026-12-05_run01 --seconds 60
           [--ping-every 0.2] [--cal] [--reconnect] [--note "glove worn, host 1 m"]

Writes into --out (created; refuses to overwrite an existing packets.csv):
  packets.csv  one row per DATA notification: host time, size, decoded packet (raw integer units:
               flex = ADC counts minus baseline, acc = m/s^2 x100, gyro = rad/s x1000), hex if malformed
  status.csv   every STATUS line from the glove (MPU:OK, CAL:DONE ..., PONG:<id>)
  pings.csv    PING:<id> sent / PONG:<id> received, round trip in ms
  events.csv   scan, connect, disconnect, reconnect attempts
  meta.json    arguments, start time, computer, Python/bleak versions, glove address, MTU
Files are flushed as they are written, so a power cut keeps what was logged.
Analyse with:  python tests/tools/glove_stats.py <out folder>

Run with the recorder's venv (has bleak):  MediaPipe\\venv\\Scripts\\python.exe tests\\tools\\glove_log.py ...
The glove must not be connected to a phone at the same time (BLE allows one central).
STATUS: written 2026-11-28, NOT yet run against the real glove.
"""
import argparse
import asyncio
import csv
import json
import platform
import struct
import sys
import time
from datetime import datetime
from pathlib import Path

try:
    import bleak
    from bleak import BleakClient, BleakScanner
except ImportError:
    sys.exit(f"bleak is not installed for this Python. Run:\n  \"{sys.executable}\" -m pip install bleak")

VERSION = "glove_log 2026-11-28"
NAME = "AISL_Glove"
SERVICE = "e1273d67-cf0f-4bb7-9477-4f5d92124a6f"
DATA = "ecbd02f0-3d5f-4ad5-952a-9e75b163eeab"
STATUS = "493ccb74-46cd-4966-8a16-ba3cca3fd116"
CMD = "b8b472e5-964d-4b06-ae50-19a91cccb0a2"
PACKET = struct.Struct("<HI5h3h3hB")   # 29 bytes, see hand_sign_glove_ble.ino
PACKET_COLS = ["seq", "t_ms", "f1", "f2", "f3", "f4", "f5",
               "acc_x", "acc_y", "acc_z", "gyro_x", "gyro_y", "gyro_z", "flags"]


class Log:
    def __init__(self, out: Path):
        self.t0 = time.perf_counter()
        self.files, self.writers = {}, {}
        for name, cols in [("packets", ["host_t", "size", "ok"] + PACKET_COLS + ["hex"]),
                           ("status", ["host_t", "text"]),
                           ("pings", ["id", "sent_host_t", "recv_host_t", "rtt_ms"]),
                           ("events", ["host_t", "event", "detail"])]:
            f = open(out / f"{name}.csv", "w", newline="", encoding="utf-8")
            w = csv.writer(f)
            w.writerow(cols)
            self.files[name], self.writers[name] = f, w

    def now(self):
        return time.perf_counter() - self.t0

    def row(self, name, values):
        self.writers[name].writerow(values)
        self.files[name].flush()

    def event(self, event, detail=""):
        t = self.now()
        self.row("events", [f"{t:.6f}", event, detail])
        print(f"[{t:8.3f}] {event} {detail}")

    def close(self):
        for f in self.files.values():
            f.close()


async def find_glove(log, timeout):
    log.event("scan_start")
    dev = await BleakScanner.find_device_by_filter(
        lambda d, adv: (adv.local_name or d.name) == NAME or SERVICE in [u.lower() for u in (adv.service_uuids or [])],
        timeout=timeout)
    log.event("scan_end", dev.address if dev else "not found")
    return dev


async def run(a, out):
    log = Log(out)
    meta = {"script": VERSION, "started_local": datetime.now().isoformat(timespec="seconds"),
            "args": vars(a), "python": sys.version.split()[0], "bleak": getattr(bleak, "__version__", "?"),
            "computer": platform.node(), "os": platform.platform(), "glove_address": None, "mtu": None}
    pings_sent = {}
    state = {"connected": False, "cal_done": asyncio.Event()}
    end = time.perf_counter() + a.seconds

    def on_data(_s, data):
        t = log.now()
        b = bytes(data)
        if len(b) == PACKET.size:
            log.row("packets", [f"{t:.6f}", len(b), 1, *PACKET.unpack(b), ""])
        else:
            log.row("packets", [f"{t:.6f}", len(b), 0] + [""] * len(PACKET_COLS) + [b.hex()])

    def on_status(_s, data):
        t = log.now()
        text = bytes(data).decode(errors="replace").strip()
        log.row("status", [f"{t:.6f}", text])
        if text.startswith("PONG:"):
            pid = text[5:]
            if pid in pings_sent:
                sent = pings_sent.pop(pid)
                log.row("pings", [pid, f"{sent:.6f}", f"{t:.6f}", f"{(t - sent) * 1000:.3f}"])
        elif text.startswith("CAL:DONE"):
            state["cal_done"].set()
            print(f"  {text}")
        elif not text.startswith("PONG"):
            print(f"  glove: {text}")

    def on_disconnect(_c):
        state["connected"] = False
        log.event("disconnected")

    ping_id = 0
    first = True
    try:
        while time.perf_counter() < end:
            dev = await find_glove(log, timeout=min(15.0, max(1.0, end - time.perf_counter())))
            if dev is None:
                if not a.reconnect:
                    print(f"'{NAME}' not found. Is it powered, and not connected to a phone?")
                    break
                continue
            meta["glove_address"] = dev.address
            try:
                log.event("connect_attempt", dev.address)
                async with BleakClient(dev, timeout=20.0, disconnected_callback=on_disconnect) as client:
                    meta["mtu"] = getattr(client, "mtu_size", None)
                    await client.start_notify(STATUS, on_status)
                    await client.start_notify(DATA, on_data)
                    state["connected"] = True
                    log.event("connected", f"mtu={meta['mtu']}")
                    if a.cal and first:
                        print("  sending CAL: keep the hand open and still ...")
                        state["cal_done"].clear()
                        await client.write_gatt_char(CMD, b"CAL", response=True)
                        try:
                            await asyncio.wait_for(state["cal_done"].wait(), 10)
                        except asyncio.TimeoutError:
                            log.event("cal_timeout")
                    first = False
                    next_ping = time.perf_counter()
                    while state["connected"] and time.perf_counter() < end:
                        if a.ping_every and time.perf_counter() >= next_ping:
                            ping_id += 1
                            pings_sent[str(ping_id)] = log.now()
                            try:
                                await client.write_gatt_char(CMD, f"PING:{ping_id}".encode(), response=False)
                            except Exception as e:  # link may drop between the check and the write
                                log.event("ping_write_failed", f"{type(e).__name__}: {e}")
                            next_ping += a.ping_every
                        await asyncio.sleep(0.01)
            except Exception as e:
                log.event("connection_error", f"{type(e).__name__}: {e}")
            if not a.reconnect:
                break
            if time.perf_counter() < end:
                log.event("reconnect_wait")
                await asyncio.sleep(0.5)
    finally:
        meta["ended_local"] = datetime.now().isoformat(timespec="seconds")
        meta["pings_unanswered"] = len(pings_sent)
        (out / "meta.json").write_text(json.dumps(meta, indent=2), encoding="utf-8")
        log.close()
    print(f"done. Files in {out}\nanalyse:  python tests/tools/glove_stats.py \"{out}\"")


def main():
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("--out", required=True, help="output folder, e.g. tests/UT-03/2026-12-05_run01")
    ap.add_argument("--seconds", type=float, default=60.0)
    ap.add_argument("--ping-every", type=float, default=0.0, help="send PING every N s (PT-01 b); 0 = off")
    ap.add_argument("--cal", action="store_true", help="send CAL once after connecting (hand open, still)")
    ap.add_argument("--reconnect", action="store_true", help="keep reconnecting until --seconds is up (EH-01)")
    ap.add_argument("--note", default="", help="free text saved in meta.json (conditions, who, where)")
    a = ap.parse_args()
    out = Path(a.out)
    out.mkdir(parents=True, exist_ok=True)
    if (out / "packets.csv").exists():
        sys.exit(f"{out / 'packets.csv'} exists; raw data is never overwritten. Use a new --out folder.")
    asyncio.run(run(a, out))


if __name__ == "__main__":
    main()
