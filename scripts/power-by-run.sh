#!/usr/bin/env bash
# Battery drain and thermal state from an Instruments trace recorded with the Power Profiler template
# (phase 7, docs/audio-engine.md: Performance targets, P4).
#
#   scripts/power-by-run.sh <file.trace> [<process regex>]     # default Limusic
#
# Record wirelessly (phone unplugged, on the Mac's Wi-Fi): on the cable the drain rate isn't reported.
# Power Profiler refuses --all-processes (Location Energy Model), so attach to the app:
#   xcrun xctrace record --template 'Power Profiler' --device <udid> --attach <pid> --time-limit 15m --output x.trace
# Prints the system drain rate (%/hr, time-weighted mean, median, p90), time per thermal state, whether the
# phone was charging, and for the matching process its CPU instructions and Wi-Fi/cellular bytes.
set -euo pipefail
trace="${1:?usage: $0 <file.trace> [<process regex>]}"
match="${2:-Limusic}"
tmp="$(mktemp -d)"
trap 'rm -rf "$tmp"' EXIT
for s in SystemPowerLevel device-thermal-state-intervals DeviceChargingState ProcessSubsystemPowerImpact; do
  xcrun xctrace export --input "$trace" \
    --xpath "/trace-toc/run[@number=\"1\"]/data/table[@schema=\"$s\"]" > "$tmp/$s.xml" 2>/dev/null || true
done
python3 -I - "$tmp" "$match" <<'PY'
import sys, os, re, statistics, xml.etree.ElementTree as ET
tmp, match = sys.argv[1], re.compile(sys.argv[2])

def rows(name):
    path = os.path.join(tmp, name + ".xml")
    if not os.path.exists(path) or os.path.getsize(path) == 0:
        return
    cols, fmt, text = [], {}, {}
    try:
        it = ET.iterparse(path, events=("end",))
        for _, el in it:
            if el.tag == "mnemonic":
                cols.append(el.text)
            for d in el.iter():
                k = d.get("id")
                if k is not None and k not in fmt:
                    fmt[k] = d.get("fmt", ""); text[k] = d.text or ""
            if el.tag != "row":
                continue
            out = {}
            for c, d in zip(cols, list(el)):
                if d.tag == "sentinel":
                    continue
                k = d.get("id") or d.get("ref")
                out[c] = (fmt.get(k, d.get("fmt", "")), text.get(k, d.text or ""))
            yield out
            el.clear()
    except ET.ParseError:
        return

ns = lambda r, c: int(r[c][1]) if c in r and r[c][1].strip().lstrip("-").isdigit() else None

# System drain rate, one row a second; fmt is e.g. "14.7%/hr".
drain = []
for r in rows("SystemPowerLevel"):
    if "power-usage" not in r:
        continue
    m = re.match(r"([\d.]+)", r["power-usage"][0])
    d = ns(r, "duration")
    if m and d:
        drain.append((float(m.group(1)), d))
if drain:
    total = sum(d for _, d in drain)
    mean = sum(v * d for v, d in drain) / total
    vals = sorted(v for v, _ in drain)
    p90 = vals[min(len(vals) - 1, int(0.9 * len(vals)))]
    print(f"drain     mean {mean:5.2f} %/hr  median {statistics.median(vals):5.2f}  p90 {p90:5.2f}  over {total / 1e9 / 60:5.1f} min ({len(drain)} readings)")
else:
    print("drain     none recorded (on the cable? record wirelessly)")

thermal = {}
for r in rows("device-thermal-state-intervals"):
    if "thermal-state" in r and ns(r, "duration"):
        thermal[r["thermal-state"][0]] = thermal.get(r["thermal-state"][0], 0) + ns(r, "duration")
print("thermal   " + ("  ".join(f"{k} {v / 1e9 / 60:.1f} min" for k, v in thermal.items()) or "none recorded"))

charging = sum(ns(r, "duration") or 0 for r in rows("DeviceChargingState"))
print(f"charging  {charging / 1e9 / 60:.1f} min" + ("  <- not a battery run" if charging else ""))

instr, rx, tx, crx, ctx, name = 0, 0, 0, 0, 0, None
for r in rows("ProcessSubsystemPowerImpact"):
    if "process-name" not in r or not match.search(r["process-name"][0]):
        continue
    name = r["process-name"][0]
    instr += ns(r, "cpu-instructions") or 0
    rx += ns(r, "wifi-received") or 0; tx += ns(r, "wifi-transmitted") or 0
    crx += ns(r, "cellular-received") or 0; ctx += ns(r, "cellular-transmitted") or 0
if name:
    mb = lambda b: b / 1048576
    print(f"{name:9s} {instr / 1e9:8.2f} G instructions  Wi-Fi rx {mb(rx):6.1f} tx {mb(tx):5.1f} MB  cellular rx {mb(crx):6.1f} tx {mb(ctx):5.1f} MB")
else:
    print(f"no rows for {match.pattern}")
PY
