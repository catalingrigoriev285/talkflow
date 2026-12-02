package com.example.talkflow.stories;

import android.annotation.SuppressLint;
import android.content.Context;
import android.content.Intent;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.inputmethod.InputMethodManager;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;
import android.widget.VideoView;

import androidx.annotation.Nullable;
import androidx.core.view.WindowCompat;
import androidx.core.widget.NestedScrollView;

import com.example.talkflow.BaseActivity;
import com.example.talkflow.R;
import com.example.talkflow.chat.MessageActions;
import com.example.talkflow.chat.MessageSender;
import com.example.talkflow.media.AvatarLoader;
import com.example.talkflow.media.MediaRepository;
import com.example.talkflow.media.VideoNotePlayer;
import com.example.talkflow.media.VoicePlayer;

import com.google.android.material.bottomsheet.BottomSheetDialog;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.google.firebase.auth.FirebaseUser;
import com.google.firebase.firestore.DocumentReference;
import com.google.firebase.firestore.DocumentSnapshot;
import com.google.firebase.firestore.FirebaseFirestore;
import com.google.firebase.firestore.Source;

import java.util.ArrayList;
import java.util.Date;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Plays stories full screen, person after person: tap the right side for the next one, the
 * left side for the previous one, hold to pause, swipe down to close. Under someone else's
 * story there is a reply field and quick reactions (both arrive in our chat, quoting the
 * story); under my own, who has seen it.
 */
public class StoryViewerActivity extends BaseActivity {

    private static final String EXTRA_UIDS = "uids";
    private static final String EXTRA_NAMES = "names";
    private static final String EXTRA_INDEX = "index";
    private static final String EXTRA_ITEM = "item";
    private static final long TAP_MS = 250;
    private static final long TICK_MS = 30;

    private final Handler handler = new Handler(Looper.getMainLooper());
    private final FirebaseFirestore db = FirebaseFirestore.getInstance();

    private FirebaseUser user;
    private ArrayList<String> uids;
    private ArrayList<String> names;
    /** Whose stories are showing: an index into {@link #uids}. */
    private int ownerIndex;
    private String owner;
    private List<Stories.Item> items = new ArrayList<>();
    private int index;
    @Nullable
    private Stories.Item item;
    /** Open at this story (from a quote in a chat) instead of the first unseen one. */
    @Nullable
    private String wantedItem;
    /** Goes up with every change of person / story, so late answers for an old one are dropped. */
    private int ownerToken;
    private int itemToken;

    private boolean resumed;
    private boolean held;
    private boolean typing;
    private boolean loading;
    private boolean dialogOpen;
    private boolean videoReady;
    private long elapsed;
    private long lastTick;

    private StoryProgressView progress;
    private ImageView image;
    private VideoView video;
    private TextView text;
    private View spinner;
    private TextView caption;
    private TextView views;
    private EditText reply;

    private final Runnable tick = new Runnable() {
        @Override
        public void run() {
            long now = SystemClock.uptimeMillis();
            long passed = now - lastTick;
            lastTick = now;
            if (item != null && playing()) {
                float done;
                if (Stories.VIDEO.equals(item.type)) {
                    int duration = videoReady ? video.getDuration() : 0;
                    done = duration > 0 ? video.getCurrentPosition() / (float) duration : 0f;
                } else {
                    elapsed += passed;
                    done = elapsed / (float) Stories.STILL_MS;
                }
                progress.set(items.size(), index, done);
                if (done >= 1f && !Stories.VIDEO.equals(item.type)) next();
            }
            handler.postDelayed(this, TICK_MS);
        }
    };

