# 快速调试：只有声音没有画面问题

## 🚀 现在测试方案

我已经修复了几个关键问题并添加了详细的调试日志：

### 修复内容
1. **修复了render_frame函数** - 添加了详细的日志和错误检查
2. **简化了nativeSetSurface** - 移除了复杂的延迟释放逻辑
3. **添加了关键状态日志** - 视频线程和Surface切换的详细日志

### 立即运行应用并查看日志

```bash
# 过滤关键日志
adb logcat | grep -E "(FFmpegPlayerJNI|VideoPlayerManager|render_frame|No valid window)" --line-buffered
```

## 📋 预期的日志输出

### 正常情况应该看到：
```
I/FFmpegPlayerJNI: Video thread started with window: [有效地址]
I/FFmpegPlayerJNI: About to render frame with window: [地址]
I/FFmpegPlayerJNI: render_frame: window=[地址], size=1920x1080
I/FFmpegPlayerJNI: Buffer locked: bits=[地址], stride=1920, width=1920, height=1080
I/FFmpegPlayerJNI: Frame rendered successfully
```

### 问题情况会看到：
```
I/FFmpegPlayerJNI: Video thread started with window: (nil)
W/FFmpegPlayerJNI: No valid window for rendering, skipping frame. current_window = (nil)
```

或者：
```
E/FFmpegPlayerJNI: ANativeWindow_setBuffersGeometry failed: [错误码]
E/FFmpegPlayerJNI: ANativeWindow_lock failed: [错误码]
```

## 🔧 基于日志的修复方案

### 如果看到 "Video thread started with window: (nil)"
**问题**：Surface设置时序错误
**解决**：检查Java层的Surface设置逻辑

### 如果看到 "No valid window for rendering"
**问题**：current_window为空
**解决**：检查Surface切换逻辑

### 如果看到 "ANativeWindow_setBuffersGeometry failed"
**问题**：ANativeWindow无效
**解决**：检查Surface的有效性

### 如果看到 "ANativeWindow_lock failed"
**问题**：Surface访问权限或状态问题
**解决**：检查Surface生命周期

## 🎯 快速测试步骤

1. **启动应用**
2. **点击播放按钮**
3. **立即查看日志**
4. **根据日志确定问题所在**
5. **应用对应的修复方案**

## 💡 常见问题和快速修复

### 问题1：Surface设置时序
如果日志显示window为null，在Java层的play()方法中添加：
```java
// 强制等待Surface就绪
if (mainSurface == null) {
    Log.w(TAG, "Surface not ready, waiting...");
    return;
}
```

### 问题2：ANativeWindow创建失败
在nativeSetSurface中检查：
```cpp
if (!new_window) {
    LOGE("ANativeWindow_fromSurface returned null");
    return;
}
```

### 问题3：视频线程状态异常
重置video_size_set标志：
```cpp
video_size_set = false;  // 在nativePlay开始时重置
```

现在请运行应用并告诉我看到了什么日志！
