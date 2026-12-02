package com.example.talkflow.chat;

import android.content.Context;

import androidx.annotation.Nullable;

import com.example.talkflow.BaseActivity;
import com.example.talkflow.achievements.AchievementCatalog;
import com.example.talkflow.achievements.Achievements;
import com.example.talkflow.media.MediaRepository;

import com.google.android.gms.tasks.Task;
import com.google.firebase.firestore.DocumentReference;
import com.google.firebase.firestore.FieldValue;
import com.google.firebase.firestore.FirebaseFirestore;
import com.google.firebase.firestore.SetOptions;
import com.google.firebase.firestore.WriteBatch;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Writes a message (and its media bytes, if any) and updates the chat preview in one batch.
 * The message shows up instantly from the local cache and syncs when the device is online.
 */
public final class MessageSender {

    /** More writes that must succeed or fail together with the message (a gift's profile entry). */
    public interface Extra {
        void add(WriteBatch batch, DocumentReference messageRef);
    }

    private MessageSender() {
    }

    public static Task<Void> send(Context context, DocumentReference chatRef, String myUid, String otherUid,
                           Map<String, Object> fields, String preview, @Nullable byte[] media,
                           @Nullable Map<String, Object> replyTo) {
        return send(context, chatRef, myUid, otherUid, fields, preview, media, replyTo, true);
    }

    /** @param countUnread false for entries the other person needn't be notified about (answered calls). */
    public static Task<Void> send(Context context, DocumentReference chatRef, String myUid, String otherUid,
                           Map<String, Object> fields, String preview, @Nullable byte[] media,
                           @Nullable Map<String, Object> replyTo, boolean countUnread) {
        return send(context, chatRef, myUid, otherUid, fields, preview, media, replyTo, countUnread, null);
    }

    public static Task<Void> send(Context context, DocumentReference chatRef, String myUid, String otherUid,
                           Map<String, Object> fields, String preview, @Nullable byte[] media,
                           @Nullable Map<String, Object> replyTo, boolean countUnread, @Nullable Extra extra) {
        FirebaseFirestore db = chatRef.getFirestore();
        Map<String, Object> message = new HashMap<>(fields);
        message.put("senderId", myUid);
        message.put("createdAt", FieldValue.serverTimestamp());
        if (replyTo != null) message.put("replyTo", replyTo);

        WriteBatch batch = db.batch();
        if (media != null) {
            Object[] stored = MediaRepository.writeSplit(batch,
                    chatRef.collection(MediaRepository.MEDIA), myUid, media);
            String mediaId = (String) stored[0];
            message.put("mediaId", mediaId);
            if ((int) stored[1] > 1) message.put("mediaParts", stored[1]);
            Object type = fields.get("type");
            MediaRepository.putInCache(context, mediaId,
                    type == null ? MediaRepository.KIND_FILE : type.toString(), media);
        }
        DocumentReference messageRef = chatRef.collection(BaseActivity.MESSAGES).document();
        batch.set(messageRef, message);
        if (extra != null) extra.add(batch, messageRef);

        boolean saved = myUid.equals(otherUid); // Saved Messages: nobody else to notify
        Object kind = fields.get("type");
        if (!saved && !"call".equals(kind)) {
            List<String> counted = new ArrayList<>();
            counted.add(AchievementCatalog.MESSAGES);
            if ("voice".equals(kind)) counted.add(AchievementCatalog.VOICE);
            if ("video_note".equals(kind)) counted.add(AchievementCatalog.VIDEO_NOTE);
            if (fields.containsKey("story")) counted.add(AchievementCatalog.STORY_REPLY);
            Achievements.add(batch, myUid, counted.toArray(new String[0]));
        }
        Map<String, Object> chat = new HashMap<>();
        chat.put("members", BaseActivity.membersFor(myUid, otherUid));
        chat.put("lastMessage", preview);
        chat.put("lastMessageAt", FieldValue.serverTimestamp());
        chat.put("lastSenderId", myUid);
        if (!saved) {
            if (countUnread) {
                Map<String, Object> unread = new HashMap<>();
                unread.put(otherUid, FieldValue.increment(1));
                chat.put("unread", unread);
            }
            Map<String, Object> typing = new HashMap<>();
            typing.put(myUid, FieldValue.delete());
            chat.put("typing", typing);
            chat.put("typingText", new HashMap<>(typing)); // the live preview of what was just sent
        }
        batch.set(chatRef, chat, SetOptions.merge());
        return batch.commit();
    }
}
