package com.example.talkflow.chat;

import android.Manifest;
import android.annotation.SuppressLint;
import android.content.ActivityNotFoundException;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Canvas;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.Editable;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.text.InputType;
import android.text.format.DateUtils;
import android.util.TypedValue;
import android.view.HapticFeedbackConstants;
import android.view.KeyEvent;
import android.view.MenuItem;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.inputmethod.EditorInfo;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageButton;
import android.widget.ImageView;
import android.widget.TextView;
import android.widget.Toast;

import androidx.activity.OnBackPressedCallback;
import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.PickVisualMediaRequest;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.content.ContextCompat;
import androidx.core.content.FileProvider;
import androidx.core.view.WindowCompat;
import androidx.core.view.WindowInsetsCompat;
import androidx.emoji2.emojipicker.EmojiPickerView;
import androidx.recyclerview.widget.ItemTouchHelper;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import com.example.talkflow.BaseActivity;
import com.example.talkflow.achievements.AchievementCatalog;
import com.example.talkflow.achievements.Achievements;
import com.example.talkflow.R;
import com.example.talkflow.call.CallActivity;
import com.example.talkflow.gifts.GiftCatalog;
import com.example.talkflow.gifts.GiftEffects;
import com.example.talkflow.gifts.GiftSheet;
import com.example.talkflow.gifts.Gifts;
import com.example.talkflow.media.AvatarLoader;
import com.example.talkflow.media.MediaRepository;
import com.example.talkflow.stories.StoryViewerActivity;
import com.example.talkflow.media.VideoNotePlayer;
import com.example.talkflow.media.VideoNoteRecorder;
import com.example.talkflow.media.VoicePlayer;
import com.example.talkflow.media.VoiceRecorder;
import com.example.talkflow.notifications.TalkflowMessagingService;
import com.example.talkflow.profile.ContactInfoActivity;
import com.example.talkflow.profile.Presence;
import com.example.talkflow.profile.Status;
import com.example.talkflow.settings.ChatSettingsActivity;
import com.example.talkflow.settings.DataStorageActivity;
import com.example.talkflow.settings.PrivacySettingsActivity;

import com.google.android.material.appbar.MaterialToolbar;
import com.google.android.material.bottomsheet.BottomSheetDialog;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.google.android.material.textfield.TextInputEditText;
import com.google.android.material.textfield.TextInputLayout;
import com.google.firebase.auth.FirebaseAuth;
import com.google.firebase.auth.FirebaseUser;
import com.google.firebase.firestore.Blob;
import com.google.firebase.firestore.DocumentReference;
import com.google.firebase.firestore.DocumentSnapshot;
import com.google.firebase.firestore.FieldPath;
import com.google.firebase.firestore.FieldValue;
import com.google.firebase.firestore.FirebaseFirestore;
import com.google.firebase.firestore.ListenerRegistration;
import com.google.firebase.firestore.MetadataChanges;
import com.google.firebase.firestore.SetOptions;
import com.google.firebase.firestore.WriteBatch;

import java.io.File;
import java.text.DateFormat;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.Date;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import com.example.talkflow.chat.MessageAdapter.Message;

