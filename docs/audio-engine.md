# iOS audio engine (phase 7): design

Status: design, 2026-12-18, branch `audio-engine` (from `ios-port`). No app code yet. Tasks are in `PROGRESS.md` under Phase 7.

## Goal

On iOS, support what `AvPlayerAdapter` ignores today:

- the 10-band equalizer, with Limusic's presets and AutoEq profiles (one stored curve; `MediaPlayerInterface.setEqualizer`)
- crossfade (duration 1–10 s; "skip inside albums"; off in a Listen Together room)
- pitch (transpose, −12…+12 semitones) independent of speed (0.2–2.0×)
- loudness normalization ("Normalize volume") and skip silence, if feasible.

Then show the pitch row (hidden in 5.5) and the audio rows on iOS again. The new engine is a second `MediaPlayerInterface` behind a setting. AVPlayer stays the default until the last task.

## Decision

**Approach A, AVAudioEngine playing local files, with one change: playback starts once the first fragment has arrived, not the whole file.** The Range fetch from 5.4 fills a file in Caches. As each fragment-aligned chunk lands, the next stretch of frames is scheduled on an `AVAudioPlayerNode`. Downloaded songs play straight from their file.

The graph uses only Apple's audio units (`AVAudioUnitEQ`, `AVAudioUnitTimePitch`, AUPeakLimiter), so none of our code runs on the real-time render thread. Kotlin/Native code there would risk GC pauses and allocations, which come out as dropouts.

### Evidence (probe on the Mac, 2026-12-18; same AudioToolbox as iOS, rechecked on iOS in 7.1)

I ran this on two songs the simulator had downloaded (itag 140), with a throwaway Swift probe outside the repo:

| Check | Result |
|---|---|
| `AVAudioFile` opens itag 140 | Yes: AAC, 44.1 kHz, stereo |
| Length it reports | 281.517 s for kJQP7kiw5Fk (`dur` 281.565 s), 359.443 s for fJ9rUzIMcZQ (`dur` 359.491 s). **Real length, not AVPlayer's doubled one** (Known issues). The 48 ms gap is AAC priming. |
| Decode a whole song | 0.13 s on the Mac (≈0.05% of one core over the song) |
| Seek to 60 s (`framePosition`) | Exact frame |
| File layout | Fragmented MP4: `ftyp`, `moov`, `sidx`, then 29 × (`moof` + `mdat`) of ≈10 s / ≈160 KB each |
| File cut at an arbitrary byte (1 MiB) | Open fails (`2003334207`); at 2 MiB it opens but errors reading the torn fragment |
| File cut **on a fragment boundary** (163 KB, 487 KB) | Opens; length is exactly the fragments present (9.94 s, 29.91 s); decodes cleanly |
| Partial file read to its end, then the full file from that frame | **Bit-exact** against one straight decode (max diff 0.0); on iOS exact up to the decoder's own per-read noise (see below) |

So a song can start after ≈160–260 KB, not ≈4.5 MB, and the switch from the partial file to the grown one is seamless.

### Rechecked on iOS (7.1, 2026-12-18): simulator and iPhone 15 Pro Max

`EngineProof` (core/data iosMain `mediaservice/engine/EngineProof.kt`, run by `LIMUSIC_SELFTEST_ENGINE_PROOF`) PASS on both. dQw4w9WgXcQ streamed, plus a finished file (kJQP7kiw5Fk's download in the simulator; the iPhone's Debug install has no downloads, so the completed stream file stood in):

| Check | iOS result |
|---|---|
| Real length | 213 041 ms against `dur` 213 089 (−48 ms priming), 281 517 against 281 565: same as the Mac |
| Fragment-aligned opens | Head 256 KB → 163 102 B aligned (2 fragments, 9.94 s), then 5, 12, 22 fragments; every prefix opens (iPhone: head 6 ms, later prefixes ≤ 1 ms) |
| Splice | Prefix to its end + the grown file from that frame: the join itself is exact, and the prefix's tail is identical. **Not bit-exact everywhere, unlike the Mac:** a few packets (2–4 per second, −41 to −64 dB under the signal) decode differently *on every read*, even two straight reads of the same frames. That fits AAC noise substitution (random noise by design). The splice differs from a straight read only in those packets, so it is as exact as decoding gets. kJQP7kiw5Fk and dQw4w9WgXcQ at 60 s have none. |
| Heard position | Render position against the wall clock: +5 to +8 ms over 2–3 s, before and after a seek, both sources |
| Play / pause / resume / seek 60 s / seek to end − 5 s | All as expected; the end (`.dataPlayedBack`) comes 5.17 s after the seek (output latency included) |
| Latency components (speaker) | iPhone: player node 108 ms, output node 15 ms, session output 15 ms, I/O buffer 21 ms. Simulator: 92 / 0 / 0 / 10 ms. For 7.7. |
| Start (Wi-Fi) | iPhone: resolve 2142 ms, head 94 ms, open 6 ms, first render 103 ms after play; whole 3.4 MB file 286 ms. Simulator: resolve 4835, head 209, first render 58 ms |
| Client layouts | WEB_REMIX · PoToken and VISIONOS 0.1: identical itag 140 layout (`ftyp` 24 B, `moov` 699 B, `sidx` 296 B with 22 refs of 9.7 s / 153 KB, then `moof`+`mdat`). TVHTML5_SIMPLY isn't reachable from the self-test: the chain asks it only when VISIONOS gives nothing. |
| Interop (R9) | `scheduleSegment(…, completionCallbackType:)`, `playerTimeForNodeTime`, `AVAudioPCMBuffer`/`readIntoBuffer`, `AVAudioUnitEQ` bands, `AVAudioUnitTimePitch`: all usable from Kotlin/Native |

How the proof writes the file: bytes are held in memory and appended to the `.part` only up to the end of the last whole `mdat`, so the file on disk is always openable (no torn tail). 7.3's `ProgressiveFetch` can do the same.

### Why not B (keep AVPlayer, add an MTAudioProcessingTap, two AVPlayers for crossfade)

