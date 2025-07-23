# FFmpeg硬件解码器配置指南

## 问题诊断

如果你的设备显示所有硬件解码器都不可用，这通常意味着FFmpeg库没有正确编译硬件解码器支持。

## 解决方案

### 1. 检查当前FFmpeg配置

运行应用后查看日志输出，特别关注以下信息：

```
I/FFmpegPlayerJNI: === FFmpeg Configuration ===
I/FFmpegPlayerJNI: FFmpeg version: [版本信息]
I/FFmpegPlayerJNI: Build configuration: [编译配置]
I/FFmpegPlayerJNI: ===========================
```

### 2. 重新编译FFmpeg库

#### 方法1: 使用预编译的FFmpeg库

下载包含硬件解码器支持的FFmpeg库：

```bash
# 下载包含MediaCodec支持的FFmpeg库
wget https://github.com/arthenica/ffmpeg-kit/releases/download/v5.1/ffmpeg-kit-full-5.1-android.zip
```

#### 方法2: 自己编译FFmpeg

```bash
#!/bin/bash

# FFmpeg编译脚本
FFMPEG_VERSION="5.1.2"
ANDROID_NDK="/path/to/your/android-ndk"
ANDROID_API=21

# 下载FFmpeg源码
wget https://ffmpeg.org/releases/ffmpeg-${FFMPEG_VERSION}.tar.bz2
tar -xf ffmpeg-${FFMPEG_VERSION}.tar.bz2
cd ffmpeg-${FFMPEG_VERSION}

# 配置编译选项
./configure \
    --prefix=/tmp/ffmpeg \
    --enable-shared \
    --disable-static \
    --enable-gpl \
    --enable-version3 \
    --enable-nonfree \
    --enable-mediacodec \
    --enable-mediacodec-hw \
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

# 编译
make -j$(nproc)
make install
```

### 3. 使用FFmpeg Kit

推荐使用FFmpeg Kit，它已经包含了硬件解码器支持：

#### 在build.gradle中添加依赖

```gradle
dependencies {
    implementation 'com.arthenica:ffmpeg-kit-full:5.1'
}
```

#### 修改代码使用FFmpeg Kit

```java
import com.arthenica.ffmpegkit.FFmpegKit;
import com.arthenica.ffmpegkit.FFmpegSession;

public class FFmpegPlayer {
    public void playWithFFmpegKit(String url) {
        String command = String.format("-i %s -c:v mediacodec_h264 -f null -", url);
        FFmpegSession session = FFmpegKit.execute(command);
        
        if (ReturnCode.isSuccess(session.getReturnCode())) {
            Log.i("FFmpegKit", "Hardware decoding successful");
        } else {
            Log.e("FFmpegKit", "Hardware decoding failed: " + session.getFailStackTrace());
        }
    }
}
```

### 4. 检查设备支持

#### 检查设备是否支持MediaCodec

```java
public boolean isMediaCodecSupported() {
    MediaCodecList codecList = new MediaCodecList(MediaCodecList.REGULAR_CODECS);
    CodecProfileLevel[] profileLevels = codecList.getCodecInfos();
    
    for (android.media.CodecInfo codecInfo : profileLevels) {
        if (codecInfo.isEncoder()) continue;
        
        String name = codecInfo.getName();
        if (name.contains("h264") || name.contains("H264")) {
            Log.i("MediaCodec", "Found H.264 decoder: " + name);
            return true;
        }
    }
    
    return false;
}
```

### 5. 临时解决方案

如果无法重新编译FFmpeg，可以使用以下临时方案：

#### 使用Android原生MediaCodec

```java
public class NativeMediaCodecPlayer {
    private MediaCodec decoder;
    private Surface surface;
    
    public void initDecoder() {
        try {
            decoder = MediaCodec.createDecoderByType(MediaFormat.MIMETYPE_VIDEO_AVC);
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

```gradle
dependencies {
    implementation 'com.google.android.exoplayer:exoplayer:2.18.7'
}
```

```java
public class ExoPlayerWrapper {
    private ExoPlayer player;
    
    public void initPlayer(Context context) {
        player = new ExoPlayer.Builder(context).build();
        
        // 启用硬件解码
        DefaultRenderersFactory renderersFactory = new DefaultRenderersFactory(context);
        renderersFactory.setExtensionRendererMode(DefaultRenderersFactory.EXTENSION_RENDERER_MODE_PREFER);
        
        player = new ExoPlayer.Builder(context)
            .setRenderersFactory(renderersFactory)
            .build();
    }
}
```

### 6. 验证硬件解码器

#### 检查日志输出

运行应用后，查看以下日志：

```
I/FFmpegPlayerJNI: === MediaCodec Support Check ===
I/FFmpegPlayerJNI: Found MediaCodec decoder: h264_mediacodec
I/FFmpegPlayerJNI: MediaCodec hardware device type is available: mediacodec
I/FFmpegPlayerJNI: ===============================
```

#### 测试硬件解码

```java
public void testHardwareDecoding() {
    String testUrl = "android.resource://" + getPackageName() + "/" + R.raw.test_video;
    
    // 启用硬件解码器
    player.setHardwareDecoder(true);
    
    // 开始播放
    player.play(testUrl);
    
    // 查看OSD显示的解码器类型
    // 应该显示 "Decoder: HW" 而不是 "Decoder: SW"
}
```

## 常见问题

### 1. FFmpeg编译失败

**解决方案：**
- 确保使用正确的NDK版本
- 检查编译环境（Linux推荐）
- 使用预编译的FFmpeg库

### 2. 硬件解码器初始化失败

**可能原因：**
- 设备不支持MediaCodec
- FFmpeg库版本不兼容
- 内存不足

**解决方案：**
- 检查设备Android版本（需要API 16+）
- 使用软件解码器作为备选
- 重启设备释放资源

### 3. 性能问题

**如果硬件解码器性能不如软件解码器：**
- 检查设备GPU性能
- 尝试不同的硬件解码器
- 调整缓冲区大小

## 推荐方案

1. **首选**：使用FFmpeg Kit（包含硬件解码器支持）
2. **备选**：使用ExoPlayer（Google官方播放器）
3. **最后**：重新编译FFmpeg库

## 总结

硬件解码器不可用通常是因为FFmpeg库没有正确编译硬件解码器支持。建议使用FFmpeg Kit或ExoPlayer来获得更好的硬件解码器支持。 