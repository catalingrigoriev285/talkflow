package com.example.talkflow.nearby;

import android.util.Log;

import com.example.talkflow.R;
import com.example.talkflow.call.CallManager;
import com.example.talkflow.call.CallSignaling;

import org.json.JSONException;
import org.json.JSONObject;
import org.webrtc.IceCandidate;
import org.webrtc.SessionDescription;

import java.util.ArrayList;
import java.util.List;

/**
 * Call signaling over a Nearby Connections link ({@link NearbyLink}), so a call can be set up
 * with no internet. The messages are small JSON objects {@code {t: type, id: callId, …}}:
 * invite, ringing, offer, answer, candidate, status and camera.
 */
public final class NearbySignaling extends CallSignaling {

    static final String INVITE = "invite";
    private static final String RINGING = "ringing";
    private static final String OFFER = "offer";
    private static final String ANSWER = "answer";
    private static final String CANDIDATE = "candidate";
    private static final String STATUS = "status";
    private static final String CAMERA = "camera";

    public final String endpointId;
    /** Candidates that arrived before the callee accepted (there is no session until then). */
    private final List<IceCandidate> early = new ArrayList<>();
    private boolean candidatesWanted;

    public NearbySignaling(String endpointId) {
        this.endpointId = endpointId;
        NearbyLink.hold(endpointId); // the link must outlive the Nearby screen
    }

    /** Answers an invite "busy" without ringing. */
    public static void busy(String endpointId, String callId) {
        try {
            NearbyLink.send(endpointId, new JSONObject().put("t", STATUS).put("id", callId)
                    .put("status", CallManager.BUSY));
        } catch (JSONException ignored) {
            // constant keys
        }
    }

    @Override
    protected void invite(CallManager.Call call, String myName) {
        NearbyLink.connect(endpointId, () -> {
        }, () -> CallManager.end(call, CallManager.ENDED, R.string.call_nearby_lost, false));
        // Queued by NearbyLink until the link is up.
        send(call, INVITE, "video", call.video);
    }

    @Override
    protected void listen(CallManager.Call call) {
        // Messages arrive through CallManager.onNearbyMessage → onMessage.
    }

    @Override
    protected void listenCandidates(CallManager.Call call) {
        candidatesWanted = true;
        if (call.session != null) {
            for (IceCandidate candidate : early) call.session.addRemoteCandidate(candidate);
        }
        early.clear();
    }

    @Override
    protected void sendRinging(CallManager.Call call) {
        send(call, RINGING, null, null);
    }

    @Override
    protected void sendOffer(CallManager.Call call, String sdp) {
        send(call, OFFER, "sdp", sdp);
    }

    @Override
    protected void sendAnswer(CallManager.Call call, String sdp) {
        send(call, ANSWER, "sdp", sdp);
    }

    @Override
    protected void sendCandidate(CallManager.Call call, IceCandidate candidate) {
        try {
            NearbyLink.send(endpointId, new JSONObject().put("t", CANDIDATE).put("id", call.callId)
                    .put("sdp", candidate.sdp)
                    .put("mid", candidate.sdpMid)
                    .put("index", candidate.sdpMLineIndex));
        } catch (JSONException e) {
            Log.w(CallManager.TAG, "Could not send a candidate", e);
        }
    }

    @Override
    protected void sendCameraOff(CallManager.Call call, boolean off) {
        send(call, CAMERA, "off", off);
    }

    @Override
    protected void sendStatus(CallManager.Call call, String status) {
        send(call, STATUS, "status", status);
    }

    @Override
    protected void close(CallManager.Call call) {
        early.clear();
        NearbyLink.release(endpointId);
    }

    private void send(CallManager.Call call, String type, String key, Object value) {
        try {
            JSONObject message = new JSONObject().put("t", type).put("id", call.callId);
            if (key != null) message.put(key, value);
            NearbyLink.send(endpointId, message);
        } catch (JSONException e) {
            Log.w(CallManager.TAG, "Could not send " + type, e);
        }
    }

    /** A message from the other phone for this call (main thread). */
    public void onMessage(CallManager.Call call, String type, JSONObject message) {
        switch (type) {
            case RINGING:
                call.ringingRemotely = true;
                break;
            case OFFER: {
                String sdp = message.optString("sdp", "");
                if (call.outgoing || sdp.isEmpty() || call.remoteOffer != null) return;
                call.remoteOffer = new SessionDescription(SessionDescription.Type.OFFER, sdp);
                if (call.acceptRequested) CallManager.applyOffer(call);
                break;
            }
            case ANSWER: {
                String sdp = message.optString("sdp", "");
                if (!call.outgoing || sdp.isEmpty() || call.answerApplied || call.session == null) return;
                CallManager.applyAnswer(call, sdp);
                break;
            }
            case CANDIDATE: {
                String sdp = message.optString("sdp", "");
                if (sdp.isEmpty() || !message.has("index")) return;
                IceCandidate candidate = new IceCandidate(message.optString("mid", null),
                        message.optInt("index"), sdp);
                if (candidatesWanted && call.session != null) {
                    call.session.addRemoteCandidate(candidate);
                } else if (early.size() < 100) {
                    early.add(candidate);
                }
                return;
            }
            case CAMERA:
                call.remoteCameraOff = message.optBoolean("off");
                break;
            case STATUS: {
                String status = message.optString("status", "");
                if (call.outgoing && CallManager.DECLINED.equals(status)) {
                    CallManager.end(call, CallManager.DECLINED, R.string.call_declined, false);
                } else if (call.outgoing && CallManager.BUSY.equals(status)) {
                    CallManager.end(call, CallManager.BUSY, R.string.call_busy, false);
                } else if (CallManager.ENDED.equals(status) || CallManager.CANCELLED.equals(status)) {
                    CallManager.end(call, CallManager.ENDED, call.outgoing || call.connectedAt > 0
                            ? R.string.call_ended : R.string.call_missed, false);
                }
                return;
            }
            default:
                return;
        }
        CallManager.notifyChanged();
    }
}
