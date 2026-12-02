package com.example.talkflow.call;

import android.util.Log;

import androidx.annotation.Nullable;

import com.example.talkflow.BaseActivity;
import com.example.talkflow.R;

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
import org.webrtc.SessionDescription;

import java.util.HashMap;
import java.util.Map;

/**
 * Call signaling through Firestore (the normal, internet call). The caller writes
 * {@code chats/{chatId}/calls/{callId}} and the ring marker {@code chats/{chatId}.call};
 * ICE candidates go to the call's {@code candidates} subcollection. See {@link CallManager}.
 */
final class FirestoreSignaling extends CallSignaling {

    private final DocumentReference chatRef;
    private final DocumentReference ref;
    @Nullable
    private ListenerRegistration callListener;
    @Nullable
    private ListenerRegistration candidateListener;

    FirestoreSignaling(String chatId, String callId) {
        chatRef = FirebaseFirestore.getInstance().collection(BaseActivity.CHATS).document(chatId);
        ref = chatRef.collection(CallManager.CALLS).document(callId);
    }

    static String newCallId(String chatId) {
        return callRef(chatId, null).getId();
    }

    /** Answers a call "busy" without ringing. */
    static void busy(String chatId, String callId) {
        callRef(chatId, callId).update("status", CallManager.BUSY, "endedAt", FieldValue.serverTimestamp());
    }

    /** Declines a call this process no longer knows about (from its notification). */
    static void decline(String chatId, String callId) {
        callRef(chatId, callId).update("status", CallManager.DECLINED, "endedAt", FieldValue.serverTimestamp());
    }

    private static DocumentReference callRef(String chatId, @Nullable String callId) {
        com.google.firebase.firestore.CollectionReference calls = FirebaseFirestore.getInstance()
                .collection(BaseActivity.CHATS).document(chatId).collection(CallManager.CALLS);
        return callId == null ? calls.document() : calls.document(callId);
    }

    @Override
    protected void invite(CallManager.Call call, String myName) {
        Map<String, Object> callDoc = new HashMap<>();
        callDoc.put("callerId", call.myUid);
        callDoc.put("calleeId", call.otherUid);
        callDoc.put("video", call.video);
        callDoc.put("status", CallManager.RINGING);
        callDoc.put("createdAt", FieldValue.serverTimestamp());

        Map<String, Object> marker = new HashMap<>();
        marker.put("id", call.callId);
        marker.put("callerId", call.myUid);
        marker.put("video", call.video);
        marker.put("startedAt", FieldValue.serverTimestamp());
        Map<String, Object> names = new HashMap<>();
        names.put(call.myUid, myName);
        if (call.otherName != null && !call.otherName.isEmpty()) names.put(call.otherUid, call.otherName);
        Map<String, Object> chat = new HashMap<>();
        chat.put("members", BaseActivity.membersFor(call.myUid, call.otherUid));
        chat.put("names", names);
        chat.put("call", marker);

        WriteBatch batch = FirebaseFirestore.getInstance().batch();
        batch.set(ref, callDoc);
        batch.set(chatRef, chat, SetOptions.merge());
        batch.commit().addOnFailureListener(e -> {
            Log.w(CallManager.TAG, "Could not create the call (are the latest firestore.rules deployed?)", e);
            CallManager.end(call, CallManager.ENDED,
                    refused(e) ? R.string.call_refused : R.string.call_failed, false);
        });
    }

