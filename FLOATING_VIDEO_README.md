# 浮动视频窗口功能说明

## 功能概述

本项目实现了真正的浮动视频窗口功能，只将视频画面显示在小窗中，而不是整个应用界面。主要特性：

- **独立视频窗口**：只显示SurfaceView视频画面，不包含其他UI控件
- **动态Surface切换**：支持视频画面在主窗口和浮动窗口之间无缝切换
- **后台自动小窗**：应用进入后台时自动切换到浮动窗口播放
- **完整播放控制**：浮动窗口中支持播放/暂停/全屏/关闭操作
- **拖拽移动**：支持拖拽浮动窗口到屏幕任意位置

## 技术架构

### 核心组件

1. **VideoPlayerManager** - 播放器管理器
   - 管理FFmpeg播放器实例
   - 处理主窗口和浮动窗口之间的Surface切换
   - 管理播放状态和生命周期

2. **FloatingVideoService** - 浮动窗口服务
   - 系统级悬浮窗口服务
   - 创建和管理浮动SurfaceView
   - 处理用户交互和控制按钮

3. **MainActivity** - 主界面
   - 提供主要的播放控制界面
   - 处理权限申请和生命周期
   - 与VideoPlayerManager交互

### Surface切换机制

```
主窗口播放 → 触发小窗 → 暂停播放 → 切换Surface → 恢复播放 → 浮动窗口播放
     ↑                                                            ↓
 恢复播放 ← 切换Surface ← 暂停播放 ← 退出小窗 ← 浮动窗口播放
```

## 使用流程

### 1. 权限申请
应用启动时会自动检查悬浮窗权限：
- Android 6.0+：需要SYSTEM_ALERT_WINDOW权限
- 如未授权，会引导用户到设置页面授权

### 2. 开始播放
1. 输入直播地址或点击点播
2. 视频在主窗口开始播放
3. "小窗播放"按钮变为可用状态

### 3. 进入浮动窗口
#### 自动进入（推荐）
- 按Home键或切换到其他应用
- 应用检测到进入后台，自动启动浮动窗口
- 视频画面切换到浮动窗口继续播放

#### 手动进入
- 点击"小窗播放"按钮
- 立即启动浮动窗口

### 4. 浮动窗口操作
- **拖拽移动**：按住窗口任意位置拖拽
- **显示控制**：单击窗口显示/隐藏控制按钮
- **播放控制**：播放/暂停按钮
- **返回主窗口**：全屏按钮
- **关闭播放**：关闭按钮

### 5. 退出浮动窗口
- 点击浮动窗口中的全屏按钮
- 或者在主应用中点击"退出小窗"按钮
- 视频画面切换回主窗口

## 关键技术实现

### Surface动态切换

```java
// 切换到浮动窗口Surface
private void switchToFloatingSurface() {
    new Thread(() -> {
        // 1. 暂停播放
        ffmpegPlayer.pause();
        
        // 2. 等待暂停完成
        Thread.sleep(200);
        
        // 3. 在主线程切换Surface
        mainHandler.post(() -> {
            ffmpegPlayer.setSurface(floatingSurface);
            
            // 4. 延迟恢复播放
            mainHandler.postDelayed(() -> {
                ffmpegPlayer.resume();
            }, 100);
        });
    }).start();
}
```

### 浮动窗口创建

```java
// 创建系统级浮动窗口
WindowManager.LayoutParams params = new WindowManager.LayoutParams(
    dp2px(300), // 宽度
    dp2px(200), // 高度
    WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY, // Android 8.0+
    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
    PixelFormat.TRANSLUCENT
);
```

### 生命周期管理

```java
@Override
protected void onPause() {
    super.onPause();
    // 应用进入后台时自动进入浮动窗口模式
    if (isPlaying && !isFloatingMode && hasOverlayPermission()) {
        playerManager.enterFloatingMode();
    }
}
```

## 调试和故障排除

### 常见问题

1. **浮动窗口无视频画面，只有音频**
   - 检查Surface切换时机是否正确
   - 确认浮动窗口SurfaceView创建完成
   - 查看日志确认Surface设置成功

2. **无法显示浮动窗口**
   - 检查SYSTEM_ALERT_WINDOW权限
   - 确认Android版本支持（6.0+）
   - 验证悬浮窗设置是否开启

3. **Surface切换时播放中断**
   - 确认暂停/恢复时机正确
   - 检查Surface切换是否在主线程
   - 增加适当的延迟时间

### 调试日志

启用详细日志查看：
```bash
adb logcat | grep -E "(VideoPlayerManager|FloatingVideoService|FFmpegPlayer)"
```

关键日志标识：
- `设置浮动窗口Surface`: Surface切换成功
- `浮动窗口Surface创建`: 浮动窗口准备完成
- `暂停播放以切换Surface`: 开始Surface切换流程
- `恢复播放`: Surface切换完成

## 性能优化

1. **内存管理**
   - 及时释放不用的Surface
   - 正确管理服务生命周期

2. **性能优化**
   - 异步处理Surface切换
   - 减少主线程阻塞

3. **用户体验**
   - 平滑的切换动画
   - 响应式的控制按钮

## 系统要求

- **最低版本**：Android 6.0 (API 23)
- **推荐版本**：Android 8.0 (API 26) 及以上
- **权限要求**：SYSTEM_ALERT_WINDOW
- **硬件要求**：支持硬件视频解码

## 扩展功能

### 可能的增强特性

1. **多窗口支持**：同时显示多个浮动视频窗口
2. **窗口大小调整**：支持拖拽调整窗口大小
3. **窗口贴边吸附**：自动吸附到屏幕边缘
4. **画质自适应**：根据窗口大小自动调整视频质量
5. **手势控制**：双击放大、滑动调节音量等

## 更新日志

- **v2.0.0**：完整浮动视频窗口实现
  - 独立视频画面显示
  - 动态Surface切换
  - 完整的播放控制
  - 自动后台小窗
  - 权限管理和错误处理
