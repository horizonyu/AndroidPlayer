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
#include <libavcodec/bsf.h>
#include <libswscale/swscale.h>
#include <libswresample/swresample.h>
#include <libavutil/imgutils.h>
#include "libavutil/time.h"
#include <libavutil/channel_layout.h>
#include <libavfilter/avfilter.h>
#include <libavfilter/buffersrc.h>
#include <libavfilter/buffersink.h>
}

#define LOG_TAG "FFmpegPlayerJNI"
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
    // 速度控制
    std::atomic<float> playback_speed{1.0f};
    std::atomic<bool> speed_changed{false};
    std::atomic<bool> video_baseline_reset{false};
    std::atomic<int64_t> audio_pts_offset_us{0};
    std::atomic<bool> audio_ready{false};
    // 基于墙钟的视频渲染调度基准
    std::atomic<int64_t> video_start_pts_us{-1};
    std::atomic<int64_t> wall_start_us{0};
    // JNI
    JavaVM *javaVM = nullptr;
    jobject javaPlayerObj = nullptr; // 全局引用
    // bitstream filter for H264/HEVC MP4/FLV to AnnexB
    AVBSFContext *video_bsf = nullptr;
    std::atomic<bool> video_wait_key{true};
};

static jmethodID g_initAudioTrack = nullptr;
static jmethodID g_playPCM = nullptr;
static jmethodID g_updateOsd = nullptr;
static jmethodID g_setVideoSize = nullptr;
static jmethodID g_getAudioPlayedUs = nullptr;

void cacheJavaMethods(JNIEnv* env, jobject thiz) {
    jclass clazz = env->GetObjectClass(thiz);
    g_initAudioTrack = env->GetMethodID(clazz, "initAudioTrack", "(II)V");
    g_playPCM = env->GetMethodID(clazz, "playPCM", "([BI)V");
    g_updateOsd = env->GetMethodID(clazz, "updateOsd", "(Ljava/lang/String;)V");
    g_setVideoSize = env->GetMethodID(clazz, "setVideoSize", "(II)V");
    g_getAudioPlayedUs = env->GetMethodID(clazz, "getAudioPlayedUs", "()J");
}

