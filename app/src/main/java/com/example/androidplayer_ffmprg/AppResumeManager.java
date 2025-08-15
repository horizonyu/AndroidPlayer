package com.example.androidplayer_ffmprg;

import android.app.Activity;
import android.app.ActivityManager;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import java.util.List;

/**
 * 应用恢复管理器
 * 专门处理从浮动窗口返回主应用的复杂场景
 */
public class AppResumeManager {
    private static final String TAG = "AppResumeManager";
    private Context context;
    private Handler handler;
    
    public AppResumeManager(Context context) {
        this.context = context;
        this.handler = new Handler(Looper.getMainLooper());
    }
    
    /**
     * 智能恢复主Activity
     * 处理各种可能的应用状态
     */
    public void smartResumeMainActivity(VideoPlayerManager playerManager) {
        Log.d(TAG, "开始智能恢复主Activity");
        
        // 1. 检查应用是否在后台
        if (isAppInBackground()) {
            Log.d(TAG, "应用在后台，尝试唤起");
            bringAppToForeground(playerManager);
        } else {
            Log.d(TAG, "应用在前台，直接退出浮动模式");
            exitFloatingModeDirectly(playerManager);
        }
    }
    
    /**
     * 检查应用是否在后台
     */
    private boolean isAppInBackground() {
        ActivityManager activityManager = (ActivityManager) context.getSystemService(Context.ACTIVITY_SERVICE);
        if (activityManager != null) {
            List<ActivityManager.RunningAppProcessInfo> runningProcesses = activityManager.getRunningAppProcesses();
            for (ActivityManager.RunningAppProcessInfo processInfo : runningProcesses) {
                if (processInfo.processName.equals(context.getPackageName())) {
                    boolean isBackground = processInfo.importance != ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND;
                    Log.d(TAG, "应用进程重要性: " + processInfo.importance + ", 是否后台: " + isBackground);
                    return isBackground;
                }
            }
        }
        return true; // 默认认为在后台
    }
    
    /**
     * 将应用带到前台
     */
    private void bringAppToForeground(VideoPlayerManager playerManager) {
        try {
            // 方案1: 直接启动MainActivity
            Intent intent = createMainActivityIntent();
            context.startActivity(intent);
            Log.d(TAG, "方案1: 直接启动MainActivity");
            
            // 延迟退出浮动模式
            handler.postDelayed(() -> exitFloatingModeDirectly(playerManager), 300);
            
        } catch (Exception e) {
            Log.e(TAG, "方案1失败，尝试方案2", e);
            
            // 方案2: 通过PackageManager启动
            try {
                PackageManager pm = context.getPackageManager();
                Intent launchIntent = pm.getLaunchIntentForPackage(context.getPackageName());
                if (launchIntent != null) {
                    enhanceIntent(launchIntent, playerManager);
                    context.startActivity(launchIntent);
                    Log.d(TAG, "方案2: 通过PackageManager启动成功");
                    
                    handler.postDelayed(() -> exitFloatingModeDirectly(playerManager), 500);
                }
            } catch (Exception e2) {
                Log.e(TAG, "方案2也失败，使用方案3", e2);
                
                // 方案3: 延迟重试
                handler.postDelayed(() -> {
                    try {
                        Intent retryIntent = createMainActivityIntent();
                        context.startActivity(retryIntent);
                        handler.postDelayed(() -> exitFloatingModeDirectly(playerManager), 300);
                    } catch (Exception e3) {
                        Log.e(TAG, "所有方案都失败", e3);
                        // 最后只能直接退出浮动模式
                        exitFloatingModeDirectly(playerManager);
                    }
                }, 1000);
            }
        }
    }
    
    /**
     * 创建主Activity的Intent
     */
    private Intent createMainActivityIntent() {
        Intent intent = new Intent(context, MainActivity.class);
        
        // 设置全面的标志位
        intent.setFlags(
            Intent.FLAG_ACTIVITY_NEW_TASK |           // 新任务
            Intent.FLAG_ACTIVITY_REORDER_TO_FRONT |   // 移到前台
            Intent.FLAG_ACTIVITY_CLEAR_TOP |          // 清除上层Activity
            Intent.FLAG_ACTIVITY_SINGLE_TOP |         // 单例模式
            Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED // 必要时重置任务
        );
        
        return intent;
    }
    
    /**
     * 增强Intent，添加状态信息
     */
    private void enhanceIntent(Intent intent, VideoPlayerManager playerManager) {
        intent.putExtra("from_floating_window", true);
        intent.putExtra("should_restore_playback", true);
        intent.putExtra("video_playing", playerManager.isPlaying());
        intent.putExtra("video_paused", playerManager.isPaused());
        intent.putExtra("resume_timestamp", System.currentTimeMillis());
        
        Log.d(TAG, "增强Intent: playing=" + playerManager.isPlaying() + 
                   ", paused=" + playerManager.isPaused());
    }
    
    /**
     * 直接退出浮动模式
     */
    private void exitFloatingModeDirectly(VideoPlayerManager playerManager) {
        Log.d(TAG, "直接退出浮动模式");
        handler.post(() -> {
            if (playerManager != null) {
                playerManager.exitFloatingMode();
            }
        });
    }
    
    /**
     * 释放资源
     */
    public void release() {
        if (handler != null) {
            handler.removeCallbacksAndMessages(null);
        }
    }
}
