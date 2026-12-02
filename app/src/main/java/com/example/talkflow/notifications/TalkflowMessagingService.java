package com.example.talkflow.notifications;

import android.Manifest;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Typeface;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.service.notification.StatusBarNotification;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.app.NotificationCompat;
import androidx.core.app.NotificationManagerCompat;
import androidx.core.app.Person;
import androidx.core.app.TaskStackBuilder;
import androidx.core.content.ContextCompat;
import androidx.core.graphics.drawable.IconCompat;

import com.example.talkflow.BaseActivity;
import com.example.talkflow.R;
import com.example.talkflow.auth.GoogleSignIn;
import com.example.talkflow.call.CallActionReceiver;
import com.example.talkflow.call.CallActivity;
import com.example.talkflow.call.CallManager;
import com.example.talkflow.call.CallService;
import com.example.talkflow.chat.ChatActivity;
import com.example.talkflow.chat.ChatFlags;
import com.example.talkflow.chat.Drafts;
import com.example.talkflow.constellation.Constellation;
import com.example.talkflow.feed.Feed;
import com.example.talkflow.stories.Stories;
import com.example.talkflow.nearby.NearbyLink;
import com.example.talkflow.profile.Presence;
import com.example.talkflow.settings.NotificationSettingsActivity;
import com.example.talkflow.settings.PrivacySettingsActivity;
import com.example.talkflow.settings.SettingsActivity;

import com.google.firebase.auth.FirebaseAuth;
import com.google.firebase.auth.FirebaseUser;
import com.google.firebase.firestore.FieldValue;
import com.google.firebase.firestore.FirebaseFirestore;
import com.google.firebase.firestore.SetOptions;
import com.google.firebase.messaging.FirebaseMessaging;
import com.google.firebase.messaging.FirebaseMessagingService;
import com.google.firebase.messaging.RemoteMessage;

import java.util.Collections;
import java.util.Map;

/**
 * Shows message notifications, following the user's choices in
 * {@link NotificationSettingsActivity}. On the free Spark plan they come from
 * {@link MessageNotifier}; if the notifyNewMessage Cloud Function (functions/index.js) is
 * ever deployed on Blaze, its pushes arrive here too.
 *
 * Device tokens are stored in fcmTokens/{uid}.tokens, readable only by their owner.
 */
public class TalkflowMessagingService extends FirebaseMessagingService {

    static final String TOKENS = "fcmTokens";
    private static final String CHANNEL_PREFIX = "messages";
    private static final String CHANNEL_CALLS = "calls";
    private static final String CHANNEL_CALL_ONGOING = "call_ongoing";
    static final int INCOMING_CALL_ID = 2;
    private static final long SIGN_OUT_TIMEOUT_MS = 3000;

    @Override
    public void onNewToken(@NonNull String token) {
        saveToken(token);
    }

    @Override
    public void onMessageReceived(@NonNull RemoteMessage message) {
        Map<String, String> data = message.getData();
        String chatId = data.get("chatId");
        FirebaseUser user = FirebaseAuth.getInstance().getCurrentUser();
        if (chatId == null || user == null) return;
        // A token can outlive a sign-out; never show another account's messages.
        String recipientId = data.get("recipientId");
        if (recipientId != null && !recipientId.equals(user.getUid())) return;
        showMessageNotification(this, chatId, data.get("senderName"), data.get("text"));
    }

    /** Registers this device for the signed-in user's pushes. Safe to call repeatedly. */
    public static void registerDevice() {
        FirebaseMessaging.getInstance().getToken().addOnSuccessListener(TalkflowMessagingService::saveToken);
    }

    private static void saveToken(String token) {
        FirebaseUser user = FirebaseAuth.getInstance().getCurrentUser();
        if (user == null) return;
        FirebaseFirestore.getInstance().collection(TOKENS).document(user.getUid())
                .set(Collections.singletonMap("tokens", FieldValue.arrayUnion(token)), SetOptions.merge());
    }

