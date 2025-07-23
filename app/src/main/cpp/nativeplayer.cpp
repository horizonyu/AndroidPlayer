#include <jni.h>
#include <android/native_window_jni.h>
#include <media/NdkMediaCodec.h>
#include <android/log.h>
#include <EGL/egl.h>
#include <GLES2/gl2.h>
#include <SLES/OpenSLES.h>
#include <SLES/OpenSLES_Android.h>
#include <thread>
#include <atomic>
#include <vector>
#include <string>
#include <cstring>
#include <fstream>
extern "C" {
#include <libavformat/avformat.h>
#include <libavcodec/avcodec.h>
#include <libavcodec/bsf.h>
}

#define LOGD(...) __android_log_print(ANDROID_LOG_DEBUG, "NativePlayer-yzh", __VA_ARGS__)

ANativeWindow* g_nativeWindow = nullptr;
std::thread* g_decodeThread = nullptr;
std::atomic<bool> g_running(false);

// EGL/OpenGL
EGLDisplay g_eglDisplay = EGL_NO_DISPLAY;
EGLSurface g_eglSurface = EGL_NO_SURFACE;
EGLContext g_eglContext = EGL_NO_CONTEXT;
int g_videoWidth = 0, g_videoHeight = 0;

// OpenSL ES
SLObjectItf engineObject = nullptr;
SLEngineItf engineEngine = nullptr;
SLObjectItf outputMixObject = nullptr;
SLObjectItf bqPlayerObject = nullptr;
SLPlayItf bqPlayerPlay = nullptr;
SLAndroidSimpleBufferQueueItf bqPlayerBufferQueue = nullptr;
int audioSampleRate = 0, audioChannels = 0;
std::vector<uint8_t> audioBuffer;
std::mutex audioMutex;
std::condition_variable audioCond;
bool audioReady = false;

const int AUDIO_BUFFER_SIZE = 8192 * 4;

// OpenGL shader/buffer/texture
const GLfloat VERTICES[] = {
        -1.0f, -1.0f, 1.0f, -1.0f, -1.0f, 1.0f, 1.0f, 1.0f
};
const GLfloat TEXCOORDS[] = {
        0.0f, 1.0f, 1.0f, 1.0f, 0.0f, 0.0f, 1.0f, 0.0f
};
const char* vShader =
        "attribute vec4 aPosition;\n"
        "attribute vec2 aTexCoord;\n"
        "varying vec2 vTexCoord;\n"
        "void main() {\n"
        "    gl_Position = aPosition;\n"
        "    vTexCoord = aTexCoord;\n"
        "}\n";

const char* fShader =
        "precision mediump float;\n"
        "varying vec2 vTexCoord;\n"
        "uniform sampler2D yTex;\n"
        "uniform sampler2D uvTex;\n"
        "void main() {\n"
        "     gl_FragColor = vec4(1.0, 1.0, 1.0, 1.0); \n"
        "}\n";
//const char* fShader =
//        "precision mediump float;\n"
//        "varying vec2 vTexCoord;\n"
//        "uniform sampler2D yTex;\n"
//        "uniform sampler2D uvTex;\n"
//        "void main() {\n"
//        "    float y = texture2D(yTex, vTexCoord).r;\n"
//        "    vec2 uv = texture2D(uvTex, vTexCoord).ra;\n"
//        "    float u = uv.x - 0.5;\n"
//        "    float v = uv.y - 0.5;\n"
//        "    float r = y + 1.402 * v;\n"
//        "    float g = y - 0.344 * u - 0.714 * v;\n"
//        "    float b = y + 1.772 * u;\n"
//        "    gl_FragColor = vec4(r, g, b, 1.0);\n"
//        "}\n";

// OpenGL工具
GLuint loadShader(GLenum type, const char* src) {
    GLuint shader = glCreateShader(type);
    glShaderSource(shader, 1, &src, nullptr);
    glCompileShader(shader);
    GLint compiled;
    glGetShaderiv(shader, GL_COMPILE_STATUS, &compiled);
    if (!compiled) {
        char log[1024];
        glGetShaderInfoLog(shader, sizeof(log), nullptr, log);
        LOGD("Shader compile error (%s): %s", type == GL_VERTEX_SHADER ? "vertex" : "fragment", log);
    } else {
        LOGD("Shader compiled successfully (%s)", type == GL_VERTEX_SHADER ? "vertex" : "fragment");
    }
    GLenum err = glGetError();
    if (err != GL_NO_ERROR) {
        LOGD("GL error after shader compile: 0x%x", err);
    }
    return shader;
}
GLuint createProgram(const char* vsrc, const char* fsrc) {
    GLuint vs = loadShader(GL_VERTEX_SHADER, vsrc);
    GLuint fs = loadShader(GL_FRAGMENT_SHADER, fsrc);
    GLuint prog = glCreateProgram();
    glAttachShader(prog, vs);
    glAttachShader(prog, fs);
    glLinkProgram(prog);
    GLint linked;
    glGetProgramiv(prog, GL_LINK_STATUS, &linked);
    if (!linked) {
        char log[1024];
        glGetProgramInfoLog(prog, sizeof(log), nullptr, log);
        LOGD("Program link error: %s", log);
    } else {
        LOGD("Program linked successfully");
    }
    glDeleteShader(vs);
    glDeleteShader(fs);
    GLenum err = glGetError();
    if (err != GL_NO_ERROR) {
        LOGD("GL error after program link: 0x%x", err);
    }
    return prog;
}

