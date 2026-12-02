package com.example.talkflow.chat;

import android.content.Context;
import android.content.SharedPreferences;

import androidx.annotation.Nullable;

import com.example.talkflow.notifications.MessageCheckWorker;
import com.example.talkflow.profile.Profiles;

import com.google.firebase.firestore.DocumentSnapshot;
import com.google.firebase.firestore.FieldValue;
import com.google.firebase.firestore.ListenerRegistration;
import com.google.firebase.firestore.SetOptions;

import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * My pinned, muted and archived chats. They live in the owner-only private/{uid} document
 * (pinned {chatId: millis}, muted {chatId: true}, archived {chatId: true}), so the other
 * person can't see them and they follow the account to another phone. A copy is kept in
 * SharedPreferences for code that runs without the listener ({@link MessageCheckWorker}).
 */
public final class ChatFlags {

    private static final String PREFS = "talkflow_chat_flags";
    private static final String PINNED = "pinned";
    private static final String MUTED = "muted";
    private static final String ARCHIVED = "archived";

    private static final Map<String, Long> pinned = new HashMap<>();
    private static final Set<String> muted = new HashSet<>();
    private static final Set<String> archived = new HashSet<>();
    private static final List<Runnable> observers = new CopyOnWriteArrayList<>();
    private static boolean loaded;
    @Nullable
    private static ListenerRegistration listener;

    private ChatFlags() {
    }

    /** Follows the flags of {@code uid}; with null (signed out) it forgets them. */
    public static synchronized void watch(Context context, @Nullable String uid) {
        Context app = context.getApplicationContext();
        if (listener != null) listener.remove();
        listener = null;
        if (uid == null) {
            apply(app, null);
            return;
        }
        listener = Profiles.privateRef(uid).addSnapshotListener((doc, e) -> {
            if (doc != null) apply(app, doc);
        });
    }

    /** Called on the main thread whenever a flag changes. */
    static void addObserver(Runnable observer) {
        observers.add(observer);
    }

    static void removeObserver(Runnable observer) {
        observers.remove(observer);
    }

    static synchronized boolean isPinned(Context context, String chatId) {
        load(context);
        return pinned.containsKey(chatId);
    }

    /** When the chat was pinned, 0 if it isn't: later pins sort first. */
    static synchronized long pinnedAt(Context context, String chatId) {
        load(context);
        Long at = pinned.get(chatId);
        return at == null ? 0 : at;
    }

    public static synchronized boolean isMuted(Context context, String chatId) {
        load(context);
        return muted.contains(chatId);
    }

    public static synchronized boolean isArchived(Context context, String chatId) {
        load(context);
        return archived.contains(chatId);
    }

    static void setPinned(String uid, String chatId, boolean on) {
        write(uid, PINNED, chatId, on ? (Object) System.currentTimeMillis() : null);
    }

    static void setMuted(String uid, String chatId, boolean on) {
        write(uid, MUTED, chatId, on ? (Object) true : null);
    }

    static void setArchived(String uid, String chatId, boolean on) {
        write(uid, ARCHIVED, chatId, on ? (Object) true : null);
    }

    private static void write(String uid, String flag, String chatId, @Nullable Object value) {
        Map<String, Object> chats = new HashMap<>();
        chats.put(chatId, value == null ? FieldValue.delete() : value);
        Map<String, Object> data = new HashMap<>();
        data.put(flag, chats);
        // The listener sees the local write at once, so the UI doesn't wait for the server.
        Profiles.privateRef(uid).set(data, SetOptions.merge());
    }

    private static void apply(Context app, @Nullable DocumentSnapshot doc) {
        synchronized (ChatFlags.class) {
            pinned.clear();
            muted.clear();
            archived.clear();
            if (doc != null) {
                for (Map.Entry<String, Object> entry : mapOf(doc, PINNED).entrySet()) {
                    if (entry.getValue() instanceof Number) {
                        pinned.put(entry.getKey(), ((Number) entry.getValue()).longValue());
                    }
                }
                muted.addAll(mapOf(doc, MUTED).keySet());
                archived.addAll(mapOf(doc, ARCHIVED).keySet());
            }
            loaded = true;
            Set<String> pins = new HashSet<>();
            for (Map.Entry<String, Long> entry : pinned.entrySet()) {
                pins.add(entry.getValue() + " " + entry.getKey());
            }
            prefs(app).edit()
                    .putStringSet(PINNED, pins)
                    .putStringSet(MUTED, new HashSet<>(muted))
                    .putStringSet(ARCHIVED, new HashSet<>(archived))
                    .apply();
        }
        for (Runnable observer : observers) observer.run();
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> mapOf(DocumentSnapshot doc, String field) {
        Object value = doc.get(field);
        return value instanceof Map ? (Map<String, Object>) value : new HashMap<>();
    }

    /** Before the first snapshot (or in the worker's process start), use the saved copy. */
    private static void load(Context context) {
        if (loaded) return;
        loaded = true;
        SharedPreferences prefs = prefs(context);
        for (String entry : prefs.getStringSet(PINNED, new HashSet<>())) {
            int space = entry.indexOf(' ');
            if (space <= 0) continue;
            try {
                pinned.put(entry.substring(space + 1), Long.parseLong(entry.substring(0, space)));
            } catch (NumberFormatException ignored) {
                // a damaged entry: the next snapshot rewrites the set
            }
        }
        muted.addAll(prefs.getStringSet(MUTED, new HashSet<>()));
        archived.addAll(prefs.getStringSet(ARCHIVED, new HashSet<>()));
    }

    private static SharedPreferences prefs(Context context) {
        return context.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }
}