    /**
     * Stops pushes to this device for the current account, then signs out. Waits briefly for
     * the token removal so the next account on this phone doesn't get the old one's messages.
     */
    public static void signOut(Context context, Runnable onSignedOut) {
        FirebaseUser user = FirebaseAuth.getInstance().getCurrentUser();
        CallManager.hangUp();
        CallService.stop(context);
        NearbyLink.shutdown();
        Presence.write(false);
        MessageSyncService.stop(context);
        NotificationManagerCompat.from(context).cancelAll();
        Handler handler = new Handler(Looper.getMainLooper());
        boolean[] done = {false};
        Runnable finish = () -> {
            if (done[0]) return;
            done[0] = true;
            FirebaseMessaging.getInstance().deleteToken(); // the next sign-in gets a fresh token
            FirebaseAuth.getInstance().signOut();
            GoogleSignIn.clearState(context);
            Drafts.clearAll(context);
            Stories.clear(context);
            Feed.clear(context);
            Constellation.clear(context);
            PrivacySettingsActivity.clearCache(context);
            onSignedOut.run();
        };
        if (user == null) {
            finish.run();
            return;
        }
        FirebaseMessaging.getInstance().getToken().addOnCompleteListener(tokenTask -> {
            if (!tokenTask.isSuccessful() || tokenTask.getResult() == null) {
                finish.run();
                return;
            }
            FirebaseFirestore.getInstance().collection(TOKENS).document(user.getUid())
                    .update("tokens", FieldValue.arrayRemove(tokenTask.getResult()))
                    .addOnCompleteListener(t -> finish.run());
        });
        handler.postDelayed(finish, SIGN_OUT_TIMEOUT_MS); // don't hang logout when offline
    }

