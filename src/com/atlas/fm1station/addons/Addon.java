package com.atlas.fm1station.addons;

import android.content.Context;

import org.json.JSONObject;

import java.io.IOException;
import java.util.List;

/**
 * Everything firmware-specific lives behind this (see DESIGN.md, "Firmware-agnostic core"): which firmware it is,
 * saving and restoring songs, and the FM-1 settings the app needs. Recording, clips and lanes never call into it.
 */
public interface Addon {
    interface Progress { void at(long done, long total); }

    /** A setting on the FM-1 that isn't how the app needs it. */
    final class Setting {
        public final String problem;   // plain words: "The beat signal (clock out) is off"
        public final String byHand;    // the steps on the FM-1 itself
        public final boolean canFix;   // the app can change it over the cable
        public final Object key;       // the add-on's own reference
        public final int wanted;

        public Setting(String problem, String byHand, boolean canFix, Object key, int wanted) {
            this.problem = problem; this.byHand = byHand; this.canFix = canFix; this.key = key; this.wanted = wanted;
        }
    }

    /** "SLOOP 2.8.5", or a description of what was found. */
    String name();

    boolean canSaveSongs();

    JSONObject saveSong(Context ctx, Progress p) throws Exception;

    /** Checks the file first; throws without touching the FM-1 if it isn't this firmware's song. */
    void putSong(Context ctx, JSONObject song, Progress p) throws Exception;

    /** The settings that need changing (empty when all is well). */
    List<Setting> checkSettings(Context ctx) throws IOException;

    void fixSettings(Context ctx, List<Setting> s) throws IOException;

    /** The tempo the FM-1 is set to (BPM), or 0 when this firmware can't say. */
    double tempo(Context ctx);

    /** Sets the firmware's tempo; false if it can't. */
    boolean setTempo(Context ctx, double bpm);

    /** Can put a plain test beat on the FM-1 (for checking recordings). */
    boolean canLoadTestBeat();

    /** Kick on every beat, snare on 2 and 4, hat on the 8ths, one bar; other tracks muted. Replaces the drum pattern. */
    void loadTestBeat(Context ctx) throws IOException;

    // ---- jamming helpers (Sloop for now) -------------------------------------------------------------

    /** Can pick random sounds, put a hi-hat on, and set the FM-1's own click. */
    boolean canJam();

    /** A random sound on every synth track and a random drum kit. Returns what was picked, one line per track. */
    String randomSounds(Context ctx) throws IOException;

    /** Hi-hat on every beat (every = 1) or every 8th (every = 2) over the drum pattern; every = 0 takes all hi-hat hits off. */
    void hiHat(Context ctx, int every) throws IOException;

    /** The FM-1's metronome: 0 off, 1 only while recording, 2 always. */
    void click(Context ctx, int mode) throws IOException;

    /** The metronome setting now (0, 1, 2), or -1 if unknown. */
    int click(Context ctx);

    // ---- separate tracks: one pass per track, run by the app while it records ----------------------------

    /** One of the firmware's tracks as it is now. */
    final class Track {
        public final int index;
        public final String name;
        public final double loopBeats;   // the track's own pattern length
        public final boolean muted;

        public Track(int index, String name, double loopBeats, boolean muted) {
            this.index = index; this.name = name; this.loopBeats = loopBeats; this.muted = muted;
        }
    }

    /** The tracks and their loop lengths, or null when this firmware can't say (then: by hand). Over Android MIDI. */
    Track[] tracks(Context ctx);

    /** The SysEx frame that mutes / unmutes a track (sent over the raw USB-MIDI while recording). */
    byte[] muteFrame(int track, boolean mute);

    /** The SysEx frame that starts / stops the FM-1. */
    byte[] playFrame(boolean play);
}
