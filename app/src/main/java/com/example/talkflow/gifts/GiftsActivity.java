package com.example.talkflow.gifts;

import android.content.Context;
import android.content.Intent;
import android.os.Bundle;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.recyclerview.widget.GridLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import com.example.talkflow.BaseActivity;
import com.example.talkflow.R;
import com.example.talkflow.achievements.AchievementCatalog;
import com.example.talkflow.achievements.Achievements;

import com.google.android.material.appbar.MaterialToolbar;
import com.google.android.material.bottomsheet.BottomSheetDialog;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.google.firebase.auth.FirebaseUser;

import java.text.DateFormat;
import java.util.ArrayList;
import java.util.List;

/**
 * The gifts a person received, newest first: mine (from Settings, with the hidden ones and
 * the choice to hide or remove each) or someone else's visible ones (from contact info).
 * Loaded once per visit, a read per gift.
 */
public class GiftsActivity extends BaseActivity {

    private static final String EXTRA_UID = "uid";
    private static final String EXTRA_NAME = "name";

    private final List<Gifts.Received> gifts = new ArrayList<>();
    private final Adapter adapter = new Adapter();
    private String uid;
    private boolean mine;
    private TextView empty;

    /** @param name whose gifts these are, for the title; not used for my own. */
    public static Intent intent(Context context, String uid, String name) {
        return new Intent(context, GiftsActivity.class).putExtra(EXTRA_UID, uid).putExtra(EXTRA_NAME, name);
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        FirebaseUser user = requireUser();
        if (user == null) return;
        uid = getIntent().getStringExtra(EXTRA_UID);
        if (uid == null) uid = user.getUid();
        mine = uid.equals(user.getUid());

        setContentView(R.layout.activity_gifts);
        RecyclerView list = findViewById(R.id.gifts);
        setupEdgeToEdge(findViewById(R.id.app_bar), list, true);
        MaterialToolbar toolbar = findViewById(R.id.toolbar);
        toolbar.setNavigationOnClickListener(v -> finish());
        String name = getIntent().getStringExtra(EXTRA_NAME);
        toolbar.setTitle(mine || name == null ? getString(R.string.gifts_mine) : getString(R.string.gifts_of, name));
        empty = findViewById(R.id.empty);
        if (!mine) empty.setText(R.string.gifts_empty_other);
        list.setLayoutManager(new GridLayoutManager(this, 3));
        list.setAdapter(adapter);
    }

    @Override
    protected void onStart() {
        super.onStart();
        if (uid == null) return;
        Gifts.query(uid, mine).get()
                .addOnSuccessListener(snapshot -> {
                    gifts.clear();
                    gifts.addAll(Gifts.list(snapshot));
                    if (mine) Achievements.noteMax(AchievementCatalog.GIFTS_RECEIVED, gifts.size());
                    changed();
                })
                .addOnFailureListener(e ->
                        Toast.makeText(this, authErrorMessage(this, e), Toast.LENGTH_LONG).show());
    }

    @android.annotation.SuppressLint("NotifyDataSetChanged")
    private void changed() {
        adapter.notifyDataSetChanged();
        empty.setVisibility(gifts.isEmpty() ? View.VISIBLE : View.GONE);
    }

    private void showDetail(Gifts.Received gift) {
        BottomSheetDialog sheet = new BottomSheetDialog(this);
        View view = getLayoutInflater().inflate(R.layout.sheet_gift_detail, (ViewGroup) null, false);
        TextView emoji = view.findViewById(R.id.gift_preview_emoji);
        emoji.setText(gift.gift.emoji);
        emoji.setBackground(GiftCatalog.background(this, gift.gift, 28));
        emoji.setOnClickListener(v -> GiftEffects.play(this, gift.gift, gift.note));
        ((TextView) view.findViewById(R.id.gift_preview_name)).setText(gift.gift.nameRes);
        String from = gift.fromName.isEmpty() ? getString(R.string.unknown_user) : gift.fromName;
        ((TextView) view.findViewById(R.id.gift_detail_from)).setText(gift.at == null
                ? getString(R.string.gift_from, from)
                : getString(R.string.gift_from_on, from,
                        DateFormat.getDateInstance(DateFormat.LONG, appLocale(this)).format(gift.at)));
        TextView note = view.findViewById(R.id.gift_detail_note);
        note.setVisibility(gift.note.isEmpty() ? View.GONE : View.VISIBLE);
        note.setText(gift.note);

        if (mine) {
            TextView hide = view.findViewById(R.id.gift_detail_hide);
            hide.setVisibility(View.VISIBLE);
            hide.setText(gift.hidden ? R.string.gift_show : R.string.gift_hide);
            hide.setOnClickListener(v -> {
                sheet.dismiss();
                boolean hidden = !gift.hidden;
                Gifts.setHidden(uid, gift.id, hidden).addOnFailureListener(e ->
                        Toast.makeText(this, authErrorMessage(this, e), Toast.LENGTH_LONG).show());
                gift.hidden = hidden;
                changed();
            });
            View remove = view.findViewById(R.id.gift_detail_remove);
            remove.setVisibility(View.VISIBLE);
            remove.setOnClickListener(v -> {
                sheet.dismiss();
                new MaterialAlertDialogBuilder(this)
                        .setMessage(R.string.gift_remove_confirm)
                        .setNegativeButton(R.string.cancel, null)
                        .setPositiveButton(R.string.gift_remove, (d, w) -> {
                            Gifts.remove(uid, gift.id).addOnFailureListener(e ->
                                    Toast.makeText(this, authErrorMessage(this, e), Toast.LENGTH_LONG).show());
                            gifts.remove(gift);
                            changed();
                        })
                        .show();
            });
        }
        sheet.setContentView(view);
        sheet.show();
    }

    private final class Adapter extends RecyclerView.Adapter<Holder> {
        @NonNull
        @Override
        public Holder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
            return new Holder(LayoutInflater.from(parent.getContext()).inflate(R.layout.item_gift, parent, false));
        }

        @Override
        public void onBindViewHolder(@NonNull Holder h, int position) {
            Gifts.Received gift = gifts.get(position);
            h.emoji.setText(gift.gift.emoji);
            h.emoji.setBackground(GiftCatalog.background(GiftsActivity.this, gift.gift, 16));
            h.emoji.setAlpha(gift.hidden ? 0.45f : 1f);
            h.name.setText(gift.gift.nameRes);
            h.sub.setText(gift.hidden ? getString(R.string.gift_hidden)
                    : gift.fromName.isEmpty() ? getString(R.string.unknown_user) : gift.fromName);
            h.itemView.setOnClickListener(v -> showDetail(gift));
        }

        @Override
        public int getItemCount() {
            return gifts.size();
        }
    }

    private static final class Holder extends RecyclerView.ViewHolder {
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