// EGL初始化
bool initEGL(ANativeWindow* window) {
    g_eglDisplay = eglGetDisplay(EGL_DEFAULT_DISPLAY);
    if (g_eglDisplay == EGL_NO_DISPLAY) {
        LOGD("eglGetDisplay failed!");
        return false;
    }
    if (!eglInitialize(g_eglDisplay, 0, 0)) {
        LOGD("eglInitialize failed!");
        g_eglDisplay = EGL_NO_DISPLAY;
        return false;
    }

    EGLint configAttribs[] = {
            EGL_RENDERABLE_TYPE, EGL_OPENGL_ES2_BIT,
            EGL_SURFACE_TYPE, EGL_WINDOW_BIT,
            EGL_RED_SIZE, 8, EGL_GREEN_SIZE, 8, EGL_BLUE_SIZE, 8,
            EGL_NONE
    };
    EGLConfig config;
    EGLint numConfigs;
    if (!eglChooseConfig(g_eglDisplay, configAttribs, &config, 1, &numConfigs) || numConfigs == 0) {
        LOGD("eglChooseConfig failed!");
        eglTerminate(g_eglDisplay);
        g_eglDisplay = EGL_NO_DISPLAY;
        return false;
    }

    g_eglSurface = eglCreateWindowSurface(g_eglDisplay, config, window, nullptr);
    if (g_eglSurface == EGL_NO_SURFACE) {
        LOGD("eglCreateWindowSurface failed!");
        eglTerminate(g_eglDisplay);
        g_eglDisplay = EGL_NO_DISPLAY;
        return false;
    }

    EGLint ctxAttribs[] = { EGL_CONTEXT_CLIENT_VERSION, 2, EGL_NONE };
    g_eglContext = eglCreateContext(g_eglDisplay, config, EGL_NO_CONTEXT, ctxAttribs);
    if (g_eglContext == EGL_NO_CONTEXT) {
        LOGD("eglCreateContext failed!");
        eglDestroySurface(g_eglDisplay, g_eglSurface);
        eglTerminate(g_eglDisplay);
        g_eglSurface = EGL_NO_SURFACE;
        g_eglDisplay = EGL_NO_DISPLAY;
        return false;
    }

    if (!eglMakeCurrent(g_eglDisplay, g_eglSurface, g_eglSurface, g_eglContext)) {
        LOGD("eglMakeCurrent failed!");
        eglDestroyContext(g_eglDisplay, g_eglContext);
        eglDestroySurface(g_eglDisplay, g_eglSurface);
        eglTerminate(g_eglDisplay);
        g_eglContext = EGL_NO_CONTEXT;
        g_eglSurface = EGL_NO_SURFACE;
        g_eglDisplay = EGL_NO_DISPLAY;
        return false;
    }
    LOGD("EGL init success: display=%p, surface=%p, context=%p", g_eglDisplay, g_eglSurface, g_eglContext);
    return true;
}

void destroyEGL() {
    if (g_eglDisplay != EGL_NO_DISPLAY) {
        eglMakeCurrent(g_eglDisplay, EGL_NO_SURFACE, EGL_NO_SURFACE, EGL_NO_CONTEXT);
        if (g_eglContext != EGL_NO_CONTEXT) eglDestroyContext(g_eglDisplay, g_eglContext);
        if (g_eglSurface != EGL_NO_SURFACE) eglDestroySurface(g_eglDisplay, g_eglSurface);
        eglTerminate(g_eglDisplay);
    }
    g_eglDisplay = EGL_NO_DISPLAY;
    g_eglSurface = EGL_NO_SURFACE;
    g_eglContext = EGL_NO_CONTEXT;
}

