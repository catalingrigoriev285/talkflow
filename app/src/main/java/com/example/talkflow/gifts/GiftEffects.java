package com.example.talkflow.gifts;

import android.animation.ValueAnimator;
import android.app.Activity;
import android.app.Dialog;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.drawable.Drawable;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.animation.LinearInterpolator;
import android.view.animation.OvershootInterpolator;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.annotation.Nullable;

import com.example.talkflow.BaseActivity;

import java.util.Random;

/**
 * Opening a gift: the screen dims, the gift pops in and a burst of the gift's emoji and
 * sparkles flies out and falls. Drawn in code, there are no animation files. A tap (or a few
 * seconds) closes it.
 */
public final class GiftEffects {

    private static final long SHOW_MS = 4200;
    private static final long BURST_MS = 3200;

    private GiftEffects() {
    }

    public static void play(Activity activity, GiftCatalog.Gift gift, @Nullable CharSequence caption) {
        play(activity, gift.emoji, GiftCatalog.background(activity, gift, 100),
                activity.getString(gift.nameRes), caption, null);
    }

    /**
     * The same effect for anything drawn as an emoji on a round card (an unlocked achievement).
     *
     * @param onClosed run when it closes, however that happens
     */
    public static void play(Activity activity, String symbol, Drawable background, CharSequence title,
                            @Nullable CharSequence caption, @Nullable Runnable onClosed) {
        if (activity.isFinishing() || activity.isDestroyed()) {
            if (onClosed != null) onClosed.run();
            return;
        }
        Dialog dialog = new Dialog(activity, android.R.style.Theme_Translucent_NoTitleBar);
        FrameLayout root = new FrameLayout(activity);
        root.setBackgroundColor(0xB3000000);

        Burst burst = new Burst(activity, symbol);
        root.addView(burst, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        LinearLayout center = new LinearLayout(activity);
        center.setOrientation(LinearLayout.VERTICAL);
        center.setGravity(Gravity.CENTER_HORIZONTAL);
        TextView emoji = new TextView(activity);
        emoji.setText(symbol);
        emoji.setTextSize(TypedValue.COMPLEX_UNIT_SP, 96);
        emoji.setTextColor(0xFF000000);
        emoji.setGravity(Gravity.CENTER);
        int size = BaseActivity.dp(activity, 200);
        emoji.setBackground(background);
        center.addView(emoji, new LinearLayout.LayoutParams(size, size));
        TextView name = label(activity, title, 24);
        name.setTypeface(android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL));
        center.addView(name);
        if (caption != null && caption.length() > 0) center.addView(label(activity, caption, 16));
        root.addView(center, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER));

        root.setOnClickListener(v -> dialog.dismiss());
        dialog.setContentView(root);
        Runnable close = () -> {
            if (dialog.isShowing() && !activity.isFinishing() && !activity.isDestroyed()) dialog.dismiss();
        };
        dialog.setOnDismissListener(d -> {
            root.removeCallbacks(close);
            burst.stop();
            emoji.animate().cancel();
            if (onClosed != null) onClosed.run();
        });
        dialog.show();

        emoji.setScaleX(0f);
        emoji.setScaleY(0f);
        emoji.animate().scaleX(1f).scaleY(1f).setDuration(520)
                .setInterpolator(new OvershootInterpolator(2.4f)).start();
        name.setAlpha(0f);
        name.animate().alpha(1f).setStartDelay(300).setDuration(300).start();
        burst.start();
        root.postDelayed(close, SHOW_MS);
    }

    private static TextView label(Context context, CharSequence text, int sp) {
        TextView view = new TextView(context);
        view.setText(text);
        view.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        view.setTextColor(0xFFFFFFFF);
        view.setGravity(Gravity.CENTER);
        int pad = BaseActivity.dp(context, 24);
        view.setPadding(pad, BaseActivity.dp(context, 12), pad, 0);
        return view;
    }

    /** Pieces thrown from the middle of the screen that slow down sideways and fall. */
    private static final class Burst extends View {
        private static final int COUNT = 36;

        private final String[] symbol = new String[COUNT];
        private final float[] angle = new float[COUNT];
        private final float[] speed = new float[COUNT];
        private final float[] size = new float[COUNT];
        private final float[] spin = new float[COUNT];
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final ValueAnimator clock = ValueAnimator.ofFloat(0f, 1f);
        private float t;

        Burst(Context context, String emoji) {
            super(context);
            Random random = new Random();
            float density = context.getResources().getDisplayMetrics().density;
            for (int i = 0; i < COUNT; i++) {
                symbol[i] = i % 3 == 0 ? "✨" : emoji;
                angle[i] = (float) (random.nextFloat() * Math.PI * 2);
                speed[i] = (260 + random.nextFloat() * 520) * density; // px per second at the start
                size[i] = (16 + random.nextFloat() * 22) * density;
                spin[i] = (random.nextFloat() - 0.5f) * 360;
            }
            paint.setTextAlign(Paint.Align.CENTER);
            clock.setDuration(BURST_MS);
            clock.setInterpolator(new LinearInterpolator());
            clock.addUpdateListener(a -> {
                t = (float) a.getAnimatedValue();
                invalidate();
            });
        }

        void start() {
            clock.start();
        }

        void stop() {
            clock.cancel();
        }

        @Override
        protected void onDraw(Canvas canvas) {
            if (t <= 0f || t >= 1f) return;
            float seconds = t * BURST_MS / 1000f;
            float density = getResources().getDisplayMetrics().density;
            float gravity = 520 * density;
            float cx = getWidth() / 2f;
            float cy = getHeight() / 2f;
            // The throw fades out (drag), gravity keeps pulling.
            float travelled = (float) (1 - Math.exp(-2.2f * seconds)) / 2.2f;
            paint.setAlpha((int) (255 * Math.min(1f, (1f - t) * 3f)));
            for (int i = 0; i < COUNT; i++) {
                float x = cx + (float) Math.cos(angle[i]) * speed[i] * travelled;
                float y = cy + (float) Math.sin(angle[i]) * speed[i] * travelled
                        + 0.5f * gravity * seconds * seconds;
                paint.setTextSize(size[i]);
                canvas.save();
                canvas.rotate(spin[i] * seconds, x, y);
                canvas.drawText(symbol[i], x, y, paint);
                canvas.restore();
            }
        }
    }
}
