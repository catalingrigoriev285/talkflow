package com.example.talkflow.notifications;

import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.os.Build;
import android.os.IBinder;

import androidx.annotation.Nullable;
import androidx.core.app.NotificationCompat;
import androidx.core.app.ServiceCompat;
import androidx.core.content.ContextCompat;

import com.example.talkflow.MainActivity;
import com.example.talkflow.R;
import com.example.talkflow.settings.NotificationSettingsActivity;
import com.example.talkflow.settings.SettingsActivity;

import com.google.firebase.auth.FirebaseAuth;

/**
 * "Instant notifications": a foreground service whose only job is to keep the app process
 * (and with it {@link MessageNotifier}'s live Firestore listener) running, so new messages
 * notify within seconds. Android requires it to show a permanent notification.
 */
public class MessageSyncService extends Service {

    private static final String CHANNEL_ID = "connection";
    private static final int NOTIFICATION_ID = 1;

    /** Starts the service if the user turned it on. Safe to call from anywhere. */
    public static void startIfEnabled(Context context) {
        if (!NotificationSettingsActivity.instant(context)) return;
        if (FirebaseAuth.getInstance().getCurrentUser() == null) return;
        try {
            ContextCompat.startForegroundService(context, new Intent(context, MessageSyncService.class));
        } catch (IllegalStateException e) {
            // Android refuses foreground services started from the background; we'll retry
            // the next time the app is opened.
        }
    }

    public static void stop(Context context) {
        context.stopService(new Intent(context, MessageSyncService.class));
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (FirebaseAuth.getInstance().getCurrentUser() == null
                || !NotificationSettingsActivity.instant(this)) {
            stopSelf();
            return START_NOT_STICKY;
        }
        int type = Build.VERSION.SDK_INT >= 34 ? ServiceInfo.FOREGROUND_SERVICE_TYPE_REMOTE_MESSAGING : 0;
        ServiceCompat.startForeground(this, NOTIFICATION_ID, buildNotification(), type);
        MessageNotifier.startWatching(this);
        return START_STICKY;
    }

    private android.app.Notification buildNotification() {
        Context text = SettingsActivity.localized(this);
        if (Build.VERSION.SDK_INT >= 26) {
            NotificationManager manager = getSystemService(NotificationManager.class);
            if (manager.getNotificationChannel(CHANNEL_ID) == null) {
                NotificationChannel channel = new NotificationChannel(CHANNEL_ID,
                        text.getString(R.string.channel_connection), NotificationManager.IMPORTANCE_MIN);
                channel.setDescription(text.getString(R.string.channel_connection_description));
                channel.setShowBadge(false);
                manager.createNotificationChannel(channel);
            }
        }
        PendingIntent open = PendingIntent.getActivity(this, 0,
                new Intent(this, MainActivity.class), PendingIntent.FLAG_IMMUTABLE);
        return new NotificationCompat.Builder(this, CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_notification)
                .setColor(ContextCompat.getColor(this, R.color.tf_primary))
                .setContentTitle(text.getString(R.string.connection_notification_title))
                .setContentText(text.getString(R.string.connection_notification_text))
                .setPriority(NotificationCompat.PRIORITY_MIN)
                .setOngoing(true)
                .setShowWhen(false)
                .setContentIntent(open)
                .build();
    }

    @Nullable
    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }
}
