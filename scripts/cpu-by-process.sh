#!/usr/bin/env bash
# CPU time per process from an Instruments time profile (phase 7, docs/audio-engine.md: Performance targets).
#
# AVPlayer decodes in the system media daemons, not in our process, so a playback cost is the sum of the
# app and those daemons. This sums the Time Profiler samples' weights per process and prints that sum,
# per minute too, with the thermal states seen.
#
#   scripts/cpu-by-process.sh <file.trace>                 # sum a trace already recorded
#   scripts/cpu-by-process.sh --record <seconds> <out.trace>
#       records the iPhone ($IOS_DEVICE_UDID, from `source iosApp/local.env`) with Time Profiler and
#       Thermal State for every process (xctrace can't attach to the app, 4.9), then sums it.
#
# The counted set is CPU_PROCESSES (a regex on the process name), by default the app and the media daemons
# that exist on some iOS versions: Limusic, mediaplaybackd, audiomxd, mediaserverd. The top others are listed
# too, so a cost that moved somewhere else shows up.
#
# WINDOW=<from>:<to> (seconds from the trace's start) counts only the samples in that span, so one long
# recording started while the phone is unlocked can be cut into runs after the lock (xctrace can't start
# a recording on a locked iPhone, 7.2b).
set -euo pipefail

if [[ "${1:-}" == "--record" ]]; then
  seconds="${2:?seconds}"
  trace="${3:?output .trace}"
  : "${IOS_DEVICE_UDID:?source iosApp/local.env first}"
  rm -rf "$trace"
  xcrun xctrace record --template 'Time Profiler' --instrument 'Thermal State' \
    --device "$IOS_DEVICE_UDID" --all-processes --time-limit "${seconds}s" --output "$trace" >/dev/null
else
  trace="${1:?usage: $0 <file.trace> | --record <seconds> <out.trace>}"
fi

tmp="$(mktemp -d)"
trap 'rm -rf "$tmp"' EXIT
xcrun xctrace export --input "$trace" --xpath '/trace-toc/run[@number="1"]/data/table[@schema="time-profile"]' > "$tmp/tp.xml"
xcrun xctrace export --input "$trace" --xpath '/trace-toc/run[@number="1"]/data/table[@schema="device-thermal-state-intervals"]' \
  > "$tmp/thermal.xml" 2>/dev/null || true
xcrun xctrace export --input "$trace" --toc > "$tmp/toc.xml"

WINDOW="${WINDOW:-}" CPU_PROCESSES="${CPU_PROCESSES:-^(Limusic|mediaplaybackd|audiomxd|mediaserverd)$}" \
  python3 -I - "$tmp/tp.xml" "$tmp/thermal.xml" "$tmp/toc.xml" <<'PY'
import os, re, sys
import xml.etree.ElementTree as ET

tp, thermal, toc = sys.argv[1:4]
counted = re.compile(os.environ["CPU_PROCESSES"])
window = [float(x) * 1e9 for x in os.environ["WINDOW"].split(":")] if os.environ["WINDOW"] else None

# Rows dedupe repeated values: the first one carries id= and fmt=, later ones only ref=.
fmt, text = {}, {}
per_process = {}
for _, el in ET.iterparse(tp, events=("end",)):
    if el.get("id") is not None:
        fmt[el.get("id")] = el.get("fmt", "")
        text[el.get("id")] = el.text or ""
    if el.tag != "row":
        continue
    if window:
        t = el.find("sample-time")
        ts = int(text.get(t.get("id") or t.get("ref"), "0") or 0) if t is not None else -1
        if not window[0] <= ts < window[1]:
            el.clear()
            continue
    proc = el.find("process")
    weight = el.find("weight")
    if proc is not None and weight is not None:
        name = fmt.get(proc.get("id") or proc.get("ref"), "?")
        ns = int(text.get(weight.get("id") or weight.get("ref"), "0") or 0)
        per_process[name] = per_process.get(name, 0) + ns
    el.clear()

duration = None
try:
    d = ET.parse(toc).find(".//summary/duration")
    duration = float(d.text) if d is not None else None
except ET.ParseError:
    pass

if window:
    duration = (window[1] - window[0]) / 1e9

def short(p):  # "Limusic (1234)" -> "Limusic"
    return re.sub(r" \(\d+\)$", "", p)

total = {}
for p, ns in per_process.items():
    total[short(p)] = total.get(short(p), 0) + ns

counted_ns = sum(ns for p, ns in total.items() if counted.search(p))
per_min = lambda ns: f"{ns / 1e9 / duration * 60:.2f} s/min" if duration else "?"
print((f"window {os.environ['WINDOW']}: " if window else "trace: ") + (f"{duration:.1f} s" if duration else "duration unknown"))
print(f"{'process':32} {'CPU s':>8} {'per min':>12}")
for p, ns in sorted(total.items(), key=lambda kv: -kv[1]):
    if counted.search(p):
        print(f"{p:32} {ns / 1e9:8.3f} {per_min(ns):>12}  *")
print(f"{'counted total (*)':32} {counted_ns / 1e9:8.3f} {per_min(counted_ns):>12}")
print("top others:")
for p, ns in [kv for kv in sorted(total.items(), key=lambda kv: -kv[1]) if not counted.search(kv[0])][:10]:
    print(f"  {p:30} {ns / 1e9:8.3f} {per_min(ns):>12}")
print(f"all processes: {sum(total.values()) / 1e9:.3f} s")

states = []
try:
    for row in ET.parse(thermal).iter("row"):
        for el in row.iter("thermal-state"):
            if el.get("fmt"):
                states.append(el.get("fmt"))
except (ET.ParseError, FileNotFoundError):
    pass
print("thermal: " + (", ".join(dict.fromkeys(states)) if states else "not recorded"))
PY
