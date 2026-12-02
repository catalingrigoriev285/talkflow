package com.example.talkflow;

import android.Manifest;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.res.ColorStateList;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;
import android.view.LayoutInflater;
import android.view.MenuItem;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;
import android.widget.TextView;
import android.widget.Toast;

import androidx.activity.OnBackPressedCallback;
import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.appcompat.widget.SearchView;
import androidx.core.content.ContextCompat;
import androidx.core.graphics.Insets;
import androidx.core.view.GravityCompat;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowInsetsCompat;
import androidx.core.widget.ImageViewCompat;
import androidx.drawerlayout.widget.DrawerLayout;
import androidx.recyclerview.widget.RecyclerView;

import com.google.android.material.appbar.MaterialToolbar;
import com.google.android.material.navigation.NavigationView;
import com.google.firebase.auth.FirebaseUser;
import com.google.firebase.firestore.DocumentSnapshot;
import com.google.firebase.firestore.FirebaseFirestore;
import com.google.firebase.firestore.ListenerRegistration;

import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.Map;

public class ChatListActivity extends BaseActivity {

    /** How long a "typing" mark stays valid after the other person's last keystroke. */
    static final long TYPING_FRESH_MS = 6_000;

    private final FirebaseFirestore db = FirebaseFirestore.getInstance();
    private final List<Chat> allChats = new ArrayList<>();
    private final List<Chat> chats = new ArrayList<>();
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Runnable typingRefresh = new Runnable() {
        @Override
        public void run() {
            // "typing…" expires without a new snapshot, so redraw while anyone has a mark.
            for (Chat chat : chats) {
                if (chat.otherTyping != null) {
                    adapter.notifyDataSetChanged();
                    break;
                }
            }
            handler.postDelayed(this, 3_000);
        }
    };

    private FirebaseUser user;
    private String myName;
    private String query = "";
    private DrawerLayout drawerLayout;
    private ChatAdapter adapter;
    private TextView emptyView;
    private ListenerRegistration chatsListener;
    private ListenerRegistration profileListener;
    private final ActivityResultLauncher<String> notificationPermission =
            registerForActivityResult(new ActivityResultContracts.RequestPermission(), granted -> { });

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        user = requireUser();
        if (user == null) return;
        myName = user.getDisplayName();

        setContentView(R.layout.activity_chat_list);
        setupEdgeToEdge(findViewById(R.id.app_bar), findViewById(R.id.content_root), true);

        drawerLayout = findViewById(R.id.drawer_layout);
        MaterialToolbar toolbar = findViewById(R.id.toolbar);
        toolbar.setNavigationOnClickListener(v -> drawerLayout.openDrawer(GravityCompat.START));
        setupSearch(toolbar.getMenu().findItem(R.id.action_search));

        setupDrawer();

        emptyView = findViewById(R.id.empty_view);
        adapter = new ChatAdapter(chats, user.getUid(), chat -> openChat(chat.id, chat.name));
        RecyclerView list = findViewById(R.id.chat_list);
        list.setAdapter(adapter);

        findViewById(R.id.new_message_fab).setOnClickListener(v ->
                startActivity(new Intent(this, ContactsActivity.class)));

