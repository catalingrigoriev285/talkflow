package com.example.talkflow;

import android.app.Application;

import androidx.annotation.NonNull;
import androidx.lifecycle.DefaultLifecycleObserver;
import androidx.lifecycle.LifecycleOwner;
import androidx.lifecycle.ProcessLifecycleOwner;

import com.example.talkflow.notifications.MessageCheckWorker;
import com.example.talkflow.notifications.MessageNotifier;
import com.example.talkflow.notifications.MessageSyncService;
import com.example.talkflow.profile.Phones;
import com.example.talkflow.profile.Presence;
import com.example.talkflow.settings.SettingsActivity;
import com.example.talkflow.settings.StorageCache;

/**
 * App-wide setup. Without Cloud Functions (free Spark plan) the app delivers its own
 * notifications: {@link MessageNotifier} watches the chats while the process lives,
 * {@link MessageCheckWorker} checks every 15 minutes, and {@link MessageSyncService}
 * keeps the process alive when "Instant notifications" is on.
 */
public class TalkflowApp extends Application {

    @Override
    public void onCreate() {
        super.onCreate();
        Phones.init(this);
        SettingsActivity.applySavedNightMode(this);
        SettingsActivity.applySavedLanguage(this);
        Presence.start();
        MessageNotifier.startWatching(this);
        MessageCheckWorker.schedule(this);
        StorageCache.trimInBackground(this); // "Keep media" and "Maximum cache size"
        ProcessLifecycleOwner.get().getLifecycle().addObserver(new DefaultLifecycleObserver() {
            @Override
            public void onStart(@NonNull LifecycleOwner owner) {
                MessageNotifier.appInForeground = true;
                // Foreground services may only be started while the app is visible (or at boot).
                MessageSyncService.startIfEnabled(TalkflowApp.this);
            }

            @Override
            public void onStop(@NonNull LifecycleOwner owner) {
                MessageNotifier.appInForeground = false;
            }
        });
    }
}