// demux 线程
void demux_thread(PlayerContext* ctx) {
    AVPacket* pkt = av_packet_alloc();
    int64_t last_report_s = av_gettime_relative() / 1000000;
    int audio_pkts = 0, video_pkts = 0, other_pkts = 0;
    while (!ctx->stop) {
        if (av_read_frame(ctx->fmt_ctx, pkt) >= 0) {
            AVPacket* pkt_copy = av_packet_alloc();
            av_packet_ref(pkt_copy, pkt);
            if (pkt->stream_index == ctx->audio_stream_index) {
                ctx->audioQueue.push(pkt_copy);
                audio_pkts++;
            } else if (pkt->stream_index == ctx->video_stream_index) {
                ctx->videoQueue.push(pkt_copy);
                video_pkts++;
                if (pkt->flags & AV_PKT_FLAG_KEY) {
                    // 标记关键帧（便于判断是否等到了 I 帧）
                }
            } else {
                av_packet_free(&pkt_copy);
                other_pkts++;
            }
            av_packet_unref(pkt);
            int64_t now_s = av_gettime_relative() / 1000000;
            if (now_s - last_report_s >= 1) {
                LOGI("demux stat: a=%d v=%d o=%d", audio_pkts, video_pkts, other_pkts);
                audio_pkts = video_pkts = other_pkts = 0;
                last_report_s = now_s;
            }
        } else {
            LOGE("av_read_frame EOF or error");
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
    LOGI("audio_thread start");

    AVFrame *audio_frame = av_frame_alloc();
    AVFrame *filt_frame = av_frame_alloc();
    int out_channels = 0, out_sample_rate = 0;
    bool audio_inited = false;
    int64_t next_in_pts = 0; // unit: 1/sample_rate
    float active_speed = 1.0f; // 与当前滤镜一致的速度

    // filter graph related
    AVFilterGraph *af_graph = nullptr;
    AVFilterContext *abuffer_ctx = nullptr;
    AVFilterContext *atempo_ctx = nullptr;
    AVFilterContext *aformat_ctx = nullptr;
    AVFilterContext *abuffersink_ctx = nullptr;

    auto free_filter_graph = [&]() {
        if (af_graph) {
            avfilter_graph_free(&af_graph);
            af_graph = nullptr;
            abuffer_ctx = nullptr;
            atempo_ctx = nullptr;
            aformat_ctx = nullptr;
            abuffersink_ctx = nullptr;
        }
    };

    auto build_filter_graph = [&](float speed, const AVCodecContext *dec_ctx, AVRational in_time_base) -> int {
        free_filter_graph();
        af_graph = avfilter_graph_alloc();
        if (!af_graph) return AVERROR(ENOMEM);
        // abuffer -> atempo(tempo=speed) -> aformat(S16) -> abuffersink
        // abuffer
        const AVFilter *abuffer = avfilter_get_by_name("abuffer");
        const AVFilter *atempo = avfilter_get_by_name("atempo");
        const AVFilter *aformat = avfilter_get_by_name("aformat");
        const AVFilter *abuffersink = avfilter_get_by_name("abuffersink");
        if (!abuffer || !atempo || !aformat || !abuffersink) return AVERROR_FILTER_NOT_FOUND;

        char ch_layout_str[64];
        uint64_t ch_layout = dec_ctx->channel_layout;
        if (ch_layout == 0) {
            ch_layout = av_get_default_channel_layout(dec_ctx->channels);
        }
        av_get_channel_layout_string(ch_layout_str, sizeof(ch_layout_str), dec_ctx->channels, ch_layout);

        char args[256];
        // 使用流的实际时基，而不是强制设置为 1/sample_rate
        snprintf(args, sizeof(args),
                 "time_base=%d/%d:sample_rate=%d:sample_fmt=%s:channel_layout=%s",
                 in_time_base.num, in_time_base.den,
                 dec_ctx->sample_rate,
                 av_get_sample_fmt_name(dec_ctx->sample_fmt),
                 ch_layout_str);

        int ret = avfilter_graph_create_filter(&abuffer_ctx, abuffer, "src", args, nullptr, af_graph);
        if (ret < 0) return ret;

        // atempo (0.5~2.0 per instance)
        char tempo_args[32];
        if (speed < 0.5f) speed = 0.5f;
        if (speed > 2.0f) speed = 2.0f;
        snprintf(tempo_args, sizeof(tempo_args), "tempo=%f", speed);
        ret = avfilter_graph_create_filter(&atempo_ctx, atempo, "atempo", tempo_args, nullptr, af_graph);
        if (ret < 0) return ret;

        // aformat to s16 for AudioTrack
        char aformat_args[128];
        snprintf(aformat_args, sizeof(aformat_args), "sample_fmts=%s:channel_layouts=%s:sample_rates=%d",
                 av_get_sample_fmt_name(AV_SAMPLE_FMT_S16), ch_layout_str, dec_ctx->sample_rate);
        ret = avfilter_graph_create_filter(&aformat_ctx, aformat, "aformat", aformat_args, nullptr, af_graph);
        if (ret < 0) return ret;

        ret = avfilter_graph_create_filter(&abuffersink_ctx, abuffersink, "sink", nullptr, nullptr, af_graph);
        if (ret < 0) return ret;

        // link: abuffer -> atempo -> aformat -> sink
        if ((ret = avfilter_link(abuffer_ctx, 0, atempo_ctx, 0)) < 0) return ret;
        if ((ret = avfilter_link(atempo_ctx, 0, aformat_ctx, 0)) < 0) return ret;
        if ((ret = avfilter_link(aformat_ctx, 0, abuffersink_ctx, 0)) < 0) return ret;

        ret = avfilter_graph_config(af_graph, nullptr);
        return ret;
    };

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
                // (re)build filters and AudioTrack when first frame or speed changed
                if (!audio_inited || ctx->speed_changed.load(std::memory_order_relaxed)) {
                    out_channels = ctx->audio_codec_ctx->channels;
                    out_sample_rate = ctx->audio_codec_ctx->sample_rate;
                    float speed = ctx->playback_speed.load(std::memory_order_relaxed);
                    // 使用音频流的实际时基，确保与视频时基兼容
                    AVRational in_tb = ctx->fmt_ctx->streams[ctx->audio_stream_index]->time_base;
                    if (build_filter_graph(speed, ctx->audio_codec_ctx, in_tb) < 0) {
                        LOGE("build_filter_graph failed, speed=%.2f sr=%d ch=%d", speed, out_sample_rate, out_channels);
                    } else {
                        // 速度切换时，将音频时钟平移，避免瞬态跳变导致视频不同步
                        int64_t old_audio_us = ctx->audio_clock_us.load(std::memory_order_relaxed);
                        env->CallVoidMethod(ctx->javaPlayerObj, g_initAudioTrack, out_sample_rate, out_channels);
                        audio_inited = true;
                        ctx->speed_changed.store(false, std::memory_order_relaxed);
                        next_in_pts = 0; // 重置 pts 计数
                        ctx->audio_pts_offset_us.store(old_audio_us, std::memory_order_relaxed);
                        active_speed = speed;
                        LOGI("audio filter ready, speed=%.2f, time_base=%d/%d", speed, in_tb.num, in_tb.den);
                    }
                }

                // push decoded frame into filter graph
                // 使用解码后的原始 PTS，保持与流时基一致
                if (audio_frame->pts != AV_NOPTS_VALUE) {
                    // 如果原始帧有 PTS，直接使用
                    LOGI("audio frame pts=%lld, time_base=%d/%d", (long long)audio_frame->pts, 
                         ctx->fmt_ctx->streams[ctx->audio_stream_index]->time_base.num,
                         ctx->fmt_ctx->streams[ctx->audio_stream_index]->time_base.den);
                } else {
                    // 如果没有 PTS，使用样本计数（需要转换为流时基）
                    AVRational stream_tb = ctx->fmt_ctx->streams[ctx->audio_stream_index]->time_base;
                    audio_frame->pts = av_rescale_q(next_in_pts, (AVRational){1, out_sample_rate}, stream_tb);
                    next_in_pts += audio_frame->nb_samples;
                }
                
                int ret = av_buffersrc_add_frame(abuffer_ctx, audio_frame);
                if (ret < 0) {
                    LOGE("abuffersrc add frame failed: %d", ret);
                    av_frame_unref(audio_frame);
                    continue;
                }
                av_frame_unref(audio_frame);

                // pull filtered frames; there may be 0..n frames
                while (true) {
                    ret = av_buffersink_get_frame(abuffersink_ctx, filt_frame);
                    if (ret == AVERROR(EAGAIN) || ret == AVERROR_EOF) {
                        break;
                    }
                    if (ret < 0) {
                        LOGE("abuffersink get frame failed: %d", ret);
                        break;
                    }

                    // 使用过滤后帧的 PTS 来更新音频时钟，确保与视频时基一致
                    if (filt_frame->pts != AV_NOPTS_VALUE) {
                        // 将过滤后帧的 PTS 转换为微秒，然后乘以速度
                        AVRational stream_tb = ctx->fmt_ctx->streams[ctx->audio_stream_index]->time_base;
                        int64_t frame_duration_us = av_rescale_q(filt_frame->nb_samples, (AVRational){1, out_sample_rate}, (AVRational){1, 1000000});
                        int64_t media_duration_us = (int64_t)(frame_duration_us * active_speed);
                        
                        // 计算这一帧在媒体时间中的持续时间
                        int64_t new_audio = ctx->audio_clock_us.fetch_add(media_duration_us, std::memory_order_relaxed) + media_duration_us;
                        ctx->audio_ready.store(true, std::memory_order_relaxed);
                        LOGI("audio out nb=%d sr=%d sp=%.2f, media_duration=%lld, clock+=%lld => %lld", 
                             filt_frame->nb_samples, out_sample_rate, active_speed, (long long)media_duration_us, (long long)media_duration_us, (long long)new_audio);
                    } else {
                        // 如果没有 PTS，回退到原来的计算方式
                        int64_t delta_us = (int64_t)filt_frame->nb_samples * 1000000LL / (int64_t)out_sample_rate;
                        delta_us = (int64_t)(delta_us * active_speed);
                        int64_t new_audio = ctx->audio_clock_us.fetch_add(delta_us, std::memory_order_relaxed) + delta_us;
                        ctx->audio_ready.store(true, std::memory_order_relaxed);
                        LOGI("audio out nb=%d sr=%d sp=%.2f, clock+=%lld => %lld (fallback)", filt_frame->nb_samples, out_sample_rate, active_speed, (long long)delta_us, (long long)new_audio);
                    }

                    int bytes_per_sample = av_get_bytes_per_sample(AV_SAMPLE_FMT_S16);
                    int channels = filt_frame->channels > 0 ? filt_frame->channels : out_channels;
                    int pcm_size = filt_frame->nb_samples * channels * bytes_per_sample;
                    jbyteArray pcmArray = env->NewByteArray(pcm_size);
                    // s16 interleaved assumed
                    env->SetByteArrayRegion(pcmArray, 0, pcm_size, (jbyte*)filt_frame->data[0]);
                    env->CallVoidMethod(ctx->javaPlayerObj, g_playPCM, pcmArray, pcm_size);
                    env->DeleteLocalRef(pcmArray);
                    av_frame_unref(filt_frame);
                }
            }
        }
        av_packet_free(&pkt);
    }
    free_filter_graph();
    av_frame_free(&audio_frame);
    av_frame_free(&filt_frame);
    ctx->javaVM->DetachCurrentThread();
}

