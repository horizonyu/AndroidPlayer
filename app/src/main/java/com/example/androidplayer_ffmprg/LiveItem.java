package com.example.androidplayer_ffmprg;

public class LiveItem {
    public String title;
    public String streamUrl;
    public int coverResId; // drawable resource id

    public LiveItem(String title, String streamUrl, int coverResId) {
        this.title = title;
        this.streamUrl = streamUrl;
        this.coverResId = coverResId;
    }
}
