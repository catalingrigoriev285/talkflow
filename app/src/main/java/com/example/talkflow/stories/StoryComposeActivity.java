package com.example.talkflow.stories;

import android.Manifest;
import android.app.Activity;
import android.content.ActivityNotFoundException;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.TextView;
import android.widget.Toast;
import android.widget.VideoView;

import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.PickVisualMediaRequest;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.annotation.Nullable;
import androidx.camera.view.PreviewView;
import androidx.core.content.FileProvider;
import androidx.core.view.WindowCompat;

import com.example.talkflow.BaseActivity;
import com.example.talkflow.R;
import com.example.talkflow.feed.Feed;
import com.example.talkflow.media.MediaRepository;
import com.example.talkflow.media.VideoNoteRecorder;

import com.google.android.material.bottomsheet.BottomSheetDialog;
import com.google.firebase.auth.FirebaseUser;

import java.io.File;
import java.util.HashMap;
import java.util.Map;

/**
 * Makes a story: a photo from the gallery or the camera, a video recorded here (up to 30 s,
 * with the video circles' recorder, so it stays small enough for Firestore) or a text on a
 * coloured background. Photos and videos can have a caption.
 *
 * The same screen makes a post for the activity feed ({@link #EXTRA_POST}): a photo or a
 * text, no video, published with {@link Feed#post} and kept until it is deleted.
 */
public class StoryComposeActivity extends BaseActivity {

    private static final String EXTRA_MODE = "mode";
    private static final String EXTRA_POST = "post";
    private static final int GALLERY = 0;
    private static final int CAMERA = 1;
    private static final int VIDEO = 2;
    private static final int TEXT = 3;

    private final Handler handler = new Handler(Looper.getMainLooper());
    private FirebaseUser user;
    private int mode;
    /** Making a feed post instead of a story. */
    private boolean forFeed;
    private Uri cameraUri;
    @Nullable
    private MediaRepository.Image photo;
    @Nullable
    private byte[] videoBytes;
    private long videoDurationMs;
    private int background;
    @Nullable
    private VideoNoteRecorder recorder;
    /** A recording was started, so a result without a file is a failed take, not a failed camera. */
    private boolean recordingStarted;

    private EditText textField;
    private EditText caption;
    private TextView timer;
    private View record;

    private final ActivityResultLauncher<PickVisualMediaRequest> pickImage =
            registerForActivityResult(new ActivityResultContracts.PickVisualMedia(), uri -> {
                if (uri == null) finish();
                else preparePhoto(uri);
            });
    private final ActivityResultLauncher<Uri> takePicture =
            registerForActivityResult(new ActivityResultContracts.TakePicture(), saved -> {
                if (saved && cameraUri != null) preparePhoto(cameraUri);
                else finish();
            });
    private final ActivityResultLauncher<String[]> videoPermissions =
            registerForActivityResult(new ActivityResultContracts.RequestMultiplePermissions(), result -> {
                if (VideoNoteRecorder.hasPermissions(this)) {
                    openCamera();
                } else {
                    Toast.makeText(this, R.string.story_camera_permission, Toast.LENGTH_LONG).show();
                    finish();
                }
            });

    private final Runnable timerTick = new Runnable() {
        @Override
        public void run() {
            if (recorder == null || !recorder.isRecording()) return;
            timer.setText(getString(R.string.story_record_time,
                    MediaRepository.formatDuration(recorder.elapsedMs()),
                    MediaRepository.formatDuration(VideoNoteRecorder.MAX_MS)));
            handler.postDelayed(this, 200);
        }
    };

    /**
     * The "new story" sheet: Gallery, Camera, Video, Text.
     *
     * @param onChosen  runs when one was picked (and this screen is opening)
     * @param onDismiss runs when the sheet closes, picked or not
     */
    public static void showNewSheet(Activity activity, @Nullable Runnable onChosen, @Nullable Runnable onDismiss) {
        showNewSheet(activity, false, onChosen, onDismiss);
    }

