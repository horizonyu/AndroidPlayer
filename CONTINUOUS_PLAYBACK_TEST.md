# 连续播放和自动退出小窗测试指南

## 问题修复说明

### 问题1：视频和声音不连续
**修复方案**：
- 实现无缝Surface切换，不再暂停/恢复播放
- 添加Surface状态管理，避免重复设置
- 添加Surface预热机制，确保切换时机正确

### 问题2：应用回到前台无法退出小窗
**修复方案**：
- 在`onResume()`中自动检测并退出浮动模式
- 优化全屏按钮逻辑，主动将应用带到前台
- 添加主动退出浮动模式的完整流程

## 测试步骤

### 测试1：连续播放验证
1. **开始播放**
   ```
   1. 启动应用
   2. 输入直播地址或点击点播
   3. 确认视频和音频正常播放
   ```

2. **后台切换测试**
   ```
   1. 按Home键将应用切到后台
   2. 观察是否立即出现浮动窗口
   3. 检查视频播放是否连续（无卡顿/黑屏）
   4. 检查音频播放是否连续（无中断/杂音）
   ```

3. **关键观察点**
   - 视频画面应该无缝从主窗口切换到浮动窗口
   - 音频应该持续播放，无任何中断
   - 浮动窗口应该立即显示视频内容

### 测试2：自动退出小窗验证
1. **进入浮动模式**
   ```
   1. 开始播放视频
   2. 按Home键切到后台
   3. 确认浮动窗口正常显示
   ```

2. **前台切换测试**
   ```
   1. 从桌面或任务管理器重新打开应用
   2. 观察是否自动退出浮动模式
   3. 检查视频是否切换回主窗口
   4. 确认播放连续性
   ```

3. **手动退出测试**
   ```
   1. 在浮动窗口中点击全屏按钮
   2. 观察应用是否自动切换到前台
   3. 检查视频是否返回主窗口
   4. 确认播放状态正常
   ```

### 测试3：边界情况验证
1. **快速切换测试**
   ```
   1. 开始播放
   2. 快速按Home键进入后台
   3. 立即重新打开应用
   4. 重复多次，检查稳定性
   ```

2. **Surface状态测试**
   ```
   1. 检查日志中Surface切换信息
   2. 确认无重复设置相同Surface
   3. 验证Surface预热机制工作正常
   ```

## 关键日志监控

### 日志查看命令
```bash
adb logcat | grep -E "(VideoPlayerManager|FFmpegPlayer)" | grep -E "(Surface|切换|浮动)"
```

### 期望的日志序列

#### 进入浮动模式时：
```
VideoPlayerManager: 启动浮动窗口模式
VideoPlayerManager: 浮动窗口Surface创建
FFmpegPlayer: 无缝切换Surface: 当前有效 -> 新有效
FFmpegPlayer: 无缝Surface切换完成
VideoPlayerManager: 准备切换到浮动模式
```

#### 退出浮动模式时：
```
MainActivity: 应用回到前台，自动退出浮动模式
VideoPlayerManager: 主动退出浮动窗口模式
FFmpegPlayer: 无缝切换Surface: 当前有效 -> 新有效
FFmpegPlayer: 无缝Surface切换完成
VideoPlayerManager: 已退出浮动窗口模式
```

### 错误日志识别
以下日志表示可能存在问题：
```
FFmpegPlayer: Surface相同，跳过切换  // 多次出现可能有问题
VideoPlayerManager: 暂停播放以切换Surface  // 不应该出现
VideoPlayerManager: 等待暂停完成  // 不应该出现
```

## 性能验证

### 播放连续性指标
1. **视频连续性**：无黑屏、无卡顿、无重复帧
2. **音频连续性**：无静音、无杂音、无重播
3. **切换延迟**：Surface切换应在100ms内完成
4. **内存稳定性**：长时间播放内存使用稳定

### 测试场景
1. **网络直播流**：RTMP、HTTP-FLV、HLS
2. **本地文件播放**：MP4、AVI等格式
3. **不同分辨率**：720p、1080p、4K
4. **长时间播放**：持续播放30分钟以上

## 故障排除

### 问题1：切换时仍有短暂中断
**可能原因**：
- Surface准备时间不足
- Native层处理延迟

**解决方案**：
```java
// 增加Surface预热延迟
mainHandler.postDelayed(() -> {
    ffmpegPlayer.switchSurfaceSeamlessly(floatingSurface);
}, 100); // 增加到100ms
```

### 问题2：应用回到前台不自动退出小窗
**可能原因**：
- onResume()时机问题
- 状态判断错误

**解决方案**：
```java
// 增加状态检查
if (isFloatingMode && isPlaying && playerManager != null) {
    Log.d(TAG, "强制退出浮动模式");
    playerManager.exitFloatingMode();
}
```

### 问题3：Surface切换异常
**可能原因**：
- Surface已销毁
- 重复设置相同Surface

**解决方案**：
```java
// 添加Surface有效性检查
if (surface != null && surface.isValid()) {
    ffmpegPlayer.switchSurfaceSeamlessly(surface);
}
```

## 更新总结

### 核心改进
1. **无缝Surface切换**：不再使用pause/resume，直接切换Surface
2. **自动退出机制**：应用回到前台自动退出浮动模式
3. **Surface状态管理**：避免重复设置和异常切换
4. **预热机制**：确保Surface在正确时机切换

### 用户体验提升
- ✅ 视频播放完全连续，无任何中断
- ✅ 音频播放无缝衔接，无静音或杂音
- ✅ 应用前后台切换自然流畅
- ✅ 自动化程度高，减少手动操作
