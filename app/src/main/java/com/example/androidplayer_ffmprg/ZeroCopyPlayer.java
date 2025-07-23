package com.example.androidplayer_ffmprg;

import android.util.Log;
import android.view.Surface;

import java.io.IOException;
import java.nio.ByteBuffer;

public class ZeroCopyPlayer {
    private static final String TAG = "ZeroCopyPlayer-yzh";

    static {
        System.loadLibrary("avutil");
        System.loadLibrary("swresample");
        System.loadLibrary("swscale");
        System.loadLibrary("avformat");
        System.loadLibrary("avfilter");
        System.loadLibrary("avdevice");
        System.loadLibrary("avcodec");
//        System.loadLibrary("ffmpegplayer");
    }

    private MediaCodecPlayer player;

    private int width = 0;
    private int height = 0;
    private String mimeType = null;
    private Surface surface = null;

    private ByteBuffer directBuffer;
    private int bufferSize = 2 * 1024 * 1024;

    // 存储 SPS 和 PPS 数据
    private byte[] pendingSpsData = null;
    private byte[] pendingPpsData = null;

    public native void nativeStartDemux(String url, ByteBuffer buffer);

    // 新增：事件驱动初始化
    private void tryInitDecoder() {
        if (surface != null && mimeType != null && width > 0 && height > 0 && pendingSpsData != null && pendingPpsData != null) {
            if (player == null) player = new MediaCodecPlayer();

            try {
                player.initDecoder(mimeType, width, height, surface);
            } catch (IOException e) {
                throw new RuntimeException(e);
            }
            player.setSpsDataWithStartCode(pendingSpsData);
            player.setPpsDataWithStartCode(pendingPpsData);
        }
    }

    public void init(String url, Surface surface) throws IOException {
        Log.d(TAG, "[HardWare-init] 1. init player!");
        if(surface == null) throw new IllegalStateException("surface is null");
        setSurface(surface);
        player = new MediaCodecPlayer();
        Log.d(TAG, "[HardWare-init] 1.0 Surface info - isValid: " + surface.isValid());
        directBuffer = ByteBuffer.allocateDirect(bufferSize);
        nativeStartDemux(url, directBuffer);
        tryInitDecoder(); // 新增
    }

    // JNI回调
    public void onFrameAvailable(int size, long pts) {
        byte[] data = new byte[size];
        directBuffer.position(0);
        directBuffer.get(data, 0, size);
        if (player != null) player.decodeFrame(data, pts);
    }

    public interface OnVideoInfoListener {
        void onVideoInfo(String mime, int width, int height);
    }
    private OnVideoInfoListener videoInfoListener;
    public void setOnVideoInfoListener(OnVideoInfoListener listener) {
        this.videoInfoListener = listener;
    }

    public void onVideoInfo(String mime, int width, int height) {
        this.mimeType = mime;
        this.width = width;
        this.height = height;
        Log.d(TAG, "[HardWare-onVideoInfo] 1.1 onVideoInfo: " + mime + " " + width + "x" + height);
        if (videoInfoListener != null) {
            videoInfoListener.onVideoInfo(mime, width, height);
        }
        tryInitDecoder(); // 新增
    }

    public void setSpsDataWithStartCode(byte[] spsDataWithStartCode) {
        Log.d(TAG, "[HardWare-setSpsDataWithStartCode] 3.5 Set SPS data, length: " + (spsDataWithStartCode != null ? spsDataWithStartCode.length : 0));
        this.pendingSpsData = spsDataWithStartCode;
        tryInitDecoder(); // 新增
    }

    public void setPpsDataWithStartCode(byte[] ppsDataWithStartCode) {
        Log.d(TAG, "[HardWare-setPpsDataWithStartCode] 3.5 Set PPS data, length: " + (ppsDataWithStartCode != null ? ppsDataWithStartCode.length : 0));
        this.pendingPpsData = ppsDataWithStartCode;
        tryInitDecoder(); // 新增
    }

    // 新增方法
    public void setSurface(Surface surface) {
        Log.d(TAG, "[HardWare-setSurface] Surface set, isValid: " + (surface != null && surface.isValid()));
        this.surface = surface;
        tryInitDecoder();
    }

    public void onAudioInfo(String mime, int sampleRate, int channels, byte[] csd0) {
        if (player != null) player.onAudioInfo(mime, sampleRate, channels, csd0);
    }
    public void onAudioFrame(byte[] data, long pts) {
        if (player != null) player.onAudioFrame(data, pts);
    }

    public void release() {
        if (player != null) player.release();
    }
}