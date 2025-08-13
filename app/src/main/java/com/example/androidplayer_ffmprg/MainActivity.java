package com.example.androidplayer_ffmprg;

import android.os.Bundle;
import android.util.Log;
import android.view.SurfaceHolder;
import android.view.SurfaceView;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;

import androidx.appcompat.app.AppCompatActivity;

public class MainActivity extends AppCompatActivity {
    private SurfaceView surfaceView;
    private OsdOverlayView osdOverlay;
    private FrameLayout surfaceFrameLayout;
    private Button btnPlayLive, btnPlayVod, btnPause, btnResume, btnStop;
    private Button btnSpeed05, btnSpeed10, btnSpeed15, btnSpeed20;
    private EditText editUrl;
    private FFmpegPlayer player;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_main);
        surfaceView = findViewById(R.id.surfaceView);
        osdOverlay = findViewById(R.id.osdOverlay);
        surfaceFrameLayout = findViewById(R.id.surface_famelayout);
        btnPlayLive = findViewById(R.id.btnPlayLive);
        btnPlayVod = findViewById(R.id.btnPlayVod);
        btnPause = findViewById(R.id.btnPause);
        btnResume = findViewById(R.id.btnResume);
        btnStop = findViewById(R.id.btnStop);
        btnSpeed05 = findViewById(R.id.btnSpeed05);
        btnSpeed10 = findViewById(R.id.btnSpeed10);
        btnSpeed15 = findViewById(R.id.btnSpeed15);
        btnSpeed20 = findViewById(R.id.btnSpeed20);
        editUrl = findViewById(R.id.editUrl);
        player = new FFmpegPlayer(this);

        surfaceView.getHolder().addCallback(new SurfaceHolder.Callback() {
            @Override
            public void surfaceCreated(SurfaceHolder holder) {
                player.setSurface(holder.getSurface());
            }
            @Override
            public void surfaceChanged(SurfaceHolder holder, int format, int width, int height) {}
            @Override
            public void surfaceDestroyed(SurfaceHolder holder) {
                player.setSurface(null);
            }
        });

        btnPlayLive.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                String url = editUrl.getText().toString();
                player.play(url);
            }
        });

        btnPlayVod.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                String url = copyRawToCache();
                player.play(url);
            }
        });

        btnPause.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                player.pause();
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
                player.stop();
            }
        });

        btnSpeed05.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                player.setSpeed(0.5f);
            }
        });
        btnSpeed10.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                player.setSpeed(1.0f);
            }
        });
        btnSpeed15.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                player.setSpeed(1.5f);
            }
        });
        btnSpeed20.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                player.setSpeed(2.0f);
            }
        });
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        player.release();
    }

    private String copyRawToCache() {
        String outPath = getCacheDir() + "/live_test_1_mins.mp4";
        try (java.io.InputStream is = getResources().openRawResource(R.raw.live_test_1_mins);
             java.io.FileOutputStream fos = new java.io.FileOutputStream(outPath)) {
            byte[] buffer = new byte[4096];
            int len;
            while ((len = is.read(buffer)) > 0) {
                fos.write(buffer, 0, len);
            }
        } catch (Exception e) {
            Log.d("MainPlayer", "copy mp4 file failed!");
            e.printStackTrace();
        }
        return outPath;
    }


    // 供 JNI 回调
    public void updateOsd(final String osdText) {
        runOnUiThread(() -> osdOverlay.setOsdText(osdText));
    }

    public void setVideoSize(final int videoWidth, final int videoHeight) {
        runOnUiThread(() -> {
            if (videoWidth <= 0 || videoHeight <= 0) return;
            int parentWidth = surfaceFrameLayout.getWidth();
            if (parentWidth == 0) {
                // 如果还没布局完成，延迟执行
                surfaceFrameLayout.post(() -> setVideoSize(videoWidth, videoHeight));
                return;
            }
            // 计算理想高度
            int newHeight = parentWidth * videoHeight / videoWidth;

            // 限制最大高度，避免撑满全屏
            int screenHeight = getResources().getDisplayMetrics().heightPixels;
            // 计算下方控件的高度（如按钮区、EditText等），假设为fixedHeight
            int reservedHeight = findViewById(R.id.editUrl).getHeight()
                    + findViewById(R.id.btnPlayLive).getHeight(); // 你可以加上所有下方控件的高度
            int maxHeight = screenHeight - reservedHeight - dp2px(48); // 48dp为状态栏、标题栏等预留

            if (newHeight > maxHeight) {
                newHeight = maxHeight;
            }

            ViewGroup.LayoutParams params = surfaceFrameLayout.getLayoutParams();
            params.height = newHeight;
            surfaceFrameLayout.setLayoutParams(params);
        });
    }

    // 工具方法：dp转px
    private int dp2px(int dp) {
        float density = getResources().getDisplayMetrics().density;
        return (int) (dp * density + 0.5f);
    }
} 