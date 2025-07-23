# 设备特定解码器配置

## 检测结果

根据你的设备检测结果，设备支持以下H.264解码器：

1. **OMX.hisi.video.decoder.avc** - 华为海思硬件解码器
2. **c2.android.avc.decoder** - Android Codec2硬件解码器  
3. **OMX.google.h264.decoder** - Google软件解码器

## 问题分析

虽然设备支持硬件解码器，但FFmpeg库可能没有正确编译对这些解码器的支持。这通常是因为：

1. **FFmpeg编译配置问题**
   - 缺少 `--enable-omx` 编译选项
   - 缺少 `--enable-mediacodec` 编译选项
   - 缺少 `--enable-codec2` 编译选项

2. **库依赖问题**
   - 缺少OpenMAX库
   - 缺少MediaCodec库
   - 缺少Codec2库

## 解决方案

### 1. 重新编译FFmpeg库

#### 针对华为设备的编译配置

```bash
#!/bin/bash

FFMPEG_VERSION="5.1.2"
ANDROID_NDK="/path/to/your/android-ndk"
ANDROID_API=21

# 下载FFmpeg源码
wget https://ffmpeg.org/releases/ffmpeg-${FFMPEG_VERSION}.tar.bz2
tar -xf ffmpeg-${FFMPEG_VERSION}.tar.bz2
cd ffmpeg-${FFMPEG_VERSION}

# 针对华为设备的编译配置
./configure \
    --prefix=/tmp/ffmpeg \
    --enable-shared \
    --disable-static \
    --enable-gpl \
    --enable-version3 \
    --enable-nonfree \
    --enable-mediacodec \
    --enable-mediacodec-hw \
    --enable-omx \
    --enable-omx-runtime \
    --enable-codec2 \
    --enable-jni \
    --enable-ffmpeg \
    --enable-avcodec \
    --enable-avformat \
    --enable-avutil \
    --enable-swresample \
    --enable-swscale \
    --enable-avfilter \
    --enable-avdevice \
    --enable-postproc \
    --enable-small \
    --disable-debug \
    --disable-doc \
    --disable-ffplay \
    --disable-ffprobe \
    --disable-avdevice \
    --disable-symver \
    --cross-prefix=${ANDROID_NDK}/toolchains/llvm/prebuilt/linux-x86_64/bin/ \
    --target-os=android \
    --arch=arm64 \
    --cpu=armv8-a \
    --enable-cross-compile \
    --sysroot=${ANDROID_NDK}/toolchains/llvm/prebuilt/linux-x86_64/sysroot \
    --extra-cflags="-fPIC -DANDROID" \
    --extra-ldflags="-L${ANDROID_NDK}/toolchains/llvm/prebuilt/linux-x86_64/sysroot/usr/lib/aarch64-linux-android/${ANDROID_API}"

make -j$(nproc)
make install
```

### 2. 使用预编译的FFmpeg库

#### 推荐使用FFmpeg Kit

```gradle
dependencies {
    implementation 'com.arthenica:ffmpeg-kit-full:5.1'
}
```

FFmpeg Kit已经包含了大多数硬件解码器的支持。

### 3. 设备特定的解码器映射

根据检测到的解码器，可以创建映射关系：

```cpp
// 华为设备解码器映射
const char* HUAWEI_DECODER_MAP[] = {
    "OMX.hisi.video.decoder.avc",    // 设备解码器名称
    "h264_omx_hisi",                 // FFmpeg解码器名称
    "c2.android.avc.decoder",        // 设备解码器名称
    "h264_c2_android",               // FFmpeg解码器名称
    nullptr
};

// 查找对应的FFmpeg解码器
const char* find_ffmpeg_decoder_for_device(const char* device_decoder) {
    for (int i = 0; HUAWEI_DECODER_MAP[i] != nullptr; i += 2) {
        if (strcmp(HUAWEI_DECODER_MAP[i], device_decoder) == 0) {
            return HUAWEI_DECODER_MAP[i + 1];
        }
    }
    return nullptr;
}
```

### 4. 临时解决方案

如果无法重新编译FFmpeg，可以使用以下方案：

#### 使用Android原生MediaCodec

```java
public class NativeMediaCodecPlayer {
    private MediaCodec decoder;
    private Surface surface;
    
    public void initDecoder(String decoderName) {
        try {
            // 直接使用设备解码器
            decoder = MediaCodec.createByCodecName(decoderName);
            MediaFormat format = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, width, height);
            decoder.configure(format, surface, null, 0);
            decoder.start();
        } catch (IOException e) {
            e.printStackTrace();
        }
    }
}
```

#### 使用ExoPlayer

```java
public class ExoPlayerWrapper {
    private ExoPlayer player;
    
    public void initPlayer(Context context) {
        // 启用硬件解码
        DefaultRenderersFactory renderersFactory = new DefaultRenderersFactory(context);
        renderersFactory.setExtensionRendererMode(DefaultRenderersFactory.EXTENSION_RENDERER_MODE_PREFER);
        
        player = new ExoPlayer.Builder(context)
            .setRenderersFactory(renderersFactory)
            .build();
    }
}
```

## 验证方法

### 1. 检查FFmpeg编译配置

运行应用后查看日志：

```
I/FFmpegPlayerJNI: === FFmpeg Configuration ===
I/FFmpegPlayerJNI: Build configuration: --enable-mediacodec --enable-omx --enable-codec2
```

### 2. 检查可用解码器

```
I/FFmpegPlayerJNI: === Available Decoders ===
I/FFmpegPlayerJNI: Decoder: h264_omx_hisi (H.264 / AVC / MPEG-4 AVC / MPEG-4 part 10 (OpenMAX))
I/FFmpegPlayerJNI: Decoder: h264_c2_android (H.264 / AVC / MPEG-4 AVC / MPEG-4 part 10 (Codec2))
```

### 3. 测试硬件解码

播放视频时查看OSD显示：

```
FPS: 30.0  Bitrate: 1000 kbps  AV-PTS: 0.0 ms  Decoder: HW
```

## 推荐配置

对于华为设备，推荐按以下优先级使用解码器：

1. **OMX.hisi.video.decoder.avc** - 华为海思硬件解码器（性能最好）
2. **c2.android.avc.decoder** - Android Codec2硬件解码器（兼容性好）
3. **OMX.google.h264.decoder** - Google软件解码器（备选）

## 总结

你的设备确实支持硬件解码器，但需要正确配置FFmpeg库才能使用。建议使用FFmpeg Kit或重新编译FFmpeg库来获得硬件解码器支持。 