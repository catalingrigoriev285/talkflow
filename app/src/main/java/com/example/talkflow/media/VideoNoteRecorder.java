package com.example.talkflow.media;

import android.Manifest;
import android.content.Context;
import android.content.pm.PackageManager;

import androidx.annotation.Nullable;
import androidx.annotation.OptIn;
import androidx.appcompat.app.AppCompatActivity;
import androidx.camera.core.CameraSelector;
import androidx.camera.core.MirrorMode;
import androidx.camera.core.Preview;
import androidx.camera.lifecycle.ProcessCameraProvider;
import androidx.camera.video.ExperimentalPersistentRecording;
import androidx.camera.video.FallbackStrategy;
import androidx.camera.video.FileOutputOptions;
import androidx.camera.video.PendingRecording;
import androidx.camera.video.Quality;
import androidx.camera.video.QualitySelector;
import androidx.camera.video.Recorder;
import androidx.camera.video.Recording;
import androidx.camera.video.VideoCapture;
import androidx.camera.video.VideoRecordEvent;
import androidx.camera.view.PreviewView;
import androidx.core.content.ContextCompat;

import com.google.common.util.concurrent.ListenableFuture;

import java.io.File;

/**
 * Records Telegram-style round video messages with CameraX: front camera, SD quality at a low
 * bitrate (~1 MB for 30 s, see {@link #MAX_MS}), so a circle fits in one or two Firestore
 * media documents. The circle shape is only drawn: the file is a normal MP4 that playback
 * crops to the centre square.
 */
public final class VideoNoteRecorder {

    public static final long MAX_MS = 30_000;
    static final long MIN_MS = 1_000;
    private static final int VIDEO_BITRATE = 300_000;

    public interface Listener {
        /** The recording ended: {@code file} is null if it was cancelled, too short or failed. */
        void onVideoNoteRecorded(@Nullable File file, long durationMs, boolean tooShort);
    }

    private final AppCompatActivity activity;
    private final PreviewView previewView;
    private final Listener listener;

    @Nullable
    private ProcessCameraProvider provider;
    @Nullable
    private Preview preview;
    @Nullable
    private VideoCapture<Recorder> capture;
    @Nullable
    private Recording recording;
    @Nullable
    private File file;
    private boolean front = true;
    private boolean cancelled;
    private boolean opening;
    /** Between open() and stop(): a camera that finishes opening after stop() isn't bound. */
    private boolean active;
    private long startedAt;

    public VideoNoteRecorder(AppCompatActivity activity, PreviewView previewView, Listener listener) {
        this.activity = activity;
        this.previewView = previewView;
        this.listener = listener;
    }

    /** Opens the camera (preview only) and runs {@code onReady} once it shows. */
    public void open(Runnable onReady) {
        active = true;
        if (provider != null && capture != null) {
            if (bind()) onReady.run();
            return;
        }
        if (opening) return;
        opening = true;
        ListenableFuture<ProcessCameraProvider> future = ProcessCameraProvider.getInstance(activity);
        future.addListener(() -> {
            opening = false;
            try {
                provider = future.get();
            } catch (Exception e) {
                listener.onVideoNoteRecorded(null, 0, false);
                return;
            }
            if (!active) return;
            preview = new Preview.Builder().build();
            preview.setSurfaceProvider(previewView.getSurfaceProvider());
            Recorder recorder = new Recorder.Builder()
                    .setQualitySelector(QualitySelector.from(Quality.SD,
                            FallbackStrategy.lowerQualityOrHigherThan(Quality.SD)))
                    .setTargetVideoEncodingBitRate(VIDEO_BITRATE)
                    .build();
            capture = new VideoCapture.Builder<>(recorder)
                    .setMirrorMode(MirrorMode.MIRROR_MODE_ON_FRONT_ONLY) // looks like the preview
                    .build();
            if (bind()) onReady.run();
        }, ContextCompat.getMainExecutor(activity));
    }

    private boolean bind() {
        if (provider == null || preview == null || capture == null) return false;
        CameraSelector selector = front ? CameraSelector.DEFAULT_FRONT_CAMERA : CameraSelector.DEFAULT_BACK_CAMERA;
        try {
            if (!provider.hasCamera(selector)) {
                front = !front;
                selector = front ? CameraSelector.DEFAULT_FRONT_CAMERA : CameraSelector.DEFAULT_BACK_CAMERA;
            }
            provider.unbindAll();
            provider.bindToLifecycle(activity, selector, preview, capture);
            return true;
        } catch (Exception e) {
            listener.onVideoNoteRecorded(null, 0, false);
            return false;
        }
    }

    public boolean isRecording() {
        return recording != null;
    }

    public long elapsedMs() {
        return recording == null || startedAt == 0 ? 0 : System.currentTimeMillis() - startedAt;
    }

    /** Starts recording; the camera must be open ({@link #open}). Stops by itself at {@link #MAX_MS}. */
    @OptIn(markerClass = ExperimentalPersistentRecording.class)
    public void start() {
        if (capture == null || recording != null) return;
        File dir = new File(activity.getCacheDir(), "video_notes");
        //noinspection ResultOfMethodCallIgnored
        dir.mkdirs();
        file = new File(dir, "note_" + System.currentTimeMillis() + ".mp4");
        cancelled = false;
        startedAt = 0;
        PendingRecording pending = capture.getOutput().prepareRecording(activity,
                new FileOutputOptions.Builder(file).setDurationLimitMillis(MAX_MS).build());
        if (ContextCompat.checkSelfPermission(activity, Manifest.permission.RECORD_AUDIO)
                == PackageManager.PERMISSION_GRANTED) {
            pending = pending.withAudioEnabled();
        }
        // Persistent: survives re-binding to the other camera (flip while recording).
        recording = pending.asPersistentRecording()
                .start(ContextCompat.getMainExecutor(activity), this::onEvent);
    }

    private void onEvent(VideoRecordEvent event) {
        if (event instanceof VideoRecordEvent.Start) {
            startedAt = System.currentTimeMillis();
        } else if (event instanceof VideoRecordEvent.Finalize) {
            VideoRecordEvent.Finalize done = (VideoRecordEvent.Finalize) event;
            long duration = done.getRecordingStats().getRecordedDurationNanos() / 1_000_000;
            int error = done.getError();
            boolean ok = error == VideoRecordEvent.Finalize.ERROR_NONE
                    || error == VideoRecordEvent.Finalize.ERROR_DURATION_LIMIT_REACHED;
            File result = file;
            recording = null;
            file = null;
            closeCamera();
            boolean tooShort = ok && !cancelled && duration < MIN_MS;
            if (cancelled || !ok || tooShort || result == null) {
                if (result != null) {
                    //noinspection ResultOfMethodCallIgnored
                    result.delete();
                }
                listener.onVideoNoteRecorded(null, 0, tooShort);
            } else {
                listener.onVideoNoteRecorded(result, Math.min(duration, MAX_MS), false);
            }
        }
    }

    /** Ends the recording; the result arrives through the listener. */
    public void stop(boolean cancel) {
        cancelled = cancel;
        active = false;
        if (recording != null) {
            recording.stop();
        } else {
            closeCamera(); // still opening, or nothing recorded yet
        }
    }

    /** Front ↔ back camera, also while recording. */
    public void flipCamera() {
        front = !front;
        bind();
    }

    private void closeCamera() {
        if (provider != null) provider.unbindAll();
    }

    public static boolean hasPermissions(Context context) {
        return ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED
                && ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO)
                == PackageManager.PERMISSION_GRANTED;
    }
}
