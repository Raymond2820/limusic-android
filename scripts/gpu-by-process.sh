#!/usr/bin/env bash
# GPU busy time and frames per process from an Instruments trace recorded with the GPU instrument
# (phase 7, docs/audio-engine.md: Performance targets, P5 and P9).
#
#   scripts/gpu-by-process.sh <file.trace> [<from> <to>]     # seconds from the trace's start; default the whole trace
#
# Busy = the union of the process's metal-gpu-intervals (every channel) over the window. Frames = distinct
# Metal frame numbers per second; on the 120 Hz iPhone a playing Classic player reads above 120 (7.2b: 152/s),
# so compare runs counted this way with each other, not with the display rate.
set -euo pipefail
trace="${1:?usage: $0 <file.trace> [<from> <to>]}"
from="${2:-0}"; to="${3:-1e9}"
tmp="$(mktemp -d)"
trap 'rm -rf "$tmp"' EXIT
xcrun xctrace export --input "$trace" --xpath '/trace-toc/run[@number="1"]/data/table[@schema="metal-gpu-intervals"]' \
  > "$tmp/gpu.xml" 2>/dev/null
python3 -I - "$tmp/gpu.xml" "$from" "$to" <<'PY'
import sys, re, xml.etree.ElementTree as ET
path, lo, hi = sys.argv[1], float(sys.argv[2]) * 1e9, float(sys.argv[3]) * 1e9
fmt, text = {}, {}
def val(el):
    k = el.get("id") or el.get("ref")
    return fmt.get(k, ""), text.get(k, "")
iv, frames = {}, {}
for _, el in ET.iterparse(path, events=("end",)):
    if el.get("id") is not None:
        fmt[el.get("id")] = el.get("fmt", ""); text[el.get("id")] = el.text or ""
    if el.tag != "row": continue
    ch = list(el)
    start = int(val(ch[0])[1]); dur = int(val(ch[1])[1])
    proc = re.sub(r" \(\d+\)$", "", val(ch[10])[0]) if ch[10].tag != "sentinel" else "(none)"
    frame = val(ch[3])[1] if ch[3].tag != "sentinel" else None
    a, b = max(start, lo), min(start + dur, hi)
    if b > a:
        iv.setdefault(proc, []).append((a, b))
        if frame is not None: frames.setdefault(proc, set()).add(frame)
    el.clear()
def union(xs):
    tot, cur = 0, None
    for a, b in sorted(xs):
        if cur is None or a > cur[1]:
            if cur: tot += cur[1] - cur[0]
            cur = [a, b]
        else: cur[1] = max(cur[1], b)
    return tot + (cur[1] - cur[0] if cur else 0)
hi = min(hi, max((b for v in iv.values() for _, b in v), default=hi))
span = hi - lo
allv = [x for v in iv.values() for x in v]
print(f"window {span/1e9:.1f} s, GPU busy (any process) {union(allv)/span*100:.0f}%")
for p, v in sorted(iv.items(), key=lambda kv: -union(kv[1]))[:6]:
    print(f"  {p:28} busy {union(v)/span*100:5.1f}%  frames {len(frames.get(p, ()))}  ({len(frames.get(p, ()))/(span/1e9):.0f}/s)")
PY
