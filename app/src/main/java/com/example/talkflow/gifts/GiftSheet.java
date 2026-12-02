package com.example.talkflow.gifts;

import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.recyclerview.widget.GridLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import com.example.talkflow.BaseActivity;
import com.example.talkflow.R;

import com.google.android.material.bottomsheet.BottomSheetBehavior;
import com.google.android.material.bottomsheet.BottomSheetDialog;
import com.google.android.material.button.MaterialButton;
import com.google.firebase.firestore.ListenerRegistration;

import java.util.ArrayList;
import java.util.List;

/**
 * "Send a gift": a bottom sheet with my coins and the catalog by category. Choosing a gift
 * shows it with a field for a note and the button that sends it. While the sheet is open it
 * follows {@code private/{me}} for the balance and collects today's coins.
 */
public final class GiftSheet {

    public interface OnSend {
        void onSend(GiftCatalog.Gift gift, String note);
    }

    private static final int COLUMNS = 3;

    private GiftSheet() {
    }

    public static void show(BaseActivity activity, String myUid, String otherName, OnSend onSend) {
        BottomSheetDialog sheet = new BottomSheetDialog(activity);
        View view = activity.getLayoutInflater().inflate(R.layout.sheet_gift, (ViewGroup) null, false);
        ((TextView) view.findViewById(R.id.gift_sheet_title))
                .setText(activity.getString(R.string.gift_send_to, otherName));
        ((TextView) view.findViewById(R.id.gift_coins_hint))
                .setText(activity.getString(R.string.gift_coins_hint, Gifts.DAILY));
        TextView balanceView = view.findViewById(R.id.gift_balance);
        RecyclerView grid = view.findViewById(R.id.gift_grid);
        View confirm = view.findViewById(R.id.gift_confirm);
        TextView previewEmoji = view.findViewById(R.id.gift_preview_emoji);
        TextView previewName = view.findViewById(R.id.gift_preview_name);
        TextView note = view.findViewById(R.id.gift_note_input);
        View notEnough = view.findViewById(R.id.gift_not_enough);
        MaterialButton send = view.findViewById(R.id.gift_send);

        // What the sheet knows right now: my coins and the gift being confirmed.
        long[] balance = {Gifts.balance(null)};
        GiftCatalog.Gift[] chosen = {null};
        Runnable refresh = () -> {
            balanceView.setText(String.valueOf(Math.max(0, balance[0])));
            balanceView.setContentDescription(activity.getResources().getQuantityString(
                    R.plurals.gift_coins, (int) Math.max(0, balance[0]), (int) Math.max(0, balance[0])));
            GiftCatalog.Gift gift = chosen[0];
            if (gift == null) return;
            boolean enough = balance[0] >= gift.price;
            send.setEnabled(enough);
            notEnough.setVisibility(enough ? View.GONE : View.VISIBLE);
        };

        List<Object> rows = new ArrayList<>();
        int category = -1;
        for (GiftCatalog.Gift gift : GiftCatalog.all()) {
            if (gift.category != category) {
                category = gift.category;
                rows.add(category);
            }
            rows.add(gift);
        }
        GridLayoutManager layout = new GridLayoutManager(activity, COLUMNS);
        layout.setSpanSizeLookup(new GridLayoutManager.SpanSizeLookup() {
            @Override
            public int getSpanSize(int position) {
                return rows.get(position) instanceof Integer ? COLUMNS : 1;
            }
        });
        grid.setLayoutManager(layout);
        grid.setAdapter(new Adapter(rows, gift -> {
            chosen[0] = gift;
            grid.setVisibility(View.GONE);
            confirm.setVisibility(View.VISIBLE);
            previewEmoji.setText(gift.emoji);
            previewEmoji.setBackground(GiftCatalog.background(activity, gift, 28));
            previewName.setText(gift.nameRes);
            send.setText(activity.getResources().getQuantityString(R.plurals.gift_send_for, gift.price, gift.price));
            refresh.run();
        }));
        view.findViewById(R.id.gift_back).setOnClickListener(v -> {
            chosen[0] = null;
            confirm.setVisibility(View.GONE);
            grid.setVisibility(View.VISIBLE);
        });
        send.setOnClickListener(v -> {
            GiftCatalog.Gift gift = chosen[0];
            if (gift == null || balance[0] < gift.price) return;
            sheet.dismiss();
            onSend.onSend(gift, note.getText() == null ? "" : note.getText().toString().trim());
        });

        ListenerRegistration coins = Gifts.privateRef(myUid).addSnapshotListener((doc, e) -> {
            if (doc == null) return;
            balance[0] = Gifts.balance(doc);
            refresh.run();
            if (!doc.getMetadata().isFromCache() && !doc.getMetadata().hasPendingWrites()) {
                Gifts.grantDaily(myUid, doc);
            }
        });
        sheet.setOnDismissListener(d -> coins.remove());

        refresh.run();
        sheet.setContentView(view);
        // Open at full height: the catalog scrolls inside, and half a sheet would hide the button.
        sheet.getBehavior().setState(BottomSheetBehavior.STATE_EXPANDED);
        sheet.getBehavior().setSkipCollapsed(true);
        sheet.show();
    }

    private interface OnPick {
        void onPick(GiftCatalog.Gift gift);
    }

    /** Category titles (an Integer row, full width) and gifts. */
    private static final class Adapter extends RecyclerView.Adapter<Adapter.Holder> {
        private static final int HEADER = 0;
        private static final int GIFT = 1;

        private final List<Object> rows;
        private final OnPick onPick;

        Adapter(List<Object> rows, OnPick onPick) {
            this.rows = rows;
            this.onPick = onPick;
        }

        @Override
        public int getItemViewType(int position) {
            return rows.get(position) instanceof Integer ? HEADER : GIFT;
        }

        @NonNull
        @Override
        public Holder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
            return new Holder(LayoutInflater.from(parent.getContext()).inflate(
                    viewType == HEADER ? R.layout.item_gift_header : R.layout.item_gift, parent, false));
        }

        @Override
        public void onBindViewHolder(@NonNull Holder h, int position) {
            Object row = rows.get(position);
            if (row instanceof Integer) {
                ((TextView) h.itemView).setText(GiftCatalog.CATEGORY_NAMES[(Integer) row]);
                return;
            }
            GiftCatalog.Gift gift = (GiftCatalog.Gift) row;
            h.emoji.setText(gift.emoji);
            h.emoji.setBackground(GiftCatalog.background(h.itemView.getContext(), gift, 16));
            h.name.setText(gift.nameRes);
            h.sub.setText(String.valueOf(gift.price));
            h.sub.setCompoundDrawablesRelativeWithIntrinsicBounds(R.drawable.ic_coin, 0, 0, 0);
            h.itemView.setOnClickListener(v -> onPick.onPick(gift));
        }

        @Override
        public int getItemCount() {
            return rows.size();
        }

        static final class Holder extends RecyclerView.ViewHolder {
            // Null in a category title row.
            final TextView emoji;
            final TextView name;
            final TextView sub;

            Holder(View v) {
                super(v);
                emoji = v.findViewById(R.id.gift_item_emoji);
                name = v.findViewById(R.id.gift_item_name);
                sub = v.findViewById(R.id.gift_item_sub);
            }
        }
    }
}
