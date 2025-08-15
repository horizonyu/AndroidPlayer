# 再次出现只有声音没有画面问题的调试方案

## 🔍 问题分析

### 可能的原因
1. **render_frame 函数被过度简化**：移除了错误检查可能导致渲染失败但没有日志
2. **Surface切换逻辑复杂化**：延迟释放等逻辑可能干扰了正常的Surface设置
3. **视频线程同步问题**：过度的同步机制可能阻止了渲染

### 需要检查的关键点
1. `current_window` 是否为 `nullptr`
2. `render_frame` 是否被调用
3. `ANativeWindow_setBuffersGeometry` 和 `ANativeWindow_lock` 是否成功
4. Surface设置的时序是否正确

## 🔧 调试方案

### 1. 增加详细日志到 render_frame
```cpp
void render_frame(ANativeWindow *window, AVFrame *frame, int width, int height) {
    LOGI("render_frame called: window=%p, frame=%p, size=%dx%d", window, frame, width, height);
    
    if (!window || !frame) {
        LOGE("render_frame: invalid parameters");
        return;
    }
    
    int setGeometryResult = ANativeWindow_setBuffersGeometry(window, width, height, WINDOW_FORMAT_RGBA_8888);
    LOGI("ANativeWindow_setBuffersGeometry result: %d", setGeometryResult);
    if (setGeometryResult != 0) {
        LOGE("Failed to set buffer geometry");
        return;
    }
    
    ANativeWindow_Buffer buffer;
    int lockResult = ANativeWindow_lock(window, &buffer, nullptr);
    LOGI("ANativeWindow_lock result: %d", lockResult);
    
    if (lockResult == 0) {
        LOGI("Buffer info: bits=%p, stride=%d, width=%d, height=%d", 
             buffer.bits, buffer.stride, buffer.width, buffer.height);
             
        uint8_t *dst = (uint8_t *)buffer.bits;
        int dstStride = buffer.stride * 4;
        for (int h = 0; h < height; h++) {
            memcpy(dst + h * dstStride, frame->data[0] + h * frame->linesize[0], dstStride);
        }
        ANativeWindow_unlockAndPost(window);
        LOGI("Frame rendered successfully");
    } else {
        LOGE("Failed to lock ANativeWindow");
    }
}
```

### 2. 增加视频线程状态日志
```cpp
// 在视频线程开始时
LOGI("Video thread started: current_window=%p", current_window);

// 在Surface切换检查时
if (ctx->surface_changed.load()) {
    LOGI("Surface change detected: pending=%p, current=%p", ctx->pending_window, current_window);
}

// 在渲染前
LOGI("About to render: current_window=%p", current_window);
if (current_window) {
    render_frame(current_window, rgba_frame, width, height);
} else {
    LOGW("No valid window for rendering, skipping frame");
}
```

### 3. 检查Java层Surface设置
```java
public void setMainSurface(Surface surface) {
    Log.d(TAG, "setMainSurface called: " + (surface != null ? "valid" : "null"));
    Log.d(TAG, "Current state: isFloatingMode=" + isFloatingMode + ", isPlaying=" + isPlaying);
    
    this.mainSurface = surface;
    
    if (!isFloatingMode && ffmpegPlayer != null && surface != null) {
        Log.d(TAG, "Setting surface to FFmpegPlayer");
        ffmpegPlayer.setSurface(surface);
        Log.d(TAG, "Surface set successfully");
    }
}
```

## 🎯 预期的调试日志

### 正常情况应该看到：
```
I/FFmpegPlayerJNI: Video thread started: current_window=[有效地址]
I/FFmpegPlayerJNI: render_frame called: window=[地址], frame=[地址], size=1920x1080
I/FFmpegPlayerJNI: ANativeWindow_setBuffersGeometry result: 0
I/FFmpegPlayerJNI: ANativeWindow_lock result: 0
I/FFmpegPlayerJNI: Buffer info: bits=[地址], stride=1920, width=1920, height=1080
I/FFmpegPlayerJNI: Frame rendered successfully
```

### 问题情况可能看到：
```
W/FFmpegPlayerJNI: No valid window for rendering, skipping frame
```
或者
```
I/FFmpegPlayerJNI: Video thread started: current_window=(nil)
```
或者
```
E/FFmpegPlayerJNI: Failed to set buffer geometry
E/FFmpegPlayerJNI: Failed to lock ANativeWindow
```

## 🔄 快速修复尝试

### 尝试1：恢复基本的render_frame
```cpp
void render_frame(ANativeWindow *window, AVFrame *frame, int width, int height) {
    if (!window || !frame) return;
    
    if (ANativeWindow_setBuffersGeometry(window, width, height, WINDOW_FORMAT_RGBA_8888) != 0) {
        return;
    }
    
    ANativeWindow_Buffer buffer;
    if (ANativeWindow_lock(window, &buffer, nullptr) == 0) {
        uint8_t *dst = (uint8_t *)buffer.bits;
        int dstStride = buffer.stride * 4;
        for (int h = 0; h < height; h++) {
            memcpy(dst + h * dstStride, frame->data[0] + h * frame->linesize[0], dstStride);
        }
        ANativeWindow_unlockAndPost(window);
    }
}
```

### 尝试2：简化nativeSetSurface
```cpp
JNIEXPORT void JNICALL
Java_com_example_androidplayer_1ffmprg_FFmpegPlayer_nativeSetSurface(JNIEnv *env, jobject thiz, jlong handle, jobject surface) {
    LOGI("nativeSetSurface: surface = %p", surface);
    PlayerContext *ctx = reinterpret_cast<PlayerContext*>(handle);
    if (!ctx) return;
    
    std::lock_guard<std::mutex> lock(ctx->surface_mutex);
    
    // 释放旧窗口
    if (ctx->native_window) {
        ANativeWindow_release(ctx->native_window);
        ctx->native_window = nullptr;
    }
    
    // 设置新窗口
    if (surface) {
        ctx->native_window = ANativeWindow_fromSurface(env, surface);
        LOGI("New native_window: %p", ctx->native_window);
    }
    
    // 更新pending_window和通知视频线程
    ctx->pending_window = ctx->native_window;
    ctx->surface_changed.store(true);
}
```

## 📋 调试步骤

1. **添加详细日志** - 确定问题出现在哪个环节
2. **检查Surface设置时序** - 确认Surface在播放前已正确设置
3. **验证ANativeWindow有效性** - 确认ANativeWindow创建成功
4. **检查视频线程状态** - 确认视频线程能访问到有效的window
5. **逐步简化代码** - 移除可能干扰的复杂逻辑

## 🎯 解决方案

根据调试结果，采用对应的修复方案：

- **如果current_window为null** → 检查Surface设置时序
- **如果render_frame未被调用** → 检查视频线程逻辑
- **如果ANativeWindow操作失败** → 检查Surface有效性
- **如果渲染逻辑有问题** → 恢复基本的渲染代码

通过系统性的调试，我们能够快速定位并解决只有声音没有画面的问题。