    /**
     * @param uids   the people to go through, in the order of the stories row
     * @param names  their names, same order
     * @param index  who to start with
     * @param itemId a story to open directly, or null for the first one not seen yet
     */
    public static void open(Context context, ArrayList<String> uids, ArrayList<String> names,
                            int index, @Nullable String itemId) {
        context.startActivity(new Intent(context, StoryViewerActivity.class)
                .putStringArrayListExtra(EXTRA_UIDS, uids)
                .putStringArrayListExtra(EXTRA_NAMES, names)
                .putExtra(EXTRA_INDEX, index)
                .putExtra(EXTRA_ITEM, itemId));
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        user = requireUser();
        if (user == null) return;
        uids = getIntent().getStringArrayListExtra(EXTRA_UIDS);
        names = getIntent().getStringArrayListExtra(EXTRA_NAMES);
        if (uids == null || names == null || uids.isEmpty() || names.size() != uids.size()) {
            finish();
            return;
        }
        wantedItem = getIntent().getStringExtra(EXTRA_ITEM);

        setContentView(R.layout.activity_story_viewer);
        setupEdgeToEdge(findViewById(R.id.story_top), findViewById(R.id.story_bottom), false);
        // The screen is black in both themes.
        WindowCompat.getInsetsController(getWindow(), getWindow().getDecorView())
                .setAppearanceLightNavigationBars(false);

        progress = findViewById(R.id.story_progress);
        image = findViewById(R.id.story_image);
        video = findViewById(R.id.story_video);
        text = findViewById(R.id.story_text);
        spinner = findViewById(R.id.story_loading);
        caption = findViewById(R.id.story_caption);
        views = findViewById(R.id.story_views);
        reply = findViewById(R.id.story_reply);

        findViewById(R.id.story_close).setOnClickListener(v -> finish());
        findViewById(R.id.story_add).setOnClickListener(v -> {
            dialogOpen = true;
            applyPlayback();
            StoryComposeActivity.showNewSheet(this, this::finish, () -> {
                dialogOpen = false;
                applyPlayback();
            });
        });
        findViewById(R.id.story_delete).setOnClickListener(v -> confirmDelete());
        findViewById(R.id.story_send).setOnClickListener(v -> {
            String message = reply.getText().toString().trim();
            if (!message.isEmpty()) sendToChat(message, R.string.story_reply_sent);
        });
        views.setOnClickListener(v -> showViewers());
        setupReactions();
        setupTouch();

        video.setOnPreparedListener(player -> {
            videoReady = true;
            setLoading(false);
        });
        video.setOnCompletionListener(player -> next());
        video.setOnErrorListener((player, what, extra) -> {
            next();
            return true;
        });

        // One sound at a time.
        VoicePlayer.release();
        VideoNotePlayer.release();

        int start = getIntent().getIntExtra(EXTRA_INDEX, 0);
        showOwner(Math.max(0, Math.min(start, uids.size() - 1)), 1);
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (user == null) return;
        resumed = true;
        lastTick = SystemClock.uptimeMillis();
        handler.removeCallbacks(tick);
        handler.post(tick);
        applyPlayback();
    }

    @Override
    protected void onPause() {
        resumed = false;
        handler.removeCallbacks(tick);
        if (video != null) applyPlayback();
        super.onPause();
    }

    @Override
    protected void onDestroy() {
        if (video != null) video.stopPlayback();
        super.onDestroy();
    }

    @Override
    protected void onKeyboardInsets(int keyboardHeight) {
        typing = keyboardHeight > 0;
        if (video != null) applyPlayback();
    }

    private boolean mine() {
        return user.getUid().equals(owner);
    }

    // ---- Playback ---------------------------------------------------------------------------

    private boolean playing() {
        return resumed && !held && !typing && !loading && !dialogOpen;
    }

    /** Starts or pauses the video to match {@link #playing()} (a photo's timer just stops). */
    private void applyPlayback() {
        if (item == null || !Stories.VIDEO.equals(item.type) || !videoReady) return;
        if (playing()) {
            if (!video.isPlaying()) video.start();
        } else if (video.isPlaying()) {
            video.pause();
        }
    }

    private void setLoading(boolean on) {
        loading = on;
        spinner.setVisibility(on ? View.VISIBLE : View.GONE);
        applyPlayback();
    }

