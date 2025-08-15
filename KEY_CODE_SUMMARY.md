# 浮动视频窗口关键代码汇总

## 1. FFmpegPlayer.java 关键修改

### 无缝Surface切换实现
```java
public class FFmpegPlayer {
    private Surface currentSurface = null;
    
    public void setSurface(Surface surface) {
        Log.d("FFmpegPlayer", "设置Surface: " + (surface != null ? "有效" : "null"));
        this.currentSurface = surface;
        nativeSetSurface(nativeHandle, surface);
    }
    
    /**
     * 无缝切换Surface，不中断播放 - 核心方法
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
    
    public Surface getCurrentSurface() {
        return currentSurface;
    }
}
```

## 2. VideoPlayerManager.java 核心实现

### 类声明和初始化
```java
public class VideoPlayerManager implements FloatingVideoService.FloatingVideoCallback {
    private static final String TAG = "VideoPlayerManager";
    
    private Context context;
    private FFmpegPlayer ffmpegPlayer;
    private Handler mainHandler;
    
    // 状态管理
    private boolean isPlaying = false;
    private boolean isPaused = false;
    private boolean isFloatingMode = false;
    private String currentUrl = "";
    
    // Surface管理
    private Surface mainSurface;
    private Surface floatingSurface;
    
    public VideoPlayerManager(Context context) {
        this.context = context;
        this.ffmpegPlayer = new FFmpegPlayer(context);
        this.mainHandler = new Handler(Looper.getMainLooper());
        FloatingVideoService.setCallback(this);
    }
}
```

### 进入浮动模式
```java
public void enterFloatingMode() {
    if (!isPlaying) {
        if (callback != null) {
            callback.onError("请先开始播放视频");
        }
        return;
    }
    
    if (isFloatingMode) {
        Log.w(TAG, "已在浮动窗口模式");
        return;
    }
    
    // 启动浮动窗口服务
    Intent intent = new Intent(context, FloatingVideoService.class);
    intent.setAction(FloatingVideoService.ACTION_START_FLOATING);
    context.startService(intent);
    
    Log.d(TAG, "启动浮动窗口模式");
}
```

### 退出浮动模式 - 核心方法
```java
public void exitFloatingMode() {
    if (!isFloatingMode) {
        Log.w(TAG, "不在浮动窗口模式");
        return;
    }
    
    Log.d(TAG, "主动退出浮动窗口模式");
    
    // 在退出前先切换Surface回主窗口
    if (ffmpegPlayer != null && isPlaying && mainSurface != null) {
        Log.d(TAG, "切换Surface回主窗口");
        ffmpegPlayer.switchSurfaceSeamlessly(mainSurface);
    }
    
    // 更新状态
    isFloatingMode = false;
    floatingSurface = null;
    
    // 显示主窗口SurfaceView
    if (callback != null) {
        callback.showMainSurfaceView();
        callback.onFloatingModeChanged(false);
    }
    
    // 停止浮动窗口服务
    Intent intent = new Intent(context, FloatingVideoService.class);
    intent.setAction(FloatingVideoService.ACTION_STOP_FLOATING);
    context.startService(intent);
    
    Log.d(TAG, "已退出浮动窗口模式");
}
```

### Surface回调处理 - 核心逻辑
```java
@Override
public void onSurfaceCreated(SurfaceHolder holder) {
    Log.d(TAG, "浮动窗口Surface创建");
    floatingSurface = holder.getSurface();
    
    // 延迟确保Surface完全准备好
    mainHandler.postDelayed(() -> {
        // 无缝切换Surface，不中断播放
        if (ffmpegPlayer != null && isPlaying && floatingSurface != null) {
            Log.d(TAG, "无缝切换到浮动窗口Surface");
            ffmpegPlayer.switchSurfaceSeamlessly(floatingSurface);
        }
    }, 50); // 50ms延迟确保Surface准备完成
    
    isFloatingMode = true;
    
    // 隐藏主窗口SurfaceView
    if (callback != null) {
        callback.hideMainSurfaceView();
        callback.onFloatingModeChanged(true);
    }
    
    Log.d(TAG, "浮动窗口Surface创建完成，准备切换到浮动模式");
}

@Override
public void onSurfaceDestroyed(SurfaceHolder holder) {
    Log.d(TAG, "浮动窗口Surface销毁");
    
    // 无缝切换回主窗口Surface
    if (ffmpegPlayer != null && isPlaying && mainSurface != null) {
        Log.d(TAG, "无缝切换回主窗口Surface");
        ffmpegPlayer.switchSurfaceSeamlessly(mainSurface);
    }
    
    floatingSurface = null;
    isFloatingMode = false;
    
    // 显示主窗口SurfaceView
    if (callback != null) {
        callback.showMainSurfaceView();
        callback.onFloatingModeChanged(false);
    }
    
    Log.d(TAG, "浮动窗口Surface销毁完成，无缝切换回主窗口模式");
}
```