    @Override
    protected void listen(CallManager.Call call) {
        callListener = ref.addSnapshotListener((doc, e) -> {
            if (e != null) Log.w(CallManager.TAG, "Call listener failed", e);
            if (CallManager.current() != call || call.state == CallManager.State.ENDED
                    || doc == null || !doc.exists()) {
                return;
            }
            String status = doc.getString("status");
            call.remoteCameraOff = Boolean.TRUE.equals(doc.getBoolean("cameraOff." + call.otherUid));
            if (call.outgoing) {
                call.ringingRemotely = Boolean.TRUE.equals(doc.getBoolean("ringing"));
                String answer = doc.getString("answer");
                if (CallManager.ACCEPTED.equals(status) && answer != null && !call.answerApplied
                        && call.session != null) {
                    CallManager.applyAnswer(call, answer);
                } else if (CallManager.DECLINED.equals(status)) {
                    CallManager.end(call, CallManager.DECLINED, R.string.call_declined, false);
                    return;
                } else if (CallManager.BUSY.equals(status)) {
                    CallManager.end(call, CallManager.BUSY, R.string.call_busy, false);
                    return;
                } else if (CallManager.ENDED.equals(status)) {
                    CallManager.end(call, CallManager.ENDED, R.string.call_ended, false);
                    return;
                }
            } else {
                String offer = doc.getString("offer");
                if (offer != null && call.remoteOffer == null) {
                    call.remoteOffer = new SessionDescription(SessionDescription.Type.OFFER, offer);
                    if (call.acceptRequested) CallManager.applyOffer(call);
                }
                if (CallManager.CANCELLED.equals(status) || CallManager.ENDED.equals(status)) {
                    CallManager.end(call, CallManager.ENDED,
                            call.connectedAt > 0 ? R.string.call_ended : R.string.call_missed, false);
                    return;
                }
                if (!call.acceptRequested && !CallManager.RINGING.equals(status)) {
                    // Answered or declined on another device of this account, or a leftover.
                    CallManager.end(call, CallManager.ENDED, R.string.call_ended, false);
                    return;
                }
            }
            CallManager.notifyChanged();
        });
    }

    @Override
    protected void listenCandidates(CallManager.Call call) {
        candidateListener = ref.collection(CallManager.CANDIDATES)
                .whereEqualTo("senderId", call.otherUid)
                .addSnapshotListener((snapshot, e) -> {
                    if (e != null) Log.w(CallManager.TAG, "Candidate listener failed", e);
                    if (snapshot == null || call.session == null || call.state == CallManager.State.ENDED) {
                        return;
                    }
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

    @Override
    protected void sendRinging(CallManager.Call call) {
        ref.update("ringing", true);
    }

    @Override
    protected void sendOffer(CallManager.Call call, String sdp) {
        ref.update("offer", sdp);
    }

    @Override
    protected void sendAnswer(CallManager.Call call, String sdp) {
        ref.update("answer", sdp, "status", CallManager.ACCEPTED, "answeredAt", FieldValue.serverTimestamp());
    }

    @Override
    protected void sendCandidate(CallManager.Call call, IceCandidate candidate) {
        Map<String, Object> doc = new HashMap<>();
        doc.put("senderId", call.myUid);
        doc.put("sdp", candidate.sdp);
        doc.put("sdpMid", candidate.sdpMid);
        doc.put("sdpMLineIndex", candidate.sdpMLineIndex);
        doc.put("createdAt", FieldValue.serverTimestamp());
        ref.collection(CallManager.CANDIDATES).add(doc);
    }

    @Override
    protected void sendCameraOff(CallManager.Call call, boolean off) {
        ref.update(FieldPath.of("cameraOff", call.myUid), off);
    }

    @Override
    protected void sendStatus(CallManager.Call call, String status) {
        ref.update("status", status, "endedAt", FieldValue.serverTimestamp());
    }

    @Override
    protected void close(CallManager.Call call) {
        if (callListener != null) callListener.remove();
        if (candidateListener != null) candidateListener.remove();
        // The caller owns the ring marker.
        if (call.outgoing) chatRef.update(FieldPath.of("call"), FieldValue.delete());
    }

    private static boolean refused(Exception e) {
        return e instanceof FirebaseFirestoreException && ((FirebaseFirestoreException) e).getCode()
                == FirebaseFirestoreException.Code.PERMISSION_DENIED;
    }
}
