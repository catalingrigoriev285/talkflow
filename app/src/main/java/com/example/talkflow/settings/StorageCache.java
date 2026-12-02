package com.example.talkflow.settings;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.os.Handler;
import android.os.Looper;
import android.widget.Toast;

import androidx.annotation.Nullable;
import androidx.annotation.WorkerThread;

import com.example.talkflow.MainActivity;
import com.example.talkflow.R;
import com.example.talkflow.feed.Feed;
import com.example.talkflow.media.AvatarLoader;
import com.example.talkflow.media.MediaRepository;

import com.google.firebase.firestore.FirebaseFirestore;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * The on-device cache behind Data and Storage. Downloaded media lives in cache/media (one
 * file per mediaId, its kind in the {@link MediaRepository#KINDS_PREFS} index) and profile
 * photos in cache/avatars. Everything else in cacheDir (camera shots, recordings, copies of
 * opened files) is temporary. Everything here can be downloaded again, so it is safe to delete.
 */
public final class StorageCache {

    static final int PHOTOS = 0;
    static final int VIDEO_NOTES = 1;
    static final int VOICE = 2;
    static final int FILES = 3;
    static final int AVATARS = 4;
    static final int OTHER = 5;
    static final int COUNT = 6;

    /** Copies of files handed to other apps to open; counted as files. */
    private static final String SHARED_DIR = "shared";
    private static final long DB_CLEAR_TIMEOUT_MS = 10_000;

    private StorageCache() {
    }

    /** Bytes used per category (index = the constants above). */
    @WorkerThread
    static long[] scan(Context context) {
        long[] sizes = new long[COUNT];
        SharedPreferences kinds = kinds(context);
        for (File file : files(MediaRepository.cacheDir(context))) {
            sizes[categoryOf(file, kinds)] += file.length();
        }
        sizes[AVATARS] += sizeOf(AvatarLoader.cacheDir(context));
        for (File file : temporary(context)) {
            sizes[SHARED_DIR.equals(file.getName()) ? FILES : OTHER] += sizeOf(file);
        }
        return sizes;
    }

    /** Deletes the chosen categories, then calls {@code done} on the main thread. */
    static void clear(Context context, boolean[] categories, Runnable done) {
        Context app = context.getApplicationContext();
        MediaRepository.IO.execute(() -> {
            SharedPreferences kinds = kinds(app);
            SharedPreferences.Editor index = kinds.edit();
            for (File file : files(MediaRepository.cacheDir(app))) {
                if (categories[categoryOf(file, kinds)] && file.delete()) index.remove(file.getName());
            }
            index.apply();
            if (categories[AVATARS]) delete(AvatarLoader.cacheDir(app));
            for (File file : temporary(app)) {
                int category = SHARED_DIR.equals(file.getName()) ? FILES : OTHER;
                if (categories[category]) delete(file);
            }
            new Handler(Looper.getMainLooper()).post(() -> {
                MediaRepository.clearMemory();
                if (categories[AVATARS]) AvatarLoader.clearMemory();
                done.run();
            });
        });
    }

    /** Applies "Keep media" and "Maximum cache size" in the background. */
    public static void trimInBackground(Context context) {
        Context app = context.getApplicationContext();
        MediaRepository.IO.execute(() -> trim(app));
    }

    /**
     * Deletes media not used for longer than "Keep media", then the least recently used media
     * until the cache fits "Maximum cache size". Profile photos are small and left alone.
     */
    @WorkerThread
    static void trim(Context context) {
        long keepMs = StorageUsageActivity.keepMediaMs(context);
        long maxBytes = StorageUsageActivity.maxCacheBytes(context);
        SharedPreferences kinds = kinds(context);
        SharedPreferences.Editor index = kinds.edit();
        List<File> media = new ArrayList<>(Arrays.asList(files(MediaRepository.cacheDir(context))));
        long now = System.currentTimeMillis();
        long total = 0;
        for (int i = media.size() - 1; i >= 0; i--) {
            File file = media.get(i);
            if (keepMs > 0 && now - file.lastModified() > keepMs && file.delete()) {
                index.remove(file.getName());
                media.remove(i);
            } else {
                total += file.length();
            }
        }
        if (maxBytes > 0 && total > maxBytes) {
            media.sort((a, b) -> Long.compare(a.lastModified(), b.lastModified()));
            for (File file : media) {
                if (total <= maxBytes) break;
                long length = file.length();
                if (file.delete()) {
                    total -= length;
                    index.remove(file.getName());
                }
            }
        }
        // Forget files that are gone.
        for (String mediaId : kinds.getAll().keySet()) {
            if (!MediaRepository.cacheFile(context, mediaId).exists()) index.remove(mediaId);
        }
        index.apply();
    }

    // ---- Local database -------------------------------------------------------------------

    /** Size of Firestore's offline cache (the SQLite database with its -wal/-shm files). */
    @WorkerThread
    static long databaseSize(Context context) {
        File dir = context.getDatabasePath("firestore").getParentFile();
        long size = 0;
        for (File file : files(dir)) {
            if (file.getName().startsWith("firestore.")) size += file.length();
        }
        return size;
    }

    /**
     * Deletes Firestore's offline cache and restarts the app (every listener in the process
     * holds the old Firestore instance). Unsent messages are sent first; if that can't happen
     * soon (offline), nothing is deleted.
     */
    static void clearDatabase(Activity activity) {
        Context app = activity.getApplicationContext();
        FirebaseFirestore db = FirebaseFirestore.getInstance();
        Handler main = new Handler(Looper.getMainLooper());
        boolean[] finished = {false};
        Runnable timeout = () -> {
            if (finished[0]) return;
            finished[0] = true;
            Toast.makeText(app, R.string.storage_db_pending, Toast.LENGTH_LONG).show();
        };
        main.postDelayed(timeout, DB_CLEAR_TIMEOUT_MS);
        db.waitForPendingWrites().addOnCompleteListener(written -> {
            if (finished[0]) return;
            finished[0] = true;
            main.removeCallbacks(timeout);
            Feed.clearFetched(app); // the feed's "already fetched" notes describe the old cache
            db.terminate()
                    .continueWithTask(t -> db.clearPersistence())
                    .addOnCompleteListener(cleared -> restart(app));
        });
    }

    private static void restart(Context app) {
        Intent intent = new Intent(app, MainActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK);
        app.startActivity(intent);
        Runtime.getRuntime().exit(0);
    }

    // ---- Helpers --------------------------------------------------------------------------

    private static SharedPreferences kinds(Context context) {
        return context.getSharedPreferences(MediaRepository.KINDS_PREFS, Context.MODE_PRIVATE);
    }

    private static int categoryOf(File file, SharedPreferences kinds) {
        String kind = kinds.getString(file.getName(), null);
        if (kind == null) return isJpeg(file) ? PHOTOS : OTHER; // cached before the index existed
        switch (kind) {
            case MediaRepository.KIND_PHOTO:
                return PHOTOS;
            case MediaRepository.KIND_VIDEO_NOTE:
                return VIDEO_NOTES;
            case MediaRepository.KIND_VOICE:
                return VOICE;
            default:
                return FILES;
        }
    }

    private static boolean isJpeg(File file) {
        try (InputStream in = new FileInputStream(file)) {
            return in.read() == 0xFF && in.read() == 0xD8 && in.read() == 0xFF;
        } catch (IOException e) {
            return false;
        }
    }

    /** cacheDir entries other than the media and avatar caches. */
    private static List<File> temporary(Context context) {
        List<File> result = new ArrayList<>();
        for (File file : files(context.getCacheDir())) {
            String name = file.getName();
            if (!name.equals("media") && !name.equals("avatars")) result.add(file);
        }
        return result;
    }

    private static File[] files(@Nullable File dir) {
        File[] files = dir == null ? null : dir.listFiles();
        return files == null ? new File[0] : files;
    }

    private static long sizeOf(File file) {
        if (!file.isDirectory()) return file.length();
        long size = 0;
        for (File child : files(file)) size += sizeOf(child);
        return size;
    }

    private static void delete(File file) {
        if (file.isDirectory()) {
            for (File child : files(file)) delete(child);
        }
        //noinspection ResultOfMethodCallIgnored
        file.delete();
    }
}
