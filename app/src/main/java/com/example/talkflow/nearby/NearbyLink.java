package com.example.talkflow.nearby;

import android.annotation.SuppressLint;
import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.example.talkflow.BuildConfig;
import com.example.talkflow.call.CallManager;

import com.google.android.gms.common.api.ApiException;
import com.google.android.gms.nearby.Nearby;
import com.google.android.gms.nearby.connection.AdvertisingOptions;
import com.google.android.gms.nearby.connection.ConnectionInfo;
import com.google.android.gms.nearby.connection.ConnectionLifecycleCallback;
import com.google.android.gms.nearby.connection.ConnectionResolution;
import com.google.android.gms.nearby.connection.ConnectionsClient;
import com.google.android.gms.nearby.connection.ConnectionsStatusCodes;
import com.google.android.gms.nearby.connection.DiscoveredEndpointInfo;
import com.google.android.gms.nearby.connection.DiscoveryOptions;
import com.google.android.gms.nearby.connection.EndpointDiscoveryCallback;
import com.google.android.gms.nearby.connection.Payload;
import com.google.android.gms.nearby.connection.PayloadCallback;
import com.google.android.gms.nearby.connection.PayloadTransferUpdate;
import com.google.android.gms.nearby.connection.Strategy;

import org.json.JSONException;
import org.json.JSONObject;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Finds other Talkflow phones around this one with Google Nearby Connections (Bluetooth, BLE
 * and Wi-Fi, no internet needed) and carries the signaling of nearby calls.
 *
 * <p>While the Nearby screen is open the phone advertises "uid|name" and discovers others;
 * found people are only shown, not connected to. A connection is made when a call is placed,
 * and it is "held" for as long as that call lives, also after the screen closed.
 * Process-wide, like {@link CallManager}; everything runs on the main thread.
 */
@SuppressLint("MissingPermission") // NearbyActivity asks for the permissions before start()
public final class NearbyLink {

    /** Someone seen on the radar. The uid and name are what their phone says, unverified. */
    public static final class Peer {
        public final String endpointId;
        public final String uid;
        public final String name;

        Peer(String endpointId, String uid, String name) {
            this.endpointId = endpointId;
            this.uid = uid;
            this.name = name;
        }
    }

    interface Listener {
        void onPeerFound(Peer peer);

        void onPeerLost(String endpointId);

        /**
         * Neither advertising nor discovery could start. {@code statusCode} is the Nearby
         * status ({@link ConnectionsStatusCodes}), e.g. a missing permission or a radio error.
         */
        void onError(int statusCode);
    }

    private static final String TAG = "TalkflowNearby";
    private static final String SERVICE_ID = BuildConfig.APPLICATION_ID + ".nearby";
    private static final Strategy STRATEGY = Strategy.P2P_CLUSTER;
    /** The advertised name is limited to about 130 bytes; the uid takes 28 of them. */
    private static final int MAX_NAME_BYTES = 80;
    private static final long CONNECT_TIMEOUT_MS = 15_000;
    /** A phone that connects must start a call within this time. */
    private static final long IDLE_DROP_MS = 10_000;
    /** Lets the last message (e.g. "ended") out before the link closes. */
    private static final long RELEASE_DELAY_MS = 1_500;

    /** Shake to connect: told to every phone on the radar, and the answer of one that shook too. */
    private static final String SHAKE = "shake";
    private static final String SHAKE_OK = "shake_ok";
    private static final int SHAKE_MAX_PEERS = 8;
    /** A link opened for a shake is closed after this, unless a call took it over. */
    private static final long SHAKE_LINK_MS = 12_000;

    interface ShakeListener {
        /** That person shook their phone. */
        void onShake(Peer peer);

        /** That person saw my shake while shaking themselves. */
        void onShakeMatched(Peer peer);
    }

    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    @Nullable
    private static ShakeListener shakeListener;
    private static final Map<String, Peer> PEERS = new HashMap<>();
    /** Who is behind each endpoint that connected (or tried to). */
    private static final Map<String, Peer> KNOWN = new HashMap<>();
    private static final Set<String> CONNECTED = new HashSet<>();
    private static final Set<String> INITIATED = new HashSet<>();
    private static final Set<String> HELD = new HashSet<>();
    /** Connections I asked for: {onConnected, onFailed}. */
    private static final Map<String, Runnable[]> PENDING = new HashMap<>();
    private static final Map<String, List<byte[]>> QUEUE = new HashMap<>();

