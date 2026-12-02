package com.example.talkflow.call;

import android.Manifest;
import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.res.ColorStateList;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.View;
import android.view.WindowManager;
import android.widget.ImageButton;
import android.widget.TextView;
import android.widget.Toast;

import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.annotation.Nullable;
import androidx.core.content.ContextCompat;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowCompat;
import androidx.core.widget.ImageViewCompat;

import com.example.talkflow.BaseActivity;
import com.example.talkflow.R;
import com.example.talkflow.media.AvatarLoader;
import com.example.talkflow.nearby.NearbyActivity;
import com.example.talkflow.nearby.NearbyLink;
import com.example.talkflow.settings.NotificationSettingsActivity;

import org.webrtc.RendererCommon;
import org.webrtc.SurfaceViewRenderer;
import org.webrtc.VideoTrack;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Full-screen voice / video call: outgoing, ringing (also over the lock screen) and in
 * progress. The call itself lives in {@link CallManager}, so this screen can be left and
 * reopened from the ongoing call notification.
 */
public class CallActivity extends BaseActivity implements CallManager.Listener {

    static final String EXTRA_CHAT_ID = "chat_id";
    static final String EXTRA_NAME = "name";
    static final String EXTRA_VIDEO = "video";
    static final String EXTRA_ACTION = "action";
    /** A call to someone on the Nearby radar: their uid and the Nearby endpoint to signal over. */
    static final String EXTRA_PEER_UID = "peer_uid";
    static final String EXTRA_ENDPOINT_ID = "endpoint_id";

    /** Start calling the other member of the chat. */
    static final String ACTION_START = "start";
    /** Just show the current call. */
    public static final String ACTION_SHOW = "show";
    /** Answer the ringing call (the notification's Accept button). */
    public static final String ACTION_ACCEPT = "accept";

    private static final long CLOSE_AFTER_END_MS = 1_200;

    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Runnable tick = new Runnable() {
        @Override
        public void run() {
            CallManager.Call call = CallManager.current();
            if (call != null && call.state == CallManager.State.ACTIVE) {
                statusView.setText(statusText(CallActivity.this, call));
            }
            handler.postDelayed(this, 1_000);
        }
    };

    private SurfaceViewRenderer bigVideo;
    private SurfaceViewRenderer smallVideo;
    private TextView avatarView;
    private TextView nameView;
    private TextView statusView;
    private TextView labelView;
    private View controls;
    private View incomingControls;
    private ImageButton speakerButton;
    private ImageButton cameraButton;
    private ImageButton switchButton;
    private ImageButton muteButton;

    @Nullable
    private VideoTrack bigTrack;
    @Nullable
    private VideoTrack smallTrack;
    @Nullable
    private String boundAvatarUid;
    private boolean closing;
    private boolean waitingForPermission;
    @Nullable
    private Runnable afterPermission;

