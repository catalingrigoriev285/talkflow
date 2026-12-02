package com.example.talkflow.constellation;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.util.AttributeSet;
import android.util.TypedValue;
import android.view.GestureDetector;
import android.view.MotionEvent;
import android.view.ScaleGestureDetector;
import android.view.View;
import android.view.animation.LinearInterpolator;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.content.ContextCompat;
import androidx.core.graphics.ColorUtils;

import com.example.talkflow.BaseActivity;
import com.example.talkflow.R;

import java.util.Random;

/**
 * The sky of the Friend Constellation: me in the middle, a star per friend and a line between
 * friends who chat with each other, over small twinkling background dots. Drag to move, pinch
 * to zoom, double-tap to reset, tap a star to pick it. The sky colour itself is the screen's
 * background; this view only draws on top of it.
 */
public class ConstellationView extends View {

    interface OnStarClick {
        void onStarClick(Constellation.Star star);
    }

    private static final long TWINKLE_MS = 4_000;
    private static final int DUST = 90;
    private static final float MIN_ZOOM = 0.6f;
    private static final float MAX_ZOOM = 4f;
    /** Names are drawn for every star up to this many; with more, only when zoomed in. */
    private static final int NAMES_UP_TO = 12;
    private static final long DAY_MS = 24 * 60 * 60 * 1000L;

    private final Paint dustPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint linePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint starPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint textPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final int lineColor;
    private final int meColor;
    private final float density;
    private final ValueAnimator animator = ValueAnimator.ofFloat(0f, 1f);
    private final ScaleGestureDetector scaleDetector;
    private final GestureDetector gestureDetector;

    /** Background dots: x and y as fractions of the view, radius in dp, and a twinkle offset. */
    private final float[] dust = new float[DUST * 4];

    @Nullable
    private Constellation.Graph graph;
    private String[] labels = new String[0];
    private int[] colors = new int[0];
    private float[] glow = new float[0];
    private int selected = -1;
    @Nullable
    private OnStarClick onStarClick;

    private float phase;
    private float zoom = 1f;
    private float panX;
    private float panY;

    public ConstellationView(Context context, @Nullable AttributeSet attrs) {
        super(context, attrs);
        density = getResources().getDisplayMetrics().density;
        lineColor = ContextCompat.getColor(context, R.color.tf_constellation_line);
        meColor = ContextCompat.getColor(context, R.color.tf_constellation_me);
        linePaint.setStyle(Paint.Style.STROKE);
        linePaint.setStrokeCap(Paint.Cap.ROUND);
        textPaint.setTextAlign(Paint.Align.CENTER);
        textPaint.setTextSize(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, 12,
                getResources().getDisplayMetrics()));
        textPaint.setShadowLayer(BaseActivity.dp(context, 3), 0, 0, Color.BLACK);
        dustPaint.setColor(Color.WHITE);

        Random random = new Random(7); // the same sky every time
        for (int i = 0; i < DUST; i++) {
            dust[i * 4] = random.nextFloat();
            dust[i * 4 + 1] = random.nextFloat();
            dust[i * 4 + 2] = 0.5f + random.nextFloat();
            dust[i * 4 + 3] = random.nextFloat();
        }

        animator.setDuration(TWINKLE_MS);
        animator.setRepeatCount(ValueAnimator.INFINITE);
        animator.setInterpolator(new LinearInterpolator());
        animator.addUpdateListener(a -> {
            phase = (float) a.getAnimatedValue();
            invalidate();
        });