// NALU起始码查找
int findStartCode(const uint8_t* buf, int buf_size) {
    if (buf_size >= 4 && buf[0] == 0x00 && buf[1] == 0x00 && buf[2] == 0x00 && buf[3] == 0x01)
        return 4;
    if (buf_size >= 3 && buf[0] == 0x00 && buf[1] == 0x00 && buf[2] == 0x01)
        return 3;
    return 0;
}

// 提取SPS/PPS
void extractSpsPps(const uint8_t* extradata, int extradata_size, std::vector<uint8_t>& sps, std::vector<uint8_t>& pps) {
    int i = 0;
    while (i + 4 < extradata_size) {
        int start = findStartCode(extradata + i, extradata_size - i);
        if (start == 0) { ++i; continue; }
        int nal_start = i + start;
        int nal_end = nal_start;
        while (nal_end + 3 < extradata_size) {
            int next = findStartCode(extradata + nal_end, extradata_size - nal_end);
            if (next > 0) break;
            ++nal_end;
        }
        int nal_type = extradata[nal_start] & 0x1F;
        if (nal_type == 7) sps.assign(extradata + nal_start, extradata + nal_end);
        if (nal_type == 8) pps.assign(extradata + nal_start, extradata + nal_end);
        i = nal_end;
    }
}

// YUV420P分量分离
void splitYUV420P(const uint8_t* src, int width, int height, std::vector<uint8_t>& y, std::vector<uint8_t>& u, std::vector<uint8_t>& v) {
    int frameSize = width * height;
    y.assign(src, src + frameSize);
    u.assign(src + frameSize, src + frameSize + frameSize / 4);
    v.assign(src + frameSize + frameSize / 4, src + frameSize + frameSize / 2);
}

// OpenSL ES回调
void bqPlayerCallback(SLAndroidSimpleBufferQueueItf bq, void* context) {
    std::unique_lock<std::mutex> lock(audioMutex);
    if (!audioReady) {
        audioCond.wait(lock, [] { return audioReady; });
    }
    if (!audioBuffer.empty()) {
        (*bq)->Enqueue(bq, audioBuffer.data(), audioBuffer.size());
        audioBuffer.clear();
        audioReady = false;
    }
}

// OpenSL ES初始化
void createOpenSLES(int sampleRate, int channels) {
    SLresult result;
    result = slCreateEngine(&engineObject, 0, nullptr, 0, nullptr, nullptr);
    result = (*engineObject)->Realize(engineObject, SL_BOOLEAN_FALSE);
    result = (*engineObject)->GetInterface(engineObject, SL_IID_ENGINE, &engineEngine);
    result = (*engineEngine)->CreateOutputMix(engineEngine, &outputMixObject, 0, nullptr, nullptr);
    result = (*outputMixObject)->Realize(outputMixObject, SL_BOOLEAN_FALSE);

    SLDataLocator_AndroidSimpleBufferQueue loc_bufq = {SL_DATALOCATOR_ANDROIDSIMPLEBUFFERQUEUE, 2};
    SLDataFormat_PCM format_pcm = {
            SL_DATAFORMAT_PCM,
            (SLuint32)channels,
            (SLuint32)(sampleRate * 1000),
            SL_PCMSAMPLEFORMAT_FIXED_16,
            SL_PCMSAMPLEFORMAT_FIXED_16,
            (channels == 2) ? SL_SPEAKER_FRONT_LEFT | SL_SPEAKER_FRONT_RIGHT : SL_SPEAKER_FRONT_CENTER,
            SL_BYTEORDER_LITTLEENDIAN
    };
    SLDataSource audioSrc = {&loc_bufq, &format_pcm};
    SLDataLocator_OutputMix loc_outmix = {SL_DATALOCATOR_OUTPUTMIX, outputMixObject};
    SLDataSink audioSnk = {&loc_outmix, nullptr};

    const SLInterfaceID ids[1] = {SL_IID_ANDROIDSIMPLEBUFFERQUEUE};
    const SLboolean req[1] = {SL_BOOLEAN_TRUE};
    result = (*engineEngine)->CreateAudioPlayer(engineEngine, &bqPlayerObject, &audioSrc, &audioSnk, 1, ids, req);
    result = (*bqPlayerObject)->Realize(bqPlayerObject, SL_BOOLEAN_FALSE);
    result = (*bqPlayerObject)->GetInterface(bqPlayerObject, SL_IID_PLAY, &bqPlayerPlay);
    result = (*bqPlayerObject)->GetInterface(bqPlayerObject, SL_IID_ANDROIDSIMPLEBUFFERQUEUE, &bqPlayerBufferQueue);
    result = (*bqPlayerBufferQueue)->RegisterCallback(bqPlayerBufferQueue, bqPlayerCallback, nullptr);
    result = (*bqPlayerPlay)->SetPlayState(bqPlayerPlay, SL_PLAYSTATE_PLAYING);
}