| | A: AVAudioEngine + progressive local file | B: AVPlayer + tap |
|---|---|---|
| EQ | `AVAudioUnitEQ`, 10 parametric bands | Our own biquads inside the tap callback |
| Crossfade | Two player nodes on one clock; the incoming one starts with `play(at:)`, sample-accurate | Two AVPlayers, started by timer; works, not sample-accurate |
| Gapless (albums, crossfade off) | Next song's segments scheduled on the same node: no gap | Two players or `AVQueuePlayer`; small gap |
| **Pitch without speed** | `AVAudioUnitTimePitch.pitch` (cents) | **AVPlayer can't transpose.** `audioTimePitchAlgorithm` only keeps pitch steady while the rate changes. The only way is a pitch shifter inside the tap: either a phase vocoder we write ourselves, or AUNewTimePitch hosted in the tap. That needs a ring buffer and pre-roll, because the unit pulls variable amounts of input, and it adds latency AVPlayer doesn't account for. Possible, but fragile, and it's our code on the render thread. |
| Normalization (boost up to +6 dB) | Per-deck gain unit + AUPeakLimiter | `AVPlayer.volume` caps at 1.0, so boosting needs gain and a limiter in the tap |
| Skip silence | Feasible: we can read ahead in the file (see below) | No: a tap can't skip ahead |
| Code on the render thread | None (Apple's units only) | The tap callback, in C via cinterop (Kotlin is unsafe there) |
| Song length | `AVAudioFile` reads the real length | Still AVPlayer's doubled length, `dur` workaround stays |
| Start delay | Resolve + one ≈256 KB request (measured in 7.2) | Unchanged |
| Background energy | **Unknown, the main risk:** decoding moves into our process, and the I/O cycle is ours | Unchanged, plus the tap's cost |

B is weakest exactly where the user asked for something new (pitch), and it keeps the duration workaround. A gives every feature with Apple's DSP, and the probe removed its main drawback (waiting for the whole file).

### Other options looked at

- AVSampleBufferAudioRenderer + render synchronizer: streams compressed AAC, but has no EQ or transpose. Rejected.
- AudioQueue / raw AUGraph: lower level and no gain over AVAudioEngine's units. Rejected.
- Our own fMP4 demuxer + AudioConverter feeding an `AVAudioSourceNode`: not needed, since `AVAudioFile` reads fragment-aligned prefixes.

## Architecture

Everything new lives in `core/data/src/iosMain/.../data/mediaservice/engine/`. `AvPlayerAdapter` is **frozen** for the whole phase (no edits), so Standard stays exactly today's code.

```
 Caches/engine/<id>.part ─┐                                        (main thread: control; Apple units: DSP)
 downloads/<id>.m4a ──────┤
                          ▼
  TrackSource ── AVAudioFile per fragment-aligned prefix ── schedules segments on ──► Deck
                                                                                      │
   deck A: AVAudioPlayerNode ─► gain A (AVAudioUnitEQ, 0 bands, globalGain) ─┐
   deck B: AVAudioPlayerNode ─► gain B (same) ───────────────────────────────┤
                                                                             ▼
   mix (AVAudioMixerNode) ─► eq (AVAudioUnitEQ, 10 bands) ─► timePitch (AVAudioUnitTimePitch)
       ─► limiter (AUPeakLimiter) ─► mainMixerNode (outputVolume = volume × sleepFade) ─► output
```

The order follows Android's sink (EQ → loudness → sleep fade → speed/pitch), so a bass boost moves with the transpose as it does on Android. Loudness is per deck, so each song in a crossfade keeps its own gain (Android's #79/#95 reasoning).

| Class | Role |
|---|---|
| `EnginePlayerAdapter : MediaPlayerInterface` | The second player. Holds the playlist (`EngineQueue`, a copy of AvPlayerAdapter's queue/shuffle/repeat logic, so AvPlayerAdapter stays untouched), the state machine, listeners, the 250 ms state poll (as today), crossfade, prefetch. Reads its own settings from `DataStoreManager` (crossfade on/duration/skip album, normalize, skip silence), the way Android's `CrossfadeExoPlayerAdapter` does, so the shared handler needs no change. |
| `AudioGraph` | Owns `AVAudioEngine` and the nodes above. Bypass rules, rebuild after a configuration change or media-services reset, heard-position latency. |
| `Deck` | One `AVAudioPlayerNode` + its gain unit. Schedules a `TrackSource`'s segments, reports frames played, completion callbacks (`.dataPlayedBack`, so "ended" means heard). |
| `TrackSource` | One song as local frames: a finished download, a complete cache file, or a `.part` still growing. `playableFrames` (StateFlow), `complete`, `lengthFrames`. Opens a new `AVAudioFile` at each fragment boundary and hands the new range to its deck. |
| `ProgressiveFetch` | Fills `Caches/engine/<id>.part` in fragment-aligned Range chunks (see below), through `RangeFetcher`. |
| `RangeFetcher` | The chunk loop pulled out of `IosDownloadHandler.fetch` (4 MiB Range requests, retries, 403/410 renew, 416, 429 → `PlaybackRefusals`). Downloads and the engine share it. |
| `Mp4Fragments` | Walks top-level boxes of the bytes on disk: header end, complete `moof`+`mdat` pairs, byte offsets of fragment ends. No `sidx` needed. |
| `EngineCache` | `Caches/engine/`: `<id>.part` / `<id>.m4a` / `<id>.dur`, LRU by size (100 MB), keeps current/previous/next, trims at launch. |
| `StreamDeck` | AVPlayer for items the engine can't read: live streams and HLS audio fallbacks (#802, `HlsAudioFallbacks`). Effects off, no crossfade (Android skips both for live/HLS too). |
| `AudioEngineChoice` | The Standard/Advanced setting, the launch canary and the env override (see Fallback switch). |

Reused unchanged: `PlaybackAudioSession` (category, interruptions, headphones-out, media reset), `NowPlayingCenter` (it only listens to `handler.player`), `streamRepositoryResolver` (same resolve order: downloaded file → fresh saved URL → `getStream`), `DownloadFiles`, `IosDownloadTwins`.

### Threading

Control runs on the main thread, as with AvPlayerAdapter (the handler calls the player there). Completion handlers arrive on AVFoundation threads and only `dispatch_async` to main. Fetching and file opening run on `Dispatchers.IO`. No Kotlin code on the render thread.

## How it plugs into the handler

`MediaServiceHandlerImpl` is shared and stays unchanged. It takes `player` from Koin once, at construction (`override val player = getKoin().get()`), so `loadMediaService()` (Loader.ios.kt) picks the class at launch:

```kotlin
single<MediaPlayerInterface> {
    if (AudioEngineChoice.advanced()) EnginePlayerAdapter(streamRepositoryResolver(get(), get()), get(), get())
    else AvPlayerAdapter(streamRepositoryResolver(get(), get()))
}
```

Hence a change of engine takes effect at the next launch. Switching while running would need a proxy player or changes to the handler. It's not worth it for a setting you flip once.

What the handler already sends, and how the engine takes it:

| Handler call (shared) | Engine |
|---|---|
| `setEqualizer(bands, preamp)` (flat when off or AutoEq cleared) | `eq.bands[i]`: `.parametric`, `frequency` = 31…16 000 Hz, `bandwidth` = 1.003 oct × sin(w0)/w0 per band (Android's Q 1.41 ↔ analog BW = 2/ln2 · asinh(1/(2Q)) = 1.003 oct; Apple's band warps its bandwidth for the bilinear transform and Android's Q form does not, so a constant 1.0 oct was 2–3 dB off at 8–16 kHz; measured in 7.9a: worst 0.01 dB off Android at 44.1 and 48 kHz), `gain` = band dB (clamped to the unit's −96…24); `eq.globalGain` = preamp. Flat curve → `eq.bypass = true`. AutoEq writes the same bands/preamp (AutoEqViewModel → DataStore), so presets and AutoEq profiles need nothing extra. |
| `playbackParameters = (speed, 2^(semitones/12))` | `timePitch.rate = speed`; `timePitch.pitch = 1200·log2(pitch)` cents (= semitones × 100). Both 1 → `timePitch.bypass = true`; on the iPhone a bypassed unit still delays the sound by its latency (85 ms) and still renders (~1.15 s/min, 7.10b). |
| `volume`, `sleepFadeFactor` | `mainMixerNode.outputVolume = volume × sleepFadeFactor`. Decks' own volumes belong to the crossfade ramp, the same split as Android. |
| `crossfadeSuppressed`, `albumTrackIds` | Crossfade rules (below) |
| `skipSilenceEnabled` | Not sent by the handler (see Skip silence); the engine reads `dataStoreManager.skipSilent` itself |
| `setQueue`, `seekTo`, `play/pause`, … | As AvPlayerAdapter (same keep-the-loaded-song rule in `setQueue`) |
| `audioSessionId` | Unset, as today; the system-EQ broadcast stays a no-op |

## Fetch and prefetch

**Chunk plan for a stream** (`ProgressiveFetch`):

1. `bytes=0-262143` (256 KB: header + `sidx` + 1–2 fragments). `Mp4Fragments` finds the last complete fragment. Open `AVAudioFile`, schedule `[0, framesInPrefix)`, play. This is the cold start.
2. Then chunks growing 512 KB → 1 MiB → 4 MiB, each ending on a fragment end when the offsets are known (else on a byte count, with the torn tail simply not scheduled yet). After each chunk: reopen, schedule `[previousEnd, newEnd)`. The probe shows the splice is bit-exact.
3. Finished: rename `.part` → `.m4a`, write `.dur`. The source is complete, and its length is the file's own.

If the file isn't fragmented MP4 (no `moof` after the header), the engine falls back to fetching the whole file before it plays and logs `engine: not fragmented, whole-file`. HLS or live goes to `StreamDeck`. Downloaded songs: one segment from the download, no network.

**Running dry** (network slower than playback): the deck's last scheduled segment completes before the end of the song. Report BUFFERING (as AVPlayer's waiting state does today), keep the engine running, schedule again when the next chunk lands.

**Seeking** inside the fetched range: `deck.stop()`, schedule from the target frame, play. Beyond it: BUFFERING until the sequential fetch gets there (on Wi-Fi the whole file comes in a few seconds), and the remaining chunks merge into one request. No separate range fetches.

**Errors:** 403/410 → one fresh resolve (`invalidateFormat`) and continue from the same byte offset; a URL that fails twice → `PlayerError` (codes as AvPlayerAdapter: 2004/2005). A file that won't open → one retry that skips the cached/downloaded copy (as the resolver's `retry`), then the error.

