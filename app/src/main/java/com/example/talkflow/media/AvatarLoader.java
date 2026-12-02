package com.example.talkflow.media;

import android.content.Context;
import android.graphics.Bitmap;
import android.os.Handler;
import android.os.Looper;
import android.util.LruCache;
import android.widget.TextView;

import androidx.annotation.Nullable;
import androidx.core.graphics.drawable.RoundedBitmapDrawable;
import androidx.core.graphics.drawable.RoundedBitmapDrawableFactory;

import com.example.talkflow.BaseActivity;
import com.example.talkflow.R;
import com.example.talkflow.achievements.AchievementCatalog;
import com.example.talkflow.achievements.Achievements;
import com.example.talkflow.feed.Feed;

import com.google.firebase.firestore.Blob;
import com.google.firebase.firestore.FieldValue;
import com.google.firebase.firestore.FirebaseFirestore;
import com.google.firebase.firestore.SetOptions;
import com.google.firebase.firestore.WriteBatch;

import java.io.File;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Profile photos from avatars/{uid}. Shows the colored initials first and swaps in the photo
 * when it is available. Photos are cached in memory and on disk, and refreshed from the
 * server at most once per app session (or when users/{uid}.photoVersion changes).
 */
public final class AvatarLoader {

    static final String AVATARS = "avatars";

    private static final LruCache<String, Bitmap> MEMORY = new LruCache<>(64);
    /** uids refreshed from the server during this session; absent from MEMORY = no photo. */
    private static final Set<String> FRESH = new HashSet<>();
    private static final Map<String, Long> VERSIONS = new HashMap<>();
    private static final Map<String, List<MediaRepository.Callback<Bitmap>>> IN_FLIGHT = new HashMap<>();
    private static final Handler MAIN = new Handler(Looper.getMainLooper());

    private AvatarLoader() {
    }

    /** Binds initials immediately, then the photo of {@code uid} if there is one. */
    public static void bind(TextView view, @Nullable String uid, String name) {
        showInitials(view, name);
        view.setTag(R.id.avatar_uid, uid);
        if (uid == null) return;
        Bitmap cached = MEMORY.get(uid);
        if (cached != null) showPhoto(view, cached);
        load(view.getContext(), uid, bitmap -> {
            if (!uid.equals(view.getTag(R.id.avatar_uid))) return; // view was recycled
            if (bitmap != null) {
                showPhoto(view, bitmap);
            } else {
                showInitials(view, name);
            }
        });
    }

    /** The Saved Messages avatar: a blue circle with a bookmark. */
    public static void bindSaved(TextView view) {
        view.setTag(R.id.avatar_uid, null);
        view.setBackgroundTintList(null);
        view.setBackgroundResource(R.drawable.bg_saved_avatar);
        view.setText("");
    }

    /** Called with users/{uid}.photoVersion so a changed photo is fetched again. */
    public static void noteVersion(String uid, @Nullable Long version) {
        long v = version == null ? 0 : version;
        Long known = VERSIONS.put(uid, v);
        if (known != null && known != v) invalidate(uid);
    }

    /** Forgets the photo kept for this session, so the next bind asks the server again. */
    public static void invalidate(String uid) {
        FRESH.remove(uid);
        MEMORY.remove(uid);
    }

    private static void showInitials(TextView view, String name) {
        view.setBackgroundResource(R.drawable.bg_avatar);
        BaseActivity.bindAvatar(view, name);
    }

    private static void showPhoto(TextView view, Bitmap bitmap) {
        RoundedBitmapDrawable drawable = RoundedBitmapDrawableFactory.create(view.getResources(), bitmap);
        drawable.setCircular(true);
        view.setBackgroundTintList(null);
        view.setBackground(drawable);
        view.setText("");
    }

