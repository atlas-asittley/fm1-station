# FM-1 Station

An Android app for the **M-VAVE FM-1** synth: plug the FM-1 into your phone with a USB-C cable and

- **Songs** — save everything on an FM-1 running [SLOOP](https://github.com/isod89/sloop-fm1) (song, sections,
  sounds, samples, settings) to one file on the phone, and put it back. The file is the SLOOP editor's own backup
  format, so it also restores from the SLOOP web editor and the other way round.
- **Record** — record the FM-1's USB audio cleanly. The app reads the audio straight off the cable (raw USB
  isochronous transfers) instead of through Android's audio path, which records the FM-1 with clicks and pops on
  Pixel phones ([sloop-fm1#99](https://github.com/isod89/sloop-fm1/issues/99)). Recordings are WAV files.

Songs go to `Download/FM1 Station/`, recordings to `Music/FM1 Station/`. The app updates itself from this
repo's releases.

**Status: early (0.x).** Tested on a Pixel with SLOOP 2.8.5.

## Install

Download the `.apk` from the [latest release](../../releases/latest) on your phone and open it (Android asks you to
allow installing from your browser once). Later versions show an **Install update** button in the app.

## Build

`./build.sh` — no Gradle: NDK clang (set `NDK_CLANG`), Android SDK build-tools 34 and platform 34 in
`~/Android/Sdk`, a JDK. Signing key: `FM1_KEYSTORE`, password file `FM1_KEYPASS_FILE`.
`./publish.sh "notes"` builds and makes a GitHub release.

## Credits and licence

- USB audio capture: `jni/usbiso.c` and the descriptor parsing in `UsbAudio.java` come from
  [take-taker](https://github.com/groundstation1/take-taker) (MIT, `LICENSE-take-taker.txt`).
- The SLOOP backup / restore protocol (`SloopBackup.java`, `SloopLink.java`) is ported from the SLOOP web editor
  (GPL-3.0-only), by isod89 and Leo Kuroshita / Hügelton Instruments (Felucca).

This app is licensed **GPL-3.0-only** (`LICENSE`).
