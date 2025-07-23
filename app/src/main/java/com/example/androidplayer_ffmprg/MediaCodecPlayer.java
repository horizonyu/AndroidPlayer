package com.example.androidplayer_ffmprg;

import android.annotation.SuppressLint;
import android.media.AudioFormat;
import android.media.AudioManager;
import android.media.AudioTrack;
import android.media.MediaCodec;
import android.media.MediaCodecInfo;
import android.media.MediaCodecList;
import android.media.MediaFormat;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;
import android.util.Log;
import android.view.Surface;

import androidx.annotation.NonNull;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.sql.Time;
import java.util.Locale;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.atomic.AtomicBoolean;

public class MediaCodecPlayer {
    private static final String TAG = "MediaCodecPlayer-yzh";
    private MediaCodec mediaCodec;
    private Surface surface;

    // 音频相关
    private MediaCodec audioCodec;
    private AudioTrack audioTrack;
    private int audioSampleRate = 44100;
    private int audioChannels = 2;
    private String audioMime = "audio/mp4a-latm";
    private boolean audioCodecConfigured = false;
    private final LinkedBlockingQueue<AudioFrame> audioQueue = new LinkedBlockingQueue<>();
    private final LinkedBlockingQueue<VideoFrame> videoQueue = new LinkedBlockingQueue<>();

    // 状态控制
    private final AtomicBoolean isVideoDecoding = new AtomicBoolean(false);
    private final AtomicBoolean isAudioDecoding = new AtomicBoolean(false);
    private final AtomicBoolean isReleased = new AtomicBoolean(false);
    private final AtomicBoolean isVideoDecoderReady = new AtomicBoolean(false);
    private final AtomicBoolean useAsyncMode = new AtomicBoolean(true);
    private final AtomicBoolean asyncCallbackTriggered = new AtomicBoolean(false);

    public static class VideoFrame {
        public byte[] data;
        public long pts;
        public VideoFrame(byte[] data, long pts) {
            this.data = data;
            this.pts = pts;
        }
    }

    // 音频帧结构体
    public static class AudioFrame {
        public byte[] data;
        public long pts;
        public AudioFrame(byte[] data, long pts) {
            this.data = data;
            this.pts = pts;
        }
    }

    private FileOutputStream h264OutputStream;

    private int copyCount = 0;
    
    // 存储 SPS 和 PPS 数据
    private byte[] spsData = null;
    private byte[] ppsData = null;

    private byte[] lastSpsData = null;
    private byte[] lastPpsData = null;
    private int profile = -1;
    private int level = -1;
    
    // 解码器参数
    private String mimeType;
    private int videoWidth;
    private int videoHeight;

    /**
     * 从包含起始码的 NALU 数据中提取纯 SPS/PPS 数据
     * @param naluData 包含起始码的 NALU 数据
     * @return 不包含起始码的纯数据
     */
    private byte[] extractNaluData(byte[] naluData) {
        if (naluData == null || naluData.length < 4) {
            return null;
        }
        
        // 查找起始码
        int startOffset = 0;
        if (naluData[0] == 0x00 && naluData[1] == 0x00) {
            if (naluData[2] == 0x01) {
                // 3字节起始码
                startOffset = 3;
            } else if (naluData.length >= 4 && naluData[2] == 0x00 && naluData[3] == 0x01) {
                // 4字节起始码
                startOffset = 4;
            }
        }
        
        if (startOffset == 0) {
            Log.e(TAG, "[HardWare] Invalid NALU start code");
            return null;
        }
        
        // 提取不包含起始码的数据
        byte[] pureData = new byte[naluData.length - startOffset];
        System.arraycopy(naluData, startOffset, pureData, 0, pureData.length);
        
        Log.d(TAG, "[HardWare] Extracted NALU data, original: " + naluData.length + 
              ", pure: " + pureData.length + ", start_offset: " + startOffset);
        
        return pureData;
    }