**Prefetch of the next song:**

- After the current song has played 30 s, or as soon as fewer than 60 s remain: resolve the next item (the URL lands in the format table, as today).
- When fewer than `max(45 s, crossfade + 15 s)` remain and the current song is all on disk: fetch its first chunk (256 KB, moved up to the next fragment end once `sidx` gives the ends) and open it. Everything else is fetched once it is current. A song skipped after a few seconds then costs ≤ 1 MB, not a whole file.
- Gapless/crossfade only happens when the next item's head is open in time. Otherwise the current one ends and the next loads cold, as Android does.
- In the background: the fetches run while audio plays, so the app is awake. **The engine is never stopped between songs while `playWhenReady`**: it renders silence during a cold load. Otherwise iOS may suspend the app in the gap and auto-advance would die on the lock screen. That's the one thing AVPlayer did for us implicitly.

**Cache:** `Caches/engine/`, up to 100 MB LRU. Current, previous and next are never evicted. Going back to the previous song plays from cache. iOS may purge Caches, which only costs a re-fetch.

## Start latency

| Case | Expected path | Target (measured in 7.2/7.14, Wi-Fi) |
|---|---|---|
| Cold tap, streamed | resolve (same as today) + one 256 KB request + open (< 10 ms) | median ≤ Standard + 300 ms, p90 ≤ Standard + 800 ms; cellular median ≤ Standard + 500 ms |
| Next song, prefetched | already open | gapless: no gap; crossfade: starts on its sample |
| Downloaded song | open the file | ≤ 100 ms after the tap reaches the player |

Measured from `app.log` timestamps: `engine start <id>: resolve X ms, head Y ms (Z KB), open W ms, first render T ms`. The same "tap → playing" interval is logged for Standard (load → `timeControlStatus` playing). A self-test (`LIMUSIC_SELFTEST_ENGINE_START`) runs 10 songs cold, with the cache emptied first, under each engine and logs median and p90.

## Crossfade timing

The rules are Android's (`CrossfadeExoPlayerAdapter.maybeStartCrossfade`):

