package com.example.talkflow.media;

import android.media.AudioAttributes;
import android.media.MediaPlayer;
import android.os.Handler;
import android.os.Looper;

import androidx.annotation.Nullable;

import java.io.File;

/** Plays one voice message at a time and reports progress to the chat screen. */
public final class VoicePlayer {

    public interface Listener {
        /** Playback of {@code mediaId} started, progressed, paused or ended. */
        void onVoiceChanged(String mediaId);
    }

    @Nullable
    private static MediaPlayer player;
    @Nullable
    private static String currentId;
    @Nullable
    private static Listener listener;
    private static final Handler HANDLER = new Handler(Looper.getMainLooper());
    private static final Runnable TICK = new Runnable() {
        @Override
        public void run() {
            notifyChanged();
            if (player != null && player.isPlaying()) HANDLER.postDelayed(this, 100);
        }
    };

    private VoicePlayer() {
    }

    public static void setListener(@Nullable Listener l) {
        listener = l;
    }

    public static boolean isCurrent(String mediaId) {
        return mediaId.equals(currentId);
    }

    public static boolean isPlaying(String mediaId) {
        return isCurrent(mediaId) && player != null && player.isPlaying();
    }

    public static int position(String mediaId) {
        return isCurrent(mediaId) && player != null ? player.getCurrentPosition() : 0;
    }

    /** Plays, pauses or resumes the given voice message. */
    public static void toggle(String mediaId, File file) {
        if (isCurrent(mediaId) && player != null) {
            if (player.isPlaying()) {
                player.pause();
            } else {
                player.start();
                HANDLER.post(TICK);
            }
            notifyChanged();
            return;
        }
        String previous = currentId;
        release();
        if (previous != null && listener != null) listener.onVoiceChanged(previous);
        MediaPlayer p = new MediaPlayer();
        try {
            p.setAudioAttributes(new AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build());
            p.setDataSource(file.getAbsolutePath());
            p.prepare();
        } catch (Exception e) {
            p.release();
            return;
        }
        p.setOnCompletionListener(mp -> {
            String id = currentId;
            release();
            if (id != null && listener != null) listener.onVoiceChanged(id);
        });
        player = p;
        currentId = mediaId;
        p.start();
        HANDLER.post(TICK);
    }

    public static void seekTo(String mediaId, int millis) {
        if (isCurrent(mediaId) && player != null) player.seekTo(millis);
    }

    public static void release() {
        HANDLER.removeCallbacks(TICK);
        if (player != null) {
            player.release();
            player = null;
        }
        currentId = null;
    }

    private static void notifyChanged() {
        if (currentId != null && listener != null) listener.onVoiceChanged(currentId);
    }
}
