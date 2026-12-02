package com.example.talkflow.call;

import android.annotation.SuppressLint;
import android.content.Context;
import android.content.Intent;
import android.media.AudioAttributes;
import android.media.AudioManager;
import android.media.Ringtone;
import android.media.RingtoneManager;
import android.media.ToneGenerator;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.VibrationEffect;
import android.util.Log;
import android.os.Vibrator;

import androidx.annotation.Nullable;
import androidx.annotation.StringRes;

import com.example.talkflow.BaseActivity;
import com.example.talkflow.R;
import com.example.talkflow.achievements.AchievementCatalog;
import com.example.talkflow.achievements.Achievements;
import com.example.talkflow.chat.MessageAdapter;
import com.example.talkflow.chat.MessageSender;
import com.example.talkflow.nearby.NearbyLink;
import com.example.talkflow.nearby.NearbySignaling;
import com.example.talkflow.notifications.MessageNotifier;
import com.example.talkflow.notifications.TalkflowMessagingService;
import com.example.talkflow.settings.SettingsActivity;

import com.google.firebase.auth.FirebaseAuth;
import com.google.firebase.auth.FirebaseUser;
import com.google.firebase.firestore.DocumentReference;
import com.google.firebase.firestore.DocumentSnapshot;
import com.google.firebase.firestore.FirebaseFirestore;

import org.webrtc.IceCandidate;
import org.webrtc.PeerConnection;
import org.webrtc.SessionDescription;
import org.webrtc.VideoTrack;

import java.util.Date;
import org.json.JSONObject;

