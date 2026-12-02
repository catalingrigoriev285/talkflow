package com.example.talkflow.feed;

import android.content.res.ColorStateList;
import android.os.Bundle;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.recyclerview.widget.RecyclerView;
import androidx.swiperefreshlayout.widget.SwipeRefreshLayout;

import com.example.talkflow.BaseActivity;
import com.example.talkflow.R;
import com.example.talkflow.chat.ChatFlags;
import com.example.talkflow.chat.ImageViewerActivity;
import com.example.talkflow.media.AvatarLoader;
import com.example.talkflow.media.MediaRepository;
import com.example.talkflow.stories.Stories;
import com.example.talkflow.stories.StoryComposeActivity;
import com.example.talkflow.stories.StoryViewerActivity;

import com.google.android.material.appbar.MaterialToolbar;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.google.firebase.auth.FirebaseUser;
import com.google.firebase.firestore.DocumentSnapshot;
import com.google.firebase.firestore.FirebaseFirestore;
import com.google.firebase.firestore.ListenerRegistration;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * The activity feed (drawer → Activity): the posts of the people I chat with and what they
 * did lately (a new profile photo, a status, a story), newest first, with my own in between.
 *
 * My chats say who has something and whether it changed since I last fetched it (see
 * {@link Feed}); only then is the server asked. Archived chats are left out, like in the
 * stories row. My own items come from a live listener, so a new post shows at once.
 */
public class FeedActivity extends BaseActivity {

    private final FirebaseFirestore db = FirebaseFirestore.getInstance();
    private FirebaseUser user;
    @Nullable
    private ListenerRegistration chatsListener;
    @Nullable
    private ListenerRegistration mineListener;
    /** The people I chat with, by uid. */
    private final Map<String, Friend> friends = new HashMap<>();
    private final Map<String, List<Feed.Item>> itemsByUid = new HashMap<>();
    /** uid → the marker pair their items were last asked for, so a chat snapshot that changes nothing asks nothing. */
    private final Map<String, String> requested = new HashMap<>();
    private final List<Feed.Item> rows = new ArrayList<>();
    private int loading;
    private boolean chatsLoaded;
    private boolean refreshFailed;
    private Adapter adapter;
    private RecyclerView list;
    private TextView empty;
    private SwipeRefreshLayout refresh;

    private static final class Friend {
        String chatId;
        String name;
        long marker;
        long rev;
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        user = requireUser();
        if (user == null) return;
        setContentView(R.layout.activity_feed);
        setupEdgeToEdge(findViewById(R.id.app_bar), findViewById(R.id.feed_content), true);

        MaterialToolbar toolbar = findViewById(R.id.toolbar);
        toolbar.setNavigationOnClickListener(v -> finish());
        empty = findViewById(R.id.empty);
        list = findViewById(R.id.feed_list);
        adapter = new Adapter();
        list.setAdapter(adapter);
        refresh = findViewById(R.id.feed_refresh);
        refresh.setColorSchemeResources(R.color.tf_primary);
        refresh.setProgressBackgroundColorSchemeResource(R.color.tf_toolbar);
        refresh.setOnRefreshListener(this::refreshAll);
        findViewById(R.id.new_post_fab).setOnClickListener(v ->
                StoryComposeActivity.showNewSheet(this, true, null, null));
    }

    @Override
    protected void onStart() {
        super.onStart();
        if (user == null) return;
        String me = user.getUid();
        mineListener = Feed.newest(me, Feed.PAGE).addSnapshotListener((snapshot, e) -> {
            if (snapshot == null) return;
            itemsByUid.put(me, Feed.itemsFrom(me, snapshot.getDocuments()));
            rebuild();
        });
        chatsListener = db.collection(CHATS).whereArrayContains("members", me)
                .addSnapshotListener((snapshot, e) -> {
                    if (snapshot == null) {
                        if (e != null) Toast.makeText(this, authErrorMessage(this, e), Toast.LENGTH_LONG).show();
                        return;
                    }
                    onChats(snapshot.getDocuments());
                });
    }

    @Override
    protected void onStop() {
        if (chatsListener != null) chatsListener.remove();
        if (mineListener != null) mineListener.remove();
        chatsListener = null;
        mineListener = null;
        super.onStop();
    }