    private final ActivityResultLauncher<String[]> permissions =
            registerForActivityResult(new ActivityResultContracts.RequestMultiplePermissions(), result -> {
                waitingForPermission = false;
                Runnable next = afterPermission;
                afterPermission = null;
                if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO)
                        != PackageManager.PERMISSION_GRANTED) {
                    Toast.makeText(this, R.string.call_permission_needed, Toast.LENGTH_LONG).show();
                    if (!CallManager.isBusy()) finish();
                    return;
                }
                if (next != null) next.run();
                render();
            });

    public static Intent intent(Context context, String chatId, String name, boolean video, String action) {
        return new Intent(context, CallActivity.class)
                .putExtra(EXTRA_CHAT_ID, chatId)
                .putExtra(EXTRA_NAME, name)
                .putExtra(EXTRA_VIDEO, video)
                .putExtra(EXTRA_ACTION, action)
                .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP);
    }

    /** Calls the other member of {@code chatId}, or returns to the call already in progress. */
    public static void startOutgoing(Activity activity, String chatId, String name, boolean video) {
        CallManager.Call call = CallManager.current();
        if (call != null && CallManager.isBusy()) {
            if (call.chatId.equals(chatId)) {
                activity.startActivity(intent(activity, chatId, call.otherName, call.video, ACTION_SHOW));
            } else {
                Toast.makeText(activity, R.string.call_already_in_call, Toast.LENGTH_SHORT).show();
            }
            return;
        }
        activity.startActivity(intent(activity, chatId, name, video, ACTION_START));
    }

    /** Calls a person found on the Nearby radar; works without internet. */
    public static void startOutgoingNearby(Activity activity, String myUid, NearbyLink.Peer peer, boolean video) {
        if (CallManager.isBusy()) {
            Toast.makeText(activity, R.string.call_already_in_call, Toast.LENGTH_SHORT).show();
            return;
        }
        activity.startActivity(intent(activity, chatIdFor(myUid, peer.uid), peer.name, video, ACTION_START)
                .putExtra(EXTRA_PEER_UID, peer.uid)
                .putExtra(EXTRA_ENDPOINT_ID, peer.endpointId));
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        if (requireUser() == null) return;
        showOverLockScreen();
        setContentView(R.layout.activity_call);
        setupEdgeToEdge(findViewById(R.id.call_info), findViewById(R.id.bottom_bar), false);
        WindowCompat.getInsetsController(getWindow(), getWindow().getDecorView())
                .setAppearanceLightNavigationBars(false);

        bigVideo = findViewById(R.id.big_video);
        smallVideo = findViewById(R.id.small_video);
        avatarView = findViewById(R.id.call_avatar);
        nameView = findViewById(R.id.call_name);
        statusView = findViewById(R.id.call_status);
        labelView = findViewById(R.id.call_label);
        controls = findViewById(R.id.call_controls);
        incomingControls = findViewById(R.id.incoming_controls);
        speakerButton = findViewById(R.id.button_speaker);
        cameraButton = findViewById(R.id.button_camera);
        switchButton = findViewById(R.id.button_switch_camera);
        muteButton = findViewById(R.id.button_mute);

        bigVideo.init(CallSession.eglContext(), null);
        bigVideo.setScalingType(RendererCommon.ScalingType.SCALE_ASPECT_FILL);
        bigVideo.setEnableHardwareScaler(true);
        smallVideo.init(CallSession.eglContext(), null);
        smallVideo.setScalingType(RendererCommon.ScalingType.SCALE_ASPECT_FILL);
        smallVideo.setEnableHardwareScaler(true);
        smallVideo.setZOrderMediaOverlay(true);

        speakerButton.setOnClickListener(v -> {
            CallManager.Call call = CallManager.current();
            if (call != null) CallManager.setSpeakerOn(!call.isSpeakerOn());
        });
        muteButton.setOnClickListener(v -> {
            CallManager.Call call = CallManager.current();
            if (call != null) CallManager.setMuted(!call.isMuted());
        });
        cameraButton.setOnClickListener(v -> {
            CallManager.Call call = CallManager.current();
            if (call != null) CallManager.setCameraOn(!call.isCameraOn());
        });
        switchButton.setOnClickListener(v -> CallManager.switchCamera());
        findViewById(R.id.button_end).setOnClickListener(v -> CallManager.hangUp());
        findViewById(R.id.button_decline).setOnClickListener(v -> CallManager.hangUp());
        findViewById(R.id.button_accept).setOnClickListener(v -> accept());

        // After a recreation the call (if any) is already running: just show it.
        handleIntent(getIntent(), savedInstanceState != null);
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        handleIntent(intent, false);
    }

    private void handleIntent(Intent intent, boolean restored) {
        String action = restored ? ACTION_SHOW : intent.getStringExtra(EXTRA_ACTION);
        String chatId = intent.getStringExtra(EXTRA_CHAT_ID);
        String name = intent.getStringExtra(EXTRA_NAME);
        boolean video = intent.getBooleanExtra(EXTRA_VIDEO, false);
        String peerUid = intent.getStringExtra(EXTRA_PEER_UID);
        String endpointId = intent.getStringExtra(EXTRA_ENDPOINT_ID);
        boolean nearby = peerUid != null && endpointId != null;
        if (ACTION_START.equals(action) && chatId != null && !CallManager.isBusy()) {
            withPermissions(video, nearby, () -> {
                String otherName = name == null ? "" : name;
                if (nearby ? CallManager.startOutgoingNearby(this, peerUid, endpointId, otherName, video)
                        : CallManager.startOutgoing(this, chatId, otherName, video)) {
                    CallService.start(this);
                } else {
                    Toast.makeText(this, R.string.call_failed, Toast.LENGTH_SHORT).show();
                    finish();
                }
            });
        } else if (ACTION_ACCEPT.equals(action)) {
            accept();
        }
        render();
    }

    private void accept() {
        CallManager.Call call = CallManager.current();
        if (call == null || call.state != CallManager.State.INCOMING) return;
        withPermissions(call.video, call.nearby, () -> {
            CallManager.accept();
            CallService.start(this);
        });
    }

    /** Microphone (and camera for video) are needed; notifications are nice to have. */
    private void withPermissions(boolean video, boolean nearby, Runnable then) {
        List<String> missing = new ArrayList<>();
        if (!granted(Manifest.permission.RECORD_AUDIO)) missing.add(Manifest.permission.RECORD_AUDIO);
        if (video && !granted(Manifest.permission.CAMERA)) missing.add(Manifest.permission.CAMERA);
        // Android 17: a nearby call talks to the other phone over the local network.
        if (nearby && Build.VERSION.SDK_INT >= NearbyActivity.LOCAL_NETWORK_SDK
                && !granted(NearbyActivity.ACCESS_LOCAL_NETWORK)) {
            missing.add(NearbyActivity.ACCESS_LOCAL_NETWORK);
        }
        if (Build.VERSION.SDK_INT >= 33 && !granted(Manifest.permission.POST_NOTIFICATIONS)) {
            missing.add(Manifest.permission.POST_NOTIFICATIONS);
        }
        if (missing.isEmpty() || (missing.size() == 1
                && Manifest.permission.POST_NOTIFICATIONS.equals(missing.get(0))
                && NotificationSettingsActivity.permissionAlreadyAsked(this))) {
            then.run();
            return;
        }
        if (missing.contains(Manifest.permission.POST_NOTIFICATIONS)) {
            NotificationSettingsActivity.markPermissionAsked(this);
        }
        waitingForPermission = true;
        afterPermission = then;
        permissions.launch(missing.toArray(new String[0]));
    }

    private boolean granted(String permission) {
        return ContextCompat.checkSelfPermission(this, permission) == PackageManager.PERMISSION_GRANTED;
    }

    @SuppressWarnings("deprecation")
    private void showOverLockScreen() {
        if (Build.VERSION.SDK_INT >= 27) {
            setShowWhenLocked(true);
            setTurnScreenOn(true);
        } else {
            getWindow().addFlags(WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED
                    | WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON);
        }
    }

    @Override
    protected void onStart() {
        super.onStart();
        CallManager.setListener(this);
        handler.post(tick);
        render();
    }

    @Override
    protected void onStop() {
        CallManager.setListener(null);
        handler.removeCallbacks(tick);
        showVideo(null, false, null, false);
        super.onStop();
    }

    @Override
    protected void onDestroy() {
        handler.removeCallbacksAndMessages(null);
        if (bigVideo != null) bigVideo.release();
        if (smallVideo != null) smallVideo.release();
        super.onDestroy();
    }

    @Override
    public void onCallChanged() {
        render();
    }

    private void render() {
        if (nameView == null || isFinishing()) return;
        CallManager.Call call = CallManager.current();
        if (call == null) {
            if (!waitingForPermission) finish();
            return;
        }
        nameView.setText(call.otherName);
        if (!call.otherUid.equals(boundAvatarUid)) {
            boundAvatarUid = call.otherUid;
            AvatarLoader.bind(avatarView, call.otherUid, call.otherName);
        }
        labelView.setText(call.video ? R.string.call_label_video : R.string.call_label_voice);
        statusView.setText(statusText(this, call));

        boolean ended = call.state == CallManager.State.ENDED;
        boolean incoming = call.state == CallManager.State.INCOMING;
        incomingControls.setVisibility(incoming ? View.VISIBLE : View.GONE);
        controls.setVisibility(incoming || ended ? View.GONE : View.VISIBLE);
        if (call.video) {
            getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        }

        // Video: the other person full screen and me in the corner; while it rings, my camera fills the screen.
        VideoTrack local = !ended && call.isCameraOn() ? call.localVideo() : null;
        boolean connected = call.state == CallManager.State.ACTIVE || call.state == CallManager.State.RECONNECTING;
        VideoTrack remote = !ended && connected && !call.remoteCameraOff ? call.remoteVideo() : null;
        boolean front = call.isFrontCamera();
        if (remote != null) {
            showVideo(remote, false, local, front);
        } else {
            showVideo(local, front, null, false);
        }
        avatarView.setVisibility(bigTrack == null ? View.VISIBLE : View.GONE);

        boolean video = call.video;
        cameraButton.setVisibility(video ? View.VISIBLE : View.GONE);
        switchButton.setVisibility(video ? View.VISIBLE : View.GONE);
        switchButton.setEnabled(call.isCameraOn());
        switchButton.setAlpha(call.isCameraOn() ? 1f : 0.4f);
        cameraButton.setImageResource(call.isCameraOn() ? R.drawable.ic_videocam : R.drawable.ic_videocam_off);
        cameraButton.setContentDescription(getString(call.isCameraOn() ? R.string.call_camera_off : R.string.call_camera_on));
        setToggled(cameraButton, !call.isCameraOn());
        setToggled(muteButton, call.isMuted());
        muteButton.setContentDescription(getString(call.isMuted() ? R.string.call_unmute : R.string.call_mute));
        setToggled(speakerButton, call.isSpeakerOn());

        if (ended && !closing) {
            closing = true;
            handler.postDelayed(this::finish, CLOSE_AFTER_END_MS);
        }
    }

    /** Toggled-on buttons are white with a dark icon, like WhatsApp. */
    private void setToggled(ImageButton button, boolean on) {
        ViewCompat.setBackgroundTintList(button, ColorStateList.valueOf(ContextCompat.getColor(this,
                on ? R.color.tf_call_control_on : R.color.tf_call_control)));
        ImageViewCompat.setImageTintList(button, ColorStateList.valueOf(ContextCompat.getColor(this,
                on ? R.color.tf_call_icon_on : R.color.white)));
        button.setActivated(on);
    }

    private void showVideo(@Nullable VideoTrack big, boolean bigMirror,
                           @Nullable VideoTrack small, boolean smallMirror) {
        if (bigVideo == null) return;
        if (big != bigTrack) {
            detach(bigTrack, bigVideo);
            bigTrack = big;
            bigVideo.clearImage();
            if (big != null) big.addSink(bigVideo);
        }
        if (small != smallTrack) {
            detach(smallTrack, smallVideo);
            smallTrack = small;
            smallVideo.clearImage();
            if (small != null) small.addSink(smallVideo);
        }
        bigVideo.setMirror(bigMirror);
        smallVideo.setMirror(smallMirror);
        bigVideo.setVisibility(big == null ? View.GONE : View.VISIBLE);
        smallVideo.setVisibility(small == null ? View.GONE : View.VISIBLE);
    }

    private static void detach(@Nullable VideoTrack track, SurfaceViewRenderer renderer) {
        if (track == null) return;
        try {
            track.removeSink(renderer);
        } catch (IllegalStateException e) {
            // The track was already disposed with its call.
        }
    }

    /** "Calling…", "Ringing…", "2:31", "Reconnecting…", "Call ended"… for the screen and the notification. */
    public static String statusText(Context context, CallManager.Call call) {
        switch (call.state) {
            case OUTGOING:
                return context.getString(call.ringingRemotely ? R.string.call_ringing : R.string.call_calling);
            case INCOMING:
                return context.getString(call.video ? R.string.incoming_video_call : R.string.incoming_voice_call);
            case CONNECTING:
                return context.getString(R.string.call_connecting);
            case RECONNECTING:
                return context.getString(R.string.call_reconnecting);
            case ACTIVE:
                return formatElapsed(System.currentTimeMillis() - call.connectedAt);
            default:
                return context.getString(call.endReason);
        }
    }

    public static String formatElapsed(long millis) {
        long seconds = Math.max(0, millis / 1000);
        if (seconds >= 3600) {
            return String.format(Locale.ROOT, "%d:%02d:%02d", seconds / 3600, (seconds / 60) % 60, seconds % 60);
        }
        return String.format(Locale.ROOT, "%d:%02d", seconds / 60, seconds % 60);
    }
}
