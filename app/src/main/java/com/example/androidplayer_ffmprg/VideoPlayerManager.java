package com.example.androidplayer_ffmprg;

import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.view.Surface;
import android.view.SurfaceHolder;

/**
 * 视频播放器管理类
 * 负责管理FFmpeg播放器和浮动窗口之间的Surface切换
 */
public class VideoPlayerManager implements FloatingVideoService.FloatingVideoCallback {
    private static final String TAG = "VideoPlayerManager-yzh";
    
    private Context context;
    private FFmpegPlayer ffmpegPlayer;
    private FloatingVideoService floatingService;
    private AppResumeManager appResumeManager;
    
    private boolean isPlaying = false;
    private boolean isPaused = false;
    private boolean isFloatingMode = false;
    private String currentUrl = "";
    
    // 主窗口Surface
    private Surface mainSurface;
    // 浮动窗口Surface
    private Surface floatingSurface;
    
    // 回调接口
    public interface VideoPlayerCallback {
        void onPlayingStateChanged(boolean playing, boolean paused);
        void onFloatingModeChanged(boolean isFloating);
        void onError(String error);
        void showMainSurfaceView();
        void hideMainSurfaceView();
    }
    
    private VideoPlayerCallback callback;
    private Handler mainHandler;
    
    public VideoPlayerManager(Context context) {
        this.context = context;
        this.ffmpegPlayer = new FFmpegPlayer(context);
        this.mainHandler = new Handler(Looper.getMainLooper());
        this.appResumeManager = new AppResumeManager(context);
        
        // 设置浮动窗口回调
        FloatingVideoService.setCallback(this);
    }
    
    public void setCallback(VideoPlayerCallback callback) {
        this.callback = callback;
    }
    
    /**
     * 设置主窗口Surface
     */
    public void setMainSurface(Surface surface) {
        Log.d(TAG, "setMainSurface: " + (surface != null ? "有效" : "null") + 
                   ", isFloatingMode: " + isFloatingMode + ", isPlaying: " + isPlaying);
        
        this.mainSurface = surface;
        
        // 🔧 关键修复：在主窗口模式下且正在播放时，立即设置Surface
        if (!isFloatingMode && ffmpegPlayer != null) {
            if (surface != null) {
                ffmpegPlayer.setSurface(surface);
                Log.d(TAG, "已设置主窗口Surface到播放器");
            } else {
                Log.w(TAG, "主窗口Surface被设置为null");
            }
        } else if (isFloatingMode) {
            Log.d(TAG, "当前在浮动模式，不设置主窗口Surface");
        }
    }
    
    /**
     * 开始播放
     */
    public void play(String url) {
        if (ffmpegPlayer != null) {
            this.currentUrl = url;
            this.isPlaying = true;
            this.isPaused = false;
            
            // 🔧 关键修复：确保在播放前设置正确的Surface
            Surface targetSurface = null;
            if (isFloatingMode && floatingSurface != null) {
                targetSurface = floatingSurface;
                Log.d(TAG, "播放使用浮动窗口Surface");
            } else if (mainSurface != null) {
                targetSurface = mainSurface;
                Log.d(TAG, "播放使用主窗口Surface");
            } else {
                Log.w(TAG, "警告：没有可用的Surface，视频可能无法显示");
            }
            
            if (targetSurface != null) {
                ffmpegPlayer.setSurface(targetSurface);
                Log.d(TAG, "已设置播放Surface: " + (targetSurface != null ? "有效" : "null"));
            }
            
            ffmpegPlayer.play(url);
            notifyPlayingStateChanged();
            Log.d(TAG, "开始播放: " + url);
        }
    }
    
    /**
     * 暂停播放
     */
    public void pause() {
        if (ffmpegPlayer != null) {
            ffmpegPlayer.pause();
            isPaused = true;
            notifyPlayingStateChanged();
            Log.d(TAG, "暂停播放");
        }
    }
    
    /**
     * 恢复播放
     */
    public void resume() {
        if (ffmpegPlayer != null) {
            ffmpegPlayer.resume();
            isPaused = false;
            notifyPlayingStateChanged();
            Log.d(TAG, "恢复播放");
        }
    }
    
    /**
     * 停止播放
     */
    public void stop() {
        if (ffmpegPlayer != null) {
            ffmpegPlayer.stop();
            isPlaying = false;
            isPaused = false;
            notifyPlayingStateChanged();
            Log.d(TAG, "停止播放");
        }
    }
    
