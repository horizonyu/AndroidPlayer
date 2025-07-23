package com.example.androidplayer_ffmprg;

import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.view.SurfaceHolder;
import android.view.SurfaceView;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;

import androidx.appcompat.app.AppCompatActivity;


import android.os.Bundle;
import android.view.Surface;
import android.view.SurfaceView;
import androidx.appcompat.app.AppCompatActivity;
import androidx.recyclerview.widget.RecyclerView;
import androidx.recyclerview.widget.StaggeredGridLayoutManager;
import java.util.*;

import android.os.Bundle;
import android.view.Surface;
import android.view.SurfaceView;
import android.view.View;
import androidx.appcompat.app.AppCompatActivity;
import androidx.recyclerview.widget.RecyclerView;
import androidx.recyclerview.widget.StaggeredGridLayoutManager;
import java.util.*;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public class MainActivity extends AppCompatActivity {
    private RecyclerView recyclerView;
    private LiveListAdapter adapter;
    private List<LiveItem> liveList = new ArrayList<>();

    // 只维护两个播放器实例
    private final FFmpegPlayer[] players = new FFmpegPlayer[2];
    // 记录当前player绑定的position
    private final int[] playerPositions = {-1, -1};
    // 记录position对应的SurfaceView
    private final Map<Integer, SurfaceView> positionSurfaceMap = new HashMap<>();

    private Handler handler = new Handler(Looper.getMainLooper());
    private Runnable updateRunnable = this::updatePlayingItems;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_main);

        // 假数据
        for (int i = 0; i < 20; i++) {
            liveList.add(new LiveItem("直播" + (i+1), "http://beauty-tx-flv-live.meituan.net/mtlr/11630694_b17866_05c71481c7dc476_FHD.flv", R.drawable.ic_launcher_background));
        }

        recyclerView = findViewById(R.id.recyclerView);
        recyclerView.setLayoutManager(new StaggeredGridLayoutManager(2, StaggeredGridLayoutManager.VERTICAL));
        adapter = new LiveListAdapter(this, liveList, new LiveListAdapter.SurfaceCallback() {
            @Override
            public void onSurfaceReady(int position, SurfaceView surfaceView) {
                positionSurfaceMap.put(position, surfaceView);
                updatePlayingItems();
            }
            @Override
            public void onSurfaceDestroyed(int position) {
                positionSurfaceMap.remove(position);
                stopPlayerForPosition(position);
            }
        });
        recyclerView.setAdapter(adapter);

        recyclerView.addOnScrollListener(new RecyclerView.OnScrollListener() {

            @Override
            public void onScrolled(RecyclerView rv, int dx, int dy) {
                handler.removeCallbacks(updateRunnable);
                handler.postDelayed(updateRunnable, 150); // 150ms防抖
            }
        });

        recyclerView.post(this::updatePlayingItems);
    }

    private void updatePlayingItems() {
        StaggeredGridLayoutManager lm = (StaggeredGridLayoutManager) recyclerView.getLayoutManager();
        int[] firsts = lm.findFirstCompletelyVisibleItemPositions(null);
        int[] lasts = lm.findLastCompletelyVisibleItemPositions(null);

        // 收集所有完全可见的item
        Set<Integer> visible = new TreeSet<>();
        for (int pos : firsts) if (pos != RecyclerView.NO_POSITION) visible.add(pos);
        for (int pos : lasts) if (pos != RecyclerView.NO_POSITION) visible.add(pos);

        // 只取前两个
        List<Integer> playList = new ArrayList<>(visible);
        while (playList.size() > 2) playList.remove(playList.size() - 1);

        // 停止不在 playList 的播放器
        for (int i = 0; i < 2; i++) {
            int oldPos = playerPositions[i];
            if (oldPos != -1 && !playList.contains(oldPos)) {
                stopPlayerForPosition(oldPos);
                playerPositions[i] = -1;
            }
        }

        // 启动新的播放器
        for (int i = 0; i < playList.size(); i++) {
            int pos = playList.get(i);
            if (playerPositions[0] == pos || playerPositions[1] == pos) continue; // 已经在播放
            SurfaceView surfaceView = positionSurfaceMap.get(pos);
            if (surfaceView == null) continue; // SurfaceView还没ready

            // 找到空闲的player
            int playerIndex = (playerPositions[0] == -1) ? 0 : 1;
            startPlayerForPosition(playerIndex, pos, surfaceView);
            playerPositions[playerIndex] = pos;
        }
    }
    private final ExecutorService playerExecutor = Executors.newSingleThreadExecutor();
    private void startPlayerForPosition(int playerIndex, int position, SurfaceView surfaceView) {
        LiveItem item = liveList.get(position);

        playerExecutor.execute(() -> {
            if (players[playerIndex] == null) {
                players[playerIndex] = new FFmpegPlayer(this);
            } else {
                players[playerIndex].stop();
                players[playerIndex].setSurface(null);
            }
            players[playerIndex].setSurface(surfaceView.getHolder().getSurface());
            players[playerIndex].play(item.streamUrl);

            // UI操作要切回主线程
            runOnUiThread(() -> {
                RecyclerView.ViewHolder vh = recyclerView.findViewHolderForAdapterPosition(position);
                if (vh instanceof LiveListAdapter.LiveViewHolder) {
                    ((LiveListAdapter.LiveViewHolder) vh).cover.setVisibility(View.GONE);
                }
            });
        });
    }

    private void stopPlayerForPosition(int position) {
        for (int i = 0; i < 2; i++) {
            if (playerPositions[i] == position && players[i] != null) {
                int finalI = i;
                playerExecutor.execute(() -> {
                    players[finalI].stop();
                    players[finalI].setSurface(null);

                    runOnUiThread(() -> {
                        RecyclerView.ViewHolder vh = recyclerView.findViewHolderForAdapterPosition(position);
                        if (vh instanceof LiveListAdapter.LiveViewHolder) {
                            ((LiveListAdapter.LiveViewHolder) vh).cover.setVisibility(View.VISIBLE);
                        }
                    });
                });
                playerPositions[i] = -1;
            }
        }
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        playerExecutor.shutdownNow();
        for (FFmpegPlayer player : players) {
            if (player != null) player.release();
        }
    }
}