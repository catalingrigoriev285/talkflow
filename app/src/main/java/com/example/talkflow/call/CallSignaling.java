package com.example.talkflow.call;

import com.example.talkflow.nearby.NearbySignaling;

import org.webrtc.IceCandidate;

/**
 * How one call's setup messages travel between the two phones: through Firestore
 * ({@link FirestoreSignaling}, needs internet) or over a Nearby Connections link
 * ({@link NearbySignaling}, works offline). One instance per call.
 *
 * <p>These are the outgoing messages only. Each implementation listens for the other side's
 * messages itself and drives {@link CallManager} with what it receives.
 */
public abstract class CallSignaling {

    /** Caller: tells the other phone to ring. */
    protected abstract void invite(CallManager.Call call, String myName);

    /** Starts receiving the call's state (ringing, offer / answer, final status, camera). */
    protected abstract void listen(CallManager.Call call);

    /** Starts receiving the other side's ICE candidates; the call's session exists by now. */
    protected abstract void listenCandidates(CallManager.Call call);

    /** Callee: my phone is ringing. */
    protected abstract void sendRinging(CallManager.Call call);

    protected abstract void sendOffer(CallManager.Call call, String sdp);

    /** Callee: the SDP answer, which also means the call was accepted. */
    protected abstract void sendAnswer(CallManager.Call call, String sdp);

    protected abstract void sendCandidate(CallManager.Call call, IceCandidate candidate);

    protected abstract void sendCameraOff(CallManager.Call call, boolean off);

    /** The final status when this side ends the call: declined, busy, cancelled or ended. */
    protected abstract void sendStatus(CallManager.Call call, String status);

    /** The call is over: stop listening and clean up. */
    protected abstract void close(CallManager.Call call);
}