    /**
     * 进入浮动窗口模式
     */
    public void enterFloatingMode() {
        if (!isPlaying) {
            if (callback != null) {
                callback.onError("请先开始播放视频");
            }
            return;
        }
        
        if (isFloatingMode) {
            Log.w(TAG, "已在浮动窗口模式");
            return;
        }
        
        // 启动浮动窗口服务
        Intent intent = new Intent(context, FloatingVideoService.class);
        intent.setAction(FloatingVideoService.ACTION_START_FLOATING);
        context.startService(intent);
        
        Log.d(TAG, "启动浮动窗口模式");
    }
    
    /**
     * 退出浮动窗口模式
     */
    public void exitFloatingMode() {
        if (!isFloatingMode) {
            Log.w(TAG, "不在浮动窗口模式");
            return;
        }
        
        Log.d(TAG, "主动退出浮动窗口模式");
        
        // 在退出前先切换Surface回主窗口
        if (ffmpegPlayer != null && isPlaying && mainSurface != null) {
            Log.d(TAG, "切换Surface回主窗口");
            ffmpegPlayer.switchSurfaceSeamlessly(mainSurface);
        }
        
        // 更新状态
        isFloatingMode = false;
        floatingSurface = null;
        
        // 显示主窗口SurfaceView
        if (callback != null) {
            callback.showMainSurfaceView();
            callback.onFloatingModeChanged(false);
        }
        
        // 停止浮动窗口服务
        Intent intent = new Intent(context, FloatingVideoService.class);
        intent.setAction(FloatingVideoService.ACTION_STOP_FLOATING);
        context.startService(intent);
        
        Log.d(TAG, "已退出浮动窗口模式");
    }
    
    /**
     * 释放资源
     */
    public void release() {
        if (ffmpegPlayer != null) {
            ffmpegPlayer.release();
            ffmpegPlayer = null;
        }
        
        // 停止浮动窗口
        if (isFloatingMode) {
            exitFloatingMode();
        }
        
        // 释放应用恢复管理器
        if (appResumeManager != null) {
            appResumeManager.release();
            appResumeManager = null;
        }
        
        Log.d(TAG, "释放播放器资源");
    }
    
    // ===== FloatingVideoService.FloatingVideoCallback 实现 =====
    
    @Override
    public void onPlayPauseClicked() {
        if (isPaused) {
            resume();
        } else {
            pause();
        }
    }
    
    @Override
    public void onFullscreenClicked() {
        // 返回主窗口
        Log.d(TAG, "用户点击全屏按钮，退出浮动模式");
        
        // 使用智能恢复管理器
        if (appResumeManager != null) {
            appResumeManager.smartResumeMainActivity(this);
        } else {
            // 备用方案
            bringMainActivityToFront();
            mainHandler.postDelayed(() -> {
                exitFloatingMode();
            }, 200);
        }
    }
    
    /**
     * 将主Activity带到前台
     */
    private void bringMainActivityToFront() {
        try {
            Intent intent = new Intent(context, MainActivity.class);
            
            // 设置多重标志位确保正确唤起应用
            intent.setFlags(
                Intent.FLAG_ACTIVITY_NEW_TASK |           // 允许在新任务中启动
                Intent.FLAG_ACTIVITY_REORDER_TO_FRONT |   // 将Activity移到前台
                Intent.FLAG_ACTIVITY_CLEAR_TOP |          // 清除目标Activity之上的其他Activity
                Intent.FLAG_ACTIVITY_SINGLE_TOP           // 避免重复创建Activity实例
            );
            
            // 添加额外数据标识这是从浮动窗口返回
            intent.putExtra("from_floating_window", true);
            intent.putExtra("should_restore_playback", true);
            intent.putExtra("video_playing", isPlaying);
            intent.putExtra("video_paused", isPaused);
            
            Log.d(TAG, "尝试启动MainActivity，标志位: NEW_TASK|REORDER_TO_FRONT|CLEAR_TOP|SINGLE_TOP");
            context.startActivity(intent);
            
        } catch (Exception e) {
            Log.e(TAG, "启动MainActivity失败", e);
            
            // 备用方案：尝试通过PackageManager启动
            try {
                PackageManager pm = context.getPackageManager();
                Intent launchIntent = pm.getLaunchIntentForPackage(context.getPackageName());
                if (launchIntent != null) {
                    launchIntent.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
                    launchIntent.putExtra("from_floating_window", true);
                    launchIntent.putExtra("should_restore_playback", true);
                    context.startActivity(launchIntent);
                    Log.d(TAG, "通过PackageManager启动应用成功");
                }
            } catch (Exception e2) {
                Log.e(TAG, "备用启动方案也失败", e2);
            }
        }
    }
    
