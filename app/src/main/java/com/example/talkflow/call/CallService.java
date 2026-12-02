package com.example.talkflow.call;

import android.Manifest;
import android.app.Notification;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ServiceInfo;
import android.os.Build;
import android.os.IBinder;

import androidx.annotation.Nullable;
import androidx.core.app.NotificationManagerCompat;
import androidx.core.app.ServiceCompat;
import androidx.core.content.ContextCompat;

import com.example.talkflow.notifications.TalkflowMessagingService;

/**
 * Foreground service for the duration of a call: Android only lets an app keep using the
 * microphone and camera from the background (screen off, another app open) while one runs.
 * It shows the ongoing call notification; the call itself lives in {@link CallManager}.
 */
public class CallService extends Service {

    static final int NOTIFICATION_ID = 3;
    private static volatile boolean running;

    /** Called by the call screen while it is visible, as Android 14 requires for mic/camera services. */
    static void start(Context context) {
        try {
            ContextCompat.startForegroundService(context, new Intent(context, CallService.class));
        } catch (IllegalStateException | SecurityException e) {
            // Not allowed right now (app in the background): the call still works while on screen.
        }
    }

    public static void stop(Context context) {
        if (!running) return;
        context.stopService(new Intent(context, CallService.class));
    }

    /** Updates the notification after a state change (e.g. ringing → timer). */
    static void refresh(Context context) {
        if (!running) return;
        CallManager.Call call = CallManager.current();
        if (call == null || call.state == CallManager.State.ENDED) return;
        if (Build.VERSION.SDK_INT >= 33 && ContextCompat.checkSelfPermission(context,
                Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            return;
        }
        try {
            NotificationManagerCompat.from(context).notify(NOTIFICATION_ID,
                    TalkflowMessagingService.ongoingCallNotification(context, call));
        } catch (SecurityException e) {
            // Notification permission denied: nothing to update.
        }
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        CallManager.Call call = CallManager.current();
        boolean active = call != null && call.state != CallManager.State.ENDED;
        // startForeground must be called even when stopping right away, or Android kills the app.
        Notification notification = active
                ? TalkflowMessagingService.ongoingCallNotification(this, call)
                : TalkflowMessagingService.callEndedNotification(this);
        int type = 0;
        if (Build.VERSION.SDK_INT >= 30) {
            type = ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE;
            if (active && call.video && ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA)
                    == PackageManager.PERMISSION_GRANTED) {
                type |= ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA;
            }
        }
        if (!startForegroundSafely(notification, type)
                && !startForegroundSafely(notification, Build.VERSION.SDK_INT >= 30
                ? ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE : 0)) {
            stopSelf();
            return START_NOT_STICKY;
        }
        running = true;
        if (!active) {
            ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE);
            stopSelf();
        }
        return START_NOT_STICKY;
    }

    private boolean startForegroundSafely(Notification notification, int type) {
        try {
            ServiceCompat.startForeground(this, NOTIFICATION_ID, notification, type);
            return true;
        } catch (RuntimeException e) {
            // e.g. the camera permission was revoked, or Android refused a background start.
            return false;
        }
    }

    @Override
    public void onDestroy() {
        running = false;
        super.onDestroy();
    }

    @Nullable
    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }
}
