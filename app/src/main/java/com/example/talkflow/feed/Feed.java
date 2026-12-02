package com.example.talkflow.feed;

import android.annotation.SuppressLint;
import android.content.Context;
import android.content.SharedPreferences;

import androidx.annotation.Nullable;

import com.example.talkflow.BaseActivity;
import com.example.talkflow.media.MediaRepository;
import com.example.talkflow.settings.PrivacySettingsActivity;

import com.google.android.gms.tasks.Task;
import com.google.firebase.Timestamp;
import com.google.firebase.firestore.CollectionReference;
import com.google.firebase.firestore.DocumentSnapshot;
import com.google.firebase.firestore.FieldValue;
import com.google.firebase.firestore.FirebaseFirestore;
import com.google.firebase.firestore.Query;
import com.google.firebase.firestore.SetOptions;
import com.google.firebase.firestore.Source;
import com.google.firebase.firestore.WriteBatch;

import java.util.ArrayList;
import java.util.Date;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * The activity feed: what the people I chat with have been doing.
 *
 * <pre>
 * feed/{uid}/items/{id}   type (photo|status|story|post), createdAt, text, emoji, until (status),
 *                         bg (text post), mediaId, width, height (photo post),
 *                         expiresAt (automatic events only)
 * feed/{uid}/media/{id}   the photo of a post, stored like a chat's media (one document)
 * chats/{chatId}.feed     {uid: createdAt of that member's newest item}
 * chats/{chatId}.feedRev  {uid: when that member last deleted an item}
 * </pre>
 *
 * Two kinds of items share the collection. <b>Automatic events</b> are written along with a
 * new profile photo, a status or a story, unless "Share my activity" is off. There is one
 * document per kind (ids {@code photo}, {@code status}, and the story's own id), so a newer
 * one replaces the older, and they run out ({@code expiresAt}). <b>Posts</b> are made on
 * purpose and stay until their owner deletes them.
 *
 * There is no server (free plan), so, as with stories, the owner's phone keeps its chats'
 * markers in step from the chat list ({@link #syncMarkers}) and deletes its events that ran
 * out. A reader asks the server for someone's items only when their marker pair changed
 * ({@link #fetch}); otherwise Firestore's cache answers, which costs no reads.
 */
public final class Feed {

    public static final String FEED = "feed";
    public static final String REV = "feedRev";
    private static final String ITEMS = "items";

    public static final String PHOTO = "photo";
    public static final String STATUS = "status";
    public static final String STORY = "story";
    public static final String POST = "post";

    /** How long an automatic event shows. */
    private static final long EVENT_LIFETIME_MS = 7 * 24 * 60 * 60 * 1000L;
    /** Expired events are looked for this often. */
    private static final long CLEANUP_EVERY_MS = 12 * 60 * 60 * 1000L;
    /** How many of one person's newest items the feed shows. */
    public static final int PAGE = 20;
    /** Post photos are smaller than chat photos: nothing ever removes them for their owner. */
    public static final int PHOTO_SIDE = 1080;
    public static final int PHOTO_BYTES = 200_000;
    /** What a story event keeps of the story's text. */
    private static final int SNIPPET = 120;
    /** Firestore allows 500 writes in a batch. */
    private static final int BATCH = 400;

    private static final String PREFS = "talkflow_feed";
    private static final String KEY_SEEN = "seen";
    private static final String KEY_CLEANUP = "cleanup";
    private static final String FETCHED = "f_";
    private static final String PHOTO_AT = "p_";

    public static final class Item {
        public String ownerUid;
        public String id;
        public String type;
        public String text;
        public String emoji;
        public int bg;
        @Nullable
        public String mediaId;
        public int width;
        public int height;
        /** Null only for a moment, while my own new item waits for the server's time. */
        @Nullable
        public Date createdAt;
        /** When an automatic event stops showing (millis); 0 for a post. */
        public long expiresAt;
        /** When a timed status ends (millis); 0 for none. */
        public long until;

        @Nullable
        static Item from(String ownerUid, DocumentSnapshot doc) {
            Item item = new Item();
            item.ownerUid = ownerUid;
            item.id = doc.getId();
            item.type = doc.getString("type");
            if (item.type == null) return null;
            String text = doc.getString("text");
            item.text = text == null ? "" : text;
            String emoji = doc.getString("emoji");
            item.emoji = emoji == null ? "" : emoji;
            item.bg = number(doc, "bg");
            item.mediaId = doc.getString("mediaId");
            item.width = number(doc, "width");
            item.height = number(doc, "height");
            item.createdAt = doc.getDate("createdAt", DocumentSnapshot.ServerTimestampBehavior.ESTIMATE);
            item.expiresAt = millis(doc.get("expiresAt"));
            item.until = millis(doc.get("until"));
            return item;
        }

        public boolean isPost() {
            return POST.equals(type);
        }

        /** False once an event ran out or a timed status ended. */
        public boolean visible() {
            long now = System.currentTimeMillis();
            return (expiresAt == 0 || expiresAt > now) && (until == 0 || until > now);
        }

        public long time() {
            return createdAt == null ? System.currentTimeMillis() : createdAt.getTime();
        }

        private static int number(DocumentSnapshot doc, String field) {
            Object value = doc.get(field);
            return value instanceof Number ? ((Number) value).intValue() : 0;
        }
    }

    public interface Callback {
        /** @param failed the server couldn't be asked, so {@code items} is what the cache has */
        void onResult(List<Item> items, boolean failed);
    }

    private Feed() {
    }

    /** Millis of a Firestore time, 0 when there is none (yet). */
    public static long millis(@Nullable Object time) {
        return time instanceof Timestamp ? ((Timestamp) time).toDate().getTime() : 0;
    }

    public static CollectionReference itemsRef(String uid) {
        return FirebaseFirestore.getInstance().collection(FEED).document(uid).collection(ITEMS);
    }

    public static CollectionReference mediaRef(String uid) {
        return FirebaseFirestore.getInstance().collection(FEED).document(uid)
                .collection(MediaRepository.MEDIA);
    }

    /** Someone's newest items, newest first. */
    public static Query newest(String uid, int limit) {
        return itemsRef(uid).orderBy("createdAt", Query.Direction.DESCENDING).limit(limit);
    }

    public static List<Item> itemsFrom(String ownerUid, List<DocumentSnapshot> docs) {
        List<Item> items = new ArrayList<>();
        for (DocumentSnapshot doc : docs) {
            Item item = Item.from(ownerUid, doc);
            if (item != null) items.add(item);
        }
        return items;
    }

    // ---- Automatic events (written with the change they tell about) --------------------------

    /** Adds "has a new profile photo" to the batch that saves the photo. */
    public static void addPhotoEvent(Context context, WriteBatch batch, String uid) {
        if (!PrivacySettingsActivity.shareActivity(context)) return;
        batch.set(itemsRef(uid).document(PHOTO), event(PHOTO, EVENT_LIFETIME_MS));
    }

    /** Adds "set a status" to the batch that saves the status. */
    public static void addStatusEvent(Context context, WriteBatch batch, String uid,
                                      String emoji, String text, @Nullable Date until) {
        if (!PrivacySettingsActivity.shareActivity(context)) return;
        Map<String, Object> item = event(STATUS, EVENT_LIFETIME_MS);
        item.put("emoji", emoji);
        item.put("text", text);
        if (until != null) item.put("until", new Timestamp(until));
        batch.set(itemsRef(uid).document(STATUS), item);
    }

    /** Adds "added a story" to the batch that posts the story; it ends when the story does. */
    public static void addStoryEvent(Context context, WriteBatch batch, String uid,
                                     String storyId, long storyLifetimeMs, @Nullable String text) {
        if (!PrivacySettingsActivity.shareActivity(context)) return;
        Map<String, Object> item = event(STORY, storyLifetimeMs);
        if (text != null && !text.isEmpty()) {
            item.put("text", text.length() <= SNIPPET ? text : text.substring(0, SNIPPET) + "…");
        }
        batch.set(itemsRef(uid).document(storyId), item);
    }

    private static Map<String, Object> event(String type, long lifetimeMs) {
        Map<String, Object> item = new HashMap<>();
        item.put("type", type);
        item.put("createdAt", FieldValue.serverTimestamp());
        item.put("expiresAt", new Date(System.currentTimeMillis() + lifetimeMs));
        return item;
    }

    /**
     * Takes an event back in the batch that undoes its change (photo removed, status cleared,
     * story deleted). With sharing off there is no event, so nothing is added.
     *
     * @param id {@link #PHOTO}, {@link #STATUS} or the story's id
     * @return whether the caller should {@link #touch} once the batch is committed
     */
    public static boolean removeEvent(Context context, WriteBatch batch, String uid, String id) {
        if (!PrivacySettingsActivity.shareActivity(context)) return false;
        batch.delete(itemsRef(uid).document(id));
        return true;
    }

    // ---- Posts ------------------------------------------------------------------------------

    /**
     * Publishes a post (and its photo, if any) in one batch. Like a message, it shows up
     * from the local cache at once and syncs when the phone is online.
     *
     * @param fields text and, for a text post, bg; for a photo, width / height
     */
    public static Task<Void> post(Context context, String uid, Map<String, Object> fields, @Nullable byte[] photo) {
        WriteBatch batch = FirebaseFirestore.getInstance().batch();
        Map<String, Object> item = new HashMap<>(fields);
        item.put("type", POST);
        if (photo != null) {
            String mediaId = (String) MediaRepository.writeSplit(batch, mediaRef(uid), uid, photo)[0];
            item.put("mediaId", mediaId);
            MediaRepository.putInCache(context, mediaId, MediaRepository.KIND_PHOTO, photo);
        }
        item.put("createdAt", FieldValue.serverTimestamp());
        batch.set(itemsRef(uid).document(), item);
        return batch.commit();
    }

    /** Deletes one of my items (a post with its photo, or an event) and tells my chats. */
    public static Task<Void> delete(String uid, Item item) {
        WriteBatch batch = FirebaseFirestore.getInstance().batch();
        batch.delete(itemsRef(uid).document(item.id));
        if (item.mediaId != null) batch.delete(mediaRef(uid).document(item.mediaId));
        Task<Void> done = batch.commit();
        touch(uid);
        return done;
    }

    /** "Share my activity" was switched off: what was shared automatically goes too. Posts stay. */
    public static void deleteEvents(String uid) {
        // Only automatic events have an expiresAt.
        itemsRef(uid).whereGreaterThan("expiresAt", new Date(0)).get().addOnSuccessListener(found -> {
            if (found.isEmpty()) return;
            WriteBatch batch = FirebaseFirestore.getInstance().batch();
            for (DocumentSnapshot doc : found.getDocuments()) batch.delete(doc.getReference());
            batch.commit();
            touch(uid);
        });
    }

    // ---- Markers on my chats ----------------------------------------------------------------

    /**
     * Tells the people I chat with that one of my items is gone. The newest-item marker
     * doesn't move when an older item is deleted, so readers also compare this one.
     */
    public static void touch(String me) {
        FirebaseFirestore db = FirebaseFirestore.getInstance();
        // The chat list keeps this query in the cache, so it costs no reads.
        db.collection(BaseActivity.CHATS).whereArrayContains("members", me).get(Source.CACHE)
                .addOnSuccessListener(chats -> {
                    WriteBatch batch = db.batch();
                    int writes = 0;
                    for (DocumentSnapshot chat : chats.getDocuments()) {
                        if (BaseActivity.isSavedChat(chat.getId(), me) || writes >= BATCH) continue;
                        Map<String, Object> mine = new HashMap<>();
                        mine.put(me, FieldValue.serverTimestamp());
                        Map<String, Object> data = new HashMap<>();
                        data.put(REV, mine);
                        batch.set(chat.getReference(), data, SetOptions.merge());
                        writes++;
                    }
                    if (writes > 0) batch.commit();
                });
    }

    /**
     * Brings {@code feed.{me}} of my chats in step with my newest item: set to its time, or
     * removed when I have none. Only chats whose marker differs are written, so calling this
     * on every snapshot costs nothing once they agree.
     *
     * @param markers chat id → the marker that chat has now (millis, 0 for none)
     * @param newest  when my newest item was created (millis, 0 for none)
     */
    public static void syncMarkers(String me, Map<String, Long> markers, long newest) {
        FirebaseFirestore db = FirebaseFirestore.getInstance();
        WriteBatch batch = db.batch();
        int writes = 0;
        for (Map.Entry<String, Long> chat : markers.entrySet()) {
            if (chat.getValue() == newest || writes >= BATCH) continue;
            Map<String, Object> mine = new HashMap<>();
            mine.put(me, newest == 0 ? FieldValue.delete() : new Date(newest));
            Map<String, Object> data = new HashMap<>();
            data.put(FEED, mine);
            batch.set(db.collection(BaseActivity.CHATS).document(chat.getKey()), data, SetOptions.merge());
            writes++;
        }
        if (writes > 0) batch.commit();
    }

    /**
     * Deletes my events that ran out (nothing does it on the server), at most twice a day.
     * The newest item is left even when it ran out: readers hide it anyway, and deleting it
     * would move the marker of every chat and make everyone fetch my items again.
     */
    public static void deleteExpired(Context context, String uid, @Nullable String newestId) {
        SharedPreferences prefs = prefs(context);
        long now = System.currentTimeMillis();
        if (Math.abs(now - prefs.getLong(KEY_CLEANUP, 0)) < CLEANUP_EVERY_MS) return;
        prefs.edit().putLong(KEY_CLEANUP, now).apply();
        itemsRef(uid).whereLessThan("expiresAt", new Date(now)).get().addOnSuccessListener(found -> {
            WriteBatch batch = FirebaseFirestore.getInstance().batch();
            int writes = 0;
            for (DocumentSnapshot doc : found.getDocuments()) {
                if (doc.getId().equals(newestId) || writes >= BATCH) continue;
                batch.delete(doc.getReference());
                writes++;
            }
            if (writes > 0) batch.commit();
        });
    }

    // ---- Reading someone's items ------------------------------------------------------------

    /**
     * The newest items of someone I chat with. The server is asked only when their marker
     * pair differs from the one of the last fetch (or the cache lost documents since, e.g.
     * after "clear local database"); otherwise the cache answers.
     *
     * @param marker their {@code feed} marker on our chat (millis)
     * @param rev    their {@code feedRev} marker on our chat (millis)
     * @param force  ask the server anyway (pull to refresh)
     */
    public static void fetch(Context context, String uid, long marker, long rev, boolean force, Callback callback) {
        SharedPreferences prefs = prefs(context);
        String pair = marker + ":" + rev + ":";
        String stored = prefs.getString(FETCHED + uid, "");
        Query query = newest(uid, PAGE);
        Runnable fromServer = () -> query.get(Source.SERVER).addOnCompleteListener(server -> {
            if (server.isSuccessful()) {
                List<DocumentSnapshot> docs = server.getResult().getDocuments();
                prefs.edit().putString(FETCHED + uid, pair + docs.size()).apply();
                callback.onResult(itemsFrom(uid, docs), false);
                return;
            }
            query.get(Source.CACHE).addOnCompleteListener(cache -> callback.onResult(cache.isSuccessful()
                    ? itemsFrom(uid, cache.getResult().getDocuments()) : new ArrayList<>(), true));
        });
        if (force || !stored.startsWith(pair)) {
            fromServer.run();
            return;
        }
        int count = 0;
        try {
            count = Integer.parseInt(stored.substring(pair.length()));
        } catch (NumberFormatException ignored) {
            // Treated as "nothing was fetched": any cache result is enough.
        }
        int expected = count;
        query.get(Source.CACHE).addOnCompleteListener(cache -> {
            if (cache.isSuccessful() && cache.getResult().size() >= expected) {
                callback.onResult(itemsFrom(uid, cache.getResult().getDocuments()), false);
            } else {
                fromServer.run();
            }
        });
    }

    /**
     * Remembers when someone's profile photo event was made.
     *
     * @return true when it is a different one than last time, so their photo should be loaded again
     */
    public static boolean notePhoto(Context context, String uid, long createdAt) {
        SharedPreferences prefs = prefs(context);
        if (prefs.getLong(PHOTO_AT + uid, 0) == createdAt) return false;
        prefs.edit().putLong(PHOTO_AT + uid, createdAt).apply();
        return true;
    }

    // ---- This phone only --------------------------------------------------------------------

    private static SharedPreferences prefs(Context context) {
        return context.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    /** Markers up to this time were seen: later ones light the "new activity" dot. */
    public static long seenAt(Context context) {
        return prefs(context).getLong(KEY_SEEN, 0);
    }

    public static void markSeen(Context context, long marker) {
        if (marker > seenAt(context)) prefs(context).edit().putLong(KEY_SEEN, marker).apply();
    }

    /** Firestore's cache was deleted: everyone's items have to be fetched again. */
    @SuppressLint("ApplySharedPref") // the app restarts right after, apply() might not get there
    public static void clearFetched(Context context) {
        SharedPreferences prefs = prefs(context);
        SharedPreferences.Editor editor = prefs.edit();
        for (String key : prefs.getAll().keySet()) {
            if (key.startsWith(FETCHED)) editor.remove(key);
        }
        editor.commit();
    }

    /** Forgets everything (sign-out). */
    public static void clear(Context context) {
        prefs(context).edit().clear().apply();
    }
}
