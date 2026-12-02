package com.example.talkflow.chat;

import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.animation.ValueAnimator;
import android.annotation.SuppressLint;
import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.Typeface;
import android.text.SpannableStringBuilder;
import android.text.Spanned;
import android.text.TextUtils;
import android.text.style.AbsoluteSizeSpan;
import android.text.style.ForegroundColorSpan;
import android.view.GestureDetector;
import android.view.MotionEvent;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageButton;
import android.widget.ImageView;
import android.widget.SeekBar;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.content.ContextCompat;
import androidx.core.widget.ImageViewCompat;
import androidx.interpolator.view.animation.FastOutSlowInInterpolator;
import androidx.recyclerview.widget.RecyclerView;

import com.example.talkflow.BaseActivity;
import com.example.talkflow.R;
import com.example.talkflow.call.CallActivity;
import com.example.talkflow.call.CallManager;
import com.example.talkflow.gifts.GiftCatalog;
import com.example.talkflow.media.MediaRepository;
import com.example.talkflow.media.VideoNotePlayer;
import com.example.talkflow.media.VoicePlayer;

import java.util.List;

/** Rows of the chat screen: date pills and incoming / outgoing bubbles of every message kind. */
public final class MessageAdapter extends RecyclerView.Adapter<MessageAdapter.Holder> {

    static final Object PAYLOAD_VOICE = new Object();
    static final Object PAYLOAD_VIDEO_NOTE = new Object();

    public static final class Message {
        static final int DATE = 0;
        static final int IN = 1;
        static final int OUT = 2;

        static final int PENDING = 0;
        static final int SENT = 1;
        static final int DELIVERED = 2;
        static final int READ = 3;

        static final String TEXT = "text";
        static final String IMAGE = "image";
        static final String VOICE = "voice";
        static final String FILE = "file";
        public static final String CALL = "call";
        static final String VIDEO_NOTE = "video_note";
        /** A gift from the catalog ({@link GiftCatalog}); the text is the optional note. */
        static final String GIFT = "gift";
        /** One big emoji, kept in the text. */
        static final String STICKER = "sticker";

        final int type;
        String id;
        String senderId;
        String kind = TEXT;
        String text;
        String time;
        int status;
        /** First message of a run from the same sender: drawn with a tail and extra spacing. */
        boolean firstInGroup;
        boolean deleted;
        String mediaId;
        int width;
        int height;
        long durationMs;
        String fileName;
        long fileSize;
        String mimeType;
        /** uid → emoji, one reaction per person (Telegram without Premium). */
        java.util.Map<String, String> reactions = new java.util.LinkedHashMap<>();
        /** Split media (video circles): number of media documents, 0 or 1 when not split. */
        int mediaParts;
        String replyId;
        String replySenderId;
        String replyText;
        /** A reply or reaction to a story: whose, which one and a line that stands for it. */
        String storyOwnerId;
        String storyId;
        String storyText;
        /** Call entries: voice or video, and how the call went ({@link CallManager}'s LOG_* values). */
        boolean video;
        String callStatus;
        /** Gifts: the catalog id. */
        String gift;
        /** A copy of a message from another chat. */
        boolean forwarded;
        /** The sender changed the text after sending. */
        boolean edited;

        Message(int type) {
            this.type = type;
        }

        static Message date(String label) {
            Message m = new Message(DATE);
            m.text = label;
            return m;
        }

        boolean hasText() {
            return !TextUtils.isEmpty(text);
        }
    }

    interface Listener {
        void onMessageLongPress(Message message, View anchor);

        void onReplyQuoteClick(String messageId);

        void onStoryQuoteClick(Message message);

        void onImageClick(Message message);

        void onFileClick(Message message);

        void onVoiceClick(Message message);

        void onCallClick(Message message);

        void onVideoNoteClick(Message message);

        void onGiftClick(Message message);

        /** A reaction chip under the message was tapped. */
        void onReactionClick(Message message, String emoji);

        void onMessageDoubleTap(Message message);
    }

    private final List<Message> messages;
    private final String chatId;
    private final String myUid;
    private final Listener listener;
    private String otherName = "";
    private boolean showTicks = true;
    private int textSizeSp = 16;
    /** Data and Storage → automatic media download, for the current network. */
    private boolean autoPhotos = true;
    private boolean autoVideoNotes = true;
    /** Media the user tapped to download although it isn't downloaded automatically. */
    private final java.util.Set<String> requested = new java.util.HashSet<>();
    /** The message whose reaction (mine) was just added: its chip pops in once. */
    @Nullable
    private String popReactionId;

