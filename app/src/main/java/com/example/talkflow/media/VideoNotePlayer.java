package com.example.talkflow.media;

import android.annotation.SuppressLint;
import android.graphics.Matrix;
import android.graphics.SurfaceTexture;
import android.media.AudioAttributes;
import android.media.MediaPlayer;
import android.os.Handler;
import android.os.Looper;
import android.view.Surface;
import android.view.TextureView;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.example.talkflow.chat.ChatActivity;

import java.io.File;

/**
 * Plays one video circle at a time, inline in the chat: a single MediaPlayer that renders
 * into the TextureView of whichever row shows that message (rows are recycled, so the view
 * can change while it plays). The video is centre-cropped to the square circle.
 */
public final class VideoNotePlayer {

    public interface Listener {
        /** Playback of {@code mediaId} started, progressed, paused or ended. */
        void onVideoNoteChanged(String mediaId);
    }

    @Nullable
    private static MediaPlayer player;
    @Nullable
    private static String currentId;
    /** Cleared on release() and whenever its surface is destroyed; ChatActivity releases in onStop. */
    @SuppressLint("StaticFieldLeak")
    @Nullable
    private static TextureView view;
    @Nullable
    private static Surface surface;
    private static boolean prepared;
    @Nullable
    private static Listener listener;
    private static final Handler HANDLER = new Handler(Looper.getMainLooper());
    private static final Runnable TICK = new Runnable() {
        @Override
        public void run() {
            notifyChanged();
            if (player != null && prepared && player.isPlaying()) HANDLER.postDelayed(this, 50);
        }
    };

    private VideoNotePlayer() {
    }

    public static void setListener(@Nullable Listener l) {
        listener = l;
    }

    @Nullable
    public static String currentId() {
        return currentId;
    }

    public static boolean isCurrent(String mediaId) {
        return mediaId.equals(currentId);
    }

    public static boolean isPlaying(String mediaId) {
        return isCurrent(mediaId) && player != null && prepared && player.isPlaying();
    }

    public static int position(String mediaId) {
        return isCurrent(mediaId) && player != null && prepared ? player.getCurrentPosition() : 0;
    }

    /** Plays, pauses or resumes the given circle. */
    public static void toggle(String mediaId, File file) {
        if (isCurrent(mediaId) && player != null) {
            if (prepared && player.isPlaying()) {
                player.pause();
            } else if (prepared) {
                player.start();
                HANDLER.post(TICK);
            }
            notifyChanged();
            return;
        }
        String previous = currentId;
        release();
        if (previous != null && listener != null) listener.onVideoNoteChanged(previous);

        MediaPlayer p = new MediaPlayer();
        try {
            p.setAudioAttributes(new AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_MOVIE)
                    .build());
            p.setDataSource(file.getAbsolutePath());
        } catch (Exception e) {
            p.release();
            return;
        }
        p.setOnPreparedListener(mp -> {
            prepared = true;
            applyTransform();
            mp.start();
            HANDLER.post(TICK);
        });
        p.setOnVideoSizeChangedListener((mp, w, h) -> applyTransform());
        p.setOnCompletionListener(mp -> {
            String id = currentId;
            release();
            if (id != null && listener != null) listener.onVideoNoteChanged(id);
        });
        p.setOnErrorListener((mp, what, extra) -> {
            String id = currentId;
            release();
            if (id != null && listener != null) listener.onVideoNoteChanged(id);
            return true;
        });
        player = p;
        currentId = mediaId;
        if (surface != null) p.setSurface(surface);
        p.prepareAsync();
        notifyChanged();
    }

    /** Called when a row shows the playing message: the video goes to that row's TextureView. */
    public static void attach(TextureView textureView) {
        if (textureView == view) return;
        detachView();
        view = textureView;
        textureView.setSurfaceTextureListener(new TextureView.SurfaceTextureListener() {
            @Override
            public void onSurfaceTextureAvailable(@NonNull SurfaceTexture texture, int width, int height) {
                if (view != textureView) return;
                useSurface(texture);
            }

            @Override
            public void onSurfaceTextureSizeChanged(@NonNull SurfaceTexture texture, int width, int height) {
                if (view == textureView) applyTransform();
            }

            @Override
            public boolean onSurfaceTextureDestroyed(@NonNull SurfaceTexture texture) {
                if (view == textureView) detachView();
                return true;
            }

            @Override
            public void onSurfaceTextureUpdated(@NonNull SurfaceTexture texture) {
            }
        });
        if (textureView.isAvailable() && textureView.getSurfaceTexture() != null) {
            useSurface(textureView.getSurfaceTexture());
        }
    }

    /** A recycled row that showed the playing message now shows another one. */
    public static void detachIfAttached(TextureView textureView) {
        if (textureView == view) detachView();
    }

    private static void useSurface(SurfaceTexture texture) {
        if (surface != null) surface.release();
        surface = new Surface(texture);
        if (player != null) player.setSurface(surface);
        applyTransform();
    }

    private static void detachView() {
        if (player != null) {
            try {
                player.setSurface(null); // keeps playing the sound without a picture
            } catch (IllegalStateException ignored) {
                // released concurrently
            }
        }
        if (surface != null) {
            surface.release();
            surface = null;
        }
        if (view != null) view.setSurfaceTextureListener(null);
        view = null;
    }

    /** Centre-crops the video to the (square) view. */
    private static void applyTransform() {
        if (view == null || player == null || !prepared) return;
        int vw = player.getVideoWidth();
        int vh = player.getVideoHeight();
        int w = view.getWidth();
        int h = view.getHeight();
        if (vw == 0 || vh == 0 || w == 0 || h == 0) return;
        float videoRatio = vw / (float) vh;
        float viewRatio = w / (float) h;
        float sx = 1f;
        float sy = 1f;
        if (videoRatio > viewRatio) {
            sx = videoRatio / viewRatio;
        } else {
            sy = viewRatio / videoRatio;
        }
        Matrix matrix = new Matrix();
        matrix.setScale(sx, sy, w / 2f, h / 2f);
        view.setTransform(matrix);
    }

    public static void release() {
        HANDLER.removeCallbacks(TICK);
        if (player != null) {
            player.release();
            player = null;
        }
        prepared = false;
        currentId = null;
        detachView();
    }

    private static void notifyChanged() {
        if (currentId != null && listener != null) listener.onVideoNoteChanged(currentId);
    }
}
