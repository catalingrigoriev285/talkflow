package com.example.talkflow.chat;

import android.Manifest;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.res.ColorStateList;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.SpannableStringBuilder;
import android.text.Spanned;
import android.text.TextUtils;
import android.text.style.ForegroundColorSpan;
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
import androidx.swiperefreshlayout.widget.SwipeRefreshLayout;

import com.example.talkflow.BaseActivity;
import com.example.talkflow.R;
import com.example.talkflow.call.CallsActivity;
import com.example.talkflow.constellation.Constellation;
import com.example.talkflow.constellation.ConstellationActivity;
import com.example.talkflow.feed.Feed;
import com.example.talkflow.feed.FeedActivity;
import com.example.talkflow.media.AvatarLoader;
import com.example.talkflow.nearby.NearbyActivity;
import com.example.talkflow.notifications.MessageNotifier;
import com.example.talkflow.notifications.TalkflowMessagingService;
import com.example.talkflow.profile.ContactsActivity;
import com.example.talkflow.profile.Profiles;
import com.example.talkflow.settings.NotificationSettingsActivity;
import com.example.talkflow.settings.PrivacySettingsActivity;
import com.example.talkflow.settings.SettingsActivity;
import com.example.talkflow.stories.Stories;
import com.example.talkflow.stories.StoryComposeActivity;
import com.example.talkflow.stories.StoryViewerActivity;

import com.google.android.material.appbar.MaterialToolbar;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.google.android.material.navigation.NavigationView;
import com.google.firebase.auth.FirebaseUser;
import com.google.firebase.firestore.DocumentSnapshot;
import com.google.firebase.firestore.FirebaseFirestore;
import com.google.android.gms.tasks.Tasks;
import com.google.firebase.firestore.ListenerRegistration;
import com.google.firebase.firestore.MetadataChanges;
import com.google.firebase.firestore.Source;

