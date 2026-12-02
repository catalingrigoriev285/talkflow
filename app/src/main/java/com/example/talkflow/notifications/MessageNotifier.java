package com.example.talkflow.notifications;

import android.content.Context;
import android.content.SharedPreferences;

import androidx.annotation.Nullable;

import com.example.talkflow.BaseActivity;
import com.example.talkflow.TalkflowApp;
import com.example.talkflow.achievements.AchievementCatalog;
import com.example.talkflow.achievements.Achievements;
import com.example.talkflow.call.CallManager;
import com.example.talkflow.chat.ChatFlags;
import com.example.talkflow.chat.ChatStats;

import com.google.firebase.auth.FirebaseAuth;
import com.google.firebase.auth.FirebaseUser;
import com.google.firebase.firestore.DocumentSnapshot;
import com.google.firebase.firestore.FieldPath;
import com.google.firebase.firestore.FieldValue;
import com.google.firebase.firestore.FirebaseFirestore;
import com.google.firebase.firestore.ListenerRegistration;

import java.util.Date;
import java.util.List;
import java.util.Map;

/**
 * Turns chat documents into notifications, "delivered" receipts and incoming call rings. Used by the live
 * watcher below (while the process runs), {@link MessageCheckWorker} (every 15 minutes)
 * and, indirectly, {@link MessageSyncService} (which just keeps the process and watcher alive).
 */
public final class MessageNotifier {

    private static final String PREFS = "notified_chats";
    private static final long REACTION_FRESH_MS = 30 * 60 * 1000L;

    /** True while the chat list is on screen: new messages are visible there, no need to notify. */
    public static volatile boolean chatListVisible;
    /** Kept by {@link TalkflowApp}; readable from the worker thread, unlike the lifecycle itself. */
    public static volatile boolean appInForeground;

    @Nullable
    private static ListenerRegistration watcher;
    @Nullable
    private static String watchedUid;
    private static boolean watching;

    private MessageNotifier() {
    }

    /** Keeps a live listener on the signed-in user's chats for as long as the process lives. */
    public static synchronized void startWatching(Context context) {
        if (watching) return;
        watching = true;
        Context app = context.getApplicationContext();
        FirebaseAuth.getInstance().addAuthStateListener(auth -> {
            FirebaseUser user = auth.getCurrentUser();
            String uid = user == null ? null : user.getUid();
            if (uid != null && uid.equals(watchedUid)) return;
            if (watcher != null) watcher.remove();
            watcher = null;
            watchedUid = uid;
            ChatFlags.watch(app, uid); // muted chats don't notify
            Achievements.watch(uid);
            if (uid == null) return;
            watcher = FirebaseFirestore.getInstance().collection(BaseActivity.CHATS)
                    .whereArrayContains("members", uid)
                    .addSnapshotListener((snapshot, e) -> {
                        if (snapshot != null) process(app, snapshot.getDocuments(), uid, true);
                    });
        });
    }

    /**
     * Marks new messages delivered and notifies about chats with unseen messages. With
     * {@code live} (the listener, not the periodic worker) it also rings for incoming calls.
     */
    static void process(Context context, List<DocumentSnapshot> chats, String myUid, boolean live) {
        SharedPreferences prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        boolean appVisible = appInForeground;
        if (live) noteAchievements(chats, myUid);
        for (DocumentSnapshot chat : chats) {
            if (live) CallManager.onChatSnapshot(context, chat, myUid);
            notifyReaction(context, chat, myUid, prefs);
            Date last = chat.getDate("lastMessageAt", DocumentSnapshot.ServerTimestampBehavior.ESTIMATE);
            String sender = chat.getString("lastSenderId");
            if (last == null || sender == null || sender.equals(myUid)) continue;
            markDelivered(chat, myUid, last);

            long unread = unread(chat, myUid);
            if (unread == 0) {
                // Read on another device or in the app: drop the stale notification.
                TalkflowMessagingService.cancelChatNotification(context, chat.getId());
                continue;
            }
            long notifiedAt = prefs.getLong(chat.getId(), 0);
            if (last.getTime() <= notifiedAt) continue;
            prefs.edit().putLong(chat.getId(), last.getTime()).apply();
            if (appVisible && chatListVisible) continue;
            TalkflowMessagingService.showMessageNotification(context, chat.getId(),
                    nameOf(chat, sender), chat.getString("lastMessage"));
        }
    }

    /** Achievements read off the chats: how many people I talk to and my longest streak now. */
    private static void noteAchievements(List<DocumentSnapshot> chats, String myUid) {
        int people = 0;
        int streak = 0;
        for (DocumentSnapshot chat : chats) {
            if (chat.getId().equals(BaseActivity.chatIdFor(myUid, myUid))) continue; // Saved Messages
            people++;
            streak = Math.max(streak, ChatStats.currentStreak(chat));
        }
        Achievements.noteMax(AchievementCatalog.PEOPLE, people);
        Achievements.noteMax(AchievementCatalog.STREAK, streak);
    }

    /** "Alex reacted 👍 to: hi" when the other person reacted to my message. */
    @SuppressWarnings("unchecked")
    private static void notifyReaction(Context context, DocumentSnapshot chat, String myUid, SharedPreferences prefs) {
        Object raw = chat.get("reaction");
        if (!(raw instanceof Map)) return;
        Map<String, Object> reaction = (Map<String, Object>) raw;
        Object by = reaction.get("by");
        Object emoji = reaction.get("emoji");
        if (!(by instanceof String) || !(emoji instanceof String) || by.equals(myUid)) return;
        Date at = chat.getDate("reaction.at", DocumentSnapshot.ServerTimestampBehavior.ESTIMATE);
        if (at == null) return;
        String key = "reaction_" + chat.getId();
        if (at.getTime() <= prefs.getLong(key, 0)) return;
        prefs.edit().putLong(key, at.getTime()).apply();
        // Old reactions (e.g. right after installing) aren't news.
        if (System.currentTimeMillis() - at.getTime() > REACTION_FRESH_MS) return;
        Object text = reaction.get("text");
        TalkflowMessagingService.showReactionNotification(context, chat.getId(),
                nameOf(chat, (String) by), (String) emoji, text instanceof String ? (String) text : "");
    }

    /** Records that this device has received the chat's latest message (grey double tick). */
    static void markDelivered(DocumentSnapshot chat, String myUid, Date lastMessageAt) {
        Date delivered = chat.getDate("delivered." + myUid, DocumentSnapshot.ServerTimestampBehavior.ESTIMATE);
        if (delivered != null && !delivered.before(lastMessageAt)) return;
        chat.getReference().update(FieldPath.of("delivered", myUid), FieldValue.serverTimestamp());
    }

    @SuppressWarnings("unchecked")
    private static long unread(DocumentSnapshot chat, String uid) {
        Map<String, Object> unread = (Map<String, Object>) chat.get("unread");
        Object v = unread == null ? null : unread.get(uid);
        return v instanceof Number ? ((Number) v).longValue() : 0;
    }

    @SuppressWarnings("unchecked")
    @Nullable
    private static String nameOf(DocumentSnapshot chat, String uid) {
        Map<String, Object> names = (Map<String, Object>) chat.get("names");
        Object name = names == null ? null : names.get(uid);
        return name == null ? null : name.toString();
    }
}