    @SuppressLint("StaticFieldLeak") // always the application context
    private static Context app;
    @Nullable
    private static ConnectionsClient client;
    @Nullable
    private static Listener listener;
    private static String myUid = "";
    private static String myInfo = "";
    private static boolean scanning;
    /** Why advertising / discovery didn't start (a status code), or 0. */
    private static int advertisingError;
    private static int discoveryError;

    private NearbyLink() {
    }

    // ---- Radar ----------------------------------------------------------------------------

    /** Makes this phone visible and starts looking for others. */
    static void start(Context context, String uid, String name, Listener l) {
        app = context.getApplicationContext();
        if (client == null) client = Nearby.getConnectionsClient(app);
        listener = l;
        if (scanning) {
            for (Peer peer : new ArrayList<>(PEERS.values())) l.onPeerFound(peer);
            return;
        }
        scanning = true;
        advertisingError = 0;
        discoveryError = 0;
        myUid = uid;
        myInfo = uid + "|" + clip(name);
        client.startAdvertising(myInfo, SERVICE_ID, LIFECYCLE,
                        new AdvertisingOptions.Builder().setStrategy(STRATEGY).build())
                .addOnFailureListener(e -> failed(true, e, ConnectionsStatusCodes.STATUS_ALREADY_ADVERTISING));
        client.startDiscovery(SERVICE_ID, DISCOVERY,
                        new DiscoveryOptions.Builder().setStrategy(STRATEGY).build())
                .addOnFailureListener(e -> failed(false, e, ConnectionsStatusCodes.STATUS_ALREADY_DISCOVERING));
    }

    /** Hides this phone again. Links held by a call stay up. */
    static void stop() {
        listener = null;
        if (!scanning || client == null) return;
        scanning = false;
        client.stopAdvertising();
        client.stopDiscovery();
        PEERS.clear();
        for (String endpointId : new ArrayList<>(CONNECTED)) {
            if (!HELD.contains(endpointId)) disconnect(endpointId);
        }
    }

    /** Sign-out: drops everything. */
    public static void shutdown() {
        stop();
        if (client != null) client.stopAllEndpoints();
        CONNECTED.clear();
        INITIATED.clear();
        HELD.clear();
        PENDING.clear();
        QUEUE.clear();
        KNOWN.clear();
    }

    /**
     * One half failing is not fatal: a phone that can only scan still sees others, and one that
     * can only advertise is still seen. The radar reports an error when both halves failed.
     */
    private static void failed(boolean advertising, Exception e, int harmlessCode) {
        int code = e instanceof ApiException ? ((ApiException) e).getStatusCode()
                : ConnectionsStatusCodes.STATUS_ERROR;
        if (code == harmlessCode || !scanning) return;
        Log.w(TAG, "Could not start " + (advertising ? "advertising" : "discovery"), e);
        if (advertising) {
            advertisingError = code;
        } else {
            discoveryError = code;
        }
        if (advertisingError != 0 && discoveryError != 0 && listener != null) listener.onError(code);
    }

    // ---- Shake to connect -----------------------------------------------------------------

    static boolean isScanning() {
        return scanning;
    }

    static void setShakeListener(@Nullable ShakeListener listener) {
        shakeListener = listener;
    }

    /** Tells the phones on the radar that I shook mine. Returns false when there is nobody to tell. */
    static boolean shake() {
        int told = 0;
        for (Peer peer : new ArrayList<>(PEERS.values())) {
            if (told++ >= SHAKE_MAX_PEERS) break;
            sendShake(peer.endpointId, SHAKE, true);
        }
        return told > 0;
    }

    /** Answers a shake that matched mine, so both phones open the chat. */
    static void confirmShake(String endpointId) {
        sendShake(endpointId, SHAKE_OK, true);
    }

