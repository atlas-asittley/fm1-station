package com.atlas.fm1station;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.concurrent.CopyOnWriteArrayList;

/** One lane's effects chain: effects run top to bottom, in the order the user set. */
final class LaneFx {
    final CopyOnWriteArrayList<Effect> chain = new CopyOnWriteArrayList<>();
    private final int rate;

    LaneFx(int rate) { this.rate = rate; }

    boolean isEmpty() { return chain.isEmpty(); }

    /** True if the lane must be processed with no clip sounding (a reverb or delay still ringing). */
    boolean ringing() {
        for (Effect e : chain) if (e.on && e.ringing()) return true;
        return false;
    }

    void reset() { for (Effect e : chain) e.reset(); }

    void process(float[] buf, int n, double bpm) {
        for (Effect e : chain) if (e.on) e.process(buf, n, bpm);
    }

    /** "Compressor → Reverb", or "none". */
    String summary() {
        if (chain.isEmpty()) return "none";
        StringBuilder sb = new StringBuilder();
        for (Effect e : chain) {
            if (sb.length() > 0) sb.append(" → ");
            sb.append(e.type);
            if (!e.on) sb.append(" (off)");
        }
        return sb.toString();
    }

    JSONArray toJson() throws Exception {
        JSONArray a = new JSONArray();
        for (Effect e : chain) {
            JSONObject o = new JSONObject();
            o.put("type", e.type);
            o.put("on", e.on);
            JSONObject ps = new JSONObject();
            for (Effect.Param p : e.params) ps.put(p.key, p.v);
            o.put("params", ps);
            a.put(o);
        }
        return a;
    }

    static LaneFx fromJson(JSONArray a, int rate) {
        LaneFx fx = new LaneFx(rate);
        for (int i = 0; i < a.length(); i++) {
            JSONObject o = a.optJSONObject(i);
            if (o == null) continue;
            Effect e = Effect.create(o.optString("type"), rate);
            if (e == null) continue;
            e.on = o.optBoolean("on", true);
            JSONObject ps = o.optJSONObject("params");
            if (ps != null) for (Effect.Param p : e.params) if (ps.has(p.key)) p.v = Math.max(p.min, Math.min(p.max, ps.optDouble(p.key, p.def)));
            fx.chain.add(e);
        }
        return fx;
    }

    /** The 0.22 format: one Compress and one Reverb amount (0..1). */
    static LaneFx fromOld(double compress, double reverb, int rate) {
        LaneFx fx = new LaneFx(rate);
        if (compress > 0) {
            Effect c = Effect.create("Compressor", rate);
            double thr = -6 - 24 * compress, ratio = 1 + 5 * compress;
            c.p("threshold").v = thr;
            c.p("ratio").v = ratio;
            c.p("makeup").v = -thr * (1 - 1 / ratio) * 0.5;
            fx.chain.add(c);
        }
        if (reverb > 0) {
            Effect r = Effect.create("Reverb", rate);
            r.p("mix").v = Math.min(100, reverb * 100);
            fx.chain.add(r);
        }
        return fx;
    }
}
