package com.example.androidplayer_ffmprg;

import android.content.Intent;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.provider.Settings;
import android.util.Log;
import android.view.SurfaceHolder;
import android.view.SurfaceView;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.Toast;

import androidx.appcompat.app.AppCompatActivity;

public class MainActivity extends AppCompatActivity implements VideoPlayerManager.VideoPlayerCallback {
    private static final String TAG = "MainActivity-yzh";
    private static final int REQUEST_OVERLAY_PERMISSION = 1001;
    
    private SurfaceView surfaceView;
    private OsdOverlayView osdOverlay;
    private FrameLayout surfaceFrameLayout;
    private Button btnPlayLive, btnPlayVod, btnPause, btnResume, btnStop, btnFloating;
    private EditText editUrl;
    private VideoPlayerManager playerManager;
    
    // 状态管理
    private boolean isFloatingMode = false;
    private boolean isPlaying = false;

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
        btnFloating = findViewById(R.id.btnFloating);
        editUrl = findViewById(R.id.editUrl);
        
        // 初始化播放器管理器
        playerManager = new VideoPlayerManager(this);
        playerManager.setCallback(this);
        
        // 检查悬浮窗权限
        checkOverlayPermission();

        surfaceView.getHolder().addCallback(new SurfaceHolder.Callback() {
            @Override
            public void surfaceCreated(SurfaceHolder holder) {
                playerManager.setMainSurface(holder.getSurface());
            }
            @Override
            public void surfaceChanged(SurfaceHolder holder, int format, int width, int height) {}
            @Override
            public void surfaceDestroyed(SurfaceHolder holder) {
                playerManager.setMainSurface(null);
            }
        });

