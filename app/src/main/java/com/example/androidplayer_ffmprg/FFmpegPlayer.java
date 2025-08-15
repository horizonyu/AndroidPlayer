package com.example.androidplayer_ffmprg;

import android.content.Context;
import android.media.AudioFormat;
import android.media.AudioManager;
import android.media.AudioTrack;
import android.util.Log;
import android.view.Surface;

public class FFmpegPlayer {
    static {
        System.loadLibrary("avutil");
        System.loadLibrary("swresample");
        System.loadLibrary("swscale");
        System.loadLibrary("avformat");
        System.loadLibrary("avfilter");
        System.loadLibrary("avdevice");
        System.loadLibrary("avcodec");
        System.loadLibrary("ffmpegplayer");
    }
    private long nativeHandle = 0;
    private AudioTrack audioTrack;
    protected Context context;
    private Surface currentSurface = null;
    public FFmpegPlayer(Context context) {
        this.context = context;
        nativeHandle = nativeInit();
    }
    public void setSurface(Surface surface) {
        Log.d("FFmpegPlayer", "设置Surface: " + (surface != null ? "有效" : "null"));
        this.currentSurface = surface;
        nativeSetSurface(nativeHandle, surface);
    }
    
    /**
     * 无缝切换Surface，不中断播放
     */
    public void switchSurfaceSeamlessly(Surface newSurface) {
        Log.d("FFmpegPlayer", "无缝切换Surface: " + 
               (currentSurface != null ? "当前有效" : "当前null") + " -> " + 
               (newSurface != null ? "新有效" : "新null"));
        
        // 避免重复设置相同的Surface
        if (currentSurface == newSurface) {
            Log.d("FFmpegPlayer", "Surface相同，跳过切换");
            return;
        }
        
        this.currentSurface = newSurface;
        // 直接切换Surface，不暂停播放
        nativeSetSurface(nativeHandle, newSurface);
        
        Log.d("FFmpegPlayer", "无缝Surface切换完成");
    }
    
    /**
     * 获取当前Surface
     */
    public Surface getCurrentSurface() {
        return currentSurface;
    }
    public void play(String url) {
        nativePlay(nativeHandle, url);
    }
    public void pause() {
        nativePause(nativeHandle);
    }
    public void resume() {
        nativeResume(nativeHandle);
    }
    public void stop() {
        nativeStop(nativeHandle);
    }
    public void release() {
        nativeRelease(nativeHandle);
        releaseAudioTrack();
    }

    // ========== 音频相关 ==========

    // 由native层回调，初始化AudioTrack
    public void initAudioTrack(int sampleRate, int channels) {
        releaseAudioTrack();
        int channelConfig = (channels == 1) ? AudioFormat.CHANNEL_OUT_MONO : AudioFormat.CHANNEL_OUT_STEREO;
        int minBufSize = AudioTrack.getMinBufferSize(sampleRate, channelConfig, AudioFormat.ENCODING_PCM_16BIT);
        audioTrack = new AudioTrack(
                AudioManager.STREAM_MUSIC,
                sampleRate,
                channelConfig,
                AudioFormat.ENCODING_PCM_16BIT,
                minBufSize,
                AudioTrack.MODE_STREAM
        );
        audioTrack.play();
    }

    // 由native层回调，播放PCM数据
    public void playPCM(byte[] pcm, int size) {
        if (audioTrack != null && pcm != null && size > 0) {
            audioTrack.write(pcm, 0, size);
        }
    }

    public void releaseAudioTrack() {
        if (audioTrack != null) {
            try {
                audioTrack.stop();
                audioTrack.release();
            } catch (Exception e) {
                Log.e("FFmpegPlayer", "releaseAudioTrack error", e);
            }
            audioTrack = null;
        }
    }

    // ========== JNI native方法 ==========
    private native long nativeInit();
    private native void nativeSetSurface(long handle, Surface surface);
    private native void nativePlay(long handle, String url);
    private native void nativePause(long handle);
    private native void nativeResume(long handle);
    private native void nativeStop(long handle);
    private native void nativeRelease(long handle);

    // ========== JNI回调 ==========
    // 由 native 层回调，更新 OSD
    public void updateOsd(String osdText) {
        if (context instanceof MainActivity) {
            ((MainActivity) context).updateOsd(osdText);
        }
    }

    public void setVideoSize(int width, int height) {
        if (context instanceof MainActivity) {
            ((MainActivity) context).setVideoSize(width, height);
        }
    }
} 