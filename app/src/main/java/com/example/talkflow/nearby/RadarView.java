package com.example.talkflow.nearby;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.SweepGradient;
import android.util.AttributeSet;
import android.view.View;
import android.view.animation.LinearInterpolator;

import androidx.annotation.Nullable;
import androidx.core.content.ContextCompat;
import androidx.core.graphics.ColorUtils;

import com.example.talkflow.BaseActivity;
import com.example.talkflow.R;

/**
 * The radar on the Nearby screen: concentric rings, and while scanning a rotating sweep and
 * rings pulsing outwards from the centre. Purely decorative; people are placed on top by
 * {@link NearbyActivity} (Nearby Connections doesn't report distance or direction).
 */
public class RadarView extends View {

    private static final int RINGS = 4;
    private static final long TURN_MS = 3_600;

    private final Paint ringPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint pulsePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint sweepPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint fillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final int color;
    private final ValueAnimator animator = ValueAnimator.ofFloat(0f, 1f);

    private float phase;
    private boolean scanning;
    /** A one-off strong ring (a shake), 0…1 from the centre to the edge; below 0 when there is none. */
    private float burst = -1f;
    private final ValueAnimator burstAnimator = ValueAnimator.ofFloat(0f, 1f);

    public RadarView(Context context, @Nullable AttributeSet attrs) {
        super(context, attrs);
        color = ContextCompat.getColor(context, R.color.tf_primary);
        ringPaint.setStyle(Paint.Style.STROKE);
        ringPaint.setStrokeWidth(BaseActivity.dp(context, 1));
        ringPaint.setColor(ColorUtils.setAlphaComponent(color, 60));
        pulsePaint.setStyle(Paint.Style.STROKE);
        pulsePaint.setStrokeWidth(BaseActivity.dp(context, 2));
        fillPaint.setColor(ColorUtils.setAlphaComponent(color, 14));
        animator.setDuration(TURN_MS);
        animator.setRepeatCount(ValueAnimator.INFINITE);
        animator.setInterpolator(new LinearInterpolator());
        animator.addUpdateListener(a -> {
            phase = (float) a.getAnimatedValue();
            invalidate();
        });
    }

    /** One strong ring from the centre to the edge, on top of the usual pulses. */
    void burst() {
        burstAnimator.cancel();
        burstAnimator.removeAllUpdateListeners();
        burstAnimator.setDuration(700);
        burstAnimator.addUpdateListener(a -> {
            float value = (float) a.getAnimatedValue();
            burst = value >= 1f ? -1f : value;
            invalidate();
        });
        burstAnimator.start();
    }

    /** The radius of the outer ring, which is where the radar ends. */
    float radius() {
        return Math.min(getWidth(), getHeight()) / 2f - BaseActivity.dp(getContext(), 6);
    }

    /** Turns the sweep and the pulses on or off (off while permissions are missing). */
    void setScanning(boolean on) {
        if (scanning == on) return;
        scanning = on;
        updateAnimator();
        invalidate();
    }

    private void updateAnimator() {
        boolean run = scanning && isAttachedToWindow();
        if (run && !animator.isStarted()) {
            animator.start();
        } else if (!run && animator.isStarted()) {
            animator.cancel();
        }
    }

    @Override
    protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        updateAnimator();
    }

    @Override
    protected void onDetachedFromWindow() {
        animator.cancel();
        burstAnimator.cancel();
        burst = -1f;
        super.onDetachedFromWindow();
    }

    @Override
    protected void onSizeChanged(int w, int h, int oldW, int oldH) {
        super.onSizeChanged(w, h, oldW, oldH);
        // Transparent for most of the turn, then fading in towards the leading edge.
        sweepPaint.setShader(new SweepGradient(w / 2f, h / 2f,
                new int[]{Color.TRANSPARENT, Color.TRANSPARENT, ColorUtils.setAlphaComponent(color, 90)},
                new float[]{0f, 0.72f, 1f}));
    }

    @Override
    protected void onDraw(Canvas canvas) {
        float cx = getWidth() / 2f;
        float cy = getHeight() / 2f;
        float radius = radius();
        if (radius <= 0) return;
        canvas.drawCircle(cx, cy, radius, fillPaint);
        for (int i = 1; i <= RINGS; i++) {
            canvas.drawCircle(cx, cy, radius * i / RINGS, ringPaint);
        }
        if (burst >= 0f) {
            float width = pulsePaint.getStrokeWidth();
            pulsePaint.setStrokeWidth(width * 3);
            pulsePaint.setColor(ColorUtils.setAlphaComponent(color, (int) (220 * (1f - burst))));
            canvas.drawCircle(cx, cy, radius * burst, pulsePaint);
            pulsePaint.setStrokeWidth(width);
        }
        if (!scanning) return;
        // Two rings travelling from the centre to the edge, fading as they go.
        for (int i = 0; i < 2; i++) {
            float t = (phase + i * 0.5f) % 1f;
            pulsePaint.setColor(ColorUtils.setAlphaComponent(color, (int) (120 * (1f - t))));
            canvas.drawCircle(cx, cy, radius * t, pulsePaint);
        }
        canvas.save();
        canvas.rotate(phase * 360f, cx, cy);
        canvas.drawCircle(cx, cy, radius, sweepPaint);
        canvas.restore();
    }
}
