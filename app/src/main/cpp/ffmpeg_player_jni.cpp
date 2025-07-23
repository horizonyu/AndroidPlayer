#include <jni.h>
#include <android/native_window_jni.h>
#include <android/log.h>
#include <string>
#include <thread>
#include <mutex>
#include <condition_variable>
#include <atomic>
#include <queue>


// FFmpeg 头文件
extern "C" {
#include <libavformat/avformat.h>
#include <libavcodec/avcodec.h>
#include <libswscale/swscale.h>
#include <libswresample/swresample.h>
#include <libavutil/imgutils.h>
#include "libavutil/time.h"
}

#define LOG_TAG "FFmpegPlayerJNI-yzh"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, LOG_TAG, __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, LOG_TAG, __VA_ARGS__)
const int64_t AV_SYNC_THRESHOLD_US = 20000; // 20ms

struct PacketQueue {
    std::queue<AVPacket*> queue;
    std::mutex mtx;
    std::condition_variable cv;
    std::atomic<bool> stop{false};

    void push(AVPacket* pkt) {
        std::lock_guard<std::mutex> lock(mtx);
        queue.push(pkt);
        cv.notify_one();
    }
    AVPacket* pop() {
        std::unique_lock<std::mutex> lock(mtx);
        cv.wait(lock, [&] { return !queue.empty() || stop; });
        if (queue.empty()) return nullptr;
        AVPacket* pkt = queue.front();
        queue.pop();
        return pkt;
    }
    void clear() {
        std::lock_guard<std::mutex> lock(mtx);
        while (!queue.empty()) {
            AVPacket* pkt = queue.front();
            av_packet_free(&pkt);
            queue.pop();
        }
    }
};

struct PlayerContext {
    AVFormatContext *fmt_ctx = nullptr;
    AVCodecContext *video_codec_ctx = nullptr;
    AVCodecContext *audio_codec_ctx = nullptr;
    int video_stream_index = -1;
    int audio_stream_index = -1;
    ANativeWindow *native_window = nullptr;
    PacketQueue audioQueue;
    PacketQueue videoQueue;
    std::thread demuxThread;
    std::thread audioThread;
    std::thread videoThread;
    std::atomic<bool> stop{false};
    std::atomic<bool> playing{true};
    std::mutex mtx;
    std::condition_variable cv;
    std::atomic<int64_t> audio_clock_us{0}; // 音频播放到的微秒时间戳
    std::mutex clock_mtx;
    std::atomic<int64_t> bytes_this_second{0};
    std::atomic<int> bitrate_kbps{0};
    std::atomic<int64_t> last_bitrate_time{0};
    // JNI
    JavaVM *javaVM = nullptr;
    jobject javaPlayerObj = nullptr; // 全局引用
};

static jmethodID g_initAudioTrack = nullptr;
static jmethodID g_playPCM = nullptr;
static jmethodID g_updateOsd = nullptr;
static jmethodID g_setVideoSize = nullptr;
static jmethodID g_setSpsData = nullptr;
static jmethodID g_setPpsData = nullptr;

void cacheJavaMethods(JNIEnv* env, jobject thiz) {
    jclass clazz = env->GetObjectClass(thiz);
    g_initAudioTrack = env->GetMethodID(clazz, "initAudioTrack", "(II)V");
    g_playPCM = env->GetMethodID(clazz, "playPCM", "([BI)V");
    g_updateOsd = env->GetMethodID(clazz, "updateOsd", "(Ljava/lang/String;)V");
    g_setVideoSize = env->GetMethodID(clazz, "setVideoSize", "(II)V");
    g_setSpsData = env->GetMethodID(clazz, "setSpsDataWithStartCode", "([B)V");
    g_setPpsData = env->GetMethodID(clazz, "setPpsDataWithStartCode", "([B)V");
}

