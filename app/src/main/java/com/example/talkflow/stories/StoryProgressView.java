package com.example.talkflow.stories;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.util.AttributeSet;
import android.view.View;

import androidx.annotation.Nullable;

/** The bars at the top of a story: one per story, the current one filling up as it plays. */
public final class StoryProgressView extends View {

    private final Paint track = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF rect = new RectF();
    private int count;
    private int current;
    private float progress;

    public StoryProgressView(Context context, @Nullable AttributeSet attrs) {
        super(context, attrs);
        track.setColor(0x66FFFFFF);
        fill.setColor(0xFFFFFFFF);
    }

    /** @param progress 0–1 of the story at index {@code current} */
    public void set(int count, int current, float progress) {
        this.count = count;
        this.current = current;
        this.progress = Math.max(0f, Math.min(1f, progress));
        invalidate();
    }

    @Override
    protected void onDraw(Canvas canvas) {
        if (count <= 0) return;
        float gap = getResources().getDisplayMetrics().density * 4;
        float height = getHeight();
        float width = (getWidth() - gap * (count - 1)) / count;
        float radius = height / 2;
        boolean rtl = getLayoutDirection() == LAYOUT_DIRECTION_RTL;
        for (int i = 0; i < count; i++) {
            int slot = rtl ? count - 1 - i : i;
            float left = slot * (width + gap);
            rect.set(left, 0, left + width, height);
            canvas.drawRoundRect(rect, radius, radius, track);
            float done = i < current ? 1f : i == current ? progress : 0f;
            if (done <= 0f) continue;
            if (rtl) rect.left = rect.right - width * done;
            else rect.right = left + width * done;
            canvas.drawRoundRect(rect, radius, radius, fill);
        }
    }
}