        TalkflowMessagingService.registerDevice();
        maybeAskNotificationPermission();
    }

    private void setupSearch(MenuItem item) {
        SearchView searchView = (SearchView) item.getActionView();
        if (searchView == null) return;
        searchView.setQueryHint(getString(R.string.search_hint));
        searchView.setMaxWidth(Integer.MAX_VALUE);
        searchView.setOnQueryTextListener(new SearchView.OnQueryTextListener() {
            @Override
            public boolean onQueryTextSubmit(String text) {
                searchView.clearFocus();
                return true;
            }

            @Override
            public boolean onQueryTextChange(String text) {
                query = text == null ? "" : text.trim().toLowerCase(Locale.getDefault());
                applyFilter();
                return true;
            }
        });
    }

    /** Android 13+ needs permission to show notifications; ask once, after login. */
    private void maybeAskNotificationPermission() {
        if (Build.VERSION.SDK_INT < 33) return;
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS)
                == PackageManager.PERMISSION_GRANTED) return;
        if (NotificationSettingsActivity.permissionAlreadyAsked(this)) return;
        NotificationSettingsActivity.markPermissionAsked(this);
        notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS);
    }

    @Override
    protected void onStart() {
        super.onStart();
        if (user == null) return;
        MessageNotifier.chatListVisible = true;
        ensureProfile(user);
        listenToChats();
        listenToProfile();
        handler.postDelayed(typingRefresh, 3_000);
    }

    @Override
    protected void onStop() {
        MessageNotifier.chatListVisible = false;
        handler.removeCallbacks(typingRefresh);
        if (chatsListener != null) chatsListener.remove();
        if (profileListener != null) profileListener.remove();
        super.onStop();
    }

    /**
     * Live chat list: Firestore pushes every change to chats this user is a member of.
     * Sorted on the device so no composite index is needed.
     */
    private void listenToChats() {
        String uid = user.getUid();
        chatsListener = db.collection(CHATS)
                .whereArrayContains("members", uid)
                .addSnapshotListener((snapshot, e) -> {
                    if (e != null) {
                        Toast.makeText(this, authErrorMessage(this, e), Toast.LENGTH_LONG).show();
                        return;
                    }
                    if (snapshot == null) return;
                    allChats.clear();
                    for (DocumentSnapshot doc : snapshot.getDocuments()) {
                        Chat chat = Chat.from(doc, uid);
                        if (chat.saved) {
                            chat.name = getString(R.string.saved_messages);
                        } else if (chat.name.isEmpty()) {
                            chat.name = getString(R.string.unknown_user);
                        }
                        allChats.add(chat);
                    }
                    allChats.sort((a, b) -> Long.compare(b.sortKey(), a.sortKey()));
                    applyFilter(); // delivered receipts come from MessageNotifier's app-wide watcher
                });
    }

    private void applyFilter() {
        chats.clear();
        for (Chat chat : allChats) {
            if (query.isEmpty()
                    || chat.name.toLowerCase(Locale.getDefault()).contains(query)
                    || (chat.lastMessage != null
                    && chat.lastMessage.toLowerCase(Locale.getDefault()).contains(query))) {
                chats.add(chat);
            }
        }
        adapter.notifyDataSetChanged();
        boolean empty = chats.isEmpty();
        emptyView.setText(query.isEmpty() ? R.string.no_chats : R.string.no_search_results);
        emptyView.setVisibility(empty ? View.VISIBLE : View.GONE);
    }

    private void listenToProfile() {
        profileListener = db.collection(USERS).document(user.getUid())
                .addSnapshotListener((doc, e) -> {
                    if (doc != null && doc.exists() && !TextUtils.isEmpty(doc.getString("name"))) {
                        myName = doc.getString("name");
                        AvatarLoader.noteVersion(user.getUid(), doc.getLong("photoVersion"));
                        bindDrawerHeader();
                    }
                });
    }

    private void setupDrawer() {
        NavigationView navView = findViewById(R.id.nav_view);
        navView.setNavigationItemSelectedListener(item -> {
            drawerLayout.closeDrawer(GravityCompat.START);
            int id = item.getItemId();
            if (id == R.id.nav_settings) {
                startActivity(new Intent(this, SettingsActivity.class));
            } else if (id == R.id.nav_contacts) {
                startActivity(new Intent(this, ContactsActivity.class));
            } else if (id == R.id.nav_saved) {
                openSavedMessages();
            } else if (id == R.id.nav_calls) {
                startActivity(new Intent(this, CallsActivity.class));
            } else if (id == R.id.nav_nearby) {
                startActivity(new Intent(this, NearbyActivity.class));
            } else if (id == R.id.nav_invite) {
                inviteFriends();
            }
            return false;
        });

        View header = navView.getHeaderView(0);
        bindDrawerHeader();
        header.findViewById(R.id.night_mode_toggle).setOnClickListener(v ->
                SettingsActivity.setNightMode(this, !isNightMode()));
        header.setOnClickListener(v -> {
            drawerLayout.closeDrawer(GravityCompat.START);
            startActivity(new Intent(this, SettingsActivity.class));
        });
        // Keep the header content below the status bar while its color extends behind it.
        final int headerTop = header.getPaddingTop();
        ViewCompat.setOnApplyWindowInsetsListener(header, (v, insets) -> {
            Insets bars = insets.getInsets(WindowInsetsCompat.Type.systemBars());
            v.setPadding(v.getPaddingLeft(), headerTop + bars.top, v.getPaddingRight(), v.getPaddingBottom());
            return insets;
        });

        OnBackPressedCallback closeDrawer = new OnBackPressedCallback(false) {
            @Override
            public void handleOnBackPressed() {
                drawerLayout.closeDrawer(GravityCompat.START);
            }
        };
        getOnBackPressedDispatcher().addCallback(this, closeDrawer);
        drawerLayout.addDrawerListener(new DrawerLayout.SimpleDrawerListener() {
            @Override
            public void onDrawerOpened(@NonNull View drawerView) {
                closeDrawer.setEnabled(true);
            }

            @Override
            public void onDrawerClosed(@NonNull View drawerView) {
                closeDrawer.setEnabled(false);
            }
        });
    }

    private void bindDrawerHeader() {
        View header = ((NavigationView) findViewById(R.id.nav_view)).getHeaderView(0);
        String name = TextUtils.isEmpty(myName) ? user.getEmail() : myName;
        AvatarLoader.bind(header.findViewById(R.id.header_avatar), user.getUid(), name);
        ((TextView) header.findViewById(R.id.header_name)).setText(name);
        ((TextView) header.findViewById(R.id.header_email)).setText(user.getEmail());
    }

    static final class Chat {
        String id;
        String otherUid;
        String name;
        /** My Saved Messages chat. */
        boolean saved;
        String lastMessage;
        Date lastAt;
        @Nullable
        Date otherTyping;
        long unread;
        boolean fromMe;
        boolean readByOther;
        boolean deliveredToOther;

        /** Builds a row from a chats/{id} document as seen by {@code myUid}. */
        @SuppressWarnings("unchecked")
        static Chat from(DocumentSnapshot doc, String myUid) {
            Chat c = new Chat();
            c.id = doc.getId();
            c.otherUid = otherMember(c.id, myUid);
            Map<String, Object> names = (Map<String, Object>) doc.get("names");
            Object name = names == null ? null : names.get(c.otherUid);
            c.saved = c.otherUid.equals(myUid);
            c.name = name == null ? "" : name.toString();
            c.lastMessage = doc.getString("lastMessage");
            c.lastAt = doc.getDate("lastMessageAt", DocumentSnapshot.ServerTimestampBehavior.ESTIMATE);
            c.fromMe = myUid.equals(doc.getString("lastSenderId"));
            Map<String, Object> unread = (Map<String, Object>) doc.get("unread");
            c.unread = count(unread, myUid);
            c.readByOther = count(unread, c.otherUid) == 0;
            Date delivered = doc.getDate("delivered." + c.otherUid,
                    DocumentSnapshot.ServerTimestampBehavior.ESTIMATE);
            c.deliveredToOther = delivered != null && c.lastAt != null && !delivered.before(c.lastAt);
            c.otherTyping = doc.getDate("typing." + c.otherUid,
                    DocumentSnapshot.ServerTimestampBehavior.ESTIMATE);
            return c;
        }

        boolean isTyping() {
            return otherTyping != null
                    && Math.abs(System.currentTimeMillis() - otherTyping.getTime()) < TYPING_FRESH_MS;
        }

        private static long count(Map<String, Object> unread, String uid) {
            Object v = unread == null ? null : unread.get(uid);
            return v instanceof Number ? ((Number) v).longValue() : 0;
        }

        long sortKey() {
            return lastAt == null ? Long.MAX_VALUE : lastAt.getTime(); // brand-new chats on top
        }
    }

    interface OnChatClickListener {
        void onChatClick(Chat chat);
    }

    private static final class ChatAdapter extends RecyclerView.Adapter<ChatAdapter.Holder> {
        private final List<Chat> chats;
        private final String myUid;
        private final OnChatClickListener listener;

        ChatAdapter(List<Chat> chats, String myUid, OnChatClickListener listener) {
            this.chats = chats;
            this.myUid = myUid;
            this.listener = listener;
        }

        @NonNull
        @Override
        public Holder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
            View view = LayoutInflater.from(parent.getContext()).inflate(R.layout.item_chat, parent, false);
            return new Holder(view);
        }

        @Override
        public void onBindViewHolder(@NonNull Holder h, int position) {
            Chat chat = chats.get(position);
            Context context = h.itemView.getContext();
            if (chat.saved) {
                AvatarLoader.bindSaved(h.avatar);
            } else {
                AvatarLoader.bind(h.avatar, chat.otherUid, chat.name);
            }
            h.name.setText(chat.name);
            h.time.setText(formatChatTime(context, chat.lastAt));
            h.onlineDot.setVisibility(View.GONE);

            if (!chat.saved && chat.isTyping()) {
                h.message.setText(R.string.status_typing);
                h.message.setTextColor(ContextCompat.getColor(context, R.color.tf_primary));
                h.readStatus.setVisibility(View.GONE);
            } else {
                h.message.setText(chat.lastMessage == null ? "" : chat.lastMessage);
                h.message.setTextColor(ContextCompat.getColor(context, R.color.tf_text_secondary));
                h.readStatus.setVisibility(chat.fromMe && !chat.saved && chat.lastMessage != null
                        ? View.VISIBLE : View.GONE);
                boolean doubleTick = chat.readByOther || chat.deliveredToOther;
                h.readStatus.setImageResource(doubleTick ? R.drawable.ic_done_all : R.drawable.ic_check);
                ImageViewCompat.setImageTintList(h.readStatus, ColorStateList.valueOf(ContextCompat.getColor(
                        context, chat.readByOther ? R.color.tf_read_check : R.color.tf_text_secondary)));
            }
            // WhatsApp highlights the time of chats with unread messages in the accent color.
            h.time.setTextColor(ContextCompat.getColor(
                    context, chat.unread > 0 ? R.color.tf_primary : R.color.tf_text_secondary));
            if (chat.unread > 0) {
                h.badge.setVisibility(View.VISIBLE);
                h.badge.setText(String.valueOf(chat.unread));
                h.badge.setBackgroundTintList(ColorStateList.valueOf(
                        ContextCompat.getColor(context, R.color.tf_badge)));
            } else {
                h.badge.setVisibility(View.GONE);
            }
            h.itemView.setOnClickListener(v -> listener.onChatClick(chat));
        }

        @Override
        public int getItemCount() {
            return chats.size();
        }

        static final class Holder extends RecyclerView.ViewHolder {
            final TextView avatar, name, message, time, badge;
            final View onlineDot;
            final ImageView readStatus;

            Holder(View v) {
                super(v);
                avatar = v.findViewById(R.id.avatar);
                name = v.findViewById(R.id.name);
                message = v.findViewById(R.id.message);
                time = v.findViewById(R.id.time);
                badge = v.findViewById(R.id.unread_badge);
                onlineDot = v.findViewById(R.id.online_dot);
                readStatus = v.findViewById(R.id.read_status);
            }
        }
    }
}
