package com.example.androidplayer_ffmprg;

import android.content.Context;
import android.util.AttributeSet;
import android.view.Surface;
import android.view.SurfaceHolder;
import android.view.SurfaceView;

public class VideoGLSurfaceView extends SurfaceView implements SurfaceHolder.Callback {
    public interface OnSurfaceReadyListener {
        void onSurfaceReady(Surface surface);
        void onSurfaceDestroyed(SurfaceHolder holder);

        void onSurfaceChanged(SurfaceHolder holder, int format, int width, int height);
    }

    private OnSurfaceReadyListener listener;

    public VideoGLSurfaceView(Context context) {
        super(context);
        getHolder().addCallback(this);
    }

    public VideoGLSurfaceView(Context context, AttributeSet attrs) {
        super(context, attrs);
        getHolder().addCallback(this);
    }

    public void setOnSurfaceReadyListener(OnSurfaceReadyListener l) {
        this.listener = l;
    }

    @Override
    public void surfaceCreated(SurfaceHolder holder) {
        if (listener != null) {
            listener.onSurfaceReady(holder.getSurface());
        }
    }

    @Override
    public void surfaceChanged(SurfaceHolder holder, int format, int width, int height) {
        if (listener != null) {
            listener.onSurfaceChanged(holder, format, width, height);
        }
    }

    @Override
    public void surfaceDestroyed(SurfaceHolder holder) {
        if (listener != null) {
            listener.onSurfaceDestroyed(holder);
        }
    }
}