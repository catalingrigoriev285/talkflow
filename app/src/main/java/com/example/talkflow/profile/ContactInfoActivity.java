package com.example.talkflow.profile;

import android.content.Context;
import android.content.Intent;
import android.os.Bundle;
import android.text.TextUtils;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import com.example.talkflow.BaseActivity;
import com.example.talkflow.R;
import com.example.talkflow.achievements.AchievementCatalog;
import com.example.talkflow.achievements.Achievements;
import com.example.talkflow.achievements.AchievementsActivity;
import com.example.talkflow.call.CallActivity;
import com.example.talkflow.chat.ChatActivity;
import com.example.talkflow.chat.ChatStats;
import com.example.talkflow.gifts.GiftCatalog;
import com.example.talkflow.gifts.GiftEffects;
import com.example.talkflow.gifts.GiftSheet;
import com.example.talkflow.gifts.Gifts;
import com.example.talkflow.gifts.GiftsActivity;
import com.example.talkflow.media.AvatarLoader;

import com.google.android.material.appbar.MaterialToolbar;
import com.google.firebase.auth.FirebaseUser;
import com.google.android.gms.tasks.Task;
import com.google.android.gms.tasks.Tasks;
import com.google.firebase.firestore.AggregateQuerySnapshot;
import com.google.firebase.firestore.AggregateSource;
import com.google.firebase.firestore.CollectionReference;
import com.google.firebase.firestore.DocumentReference;
import com.google.firebase.firestore.DocumentSnapshot;
import com.google.firebase.firestore.FirebaseFirestore;
import com.google.firebase.firestore.ListenerRegistration;
import com.google.firebase.firestore.Query;
import com.google.firebase.firestore.Source;

import java.text.DateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Map;

/** WhatsApp-style contact info: photo, name, last seen, mood, about, email, phone, gifts, stats and "Clear chat". */
public class ContactInfoActivity extends BaseActivity {

    static final String EXTRA_CHAT_ID = "chat_id";
    static final String EXTRA_NAME = "name";

    private String chatId;
    private String otherUid;
    private String name;
    private ListenerRegistration userListener;
    private DocumentSnapshot userDoc;
    private final android.os.Handler handler = new android.os.Handler(android.os.Looper.getMainLooper());
    private final Runnable statusRefresh = new Runnable() {
        @Override
        public void run() {
            ((TextView) findViewById(R.id.status)).setText(Presence.formatStatus(ContactInfoActivity.this, userDoc));
            bindMood(); // it may have expired
            handler.postDelayed(this, 30_000);
        }
    };

    public static Intent intent(Context context, String chatId, String name) {
        return new Intent(context, ContactInfoActivity.class)
                .putExtra(EXTRA_CHAT_ID, chatId)
                .putExtra(EXTRA_NAME, name);
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        FirebaseUser user = requireUser();
        if (user == null) return;
        chatId = getIntent().getStringExtra(EXTRA_CHAT_ID);
        name = getIntent().getStringExtra(EXTRA_NAME);
        if (chatId == null) {
            finish();
            return;
        }
        otherUid = otherMember(chatId, user.getUid());
        if (name == null) name = getString(R.string.app_name);

        setContentView(R.layout.activity_contact_info);
        setupEdgeToEdge(findViewById(R.id.app_bar), findViewById(R.id.scroll), true);
        MaterialToolbar toolbar = findViewById(R.id.toolbar);
        toolbar.setNavigationOnClickListener(v -> finish());

        bind(null);
        findViewById(R.id.action_message).setOnClickListener(v -> finish());
        findViewById(R.id.action_call).setOnClickListener(v -> CallActivity.startOutgoing(this, chatId, name, false));
        findViewById(R.id.action_video_call).setOnClickListener(v -> CallActivity.startOutgoing(this, chatId, name, true));
        findViewById(R.id.action_gift).setOnClickListener(v -> sendGift(user));
        findViewById(R.id.gifts_open).setOnClickListener(v -> startActivity(GiftsActivity.intent(this, otherUid, name)));
        findViewById(R.id.achievements_open).setOnClickListener(v ->
                startActivity(AchievementsActivity.intent(this, otherUid, name)));
        findViewById(R.id.row_clear_chat).setOnClickListener(v -> ChatActivity.confirmClearChat(this, chatId));
    }