        setupButtonListeners();
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        if (playerManager != null) {
            playerManager.release();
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
            Log.d("MainPlayer", "copy mp4 file failed!");
            e.printStackTrace();
        }
        return outPath;
    }


    /**
     * 检查悬浮窗权限
     */
    private void checkOverlayPermission() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            if (!Settings.canDrawOverlays(this)) {
                Toast.makeText(this, "需要悬浮窗权限才能使用小窗播放功能", Toast.LENGTH_LONG).show();
                Intent intent = new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION);
                intent.setData(Uri.parse("package:" + getPackageName()));
                startActivityForResult(intent, REQUEST_OVERLAY_PERMISSION);
            }
        }
    }
    
    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQUEST_OVERLAY_PERMISSION) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                if (Settings.canDrawOverlays(this)) {
                    Toast.makeText(this, "悬浮窗权限已获取", Toast.LENGTH_SHORT).show();
                } else {
                    Toast.makeText(this, "未获取悬浮窗权限，无法使用小窗播放功能", Toast.LENGTH_LONG).show();
                }
            }
        }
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
    
    /**
     * 设置按钮监听器
     */
    private void setupButtonListeners() {
        btnPlayLive.setOnClickListener(v -> {
            String url = editUrl.getText().toString().trim();
            if (url.isEmpty()) {
                Toast.makeText(this, "请输入直播地址", Toast.LENGTH_SHORT).show();
                return;
            }
            playerManager.play(url);
        });

        btnPlayVod.setOnClickListener(v -> {
            String url = copyRawToCache();
            playerManager.play(url);
        });

        btnPause.setOnClickListener(v -> playerManager.pause());

        btnResume.setOnClickListener(v -> playerManager.resume());
        
        btnStop.setOnClickListener(v -> playerManager.stop());
        
        // 浮动窗口按钮
        btnFloating.setOnClickListener(v -> {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M && !Settings.canDrawOverlays(this)) {
                Toast.makeText(this, "请先授权悬浮窗权限", Toast.LENGTH_SHORT).show();
                checkOverlayPermission();
                return;
            }
            
            if (isFloatingMode) {
                playerManager.exitFloatingMode();
            } else {
                playerManager.enterFloatingMode();
            }
        });
    }

    // ===== VideoPlayerManager.VideoPlayerCallback 实现 =====

    @Override
    public void onPlayingStateChanged(boolean playing, boolean paused) {
        this.isPlaying = playing;
        runOnUiThread(() -> {
            btnPause.setEnabled(playing && !paused);
            btnResume.setEnabled(playing && paused);
            btnStop.setEnabled(playing);
            btnFloating.setEnabled(playing);
        });
        Log.d(TAG, "播放状态变化: playing=" + playing + ", paused=" + paused);
    }

    @Override
    public void onFloatingModeChanged(boolean isFloating) {
        this.isFloatingMode = isFloating;
        runOnUiThread(() -> {
            btnFloating.setText(isFloating ? "退出小窗" : "小窗播放");
        });
        Log.d(TAG, "浮动模式变化: " + isFloating);
    }

    @Override
    public void onError(String error) {
        runOnUiThread(() -> {
            Toast.makeText(this, error, Toast.LENGTH_SHORT).show();
        });
        Log.e(TAG, "播放器错误: " + error);
    }

    @Override
    public void showMainSurfaceView() {
        runOnUiThread(() -> {
            surfaceView.setVisibility(View.VISIBLE);
            osdOverlay.setVisibility(View.VISIBLE);
        });
        Log.d(TAG, "显示主窗口SurfaceView");
    }

    @Override
    public void hideMainSurfaceView() {
        runOnUiThread(() -> {
            surfaceView.setVisibility(View.INVISIBLE); // 使用INVISIBLE保持布局
            osdOverlay.setVisibility(View.INVISIBLE);
        });
        Log.d(TAG, "隐藏主窗口SurfaceView");
    }
    
    @Override
    protected void onPause() {
        super.onPause();
        Log.d(TAG, "onPause - isPlaying: " + isPlaying + ", isFloatingMode: " + isFloatingMode);
        
        // 应用进入后台时自动进入浮动窗口模式
        if (isPlaying && !isFloatingMode) {
            Log.d(TAG, "应用进入后台，自动进入浮动窗口模式");
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M && Settings.canDrawOverlays(this)) {
                playerManager.enterFloatingMode();
            } else {
                Log.w(TAG, "没有悬浮窗权限，无法自动进入浮动窗口模式");
            }
        }
    }
    
        @Override
    protected void onResume() {
        super.onResume();
        Log.d(TAG, "onResume - isFloatingMode: " + isFloatingMode);

        // 处理从浮动窗口返回的Intent
        handleFloatingWindowReturn();

        // 应用回到前台时，如果在浮动模式，自动退出浮动模式恢复到主窗口
        if (isFloatingMode && isPlaying) {
            Log.d(TAG, "应用回到前台，自动退出浮动模式");
            // 延迟一下确保界面完全加载
            new android.os.Handler().postDelayed(() -> {
                if (playerManager != null) {
                    playerManager.exitFloatingMode();
                }
            }, 300);
        }
    }
    
    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        Log.d(TAG, "onNewIntent called");
        setIntent(intent);
        handleFloatingWindowReturn();
    }
    
    /**
     * 处理从浮动窗口返回的逻辑
     */
    private void handleFloatingWindowReturn() {
        Intent intent = getIntent();
        if (intent != null) {
            boolean fromFloatingWindow = intent.getBooleanExtra("from_floating_window", false);
            boolean shouldRestorePlayback = intent.getBooleanExtra("should_restore_playback", false);
            boolean videoPlaying = intent.getBooleanExtra("video_playing", false);
            boolean videoPaused = intent.getBooleanExtra("video_paused", false);
            
            Log.d(TAG, String.format("处理Intent: fromFloating=%b, shouldRestore=%b, playing=%b, paused=%b", 
                  fromFloatingWindow, shouldRestorePlayback, videoPlaying, videoPaused));
            
            if (fromFloatingWindow && shouldRestorePlayback) {
                Log.d(TAG, "检测到从浮动窗口返回，准备恢复播放状态");
                
                // 延迟处理，确保Activity完全启动
                new android.os.Handler().postDelayed(() -> {
                    if (playerManager != null) {
                        // 如果浮动模式仍然激活，先退出
                        if (isFloatingMode) {
                            Log.d(TAG, "强制退出浮动模式");
                            playerManager.exitFloatingMode();
                        }
                        
                        // 恢复播放状态
                        if (videoPlaying) {
                            Log.d(TAG, "恢复播放状态: playing=" + !videoPaused);
                            if (videoPaused) {
                                // 视频在浮动窗口中是暂停状态，保持暂停
                                runOnUiThread(() -> {
                                    btnPause.setEnabled(false);
                                    btnResume.setEnabled(true);
                                });
                            } else {
                                // 视频在浮动窗口中正在播放，继续播放
                                runOnUiThread(() -> {
                                    btnPause.setEnabled(true);
                                    btnResume.setEnabled(false);
                                });
                            }
                        }
                        
                        // 显示SurfaceView
                        runOnUiThread(() -> {
                            surfaceView.setVisibility(View.VISIBLE);
                            btnFloating.setText("进入小窗");
                        });
                    }
                    
                    // 清除Intent中的标志，避免重复处理
                    getIntent().removeExtra("from_floating_window");
                    getIntent().removeExtra("should_restore_playback");
                    
                }, 500); // 增加延迟时间确保完全加载
            }
        }
    }
} 