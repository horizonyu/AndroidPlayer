package com.example.androidplayer_ffmprg;

import android.content.Context;
import android.media.AudioFormat;
import android.media.AudioManager;
import android.media.AudioTrack;
import android.util.Log;
import android.view.Surface;

public class FFmpegPlayer {
    private final String TAG = "FFmpegPlayer-yzh";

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
    private Context context;
    public FFmpegPlayer(Context context) {
        Log.d(TAG, "FFmpegPlayer: 创建 ffmegplayer");
        this.context = context;
        nativeHandle = nativeInit();
    }
    public void setSurface(Surface surface) {
        nativeSetSurface(nativeHandle, surface);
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
                Log.e(TAG, "releaseAudioTrack error", e);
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
//            ((MainActivity) context).updateOsd(osdText);
        }
    }

    public void setVideoSize(int width, int height) {
        if (context instanceof MainActivity) {
//            ((MainActivity) context).setVideoSize(width, height);
        }
    }
} 