    @Override
    protected void onStart() {
        super.onStart();
        if (otherUid == null) return;
        userListener = FirebaseFirestore.getInstance().collection(USERS).document(otherUid)
                .addSnapshotListener((doc, e) -> {
                    if (doc != null && doc.exists()) bind(doc);
                });
        handler.post(statusRefresh);
        loadStats();
        loadGifts();
    }

    @Override
    protected void onStop() {
        handler.removeCallbacks(statusRefresh);
        if (userListener != null) userListener.remove();
        super.onStop();
    }

    private void bind(DocumentSnapshot doc) {
        userDoc = doc;
        if (doc != null && !TextUtils.isEmpty(doc.getString("name"))) name = doc.getString("name");
        if (doc != null) AvatarLoader.noteVersion(otherUid, doc.getLong("photoVersion"));
        AvatarLoader.bind(findViewById(R.id.avatar), otherUid, name);
        ((TextView) findViewById(R.id.name)).setText(name);
        ((TextView) findViewById(R.id.status)).setText(Presence.formatStatus(this, doc));
        bindMood();
        bindAchievements();

        String bio = doc == null ? null : doc.getString("bio");
        ((TextView) findViewById(R.id.about)).setText(
                TextUtils.isEmpty(bio) ? getString(R.string.default_about) : bio);
        setRow(R.id.username, Profiles.handle(doc));
        // Present only while the person shows them (Privacy settings).
        setRow(R.id.email, doc == null ? null : doc.getString("email"));
        setRow(R.id.phone, doc == null ? null : Phones.display(doc.getString("phone")));
    }

    private void setRow(int id, String value) {
        TextView row = findViewById(id);
        row.setVisibility(TextUtils.isEmpty(value) ? View.GONE : View.VISIBLE);
        row.setText(value);
    }

    /** A line of the Stats card, which appears with its first line. */
    private void setStat(int id, String value) {
        setRow(id, value);
        if (!TextUtils.isEmpty(value)) findViewById(R.id.stats_card).setVisibility(View.VISIBLE);
    }

    private void bindMood() {
        Status mood = Status.from(userDoc);
        setRow(R.id.mood, mood == null ? null : mood.label());
    }

    /**
     * The Stats card. Counts are Firestore aggregate queries (a read per 1000 messages, with
     * equality filters only, so no index is needed); the emoji come from the messages already
     * cached on this phone. Whatever fails just stays hidden.
     */
    private void loadStats() {
        FirebaseUser me = requireUser();
        if (me == null) return;
        DocumentReference chatRef = FirebaseFirestore.getInstance().collection(CHATS).document(chatId);
        CollectionReference messages = chatRef.collection(MESSAGES);

        chatRef.get().addOnSuccessListener(chat -> {
            int streak = ChatStats.currentStreak(chat);
            setStat(R.id.stat_streak, streak == 0 ? null
                    : getResources().getQuantityString(R.plurals.stat_streak, streak, streak));
        });

        messages.orderBy("createdAt").limit(1).get().addOnSuccessListener(first -> {
            Date since = first.isEmpty() ? null : first.getDocuments().get(0).getDate("createdAt");
            setStat(R.id.stat_since, since == null ? null : getString(R.string.stat_since,
                    DateFormat.getDateInstance(DateFormat.LONG, appLocale(this)).format(since)));
        });

        Task<AggregateQuerySnapshot> mine = count(messages.whereEqualTo("senderId", me.getUid()));
        Task<AggregateQuerySnapshot> theirs = count(messages.whereEqualTo("senderId", otherUid));
        Tasks.whenAllSuccess(mine, theirs).addOnSuccessListener(done -> {
            long sent = mine.getResult().getCount();
            long received = theirs.getResult().getCount();
            setStat(R.id.stat_messages, sent + received == 0 ? null
                    : getString(R.string.stat_messages, sent, received, name));
        });

        Task<AggregateQuerySnapshot> photos = count(messages.whereEqualTo("type", "image"));
        Task<AggregateQuerySnapshot> voice = count(messages.whereEqualTo("type", "voice"));
        Task<AggregateQuerySnapshot> calls = count(messages.whereEqualTo("type", "call"));
        Tasks.whenAllSuccess(photos, voice, calls).addOnSuccessListener(done -> {
            long p = photos.getResult().getCount();
            long v = voice.getResult().getCount();
            long c = calls.getResult().getCount();
            setStat(R.id.stat_media, p + v + c == 0 ? null : getString(R.string.stat_media, p, v, c));
        });

        messages.orderBy("createdAt").limitToLast(ChatActivity.MESSAGE_LIMIT).get(Source.CACHE)
                .addOnSuccessListener(recent -> {
                    List<String> top = ChatStats.topEmoji(recent.getDocuments(), 3);
                    setStat(R.id.stat_emoji, top.isEmpty() ? null
                            : getString(R.string.stat_emoji, TextUtils.join("  ", top)));
                });
    }