import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * The one call in progress, for the whole process (so the call screen can close and reopen).
 *
 * <p>The setup messages travel through a {@link CallSignaling}: Firestore for normal calls,
 * or a Nearby Connections link for calls started from the Nearby radar (no internet needed).
 * Through Firestore, which works on the free Spark plan:
 * <ul>
 *   <li>The caller writes {@code chats/{chatId}/calls/{callId}} (status "ringing" and the SDP
 *   offer) and a ring marker {@code chats/{chatId}.call}. ICE candidates go to the call's
 *   {@code candidates} subcollection.</li>
 *   <li>The callee's {@link MessageNotifier} already listens to all their chats, sees the
 *   marker and calls {@link #onChatSnapshot}. Accepting writes the SDP answer and
 *   status "accepted"; audio and video then flow directly between the phones.</li>
 *   <li>Either side ends the call by setting the status. The caller removes the marker and
 *   writes the call entry into the chat, so there is exactly one log message per call.</li>
 * </ul>
 */
public final class CallManager {

    public enum State { OUTGOING, INCOMING, CONNECTING, ACTIVE, RECONNECTING, ENDED }

    interface Listener {
        void onCallChanged();
    }

    static final String CALLS = "calls";
    public static final String TAG = "TalkflowCall";
    static final String CANDIDATES = "candidates";

    // calls/{id}.status
    static final String RINGING = "ringing";
    static final String ACCEPTED = "accepted";
    public static final String DECLINED = "declined";
    public static final String BUSY = "busy";
    public static final String CANCELLED = "cancelled";
    public static final String ENDED = "ended";

    // messages/{id}.callStatus of the call entry in the chat
    public static final String LOG_ANSWERED = "answered";
    public static final String LOG_MISSED = "missed";
    public static final String LOG_DECLINED = "declined";
    public static final String LOG_BUSY = "busy";

    /** A call entry I didn't place and didn't answer or decline (shown red, "Missed …"). */
    public static boolean missedByMe(boolean outgoing, @Nullable String callStatus) {
        String status = callStatus == null ? LOG_MISSED : callStatus;
        return !outgoing && !LOG_ANSWERED.equals(status) && !LOG_DECLINED.equals(status);
    }

    /** The caller gives up after this long without an answer. */
    private static final long RING_TIMEOUT_MS = 45_000;
    /** Ring markers older than this are leftovers (e.g. the caller's app died) and are ignored. */
    private static final long RING_FRESH_MS = 60_000;
    private static final long RECONNECT_TIMEOUT_MS = 15_000;
    /** A nearby call that can't connect this long after it was answered has no shared network. */
    private static final long NEARBY_CONNECT_TIMEOUT_MS = 20_000;
    /** "Call ended" stays on screen this long. */
    private static final long ENDED_LINGER_MS = 1_500;

    public static final class Call {
        public final String chatId;
        public final String callId;
        final String myUid;
        public final String otherUid;
        public final boolean outgoing;
        public final boolean video;
        final CallSignaling signaling;
        /** Started from the Nearby radar: signaling over the Nearby link, works offline. */
        final boolean nearby;
        public String otherName;
        public State state;
        /** The callee's phone got the call ("Ringing…" instead of "Calling…"). */
        public boolean ringingRemotely;
        public long connectedAt;
        public boolean remoteCameraOff;
        @StringRes
        int endReason = R.string.call_ended;

        @Nullable
        public CallSession session;
        @Nullable
        public SessionDescription remoteOffer;
        public boolean acceptRequested;
        public boolean answerApplied;
        long disconnectedAt;

        Call(String chatId, String callId, String myUid, String otherUid, String otherName,
             boolean outgoing, boolean video, CallSignaling signaling, boolean nearby) {
            this.chatId = chatId;
            this.callId = callId;
            this.myUid = myUid;
            this.otherUid = otherUid;
            this.otherName = otherName;
            this.outgoing = outgoing;
            this.video = video;
            this.state = outgoing ? State.OUTGOING : State.INCOMING;
            this.signaling = signaling;
            this.nearby = nearby;
        }

        boolean isMuted() {
            return session != null && session.isMuted();
        }

        boolean isSpeakerOn() {
            return session != null && session.isSpeakerOn();
        }

        boolean isCameraOn() {
            return session != null && session.isCameraOn();
        }

        boolean isFrontCamera() {
            return session == null || session.isFrontCamera();
        }

        @Nullable
        VideoTrack localVideo() {
            return session == null ? null : session.localVideo();
        }

        @Nullable
        VideoTrack remoteVideo() {
            return session == null ? null : session.remoteVideo();
        }
    }

    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    /** Calls already rung (or answered "busy") in this process, so a marker never rings twice. */
    private static final Set<String> HANDLED = new LinkedHashSet<>();

    @Nullable
    private static Call current;
    @Nullable
    private static Listener listener;
    @SuppressLint("StaticFieldLeak") // always the application context
    private static Context app;

    @Nullable
    private static Ringtone ringtone;
    @Nullable
    private static Vibrator vibrator;
    @Nullable
    private static ToneGenerator ringback;
    /** A nearby call just failed for lack of a shared network; the Nearby screen explains why. */
    private static boolean nearbyNetworkHint;

    private CallManager() {
    }

    @Nullable
    static Call current() {
        return current;
    }

    /** True while a call is ringing or in progress. */
    static boolean isBusy() {
        return current != null && current.state != State.ENDED;
    }

    static void setListener(@Nullable Listener l) {
        listener = l;
    }

    // ---- Outgoing -------------------------------------------------------------------------

    /** Starts calling the other member of {@code chatId}. Returns false if that isn't possible now. */
    static boolean startOutgoing(Context context, String chatId, String otherName, boolean video) {
        FirebaseUser me = FirebaseAuth.getInstance().getCurrentUser();
        if (me == null || isBusy()) return false;
        app = context.getApplicationContext();
        String otherUid = BaseActivity.otherMember(chatId, me.getUid());
        if (otherUid.equals(me.getUid())) return false; // Saved Messages
        String callId = FirestoreSignaling.newCallId(chatId);
        Call call = new Call(chatId, callId, me.getUid(), otherUid, otherName, true, video,
                new FirestoreSignaling(chatId, callId), false);
        HANDLED.add(callId);
        ring(call, BaseActivity.myName(me));
        return true;
    }

    /**
     * Starts calling a person found on the Nearby radar, over the Nearby link {@code endpointId}.
     * Needs no internet; the two phones must share a Wi-Fi network or hotspot for the media.
     */
    static boolean startOutgoingNearby(Context context, String peerUid, String endpointId,
                                       String otherName, boolean video) {
        FirebaseUser me = FirebaseAuth.getInstance().getCurrentUser();
        if (me == null || isBusy() || peerUid.equals(me.getUid())) return false;
        app = context.getApplicationContext();
        String callId = UUID.randomUUID().toString();
        Call call = new Call(BaseActivity.chatIdFor(me.getUid(), peerUid), callId, me.getUid(), peerUid,
                otherName, true, video, new NearbySignaling(endpointId), true);
        ring(call, BaseActivity.myName(me));
        return true;
    }

    private static void ring(Call call, String myName) {
        current = call;
        call.signaling.invite(call, myName);
        call.session = newSession(call);
        call.session.createOffer();
        call.signaling.listen(call);
        call.signaling.listenCandidates(call);
        startRingback();
        MAIN.postDelayed(() -> {
            if (current == call && call.state == State.OUTGOING) {
                end(call, CANCELLED, R.string.call_no_answer, true);
            }
        }, RING_TIMEOUT_MS);
        notifyChanged();
    }

    private static CallSession newSession(Call call) {
        // A phone that is the hotspot for a nearby call needs WebRTC's own interface list.
        boolean local = call.nearby && CallSession.hostsLocalNetwork(app);
        return new CallSession(app, call.video, local, new SessionEvents(call));
    }

    // ---- Incoming -------------------------------------------------------------------------

    /**
     * Called by {@link MessageNotifier} for every chat in its live snapshots: rings for a new
     * call marker, and stops ringing when the caller gave up (the marker disappeared).
     */
    @SuppressWarnings("unchecked")
    public static void onChatSnapshot(Context context, DocumentSnapshot chat, String myUid) {
        Object raw = chat.get("call");
        Map<String, Object> marker = raw instanceof Map ? (Map<String, Object>) raw : null;
        String id = marker == null ? null : stringOf(marker.get("id"));

        Call ringing = current;
        if (ringing != null && !ringing.outgoing && ringing.state == State.INCOMING
                && ringing.chatId.equals(chat.getId()) && !ringing.callId.equals(id)) {
            end(ringing, CANCELLED, R.string.call_missed, false);
        }
        if (id == null || marker == null) return;
        String callerId = stringOf(marker.get("callerId"));
        if (callerId == null || callerId.equals(myUid)) return;
        Date startedAt = chat.getDate("call.startedAt", DocumentSnapshot.ServerTimestampBehavior.ESTIMATE);
        if (startedAt == null || Math.abs(System.currentTimeMillis() - startedAt.getTime()) > RING_FRESH_MS) {
            return;
        }
        if (!HANDLED.add(id)) return;
        if (HANDLED.size() > 50) HANDLED.remove(HANDLED.iterator().next());

        app = context.getApplicationContext();
        boolean video = Boolean.TRUE.equals(marker.get("video"));
        String name = nameOf(chat, callerId);
        if (name == null) name = SettingsActivity.localized(app).getString(R.string.app_name);
        if (isBusy()) {
            FirestoreSignaling.busy(chat.getId(), id);
            return;
        }
        ringIncoming(new Call(chat.getId(), id, myUid, callerId, name, false, video,
                new FirestoreSignaling(chat.getId(), id), false));
    }

    private static void ringIncoming(Call call) {
        boolean video = call.video;
        current = call;
        call.signaling.sendRinging(call);
        call.signaling.listen(call);
        startRinging();
        TalkflowMessagingService.showIncomingCall(app, call);
        if (MessageNotifier.appInForeground) {
            // The app is on screen: show the full call screen right away, like WhatsApp.
            app.startActivity(CallActivity.intent(app, call.chatId, call.otherName, video, CallActivity.ACTION_SHOW)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        }
        MAIN.postDelayed(() -> {
            if (current == call && call.state == State.INCOMING) {
                end(call, CANCELLED, R.string.call_missed, false);
            }
        }, RING_TIMEOUT_MS + 15_000); // the caller normally cancels first
        notifyChanged();
    }

    /** {@link NearbyLink} got a call invite from the phone behind {@code endpointId}. */
    public static void onNearbyInvite(Context context, String endpointId, String peerUid, String name,
                               String callId, boolean video) {
        FirebaseUser me = FirebaseAuth.getInstance().getCurrentUser();
        if (me == null || peerUid.equals(me.getUid()) || !HANDLED.add(callId)) return;
        if (HANDLED.size() > 50) HANDLED.remove(HANDLED.iterator().next());
        app = context.getApplicationContext();
        Call mine = current;
        // Both of us pressed call at the same moment: the call of the lower uid goes ahead.
        boolean crossed = mine != null && mine.nearby && mine.outgoing && mine.state == State.OUTGOING
                && mine.otherUid.equals(peerUid);
        if (crossed && me.getUid().compareTo(peerUid) < 0) return; // they will answer mine
        if (isBusy() && !crossed) {
            NearbySignaling.busy(endpointId, callId);
            return;
        }
        if (name.isEmpty()) name = SettingsActivity.localized(app).getString(R.string.app_name);
        NearbySignaling signaling = new NearbySignaling(endpointId);
        Call call = new Call(BaseActivity.chatIdFor(me.getUid(), peerUid), callId, me.getUid(), peerUid,
                name, false, video, signaling, true);
        if (crossed) {
            // Drop my own attempt quietly and answer theirs straight away.
            mine.state = State.ENDED;
            stopRingback();
            mine.signaling.close(mine);
            if (mine.session != null) {
                mine.session.dispose();
                mine.session = null;
            }
            NearbyLink.hold(endpointId); // closing my attempt released the shared link
            current = call;
            call.signaling.sendRinging(call);
            accept();
            return;
        }
        ringIncoming(call);
    }

    /** A signaling message for the nearby call {@code callId} (main thread). */
    public static void onNearbyMessage(String endpointId, String callId, String type, JSONObject message) {
        Call call = current;
        if (call == null || !call.nearby || call.state == State.ENDED || !call.callId.equals(callId)
                || !(call.signaling instanceof NearbySignaling)) {
            return;
        }
        NearbySignaling signaling = (NearbySignaling) call.signaling;
        if (signaling.endpointId.equals(endpointId)) signaling.onMessage(call, type, message);
    }

    /** The Nearby link dropped. A connected call goes on; one still being set up can't. */
    public static void onNearbyLinkLost(String endpointId) {
        Call call = current;
        if (call == null || !call.nearby || !(call.signaling instanceof NearbySignaling)
                || !((NearbySignaling) call.signaling).endpointId.equals(endpointId)) {
            return;
        }
        if (call.state == State.OUTGOING || call.state == State.CONNECTING) {
            end(call, ENDED, R.string.call_nearby_lost, false);
        } else if (call.state == State.INCOMING) {
            end(call, CANCELLED, R.string.call_missed, false);
        }
    }

    /** True once after a nearby call failed because the phones share no network. */
    public static boolean consumeNearbyNetworkHint() {
        boolean hint = nearbyNetworkHint;
        nearbyNetworkHint = false;
        return hint;
    }

    /** Answers the ringing call. The call screen asks for the microphone/camera first. */
    static void accept() {
        Call call = current;
        if (call == null || call.outgoing || call.state != State.INCOMING) return;
        stopRinging();
        TalkflowMessagingService.cancelIncomingCall(app);
        call.acceptRequested = true;
        call.state = State.CONNECTING;
        call.session = newSession(call);
        call.signaling.listenCandidates(call);
        if (call.remoteOffer != null) applyOffer(call);
        watchConnecting(call);
        notifyChanged();
    }

    /** Declines the ringing call, or hangs up / cancels the current one. */
    public static void hangUp() {
        Call call = current;
        if (call == null || call.state == State.ENDED) return;
        switch (call.state) {
            case OUTGOING:
                end(call, CANCELLED, R.string.call_ended, true);
                break;
            case INCOMING:
                end(call, DECLINED, R.string.call_declined_by_you, true);
                break;
            default:
                end(call, ENDED, R.string.call_ended, true);
        }
    }

    /** Declines a call from its notification, even if this process no longer knows about it. */
    static void decline(Context context, String chatId, String callId) {
        Call call = current;
        if (call != null && call.callId.equals(callId)) {
            if (call.state == State.INCOMING) end(call, DECLINED, R.string.call_declined_by_you, true);
            return;
        }
        TalkflowMessagingService.cancelIncomingCall(context);
        FirestoreSignaling.decline(chatId, callId);
    }

    // ---- Controls -------------------------------------------------------------------------

    static void setMuted(boolean muted) {
        Call call = current;
        if (call == null || call.session == null) return;
        call.session.setMuted(muted);
        notifyChanged();
    }

    static void setSpeakerOn(boolean on) {
        Call call = current;
        if (call == null || call.session == null) return;
        call.session.setSpeakerOn(on);
        notifyChanged();
    }

    static void setCameraOn(boolean on) {
        Call call = current;
        if (call == null || call.session == null) return;
        call.session.setCameraOn(on);
        call.signaling.sendCameraOff(call, !on);
        notifyChanged();
    }

    static void switchCamera() {
        Call call = current;
        if (call == null || call.session == null) return;
        call.session.switchCamera(CallManager::notifyChanged);
    }

    // ---- Signaling ------------------------------------------------------------------------

    /** Caller: the callee accepted and sent their SDP answer. */
    public static void applyAnswer(Call call, String answer) {
        if (call.session == null) return;
        call.answerApplied = true;
        call.state = State.CONNECTING;
        stopRingback();
        call.session.setRemoteDescription(new SessionDescription(SessionDescription.Type.ANSWER, answer));
        watchConnecting(call);
    }

    /**
     * Offline, two phones without a common network produce no usable ICE candidates and WebRTC
     * may never report a failure, so a nearby call gets a deadline to connect.
     */
    private static void watchConnecting(Call call) {
        if (!call.nearby) return;
        MAIN.postDelayed(() -> {
            if (current == call && call.state == State.CONNECTING && call.connectedAt == 0) {
                nearbyNetworkHint = true;
                end(call, ENDED, R.string.call_nearby_no_network, true);
            }
        }, NEARBY_CONNECT_TIMEOUT_MS);
    }

    public static void applyOffer(Call call) {
        if (call.answerApplied || call.session == null || call.remoteOffer == null) return;
        call.answerApplied = true;
        call.session.setRemoteDescription(call.remoteOffer); // CallSession answers it
    }

    /** WebRTC events for one call, delivered on the main thread. */
    private static final class SessionEvents implements CallSession.Events {
        private final Call call;

        SessionEvents(Call call) {
            this.call = call;
        }

        @Override
        public void onLocalDescription(SessionDescription sdp) {
            if (call.state == State.ENDED) return;
            if (call.outgoing) {
                call.signaling.sendOffer(call, sdp.description);
            } else {
                call.signaling.sendAnswer(call, sdp.description);
            }
        }

        @Override
        public void onLocalCandidate(IceCandidate candidate) {
            if (call.state == State.ENDED) return;
            call.signaling.sendCandidate(call, candidate);
        }

        @Override
        public void onIceState(PeerConnection.IceConnectionState state) {
            if (current != call || call.state == State.ENDED) return;
            switch (state) {
                case CONNECTED:
                case COMPLETED:
                    if (call.connectedAt == 0) {
                        call.connectedAt = System.currentTimeMillis();
                        if (call.video) {
                            Achievements.note(AchievementCatalog.CALLS, AchievementCatalog.VIDEO_CALL);
                        } else {
                            Achievements.note(AchievementCatalog.CALLS);
                        }
                    }
                    call.state = State.ACTIVE;
                    call.disconnectedAt = 0;
                    notifyChanged();
                    break;
                case DISCONNECTED:
                    if (call.state != State.ACTIVE) break;
                    call.state = State.RECONNECTING;
                    long stamp = System.currentTimeMillis();
                    call.disconnectedAt = stamp;
                    MAIN.postDelayed(() -> {
                        if (current == call && call.state == State.RECONNECTING && call.disconnectedAt == stamp) {
                            end(call, ENDED, R.string.call_connection_lost, true);
                        }
                    }, RECONNECT_TIMEOUT_MS);
                    notifyChanged();
                    break;
                case FAILED:
                    // Never connected: the networks blocked a direct connection (a TURN relay fixes this).
                    Log.w(TAG, "ICE failed, connected before: " + (call.connectedAt > 0));
                    if (call.nearby && call.connectedAt == 0) nearbyNetworkHint = true;
                    end(call, ENDED, call.connectedAt > 0 ? R.string.call_connection_lost
                            : call.nearby ? R.string.call_nearby_no_network : R.string.call_unreachable, true);
                    break;
                default:
                    break;
            }
        }

        @Override
        public void onRemoteVideo(VideoTrack track) {
            notifyChanged();
        }

        @Override
        public void onError(String message) {
            Log.w(TAG, "WebRTC error: " + message);
            if (current == call) end(call, ENDED, R.string.call_failed, true);
        }
    }

    // ---- Ending ---------------------------------------------------------------------------

    /**
     * Ends the call locally. {@code status} is the call's final status; it is sent to the
     * other side when {@code write} is true (we ended it), not when they did.
     */
    public static void end(Call call, String status, @StringRes int reason, boolean write) {
        if (call.state == State.ENDED) return;
        if (write) call.signaling.sendStatus(call, status);
        boolean wasConnected = call.connectedAt > 0;
        call.state = State.ENDED;
        call.endReason = reason;
        stopRinging();
        stopRingback();
        call.signaling.close(call);
        if (app != null) TalkflowMessagingService.cancelIncomingCall(app);
        notifyChanged(); // the call screen detaches its renderers before the tracks go away
        if (call.session != null) {
            call.session.dispose();
            call.session = null;
        }
        if (app != null) CallService.stop(app);
        if (call.outgoing) writeLog(call, status, wasConnected);
        MAIN.postDelayed(() -> {
            if (current == call) {
                current = null;
                notifyChanged();
            }
        }, ENDED_LINGER_MS);
    }

    /** The "Voice call · 2:31" / "Missed voice call" entry in the chat, written by the caller. */
    private static void writeLog(Call call, String status, boolean connected) {
        if (app == null) return;
        String log;
        if (connected) {
            log = LOG_ANSWERED;
        } else if (DECLINED.equals(status)) {
            log = LOG_DECLINED;
        } else if (BUSY.equals(status)) {
            log = LOG_BUSY;
        } else {
            log = LOG_MISSED;
        }
        boolean missed = LOG_MISSED.equals(log) || LOG_BUSY.equals(log);
        Map<String, Object> fields = new HashMap<>();
        fields.put("type", MessageAdapter.Message.CALL);
        fields.put("text", "");
        fields.put("callId", call.callId);
        fields.put("video", call.video);
        fields.put("callStatus", log);
        fields.put("durationMs", connected ? System.currentTimeMillis() - call.connectedAt : 0L);
        Context text = SettingsActivity.localized(app);
        String preview = text.getString(missed
                ? (call.video ? R.string.preview_missed_video_call : R.string.preview_missed_voice_call)
                : (call.video ? R.string.preview_video_call : R.string.preview_voice_call));
        DocumentReference chatRef = FirebaseFirestore.getInstance().collection(BaseActivity.CHATS)
                .document(call.chatId);
        // Only a missed call counts as unread, which makes MessageNotifier notify the callee. A
        // nearby call may be logged hours later (when internet returns), so it never counts.
        MessageSender.send(app, chatRef, call.myUid, call.otherUid, fields, preview, null, null,
                missed && !call.nearby);
    }

    public static void notifyChanged() {
        if (listener != null) listener.onCallChanged();
        if (app != null) CallService.refresh(app);
    }

    // ---- Sounds ---------------------------------------------------------------------------

    /** The phone's ringtone (looping) and vibration, following the ringer mode. */
    @SuppressWarnings("deprecation")
    private static void startRinging() {
        stopRinging();
        AudioManager audio = app.getSystemService(AudioManager.class);
        int mode = audio == null ? AudioManager.RINGER_MODE_NORMAL : audio.getRingerMode();
        AudioAttributes attributes = new AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_NOTIFICATION_RINGTONE)
                .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                .build();
        if (mode == AudioManager.RINGER_MODE_NORMAL) {
            Uri uri = RingtoneManager.getActualDefaultRingtoneUri(app, RingtoneManager.TYPE_RINGTONE);
            if (uri == null) uri = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE);
            ringtone = RingtoneManager.getRingtone(app, uri);
            if (ringtone != null) {
                ringtone.setAudioAttributes(attributes);
                if (Build.VERSION.SDK_INT >= 28) ringtone.setLooping(true);
                ringtone.play();
                if (Build.VERSION.SDK_INT < 28) MAIN.postDelayed(REPLAY_RINGTONE, 1_000);
            }
        }
        if (mode != AudioManager.RINGER_MODE_SILENT) {
            vibrator = app.getSystemService(Vibrator.class);
            if (vibrator != null && vibrator.hasVibrator()) {
                long[] pattern = {0, 1_000, 1_000};
                if (Build.VERSION.SDK_INT >= 26) {
                    vibrator.vibrate(VibrationEffect.createWaveform(pattern, 0), attributes);
                } else {
                    vibrator.vibrate(pattern, 0);
                }
            }
        }
    }

    /** Ringtone.setLooping needs Android 9; older versions restart it when it finishes. */
    private static final Runnable REPLAY_RINGTONE = new Runnable() {
        @Override
        public void run() {
            if (ringtone == null) return;
            if (!ringtone.isPlaying()) ringtone.play();
            MAIN.postDelayed(this, 1_000);
        }
    };

    private static void stopRinging() {
        MAIN.removeCallbacks(REPLAY_RINGTONE);
        if (ringtone != null) {
            ringtone.stop();
            ringtone = null;
        }
        if (vibrator != null) {
            vibrator.cancel();
            vibrator = null;
        }
    }

    /** The "ringing" tone the caller hears while waiting. */
    private static void startRingback() {
        stopRingback();
        try {
            ringback = new ToneGenerator(AudioManager.STREAM_VOICE_CALL, 70);
            ringback.startTone(ToneGenerator.TONE_SUP_RINGTONE);
        } catch (RuntimeException e) {
            ringback = null; // tone generator unavailable on this device
        }
    }

    private static void stopRingback() {
        if (ringback != null) {
            ringback.stopTone();
            ringback.release();
            ringback = null;
        }
    }

    // ---- Helpers --------------------------------------------------------------------------

    @Nullable
    private static String stringOf(@Nullable Object value) {
        return value instanceof String ? (String) value : null;
    }

    @SuppressWarnings("unchecked")
    @Nullable
    private static String nameOf(DocumentSnapshot chat, String uid) {
        Object names = chat.get("names");
        if (!(names instanceof Map)) return null;
        Object name = ((Map<String, Object>) names).get(uid);
        return name == null || name.toString().isEmpty() ? null : name.toString();
    }
}
