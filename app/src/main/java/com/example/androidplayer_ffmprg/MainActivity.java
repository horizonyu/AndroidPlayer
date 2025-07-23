package com.example.androidplayer_ffmprg;

import android.os.Bundle;
import android.util.Log;
import android.view.Surface;
import android.view.SurfaceHolder;
import android.view.SurfaceView;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;

import androidx.appcompat.app.AppCompatActivity;

import java.io.IOException;

public class MainActivity extends AppCompatActivity {
    private SurfaceView surfaceView;
//    private OsdOverlayView osdOverlay;
//    private FrameLayout surfaceFrameLayout;
    private Button btnPlayLive, btnPlayVod, btnPause, btnResume, btnStop;
    private EditText editUrl;
    private FFmpegPlayer player;

    private NativePlayer nativePlayer;

    private VideoGLSurfaceView videoGLSurfaceView;

    private final Object nativePlayerLock = new Object();
    private boolean surfaceAvailable = false;
    private Surface currentSurface = null;
    private final String TAG = "MainActivity-yzh";

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_main);
        videoGLSurfaceView = findViewById(R.id.surfaceView);
        nativePlayer = new NativePlayer();
        btnPlayLive = findViewById(R.id.btnPlayLive);
        btnPlayVod = findViewById(R.id.btnPlayVod);
        btnPause = findViewById(R.id.btnPause);
        btnResume = findViewById(R.id.btnResume);
        btnStop = findViewById(R.id.btnStop);
        editUrl = findViewById(R.id.editUrl);

        // 3. 等待 GLSurfaceView 创建好 Surface 后再初始化播放器
        videoGLSurfaceView.setOnSurfaceReadyListener(new VideoGLSurfaceView.OnSurfaceReadyListener() {
            @Override
            public void onSurfaceReady(Surface surface) {
                Log.d(TAG, "[HardWare] onSurfaceReady Surface isValid: " + surface.isValid());
                synchronized (nativePlayerLock) {
                    surfaceAvailable = true;
                    currentSurface = surface;
                    String url = editUrl.getText().toString();
                    nativePlayer.release(); // 先释放，防止重复绑定
                    nativePlayer.init(url, surface);
                }
            }

            @Override
            public void onSurfaceDestroyed(SurfaceHolder holder) {
                Log.d(TAG, "[HardWare] Surface destroyed, releasing native player");
                synchronized (nativePlayerLock) {
                    surfaceAvailable = false;
                    currentSurface = null;
                    nativePlayer.release();
                }
            }

            @Override
            public void onSurfaceChanged(SurfaceHolder holder, int format, int width, int height) {
                Log.d(TAG, "[HardWare] onSurfaceChanged, 初始化播放器");
                synchronized (nativePlayerLock) {
                    if (surfaceAvailable && currentSurface != null) {
                        String url = editUrl.getText().toString();
                        nativePlayer.release();
                        nativePlayer.init(url, currentSurface);
                    }
                }
            }
        });

        btnPlayLive.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
//                String url = editUrl.getText().toString();
//                nativePlayer.init(url, surface);
            }
        });

        btnPlayVod.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
//                String url = copyRawToCache();
//                nativePlayer.init(url, surface);
            }
        });

        btnPause.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                nativePlayer.release();
            }
        });

        btnResume.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                player.resume();
            }
        });
        btnStop.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
//                player.stop();
                nativePlayer.release();
            }
        });
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        synchronized (nativePlayerLock) {
            nativePlayer.release();
        }
    }

    private String copyRawToCache() {
        String outPath = getCacheDir() + "/live_test.mp4";
        try (java.io.InputStream is = getResources().openRawResource(R.raw.live_test);
             java.io.FileOutputStream fos = new java.io.FileOutputStream(outPath)) {
            byte[] buffer = new byte[4096];
            int len;
            while ((len = is.read(buffer)) > 0) {
                fos.write(buffer, 0, len);
            }
        } catch (Exception e) {
            Log.d(TAG, "copy mp4 file failed!");
            e.printStackTrace();
        }
        return outPath;
    }
    // 供 JNI 回调
} 