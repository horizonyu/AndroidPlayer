package com.example.androidplayer_ffmprg;

import android.app.Service;
import android.content.Intent;
import android.graphics.PixelFormat;
import android.os.Build;
import android.os.IBinder;
import android.util.Log;
import android.view.Gravity;
import android.view.LayoutInflater;
import android.view.MotionEvent;
import android.view.SurfaceHolder;
import android.view.SurfaceView;
import android.view.View;
import android.view.WindowManager;
import android.widget.ImageButton;
import android.widget.LinearLayout;

/**
 * 浮动视频窗口服务
 * 用于在系统级别显示视频画面的小窗
 */
public class FloatingVideoService extends Service {
    private static final String TAG = "FloatingVideoService-yzh";
    
    public static final String ACTION_START_FLOATING = "action_start_floating";
    public static final String ACTION_STOP_FLOATING = "action_stop_floating";
    public static final String ACTION_TOGGLE_CONTROLS = "action_toggle_controls";
    
    private WindowManager windowManager;
    private View floatingView;
    private SurfaceView floatingSurfaceView;
    private LinearLayout controlsLayout;
    private ImageButton btnPlayPause, btnFullscreen, btnClose;
    
    private WindowManager.LayoutParams params;
    private boolean isControlsVisible = false;
    private boolean isPlaying = false;
    private boolean isPaused = false;
    
    // 回调接口
    public interface FloatingVideoCallback {
        void onPlayPauseClicked();
        void onFullscreenClicked();
        void onCloseClicked();
        void onSurfaceCreated(SurfaceHolder holder);
        void onSurfaceDestroyed(SurfaceHolder holder);
    }
    
    private static FloatingVideoCallback callback;
    
