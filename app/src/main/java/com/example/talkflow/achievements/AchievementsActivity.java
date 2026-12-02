package com.example.talkflow.achievements;

import android.content.Context;
import android.content.Intent;
import android.os.Bundle;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ProgressBar;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.recyclerview.widget.GridLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import com.example.talkflow.BaseActivity;
import com.example.talkflow.R;
import com.example.talkflow.achievements.AchievementCatalog.Achievement;
import com.example.talkflow.gifts.Gifts;

import com.google.android.material.appbar.MaterialToolbar;
import com.google.android.material.bottomsheet.BottomSheetDialog;
import com.google.firebase.auth.FirebaseUser;
import com.google.firebase.firestore.AggregateSource;
import com.google.firebase.firestore.FirebaseFirestore;

import java.text.DateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * The whole catalog as a grid, by category, with what was unlocked in colour and the rest
 * grey: mine (from Settings, live, with my progress) or someone else's (from contact info,
 * one read of their profile).
 */
public class AchievementsActivity extends BaseActivity {

    private static final String EXTRA_UID = "uid";
    private static final String EXTRA_NAME = "name";
    private static final int COLUMNS = 3;
    private static final int HEADER = 0;
    private static final int BADGE = 1;

    /** A category title (Integer, its string) or an {@link Achievement}. */
    private final List<Object> rows = new ArrayList<>();
    private final Adapter adapter = new Adapter();
    private final Runnable onProgress = this::changed;
    /** Someone else's unlocked achievements; mine are read from {@link Achievements}. */
    private Map<String, Long> theirs = new HashMap<>();
    private String uid;
    private boolean mine;
    private TextView summary;

    /** @param name whose achievements these are, for the title; not used for my own. */
    public static Intent intent(Context context, String uid, String name) {
        return new Intent(context, AchievementsActivity.class).putExtra(EXTRA_UID, uid).putExtra(EXTRA_NAME, name);
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        FirebaseUser user = requireUser();
        if (user == null) return;
        uid = getIntent().getStringExtra(EXTRA_UID);
        if (uid == null) uid = user.getUid();
        mine = uid.equals(user.getUid());

        setContentView(R.layout.activity_achievements);
        RecyclerView list = findViewById(R.id.achievements);
        setupEdgeToEdge(findViewById(R.id.app_bar), list, true);
        MaterialToolbar toolbar = findViewById(R.id.toolbar);
        toolbar.setNavigationOnClickListener(v -> finish());
        String name = getIntent().getStringExtra(EXTRA_NAME);
        toolbar.setTitle(mine || name == null ? getString(R.string.achievements_mine)
                : getString(R.string.achievements_of, name));
        summary = findViewById(R.id.achievements_summary);

        int category = -1;
        for (Achievement a : AchievementCatalog.all()) {
            if (a.category != category) {
                category = a.category;
                rows.add(AchievementCatalog.CATEGORY_NAMES[category]);
            }
            rows.add(a);
        }
        GridLayoutManager grid = new GridLayoutManager(this, COLUMNS);
        grid.setSpanSizeLookup(new GridLayoutManager.SpanSizeLookup() {
            @Override
            public int getSpanSize(int position) {
                return rows.get(position) instanceof Achievement ? 1 : COLUMNS;
            }
        });
        list.setLayoutManager(grid);
        list.setAdapter(adapter);
        changed();
    }

    @Override
    protected void onStart() {
        super.onStart();
        if (uid == null) return;
        if (mine) {
            Achievements.addObserver(onProgress);
            changed();
            // Gifts arrive while I'm away, so nothing counted them: one aggregate read.
            if (Achievements.count(AchievementCatalog.GIFTS_RECEIVED)
                    < AchievementCatalog.topGoal(AchievementCatalog.GIFTS_RECEIVED)) {
                Gifts.query(uid, true).count().get(AggregateSource.SERVER).addOnSuccessListener(result ->
                        Achievements.noteMax(AchievementCatalog.GIFTS_RECEIVED, result.getCount()));
            }
        } else {
            FirebaseFirestore.getInstance().collection(USERS).document(uid).get()
                    .addOnSuccessListener(doc -> {
                        theirs = Achievements.shown(doc);
                        changed();
                    })
                    .addOnFailureListener(e ->
                            Toast.makeText(this, authErrorMessage(this, e), Toast.LENGTH_LONG).show());
        }
    }