// OpenSL ES销毁
void destroyOpenSLES() {
    if (bqPlayerObject) { (*bqPlayerObject)->Destroy(bqPlayerObject); bqPlayerObject = nullptr; }
    if (outputMixObject) { (*outputMixObject)->Destroy(outputMixObject); outputMixObject = nullptr; }
    if (engineObject) { (*engineObject)->Destroy(engineObject); engineObject = nullptr; }
    bqPlayerPlay = nullptr;
    bqPlayerBufferQueue = nullptr;
}

// 主解码渲染线程
void decodeAndRender(const std::string& url) {
    av_register_all();
    avformat_network_init();
    AVFormatContext* fmtCtx = nullptr;
    AVBSFContext* bsf = nullptr;
    if (avformat_open_input(&fmtCtx, url.c_str(), nullptr, nullptr) < 0) {
        LOGD("Failed to open input");
        return;
    }
    if (avformat_find_stream_info(fmtCtx, nullptr) < 0) {
        LOGD("Failed to find stream info");
        avformat_close_input(&fmtCtx);
        return;
    }
    int videoStream = -1, audioStream = -1;
    for (unsigned i = 0; i < fmtCtx->nb_streams; ++i) {
        if (fmtCtx->streams[i]->codecpar->codec_type == AVMEDIA_TYPE_VIDEO && videoStream == -1)
            videoStream = i;
        if (fmtCtx->streams[i]->codecpar->codec_type == AVMEDIA_TYPE_AUDIO && audioStream == -1)
            audioStream = i;
    }
    if (videoStream < 0) {
        LOGD("No video stream found");
        avformat_close_input(&fmtCtx);
        return;
    }

    // 初始化 h264_mp4toannexb bitstream filter
    const AVBitStreamFilter* filter = av_bsf_get_by_name("h264_mp4toannexb");
    if (!filter) {
        LOGD("Could not find h264_mp4toannexb filter!");
        return;
    }
    av_bsf_alloc(filter, &bsf);
    avcodec_parameters_copy(bsf->par_in, fmtCtx->streams[videoStream]->codecpar);
    bsf->time_base_in = fmtCtx->streams[videoStream]->time_base;
    if (av_bsf_init(bsf) < 0) {
        LOGD("Could not init bsf!");
        return;
    }

    AVCodecParameters* vpar = fmtCtx->streams[videoStream]->codecpar;
    g_videoWidth = vpar->width;
    g_videoHeight = vpar->height;

    // MediaCodec视频
    std::string mime = (vpar->codec_id == AV_CODEC_ID_H264) ? "video/avc" : "video/hevc";
    AMediaCodec* vcodec = AMediaCodec_createDecoderByType(mime.c_str());
    AMediaFormat* vformat = AMediaFormat_new();
    AMediaFormat_setString(vformat, AMEDIAFORMAT_KEY_MIME, mime.c_str());
    AMediaFormat_setInt32(vformat, AMEDIAFORMAT_KEY_WIDTH, g_videoWidth);
    AMediaFormat_setInt32(vformat, AMEDIAFORMAT_KEY_HEIGHT, g_videoHeight);

    // SPS/PPS
    std::vector<uint8_t> sps, pps;
    if (vpar->extradata && vpar->extradata_size > 0)
        extractSpsPps(vpar->extradata, vpar->extradata_size, sps, pps);
    if (!sps.empty()) AMediaFormat_setBuffer(vformat, "csd-0", sps.data(), sps.size());
    if (!pps.empty()) AMediaFormat_setBuffer(vformat, "csd-1", pps.data(), pps.size());

    media_status_t confStatus = AMediaCodec_configure(vcodec, vformat, nullptr, nullptr, 0);
    if (confStatus != AMEDIA_OK) {
        LOGD("[video] AMediaCodec_configure failed! status=%d", confStatus);
    }
    media_status_t startStatus = AMediaCodec_start(vcodec);
    if (startStatus != AMEDIA_OK) {
        LOGD("[video] AMediaCodec_start failed! status=%d", startStatus);
    }
    LOGD("[video] 视频解码器 start");

    // MediaCodec音频
    AMediaCodec* acodec = nullptr;
    if (audioStream >= 0) {
        AVCodecParameters* apar = fmtCtx->streams[audioStream]->codecpar;
        std::string amime = (apar->codec_id == AV_CODEC_ID_AAC) ? "audio/mp4a-latm" : "audio/raw";
        acodec = AMediaCodec_createDecoderByType(amime.c_str());
        AMediaFormat* aformat = AMediaFormat_new();
        AMediaFormat_setString(aformat, AMEDIAFORMAT_KEY_MIME, amime.c_str());
        AMediaFormat_setInt32(aformat, AMEDIAFORMAT_KEY_SAMPLE_RATE, apar->sample_rate);
        AMediaFormat_setInt32(aformat, AMEDIAFORMAT_KEY_CHANNEL_COUNT, apar->channels);
        if (apar->extradata && apar->extradata_size > 0)
            AMediaFormat_setBuffer(aformat, "csd-0", apar->extradata, apar->extradata_size);
        AMediaCodec_configure(acodec, aformat, nullptr, nullptr, 0);
        AMediaCodec_start(acodec);
        audioSampleRate = apar->sample_rate;
        audioChannels = apar->channels;
        createOpenSLES(audioSampleRate, audioChannels);
        LOGD("[audio] 音频解码器 start");
    }

    // OpenGL初始化
    GLuint prog = createProgram(vShader, fShader);
    glUseProgram(prog);

    // 新增：YUV dump文件
    std::ofstream yuvDump;
    yuvDump.open("/sdcard/dump_nv12.yuv", std::ios::out | std::ios::binary);
    if (!yuvDump.is_open()) {
        LOGD("[YUV-DUMP] Failed to open dump_nv12.yuv for writing");
    }

    GLuint vbo[2];
    glGenBuffers(2, vbo);
    glBindBuffer(GL_ARRAY_BUFFER, vbo[0]);
    glBufferData(GL_ARRAY_BUFFER, sizeof(VERTICES), VERTICES, GL_STATIC_DRAW);
    glBindBuffer(GL_ARRAY_BUFFER, vbo[1]);
    glBufferData(GL_ARRAY_BUFFER, sizeof(TEXCOORDS), TEXCOORDS, GL_STATIC_DRAW);

    GLint aPosition = glGetAttribLocation(prog, "aPosition");
    GLint aTexCoord = glGetAttribLocation(prog, "aTexCoord");

    GLuint yTex, uvTex;
    glGenTextures(1, &yTex);
    glGenTextures(1, &uvTex);

    auto setupTex = [](GLuint tex, GLenum format, int w, int h) {
        glBindTexture(GL_TEXTURE_2D, tex);
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, GL_LINEAR);
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, GL_LINEAR);
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_S, GL_CLAMP_TO_EDGE);
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_T, GL_CLAMP_TO_EDGE);
        glTexImage2D(GL_TEXTURE_2D, 0, format, w, h, 0, format, GL_UNSIGNED_BYTE, nullptr);
    };
    setupTex(yTex, GL_LUMINANCE, g_videoWidth, g_videoHeight);
    setupTex(uvTex, GL_LUMINANCE_ALPHA, g_videoWidth / 2, g_videoHeight / 2);

    glUniform1i(glGetUniformLocation(prog, "yTex"), 0);
    glUniform1i(glGetUniformLocation(prog, "uvTex"), 1);

    AVPacket pkt;
    AMediaCodecBufferInfo vinfo, ainfo;
    int32_t colorFormat = 0;
    int stride = g_videoWidth;
    int sliceHeight = g_videoHeight;
    while (g_running) {
        if (av_read_frame(fmtCtx, &pkt) < 0) break;

        // 视频
        if (pkt.stream_index == videoStream) {
            // 送入 bsf
            if (av_bsf_send_packet(bsf, &pkt) < 0) {
                LOGD("av_bsf_send_packet failed");
                av_packet_unref(&pkt);
                continue;
            }
            AVPacket filtered_pkt;
            av_init_packet(&filtered_pkt);
            while (av_bsf_receive_packet(bsf, &filtered_pkt) == 0) {
                // 这里 filtered_pkt.data/filtered_pkt.size 就是 annexb 格式
                // 过滤出 SEI
                std::vector<uint8_t> filteredData;
                const uint8_t* src = filtered_pkt.data;
                int total = filtered_pkt.size;
                int pos = 0;

                while (pos + 4 < total) {
                    // 查找起始码
                    int startCodeLen = 0;
                    if (src[pos] == 0x00 && src[pos+1] == 0x00 && src[pos+2] == 0x01) {
                        startCodeLen = 3;
                    } else if (src[pos] == 0x00 && src[pos+1] == 0x00 && src[pos+2] == 0x00 && src[pos+3] == 0x01) {
                        startCodeLen = 4;
                    } else {
                        pos++;
                        continue;
                    }
                    int naluStart = pos + startCodeLen;
                    int naluEnd = naluStart;
                    // 找下一个起始码
                    while (naluEnd + 3 < total) {
                        if ((src[naluEnd] == 0x00 && src[naluEnd+1] == 0x00 && src[naluEnd+2] == 0x01) ||
                            (naluEnd + 4 < total && src[naluEnd] == 0x00 && src[naluEnd+1] == 0x00 && src[naluEnd+2] == 0x00 && src[naluEnd+3] == 0x01)) {
                            break;
                        }
                        naluEnd++;
                    }
                    // NALU type
                    uint8_t naluType = src[naluStart] & 0x1F;
                    LOGD("[video] Found %d frame! ", naluType);
                    if (naluType != 6) { // 不是SEI
                        filteredData.insert(filteredData.end(), src + pos, src + naluEnd);
                    }
                    pos = naluEnd;
                }

                // 过滤出 SEI 结束
                if(filteredData.empty())continue;
                ssize_t inIdx = AMediaCodec_dequeueInputBuffer(vcodec, 10000);
                if (inIdx >= 0) {
                    size_t bufSize;
                    uint8_t* buf = AMediaCodec_getInputBuffer(vcodec, inIdx, &bufSize);

                    int64_t pts = filtered_pkt.pts;
                    if (pts == AV_NOPTS_VALUE) {
                        static int64_t fakePts = 0;
                        pts = fakePts++;
                    }

                    if (filteredData.size() <= bufSize) {
                        LOGD("[video] pkt.size=%d, pts=%ld, first bytes: %02x %02x %02x %02x", filtered_pkt.size, filtered_pkt.pts, filtered_pkt.data[0], filtered_pkt.data[1], filtered_pkt.data[2], filtered_pkt.data[3]);
                        memcpy(buf, filteredData.data(), filteredData.size());
                        media_status_t status = AMediaCodec_queueInputBuffer(vcodec, inIdx, 0, filteredData.size(), pts, 0);
                        LOGD("[video] queue inputBuffer: size=%zu, pts=%ld, status=%d", filteredData.size(), pts, status);
                        if (status != AMEDIA_OK) {
                            LOGD("[video] AMediaCodec_queueInputBuffer failed! status=%d", status);
                        }
                    } else {
                        LOGD("[video] input buffer too small: pkt.size=%zu, bufSize=%zu", filteredData.size(), bufSize);
                    }
                    av_packet_unref(&filtered_pkt);
                } else {
                    LOGD("[video] 无可用 inputBuffer: %zd", inIdx);
                }
            }
            av_packet_unref(&pkt);

            // drain所有可用输出帧
            while (true) {
                ssize_t outIdx = AMediaCodec_dequeueOutputBuffer(vcodec, &vinfo, 1);
                if (outIdx == AMEDIACODEC_INFO_TRY_AGAIN_LATER) {
                    LOGD("[video] 无可用 outputBuffer: %s", "AMEDIACODEC_INFO_TRY_AGAIN_LATER");
                    break;
                } else if (outIdx == AMEDIACODEC_INFO_OUTPUT_FORMAT_CHANGED) {
                    // 处理format变化
                    LOGD("[video] 无可用 outputBuffer: %s", "AMEDIACODEC_INFO_OUTPUT_FORMAT_CHANGED");
                    AMediaFormat* outFormat = AMediaCodec_getOutputFormat(vcodec);
                    if (AMediaFormat_getInt32(outFormat, "color-format", &colorFormat)) {
                        LOGD("MediaCodec output color format: 0x%x", colorFormat);
                    }
                    if (AMediaFormat_getInt32(outFormat, "stride", &stride)) {
                        LOGD("MediaCodec output stride: %d", stride);
                    }
                    if (AMediaFormat_getInt32(outFormat, "slice-height", &sliceHeight)) {
                        LOGD("MediaCodec output slice-height: %d", sliceHeight);
                    }
                } else if (outIdx == AMEDIACODEC_INFO_OUTPUT_BUFFERS_CHANGED) {
                    // 处理buffer变化
                    LOGD("[video] 无可用 outputBuffer: %s", "AMEDIACODEC_INFO_OUTPUT_BUFFERS_CHANGED");
                }else if(outIdx >= 0){
                    LOGD("[video] 存在可用 outputBuffer， 开始渲染");

                    size_t outSize;
                    uint8_t* outBuf = AMediaCodec_getOutputBuffer(vcodec, outIdx, &outSize);
                    if (outBuf && outSize >= g_videoWidth * g_videoHeight * 3 / 2) {
                        // 按 stride 拷贝 Y/UV
                        std::vector<uint8_t> y(g_videoWidth * g_videoHeight);
                        std::vector<uint8_t> uv((g_videoWidth / 2) * (g_videoHeight / 2) * 2);
                        // Y plane
                        for (int i = 0; i < g_videoHeight; ++i) {
                            memcpy(&y[i * g_videoWidth], outBuf + i * stride, g_videoWidth);
                        }
                        // UV plane
                        const uint8_t* uvSrc = outBuf + stride * sliceHeight;
                        for (int i = 0; i < g_videoHeight / 2; ++i) {
                            memcpy(&uv[i * g_videoWidth], uvSrc + i * stride, g_videoWidth);
                        }

                        // 新增：写入YUV到本地
                        if (yuvDump.is_open()) {
                            yuvDump.write(reinterpret_cast<const char*>(y.data()), y.size());
                            yuvDump.write(reinterpret_cast<const char*>(uv.data()), uv.size());
                            yuvDump.flush(); // <--- 新增
                        }

                        // 上传Y
                        glActiveTexture(GL_TEXTURE0);
                        glBindTexture(GL_TEXTURE_2D, yTex);
                        glPixelStorei(GL_UNPACK_ALIGNMENT, 1);
                        glTexSubImage2D(GL_TEXTURE_2D, 0, 0, 0, g_videoWidth, g_videoHeight, GL_LUMINANCE, GL_UNSIGNED_BYTE, y.data());
                        GLenum errY = glGetError();
                        LOGD("glTexSubImage2D Y err: 0x%x", errY);
                        // 上传UV
                        glActiveTexture(GL_TEXTURE1);
                        glBindTexture(GL_TEXTURE_2D, uvTex);
                        glPixelStorei(GL_UNPACK_ALIGNMENT, 1);
                        glTexSubImage2D(GL_TEXTURE_2D, 0, 0, 0, g_videoWidth / 2, g_videoHeight / 2, GL_LUMINANCE_ALPHA, GL_UNSIGNED_BYTE, uv.data());
                        GLenum errUV = glGetError();
                        LOGD("glTexSubImage2D UV err: 0x%x", errUV);

                        // 绘制
                        glClear(GL_COLOR_BUFFER_BIT);
                        GLenum errClear = glGetError();
                        LOGD("glClear err: 0x%x", errClear);

                        glUseProgram(prog);
                        GLenum errUseProg = glGetError();
                        LOGD("glUseProgram err: 0x%x", errUseProg);

                        glEnableVertexAttribArray(aPosition);
                        glBindBuffer(GL_ARRAY_BUFFER, vbo[0]);
                        glVertexAttribPointer(aPosition, 2, GL_FLOAT, GL_FALSE, 0, 0);
                        GLenum errPos = glGetError();
                        LOGD("glVertexAttribPointer aPosition err: 0x%x", errPos);

                        glEnableVertexAttribArray(aTexCoord);
                        glBindBuffer(GL_ARRAY_BUFFER, vbo[1]);
                        glVertexAttribPointer(aTexCoord, 2, GL_FLOAT, GL_FALSE, 0, 0);
                        GLenum errTex = glGetError();
                        LOGD("glVertexAttribPointer aTexCoord err: 0x%x", errTex);

                        glDrawArrays(GL_TRIANGLE_STRIP, 0, 4);
                        GLenum errDraw = glGetError();
                        LOGD("glDrawArrays err: 0x%x", errDraw);

                        glDisableVertexAttribArray(aPosition);
                        glDisableVertexAttribArray(aTexCoord);

                        EGLBoolean swapResult = eglSwapBuffers(g_eglDisplay, g_eglSurface);
                        if (!swapResult) {
                            EGLint err = eglGetError();
                            LOGD("eglSwapBuffers failed: 0x%x", err);
                            if (err == EGL_BAD_SURFACE || err == EGL_BAD_DISPLAY) {
                                LOGD("EGL surface/display lost, exiting render thread");
                                destroyEGL();
                                break; // 直接退出渲染线程
                            }
                        }
                        LOGD("eglSwapBuffers swapResult: %d", swapResult);
                    }
                    AMediaCodec_releaseOutputBuffer(vcodec, outIdx, false);
                }

            }
            std::this_thread::sleep_for(std::chrono::milliseconds(5));
        }
            // 音频
        else if (audioStream >= 0 && pkt.stream_index == audioStream && acodec) {
            ssize_t inIdx = AMediaCodec_dequeueInputBuffer(acodec, 10000);
            if (inIdx >= 0) {
                size_t bufSize;
                uint8_t* buf = AMediaCodec_getInputBuffer(acodec, inIdx, &bufSize);
                if (pkt.size <= bufSize) {
                    memcpy(buf, pkt.data, pkt.size);
                    AMediaCodec_queueInputBuffer(acodec, inIdx, 0, pkt.size, pkt.pts, 0);
                }
            }else{
                LOGD("[audio] 无可用 inputBuffer: %zd", inIdx);
            }
            av_packet_unref(&pkt);

            // drain所有可用输出帧
            while (true) {
                ssize_t outIdx = AMediaCodec_dequeueOutputBuffer(acodec, &ainfo, 0);
                if (outIdx < 0) {
                    LOGD("[audio] 无可用 outputBuffer: %zd", outIdx);
                    break;
                }
                size_t outSize;
                uint8_t* outBuf = AMediaCodec_getOutputBuffer(acodec, outIdx, &outSize);
                if (outBuf && outSize > 0) {
                    std::unique_lock<std::mutex> lock(audioMutex);
                    audioBuffer.assign(outBuf, outBuf + outSize);
                    audioReady = true;
                    audioCond.notify_one();
                }
                AMediaCodec_releaseOutputBuffer(acodec, outIdx, false);
            }
        } else {
            av_packet_unref(&pkt);
        }
    }
    // 送入EOS并drain
    AMediaCodec_queueInputBuffer(vcodec, AMediaCodec_dequeueInputBuffer(vcodec, 10000), 0, 0, 0, AMEDIACODEC_BUFFER_FLAG_END_OF_STREAM);
    while (true) {
        ssize_t outIdx = AMediaCodec_dequeueOutputBuffer(vcodec, &vinfo, 0);
        if (outIdx < 0) break;
        AMediaCodec_releaseOutputBuffer(vcodec, outIdx, false);
    }
    if (acodec) {
        AMediaCodec_queueInputBuffer(acodec, AMediaCodec_dequeueInputBuffer(acodec, 10000), 0, 0, 0, AMEDIACODEC_BUFFER_FLAG_END_OF_STREAM);
        while (true) {
            ssize_t outIdx = AMediaCodec_dequeueOutputBuffer(acodec, &ainfo, 0);
            if (outIdx < 0) break;
            AMediaCodec_releaseOutputBuffer(acodec, outIdx, false);
        }
        AMediaCodec_stop(acodec);
        AMediaCodec_delete(acodec);
        destroyOpenSLES();
    }
    // 清理
    if (yuvDump.is_open()) {
        yuvDump.close();
    }
    glDeleteTextures(1, &yTex);
    glDeleteTextures(1, &uvTex);
    glDeleteBuffers(2, vbo);
    glDeleteProgram(prog);

    AMediaCodec_stop(vcodec);
    AMediaCodec_delete(vcodec);
    avformat_close_input(&fmtCtx);
}