// demux 线程
void demux_thread(PlayerContext* ctx) {
    AVPacket* pkt = av_packet_alloc();
    while (!ctx->stop) {
        if (av_read_frame(ctx->fmt_ctx, pkt) >= 0) {
            AVPacket* pkt_copy = av_packet_alloc();
            av_packet_ref(pkt_copy, pkt);
            if (pkt->stream_index == ctx->audio_stream_index) {
                ctx->audioQueue.push(pkt_copy);
            } else if (pkt->stream_index == ctx->video_stream_index) {
                ctx->videoQueue.push(pkt_copy);
            } else {
                av_packet_free(&pkt_copy);
            }
            av_packet_unref(pkt);
        } else {
            break;
        }
    }
    ctx->audioQueue.stop = true;
    ctx->videoQueue.stop = true;
    ctx->audioQueue.cv.notify_all();
    ctx->videoQueue.cv.notify_all();
    av_packet_free(&pkt);
}

// 音频线程
void audio_thread(PlayerContext* ctx) {
    JNIEnv *env = nullptr;
    ctx->javaVM->AttachCurrentThread(&env, nullptr);

    SwrContext *swr_ctx = nullptr;
    AVFrame *audio_frame = av_frame_alloc();
    uint8_t *audio_buffer = nullptr;
    int out_channels = 0, out_sample_rate = 0, out_buffer_size = 0;
    bool audio_inited = false;

    while (!ctx->stop) {
        AVPacket* pkt = ctx->audioQueue.pop();
        if (!pkt) break;
        {
            std::unique_lock<std::mutex> lock(ctx->mtx);
            ctx->cv.wait(lock, [&] { return ctx->playing || ctx->stop; });
            if (ctx->stop) break;
        }

        if (avcodec_send_packet(ctx->audio_codec_ctx, pkt) == 0) {
            while (avcodec_receive_frame(ctx->audio_codec_ctx, audio_frame) == 0) {
                if (!audio_inited) {
                    out_channels = ctx->audio_codec_ctx->channels;
                    out_sample_rate = ctx->audio_codec_ctx->sample_rate;
                    swr_ctx = swr_alloc_set_opts(
                            nullptr,
                            av_get_default_channel_layout(out_channels),
                            AV_SAMPLE_FMT_S16,
                            out_sample_rate,
                            av_get_default_channel_layout(ctx->audio_codec_ctx->channels),
                            ctx->audio_codec_ctx->sample_fmt,
                            ctx->audio_codec_ctx->sample_rate,
                            0, nullptr);
                    swr_init(swr_ctx);
                    out_buffer_size = av_samples_get_buffer_size(
                            nullptr, out_channels, audio_frame->nb_samples, AV_SAMPLE_FMT_S16, 1);
                    audio_buffer = (uint8_t *)av_malloc(out_buffer_size);
                    env->CallVoidMethod(ctx->javaPlayerObj, g_initAudioTrack, out_sample_rate, out_channels);
                    audio_inited = true;
                }
                // 更新音频时钟
                if (audio_frame->pts != AV_NOPTS_VALUE) {
                    int64_t pts_us = av_rescale_q(audio_frame->pts, ctx->fmt_ctx->streams[ctx->audio_stream_index]->time_base, {1, 1000000});
                    ctx->audio_clock_us.store(pts_us, std::memory_order_relaxed);
                }

                int nb = swr_convert(swr_ctx, &audio_buffer, audio_frame->nb_samples,
                                     (const uint8_t **)audio_frame->data, audio_frame->nb_samples);
                int pcm_size = nb * out_channels * av_get_bytes_per_sample(AV_SAMPLE_FMT_S16);
                jbyteArray pcmArray = env->NewByteArray(pcm_size);
                env->SetByteArrayRegion(pcmArray, 0, pcm_size, (jbyte*)audio_buffer);
                env->CallVoidMethod(ctx->javaPlayerObj, g_playPCM, pcmArray, pcm_size);
                env->DeleteLocalRef(pcmArray);
            }
        }
        av_packet_free(&pkt);
    }
    if (audio_buffer) av_free(audio_buffer);
    if (swr_ctx) swr_free(&swr_ctx);
    av_frame_free(&audio_frame);
    ctx->javaVM->DetachCurrentThread();
}