    private void onChats(List<DocumentSnapshot> chats) {
        String me = user.getUid();
        Map<String, Friend> present = new HashMap<>();
        long newest = 0;
        for (DocumentSnapshot chat : chats) {
            String chatId = chat.getId();
            if (isSavedChat(chatId, me) || ChatFlags.isArchived(this, chatId)) continue;
            String other = otherMember(chatId, me);
            Friend friend = new Friend();
            friend.chatId = chatId;
            Object name = chat.get("names." + other);
            friend.name = name == null || name.toString().isEmpty()
                    ? getString(R.string.unknown_user) : name.toString();
            friend.marker = Feed.millis(chat.get(Feed.FEED + "." + other));
            friend.rev = Feed.millis(chat.get(Feed.REV + "." + other));
            present.put(other, friend);
            newest = Math.max(newest, friend.marker);
        }
        itemsByUid.keySet().removeIf(uid -> !uid.equals(me) && !present.containsKey(uid));
        requested.keySet().retainAll(present.keySet());
        friends.clear();
        friends.putAll(present);
        chatsLoaded = true;
        // Everything up to here is on screen now: the dot on the menu goes out.
        Feed.markSeen(this, newest);
        for (Map.Entry<String, Friend> friend : friends.entrySet()) {
            load(friend.getKey(), friend.getValue(), false);
        }
        rebuild();
    }

    /** Gets someone's items, unless they were asked for with this very marker pair already. */
    private void load(String uid, Friend friend, boolean force) {
        String pair = friend.marker + ":" + friend.rev;
        if (friend.marker == 0) { // nothing in their feed
            itemsByUid.remove(uid);
            requested.put(uid, pair);
            return;
        }
        if (!force && pair.equals(requested.get(uid))) return;
        requested.put(uid, pair);
        loading++;
        Feed.fetch(getApplicationContext(), uid, friend.marker, friend.rev, force, (items, failed) -> {
            loading--;
            if (failed) refreshFailed = true;
            // Unless the markers moved on meanwhile: then a newer answer is on its way.
            if (pair.equals(requested.get(uid))) {
                itemsByUid.put(uid, items);
                notePhoto(uid, items);
            }
            if (isFinishing() || isDestroyed()) return;
            rebuild();
            if (loading == 0) endRefresh();
        });
    }

    /** A new "profile photo" event means the photo kept for this session is the old one. */
    private void notePhoto(String uid, List<Feed.Item> items) {
        for (Feed.Item item : items) {
            if (Feed.PHOTO.equals(item.type) && item.createdAt != null
                    && Feed.notePhoto(this, uid, item.createdAt.getTime())) {
                AvatarLoader.invalidate(uid);
            }
        }
    }

    /** Pull to refresh: asks the server for everyone's items, whatever the markers say. */
    private void refreshAll() {
        refreshFailed = false;
        for (Map.Entry<String, Friend> friend : friends.entrySet()) {
            load(friend.getKey(), friend.getValue(), true);
        }
        if (loading == 0) endRefresh();
    }

    private void endRefresh() {
        if (refresh.isRefreshing() && refreshFailed) {
            Toast.makeText(this, R.string.feed_load_failed, Toast.LENGTH_SHORT).show();
        }
        refresh.setRefreshing(false);
        refreshFailed = false;
    }

    private void rebuild() {
        rows.clear();
        for (List<Feed.Item> items : itemsByUid.values()) {
            for (Feed.Item item : items) {
                if (item.visible()) rows.add(item);
            }
        }
        rows.sort((a, b) -> Long.compare(b.time(), a.time()));
        adapter.notifyDataSetChanged();
        // Only once everyone has answered, so it doesn't flash while loading.
        empty.setVisibility(rows.isEmpty() && chatsLoaded && loading == 0 ? View.VISIBLE : View.GONE);
    }

    private boolean isMine(Feed.Item item) {
        return item.ownerUid.equals(user.getUid());
    }

    private String nameOf(Feed.Item item) {
        if (isMine(item)) return myName(user);
        Friend friend = friends.get(item.ownerUid);
        return friend == null ? getString(R.string.unknown_user) : friend.name;
    }

    /** "updated their profile photo" and the like; null for a post, which needs no words. */
    @Nullable
    private String action(Feed.Item item) {
        switch (item.type) {
            case Feed.PHOTO:
                return getString(isMine(item) ? R.string.feed_event_photo_mine : R.string.feed_event_photo);
            case Feed.STATUS:
                return getString(R.string.feed_event_status);
            case Feed.STORY:
                return getString(R.string.feed_event_story);
            default:
                return null;
        }
    }

    private void openStory(Feed.Item item) {
        ArrayList<String> uids = new ArrayList<>();
        ArrayList<String> names = new ArrayList<>();
        uids.add(item.ownerUid);
        names.add(nameOf(item));
        StoryViewerActivity.open(this, uids, names, 0, item.id);
    }

    /** Long-press on one of my own items. Removing an event doesn't undo what it tells about. */
    private void confirmDelete(Feed.Item item) {
        new MaterialAlertDialogBuilder(this)
                .setMessage(item.isPost() ? R.string.feed_delete_post : R.string.feed_delete_event)
                .setNegativeButton(R.string.cancel, null)
                .setPositiveButton(R.string.action_delete, (dialog, which) ->
                        Feed.delete(user.getUid(), item).addOnFailureListener(e ->
                                Toast.makeText(this, authErrorMessage(this, e), Toast.LENGTH_LONG).show()))
                .show();
    }