    @Override
    public void onCloseClicked() {
        // 停止播放并关闭浮动窗口
        stop();
        exitFloatingMode();
    }
    
        @Override
    public void onSurfaceCreated(SurfaceHolder holder) {
        Log.d(TAG, "浮动窗口Surface创建");
        floatingSurface = holder.getSurface();

        // 先隐藏主窗口SurfaceView，避免两个窗口同时渲染
        if (callback != null) {
            callback.hideMainSurfaceView();
        }

        // 增加延迟时间确保Surface完全准备好，并验证Surface有效性
        mainHandler.postDelayed(() -> {
            // 验证Surface是否仍然有效
            if (floatingSurface != null && floatingSurface.isValid()) {
                // 无缝切换Surface，不中断播放
                if (ffmpegPlayer != null && isPlaying) {
                    Log.d(TAG, "无缝切换到浮动窗口Surface");
                    try {
                        ffmpegPlayer.switchSurfaceSeamlessly(floatingSurface);
                        Log.d(TAG, "成功切换到浮动窗口Surface");
                    } catch (Exception e) {
                        Log.e(TAG, "切换到浮动窗口Surface失败", e);
                        // 如果切换失败，恢复主窗口显示
                        if (callback != null) {
                            callback.showMainSurfaceView();
                        }
                        return;
                    }
                } else {
                    Log.w(TAG, "播放器未就绪或未播放，跳过Surface切换");
                }
            } else {
                Log.e(TAG, "浮动窗口Surface无效，无法切换");
                // Surface无效，恢复主窗口显示
                if (callback != null) {
                    callback.showMainSurfaceView();
                }
                return;
            }

            isFloatingMode = true;

            // 通知状态变化
            if (callback != null) {
                callback.onFloatingModeChanged(true);
            }

        }, 100); // 增加到100ms延迟确保Surface稳定

        Log.d(TAG, "浮动窗口Surface创建完成，准备切换到浮动模式");
    }
    
    @Override
    public void onSurfaceDestroyed(SurfaceHolder holder) {
        Log.d(TAG, "浮动窗口Surface销毁");
        
        // 🔧 关键修复：立即切换到主窗口Surface，避免null状态
        if (ffmpegPlayer != null && isPlaying) {
            try {
                if (mainSurface != null && mainSurface.isValid()) {
                    Log.d(TAG, "立即切换回主窗口Surface");
                    ffmpegPlayer.switchSurfaceSeamlessly(mainSurface);
                    Log.d(TAG, "成功切换回主窗口Surface");
                } else {
                    Log.w(TAG, "主窗口Surface无效，暂时停止渲染");
                    ffmpegPlayer.switchSurfaceSeamlessly(null);
                }
            } catch (Exception e) {
                Log.e(TAG, "Surface切换失败", e);
                // 发生异常时，尝试设置为null避免崩溃
                try {
                    ffmpegPlayer.switchSurfaceSeamlessly(null);
                } catch (Exception e2) {
                    Log.e(TAG, "设置null Surface也失败", e2);
                }
            }
        }
        
        floatingSurface = null;
        isFloatingMode = false;
        
        // 显示主窗口SurfaceView
        if (callback != null) {
            callback.showMainSurfaceView();
            callback.onFloatingModeChanged(false);
        }
        
        Log.d(TAG, "浮动窗口Surface销毁完成，已切换回主窗口模式");
    }
    
    // ===== 状态查询方法 =====
    
    public boolean isPlaying() {
        return isPlaying;
    }
    
    public boolean isPaused() {
        return isPaused;
    }
    
    public boolean isFloatingMode() {
        return isFloatingMode;
    }
    
    public String getCurrentUrl() {
        return currentUrl;
    }
    
    // ===== 私有方法 =====
    
    private void notifyPlayingStateChanged() {
        if (callback != null) {
            callback.onPlayingStateChanged(isPlaying, isPaused);
        }
    }
}
