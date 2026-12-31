package org.amnezia.awg;
public final class GoBackend {
    static { System.loadLibrary("wg-go"); }
    public static native int awgTurnOn(String name,int fd,String config);
    public static native void awgTurnOff(int handle);
    public static native String awgGetConfig(int handle);
    public static native String awgVersion();
}
