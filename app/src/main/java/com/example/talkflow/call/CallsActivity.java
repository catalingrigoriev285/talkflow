package com.example.talkflow.call;

import android.content.res.ColorStateList;
import android.os.Bundle;
import android.text.format.DateUtils;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageButton;
import android.widget.ImageView;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.appcompat.app.AlertDialog;
import androidx.core.content.ContextCompat;
import androidx.core.widget.ImageViewCompat;
import androidx.recyclerview.widget.RecyclerView;

import com.example.talkflow.BaseActivity;
import com.example.talkflow.R;
import com.example.talkflow.media.AvatarLoader;

import com.google.android.material.appbar.MaterialToolbar;
import com.google.android.material.chip.ChipGroup;
import com.google.firebase.auth.FirebaseUser;
import com.google.firebase.firestore.DocumentSnapshot;
import com.google.firebase.firestore.FieldValue;
import com.google.firebase.firestore.FirebaseFirestore;
import com.google.firebase.firestore.ListenerRegistration;
import com.google.firebase.firestore.WriteBatch;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.Date;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;

/**
 * Call history, like Telegram's "Calls": the {@code type: "call"} entries of all my chats,
 * newest first. Runs of calls with the same person, direction and outcome on the same day
 * are grouped into one row ("Alice (3)"). The button on the right calls back.
 */
public class CallsActivity extends BaseActivity {

    private final FirebaseFirestore db = FirebaseFirestore.getInstance();
    private FirebaseUser user;
    @Nullable
    private ListenerRegistration chatsListener;
    /** One listener per chat for its call entries. */
    private final Map<String, ListenerRegistration> callListeners = new HashMap<>();
    private final Map<String, List<Entry>> entriesByChat = new HashMap<>();
    private final Map<String, String> names = new HashMap<>();
    private final Map<String, Date> clearedAt = new HashMap<>();
    private final List<List<Entry>> rows = new ArrayList<>();
    private boolean missedOnly;
    private Adapter adapter;
    private TextView empty;

    static final class Entry {
        String chatId;
        String id;
        String otherUid;
        boolean outgoing;
        boolean video;
        boolean missed;
        boolean answered;
        long durationMs;
        Date at;
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        user = requireUser();
        if (user == null) return;
        setContentView(R.layout.activity_calls);
        RecyclerView list = findViewById(R.id.calls);
        setupEdgeToEdge(findViewById(R.id.app_bar), list, true);

        MaterialToolbar toolbar = findViewById(R.id.toolbar);
        toolbar.setNavigationOnClickListener(v -> finish());
        empty = findViewById(R.id.empty);
        ChipGroup filter = findViewById(R.id.filter);
        filter.setOnCheckedStateChangeListener((group, checked) -> {
            missedOnly = checked.contains(R.id.filter_missed);
            rebuild();
        });

        adapter = new Adapter();
        list.setAdapter(adapter);
    }

    @Override
    protected void onStart() {
        super.onStart();
        if (user == null) return;
        String me = user.getUid();
        chatsListener = db.collection(CHATS).whereArrayContains("members", me)
                .addSnapshotListener((snapshot, e) -> {
                    if (snapshot == null) {
                        if (e != null) Toast.makeText(this, authErrorMessage(this, e), Toast.LENGTH_LONG).show();
                        return;
                    }
                    List<String> present = new ArrayList<>();
                    for (DocumentSnapshot chat : snapshot.getDocuments()) {
                        String chatId = chat.getId();
                        if (isSavedChat(chatId, me)) continue;
                        present.add(chatId);
                        String other = otherMember(chatId, me);
                        Object name = chat.get("names." + other);
                        names.put(chatId, name == null ? getString(R.string.unknown_user) : name.toString());
                        clearedAt.put(chatId, chat.getDate("clearedAt." + me,
                                DocumentSnapshot.ServerTimestampBehavior.ESTIMATE));
                        if (!callListeners.containsKey(chatId)) listenForCalls(chatId, other);
                    }
                    Iterator<Map.Entry<String, ListenerRegistration>> it = callListeners.entrySet().iterator();
                    while (it.hasNext()) {
                        Map.Entry<String, ListenerRegistration> listener = it.next();
                        if (present.contains(listener.getKey())) continue;
                        listener.getValue().remove();
                        entriesByChat.remove(listener.getKey());
                        it.remove();
                    }
                    rebuild();
                });
    }

