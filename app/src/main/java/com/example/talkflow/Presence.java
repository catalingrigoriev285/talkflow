package com.example.talkflow;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.text.format.DateUtils;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.lifecycle.DefaultLifecycleObserver;
import androidx.lifecycle.LifecycleOwner;
import androidx.lifecycle.ProcessLifecycleOwner;

import com.google.firebase.auth.FirebaseAuth;
import com.google.firebase.auth.FirebaseUser;
import com.google.firebase.firestore.DocumentSnapshot;
import com.google.firebase.firestore.FieldValue;
import com.google.firebase.firestore.FirebaseFirestore;
import com.google.firebase.firestore.SetOptions;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;

/**
 * Online / last seen without Realtime Database: while the app is in the foreground it
 * writes users/{uid}.online = true with a fresh lastSeen every minute, and online = false
 * when it goes to the background. Readers treat a user as online only if the last
 * heartbeat is recent, which covers apps that were killed without saying goodbye.
 */
final class Presence implements DefaultLifecycleObserver {

    private static final long HEARTBEAT_MS = 60_000;
    private static final long ONLINE_WINDOW_MS = 90_000;

    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Runnable heartbeat = new Runnable() {
        @Override
        public void run() {
            write(true);
            handler.postDelayed(this, HEARTBEAT_MS);
        }
    };

    private Presence() {
    }

    static void start() {
        ProcessLifecycleOwner.get().getLifecycle().addObserver(new Presence());
    }

    @Override
    public void onStart(@NonNull LifecycleOwner owner) {
        handler.removeCallbacks(heartbeat);
        heartbeat.run();
    }

    @Override
    public void onStop(@NonNull LifecycleOwner owner) {
        handler.removeCallbacks(heartbeat);
        write(false);
    }

    /** Publishes this user's presence. Rules require every profile write to carry the email. */
    static void write(boolean online) {
        FirebaseUser user = FirebaseAuth.getInstance().getCurrentUser();
        if (user == null || user.getEmail() == null) return;
        Map<String, Object> data = new HashMap<>();
        data.put("email", user.getEmail().toLowerCase(Locale.ROOT));
        data.put("online", online);
        data.put("lastSeen", FieldValue.serverTimestamp());
        FirebaseFirestore.getInstance().collection(BaseActivity.USERS).document(user.getUid())
                .set(data, SetOptions.merge());
    }

    static boolean isOnline(@Nullable DocumentSnapshot userDoc) {
        if (userDoc == null || !Boolean.TRUE.equals(userDoc.getBoolean("online"))) return false;
        Date lastSeen = userDoc.getDate("lastSeen", DocumentSnapshot.ServerTimestampBehavior.ESTIMATE);
        return lastSeen != null && System.currentTimeMillis() - lastSeen.getTime() < ONLINE_WINDOW_MS;
    }

    /** "online", "last seen today at 14:05", "last seen yesterday at 09:12", "last seen 12.11.26". */
    static String formatStatus(Context context, @Nullable DocumentSnapshot userDoc) {
        if (isOnline(userDoc)) return context.getString(R.string.status_online);
        Date lastSeen = userDoc == null ? null
                : userDoc.getDate("lastSeen", DocumentSnapshot.ServerTimestampBehavior.ESTIMATE);
        if (lastSeen == null) return context.getString(R.string.status_last_seen);
        long millis = lastSeen.getTime();
        String time = new SimpleDateFormat("HH:mm", Locale.getDefault()).format(lastSeen);
        if (DateUtils.isToday(millis)) return context.getString(R.string.status_last_seen_today, time);
        if (BaseActivity.isYesterday(millis)) {
            return context.getString(R.string.status_last_seen_yesterday, time);
        }
        String date = new SimpleDateFormat("dd.MM.yy", Locale.getDefault()).format(lastSeen);
        return context.getString(R.string.status_last_seen_date, date);
    }
}