import java.util.ArrayList;
import java.util.Date;
import java.util.HashMap;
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
    private MaterialToolbar toolbar;
    /** Showing the archived chats instead of the main list. */
    private boolean showArchived;
    private OnBackPressedCallback leaveArchived;
    private final Runnable flagsChanged = this::sortAndFilter;
    private ListenerRegistration chatsListener;
    private ListenerRegistration profileListener;
    private ListenerRegistration storiesListener;
    /** The people in the stories row (after "My story"), in the order shown. */
    private final List<Ring> rings = new ArrayList<>();
    private List<Stories.Item> myStories = new ArrayList<>();
    /** My stories and my chats both came from the server, so their markers can be compared. */
    private boolean myStoriesSynced;
    private boolean chatsSynced;
    private ListenerRegistration feedListener;
    /** When my newest feed item was made (millis, 0 for none), once the server confirmed it. */
    private long myFeedNewest;
    private boolean myFeedSynced;
    /** Someone I chat with has activity I haven't looked at: a dot on the menu. */
    private boolean feedNew;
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
        toolbar = findViewById(R.id.toolbar);
        toolbar.setNavigationOnClickListener(v -> {
            if (showArchived) setArchivedMode(false);
            else drawerLayout.openDrawer(GravityCompat.START);
        });
        setupSearch(toolbar.getMenu().findItem(R.id.action_search));

        setupDrawer();

        emptyView = findViewById(R.id.empty_view);
        adapter = new ChatAdapter(chats, new ChatListener() {
            @Override
            public void onChatClick(Chat chat) {
                openChat(chat.id, chat.name);
            }

            @Override
            public void onChatLongClick(Chat chat) {
                showChatMenu(chat);
            }

            @Override
            public void onArchivedClick() {
                setArchivedMode(true);
            }

            @Override
            public void onMyStoryClick() {
                if (Stories.until(myStories) == 0) {
                    StoryComposeActivity.showNewSheet(ChatListActivity.this, null, null);
                } else {
                    openStories(-1);
                }
            }

            @Override
            public void onStoryClick(int position) {
                openStories(position);
            }
        }, rings);
        leaveArchived = new OnBackPressedCallback(false) {
            @Override
            public void handleOnBackPressed() {
                setArchivedMode(false);
            }
        };
        getOnBackPressedDispatcher().addCallback(this, leaveArchived);
        RecyclerView list = findViewById(R.id.chat_list);
        list.setAdapter(adapter);
        SwipeRefreshLayout refresh = findViewById(R.id.chat_refresh);
        refresh.setColorSchemeResources(R.color.tf_primary);
        refresh.setProgressBackgroundColorSchemeResource(R.color.tf_toolbar);
        refresh.setOnRefreshListener(() -> refresh(refresh));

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
        ChatFlags.addObserver(flagsChanged);
        listenToChats();
        listenToProfile();
        listenToMyStories();
        listenToMyFeed();
        handler.postDelayed(typingRefresh, 3_000);
    }

    @Override
    protected void onStop() {
        MessageNotifier.chatListVisible = false;
        handler.removeCallbacks(typingRefresh);
        ChatFlags.removeObserver(flagsChanged);
        if (chatsListener != null) chatsListener.remove();
        if (profileListener != null) profileListener.remove();
        if (storiesListener != null) storiesListener.remove();
        if (feedListener != null) feedListener.remove();
        myStoriesSynced = false;
        myFeedSynced = false;
        chatsSynced = false;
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
                // With metadata changes: "now confirmed by the server" arrives even when
                // nothing else changed, which the story markers wait for.
                .addSnapshotListener(MetadataChanges.INCLUDE, (snapshot, e) -> {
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
                    chatsSynced = !snapshot.getMetadata().isFromCache();
                    syncStoryMarkers();
                    syncFeedMarkers();
                    publishConnections();
                    sortAndFilter(); // delivered receipts come from MessageNotifier's app-wide watcher
                });
    }

    /**
     * Keeps the list of people I chat with up to date for my friends' constellations, if I
     * share it (see {@link Constellation}). Only from server data, and it writes only when
     * the list changed.
     */
    private void publishConnections() {
        if (!chatsSynced) return;
        List<String> uids = new ArrayList<>();
        for (Chat chat : allChats) {
            if (!chat.saved) uids.add(chat.otherUid);
        }
        Constellation.publish(this, user.getUid(), uids);
    }

    /**
     * My own stories: shown as "My story", and the source of the housekeeping a server would
     * do (see {@link Stories}): expired ones are deleted and my chats' markers are updated.
     */
    private void listenToMyStories() {
        String uid = user.getUid();
        storiesListener = Stories.itemsRef(uid).addSnapshotListener(MetadataChanges.INCLUDE, (snapshot, e) -> {
            if (snapshot == null) return;
            myStories = Stories.itemsFrom(snapshot.getDocuments());
            myStoriesSynced = !snapshot.getMetadata().isFromCache();
            Stories.deleteExpired(uid, myStories);
            syncStoryMarkers();
            applyFilter();
        });
    }

    /**
     * Tells the people I chat with until when I have a story. Waits for server data on both
     * sides: a stale cache would remove the markers and put them back a moment later.
     */
    private void syncStoryMarkers() {
        if (!myStoriesSynced || !chatsSynced) return;
        Map<String, Long> markers = new HashMap<>();
        for (Chat chat : allChats) {
            if (!chat.saved) markers.put(chat.id, chat.myStory);
        }
        Stories.syncMarkers(user.getUid(), markers, Stories.until(myStories));
    }

    /**
     * The newest item of my activity feed: the source of the {@code feed.{me}} marker of my
     * chats (see {@link Feed}), and the moment to delete my events that ran out.
     */
    private void listenToMyFeed() {
        String uid = user.getUid();
        feedListener = Feed.newest(uid, 1).addSnapshotListener(MetadataChanges.INCLUDE, (snapshot, e) -> {
            if (snapshot == null) return;
            DocumentSnapshot newest = snapshot.isEmpty() ? null : snapshot.getDocuments().get(0);
            // No estimate: the marker must be the server's time, so a pending write waits.
            long at = newest == null ? 0 : Feed.millis(newest.get("createdAt"));
            myFeedSynced = !snapshot.getMetadata().isFromCache() && !snapshot.getMetadata().hasPendingWrites()
                    && (newest == null || at > 0);
            if (!myFeedSynced) return;
            myFeedNewest = at;
            Feed.deleteExpired(this, uid, newest == null ? null : newest.getId());
            syncFeedMarkers();
        });
    }

    /** Like {@link #syncStoryMarkers}, for the activity feed. */
    private void syncFeedMarkers() {
        if (!myFeedSynced || !chatsSynced) return;
        Map<String, Long> markers = new HashMap<>();
        for (Chat chat : allChats) {
            if (!chat.saved) markers.put(chat.id, chat.myFeed);
        }
        Feed.syncMarkers(user.getUid(), markers, myFeedNewest);
    }

    /** Opens the viewer on my own stories ({@code position} -1) or on someone in the row. */
    private void openStories(int position) {
        ArrayList<String> uids = new ArrayList<>();
        ArrayList<String> names = new ArrayList<>();
        if (position < 0) {
            uids.add(user.getUid());
            names.add(myDisplayName());
        } else {
            for (Ring ring : rings) {
                uids.add(ring.uid);
                names.add(ring.name);
            }
        }
        StoryViewerActivity.open(this, uids, names, Math.max(0, position), null);
    }

    private String myDisplayName() {
        if (!TextUtils.isEmpty(myName)) return myName;
        return user.getEmail() == null ? getString(R.string.app_name) : user.getEmail();
    }

    /**
     * Pull to refresh: asks the server for my chats and stories instead of waiting for the
     * live listeners (which can lag after the phone was offline or asleep). What comes back
     * goes through the same listeners, so the list, the stories row and the markers follow.
     */
    private void refresh(SwipeRefreshLayout indicator) {
        String uid = user.getUid();
        Tasks.whenAllComplete(
                db.collection(CHATS).whereArrayContains("members", uid).get(Source.SERVER),
                Stories.itemsRef(uid).get(Source.SERVER)
        ).addOnCompleteListener(this, done -> {
            indicator.setRefreshing(false);
            boolean failed = false;
            for (com.google.android.gms.tasks.Task<?> task : done.getResult()) {
                if (!task.isSuccessful()) failed = true;
            }
            if (failed) Toast.makeText(this, R.string.error_network, Toast.LENGTH_SHORT).show();
        });
    }

    /** Pinned chats first (the latest pin on top), then by the last message. */
    private void sortAndFilter() {
        allChats.sort((a, b) -> {
            long pinA = ChatFlags.pinnedAt(this, a.id);
            long pinB = ChatFlags.pinnedAt(this, b.id);
            if (pinA != pinB) return Long.compare(pinB, pinA);
            return Long.compare(b.sortKey(), a.sortKey());
        });
        applyFilter();
    }

    /**
     * The main list hides archived chats behind an "Archived" row; the archived mode shows
     * only those. A search looks through both.
     */
    private void applyFilter() {
        boolean searching = !query.isEmpty();
        int archivedCount = 0;
        long now = System.currentTimeMillis();
        long feedSeen = Feed.seenAt(this);
        feedNew = false;
        chats.clear();
        rings.clear();
        for (Chat chat : allChats) {
            boolean archived = ChatFlags.isArchived(this, chat.id);
            if (archived) archivedCount++;
            if (!archived && !chat.saved && chat.otherFeed > feedSeen) feedNew = true;
            if (!archived && !chat.saved && chat.otherStory > now) {
                rings.add(new Ring(chat.otherUid, chat.name, chat.otherStory,
                        Stories.isUnseen(this, chat.otherUid, chat.otherStory)));
            }
            if (searching) {
                if (chat.name.toLowerCase(Locale.getDefault()).contains(query)
                        || (chat.lastMessage != null
                        && chat.lastMessage.toLowerCase(Locale.getDefault()).contains(query))) {
                    chats.add(chat);
                }
            } else if (archived == showArchived) {
                chats.add(chat);
            }
        }
        if (showArchived && archivedCount == 0) {
            setArchivedMode(false); // the last one was unarchived
            return;
        }
        updateFeedDot();
        // Stories not seen yet come first, then the newest.
        rings.sort((a, b) -> a.unseen != b.unseen ? (a.unseen ? -1 : 1) : Long.compare(b.until, a.until));
        int archivedRow = searching || showArchived ? 0 : archivedCount;
        adapter.setArchivedCount(archivedRow);
        adapter.setStories(!searching && !showArchived, user.getUid(), myDisplayName(),
                Stories.until(myStories) > 0);
        adapter.notifyDataSetChanged();
        emptyView.setText(searching ? R.string.no_search_results : R.string.no_chats);
        emptyView.setVisibility(chats.isEmpty() && archivedRow == 0 ? View.VISIBLE : View.GONE);
    }

    /** The dot for new activity: on the drawer's "Activity" item and on the menu icon. */
    private void updateFeedDot() {
        NavigationView navView = findViewById(R.id.nav_view);
        View dot = navView.getMenu().findItem(R.id.nav_feed).getActionView();
        if (dot != null) dot.setVisibility(feedNew ? View.VISIBLE : View.INVISIBLE);
        if (showArchived) return; // the icon is the back arrow
        toolbar.setNavigationIcon(feedNew ? R.drawable.ic_menu_dot : R.drawable.ic_menu);
        toolbar.setNavigationContentDescription(feedNew ? R.string.feed_menu_new : R.string.open_menu);
    }

    private void setArchivedMode(boolean on) {
        showArchived = on;
        leaveArchived.setEnabled(on);
        toolbar.setTitle(on ? R.string.archived_chats : R.string.app_name);
        if (on) {
            toolbar.setNavigationIcon(R.drawable.ic_arrow_back);
            toolbar.setNavigationContentDescription(R.string.back);
        }
        findViewById(R.id.new_message_fab).setVisibility(on ? View.GONE : View.VISIBLE);
        drawerLayout.setDrawerLockMode(on ? DrawerLayout.LOCK_MODE_LOCKED_CLOSED : DrawerLayout.LOCK_MODE_UNLOCKED);
        applyFilter();
    }

    /** Long-press on a chat: pin, mute, archive. Saved Messages can only be pinned. */
    private void showChatMenu(Chat chat) {
        String me = user.getUid();
        boolean pinned = ChatFlags.isPinned(this, chat.id);
        boolean muted = ChatFlags.isMuted(this, chat.id);
        boolean archived = ChatFlags.isArchived(this, chat.id);
        List<String> labels = new ArrayList<>();
        List<Runnable> actions = new ArrayList<>();
        labels.add(getString(pinned ? R.string.action_unpin : R.string.action_pin));
        actions.add(() -> ChatFlags.setPinned(me, chat.id, !pinned));
        if (!chat.saved) {
            labels.add(getString(muted ? R.string.action_unmute : R.string.action_mute));
            actions.add(() -> ChatFlags.setMuted(me, chat.id, !muted));
            labels.add(getString(archived ? R.string.action_unarchive : R.string.action_archive));
            actions.add(() -> ChatFlags.setArchived(me, chat.id, !archived));
        }
        new MaterialAlertDialogBuilder(this)
                .setTitle(chat.name)
                .setItems(labels.toArray(new String[0]), (dialog, which) -> actions.get(which).run())
                .show();
    }

    private void listenToProfile() {
        profileListener = db.collection(USERS).document(user.getUid())
                .addSnapshotListener((doc, e) -> {
                    if (doc != null && doc.exists() && !TextUtils.isEmpty(doc.getString("name"))) {
                        myName = doc.getString("name");
                        Profiles.Privacy privacy = Profiles.Privacy.from(doc);
                        PrivacySettingsActivity.cacheShareTyping(this, privacy.shareTyping);
                        PrivacySettingsActivity.cacheShareActivity(this, privacy.shareActivity);
                        PrivacySettingsActivity.cacheShareConnections(this, privacy.shareConnections);
                        publishConnections();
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
            } else if (id == R.id.nav_constellation) {
                startActivity(new Intent(this, ConstellationActivity.class));
            } else if (id == R.id.nav_feed) {
                startActivity(new Intent(this, FeedActivity.class));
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
        /** Until when I / the other person have a story (millis), 0 for none. */
        long myStory;
        long otherStory;
        /** When my / the other person's newest feed item was made (millis), 0 for none. */
        long myFeed;
        long otherFeed;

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
            c.myStory = millis(doc.get("stories." + myUid));
            c.otherStory = millis(doc.get("stories." + c.otherUid));
            c.myFeed = millis(doc.get(Feed.FEED + "." + myUid));
            c.otherFeed = millis(doc.get(Feed.FEED + "." + c.otherUid));
            return c;
        }

        private static long millis(@Nullable Object time) {
            return time instanceof com.google.firebase.Timestamp
                    ? ((com.google.firebase.Timestamp) time).toDate().getTime() : 0;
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

    interface ChatListener {
        void onChatClick(Chat chat);

        void onChatLongClick(Chat chat);

        void onArchivedClick();

        void onMyStoryClick();

        /** @param position index in the stories row, not counting "My story" */
        void onStoryClick(int position);
    }

    /** Someone I chat with who has a story. */
    static final class Ring {
        final String uid;
        final String name;
        final long until;
        final boolean unseen;

        Ring(String uid, String name, long until, boolean unseen) {
            this.uid = uid;
            this.name = name;
            this.until = until;
            this.unseen = unseen;
        }
    }

    private static final class ChatAdapter extends RecyclerView.Adapter<RecyclerView.ViewHolder> {
        private static final int ROW = 0;
        private static final int ARCHIVED = 1;
        private static final int STORIES = 2;

        private final List<Chat> chats;
        private final ChatListener listener;
        private final RingAdapter ringAdapter;
        /** Above the chats, an "Archived" row while this is over 0. */
        private int archivedCount;
        /** The stories row, first of all (not while searching or in the archive). */
        private boolean showStories;

        ChatAdapter(List<Chat> chats, ChatListener listener, List<Ring> rings) {
            this.chats = chats;
            this.listener = listener;
            this.ringAdapter = new RingAdapter(rings, listener);
        }

        void setStories(boolean show, String myUid, String myName, boolean myHasStory) {
            showStories = show;
            ringAdapter.myUid = myUid;
            ringAdapter.myName = myName;
            ringAdapter.myHasStory = myHasStory;
        }

        void setArchivedCount(int count) {
            archivedCount = count;
        }

        private int headerCount() {
            return (showStories ? 1 : 0) + (archivedCount > 0 ? 1 : 0);
        }

        @Override
        public int getItemViewType(int position) {
            if (showStories && position == 0) return STORIES;
            return position < headerCount() ? ARCHIVED : ROW;
        }

        @NonNull
        @Override
        public RecyclerView.ViewHolder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
            LayoutInflater inflater = LayoutInflater.from(parent.getContext());
            if (viewType == STORIES) {
                View row = inflater.inflate(R.layout.item_stories_row, parent, false);
                ((RecyclerView) row.findViewById(R.id.stories_list)).setAdapter(ringAdapter);
                return new RecyclerView.ViewHolder(row) {
                };
            }
            if (viewType == ARCHIVED) {
                return new ArchivedHolder(inflater.inflate(R.layout.item_contact, parent, false));
            }
            return new Holder(inflater.inflate(R.layout.item_chat, parent, false));
        }

        @Override
        public void onBindViewHolder(@NonNull RecyclerView.ViewHolder holder, int position) {
            if (holder.getItemViewType() == STORIES) {
                ringAdapter.notifyDataSetChanged();
                return;
            }
            if (holder instanceof ArchivedHolder) {
                ((ArchivedHolder) holder).count.setText(String.valueOf(archivedCount));
                holder.itemView.setOnClickListener(v -> listener.onArchivedClick());
                return;
            }
            Holder h = (Holder) holder;
            Chat chat = chats.get(position - headerCount());
            Context context = h.itemView.getContext();
            if (chat.saved) {
                AvatarLoader.bindSaved(h.avatar);
            } else {
                AvatarLoader.bind(h.avatar, chat.otherUid, chat.name);
            }
            h.name.setText(chat.name);
            h.time.setText(formatChatTime(context, chat.lastAt));
            h.onlineDot.setVisibility(View.GONE);

            String draft = Drafts.get(context, chat.id);
            if (!chat.saved && chat.isTyping()) {
                h.message.setText(R.string.status_typing);
                h.message.setTextColor(ContextCompat.getColor(context, R.color.tf_primary));
                h.readStatus.setVisibility(View.GONE);
            } else if (!draft.isEmpty()) {
                // Like WhatsApp: what I started typing replaces the preview.
                SpannableStringBuilder text = new SpannableStringBuilder(context.getString(R.string.draft_prefix));
                text.setSpan(new ForegroundColorSpan(ContextCompat.getColor(context, R.color.tf_danger)),
                        0, text.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                text.append(' ').append(draft.replace('\n', ' '));
                h.message.setText(text);
                h.message.setTextColor(ContextCompat.getColor(context, R.color.tf_text_secondary));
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
            boolean muted = ChatFlags.isMuted(context, chat.id);
            h.muted.setVisibility(muted ? View.VISIBLE : View.GONE);
            h.pinned.setVisibility(ChatFlags.isPinned(context, chat.id) ? View.VISIBLE : View.GONE);
            // WhatsApp highlights the time of chats with unread messages in the accent color;
            // muted chats stay grey.
            boolean highlight = chat.unread > 0 && !muted;
            h.time.setTextColor(ContextCompat.getColor(
                    context, highlight ? R.color.tf_primary : R.color.tf_text_secondary));
            if (chat.unread > 0) {
                h.badge.setVisibility(View.VISIBLE);
                h.badge.setText(String.valueOf(chat.unread));
                h.badge.setBackgroundTintList(ColorStateList.valueOf(ContextCompat.getColor(
                        context, muted ? R.color.tf_badge_muted : R.color.tf_badge)));
            } else {
                h.badge.setVisibility(View.GONE);
            }
            h.itemView.setOnClickListener(v -> listener.onChatClick(chat));
            h.itemView.setOnLongClickListener(v -> {
                listener.onChatLongClick(chat);
                return true;
            });
        }

        @Override
        public int getItemCount() {
            return chats.size() + headerCount();
        }

        static final class Holder extends RecyclerView.ViewHolder {
            final TextView avatar, name, message, time, badge;
            final View onlineDot, muted, pinned;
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
                muted = v.findViewById(R.id.muted_icon);
                pinned = v.findViewById(R.id.pinned_icon);
            }
        }

        /** The "Archived" row: the contact row layout with an icon and the number of chats. */
        static final class ArchivedHolder extends RecyclerView.ViewHolder {
            final TextView count;

            ArchivedHolder(View v) {
                super(v);
                v.findViewById(R.id.avatar).setVisibility(View.GONE);
                ImageView icon = v.findViewById(R.id.action_icon);
                icon.setImageResource(R.drawable.ic_archive);
                icon.setVisibility(View.VISIBLE);
                ((TextView) v.findViewById(R.id.name)).setText(R.string.archived_chats);
                count = v.findViewById(R.id.subtitle);
            }
        }
    }

    /** The stories row: "My story" first, then {@link Ring}s. */
    private static final class RingAdapter extends RecyclerView.Adapter<RingAdapter.Holder> {
        private final List<Ring> rings;
        private final ChatListener listener;
        String myUid;
        String myName = "";
        boolean myHasStory;

        RingAdapter(List<Ring> rings, ChatListener listener) {
            this.rings = rings;
            this.listener = listener;
        }

        @NonNull
        @Override
        public Holder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
            return new Holder(LayoutInflater.from(parent.getContext())
                    .inflate(R.layout.item_story_ring, parent, false));
        }

        @Override
        public void onBindViewHolder(@NonNull Holder h, int position) {
            if (position == 0) {
                AvatarLoader.bind(h.avatar, myUid, myName);
                h.name.setText(R.string.story_mine);
                h.ring.setVisibility(myHasStory ? View.VISIBLE : View.INVISIBLE);
                h.ring.setBackgroundResource(R.drawable.bg_story_ring_seen);
                h.add.setVisibility(myHasStory ? View.GONE : View.VISIBLE);
                h.itemView.setContentDescription(h.itemView.getContext().getString(
                        myHasStory ? R.string.story_mine : R.string.story_add));
                h.itemView.setOnClickListener(v -> listener.onMyStoryClick());
                return;
            }
            Ring ring = rings.get(position - 1);
            AvatarLoader.bind(h.avatar, ring.uid, ring.name);
            h.name.setText(ring.name);
            h.ring.setVisibility(View.VISIBLE);
            h.ring.setBackgroundResource(ring.unseen ? R.drawable.bg_story_ring : R.drawable.bg_story_ring_seen);
            h.add.setVisibility(View.GONE);
            h.itemView.setContentDescription(
                    h.itemView.getContext().getString(R.string.story_of, ring.name));
            int index = position - 1; // rebound whenever the row changes
            h.itemView.setOnClickListener(v -> listener.onStoryClick(index));
        }

        @Override
        public int getItemCount() {
            return rings.size() + 1;
        }

        static final class Holder extends RecyclerView.ViewHolder {
            final TextView avatar, name;
            final View ring, add;

            Holder(View v) {
                super(v);
                avatar = v.findViewById(R.id.avatar);
                name = v.findViewById(R.id.name);
                ring = v.findViewById(R.id.story_ring);
                add = v.findViewById(R.id.story_add_badge);
            }
        }
    }
}