    /** @param post the sheet is for a feed post: Gallery, Camera, Text */
    public static void showNewSheet(Activity activity, boolean post,
                                    @Nullable Runnable onChosen, @Nullable Runnable onDismiss) {
        BottomSheetDialog sheet = new BottomSheetDialog(activity);
        View view = activity.getLayoutInflater().inflate(R.layout.sheet_story_new, (ViewGroup) null, false);
        if (post) view.findViewById(R.id.story_new_video).setVisibility(View.GONE);
        int[] options = {R.id.story_new_gallery, R.id.story_new_camera, R.id.story_new_video, R.id.story_new_text};
        for (int i = 0; i < options.length; i++) {
            int chosen = i; // the option order is the mode order
            view.findViewById(options[i]).setOnClickListener(v -> {
                sheet.dismiss();
                activity.startActivity(new Intent(activity, StoryComposeActivity.class)
                        .putExtra(EXTRA_MODE, chosen)
                        .putExtra(EXTRA_POST, post));
                if (onChosen != null) onChosen.run();
            });
        }
        sheet.setContentView(view);
        if (onDismiss != null) sheet.setOnDismissListener(dialog -> onDismiss.run());
        sheet.show();
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        user = requireUser();
        if (user == null) return;
        if (savedInstanceState != null) {
            // The picked photo or the recording isn't kept across a restart of the app.
            finish();
            return;
        }
        mode = getIntent().getIntExtra(EXTRA_MODE, TEXT);
        forFeed = getIntent().getBooleanExtra(EXTRA_POST, false);
        if (forFeed && mode == VIDEO) mode = TEXT; // posts have no video
        if (mode == TEXT) {
            getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE
                    | WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
        }
        setContentView(R.layout.activity_story_compose);
        setupEdgeToEdge(findViewById(R.id.compose_top), findViewById(R.id.compose_bottom), false);
        // The screen is dark in both themes.
        WindowCompat.getInsetsController(getWindow(), getWindow().getDecorView())
                .setAppearanceLightNavigationBars(false);

        textField = findViewById(R.id.compose_text);
        caption = findViewById(R.id.compose_caption);
        timer = findViewById(R.id.compose_timer);
        record = findViewById(R.id.compose_record);
        if (forFeed) {
            textField.setHint(R.string.feed_post_hint);
            findViewById(R.id.compose_send).setContentDescription(getString(R.string.feed_post));
        }
        findViewById(R.id.compose_close).setOnClickListener(v -> finish());
        findViewById(R.id.compose_send).setOnClickListener(v -> post());
        findViewById(R.id.compose_flip).setOnClickListener(v -> {
            if (recorder != null) recorder.flipCamera();
        });
        findViewById(R.id.compose_palette).setOnClickListener(v -> {
            background = (background + 1) % Stories.PALETTE.length;
            textField.setBackgroundColor(Stories.PALETTE[background]);
        });
        record.setOnClickListener(v -> toggleRecording());

        switch (mode) {
            case GALLERY:
                pickImage.launch(new PickVisualMediaRequest.Builder()
                        .setMediaType(ActivityResultContracts.PickVisualMedia.ImageOnly.INSTANCE).build());
                break;
            case CAMERA:
                takePhoto();
                break;
            case VIDEO:
                if (VideoNoteRecorder.hasPermissions(this)) {
                    openCamera();
                } else {
                    videoPermissions.launch(new String[]{Manifest.permission.CAMERA, Manifest.permission.RECORD_AUDIO});
                }
                break;
            default:
                background = (int) (System.currentTimeMillis() % Stories.PALETTE.length);
                textField.setBackgroundColor(Stories.PALETTE[background]);
                textField.setVisibility(View.VISIBLE);
                textField.requestFocus();
                findViewById(R.id.compose_palette).setVisibility(View.VISIBLE);
                findViewById(R.id.compose_spacer).setVisibility(View.VISIBLE);
                findViewById(R.id.compose_send).setVisibility(View.VISIBLE);
                break;
        }
    }

    @Override
    protected void onKeyboardInsets(int keyboardHeight) {
        // Keeps the text centred in what is left of the screen above the keyboard.
        if (textField == null) return;
        int side = dp(this, 32);
        textField.setPadding(side, dp(this, 96), side, dp(this, 96) + keyboardHeight);
    }

    @Override
    protected void onDestroy() {
        handler.removeCallbacks(timerTick);
        if (recorder != null) recorder.stop(true);
        super.onDestroy();
    }

    // ---- Photo ------------------------------------------------------------------------------

    private void takePhoto() {
        File dir = new File(getCacheDir(), "camera");
        //noinspection ResultOfMethodCallIgnored
        dir.mkdirs();
        File file = new File(dir, "story_" + System.currentTimeMillis() + ".jpg");
        cameraUri = FileProvider.getUriForFile(this, getPackageName() + ".files", file);
        try {
            takePicture.launch(cameraUri);
        } catch (ActivityNotFoundException e) {
            Toast.makeText(this, R.string.error_no_camera, Toast.LENGTH_SHORT).show();
            finish();
        }
    }

    private void preparePhoto(Uri uri) {
        Context app = getApplicationContext();
        findViewById(R.id.compose_loading).setVisibility(View.VISIBLE);
        MediaRepository.IO.execute(() -> {
            MediaRepository.Image image = null;
            android.graphics.Bitmap bitmap = null;
            try {
                image = forFeed
                        ? MediaRepository.compressImage(app, uri, Feed.PHOTO_SIDE, Feed.PHOTO_BYTES)
                        : MediaRepository.compressImage(app, uri);
                bitmap = MediaRepository.decodeBytes(image.bytes, 2048);
            } catch (Exception ignored) {
                // reported below
            }
            MediaRepository.Image result = bitmap == null ? null : image;
            android.graphics.Bitmap preview = bitmap;
            handler.post(() -> {
                if (isFinishing() || isDestroyed()) return;
                findViewById(R.id.compose_loading).setVisibility(View.GONE);
                if (result == null) {
                    Toast.makeText(this, R.string.error_image, Toast.LENGTH_LONG).show();
                    finish();
                    return;
                }
                photo = result;
                ImageView view = findViewById(R.id.compose_image);
                view.setImageBitmap(preview);
                view.setVisibility(View.VISIBLE);
                showCaption();
            });
        });
    }