    /**
     * Nearby has no message without a link, so this opens one for a few seconds. When both
     * phones shake they also both connect, and one of the two requests can fail: one retry
     * then finds the link the other phone opened.
     */
    private static void sendShake(String endpointId, String type, boolean retry) {
        JSONObject message = new JSONObject();
        try {
            message.put("t", type);
            message.put("id", SHAKE);
        } catch (JSONException e) {
            return;
        }
        if (!CONNECTED.contains(endpointId)) {
            connect(endpointId, () -> { }, () -> {
                if (retry) MAIN.postDelayed(() -> sendShake(endpointId, type, false), 800);
            });
        }
        send(endpointId, message); // queued until the link is up
        MAIN.postDelayed(() -> {
            if (!HELD.contains(endpointId)) disconnect(endpointId);
        }, SHAKE_LINK_MS);
    }

    // ---- Links for calls --------------------------------------------------------------------

    /** Keeps the link to {@code endpointId} (now or once connected) until {@link #release}. */
    public static void hold(String endpointId) {
        HELD.add(endpointId);
    }

    static void release(String endpointId) {
        HELD.remove(endpointId);
        MAIN.postDelayed(() -> {
            if (!HELD.contains(endpointId)) disconnect(endpointId);
        }, RELEASE_DELAY_MS);
    }

    /** Opens a link to a discovered phone. Messages sent meanwhile are queued. */
    static void connect(String endpointId, Runnable onConnected, Runnable onFailed) {
        if (CONNECTED.contains(endpointId)) {
            onConnected.run();
            return;
        }
        if (client == null) {
            onFailed.run();
            return;
        }
        PENDING.put(endpointId, new Runnable[]{onConnected, onFailed});
        client.requestConnection(myInfo, endpointId, LIFECYCLE).addOnFailureListener(e -> {
            int code = e instanceof ApiException ? ((ApiException) e).getStatusCode() : 0;
            if (code == ConnectionsStatusCodes.STATUS_ALREADY_CONNECTED_TO_ENDPOINT) {
                connected(endpointId);
            } else if (!INITIATED.contains(endpointId)) {
                // (If the other phone is connecting to me at this very moment, that one counts.)
                Log.w(TAG, "Could not connect to " + endpointId, e);
                failPending(endpointId);
            }
        });
        MAIN.postDelayed(() -> {
            if (!CONNECTED.contains(endpointId)) failPending(endpointId);
        }, CONNECT_TIMEOUT_MS);
    }

    static void send(String endpointId, JSONObject message) {
        byte[] bytes = message.toString().getBytes(StandardCharsets.UTF_8);
        if (CONNECTED.contains(endpointId) && client != null) {
            client.sendPayload(endpointId, Payload.fromBytes(bytes));
        } else if (PENDING.containsKey(endpointId)) {
            List<byte[]> queue = QUEUE.get(endpointId);
            if (queue == null) QUEUE.put(endpointId, queue = new ArrayList<>());
            queue.add(bytes);
        }
    }

    private static void connected(String endpointId) {
        if (!CONNECTED.add(endpointId) || client == null) return;
        List<byte[]> queue = QUEUE.remove(endpointId);
        if (queue != null) {
            for (byte[] bytes : queue) client.sendPayload(endpointId, Payload.fromBytes(bytes));
        }
        Runnable[] callbacks = PENDING.remove(endpointId);
        if (callbacks != null) {
            callbacks[0].run();
        } else {
            MAIN.postDelayed(() -> {
                if (!HELD.contains(endpointId)) disconnect(endpointId);
            }, IDLE_DROP_MS);
        }
    }

    private static void failPending(String endpointId) {
        QUEUE.remove(endpointId);
        Runnable[] callbacks = PENDING.remove(endpointId);
        if (callbacks != null) callbacks[1].run();
    }

    private static void disconnect(String endpointId) {
        if (CONNECTED.remove(endpointId) && client != null) client.disconnectFromEndpoint(endpointId);
    }

    // ---- Nearby callbacks -------------------------------------------------------------------