    MessageAdapter(List<Message> messages, String chatId, String myUid, Listener listener) {
        this.messages = messages;
        this.chatId = chatId;
        this.myUid = myUid;
        this.listener = listener;
    }

    void setOtherName(String name) {
        otherName = name;
    }

    /** Saved Messages has no recipient, so no delivery ticks. */
    void setShowTicks(boolean show) {
        showTicks = show;
    }

    void animateReaction(String messageId) {
        popReactionId = messageId;
    }

    void setTextSizeSp(int sp) {
        textSizeSp = sp;
    }

    /** Applies the automatic-download settings; rebinds when they changed. */
    @SuppressLint("NotifyDataSetChanged")
    void setAutoDownload(boolean photos, boolean videoNotes) {
        if (photos == autoPhotos && videoNotes == autoVideoNotes) return;
        autoPhotos = photos;
        autoVideoNotes = videoNotes;
        notifyDataSetChanged();
    }

    /** Whether showing this media now would download it although the user didn't ask for that. */
    private boolean needsTap(Context context, String mediaId, boolean auto) {
        return !auto && !requested.contains(mediaId) && !MediaRepository.isCached(context, mediaId);
    }

    int indexOf(String messageId) {
        for (int i = 0; i < messages.size(); i++) {
            if (messageId.equals(messages.get(i).id)) return i;
        }
        return -1;
    }

    int indexOfMedia(String mediaId) {
        for (int i = 0; i < messages.size(); i++) {
            if (mediaId.equals(messages.get(i).mediaId)) return i;
        }
        return -1;
    }

    @Override
    public int getItemViewType(int position) {
        return messages.get(position).type;
    }