### 浮动窗口控制回调
```java
@Override
public void onFullscreenClicked() {
    // 返回主窗口
    Log.d(TAG, "用户点击全屏按钮，退出浮动模式");
    exitFloatingMode();
    
    // 同时将主应用带到前台
    if (context instanceof MainActivity) {
        Intent intent = new Intent(context, MainActivity.class);
        intent.setFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT | Intent.FLAG_ACTIVITY_NEW_TASK);
        context.startActivity(intent);
    }
}
```

## 3. MainActivity.java 生命周期管理

### 自动进入浮动模式
```java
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
```

### 自动退出浮动模式 - 核心方法
```java
@Override
protected void onResume() {
    super.onResume();
    Log.d(TAG, "onResume - isFloatingMode: " + isFloatingMode);
    
    // 应用回到前台时，自动退出浮动模式恢复到主窗口
    if (isFloatingMode && isPlaying) {
        Log.d(TAG, "应用回到前台，自动退出浮动模式");
        // 延迟确保界面完全加载
        new android.os.Handler().postDelayed(() -> {
            if (playerManager != null) {
                playerManager.exitFloatingMode();
            }
        }, 300);
    }
}
```

### 按钮控制逻辑
```java
private void setupButtonListeners() {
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
```

### VideoPlayerCallback实现
```java
@Override
public void onFloatingModeChanged(boolean isFloating) {
    this.isFloatingMode = isFloating;
    runOnUiThread(() -> {
        btnFloating.setText(isFloating ? "退出小窗" : "小窗播放");
    });
    Log.d(TAG, "浮动模式变化: " + isFloating);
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
```

## 4. FloatingVideoService.java 浮动窗口实现

### 浮动窗口创建
```java
private void createFloatingWindow() {
    windowManager = (WindowManager) getSystemService(WINDOW_SERVICE);
    floatingView = LayoutInflater.from(this).inflate(R.layout.floating_video_window, null);
    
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
    
    // 添加到窗口管理器
    try {
        windowManager.addView(floatingView, params);
        Log.d(TAG, "浮动窗口创建成功");
    } catch (Exception e) {
        Log.e(TAG, "创建浮动窗口失败", e);
    }
}
```

### Surface回调设置
```java
// 设置SurfaceView回调
floatingSurfaceView.getHolder().addCallback(new SurfaceHolder.Callback() {
    @Override
    public void surfaceCreated(SurfaceHolder holder) {
        Log.d(TAG, "浮动窗口Surface创建");
        // 延迟确保Surface完全准备好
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
```

### 拖拽和触摸处理
```java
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
```

## 5. 权限管理

### 权限检查和申请
```java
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
```

## 核心流程总结

### 进入浮动模式流程
1. 用户按Home键 → MainActivity.onPause()
2. 检测播放状态 → 调用playerManager.enterFloatingMode()
3. 启动FloatingVideoService → 创建浮动窗口
4. Surface创建 → onSurfaceCreated回调
5. 延迟50ms → 无缝切换Surface
6. 隐藏主窗口SurfaceView → 完成切换

### 退出浮动模式流程
1. 用户打开应用 → MainActivity.onResume()
2. 检测浮动状态 → 调用playerManager.exitFloatingMode()
3. 无缝切换Surface回主窗口 → 更新状态
4. 显示主窗口SurfaceView → 停止FloatingVideoService
5. 浮动窗口销毁 → 完成退出

### 关键技术点
- **无缝切换**：直接调用nativeSetSurface，不暂停播放
- **Surface管理**：跟踪当前Surface，避免重复设置
- **预热机制**：50ms延迟确保Surface准备完成
- **自动化**：生命周期自动管理，无需手动操作
- **状态同步**：实时更新UI状态，保持一致性
