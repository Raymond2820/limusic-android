#!/usr/bin/env python3
"""Where the app's CPU goes inside the audio render, from an iPhone Time Profiler trace (7.10b, for 7.14).

Each Limusic sample is charged to the innermost audio unit on its stack (EQ, time-pitch, mixer, converter,
player node), else "other". Run on the time-profile export, not the .trace:

    xcrun xctrace export --input x.trace --xpath '/trace-toc/run[@number="1"]/data/table[@schema="time-profile"]' > tp.xml
    python3 -I scripts/cpu-by-unit.py tp.xml [process-prefix]

The whole trace is counted (no WINDOW); the export dedupes with id/ref attributes, resolved here.
"""
import sys
import xml.etree.ElementTree as ET
from collections import Counter

UNITS = ("NewTimePitch", "NBandEQ", "MultiChannelMixer", "PlayerNode", "AudioConverter", "Converter")

root = ET.parse(sys.argv[1]).getroot()
prefix = sys.argv[2] if len(sys.argv) > 2 else "Limusic"
by_id = {el.get("id"): el for el in root.iter() if el.get("id")}


def res(el):
    ref = el.get("ref")
    return by_id[ref] if ref is not None else el


threads, units, frames_hit = Counter(), Counter(), Counter()
for row in root.iter("row"):
    proc = row.find("process")
    if proc is None or not (res(proc).get("fmt") or "").startswith(prefix):
        continue
    weight = row.find("weight")
    ns = int(res(weight).text or 0) if weight is not None else 0
    thread = row.find("thread")
    if thread is not None:
        threads[res(thread).get("fmt", "?").split(" (")[0]] += ns
    bt = row.find("tagged-backtrace")
    if bt is None:
        bt = row.find("backtrace")
    hit = "other"
    if bt is not None:
        for frame in (res(f) for f in res(bt).findall("frame")):
            name = frame.get("name", "")
            unit = next((u for u in UNITS if u.lower() in name.lower()), None)
            if unit:
                hit = unit
                frames_hit[name[:90]] += ns
                break
    units[hit] += ns

for title, counts in (("threads", threads), ("innermost unit", units), ("unit frames", frames_hit)):
    print(f"== {title}")
    for key, ns in counts.most_common(10):
        print(f"  {ns / 1e9:8.2f} s  {key}")