public class ChatActivity extends BaseActivity implements MessageAdapter.Listener, VoicePlayer.Listener,
        VideoNotePlayer.Listener {

    public static final String EXTRA_CHAT_ID = "com.example.talkflow.extra.CHAT_ID";
    public static final String EXTRA_NAME = "com.example.talkflow.extra.NAME";

    /** Chat currently on screen; its notifications are skipped. */
    public static volatile String openChatId;

    /** How many recent messages to keep live; older history can be paged in later. */
    public static final int MESSAGE_LIMIT = 300;
    /** Write "typing" at most this often while the user types. */
    private static final long TYPING_WRITE_MS = 3_000;
    /** With the live preview on, my text is written this often instead. */
    private static final long TYPING_TEXT_WRITE_MS = 1_500;
    private static final int TYPING_TEXT_MAX = 200;
    private static final int REPLY_SNIPPET = 120;
    /** A press on the record button shorter than this is a tap (switch voice ↔ video). */
    private static final long HOLD_DELAY_MS = 220;
    private static final String PREF_VIDEO_MODE = "record_video_note";

    private final FirebaseFirestore db = FirebaseFirestore.getInstance();
    private final List<Message> messages = new ArrayList<>();
    private final List<DocumentSnapshot> messageDocs = new ArrayList<>();
    private final Handler handler = new Handler(Looper.getMainLooper());

    private FirebaseUser user;
    private String chatId;
    private String otherUid;
    private String otherName;
    private DocumentReference chatRef;
    private long otherUnread;
    @Nullable
    private Date deliveredToOther;
    @Nullable
    private Date clearedAt;
    @Nullable
    private Date otherTyping;
    /** What the other person is writing, if they share it (Privacy settings). */
    @Nullable
    private String otherTypingText;
    /** I share what I'm typing. */
    private boolean shareTyping;
    /** The chat document as last seen, for the streak. */
    @Nullable
    private DocumentSnapshot chatDoc;
    private final Runnable typingFlush = this::writeTyping;
    @Nullable
    private DocumentSnapshot otherUserDoc;
    @Nullable
    private String lastMessageId;
    private long lastTypingWrite;

    private MessageAdapter adapter;
    private RecyclerView messageList;
    private EditText input;
    private ImageButton sendButton;
    private ImageButton emojiButton;
    private View cameraButton;
    private EmojiPickerView emojiPanel;
    /** The emoji panel with its Emoji / Stickers tabs; shown in place of the keyboard. */
    private View emojiContainer;
    /** Incoming gifts already on screen, so that only one that arrives now opens by itself. */
    private final java.util.Set<String> knownGifts = new java.util.HashSet<>();
    private boolean giftsPrimed;
    private TextView statusView;
    @Nullable
    private Message replyingTo;
    /** My text message whose new text is being typed in the composer. */
    @Nullable
    private Message editing;
    private int keyboardHeight;

    private final VoiceRecorder recorder = new VoiceRecorder();
    private float recordStartX;
    private float recordStartY;
    private boolean recordCancelled;
    private boolean holdPending;
    /** The record button records video circles instead of voice messages. */
    private boolean videoMode;
    @Nullable
    private VideoNoteRecorder noteRecorder;
    private boolean noteRecording;
    private boolean noteLocked;

    private ListenerRegistration messagesListener;
    private ListenerRegistration chatListener;
    private ListenerRegistration otherUserListener;
    /** This is my Saved Messages chat (chat id "uid_uid"). */
    private boolean saved;
    private OnBackPressedCallback closeEmojiPanel;

    @Nullable
    private Uri cameraUri;

    private final Runnable headerRefresh = new Runnable() {
        @Override
        public void run() {
            updateHeaderStatus();
            handler.postDelayed(this, 5_000);
        }
    };

    private final Runnable recordingTick = new Runnable() {
        @Override
        public void run() {
            ((TextView) findViewById(R.id.recording_time))
                    .setText(MediaRepository.formatDuration(recorder.elapsedMs()));
            View dot = findViewById(R.id.recording_dot);
            dot.setAlpha(dot.getAlpha() > 0.5f ? 0.3f : 1f);
            if (recorder.isRecording()) handler.postDelayed(this, 500);
        }
    };

    private final ActivityResultLauncher<PickVisualMediaRequest> pickImage =
            registerForActivityResult(new ActivityResultContracts.PickVisualMedia(), uri -> {
                if (uri != null) prepareImage(uri);
            });
    private final ActivityResultLauncher<Uri> takePicture =
            registerForActivityResult(new ActivityResultContracts.TakePicture(), saved -> {
                if (Boolean.TRUE.equals(saved) && cameraUri != null) prepareImage(cameraUri);
            });
    private final ActivityResultLauncher<String[]> pickDocument =
            registerForActivityResult(new ActivityResultContracts.OpenDocument(), uri -> {
                if (uri != null) sendDocument(uri);
            });
    private final ActivityResultLauncher<String[]> videoPermissions =
            registerForActivityResult(new ActivityResultContracts.RequestMultiplePermissions(), result -> {
                if (VideoNoteRecorder.hasPermissions(this)) {
                    Toast.makeText(this, R.string.hold_to_record_video, Toast.LENGTH_SHORT).show();
                }
            });
    private final ActivityResultLauncher<String> micPermission =
            registerForActivityResult(new ActivityResultContracts.RequestPermission(), granted -> {
                if (granted) Toast.makeText(this, R.string.hold_to_record, Toast.LENGTH_SHORT).show();
            });

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        user = requireUser();
        if (user == null) return;
        chatId = getIntent().getStringExtra(EXTRA_CHAT_ID);
        if (chatId == null) {
            finish();
            return;
        }
        chatRef = db.collection(CHATS).document(chatId);
        otherUid = otherMember(chatId, user.getUid());
        saved = isSavedChat(chatId, user.getUid());

        otherName = saved ? getString(R.string.saved_messages) : getIntent().getStringExtra(EXTRA_NAME);
        if (otherName == null) otherName = getString(R.string.app_name);

        setContentView(R.layout.activity_chat);
        setupEdgeToEdge(findViewById(R.id.app_bar), findViewById(R.id.input_bar), true);
        findViewById(R.id.root).setBackgroundColor(ChatSettingsActivity.wallpaperColor(this, isNightMode()));

        MaterialToolbar toolbar = findViewById(R.id.toolbar);
        toolbar.setNavigationOnClickListener(v -> finish());
        if (saved) {
            toolbar.getMenu().findItem(R.id.action_call).setVisible(false);
            toolbar.getMenu().findItem(R.id.action_video_call).setVisible(false);
            toolbar.getMenu().findItem(R.id.action_contact_info).setVisible(false);
            toolbar.getMenu().findItem(R.id.action_mute).setVisible(false);
        }
        MenuItem mute = toolbar.getMenu().findItem(R.id.action_mute);
        mute.setTitle(ChatFlags.isMuted(this, chatId) ? R.string.action_unmute : R.string.action_mute);
        toolbar.setOnMenuItemClickListener(item -> {
            int id = item.getItemId();
            if (id == R.id.action_contact_info) {
                openContactInfo();
            } else if (id == R.id.action_clear_chat) {
                confirmClearChat(this, chatId);
            } else if (id == R.id.action_mute) {
                boolean muted = !ChatFlags.isMuted(this, chatId);
                ChatFlags.setMuted(user.getUid(), chatId, muted);
                item.setTitle(muted ? R.string.action_unmute : R.string.action_mute);
            } else if (id == R.id.action_call) {
                CallActivity.startOutgoing(this, chatId, otherName, false);
            } else if (id == R.id.action_video_call) {
                CallActivity.startOutgoing(this, chatId, otherName, true);
            }
            return true;
        });
        statusView = findViewById(R.id.chat_status);
        bindHeader();
        if (!saved) findViewById(R.id.chat_header).setOnClickListener(v -> openContactInfo());

        adapter = new MessageAdapter(messages, chatId, user.getUid(), this);
        adapter.setOtherName(otherName);
        adapter.setShowTicks(!saved);
        adapter.setTextSizeSp(ChatSettingsActivity.textSizeSp(this));
        messageList = findViewById(R.id.messages);
        LinearLayoutManager layoutManager = new LinearLayoutManager(this);
        layoutManager.setStackFromEnd(true);
        messageList.setLayoutManager(layoutManager);
        messageList.setAdapter(adapter);
        new ItemTouchHelper(new SwipeToReply()).attachToRecyclerView(messageList);

        input = findViewById(R.id.message_input);
        sendButton = findViewById(R.id.send_button);
        emojiButton = findViewById(R.id.emoji_button);
        cameraButton = findViewById(R.id.camera_button);
        emojiPanel = findViewById(R.id.emoji_panel);
        emojiContainer = findViewById(R.id.emoji_container);
        StickerPanel.attach(findViewById(R.id.sticker_grid), this::sendSticker);
        findViewById(R.id.tab_emoji).setOnClickListener(v -> showStickerTab(false));
        findViewById(R.id.tab_stickers).setOnClickListener(v -> showStickerTab(true));
        setupEnterKey();
        input.addTextChangedListener(new TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {
            }

            @Override
            public void onTextChanged(CharSequence s, int start, int before, int count) {
            }

            @Override
            public void afterTextChanged(Editable s) {
                boolean hasText = !TextUtils.isEmpty(s.toString().trim());
                updateSendButton(hasText);
                onTyping(hasText);
            }
        });
        setupSendButton();
        View noteCamera = findViewById(R.id.video_note_camera);
        noteCamera.setOutlineProvider(new android.view.ViewOutlineProvider() {
            @Override
            public void getOutline(View v, android.graphics.Outline outline) {
                outline.setOval(0, 0, v.getWidth(), v.getHeight());
            }
        });
        noteCamera.setClipToOutline(true);
        findViewById(R.id.video_note_flip).setOnClickListener(v -> {
            if (noteRecorder != null && noteRecording) noteRecorder.flipCamera();
        });
        emojiButton.setOnClickListener(v -> toggleEmojiPanel());
        emojiPanel.setOnEmojiPickedListener(item -> {
            int start = Math.max(0, input.getSelectionStart());
            int end = Math.max(0, input.getSelectionEnd());
            input.getText().replace(Math.min(start, end), Math.max(start, end), item.getEmoji());
        });
        input.setOnClickListener(v -> hideEmojiPanel(false));
        findViewById(R.id.attach_button).setOnClickListener(v -> showAttachSheet());
        cameraButton.setOnClickListener(v -> openCamera());
        findViewById(R.id.reply_bar_close).setOnClickListener(v -> {
            if (editing != null) cancelEdit();
            else cancelReply();
        });
        if (savedInstanceState == null) {
            String draft = Drafts.get(this, chatId);
            if (!draft.isEmpty()) {
                input.setText(draft);
                input.setSelection(draft.length());
            }
        }

        closeEmojiPanel = new OnBackPressedCallback(false) {
            @Override
            public void handleOnBackPressed() {
                hideEmojiPanel(false);
            }
        };
        getOnBackPressedDispatcher().addCallback(this, closeEmojiPanel);
    }

    /** Chat Settings: text size, and Enter sends instead of adding a line when turned on. */
    private void setupEnterKey() {
        input.setTextSize(TypedValue.COMPLEX_UNIT_SP, ChatSettingsActivity.textSizeSp(this) + 1);
        if (!ChatSettingsActivity.enterSends(this)) return;
        input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
                | InputType.TYPE_TEXT_VARIATION_SHORT_MESSAGE);
        input.setImeOptions(EditorInfo.IME_ACTION_SEND);
        input.setHorizontallyScrolling(false);
        input.setMaxLines(6);
        input.setOnEditorActionListener((v, actionId, event) -> {
            boolean enter = event != null && event.getKeyCode() == KeyEvent.KEYCODE_ENTER
                    && event.getAction() == KeyEvent.ACTION_DOWN;
            if (actionId != EditorInfo.IME_ACTION_SEND && !enter) return false;
            sendCurrentText();
            return true;
        });
        input.setOnKeyListener((v, keyCode, event) -> {
            if (keyCode != KeyEvent.KEYCODE_ENTER || event.isShiftPressed()) return false;
            if (event.getAction() == KeyEvent.ACTION_DOWN) sendCurrentText();
            return true;
        });
    }

    private void sendCurrentText() {
        String text = input.getText().toString().trim();
        if (!text.isEmpty()) sendText(text);
    }

    private void bindHeader() {
        if (saved) {
            AvatarLoader.bindSaved(findViewById(R.id.avatar));
        } else {
            AvatarLoader.bind(findViewById(R.id.avatar), otherUid, otherName);
        }
        updateHeaderStatus();
    }

    private void openContactInfo() {
        startActivity(ContactInfoActivity.intent(this, chatId, otherName));
    }

    @Override
    protected void onStart() {
        super.onStart();
        if (user == null || chatRef == null) return;
        openChatId = chatId;
        shareTyping = PrivacySettingsActivity.shareTyping(this);
        TalkflowMessagingService.cancelChatNotification(this, chatId);
        VoicePlayer.setListener(this);
        VideoNotePlayer.setListener(this);
        // The network (or the settings) may have changed while away.
        adapter.setAutoDownload(DataStorageActivity.autoDownload(this, MediaRepository.KIND_PHOTO),
                DataStorageActivity.autoDownload(this, MediaRepository.KIND_VIDEO_NOTE));

        // Live messages: Firestore keeps a streaming connection open and pushes new
        // messages from either side as soon as they are written. Metadata changes tell us
        // when a pending message has reached the server (clock → tick).
        messagesListener = chatRef.collection(MESSAGES)
                .orderBy("createdAt")
                .limitToLast(MESSAGE_LIMIT)
                .addSnapshotListener(MetadataChanges.INCLUDE, (snapshot, e) -> {
                    if (e != null) {
                        Toast.makeText(this, authErrorMessage(this, e), Toast.LENGTH_LONG).show();
                        return;
                    }
                    if (snapshot == null) return;
                    messageDocs.clear();
                    messageDocs.addAll(snapshot.getDocuments());
                    messageDocs.sort((a, b) -> Long.compare(sentAt(a), sentAt(b)));
                    rebuildMessages();
                    announceGifts(!snapshot.getMetadata().isFromCache());
                });

        // The chat document carries unread counters (read ticks), delivered times (grey
        // double ticks), typing marks and when I cleared the chat.
        chatListener = chatRef.addSnapshotListener((doc, e) -> {
            if (doc == null || !doc.exists()) return;
            if (unreadCount(doc, user.getUid()) > 0) {
                chatRef.update(FieldPath.of("unread", user.getUid()), 0);
            }
            otherUnread = unreadCount(doc, otherUid);
            deliveredToOther = doc.getDate("delivered." + otherUid, DocumentSnapshot.ServerTimestampBehavior.ESTIMATE);
            clearedAt = doc.getDate("clearedAt." + user.getUid(), DocumentSnapshot.ServerTimestampBehavior.ESTIMATE);
            otherTyping = doc.getDate("typing." + otherUid, DocumentSnapshot.ServerTimestampBehavior.ESTIMATE);
            otherTypingText = doc.getString("typingText." + otherUid);
            chatDoc = doc;
            updateHeaderStatus();
            rebuildMessages();
        });

        if (!saved) otherUserListener = db.collection(USERS).document(otherUid).addSnapshotListener((doc, e) -> {
            if (doc == null || !doc.exists()) return;
            otherUserDoc = doc;
            String name = doc.getString("name");
            if (!TextUtils.isEmpty(name) && !name.equals(otherName)) {
                otherName = name;
                adapter.setOtherName(name);
            }
            AvatarLoader.noteVersion(otherUid, doc.getLong("photoVersion"));
            bindHeader();
        });
        handler.post(headerRefresh);
    }

    @Override
    protected void onPause() {
        // Saved here, not in onStop: the chat list is already drawn again by then. An unfinished
        // edit isn't a draft, its text belongs to a message that is already sent.
        if (input != null && editing == null) Drafts.set(this, chatId, input.getText().toString());
        super.onPause();
    }

    @Override
    protected void onStop() {
        if (chatId != null && chatId.equals(openChatId)) openChatId = null;
        handler.removeCallbacks(headerRefresh);
        if (messagesListener != null) messagesListener.remove();
        if (chatListener != null) chatListener.remove();
        if (otherUserListener != null) otherUserListener.remove();
        if (recorder.isRecording()) stopRecording(true);
        handler.removeCallbacks(startHold);
        holdPending = false;
        stopVideoNote(true);
        clearTyping();
        VoicePlayer.setListener(null);
        VoicePlayer.release();
        stopVideoNotePlayback(); // the enlarged circle shrinks back
        VideoNotePlayer.setListener(null);
        super.onStop();
    }

    // ---- Header: presence and typing ------------------------------------------------------

    private void updateHeaderStatus() {
        if (statusView == null) return;
        // The name carries the person's mood emoji while it lasts.
        Status mood = saved ? null : Status.from(otherUserDoc);
        ((TextView) findViewById(R.id.chat_name)).setText(
                mood == null || mood.emoji.isEmpty() ? otherName : otherName + " " + mood.emoji);
        if (saved) {
            statusView.setText(R.string.saved_messages_subtitle);
            return;
        }
        boolean typing = otherTyping != null
                && Math.abs(System.currentTimeMillis() - otherTyping.getTime()) < ChatListActivity.TYPING_FRESH_MS;
        TextView preview = findViewById(R.id.typing_preview);
        boolean showPreview = typing && !TextUtils.isEmpty(otherTypingText);
        if (showPreview) preview.setText(otherTypingText + "…");
        preview.setVisibility(showPreview ? View.VISIBLE : View.GONE);
        if (typing) {
            statusView.setText(R.string.status_typing);
            statusView.setTextColor(ContextCompat.getColor(this, R.color.tf_primary));
        } else {
            statusView.setText(Presence.formatStatus(this, otherUserDoc));
            statusView.setTextColor(ContextCompat.getColor(this, R.color.tf_toolbar_subtitle));
        }
    }

    private void onTyping(boolean hasText) {
        if (saved) return;
        if (!hasText) {
            clearTyping();
            return;
        }
        boolean share = shareTyping && editing == null;
        long wait = (share ? TYPING_TEXT_WRITE_MS : TYPING_WRITE_MS) - (System.currentTimeMillis() - lastTypingWrite);
        if (wait <= 0) {
            writeTyping();
        } else if (share) {
            // The preview must end up showing the last keys too, not only one write per interval.
            handler.removeCallbacks(typingFlush);
            handler.postDelayed(typingFlush, wait);
        }
    }

    /** Marks me as typing and, with the live preview on, shares the end of the text so far. */
    private void writeTyping() {
        handler.removeCallbacks(typingFlush);
        if (chatRef == null || user == null || input == null) return;
        String text = input.getText().toString().trim();
        if (text.isEmpty()) return;
        lastTypingWrite = System.currentTimeMillis();
        FieldPath typing = FieldPath.of("typing", user.getUid());
        if (!shareTyping || editing != null) {
            chatRef.update(typing, FieldValue.serverTimestamp());
            return;
        }
        if (text.length() > TYPING_TEXT_MAX) {
            text = text.substring(text.length() - TYPING_TEXT_MAX);
            if (Character.isLowSurrogate(text.charAt(0))) text = text.substring(1); // half an emoji
        }
        chatRef.update(typing, FieldValue.serverTimestamp(), FieldPath.of("typingText", user.getUid()), text);
    }

    private void clearTyping() {
        handler.removeCallbacks(typingFlush);
        if (lastTypingWrite == 0 || chatRef == null || user == null) return;
        lastTypingWrite = 0;
        chatRef.update(FieldPath.of("typing", user.getUid()), FieldValue.delete(),
                FieldPath.of("typingText", user.getUid()), FieldValue.delete());
    }

    // ---- Message list ---------------------------------------------------------------------

    /** Turns message documents into rows with date separators, grouping and ticks. */
    @SuppressWarnings("unchecked")
    private void rebuildMessages() {
        if (user == null) return;
        String me = user.getUid();
        int oldCount = messages.size();
        List<Message> rows = new ArrayList<>();
        Calendar lastDay = null;
        // My last `otherUnread` messages have not been seen yet; earlier ones have.
        int myMessagesFromEnd = 0;
        boolean[] readFlags = new boolean[messageDocs.size()];
        for (int i = messageDocs.size() - 1; i >= 0; i--) {
            if (me.equals(messageDocs.get(i).getString("senderId"))) {
                myMessagesFromEnd++;
                readFlags[i] = myMessagesFromEnd > otherUnread;
            }
        }
        lastMessageId = messageDocs.isEmpty() ? null : messageDocs.get(messageDocs.size() - 1).getId();
        int previousType = Message.DATE;
        for (int i = 0; i < messageDocs.size(); i++) {
            DocumentSnapshot doc = messageDocs.get(i);
            Date date = doc.getDate("createdAt", DocumentSnapshot.ServerTimestampBehavior.ESTIMATE);
            if (date == null) date = new Date();
            if (clearedAt != null && !date.after(clearedAt)) continue;
            List<String> deletedFor = (List<String>) doc.get("deletedFor");
            if (deletedFor != null && deletedFor.contains(me)) continue;

            Calendar day = Calendar.getInstance();
            day.setTime(date);
            if (lastDay == null || !sameDay(lastDay, day)) {
                rows.add(Message.date(formatDay(date)));
                lastDay = day;
                previousType = Message.DATE;
            }
            boolean mine = me.equals(doc.getString("senderId"));
            Message m = fromDoc(doc, mine ? Message.OUT : Message.IN, date);
            if (mine) {
                if (doc.getMetadata().hasPendingWrites()) {
                    m.status = Message.PENDING;
                } else if (readFlags[i]) {
                    m.status = Message.READ;
                } else if (deliveredToOther != null && !date.after(deliveredToOther)) {
                    m.status = Message.DELIVERED;
                } else {
                    m.status = Message.SENT;
                }
            }
            // Like WhatsApp, only the first bubble of a run from the same sender gets a tail.
            m.firstInGroup = m.type != previousType;
            previousType = m.type;
            rows.add(m);
        }
        messages.clear();
        messages.addAll(rows);
        adapter.notifyDataSetChanged();
        if (messages.size() > oldCount) {
            messageList.scrollToPosition(messages.size() - 1);
        }
    }

    @SuppressWarnings("unchecked")
    private static Message fromDoc(DocumentSnapshot doc, int type, Date date) {
        Message m = new Message(type);
        m.id = doc.getId();
        m.senderId = doc.getString("senderId");
        String kind = doc.getString("type");
        m.kind = kind == null ? Message.TEXT : kind;
        m.text = doc.getString("text");
        m.time = TIME_FORMAT.get().format(date);
        m.deleted = Boolean.TRUE.equals(doc.getBoolean("deleted"));
        m.mediaId = doc.getString("mediaId");
        m.width = intOf(doc.getLong("width"));
        m.height = intOf(doc.getLong("height"));
        Long duration = doc.getLong("durationMs");
        m.durationMs = duration == null ? 0 : duration;
        m.fileName = doc.getString("fileName");
        Long size = doc.getLong("fileSize");
        m.fileSize = size == null ? 0 : size;
        m.mimeType = doc.getString("mimeType");
        m.mediaParts = intOf(doc.getLong("mediaParts"));
        Object reactions = doc.get("reactions");
        if (reactions instanceof Map) {
            for (Map.Entry<String, Object> entry : ((Map<String, Object>) reactions).entrySet()) {
                if (entry.getValue() instanceof String) m.reactions.put(entry.getKey(), (String) entry.getValue());
            }
        }
        m.callStatus = doc.getString("callStatus");
        m.gift = doc.getString("gift");
        m.video = Boolean.TRUE.equals(doc.getBoolean("video"));
        m.forwarded = Boolean.TRUE.equals(doc.getBoolean("forwarded"));
        m.edited = Boolean.TRUE.equals(doc.getBoolean("edited"));
        Map<String, Object> reply = (Map<String, Object>) doc.get("replyTo");
        if (reply != null && reply.get("id") != null) {
            m.replyId = String.valueOf(reply.get("id"));
            m.replySenderId = reply.get("senderId") == null ? null : String.valueOf(reply.get("senderId"));
            m.replyText = reply.get("text") == null ? "" : String.valueOf(reply.get("text"));
        }
        Map<String, Object> story = (Map<String, Object>) doc.get("story");
        if (story != null && story.get("id") != null && story.get("ownerId") != null) {
            m.storyId = String.valueOf(story.get("id"));
            m.storyOwnerId = String.valueOf(story.get("ownerId"));
            m.storyText = story.get("text") == null ? "" : String.valueOf(story.get("text"));
        }
        return m;
    }

    private static int intOf(@Nullable Long value) {
        return value == null ? 0 : value.intValue();
    }

    // ---- Sending --------------------------------------------------------------------------

    private void updateSendButton(boolean hasText) {
        if (noteLocked) {
            sendButton.setImageResource(R.drawable.ic_send);
            sendButton.setContentDescription(getString(R.string.send));
            return;
        }
        int icon = hasText ? R.drawable.ic_send : videoMode ? R.drawable.ic_videocam : R.drawable.ic_mic;
        sendButton.setImageResource(icon);
        sendButton.setContentDescription(getString(hasText ? R.string.send
                : videoMode ? R.string.record_video_note : R.string.record_voice));
        cameraButton.setVisibility(hasText ? View.GONE : View.VISIBLE);
    }

    /**
     * Tap sends text. With an empty field, like Telegram: a tap switches between voice and
     * video circle, press and hold records (slide left to cancel; for circles, slide up to lock).
     */
    @SuppressLint("ClickableViewAccessibility")
    private void setupSendButton() {
        videoMode = getPreferences(MODE_PRIVATE).getBoolean(PREF_VIDEO_MODE, false);
        updateSendButton(false);
        sendButton.setOnClickListener(v -> {
            if (noteLocked) {
                stopVideoNote(false); // locked circle: the send button sends it
                return;
            }
            String text = input.getText().toString().trim();
            if (!text.isEmpty()) sendText(text); // empty: the touch listener handled recording
        });
        int cancelDistance = dp(this, 120);
        int lockDistance = dp(this, 90);
        sendButton.setOnTouchListener((v, event) -> {
            boolean hasText = !TextUtils.isEmpty(input.getText().toString().trim());
            boolean recording = recorder.isRecording() || noteRecording;
            if (noteLocked || (hasText && !recording)) return false; // normal click
            switch (event.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    recordStartX = event.getRawX();
                    recordStartY = event.getRawY();
                    holdPending = true;
                    handler.postDelayed(startHold, HOLD_DELAY_MS);
                    return true;
                case MotionEvent.ACTION_MOVE:
                    if (recording) {
                        float dx = event.getRawX() - recordStartX;
                        float dy = event.getRawY() - recordStartY;
                        View hint = findViewById(R.id.recording_hint);
                        hint.setTranslationX(Math.min(0, dx / 2));
                        if (dx < -cancelDistance) {
                            v.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
                            if (noteRecording) {
                                stopVideoNote(true);
                            } else {
                                stopRecording(true);
                            }
                        } else if (noteRecording && dy < -lockDistance) {
                            lockVideoNote();
                        }
                    }
                    return true;
                case MotionEvent.ACTION_UP:
                    if (holdPending) {
                        // A short tap: switch between voice message and video circle.
                        handler.removeCallbacks(startHold);
                        holdPending = false;
                        toggleRecordMode();
                    } else if (recorder.isRecording()) {
                        stopRecording(false);
                    } else if (noteRecording && !noteLocked) {
                        stopVideoNote(false);
                    }
                    v.performClick();
                    return true;
                case MotionEvent.ACTION_CANCEL:
                    handler.removeCallbacks(startHold);
                    holdPending = false;
                    if (recorder.isRecording()) stopRecording(true);
                    if (noteRecording && !noteLocked) stopVideoNote(true);
                    return true;
                default:
                    return true;
            }
        });
    }

    /** The finger stayed down: start recording in the current mode, asking for permissions first. */
    private final Runnable startHold = () -> {
        holdPending = false;
        if (videoMode) {
            if (!VideoNoteRecorder.hasPermissions(this)) {
                videoPermissions.launch(new String[]{Manifest.permission.CAMERA, Manifest.permission.RECORD_AUDIO});
                return;
            }
            startVideoNote();
        } else {
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO)
                    != PackageManager.PERMISSION_GRANTED) {
                micPermission.launch(Manifest.permission.RECORD_AUDIO);
                return;
            }
            startRecording();
        }
    };

    private void toggleRecordMode() {
        videoMode = !videoMode;
        getPreferences(MODE_PRIVATE).edit().putBoolean(PREF_VIDEO_MODE, videoMode).apply();
        sendButton.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY);
        updateSendButton(false);
        Toast.makeText(this, videoMode ? R.string.hold_to_record_video : R.string.hold_to_record,
                Toast.LENGTH_SHORT).show();
    }

    // ---- Video circles --------------------------------------------------------------------

    private void startVideoNote() {
        VoicePlayer.release();
        stopVideoNotePlayback();
        if (noteRecorder == null) {
            noteRecorder = new VideoNoteRecorder(this, findViewById(R.id.video_note_preview), this::onVideoNoteRecorded);
        }
        noteRecording = true;
        noteLocked = false;
        sendButton.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY);
        sendButton.setScaleX(1.25f);
        sendButton.setScaleY(1.25f);
        ((ImageView) findViewById(R.id.recording_dot)).setImageResource(R.drawable.ic_videocam);
        ((TextView) findViewById(R.id.recording_time)).setText(MediaRepository.formatDuration(0));
        TextView hint = findViewById(R.id.recording_hint);
        hint.setText(R.string.slide_to_cancel);
        hint.setTranslationX(0);
        hint.setOnClickListener(null);
        hint.setClickable(false);
        ((com.google.android.material.progressindicator.CircularProgressIndicator)
                findViewById(R.id.video_note_record_progress)).setProgressCompat(0, false);
        findViewById(R.id.video_note_lock).setVisibility(View.VISIBLE);
        findViewById(R.id.video_note_overlay).setVisibility(View.VISIBLE);
        findViewById(R.id.recording_bar).setVisibility(View.VISIBLE);
        findViewById(R.id.composer).setVisibility(View.INVISIBLE);
        hideEmojiPanel(false);
        WindowCompat.getInsetsController(getWindow(), input).hide(WindowInsetsCompat.Type.ime());
        VideoNoteRecorder r = noteRecorder;
        r.open(() -> {
            if (noteRecording && !r.isRecording()) r.start();
        });
        handler.post(videoNoteTick);
    }

    /** Slid up: keep recording hands-free; the send button sends, "Cancel" discards. */
    private void lockVideoNote() {
        if (noteLocked) return;
        noteLocked = true;
        sendButton.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
        sendButton.setScaleX(1f);
        sendButton.setScaleY(1f);
        findViewById(R.id.video_note_lock).setVisibility(View.GONE);
        TextView hint = findViewById(R.id.recording_hint);
        hint.setTranslationX(0);
        hint.setText(R.string.cancel);
        hint.setTextColor(ContextCompat.getColor(this, R.color.tf_primary));
        hint.setOnClickListener(v -> stopVideoNote(true));
        updateSendButton(false);
    }

    private void stopVideoNote(boolean cancel) {
        if (!noteRecording) return;
        resetVideoNoteUi();
        if (noteRecorder != null) noteRecorder.stop(cancel);
    }

    private void resetVideoNoteUi() {
        noteRecording = false;
        noteLocked = false;
        handler.removeCallbacks(videoNoteTick);
        sendButton.setScaleX(1f);
        sendButton.setScaleY(1f);
        TextView hint = findViewById(R.id.recording_hint);
        hint.setText(R.string.slide_to_cancel);
        hint.setTextColor(ContextCompat.getColor(this, R.color.tf_text_secondary));
        hint.setOnClickListener(null);
        hint.setClickable(false);
        ((ImageView) findViewById(R.id.recording_dot)).setImageResource(R.drawable.ic_mic);
        findViewById(R.id.video_note_overlay).setVisibility(View.GONE);
        findViewById(R.id.recording_bar).setVisibility(View.GONE);
        findViewById(R.id.composer).setVisibility(View.VISIBLE);
        updateSendButton(!TextUtils.isEmpty(input.getText().toString().trim()));
    }

    /** From {@link VideoNoteRecorder}: sends the circle, unless it was cancelled or too short. */
    private void onVideoNoteRecorded(@Nullable File file, long durationMs, boolean tooShort) {
        if (noteRecording) resetVideoNoteUi(); // stopped by itself at the 30 s limit
        if (file == null) {
            if (tooShort) Toast.makeText(this, R.string.hold_to_record_video, Toast.LENGTH_SHORT).show();
            return;
        }
        MediaRepository.IO.execute(() -> {
            try {
                byte[] bytes = MediaRepository.readFile(file);
                //noinspection ResultOfMethodCallIgnored
                file.delete();
                if (bytes.length > MediaRepository.MAX_SPLIT_BYTES) {
                    handler.post(() -> Toast.makeText(this, getString(R.string.error_file_too_large,
                            MediaRepository.formatSize(MediaRepository.MAX_SPLIT_BYTES)), Toast.LENGTH_LONG).show());
                    return;
                }
                handler.post(() -> {
                    Map<String, Object> fields = new HashMap<>();
                    fields.put("type", Message.VIDEO_NOTE);
                    fields.put("text", "");
                    fields.put("durationMs", durationMs);
                    commit(fields, getString(R.string.preview_video_note,
                            MediaRepository.formatDuration(durationMs)), bytes);
                });
            } catch (Exception e) {
                handler.post(() -> Toast.makeText(this, R.string.error_recording, Toast.LENGTH_SHORT).show());
            }
        });
    }

    private final Runnable videoNoteTick = new Runnable() {
        @Override
        public void run() {
            if (!noteRecording || noteRecorder == null) return;
            long elapsed = noteRecorder.elapsedMs();
            ((TextView) findViewById(R.id.recording_time)).setText(MediaRepository.formatDuration(elapsed));
            ((com.google.android.material.progressindicator.CircularProgressIndicator)
                    findViewById(R.id.video_note_record_progress)).setProgressCompat(
                    (int) Math.min(1000, elapsed * 1000 / VideoNoteRecorder.MAX_MS), false);
            View dot = findViewById(R.id.recording_dot);
            dot.setAlpha(elapsed / 500 % 2 == 0 ? 1f : 0.3f);
            handler.postDelayed(this, 50);
        }
    };

    private void stopVideoNotePlayback() {
        String playing = VideoNotePlayer.currentId();
        VideoNotePlayer.release();
        if (playing != null) onVideoNoteChanged(playing);
    }

    private void startRecording() {
        VoicePlayer.release();
        stopVideoNotePlayback();
        recordCancelled = false;
        if (!recorder.start(this, () -> stopRecording(false))) {
            Toast.makeText(this, R.string.error_recording, Toast.LENGTH_SHORT).show();
            return;
        }
        sendButton.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY);
        sendButton.setScaleX(1.25f);
        sendButton.setScaleY(1.25f);
        findViewById(R.id.recording_hint).setTranslationX(0);
        findViewById(R.id.recording_bar).setVisibility(View.VISIBLE);
        findViewById(R.id.composer).setVisibility(View.INVISIBLE);
        handler.post(recordingTick);
    }

    private void stopRecording(boolean cancel) {
        if (recordCancelled) return;
        recordCancelled = cancel;
        handler.removeCallbacks(recordingTick);
        sendButton.setScaleX(1f);
        sendButton.setScaleY(1f);
        findViewById(R.id.recording_bar).setVisibility(View.GONE);
        findViewById(R.id.composer).setVisibility(View.VISIBLE);
        long duration = recorder.elapsedMs();
        if (cancel) {
            recorder.cancel();
            return;
        }
        File file = recorder.stop();
        if (file == null) {
            Toast.makeText(this, R.string.hold_to_record, Toast.LENGTH_SHORT).show();
            return;
        }
        MediaRepository.IO.execute(() -> {
            try {
                byte[] bytes = MediaRepository.readFile(file);
                //noinspection ResultOfMethodCallIgnored
                file.delete();
                handler.post(() -> {
                    Map<String, Object> fields = new HashMap<>();
                    fields.put("type", Message.VOICE);
                    fields.put("text", "");
                    fields.put("durationMs", duration);
                    commit(fields, getString(R.string.preview_voice, MediaRepository.formatDuration(duration)), bytes);
                });
            } catch (Exception e) {
                handler.post(() -> Toast.makeText(this, R.string.error_recording, Toast.LENGTH_SHORT).show());
            }
        });
    }

    private void sendText(String text) {
        if (editing != null) {
            saveEdit(editing, text);
            return;
        }
        Map<String, Object> fields = new HashMap<>();
        fields.put("type", Message.TEXT);
        fields.put("text", text);
        commit(fields, text, null);
        input.setText("");
    }

    /**
     * Replaces the text of my message and marks it edited. The chat preview follows when it
     * is the latest message; the time and unread counter don't, so nobody is notified again.
     */
    private void saveEdit(Message m, String text) {
        cancelEdit();
        if (text.equals(m.text)) return;
        Map<String, Object> updates = new HashMap<>();
        updates.put("text", text);
        updates.put("edited", true);
        WriteBatch batch = db.batch();
        batch.update(chatRef.collection(MESSAGES).document(m.id), updates);
        if (m.id.equals(lastMessageId)) batch.update(chatRef, "lastMessage", text);
        batch.commit().addOnFailureListener(e ->
                Toast.makeText(this, authErrorMessage(this, e), Toast.LENGTH_LONG).show());
    }

    /**
     * Writes the message (and its media bytes, if any) and updates the chat preview in one
     * batch. The message shows up instantly from the local cache and syncs when online.
     */
    private void commit(Map<String, Object> fields, String preview, @Nullable byte[] media) {
        if (editing != null) cancelEdit(); // a photo or recording sent while editing
        Map<String, Object> reply = null;
        if (replyingTo != null) {
            reply = new HashMap<>();
            reply.put("id", replyingTo.id);
            reply.put("senderId", replyingTo.senderId);
            reply.put("text", snippet(replyingTo));
        }
        MessageSender.send(this, chatRef, user.getUid(), otherUid, fields, preview, media, reply)
                .addOnFailureListener(e -> Toast.makeText(this, authErrorMessage(this, e), Toast.LENGTH_LONG).show());
        if (!saved) ChatStats.noteSent(chatRef, chatDoc, user.getUid(), otherUid);
        lastTypingWrite = 0;
        cancelReply();
    }

    /** Copies a message (and its media) into my Saved Messages. */
    private void saveToSavedMessages(Message m) {
        String me = user.getUid();
        copyTo(m, chatIdFor(me, me), me, false,
                () -> Toast.makeText(this, R.string.saved_to_saved_messages, Toast.LENGTH_SHORT).show());
    }

    /** Lets me pick a chat and sends a copy of the message there, marked as forwarded. */
    private void forward(Message m) {
        ForwardSheet.show(this, user.getUid(), chat -> copyTo(m, chat.id, chat.otherUid, true,
                () -> Toast.makeText(this, getString(R.string.forwarded_to, chat.name), Toast.LENGTH_SHORT).show()));
    }

    /**
     * Sends a copy of a message to another chat. Media is uploaded again, because the bytes
     * of a chat can only be read by its members.
     */
    private void copyTo(Message m, String targetChatId, String targetUid, boolean forwarded, Runnable done) {
        String me = user.getUid();
        DocumentReference targetRef = db.collection(CHATS).document(targetChatId);
        Map<String, Object> fields = new HashMap<>();
        if (forwarded) fields.put("forwarded", true);
        fields.put("type", m.kind);
        fields.put("text", m.hasText() ? m.text : "");
        if (m.width > 0) fields.put("width", m.width);
        if (m.height > 0) fields.put("height", m.height);
        if (m.durationMs > 0) fields.put("durationMs", m.durationMs);
        if (m.fileName != null) fields.put("fileName", m.fileName);
        if (m.fileSize > 0) fields.put("fileSize", m.fileSize);
        if (m.mimeType != null) fields.put("mimeType", m.mimeType);
        String preview = snippet(m);
        if (m.mediaId == null) {
            MessageSender.send(this, targetRef, me, targetUid, fields, preview, null, null);
            done.run();
            return;
        }
        MediaRepository.load(this, chatId, m.mediaId,
                m.kind == null ? MediaRepository.KIND_FILE : m.kind, bytes -> {
            if (bytes == null) {
                Toast.makeText(this, R.string.error_file, Toast.LENGTH_LONG).show();
                return;
            }
            MessageSender.send(this, targetRef, me, targetUid, fields, preview, bytes, null);
            done.run();
        });
    }

    /** One-line description of a message for replies and previews. */
    private String snippet(Message m) {
        String text = m.hasText() ? m.text : "";
        String label;
        switch (m.kind) {
            case Message.IMAGE:
                label = text.isEmpty() ? getString(R.string.preview_photo) : "📷 " + text;
                break;
            case Message.VOICE:
                label = getString(R.string.preview_voice, MediaRepository.formatDuration(m.durationMs));
                break;
            case Message.FILE:
                label = "📄 " + (m.fileName == null ? getString(R.string.attach_document) : m.fileName);
                break;
            case Message.CALL:
                label = getString(m.video ? R.string.preview_video_call : R.string.preview_voice_call);
                break;
            case Message.VIDEO_NOTE:
                label = getString(R.string.preview_video_note, MediaRepository.formatDuration(m.durationMs));
                break;
            case Message.GIFT:
                label = Gifts.preview(this, GiftCatalog.find(m.gift));
                break;
            default:
                label = text;
        }
        return label.length() > REPLY_SNIPPET ? label.substring(0, REPLY_SNIPPET) + "…" : label;
    }

    // ---- Attachments ----------------------------------------------------------------------

    private void showAttachSheet() {
        BottomSheetDialog sheet = new BottomSheetDialog(this);
        View view = getLayoutInflater().inflate(R.layout.sheet_attach, (ViewGroup) null, false);
        view.findViewById(R.id.attach_gallery).setOnClickListener(v -> {
            sheet.dismiss();
            pickImage.launch(new PickVisualMediaRequest.Builder()
                    .setMediaType(ActivityResultContracts.PickVisualMedia.ImageOnly.INSTANCE).build());
        });
        view.findViewById(R.id.attach_camera).setOnClickListener(v -> {
            sheet.dismiss();
            openCamera();
        });
        view.findViewById(R.id.attach_document).setOnClickListener(v -> {
            sheet.dismiss();
            pickDocument.launch(new String[]{"*/*"});
        });
        View gift = view.findViewById(R.id.attach_gift);
        gift.setVisibility(saved ? View.GONE : View.VISIBLE); // nobody to give to in Saved Messages
        gift.setOnClickListener(v -> {
            sheet.dismiss();
            chooseGift();
        });
        sheet.setContentView(view);
        sheet.show();
    }

    private void openCamera() {
        File dir = new File(getCacheDir(), "camera");
        //noinspection ResultOfMethodCallIgnored
        dir.mkdirs();
        File file = new File(dir, "photo_" + System.currentTimeMillis() + ".jpg");
        cameraUri = FileProvider.getUriForFile(this, getPackageName() + ".files", file);
        try {
            takePicture.launch(cameraUri);
        } catch (ActivityNotFoundException e) {
            Toast.makeText(this, R.string.error_no_camera, Toast.LENGTH_SHORT).show();
        }
    }

    /** Compresses the picked photo, then asks for an optional caption before sending. */
    private void prepareImage(Uri uri) {
        Context app = getApplicationContext();
        MediaRepository.IO.execute(() -> {
            try {
                MediaRepository.Image image = MediaRepository.compressImage(app, uri);
                handler.post(() -> confirmImage(image));
            } catch (Exception e) {
                handler.post(() -> Toast.makeText(this, R.string.error_image, Toast.LENGTH_LONG).show());
            }
        });
    }

    private void confirmImage(MediaRepository.Image image) {
        if (isFinishing()) return;
        ImageView preview = new ImageView(this);
        preview.setAdjustViewBounds(true);
        preview.setMaxHeight(dp(this, 320));
        preview.setScaleType(ImageView.ScaleType.FIT_CENTER);
        preview.setImageBitmap(MediaRepository.decodeBytes(image.bytes, 1024));
        TextInputLayout captionLayout = new TextInputLayout(this);
        captionLayout.setHint(getString(R.string.add_caption));
        TextInputEditText caption = new TextInputEditText(captionLayout.getContext());
        caption.setInputType(android.text.InputType.TYPE_CLASS_TEXT
                | android.text.InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
                | android.text.InputType.TYPE_TEXT_FLAG_MULTI_LINE);
        caption.setMaxLines(4);
        caption.setText(input.getText());
        captionLayout.addView(caption);

        android.widget.LinearLayout container = new android.widget.LinearLayout(this);
        container.setOrientation(android.widget.LinearLayout.VERTICAL);
        int pad = dp(this, 20);
        container.setPadding(pad, pad / 2, pad, 0);
        container.addView(preview);
        android.widget.LinearLayout.LayoutParams params = new android.widget.LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        params.topMargin = pad / 2;
        container.addView(captionLayout, params);

        new MaterialAlertDialogBuilder(this)
                .setTitle(R.string.send_photo)
                .setView(container)
                .setNegativeButton(R.string.cancel, null)
                .setPositiveButton(R.string.send, (d, which) -> {
                    String text = caption.getText() == null ? "" : caption.getText().toString().trim();
                    Map<String, Object> fields = new HashMap<>();
                    fields.put("type", Message.IMAGE);
                    fields.put("text", text);
                    fields.put("width", image.width);
                    fields.put("height", image.height);
                    commit(fields, text.isEmpty() ? getString(R.string.preview_photo) : "📷 " + text, image.bytes);
                    input.setText("");
                })
                .show();
    }

    private void sendDocument(Uri uri) {
        Context app = getApplicationContext();
        String name = MediaRepository.displayName(app, uri);
        String mime = getContentResolver().getType(uri);
        MediaRepository.IO.execute(() -> {
            try {
                byte[] bytes = MediaRepository.readBytes(app, uri, MediaRepository.MAX_BYTES);
                handler.post(() -> {
                    Map<String, Object> fields = new HashMap<>();
                    fields.put("type", Message.FILE);
                    fields.put("text", "");
                    fields.put("fileName", name);
                    fields.put("fileSize", (long) bytes.length);
                    fields.put("mimeType", mime == null ? "application/octet-stream" : mime);
                    commit(fields, "📄 " + name, bytes);
                });
            } catch (MediaRepository.TooLargeException e) {
                handler.post(() -> Toast.makeText(this, getString(R.string.error_file_too_large,
                        MediaRepository.formatSize(MediaRepository.MAX_BYTES)), Toast.LENGTH_LONG).show());
            } catch (Exception e) {
                handler.post(() -> Toast.makeText(this, R.string.error_file, Toast.LENGTH_LONG).show());
            }
        });
    }

    // ---- Emoji panel ----------------------------------------------------------------------

    @Override
    protected void onKeyboardInsets(int height) {
        if (height > 0) {
            keyboardHeight = height;
            // The keyboard came back (e.g. the field was tapped): it replaces the emoji panel.
            if (emojiContainer != null && emojiContainer.getVisibility() == View.VISIBLE) hideEmojiPanel(false);
        }
    }

    private void toggleEmojiPanel() {
        if (emojiContainer.getVisibility() == View.VISIBLE) {
            hideEmojiPanel(true);
        } else {
            ViewGroup.LayoutParams params = emojiContainer.getLayoutParams();
            params.height = keyboardHeight > 0 ? keyboardHeight : dp(this, 280);
            emojiContainer.setLayoutParams(params);
            emojiContainer.setVisibility(View.VISIBLE);
            WindowCompat.getInsetsController(getWindow(), input).hide(WindowInsetsCompat.Type.ime());
            emojiButton.setImageResource(R.drawable.ic_keyboard);
            emojiButton.setContentDescription(getString(R.string.keyboard));
            closeEmojiPanel.setEnabled(true);
        }
    }

    private void hideEmojiPanel(boolean showKeyboard) {
        if (emojiContainer.getVisibility() != View.VISIBLE) return;
        emojiContainer.setVisibility(View.GONE);
        emojiButton.setImageResource(R.drawable.ic_emoji);
        emojiButton.setContentDescription(getString(R.string.emoji));
        closeEmojiPanel.setEnabled(false);
        if (showKeyboard) {
            input.requestFocus();
            WindowCompat.getInsetsController(getWindow(), input).show(WindowInsetsCompat.Type.ime());
        }
    }

    private void showStickerTab(boolean stickers) {
        emojiPanel.setVisibility(stickers ? View.GONE : View.VISIBLE);
        findViewById(R.id.sticker_grid).setVisibility(stickers ? View.VISIBLE : View.GONE);
        int on = ContextCompat.getColor(this, R.color.tf_primary);
        int off = ContextCompat.getColor(this, R.color.tf_text_secondary);
        ((TextView) findViewById(R.id.tab_emoji)).setTextColor(stickers ? off : on);
        ((TextView) findViewById(R.id.tab_stickers)).setTextColor(stickers ? on : off);
    }

    // ---- Gifts and stickers ---------------------------------------------------------------

    /** A sticker is sent at a tap; what is typed in the field stays there. */
    private void sendSticker(String sticker) {
        Map<String, Object> fields = new HashMap<>();
        fields.put("type", Message.STICKER);
        fields.put("text", sticker);
        commit(fields, sticker, null);
    }

    private void chooseGift() {
        GiftSheet.show(this, user.getUid(), otherName, (gift, note) -> {
            if (editing != null) cancelEdit();
            Gifts.send(this, chatRef, user.getUid(), myName(user), otherUid, gift, note)
                    .addOnFailureListener(e ->
                            Toast.makeText(this, authErrorMessage(this, e), Toast.LENGTH_LONG).show());
            ChatStats.noteSent(chatRef, chatDoc, user.getUid(), otherUid);
            lastTypingWrite = 0;
            GiftEffects.play(this, gift, getString(R.string.gift_sent_to, otherName));
        });
    }

    @Override
    public void onGiftClick(Message m) {
        GiftEffects.play(this, GiftCatalog.find(m.gift), m.hasText() ? m.text : null);
    }

    /**
     * Opens a gift that has just arrived. Gifts that were already in the chat when it was
     * opened are only remembered, and so is everything until the server has answered once
     * (the cache alone may be missing old gifts, which would then look new).
     */
    private void announceGifts(boolean fromServer) {
        Message arrived = null;
        for (Message m : messages) {
            if (m.type != Message.IN || m.deleted || m.id == null || !Message.GIFT.equals(m.kind)) continue;
            if (knownGifts.add(m.id) && giftsPrimed) arrived = m;
        }
        if (fromServer) giftsPrimed = true;
        if (arrived != null) onGiftClick(arrived);
    }

    // ---- Message actions ------------------------------------------------------------------

    @Override
    public void onMessageLongPress(Message m, View anchor) {
        boolean call = Message.CALL.equals(m.kind);
        // A gift belongs to this chat and this person: it can't be passed on.
        boolean fixed = call || Message.GIFT.equals(m.kind);
        MessageActions.Options options = new MessageActions.Options();
        options.outgoing = m.type == Message.OUT;
        options.canReact = !m.deleted && m.id != null;
        options.canReply = !m.deleted && !call;
        options.canEdit = options.outgoing && !m.deleted && m.id != null
                && Message.TEXT.equals(m.kind) && m.status != Message.PENDING;
        options.canForward = !m.deleted && !fixed;
        options.canCopy = !m.deleted && m.hasText();
        options.canSave = !m.deleted && !saved && !fixed;
        options.myReaction = m.reactions.get(user.getUid());
        anchor.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
        MessageActions.show(this, anchor, options, new MessageActions.Callback() {
            @Override
            public void onReact(String emoji) {
                react(m, emoji);
            }

            @Override
            public void onReply() {
                startReply(m);
            }

            @Override
            public void onEdit() {
                startEdit(m);
            }

            @Override
            public void onForward() {
                forward(m);
            }

            @Override
            public void onCopy() {
                ClipboardManager clipboard = getSystemService(ClipboardManager.class);
                clipboard.setPrimaryClip(ClipData.newPlainText(getString(R.string.app_name), m.text));
                Toast.makeText(ChatActivity.this, R.string.copied, Toast.LENGTH_SHORT).show();
            }

            @Override
            public void onSave() {
                saveToSavedMessages(m);
            }

            @Override
            public void onDelete() {
                confirmDelete(m);
            }
        });
    }

    @Override
    public void onReactionClick(Message m, String emoji) {
        react(m, emoji);
    }

    @Override
    public void onMessageDoubleTap(Message m) {
        react(m, MessageActions.DOUBLE_TAP);
    }

    /**
     * Sets my reaction (one per person), or removes it when it is the same emoji. Reacting to
     * the other person's message also records it on the chat so they get notified.
     */
    private void react(Message m, String emoji) {
        if (m.deleted || m.id == null) return;
        String me = user.getUid();
        boolean remove = emoji.equals(m.reactions.get(me));
        WriteBatch batch = db.batch();
        batch.update(chatRef.collection(MESSAGES).document(m.id),
                FieldPath.of("reactions", me), remove ? FieldValue.delete() : emoji);
        if (!remove && !saved && !me.equals(m.senderId)) {
            Map<String, Object> reaction = new HashMap<>();
            reaction.put("by", me);
            reaction.put("emoji", emoji);
            reaction.put("messageId", m.id);
            reaction.put("text", snippet(m));
            reaction.put("at", FieldValue.serverTimestamp());
            batch.update(chatRef, "reaction", reaction);
            Achievements.add(batch, me, AchievementCatalog.REACTIONS);
        }
        if (!remove) adapter.animateReaction(m.id);
        messageList.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY);
        batch.commit().addOnFailureListener(e ->
                Toast.makeText(this, authErrorMessage(this, e), Toast.LENGTH_LONG).show());
    }

    private void startReply(Message m) {
        if (m.deleted || m.id == null) return;
        if (editing != null) cancelEdit();
        replyingTo = m;
        findViewById(R.id.reply_bar).setVisibility(View.VISIBLE);
        ((TextView) findViewById(R.id.reply_bar_name)).setText(user.getUid().equals(m.senderId)
                ? getString(R.string.notification_you) : otherName);
        ((TextView) findViewById(R.id.reply_bar_text)).setText(snippet(m));
        input.requestFocus();
        if (emojiContainer.getVisibility() != View.VISIBLE) {
            WindowCompat.getInsetsController(getWindow(), input).show(WindowInsetsCompat.Type.ime());
        }
    }

    private void cancelReply() {
        replyingTo = null;
        findViewById(R.id.reply_bar).setVisibility(View.GONE);
    }

    /** Puts my message's text in the composer; the send button then saves it instead of sending. */
    private void startEdit(Message m) {
        if (m.deleted || m.id == null) return;
        cancelReply();
        if (editing == null) Drafts.set(this, chatId, input.getText().toString()); // comes back afterwards
        editing = m;
        findViewById(R.id.reply_bar).setVisibility(View.VISIBLE);
        ((TextView) findViewById(R.id.reply_bar_name)).setText(R.string.edit_message);
        ((TextView) findViewById(R.id.reply_bar_text)).setText(snippet(m));
        findViewById(R.id.reply_bar_close).setContentDescription(getString(R.string.cancel_edit));
        input.setText(m.text);
        input.setSelection(input.length());
        input.requestFocus();
        if (emojiContainer.getVisibility() != View.VISIBLE) {
            WindowCompat.getInsetsController(getWindow(), input).show(WindowInsetsCompat.Type.ime());
        }
    }

    private void cancelEdit() {
        editing = null;
        findViewById(R.id.reply_bar).setVisibility(View.GONE);
        findViewById(R.id.reply_bar_close).setContentDescription(getString(R.string.cancel_reply));
        String draft = Drafts.get(this, chatId);
        input.setText(draft);
        input.setSelection(input.length());
    }

    private void confirmDelete(Message m) {
        boolean mine = user.getUid().equals(m.senderId);
        MaterialAlertDialogBuilder dialog = new MaterialAlertDialogBuilder(this)
                .setTitle(R.string.delete_message_title)
                .setNegativeButton(R.string.cancel, null)
                .setPositiveButton(R.string.delete_for_me, (d, w) -> deleteForMe(m));
        // A gift stays given (it is on the other person's profile too), so it has no "for everyone".
        if (mine && !m.deleted && !Message.GIFT.equals(m.kind)) {
            dialog.setNeutralButton(R.string.delete_for_everyone, (d, w) -> deleteForEveryone(m));
        }
        dialog.show();
    }

    private void deleteForMe(Message m) {
        chatRef.collection(MESSAGES).document(m.id)
                .update("deletedFor", FieldValue.arrayUnion(user.getUid()))
                .addOnFailureListener(e -> Toast.makeText(this, authErrorMessage(this, e), Toast.LENGTH_LONG).show());
    }

    private void deleteForEveryone(Message m) {
        Map<String, Object> updates = new HashMap<>();
        updates.put("deleted", true);
        updates.put("text", "");
        for (String field : new String[]{"mediaId", "replyTo", "width", "height", "durationMs",
                "fileName", "fileSize", "mimeType", "callId", "video", "callStatus", "mediaParts", "reactions", "edited", "forwarded"}) {
            updates.put(field, FieldValue.delete());
        }
        WriteBatch batch = db.batch();
        batch.update(chatRef.collection(MESSAGES).document(m.id), updates);
        if (m.mediaId != null) {
            batch.delete(chatRef.collection(MediaRepository.MEDIA).document(m.mediaId));
            for (int i = 1; i < m.mediaParts; i++) {
                batch.delete(chatRef.collection(MediaRepository.MEDIA).document(MediaRepository.partId(m.mediaId, i)));
            }
        }
        if (m.id.equals(lastMessageId)) batch.update(chatRef, "lastMessage", getString(R.string.message_deleted));
        batch.commit().addOnFailureListener(e ->
                Toast.makeText(this, authErrorMessage(this, e), Toast.LENGTH_LONG).show());
    }

    /** Hides every message up to now for me only (the other person keeps theirs). */
    public static void confirmClearChat(BaseActivity activity, String chatId) {
        FirebaseUser me = FirebaseAuth.getInstance().getCurrentUser();
        if (me == null) return;
        new MaterialAlertDialogBuilder(activity)
                .setTitle(R.string.clear_chat)
                .setMessage(R.string.clear_chat_confirm)
                .setNegativeButton(R.string.cancel, null)
                .setPositiveButton(R.string.clear_chat_action, (d, w) ->
                        FirebaseFirestore.getInstance().collection(CHATS).document(chatId)
                                .update(FieldPath.of("clearedAt", me.getUid()), FieldValue.serverTimestamp())
                                .addOnFailureListener(e -> Toast.makeText(activity,
                                        authErrorMessage(activity, e), Toast.LENGTH_LONG).show()))
                .show();
    }

    @Override
    public void onReplyQuoteClick(String messageId) {
        int index = adapter.indexOf(messageId);
        if (index < 0) {
            Toast.makeText(this, R.string.reply_not_loaded, Toast.LENGTH_SHORT).show();
            return;
        }
        messageList.smoothScrollToPosition(index);
    }

    /** A reply to a story: opens it, if it is still there (the viewer says so when it isn't). */
    @Override
    public void onStoryQuoteClick(Message m) {
        ArrayList<String> uids = new ArrayList<>();
        ArrayList<String> names = new ArrayList<>();
        uids.add(m.storyOwnerId);
        names.add(m.storyOwnerId.equals(user.getUid()) ? myName(user) : otherName);
        StoryViewerActivity.open(this, uids, names, 0, m.storyId);
    }

    @Override
    public void onImageClick(Message m) {
        startActivity(new Intent(this, ImageViewerActivity.class)
                .putExtra(ImageViewerActivity.EXTRA_CHAT_ID, chatId)
                .putExtra(ImageViewerActivity.EXTRA_MEDIA_ID, m.mediaId));
    }

    @Override
    public void onFileClick(Message m) {
        Toast.makeText(this, R.string.opening_file, Toast.LENGTH_SHORT).show();
        MediaRepository.load(this, chatId, m.mediaId, MediaRepository.KIND_FILE, bytes -> {
            if (bytes == null) {
                Toast.makeText(this, R.string.error_file, Toast.LENGTH_LONG).show();
                return;
            }
            File dir = new File(getCacheDir(), "shared/" + m.mediaId);
            //noinspection ResultOfMethodCallIgnored
            dir.mkdirs();
            String name = m.fileName == null ? getString(R.string.file_fallback) : m.fileName.replace('/', '_');
            File file = new File(dir, name);
            MediaRepository.writeFile(file, bytes);
            Uri uri = FileProvider.getUriForFile(this, getPackageName() + ".files", file);
            Intent view = new Intent(Intent.ACTION_VIEW)
                    .setDataAndType(uri, m.mimeType == null ? "*/*" : m.mimeType)
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            try {
                startActivity(Intent.createChooser(view, name));
            } catch (ActivityNotFoundException e) {
                Toast.makeText(this, R.string.error_no_app, Toast.LENGTH_LONG).show();
            }
        });
    }

    @Override
    public void onCallClick(Message m) {
        CallActivity.startOutgoing(this, chatId, otherName, m.video);
    }

    @Override
    public void onVideoNoteClick(Message m) {
        MediaRepository.load(this, chatId, m.mediaId, MediaRepository.KIND_VIDEO_NOTE, bytes -> {
            if (bytes == null) {
                Toast.makeText(this, R.string.error_file, Toast.LENGTH_LONG).show();
                return;
            }
            VoicePlayer.release();
            adapter.notifyItemRangeChanged(0, adapter.getItemCount(), MessageAdapter.PAYLOAD_VOICE);
            String previous = VideoNotePlayer.currentId();
            VideoNotePlayer.toggle(m.mediaId, MediaRepository.cacheFile(this, m.mediaId));
            if (previous != null && !previous.equals(m.mediaId)) onVideoNoteChanged(previous);
            // Partial rebind keeps the same row, so the circle can animate to its big size.
            onVideoNoteChanged(m.mediaId);
        });
    }

    @Override
    public void onVideoNoteChanged(String mediaId) {
        int index = adapter.indexOfMedia(mediaId);
        if (index >= 0) adapter.notifyItemChanged(index, MessageAdapter.PAYLOAD_VIDEO_NOTE);
    }

    @Override
    public void onVoiceClick(Message m) {
        MediaRepository.load(this, chatId, m.mediaId, MediaRepository.KIND_VOICE, bytes -> {
            if (bytes == null) {
                Toast.makeText(this, R.string.error_file, Toast.LENGTH_LONG).show();
                return;
            }
            stopVideoNotePlayback();
            VoicePlayer.toggle(m.mediaId, MediaRepository.cacheFile(this, m.mediaId));
            onVoiceChanged(m.mediaId);
        });
    }

    @Override
    public void onVoiceChanged(String mediaId) {
        int index = adapter.indexOfMedia(mediaId);
        if (index >= 0) adapter.notifyItemChanged(index, MessageAdapter.PAYLOAD_VOICE);
    }

    /** Swipe a bubble to the right to reply to it; it springs back. */
    private final class SwipeToReply extends ItemTouchHelper.SimpleCallback {
        private final float trigger = dp(ChatActivity.this, 64);
        private final float maxShift = dp(ChatActivity.this, 80);
        private boolean armed;

        SwipeToReply() {
            super(0, ItemTouchHelper.RIGHT);
        }

        @Override
        public int getSwipeDirs(@NonNull RecyclerView rv, @NonNull RecyclerView.ViewHolder vh) {
            int position = vh.getAdapterPosition();
            if (position == RecyclerView.NO_POSITION) return 0;
            Message m = messages.get(position);
            return m.type == Message.DATE || m.deleted || Message.CALL.equals(m.kind) ? 0 : ItemTouchHelper.RIGHT;
        }

        @Override
        public boolean onMove(@NonNull RecyclerView rv, @NonNull RecyclerView.ViewHolder vh,
                              @NonNull RecyclerView.ViewHolder target) {
            return false;
        }

        @Override
        public void onSwiped(@NonNull RecyclerView.ViewHolder vh, int direction) {
            // Never reached: the threshold below can't be crossed.
        }

        @Override
        public float getSwipeThreshold(@NonNull RecyclerView.ViewHolder vh) {
            return Float.MAX_VALUE;
        }

        @Override
        public float getSwipeEscapeVelocity(float defaultValue) {
            return Float.MAX_VALUE;
        }

        @Override
        public void onChildDraw(@NonNull Canvas c, @NonNull RecyclerView rv, @NonNull RecyclerView.ViewHolder vh,
                                float dX, float dY, int actionState, boolean active) {
            float shift = Math.min(dX, maxShift);
            if (active && shift >= trigger && !armed) {
                armed = true;
                vh.itemView.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY);
            }
            super.onChildDraw(c, rv, vh, shift, dY, actionState, active);
        }

        @Override
        public void clearView(@NonNull RecyclerView rv, @NonNull RecyclerView.ViewHolder vh) {
            super.clearView(rv, vh);
            if (armed) {
                armed = false;
                int position = vh.getAdapterPosition();
                if (position != RecyclerView.NO_POSITION) startReply(messages.get(position));
            }
        }
    }

    // ---- Helpers --------------------------------------------------------------------------

    @SuppressWarnings("unchecked")
    private static long unreadCount(DocumentSnapshot chat, String uid) {
        Map<String, Object> unread = (Map<String, Object>) chat.get("unread");
        Object v = unread == null ? null : unread.get(uid);
        return v instanceof Number ? ((Number) v).longValue() : 0;
    }

    private static long sentAt(DocumentSnapshot doc) {
        Date date = doc.getDate("createdAt", DocumentSnapshot.ServerTimestampBehavior.ESTIMATE);
        return date == null ? Long.MAX_VALUE : date.getTime();
    }

    private static boolean sameDay(Calendar a, Calendar b) {
        return a.get(Calendar.YEAR) == b.get(Calendar.YEAR)
                && a.get(Calendar.DAY_OF_YEAR) == b.get(Calendar.DAY_OF_YEAR);
    }

    private String formatDay(Date date) {
        if (DateUtils.isToday(date.getTime())) return getString(R.string.date_today);
        if (isYesterday(date.getTime())) return getString(R.string.date_yesterday);
        return DateFormat.getDateInstance(DateFormat.LONG, appLocale(this)).format(date);
    }

    private static final ThreadLocal<SimpleDateFormat> TIME_FORMAT =
            ThreadLocal.withInitial(() -> new SimpleDateFormat("HH:mm", Locale.getDefault()));
}