    @Override
    protected void onStop() {
        if (chatsListener != null) chatsListener.remove();
        chatsListener = null;
        for (ListenerRegistration listener : callListeners.values()) listener.remove();
        callListeners.clear();
        super.onStop();
    }

    /** Equality on one field only: served by Firestore's automatic index, sorted here. */
    @SuppressWarnings("unchecked")
    private void listenForCalls(String chatId, String otherUid) {
        String me = user.getUid();
        callListeners.put(chatId, db.collection(CHATS).document(chatId).collection("messages")
                .whereEqualTo("type", "call")
                .addSnapshotListener((snapshot, e) -> {
                    if (snapshot == null) return;
                    List<Entry> entries = new ArrayList<>();
                    for (DocumentSnapshot doc : snapshot.getDocuments()) {
                        if (Boolean.TRUE.equals(doc.getBoolean("deleted"))) continue;
                        List<String> deletedFor = (List<String>) doc.get("deletedFor");
                        if (deletedFor != null && deletedFor.contains(me)) continue;
                        Date at = doc.getDate("createdAt", DocumentSnapshot.ServerTimestampBehavior.ESTIMATE);
                        if (at == null) continue;
                        Entry entry = new Entry();
                        entry.chatId = chatId;
                        entry.id = doc.getId();
                        entry.otherUid = otherUid;
                        entry.outgoing = me.equals(doc.getString("senderId"));
                        entry.video = Boolean.TRUE.equals(doc.getBoolean("video"));
                        String status = doc.getString("callStatus");
                        entry.missed = CallManager.missedByMe(entry.outgoing, status);
                        entry.answered = CallManager.LOG_ANSWERED.equals(status);
                        Long duration = doc.getLong("durationMs");
                        entry.durationMs = duration == null ? 0 : duration;
                        entry.at = at;
                        entries.add(entry);
                    }
                    entriesByChat.put(chatId, entries);
                    rebuild();
                }));
    }

    private void rebuild() {
        List<Entry> all = new ArrayList<>();
        for (Map.Entry<String, List<Entry>> chat : entriesByChat.entrySet()) {
            Date cleared = clearedAt.get(chat.getKey());
            for (Entry entry : chat.getValue()) {
                if (cleared != null && !entry.at.after(cleared)) continue;
                if (missedOnly && !entry.missed) continue;
                all.add(entry);
            }
        }
        all.sort((a, b) -> b.at.compareTo(a.at));
        rows.clear();
        List<Entry> group = null;
        for (Entry entry : all) {
            if (group != null && sameGroup(group.get(0), entry)) {
                group.add(entry);
            } else {
                group = new ArrayList<>();
                group.add(entry);
                rows.add(group);
            }
        }
        adapter.notifyDataSetChanged();
        empty.setText(missedOnly ? R.string.calls_empty_missed : R.string.calls_empty);
        // Only once every chat has answered, so it doesn't flash while loading.
        boolean loaded = chatsListener != null && entriesByChat.keySet().containsAll(callListeners.keySet());
        empty.setVisibility(rows.isEmpty() && loaded ? View.VISIBLE : View.GONE);
    }

    private static boolean sameGroup(Entry a, Entry b) {
        return a.chatId.equals(b.chatId) && a.outgoing == b.outgoing && a.missed == b.missed
                && sameDay(a.at, b.at);
    }

    private static boolean sameDay(Date a, Date b) {
        Calendar ca = Calendar.getInstance();
        ca.setTime(a);
        Calendar cb = Calendar.getInstance();
        cb.setTime(b);
        return ca.get(Calendar.YEAR) == cb.get(Calendar.YEAR)
                && ca.get(Calendar.DAY_OF_YEAR) == cb.get(Calendar.DAY_OF_YEAR);
    }

