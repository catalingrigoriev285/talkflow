package com.example.talkflow.chat;

import android.app.Activity;
import android.app.Dialog;
import android.graphics.Color;
import android.graphics.drawable.ColorDrawable;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.view.animation.OvershootInterpolator;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.annotation.Nullable;
import androidx.emoji2.emojipicker.EmojiPickerView;

import com.example.talkflow.BaseActivity;
import com.example.talkflow.R;

import com.google.android.material.bottomsheet.BottomSheetDialog;

/**
 * Telegram-style long-press on a message: a bar of quick reactions above the bubble (plus
 * "more" for any emoji) and the actions card (Reply, Edit, Forward, Copy, Save, Delete) below it, over a
 * dimmed chat. Both are positioned next to the pressed bubble and kept on screen.
 */
public final class MessageActions {

    /** The quick reactions, in bar order. */
    public static final String[] QUICK = {"👍", "❤️", "🔥", "😂", "😮", "😢", "🙏"};
    /** Toggled by double-tapping a message. */
    static final String DOUBLE_TAP = "👍";

    interface Callback {
        void onReact(String emoji);

        void onReply();

        void onEdit();

        void onForward();

        void onCopy();

        void onSave();

        void onDelete();
    }

    /** What the pressed message allows. */
    static final class Options {
        boolean outgoing;
        boolean canReact;
        boolean canReply;
        boolean canEdit;
        boolean canForward;
        boolean canCopy;
        boolean canSave;
        @Nullable
        String myReaction;
    }

    private MessageActions() {
    }

