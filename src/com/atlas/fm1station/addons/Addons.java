package com.atlas.fm1station.addons;

import android.content.Context;

import com.atlas.fm1station.addons.sloop.SloopAddon;

/** Works out which firmware the FM-1 is running. Blocking: call from a worker thread. */
public final class Addons {
    private Addons() {}

    public static Addon detect(Context ctx) {
        Addon a = SloopAddon.detect(ctx);
        if (a != null) return a;
        String why = SloopAddon.lastProblem;
        return new Generic(why == null || why.isEmpty() ? "a firmware this app doesn't know yet" : why);
    }
}