// 视频线程
static int frame_count = 0;
static int64_t last_fps_time = 0;
static float current_fps = 0.0f;
static bool video_size_set = false;
const char *TAG  = "yzh";

void render_frame(ANativeWindow *window, AVFrame *frame, int width, int height) {
    if (!window || !frame) return;
    ANativeWindow_setBuffersGeometry(window, width, height, WINDOW_FORMAT_RGBA_8888);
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

void video_thread(PlayerContext* ctx) {
    AVFrame *frame = av_frame_alloc();
    AVFrame *rgba_frame = av_frame_alloc();
    SwsContext *sws_ctx = nullptr;
    uint8_t *buffer = nullptr;
    int width = ctx->video_codec_ctx->width;
    int height = ctx->video_codec_ctx->height;
    sws_ctx = sws_getContext(width, height, ctx->video_codec_ctx->pix_fmt,
                             width, height, AV_PIX_FMT_RGBA,
                             SWS_BILINEAR, nullptr, nullptr, nullptr);
    int numBytes = av_image_get_buffer_size(AV_PIX_FMT_RGBA, width, height, 1);
    buffer = (uint8_t *)av_malloc(numBytes * sizeof(uint8_t));
    av_image_fill_arrays(rgba_frame->data, rgba_frame->linesize, buffer, AV_PIX_FMT_RGBA, width, height, 1);

    while (!ctx->stop) {
        AVPacket* pkt = ctx->videoQueue.pop();
        if (!pkt) break;
        {
            std::unique_lock<std::mutex> lock(ctx->mtx);
            ctx->cv.wait(lock, [&] { return ctx->playing || ctx->stop; });
            if (ctx->stop) break;
        }

        if (avcodec_send_packet(ctx->video_codec_ctx, pkt) == 0) {
            while (avcodec_receive_frame(ctx->video_codec_ctx, frame) == 0) {
                // 获取视频帧宽高，调整 surfaceview
                if (!video_size_set) {
                    JNIEnv *env = nullptr;
                    ctx->javaVM->AttachCurrentThread(&env, nullptr);
                    env->CallVoidMethod(ctx->javaPlayerObj, g_setVideoSize, width, height);
                    video_size_set = true;
                }
                // 统计帧率
                int64_t now = av_gettime_relative() / 1000000;
                frame_count++;
                if (now - last_fps_time >= 1) {
                    current_fps = frame_count / float(now - last_fps_time);
                    frame_count = 0;
                    last_fps_time = now;
                }
                // 码率
                if (ctx->last_bitrate_time == 0) ctx->last_bitrate_time = now;

                ctx->bytes_this_second += pkt->size;

                if (now - ctx->last_bitrate_time >= 1) {
                    // 1秒统计一次
                    ctx->bitrate_kbps = (int)((ctx->bytes_this_second * 8) / 1000); // 字节转为kbps
                    ctx->bytes_this_second = 0;
                    ctx->last_bitrate_time = now;
                }
                int bitrate_kbps = ctx->bitrate_kbps;

                // 音视频同步处理
                if (frame->pts != AV_NOPTS_VALUE) {
                    int64_t video_pts_us = av_rescale_q(frame->pts, ctx->fmt_ctx->streams[ctx->video_stream_index]->time_base, {1, 1000000});
                    int64_t audio_pts_us = ctx->audio_clock_us.load(std::memory_order_relaxed);
                    int64_t diff_us = video_pts_us - audio_pts_us;
//                    LOGI("A/V pts diff: %lld us (video: %lld, audio: %lld)", (long long)diff_us, (long long)video_pts_us, (long long)audio_pts_us);
                    char osd[128];
                    snprintf(osd, sizeof(osd), "FPS: %.1f  Bitrate: %d kbps  AV-PTS: %.1f ms", current_fps, bitrate_kbps, diff_us / 1000.0);

                    // 回调Java更新OSD
                    JNIEnv *env = nullptr;
                    ctx->javaVM->AttachCurrentThread(&env, nullptr);
                    jstring jOsd = env->NewStringUTF(osd);
                    env->CallVoidMethod(ctx->javaPlayerObj, g_updateOsd, jOsd);
                    env->DeleteLocalRef(jOsd);

                    if (diff_us > AV_SYNC_THRESHOLD_US) { // 视频比音频快20ms以上
                        LOGI("A/V pts diff large 20ms, wait~");
                        std::this_thread::sleep_for(std::chrono::microseconds(diff_us));
                    } else if (diff_us < -AV_SYNC_THRESHOLD_US) {
                        // 视频比音频慢，丢弃当前帧
                        LOGI("A/V pts diff less -20ms，Drop video frame");
                        continue; // 跳过渲染本帧
                    }
                }

                sws_scale(sws_ctx, frame->data, frame->linesize, 0, height,
                          rgba_frame->data, rgba_frame->linesize);
                render_frame(ctx->native_window, rgba_frame, width, height);
            }
        }
        av_packet_free(&pkt);
    }
    av_free(buffer);
    av_frame_free(&frame);
    av_frame_free(&rgba_frame);
    sws_freeContext(sws_ctx);
}

void print_protocols() {
    void *opaque = nullptr;
    const char *name = nullptr;
    LOGI("Supported input protocols:\n");
    while ((name = avio_enum_protocols(&opaque, 0))) {
        LOGI("  %s\n", name);
    }
    opaque = nullptr;
    LOGI("Supported output protocols:\n");
    while ((name = avio_enum_protocols(&opaque, 1))) {
        LOGI("  %s\n", name);
    }
}

void print_input_formats() {
    void *opaque = nullptr;
    const AVInputFormat *fmt = nullptr;
    while ((fmt = av_demuxer_iterate(&opaque))) {
        LOGI("input format: %s", fmt->name);
    }
}

inline void safe_join(std::thread &t) {
    if (t.joinable()) t.join();
    t = std::thread();
}

void stopAllThreads(PlayerContext* ctx) {
    ctx->stop = true;
    ctx->playing = true; // 防止线程卡在暂停状态
    ctx->cv.notify_all();
    ctx->audioQueue.cv.notify_all();
    ctx->videoQueue.cv.notify_all();

    safe_join(ctx->demuxThread);
    safe_join(ctx->audioThread);
    safe_join(ctx->videoThread);
}

void clearAllQueues(PlayerContext* ctx) {
    ctx->audioQueue.clear();
    ctx->videoQueue.clear();
}

void releaseAllCodecs(PlayerContext* ctx) {
    if (ctx->video_codec_ctx) { avcodec_free_context(&ctx->video_codec_ctx); ctx->video_codec_ctx = nullptr; }
    if (ctx->audio_codec_ctx) { avcodec_free_context(&ctx->audio_codec_ctx); ctx->audio_codec_ctx = nullptr; }
    if (ctx->fmt_ctx) { avformat_close_input(&ctx->fmt_ctx); ctx->fmt_ctx = nullptr; }
    ctx->video_stream_index = -1;
    ctx->audio_stream_index = -1;
}

extern "C" {

JNIEXPORT jlong JNICALL
Java_com_example_androidplayer_1ffmprg_FFmpegPlayer_nativeInit(JNIEnv *env, jobject thiz) {
    // 预留: 初始化 ffmpeg 播放器实例
    LOGI("nativeInit");
    PlayerContext *ctx = new PlayerContext();
    print_protocols();
    print_input_formats();
    env->GetJavaVM(&ctx->javaVM);
    ctx->javaPlayerObj = env->NewGlobalRef(thiz);
    cacheJavaMethods(env, thiz);
    return reinterpret_cast<jlong>(ctx);
}

JNIEXPORT void JNICALL
Java_com_example_androidplayer_1ffmprg_FFmpegPlayer_nativeSetSurface(JNIEnv *env, jobject thiz, jlong handle, jobject surface) {
    // 预留: 设置 Surface
    LOGI("nativeSetSurface");
    PlayerContext *ctx = reinterpret_cast<PlayerContext*>(handle);
    if(ctx->native_window){
        ANativeWindow_release(ctx->native_window);
        ctx->native_window = nullptr;
    }
    if(surface){
        ctx->native_window = ANativeWindow_fromSurface(env,surface);
    }
}

JNIEXPORT void JNICALL
Java_com_example_androidplayer_1ffmprg_FFmpegPlayer_nativePlay(JNIEnv *env, jobject thiz, jlong handle, jstring url) {
    // 预留: 开始播放
    LOGI("nativePlay");
    PlayerContext *ctx = reinterpret_cast<PlayerContext *>(handle);
    if (!ctx) return;
    stopAllThreads(ctx);
    clearAllQueues(ctx);
    releaseAllCodecs(ctx);

    ctx->stop = false;
    const char *c_url = env->GetStringUTFChars(url, nullptr);

    // 打开输入
    avformat_network_init();

    AVDictionary* opts = nullptr;
    av_dict_set(&opts, "timeout", "5000000", 0); // 5秒超时
    av_dict_set(&opts, "reconnect", "1", 0);
    av_dict_set(&opts, "reconnect_streamed", "1", 0);
    av_dict_set(&opts, "reconnect_delay_max", "2", 0);
// HTTP-FLV 特别注意 keep-alive
    av_dict_set(&opts, "http_persistent", "1", 0);
    av_dict_set(&opts, "multiple_requests", "1", 0);

    if (avformat_open_input(&ctx->fmt_ctx, c_url, nullptr, &opts) < 0) {
        LOGE("Failed to open input: %s", c_url);
        env->ReleaseStringUTFChars(url, c_url);
        av_dict_free(&opts);
        return;
    }
    av_dict_free(&opts);
    if (avformat_find_stream_info(ctx->fmt_ctx, nullptr) < 0) {
        LOGE("Failed to find stream info");
        env->ReleaseStringUTFChars(url, c_url);
        return;
    }
    // 查找音视频流
    for (unsigned i = 0; i < ctx->fmt_ctx->nb_streams; i++) {
        AVCodecParameters *codecpar = ctx->fmt_ctx->streams[i]->codecpar;
        if (codecpar->codec_type == AVMEDIA_TYPE_VIDEO && ctx->video_stream_index == -1) {
            ctx->video_stream_index = i;
            AVCodec *codec = avcodec_find_decoder(codecpar->codec_id);
            ctx->video_codec_ctx = avcodec_alloc_context3(codec);
            avcodec_parameters_to_context(ctx->video_codec_ctx, codecpar);
            avcodec_open2(ctx->video_codec_ctx, codec, nullptr);
        } else if (codecpar->codec_type == AVMEDIA_TYPE_AUDIO && ctx->audio_stream_index == -1) {
            ctx->audio_stream_index = i;
            AVCodec *codec = avcodec_find_decoder(codecpar->codec_id);
            ctx->audio_codec_ctx = avcodec_alloc_context3(codec);
            avcodec_parameters_to_context(ctx->audio_codec_ctx, codecpar);
            avcodec_open2(ctx->audio_codec_ctx, codec, nullptr);
        }
    }
    env->ReleaseStringUTFChars(url, c_url);

    // 启动线程
    ctx->demuxThread = std::thread(demux_thread, ctx);
    if (ctx->audio_codec_ctx) ctx->audioThread = std::thread(audio_thread, ctx);
    if (ctx->video_codec_ctx) ctx->videoThread = std::thread(video_thread, ctx);
}

JNIEXPORT void JNICALL
Java_com_example_androidplayer_1ffmprg_FFmpegPlayer_nativePause(JNIEnv *env, jobject thiz, jlong handle) {
    // 预留: 暂停播放
    LOGI("nativePause");
    PlayerContext *ctx = reinterpret_cast<PlayerContext*>(handle);
    if(ctx){
        ctx->playing = false;
    }
}

JNIEXPORT void JNICALL
Java_com_example_androidplayer_1ffmprg_FFmpegPlayer_nativeResume(JNIEnv *env, jobject thiz, jlong handle) {
    // 预留: 暂停播放
    LOGI("nativeResume");
    PlayerContext *ctx = reinterpret_cast<PlayerContext*>(handle);
    if(ctx){
        ctx->playing = true;
        ctx->cv.notify_all();
    }
}

JNIEXPORT void JNICALL
Java_com_example_androidplayer_1ffmprg_FFmpegPlayer_nativeStop(JNIEnv *env, jobject thiz, jlong handle) {
    // 预留: 停止播放
    LOGI("nativeStop");
    PlayerContext *ctx = reinterpret_cast<PlayerContext *>(handle);
    if (!ctx) return;
    stopAllThreads(ctx);
    clearAllQueues(ctx);
    releaseAllCodecs(ctx);
}

JNIEXPORT void JNICALL
Java_com_example_androidplayer_1ffmprg_FFmpegPlayer_nativeRelease(JNIEnv *env, jobject thiz, jlong handle) {
    // 预留: 释放资源
    LOGI("nativeRelease");
    PlayerContext *ctx = reinterpret_cast<PlayerContext *>(handle);
    if (!ctx) return;
    stopAllThreads(ctx);
    clearAllQueues(ctx);
    releaseAllCodecs(ctx);

    if (ctx->native_window) {
        ANativeWindow_release(ctx->native_window);
        ctx->native_window = nullptr;
    }
    if (ctx->javaPlayerObj) {
        env->DeleteGlobalRef(ctx->javaPlayerObj);
        ctx->javaPlayerObj = nullptr;
    }
    delete ctx;
}

// 查找下一个起始码（返回相对offset，找不到返回-1）
int find_start_code(const uint8_t* buf, int offset, int buf_size) {
    for (int i = offset; i + 3 < buf_size; ++i) {
        if (buf[i] == 0x00 && buf[i+1] == 0x00) {
            if (buf[i+2] == 0x01) return i; // 3字节
            if (i + 3 < buf_size && buf[i+2] == 0x00 && buf[i+3] == 0x01) return i; // 4字节
        }
    }
    return -1;
}

JNIEXPORT void JNICALL
Java_com_example_androidplayer_1ffmprg_ZeroCopyPlayer_nativeStartDemux(JNIEnv *env, jobject thiz, jstring url_, jobject buffer) {
    LOGI("[HardWare] 3. StartDemux");
    const char *url = env->GetStringUTFChars(url_, 0);
    uint8_t *directBuffer = (uint8_t *)env->GetDirectBufferAddress(buffer);
    jclass clazz = env->GetObjectClass(thiz);
    jmethodID onFrameAvailableMethod = env->GetMethodID(clazz, "onFrameAvailable", "(IJ)V");
    jmethodID onVideoInfo = env->GetMethodID(clazz, "onVideoInfo", "(Ljava/lang/String;II)V");
    jmethodID setSpsDataMethod = env->GetMethodID(clazz, "setSpsDataWithStartCode", "([B)V");
    jmethodID setPpsDataMethod = env->GetMethodID(clazz, "setPpsDataWithStartCode", "([B)V");
    jmethodID onAudioInfo = env->GetMethodID(clazz, "onAudioInfo", "(Ljava/lang/String;II[B)V");
    jmethodID onAudioFrame = env->GetMethodID(clazz, "onAudioFrame", "([BJ)V");
    std::vector<uint8_t> sps_data, pps_data;
    AVBSFContext* bsf_ctx = nullptr;

    bool got_idr = false;
    // ... FFmpeg解复用，找到视频流 ...
    AVFormatContext *fmt_ctx = nullptr;
    AVDictionary* opts = nullptr;
//    av_dict_set(&opts, "timeout", "5000000", 0); // 5秒超时
//    av_dict_set(&opts, "reconnect", "1", 0);
//    av_dict_set(&opts, "reconnect_streamed", "1", 0);
//    av_dict_set(&opts, "reconnect_delay_max", "2", 0);
// HTTP-FLV 特别注意 keep-alive
    av_dict_set(&opts, "http_persistent", "1", 0);
    av_dict_set(&opts, "multiple_requests", "1", 0);

    avformat_open_input(&fmt_ctx, url, nullptr, &opts);
    av_dict_free(&opts);

    avformat_find_stream_info(fmt_ctx, nullptr);
    int video_stream_index = -1;
    int audio_stream_index = -1;
    for (int i = 0; i < fmt_ctx->nb_streams; i++) {
        if (fmt_ctx->streams[i]->codecpar->codec_type == AVMEDIA_TYPE_VIDEO) {
            video_stream_index = i;
        }else if(fmt_ctx->streams[i]->codecpar->codec_type == AVMEDIA_TYPE_AUDIO){
            audio_stream_index = i;
        }
    }

    if (audio_stream_index >= 0) {
        AVCodecParameters* audioPar = fmt_ctx->streams[audio_stream_index]->codecpar;
        const char* mime = nullptr;
        if (audioPar->codec_id == AV_CODEC_ID_AAC) {
            mime = "audio/mp4a-latm";
        } else if (audioPar->codec_id == AV_CODEC_ID_MP3) {
            mime = "audio/mpeg";
        }
        // csd-0
        jbyteArray jCsd0 = nullptr;
        if (audioPar->extradata && audioPar->extradata_size > 0) {
            jCsd0 = env->NewByteArray(audioPar->extradata_size);
            env->SetByteArrayRegion(jCsd0, 0, audioPar->extradata_size, (jbyte*)audioPar->extradata);
        }
        jstring jMime = env->NewStringUTF(mime ? mime : "");
        env->CallVoidMethod(thiz, onAudioInfo, jMime, audioPar->sample_rate, audioPar->channels, jCsd0);
        env->DeleteLocalRef(jMime);
        if (jCsd0) env->DeleteLocalRef(jCsd0);
    }

    int width = fmt_ctx->streams[video_stream_index]->codecpar->width;
    int height = fmt_ctx->streams[video_stream_index]->codecpar->height;
    jstring jMime = env->NewStringUTF("video/avc");
    env->CallVoidMethod(thiz, onVideoInfo, jMime, width, height);
    env->DeleteLocalRef(jMime);

    const AVBitStreamFilter* filter = av_bsf_get_by_name("h264_mp4toannexb");
    if (!filter) {
        LOGE("[HardWare] Cannot find h264_mp4toannexb filter!");
        return;
    }
    av_bsf_alloc(filter, &bsf_ctx);
    avcodec_parameters_copy(bsf_ctx->par_in, fmt_ctx->streams[video_stream_index]->codecpar);
    av_bsf_init(bsf_ctx);

    AVPacket pkt;
    LOGI("[HardWare-demuxer] 3.1 start read av frame");
    int ret=-1;
    while (true) {
        ret = av_read_frame(fmt_ctx, &pkt);
        if(ret < 0) break;
        if (pkt.stream_index == video_stream_index) {
            LOGI("[HardWare-demuxer] 3.2 pkt.size: %d, pkt.pts: %ld, pkt.stream_index: %d", pkt.size, pkt.pts, pkt.stream_index);
            // 送入 bitstream filter
            if(av_bsf_send_packet(bsf_ctx, &pkt) != 0){
                av_packet_unref(&pkt);
                continue;
            }
            AVPacket filtered_pkt;
            while (av_bsf_receive_packet(bsf_ctx, &filtered_pkt) == 0) {
                // 遍历 filtered_pkt.data，分割所有 NALU
                uint8_t* buf = filtered_pkt.data;
                int buf_size = filtered_pkt.size;
                int pos = 0;
                while (pos < buf_size) {
                    // 找下一个 start code
                    int start = find_start_code(buf, pos, buf_size);
                    if (start < 0) break;
                    int start_code_len = (buf[start+2] == 0x01) ? 3 : 4;
                    int nalu_start = start + start_code_len;
                    int next = find_start_code(buf, start + start_code_len, buf_size);
                    int nalu_size = (next >= 0 ? next : buf_size) - start;
                    if (nalu_size <= start_code_len) {
                        pos = (next >= 0 ? next : buf_size);
                        continue;
                    }
                    if (nalu_start >= buf_size) break; // 防止越界
                    uint8_t nalu_type = buf[nalu_start] & 0x1F;
                    LOGI("[HardWare-demuxer] 3.3 NALU found: start_code_len=%d, nalu_type=%d, size=%d, pts=%ld", start_code_len, nalu_type, nalu_size, filtered_pkt.pts);

                    // 处理 NALU
                    if (nalu_type == 7) {
                        LOGI("[HardWare-demuxer] 3.4 SPS found");
                        sps_data.assign(buf + start, buf + start + nalu_size);
                        // 调用 Java 方法设置 SPS 数据
                        jbyteArray jSpsData = env->NewByteArray(nalu_size);
                        env->SetByteArrayRegion(jSpsData, 0, nalu_size, (jbyte*)(buf + start));
                        env->CallVoidMethod(thiz, setSpsDataMethod, jSpsData);
                        env->DeleteLocalRef(jSpsData);
                    } else if(nalu_type == 8){
                        LOGI("[HardWare-demuxer] 3.4 PPS found");
                        pps_data.assign(buf + start, buf + start + nalu_size);
                        // 调用 Java 方法设置 PPS 数据
                        jbyteArray jPpsData = env->NewByteArray(nalu_size);
                        env->SetByteArrayRegion(jPpsData, 0, nalu_size, (jbyte*)(buf + start));
                        env->CallVoidMethod(thiz, setPpsDataMethod, jPpsData);
                        env->DeleteLocalRef(jPpsData);
                    } else if (nalu_type == 5) {
                        LOGI("[HardWare-demuxer] 3.4 I frame found");
                        got_idr = true;
                        std::vector<uint8_t> frame;
                        if (!sps_data.empty()) frame.insert(frame.end(), sps_data.begin(), sps_data.end());
                        if (!pps_data.empty()) frame.insert(frame.end(), pps_data.begin(), pps_data.end());
                        frame.insert(frame.end(), buf + start, buf + start + nalu_size);
                        memcpy(directBuffer, frame.data(), frame.size());
                        env->CallVoidMethod(thiz, onFrameAvailableMethod, (jint)frame.size(), (jlong)filtered_pkt.pts);
                    } else if (nalu_type == 1) {
                        LOGI("[HardWare-demuxer] 3.4 非 I frame found");
                        if (got_idr) {
                            memcpy(directBuffer, buf + start, nalu_size);
                            env->CallVoidMethod(thiz, onFrameAvailableMethod, (jint)nalu_size, (jlong)filtered_pkt.pts);
                        }
                    }
                    pos = (next >= 0 ? next : buf_size);
                }
                av_packet_unref(&filtered_pkt);
            }
        }else if(pkt.stream_index == audio_stream_index){
            LOGI("[HardWare-demuxer] 3.2 pkt.size: %d, pkt.pts: %ld, pkt.stream_index: %d", pkt.size, pkt.pts, pkt.stream_index);
            // 直接将裸流送到 Java
            jbyteArray jAudioData = env->NewByteArray(pkt.size);
            env->SetByteArrayRegion(jAudioData, 0, pkt.size, (jbyte*)pkt.data);
            env->CallVoidMethod(thiz, onAudioFrame, jAudioData, (jlong)pkt.pts);
            env->DeleteLocalRef(jAudioData);

        }
        av_packet_unref(&pkt);
    }
    LOGI("[HardWare-demuxer] 3.5 stop read av frame,ret: %s", av_err2str(ret));
    if (bsf_ctx) {
        av_bsf_free(&bsf_ctx);
    }
    avformat_close_input(&fmt_ctx);
    env->ReleaseStringUTFChars(url_, url);
}

} 