// 视频线程
static int frame_count = 0;
static int64_t last_fps_time = 0;
static float current_fps = 0.0f;
static bool video_size_set = false;
void render_frame(ANativeWindow *window, AVFrame *frame, int width, int height) {
    if (!window || !frame) return;
    ANativeWindow_setBuffersGeometry(window, width, height, WINDOW_FORMAT_RGBA_8888);
    ANativeWindow_Buffer buffer;
    if (ANativeWindow_lock(window, &buffer, nullptr) == 0) {
        uint8_t *dst = (uint8_t *)buffer.bits;
        int dstStride = buffer.stride * 4;
        int srcStride = frame->linesize[0];
        int bytesPerLine = srcStride < dstStride ? srcStride : dstStride;
        for (int h = 0; h < height; h++) {
            memcpy(dst + h * dstStride, frame->data[0] + h * srcStride, bytesPerLine);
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
    ctx->video_start_pts_us.store(-1, std::memory_order_relaxed);
    ctx->wall_start_us.store(0, std::memory_order_relaxed);
    sws_ctx = sws_getContext(width, height, ctx->video_codec_ctx->pix_fmt,
                             width, height, AV_PIX_FMT_RGBA,
                             SWS_BILINEAR, nullptr, nullptr, nullptr);
    int numBytes = av_image_get_buffer_size(AV_PIX_FMT_RGBA, width, height, 1);
    buffer = (uint8_t *)av_malloc(numBytes * sizeof(uint8_t));
    av_image_fill_arrays(rgba_frame->data, rgba_frame->linesize, buffer, AV_PIX_FMT_RGBA, width, height, 1);

    LOGI("video_thread start");
    while (!ctx->stop) {
        AVPacket* pkt = ctx->videoQueue.pop();
        if (!pkt) { LOGE("videoQueue pop null (stop=%d)", (int)ctx->stop.load()); break; }
        {
            std::unique_lock<std::mutex> lock(ctx->mtx);
            ctx->cv.wait(lock, [&] { return ctx->playing || ctx->stop; });
            if (ctx->stop) break;
        }

        int send = 0;
        AVPacket *use_pkt = pkt;
        // 对 H264/HEVC 等需要的情况使用 annexb 过滤（适配 FLV/MP4 网络流）
        if (ctx->video_bsf) {
            int push = av_bsf_send_packet(ctx->video_bsf, pkt);
            if (push == 0) {
                int pull = av_bsf_receive_packet(ctx->video_bsf, pkt);
                if (pull == 0) {
                    use_pkt = pkt;
                } else if (pull == AVERROR(EAGAIN)) {
                    // 过滤器还未输出，继续读取
                    av_packet_free(&pkt);
                    continue;
                } else {
                    LOGE("av_bsf_receive_packet failed: %d", pull);
                }
            } else {
                LOGE("av_bsf_send_packet failed: %d", push);
            }
        }
        send = avcodec_send_packet(ctx->video_codec_ctx, use_pkt);
        if (send != 0) {
            LOGE("avcodec_send_packet(video) failed: %d", send);
        }
        if (send == 0) {
            int recv_ret = 0;
            while ((recv_ret = avcodec_receive_frame(ctx->video_codec_ctx, frame)) == 0) {
                if (ctx->video_wait_key.load(std::memory_order_relaxed)) {
                    if (frame->key_frame) {
                        ctx->video_wait_key.store(false, std::memory_order_relaxed);
                        LOGI("first key frame received");
                    } else {
                        LOGI("drop non-key frame before first key");
                        av_frame_unref(frame);
                        continue;
                    }
                }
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
                int64_t diff_us = 0;
                // 音视频同步处理（以音频时钟为主，速度变化后自动跟随）
                if (frame->pts != AV_NOPTS_VALUE) {
                    int64_t video_pts_us = av_rescale_q(frame->pts, ctx->fmt_ctx->streams[ctx->video_stream_index]->time_base, {1, 1000000});
                    int64_t audio_pts_us = ctx->audio_clock_us.load(std::memory_order_relaxed);
                    diff_us = video_pts_us - audio_pts_us;

                    float sp = ctx->playback_speed.load(std::memory_order_relaxed);
                    char osd[200];
                    snprintf(osd, sizeof(osd), "FPS: %.1f  Bitrate: %d kbps  AV-PTS: %.1f ms  Speed: %.1fx", current_fps, bitrate_kbps, diff_us / 1000.0, sp);
                    JNIEnv *env = nullptr;
                    ctx->javaVM->AttachCurrentThread(&env, nullptr);
                    jstring jOsd = env->NewStringUTF(osd);
                    env->CallVoidMethod(ctx->javaPlayerObj, g_updateOsd, jOsd);
                    env->DeleteLocalRef(jOsd);
                    LOGI("render video frame diff_us=%ld AV_SYNC_THRESHOLD_US=%ld", diff_us, AV_SYNC_THRESHOLD_US);

                    // 智能同步策略：根据音频状态和差值大小决定同步方式
                    if (ctx->audio_stream_index < 0) {
                        // 无音轨，直接渲染
                        LOGI("no audio track, render directly");
                    } else if (!ctx->audio_ready.load(std::memory_order_relaxed)) {
                        // 音频未就绪，等待音频时钟建立
                        LOGI("audio not ready, wait for audio clock");
                        std::this_thread::sleep_for(std::chrono::milliseconds(10)); // 短暂等待
                        continue;
                    } else if (abs(diff_us) > 5000000) { // 差值超过5秒，时钟严重不同步
                        LOGI("severe clock desync: diff_us=%lld, reset audio clock", (long long)diff_us);
                        // 重置音频时钟到视频时钟附近
                        ctx->audio_clock_us.store(video_pts_us, std::memory_order_relaxed);
                        diff_us = 0;
                    } else if (abs(diff_us) > 1000000) { // 差值超过1秒，跳过同步
                        LOGI("large diff_us=%lld, skip sync", (long long)diff_us);
                    } else if (diff_us > AV_SYNC_THRESHOLD_US) { // 视频比音频快
                        std::this_thread::sleep_for(std::chrono::microseconds(diff_us));
                    } else if (diff_us < -AV_SYNC_THRESHOLD_US) { // 视频比音频慢
                        continue; // 丢帧追赶
                    }
                }
                LOGI("start render frame_count=%d", frame_count);
                sws_scale(sws_ctx, frame->data, frame->linesize, 0, height,
                          rgba_frame->data, rgba_frame->linesize);
                render_frame(ctx->native_window, rgba_frame, width, height);
                LOGI("render video frame pts_us=%lld diff=%lld", (long long)av_rescale_q(frame->pts, ctx->fmt_ctx->streams[ctx->video_stream_index]->time_base, (AVRational){1,1000000}), (long long)diff_us);
            }
            if (recv_ret == AVERROR(EAGAIN)) {
                LOGI("video decoder needs more packets (EAGAIN)");
            } else if (recv_ret == AVERROR_EOF) {
                LOGI("video decoder EOF");
            } else if (recv_ret < 0) {
                LOGE("avcodec_receive_frame(video) failed: %d", recv_ret);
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
    if (ctx->video_bsf) { av_bsf_free(&ctx->video_bsf); }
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
    video_size_set = false;
    // 重置音频时钟与偏移，确保每次播放从 0 起算
    ctx->audio_clock_us.store(0, std::memory_order_relaxed);
    ctx->audio_pts_offset_us.store(0, std::memory_order_relaxed);
    ctx->speed_changed.store(true, std::memory_order_relaxed);
    ctx->video_start_pts_us.store(-1, std::memory_order_relaxed);
    ctx->wall_start_us.store(0, std::memory_order_relaxed);
    const char *c_url = env->GetStringUTFChars(url, nullptr);

    // 打开输入
    avformat_network_init();
    if (avformat_open_input(&ctx->fmt_ctx, c_url, nullptr, nullptr) < 0) {
        LOGE("Failed to open input: %s", c_url);
        env->ReleaseStringUTFChars(url, c_url);
        return;
    }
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
            
            // 记录视频流时基信息
            AVRational video_tb = ctx->fmt_ctx->streams[i]->time_base;
            LOGI("video stream %d: codec=%s, time_base=%d/%d, width=%d, height=%d", 
                 i, avcodec_get_name(codecpar->codec_id), video_tb.num, video_tb.den, 
                 codecpar->width, codecpar->height);
            
            // 若为 H264/H265 网络封装（如 FLV/MP4），准备 AnnexB bitstream filter
            const char *bsf_name = nullptr;
            if (codecpar->codec_id == AV_CODEC_ID_H264) {
                bsf_name = "h264_mp4toannexb";
            } else if (codecpar->codec_id == AV_CODEC_ID_HEVC) {
                bsf_name = "hevc_mp4toannexb";
            }
            if (bsf_name) {
                const AVBitStreamFilter *bsf = av_bsf_get_by_name(bsf_name);
                if (bsf && av_bsf_alloc(bsf, &ctx->video_bsf) == 0) {
                    if (avcodec_parameters_copy(ctx->video_bsf->par_in, codecpar) == 0) {
                        ctx->video_bsf->time_base_in = ctx->fmt_ctx->streams[i]->time_base;
                        if (av_bsf_init(ctx->video_bsf) != 0) {
                            LOGE("av_bsf_init %s failed", bsf_name);
                            av_bsf_free(&ctx->video_bsf);
                        } else {
                            LOGI("video bitstream filter enabled: %s", bsf_name);
                        }
                    } else {
                        av_bsf_free(&ctx->video_bsf);
                    }
                }
            }
        } else if (codecpar->codec_type == AVMEDIA_TYPE_AUDIO && ctx->audio_stream_index == -1) {
            ctx->audio_stream_index = i;
            AVCodec *codec = avcodec_find_decoder(codecpar->codec_id);
            ctx->audio_codec_ctx = avcodec_alloc_context3(codec);
            avcodec_parameters_to_context(ctx->audio_codec_ctx, codecpar);
            avcodec_open2(ctx->audio_codec_ctx, codec, nullptr);
            
            // 记录音频流时基信息
            AVRational audio_tb = ctx->fmt_ctx->streams[i]->time_base;
            LOGI("audio stream %d: codec=%s, time_base=%d/%d, sample_rate=%d, channels=%d", 
                 i, avcodec_get_name(codecpar->codec_id), audio_tb.num, audio_tb.den, 
                 codecpar->sample_rate, codecpar->channels);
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
Java_com_example_androidplayer_1ffmprg_FFmpegPlayer_nativeSetSpeed(JNIEnv *env, jobject thiz, jlong handle, jfloat speed) {
    LOGI("nativeSetSpeed: %f", speed);
    PlayerContext *ctx = reinterpret_cast<PlayerContext*>(handle);
    if (!ctx) return;
    if (speed < 0.5f) speed = 0.5f;
    if (speed > 2.0f) speed = 2.0f;
    ctx->playback_speed.store(speed, std::memory_order_relaxed);
    ctx->speed_changed.store(true, std::memory_order_relaxed);
    ctx->video_baseline_reset.store(true, std::memory_order_relaxed);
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

} 