    private final class Adapter extends RecyclerView.Adapter<Adapter.Holder> {

        @NonNull
        @Override
        public Holder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
            return new Holder(LayoutInflater.from(parent.getContext()).inflate(R.layout.item_feed, parent, false));
        }

        @Override
        public void onBindViewHolder(@NonNull Holder h, int position) {
            Feed.Item item = rows.get(position);
            boolean mine = isMine(item);
            String name = nameOf(item);
            AvatarLoader.bind(h.avatar, item.ownerUid, name);
            h.name.setText(mine ? getString(R.string.feed_you) : name);
            String time = formatChatTime(FeedActivity.this, item.createdAt);
            String action = action(item);
            h.detail.setText(action == null ? time : getString(R.string.feed_action_time, action, time));

            boolean photoPost = item.isPost() && item.mediaId != null;
            boolean textPost = item.isPost() && item.mediaId == null;
            boolean photoEvent = Feed.PHOTO.equals(item.type);
            boolean story = Feed.STORY.equals(item.type);

            h.photo.setVisibility(photoPost ? View.VISIBLE : View.GONE);
            h.photo.setTag(item.mediaId);
            h.photo.setImageDrawable(null);
            if (photoPost) bindPhoto(h.photo, item);

            h.card.setVisibility(textPost ? View.VISIBLE : View.GONE);
            if (textPost) {
                h.card.setText(item.text);
                h.card.setBackgroundTintList(ColorStateList.valueOf(
                        Stories.PALETTE[Math.max(0, item.bg) % Stories.PALETTE.length]));
            }

            h.largeAvatar.setVisibility(photoEvent ? View.VISIBLE : View.GONE);
            if (photoEvent) AvatarLoader.bind(h.largeAvatar, item.ownerUid, name);

            // Under a photo its caption, for a status the status, for a story what it says.
            String text = textPost ? "" : item.text;
            if (Feed.STATUS.equals(item.type) && !item.emoji.isEmpty()) {
                text = text.isEmpty() ? item.emoji : item.emoji + " " + text;
            }
            h.text.setVisibility(text.isEmpty() ? View.GONE : View.VISIBLE);
            h.text.setText(text);

            h.story.setVisibility(story ? View.VISIBLE : View.GONE);
            h.story.setOnClickListener(story ? v -> openStory(item) : null);

            Friend friend = friends.get(item.ownerUid);
            h.header.setOnClickListener(mine || friend == null ? null : v -> openChat(friend.chatId, friend.name));
            h.header.setClickable(!mine && friend != null);
            View.OnLongClickListener delete = mine ? v -> {
                confirmDelete(item);
                return true;
            } : null;
            for (View view : new View[]{h.itemView, h.header, h.photo, h.card}) {
                view.setOnLongClickListener(delete);
                view.setLongClickable(mine);
            }
        }

        /** The photo keeps its shape, within sensible heights for very wide or very tall ones. */
        private void bindPhoto(ImageView view, Feed.Item item) {
            int width = (list.getWidth() > 0 ? list.getWidth() : getResources().getDisplayMetrics().widthPixels)
                    - dp(FeedActivity.this, 32);
            int height = item.width > 0 && item.height > 0 ? (int) ((long) width * item.height / item.width) : width;
            ViewGroup.LayoutParams params = view.getLayoutParams();
            params.height = Math.max(dp(FeedActivity.this, 120), Math.min(height, dp(FeedActivity.this, 460)));
            view.setLayoutParams(params);
            String mediaId = item.mediaId;
            MediaRepository.loadBitmap(getApplicationContext(), Feed.mediaRef(item.ownerUid), mediaId, 1280, bitmap -> {
                if (bitmap != null && mediaId.equals(view.getTag())) view.setImageBitmap(bitmap); // else recycled
            });
            view.setOnClickListener(v ->
                    ImageViewerActivity.open(FeedActivity.this, Feed.mediaRef(item.ownerUid), mediaId));
        }

        @Override
        public int getItemCount() {
            return rows.size();
        }

        final class Holder extends RecyclerView.ViewHolder {
            final View header;
            final TextView avatar;
            final TextView name;
            final TextView detail;
            final ImageView photo;
            final TextView card;
            final TextView largeAvatar;
            final TextView text;
            final TextView story;

            Holder(View v) {
                super(v);
                header = v.findViewById(R.id.feed_header);
                avatar = v.findViewById(R.id.avatar);
                name = v.findViewById(R.id.name);
                detail = v.findViewById(R.id.detail);
                photo = v.findViewById(R.id.feed_photo);
                photo.setClipToOutline(true); // the rounded corners of its background
                card = v.findViewById(R.id.feed_card);
                largeAvatar = v.findViewById(R.id.feed_avatar_large);
                text = v.findViewById(R.id.feed_text);
                story = v.findViewById(R.id.feed_story);
            }
        }
    }
}
