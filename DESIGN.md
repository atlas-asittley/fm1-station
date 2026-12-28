# FM-1 Station — design

The reference for what this app is for, how it is built, and the rules it keeps. Update it whenever one of those
changes. (Status and history live in the git log and the releases; this file is the plan and the constraints.)

## The goal

A pocket studio: the **M-VAVE FM-1** is the instrument, an **Android phone** is the tape machine and mixing desk,
connected by one USB-C cable. The aim is speed from idea to finished song:

1. Make the parts on the FM-1 (its hardware, not a simulator: it is tactile and quicker).
2. Bring them into the phone as **clips already cut to the bar**, one per FM-1 track.
3. Arrange them on **track lanes** (a simple DAW): drop clips in, cut a 4-bar clip into halves or quarters, copy
   pieces to other places, choose when each track plays. Everything snaps to bars and beats; no trimming by ear.
4. Add **vocals and other recordings** from the phone's mic (or a USB mic), with **effects** (pitch correction,
   reverb, distortion, …).
5. Export a finished mix, and keep every part separate so a song can be pulled apart later (for example to play
   it live). Songs can also go back to the FM-1 to keep editing there.

Possibly later: a Play Store release other FM-1 owners can use, maybe paid.

## Decided: the phone arranges sound, the FM-1 writes notes (2026-12-20)

The lanes hold **audio clips (WAV)**, not note data. Notes are written on the FM-1 (tactile; the owner passed on the
browser simulator for that reason). Vocals are audio anyway, so the lanes must handle sound regardless. Song data
plays two supporting roles: (1) the **return trip**: each set of clips keeps the firmware's song save beside it, so a
part can go back to the FM-1 to be changed and re-recorded; (2) a possible **faster extractor** later: rendering a
song's tracks with an open-source firmware's own engine makes the same WAV clips in seconds instead of real time.
**A tune is a project on the phone that clips keep joining**: record the basic parts, later write fills or variations
on the FM-1, record those into the same tune, and place them where needed.

## Layout (0.17, owner's design 2026-12-20)

- Home = the list of **songs** (the word "tune" is retired) + **New song**. Tapping a song opens its lanes.
  Whole-FM-1 backups and the test beat live under a folded **More**. The plain Record section was removed (a test).
- A new song opens as empty lanes with one **Import from FM-1** button. In any song, **FM-1 ▾** offers Import (new
  lanes at the white line) and **Put an import back on the FM-1**.
- Every import keeps a copy of the WHOLE FM-1 as "Import N" (Download/FM1 Station/<song>/Import N.json); its clips are
  named "<track> · Import N · <bpm> BPM · <bars>". The FM-1 holds 4 tracks at a time, so putting back means choosing an
  import, which restores the FM-1 exactly as it was for those parts. Mixing tracks from different imports onto the
  FM-1 is not built (SLOOP can write single tracks; untested). Import warns if the FM-1's tempo differs from the song.

