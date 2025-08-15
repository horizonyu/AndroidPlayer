package com.example.androidplayer_ffmprg;

import android.app.PictureInPictureParams;
import android.app.RemoteAction;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.res.Configuration;
import android.graphics.drawable.Icon;
import android.os.Build;
import android.util.Log;
import android.util.Rational;
import android.view.Surface;

import java.util.ArrayList;


import androidx.annotation.RequiresApi;
import com.example.androidplayer_ffmprg.MainActivity;

/**
 * 画中画播放器类
 * 继承自FFmpegPlayer，支持Android原生PiP模式
 * 当应用进入后台时自动切换到PiP模式
 */
public class PiPPlayer extends FFmpegPlayer {
    private static final String TAG = "PiPPlayer-yzh";
    
    // PiP动作常量
    private static final String ACTION_MEDIA_CONTROL = "media_control";
    private static final String EXTRA_CONTROL_TYPE = "control_type";
    private static final int CONTROL_TYPE_PLAY = 1;
    private static final int CONTROL_TYPE_PAUSE = 2;
    private static final int CONTROL_TYPE_FULLSCREEN = 3;
    private static final int CONTROL_TYPE_CLOSE = 4;
    
    // PiP相关
    private boolean isPiPMode = false;
    private boolean isPlaying = false;
    private boolean isPaused = false;
    private String currentUrl = "";
    
    // 广播接收器
    private BroadcastReceiver pipControlReceiver;
    
    // 回调接口
    public interface PiPStateListener {
        void onEnterPiP();
        void onExitPiP();
        void onPiPError(String error);
    }
    
    private PiPStateListener pipStateListener;
    
    public PiPPlayer(Context context) {
        super(context);
        Log.d(TAG, "PiPPlayer created");
        setupPiPControlReceiver();
    }
    
    /**
     * 设置PiP状态监听器
     */
    public void setPiPStateListener(PiPStateListener listener) {
        this.pipStateListener = listener;
    }
    
    @Override
    public void play(String url) {
        this.currentUrl = url;
        this.isPlaying = true;
        
        Log.d(TAG, "PiP player starting to play: " + url);
        
        // Surface将由MainActivity设置，这里不需要手动设置
        
        super.play(url);
        Log.d(TAG, "PiP player started playing: " + url);
    }
    
    @Override
    public void pause() {
        super.pause();
        isPaused = true;
        Log.d(TAG, "PiP player paused");
    }
    
    @Override
    public void resume() {
        super.resume();
        isPaused = false;
        Log.d(TAG, "PiP player resumed");
    }
    
    @Override
    public void stop() {
        super.stop();
        this.isPlaying = false;
        this.isPaused = false;
        Log.d(TAG, "PiP player stopped");
    }
    
    @Override
    public void release() {
        super.release();
        this.isPlaying = false;
        this.isPaused = false;
        
        // 注销广播接收器
        if (pipControlReceiver != null && context != null) {
            try {
                context.unregisterReceiver(pipControlReceiver);
            } catch (IllegalArgumentException e) {
                Log.w(TAG, "Receiver not registered: " + e.getMessage());
            }
        }
        
        Log.d(TAG, "PiP player released");
    }
    
    /**
     * 进入PiP模式
     */
    @RequiresApi(api = Build.VERSION_CODES.O)
    public boolean enterPiPMode() {
        if (!isPlaying || currentUrl.isEmpty()) {
            Log.w(TAG, "Cannot enter PiP mode: not playing or no URL");
            return false;
        }
        
        if (!isPiPSupported()) {
            Log.w(TAG, "PiP mode not supported on this device");
            if (pipStateListener != null) {
                pipStateListener.onPiPError("当前设备不支持PiP模式");
            }
            return false;
        }
        
        try {
            // 创建PiP参数
            PictureInPictureParams.Builder builder = new PictureInPictureParams.Builder();
            
            // 设置宽高比（16:9）
            builder.setAspectRatio(new Rational(16, 9));
            
            // 设置自动进入PiP模式（仅Android 12+支持）
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                builder.setAutoEnterEnabled(true);
            }
            
            // 设置退出PiP模式时的行为（仅Android 12+支持）
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                builder.setSeamlessResizeEnabled(true);
            }
            
