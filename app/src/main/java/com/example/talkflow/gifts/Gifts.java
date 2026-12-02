package com.example.talkflow.gifts;

import android.content.Context;

import androidx.annotation.Nullable;

import com.example.talkflow.BaseActivity;
import com.example.talkflow.R;
import com.example.talkflow.achievements.AchievementCatalog;
import com.example.talkflow.achievements.Achievements;
import com.example.talkflow.chat.MessageSender;

import com.google.android.gms.tasks.Task;
import com.google.firebase.firestore.CollectionReference;
import com.google.firebase.firestore.DocumentReference;
import com.google.firebase.firestore.DocumentSnapshot;
import com.google.firebase.firestore.FieldValue;
import com.google.firebase.firestore.FirebaseFirestore;
import com.google.firebase.firestore.Query;
import com.google.firebase.firestore.QuerySnapshot;
import com.google.firebase.firestore.SetOptions;

import java.util.ArrayList;
import java.util.Calendar;
import java.util.Date;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Sending gifts, the coins that pay for them and the gifts a person received.
 *
 * <p>A gift is a message with {@code type: "gift"} and {@code gift: <catalog id>} (the text is
 * the note). The same batch adds {@code users/{receiver}/gifts/{messageId}} {gift, fromId,
 * fromName, note, createdAt, hidden} for the receiver's profile and takes the price from my
 * coins.
 *
 * <p>Coins are {@code private/{uid}.coins {balance, day}}: {@link #START} for a new account
 * and {@link #DAILY} more on each day the gift picker is opened, up to {@link #CAP}. There is
 * no server on Spark, so the phone does the counting; the rules can't check it.
 */
public final class Gifts {

    public static final String GIFTS = "gifts";
    private static final String PRIVATE = "private";

    static final int START = 100;
    static final int DAILY = 50;
    static final int CAP = 500;
    public static final int MAX_NOTE = 200;
    private static final int MAX_NAME = 128;

    /** A gift on someone's profile. */
    public static final class Received {
        public String id;
        public GiftCatalog.Gift gift;
        public String fromId;
        public String fromName;
        public String note;
        @Nullable
        public Date at;
        public boolean hidden;

        static Received from(DocumentSnapshot doc) {
            Received r = new Received();
            r.id = doc.getId();
            r.gift = GiftCatalog.find(doc.getString("gift"));
            r.fromId = doc.getString("fromId");
            String name = doc.getString("fromName");
            r.fromName = name == null ? "" : name;
            String note = doc.getString("note");
            r.note = note == null ? "" : note;
            r.at = doc.getDate("createdAt", DocumentSnapshot.ServerTimestampBehavior.ESTIMATE);
            r.hidden = Boolean.TRUE.equals(doc.getBoolean("hidden"));
            return r;
        }
    }

    private Gifts() {
    }

    static DocumentReference privateRef(String uid) {
        return FirebaseFirestore.getInstance().collection(PRIVATE).document(uid);
    }

    private static int today() {
        Calendar day = Calendar.getInstance();
        return day.get(Calendar.YEAR) * 10000 + (day.get(Calendar.MONTH) + 1) * 100 + day.get(Calendar.DAY_OF_MONTH);
    }

    private static long number(@Nullable DocumentSnapshot doc, String field) {
        Object value = doc == null ? null : doc.get(field);
        return value instanceof Number ? ((Number) value).longValue() : 0;
    }

    /**
     * My coins, counting what today brings even before {@link #grantDaily} has written it.
     * The stored balance may be below zero for a moment (coins spent before the first grant
     * was written); the grant is added on top, so the sum is right.
     */
    static long balance(@Nullable DocumentSnapshot mine) {
        long stored = number(mine, "coins.balance");
        long day = number(mine, "coins.day");
        if (day == 0) return START + stored;
        if (day == today()) return stored;
        return Math.max(stored, Math.min(CAP, stored + DAILY));
    }

    /**
     * Writes today's coins once. The balance is written as a number, not as an increment, so
     * two phones doing this at the same time give the coins once. Only call it with a
     * snapshot from the server: an old cached one would undo what another phone spent.
     */
    static void grantDaily(String uid, DocumentSnapshot mine) {
        if (number(mine, "coins.day") == today()) return;
        Map<String, Object> coins = new HashMap<>();
        coins.put("balance", balance(mine));
        coins.put("day", today());
        Map<String, Object> data = new HashMap<>();
        data.put("coins", coins);
        privateRef(uid).set(data, SetOptions.merge());
    }

    /** The line for the chat list and notifications: "🎁 Gift: Rose". */
    public static String preview(Context context, GiftCatalog.Gift gift) {
        return context.getString(R.string.preview_gift, context.getString(gift.nameRes));
    }

    /** Sends the gift as a message, adds it to the receiver's profile and pays for it. */
    public static Task<Void> send(Context context, DocumentReference chatRef, String me, String myName,
                                  String otherUid, GiftCatalog.Gift gift, String note) {
        String text = note.length() > MAX_NOTE ? note.substring(0, MAX_NOTE) : note;
        Map<String, Object> fields = new HashMap<>();
        fields.put("type", "gift");
        fields.put("gift", gift.id);
        fields.put("text", text);
        return MessageSender.send(context, chatRef, me, otherUid, fields, preview(context, gift), null, null,
                true, (batch, messageRef) -> {
                    Map<String, Object> entry = new HashMap<>();
                    entry.put("gift", gift.id);
                    entry.put("fromId", me);
                    entry.put("fromName", myName.length() > MAX_NAME ? myName.substring(0, MAX_NAME) : myName);
                    entry.put("note", text);
                    entry.put("createdAt", FieldValue.serverTimestamp());
                    entry.put("hidden", false);
                    batch.set(received(otherUid).document(messageRef.getId()), entry);

                    Map<String, Object> coins = new HashMap<>();
                    coins.put("balance", FieldValue.increment(-gift.price));
                    Map<String, Object> data = new HashMap<>();
                    data.put("coins", coins);
                    data.putAll(Achievements.increments(AchievementCatalog.GIFTS_SENT));
                    batch.set(privateRef(me), data, SetOptions.merge());
                });
    }

    static CollectionReference received(String uid) {
        return FirebaseFirestore.getInstance().collection(BaseActivity.USERS).document(uid).collection(GIFTS);
    }

    /**
     * The gifts of a person. Anyone but the owner may only ask for the ones that aren't
     * hidden (the rules refuse the query otherwise). One equality filter, sorted on the
     * phone, so no index is needed.
     */
    public static Query query(String uid, boolean owner) {
        return owner ? received(uid) : received(uid).whereEqualTo("hidden", false);
    }

    /** Newest first. */
    public static List<Received> list(QuerySnapshot snapshot) {
        List<Received> gifts = new ArrayList<>();
        for (DocumentSnapshot doc : snapshot.getDocuments()) gifts.add(Received.from(doc));
        gifts.sort((a, b) -> Long.compare(b.at == null ? Long.MAX_VALUE : b.at.getTime(),
                a.at == null ? Long.MAX_VALUE : a.at.getTime()));
        return gifts;
    }

    static Task<Void> setHidden(String uid, String id, boolean hidden) {
        return received(uid).document(id).update("hidden", hidden);
    }

    static Task<Void> remove(String uid, String id) {
        return received(uid).document(id).delete();
    }
}