    @NonNull
    @Override
    @SuppressLint("ClickableViewAccessibility") // the touch listener only watches for double-taps
    public Holder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
        int layout;
        if (viewType == Message.DATE) {
            layout = R.layout.item_message_date;
        } else if (viewType == Message.OUT) {
            layout = R.layout.item_message_out;
        } else {
            layout = R.layout.item_message_in;
        }
        Holder h = new Holder(LayoutInflater.from(parent.getContext()).inflate(layout, parent, false));
        if (viewType != Message.DATE) {
            // Double-tap reacts with 👍. The listener only watches (returns false), so long-press,
            // links and the media parts' own taps keep working.
            GestureDetector gestures = new GestureDetector(parent.getContext(),
                    new GestureDetector.SimpleOnGestureListener() {
                        @Override
                        public boolean onDoubleTap(@NonNull MotionEvent e) {
                            if (h.bound != null) listener.onMessageDoubleTap(h.bound);
                            return true;
                        }
                    });
            gestures.setIsLongpressEnabled(false);
            View.OnTouchListener watch = (v, e) -> {
                gestures.onTouchEvent(e);
                return false;
            };
            h.bubble.setOnTouchListener(watch);
            h.text.setOnTouchListener(watch);
        }
        return h;
    }

    @Override
    public void onBindViewHolder(@NonNull Holder h, int position, @NonNull List<Object> payloads) {
        if (payloads.contains(PAYLOAD_VOICE)) {
            bindVoiceState(h, messages.get(position));
            return;
        }
        if (payloads.contains(PAYLOAD_VIDEO_NOTE)) {
            bindVideoNoteState(h, messages.get(position));
            return;
        }
        super.onBindViewHolder(h, position, payloads);
    }

    @Override
    public void onBindViewHolder(@NonNull Holder h, int position) {
        Message m = messages.get(position);
        if (m.type == Message.DATE) {
            h.text.setText(m.text);
            return;
        }
        Context context = h.itemView.getContext();
        boolean out = m.type == Message.OUT;
        h.bound = m;

        // Bubble shape and spacing.
        int background = out
                ? (m.firstInGroup ? R.drawable.bg_bubble_out_tail : R.drawable.bg_bubble_out)
                : (m.firstInGroup ? R.drawable.bg_bubble_in_tail : R.drawable.bg_bubble_in);
        int l = h.bubble.getPaddingLeft(), t = h.bubble.getPaddingTop();
        int r = h.bubble.getPaddingRight(), b = h.bubble.getPaddingBottom();
        h.bubble.setBackgroundResource(background); // may reset padding on old Android versions
        h.bubble.setPadding(l, t, r, b);
        h.itemView.setPadding(h.itemView.getPaddingLeft(), BaseActivity.dp(context, m.firstInGroup ? 8 : 2),
                h.itemView.getPaddingRight(), h.itemView.getPaddingBottom());
        View.OnLongClickListener longPress = v -> {
            listener.onMessageLongPress(m, h.bubble);
            return true;
        };
        h.bubble.setOnLongClickListener(longPress);
        h.text.setOnLongClickListener(longPress); // links make the text consume touches

        // "edited 12:42": the same label reserves the room after the text.
        String time = m.edited && !m.deleted ? context.getString(R.string.edited) + " " + m.time : m.time;
        h.time.setText(time);
        h.forwarded.setVisibility(m.forwarded && !m.deleted ? View.VISIBLE : View.GONE);
        h.text.setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, textSizeSp);
        int metaColor = ContextCompat.getColor(context, out ? R.color.tf_bubble_out_meta : R.color.tf_bubble_in_meta);

        if (m.deleted) {
            hideMediaParts(h);
            h.text.setVisibility(View.VISIBLE);
            SpannableStringBuilder sb = new SpannableStringBuilder(context.getString(
                    out ? R.string.message_deleted_by_you : R.string.message_deleted));
            sb.setSpan(new android.text.style.StyleSpan(Typeface.ITALIC), 0, sb.length(),
                    Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            sb.setSpan(new ForegroundColorSpan(metaColor), 0, sb.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            h.text.setText(withMetaSpace(sb, m.time, false));
            styleMeta(h, false, metaColor);
            if (h.status != null) h.status.setVisibility(View.GONE);
            return;
        }

        bindReply(h, m, context);
        boolean noteOnly = Message.VIDEO_NOTE.equals(m.kind);
        boolean gift = Message.GIFT.equals(m.kind);
        boolean sticker = Message.STICKER.equals(m.kind);
        // Circles, gifts and stickers float without a bubble, like Telegram; the time sits in a dark pill.
        boolean bare = noteOnly || gift || sticker;
        boolean imageOnly = (Message.IMAGE.equals(m.kind) && !m.hasText()) || bare;
        if (bare) h.bubble.setBackground(null);
        bindImage(h, m, context);
        bindVideoNote(h, m);
        bindVoice(h, m);
        bindFile(h, m, context);
        bindCall(h, m, context);
        bindGift(h, m, context, out);
        bindSticker(h, m);
        boolean hasReactions = bindReactions(h, m, context, out, time);

        if (gift || sticker) {
            h.text.setVisibility(View.GONE); // the note is on the card, the sticker is its own view
        } else if (hasReactions) {
            // The time sits at the end of the reactions row instead of after the text.
            h.text.setVisibility(m.hasText() ? View.VISIBLE : View.GONE);
            if (m.hasText()) h.text.setText(m.text);
        } else if (imageOnly) {
            h.text.setVisibility(View.GONE);
        } else {
            h.text.setVisibility(View.VISIBLE);
            // Media without a caption still gets an empty line that holds the time.
            h.text.setText(withMetaSpace(m.hasText() ? m.text : "", time, out && showTicks));
        }
        // Over a photo the time gets a dark pill, unless it moved down to the reactions row.
        boolean overlayMeta = bare || (imageOnly && !hasReactions);
        styleMeta(h, overlayMeta, metaColor);

        if (h.status != null && !showTicks) {
            h.status.setVisibility(View.GONE);
        } else if (h.status != null) {
            h.status.setVisibility(View.VISIBLE);
            int icon;
            int tint;
            switch (m.status) {
                case Message.PENDING:
                    icon = R.drawable.ic_schedule;
                    tint = metaColor;
                    break;
                case Message.SENT:
                    icon = R.drawable.ic_check;
                    tint = metaColor;
                    break;
                case Message.DELIVERED:
                    icon = R.drawable.ic_done_all;
                    tint = metaColor;
                    break;
                default:
                    icon = R.drawable.ic_done_all;
                    tint = ContextCompat.getColor(context, R.color.tf_read_check);
            }
            if (overlayMeta && m.status != Message.READ) tint = Color.WHITE;
            h.status.setImageResource(icon);
            ImageViewCompat.setImageTintList(h.status, ColorStateList.valueOf(tint));
        }
    }

    private void hideMediaParts(Holder h) {
        h.replyQuote.setVisibility(View.GONE);
        h.image.setVisibility(View.GONE);
        h.imageDownload.setVisibility(View.GONE);
        h.voiceRow.setVisibility(View.GONE);
        h.fileRow.setVisibility(View.GONE);
        h.callRow.setVisibility(View.GONE);
        h.giftCard.setVisibility(View.GONE);
        h.sticker.setVisibility(View.GONE);
        h.videoNote.setVisibility(View.GONE);
        VideoNotePlayer.detachIfAttached(h.videoNoteTexture);
        h.reactionsRow.setVisibility(View.GONE);
    }

    /**
     * Chips for the reactions: one per emoji (with "2" when both chose it), mine highlighted.
     * Returns whether there are any.
     */
    private boolean bindReactions(Holder h, Message m, Context context, boolean out, String time) {
        h.reactionsRow.removeAllViews();
        if (m.reactions.isEmpty()) {
            h.reactionsRow.setVisibility(View.GONE);
            return false;
        }
        java.util.Map<String, Integer> counts = new java.util.LinkedHashMap<>();
        for (String emoji : m.reactions.values()) {
            Integer n = counts.get(emoji);
            counts.put(emoji, n == null ? 1 : n + 1);
        }
        String mine = m.reactions.get(myUid);
        LayoutInflater inflater = LayoutInflater.from(context);
        for (java.util.Map.Entry<String, Integer> entry : counts.entrySet()) {
            String emoji = entry.getKey();
            boolean isMine = emoji.equals(mine);
            TextView chip = (TextView) inflater.inflate(R.layout.item_reaction_chip, h.reactionsRow, false);
            chip.setText(entry.getValue() > 1 ? emoji + " " + entry.getValue() : emoji);
            chip.setBackgroundTintList(ColorStateList.valueOf(ContextCompat.getColor(context,
                    isMine ? R.color.tf_primary : R.color.tf_reaction_chip)));
            chip.setTextColor(ContextCompat.getColor(context,
                    isMine ? R.color.tf_on_primary : R.color.tf_reaction_chip_text));
            chip.setContentDescription(context.getString(R.string.reaction_with, emoji));
            chip.setOnClickListener(v -> listener.onReactionClick(m, emoji));
            h.reactionsRow.addView(chip);
            if (isMine && m.id != null && m.id.equals(popReactionId)) {
                popReactionId = null;
                chip.setScaleX(0f);
                chip.setScaleY(0f);
                chip.animate().scaleX(1f).scaleY(1f).setDuration(260)
                        .setInterpolator(new android.view.animation.OvershootInterpolator(2.2f)).start();
            }
        }
        // Leave room at the end for the time (and ticks), which overlay the row like on Telegram.
        int end = BaseActivity.dp(context, out && showTicks ? 66 : 46);
        // A longer label ("edited 12:42") needs the difference on top.
        if (!time.equals(m.time)) end += (int) (h.time.getPaint().measureText(time) - h.time.getPaint().measureText(m.time));
        h.reactionsRow.setPadding(h.reactionsRow.getPaddingLeft(), h.reactionsRow.getPaddingTop(),
                end, h.reactionsRow.getPaddingBottom());
        h.reactionsRow.setVisibility(View.VISIBLE);
        return true;
    }

    /** Time over a photo gets a dark pill and white text, like WhatsApp. */
    private void styleMeta(Holder h, boolean overlay, int metaColor) {
        h.meta.setBackgroundResource(overlay ? R.drawable.bg_meta_overlay : 0);
        h.time.setTextColor(overlay ? Color.WHITE : metaColor);
    }

    private void bindReply(Holder h, Message m, Context context) {
        if (m.storyId != null && !m.deleted) {
            h.replyQuote.setVisibility(View.VISIBLE);
            h.replyName.setText(R.string.story_quote);
            h.replyText.setText(m.storyText);
            h.replyQuote.setOnClickListener(v -> listener.onStoryQuoteClick(m));
            return;
        }
        if (m.replyId == null) {
            h.replyQuote.setVisibility(View.GONE);
            return;
        }
        h.replyQuote.setVisibility(View.VISIBLE);
        h.replyName.setText(myUid.equals(m.replySenderId) ? context.getString(R.string.notification_you) : otherName);
        h.replyText.setText(m.replyText);
        h.replyQuote.setOnClickListener(v -> listener.onReplyQuoteClick(m.replyId));
    }

    private void bindImage(Holder h, Message m, Context context) {
        if (!Message.IMAGE.equals(m.kind) || m.mediaId == null) {
            h.image.setVisibility(View.GONE);
            h.imageDownload.setVisibility(View.GONE);
            return;
        }
        h.image.setVisibility(View.VISIBLE);
        int maxWidth = BaseActivity.dp(context, 250);
        int width = maxWidth;
        int height = m.width > 0 && m.height > 0 ? Math.round(width * (m.height / (float) m.width)) : width;
        height = Math.max(BaseActivity.dp(context, 120), Math.min(height, BaseActivity.dp(context, 340)));
        ViewGroup.LayoutParams params = h.image.getLayoutParams();
        params.width = width;
        params.height = height;
        h.image.setLayoutParams(params);
        h.image.setImageDrawable(null);
        h.image.setTag(m.mediaId);
        boolean tapToDownload = needsTap(context, m.mediaId, autoPhotos);
        h.imageDownload.setVisibility(tapToDownload ? View.VISIBLE : View.GONE);
        if (tapToDownload) {
            View.OnClickListener download = v -> {
                requested.add(m.mediaId);
                int position = h.getAdapterPosition();
                if (position != RecyclerView.NO_POSITION) notifyItemChanged(position);
            };
            h.image.setOnClickListener(download);
            h.imageDownload.setOnClickListener(download);
        } else {
            MediaRepository.loadBitmap(context, chatId, m.mediaId, 720, bitmap -> {
                if (bitmap != null && m.mediaId.equals(h.image.getTag())) h.image.setImageBitmap(bitmap);
            });
            h.image.setOnClickListener(v -> listener.onImageClick(m));
        }
        h.image.setOnLongClickListener(v -> {
            listener.onMessageLongPress(m, h.bubble);
            return true;
        });
    }

    private void bindVoice(Holder h, Message m) {
        if (!Message.VOICE.equals(m.kind) || m.mediaId == null) {
            h.voiceRow.setVisibility(View.GONE);
            return;
        }
        h.voiceRow.setVisibility(View.VISIBLE);
        h.voiceSeek.setMax((int) Math.max(1, m.durationMs));
        h.voicePlay.setOnClickListener(v -> listener.onVoiceClick(m));
        h.voiceSeek.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar seekBar, int progress, boolean fromUser) {
                if (fromUser) VoicePlayer.seekTo(m.mediaId, progress);
            }

            @Override
            public void onStartTrackingTouch(SeekBar seekBar) {
            }

            @Override
            public void onStopTrackingTouch(SeekBar seekBar) {
            }
        });
        bindVoiceState(h, m);
    }

    private void bindVoiceState(Holder h, Message m) {
        if (m.mediaId == null || h.voiceRow == null) return;
        boolean current = VoicePlayer.isCurrent(m.mediaId);
        boolean playing = VoicePlayer.isPlaying(m.mediaId);
        int position = VoicePlayer.position(m.mediaId);
        h.voicePlay.setImageResource(playing ? R.drawable.ic_pause : R.drawable.ic_play);
        h.voicePlay.setContentDescription(h.itemView.getContext().getString(
                playing ? R.string.pause_voice : R.string.play_voice));
        h.voiceSeek.setProgress(current ? position : 0);
        h.voiceDuration.setText(MediaRepository.formatDuration(current ? position : m.durationMs));
    }

    private void bindFile(Holder h, Message m, Context context) {
        if (!Message.FILE.equals(m.kind) || m.mediaId == null) {
            h.fileRow.setVisibility(View.GONE);
            return;
        }
        h.fileRow.setVisibility(View.VISIBLE);
        h.fileName.setText(m.fileName == null ? context.getString(R.string.attach_document) : m.fileName);
        String size = MediaRepository.formatSize(m.fileSize);
        String extension = extensionOf(m.fileName);
        h.fileSize.setText(extension == null ? size : size + " · " + extension);
        h.fileRow.setOnClickListener(v -> listener.onFileClick(m));
        h.fileRow.setOnLongClickListener(v -> {
            listener.onMessageLongPress(m, h.bubble);
            return true;
        });
    }

    private void bindVideoNote(Holder h, Message m) {
        if (!Message.VIDEO_NOTE.equals(m.kind) || m.mediaId == null) {
            h.videoNote.setVisibility(View.GONE);
            VideoNotePlayer.detachIfAttached(h.videoNoteTexture);
            return;
        }
        h.videoNote.setVisibility(View.VISIBLE);
        h.videoNote.setOnClickListener(v -> {
            requested.add(m.mediaId); // playing downloads it; the thumbnail may follow
            listener.onVideoNoteClick(m);
        });
        h.videoNote.setOnLongClickListener(v -> {
            listener.onMessageLongPress(m, h.bubble);
            return true;
        });
        bindVideoNoteState(h, m);
    }

    /** Thumbnail or live video, the progress ring and the remaining time. */
    private void bindVideoNoteState(Holder h, Message m) {
        if (h.videoNote == null || m.mediaId == null || !Message.VIDEO_NOTE.equals(m.kind)) return;
        boolean current = VideoNotePlayer.isCurrent(m.mediaId);
        boolean playing = VideoNotePlayer.isPlaying(m.mediaId);
        Context context = h.itemView.getContext();
        // The thumbnail is the first frame of the video, so it costs the whole download.
        boolean tapToDownload = !current && needsTap(context, m.mediaId, autoVideoNotes);
        h.videoNotePlay.setImageResource(tapToDownload ? R.drawable.ic_download : R.drawable.ic_play);
        if (tapToDownload) {
            h.videoNoteThumb.setImageDrawable(null);
            h.videoNoteThumb.setTag(null);
        } else if (!m.mediaId.equals(h.videoNoteThumb.getTag())) {
            h.videoNoteThumb.setImageDrawable(null);
            h.videoNoteThumb.setTag(m.mediaId);
            MediaRepository.loadVideoFrame(context, chatId, m.mediaId, frame -> {
                if (frame != null && m.mediaId.equals(h.videoNoteThumb.getTag())) {
                    h.videoNoteThumb.setImageBitmap(frame);
                }
            });
        }
        h.videoNoteTexture.setVisibility(current ? View.VISIBLE : View.GONE);
        sizeVideoNote(h, m.mediaId, current);
        if (current) {
            VideoNotePlayer.attach(h.videoNoteTexture);
        } else {
            VideoNotePlayer.detachIfAttached(h.videoNoteTexture);
        }
        long position = current ? VideoNotePlayer.position(m.mediaId) : 0;
        int progress = m.durationMs > 0 ? (int) Math.min(1000, position * 1000 / m.durationMs) : 0;
        h.videoNoteProgress.setProgressCompat(current ? progress : 0, false);
        h.videoNoteProgress.setVisibility(current ? View.VISIBLE : View.INVISIBLE);
        h.videoNotePlay.setVisibility(playing ? View.GONE : View.VISIBLE);
        h.videoNoteDuration.setText(MediaRepository.formatDuration(
                current ? Math.max(0, m.durationMs - position) : m.durationMs));
    }

    /**
     * Like Telegram, the circle grows while it is the current one (playing or paused) and shrinks
     * back when it ends. A row rebound to another message snaps to its size instead of animating.
     */
    private void sizeVideoNote(Holder h, String mediaId, boolean big) {
        Context context = h.itemView.getContext();
        int small = context.getResources().getDimensionPixelSize(R.dimen.video_note_size);
        int target = big ? bigVideoNoteSize(context, small) : small;
        boolean sameMessage = mediaId.equals(h.videoNoteSizedFor);
        h.videoNoteSizedFor = mediaId;
        if (h.videoNoteResize != null) {
            if (sameMessage && h.videoNoteTarget == target) return; // already heading there
            Animator running = h.videoNoteResize;
            h.videoNoteResize = null;
            running.cancel();
        }
        h.videoNoteTarget = target;
        int from = h.videoNote.getLayoutParams().width;
        if (from == target) return;
        if (!sameMessage || !h.itemView.isAttachedToWindow()) {
            setVideoNoteSize(h, target);
            return;
        }
        ValueAnimator resize = ValueAnimator.ofInt(from, target);
        resize.setDuration(220);
        resize.setInterpolator(new FastOutSlowInInterpolator());
        resize.addUpdateListener(a -> setVideoNoteSize(h, (int) a.getAnimatedValue()));
        resize.addListener(new AnimatorListenerAdapter() {
            @Override
            public void onAnimationEnd(Animator animation) {
                if (h.videoNoteResize == animation) h.videoNoteResize = null;
            }
        });
        h.videoNoteResize = resize;
        resize.start();
    }

    /** Almost the width of the message column, but never taller than about half the screen. */
    private static int bigVideoNoteSize(Context context, int small) {
        android.util.DisplayMetrics dm = context.getResources().getDisplayMetrics();
        int byWidth = dm.widthPixels - BaseActivity.dp(context, 80); // row + bubble paddings
        int byHeight = (int) (dm.heightPixels * 0.55f);
        return Math.max(small, Math.min(byWidth, byHeight));
    }

    private static void setVideoNoteSize(Holder h, int size) {
        ViewGroup.LayoutParams lp = h.videoNote.getLayoutParams();
        lp.width = size;
        lp.height = size;
        h.videoNote.setLayoutParams(lp);
        h.videoNoteProgress.setIndicatorSize(size);
    }

    /** "Voice call · 2:31", "Missed video call · Tap to call back", "Voice call · No answer"… */
    private void bindCall(Holder h, Message m, Context context) {
        if (!Message.CALL.equals(m.kind)) {
            h.callRow.setVisibility(View.GONE);
            return;
        }
        h.callRow.setVisibility(View.VISIBLE);
        boolean outgoing = myUid.equals(m.senderId);
        String status = m.callStatus == null ? CallManager.LOG_MISSED : m.callStatus;
        boolean answered = CallManager.LOG_ANSWERED.equals(status);
        boolean declined = CallManager.LOG_DECLINED.equals(status);
        boolean missedByMe = CallManager.missedByMe(outgoing, status);

        h.callTitle.setText(missedByMe
                ? (m.video ? R.string.call_log_missed_video : R.string.call_log_missed_voice)
                : (m.video ? R.string.call_log_video : R.string.call_log_voice));
        int detail;
        if (answered) {
            detail = 0;
        } else if (declined) {
            detail = R.string.call_log_declined;
        } else if (!outgoing) {
            detail = R.string.call_log_call_back;
        } else if (CallManager.LOG_BUSY.equals(status)) {
            detail = R.string.call_log_busy;
        } else {
            detail = R.string.call_log_no_answer;
        }
        h.callDetail.setText(detail == 0 ? CallActivity.formatElapsed(m.durationMs) : context.getString(detail));

        h.callDirection.setImageResource(outgoing ? R.drawable.ic_call_made
                : missedByMe ? R.drawable.ic_call_missed : R.drawable.ic_call_received);
        int directionColor = answered ? R.color.tf_call_accept
                : missedByMe ? R.color.tf_danger : R.color.tf_text_secondary;
        ImageViewCompat.setImageTintList(h.callDirection,
                ColorStateList.valueOf(ContextCompat.getColor(context, directionColor)));
        h.callIcon.setImageResource(m.video ? R.drawable.ic_videocam : R.drawable.ic_call);
        h.callIcon.setBackgroundTintList(ColorStateList.valueOf(ContextCompat.getColor(context,
                missedByMe ? R.color.tf_danger : R.color.tf_primary)));

        h.callRow.setOnClickListener(v -> listener.onCallClick(m));
        h.callRow.setOnLongClickListener(v -> {
            listener.onMessageLongPress(m, h.bubble);
            return true;
        });
    }

    /** A gift: its emoji on the gift's colours, the name, who it is for and the note. */
    private void bindGift(Holder h, Message m, Context context, boolean out) {
        if (!Message.GIFT.equals(m.kind)) {
            h.giftCard.setVisibility(View.GONE);
            return;
        }
        GiftCatalog.Gift gift = GiftCatalog.find(m.gift);
        h.giftCard.setVisibility(View.VISIBLE);
        h.giftCard.setBackground(GiftCatalog.background(context, gift, 18));
        h.giftEmoji.setText(gift.emoji);
        h.giftTitle.setText(gift.nameRes);
        h.giftCaption.setText(out ? R.string.gift_you_sent : R.string.gift_for_you);
        h.giftNote.setVisibility(m.hasText() ? View.VISIBLE : View.GONE);
        h.giftNote.setText(m.text);
        h.giftCard.setOnClickListener(v -> listener.onGiftClick(m));
        h.giftCard.setOnLongClickListener(v -> {
            listener.onMessageLongPress(m, h.bubble);
            return true;
        });
    }

    /** A sticker is the emoji drawn large; a tap makes it bounce. */
    private void bindSticker(Holder h, Message m) {
        if (!Message.STICKER.equals(m.kind)) {
            h.sticker.setVisibility(View.GONE);
            return;
        }
        h.sticker.setVisibility(View.VISIBLE);
        h.sticker.setText(m.text);
        h.sticker.setScaleX(1f);
        h.sticker.setScaleY(1f);
        h.sticker.setOnClickListener(v -> {
            v.animate().cancel();
            v.setScaleX(0.7f);
            v.setScaleY(0.7f);
            v.animate().scaleX(1f).scaleY(1f).setDuration(420)
                    .setInterpolator(new android.view.animation.OvershootInterpolator(4f)).start();
        });
        h.sticker.setOnLongClickListener(v -> {
            listener.onMessageLongPress(m, h.bubble);
            return true;
        });
    }

    @Nullable
    private static String extensionOf(@Nullable String name) {
        if (name == null) return null;
        int dot = name.lastIndexOf('.');
        return dot < 0 || dot == name.length() - 1 ? null : name.substring(dot + 1).toUpperCase(java.util.Locale.ROOT);
    }

    /**
     * Characters appended invisibly after the message text so its last line leaves room for
     * the time (and ticks) overlaid in the bubble's bottom-right corner, as WhatsApp does.
     */
    static CharSequence withMetaSpace(CharSequence text, String time, boolean withTicks) {
        SpannableStringBuilder sb = new SpannableStringBuilder(text == null ? "" : text);
        int start = sb.length();
        sb.append("   ").append(time == null ? "" : time);
        if (withTicks) sb.append("       ");
        int end = sb.length();
        sb.setSpan(new AbsoluteSizeSpan(11, true), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        sb.setSpan(new ForegroundColorSpan(Color.TRANSPARENT), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        return sb;
    }

    private static void clipToCircle(View view) {
        view.setOutlineProvider(new android.view.ViewOutlineProvider() {
            @Override
            public void getOutline(View v, android.graphics.Outline outline) {
                outline.setOval(0, 0, v.getWidth(), v.getHeight());
            }
        });
        view.setClipToOutline(true);
    }

    @Override
    public int getItemCount() {
        return messages.size();
    }

    static final class Holder extends RecyclerView.ViewHolder {
        final TextView text;
        final TextView time;
        final ImageView status;
        final View bubble;
        final View meta;
        final View replyQuote;
        final TextView replyName;
        final TextView replyText;
        final View forwarded;
        final ImageView image;
        final ImageView imageDownload;
        final View voiceRow;
        final ImageButton voicePlay;
        final SeekBar voiceSeek;
        final TextView voiceDuration;
        final View fileRow;
        final TextView fileName;
        final TextView fileSize;
        final View callRow;
        final android.widget.LinearLayout reactionsRow;
        /** The message this row shows, for the double-tap detector. */
        @Nullable
        Message bound;
        final View videoNote;
        final ImageView videoNoteThumb;
        final android.view.TextureView videoNoteTexture;
        final com.google.android.material.progressindicator.CircularProgressIndicator videoNoteProgress;
        final ImageView videoNotePlay;
        final TextView videoNoteDuration;
        /** The message the circle's current size belongs to, and the size it is animating to. */
        @Nullable
        String videoNoteSizedFor;
        int videoNoteTarget;
        @Nullable
        Animator videoNoteResize;
        final ImageView callIcon;
        final ImageView callDirection;
        final TextView callTitle;
        final TextView callDetail;
        final View giftCard;
        final TextView giftEmoji;
        final TextView giftTitle;
        final TextView giftCaption;
        final TextView giftNote;
        final TextView sticker;

        Holder(View v) {
            super(v);
            bubble = v.findViewById(R.id.bubble);
            text = v.findViewById(R.id.message_text);
            time = v.findViewById(R.id.message_time);
            status = v.findViewById(R.id.message_status);
            meta = v.findViewById(R.id.meta);
            replyQuote = v.findViewById(R.id.reply_quote);
            replyName = v.findViewById(R.id.reply_name);
            replyText = v.findViewById(R.id.reply_text);
            forwarded = v.findViewById(R.id.forwarded_label);
            image = v.findViewById(R.id.image);
            imageDownload = v.findViewById(R.id.image_download);
            voiceRow = v.findViewById(R.id.voice_row);
            voicePlay = v.findViewById(R.id.voice_play);
            voiceSeek = v.findViewById(R.id.voice_seek);
            voiceDuration = v.findViewById(R.id.voice_duration);
            fileRow = v.findViewById(R.id.file_row);
            fileName = v.findViewById(R.id.file_name);
            fileSize = v.findViewById(R.id.file_size);
            callRow = v.findViewById(R.id.call_row);
            reactionsRow = v.findViewById(R.id.reactions_row);
            videoNote = v.findViewById(R.id.video_note);
            videoNoteThumb = v.findViewById(R.id.video_note_thumb);
            videoNoteTexture = v.findViewById(R.id.video_note_texture);
            videoNoteProgress = v.findViewById(R.id.video_note_progress);
            videoNotePlay = v.findViewById(R.id.video_note_play);
            videoNoteDuration = v.findViewById(R.id.video_note_duration);
            if (videoNote != null) {
                clipToCircle(videoNote);
                clipToCircle(videoNoteThumb);
            }
            callIcon = v.findViewById(R.id.call_icon);
            callDirection = v.findViewById(R.id.call_direction);
            callTitle = v.findViewById(R.id.call_title);
            callDetail = v.findViewById(R.id.call_detail);
            giftCard = v.findViewById(R.id.gift_card);
            giftEmoji = v.findViewById(R.id.gift_emoji);
            giftTitle = v.findViewById(R.id.gift_title);
            giftCaption = v.findViewById(R.id.gift_caption);
            giftNote = v.findViewById(R.id.gift_note);
            sticker = v.findViewById(R.id.sticker);
        }
    }
}
