package com.atlas.fm1station;

import android.hardware.usb.UsbConstants;
import android.hardware.usb.UsbDevice;
import android.hardware.usb.UsbInterface;
import android.hardware.usb.UsbManager;

import java.util.ArrayList;
import java.util.List;

/**
 * Finds a USB Audio Class 1 capture stream (the FM-1's "Felucca" audio input) and describes it.
 * Ported from take-taker's UsbRaw.kt (MIT), UAC1 only: the FM-1 is UAC1.
 */
final class UsbAudio {
    private UsbAudio() {}

    static final class Spec {
        UsbDevice device;
        int iface, alt, ep, maxPacket, channels, subframe, bits;
        List<Integer> rates = new ArrayList<>();

        int rate() {
            int best = 0;
            for (int r : rates) if (r > best) best = r;
            return best > 0 ? best : 48000;
        }

        @Override public String toString() {
            return channels + " ch, " + bits + " bit, " + rate() + " Hz";
        }
    }

    /** The first attached device with an audio streaming interface that has an iso IN endpoint. */
    static UsbDevice find(UsbManager um) {
        UsbDevice fallback = null;
        for (UsbDevice d : um.getDeviceList().values()) {
            if (!hasAudioIn(d)) continue;
            if (d.getVendorId() == 0x1209) return d;   // Felucca / SLOOP
            if (fallback == null) fallback = d;
        }
        return fallback;
    }

    static boolean hasAudioIn(UsbDevice d) {
        for (int i = 0; i < d.getInterfaceCount(); i++) {
            UsbInterface f = d.getInterface(i);
            if (f.getInterfaceClass() != UsbConstants.USB_CLASS_AUDIO || f.getInterfaceSubclass() != 2) continue;
            for (int e = 0; e < f.getEndpointCount(); e++) {
                android.hardware.usb.UsbEndpoint ep = f.getEndpoint(e);
                if (ep.getDirection() == UsbConstants.USB_DIR_IN && ep.getType() == UsbConstants.USB_ENDPOINT_XFER_ISOC
                        && ((ep.getAttributes() >> 4) & 3) != 1) return true;
            }
        }
        return false;
    }

    /** The widest, deepest UAC1 capture format in the raw descriptors, or null. */
    static Spec parse(byte[] b) {
        List<Spec> alts = new ArrayList<>();
        Spec cur = null;
        int ifClass = 0, ifSub = 0;
        int i = 0;
        while (i + 1 < b.length) {
            int len = u8(b, i);
            if (len < 2 || i + len > b.length) break;
            int type = u8(b, i + 1);
            if (type == 4) {                       // interface
                int ifNum = u8(b, i + 2);
                ifClass = u8(b, i + 5);
                ifSub = u8(b, i + 6);
                cur = null;
                if (ifClass == 1 && ifSub == 2 && u8(b, i + 3) > 0) {
                    cur = new Spec();
                    cur.iface = ifNum;
                    cur.alt = u8(b, i + 3);
                    cur.ep = -1;
                    alts.add(cur);
                }
            } else if (type == 0x24 && cur != null) {
                int sub = u8(b, i + 2);
                if (sub == 2 && len >= 8 && u8(b, i + 3) == 1) {   // FORMAT_TYPE_I
                    cur.channels = u8(b, i + 4);
                    cur.subframe = u8(b, i + 5);
                    cur.bits = u8(b, i + 6);
                    int n = u8(b, i + 7);
                    cur.rates.clear();
                    if (n == 0 && len >= 14) { cur.rates.add(rate3(b, i + 8)); cur.rates.add(rate3(b, i + 11)); }
                    else for (int k = 0; k < n; k++) if (i + 8 + k * 3 + 2 < i + len) cur.rates.add(rate3(b, i + 8 + k * 3));
                }
            } else if (type == 5 && cur != null) {  // endpoint
                int addr = u8(b, i + 2), attr = u8(b, i + 3);
                if ((addr & 0x80) != 0 && (attr & 3) == 1 && ((attr >> 4) & 3) != 1 && cur.ep < 0) {
                    cur.ep = addr;
                    int w = u8(b, i + 4) | (u8(b, i + 5) << 8);
                    cur.maxPacket = (w & 0x7FF) * (1 + ((w >> 11) & 3));
                }
            }
            i += len;
        }
        Spec best = null;
        for (Spec s : alts) {
            if (s.ep < 0 || s.channels <= 0 || s.subframe < 2 || s.subframe > 4) continue;
            if (best == null || s.channels > best.channels || (s.channels == best.channels && s.bits > best.bits)) best = s;
        }
        return best;
    }

    private static int u8(byte[] b, int k) { return b[k] & 0xFF; }

    private static int rate3(byte[] b, int k) { return u8(b, k) | (u8(b, k + 1) << 8) | (u8(b, k + 2) << 16); }
}
