package com.example.androidplayer_ffmprg;

import android.annotation.SuppressLint;
import android.content.Context;
import android.view.LayoutInflater;
import android.view.SurfaceHolder;
import android.view.SurfaceView;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;
import android.widget.TextView;

import androidx.recyclerview.widget.RecyclerView;

import java.util.List;

import android.content.Context;
import android.view.LayoutInflater;
import android.view.SurfaceHolder;
import android.view.SurfaceView;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;
import android.widget.TextView;

import androidx.recyclerview.widget.RecyclerView;

import java.util.List;

public class LiveListAdapter extends RecyclerView.Adapter<LiveListAdapter.LiveViewHolder> {
    private final List<LiveItem> data;
    private final Context context;
    private final SurfaceCallback callback;

    public interface SurfaceCallback {
        void onSurfaceReady(int position, SurfaceView surfaceView);
        void onSurfaceDestroyed(int position);
    }

    public LiveListAdapter(Context context, List<LiveItem> data, SurfaceCallback callback) {
        this.context = context;
        this.data = data;
        this.callback = callback;
    }

    @Override
    public LiveViewHolder onCreateViewHolder(ViewGroup parent, int viewType) {
        View view = LayoutInflater.from(context).inflate(R.layout.item_live, parent, false);
        return new LiveViewHolder(view);
    }

    @Override
    public void onBindViewHolder(LiveViewHolder holder, @SuppressLint("RecyclerView") int position) {
        LiveItem item = data.get(position);
        holder.title.setText(item.title);
        holder.cover.setImageResource(item.coverResId);

        // SurfaceView生命周期
        holder.surfaceView.getHolder().addCallback(new SurfaceHolder.Callback() {
            @Override
            public void surfaceCreated(SurfaceHolder holder1) {
                callback.onSurfaceReady(position, holder.surfaceView);
            }
            @Override
            public void surfaceChanged(SurfaceHolder holder1, int format, int width, int height) {}
            @Override
            public void surfaceDestroyed(SurfaceHolder holder1) {
                callback.onSurfaceDestroyed(position);
            }
        });
    }

    @Override
    public int getItemCount() {
        return data.size();
    }

    public static class LiveViewHolder extends RecyclerView.ViewHolder {
        public SurfaceView surfaceView;
        public ImageView cover;
        public TextView title;
        public LiveViewHolder(View itemView) {
            super(itemView);
            surfaceView = itemView.findViewById(R.id.surfaceView);
            cover = itemView.findViewById(R.id.cover);
            title = itemView.findViewById(R.id.title);
        }
    }
}