            // 添加PiP控制动作
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                builder.setActions(createPiPActions());
            }
            
            // 应用PiP参数
            if (context instanceof MainActivity) {
                MainActivity activity = (MainActivity) context;
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    activity.enterPictureInPictureMode(builder.build());
                    isPiPMode = true;
                    Log.d(TAG, "Entered PiP mode successfully");
                    
                    if (pipStateListener != null) {
                        pipStateListener.onEnterPiP();
                    }
                    return true;
                }
            } else {
                Log.w(TAG, "Context is not MainActivity");
                if (pipStateListener != null) {
                    pipStateListener.onPiPError("无法获取MainActivity引用");
                }
            }
        } catch (Exception e) {
            Log.e(TAG, "Error entering PiP mode", e);
            if (pipStateListener != null) {
                pipStateListener.onPiPError("进入PiP模式失败: " + e.getMessage());
            }
        }
        
        return false;
    }
    
    /**
     * 退出PiP模式（恢复到正常模式）
     */
    @RequiresApi(api = Build.VERSION_CODES.O)
    public void exitPiPMode() {
        if (isPiPMode && context instanceof MainActivity) {
            isPiPMode = false;
            Log.d(TAG, "Exited PiP mode");
            
            if (pipStateListener != null) {
                pipStateListener.onExitPiP();
            }
        }
    }
    
    /**
     * 检查是否支持PiP模式
     */
    public static boolean isPiPSupported() {
        return Build.VERSION.SDK_INT >= Build.VERSION_CODES.O;
    }
    
    /**
     * 检查当前是否在PiP模式
     */
    public boolean isInPiPMode() {
        return isPiPMode;
    }
    
    /**
     * 检查是否正在播放
     */
    public boolean isPlaying() {
        return isPlaying;
    }
    
    /**
     * 检查是否暂停
     */
    public boolean isPaused() {
        return isPaused;
    }
    
    /**
     * 获取当前播放的URL
     */
    public String getCurrentUrl() {
        return currentUrl;
    }
    
    /**
     * 获取Context引用（用于测试和调试）
     */
    protected Context getContext() {
        return context;
    }
    
    /**
     * 处理配置变化（如PiP模式切换）
     */
    public void onConfigurationChanged(Configuration newConfig) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            if (newConfig.screenLayout == Configuration.SCREENLAYOUT_SIZE_SMALL) {
                // 进入PiP模式
                if (!isPiPMode && isPlaying) {
                    enterPiPMode();
                }
            } else {
                // 退出PiP模式
                if (isPiPMode) {
                    isPiPMode = false;
                    if (pipStateListener != null) {
                        pipStateListener.onExitPiP();
                    }
                }
            }
        }
    }
    
    /**
     * 处理PiP模式变化
     */
    public void onPictureInPictureModeChanged(boolean isInPictureInPictureMode) {
        this.isPiPMode = isInPictureInPictureMode;
        Log.d(TAG, "PiP mode changed: " + isInPictureInPictureMode);
        
        if (isInPictureInPictureMode) {
            if (pipStateListener != null) {
                pipStateListener.onEnterPiP();
            }
        } else {
            if (pipStateListener != null) {
                pipStateListener.onExitPiP();
            }
        }
    }
    
    /**
     * 设置PiP控制广播接收器
     */
    private void setupPiPControlReceiver() {
        pipControlReceiver = new BroadcastReceiver() {
            @Override
            public void onReceive(Context context, Intent intent) {
                if (ACTION_MEDIA_CONTROL.equals(intent.getAction())) {
                    int controlType = intent.getIntExtra(EXTRA_CONTROL_TYPE, 0);
                    handlePiPControlAction(controlType);
                }
            }
        };
        
        // 注册广播接收器
        if (context != null) {
            IntentFilter filter = new IntentFilter(ACTION_MEDIA_CONTROL);
            context.registerReceiver(pipControlReceiver, filter);
        }
    }
    
    /**
     * 创建PiP控制动作
     */
    @RequiresApi(api = Build.VERSION_CODES.O)
    private ArrayList<RemoteAction> createPiPActions() {
        ArrayList<RemoteAction> actions = new ArrayList<>();
        
        try {
            // 播放/暂停按钮
            Intent playPauseIntent = new Intent(ACTION_MEDIA_CONTROL);
            playPauseIntent.putExtra(EXTRA_CONTROL_TYPE, isPaused ? CONTROL_TYPE_PLAY : CONTROL_TYPE_PAUSE);
            
            android.app.PendingIntent playPausePendingIntent;
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                playPausePendingIntent = android.app.PendingIntent.getBroadcast(
                    context, CONTROL_TYPE_PLAY, playPauseIntent, 
                    android.app.PendingIntent.FLAG_UPDATE_CURRENT | android.app.PendingIntent.FLAG_IMMUTABLE);
            } else {
                playPausePendingIntent = android.app.PendingIntent.getBroadcast(
                    context, CONTROL_TYPE_PLAY, playPauseIntent, 
                    android.app.PendingIntent.FLAG_UPDATE_CURRENT);
            }
            
            Icon playPauseIcon = Icon.createWithResource(context, 
                isPaused ? android.R.drawable.ic_media_play : android.R.drawable.ic_media_pause);
            
            RemoteAction playPauseAction = new RemoteAction(
                playPauseIcon,
                isPaused ? "播放" : "暂停",
                isPaused ? "播放视频" : "暂停视频",
                playPausePendingIntent
            );
            actions.add(playPauseAction);
            
            // 全屏按钮
            Intent fullscreenIntent = new Intent(ACTION_MEDIA_CONTROL);
            fullscreenIntent.putExtra(EXTRA_CONTROL_TYPE, CONTROL_TYPE_FULLSCREEN);
            
            android.app.PendingIntent fullscreenPendingIntent;
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                fullscreenPendingIntent = android.app.PendingIntent.getBroadcast(
                    context, CONTROL_TYPE_FULLSCREEN, fullscreenIntent, 
                    android.app.PendingIntent.FLAG_UPDATE_CURRENT | android.app.PendingIntent.FLAG_IMMUTABLE);
            } else {
                fullscreenPendingIntent = android.app.PendingIntent.getBroadcast(
                    context, CONTROL_TYPE_FULLSCREEN, fullscreenIntent, 
                    android.app.PendingIntent.FLAG_UPDATE_CURRENT);
            }
            
            Icon fullscreenIcon = Icon.createWithResource(context, R.drawable.ic_pip_fullscreen);
            
            RemoteAction fullscreenAction = new RemoteAction(
                fullscreenIcon,
                "全屏",
                "退出画中画模式",
                fullscreenPendingIntent
            );
            actions.add(fullscreenAction);
            
            // 关闭按钮
            Intent closeIntent = new Intent(ACTION_MEDIA_CONTROL);
            closeIntent.putExtra(EXTRA_CONTROL_TYPE, CONTROL_TYPE_CLOSE);
            
            android.app.PendingIntent closePendingIntent;
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                closePendingIntent = android.app.PendingIntent.getBroadcast(
                    context, CONTROL_TYPE_CLOSE, closeIntent, 
                    android.app.PendingIntent.FLAG_UPDATE_CURRENT | android.app.PendingIntent.FLAG_IMMUTABLE);
            } else {
                closePendingIntent = android.app.PendingIntent.getBroadcast(
                    context, CONTROL_TYPE_CLOSE, closeIntent, 
                    android.app.PendingIntent.FLAG_UPDATE_CURRENT);
            }
            
            Icon closeIcon = Icon.createWithResource(context, R.drawable.ic_pip_close);
            
            RemoteAction closeAction = new RemoteAction(
                closeIcon,
                "关闭",
                "停止播放并关闭",
                closePendingIntent
            );
            actions.add(closeAction);
            
        } catch (Exception e) {
            Log.e(TAG, "创建PiP动作时出错", e);
        }
        
        return actions;
    }
    
    /**
     * 处理PiP控制动作
     */
    private void handlePiPControlAction(int controlType) {
        Log.d(TAG, "处理PiP控制动作: " + controlType);
        
        switch (controlType) {
            case CONTROL_TYPE_PLAY:
                resume();
                break;
            case CONTROL_TYPE_PAUSE:
                pause();
                break;
            case CONTROL_TYPE_FULLSCREEN:
                // 退出PiP模式，返回主应用
                if (context instanceof MainActivity) {
                    MainActivity activity = (MainActivity) context;
                    activity.runOnUiThread(() -> {
                        // 将应用带回前台
                        Intent intent = new Intent(context, MainActivity.class);
                        intent.setFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT);
                        context.startActivity(intent);
                    });
                }
                break;
            case CONTROL_TYPE_CLOSE:
                stop();
                // 关闭PiP模式
                if (context instanceof MainActivity) {
                    MainActivity activity = (MainActivity) context;
                    activity.finishAndRemoveTask();
                }
                break;
        }
        
        // 更新PiP动作按钮状态
        if (isPiPMode && Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            updatePiPActions();
        }
    }
    
    /**
     * 更新PiP动作按钮
     */
    @RequiresApi(api = Build.VERSION_CODES.O)
    private void updatePiPActions() {
        if (context instanceof MainActivity) {
            MainActivity activity = (MainActivity) context;
            PictureInPictureParams.Builder builder = new PictureInPictureParams.Builder();
            builder.setActions(createPiPActions());
            activity.setPictureInPictureParams(builder.build());
        }
    }
}
