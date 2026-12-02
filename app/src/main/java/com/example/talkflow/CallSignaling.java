package com.example.talkflow;

import org.webrtc.IceCandidate;

/**
 * How one call's setup messages travel between the two phones: through Firestore
 * ({@link FirestoreSignaling}, needs internet) or over a Nearby Connections link
 * ({@link NearbySignaling}, works offline). One instance per call.
 *
 * <p>These are the outgoing messages only. Each implementation listens for the other side's
 * messages itself and drives {@link CallManager} with what it receives.
 */
abstract class CallSignaling {

    /** Caller: tells the other phone to ring. */
    abstract void invite(CallManager.Call call, String myName);

    /** Starts receiving the call's state (ringing, offer / answer, final status, camera). */
    abstract void listen(CallManager.Call call);

    /** Starts receiving the other side's ICE candidates; the call's session exists by now. */
    abstract void listenCandidates(CallManager.Call call);

    /** Callee: my phone is ringing. */
    abstract void sendRinging(CallManager.Call call);

    abstract void sendOffer(CallManager.Call call, String sdp);

    /** Callee: the SDP answer, which also means the call was accepted. */
    abstract void sendAnswer(CallManager.Call call, String sdp);

    abstract void sendCandidate(CallManager.Call call, IceCandidate candidate);

    abstract void sendCameraOff(CallManager.Call call, boolean off);

    /** The final status when this side ends the call: declined, busy, cancelled or ended. */
    abstract void sendStatus(CallManager.Call call, String status);

    /** The call is over: stop listening and clean up. */
    abstract void close(CallManager.Call call);
}
