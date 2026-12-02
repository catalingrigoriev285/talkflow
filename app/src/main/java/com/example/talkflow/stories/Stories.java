package com.example.talkflow.stories;

import android.content.Context;
import android.content.SharedPreferences;

import androidx.annotation.Nullable;

import com.example.talkflow.BaseActivity;
import com.example.talkflow.R;
import com.example.talkflow.achievements.AchievementCatalog;
import com.example.talkflow.achievements.Achievements;
import com.example.talkflow.feed.Feed;
import com.example.talkflow.media.MediaRepository;

import com.google.android.gms.tasks.Task;
import com.google.firebase.firestore.CollectionReference;
import com.google.firebase.firestore.DocumentReference;
import com.google.firebase.firestore.DocumentSnapshot;
import com.google.firebase.firestore.FieldValue;
import com.google.firebase.firestore.FirebaseFirestore;
import com.google.firebase.firestore.SetOptions;
import com.google.firebase.firestore.WriteBatch;

import java.util.ArrayList;
import java.util.Date;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Stories: a photo, a short video or a text that the people I chat with can see for a day.
 *
 * <pre>
 * stories/{uid}/items/{id}   type (image|video|text), text, bg, mediaId, mediaParts, width, height,
 *                            durationMs, createdAt, expiresAt
 * stories/{uid}/media/{id}   the bytes, stored and split like a chat's media
 * stories/{uid}/views/{id}   {viewerUid: time}, one document per story
 * chats/{chatId}.stories     {uid: expiresAt of that member's newest story}
 * </pre>
 *
 * There is no server (free plan), so the owner's phone does the housekeeping from the chat
 * list: it deletes its expired stories and keeps the {@code stories.{me}} marker of every chat
 * in step ({@link #syncMarkers}). The chat list already listens to those chats, so the rings
 * cost no extra reads. What I have seen is remembered on this phone only.
 */
public final class Stories {

    public static final String STORIES = "stories";
    public static final String ITEMS = "items";
    public static final String VIEWS = "views";

    public static final String IMAGE = "image";
    public static final String VIDEO = "video";
    public static final String TEXT = "text";

    public static final int MAX_TEXT = 700;
    public static final long LIFETIME_MS = 24 * 60 * 60 * 1000L;
    /** How long a photo or a text stays on screen. */
    public static final long STILL_MS = 5_000;
    /** A quote of a story in a chat keeps this much of its text. */
    private static final int SNIPPET = 120;
    /** Firestore allows 500 writes in a batch. */
    private static final int BATCH = 400;

    /** Backgrounds of text stories; {@code bg} is an index into this. */
    public static final int[] PALETTE = {
            0xFF3390EC, 0xFF8C6DE8, 0xFFE5566D, 0xFFF2853A,
            0xFF2FA27A, 0xFF1F8FA3, 0xFF54656F, 0xFF111B21
    };

    private static final String PREFS = "talkflow_stories";

    public static final class Item {
        public String id;
        public String type;
        public String text;
        public int bg;
        @Nullable
        public String mediaId;
        public int mediaParts;
        public long durationMs;
        @Nullable
        public Date createdAt;
        public long expiresAt;

        @Nullable
        public static Item from(DocumentSnapshot doc) {
            Item item = new Item();
            item.id = doc.getId();
            item.type = doc.getString("type");
            if (item.type == null) return null;
            String text = doc.getString("text");
            item.text = text == null ? "" : text;
            item.bg = number(doc, "bg");
            item.mediaId = doc.getString("mediaId");
            item.mediaParts = number(doc, "mediaParts");
            item.durationMs = number(doc, "durationMs");
            item.createdAt = doc.getDate("createdAt", DocumentSnapshot.ServerTimestampBehavior.ESTIMATE);
            Date expires = doc.getDate("expiresAt");
            item.expiresAt = expires == null ? 0 : expires.getTime();
            return item;
        }

        public boolean expired() {
            return expiresAt <= System.currentTimeMillis();
        }

        public int background() {
            return PALETTE[Math.max(0, bg) % PALETTE.length];
        }

        /** One line that stands for this story in a chat (the quote above a reply). */
        public String snippet(Context context) {
            if (TEXT.equals(type)) return shorten(text);
            String label = context.getString(VIDEO.equals(type) ? R.string.story_video : R.string.story_photo);
            return text.isEmpty() ? label : shorten(label + ": " + text);
        }

        private static String shorten(String text) {
            return text.length() <= SNIPPET ? text : text.substring(0, SNIPPET) + "…";
        }

        private static int number(DocumentSnapshot doc, String field) {
            Object value = doc.get(field);
            return value instanceof Number ? ((Number) value).intValue() : 0;
        }
    }

    private Stories() {
    }

    public static CollectionReference itemsRef(String uid) {
        return FirebaseFirestore.getInstance().collection(STORIES).document(uid).collection(ITEMS);
    }

    public static CollectionReference mediaRef(String uid) {
        return FirebaseFirestore.getInstance().collection(STORIES).document(uid)
                .collection(MediaRepository.MEDIA);
    }

    private static DocumentReference viewsRef(String uid, String itemId) {
        return FirebaseFirestore.getInstance().collection(STORIES).document(uid)
                .collection(VIEWS).document(itemId);
    }

    /** The stories in a snapshot of {@link #itemsRef}, oldest first. */
    public static List<Item> itemsFrom(List<DocumentSnapshot> docs) {
        List<Item> items = new ArrayList<>();
        for (DocumentSnapshot doc : docs) {
            Item item = Item.from(doc);
            if (item != null) items.add(item);
        }
        items.sort((a, b) -> Long.compare(a.expiresAt, b.expiresAt));
        return items;
    }

    /**
     * Posts a story (and its media, if any) in one batch. Like a message, it shows up from
     * the local cache at once and syncs when the phone is online.
     *
     * @param fields type, text and, per type, bg / width / height / durationMs
     */
    public static Task<Void> post(Context context, String uid, Map<String, Object> fields, @Nullable byte[] media) {
        WriteBatch batch = FirebaseFirestore.getInstance().batch();
        Map<String, Object> item = new HashMap<>(fields);
        if (media != null) {
            Object[] stored = MediaRepository.writeSplit(batch, mediaRef(uid), uid, media);
            String mediaId = (String) stored[0];
            item.put("mediaId", mediaId);
            if ((int) stored[1] > 1) item.put("mediaParts", stored[1]);
            MediaRepository.putInCache(context, mediaId, VIDEO.equals(fields.get("type"))
                    ? MediaRepository.KIND_VIDEO_NOTE : MediaRepository.KIND_PHOTO, media);
        }
        item.put("createdAt", FieldValue.serverTimestamp());
        item.put("expiresAt", new Date(System.currentTimeMillis() + LIFETIME_MS));
        DocumentReference story = itemsRef(uid).document();
        batch.set(story, item);
        Achievements.add(batch, uid, AchievementCatalog.STORIES);
        // The activity feed's "added a story", under the story's id.
        Object text = fields.get("text");
        Feed.addStoryEvent(context, batch, uid, story.getId(), LIFETIME_MS, text instanceof String ? (String) text : null);
        return batch.commit();
    }

    /** Deletes my story with its media, its list of viewers and its entry in the activity feed. */
    public static Task<Void> delete(Context context, String uid, Item item) {
        WriteBatch batch = FirebaseFirestore.getInstance().batch();
        addDelete(batch, uid, item);
        boolean hadEvent = Feed.removeEvent(context, batch, uid, item.id);
        Task<Void> done = batch.commit();
        if (hadEvent) Feed.touch(uid);
        return done;
    }

    private static void addDelete(WriteBatch batch, String uid, Item item) {
        batch.delete(itemsRef(uid).document(item.id));
        batch.delete(viewsRef(uid, item.id));
        if (item.mediaId == null) return;
        batch.delete(mediaRef(uid).document(item.mediaId));
        for (int i = 1; i < item.mediaParts; i++) {
            batch.delete(mediaRef(uid).document(MediaRepository.partId(item.mediaId, i)));
        }
    }

    /**
     * Deletes those of my stories that are over a day old (nothing does it on the server).
     * Their feed events ran out with them and are cleaned up by {@link Feed#deleteExpired}.
     */
    public static void deleteExpired(String uid, List<Item> mine) {
        WriteBatch batch = FirebaseFirestore.getInstance().batch();
        int writes = 0;
        for (Item item : mine) {
            if (!item.expired() || writes > BATCH) continue;
            addDelete(batch, uid, item);
            writes += 2 + Math.max(1, item.mediaParts);
        }
        if (writes > 0) batch.commit();
    }

    /** When the newest of these stories ends, or 0 if none is still showing. */
    public static long until(List<Item> items) {
        long until = 0;
        for (Item item : items) {
            if (!item.expired()) until = Math.max(until, item.expiresAt);
        }
        return until;
    }

    /**
     * Brings {@code stories.{me}} of my chats in step with my stories: set to {@code until}
     * while I have one, removed when I don't. Only chats whose marker differs are written, so
     * calling this on every snapshot costs nothing once they agree.
     *
     * @param markers chat id → the marker that chat has now (0 for none)
     */
    public static void syncMarkers(String me, Map<String, Long> markers, long until) {
        FirebaseFirestore db = FirebaseFirestore.getInstance();
        WriteBatch batch = db.batch();
        int writes = 0;
        for (Map.Entry<String, Long> chat : markers.entrySet()) {
            if (chat.getValue() == until || writes >= BATCH) continue;
            // A marker that has run out says the same as none: not worth a write.
            if (until == 0 && chat.getValue() <= System.currentTimeMillis()) continue;
            Map<String, Object> mine = new HashMap<>();
            mine.put(me, until == 0 ? FieldValue.delete() : new Date(until));
            Map<String, Object> data = new HashMap<>();
            data.put(STORIES, mine);
            batch.set(db.collection(BaseActivity.CHATS).document(chat.getKey()), data, SetOptions.merge());
            writes++;
        }
        if (writes > 0) batch.commit();
    }

    // ---- What I have seen (this phone only) -------------------------------------------------

    private static SharedPreferences prefs(Context context) {
        return context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    /** Stories of {@code ownerUid} that end at or before this were seen already. */
    public static long seenUntil(Context context, String ownerUid) {
        return prefs(context).getLong(ownerUid, 0);
    }

    /** Whether someone whose newest story ends at {@code until} has one I haven't seen. */
    public static boolean isUnseen(Context context, String ownerUid, long until) {
        return until > seenUntil(context, ownerUid);
    }

    /** I looked at someone's story: remembers it and, the first time, adds me to its viewers. */
    public static void markViewed(Context context, String me, String ownerUid, Item item) {
        if (me.equals(ownerUid) || item.expiresAt <= seenUntil(context, ownerUid)) return;
        prefs(context).edit().putLong(ownerUid, item.expiresAt).apply();
        Map<String, Object> view = new HashMap<>();
        view.put(me, FieldValue.serverTimestamp());
        viewsRef(ownerUid, item.id).set(view, SetOptions.merge());
    }

    /** Who saw my story: uid → when. */
    public static Task<DocumentSnapshot> viewers(String uid, Item item) {
        return viewsRef(uid, item.id).get();
    }

    /** Forgets what was seen (sign-out). */
    public static void clear(Context context) {
        prefs(context).edit().clear().apply();
    }
}
