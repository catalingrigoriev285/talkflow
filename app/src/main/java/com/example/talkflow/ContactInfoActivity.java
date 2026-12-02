package com.example.talkflow;

import android.content.Context;
import android.content.Intent;
import android.os.Bundle;
import android.text.TextUtils;
import android.view.View;
import android.widget.TextView;

import com.google.android.material.appbar.MaterialToolbar;
import com.google.firebase.auth.FirebaseUser;
import com.google.firebase.firestore.DocumentSnapshot;
import com.google.firebase.firestore.FirebaseFirestore;
import com.google.firebase.firestore.ListenerRegistration;

/** WhatsApp-style contact info: photo, name, last seen, about, email, phone and "Clear chat". */
public class ContactInfoActivity extends BaseActivity {

    static final String EXTRA_CHAT_ID = "chat_id";
    static final String EXTRA_NAME = "name";

    private String chatId;
    private String otherUid;
    private String name;
    private ListenerRegistration userListener;
    private DocumentSnapshot userDoc;
    private final android.os.Handler handler = new android.os.Handler(android.os.Looper.getMainLooper());
    private final Runnable statusRefresh = new Runnable() {
        @Override
        public void run() {
            ((TextView) findViewById(R.id.status)).setText(Presence.formatStatus(ContactInfoActivity.this, userDoc));
            handler.postDelayed(this, 30_000);
        }
    };

    static Intent intent(Context context, String chatId, String name) {
        return new Intent(context, ContactInfoActivity.class)
                .putExtra(EXTRA_CHAT_ID, chatId)
                .putExtra(EXTRA_NAME, name);
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        FirebaseUser user = requireUser();
        if (user == null) return;
        chatId = getIntent().getStringExtra(EXTRA_CHAT_ID);
        name = getIntent().getStringExtra(EXTRA_NAME);
        if (chatId == null) {
            finish();
            return;
        }
        otherUid = otherMember(chatId, user.getUid());
        if (name == null) name = getString(R.string.app_name);

        setContentView(R.layout.activity_contact_info);
        setupEdgeToEdge(findViewById(R.id.app_bar), findViewById(R.id.scroll), true);
        MaterialToolbar toolbar = findViewById(R.id.toolbar);
        toolbar.setNavigationOnClickListener(v -> finish());

        bind(null);
        findViewById(R.id.action_message).setOnClickListener(v -> finish());
        findViewById(R.id.action_call).setOnClickListener(v -> CallActivity.startOutgoing(this, chatId, name, false));
        findViewById(R.id.action_video_call).setOnClickListener(v -> CallActivity.startOutgoing(this, chatId, name, true));
        findViewById(R.id.row_clear_chat).setOnClickListener(v -> ChatActivity.confirmClearChat(this, chatId));
    }

    @Override
    protected void onStart() {
        super.onStart();
        if (otherUid == null) return;
        userListener = FirebaseFirestore.getInstance().collection(USERS).document(otherUid)
                .addSnapshotListener((doc, e) -> {
                    if (doc != null && doc.exists()) bind(doc);
                });
        handler.post(statusRefresh);
    }

    @Override
    protected void onStop() {
        handler.removeCallbacks(statusRefresh);
        if (userListener != null) userListener.remove();
        super.onStop();
    }

    private void bind(DocumentSnapshot doc) {
        userDoc = doc;
        if (doc != null && !TextUtils.isEmpty(doc.getString("name"))) name = doc.getString("name");
        if (doc != null) AvatarLoader.noteVersion(otherUid, doc.getLong("photoVersion"));
        AvatarLoader.bind(findViewById(R.id.avatar), otherUid, name);
        ((TextView) findViewById(R.id.name)).setText(name);
        ((TextView) findViewById(R.id.status)).setText(Presence.formatStatus(this, doc));

        String bio = doc == null ? null : doc.getString("bio");
        ((TextView) findViewById(R.id.about)).setText(
                TextUtils.isEmpty(bio) ? getString(R.string.default_about) : bio);
        setRow(R.id.username, Profiles.handle(doc));
        // Present only while the person shows them (Privacy settings).
        setRow(R.id.email, doc == null ? null : doc.getString("email"));
        setRow(R.id.phone, doc == null ? null : Phones.display(doc.getString("phone")));
    }

    private void setRow(int id, String value) {
        TextView row = findViewById(id);
        row.setVisibility(TextUtils.isEmpty(value) ? View.GONE : View.VISIBLE);
        row.setText(value);
    }
}
