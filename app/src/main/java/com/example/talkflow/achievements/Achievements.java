package com.example.talkflow.achievements;

import android.app.Activity;
import android.content.Context;
import android.os.Handler;
import android.os.Looper;

import androidx.annotation.Nullable;

import com.example.talkflow.BaseActivity;
import com.example.talkflow.R;
import com.example.talkflow.achievements.AchievementCatalog.Achievement;
import com.example.talkflow.call.CallActivity;
import com.example.talkflow.gifts.GiftEffects;
import com.example.talkflow.profile.Profiles;
import com.example.talkflow.stories.StoryViewerActivity;

import com.google.firebase.firestore.DocumentReference;
import com.google.firebase.firestore.DocumentSnapshot;
import com.google.firebase.firestore.FieldValue;
import com.google.firebase.firestore.FirebaseFirestore;
import com.google.firebase.firestore.ListenerRegistration;
import com.google.firebase.firestore.SetOptions;
import com.google.firebase.firestore.WriteBatch;

import java.lang.ref.WeakReference;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * My progress towards the achievements of {@link AchievementCatalog} and the unlocking.
 *
 * <p>The counters and what I unlocked live in the owner-only private/{uid} document
 * ({@code achievements {counts {key: n}, unlocked {id: millis}}}), so they follow the account
 * to another phone; users/{uid}.achievements {id: millis} is the copy other people see. The
 * app counts as things happen ({@link #add}, {@link #note}, {@link #noteMax}); one listener
 * follows the document and, when a counter has reached a goal, unlocks in a transaction that
 * also pays the coins, so two phones pay once.
 *
 * <p>There is no server on Spark: like the coins, none of this can be checked by the rules.
 */
public final class Achievements {

    private static final String FIELD = "achievements";
    private static final String COUNTS = "counts";
    private static final String UNLOCKED = "unlocked";

    private static final Map<String, Long> counts = new HashMap<>();
    private static final Map<String, Long> unlocked = new HashMap<>();
    /** Values for {@link #noteMax} that came before the first server snapshot. */
    private static final Map<String, Long> waitingMax = new HashMap<>();
    private static final List<Runnable> observers = new CopyOnWriteArrayList<>();
    private static final Handler main = new Handler(Looper.getMainLooper());

    @Nullable
    private static String uid;
    @Nullable
    private static ListenerRegistration listener;
    private static boolean synced;
    private static boolean unlocking;

    // The celebration, main thread only.
    private static final ArrayDeque<Achievement> toCelebrate = new ArrayDeque<>();
    private static WeakReference<Activity> resumed = new WeakReference<>(null);
    private static WeakReference<Activity> showingOn = new WeakReference<>(null);

    private Achievements() {
    }

    /** Follows the achievements of {@code me}; with null (signed out) it forgets them. */
    public static synchronized void watch(@Nullable String me) {
        if (listener != null) listener.remove();
        listener = null;
        uid = me;
        synced = false;
        unlocking = false;
        counts.clear();
        unlocked.clear();
        waitingMax.clear();
        main.post(toCelebrate::clear);
        if (me == null) return;
        listener = Profiles.privateRef(me).addSnapshotListener((doc, e) -> {
            if (doc != null) apply(me, doc);
        });
    }

    /** Called on the main thread whenever my progress changes. */
    static void addObserver(Runnable observer) {
        observers.add(observer);
    }

    static void removeObserver(Runnable observer) {
        observers.remove(observer);
    }

    static synchronized long count(String key) {
        Long value = counts.get(key);
        return value == null ? 0 : value;
    }

    /** When I unlocked it, 0 if I haven't. */
    static synchronized long unlockedAt(String id) {
        Long at = unlocked.get(id);
        return at == null ? 0 : at;
    }

    /** What a person shows on their profile: achievement id to when it was unlocked. */
    public static Map<String, Long> shown(@Nullable DocumentSnapshot userDoc) {
        Map<String, Long> shown = new HashMap<>();
        if (userDoc == null) return shown;
        for (Map.Entry<String, Object> entry : mapOf(userDoc.get(FIELD)).entrySet()) {
            if (entry.getValue() instanceof Number && AchievementCatalog.find(entry.getKey()) != null) {
                shown.put(entry.getKey(), ((Number) entry.getValue()).longValue());
            }
        }
        return shown;
    }

    // ---- Counting -------------------------------------------------------------------------

    /**
     * One more of each of {@code keys}, as a piece of private/{uid} to merge; empty when all
     * of them are past their last goal (so a busy account stops paying a write per message).
     */
    public static synchronized Map<String, Object> increments(String... keys) {
        Map<String, Object> steps = new HashMap<>();
        for (String key : keys) {
            if (count(key) < AchievementCatalog.topGoal(key)) steps.put(key, FieldValue.increment(1));
        }
        Map<String, Object> data = new HashMap<>();
        if (!steps.isEmpty()) data.put(FIELD, counters(steps));
        return data;
    }

    /** Counts in the batch of the thing that is counted, so both happen or neither. */
    public static void add(WriteBatch batch, String me, String... keys) {
        Map<String, Object> data = increments(keys);
        if (!data.isEmpty()) batch.set(Profiles.privateRef(me), data, SetOptions.merge());
    }

    /** Counts something that has no batch of its own. */
    public static void note(String... keys) {
        String me;
        Map<String, Object> data;
        synchronized (Achievements.class) {
            me = uid;
            data = increments(keys);
        }
        if (me != null && !data.isEmpty()) Profiles.privateRef(me).set(data, SetOptions.merge());
    }

    /**
     * For counters that are a level, not a number of events (people I chat with, my longest
     * streak): raises the counter to {@code value}, never lowers it.
     */
    public static synchronized void noteMax(String key, long value) {
        if (uid == null) return;
        value = Math.min(value, AchievementCatalog.topGoal(key));
        if (!synced) {
            // The cache may be behind another phone; wait for the server's numbers.
            Long waiting = waitingMax.get(key);
            if (waiting == null || waiting < value) waitingMax.put(key, value);
            return;
        }
        if (value <= count(key)) return;
        counts.put(key, value); // the listener says the same in a moment
        Map<String, Object> level = new HashMap<>();
        level.put(key, value);
        Map<String, Object> data = new HashMap<>();
        data.put(FIELD, counters(level));
        Profiles.privateRef(uid).set(data, SetOptions.merge());
    }

    private static Map<String, Object> counters(Map<String, Object> values) {
        Map<String, Object> field = new HashMap<>();
        field.put(COUNTS, values);
        return field;
    }

    // ---- Unlocking ------------------------------------------------------------------------

    private static void apply(String me, DocumentSnapshot doc) {
        synchronized (Achievements.class) {
            if (!me.equals(uid)) return;
            Map<String, Object> field = mapOf(doc.get(FIELD));
            counts.clear();
            for (Map.Entry<String, Object> entry : mapOf(field.get(COUNTS)).entrySet()) {
                if (entry.getValue() instanceof Number) {
                    counts.put(entry.getKey(), ((Number) entry.getValue()).longValue());
                }
            }
            unlocked.clear();
            for (Map.Entry<String, Object> entry : mapOf(field.get(UNLOCKED)).entrySet()) {
                if (entry.getValue() instanceof Number) {
                    unlocked.put(entry.getKey(), ((Number) entry.getValue()).longValue());
                }
            }
            if (!doc.getMetadata().isFromCache()) {
                synced = true;
                Map<String, Long> waiting = new HashMap<>(waitingMax);
                waitingMax.clear();
                for (Map.Entry<String, Long> entry : waiting.entrySet()) noteMax(entry.getKey(), entry.getValue());
                unlockDue();
            }
        }
        for (Runnable observer : observers) observer.run();
    }

    /**
     * Unlocks what has reached its goal. A transaction, because the reward must be paid once
     * even when two phones see the goal at the same moment; so it only works online, and is
     * only tried with numbers the server has confirmed.
     */
    private static synchronized void unlockDue() {
        String me = uid;
        if (me == null || !synced || unlocking) return;
        List<Achievement> due = new ArrayList<>();
        for (Achievement a : AchievementCatalog.all()) {
            if (!unlocked.containsKey(a.id) && count(a.key) >= a.goal) due.add(a);
        }
        if (due.isEmpty()) return;
        unlocking = true;
        FirebaseFirestore db = FirebaseFirestore.getInstance();
        DocumentReference mine = Profiles.privateRef(me);
        DocumentReference profile = db.collection(BaseActivity.USERS).document(me);
        db.<Map<String, Object>>runTransaction(transaction -> {
            Map<String, Object> had = mapOf(mapOf(transaction.get(mine).get(FIELD)).get(UNLOCKED));
            long now = System.currentTimeMillis();
            long reward = 0;
            Map<String, Object> fresh = new HashMap<>();
            for (Achievement a : due) {
                if (had.containsKey(a.id)) continue;
                fresh.put(a.id, now);
                reward += a.reward;
            }
            if (fresh.isEmpty()) return fresh;
            Map<String, Object> field = new HashMap<>();
            field.put(UNLOCKED, fresh);
            Map<String, Object> coins = new HashMap<>();
            coins.put("balance", FieldValue.increment(reward));
            Map<String, Object> data = new HashMap<>();
            data.put(FIELD, field);
            data.put("coins", coins);
            transaction.set(mine, data, SetOptions.merge());
            Map<String, Object> shown = new HashMap<>();
            shown.put(FIELD, fresh);
            transaction.set(profile, shown, SetOptions.merge());
            return fresh;
        }).addOnSuccessListener(fresh -> {
            List<Achievement> won = new ArrayList<>();
            synchronized (Achievements.class) {
                if (!me.equals(uid)) return;
                unlocking = false;
                for (Achievement a : due) {
                    Object at = fresh.get(a.id);
                    if (at instanceof Long) {
                        unlocked.put(a.id, (Long) at);
                        won.add(a);
                    } else if (!unlocked.containsKey(a.id)) {
                        unlocked.put(a.id, System.currentTimeMillis()); // another phone was first
                    }
                }
                unlockDue(); // something may have reached its goal meanwhile
            }
            toCelebrate.addAll(won);
            showNext();
            for (Runnable observer : observers) observer.run();
        }).addOnFailureListener(e -> {
            // Offline or refused: the next snapshot from the server tries again.
            synchronized (Achievements.class) {
                if (me.equals(uid)) unlocking = false;
            }
        });
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> mapOf(@Nullable Object value) {
        return value instanceof Map ? (Map<String, Object>) value : new HashMap<>();
    }

    // ---- Celebration ----------------------------------------------------------------------

    /** From the app's activity callbacks: unlocks are shown on whatever screen is open. */
    public static void onResumed(Activity activity) {
        resumed = new WeakReference<>(activity);
        showNext();
    }

    public static void onPaused(Activity activity) {
        if (resumed.get() == activity) resumed = new WeakReference<>(null);
    }

    public static void onDestroyed(Activity activity) {
        // Its dialog went with it without telling us.
        if (showingOn.get() == activity) showingOn = new WeakReference<>(null);
    }

    /** One at a time; what can't be shown now waits for the next screen. */
    private static void showNext() {
        Activity activity = resumed.get();
        if (toCelebrate.isEmpty() || showingOn.get() != null || !canShowOn(activity)) return;
        Achievement a = toCelebrate.poll();
        showingOn = new WeakReference<>(activity);
        play(activity, a, () -> {
            showingOn = new WeakReference<>(null);
            showNext();
        });
    }

    private static boolean canShowOn(@Nullable Activity activity) {
        return activity instanceof BaseActivity && !activity.isFinishing() && !activity.isDestroyed()
                && !(activity instanceof CallActivity) && !(activity instanceof StoryViewerActivity);
    }

    /** The unlock effect: the badge pops in over the dimmed screen, with its reward. */
    static void play(Activity activity, Achievement a, @Nullable Runnable onClosed) {
        Context context = activity;
        GiftEffects.play(activity, a.emoji, AchievementCatalog.background(context, a, 100, true), a.name(context),
                context.getResources().getQuantityString(R.plurals.achievement_unlocked, a.reward, a.reward),
                onClosed);
    }
}