    static void show(Activity activity, View anchor, Options options, Callback callback) {
        Dialog dialog = new Dialog(activity);
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);
        View root = LayoutInflater.from(activity).inflate(R.layout.dialog_message_actions, (ViewGroup) null, false);
        dialog.setContentView(root);
        Window window = dialog.getWindow();
        if (window != null) {
            window.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
            window.setLayout(WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT);
            window.setGravity(Gravity.TOP | Gravity.START);
            window.addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND);
            window.setDimAmount(0.35f);
        }
        root.setOnClickListener(v -> dialog.dismiss());

        LinearLayout bar = root.findViewById(R.id.reaction_bar);
        View card = root.findViewById(R.id.action_card);
        bar.setClickable(true); // taps between the emoji don't dismiss
        card.setClickable(true);

        if (options.canReact) {
            int size = BaseActivity.dp(activity, 40);
            for (int i = 0; i < QUICK.length; i++) {
                String emoji = QUICK[i];
                TextView option = new TextView(activity);
                option.setText(emoji);
                option.setTextSize(TypedValue.COMPLEX_UNIT_SP, 24);
                option.setGravity(Gravity.CENTER);
                option.setIncludeFontPadding(false);
                option.setBackgroundResource(R.drawable.bg_reaction_option);
                option.setActivated(emoji.equals(options.myReaction));
                option.setContentDescription(activity.getString(R.string.reaction_with, emoji));
                option.setOnClickListener(v -> {
                    dialog.dismiss();
                    callback.onReact(emoji);
                });
                bar.addView(option, i, new LinearLayout.LayoutParams(size, size));
            }
            root.findViewById(R.id.reaction_more).setOnClickListener(v -> {
                dialog.dismiss();
                pickAnyEmoji(activity, callback);
            });
        } else {
            bar.setVisibility(View.GONE);
        }

        bindRow(root, R.id.action_reply, options.canReply, dialog, callback::onReply);
        bindRow(root, R.id.action_edit, options.canEdit, dialog, callback::onEdit);
        bindRow(root, R.id.action_forward, options.canForward, dialog, callback::onForward);
        bindRow(root, R.id.action_copy, options.canCopy, dialog, callback::onCopy);
        bindRow(root, R.id.action_save, options.canSave, dialog, callback::onSave);
        bindRow(root, R.id.action_delete, true, dialog, callback::onDelete);

        bar.setAlpha(0f);
        card.setAlpha(0f);
        root.post(() -> place(activity, root, anchor, bar, card, options.outgoing));
        dialog.show();
    }

    private static void bindRow(View root, int id, boolean visible, Dialog dialog, Runnable action) {
        View row = root.findViewById(id);
        row.setVisibility(visible ? View.VISIBLE : View.GONE);
        row.setOnClickListener(v -> {
            dialog.dismiss();
            action.run();
        });
    }

    /** Bar above the bubble and card below it, flipped or stacked when there's no room. */
    private static void place(Activity activity, View root, View anchor, View bar, View card, boolean outgoing) {
        int[] rootAt = new int[2];
        int[] anchorAt = new int[2];
        root.getLocationOnScreen(rootAt);
        anchor.getLocationOnScreen(anchorAt);
        float left = anchorAt[0] - rootAt[0];
        float top = anchorAt[1] - rootAt[1];
        float right = left + anchor.getWidth();
        float bottom = top + anchor.getHeight();
        int margin = BaseActivity.dp(activity, 8);
        int gap = BaseActivity.dp(activity, 6);
        int width = root.getWidth();
        int height = root.getHeight();
        boolean hasBar = bar.getVisibility() == View.VISIBLE;
        int barW = hasBar ? bar.getWidth() : 0;
        int barH = hasBar ? bar.getHeight() : 0;
        int barSpace = hasBar ? barH + gap : 0;
        int cardW = card.getWidth();
        int cardH = card.getHeight();

        float barY = top - gap - barH;
        float cardY = bottom + gap;
        boolean barFits = !hasBar || barY >= margin;
        boolean cardFits = cardY + cardH <= height - margin;
        if (!cardFits && barFits && top - gap - cardH - barSpace >= margin) {
            // Near the bottom: both above the message.
            cardY = top - gap - cardH;
            barY = cardY - barSpace;
        } else if (!barFits && bottom + gap + barSpace + cardH <= height - margin) {
            // Near the top: both below the message.
            barY = bottom + gap;
            cardY = barY + barSpace;
        } else if (!barFits || !cardFits) {
            // A message taller than the screen: keep both visible, stacked.
            barY = clamp(barY, margin, height - margin - barSpace - cardH);
            cardY = clamp(cardY, barY + barSpace, height - margin - cardH);
        }

        bar.setX(clamp(outgoing ? right - barW : left, margin, width - margin - barW));
        bar.setY(barY);
        card.setX(clamp(outgoing ? right - cardW : left, margin, width - margin - cardW));
        // setY() is translationY under the hood, so the slide-in animates around the final
        // position instead of overwriting it.
        float cardShift = cardY - card.getTop();

        bar.setPivotX(outgoing ? barW : 0);
        bar.setPivotY(barH);
        bar.setScaleX(0.6f);
        bar.setScaleY(0.6f);
        bar.animate().alpha(1f).scaleX(1f).scaleY(1f).setDuration(220)
                .setInterpolator(new OvershootInterpolator(1.4f)).start();
        card.setTranslationY(cardShift - BaseActivity.dp(activity, 8));
        card.animate().alpha(1f).translationY(cardShift).setDuration(180).start();
    }

    private static float clamp(float value, float min, float max) {
        return max < min ? min : Math.max(min, Math.min(max, value));
    }

    /** "More": the full emoji picker in a bottom sheet. */
    private static void pickAnyEmoji(Activity activity, Callback callback) {
        BottomSheetDialog sheet = new BottomSheetDialog(activity);
        EmojiPickerView picker = new EmojiPickerView(activity);
        picker.setLayoutParams(new ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                BaseActivity.dp(activity, 380)));
        picker.setOnEmojiPickedListener(item -> {
            sheet.dismiss();
            callback.onReact(item.getEmoji());
        });
        sheet.setContentView(picker);
        sheet.show();
    }
}
