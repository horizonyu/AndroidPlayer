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
    private final String TAG = "MainActivity-yzh";
    // 第一个播放器相关
    private SurfaceView surfaceView1;
    private OsdOverlayView osdOverlay1;
    private FrameLayout surfaceFrameLayout1;
    private EditText editUrl1;
    private FFmpegPlayer player1;

    // 第二个播放器相关
    private SurfaceView surfaceView2;
    private OsdOverlayView osdOverlay2;
    private FrameLayout surfaceFrameLayout2;
    private EditText editUrl2;
    private FFmpegPlayer player2;

    private Button btnPlay1, btnStop1, btnPlay2, btnStop2;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_main);

        // 初始化第一个播放器
        initPlayer1();
        // 初始化第二个播放器
        initPlayer2();

        // 初始化按钮事件
        initButtons();
    }

    private void initPlayer1() {
        surfaceView1 = findViewById(R.id.surfaceView1);
        osdOverlay1 = findViewById(R.id.osdOverlay1);
        surfaceFrameLayout1 = findViewById(R.id.surface_famelayout1);
        editUrl1 = findViewById(R.id.editUrl1);
        player1 = new FFmpegPlayer(this, 1); // 传入播放器ID用于区分

        surfaceView1.getHolder().addCallback(new SurfaceHolder.Callback() {
            @Override
            public void surfaceCreated(SurfaceHolder holder) {
                player1.setSurface(holder.getSurface());
            }
            @Override
            public void surfaceChanged(SurfaceHolder holder, int format, int width, int height) {
                Log.d(TAG, "player1 surfaceChanged: width: " + width + ", height: " + height);
                player1.setSurfaceSize(width, height);
            }
            @Override
            public void surfaceDestroyed(SurfaceHolder holder) {
                player1.setSurface(null);
            }
        });
    }

    private void initPlayer2() {
        surfaceView2 = findViewById(R.id.surfaceView2);
        osdOverlay2 = findViewById(R.id.osdOverlay2);
        surfaceFrameLayout2 = findViewById(R.id.surface_famelayout2);
        editUrl2 = findViewById(R.id.editUrl2);
        player2 = new FFmpegPlayer(this, 2); // 传入播放器ID用于区分

        surfaceView2.getHolder().addCallback(new SurfaceHolder.Callback() {
            @Override
            public void surfaceCreated(SurfaceHolder holder) {
                player2.setSurface(holder.getSurface());
            }
            @Override
            public void surfaceChanged(SurfaceHolder holder, int format, int width, int height) {
                Log.d(TAG, "player2 surfaceChanged: width: " + width + ", height: " + height);
                player2.setSurfaceSize(width, height);
            }
            @Override
            public void surfaceDestroyed(SurfaceHolder holder) {
                player2.setSurface(null);
            }
        });
    }

    private void initButtons() {
        btnPlay1 = findViewById(R.id.btnPlay1);
        btnStop1 = findViewById(R.id.btnStop1);
        btnPlay2 = findViewById(R.id.btnPlay2);
        btnStop2 = findViewById(R.id.btnStop2);

        btnPlay1.setOnClickListener(v -> {
            String url = editUrl1.getText().toString();
            player1.play(url);
        });

        btnStop1.setOnClickListener(v -> player1.stop());

        btnPlay2.setOnClickListener(v -> {
            String url = editUrl2.getText().toString();
            player2.play(url);
        });

        btnStop2.setOnClickListener(v -> player2.stop());
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        player1.release();
        player2.release();
    }

    // 供JNI回调 - 根据播放器ID更新对应的OSD
    public void updateOsd(int playerId, final String osdText) {
        runOnUiThread(() -> {
            if (playerId == 1) {
                osdOverlay1.setOsdText(osdText);
            } else {
                osdOverlay2.setOsdText(osdText);
            }
        });
    }

    // 供JNI回调 - 根据播放器ID更新对应的视频尺寸
    public void setVideoSize(int playerId, final int videoWidth, final int videoHeight) {
        runOnUiThread(() -> {
//            FrameLayout targetFrame = (playerId == 1) ? surfaceFrameLayout1 : surfaceFrameLayout2;
//            if (videoWidth <= 0 || videoHeight <= 0 || targetFrame == null) return;
//
//            int parentWidth = targetFrame.getWidth();
//            if (parentWidth == 0) {
//                targetFrame.post(() -> setVideoSize(playerId, videoWidth, videoHeight));
//                return;
//            }
//
//            // 计算理想高度
//            int newHeight = parentWidth * videoHeight / videoWidth;
//
//            // 限制最大高度
//            int screenHeight = getResources().getDisplayMetrics().heightPixels;
//            int reservedHeight = (playerId == 1) ?
//                    editUrl1.getHeight() + btnPlay1.getHeight() :
//                    editUrl2.getHeight() + btnPlay2.getHeight();
//            int maxHeight = screenHeight / 2 - reservedHeight - dp2px(24); // 分成两半
//
//            if (newHeight > maxHeight) {
//                newHeight = maxHeight;
//            }
//
//            ViewGroup.LayoutParams params = targetFrame.getLayoutParams();
//            params.height = newHeight;
//            targetFrame.setLayoutParams(params);
        });
    }

    private int dp2px(int dp) {
        float density = getResources().getDisplayMetrics().density;
        return (int) (dp * density + 0.5f);
    }
}