# 构建和运行指南

## 快速开始

### 1. 编译项目
```bash
cd AndroidPlayer
./gradlew assembleDebug
```

### 2. 安装到设备
```bash
./gradlew installDebug
```

### 3. 运行应用
```bash
adb shell am start -n com.example.androidplayer_ffmprg/.MainActivity
```

## 使用步骤

### 第一次使用
1. 打开应用
2. 在输入框中输入直播地址（如：rtmp://xxx 或 http://xxx.flv）
3. 点击"直播"按钮开始播放
4. 按Home键，应用会自动进入PiP模式

### PiP功能测试
1. **自动进入PiP**：播放视频时按Home键
2. **手动进入PiP**：点击"小窗"按钮
3. **PiP控制**：在PiP窗口中使用播放/暂停/全屏/关闭按钮
4. **退出PiP**：点击全屏按钮或直接打开应用

## 支持的视频格式

- RTMP流：`rtmp://example.com/live/stream`
- HTTP-FLV：`http://example.com/live/stream.flv`
- HLS：`http://example.com/live/playlist.m3u8`
- 本地文件：点击"点播"按钮播放内置测试视频

## 系统要求

- Android 8.0 (API 26) 或更高版本
- 支持画中画功能的设备
- 网络连接（用于网络流播放）

## 调试

### 查看日志
```bash
adb logcat | grep -E "(PiPPlayer|MainActivity)"
```

### 关键日志标识
- `PiP player starting to play`: 开始播放
- `进入PiP模式`: 成功进入画中画
- `退出PiP模式`: 退出画中画
- `处理PiP控制动作`: PiP控制按钮点击

## 常见问题

1. **PiP按钮不显示**：检查设备是否支持Android 8.0+
2. **无法进入PiP**：确保视频正在播放
3. **PiP控制无响应**：检查图标资源文件是否存在
4. **播放失败**：检查网络连接和视频地址

## 项目结构

```
app/src/main/java/com/example/androidplayer_ffmprg/
├── MainActivity.java          # 主Activity，PiP集成
├── PiPPlayer.java            # PiP播放器，继承FFmpegPlayer
├── FFmpegPlayer.java         # 基础FFmpeg播放器
└── OsdOverlayView.java       # OSD叠加层

app/src/main/res/
├── layout/activity_main.xml  # 主界面布局
├── drawable/ic_pip_*.xml     # PiP控制图标
└── values/pip_styles.xml     # PiP相关样式
```
