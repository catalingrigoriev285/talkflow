package com.example.talkflow;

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

import com.google.firebase.auth.FirebaseAuth;
import com.google.firebase.auth.FirebaseUser;
import com.google.firebase.firestore.DocumentChange;
import com.google.firebase.firestore.DocumentReference;
import com.google.firebase.firestore.DocumentSnapshot;
import com.google.firebase.firestore.FieldPath;
import com.google.firebase.firestore.FieldValue;
import com.google.firebase.firestore.FirebaseFirestore;
import com.google.firebase.firestore.FirebaseFirestoreException;
import com.google.firebase.firestore.ListenerRegistration;
import com.google.firebase.firestore.SetOptions;
import com.google.firebase.firestore.WriteBatch;

import org.webrtc.IceCandidate;
import org.webrtc.PeerConnection;
import org.webrtc.SessionDescription;
import org.webrtc.VideoTrack;

import java.util.Date;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;

/**
 * The one call in progress, for the whole process (so the call screen can close and reopen).
 *
 * <p>Signaling goes through Firestore, which works on the free Spark plan:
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
final class CallManager {

    enum State { OUTGOING, INCOMING, CONNECTING, ACTIVE, RECONNECTING, ENDED }

    interface Listener {
        void onCallChanged();
    }

    static final String CALLS = "calls";
    private static final String TAG = "TalkflowCall";
    static final String CANDIDATES = "candidates";

    // calls/{id}.status
    static final String RINGING = "ringing";
    static final String ACCEPTED = "accepted";
    static final String DECLINED = "declined";
    static final String BUSY = "busy";
    static final String CANCELLED = "cancelled";
    static final String ENDED = "ended";

    // messages/{id}.callStatus of the call entry in the chat
    static final String LOG_ANSWERED = "answered";
    static final String LOG_MISSED = "missed";
    static final String LOG_DECLINED = "declined";
    static final String LOG_BUSY = "busy";

    /** A call entry I didn't place and didn't answer or decline (shown red, "Missed …"). */
    static boolean missedByMe(boolean outgoing, @Nullable String callStatus) {
        String status = callStatus == null ? LOG_MISSED : callStatus;
        return !outgoing && !LOG_ANSWERED.equals(status) && !LOG_DECLINED.equals(status);
    }

    /** The caller gives up after this long without an answer. */
    private static final long RING_TIMEOUT_MS = 45_000;
    /** Ring markers older than this are leftovers (e.g. the caller's app died) and are ignored. */
    private static final long RING_FRESH_MS = 60_000;
    private static final long RECONNECT_TIMEOUT_MS = 15_000;
    /** "Call ended" stays on screen this long. */
    private static final long ENDED_LINGER_MS = 1_500;

    static final class Call {
        final String chatId;
        final String callId;
        final String myUid;
        final String otherUid;
        final boolean outgoing;
        final boolean video;
        final DocumentReference ref;
        String otherName;
        State state;
        /** The callee's phone got the call ("Ringing…" instead of "Calling…"). */
        boolean ringingRemotely;
        long connectedAt;
        boolean remoteCameraOff;
        @StringRes
        int endReason = R.string.call_ended;

        @Nullable
        CallSession session;
        @Nullable
        ListenerRegistration callListener;
        @Nullable
        ListenerRegistration candidateListener;
        @Nullable
        SessionDescription remoteOffer;
        boolean acceptRequested;
        boolean answerApplied;
        long disconnectedAt;

        Call(String chatId, String callId, String myUid, String otherUid, String otherName,
             boolean outgoing, boolean video) {
            this.chatId = chatId;
            this.callId = callId;
            this.myUid = myUid;
            this.otherUid = otherUid;
            this.otherName = otherName;
            this.outgoing = outgoing;
            this.video = video;
            this.state = outgoing ? State.OUTGOING : State.INCOMING;
            this.ref = FirebaseFirestore.getInstance().collection(BaseActivity.CHATS).document(chatId)
                    .collection(CALLS).document(callId);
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
        FirebaseFirestore db = FirebaseFirestore.getInstance();
        DocumentReference chatRef = db.collection(BaseActivity.CHATS).document(chatId);
        String callId = chatRef.collection(CALLS).document().getId();
        Call call = new Call(chatId, callId, me.getUid(), otherUid, otherName, true, video);
        current = call;
        HANDLED.add(callId);

        Map<String, Object> callDoc = new HashMap<>();
        callDoc.put("callerId", me.getUid());
        callDoc.put("calleeId", otherUid);
        callDoc.put("video", video);
        callDoc.put("status", RINGING);
        callDoc.put("createdAt", FieldValue.serverTimestamp());

        Map<String, Object> marker = new HashMap<>();
        marker.put("id", callId);
        marker.put("callerId", me.getUid());
        marker.put("video", video);
        marker.put("startedAt", FieldValue.serverTimestamp());
        Map<String, Object> names = new HashMap<>();
        names.put(me.getUid(), BaseActivity.myName(me));
        if (otherName != null && !otherName.isEmpty()) names.put(otherUid, otherName);
        Map<String, Object> chat = new HashMap<>();
        chat.put("members", BaseActivity.membersFor(me.getUid(), otherUid));
        chat.put("names", names);
        chat.put("call", marker);

        WriteBatch batch = db.batch();
        batch.set(call.ref, callDoc);
        batch.set(chatRef, chat, SetOptions.merge());
        batch.commit().addOnFailureListener(e -> {
            Log.w(TAG, "Could not create the call (are the latest firestore.rules deployed?)", e);
            end(call, ENDED, refused(e) ? R.string.call_refused : R.string.call_failed, false);
        });

        call.session = new CallSession(app, video, new SessionEvents(call));
        call.session.createOffer();
        listenToCall(call);
        listenToCandidates(call);
        startRingback();
        MAIN.postDelayed(() -> {
            if (current == call && call.state == State.OUTGOING) {
                end(call, CANCELLED, R.string.call_no_answer, true);
            }
        }, RING_TIMEOUT_MS);
        notifyChanged();
        return true;
    }

    // ---- Incoming -------------------------------------------------------------------------

    /**
     * Called by {@link MessageNotifier} for every chat in its live snapshots: rings for a new
     * call marker, and stops ringing when the caller gave up (the marker disappeared).
     */
    @SuppressWarnings("unchecked")
    static void onChatSnapshot(Context context, DocumentSnapshot chat, String myUid) {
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
        Call call = new Call(chat.getId(), id, myUid, callerId, name, false, video);
        if (isBusy()) {
            call.ref.update("status", BUSY, "endedAt", FieldValue.serverTimestamp());
            return;
        }
        current = call;
        call.ref.update("ringing", true);
        listenToCall(call);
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

    /** Answers the ringing call. The call screen asks for the microphone/camera first. */
    static void accept() {
        Call call = current;
        if (call == null || call.outgoing || call.state != State.INCOMING) return;
        stopRinging();
        TalkflowMessagingService.cancelIncomingCall(app);
        call.acceptRequested = true;
        call.state = State.CONNECTING;
        call.session = new CallSession(app, call.video, new SessionEvents(call));
        listenToCandidates(call);
        if (call.remoteOffer != null) applyOffer(call);
        notifyChanged();
    }

    /** Declines the ringing call, or hangs up / cancels the current one. */
    static void hangUp() {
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
        FirebaseFirestore.getInstance().collection(BaseActivity.CHATS).document(chatId)
                .collection(CALLS).document(callId)
                .update("status", DECLINED, "endedAt", FieldValue.serverTimestamp());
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
        call.ref.update(FieldPath.of("cameraOff", call.myUid), !on);
        notifyChanged();
    }

    static void switchCamera() {
        Call call = current;
        if (call == null || call.session == null) return;
        call.session.switchCamera(CallManager::notifyChanged);
    }

    // ---- Signaling ------------------------------------------------------------------------

    private static void listenToCall(Call call) {
        call.callListener = call.ref.addSnapshotListener((doc, e) -> {
            if (e != null) Log.w(TAG, "Call listener failed", e);
            if (current != call || call.state == State.ENDED || doc == null || !doc.exists()) return;
            String status = doc.getString("status");
            call.remoteCameraOff = Boolean.TRUE.equals(doc.getBoolean("cameraOff." + call.otherUid));
            if (call.outgoing) {
                call.ringingRemotely = Boolean.TRUE.equals(doc.getBoolean("ringing"));
                String answer = doc.getString("answer");
                if (ACCEPTED.equals(status) && answer != null && !call.answerApplied && call.session != null) {
                    call.answerApplied = true;
                    call.state = State.CONNECTING;
                    stopRingback();
                    call.session.setRemoteDescription(new SessionDescription(SessionDescription.Type.ANSWER, answer));
                } else if (DECLINED.equals(status)) {
                    end(call, DECLINED, R.string.call_declined, false);
                    return;
                } else if (BUSY.equals(status)) {
                    end(call, BUSY, R.string.call_busy, false);
                    return;
                } else if (ENDED.equals(status)) {
                    end(call, ENDED, R.string.call_ended, false);
                    return;
                }
            } else {
                String offer = doc.getString("offer");
                if (offer != null && call.remoteOffer == null) {
                    call.remoteOffer = new SessionDescription(SessionDescription.Type.OFFER, offer);
                    if (call.acceptRequested) applyOffer(call);
                }
                if (CANCELLED.equals(status) || ENDED.equals(status)) {
                    end(call, ENDED, call.connectedAt > 0 ? R.string.call_ended : R.string.call_missed, false);
                    return;
                }
                if (!call.acceptRequested && !RINGING.equals(status)) {
                    // Answered or declined on another device of this account, or a leftover.
                    end(call, ENDED, R.string.call_ended, false);
                    return;
                }
            }
            notifyChanged();
        });
    }

    private static void listenToCandidates(Call call) {
        call.candidateListener = call.ref.collection(CANDIDATES)
                .whereEqualTo("senderId", call.otherUid)
                .addSnapshotListener((snapshot, e) -> {
                    if (e != null) Log.w(TAG, "Candidate listener failed", e);
                    if (snapshot == null || call.session == null || call.state == State.ENDED) return;
                    for (DocumentChange change : snapshot.getDocumentChanges()) {
                        if (change.getType() != DocumentChange.Type.ADDED) continue;
                        DocumentSnapshot d = change.getDocument();
                        String sdp = d.getString("sdp");
                        Long index = d.getLong("sdpMLineIndex");
                        if (sdp == null || index == null) continue;
                        call.session.addRemoteCandidate(new IceCandidate(d.getString("sdpMid"), index.intValue(), sdp));
                    }
                });
    }

    private static void applyOffer(Call call) {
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
                call.ref.update("offer", sdp.description);
            } else {
                call.ref.update("answer", sdp.description, "status", ACCEPTED,
                        "answeredAt", FieldValue.serverTimestamp());
            }
        }

        @Override
        public void onLocalCandidate(IceCandidate candidate) {
            if (call.state == State.ENDED) return;
            Map<String, Object> doc = new HashMap<>();
            doc.put("senderId", call.myUid);
            doc.put("sdp", candidate.sdp);
            doc.put("sdpMid", candidate.sdpMid);
            doc.put("sdpMLineIndex", candidate.sdpMLineIndex);
            doc.put("createdAt", FieldValue.serverTimestamp());
            call.ref.collection(CANDIDATES).add(doc);
        }

        @Override
        public void onIceState(PeerConnection.IceConnectionState state) {
            if (current != call || call.state == State.ENDED) return;
            switch (state) {
                case CONNECTED:
                case COMPLETED:
                    if (call.connectedAt == 0) call.connectedAt = System.currentTimeMillis();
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
                    end(call, ENDED, call.connectedAt > 0 ? R.string.call_connection_lost
                            : R.string.call_unreachable, true);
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
     * Ends the call locally. {@code status} is the call's final status; it is written to
     * Firestore when {@code write} is true (we ended it), not when the other side did.
     */
    private static void end(Call call, String status, @StringRes int reason, boolean write) {
        if (call.state == State.ENDED) return;
        if (write) call.ref.update("status", status, "endedAt", FieldValue.serverTimestamp());
        boolean wasConnected = call.connectedAt > 0;
        call.state = State.ENDED;
        call.endReason = reason;
        stopRinging();
        stopRingback();
        if (call.callListener != null) call.callListener.remove();
        if (call.candidateListener != null) call.candidateListener.remove();
        if (app != null) TalkflowMessagingService.cancelIncomingCall(app);
        notifyChanged(); // the call screen detaches its renderers before the tracks go away
        if (call.session != null) {
            call.session.dispose();
            call.session = null;
        }
        if (app != null) CallService.stop(app);
        if (call.outgoing) {
            FirebaseFirestore.getInstance().collection(BaseActivity.CHATS).document(call.chatId)
                    .update(FieldPath.of("call"), FieldValue.delete());
            writeLog(call, status, wasConnected);
        }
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
        // Only a missed call counts as unread, which makes MessageNotifier notify the callee.
        MessageSender.send(app, chatRef, call.myUid, call.otherUid, fields, preview, null, null, missed);
    }

    private static void notifyChanged() {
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

    private static boolean refused(Exception e) {
        return e instanceof FirebaseFirestoreException && ((FirebaseFirestoreException) e).getCode()
                == FirebaseFirestoreException.Code.PERMISSION_DENIED;
    }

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