    private void showCaption() {
        caption.setVisibility(View.VISIBLE);
        findViewById(R.id.compose_send).setVisibility(View.VISIBLE);
    }

    // ---- Video ------------------------------------------------------------------------------

    private void openCamera() {
        PreviewView preview = findViewById(R.id.compose_camera);
        preview.setVisibility(View.VISIBLE);
        findViewById(R.id.compose_video).setVisibility(View.GONE);
        findViewById(R.id.compose_flip).setVisibility(View.VISIBLE);
        record.setVisibility(View.VISIBLE);
        record.setEnabled(false);
        record.setAlpha(1f);
        timer.setText(R.string.story_record_hint);
        recordingStarted = false;
        if (recorder == null) recorder = new VideoNoteRecorder(this, preview, this::onRecorded);
        recorder.open(() -> record.setEnabled(true));
    }

    private void toggleRecording() {
        if (recorder == null) return;
        if (recorder.isRecording()) {
            record.setEnabled(false);
            recorder.stop(false);
        } else {
            recordingStarted = true;
            recorder.start();
            record.setAlpha(0.6f);
            handler.post(timerTick);
        }
    }

    private void onRecorded(@Nullable File file, long durationMs, boolean tooShort) {
        handler.removeCallbacks(timerTick);
        if (isFinishing() || isDestroyed()) return;
        if (file == null) {
            if (!recordingStarted) {
                // The camera itself didn't open.
                Toast.makeText(this, R.string.story_camera_failed, Toast.LENGTH_LONG).show();
                finish();
                return;
            }
            Toast.makeText(this, tooShort ? R.string.story_video_too_short : R.string.story_camera_failed,
                    Toast.LENGTH_SHORT).show();
            openCamera();
            return;
        }
        MediaRepository.IO.execute(() -> {
            byte[] bytes = null;
            try {
                if (file.length() <= MediaRepository.MAX_SPLIT_BYTES) bytes = MediaRepository.readFile(file);
            } catch (Exception ignored) {
                // reported below
            }
            byte[] result = bytes;
            handler.post(() -> {
                if (isFinishing() || isDestroyed()) return;
                if (result == null) {
                    Toast.makeText(this, R.string.story_video_too_large, Toast.LENGTH_LONG).show();
                    openCamera();
                    return;
                }
                videoBytes = result;
                videoDurationMs = durationMs;
                showVideoPreview(file);
            });
        });
    }

    private void showVideoPreview(File file) {
        findViewById(R.id.compose_camera).setVisibility(View.GONE);
        findViewById(R.id.compose_flip).setVisibility(View.GONE);
        record.setVisibility(View.GONE);
        timer.setText("");
        VideoView video = findViewById(R.id.compose_video);
        video.setVisibility(View.VISIBLE);
        video.setOnPreparedListener(player -> {
            player.setLooping(true);
            video.start();
        });
        video.setOnErrorListener((player, what, extra) -> true);
        video.setVideoPath(file.getAbsolutePath());
        showCaption();
    }

    // ---- Post -------------------------------------------------------------------------------

    private void post() {
        Map<String, Object> fields = new HashMap<>();
        byte[] media;
        if (mode == TEXT) {
            String text = textField.getText().toString().trim();
            if (text.isEmpty()) return;
            fields.put("type", Stories.TEXT);
            fields.put("text", text);
            fields.put("bg", background);
            media = null;
        } else if (photo != null) {
            fields.put("type", Stories.IMAGE);
            fields.put("text", caption.getText().toString().trim());
            fields.put("width", photo.width);
            fields.put("height", photo.height);
            media = photo.bytes;
        } else if (videoBytes != null) {
            fields.put("type", Stories.VIDEO);
            fields.put("text", caption.getText().toString().trim());
            fields.put("durationMs", videoDurationMs);
            media = videoBytes;
        } else {
            return;
        }
        Context app = getApplicationContext();
        if (forFeed) fields.remove("type"); // a post is a post, whatever it holds
        (forFeed ? Feed.post(app, user.getUid(), fields, media) : Stories.post(app, user.getUid(), fields, media))
                .addOnFailureListener(e ->
                        Toast.makeText(app, authErrorMessage(app, e), Toast.LENGTH_LONG).show());
        Toast.makeText(this, forFeed ? R.string.feed_posted : R.string.story_posted, Toast.LENGTH_SHORT).show();
        finish();
    }
}
