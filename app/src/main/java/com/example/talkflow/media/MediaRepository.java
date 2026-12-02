package com.example.talkflow.media;

import android.content.Context;
import android.database.Cursor;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Matrix;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.provider.OpenableColumns;
import android.util.LruCache;

import androidx.annotation.Nullable;
import androidx.exifinterface.media.ExifInterface;

import com.example.talkflow.BaseActivity;
import com.example.talkflow.R;
import com.example.talkflow.chat.MessageSender;

import com.google.android.gms.tasks.Tasks;
import com.google.firebase.firestore.Blob;
import com.google.firebase.firestore.CollectionReference;
import com.google.firebase.firestore.DocumentReference;
import com.google.firebase.firestore.DocumentSnapshot;
import com.google.firebase.firestore.FieldValue;
import com.google.firebase.firestore.FirebaseFirestore;
import com.google.firebase.firestore.WriteBatch;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

/**
 * Photos, voice messages, video circles and files without Cloud Storage (not available on
 * the free plan): the bytes live in chats/{chatId}/media/{mediaId}.data, at most
 * {@link #MAX_BYTES} per document. Larger media (video circles) is split by
 * {@link MessageSender}: media/{id} holds the first part and {@code parts: n}, and
 * media/{id}_1 … media/{id}_{n-1} the rest. Everything is cached on disk so each one is
 * downloaded once. Stories keep theirs the same way in stories/{uid}/media.
 */
public final class MediaRepository {

    public static final String MEDIA = "media";
    /** What a cached file is (the message type that owns it), for Data and Storage. */
    public static final String KIND_PHOTO = "image";
    public static final String KIND_VOICE = "voice";
    public static final String KIND_FILE = "file";
    public static final String KIND_VIDEO_NOTE = "video_note";
    /** mediaId → kind of every file in the media cache. */
    public static final String KINDS_PREFS = "media_kinds";
    /** Firestore documents are limited to 1 MiB; leave room for the other fields. */
    public static final int MAX_BYTES = 900_000;
    static final int AVATAR_MAX_BYTES = 150_000;
    /** Upper bound for anything split into several media documents (a 30 s video circle is ~1 MB). */
    public static final int MAX_SPLIT_BYTES = 3_000_000;
    private static final int IMAGE_MAX_SIDE = 1280;
    private static final int AVATAR_SIDE = 320;

    public static final ExecutorService IO = Executors.newFixedThreadPool(2);
    private static final Handler MAIN = new Handler(Looper.getMainLooper());

    private static final LruCache<String, Bitmap> BITMAPS =
            new LruCache<String, Bitmap>((int) (Runtime.getRuntime().maxMemory() / 8)) {
                @Override
                protected int sizeOf(String key, Bitmap value) {
                    return value.getByteCount();
                }
            };
    private static final Map<String, List<Callback<byte[]>>> IN_FLIGHT = new HashMap<>();

    public interface Callback<T> {
        void onResult(@Nullable T result);
    }

    public static final class Image {
        public final byte[] bytes;
        public final int width;
        public final int height;

        Image(byte[] bytes, int width, int height) {
            this.bytes = bytes;
            this.width = width;
            this.height = height;
        }
    }

    public static final class TooLargeException extends IOException {
    }

    private MediaRepository() {
    }

    // ---- Encoding -------------------------------------------------------------------------

    /** Downscales to 1280px, applies the EXIF rotation and re-encodes as JPEG under the size limit. */
    public static Image compressImage(Context context, Uri uri) throws IOException {
        return compressImage(context, uri, IMAGE_MAX_SIDE, MAX_BYTES);
    }

    /** The same with other limits (feed posts are kept smaller). */
    public static Image compressImage(Context context, Uri uri, int maxSide, int maxBytes) throws IOException {
        Bitmap bitmap = decodeOriented(context, uri, maxSide);
        byte[] bytes = encodeJpeg(bitmap, maxBytes);
        Image image = new Image(bytes, bitmap.getWidth(), bitmap.getHeight());
        bitmap.recycle();
        return image;
    }

    /** A square 320px crop for profile photos. */
    public static byte[] avatarBytes(Context context, Uri uri) throws IOException {
        Bitmap bitmap = decodeOriented(context, uri, AVATAR_SIDE * 2);
        int side = Math.min(bitmap.getWidth(), bitmap.getHeight());
        Bitmap square = Bitmap.createBitmap(bitmap,
                (bitmap.getWidth() - side) / 2, (bitmap.getHeight() - side) / 2, side, side);
        Bitmap scaled = Bitmap.createScaledBitmap(square, AVATAR_SIDE, AVATAR_SIDE, true);
        return encodeJpeg(scaled, AVATAR_MAX_BYTES);
    }