    private static final EndpointDiscoveryCallback DISCOVERY = new EndpointDiscoveryCallback() {
        @Override
        public void onEndpointFound(@NonNull String endpointId, @NonNull DiscoveredEndpointInfo info) {
            if (!scanning || !SERVICE_ID.equals(info.getServiceId())) return;
            Peer peer = parse(endpointId, info.getEndpointName());
            if (peer == null || peer.uid.equals(myUid)) return;
            PEERS.put(endpointId, peer);
            if (listener != null) listener.onPeerFound(peer);
        }

        @Override
        public void onEndpointLost(@NonNull String endpointId) {
            if (PEERS.remove(endpointId) != null && listener != null) listener.onPeerLost(endpointId);
        }
    };

    private static final ConnectionLifecycleCallback LIFECYCLE = new ConnectionLifecycleCallback() {
        @Override
        public void onConnectionInitiated(@NonNull String endpointId, @NonNull ConnectionInfo info) {
            if (client == null) return;
            Peer peer = parse(endpointId, info.getEndpointName());
            // Only while the radar is open, or for a link I asked for myself.
            boolean wanted = scanning || PENDING.containsKey(endpointId) || HELD.contains(endpointId);
            if (peer == null || !wanted) {
                client.rejectConnection(endpointId);
                return;
            }
            KNOWN.put(endpointId, peer);
            INITIATED.add(endpointId);
            client.acceptConnection(endpointId, PAYLOADS);
        }

        @Override
        public void onConnectionResult(@NonNull String endpointId, @NonNull ConnectionResolution result) {
            INITIATED.remove(endpointId);
            if (result.getStatus().isSuccess()) {
                connected(endpointId);
            } else {
                failPending(endpointId);
            }
        }

        @Override
        public void onDisconnected(@NonNull String endpointId) {
            CONNECTED.remove(endpointId);
            KNOWN.remove(endpointId);
            failPending(endpointId);
            CallManager.onNearbyLinkLost(endpointId);
        }
    };

    private static final PayloadCallback PAYLOADS = new PayloadCallback() {
        @Override
        public void onPayloadReceived(@NonNull String endpointId, @NonNull Payload payload) {
            byte[] bytes = payload.getType() == Payload.Type.BYTES ? payload.asBytes() : null;
            if (bytes == null) return;
            try {
                JSONObject message = new JSONObject(new String(bytes, StandardCharsets.UTF_8));
                String type = message.optString("t", "");
                String callId = message.optString("id", "");
                if (type.isEmpty() || callId.isEmpty()) return;
                if (SHAKE.equals(type) || SHAKE_OK.equals(type)) {
                    Peer peer = KNOWN.get(endpointId);
                    ShakeListener shakes = shakeListener;
                    if (peer == null || shakes == null) return; // the radar isn't open
                    if (SHAKE.equals(type)) shakes.onShake(peer);
                    else shakes.onShakeMatched(peer);
                } else if (NearbySignaling.INVITE.equals(type)) {
                    Peer peer = KNOWN.get(endpointId);
                    if (peer == null) return;
                    CallManager.onNearbyInvite(app, endpointId, peer.uid, peer.name, callId,
                            message.optBoolean("video"));
                } else {
                    CallManager.onNearbyMessage(endpointId, callId, type, message);
                }
            } catch (JSONException e) {
                Log.w(TAG, "Unreadable message from " + endpointId);
            }
        }

        @Override
        public void onPayloadTransferUpdate(@NonNull String endpointId, @NonNull PayloadTransferUpdate update) {
        }
    };

    // ---- "uid|name" -------------------------------------------------------------------------

    @Nullable
    private static Peer parse(String endpointId, @Nullable String info) {
        int bar = info == null ? -1 : info.indexOf('|');
        if (bar <= 0) return null;
        String uid = info.substring(0, bar);
        if (uid.length() > 128 || !uid.matches("[A-Za-z0-9]+")) return null;
        return new Peer(endpointId, uid, clip(info.substring(bar + 1)));
    }

    /** The name without line breaks, cut to fit the advertisement. */
    private static String clip(@Nullable String name) {
        String text = name == null ? "" : name.replaceAll("\\s+", " ").trim();
        while (text.getBytes(StandardCharsets.UTF_8).length > MAX_NAME_BYTES) {
            text = text.substring(0, text.offsetByCodePoints(text.length(), -1));
        }
        return text;
    }
}
