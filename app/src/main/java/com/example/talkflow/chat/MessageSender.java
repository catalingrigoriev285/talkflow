package com.example.talkflow.chat;

import android.content.Context;

import androidx.annotation.Nullable;

import com.example.talkflow.BaseActivity;
import com.example.talkflow.media.MediaRepository;

import com.google.android.gms.tasks.Task;
import com.google.firebase.firestore.Blob;
import com.google.firebase.firestore.DocumentReference;
import com.google.firebase.firestore.FieldValue;
import com.google.firebase.firestore.FirebaseFirestore;
import com.google.firebase.firestore.SetOptions;
import com.google.firebase.firestore.WriteBatch;

import java.util.Arrays;
import java.util.HashMap;
import java.util.Map;

/**
 * Writes a message (and its media bytes, if any) and updates the chat preview in one batch.
 * The message shows up instantly from the local cache and syncs when the device is online.
 */
public final class MessageSender {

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
        FirebaseFirestore db = chatRef.getFirestore();
        Map<String, Object> message = new HashMap<>(fields);
        message.put("senderId", myUid);
        message.put("createdAt", FieldValue.serverTimestamp());
        if (replyTo != null) message.put("replyTo", replyTo);

        WriteBatch batch = db.batch();
        if (media != null) {
            // Firestore documents hold at most 1 MiB, so bigger media (video circles) is split.
            DocumentReference mediaRef = chatRef.collection(MediaRepository.MEDIA).document();
            int chunk = MediaRepository.MAX_BYTES;
            int parts = Math.max(1, (media.length + chunk - 1) / chunk);
            for (int i = 0; i < parts; i++) {
                byte[] part = parts == 1 ? media
                        : Arrays.copyOfRange(media, i * chunk, Math.min(media.length, (i + 1) * chunk));
                Map<String, Object> blob = new HashMap<>();
                blob.put("senderId", myUid);
                blob.put("data", Blob.fromBytes(part));
                blob.put("createdAt", FieldValue.serverTimestamp());
                if (i == 0 && parts > 1) blob.put("parts", parts);
                DocumentReference ref = i == 0 ? mediaRef : chatRef.collection(MediaRepository.MEDIA)
                        .document(MediaRepository.partId(mediaRef.getId(), i));
                batch.set(ref, blob);
            }
            message.put("mediaId", mediaRef.getId());
            if (parts > 1) message.put("mediaParts", parts);
            Object type = fields.get("type");
            MediaRepository.putInCache(context, mediaRef.getId(),
                    type == null ? MediaRepository.KIND_FILE : type.toString(), media);
        }
        batch.set(chatRef.collection(BaseActivity.MESSAGES).document(), message);

        boolean saved = myUid.equals(otherUid); // Saved Messages: nobody else to notify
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
