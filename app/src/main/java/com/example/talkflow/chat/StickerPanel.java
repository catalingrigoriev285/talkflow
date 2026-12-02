package com.example.talkflow.chat;

import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.recyclerview.widget.GridLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import com.example.talkflow.R;

/**
 * The Stickers tab of the composer's emoji panel. A sticker is an emoji sent on its own as a
 * {@code type: "sticker"} message and drawn large, without a bubble. The set is fixed and
 * uses old emoji only, so Android 7 can draw every one.
 */
final class StickerPanel {

    interface OnPick {
        void onPick(String sticker);
    }

    private static final int COLUMNS = 5;

    private static final String[] STICKERS = {
            "😀", "😂", "🤣", "😍", "😘", "😎", "🤔", "😴", "😭", "😡",
            "😱", "🤗", "😇", "🙄", "😜", "❤️", "💔", "💕", "💖", "💋",
            "👍", "👏", "🙏", "💪", "👋", "🐶", "🐱", "🐼", "🦊", "🐻",
            "🐵", "🦄", "🐸", "🐧", "🐥", "🎉", "🎂", "🍕", "🍔", "☕",
            "🍻", "⚽", "🔥", "🌈", "☀️"};

    private StickerPanel() {
    }

    static void attach(RecyclerView grid, OnPick onPick) {
        grid.setLayoutManager(new GridLayoutManager(grid.getContext(), COLUMNS));
        grid.setAdapter(new RecyclerView.Adapter<RecyclerView.ViewHolder>() {
            @NonNull
            @Override
            public RecyclerView.ViewHolder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
                View view = LayoutInflater.from(parent.getContext()).inflate(R.layout.item_sticker, parent, false);
                return new RecyclerView.ViewHolder(view) {
                };
            }

            @Override
            public void onBindViewHolder(@NonNull RecyclerView.ViewHolder holder, int position) {
                String sticker = STICKERS[position];
                ((TextView) holder.itemView).setText(sticker);
                holder.itemView.setOnClickListener(v -> onPick.onPick(sticker));
            }

            @Override
            public int getItemCount() {
                return STICKERS.length;
            }
        });
    }
}