    private void sendGift(FirebaseUser me) {
        GiftSheet.show(this, me.getUid(), name, (gift, note) -> {
            DocumentReference chatRef = FirebaseFirestore.getInstance().collection(CHATS).document(chatId);
            Gifts.send(this, chatRef, me.getUid(), myName(me), otherUid, gift, note)
                    .addOnFailureListener(e ->
                            Toast.makeText(this, authErrorMessage(this, e), Toast.LENGTH_LONG).show());
            GiftEffects.play(this, gift, getString(R.string.gift_sent_to, name));
        });
    }

    /**
     * The Achievements card: the latest few this person unlocked, as a strip that opens the
     * whole collection. They come with the profile document, so it costs no read.
     */
    private void bindAchievements() {
        Map<String, Long> shown = Achievements.shown(userDoc);
        List<AchievementCatalog.Achievement> unlocked = new ArrayList<>();
        for (AchievementCatalog.Achievement a : AchievementCatalog.all()) {
            if (shown.containsKey(a.id)) unlocked.add(a);
        }
        findViewById(R.id.achievements_card).setVisibility(unlocked.isEmpty() ? View.GONE : View.VISIBLE);
        if (unlocked.isEmpty()) return;
        unlocked.sort((a, b) -> Long.compare(shown.get(b.id), shown.get(a.id)));
        ((TextView) findViewById(R.id.achievements_title))
                .setText(getString(R.string.achievements_title_count, unlocked.size()));
        LinearLayout strip = findViewById(R.id.achievements_strip);
        strip.removeAllViews();
        int tile = dp(this, 52);
        int gap = dp(this, 8);
        int room = getResources().getDisplayMetrics().widthPixels - dp(this, 32);
        int fits = Math.max(1, (room + gap) / (tile + gap));
        for (int i = 0; i < unlocked.size() && i < fits; i++) {
            AchievementCatalog.Achievement a = unlocked.get(i);
            TextView view = new TextView(this);
            view.setText(a.emoji);
            view.setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 26);
            view.setTextColor(0xFF000000);
            view.setGravity(android.view.Gravity.CENTER);
            view.setBackground(AchievementCatalog.background(this, a, 14, true));
            view.setContentDescription(a.name(this));
            LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(tile, tile);
            if (i > 0) params.setMarginStart(gap);
            strip.addView(view, params);
        }
    }

    /**
     * The Gifts card: the newest few gifts this person shows, as a strip that opens the whole
     * collection. One query per visit, a read per visible gift.
     */
    private void loadGifts() {
        Gifts.query(otherUid, false).get().addOnSuccessListener(snapshot -> {
            List<Gifts.Received> gifts = Gifts.list(snapshot);
            findViewById(R.id.gifts_card).setVisibility(gifts.isEmpty() ? View.GONE : View.VISIBLE);
            if (gifts.isEmpty()) return;
            ((TextView) findViewById(R.id.gifts_title)).setText(getString(R.string.gifts_title_count, gifts.size()));
            LinearLayout strip = findViewById(R.id.gifts_strip);
            strip.removeAllViews();
            // As many tiles as fit the width.
            int tile = dp(this, 52);
            int gap = dp(this, 8);
            int room = getResources().getDisplayMetrics().widthPixels - dp(this, 32);
            int fits = Math.max(1, (room + gap) / (tile + gap));
            for (int i = 0; i < gifts.size() && i < fits; i++) {
                GiftCatalog.Gift gift = gifts.get(i).gift;
                TextView view = new TextView(this);
                view.setText(gift.emoji);
                view.setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 26);
                view.setTextColor(0xFF000000);
                view.setGravity(android.view.Gravity.CENTER);
                view.setBackground(GiftCatalog.background(this, gift, 14));
                view.setContentDescription(getString(gift.nameRes));
                LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(tile, tile);
                if (i > 0) params.setMarginStart(gap);
                strip.addView(view, params);
            }
        });
    }

    private static Task<AggregateQuerySnapshot> count(Query query) {
        return query.count().get(AggregateSource.SERVER);
    }
}