        scaleDetector = new ScaleGestureDetector(context, new ScaleGestureDetector.SimpleOnScaleGestureListener() {
            @Override
            public boolean onScale(@NonNull ScaleGestureDetector detector) {
                float next = Math.max(MIN_ZOOM, Math.min(MAX_ZOOM, zoom * detector.getScaleFactor()));
                float ratio = next / zoom;
                // Keep the point between the fingers where it is.
                float fx = detector.getFocusX() - getWidth() / 2f;
                float fy = detector.getFocusY() - getHeight() / 2f;
                panX = fx - (fx - panX) * ratio;
                panY = fy - (fy - panY) * ratio;
                zoom = next;
                clampPan();
                invalidate();
                return true;
            }
        });
        gestureDetector = new GestureDetector(context, new GestureDetector.SimpleOnGestureListener() {
            @Override
            public boolean onDown(@NonNull MotionEvent e) {
                return true;
            }

            @Override
            public boolean onScroll(@Nullable MotionEvent e1, @NonNull MotionEvent e2, float distanceX, float distanceY) {
                if (scaleDetector.isInProgress()) return false;
                panX -= distanceX;
                panY -= distanceY;
                clampPan();
                invalidate();
                return true;
            }

            @Override
            public boolean onSingleTapUp(@NonNull MotionEvent e) {
                tap(e.getX(), e.getY());
                performClick();
                return true;
            }

            @Override
            public boolean onDoubleTap(@NonNull MotionEvent e) {
                zoom = 1f;
                panX = 0f;
                panY = 0f;
                invalidate();
                return true;
            }
        });
    }

    void setOnStarClick(@Nullable OnStarClick listener) {
        onStarClick = listener;
    }

    @Nullable
    Constellation.Graph graph() {
        return graph;
    }

    /** Shows a new sky;the star that was picked stays picked if it is still there. */
    void setGraph(@Nullable Constellation.Graph next) {
        String picked = graph != null && selected >= 0 ? graph.stars.get(selected).uid : null;
        graph = next;
        selected = -1;
        int n = next == null ? 0 : next.stars.size();
        labels = new String[n];
        colors = new int[n];
        glow = new float[n];
        long now = System.currentTimeMillis();
        for (int i = 0; i < n; i++) {
            Constellation.Star star = next.stars.get(i);
            if (star.uid.equals(picked)) selected = i;
            labels[i] = star.name.length() > 16 ? star.name.substring(0, 15).trim() + "…" : star.name;
            // A hint of the person's avatar colour; friends I wrote with lately shine brighter.
            colors[i] = star.me ? meColor : ColorUtils.blendARGB(Color.WHITE, BaseActivity.avatarColor(star.name), 0.35f);
            long age = now - star.lastAt;
            glow[i] = star.me || age < DAY_MS ? 1f : age < 7 * DAY_MS ? 0.8f : age < 30 * DAY_MS ? 0.6f : 0.45f;
        }
        invalidate();
    }

    /** Picks a star (its lines are highlighted), or none. */
    void select(@Nullable Constellation.Star star) {
        selected = graph == null || star == null ? -1 : graph.stars.indexOf(star);
        invalidate();
    }

    private float reach() {
        return Math.max(0f, Math.min(getWidth(), getHeight()) / 2f - 48 * density);
    }

    private float screenX(Constellation.Star star) {
        return getWidth() / 2f + panX + star.x * reach() * zoom;
    }

    private float screenY(Constellation.Star star) {
        return getHeight() / 2f + panY + star.y * reach() * zoom;
    }

    private float coreRadius(Constellation.Star star) {
        return (star.me ? 6f : 3f + Math.min(star.links, 6) * 0.8f) * density;
    }

    private void clampPan() {
        float limit = reach() * zoom;
        panX = Math.max(-limit, Math.min(limit, panX));
        panY = Math.max(-limit, Math.min(limit, panY));
    }

    private void tap(float x, float y) {
        int hit = -1;
        if (graph != null) {
            float best = 28 * density;
            for (int i = 0; i < graph.stars.size(); i++) {
                Constellation.Star star = graph.stars.get(i);
                float d = (float) Math.hypot(screenX(star) - x, screenY(star) - y);
                if (d < best && !star.me) {
                    best = d;
                    hit = i;
                }
            }
        }
        selected = hit;
        invalidate();
        if (hit >= 0 && onStarClick != null) onStarClick.onStarClick(graph.stars.get(hit));
    }

    @Override
    public boolean onTouchEvent(MotionEvent event) {
        scaleDetector.onTouchEvent(event);
        gestureDetector.onTouchEvent(event);
        return true;
    }

    @Override
    public boolean performClick() {
        return super.performClick();
    }

    @Override
    protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        if (!animator.isStarted()) animator.start();
    }

    @Override
    protected void onDetachedFromWindow() {
        animator.cancel();
        super.onDetachedFromWindow();
    }

    @Override
    protected void onDraw(@NonNull Canvas canvas) {
        int w = getWidth();
        int h = getHeight();
        for (int i = 0; i < DUST; i++) {
            dustPaint.setAlpha((int) (70 + 130 * twinkle(dust[i * 4 + 3])));
            canvas.drawCircle(dust[i * 4] * w, dust[i * 4 + 1] * h, dust[i * 4 + 2] * density, dustPaint);
        }
        Constellation.Graph graph = this.graph;
        if (graph == null || graph.stars.isEmpty()) return;
        int n = graph.stars.size();
        Constellation.Star me = graph.stars.get(0);

        // My own lines, faint: they hold the sky together but say nothing new.
        linePaint.setStrokeWidth(density);
        for (int i = 1; i < n; i++) {
            Constellation.Star star = graph.stars.get(i);
            linePaint.setColor(ColorUtils.setAlphaComponent(Color.WHITE, selected == i ? 110 : 26));
            canvas.drawLine(screenX(me), screenY(me), screenX(star), screenY(star), linePaint);
        }
        // The lines between friends.
        for (int[] edge : graph.edges) {
            boolean picked = edge[0] == selected || edge[1] == selected;
            linePaint.setStrokeWidth((picked ? 2.2f : 1.5f) * density);
            linePaint.setColor(ColorUtils.setAlphaComponent(lineColor, selected < 0 ? 170 : picked ? 255 : 45));
            Constellation.Star a = graph.stars.get(edge[0]);
            Constellation.Star b = graph.stars.get(edge[1]);
            canvas.drawLine(screenX(a), screenY(a), screenX(b), screenY(b), linePaint);
        }

        boolean allNames = n - 1 <= NAMES_UP_TO || zoom >= 1.6f;
        for (int i = 0; i < n; i++) {
            Constellation.Star star = graph.stars.get(i);
            float x = screenX(star);
            float y = screenY(star);
            boolean near = selected >= 0 && (i == selected || linked(graph, i, selected));
            float shine = selected < 0 || near || star.me ? glow[i] : glow[i] * 0.45f;
            float radius = coreRadius(star) * (0.92f + 0.16f * twinkle(i * 0.37f)) * (i == selected ? 1.35f : 1f);
            starPaint.setColor(ColorUtils.setAlphaComponent(colors[i], (int) (34 * shine)));
            canvas.drawCircle(x, y, radius * 3.4f, starPaint);
            starPaint.setColor(ColorUtils.setAlphaComponent(colors[i], (int) (80 * shine)));
            canvas.drawCircle(x, y, radius * 1.9f, starPaint);
            starPaint.setColor(ColorUtils.setAlphaComponent(colors[i], (int) (255 * shine)));
            canvas.drawCircle(x, y, radius, starPaint);
            if (allNames || near || star.me) {
                textPaint.setColor(ColorUtils.setAlphaComponent(Color.WHITE, (int) (235 * Math.max(shine, 0.6f))));
                canvas.drawText(labels[i], x, y + radius + 16 * density, textPaint);
            }
        }
    }

    /** 0…1, smoothly up and down once per turn of the animator. */
    private float twinkle(float offset) {
        return 0.5f + 0.5f * (float) Math.sin((phase + offset) * 2 * Math.PI);
    }

    private static boolean linked(Constellation.Graph graph, int a, int b) {
        for (int[] edge : graph.edges) {
            if ((edge[0] == a && edge[1] == b) || (edge[0] == b && edge[1] == a)) return true;
        }
        return false;
    }
}
