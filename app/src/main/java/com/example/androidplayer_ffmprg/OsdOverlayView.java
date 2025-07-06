package com.example.androidplayer_ffmprg;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.util.AttributeSet;
import android.view.View;

public class OsdOverlayView extends View {
    private String osdText = "";

    public OsdOverlayView(Context context) {
        super(context);
    }

    public OsdOverlayView(Context context, AttributeSet attrs) {
        super(context, attrs);
    }

    public void setOsdText(String text) {
        osdText = text;
        postInvalidate();
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        Paint paint = new Paint();
        paint.setColor(Color.BLACK);
        paint.setTextSize(40);
        paint.setAntiAlias(true);
        canvas.drawText(osdText, 20, 60, paint);
    }
}