    /**
     * 从 SPS 数据中提取 profile 和 level
     * @param spsData SPS 数据（不包含起始码）
     * @return [profile, level] 数组，如果解析失败返回 null
     */
    private int[] extractProfileLevel(byte[] spsData) {
        if (spsData == null || spsData.length < 3) {
            return null;
        }
        
        try {
            // SPS 结构：profile_idc(1) + constraint_set_flags(1) + level_idc(1) + ...
            int profile = spsData[0] & 0xFF;
            int level = spsData[2] & 0xFF;
            
            Log.d(TAG, "[HardWare] Extracted from SPS - profile: " + profile + ", level: " + level);
            return new int[]{profile, level};
        } catch (Exception e) {
            Log.e(TAG, "[HardWare] Error parsing SPS: " + e.getMessage());
            return null;
        }
    }

    /**
     * 设置包含起始码的 SPS 数据，自动提取纯数据
     * @param spsDataWithStartCode 包含起始码的 SPS 数据
     */
    public void setSpsDataWithStartCode(byte[] spsDataWithStartCode) {
        byte[] pureSps = extractNaluData(spsDataWithStartCode);
        if (!isSameBuffer(pureSps, lastSpsData)) {
            Log.d(TAG, "[HardWare] SPS changed, need to reset decoder");
            lastSpsData = pureSps;
            this.spsData = pureSps;
            int[] profileLevel = extractProfileLevel(this.spsData);
            if (profileLevel != null) {
                this.profile = profileLevel[0];
                this.level = profileLevel[1];
                Log.d(TAG, "[HardWare] SPS data with start code set. Profile: " + this.profile + ", Level: " + this.level);
            }
            resetDecoderIfReady();
        }
    }

    /**
     * 设置包含起始码的 PPS 数据，自动提取纯数据
     * @param ppsDataWithStartCode 包含起始码的 PPS 数据
     */
    public void setPpsDataWithStartCode(byte[] ppsDataWithStartCode) {
        byte[] purePps = extractNaluData(ppsDataWithStartCode);
        if (!isSameBuffer(purePps, lastPpsData)) {
            Log.d(TAG, "[HardWare] PPS changed, need to reset decoder");
            lastPpsData = purePps;
            this.ppsData = purePps;
            resetDecoderIfReady();
        }
    }

    private boolean isSameBuffer(byte[] a, byte[] b) {
        if (a == b) return true;
        if (a == null || b == null) return false;
        if (a.length != b.length) return false;
        for (int i = 0; i < a.length; i++) {
            if (a[i] != b[i]) return false;
        }
        return true;
    }

    private void resetDecoderIfReady() {
        if (spsData != null && ppsData != null && mimeType != null && surface != null) {
            releaseDecoder();
            initializeVideoDecoder();
        }
    }

    private void releaseDecoder() {
        if (mediaCodec != null) {
            try {
                mediaCodec.stop();
                mediaCodec.release();
            } catch (Exception e) {
                Log.e(TAG, "[HardWare-releaseDecoder] Error: " + e.getMessage());
            }
            mediaCodec = null;
            isVideoDecoderReady.set(false);
        }
    }

    @SuppressLint("SdCardPath")
    public void initDecoder(String mimeType, int width, int height, Surface surface) throws IOException {
        Log.d(TAG, "[HardWare-initDecoder] 2. init decoder");
        if(surface == null) throw new IllegalStateException("Surface is null!");
        this.surface = surface;
        if (surface.isValid()) {
            Log.d(TAG, "[HardWare-initDecoder] Surface is valid");
        } else {
            Log.e(TAG, "[HardWare-initDecoder] Surface is null or invalid");
        }
        
        // 检查 Surface 尺寸
        try {
            // 尝试获取 Surface 的尺寸信息
            Log.d(TAG, "[HardWare-initDecoder] Surface info - Video dimensions: " + width + "x" + height);
            Log.d(TAG, "[HardWare-initDecoder] Surface info - Surface isValid: " + surface.isValid());
            
            // 注意：Surface 本身没有 getWidth/getHeight 方法
            // 实际的显示尺寸由 SurfaceView 或 TextureView 决定
            Log.d(TAG, "[HardWare-initDecoder] Surface info - Note: Surface dimensions are controlled by the hosting view");
        } catch (Exception e) {
            Log.e(TAG, "[HardWare-initDecoder] Error checking Surface info: " + e.getMessage());
        }
        
        // 保存解码器参数，等待 SPS/PPS 数据后再初始化
        this.mimeType = mimeType;
        this.videoWidth = width;
        this.videoHeight = height;
        
        Log.d(TAG, "[HardWare-initDecoder] Decoder parameters saved, waiting for SPS/PPS data...");
    }
    