    @Override
    protected void onStop() {
        Achievements.removeObserver(onProgress);
        super.onStop();
    }

    private long unlockedAt(Achievement a) {
        if (mine) return Achievements.unlockedAt(a.id);
        Long at = theirs.get(a.id);
        return at == null ? 0 : at;
    }

    @android.annotation.SuppressLint("NotifyDataSetChanged")
    private void changed() {
        int have = 0;
        List<Achievement> all = AchievementCatalog.all();
        for (Achievement a : all) {
            if (unlockedAt(a) > 0) have++;
        }
        summary.setText(getString(R.string.achievements_summary, have, all.size()));
        adapter.notifyDataSetChanged();
    }

    private void showDetail(Achievement a) {
        long at = unlockedAt(a);
        BottomSheetDialog sheet = new BottomSheetDialog(this);
        View view = getLayoutInflater().inflate(R.layout.sheet_achievement_detail, (ViewGroup) null, false);
        TextView emoji = view.findViewById(R.id.achievement_emoji);
        emoji.setText(a.emoji);
        emoji.setBackground(AchievementCatalog.background(this, a, 64, at > 0));
        emoji.setAlpha(at > 0 ? 1f : 0.6f);
        if (at > 0) emoji.setOnClickListener(v -> Achievements.play(this, a, null));
        ((TextView) view.findViewById(R.id.achievement_name)).setText(a.name(this));
        ((TextView) view.findViewById(R.id.achievement_desc)).setText(a.description(this));

        TextView state = view.findViewById(R.id.achievement_state);
        state.setText(at > 0
                ? getString(R.string.achievement_unlocked_on,
                        DateFormat.getDateInstance(DateFormat.LONG, appLocale(this)).format(new Date(at)))
                : getString(R.string.achievement_locked));
        if (mine && at == 0) {
            int done = (int) Math.min(a.goal, Achievements.count(a.key));
            ProgressBar bar = view.findViewById(R.id.achievement_progress);
            bar.setVisibility(View.VISIBLE);
            bar.setMax(a.goal);
            bar.setProgress(done);
            state.setText(getString(R.string.achievement_progress, done, a.goal));
        }
        TextView reward = view.findViewById(R.id.achievement_reward);
        reward.setVisibility(mine ? View.VISIBLE : View.GONE);
        reward.setText(getResources().getQuantityString(
                at > 0 ? R.plurals.achievement_reward_paid : R.plurals.achievement_reward, a.reward, a.reward));
        sheet.setContentView(view);
        sheet.show();
    }

    private final class Adapter extends RecyclerView.Adapter<RecyclerView.ViewHolder> {
        @Override
        public int getItemViewType(int position) {
            return rows.get(position) instanceof Achievement ? BADGE : HEADER;
        }

        @NonNull
        @Override
        public RecyclerView.ViewHolder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
            LayoutInflater inflater = LayoutInflater.from(parent.getContext());
            if (viewType == HEADER) {
                return new RecyclerView.ViewHolder(inflater.inflate(R.layout.item_gift_header, parent, false)) {
                };
            }
            return new Holder(inflater.inflate(R.layout.item_gift, parent, false));
        }

        @Override
        public void onBindViewHolder(@NonNull RecyclerView.ViewHolder holder, int position) {
            Object row = rows.get(position);
            if (!(row instanceof Achievement)) {
                ((TextView) holder.itemView).setText((Integer) row);
                return;
            }
            Achievement a = (Achievement) row;
            Holder h = (Holder) holder;
            boolean unlocked = unlockedAt(a) > 0;
            h.emoji.setText(a.emoji);
            h.emoji.setBackground(AchievementCatalog.background(AchievementsActivity.this, a, 16, unlocked));
            h.emoji.setAlpha(unlocked ? 1f : 0.45f);
            h.name.setText(a.name(AchievementsActivity.this));
            if (unlocked) {
                h.sub.setText(R.string.achievement_done);
            } else if (mine) {
                h.sub.setText(getString(R.string.achievement_progress,
                        (int) Math.min(a.goal, Achievements.count(a.key)), a.goal));
            } else {
                h.sub.setText(R.string.achievement_locked);
            }
            h.itemView.setOnClickListener(v -> showDetail(a));
        }

        @Override
        public int getItemCount() {
            return rows.size();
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