    private static Bitmap decodeOriented(Context context, Uri uri, int maxSide) throws IOException {
        BitmapFactory.Options bounds = new BitmapFactory.Options();
        bounds.inJustDecodeBounds = true;
        try (InputStream in = open(context, uri)) {
            BitmapFactory.decodeStream(in, null, bounds);
        }
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) throw new IOException("Not an image");
        int sample = 1;
        while (Math.max(bounds.outWidth, bounds.outHeight) / (sample * 2) >= maxSide) sample *= 2;
        BitmapFactory.Options options = new BitmapFactory.Options();
        options.inSampleSize = sample;
        Bitmap decoded;
        try (InputStream in = open(context, uri)) {
            decoded = BitmapFactory.decodeStream(in, null, options);
        }
        if (decoded == null) throw new IOException("Not an image");

        int rotation = 0;
        try (InputStream in = open(context, uri)) {
            rotation = new ExifInterface(in).getRotationDegrees();
        } catch (IOException ignored) {
            // No EXIF data: keep as is.
        }
        float scale = Math.min(1f, maxSide / (float) Math.max(decoded.getWidth(), decoded.getHeight()));
        if (rotation == 0 && scale == 1f) return decoded;
        Matrix matrix = new Matrix();
        matrix.postRotate(rotation);
        matrix.postScale(scale, scale);
        Bitmap result = Bitmap.createBitmap(decoded, 0, 0, decoded.getWidth(), decoded.getHeight(), matrix, true);
        if (result != decoded) decoded.recycle();
        return result;
    }

    /** Lowers the JPEG quality, then the size, until the image fits in {@code maxBytes}. */
    private static byte[] encodeJpeg(Bitmap bitmap, int maxBytes) {
        Bitmap current = bitmap;
        while (true) {
            for (int quality = 80; quality >= 40; quality -= 10) {
                ByteArrayOutputStream out = new ByteArrayOutputStream();
                current.compress(Bitmap.CompressFormat.JPEG, quality, out);
                if (out.size() <= maxBytes) return out.toByteArray();
            }
            current = Bitmap.createScaledBitmap(current,
                    Math.max(1, current.getWidth() * 3 / 4), Math.max(1, current.getHeight() * 3 / 4), true);
        }
    }

    /** Reads a picked document, refusing anything larger than {@code maxBytes}. */
    public static byte[] readBytes(Context context, Uri uri, int maxBytes) throws IOException {
        try (InputStream in = open(context, uri)) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buffer = new byte[16 * 1024];
            int n;
            while ((n = in.read(buffer)) != -1) {
                out.write(buffer, 0, n);
                if (out.size() > maxBytes) throw new TooLargeException();
            }
            return out.toByteArray();
        }
    }

    public static String displayName(Context context, Uri uri) {
        try (Cursor cursor = context.getContentResolver().query(uri,
                new String[]{OpenableColumns.DISPLAY_NAME}, null, null, null)) {
            if (cursor != null && cursor.moveToFirst() && !cursor.isNull(0)) return cursor.getString(0);
        } catch (RuntimeException ignored) {
            // Fall back to the last path segment.
        }
        String segment = uri.getLastPathSegment();
        return segment == null ? context.getString(R.string.file_fallback) : segment;
    }

    private static InputStream open(Context context, Uri uri) throws IOException {
        InputStream in = context.getContentResolver().openInputStream(uri);
        if (in == null) throw new IOException("Can't open " + uri);
        return in;
    }

    // ---- Cache and download ---------------------------------------------------------------

    public static File cacheDir(Context context) {
        File dir = new File(context.getCacheDir(), "media");
        //noinspection ResultOfMethodCallIgnored
        dir.mkdirs();
        return dir;
    }

    public static File cacheFile(Context context, String mediaId) {
        return new File(cacheDir(context), mediaId);
    }

    /** Whether the media is on disk already (so showing it costs no download). */
    public static boolean isCached(Context context, String mediaId) {
        return cacheFile(context, mediaId).exists();
    }

    /** Stores bytes we just sent, so our own media shows instantly, even offline. */
    public static void putInCache(Context context, String mediaId, String kind, byte[] bytes) {
        Context app = context.getApplicationContext();
        IO.execute(() -> {
            writeFile(cacheFile(app, mediaId), bytes);
            noteKind(app, mediaId, kind);
        });
    }

    private static void noteKind(Context context, String mediaId, String kind) {
        android.content.SharedPreferences prefs = context.getSharedPreferences(KINDS_PREFS, Context.MODE_PRIVATE);
        if (!kind.equals(prefs.getString(mediaId, null))) prefs.edit().putString(mediaId, kind).apply();
    }

    /** Drops the decoded images kept in memory (after the disk cache was cleared). */
    public static void clearMemory() {
        BITMAPS.evictAll();
    }

    /**
     * Media bytes from the disk cache or, once, from Firestore. Calls back on the main thread.
     * {@code kind} (a KIND_ constant) files it under the right category in Data and Storage.
     */
    public static void load(Context context, String chatId, String mediaId, String kind, Callback<byte[]> callback) {
        load(context, chatMedia(chatId), mediaId, kind, callback);
    }

    private static CollectionReference chatMedia(String chatId) {
        return FirebaseFirestore.getInstance().collection(BaseActivity.CHATS).document(chatId).collection(MEDIA);
    }

    /** The same for media kept in any {@code media} collection (a chat's or someone's stories). */
    public static void load(Context context, CollectionReference media, String mediaId, String kind,
                            Callback<byte[]> callback) {
        Context app = context.getApplicationContext();
        synchronized (IN_FLIGHT) {
            List<Callback<byte[]>> waiting = IN_FLIGHT.get(mediaId);
            if (waiting != null) {
                waiting.add(callback);
                return;
            }
            waiting = new ArrayList<>();
            waiting.add(callback);
            IN_FLIGHT.put(mediaId, waiting);
        }
        IO.execute(() -> {
            byte[] bytes = null;
            File file = cacheFile(app, mediaId);
            try {
                if (file.exists()) {
                    bytes = readFile(file);
                    // "Keep media" counts from the last time it was used, like Telegram.
                    //noinspection ResultOfMethodCallIgnored
                    file.setLastModified(System.currentTimeMillis());
                } else {
                    DocumentSnapshot doc = Tasks.await(media.document(mediaId).get(), 60, TimeUnit.SECONDS);
                    Blob blob = doc.getBlob("data");
                    Long parts = doc.getLong("parts");
                    if (blob != null && parts != null && parts > 1) {
                        ByteArrayOutputStream all = new ByteArrayOutputStream();
                        all.write(blob.toBytes());
                        for (int i = 1; i < parts; i++) {
                            DocumentSnapshot part = Tasks.await(media.document(partId(mediaId, i)).get(),
                                    60, TimeUnit.SECONDS);
                            Blob partBlob = part.getBlob("data");
                            if (partBlob == null) throw new IOException("Missing media part " + i);
                            all.write(partBlob.toBytes());
                        }
                        bytes = all.toByteArray();
                        writeFile(file, bytes);
                    } else if (blob != null) {
                        bytes = blob.toBytes();
                        writeFile(file, bytes);
                    }
                }
            } catch (Exception ignored) {
                bytes = null;
            }
            if (bytes != null) noteKind(app, mediaId, kind);
            byte[] result = bytes;
            List<Callback<byte[]>> waiting;
            synchronized (IN_FLIGHT) {
                waiting = IN_FLIGHT.remove(mediaId);
            }
            MAIN.post(() -> {
                if (waiting != null) for (Callback<byte[]> c : waiting) c.onResult(result);
            });
        });
    }

    /**
     * Adds the media documents to {@code batch}: one, or several when the bytes don't fit in a
     * single Firestore document (1 MiB).
     *
     * @return {id, number of parts}
     */
    public static Object[] writeSplit(WriteBatch batch, CollectionReference media, String uid, byte[] bytes) {
        DocumentReference first = media.document();
        int parts = Math.max(1, (bytes.length + MAX_BYTES - 1) / MAX_BYTES);
        for (int i = 0; i < parts; i++) {
            byte[] part = parts == 1 ? bytes
                    : Arrays.copyOfRange(bytes, i * MAX_BYTES, Math.min(bytes.length, (i + 1) * MAX_BYTES));
            Map<String, Object> blob = new HashMap<>();
            blob.put("senderId", uid);
            blob.put("data", Blob.fromBytes(part));
            blob.put("createdAt", FieldValue.serverTimestamp());
            if (i == 0 && parts > 1) blob.put("parts", parts);
            batch.set(i == 0 ? first : media.document(partId(first.getId(), i)), blob);
        }
        return new Object[]{first.getId(), parts};
    }

    /** Document id of part {@code index} (1-based after the first) of split media. */
    public static String partId(String mediaId, int index) {
        return mediaId + "_" + index;
    }

    /** The first frame of a video circle (from the downloaded file), for its thumbnail. */
    public static void loadVideoFrame(Context context, String chatId, String mediaId, Callback<Bitmap> callback) {
        CollectionReference media = chatMedia(chatId);
        String key = mediaId + "@frame";
        Bitmap cached = BITMAPS.get(key);
        if (cached != null) {
            callback.onResult(cached);
            return;
        }
        Context app = context.getApplicationContext();
        load(app, media, mediaId, KIND_VIDEO_NOTE, bytes -> {
            if (bytes == null) {
                callback.onResult(null);
                return;
            }
            IO.execute(() -> {
                Bitmap frame = null;
                android.media.MediaMetadataRetriever retriever = new android.media.MediaMetadataRetriever();
                try {
                    retriever.setDataSource(cacheFile(app, mediaId).getAbsolutePath());
                    frame = retriever.getFrameAtTime(0, android.media.MediaMetadataRetriever.OPTION_CLOSEST_SYNC);
                    if (frame != null && Math.max(frame.getWidth(), frame.getHeight()) > 480) {
                        float scale = 480f / Math.max(frame.getWidth(), frame.getHeight());
                        frame = Bitmap.createScaledBitmap(frame, Math.round(frame.getWidth() * scale),
                                Math.round(frame.getHeight() * scale), true);
                    }
                } catch (RuntimeException ignored) {
                    frame = null;
                } finally {
                    try {
                        retriever.release();
                    } catch (Exception ignored) {
                        // nothing to release
                    }
                }
                Bitmap result = frame;
                if (result != null) BITMAPS.put(key, result);
                MAIN.post(() -> callback.onResult(result));
            });
        });
    }

    /** Decoded image, scaled down to about {@code maxSide} pixels, from memory, disk or Firestore. */
    public static void loadBitmap(Context context, String chatId, String mediaId, int maxSide, Callback<Bitmap> callback) {
        loadBitmap(context, chatMedia(chatId), mediaId, maxSide, callback);
    }

    public static void loadBitmap(Context context, CollectionReference media, String mediaId, int maxSide,
                                  Callback<Bitmap> callback) {
        String key = mediaId + "@" + maxSide;
        Bitmap cached = BITMAPS.get(key);
        if (cached != null) {
            callback.onResult(cached);
            return;
        }
        load(context, media, mediaId, KIND_PHOTO, bytes -> {
            if (bytes == null) {
                callback.onResult(null);
                return;
            }
            IO.execute(() -> {
                Bitmap bitmap = decodeBytes(bytes, maxSide);
                if (bitmap != null) BITMAPS.put(key, bitmap);
                MAIN.post(() -> callback.onResult(bitmap));
            });
        });
    }

    @Nullable
    public static Bitmap decodeBytes(byte[] bytes, int maxSide) {
        BitmapFactory.Options bounds = new BitmapFactory.Options();
        bounds.inJustDecodeBounds = true;
        BitmapFactory.decodeByteArray(bytes, 0, bytes.length, bounds);
        int sample = 1;
        while (Math.max(bounds.outWidth, bounds.outHeight) / (sample * 2) >= maxSide) sample *= 2;
        BitmapFactory.Options options = new BitmapFactory.Options();
        options.inSampleSize = sample;
        return BitmapFactory.decodeByteArray(bytes, 0, bytes.length, options);
    }

    /** Reads a whole file (java.nio.file needs API 26; minSdk is 24). */
    public static byte[] readFile(File file) throws IOException {
        try (InputStream in = new java.io.FileInputStream(file)) {
            ByteArrayOutputStream out = new ByteArrayOutputStream((int) Math.max(32, file.length()));
            byte[] buffer = new byte[16 * 1024];
            int n;
            while ((n = in.read(buffer)) != -1) out.write(buffer, 0, n);
            return out.toByteArray();
        }
    }

    public static void writeFile(File file, byte[] bytes) {
        File tmp = new File(file.getPath() + ".tmp");
        try (FileOutputStream out = new FileOutputStream(tmp)) {
            out.write(bytes);
        } catch (IOException e) {
            //noinspection ResultOfMethodCallIgnored
            tmp.delete();
            return;
        }
        //noinspection ResultOfMethodCallIgnored
        tmp.renameTo(file);
    }

    /** "1.25 GB", "1.2 MB", "340 KB". */
    public static String formatSize(long bytes) {
        if (bytes >= 1_000_000_000) return String.format(java.util.Locale.getDefault(), "%.2f GB", bytes / 1e9);
        if (bytes >= 1_000_000) return String.format(java.util.Locale.getDefault(), "%.1f MB", bytes / 1e6);
        if (bytes >= 1_000) return (bytes / 1_000) + " KB";
        return bytes + " B";
    }

    /** "0:07", "2:15". */
    public static String formatDuration(long millis) {
        long seconds = Math.max(0, Math.round(millis / 1000.0));
        return String.format(java.util.Locale.ROOT, "%d:%02d", seconds / 60, seconds % 60);
    }
}
