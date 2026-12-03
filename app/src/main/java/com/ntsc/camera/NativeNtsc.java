package com.ntsc.camera;

/** JNI entry point to the bundled ntsc-rs 0.9.7 image-processing engine. */
public final class NativeNtsc {
    static { System.loadLibrary("ntsc_android"); }
    private NativeNtsc() {}

    /** flags: tracking=1, VHS=2, chroma noise=4, composite noise=8, head switching=16, snow=32. */
    public static native byte[] processRgba(byte[] rgba, int width, int height, int frameNumber, int flags, int tapeSpeed, float trackingIntensity, float[] tuning);
}