    /**
     * Loads one person's stories and shows the first one not seen yet.
     *
     * @param direction where to go if they have none left: 1 for the next person, -1 for the previous
     */
    private void showOwner(int position, int direction) {
        if (position < 0 || position >= uids.size()) {
            finish();
            return;
        }
        ownerIndex = position;
        owner = uids.get(position);
        item = null;
        items = new ArrayList<>();
        int token = ++ownerToken;
        itemToken++;
        video.stopPlayback();
        video.setVisibility(View.GONE);
        image.setImageDrawable(null);
        text.setVisibility(View.GONE);
        caption.setVisibility(View.GONE);
        progress.set(0, 0, 0);
        bindHeader(null);
        setLoading(true);

        boolean own = mine();
        findViewById(R.id.story_add).setVisibility(own ? View.VISIBLE : View.GONE);
        findViewById(R.id.story_delete).setVisibility(own ? View.VISIBLE : View.GONE);
        views.setVisibility(own ? View.VISIBLE : View.GONE);
        findViewById(R.id.story_reactions).setVisibility(own ? View.GONE : View.VISIBLE);
        findViewById(R.id.story_reply_row).setVisibility(own ? View.GONE : View.VISIBLE);

        Stories.itemsRef(owner).get().addOnCompleteListener(this, task -> {
            if (token != ownerToken) return;
            List<Stories.Item> loaded = new ArrayList<>();
            if (task.isSuccessful()) {
                for (Stories.Item story : Stories.itemsFrom(task.getResult().getDocuments())) {
                    if (!story.expired()) loaded.add(story);
                }
            }
            int start = startIndex(loaded);
            if (start < 0) {
                // Asked for one story (a quote in a chat) and it is gone.
                Toast.makeText(this, R.string.story_unavailable, Toast.LENGTH_SHORT).show();
                finish();
                return;
            }
            if (loaded.isEmpty()) {
                showOwner(ownerIndex + direction, direction);
                return;
            }
            items = loaded;
            index = start;
            showItem();
        });
    }

    /** Where to start in these stories; -1 if the one that was asked for isn't among them. */
    private int startIndex(List<Stories.Item> loaded) {
        if (wantedItem != null) {
            String wanted = wantedItem;
            wantedItem = null;
            for (int i = 0; i < loaded.size(); i++) {
                if (loaded.get(i).id.equals(wanted)) return i;
            }
            return -1;
        }
        if (mine()) return 0;
        long seen = Stories.seenUntil(this, owner);
        for (int i = 0; i < loaded.size(); i++) {
            if (loaded.get(i).expiresAt > seen) return i;
        }
        return 0;
    }

    private void showItem() {
        Stories.Item story = items.get(index);
        item = story;
        int token = ++itemToken;
        elapsed = 0;
        videoReady = false;
        video.stopPlayback();
        progress.set(items.size(), index, 0);
        bindHeader(story);

        boolean isText = Stories.TEXT.equals(story.type);
        boolean isVideo = Stories.VIDEO.equals(story.type);
        text.setVisibility(isText ? View.VISIBLE : View.GONE);
        image.setVisibility(isText || isVideo ? View.GONE : View.VISIBLE);
        video.setVisibility(isVideo ? View.VISIBLE : View.GONE);
        image.setImageDrawable(null);
        caption.setVisibility(!isText && !story.text.isEmpty() ? View.VISIBLE : View.GONE);
        caption.setText(story.text);

        if (isText) {
            text.setText(story.text);
            text.setBackgroundColor(story.background());
            setLoading(false);
        } else if (story.mediaId == null) {
            setLoading(false);
        } else if (isVideo) {
            setLoading(true);
            String mediaId = story.mediaId;
            MediaRepository.load(this, Stories.mediaRef(owner), mediaId, MediaRepository.KIND_VIDEO_NOTE, bytes -> {
                if (token != itemToken || isFinishing()) return;
                if (bytes == null) {
                    mediaFailed();
                    return;
                }
                video.setVideoPath(MediaRepository.cacheFile(this, mediaId).getAbsolutePath());
            });
        } else {
            setLoading(true);
            MediaRepository.loadBitmap(this, Stories.mediaRef(owner), story.mediaId, 2048, bitmap -> {
                if (token != itemToken || isFinishing()) return;
                if (bitmap == null) {
                    mediaFailed();
                    return;
                }
                image.setImageBitmap(bitmap);
                setLoading(false);
            });
        }

        if (mine()) {
            views.setText(R.string.story_views_loading);
            Stories.viewers(owner, story).addOnSuccessListener(this, doc -> {
                if (token != itemToken) return;
                int count = doc.getData() == null ? 0 : doc.getData().size();
                views.setText(count == 0 ? getString(R.string.story_no_views)
                        : getResources().getQuantityString(R.plurals.story_views, count, count));
            });
        } else {
            Stories.markViewed(this, user.getUid(), owner, story);
        }
    }

    private void mediaFailed() {
        Toast.makeText(this, R.string.story_load_failed, Toast.LENGTH_SHORT).show();
        setLoading(false); // the timer runs on and moves to the next one
        if (item != null && Stories.VIDEO.equals(item.type)) next();
    }