// JNI入口
//extern "C"
//JNIEXPORT void JNICALL
//Java_com_example_androidplayer_1ffmprg_NativePlayer_init(JNIEnv* env, jobject thiz, jstring url_, jobject surface) {
//    const char* url = env->GetStringUTFChars(url_, nullptr);
//    g_nativeWindow = ANativeWindow_fromSurface(env, surface);
//    initEGL(g_nativeWindow);
//    g_running = true;
//    g_decodeThread = new std::thread([url]() {
//        decodeAndRender(url);
//    });
//    env->ReleaseStringUTFChars(url_, url);
//}

std::mutex g_mutex;
extern "C"
JNIEXPORT void JNICALL
Java_com_example_androidplayer_1ffmprg_NativePlayer_release(JNIEnv* env, jobject thiz) {
    std::lock_guard<std::mutex> lock(g_mutex);
    g_running = false;
    if (g_decodeThread) {
        g_decodeThread->join();
        delete g_decodeThread;
        g_decodeThread = nullptr;
    }
    destroyEGL();
    if (g_nativeWindow) {
        ANativeWindow_release(g_nativeWindow);
        g_nativeWindow = nullptr;
    }
}

extern "C"
JNIEXPORT void JNICALL
Java_com_example_androidplayer_1ffmprg_NativePlayer_init(JNIEnv* env, jobject thiz, jstring url_, jobject surface) {
    std::lock_guard<std::mutex> lock(g_mutex);
    if (g_decodeThread) {
        // 防御：如果线程还在，先release
        Java_com_example_androidplayer_1ffmprg_NativePlayer_release(env, thiz);
    }
    const char* url = env->GetStringUTFChars(url_, nullptr);
    g_nativeWindow = ANativeWindow_fromSurface(env, surface);
    if(!initEGL(g_nativeWindow)) return;
    g_running = true;
    g_decodeThread = new std::thread([url]() {
        decodeAndRender(url);
    });
    env->ReleaseStringUTFChars(url_, url);
}