- Crossfade happens only if it's on, not suppressed (Listen Together), not repeat-one, a next item exists and its head is open, neither song is live/HLS, and it's not within an album when "skip inside albums" is on (`albumTrackIds`).
- Only on auto-advance. A manual skip cuts, as on Android.
- `fade = min(setting, current/2, next/2)`, in wall time. The setting is wall time; the source runs at `speed`, so the fade starts at source frame `endFrame − fade × speed × sampleRate`. (The speed sheet locks speed/pitch while crossfade is on, on every platform; the formula still handles a speed set earlier.)
- Start: compute the host time at which deck A reaches that frame (`playerTimeForNodeTime`), then `deckB.play(at:)` it. The overlap starts on the sample, whatever the main thread is doing. `onMediaItemTransition(AUTO)` fires at fade start, as on Android, so the UI, lock screen and scrobbler change with the sound.
- Ramp: linear, deck volumes stepped every 50 ms on main (Android's step and shape). The ramp writes deck volumes only, never the user's volume.
- End: deck A stops, its source closes, and the decks swap roles. Pause, seek, skip, a new queue or stop mid-fade **cut** it: A stops, B goes to full volume (Android's `cancelFade`).
- Without crossfade (or when it's not allowed): the next song's segments are scheduled on the same deck straight after the current one, for a sample-accurate gapless join. The transition fires on the last segment's `.dataPlayedBack` callback.
- Detecting the start doesn't rely on the 50 ms handler tick: the start frame is known when the next head opens, and a one-shot timer arms `play(at:)` a second ahead.

## Pitch and speed

`AVAudioUnitTimePitch` after the EQ: `rate` 0.2–2.0 (unit range 1/32–32), `pitch` −1200…+1200 cents (unit range ±2400). Bypassed at 1.0/0 to save CPU and latency.

**Position under speed:** the player node renders source frames, so `playerTime.sampleTime` stays in song time at any rate. Confirmed in 7.10a: `ENGINE_FX` played 60 s of song at 1.5× in 39.998 s of wall time, and offline (`TimePitchTest`) 1 s of output at 1.5× consumed 1.595 s of source. The extra is the unit reading ahead of what it puts out, and the node's `outputPresentationLatency` doesn't count it, so the heard position adds the unit's own `AUAudioUnit.latency` (71 ms at 1.5×, 100 ms at 0.75×, 85 ms at 1× with a transpose; 0 when bypassed) before scaling by the rate.

## Normalization (Volume stabilization)

Feasible: Android's formula, gain = 10^(min(−loudnessDb, 6)/20), with no value or one outside ±20 dB meaning 1. The value comes from `streamRepository.getFormatFlow(id).loudnessDb`, as in `CrossfadeExoPlayerAdapter.loadLoudness`.

The gain goes on the song's deck gain unit (`globalGain` in dB, −96…24). The shared limiter is unbypassed only while some gain is above 0 dB. Android's limiter has an instant attack and 100 ms release; AUPeakLimiter's attack/decay are set as close as the unit allows: attack 1 ms (its minimum) and decay 60 ms (its maximum; 100 ms is out of its range), read back from the unit in `LoudnessTest`. Offline the limiter held a −1 dBFS sine lifted 6 dB at 0.87 peak (−1.2 dBFS), so it sits a little under full scale where Android's sits at it. The sound may differ slightly at peaks; this is noted, not hidden.

Done in 7.12 (`engine/Loudness.kt`). The gain unit is an `AVAudioUnitEQ` with no bands, bypassed at 0 dB. The gain changes on load, on a gapless join (when the join is heard, so the next song's first few ms keep the old gain), and on a crossfade cue (the cued deck has its own unit). A late loudness value, or the setting, applies mid-song. The stream deck (HLS/live) plays without it.

`loudnessGain` is ~5 lines in the Android-only `:media3` module, so iOS gets a copy (with a "keep in step" comment) instead of moving it into shared code.

## Skip silence

Feasible with A, and absent from B. Because the song is a local file, a background pass can decode each fragment as it lands (0.13 s per whole song on the Mac) and find runs below −60 dBFS that last ≥ 2 s (Android's `SilenceSkippingAudioProcessor(2_000_000 µs, …)` thresholds). Scheduling then leaves them out, keeping 20 ms ramps at the cut edges. The position jumps over the cut, as Media3's does.

**Found while reading Android: the setting reaches no player there.** `MediaServiceHandlerImpl` reads `skipSilent` into a private field (line 349) and never uses it, and nothing else sets `skipSilenceEnabled` on the adapter. So "Skip silence" currently does nothing on Android. Fixing that is a shared change and outside this branch.

**Decided 2026-12-18: skipped for now (7.13).** The row stays hidden on iOS, as today. The approach above stays here in case it comes back.

## Lyrics sync and latency

AVPlayer's `currentTime` is what you hear: it already accounts for output latency (4.6 found no compensation was needed). The engine's player time is what has been *rendered*, which runs ahead of the ear by the graph's and the route's latency. That's a few ms on the speaker and ≈150–250 ms on AirPods/Bluetooth.

So `currentPosition` reports the heard position:

```
heard = renderedSourceFrames/sr − (deck.outputPresentationLatency + session.ioBufferDuration) × speed
```

`AVAudioNode.outputPresentationLatency` (iOS 13+) covers the units downstream and the output, including Bluetooth. In 7.7 the components are logged on speaker, wired and AirPods, and the session's `outputLatency` is the fallback when the property reads 0. Clamped at ≥ 0, never below the last seek target. Done in 7.7a (`Deck.positionFrames`, read again once a second because some output switches post no configuration change); the per-route values come with 7.7b.

Checks: lyrics by ear against Standard on the same song (speaker and AirPods); lock-screen position against the app; Listen Together position (uses the same value).

## Session, background and controls (everything confirmed in 4.5b)

| 4.5b item | With the engine |
|---|---|
| Background playback, auto-advance while locked | `UIBackgroundModes: audio` + category playback (unchanged). The engine keeps running between songs while `playWhenReady`. Prefetch runs while audio plays. |
| Lock screen / Control Center info and controls, AirPods buttons | `NowPlayingCenter` unchanged (listener on `handler.player`); remote commands → same calls |
| Accurate scrubbing | Frame-exact seek in the file (probe); `heard` position reported |
| Interruptions (calls, Siri, timers) | `PlaybackAudioSession` unchanged. iOS stops the engine on "began", so on "ended" + ShouldResume: `engine.start()`, then the deck plays. |
| Headphones out pauses | Same `onOutputLost`. Also `AVAudioEngineConfigurationChangeNotification` (route/sample-rate change stops the engine): rebuild connections with the new output format, reschedule from the heard position, resume only if playing. |
| Media services reset | Rebuild the whole `AudioGraph`, reschedule, keep state |
| Songs end at their real length | The real length comes from the file (probe). While streaming, the URL's `dur` is shown until the file is complete; the end is the last real frame either way. |
| Offline downloads | `TrackSource` over the download (`DownloadFiles.finishedFile`, twins via `IosDownloadTwins.saved`), no network |
| Lyrics in sync | Above |

**Pause:** `deck.pause()`, then after 1 s still paused, `engine.pause()`, so a paused app doesn't keep an I/O cycle running (AVPlayer costs nothing when paused). Resume does `engine.start()` then `deck.play()`.

## Performance targets

Baselines come first (7.2): Standard on the iPhone 15 Pro Max, Release, the 4.9 method (`xctrace record --all-processes`, Time Profiler + Thermal State; GPU/FPS for foreground). **AVPlayer decodes in the system media daemons, not in our process.** So every CPU number is the sum of our app + `mediaplaybackd` + `audiomxd` + `mediaserverd` (whichever exist on that iOS), never the app alone. A small script (`scripts/cpu-by-process.sh`, 7.2) sums the exported time profile by process.

| # | Scenario | Target for Advanced |
|---|---|---|
| P1 | Locked, steady playback, effects off, 60 s × 3 runs | total CPU ≤ Standard × 1.25 **and** ≤ Standard + 0.6 s CPU per minute (1% of one core) |
| P2 | P1 with a non-flat EQ | ≤ P1 + 0.6 s/min |
| P3 | P1 with pitch +3 (TimePitch on) | ≤ P1 + 1.8 s/min (3% of a core) |
| P4 | 60-min locked playlist from 100%, once on downloads in airplane mode (no network noise), once on Wi-Fi; Power Profiler instead if `xcrun xctrace list templates` shows it for the device | battery drop ≤ Standard + 1 point; thermal state Nominal throughout |
| P5 | Foreground, Classic full player, word-synced lyrics, 20 s (4.9's scene) | app CPU ≤ 4.9's 11.5 s + 0.5 s; GPU/FPS unchanged |
| P6 | Start delay | table in Start latency |
| P7 | Memory | resident ≤ Standard + 20 MB |
| P8 | Data | a song skipped after 5 s costs ≤ 1 MB more than Standard (bytes logged per song) |
| P9 | Paused 60 s in front | no I/O cycle (engine paused); CPU ≈ Standard |

What can be tuned if P1 misses: `preferredIOBufferDuration` (larger buffers mean fewer wake-ups; try 0.046 and 0.093 s while locked), bypassing idle units, and pausing the engine sooner. If it still misses, see risk R1. Since 7.14a idle units are out of the chain, not just bypassed, and `LIMUSIC_IO_BUFFER` sets the I/O buffer for a run (docs/ios-notes.md).

## Risks

| # | Risk | Mitigation / when it shows |
|---|---|---|
| R1 | **Background energy:** AVPlayer may use system optimizations (large buffers, decoding outside our process) that an engine can't. | Measured in 7.2 on the bare proof graph, before the adapter exists. If the bare engine already misses P1 by a lot, stop and decide (keep A only while effects are on, or B for EQ only). |
| R2 | `AVAudioFile` on iOS behaves differently from the Mac probe | 7.1 reruns the probe's checks on the simulator and the iPhone |
| R3 | Some streams aren't fragmented, or come from other clients' URLs (VISIONOS, TVHTML5_SIMPLY) with another layout | Whole-file fallback; `StreamDeck` for HLS. 7.1 checks one URL from each client the chain returns. |
| R4 | Lyrics drift from latency mis-estimated on Bluetooth | 7.7 logs the components, checked by ear against Standard |
| R5 | Configuration changes (AirPods in/out, CarPlay later, sample-rate changes) stop the engine silently | Handled in 7.6, checked by hand on the device |
| R6 | Data use or googlevideo throttling of progressive fetch differs from AVPlayer's | Same Range requests as downloads (5.4), bytes logged (P8) |
| R7 | The EQ response differs from Android's RBJ curve | 7.9: offline-render test against the RBJ formula, ±0.5 dB at the 10 centres and ±1 dB between them. Closed in 7.9a (`EqualizerTest`): within 0.01 dB once the bandwidth is set per band |
| R8 | Two players' worth of playlist logic drift apart | `EngineQueue` is a copy for now; if Advanced becomes the default, a later task can make AvPlayerAdapter use it |
| R9 | Kotlin/Native and AVFAudio interop gaps (`scheduleSegment` with callback type, `AVAudioTime`) | 7.1 uses each API once |

## Fallback switch

- **Setting:** Settings → Playback → "Audio engine: Standard / Advanced", iOS only. Stored in `NSUserDefaults` (`limusic.audioEngine`), not DataStore, because `loadMediaService()` reads it before anything else. Subtitle: "Takes effect the next time Limusic starts."
- **Standard = today, exactly:** `AvPlayerAdapter` is not edited in phase 7, and with Standard none of the new classes are created. The UI rows the standard engine ignores (EQ, crossfade, pitch, normalize) follow the engine, see below.
- **Launch canary:** `AudioEngineChoice` sets `engineStarting` before the first `engine.start()` of a run and clears it after the first rendered buffer. Found still set at two launches in a row → switch to Standard and log `audio engine: reverted to standard after failed starts`.
- **Env override for tests:** `LIMUSIC_ENGINE=standard|advanced` (`SIMCTL_CHILD_…` / `devicectl --environment-variables`) wins over the setting. The existing self-tests (Player, Queue, Background, NowPlaying, Download) run under both.
- **Default:** Advanced since 7.15c (2026-12-23); no stored value means Advanced. Standard stays selectable, and the launch canary still reverts to it.

### UI: rows follow the engine

Today on iOS the EQ and crossfade rows show but do nothing (only the pitch row was hidden, in 5.5). The audio group (Normalize, Skip silence, …) is Android-only. A composeApp `expect` says which features the running player supports. Android's actual returns today's answers, so Android's UI doesn't change. iOS answers from the engine: Standard hides EQ, crossfade and pitch (playback is identical to today, only rows that did nothing are hidden; decided 2026-12-18). Advanced shows what's done so far.

## Shared code changes (the complete list)

| File (shared) | Change | Why | Effect on Android |
|---|---|---|---|
| `composeApp/.../expect/AudioFeatures.kt` (new, + Android/iOS actuals) | `expect fun audioFeatures(): AudioFeatures` (eq, crossfade, pitch, normalize, skipSilence, engineChoice) | Rows follow the iOS engine | Android actual returns today's values (all on, engineChoice off) |
| `composeApp/.../ui/component/ModalBottomSheet.kt` | Pitch row: `getPlatform() != Platform.iOS` → `audioFeatures().pitch` | Pitch back on iOS (Advanced) | None |
| `composeApp/.../ui/screen/home/SettingScreen.kt` | Engine row (iOS only); EQ/crossfade rows gated by `audioFeatures()`; Normalize (and Skip silence, if 7.13) rows for iOS | Settings | None (Android branches untouched) |
| `composeApp/src/commonMain/composeResources/values/strings.xml` | New keys: `audio_engine`, `audio_engine_standard`, `audio_engine_advanced`, `audio_engine_restart_hint` | No text in code | Unused strings |

Not touched: `MediaServiceHandlerImpl`, `MediaPlayerInterface`, `DataStoreManager`, `:media3`, `AvPlayerAdapter`.

## Tests

- **Unit, no device:** `core/data/src/iosTest` (new), run with `./gradlew :data:iosSimulatorArm64Test`. Covers `Mp4Fragments` on fixture bytes, the chunk plan, the crossfade start-frame maths, and the EQ/limiter/time-pitch response through `AVAudioEngine` in **offline manual rendering mode** (no audio hardware needed).
- **Simulator self-tests** (env vars, app.log PASS/FAIL, as today): `ENGINE_PROOF` (7.1), the existing Player/Queue/Background/NowPlaying/Download tests with `LIMUSIC_ENGINE=advanced`, plus `ENGINE_START`, `ENGINE_GAPLESS`, `ENGINE_CROSSFADE`, `ENGINE_FX`.
- **On the iPhone:** the 4.5b list by hand on Advanced, lyrics by ear (speaker + AirPods), crossfade and gapless while locked, Instruments P1–P9.

## Final check (7.15)

On the iPhone, Release, Advanced selected (Settings > Playback > Audio engine; the row reads Advanced and app.log's launch line says `audio engine: advanced` with no `(env)`). Launched from the home screen, not devicectl. Each line: what to do, what counts as fine. Tick in 7.15b with a word on anything odd.

1. **Background and lock:** play, lock; songs advance on their own for a few songs. Fine: no gap beyond the song's own, no stop.
2. **Lock screen and Control Center:** title, artist, artwork, duration and position right (position may lag ≤ 250 ms after a change); play, pause, next, previous and scrubbing work.
3. **Seek:** drag the seek bar in the app (into the not-yet-fetched part too). Fine: lands where dragged, songs play to their real end (not cut short, no doubled length).
4. **AirPods:** buttons (play/pause, next); take one out mid-song (pauses), put it back, play; switch AirPods ↔ speaker in Control Center while playing.
5. **Interruptions:** a call or FaceTime audio, Siri, a timer/alarm. Fine: pauses and comes back (or can be resumed), still at 48 kHz afterwards.
6. **Wired headphones out** (if a USB-C/Lightning adapter is at hand): pulling them pauses. Not yet tried on any engine.
7. **Downloads and offline:** download a song or album, turn on Airplane mode, play it from Library > Downloads, including a gapless album side.
8. **EQ and AutoEq:** a preset, a dragged band, an AutoEq profile, then off. Fine: audible change, no click or crackle, off is flat.
9. **Speed and pitch:** 1.25× and pitch +2, then back to 1×/0. Fine: key held at speed, one short gap when the effect first goes in, lyrics still in sync.
10. **Crossfade:** on at ~5 s, let songs change on their own (locked too). Fine: a smooth overlap; an album plays on continuously.
11. **Normalization:** Normalize volume on, play a quiet song then a loud one (e.g. an older recording, then a recent pop single). Fine: levels close, no pumping or distortion on the loud one. Not yet heard on the iPhone.
12. **Lyrics:** word-synced lyrics in sync on the speaker and on AirPods.
13. **A live broadcast** (if one comes up, e.g. a 24/7 radio stream in search): plays. Untested so far; optional.
14. **A day of normal use:** whatever you usually play, Wi-Fi and cellular. Fine: no crash, stop, silence or engine fallback. A silent revert to Standard (two failed starts) shows as `audio engine: standard` after a run that was Advanced; the app.log tells.

After the day: copy app.log off the phone (`docs/ios-notes.md`, 7.1's `devicectl device copy from`) and grep `E/`, `dry at`, `audio engine:` (a `reverted to standard` line is the fallback), `Uncaught`.

Result (7.15b, 2026-12-23): every line tried was fine by the user; a call, wired headphones and a live broadcast skipped; app.log clean (no revert, `Uncaught`, `E/` or dry). Per line: `docs/ios-history.md`, Log, 7.15b.

## Measurements

Filled in by 7.2 (baselines, bare engine) and 7.14 (final). Each line: date, build, scenario, the numbers, and the command used.

- 2026-12-18, Debug, iPhone 15 Pro Max, Wi-Fi, 7.1 proof (not a baseline): resolve 2142 ms, head 256 KB 94 ms, open 6 ms, first render 103 ms; whole file 286 ms. `LIMUSIC_SELFTEST_ENGINE_PROOF=1` via devicectl.
- 2026-12-18, Debug, simulator, Wi-Fi, 7.2a tooling smoke run (not a baseline): start, 2 songs each after the warm-up: Standard 974 / 1152 ms, proof 505 / 773 ms (proof: resolve ~375 ms, head ~80 ms, open 1–2 ms, engine ~9 ms, first render ~45 ms). `LIMUSIC_SELFTEST_ENGINE_START=both:2`.
- 2026-12-19, Debug, simulator, Wi-Fi, 7.4b (not a baseline): start, each engine on its own player (no handler), 10 cold starts each taking turns: Standard median 960 ms, p90 1432; Advanced median 800 ms, p90 1606 (all: 465–1706). `LIMUSIC_SELFTEST_ENGINE_START=both`. The iPhone numbers come with 7.14.
- **7.2b baselines, 2026-12-18, Release, iPhone 15 Pro Max (iOS 27.2.1), thermal Nominal in every run.** CPU = Limusic + audiomxd + mediaplaybackd (no mediaserverd on this iOS), `scripts/cpu-by-process.sh`; GPU `scripts/gpu-by-process.sh`. Song fJ9rUzIMcZQ for P1.
  - **P1 Standard** (`LIMUSIC_SELFTEST_STEADY=standard`, locked): 6.49, 6.45, 6.53 s/min (one 200 s recording cut with `WINDOW=10:70`, `70:130`, `130:190`); mean **6.49 s/min** = audiomxd 5.5, app 0.8, mediaplaybackd 0.16. Two earlier separate 60 s runs: 6.01, 7.08. Advanced target: ≤ **7.09 s/min** (Standard + 0.6; × 1.25 would be 8.11).
  - **P1 proof graph** (`LIMUSIC_SELFTEST_STEADY=proof:600:fJ9rUzIMcZQ`, locked, same cut): 5.91, 5.96, 5.98 s/min; mean **5.95 s/min** = audiomxd 5.3, app 0.66, mediaplaybackd 0.01. 8% under Standard: the bare engine passes P1, R1 doesn't block.
  - **P5 Standard** (Classic full player, word-synced lyrics, after the marquee, 20 s): app CPU **11.14 s** (4.9: 11.5 s; target for Advanced stays ≤ 12.0 s); app GPU busy **33.8%**, **152 Metal frames/s** (all processes 39%). 4.9 reported GPU 50% and 120 fps with its own count; compare 7.14 against these numbers, counted the same way.
  - **P9 Standard** (paused on the Classic player, in front, 60 s): audio daemons 0.03 s/min (no I/O cycle); app **20.5 s/min** CPU, GPU 40% busy at **120 frames/s**, steady over all four 15 s slices. The paused player keeps redrawing at full rate (see Known issues in PROGRESS.md); "CPU ≈ Standard" for Advanced means against this, and Advanced must add no audio I/O while paused.
- **7.7b heard latency, 2026-12-19, Debug, iPhone 15 Pro Max, Advanced** (app.log `heard latency`, song fRyhqobl0sk from the engine cache): Speaker 48 kHz **37 ms** (node 16 + I/O buffer 21; session output 16); AirPods (BluetoothA2DPOutput 48 kHz) **173 ms** (node 163 + I/O buffer 10; session output 163). The node and the session report the same latency on both routes. Control Center switch while playing: AirPods → Speaker and back each logged the new value (no configuration change posted, per the 1 s re-read). Wired: not tried (none at hand). By ear (user): word-synced lyrics on Advanced indistinguishable from Standard on speaker and on AirPods; lock-screen progress bar matches the app on Advanced.
- **7.8c gapless and P8, 2026-12-20, Debug, iPhone 15 Pro Max (iOS 27.3), Advanced.**
  - **Gapless by ear** (user, phone locked, songs advancing on their own): Abbey Road (2019 Mix) side 2, Sun King → Mean Mr Mustard → Polythene Pam → She Came In Through the Bathroom Window → Golden Slumbers: each change sounded like one continuous recording. app.log: every change a `gapless join` at the last frame of the file (e.g. Mean Mr Mustard `played to 66477 of 66466 ms`), the next's 316 KB head queued 20–45 s before, no `ran dry`. Side 1 (Come Together → Something → Maxwell's Silver Hammer → Oh! Darling) joined the same way; the few seconds of silence heard there are in the songs themselves (decoded engine-cache files: under −50 dBFS for the last 5.05 / 3.05 / 3.45 s of the first three).
  - **P8** (`LIMUSIC_SELFTEST_SKIP_BYTES=3`, `SkipBytesSelfTest.kt`: each song cold on both engines, skipped 5 s after first sound; Standard = the item's AVPlayer access log 3 s after the skip, Advanced = the engine's `bytes` count). Wi-Fi: fJ9rUzIMcZQ Standard 5689 KB / Advanced 5682 KB, 1w7OgIMMRc4 4789 / 4789, hTWKbfoikeg 4428 / 4400: both engines fetch the whole song within the first second, so a skip costs the whole song on either. Cellular (Wi-Fi off, on the cable): 2674 / 1908 KB, 2525 / 1895, 2613 / 1847: Advanced **630–766 KB less** than Standard. Target (≤ Standard + 1 MB) met on both networks. xctrace's Network Connections could not be used for this: recordings longer than ~40 s of this iPhone never finished saving.
- **7.2d P9 re-measured after the 7.2c fix, 2026-12-19, Release, iPhone 15 Pro Max (iOS 27.3), thermal Nominal.** Paused in front after the marquee; one recording each (`xctrace record --template 'Time Profiler' --instrument 'GPU' --instrument 'Thermal State' --all-processes`), cut with `WINDOW=` / `gpu-by-process.sh <trace> from to`.
  - **P9 Standard, Classic** (60 s, `5:65`): app **0.75 s/min** CPU (was 20.5), **0 Metal frames** (was 120/s); audio daemons 0.04 s/min. The only GPU work in the minute was 3 backboardd frames.
  - **M3 Expressive** (30 s, `5:35`): app 0.71 s/min, 0 frames. **Immersive** (30 s, short title): app 0.73 s/min, 0 frames. Audio daemons ≤ 0.08 s/min in both.
  - The new P9 baseline for Advanced is ≈ **0.75 s/min** app CPU, no frames, no audio I/O. On play, the user saw playback, lyrics (Immersive) and the seek bar's wave (Classic, flat while paused) come back at once.
  - Note: `gpu-by-process.sh` ends its window at the last GPU interval it sees, so a nearly idle trace prints a shorter "window" (30 s and less here); the frame counts are over the whole cut.
  - **Start delay** (`LIMUSIC_SELFTEST_ENGINE_START=both`, 10 cold starts each, taking turns): Wi-Fi: Standard median **1009 ms**, p90 1165; proof median **653 ms**, p90 721 (warm-up resolve 1761 ms). Cellular (Wi-Fi off, on the cable): Standard median **4377 ms**, p90 4853; proof median **1200 ms**, p90 1304 (warm-up 3951 ms). 20/20 started in both. Every Start latency target is met with room: the proof starts sooner than AVPlayer, which on cellular waits ~3 s longer before playing.
- **7.9b equalizer and P2, 2026-12-20, iPhone 15 Pro Max (iOS 27.3), Advanced, AirPods (BluetoothA2DPOutput 48 kHz).**
  - **By ear** (user, Debug, Billie Jean): the curve under the preamp audibly changes the sound; presets change it (some take the bass away, others bring background instruments forward); an AutoEq profile applies; no click, pop or crackle while dragging a band during playback; switching the EQ off mid-song goes back to the plain sound. app.log: 67 `equalizer` lines over the session, one per change, every switch-off logged `flat (bypassed)`, no warnings.
  - **P2** (Release, `LIMUSIC_ENGINE=advanced`, `LIMUSIC_SELFTEST_STEADY=standard:600:fJ9rUzIMcZQ` through the handler, locked, one 200 s recording per run, `scripts/cpu-by-process.sh`, thermal Nominal). EQ off (bypassed): 8.07, 8.33, 7.63 s/min (`WINDOW=10:70`, `70:130`, `130:190`); mean **8.01 s/min** = audiomxd 7.0, app 0.98, mediaplaybackd 0.01. Bass boost (bands +6, +5.5, +4.5, +2.5, +0.5 dB, preamp −6 dB): 6.87, 7.35, 7.04 s/min; mean **7.09 s/min** = audiomxd 6.2, app 0.84. The EQ-on recording held an 18 s pause (a video autoplaying in another app took the audio: remote Pause at 64 s, Play at 82 s, from app.log against the trace's `start-date`; an alarm at 00:00 UTC came after the recording and resumed on its own), so it was cut around it: `2:62`, `84:142`, `142:200`. Target (≤ P1 + 0.6 s/min) met: the EQ adds nothing measurable; the app's own CPU is the same or lower with it on, and the run-to-run spread (audiomxd) is larger than any EQ cost.
  - For 7.14: these runs are on AirPods, and Advanced flat on AirPods (8.01 s/min) is above 7.2b's Standard P1 (6.49 s/min, route not written down). Measure Standard and Advanced on the same route (speaker and AirPods) before judging P1.
- **7.10b speed and pitch, 2026-12-21/22, iPhone 15 Pro Max (iOS 27.3), Advanced.**
  - **By ear** (user, Debug then Release, speaker and AirPods): pitch ±12 moves the key an octave with the tempo unchanged (+12 chipmunk-like, −12 warbly: the unit's own sound at an octave; fine at ±1–3), 0.75× and 1.5× keep the key, word-synced lyrics in step at 0.75× and 1.5× on speaker and AirPods, and again at 1.5× and +3 on AirPods after the latency fix below.
  - **The unit's delay, real time** (`LIMUSIC_SELFTEST_FX_LATENCY`, speaker, 48 kHz): no unit: lead −1 ms, node 16 ms (= output node 16). With the unit at 1×: lead 84–85 ms bypassed, at 0 cents on, +300, +1200; the unit reports 85 ms, the node 101 ms (= 16 + 85). At 1.5× the node reads 87 (16 + 71), at 0.75× 115 (16 + 100). So the node's `outputPresentationLatency` already holds the unit's latency, bypassed included, and a bypassed unit still delays the sound by it. 7.10a added the unit's latency again (lyrics up to 71–100 ms late off 1×/0); fixed: node + I/O only, the unit added only on the session-output fallback. In the app the node kept 248 ms (AirPods) after speed changes instead of following the unit to 71 ms: ≤ 15 ms off, left as is. Offline rendering can't show any of this (the unit reports 0 and adds nothing offline).
  - **Stream deck at speed** (simulator, Apple's HLS example; `STREAM_DECK=hls`): 1.5× (+3 sent, not applied) 6001 ms of position in 4 s, back to 1× 4002 ms. A real live broadcast still refused (jfKfPfyJRdk, "No stream").
  - **Not P1** (Release, AirPods, locked, `STEADY=standard:600:fJ9rUzIMcZQ`, 200 s): the 7.9b Bass boost EQ was still on, unit bypassed at 1×: 8.79, 9.48, 8.76 s/min (`WINDOW=10:70`, `70:130`, `130:190`), mean **9.01** = app 7.4, audiomxd 1.5, mediaplaybackd 0.04; thermal Nominal. Against 7.9b's EQ-on 7.09 (app 0.84, audiomxd 6.2) the split moved from audiomxd into the app. By unit (`scripts/cpu-by-unit.py`, whole 200 s): AURemoteIO IOThread 19.2 s of the app's ~24 s; innermost unit EQ (`AUNBandEQ::ProcessBufferLists`) 9.6 s, **bypassed time-pitch (`AUNewTimePitch::Render`) 3.8 s (~1.15 s/min)**, mixers 1.4, converters 0.8, other 9.2. A bypassed AVAudioUnitTimePitch keeps both its 85 ms delay and its cost: candidate for 7.14 (the unit in the chain only while speed/pitch is set).
  - **P1** (2026-12-22; Release rebuilt, the 2026-12-21 profile had expired; AirPods, locked, `STEADY=standard:600:fJ9rUzIMcZQ`, one 200 s recording started once `lockState` said locked; EQ flat (bypassed), unit bypassed at 1×): 9.56, 12.49, 11.79 s/min (`WINDOW=10:70`, `70:130`, `130:190`), mean **11.28** = app 7.29, audiomxd 3.98, mediaplaybackd 0.01; thermal Nominal. By unit (whole 200 s, app): IOThread 18.9 s; mixers 5.3, converters 2.0, **bypassed time-pitch 2.0 s (~0.6 s/min; `AUNewTimePitch::Render` 1.26)**, EQ 0.38 (bypassed; 9.6 with Bass boost in "Not P1"), other 14.5. EQ off came out above "Not P1" (EQ on, 9.01): the spread between runs (audiomxd 2.0–5.4 here) is larger than the EQ.
  - **P3** (same, pitch +3 at 1×, `time-pitch 1.0×, 300 cents` in app.log; played on through the recording, no pause): 11.99, 12.42, 12.09 s/min, mean **12.17** = audiomxd 11.21, app 0.92, mediaplaybackd 0.04; thermal Nominal. **P3 − P1 = +0.89 s/min, target ≤ +1.8: met.** Here the app had no `AURemoteIO::IOThread` samples at all: the render ran in audiomxd (37.5 s, innermost Converter 21.8, other 15.6; its frames are unsymbolicated, so the unit's own cost can't be split out). Same split as 7.9b's P2 (app ~0.9, audiomxd 6–7), the opposite of P1 and "Not P1" (app ~7.3). Which process renders changes between launches of the same build on the same route, so compare totals (app + audiomxd), never the app alone; why it flips is for 7.14.
- **7.14b P1/P2/P3, 2026-12-22, Release (rebuilt, after 7.14a), iPhone 15 Pro Max, locked, one 200 s recording per run cut `WINDOW=10:70`, `70:130`, `130:190`, `scripts/cpu-by-process.sh`, thermal Nominal in every window.** `STEADY=standard:600:<id>` through the handler, `LIMUSIC_ENGINE` per run; s/min = Limusic + audiomxd + mediaplaybackd.
  - **Speaker, fJ9rUzIMcZQ:** Standard 6.78, 6.90, 6.80, mean **6.83** (app 1.21, audiomxd 5.49, mpd 0.12). Advanced 6.46, 6.45, 6.47, mean **6.46** (app 1.04, audiomxd 5.41). **P1 met: Advanced − Standard = −0.37.** On the speaker iOS raised the I/O buffer from 21 ms to 85 ms on its own at the lock (heard latency 37 → 101 ms in app.log).
  - **AirPods, fJ9rUzIMcZQ:** Standard 13.03, 13.01, 12.83, mean **12.95** (app 1.26, audiomxd 11.48, mpd 0.22). Advanced 6.50, 6.44, 5.31, mean **6.08** (app 1.01, audiomxd 5.04). **P1 met: −6.87.** Standard on AirPods costs twice the speaker, all in audiomxd, so 7.9b's "Advanced on AirPods above Standard P1" was the route, not the engine. On A2DP the I/O buffer stayed 10 ms through the lock.
  - **AirPods, 1w7OgIMMRc4 (switched song at the user's request; same itag 140):** Advanced default 7.52, 7.52, 7.27, mean **7.44** (app 1.01, audiomxd 6.38). Advanced `LIMUSIC_IO_BUFFER=0.046`: **not granted** (`session now 10 ms`, heard latency's I/O buffer 10 ms), so the same settings as the run before: 10.91, 11.82, 10.90, mean **11.21** (app 1.01, audiomxd 10.16). `0.093` not granted either (launched, log read, not recorded). Same build, route, song and buffer, two launches: audiomxd 6.4 vs 10.2, so one launch's number is ±2 s/min; a target of +0.6 can only be judged as "below the spread", not resolved.
  - **I/O buffer decided: none.** iOS ignores the request on A2DP and picks 85 ms itself on the locked speaker; `LIMUSIC_IO_BUFFER` stays as a self-test knob only.
  - **P2** (AirPods, 1w7OgIMMRc4, Bass boost: bands +6, +5.5, +4.5, +2.5, +0.5 dB, preamp −6; `chain [eq]`): 6.79, 6.87, 6.89, mean **6.85** (app 0.67, audiomxd 6.17). Below both P1 runs on this song (7.44, 11.21): **met**.
  - **P3** (same song, EQ flat, pitch +3 at 1×, `chain [time-pitch]`, heard latency 258 ms): 7.99, 7.86, 9.58, mean **8.48** (app 1.71, audiomxd 6.75). Against P1 7.44: **+1.04, target ≤ +1.8, met** (against 11.21 it is below P1).
  - **Chain change (7.14a) checked:** at 1×/0 with EQ flat, `chain [none]` and no `AUNewTimePitch` or `AUNBandEQ` samples in the app (`scripts/cpu-by-unit.py`, run "Advanced default" above); 7.10b's bypassed time-pitch cost ~0.6–1.15 s/min and 85 ms, now gone.
  - **Which process renders:** every launch today rendered in audiomxd (app ≈ 0.7–1.3 s/min, no `AURemoteIO::IOThread` in the app), unlike 7.10b's P1 (app 7.3). It also moves within a run: in P3's last window the app rose to 3.38 s/min and audiomxd fell 7.0 → 6.2; over the whole P3 trace the app's IOThread had 3.31 s, of it `AUNewTimePitch::Render` 3.23 s. Cause not found (not the route, the song, the chain or the lock, all unchanged across the flip); totals stay comparable, so compare app + audiomxd as before.
  - Not measured: the second deck's stopped node after a fade (the steady test plays one song, no fade), moved to 7.14c.
- **7.14c P5/P7/P9, network, lyrics, second deck, 2026-12-22 (UTC 12-23 02:30–03:53), Release (7.14b's build, after 7.14a), iPhone 15 Pro Max, user at the phone, Standard and Advanced in one sitting (`LIMUSIC_ENGINE` per launch), thermal Nominal in every recording.** CPU `scripts/cpu-by-process.sh`, GPU `scripts/gpu-by-process.sh`, memory `scripts/mem-by-process.sh` (new: Activity Monitor template, physical footprint and real memory per process).
  - **P5** (Classic full player, word-synced lyrics, Billie Jean, speaker, after the marquee, 20 s `3:23` of a 26 s recording): Standard app **10.65 s**, GPU 39.3%, **150 frames/s** (7.2b: 11.14 s, 33.8%, 152/s). Advanced app **14.17 s**, GPU 51.5%, **232 frames/s**. **Missed** (target ≤ 12.0 s, GPU/FPS unchanged). The extra is all drawing: Skia `flushAndSubmit` 3.71 vs 2.49 s, `drawPicture` 2.16 vs 1.31, `finishRecordingAsPicture` 0.83 vs 0.54; the app's audio I/O thread 0.11 s. Both adapters poll every 250 ms and notify only on a change, so the cause is elsewhere (for 7.14e). audiomxd 5.4 (Advanced) / 6.3 (Standard) s/min.
  - **P7** (Activity Monitor, 20 s, playing on the Classic player right after P5): Standard footprint **485 MB** (real 244), Advanced footprint **641 MB** (real 295). **Missed: +156 MB** (target ≤ Standard + 20). The Advanced launch had played one song (Billie Jean, 4:54) from a cold start and Standard one too, so it isn't the session's length; a whole song decoded to float stereo at 48 kHz would be ~113 MB (a guess for 7.14e, not checked). audiomxd 58–59 MB on both, mediaplaybackd 20 MB (Standard only).
  - **P7 without the UI (7.14e1, 2026-12-23, simulator, Debug):** steady test through the handler on 1w7OgIMMRc4 (stream), no player screen, `footprint` at 20/50/80 s: Standard 168/157/159 MB, Advanced 149/151/152 MB, the same breakdown (K/N heap 49 vs 48 MB, malloc small 30/30). The engine holds nothing extra on its own, so the phone's +156 MB most likely comes with P5's extra drawing (7.14e2 measures it with the player open).
  - **P5 in the simulator (7.14e2a, 2026-12-23, Debug):** Billie Jean, Classic lyrics (word-synced, sweep running), `PlayerSceneUITests` + `ScenePerfProbe`, both engines: progress 19.6/s, no backwards, no `loading` flips, timeline 19.6/s, recompositions ~80/s, snapshot applies ~170/s on both; Advanced's position steps are 42–64 ms (render cycles) against Standard's 50–56. The state the UI gets does not differ per engine here; frame counts still to get (7.14e2b).
  - **P5 frames and P7 with the player open in the simulator (7.14e2b, 2026-12-23, Debug):** with the probe hooked on Compose's own `CMPMetalLayer` (7.14e2a hooked CAMetalLayer, which Compose 1.12 overrides, hence its zeros), the same scene draws the same on both engines: Standard 115–119 frames/s, Advanced 114–119 (2 layers, 120 Hz simulator, steady from ~25 s after the lyrics open), recompositions ~81/s and applies ~170/s on both. `footprint` during the same scene (60 s hold, 3 samples 10 s apart): Standard 229/232/236 MB, Advanced 193/197/200 MB. So neither P5's extra frames nor P7's +156 MB shows in the simulator: both are phone-only (7.14e2c).
  - **P5 frames and P7 on the iPhone (7.14e2c, 2026-12-23, speaker, one sitting, scene probe + Activity Monitor 20 s):** Classic lyrics on Billie Jean, after the first ~30 s of playback. Debug: Standard 145–156 frames/s, Advanced 147–156, footprint 508 vs 513 MB. Release: Standard 148–157/s, footprint 492 MB; Advanced 146–158/s, 489 MB. Recompositions ~21/s and progress 19.5/s on both. **Equal per engine.** For ~30 s after a song starts, both engines draw 225–236/s (the title marquee: Standard does it on the full player without the lyrics too, 231/s, then 150), and 7.14c's Advanced 232/s matches that window: its P5/P7 miss was the moment of recording, not the engine. 7.14e3 re-measures CPU/GPU/footprint 7.14c's way after the window.
  - **P5, P7 and the cellular seek, Release, after the marquee window (7.14e3, 2026-12-23, UTC 18:30–18:42, iPhone 15 Pro Max, speaker, user at the phone, one sitting, thermal Nominal):** 7.14c's method (26 s Time Profiler + GPU, cut `3:23`; then a 20 s Activity Monitor trace), each recording started only once the scene probe's `presents` had dropped to ~150/s (Standard t=55 s, Advanced 44 s after the load). Billie Jean (7CTJcHjkq0E), Classic lyrics; Advanced played it from the engine cache.
    - **P5** Standard app **11.13 s**, GPU 41.6%, **152 frames/s**; Advanced app **11.34 s**, GPU 41.0%, **151 frames/s**. **Met** (≤ 12.0 s, frames ≈ Standard). audiomxd 5.32 / 5.85 s/min.
    - **P7** footprint median Standard **518 MB** (real 271), Advanced **527 MB** (real 284): **+9 MB, met** (≤ Standard + 20). audiomxd 58.5 / 57.6 MB.
    - **Seek past the fetched part on cellular** (Wi-Fi off, Advanced, tEpuiZm94OQ, not in the engine cache): drag 8.6 s after the load to 152.1 s with 129.8 s on disk: `deck: dry at 152057 ms`, `resumed after 1383 ms dry`; the whole song (3125 KB) on disk 12.3 s after the load (16× real time). A first try on Wi-Fi by mistake fetched the whole song in 0.3 s, before the drag, so no dry.
    - So 7.14c's misses were the marquee window; 7.14e is closed with no adapter change.
  - **P9** (paused in front on the Classic player): Advanced app **0.89 s/min**, 0 Metal frames (47 s `28:75` after the last pause; 7.2d Standard 0.75); Standard the same sitting app **0.73 s/min**, 0 frames (60 s). **Met.** audiomxd read 1.1–1.25 s/min on both, but not from Limusic: with Limusic closed it read 1.25 s/min too, and the samples are `AUIOServer_NewClient` plus `TellHardwareToStart`/`Stop` about once a second, with `appleh16camerad` the only process doing `PerformIO` (Limusic has none after `engine paused`). Paused and locked (the first try at the fade run): Limusic **0.01 s/min**.
  - **Cellular** (Wi-Fi off, on the cable, Advanced, speaker): resolve 1.0–1.1 s (8.8 s for the first song of the launch, BotGuard included), first file 1.37–1.39 s, whole song 3.2–4.7 MB in 10–15.5 s (≈ 2.6 Mbit/s, 15–20× real time), so playing straight never ran dry. A seek past the fetched part did happen once: We Built This City (K1b8AhIsSYQ), drag to 88% 8.6 s after the start, again to 89% 2.5 s later, whole file 7 s after the first drag. By design the deck waits (dry) until the sequential fetch passes the target; by ear the user was not sure whether it went silent. No log line says when the sound came back, so the silence isn't measured: a `resumed after N ms dry` line is for 7.14e. Two earlier tries picked songs already in the engine cache or seeked after the whole file had landed.
  - **Lyrics by ear** (Advanced, after 7.14a/b): speaker (Let's Dance, Girls Just Want to Have Fun) and AirPods (Sweet Dreams, Africa album version QAo_Ycocl1E) in sync at 1× and at 1.2× (heard latency 119 ms speaker / 254 ms AirPods at 1.2×, `chain [time-pitch]`). The time-pitch unit going in mid-song (Let's Dance 1× → 1.1×, 03:22:31) gave no audible gap. One lag: the 4:31 upload of Africa from a playlist (FTQbiNvZqaY, the album's is 4:56) lags the vocals on Advanced at 1× and 1.2×; the album version is in sync on Advanced and Standard with the same 173 ms latency counted, so it's that upload's lyrics timing (lyrics matched for another cut), not the engine. FTQbiNvZqaY not tried on Standard.
  - **Second deck after a fade** (Advanced, speaker, locked, crossfade 10 s; one 260 s recording): Africa (QAo_Ycocl1E) with Rosanna cued on the second deck, then the fade at 110 s, done at 120 s, Rosanna playing with the old deck's node stopped. Before the fade `10:100` **6.81 s/min** (app 1.30, audiomxd 5.51), after `125:190` **6.69**, `190:255` **6.56** (app 1.32 / 1.17). No measurable cost from the stopped node (7.14b's single-deck P1 on the speaker 6.46, launch-to-launch spread ±2); `cpu-by-unit.py`: no time-pitch or EQ, mixer 0.36 s over the trace. I/O buffer 85 ms once locked (as 7.14b). This launch had made the second deck before the recording (a cue for 1w7OgIMMRc4 when crossfade was switched on), so there is no window with one deck to compare in the same run.
- **7.14d P4 battery, 2026-12-23 (UTC 21:10–22:21), iPhone 15 Pro Max (iOS 27.3), the Release build installed for 7.14e3, launched from the home screen, user at the phone, one sitting, speaker at a fixed volume, locked, cellular data off.** Power Profiler recorded wirelessly (phone unplugged on the Mac's Wi-Fi: on the cable it reports no drain rate), `--attach <Limusic pid>` (`--all-processes` is refused by its Location Energy Model instrument), 15 min a run in ABBA order, summed with `scripts/power-by-run.sh` (system drain once a second, time-weighted mean). Agreed with the user instead of 60-min runs from 100%: the drain rate reads to 0.1 %/hr where the battery level reads to 1 point. The downloads case kept Wi-Fi on for the recording (in place of airplane mode); Limusic's own traffic there was < 0.5 MB.
  | Run | Engine | Source | Drain mean (median, p90) %/hr | Limusic CPU instructions | Limusic Wi-Fi rx |
  |---|---|---|---|---|---|
  | 1 | Standard | downloads (a playlist from SZibRnf5ZSE) | **2.96** (2.60, 3.10) | 16.9 G | 0.5 MB |
  | 2 | Advanced | same | **2.68** (2.60, 2.90) | 28.1 G | 0.2 MB |
  | 3 | Advanced | Wi-Fi stream (Christmas playlist from B5jOpwI7K0A, not in the engine cache) | **2.99** (2.90, 3.40) | 34.5 G | 17.8 MB |
  | 4 | Standard | same | **2.88** (2.70, 3.00) | 19.2 G | 29.9 MB |
  - **P4 met:** downloads Advanced − Standard = −0.28 %/hr, Wi-Fi +0.11 %/hr (target ≤ +1, i.e. +1 point over the hour); thermal Nominal in every run, no charging. Over 60 min that is −0.3 and +0.1 points.
  - Limusic's own instructions are 1.7–1.8× higher on Advanced (it decodes and renders in-process; AVPlayer does that in the media daemons), but the system drain is the same, as 7.14b's whole-device CPU said. Standard pulled 1.7× the bytes for the same six songs (29.9 against 17.8 MB; Advanced fetches each song once, 2.1–3.7 MB per song in app.log).
  - app.log per run: every song played to its end (Advanced gapless joins), no `dry`. One `W/Engine: open …/EeWhnw452nk.part: … 2003334207` right after `fetched`, the known harmless one.
