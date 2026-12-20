package com.atlas.fm1station;

/** JNI side, see jni/usbiso.c (from take-taker, MIT). */
final class UsbIso {
    static { System.loadLibrary("usbiso"); }

    private UsbIso() {}

    /** Starts streaming; returns a handle, or -errno (-4095..-1). */
    static native long open(int fd, int ep, int pktSize, int pkts, int nUrbs);
    /** Blocks for one batch of packets; returns bytes, or -errno. */
    static native int read(long handle, byte[] out);
    static native void close(long handle);
    /** Hands an interface back to its kernel driver after raw use. */
    static native int reattach(int fd, int iface);
}
