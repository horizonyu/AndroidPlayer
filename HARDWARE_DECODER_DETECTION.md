# 硬件解码器检测与兼容性

## 问题背景

不同Android设备的硬件解码器名称可能不同，直接使用固定的解码器名称（如 `h264_mediacodec`）可能导致在某些设备上无法找到硬件解码器。

## 解决方案

### 1. 动态解码器检测

我们实现了动态检测机制，支持多种硬件解码器名称：

```cpp
const char* HARDWARE_DECODER_NAMES[] = {
    "h264_mediacodec",      // 标准MediaCodec H.264解码器
    "h264_mediacodec_android", // 某些Android设备的MediaCodec解码器
    "h264_videotoolbox",    // iOS VideoToolbox (如果支持)
    "h264_qsv",            // Intel Quick Sync Video
    "h264_vdpau",          // NVIDIA VDPAU
    "h264_vaapi",          // Intel VAAPI
    nullptr
};
```

### 2. 检测函数

```cpp
const char* find_available_hardware_decoder() {
    LOGI("Searching for available hardware decoders...");
    
    for (int i = 0; HARDWARE_DECODER_NAMES[i] != nullptr; i++) {
        const char* decoder_name = HARDWARE_DECODER_NAMES[i];
        AVCodec* codec = avcodec_find_decoder_by_name(decoder_name);
        if (codec) {
            LOGI("Found available hardware decoder: %s", decoder_name);
            return decoder_name;
        } else {
            LOGI("Hardware decoder not available: %s", decoder_name);
        }
    }
    
    LOGI("No hardware decoder found, will use software decoder");
    return nullptr;
}
```

### 3. 调试功能

添加了调试功能来列出所有可用的解码器：

```cpp
void list_available_decoders() {
    LOGI("=== Available Decoders ===");
    
    void* opaque = nullptr;
    const AVCodec* codec = nullptr;
    while ((codec = av_codec_iterate(&opaque))) {
        if (av_codec_is_decoder(codec)) {
            LOGI("Decoder: %s (%s)", codec->name, codec->long_name);
        }
    }
    
    LOGI("=== Hardware Decoders ===");
    for (int i = 0; HARDWARE_DECODER_NAMES[i] != nullptr; i++) {
        const char* decoder_name = HARDWARE_DECODER_NAMES[i];
        AVCodec* hw_codec = avcodec_find_decoder_by_name(decoder_name);
        if (hw_codec) {
            LOGI("✓ Available: %s", decoder_name);
        } else {
            LOGI("✗ Not available: %s", decoder_name);
        }
    }
    LOGI("=========================");
}
```

## 常见硬件解码器名称

### Android设备

1. **MediaCodec解码器**
   - `h264_mediacodec` - 标准MediaCodec H.264解码器
   - `h264_mediacodec_android` - 某些Android设备的变体

2. **其他可能的名称**
   - `h264_omx` - OpenMAX解码器
   - `h264_mmal` - Broadcom MMAL解码器

### 不同厂商设备

1. **高通设备**
   - 通常支持 `h264_mediacodec`
   - 某些设备可能使用 `h264_qcom`

2. **三星设备**
   - 通常支持 `h264_mediacodec`
   - 某些设备可能使用 `h264_exynos`

3. **华为设备**
   - 通常支持 `h264_mediacodec`
   - 某些设备可能使用 `h264_hi`

4. **小米设备**
   - 通常支持 `h264_mediacodec`

## 使用方法

### 1. 查看可用解码器

在应用启动时，日志会显示所有可用的解码器：

```
I/FFmpegPlayerJNI: === Available Decoders ===
I/FFmpegPlayerJNI: Decoder: h264 (H.264 / AVC / MPEG-4 AVC / MPEG-4 part 10)
I/FFmpegPlayerJNI: Decoder: h264_mediacodec (H.264 / AVC / MPEG-4 AVC / MPEG-4 part 10 (Android MediaCodec))
I/FFmpegPlayerJNI: === Hardware Decoders ===
I/FFmpegPlayerJNI: ✓ Available: h264_mediacodec
I/FFmpegPlayerJNI: ✗ Not available: h264_mediacodec_android
I/FFmpegPlayerJNI: ✗ Not available: h264_videotoolbox
I/FFmpegPlayerJNI: =========================
```

### 2. 通过UI查看

点击"解码器信息"按钮可以查看当前设备支持的硬件解码器列表。

### 3. 运行时检测

播放时会自动检测并使用可用的硬件解码器：

```
I/FFmpegPlayerJNI: Searching for available hardware decoders...
I/FFmpegPlayerJNI: Hardware decoder not available: h264_mediacodec_android
I/FFmpegPlayerJNI: Found available hardware decoder: h264_mediacodec
I/FFmpegPlayerJNI: Using hardware decoder: h264_mediacodec
```

## 故障排除

### 1. 没有找到硬件解码器

**可能原因：**
- FFmpeg库没有编译硬件解码器支持
- 设备不支持硬件解码
- 解码器名称不正确

**解决方案：**
- 检查FFmpeg编译配置
- 查看日志中的可用解码器列表
- 尝试添加更多解码器名称到列表中

### 2. 硬件解码器初始化失败

**可能原因：**
- 设备硬件解码器被其他应用占用
- 内存不足
- 硬件解码器版本不兼容

**解决方案：**
- 重启设备
- 检查内存使用情况
- 使用软件解码器作为备选

### 3. 添加新的解码器名称

如果发现设备支持其他名称的硬件解码器，可以添加到列表中：

```cpp
const char* HARDWARE_DECODER_NAMES[] = {
    "h264_mediacodec",
    "h264_mediacodec_android",
    "h264_omx",              // 新增
    "h264_qcom",             // 新增
    "h264_exynos",           // 新增
    "h264_hi",               // 新增
    nullptr
};
```

## 性能优化建议

### 1. 解码器优先级

可以根据性能测试结果调整解码器优先级：

```cpp
// 性能较好的解码器放在前面
const char* HARDWARE_DECODER_NAMES[] = {
    "h264_mediacodec",      // 性能最好
    "h264_omx",            // 性能次之
    "h264_mediacodec_android", // 性能一般
    nullptr
};
```

### 2. 设备特定优化

可以根据设备型号选择最优解码器：

```cpp
const char* get_device_specific_decoder() {
    // 根据设备型号返回最优解码器
    if (is_samsung_device()) {
        return "h264_exynos";
    } else if (is_qualcomm_device()) {
        return "h264_qcom";
    } else {
        return "h264_mediacodec";
    }
}
```

## 总结

通过动态检测机制，我们解决了不同设备硬件解码器名称不同的问题。系统会自动尝试多种解码器名称，找到可用的硬件解码器并使用，如果都不可用则自动降级到软件解码器，确保播放器的兼容性和稳定性。 