    /** The photo (or null) from memory, then disk, then the server. Calls back on the main thread. */
    static void load(Context context, String uid, MediaRepository.Callback<Bitmap> callback) {
        if (FRESH.contains(uid)) {
            callback.onResult(MEMORY.get(uid));
            return;
        }
        synchronized (IN_FLIGHT) {
            List<MediaRepository.Callback<Bitmap>> waiting = IN_FLIGHT.get(uid);
            if (waiting != null) {
                waiting.add(callback);
                return;
            }
            waiting = new ArrayList<>();
            waiting.add(callback);
            IN_FLIGHT.put(uid, waiting);
        }
        File file = cacheFile(context, uid);
        MediaRepository.IO.execute(() -> {
            // Disk first, so the photo shows at once even offline.
            if (MEMORY.get(uid) == null && file.exists()) {
                try {
                    byte[] bytes = MediaRepository.readFile(file);
                    Bitmap bitmap = MediaRepository.decodeBytes(bytes, 320);
                    if (bitmap != null) {
                        MEMORY.put(uid, bitmap);
                        MAIN.post(() -> notifyWaiting(uid, bitmap, false));
                    }
                } catch (Exception ignored) {
                    // Fetch from the server below.
                }
            }
            FirebaseFirestore.getInstance().collection(AVATARS).document(uid).get()
                    .addOnSuccessListener(MediaRepository.IO, doc -> {
                        Blob blob = doc.getBlob("data");
                        Bitmap bitmap = null;
                        if (blob != null) {
                            byte[] bytes = blob.toBytes();
                            MediaRepository.writeFile(file, bytes);
                            bitmap = MediaRepository.decodeBytes(bytes, 320);
                        } else {
                            //noinspection ResultOfMethodCallIgnored
                            file.delete();
                        }
                        if (bitmap != null) MEMORY.put(uid, bitmap); else MEMORY.remove(uid);
                        FRESH.add(uid);
                        Bitmap result = bitmap;
                        MAIN.post(() -> notifyWaiting(uid, result, true));
                    })
                    .addOnFailureListener(MediaRepository.IO, e ->
                            MAIN.post(() -> notifyWaiting(uid, MEMORY.get(uid), true)));
        });
    }

    private static void notifyWaiting(String uid, @Nullable Bitmap bitmap, boolean done) {
        List<MediaRepository.Callback<Bitmap>> waiting;
        synchronized (IN_FLIGHT) {
            waiting = done ? IN_FLIGHT.remove(uid) : IN_FLIGHT.get(uid);
            if (waiting != null) waiting = new ArrayList<>(waiting);
        }
        if (waiting != null) for (MediaRepository.Callback<Bitmap> c : waiting) c.onResult(bitmap);
    }

    /** Saves my new profile photo and bumps users/{uid}.photoVersion so others refetch it. */
    public static void upload(Context context, String uid, byte[] bytes,
                       Runnable onSuccess, MediaRepository.Callback<Exception> onFailure) {
        FirebaseFirestore db = FirebaseFirestore.getInstance();
        Map<String, Object> avatar = new HashMap<>();
        avatar.put("data", Blob.fromBytes(bytes));
        avatar.put("updatedAt", FieldValue.serverTimestamp());
        Map<String, Object> profile = new HashMap<>();
        profile.put("photoVersion", FieldValue.increment(1));
        WriteBatch batch = db.batch()
                .set(db.collection(AVATARS).document(uid), avatar)
                .set(db.collection(BaseActivity.USERS).document(uid), profile, SetOptions.merge());
        Feed.addPhotoEvent(context, batch, uid);
        Achievements.add(batch, uid, AchievementCatalog.PHOTO);
        batch.commit()
                .addOnSuccessListener(v -> onSuccess.run())
                .addOnFailureListener(onFailure::onResult);
        // Show it right away on this device.
        MediaRepository.writeFile(cacheFile(context, uid), bytes);
        Bitmap bitmap = MediaRepository.decodeBytes(bytes, 320);
        if (bitmap != null) MEMORY.put(uid, bitmap);
        FRESH.add(uid);
    }

    public static void remove(Context context, String uid) {
        FirebaseFirestore db = FirebaseFirestore.getInstance();
        Map<String, Object> profile = new HashMap<>();
        profile.put("photoVersion", FieldValue.increment(1));
        WriteBatch batch = db.batch()
                .delete(db.collection(AVATARS).document(uid))
                .set(db.collection(BaseActivity.USERS).document(uid), profile, SetOptions.merge());
        boolean hadEvent = Feed.removeEvent(context, batch, uid, Feed.PHOTO);
        batch.commit();
        if (hadEvent) Feed.touch(uid);
        //noinspection ResultOfMethodCallIgnored
        cacheFile(context, uid).delete();
        MEMORY.remove(uid);
        FRESH.add(uid);
    }

    public static boolean hasPhoto(String uid) {
        return MEMORY.get(uid) != null;
    }

    /**
     * Forgets the photos kept in memory after the disk cache was cleared, so they load again
     * (FRESH has to go too: a fresh uid missing from MEMORY would mean "no photo").
     */
    public static void clearMemory() {
        MEMORY.evictAll();
        FRESH.clear();
    }

    public static File cacheDir(Context context) {
        File dir = new File(context.getCacheDir(), "avatars");
        //noinspection ResultOfMethodCallIgnored
        dir.mkdirs();
        return dir;
    }

    private static File cacheFile(Context context, String uid) {
        return new File(cacheDir(context), uid);
    }
}