    static void showMessageNotification(Context appContext, String chatId,
                                        @Nullable String senderName, @Nullable String text) {
        Context context = SettingsActivity.localized(appContext); // strings in the app language
        if (!NotificationSettingsActivity.isEnabled(context)) return;
        if (chatId.equals(ChatActivity.openChatId)) return; // already reading this chat
        if (ChatFlags.isMuted(context, chatId)) return;
        if (Build.VERSION.SDK_INT >= 33 && ContextCompat.checkSelfPermission(context,
                Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            return;
        }

        String name = senderName == null || senderName.isEmpty()
                ? context.getString(R.string.app_name) : senderName;
        String body = NotificationSettingsActivity.showPreview(context) && text != null
                ? text : context.getString(R.string.notification_new_message);
        int notificationId = chatId.hashCode();

        Person sender = new Person.Builder()
                .setKey(chatId)
                .setName(name)
                .setIcon(IconCompat.createWithBitmap(avatarBitmap(context, name)))
                .build();
        NotificationCompat.MessagingStyle style = existingStyle(context, notificationId);
        if (style == null) {
            style = new NotificationCompat.MessagingStyle(
                    new Person.Builder().setName(context.getString(R.string.notification_you)).build());
        }
        style.addMessage(body, System.currentTimeMillis(), sender);

        Intent open = new Intent(context, ChatActivity.class)
                .putExtra(ChatActivity.EXTRA_CHAT_ID, chatId)
                .putExtra(ChatActivity.EXTRA_NAME, name);
        PendingIntent contentIntent = TaskStackBuilder.create(context)
                .addNextIntentWithParentStack(open)
                .getPendingIntent(notificationId,
                        PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);

        NotificationCompat.Builder builder = new NotificationCompat.Builder(context, ensureChannel(context))
                .setSmallIcon(R.drawable.ic_notification)
                .setColor(ContextCompat.getColor(context, R.color.tf_primary))
                .setStyle(style)
                .setCategory(NotificationCompat.CATEGORY_MESSAGE)
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .setContentIntent(contentIntent)
                .setAutoCancel(true);
        // Android 7 and older: sound and vibration are set per notification, not per channel.
        int defaults = NotificationCompat.DEFAULT_LIGHTS;
        if (NotificationSettingsActivity.sound(context)) defaults |= NotificationCompat.DEFAULT_SOUND;
        if (NotificationSettingsActivity.vibrate(context)) defaults |= NotificationCompat.DEFAULT_VIBRATE;
        builder.setDefaults(defaults);

        NotificationManagerCompat.from(context).notify(notificationId, builder.build());
    }

    /** Clears a chat's notifications (messages and reactions), e.g. when the chat is opened. */
    public static void cancelChatNotification(Context context, String chatId) {
        NotificationManagerCompat.from(context).cancel(chatId.hashCode());
        NotificationManagerCompat.from(context).cancel(reactionNotificationId(chatId));
    }

    private static int reactionNotificationId(String chatId) {
        return ("reaction:" + chatId).hashCode();
    }

    /** "Alex reacted 👍 to: hi", following the same settings as message notifications. */
    static void showReactionNotification(Context appContext, String chatId, @Nullable String reactorName,
                                         String emoji, String text) {
        Context context = SettingsActivity.localized(appContext);
        if (!NotificationSettingsActivity.isEnabled(context)) return;
        if (chatId.equals(ChatActivity.openChatId)) return; // they can see it already
        if (ChatFlags.isMuted(context, chatId)) return;
        if (Build.VERSION.SDK_INT >= 33 && ContextCompat.checkSelfPermission(context,
                Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            return;
        }
        String name = reactorName == null || reactorName.isEmpty()
                ? context.getString(R.string.app_name) : reactorName;
        String body = NotificationSettingsActivity.showPreview(context) && !text.isEmpty()
                ? context.getString(R.string.notification_reaction, emoji, text)
                : context.getString(R.string.notification_reaction_no_preview, emoji);
        int id = reactionNotificationId(chatId);
        Intent open = new Intent(context, ChatActivity.class)
                .putExtra(ChatActivity.EXTRA_CHAT_ID, chatId)
                .putExtra(ChatActivity.EXTRA_NAME, name);
        PendingIntent contentIntent = TaskStackBuilder.create(context)
                .addNextIntentWithParentStack(open)
                .getPendingIntent(id, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        NotificationCompat.Builder builder = new NotificationCompat.Builder(context, ensureChannel(context))
                .setSmallIcon(R.drawable.ic_notification)
                .setColor(ContextCompat.getColor(context, R.color.tf_primary))
                .setLargeIcon(avatarBitmap(context, name))
                .setContentTitle(name)
                .setContentText(body)
                .setCategory(NotificationCompat.CATEGORY_SOCIAL)
                .setPriority(NotificationCompat.PRIORITY_DEFAULT)
                .setContentIntent(contentIntent)
                .setAutoCancel(true);
        int defaults = NotificationCompat.DEFAULT_LIGHTS;
        if (NotificationSettingsActivity.sound(context)) defaults |= NotificationCompat.DEFAULT_SOUND;
        if (NotificationSettingsActivity.vibrate(context)) defaults |= NotificationCompat.DEFAULT_VIBRATE;
        builder.setDefaults(defaults);
        NotificationManagerCompat.from(context).notify(id, builder.build());
    }

    /** Continues the chat's existing notification so several messages stack like Telegram. */
    @Nullable
    private static NotificationCompat.MessagingStyle existingStyle(Context context, int notificationId) {
        NotificationManager manager = context.getSystemService(NotificationManager.class);
        for (StatusBarNotification active : manager.getActiveNotifications()) {
            if (active.getId() == notificationId) {
                return NotificationCompat.MessagingStyle
                        .extractMessagingStyleFromNotification(active.getNotification());
            }
        }
        return null;
    }

    /**
     * Android 8+ fixes sound and vibration per channel, so each combination of the two
     * settings gets its own channel id and the unused ones are removed. Users only ever
     * see one "Messages" channel in system settings.
     */
    public static String ensureChannel(Context context) {
        boolean sound = NotificationSettingsActivity.sound(context);
        boolean vibrate = NotificationSettingsActivity.vibrate(context);
        String id = CHANNEL_PREFIX + (sound ? "_sound" : "") + (vibrate ? "_vibrate" : "");
        if (Build.VERSION.SDK_INT < 26) return id;

        NotificationManager manager = context.getSystemService(NotificationManager.class);
        for (NotificationChannel channel : manager.getNotificationChannels()) {
            if (channel.getId().startsWith(CHANNEL_PREFIX) && !channel.getId().equals(id)) {
                manager.deleteNotificationChannel(channel.getId());
            }
        }
        if (manager.getNotificationChannel(id) == null) {
            NotificationChannel channel = new NotificationChannel(id,
                    context.getString(R.string.channel_messages), NotificationManager.IMPORTANCE_HIGH);
            channel.setDescription(context.getString(R.string.channel_messages_description));
            if (!sound) channel.setSound(null, null);
            channel.enableVibration(vibrate);
            manager.createNotificationChannel(channel);
        }
        return id;
    }

    // ---- Calls ----------------------------------------------------------------------------

    /**
     * The ringing call: a full-screen call screen on the lock screen, otherwise a heads-up
     * notification with Decline / Accept. The ringtone is played by {@link CallManager}.
     */
    public static void showIncomingCall(Context appContext, CallManager.Call call) {
        Context context = SettingsActivity.localized(appContext);
        if (Build.VERSION.SDK_INT >= 33 && ContextCompat.checkSelfPermission(context,
                Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            return; // CallManager still rings, and the call screen opens if the app is visible
        }
        ensureCallChannels(context);
        Person caller = callPerson(context, call);
        PendingIntent show = PendingIntent.getActivity(context, 10,
                CallActivity.intent(context, call.chatId, call.otherName, call.video, CallActivity.ACTION_SHOW),
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        PendingIntent answer = PendingIntent.getActivity(context, 11,
                CallActivity.intent(context, call.chatId, call.otherName, call.video, CallActivity.ACTION_ACCEPT),
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        PendingIntent decline = PendingIntent.getBroadcast(context, 12,
                new Intent(context, CallActionReceiver.class)
                        .setAction(CallActionReceiver.ACTION_DECLINE)
                        .putExtra(CallActionReceiver.EXTRA_CHAT_ID, call.chatId)
                        .putExtra(CallActionReceiver.EXTRA_CALL_ID, call.callId),
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);

        NotificationCompat.Builder builder = new NotificationCompat.Builder(context, CHANNEL_CALLS)
                .setSmallIcon(R.drawable.ic_notification)
                .setColor(ContextCompat.getColor(context, R.color.tf_primary))
                .setContentTitle(call.otherName)
                .setContentText(context.getString(call.video
                        ? R.string.incoming_video_call : R.string.incoming_voice_call))
                .setCategory(NotificationCompat.CATEGORY_CALL)
                .setPriority(NotificationCompat.PRIORITY_MAX)
                .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
                .setOngoing(true)
                .setSilent(true)
                .setTimeoutAfter(75_000)
                .setContentIntent(show);
        // Android 14+ may deny full-screen intents; CallStyle then isn't allowed either.
        boolean fullScreen = Build.VERSION.SDK_INT < 34
                || context.getSystemService(NotificationManager.class).canUseFullScreenIntent();
        if (fullScreen) {
            builder.setFullScreenIntent(show, true)
                    .setStyle(NotificationCompat.CallStyle.forIncomingCall(caller, decline, answer));
        } else {
            builder.addAction(R.drawable.ic_call_end, context.getString(R.string.call_decline), decline)
                    .addAction(R.drawable.ic_call, context.getString(R.string.call_accept), answer);
        }
        NotificationManagerCompat.from(context).notify(INCOMING_CALL_ID, builder.build());
    }

    public static void cancelIncomingCall(Context context) {
        NotificationManagerCompat.from(context).cancel(INCOMING_CALL_ID);
    }

    /** The notification of {@link CallService} while a call is in progress. */
    public static android.app.Notification ongoingCallNotification(Context appContext, CallManager.Call call) {
        Context context = SettingsActivity.localized(appContext);
        ensureCallChannels(context);
        PendingIntent show = PendingIntent.getActivity(context, 13,
                CallActivity.intent(context, call.chatId, call.otherName, call.video, CallActivity.ACTION_SHOW),
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        PendingIntent hangUp = PendingIntent.getBroadcast(context, 14,
                new Intent(context, CallActionReceiver.class).setAction(CallActionReceiver.ACTION_HANG_UP),
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        NotificationCompat.Builder builder = new NotificationCompat.Builder(context, CHANNEL_CALL_ONGOING)
                .setSmallIcon(R.drawable.ic_notification)
                .setColor(ContextCompat.getColor(context, R.color.tf_primary))
                .setContentTitle(call.otherName)
                .setContentText(call.state == CallManager.State.ACTIVE
                        ? context.getString(call.video ? R.string.ongoing_video_call : R.string.ongoing_voice_call)
                        : CallActivity.statusText(context, call))
                .setCategory(NotificationCompat.CATEGORY_CALL)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setSilent(true)
                .setContentIntent(show)
                .setStyle(NotificationCompat.CallStyle.forOngoingCall(callPerson(context, call), hangUp));
        if (call.connectedAt > 0) {
            builder.setUsesChronometer(true).setWhen(call.connectedAt).setShowWhen(true);
        } else {
            builder.setShowWhen(false);
        }
        return builder.build();
    }

    /** Placeholder for {@link CallService} when the call ended before the service started. */
    public static android.app.Notification callEndedNotification(Context appContext) {
        Context context = SettingsActivity.localized(appContext);
        ensureCallChannels(context);
        return new NotificationCompat.Builder(context, CHANNEL_CALL_ONGOING)
                .setSmallIcon(R.drawable.ic_notification)
                .setColor(ContextCompat.getColor(context, R.color.tf_primary))
                .setContentTitle(context.getString(R.string.call_ended))
                .setSilent(true)
                .build();
    }

    private static Person callPerson(Context context, CallManager.Call call) {
        // CallStyle rejects a person without a name.
        String name = call.otherName == null || call.otherName.trim().isEmpty()
                ? context.getString(R.string.app_name) : call.otherName;
        return new Person.Builder()
                .setKey(call.otherUid)
                .setName(name)
                .setImportant(true)
                .setIcon(IconCompat.createWithBitmap(avatarBitmap(context, name)))
                .build();
    }

    private static void ensureCallChannels(Context context) {
        if (Build.VERSION.SDK_INT < 26) return;
        NotificationManager manager = context.getSystemService(NotificationManager.class);
        if (manager.getNotificationChannel(CHANNEL_CALLS) == null) {
            NotificationChannel channel = new NotificationChannel(CHANNEL_CALLS,
                    context.getString(R.string.channel_calls), NotificationManager.IMPORTANCE_HIGH);
            channel.setDescription(context.getString(R.string.channel_calls_description));
            channel.setSound(null, null); // CallManager plays the ringtone itself, looping
            channel.enableVibration(false);
            channel.setLockscreenVisibility(android.app.Notification.VISIBILITY_PUBLIC);
            manager.createNotificationChannel(channel);
        }
        if (manager.getNotificationChannel(CHANNEL_CALL_ONGOING) == null) {
            NotificationChannel channel = new NotificationChannel(CHANNEL_CALL_ONGOING,
                    context.getString(R.string.channel_call_ongoing), NotificationManager.IMPORTANCE_LOW);
            channel.setDescription(context.getString(R.string.channel_call_ongoing_description));
            channel.setShowBadge(false);
            manager.createNotificationChannel(channel);
        }
    }

    /** Colored circle with initials, matching the in-app avatars. */
    private static Bitmap avatarBitmap(Context context, String name) {
        int size = Math.round(64 * context.getResources().getDisplayMetrics().density);
        Bitmap bitmap = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888);
        Canvas canvas = new Canvas(bitmap);
        Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        paint.setColor(BaseActivity.avatarColor(name));
        canvas.drawCircle(size / 2f, size / 2f, size / 2f, paint);
        paint.setColor(Color.WHITE);
        paint.setTypeface(Typeface.DEFAULT_BOLD);
        paint.setTextSize(size * 0.38f);
        paint.setTextAlign(Paint.Align.CENTER);
        float baseline = size / 2f - (paint.descent() + paint.ascent()) / 2f;
        canvas.drawText(BaseActivity.initials(name), size / 2f, baseline, paint);
        return bitmap;
    }
}
