package com.atlas.fm1station.addons;

import android.content.Context;

import org.json.JSONObject;

import java.io.IOException;
import java.util.Collections;
import java.util.List;

/** A firmware the app has no add-on for: recording still works; songs and settings don't. */
public final class Generic implements Addon {
    private final String what;

    public Generic(String what) { this.what = what; }

    @Override public String name() { return what; }
    @Override public boolean canSaveSongs() { return false; }
    @Override public JSONObject saveSong(Context ctx, Progress p) throws Exception {
        throw new IOException("Saving songs isn't available for this firmware yet");
    }
    @Override public void putSong(Context ctx, JSONObject song, Progress p) throws Exception {
        throw new IOException("Putting songs on the FM-1 isn't available for this firmware yet");
    }
    @Override public List<Setting> checkSettings(Context ctx) { return Collections.emptyList(); }
    @Override public void fixSettings(Context ctx, List<Setting> s) {}
    @Override public double tempo(Context ctx) { return 0; }
    @Override public boolean setTempo(Context ctx, double bpm) { return false; }
    @Override public boolean canLoadTestBeat() { return false; }
    @Override public Track[] tracks(Context ctx) { return null; }
    @Override public byte[] muteFrame(int track, boolean mute) { return null; }
    @Override public byte[] playFrame(boolean play) { return null; }
    @Override public void loadTestBeat(Context ctx) throws IOException { throw new IOException("Not available for this firmware"); }

    @Override public boolean canJam() { return false; }
    @Override public String randomSounds(Context ctx) throws IOException { throw new IOException("Not available for this firmware"); }
    @Override public void hiHat(Context ctx, int every) throws IOException { throw new IOException("Not available for this firmware"); }
    @Override public void click(Context ctx, int mode) throws IOException { throw new IOException("Not available for this firmware"); }
    @Override public int click(Context ctx) { return -1; }
}
