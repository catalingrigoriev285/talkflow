package com.example.talkflow.nearby;

import android.widget.Toast;
import android.view.HapticFeedbackConstants;
import android.os.SystemClock;
import android.os.Looper;
import android.os.Handler;
import android.Manifest;
import android.animation.ObjectAnimator;
import android.animation.ValueAnimator;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothManager;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageManager;
import android.location.LocationManager;
import android.net.Uri;
import android.net.wifi.WifiManager;
import android.os.Build;
import android.os.Bundle;
import android.provider.Settings;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.animation.AccelerateDecelerateInterpolator;
import android.view.animation.OvershootInterpolator;
import android.widget.FrameLayout;
import android.widget.TextView;

import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.annotation.Nullable;
import androidx.core.content.ContextCompat;
import androidx.core.location.LocationManagerCompat;

import com.example.talkflow.BaseActivity;
import com.example.talkflow.R;
import com.example.talkflow.achievements.AchievementCatalog;
import com.example.talkflow.achievements.Achievements;
import com.example.talkflow.call.CallActivity;
import com.example.talkflow.call.CallManager;
import com.example.talkflow.media.AvatarLoader;

import com.google.android.gms.nearby.connection.ConnectionsStatusCodes;
import com.google.android.material.appbar.MaterialToolbar;
import com.google.android.material.bottomsheet.BottomSheetDialog;
import com.google.android.material.button.MaterialButton;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.google.firebase.auth.FirebaseUser;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * The Nearby radar: finds other Talkflow users around this phone over Bluetooth / Wi-Fi
 * ({@link NearbyLink}) and shows them floating on a radar. Tapping a person opens the chat or
 * starts a voice / video call that needs no internet (see {@link NearbySignaling}).
 *
 * <p>This phone is visible to others only while this screen is on screen.
 */
public class NearbyActivity extends BaseActivity implements NearbyLink.Listener, NearbyLink.ShakeListener {

    /** Android 17 asks for permission before an app may talk to devices on the local network. */
    public static final int LOCAL_NETWORK_SDK = 37;
    public static final String ACCESS_LOCAL_NETWORK = "android.permission.ACCESS_LOCAL_NETWORK";

    /** Where people may sit, as fractions of the radar's radius (outer ring first). */
    private static final float[] ORBITS = {0.76f, 0.44f};

    private static final class Spot {
        NearbyLink.Peer peer;
        final View view;
        final ObjectAnimator floating;
        float angle;
        float orbit;

        Spot(NearbyLink.Peer peer, View view, ObjectAnimator floating) {
            this.peer = peer;
            this.view = view;
            this.floating = floating;
        }
    }

    private final Map<String, Spot> spots = new HashMap<>(); // by uid
    private final Map<String, String> uidByEndpoint = new HashMap<>();

    private FirebaseUser user;
    private RadarView radar;
    private FrameLayout peersLayer;
    private TextView statusView;
    private TextView hintView;
    private MaterialButton actionButton;
    private boolean askedThisVisit;
    private boolean failed;
    private int failedCode;
    private boolean bluetoothWasOn;
    private boolean wifiWasOn;

    /** Two shakes count as "together" when they are at most this far apart. */
    private static final long SHAKE_WINDOW_MS = 6_000;
    /** The other phone's answer may take longer: it has to connect first. */
    private static final long SHAKE_ANSWER_MS = 15_000;
    private final ShakeDetector shakeDetector = new ShakeDetector();
    private final Handler shakeHandler = new Handler(Looper.getMainLooper());
    /** Who shook lately, by uid: {peer, when}. */
    private final Map<String, Object[]> peerShakes = new HashMap<>();
    /** When I last shook (elapsedRealtime), 0 once it led to a chat. */
    private long myShakeAt;
    private final Runnable shakeUnanswered = () -> {
        if (myShakeAt == 0) return;
        Toast.makeText(this, R.string.nearby_shake_none, Toast.LENGTH_SHORT).show();
        if (NearbyLink.isScanning()) showSearching();
    };

