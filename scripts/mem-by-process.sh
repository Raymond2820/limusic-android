#!/usr/bin/env bash
# Memory per process from an Instruments trace recorded with the Activity Monitor template
# (phase 7, docs/audio-engine.md: Performance targets, P7).
#
#   scripts/mem-by-process.sh <file.trace> [<process regex>]     # default Limusic
#
# Prints, per matching process, the physical footprint (what Xcode's memory gauge and jetsam count) and
# real (resident) memory over the trace's samples: min, median and max in MB.
#   xcrun xctrace record --template 'Activity Monitor' --device <udid> --all-processes --time-limit 20s --output x.trace
set -euo pipefail
trace="${1:?usage: $0 <file.trace> [<process regex>]}"
match="${2:-Limusic}"
tmp="$(mktemp -d)"
trap 'rm -rf "$tmp"' EXIT
xcrun xctrace export --input "$trace" \
  --xpath '/trace-toc/run[@number="1"]/data/table[@schema="activity-monitor-process-live"]' > "$tmp/am.xml" 2>/dev/null
python3 -I - "$tmp/am.xml" "$match" <<'PY'
import sys, re, statistics, xml.etree.ElementTree as ET
path, match = sys.argv[1], re.compile(sys.argv[2])
cols, fmt, text = [], {}, {}
def val(el):
    k = el.get("id") or el.get("ref")
    return fmt.get(k, el.get("fmt", "")), text.get(k, el.text or "")
samples = {}
for _, el in ET.iterparse(path, events=("end",)):
    if el.tag == "mnemonic":
        cols.append(el.text)
    for d in el.iter():
        if d.get("id") is not None and d.get("id") not in fmt:
            fmt[d.get("id")] = d.get("fmt", ""); text[d.get("id")] = d.text or ""
    if el.tag != "row":
        continue
    row = dict(zip(cols, list(el)))
    name = val(row["process"])[0]
    if not match.search(name):
        continue
    name = re.sub(r"\s*\(\d+\)$", "", name)
    try:
        fp = int(val(row["memory-physical-footprint"])[1]); real = int(val(row["memory-real"])[1])
    except (KeyError, ValueError):
        continue
    samples.setdefault(name, []).append((fp, real))
    el.clear()
if not samples:
    sys.exit(f"no samples for {match.pattern}")
mb = lambda b: b / 1048576
for name, s in samples.items():
    for label, i in (("footprint", 0), ("real", 1)):
        v = [x[i] for x in s]
        print(f"{name:20s} {label:9s} min {mb(min(v)):7.1f}  median {mb(statistics.median(v)):7.1f}  max {mb(max(v)):7.1f} MB  ({len(v)} samples)")
PY