    public static void setCallback(FloatingVideoCallback cb) {
        callback = cb;
    }
    
    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }
    
    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent != null) {
            String action = intent.getAction();
            if (ACTION_START_FLOATING.equals(action)) {
                createFloatingWindow();
            } else if (ACTION_STOP_FLOATING.equals(action)) {
                stopFloatingWindow();
            } else if (ACTION_TOGGLE_CONTROLS.equals(action)) {
                toggleControls();
            }
        }
        return START_STICKY;
    }
    
    private void createFloatingWindow() {
        if (floatingView != null) {
            Log.w(TAG, "浮动窗口已存在");
            return;
        }
        
        windowManager = (WindowManager) getSystemService(WINDOW_SERVICE);
        
        // 创建浮动窗口布局
        floatingView = LayoutInflater.from(this).inflate(R.layout.floating_video_window, null);
        
        // 获取控件引用
        floatingSurfaceView = floatingView.findViewById(R.id.floating_surface_view);
        controlsLayout = floatingView.findViewById(R.id.controls_layout);
        btnPlayPause = floatingView.findViewById(R.id.btn_play_pause);
        btnFullscreen = floatingView.findViewById(R.id.btn_fullscreen);
        btnClose = floatingView.findViewById(R.id.btn_close);
        
        // 设置SurfaceView回调
        floatingSurfaceView.getHolder().addCallback(new SurfaceHolder.Callback() {
            @Override
            public void surfaceCreated(SurfaceHolder holder) {
                Log.d(TAG, "浮动窗口Surface创建");
                // 延迟一下确保Surface完全准备好
                floatingSurfaceView.post(() -> {
                    if (callback != null) {
                        callback.onSurfaceCreated(holder);
                    }
                });
            }
            
            @Override
            public void surfaceChanged(SurfaceHolder holder, int format, int width, int height) {
                Log.d(TAG, "浮动窗口Surface变化: " + width + "x" + height);
                // Surface大小变化后通知回调
                floatingSurfaceView.post(() -> {
                    if (callback != null) {
                        callback.onSurfaceCreated(holder);
                    }
                });
            }
            
            @Override
            public void surfaceDestroyed(SurfaceHolder holder) {
                Log.d(TAG, "浮动窗口Surface销毁");
                if (callback != null) {
                    callback.onSurfaceDestroyed(holder);
                }
            }
        });
        
        // 设置控制按钮点击事件
        btnPlayPause.setOnClickListener(v -> {
            if (callback != null) {
                callback.onPlayPauseClicked();
            }
            isPaused = !isPaused;
            updatePlayPauseButton();
        });
        
        btnFullscreen.setOnClickListener(v -> {
            // 提供视觉反馈
            btnFullscreen.setEnabled(false);
            btnFullscreen.postDelayed(() -> btnFullscreen.setEnabled(true), 2000);
            
            if (callback != null) {
                callback.onFullscreenClicked();
            }
        });
        
        btnClose.setOnClickListener(v -> {
            if (callback != null) {
                callback.onCloseClicked();
            }
            stopFloatingWindow();
        });
        
        // 设置窗口参数
        int layoutFlag;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            layoutFlag = WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY;
        } else {
            layoutFlag = WindowManager.LayoutParams.TYPE_PHONE;
        }
        
        params = new WindowManager.LayoutParams(
            dp2px(300), // 宽度
            dp2px(200), // 高度
            layoutFlag,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        );
        
        params.gravity = Gravity.TOP | Gravity.START;
        params.x = dp2px(20);
        params.y = dp2px(100);
        
        // 添加触摸事件处理拖拽
        setupTouchListener();
        
        // 添加到窗口管理器
        try {
            windowManager.addView(floatingView, params);
            Log.d(TAG, "浮动窗口创建成功");
            
            // 初始隐藏控制按钮
            controlsLayout.setVisibility(View.GONE);
            isControlsVisible = false;
            
        } catch (Exception e) {
            Log.e(TAG, "创建浮动窗口失败", e);
        }
    }
    
    private void setupTouchListener() {
        floatingView.setOnTouchListener(new View.OnTouchListener() {
            private int initialX, initialY;
            private float initialTouchX, initialTouchY;
            private long touchStartTime;
            
            @Override
            public boolean onTouch(View v, MotionEvent event) {
                switch (event.getAction()) {
                    case MotionEvent.ACTION_DOWN:
                        initialX = params.x;
                        initialY = params.y;
                        initialTouchX = event.getRawX();
                        initialTouchY = event.getRawY();
                        touchStartTime = System.currentTimeMillis();
                        return true;
                        
                    case MotionEvent.ACTION_MOVE:
                        params.x = initialX + (int) (event.getRawX() - initialTouchX);
                        params.y = initialY + (int) (event.getRawY() - initialTouchY);
                        windowManager.updateViewLayout(floatingView, params);
                        return true;
                        
                    case MotionEvent.ACTION_UP:
                        // 判断是点击还是拖拽
                        long touchDuration = System.currentTimeMillis() - touchStartTime;
                        float moveDistance = Math.abs(event.getRawX() - initialTouchX) + 
                                           Math.abs(event.getRawY() - initialTouchY);
                        
                        if (touchDuration < 300 && moveDistance < dp2px(10)) {
                            // 短时间小距离移动认为是点击
                            toggleControls();
                        }
                        return true;
                }
                return false;
            }
        });
    }
    
    private void toggleControls() {
        if (controlsLayout != null) {
            isControlsVisible = !isControlsVisible;
            controlsLayout.setVisibility(isControlsVisible ? View.VISIBLE : View.GONE);
            Log.d(TAG, "切换控制按钮显示: " + isControlsVisible);
        }
    }
    
    private void updatePlayPauseButton() {
        if (btnPlayPause != null) {
            btnPlayPause.setImageResource(isPaused ? 
                android.R.drawable.ic_media_play : android.R.drawable.ic_media_pause);
        }
    }
    
    public void updatePlayingState(boolean playing, boolean paused) {
        this.isPlaying = playing;
        this.isPaused = paused;
        updatePlayPauseButton();
    }
    
    private void stopFloatingWindow() {
        if (floatingView != null && windowManager != null) {
            try {
                windowManager.removeView(floatingView);
                Log.d(TAG, "浮动窗口已移除");
            } catch (Exception e) {
                Log.e(TAG, "移除浮动窗口失败", e);
            }
            floatingView = null;
        }
        stopSelf();
    }
    
    @Override
    public void onDestroy() {
        super.onDestroy();
        stopFloatingWindow();
        Log.d(TAG, "FloatingVideoService销毁");
    }
    
    /**
     * 获取浮动窗口的SurfaceView
     */
    public SurfaceView getFloatingSurfaceView() {
        return floatingSurfaceView;
    }
    
    /**
     * 检查浮动窗口是否正在显示
     */
    public boolean isFloatingWindowShowing() {
        return floatingView != null;
    }
    
    private int dp2px(int dp) {
        float density = getResources().getDisplayMetrics().density;
        return (int) (dp * density + 0.5f);
    }
}
