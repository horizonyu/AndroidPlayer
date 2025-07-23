package com.example.androidplayer_ffmprg;

import android.view.Surface;

public class NativePlayer {
    static {
        System.loadLibrary("nativeplayer");
    }
    public native void init(String url, Surface surface);
    public native void release();
}