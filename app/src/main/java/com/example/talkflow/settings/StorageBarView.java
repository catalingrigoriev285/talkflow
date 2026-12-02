package com.example.talkflow.settings;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.util.AttributeSet;
import android.view.View;

import androidx.annotation.Nullable;
import androidx.core.content.ContextCompat;

import com.example.talkflow.R;

/** A rounded horizontal bar split into colored segments, one per storage category. */
public class StorageBarView extends View {

    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path clip = new Path();
    private final RectF bounds = new RectF();
    private final int trackColor;
    private long[] sizes = new long[0];
    private int[] colors = new int[0];

    public StorageBarView(Context context, @Nullable AttributeSet attrs) {
        super(context, attrs);
        trackColor = ContextCompat.getColor(context, R.color.tf_section_gap);
    }

    void setSegments(long[] sizes, int[] colors) {
        this.sizes = sizes.clone();
        this.colors = colors.clone();
        invalidate();
    }

    @Override
    protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        bounds.set(0, 0, w, h);
        clip.reset();
        clip.addRoundRect(bounds, h / 2f, h / 2f, Path.Direction.CW);
    }

    @Override
    protected void onDraw(Canvas canvas) {
        canvas.save();
        canvas.clipPath(clip);
        paint.setColor(trackColor);
        canvas.drawRect(bounds, paint);
        long total = 0;
        for (long size : sizes) total += size;
        if (total > 0) {
            float x = 0;
            float width = getWidth();
            for (int i = 0; i < sizes.length; i++) {
                if (sizes[i] <= 0) continue;
                // Every non-empty category stays visible, however small.
                float w = Math.max(getHeight() / 3f, width * sizes[i] / total);
                paint.setColor(colors[i]);
                canvas.drawRect(x, 0, Math.min(width, x + w), getHeight(), paint);
                x += w;
            }
        }
        canvas.restore();
    }
}