    /** Bluetooth or Wi-Fi was switched on or off: search again with what is available now. */
    private final BroadcastReceiver radioReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            boolean bluetooth = bluetoothOn();
            boolean wifi = wifiOn();
            if (bluetooth == bluetoothWasOn && wifi == wifiWasOn) return; // still turning on / off
            bluetoothWasOn = bluetooth;
            wifiWasOn = wifi;
            failed = false;
            NearbyLink.stop();
            clearPeers();
            refresh();
        }
    };

    private final ActivityResultLauncher<String[]> permissionLauncher =
            registerForActivityResult(new ActivityResultContracts.RequestMultiplePermissions(), result -> refresh());

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        user = requireUser();
        if (user == null) return;
        setContentView(R.layout.activity_nearby);
        setupEdgeToEdge(findViewById(R.id.app_bar), findViewById(R.id.bottom), true);
        MaterialToolbar toolbar = findViewById(R.id.toolbar);
        toolbar.setNavigationOnClickListener(v -> finish());

        radar = findViewById(R.id.radar);
        peersLayer = findViewById(R.id.peers);
        statusView = findViewById(R.id.status);
        hintView = findViewById(R.id.hint);
        actionButton = findViewById(R.id.action);
        AvatarLoader.bind(findViewById(R.id.me_avatar), user.getUid(), myName(user));
        peersLayer.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> {
            if (r - l != or - ol || b - t != ob - ot) {
                for (Spot spot : spots.values()) place(spot);
            }
        });
    }

    @Override
    protected void onStart() {
        super.onStart();
        if (user == null) return;
        failed = false;
        bluetoothWasOn = bluetoothOn();
        wifiWasOn = wifiOn();
        IntentFilter radios = new IntentFilter(BluetoothAdapter.ACTION_STATE_CHANGED);
        radios.addAction(WifiManager.WIFI_STATE_CHANGED_ACTION);
        ContextCompat.registerReceiver(this, radioReceiver, radios, ContextCompat.RECEIVER_NOT_EXPORTED);
        refresh();
        NearbyLink.setShakeListener(this);
        shakeDetector.start(this, this::onMyShake);
        if (CallManager.consumeNearbyNetworkHint()) {
            new MaterialAlertDialogBuilder(this)
                    .setTitle(R.string.nearby_no_network_title)
                    .setMessage(R.string.nearby_no_network_message)
                    .setPositiveButton(android.R.string.ok, null)
                    .show();
        }
    }

    @Override
    protected void onStop() {
        if (user != null) unregisterReceiver(radioReceiver);
        shakeDetector.stop();
        shakeHandler.removeCallbacksAndMessages(null);
        NearbyLink.setShakeListener(null);
        peerShakes.clear();
        myShakeAt = 0;
        NearbyLink.stop();
        clearPeers();
        if (radar != null) radar.setScanning(false);
        super.onStop();
    }

    // ---- Permissions and state ------------------------------------------------------------

    /** What Nearby Connections needs on this Android version. */
    private static String[] permissions() {
        List<String> list = new ArrayList<>();
        if (Build.VERSION.SDK_INT >= 31) {
            list.add(Manifest.permission.BLUETOOTH_SCAN);
            list.add(Manifest.permission.BLUETOOTH_ADVERTISE);
            list.add(Manifest.permission.BLUETOOTH_CONNECT);
        }
        if (Build.VERSION.SDK_INT >= 33) list.add(Manifest.permission.NEARBY_WIFI_DEVICES);
        if (Build.VERSION.SDK_INT >= LOCAL_NETWORK_SDK) list.add(ACCESS_LOCAL_NETWORK);
        if (Build.VERSION.SDK_INT <= 32) {
            if (Build.VERSION.SDK_INT >= 29) list.add(Manifest.permission.ACCESS_FINE_LOCATION);
            list.add(Manifest.permission.ACCESS_COARSE_LOCATION);
        }
        return list.toArray(new String[0]);
    }

    private List<String> missingPermissions() {
        List<String> missing = new ArrayList<>();
        for (String permission : permissions()) {
            if (ContextCompat.checkSelfPermission(this, permission) != PackageManager.PERMISSION_GRANTED) {
                missing.add(permission);
            }
        }
        // The local-network permission only matters for calls; searching works without it.
        if (missing.size() == 1 && ACCESS_LOCAL_NETWORK.equals(missing.get(0)) && askedThisVisit) missing.clear();
        return missing;
    }

    /** Starts searching if everything needed is there, otherwise says what is missing. */
    private void refresh() {
        List<String> missing = missingPermissions();
        if (!missing.isEmpty()) {
            NearbyLink.stop();
            clearPeers();
            radar.setScanning(false);
            if (!askedThisVisit) {
                askedThisVisit = true;
                permissionLauncher.launch(missing.toArray(new String[0]));
                return;
            }
            // Asked and refused: Android may not show the dialog again, so offer the settings too.
            boolean canAsk = false;
            for (String permission : missing) canAsk |= shouldShowRequestPermissionRationale(permission);
            boolean ask = canAsk;
            show(R.string.nearby_permission_title, getString(R.string.nearby_permission_hint),
                    ask ? R.string.nearby_allow : R.string.nearby_open_settings, v -> {
                        if (ask) {
                            permissionLauncher.launch(missing.toArray(new String[0]));
                        } else {
                            startActivity(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                                    Uri.fromParts("package", getPackageName(), null)));
                        }
                    });
            return;
        }
        if (!bluetoothOn() && !wifiOn()) {
            // Nothing to search with. The receiver starts the search when one is switched on.
            NearbyLink.stop();
            clearPeers();
            radar.setScanning(false);
            show(R.string.nearby_radios_off, getString(R.string.nearby_radios_off_hint), 0, null);
            return;
        }
        if (failed) {
            radar.setScanning(false);
            String reason = ConnectionsStatusCodes.getStatusCodeString(failedCode);
            show(R.string.nearby_error, getString(R.string.nearby_error_hint, reason), R.string.nearby_retry, v -> {
                failed = false;
                NearbyLink.stop();
                refresh();
            });
            return;
        }
        // Don't advertise an email address to strangers: without a profile name, use the app's.
        String name = TextUtils.isEmpty(user.getDisplayName()) ? getString(R.string.app_name) : user.getDisplayName();
        NearbyLink.start(this, user.getUid(), name, this);
        radar.setScanning(true);
        showSearching();
    }

    private void showSearching() {
        String hint = getString(R.string.nearby_hint);
        if (Build.VERSION.SDK_INT <= 30 && !locationOn()) {
            hint = getString(R.string.nearby_location_off);
        } else if (!wifiOn()) {
            hint = getString(R.string.nearby_bluetooth_only);
        } else if (!bluetoothOn()) {
            hint = getString(R.string.nearby_wifi_only);
        } else if (!spots.isEmpty()) {
            hint = getString(R.string.nearby_shake_hint);
        }
        show(spots.isEmpty() ? R.string.nearby_searching : R.string.nearby_found, hint, 0, null);
    }

    private void show(int status, String hint, int action, @Nullable View.OnClickListener onAction) {
        statusView.setText(status);
        hintView.setText(hint);
        actionButton.setVisibility(action == 0 ? View.GONE : View.VISIBLE);
        if (action != 0) actionButton.setText(action);
        actionButton.setOnClickListener(onAction);
    }

    private boolean bluetoothOn() {
        try {
            BluetoothManager manager = getSystemService(BluetoothManager.class);
            BluetoothAdapter adapter = manager == null ? null : manager.getAdapter();
            return adapter != null && adapter.isEnabled();
        } catch (SecurityException e) {
            return true; // can't tell; don't nag
        }
    }

    private boolean wifiOn() {
        WifiManager manager = getApplicationContext().getSystemService(WifiManager.class);
        return manager != null && manager.isWifiEnabled();
    }

    private boolean locationOn() {
        LocationManager manager = getSystemService(LocationManager.class);
        return manager == null || LocationManagerCompat.isLocationEnabled(manager);
    }

    // ---- People on the radar --------------------------------------------------------------

    @Override
    public void onPeerFound(NearbyLink.Peer peer) {
        uidByEndpoint.put(peer.endpointId, peer.uid);
        Spot known = spots.get(peer.uid);
        if (known != null) {
            // The same person under a new endpoint (their phone restarted advertising).
            uidByEndpoint.remove(known.peer.endpointId);
            uidByEndpoint.put(peer.endpointId, peer.uid);
            known.peer = peer;
            ((TextView) known.view.findViewById(R.id.name)).setText(displayName(peer));
            return;
        }
        View view = getLayoutInflater().inflate(R.layout.item_nearby_peer, peersLayer, false);
        ((TextView) view.findViewById(R.id.name)).setText(displayName(peer));
        AvatarLoader.bind(view.findViewById(R.id.avatar), peer.uid, displayName(peer));
        view.setContentDescription(displayName(peer));

        // A slow bob up and down, each person at their own pace.
        int seed = peer.uid.hashCode();
        ObjectAnimator floating = ObjectAnimator.ofFloat(view, View.TRANSLATION_Y, -dp(this, 5), dp(this, 5));
        floating.setDuration(2_200 + Math.abs(seed % 1_400));
        floating.setRepeatCount(ValueAnimator.INFINITE);
        floating.setRepeatMode(ValueAnimator.REVERSE);
        floating.setInterpolator(new AccelerateDecelerateInterpolator());

        Spot spot = new Spot(peer, view, floating);
        chooseSpot(spot, seed);
        spots.put(peer.uid, spot);
        view.setOnClickListener(v -> showActions(spot.peer));
        peersLayer.addView(view, new FrameLayout.LayoutParams(FrameLayout.LayoutParams.WRAP_CONTENT,
                FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.TOP | Gravity.START));
        place(spot);
        view.setScaleX(0f);
        view.setScaleY(0f);
        view.setAlpha(0f);
        view.animate().scaleX(1f).scaleY(1f).alpha(1f).setDuration(350)
                .setInterpolator(new OvershootInterpolator()).start();
        floating.start();
        showSearching();
    }

    @Override
    public void onPeerLost(String endpointId) {
        String uid = uidByEndpoint.remove(endpointId);
        Spot spot = uid == null ? null : spots.get(uid);
        if (spot == null || !spot.peer.endpointId.equals(endpointId)) return;
        spots.remove(uid);
        spot.floating.cancel();
        View view = spot.view;
        view.setOnClickListener(null);
        view.animate().scaleX(0f).scaleY(0f).alpha(0f).setDuration(200)
                .withEndAction(() -> peersLayer.removeView(view)).start();
        showSearching();
    }

    @Override
    public void onError(int statusCode) {
        failed = true;
        failedCode = statusCode;
        refresh();
    }

    private void clearPeers() {
        for (Spot spot : spots.values()) spot.floating.cancel();
        spots.clear();
        uidByEndpoint.clear();
        if (peersLayer != null) peersLayer.removeAllViews();
    }

    private String displayName(NearbyLink.Peer peer) {
        return peer.name.isEmpty() ? getString(R.string.unknown_user) : peer.name;
    }

    /**
     * Picks a free place on one of the orbits. It starts from an angle derived from the uid, so
     * a person tends to reappear in the same place, and steps round until nobody is too close.
     */
    private void chooseSpot(Spot spot, int seed) {
        float start = Math.abs(seed % 360);
        int firstOrbit = Math.abs(seed / 360) % ORBITS.length;
        for (int step = 0; step < 24; step++) {
            spot.angle = (start + step * 47f) % 360f;
            spot.orbit = ORBITS[(firstOrbit + step) % ORBITS.length];
            if (isFree(spot)) return;
        }
    }

    private boolean isFree(Spot candidate) {
        for (Spot other : spots.values()) {
            double dx = candidate.orbit * Math.cos(Math.toRadians(candidate.angle))
                    - other.orbit * Math.cos(Math.toRadians(other.angle));
            double dy = candidate.orbit * Math.sin(Math.toRadians(candidate.angle))
                    - other.orbit * Math.sin(Math.toRadians(other.angle));
            if (Math.hypot(dx, dy) < 0.5) return false; // closer than half the radar's radius
        }
        return true;
    }

    /** Puts the person's view on its orbit, centred on the avatar. */
    private void place(Spot spot) {
        float radius = radar.radius();
        if (radius <= 0) return;
        FrameLayout.LayoutParams params = (FrameLayout.LayoutParams) spot.view.getLayoutParams();
        double angle = Math.toRadians(spot.angle);
        float x = peersLayer.getWidth() / 2f + (float) (radius * spot.orbit * Math.cos(angle));
        float y = peersLayer.getHeight() / 2f + (float) (radius * spot.orbit * Math.sin(angle));
        // The view is 84dp wide with the 56dp avatar at the top (4dp padding).
        params.leftMargin = Math.round(x - dp(this, 42));
        params.topMargin = Math.round(y - dp(this, 32));
        spot.view.setLayoutParams(params);
    }

    // ---- Shake to connect -----------------------------------------------------------------

    /** I shook my phone: tell the phones on the radar, or answer one that just shook. */
    private void onMyShake() {
        if (!NearbyLink.isScanning()) return;
        long now = SystemClock.elapsedRealtime();
        myShakeAt = now;
        radar.burst();
        radar.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
        for (Object[] shake : peerShakes.values()) {
            if (now - (long) shake[1] <= SHAKE_WINDOW_MS) {
                shakeMatched((NearbyLink.Peer) shake[0], true);
                return;
            }
        }
        shakeHandler.removeCallbacks(shakeUnanswered);
        if (!NearbyLink.shake()) {
            shakeUnanswered.run();
            return;
        }
        statusView.setText(R.string.nearby_shake_waiting);
        shakeHandler.postDelayed(shakeUnanswered, SHAKE_WINDOW_MS);
    }

    @Override
    public void onShake(NearbyLink.Peer peer) {
        long now = SystemClock.elapsedRealtime();
        peerShakes.put(peer.uid, new Object[]{peer, now});
        if (myShakeAt != 0 && now - myShakeAt <= SHAKE_WINDOW_MS) shakeMatched(peer, true);
    }

    @Override
    public void onShakeMatched(NearbyLink.Peer peer) {
        if (myShakeAt != 0 && SystemClock.elapsedRealtime() - myShakeAt <= SHAKE_ANSWER_MS) shakeMatched(peer, false);
    }

    /** We both shook: open the chat, after telling the other phone if it doesn't know yet. */
    private void shakeMatched(NearbyLink.Peer peer, boolean tellThem) {
        myShakeAt = 0;
        peerShakes.clear();
        shakeHandler.removeCallbacks(shakeUnanswered);
        if (tellThem) NearbyLink.confirmShake(peer.endpointId);
        String name = displayName(peer);
        radar.burst();
        radar.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
        Toast.makeText(this, getString(R.string.nearby_shake_matched, name), Toast.LENGTH_SHORT).show();
        Achievements.note(AchievementCatalog.SHAKE);
        // Leaving this screen closes the links, so give the answer a moment to go out first.
        shakeHandler.postDelayed(() -> openChatWith(user, peer.uid, name), tellThem ? 900 : 300);
    }

    // ---- Actions --------------------------------------------------------------------------

    private void showActions(NearbyLink.Peer peer) {
        BottomSheetDialog sheet = new BottomSheetDialog(this);
        View content = getLayoutInflater().inflate(R.layout.sheet_nearby_peer, peersLayer, false);
        String name = displayName(peer);
        NearbyLink.Peer named = new NearbyLink.Peer(peer.endpointId, peer.uid, name);
        ((TextView) content.findViewById(R.id.name)).setText(name);
        AvatarLoader.bind(content.findViewById(R.id.avatar), peer.uid, name);
        content.findViewById(R.id.action_message).setOnClickListener(v -> {
            sheet.dismiss();
            openChatWith(user, peer.uid, name);
        });
        content.findViewById(R.id.action_call).setOnClickListener(v -> {
            sheet.dismiss();
            CallActivity.startOutgoingNearby(this, user.getUid(), named, false);
        });
        content.findViewById(R.id.action_video_call).setOnClickListener(v -> {
            sheet.dismiss();
            CallActivity.startOutgoingNearby(this, user.getUid(), named, true);
        });
        sheet.setContentView(content);
        sheet.show();
    }
}