    // 新增：实际初始化解码器的方法
    private void initializeVideoDecoder() {
        if (isVideoDecoderReady.get() || isReleased.get()) {
            Log.d(TAG, "[HardWare-initializeVideoDecoder] Decoder has been initialized");
            return;
        }
        
        if (spsData == null || ppsData == null) {
            Log.w(TAG, "[HardWare-initializeVideoDecoder] SPS or PPS data not available yet");
            return;
        }
        
        try {
            String codecName = findDecoders(mimeType);
            if(!TextUtils.isEmpty(codecName)){
                mediaCodec = MediaCodec.createByCodecName(codecName);
            }else{
                mediaCodec = MediaCodec.createDecoderByType(mimeType);
            }
            
            MediaFormat format = MediaFormat.createVideoFormat(mimeType, videoWidth, videoHeight);
            
            // 设置 SPS 和 PPS 数据到 MediaFormat
            format.setByteBuffer("csd-0", ByteBuffer.wrap(spsData));
//            Log.d(TAG, "[HardWare-initializeVideoDecoder] Set csd-0 (SPS), length: " + spsData.length);
            
            format.setByteBuffer("csd-1", ByteBuffer.wrap(ppsData));
//            Log.d(TAG, "[HardWare-initializeVideoDecoder] Set csd-1 (PPS), length: " + ppsData.length);
            
            // 设置 H.264 profile 和 level
//            try {
//                if (profile >= 0 && level >= 0) {
//                    format.setInteger("profile", profile);
//                    format.setInteger("level", level);
//                    Log.d(TAG, "[HardWare-initializeVideoDecoder] Set H.264 profile: " + profile + ", level: " + level + " (from SPS)");
//                }
//            } catch (Exception e) {
//                Log.w(TAG, "[HardWare-initializeVideoDecoder] Could not set profile/level: " + e.getMessage());
//            }
            
            Log.d(TAG, "[HardWare-initializeVideoDecoder] MediaFormat: " + format);
            Handler mainHandler = new Handler(Looper.getMainLooper());
            // 尝试异步模式
            try {
                mediaCodec.setCallback(new MediaCodec.Callback() {
                    @Override
                    public void onInputBufferAvailable(@NonNull MediaCodec codec, int index) {
                        Log.d(TAG, "[HardWare-onInputBufferAvailable] Input buffer available, index: " + index);

                        if (isReleased.get()) {
                            Log.w(TAG, "[HardWare-onInputBufferAvailable] Player released, ignoring input buffer");
                            return;
                        }
                        
                        try {
                            // 使用非阻塞方式获取视频帧，避免无限等待
                            VideoFrame frame = videoQueue.poll();
                            if (frame != null) {
                                ByteBuffer inputBuffer = codec.getInputBuffer(index);
                                assert inputBuffer != null;
                                inputBuffer.clear();
                                inputBuffer.put(frame.data);
                                codec.queueInputBuffer(index, 0, frame.data.length, frame.pts, 0);
                                Log.d(TAG, "[HardWare-onInputBufferAvailable] Queued video frame, size: " + frame.data.length + ", pts: " + frame.pts);
                            } else {
                                // 队列为空，发送结束标志
//                                codec.queueInputBuffer(index, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM);
                                Log.d(TAG, "[HardWare-onInputBufferAvailable] No more video frames, wait~");
                            }
                        } catch (Exception e) {
                            Log.e(TAG, "[HardWare-onInputBufferAvailable] Video input buffer error: " + e.getMessage());
                            // 发生错误时也发送结束标志
                            try {
                                codec.queueInputBuffer(index, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM);
                            } catch (Exception ex) {
                                Log.e(TAG, "[HardWare-onInputBufferAvailable] Failed to send EOS: " + ex.getMessage());
                            }
                        }
                    }

                    @Override
                    public void onOutputBufferAvailable(@NonNull MediaCodec codec, int index, @NonNull MediaCodec.BufferInfo info) {
                        Log.d(TAG, "[HardWare-onOutputBufferAvailable] Output buffer available, index: " + index + ", size: " + info.size + ", flags: " + info.flags);
                        asyncCallbackTriggered.set(true);
                        
                        if (isReleased.get()) {
                            Log.w(TAG, "[HardWare-onOutputBufferAvailable] Player released, ignoring output buffer");
                            return;
                        }
                        
                        try {
                            // 检查是否是结束标志
                            if ((info.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                                Log.d(TAG, "[HardWare-onOutputBufferAvailable] Received EOS");
                                isVideoDecoding.set(false);
                            } else if (info.size > 0) {
                                Log.d(TAG, "[HardWare-onOutputBufferAvailable] Decoded video frame, size: " + info.size + ", pts: " + info.presentationTimeUs);
                            }
                            
                            // 直接渲染到Surface
                            codec.releaseOutputBuffer(index, true);
                        } catch (Exception e) {
                            Log.e(TAG, "[HardWare-onOutputBufferAvailable] Video output buffer error: " + e.getMessage());
                        }
                    }

                    @Override
                    public void onError(@NonNull MediaCodec codec, @NonNull MediaCodec.CodecException e) {
                        Log.e(TAG, "[HardWare-onError] Video codec error: " + e.getMessage());
                        isVideoDecoding.set(false);
                    }

                    @Override
                    public void onOutputFormatChanged(@NonNull MediaCodec codec, @NonNull MediaFormat format) {
                        Log.d(TAG, "[HardWare-onOutputFormatChanged] Video output format changed: " + format);
                    }
                }, mainHandler);
                
                Log.d(TAG, "[HardWare-initializeVideoDecoder] Async callback set successfully");
            } catch (Exception e) {
                Log.e(TAG, "[HardWare-initializeVideoDecoder] Failed to set async callback: " + e.getMessage());
            }
            Thread.sleep(120000);
            mediaCodec.configure(format, surface, null, 0);
            Log.d(TAG, "[HardWare-initializeVideoDecoder] MediaCodec configured successfully");

            Log.d(TAG, "[HardWare-initializeVideoDecoder] Starting MediaCodec...");
            mediaCodec.start();
            isVideoDecoding.set(true);
            isVideoDecoderReady.set(true);
            Log.d(TAG, "[HardWare-initializeVideoDecoder] MediaCodec started successfully");

        } catch (Exception e) {
            Log.e(TAG, "[HardWare-initializeVideoDecoder] init MediaCodec fail: " + e.getMessage());
        }
    }

    private String findDecoders(String mimeType) {
        int numCodecs = MediaCodecList.getCodecCount();
        for (int i = 0; i < numCodecs; i++) {
            MediaCodecInfo codecInfo = MediaCodecList.getCodecInfoAt(i);
            if (codecInfo.isEncoder())
                continue;

            String[] types = codecInfo.getSupportedTypes();
            if (types == null)
                continue;

            for (String type : types) {
                if (TextUtils.isEmpty(type))
                    continue;

//                Log.d(TAG, String.format(Locale.US, "[HardWare] mime: %s", type));
                if (!type.equalsIgnoreCase(mimeType))
                    continue;

                Log.d(TAG, String.format(Locale.US, "[HardWare] found codec: %s", codecInfo.getName()));
                return codecInfo.getName();
            }
        }
        return "";
    }

    // 送入一帧H264/H265裸流
    public void decodeFrame(byte[] data, long pts) {
        if (isReleased.get()) {
            Log.w(TAG, "[HardWare-decodeFrame] Player released, ignoring frame");
            return;
        }
        
        // 检查解码器是否准备好
        if (!isVideoDecoderReady.get()) {
            Log.w(TAG, "[HardWare-decodeFrame] Video decoder not ready yet, ignoring frame");
            return;
        }
        
        if (!isVideoDecoding.get()) {
            Log.w(TAG, "[HardWare-decodeFrame] Video decoder not decoding, ignoring frame");
            return;
        }
        
        // 检查队列大小，如果满了就丢弃最旧的数据
        if (videoQueue.size() >= 3000) {
            VideoFrame oldFrame = videoQueue.poll(); // 移除最旧的数据
            if (oldFrame != null) {
                Log.w(TAG, "[HardWare-decodeFrame] Video queue full, dropped oldest frame, queue size: " + videoQueue.size());
            }
        }
        
        videoQueue.offer(new VideoFrame(data, pts));
        Log.d(TAG, "[HardWare-decodeFrame] Added video frame to queue, size: " + data.length + ", queue size: " + videoQueue.size());

    }


    // JNI回调：收到一帧音频（AAC/MP3等裸流）
    public void onAudioFrame(byte[] data, long pts) {
        if (isReleased.get() || !isAudioDecoding.get()) {
            Log.w(TAG, "[HardWare-onAudioFrame] Player not ready, ignoring audio frame");
            return;
        }
        
        // 检查队列大小，如果满了就丢弃最旧的数据
        if (audioQueue.size() >= 5000) {
            AudioFrame oldFrame = audioQueue.poll(); // 移除最旧的数据
            if (oldFrame != null) {
                Log.w(TAG, "[HardWare-onAudioFrame] Audio queue full, dropped oldest frame, queue size: " + audioQueue.size());
            }
        }
        
        audioQueue.offer(new AudioFrame(data, pts));
        Log.d(TAG, "[HardWare-onAudioFrame] Added audio frame to queue, size: " + data.length + ", queue size: " + audioQueue.size());
        
        // 添加调试信息，检查解码器状态
        if (audioQueue.size() % 100 == 0) {
            Log.w(TAG, "[HardWare-onAudioFrame] Audio queue size: " + audioQueue.size() + ", isAudioDecoding: " + isAudioDecoding.get());
        }
    }

    // JNI回调：收到音频流信息（如采样率、声道、mime、csd-0等）
    public void onAudioInfo(String mime, int sampleRate, int channels, byte[] csd0) {
        this.audioMime = mime;
        this.audioSampleRate = sampleRate;
        this.audioChannels = channels;
        try {
            MediaFormat format = MediaFormat.createAudioFormat(mime, sampleRate, channels);
            if (csd0 != null) {
                format.setByteBuffer("csd-0", ByteBuffer.wrap(csd0));
            }
            audioCodec = MediaCodec.createDecoderByType(mime);

            
            audioCodec.setCallback(new MediaCodec.Callback() {
                @Override
                public void onInputBufferAvailable(@NonNull MediaCodec codec, int index) {
                    Log.d(TAG, "[HardWare-audio-onInputBufferAvailable] Input buffer available, index: " + index);
                    if (isReleased.get()) {
                        Log.w(TAG, "[HardWare-audio-onInputBufferAvailable] Player released, ignoring input buffer");
                        return;
                    }
                    
                    try {
                        // 使用非阻塞方式获取音频帧
                        AudioFrame frame = audioQueue.poll();
                        if (frame != null) {
                            ByteBuffer inputBuffer = codec.getInputBuffer(index);
                            assert inputBuffer != null;
                            inputBuffer.clear();
                            inputBuffer.put(frame.data);
                            codec.queueInputBuffer(index, 0, frame.data.length, frame.pts, 0);
                            Log.d(TAG, "[HardWare-audio-onInputBufferAvailable] Queued audio frame, size: " + frame.data.length + ", pts: " + frame.pts);
                        } else {
                            // 队列为空，发送结束标志
//                            codec.queueInputBuffer(index, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM);
                            Log.d(TAG, "[HardWare-audio-onInputBufferAvailable] No more audio frames, wait");
                        }
                    } catch (Exception e) {
                        Log.e(TAG, "[HardWare-audio-onInputBufferAvailable] Audio input buffer error: " + e.getMessage());
                        // 发生错误时也发送结束标志
                        try {
                            codec.queueInputBuffer(index, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM);
                        } catch (Exception ex) {
                            Log.e(TAG, "[HardWare-audio-onInputBufferAvailable] Failed to send EOS: " + ex.getMessage());
                        }
                    }
                }

                @Override
                public void onOutputBufferAvailable(@NonNull MediaCodec codec, int index, @NonNull MediaCodec.BufferInfo info) {
                    Log.d(TAG, "[HardWare-audio-onOutputBufferAvailable] Output buffer available, index: " + index + ", size: " + info.size + ", flags: " + info.flags);
                    if (isReleased.get()) {
                        Log.w(TAG, "[HardWare-audio-onOutputBufferAvailable] Player released, ignoring output buffer");
                        return;
                    }
                    
                    try {
                        // 检查是否是结束标志
                        if ((info.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                            Log.d(TAG, "[HardWare-audio-onOutputBufferAvailable] Received EOS");
                            isAudioDecoding.set(false);
                        } else if (info.size > 0) {
                            ByteBuffer outputBuffer = codec.getOutputBuffer(index);
                            byte[] pcm = new byte[info.size];
                            assert outputBuffer != null;
                            outputBuffer.get(pcm);
                            outputBuffer.clear();
                            if (audioTrack != null) {
                                audioTrack.write(pcm, 0, pcm.length);
                                Log.d(TAG, "[HardWare-audio-onOutputBufferAvailable] Wrote PCM data, size: " + pcm.length + ", pts: " + info.presentationTimeUs);
                            }
                        }
                        
                        codec.releaseOutputBuffer(index, false);
                    } catch (Exception e) {
                        Log.e(TAG, "[HardWare-audio-onOutputBufferAvailable] Audio output buffer error: " + e.getMessage());
                    }
                }

                @Override
                public void onError(@NonNull MediaCodec codec, @NonNull MediaCodec.CodecException e) {
                    Log.e(TAG, "[HardWare-audio-onError] Audio codec error: " + e.getMessage());
                    isAudioDecoding.set(false);
                }

                @Override
                public void onOutputFormatChanged(@NonNull MediaCodec codec, @NonNull MediaFormat format) {
                    Log.d(TAG, "[HardWare-audio-onOutputFormatChanged] Audio output format changed: " + format);
                }
            });

            audioCodec.configure(format, null, null, 0);
            Log.d(TAG, "[HardWare-onAudioInfo] Audio codec configured successfully");

            Log.d(TAG, "[HardWare-onAudioInfo] Starting audio codec...");
            audioCodec.start();
            isAudioDecoding.set(true);
            audioCodecConfigured = true;

            int channelConfig = (channels == 2) ? AudioFormat.CHANNEL_OUT_STEREO : AudioFormat.CHANNEL_OUT_MONO;
            int minBufferSize = AudioTrack.getMinBufferSize(sampleRate, channelConfig, AudioFormat.ENCODING_PCM_16BIT);
            audioTrack = new AudioTrack(AudioManager.STREAM_MUSIC, sampleRate, channelConfig,
                    AudioFormat.ENCODING_PCM_16BIT, minBufferSize, AudioTrack.MODE_STREAM);
            audioTrack.play();
            
            Log.d(TAG, "[HardWare-onAudioInfo] Audio decoder started successfully");

        } catch (Exception e) {
            Log.e(TAG, "[HardWare-onAudioInfo] Audio codec init failed: " + e.getMessage());
        }
    }

    // 检查解码器状态的方法
    public void checkDecoderStatus() {
        Log.d(TAG, "[HardWare-checkDecoderStatus] === Decoder Status ===");
        Log.d(TAG, "[HardWare-checkDecoderStatus] isReleased: " + isReleased.get());
        Log.d(TAG, "[HardWare-checkDecoderStatus] isVideoDecoderReady: " + isVideoDecoderReady.get());
        Log.d(TAG, "[HardWare-checkDecoderStatus] isVideoDecoding: " + isVideoDecoding.get());
        Log.d(TAG, "[HardWare-checkDecoderStatus] isAudioDecoding: " + isAudioDecoding.get());
        Log.d(TAG, "[HardWare-checkDecoderStatus] useAsyncMode: " + useAsyncMode.get());
        Log.d(TAG, "[HardWare-checkDecoderStatus] asyncCallbackTriggered: " + asyncCallbackTriggered.get());
        Log.d(TAG, "[HardWare-checkDecoderStatus] videoQueue size: " + videoQueue.size());
        Log.d(TAG, "[HardWare-checkDecoderStatus] audioQueue size: " + audioQueue.size());
        Log.d(TAG, "[HardWare-checkDecoderStatus] mediaCodec: " + (mediaCodec != null ? "not null" : "null"));
        Log.d(TAG, "[HardWare-checkDecoderStatus] audioCodec: " + (audioCodec != null ? "not null" : "null"));
        Log.d(TAG, "[HardWare-checkDecoderStatus] audioTrack: " + (audioTrack != null ? "not null" : "null"));
        Log.d(TAG, "[HardWare-checkDecoderStatus] SPS data: " + (spsData != null ? "available" : "not available"));
        Log.d(TAG, "[HardWare-checkDecoderStatus] PPS data: " + (ppsData != null ? "available" : "not available"));
        Log.d(TAG, "[HardWare-checkDecoderStatus] MIME type: " + mimeType);
        Log.d(TAG, "[HardWare-checkDecoderStatus] ======================");
    }

    public void release() {
        Log.d(TAG, "[HardWare-release] Starting release...");
        
        // 设置释放标志，防止新的回调执行
        isReleased.set(true);
        
        // 清空队列
        videoQueue.clear();
        audioQueue.clear();
        
        // 停止解码状态
        isVideoDecoding.set(false);
        isAudioDecoding.set(false);
        
        // 释放视频解码器
        if (mediaCodec != null) {
            try {
                mediaCodec.stop();
                mediaCodec.release();
                Log.d(TAG, "[HardWare-release] Video codec released");
            } catch (Exception e) {
                Log.e(TAG, "[HardWare-release] Error releasing video codec: " + e.getMessage());
            } finally {
                mediaCodec = null;
            }
        }

        // 释放音频解码器
        if (audioCodec != null) {
            try {
                audioCodec.stop();
                audioCodec.release();
                Log.d(TAG, "[HardWare-release] Audio codec released");
            } catch (Exception e) {
                Log.e(TAG, "[HardWare-release] Error releasing audio codec: " + e.getMessage());
            } finally {
                audioCodec = null;
            }
        }
        
        // 释放音频播放器
        if (audioTrack != null) {
            try {
                audioTrack.stop();
                audioTrack.release();
                Log.d(TAG, "[HardWare-release] Audio track released");
            } catch (Exception e) {
                Log.e(TAG, "[HardWare-release] Error releasing audio track: " + e.getMessage());
            } finally {
                audioTrack = null;
            }
        }
        
        audioCodecConfigured = false;
        Log.d(TAG, "[HardWare-release] Release completed");
    }
}