    private void bindHeader(@Nullable Stories.Item story) {
        String name = mine() ? getString(R.string.story_mine) : names.get(ownerIndex);
        AvatarLoader.bind(findViewById(R.id.story_avatar), owner, names.get(ownerIndex));
        ((TextView) findViewById(R.id.story_name)).setText(name);
        ((TextView) findViewById(R.id.story_time)).setText(
                story == null ? "" : formatChatTime(this, story.createdAt));
    }

    private void next() {
        if (item == null) return;
        if (index + 1 < items.size()) {
            index++;
            showItem();
        } else {
            showOwner(ownerIndex + 1, 1);
        }
    }

    private void previous() {
        if (item == null) return;
        if (index > 0) {
            index--;
            showItem();
        } else if (ownerIndex > 0) {
            showOwner(ownerIndex - 1, -1);
        } else {
            showItem(); // the very first one: start it again
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    private void setupTouch() {
        float[] down = new float[2];
        long[] downAt = new long[1];
        float closeDistance = dp(this, 96);
        float slop = dp(this, 16);
        findViewById(R.id.story_touch).setOnTouchListener((v, event) -> {
            switch (event.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    down[0] = event.getX();
                    down[1] = event.getY();
                    downAt[0] = SystemClock.uptimeMillis();
                    held = true;
                    applyPlayback();
                    return true;
                case MotionEvent.ACTION_UP:
                    held = false;
                    applyPlayback();
                    float dx = event.getX() - down[0];
                    float dy = event.getY() - down[1];
                    if (dy > closeDistance && dy > Math.abs(dx)) {
                        finish();
                    } else if (SystemClock.uptimeMillis() - downAt[0] < TAP_MS
                            && Math.abs(dx) < slop && Math.abs(dy) < slop) {
                        if (typing) {
                            hideKeyboard();
                        } else {
                            boolean left = event.getX() < v.getWidth() / 3f;
                            boolean rtl = v.getLayoutDirection() == View.LAYOUT_DIRECTION_RTL;
                            if (left != rtl) previous();
                            else next();
                        }
                    }
                    return true;
                case MotionEvent.ACTION_CANCEL:
                    held = false;
                    applyPlayback();
                    return true;
                default:
                    return true;
            }
        });
    }

    private void hideKeyboard() {
        InputMethodManager keyboard = (InputMethodManager) getSystemService(Context.INPUT_METHOD_SERVICE);
        if (keyboard != null) keyboard.hideSoftInputFromWindow(reply.getWindowToken(), 0);
        reply.clearFocus();
    }

    // ---- Someone else's story: reply and react ----------------------------------------------

    private void setupReactions() {
        LinearLayout bar = findViewById(R.id.story_reactions);
        TypedValue ripple = new TypedValue();
        getTheme().resolveAttribute(android.R.attr.selectableItemBackgroundBorderless, ripple, true);
        for (String emoji : MessageActions.QUICK) {
            TextView option = new TextView(this);
            option.setText(emoji);
            option.setTextSize(TypedValue.COMPLEX_UNIT_SP, 26);
            option.setGravity(Gravity.CENTER);
            option.setBackgroundResource(ripple.resourceId);
            option.setContentDescription(getString(R.string.story_react_with, emoji));
            option.setOnClickListener(v -> sendToChat(emoji, R.string.story_reaction_sent));
            bar.addView(option, new LinearLayout.LayoutParams(0, dp(this, 44), 1f));
        }
    }

    /** A reply or a reaction is a normal message in our chat that quotes the story. */
    private void sendToChat(String message, int sentToast) {
        Stories.Item story = item;
        if (story == null || mine()) return;
        String me = user.getUid();
        Map<String, Object> quote = new HashMap<>();
        quote.put("ownerId", owner);
        quote.put("id", story.id);
        quote.put("text", story.snippet(this));
        Map<String, Object> fields = new HashMap<>();
        fields.put("type", "text");
        fields.put("text", message);
        fields.put("story", quote);
        DocumentReference chat = db.collection(CHATS).document(chatIdFor(me, owner));
        MessageSender.send(this, chat, me, owner, fields, message, null, null)
                .addOnFailureListener(e ->
                        Toast.makeText(getApplicationContext(), authErrorMessage(this, e), Toast.LENGTH_LONG).show());
        reply.setText("");
        hideKeyboard();
        Toast.makeText(this, sentToast, Toast.LENGTH_SHORT).show();
    }

    // ---- My story: viewers and delete -------------------------------------------------------

    private void confirmDelete() {
        Stories.Item story = item;
        if (story == null || !mine()) return;
        dialogOpen = true;
        applyPlayback();
        new MaterialAlertDialogBuilder(this)
                .setMessage(R.string.story_delete_confirm)
                .setNegativeButton(R.string.cancel, null)
                .setPositiveButton(R.string.action_delete, (dialog, which) -> {
                    Stories.delete(getApplicationContext(), owner, story);
                    items.remove(story);
                    if (items.isEmpty()) {
                        finish();
                        return;
                    }
                    index = Math.min(index, items.size() - 1);
                    showItem();
                })
                .setOnDismissListener(dialog -> {
                    dialogOpen = false;
                    applyPlayback();
                })
                .show();
    }

    /** Who has seen this story, newest first. Their names come from my (cached) chats. */
    @SuppressWarnings("unchecked")
    private void showViewers() {
        Stories.Item story = item;
        if (story == null || !mine()) return;
        dialogOpen = true;
        applyPlayback();

        LinearLayout list = new LinearLayout(this);
        list.setOrientation(LinearLayout.VERTICAL);
        list.setPadding(0, dp(this, 8), 0, dp(this, 16));
        TextView title = new TextView(this);
        title.setText(R.string.story_viewers_title);
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 18);
        title.setTextColor(getColor(R.color.tf_text_primary));
        title.setPadding(dp(this, 20), dp(this, 12), dp(this, 20), dp(this, 12));
        list.addView(title);
        TextView status = new TextView(this);
        status.setText(R.string.story_views_loading);
        status.setTextColor(getColor(R.color.tf_text_secondary));
        status.setPadding(dp(this, 20), dp(this, 8), dp(this, 20), dp(this, 24));
        list.addView(status);
        NestedScrollView scroll = new NestedScrollView(this);
        scroll.addView(list);
        BottomSheetDialog sheet = new BottomSheetDialog(this);
        sheet.setContentView(scroll);
        sheet.setOnDismissListener(dialog -> {
            dialogOpen = false;
            applyPlayback();
        });
        sheet.show();

        String me = user.getUid();
        Stories.viewers(me, story).addOnCompleteListener(this, viewed -> {
            Map<String, Object> seen = viewed.isSuccessful() ? viewed.getResult().getData() : null;
            if (seen == null || seen.isEmpty()) {
                status.setText(viewed.isSuccessful() ? R.string.story_no_views : R.string.story_load_failed);
                return;
            }
            db.collection(CHATS).whereArrayContains("members", me).get(Source.CACHE)
                    .addOnCompleteListener(this, chats -> {
                        Map<String, String> known = new HashMap<>();
                        if (chats.isSuccessful()) {
                            for (DocumentSnapshot chat : chats.getResult().getDocuments()) {
                                String other = otherMember(chat.getId(), me);
                                Object all = chat.get("names");
                                Object name = all instanceof Map ? ((Map<String, Object>) all).get(other) : null;
                                if (name != null) known.put(other, name.toString());
                            }
                        }
                        List<Map.Entry<String, Object>> viewers = new ArrayList<>(seen.entrySet());
                        viewers.sort((a, b) -> Long.compare(millis(b.getValue()), millis(a.getValue())));
                        list.removeView(status);
                        for (Map.Entry<String, Object> viewer : viewers) {
                            String name = known.get(viewer.getKey());
                            if (name == null || name.isEmpty()) name = getString(R.string.unknown_user);
                            View row = getLayoutInflater().inflate(R.layout.item_contact, list, false);
                            row.setBackground(null);
                            AvatarLoader.bind(row.findViewById(R.id.avatar), viewer.getKey(), name);
                            ((TextView) row.findViewById(R.id.name)).setText(name);
                            long at = millis(viewer.getValue());
                            ((TextView) row.findViewById(R.id.subtitle)).setText(
                                    at == 0 ? "" : formatChatTime(this, new Date(at)));
                            list.addView(row, new ViewGroup.LayoutParams(
                                    ViewGroup.LayoutParams.MATCH_PARENT, dp(this, 64)));
                        }
                    });
        });
    }

    private static long millis(Object time) {
        return time instanceof com.google.firebase.Timestamp
                ? ((com.google.firebase.Timestamp) time).toDate().getTime() : 0;
    }
}
