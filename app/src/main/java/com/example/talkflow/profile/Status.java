package com.example.talkflow.profile;

import androidx.annotation.Nullable;

import com.example.talkflow.BaseActivity;

import com.google.firebase.firestore.DocumentSnapshot;
import com.google.firebase.firestore.FieldValue;
import com.google.firebase.firestore.FirebaseFirestore;
import com.google.firebase.firestore.SetOptions;

import java.util.Date;
import java.util.HashMap;
import java.util.Map;

/**
 * A person's mood: an emoji and a few words, optionally until a set time. It lives on the
 * public profile as users/{uid}.status {emoji, text, until}; an expired one is just not shown.
 */
public final class Status {

    public static final int MAX_TEXT = 60;

    public final String emoji;
    public final String text;
    /** When it stops showing; null means until its owner clears it. */
    @Nullable
    final Date until;

    public Status(String emoji, String text, @Nullable Date until) {
        this.emoji = emoji;
        this.text = text;
        this.until = until;
    }

    /** The status to show for a users/{uid} document: null when there is none or it expired. */
    @Nullable
    public static Status from(@Nullable DocumentSnapshot doc) {
        if (doc == null || !(doc.get("status") instanceof Map)) return null;
        String emoji = doc.getString("status.emoji");
        String text = doc.getString("status.text");
        Object raw = doc.get("status.until");
        Date until = raw instanceof com.google.firebase.Timestamp ? ((com.google.firebase.Timestamp) raw).toDate() : null;
        if (until != null && until.before(new Date())) return null;
        Status status = new Status(emoji == null ? "" : emoji, text == null ? "" : text, until);
        return status.isEmpty() ? null : status;
    }

    boolean isEmpty() {
        return emoji.isEmpty() && text.isEmpty();
    }

    /** "🎧 Working", or just the part that was set. */
    public String label() {
        return emoji.isEmpty() ? text : text.isEmpty() ? emoji : emoji + " " + text;
    }

    /** Sets my status; null or an empty one removes it. */
    public static com.google.android.gms.tasks.Task<Void> save(String uid, @Nullable Status status) {
        Map<String, Object> data = new HashMap<>();
        if (status == null || status.isEmpty()) {
            data.put("status", FieldValue.delete());
        } else {
            Map<String, Object> map = new HashMap<>();
            map.put("emoji", status.emoji);
            map.put("text", status.text);
            if (status.until != null) map.put("until", new com.google.firebase.Timestamp(status.until));
            data.put("status", map);
        }
        return FirebaseFirestore.getInstance().collection(BaseActivity.USERS).document(uid)
                .set(data, SetOptions.merge());
    }
}
