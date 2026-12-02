package com.example.talkflow.media;

import android.content.Context;
import android.media.MediaRecorder;
import android.os.Build;
import android.os.SystemClock;

import androidx.annotation.Nullable;

import java.io.File;

/**
 * Records voice messages as small AAC files (16 kHz mono, 24 kbps, about 3 KB per second),
 * capped at {@link #MAX_MS} so they fit in one Firestore media document.
 */
public final class VoiceRecorder {

    static final long MAX_MS = 180_000;
    /** Shorter recordings are treated as accidental taps. */
    static final long MIN_MS = 700;

    @Nullable
    private MediaRecorder recorder;
    @Nullable
    private File file;
    private long startedAt;

    public boolean isRecording() {
        return recorder != null;
    }

    /** Starts recording; {@code onLimit} runs on the main thread when the maximum length is reached. */
    public boolean start(Context context, Runnable onLimit) {
        file = new File(context.getCacheDir(), "voice_" + System.currentTimeMillis() + ".m4a");
        MediaRecorder r = Build.VERSION.SDK_INT >= 31 ? new MediaRecorder(context) : new MediaRecorder();
        try {
            r.setAudioSource(MediaRecorder.AudioSource.MIC);
            r.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4);
            r.setAudioEncoder(MediaRecorder.AudioEncoder.AAC);
            r.setAudioChannels(1);
            r.setAudioSamplingRate(16_000);
            r.setAudioEncodingBitRate(24_000);
            r.setMaxDuration((int) MAX_MS);
            r.setOutputFile(file.getAbsolutePath());
            r.setOnInfoListener((mr, what, extra) -> {
                if (what == MediaRecorder.MEDIA_RECORDER_INFO_MAX_DURATION_REACHED) onLimit.run();
            });
            r.prepare();
            r.start();
        } catch (Exception e) {
            r.release();
            //noinspection ResultOfMethodCallIgnored
            file.delete();
            file = null;
            return false;
        }
        recorder = r;
        startedAt = SystemClock.elapsedRealtime();
        return true;
    }

    public long elapsedMs() {
        return recorder == null ? 0 : SystemClock.elapsedRealtime() - startedAt;
    }

    /** Stops and returns the recording, or null if it was too short or failed. */
    @Nullable
    public File stop() {
        MediaRecorder r = recorder;
        File f = file;
        long length = elapsedMs();
        recorder = null;
        file = null;
        if (r == null || f == null) return null;
        try {
            r.stop();
        } catch (RuntimeException e) {
            // Thrown when stopped right after starting: nothing usable was recorded.
            r.release();
            //noinspection ResultOfMethodCallIgnored
            f.delete();
            return null;
        }
        r.release();
        if (length < MIN_MS) {
            //noinspection ResultOfMethodCallIgnored
            f.delete();
            return null;
        }
        return f;
    }

    public void cancel() {
        File f = stop();
        //noinspection ResultOfMethodCallIgnored
        if (f != null) f.delete();
    }
}