- 0.18 (owner's asks): hold a lane name = SOLO (only soloed lanes play; saved). Hold a clip = add/remove it from a
  multi-selection; with several selected, taps toggle, dragging one moves the group, "Copy N after" copies the group
  as one block after its end (relative places kept). "Select all / none" button; then tap to leave some out.
- 0.19: "↻ Loop" toggle: repeats the selected clips' span, or the whole song if nothing is selected; seamless wrap
  inside an audio block; green band on the ruler shows the range; range follows selection changes while playing.
- Tempo across imports: a song has one tempo. Import compares the FM-1's tempo with the song's and offers "Set FM-1 to
  <song BPM> and import" (SLOOP: SET global BPM, whole numbers) or import anyway. Time-stretching clips is not built.
- Track count: SLOOP has 4 tracks (NTRK 4: 3 synth + drums; drums have 16 lanes/sounds). The owner mentioned "16
  tracks" (2026-12-20); unclear what he saw. Imports and lanes don't assume 4 (lanes are unlimited).

## Owner's brainstorm, 2026-12-20 (after 0.22) — the plan for effects and a neater screen

- **Track menu** (BUILT 0.23): tap a lane name → small menu, closes on an outside tap: Mute, Solo, Volume & effects,
  Rename. Muted/solo never hide the instrument's name: the lane greys out with a crossed-speaker icon (mute) or a
  yellow "S" (solo). Renaming sets a display name; the recording and its file stay as they are.
- **Effects screen per track** (BUILT 0.24: `Effect.java`, `LaneFx.java` chain, `FxScreen.java`; track menu "Volume &
  effects" or Mix → "Effects ▸". Compressor: threshold, ratio, attack, release, make-up, parallel mix + live squash
  meter. Reverb: kinds Room/Hall/Plate/Cathedral/Small booth (presets of size/tone/pre-delay), mix, size, tone,
  pre-delay, width. Delay: tempo-synced times, mix, repeats, tone, ping-pong. Distortion: warm/crunch/fuzz, drive,
  tone, mix, output. Phaser, Flanger. 0.22's two sliders migrate into a chain.)
  0.28 Auto-tune (owner: "just snap to the nearest note"): YIN pitch detection (half rate, every 256 samples) +
  delay-line pitch shifter; default all 12 notes, optional key + major/minor; Speed (0 = robotic), Amount, Mix;
  live "hearing X -> snapping to Y". Sim: detuned tones corrected to within 1 cent. Reading the key from the FM-1: not built.
  0.26: 3-5 presets per effect (Effect.presets), a row of buttons atop each effect's page. All DSP written in-house
  from textbook designs; the reverb follows the published Freeverb structure (public domain); no outside code.
  The owner's spec: add effects as a chain in an order you choose (compression then reverb, or the
  reverse), reorder them, and tap one to open its detailed settings. Wanted types: compressor (heavier, more
  controls: threshold, ratio, attack, release, make-up), reverb (several kinds, mix/wet level, size, decay...),
  distortion, delay, phaser, flanger, pitch correction. A small visual of the chain.
- **Fewer buttons on the lanes screen** (LATER, design open): group the controls into a few categories, each opening
  a menu. The owner hasn't settled what that looks like: propose options, don't decide alone.

- 0.29 (owner, after accidental drags while scrolling): Undo / Redo (clip places, 60 steps). Scrolling moved to
  SCROLL BARS (bottom: sideways; right: up-down); one finger in empty space no longer scrolls; two fingers only
  pinch-zoom (no sliding). Holding a name no longer solos (it was triggered by accident); a yellow "Solo is on"
  bar clears it. Track menu: Delete track (deletes its recording; clears undo history).

- 0.30 (owner: "a fun exercise" + a timing reference): FM-1 ▾ menu gains Random sounds (a random factory sound on
  each synth track, engines that need your own samples left out; a random kit, USR/SYN kits left out; "Roll again"),
  Hi-hat for timing (closed hat, lane 4, on beats or 8ths over the pattern, or all hats off; unmutes drums), and
  Click (Sloop global CLICK: OFF / REC / ON). The click is in the USB audio when on, so the import settings check
  now offers to set CLICK ON -> REC. Add-on methods canJam / randomSounds / hiHat / click. Click tested on hardware 12-27 (works); random sounds and hi-hat untested.

- 0.34 (owner asked to consolidate buttons; "come up with what you think would be best"): one row — Play (tap
  play/stop; HOLD: Loop on/off, back to start; label "▶ Play ↻" when looping), Sing, ↶ Undo, ✎ Edit ▾ (Redo, Copy
  after, Delete, Select all/none, Snap…), ⋯ (Mix, FM-1 menu, help). Bottom row gone. Snap gains 8th and 16th.
  Mix kept inside ⋯ (it shows every track's volume at once; the track menu shows one). 0.33: tap a gap on a lane
  drops that lane's recording there.

## Constraints (do not break these)

- **Firmware-agnostic core.** Users swap FM-1 firmwares (stock, SLOOP, melodee, others). The core of the app may
  only rely on standard things: **USB audio** (class-compliant UAC1) and **MIDI clock** (F8 / FA / FB / FC).
  Anything firmware-specific goes in a **firmware add-on**:
  - saving / restoring songs (every firmware has its own format and protocol);
  - checking the FM-1 settings the app needs (for example clock out) and fixing them, or showing the steps by
    hand when the firmware can't be set over USB.
  Recording, clip cutting, lanes, vocals and effects must work with any firmware that sends USB audio and clock.
- **Record raw, never through Android's audio path.** On Pixel phones Android's normal USB audio path records the
  FM-1 with clicks and pops at any rate (isod89/sloop-fm1#99; confirmed on the owner's Pixel). The app claims the
  USB audio streaming interface and reads isochronous packets itself (`jni/usbiso.c`). This means the app owns the
  USB device while recording: Android's MIDI service can't share it, so MIDI during a take is read straight off
  the USB-MIDI bulk endpoint too (`Recorder.startMidi`).
- **Timing: facts from the firmware first, the sound second, the clock's rate last.** Three early takes read the
  clock at 101-110 BPM with the FM-1 believed at 90; a later take read 90.06-90.28 (unexplained: see
  docs/FIRMWARES.md). So: START = rough downbeat; tempo from the firmware add-on when it can say; bar length checked
  from the sound (about two plays needed); downbeat pinned by the take's own hits.
- **Firmware knowledge goes in `docs/FIRMWARES.md`**, tested or not (say which), so a new firmware starts from facts.
- **Separate tracks = one synced pass per soloed track** while a firmware only sends a stereo mix (SLOOP). A
  firmware that sends several channels (melodee: 4) gives them in one pass.
- **Files live in ordinary phone folders** so other apps see them: songs in `Download/FM1 Station/`, recordings in
  `Music/FM1 Station/`.
- **Licences.** The app is GPL-3.0-only because `SloopBackup.java` / `SloopLink.java` are ported from the SLOOP
  editor (GPL-3.0-only). Keep every SLOOP-derived line inside the SLOOP add-on, so a closed or paid build stays
  possible by re-implementing that add-on from the protocol description instead of from SLOOP's code (get proper
  advice before selling). `jni/usbiso.c` and the descriptor parsing are from take-taker (MIT).
- **Updates** come from this repo's GitHub releases (`publish.sh`); the app checks on open. Bump `versionCode`
  and `versionName` in `AndroidManifest.xml` every release; same signing key always (kept outside the repo).
- **Phone-first UI**: big buttons, short plain words, everything the user needs on the screen itself.

## How it is built now (0.17)

No Gradle: `build.sh` runs NDK clang, aapt2, javac, d8, zipalign, apksigner. Plain Java, views built in code.

| File | What it does |
| --- | --- |
| `MainActivity.java` | The screen: Songs card, Record card, update banner, messages |
| `Recorder.java` | Raw USB audio capture to WAV; reads the MIDI clock during the take (`Timing`) |
| `UsbAudio.java`, `UsbIso.java`, `jni/usbiso.c` | Find the FM-1's UAC1 stream; isochronous reads over usbfs |
| `addons/Addon.java`, `Addons.java`, `Generic.java` | The firmware add-on interface; detection (tries each add-on, else Generic: recording only) |
| `addons/sloop/SloopAddon.java` | SLOOP: detect (INFO), songs, settings check/fix (SYNC = INT, CLOCK = OUT via DESC labels + GET/SET) |
| `addons/sloop/SloopLink.java` | SLOOP editor protocol (SysEx over Android MIDI): one request, one reply |
| `addons/sloop/SloopBackup.java` | SLOOP full backup / restore, in the SLOOP editor's own JSON format |
| `Clips.java` | Cuts a take to whole bars. Tempo estimate from the add-on (`Addon.tempo`, SLOOP reads global BPM) else the clock; `refine` measures the exact bar length from the sound (first bar vs the rest, ±25 %, coarse then sample-exact); START's pulse gives the rough downbeat, `align` pins it with the take's hits (±70 ms). Synthetic test: exact bar, start within 0.25 ms, even from a 22 %-wrong estimate |
| `LoopPlayer.java` | Gapless, sample-exact looping of a WAV (to hear whether a cut is clean) |
| `Store.java` | Saving and listing files in the phone's Download and Music folders |
| `Updater.java` | Checks the latest GitHub release and installs it with PackageInstaller |

Proven on hardware (Pixel, SLOOP 2.8.5): song save and restore; clean recording; clock + START heard during a raw
recording (tempo 108.14 BPM read, start stamped); updating from GitHub.

## Next

1. **Confirm the cut on hardware** (Loop button). 0.8 gave 90.00 BPM and a +0.5 ms correction on a 2-play take;
   0.9 lets the sound check run on two plays when the tempo is known.
2. **Ask the firmware what it's playing** (SLOOP: each track's LEN / DIV), so one play is enough and loops aren't
   assumed to be 4-beat bars; remember the measured delay per phone + FM-1 instead of needing hits in every take.
3. **Decide: render from the song data?** SLOOP's engine is open source (C, already built for the browser); built
   for Android it could render each track straight from the song, exact and with no recording. Only for firmwares
   whose engine is open source; recording stays the universal path.
4. **Per-track passes** (0.11, `TrackPasses.java`, WORKS on hardware: 4 clips from a 1-bar song): one raw take; the add-on mutes all but
   one track and presses PLAY, two plays of that track's own loop each, drums first (their hits measure the delay);
   each clip is cut from the SECOND play so it carries the tails of the first (seamless loop). Clips go to
   Music/FM1 Station/<tune>/, the song save to Download/FM1 Station/<tune>/. Silent tracks are skipped; tracks
   muted beforehand are skipped and left muted. Firmwares with no add-on support: by hand (not built).
5. **Lanes** (0.12, `ArrangeActivity.java`, first cut, untested): the owner's spec (2026-12-20): a storyboard for
   the song. One lane per clip of a tune (drums, tracks, later fills and vocals). Drag clips along the beat grid
   (snap bar / beat / quarter beat); tap one to select, then "Copy after" (lands right after it) or Delete; drag a
   selected clip's ends to shorten/lengthen it, snapped (longer than the recording repeats it); Play from the top
   or from a tapped point on the ruler. Arrangement saved per tune in app storage (JSON). Expect to iterate by feel.
   Synth tracks are named by their sound (SLOOP TRACK + NAMES), e.g. "Track 1 · E.PIANO".
   0.13 (owner: "looking pretty damn good"): lanes scroll up/down; two fingers pinch-zoom + scroll anywhere (one
   finger on full lanes grabbed clips); one finger on the bar ruler scrolls sideways, on the names column scrolls both.
   0.14: "?" button (top right) opens animated gesture help (GestureHelp.java: drawn loops, few words, no GIF files); shown once automatically.
6. **Vocals** (0.15, `VocalTake.java`, untested): Bluetooth-first and phone-agnostic (owner has only Bluetooth;
   wants it to work for other people and phones). The song plays in the headphones while the PHONE's built-in mic
   records (never the headset mic). Placement = the player's and recorder's timestamps (monotonic clock) + a per-
   headphones correction measured by a clap-along check (12 clicks at 75 BPM, median of the last 8; remembered per
   output device). One bar of count-in clicks. Each take is a new "Vocal N" lane, placed off-grid; Snap: off for
   nudging by hand. Sim: check measures 40-360 ms delays to the ms.
   Owner 2026-12-20: "worked like a charm". 0.16: tap a lane name = mute/unmute (saved; muted lanes are silent in
   playback AND while singing); playback is routed explicitly to the headphones, skipping the FM-1 as an output, so
   the FM-1 can stay plugged in (routing untested with it plugged).
7. **Mix** (0.21): "Mix" button opens one row per lane with a volume slider (-30..+12 dB, far left = silent; tap
   the number to reset); live while playing, applies while singing, saved per song. Each lane's effects go on
   its mixer row.
8. **Effects** (owner's order, 2026-12-20: compression + reverb, then delay / phaser / flanger, then pitch
   correction). 0.22: per-lane chain `LaneFx.java` (compressor: peak detector, one Amount = threshold -6..-30 dB +
   ratio 1..6 + half make-up; reverb: Freeverb-style 8 combs + 4 allpasses, one Amount = wet + room). Mixer rows
   got Compress and Reverb sliders (0 = off), live, saved per song. Lanes are now mixed lane by lane (clips, then
   effects, then volume); reverb tails ring past a clip's end.
   Idea: pitch correction can snap to the key the FM-1 song is in (SLOOP track params ROOT / SCL), unverified. Whether to build on an existing open-source audio engine is not decided; check what
   exists before writing one.

## Open questions

- Does the stock firmware send USB audio? (One report says yes; unverified.)
- MIDI-vs-audio latency on the real FM-1 (sets where the cut lands; see Next 1).
- Does a setting changed over the editor protocol (SET) persist through power-off on SLOOP like a panel change?
- Time signatures other than 4/4 (SLOOP patterns can be other lengths).
