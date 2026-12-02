package com.example.talkflow.notifications;

import android.content.Context;

import androidx.annotation.NonNull;
import androidx.work.Constraints;
import androidx.work.ExistingPeriodicWorkPolicy;
import androidx.work.NetworkType;
import androidx.work.PeriodicWorkRequest;
import androidx.work.WorkManager;
import androidx.work.Worker;
import androidx.work.WorkerParameters;

import com.example.talkflow.BaseActivity;

import com.google.android.gms.tasks.Tasks;
import com.google.firebase.auth.FirebaseAuth;
import com.google.firebase.auth.FirebaseUser;
import com.google.firebase.firestore.FirebaseFirestore;
import com.google.firebase.firestore.QuerySnapshot;

import java.util.concurrent.TimeUnit;

/**
 * Background check for new messages, every 15 minutes (Android's minimum). This replaces
 * server push on the free plan when "Instant notifications" is off.
 */
public class MessageCheckWorker extends Worker {

    private static final String NAME = "message-check";

    public MessageCheckWorker(@NonNull Context context, @NonNull WorkerParameters params) {
        super(context, params);
    }

    public static void schedule(Context context) {
        PeriodicWorkRequest request = new PeriodicWorkRequest.Builder(
                MessageCheckWorker.class, 15, TimeUnit.MINUTES)
                .setConstraints(new Constraints.Builder()
                        .setRequiredNetworkType(NetworkType.CONNECTED).build())
                .build();
        WorkManager.getInstance(context)
                .enqueueUniquePeriodicWork(NAME, ExistingPeriodicWorkPolicy.KEEP, request);
    }

    @NonNull
    @Override
    public Result doWork() {
        FirebaseUser user = FirebaseAuth.getInstance().getCurrentUser();
        if (user == null) return Result.success();
        try {
            QuerySnapshot chats = Tasks.await(FirebaseFirestore.getInstance()
                    .collection(BaseActivity.CHATS)
                    .whereArrayContains("members", user.getUid())
                    .get(), 30, TimeUnit.SECONDS);
            MessageNotifier.process(getApplicationContext(), chats.getDocuments(), user.getUid(), false);
            return Result.success();
        } catch (Exception e) {
            return Result.retry();
        }
    }
}
