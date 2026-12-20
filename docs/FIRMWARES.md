# FM-1 firmwares — what each one gives the app

Everything learned about a firmware goes here, tested or not (say which), so supporting a new one starts from
facts. The app's rule (DESIGN.md): the core relies only on standard USB audio and MIDI clock; everything below
that differs per firmware belongs in that firmware's add-on (`src/.../addons/`).

## What an add-on needs to know

For each firmware, answer:
1. **USB audio**: does the FM-1 show up as an audio input? Channels (stereo mix or separate tracks), bit depth,
   rates offered.
2. **MIDI clock out**: does it send clock + START / STOP on USB? Which setting turns it on? Is the clock rate right?
3. **Settings over USB**: can an app read and change settings (tempo, clock out, sync)? How?
4. **Songs over USB**: can an app save and restore the song? In what format?
5. **What it's playing**: can an app ask the tempo, each track's pattern length and step size? (Lets clips be cut
   from facts instead of measured.)
6. **Solo / mute over USB** (for one pass per track).
7. **Source code / sound engine**: open source? Could its engine run on the phone to render a song from its data?

## SLOOP (isod89/sloop-fm1) — add-on: `addons/sloop/`

Tested on the owner's FM-1 with SLOOP 2.8.5 on a Pixel (2026-12-20) unless marked otherwise.

1. **USB audio**: yes (from Felucca). Stereo mix only, 16-bit, offers 44.1 and 48 kHz; the app asks 48 kHz and
   gets 47,985 frames/s by the phone's clock. Through Android's normal audio path a Pixel records it with clicks and
   pops at any rate (sloop-fm1#99, confirmed): record raw. USB AUDIO = FULL gives a fixed level kept from clipping by
   its limiter (MASTER then only sets the speaker). Multichannel stems are requested upstream (#222, #211), not there.
2. **Clock out**: GLO > MIDI 3 > knob 4 CLOCK = OUT (2.7+), only while GLO > SYSTEM > SYNC = INT. Sends 24 ticks a
   beat also while stopped, START with the downbeat's pulse, STOP. Over USB-MIDI cable 0, CIN 0xF.
   **Clock rate:** one take at 90 BPM measured 90.06-90.28 BPM (fine); three earlier takes read 101-110 BPM while the
   owner believed the FM-1 was at 90. Not explained (tempo may have differed then). Don't rely on the clock's rate
   alone; the app takes tempo from the setting and measures bar length from the sound.
3. **Settings over USB**: yes, the editor protocol (SysEx `F0 7D 46 4C …`, `web/EDITOR_PROTOCOL.md`): find a global
   by its DESC label (scope 1), GET / SET it. Labels used: `CLOCK` (OFF / OUT), `SYNC` (INT / USB / TRS), `BPM`.
   Fixing CLOCK and SYNC with SET works (tested). Whether a SET persists through power-off: untested.
4. **Songs**: full backup / restore (protocol v6, BK_LIST / BK_GET / BK_PUT + sample-slot commands), in the SLOOP
   editor's own JSON format (`{format: "sloop-backup", objects: [...]}`). Tested both ways. Restore needs the song
   stopped.
5. **What it's playing**: tempo via GET `BPM` (tested). Per-track length / step size: the parameters exist
   (`LEN`, `DIV` per track, TRACK_PARAM) — not used yet.
6. **Solo / mute**: per-track `MUTE` parameter via TRACK_PARAM (used by the test beat, 0.10, works);
   solo mask is in TRACK's reply (v5).
- **Writing patterns**: DRUM_STEP (cmd 33) writes a drum step (lanes 0 KICK, 2 SNARE, 4 HAT…); `LEN` / `DIV` per track
  via TRACK_PARAM. The app's "Load a test beat" uses these (0.10, works on hardware).
7. **Engine**: GPL-3.0, C. The firmware's DSP is built to WebAssembly for the editor's preview
   (`docs/webapp/editor/sloop-preview.wasm`, `firmware/host/preview.c`, `tools/build_preview.py`); it plays the
   current loop, not the song order. Could likely be built for Android with the NDK instead: not tried.
- **Separate tracks (0.11, works on hardware 2026-12-20)**: LIVE (cmd 77, 2.7+) op 1 plays / stops; per-track `MUTE` via
  TRACK_PARAM; loop length per track = `LEN` steps × `DIV`. Sent as SysEx on the raw USB-MIDI OUT endpoint during
  the take (Android's MIDI service can't be used then); replies read off the same bulk IN as the clock.
- Quirks: Android's MIDI service and the app's raw audio can't use the FM-1 at the same time (the app reads MIDI
  off the USB bulk endpoint while recording). The MIDI port can appear a moment after the USB device.

## melodee (not used yet)

- From take-taker's README (untested here): sends **four separate outputs** over USB audio (UAC1, 4 channels,
  24-bit format that pads 16-bit audio, 44.1 kHz per take-taker's test descriptors). Android's normal path downmixes
  it to stereo; raw capture gets all four. That would give separate tracks in one pass.

## Stock M-VAVE firmware (m-vave/fm1_open; not used yet)

- USB audio: one sloop-fm1#99 commenter says stock v15 had the same Pixel crackle, which implies it has USB audio.
  Unverified.
- Editor / transfer over MIDI SysEx exists (M-VAVE's workbench: samples as `.fm1s`, DX7 SysEx). Clock out: unknown.
- Open source (fm1_open), with a browser simulator in the official workbench.