    /** "12:08" today, "Yesterday, 12:08", "2 Dec, 12:08" this year, "2 Dec 2025" before. */
    private String formatTime(Date date) {
        long millis = date.getTime();
        String time = new SimpleDateFormat("HH:mm", appLocale(this)).format(date);
        if (DateUtils.isToday(millis)) return time;
        if (isYesterday(millis)) return getString(R.string.calls_yesterday_at, time);
        Calendar then = Calendar.getInstance();
        then.setTime(date);
        boolean thisYear = then.get(Calendar.YEAR) == Calendar.getInstance().get(Calendar.YEAR);
        return new SimpleDateFormat(thisYear ? "d MMM, HH:mm" : "d MMM yyyy", appLocale(this)).format(date);
    }

    private String nameOf(Entry entry) {
        String name = names.get(entry.chatId);
        return name == null ? getString(R.string.unknown_user) : name;
    }

    private void confirmDelete(List<Entry> group) {
        new AlertDialog.Builder(this)
                .setMessage(getResources().getQuantityString(R.plurals.calls_delete, group.size(), group.size()))
                .setNegativeButton(R.string.cancel, null)
                .setPositiveButton(R.string.action_delete, (d, w) -> {
                    WriteBatch batch = db.batch();
                    for (Entry entry : group) {
                        batch.update(db.collection(CHATS).document(entry.chatId).collection("messages")
                                .document(entry.id), "deletedFor", FieldValue.arrayUnion(user.getUid()));
                    }
                    batch.commit().addOnFailureListener(e ->
                            Toast.makeText(this, authErrorMessage(this, e), Toast.LENGTH_LONG).show());
                })
                .show();
    }

    private final class Adapter extends RecyclerView.Adapter<Adapter.Holder> {

        @NonNull
        @Override
        public Holder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
            return new Holder(LayoutInflater.from(parent.getContext()).inflate(R.layout.item_call, parent, false));
        }

        @Override
        public void onBindViewHolder(@NonNull Holder h, int position) {
            List<Entry> group = rows.get(position);
            Entry first = group.get(0);
            String name = nameOf(first);
            AvatarLoader.bind(h.avatar, first.otherUid, name);
            h.name.setText(group.size() > 1 ? getString(R.string.calls_grouped, name, group.size()) : name);
            h.name.setTextColor(ContextCompat.getColor(CallsActivity.this,
                    first.missed ? R.color.tf_danger : R.color.tf_text_primary));

            h.direction.setImageResource(first.outgoing ? R.drawable.ic_call_made
                    : first.missed ? R.drawable.ic_call_missed : R.drawable.ic_call_received);
            int tint = first.missed ? R.color.tf_danger : first.answered ? R.color.tf_call_accept : R.color.tf_text_secondary;
            ImageViewCompat.setImageTintList(h.direction,
                    ColorStateList.valueOf(ContextCompat.getColor(CallsActivity.this, tint)));
            String detail = formatTime(first.at);
            if (first.answered && group.size() == 1) {
                detail = getString(R.string.calls_with_duration, detail, CallActivity.formatElapsed(first.durationMs));
            }
            h.detail.setText(detail);

            h.callBack.setImageResource(first.video ? R.drawable.ic_videocam : R.drawable.ic_call);
            h.callBack.setContentDescription(getString(first.video ? R.string.action_video_call : R.string.action_voice_call));
            h.callBack.setOnClickListener(v ->
                    CallActivity.startOutgoing(CallsActivity.this, first.chatId, name, first.video));
            h.itemView.setOnClickListener(v -> openChat(first.chatId, name));
            h.itemView.setOnLongClickListener(v -> {
                confirmDelete(group);
                return true;
            });
        }

        @Override
        public int getItemCount() {
            return rows.size();
        }

        final class Holder extends RecyclerView.ViewHolder {
            final TextView avatar;
            final TextView name;
            final ImageView direction;
            final TextView detail;
            final ImageButton callBack;

            Holder(View v) {
                super(v);
                avatar = v.findViewById(R.id.avatar);
                name = v.findViewById(R.id.name);
                direction = v.findViewById(R.id.direction);
                detail = v.findViewById(R.id.detail);
                callBack = v.findViewById(R.id.call_back);
            }
        }
    }
}
