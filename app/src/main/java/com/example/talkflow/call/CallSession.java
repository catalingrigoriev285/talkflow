package com.example.talkflow.call;

import android.content.Context;
import android.media.AudioAttributes;
import android.media.AudioDeviceInfo;
import android.media.AudioFocusRequest;
import android.media.AudioManager;
import android.net.ConnectivityManager;
import android.net.LinkProperties;
import android.net.Network;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.text.TextUtils;

import androidx.annotation.Nullable;

import com.example.talkflow.BuildConfig;

import org.webrtc.AudioSource;
import org.webrtc.AudioTrack;
import org.webrtc.Camera1Enumerator;
import org.webrtc.Camera2Enumerator;
import org.webrtc.CameraEnumerator;
import org.webrtc.CameraVideoCapturer;
import org.webrtc.DataChannel;
import org.webrtc.DefaultVideoDecoderFactory;
import org.webrtc.DefaultVideoEncoderFactory;
import org.webrtc.EglBase;
import org.webrtc.IceCandidate;
import org.webrtc.MediaConstraints;
import org.webrtc.MediaStream;
import org.webrtc.MediaStreamTrack;
import org.webrtc.PeerConnection;
import org.webrtc.PeerConnectionFactory;
import org.webrtc.RtpReceiver;
import org.webrtc.RtpTransceiver;
import org.webrtc.SdpObserver;
import org.webrtc.SessionDescription;
import org.webrtc.SurfaceTextureHelper;
import org.webrtc.VideoSource;
import org.webrtc.VideoTrack;
import org.webrtc.audio.JavaAudioDeviceModule;

import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.NetworkInterface;
import java.net.SocketException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Enumeration;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * One WebRTC peer connection with the local microphone (and camera for video calls), plus
 * the phone's audio routing. Signaling is not done here: {@link CallManager} moves the
 * offer, answer and ICE candidates through its {@link CallSignaling}. Every callback arrives on the main thread.
 */
public final class CallSession {

    interface Events {
        void onLocalDescription(SessionDescription sdp);

        void onLocalCandidate(IceCandidate candidate);

        void onIceState(PeerConnection.IceConnectionState state);

        void onRemoteVideo(VideoTrack track);

        void onError(String message);
    }

    private static final String STREAM_ID = "talkflow";

    @Nullable
    private static EglBase egl;
    @Nullable
    private static PeerConnectionFactory factory;
    /** For a phone that is the hotspot of a nearby call, see {@link #hostsLocalNetwork}. */
    @Nullable
    private static PeerConnectionFactory localFactory;

    private final Context context;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Events events;
    private final boolean video;
    private final AudioManager audioManager;
    private final List<IceCandidate> pendingCandidates = new ArrayList<>();

    @Nullable
    private PeerConnection peer;
    @Nullable
    private AudioSource audioSource;
    @Nullable
    private AudioTrack audioTrack;
    @Nullable
    private CameraVideoCapturer capturer;
    @Nullable
    private SurfaceTextureHelper textureHelper;
    @Nullable
    private VideoSource videoSource;
    @Nullable
    private VideoTrack localVideo;
    @Nullable
    private VideoTrack remoteVideo;
    @Nullable
    private PowerManager.WakeLock proximityLock;
    @Nullable
    private AudioFocusRequest focusRequest;

    private boolean remoteDescriptionSet;
    private boolean muted;
    private boolean speaker;
    private boolean cameraOn;
    private boolean frontCamera = true;
    private boolean disposed;
    private int savedAudioMode = AudioManager.MODE_NORMAL;

    /**
     * @param local use WebRTC's own list of network interfaces instead of Android's, so the
     *              hotspot interface (which Android doesn't report as a network) is used too
     */
    CallSession(Context context, boolean video, boolean local, Events events) {
        this.context = context.getApplicationContext();
        this.video = video;
        this.events = events;
        this.audioManager = this.context.getSystemService(AudioManager.class);
        PeerConnectionFactory f = factory(this.context, local);

        PeerConnection.RTCConfiguration config = new PeerConnection.RTCConfiguration(iceServers());
        config.sdpSemantics = PeerConnection.SdpSemantics.UNIFIED_PLAN;
        config.continualGatheringPolicy = PeerConnection.ContinualGatheringPolicy.GATHER_CONTINUALLY;
        peer = f.createPeerConnection(config, new PeerObserver());
        if (peer == null) {
            post(() -> events.onError("Could not create the connection"));
            return;
        }

        audioSource = f.createAudioSource(new MediaConstraints());
        audioTrack = f.createAudioTrack("audio0", audioSource);
        peer.addTrack(audioTrack, Collections.singletonList(STREAM_ID));
        if (video) startCamera(f);
        startAudio();
    }

    /** Shared GL context used by the capturer, the codecs and the on-screen renderers. */
    static synchronized EglBase.Context eglContext() {
        if (egl == null) egl = EglBase.create();
        return egl.getEglBaseContext();
    }

    private static synchronized PeerConnectionFactory factory(Context context, boolean local) {
        if (local ? localFactory != null : factory != null) return local ? localFactory : factory;
        if (factory == null && localFactory == null) {
            PeerConnectionFactory.initialize(PeerConnectionFactory.InitializationOptions
                    .builder(context).createInitializationOptions());
        }
        EglBase.Context gl = eglContext();
        PeerConnectionFactory.Options options = new PeerConnectionFactory.Options();
        options.disableNetworkMonitor = local;
        PeerConnectionFactory created = PeerConnectionFactory.builder()
                .setOptions(options)
                .setAudioDeviceModule(JavaAudioDeviceModule.builder(context)
                        .setUseHardwareAcousticEchoCanceler(true)
                        .setUseHardwareNoiseSuppressor(true)
                        .createAudioDeviceModule())
                .setVideoEncoderFactory(new DefaultVideoEncoderFactory(gl, true, true))
                .setVideoDecoderFactory(new DefaultVideoDecoderFactory(gl))
                .createPeerConnectionFactory();
        if (local) {
            localFactory = created;
        } else {
            factory = created;
        }
        return created;
    }

    /**
     * True when this phone has a private IPv4 address on an interface Android doesn't list as a
     * network, which is what a running Wi-Fi hotspot looks like. WebRTC normally ignores such
     * interfaces, so a call to a phone joined to this hotspot would find no route.
     */
    @SuppressWarnings("deprecation") // getAllNetworks: still the simplest way to list every network
    static boolean hostsLocalNetwork(Context context) {
        try {
            Set<String> known = new HashSet<>();
            ConnectivityManager cm = context.getSystemService(ConnectivityManager.class);
            if (cm != null) {
                for (Network network : cm.getAllNetworks()) {
                    LinkProperties link = cm.getLinkProperties(network);
                    if (link != null && link.getInterfaceName() != null) known.add(link.getInterfaceName());
                }
            }
            Enumeration<NetworkInterface> interfaces = NetworkInterface.getNetworkInterfaces();
            while (interfaces != null && interfaces.hasMoreElements()) {
                NetworkInterface nif = interfaces.nextElement();
                if (known.contains(nif.getName()) || !nif.isUp() || nif.isLoopback()) continue;
                for (InetAddress address : Collections.list(nif.getInetAddresses())) {
                    if (address instanceof Inet4Address && address.isSiteLocalAddress()) return true;
                }
            }
        } catch (SocketException | RuntimeException e) {
            // Can't tell: behave like a normal call.
        }
        return false;
    }

    /** Free Google STUN, plus an optional TURN relay from local.properties (see app/build.gradle.kts). */
    private static List<PeerConnection.IceServer> iceServers() {
        List<PeerConnection.IceServer> servers = new ArrayList<>();
        servers.add(PeerConnection.IceServer.builder(java.util.Arrays.asList(
                "stun:stun.l.google.com:19302", "stun:stun1.l.google.com:19302")).createIceServer());
        if (!TextUtils.isEmpty(BuildConfig.TURN_URLS)) {
            List<String> urls = new ArrayList<>();
            for (String url : BuildConfig.TURN_URLS.split(",")) {
                if (!url.trim().isEmpty()) urls.add(url.trim());
            }
            if (!urls.isEmpty()) {
                servers.add(PeerConnection.IceServer.builder(urls)
                        .setUsername(BuildConfig.TURN_USERNAME)
                        .setPassword(BuildConfig.TURN_PASSWORD)
                        .createIceServer());
            }
        }
        return servers;
    }

    // ---- Signaling ------------------------------------------------------------------------

    void createOffer() {
        if (peer == null) return;
        peer.createOffer(new CreateObserver(), new MediaConstraints());
    }

    /** Applies the other side's offer (callee) or answer (caller); a callee then answers. */
    void setRemoteDescription(SessionDescription sdp) {
        if (peer == null) return;
        PeerConnection pc = peer;
        pc.setRemoteDescription(new SdpAdapter() {
            @Override
            public void onSetSuccess() {
                post(() -> {
                    if (disposed) return;
                    remoteDescriptionSet = true;
                    for (IceCandidate c : pendingCandidates) pc.addIceCandidate(c);
                    pendingCandidates.clear();
                    if (sdp.type == SessionDescription.Type.OFFER) {
                        pc.createAnswer(new CreateObserver(), new MediaConstraints());
                    }
                });
            }
        }, sdp);
    }

    /** Candidates can arrive before the remote description; they wait until it is set. */
    public void addRemoteCandidate(IceCandidate candidate) {
        if (peer == null || disposed) return;
        if (remoteDescriptionSet) {
            peer.addIceCandidate(candidate);
        } else {
            pendingCandidates.add(candidate);
        }
    }

    // ---- Media controls -------------------------------------------------------------------

    boolean isVideo() {
        return video;
    }

    @Nullable
    VideoTrack localVideo() {
        return localVideo;
    }

    @Nullable
    VideoTrack remoteVideo() {
        return remoteVideo;
    }

    boolean isMuted() {
        return muted;
    }

    void setMuted(boolean muted) {
        this.muted = muted;
        if (audioTrack != null) audioTrack.setEnabled(!muted);
    }

    boolean isCameraOn() {
        return cameraOn;
    }

    boolean isFrontCamera() {
        return frontCamera;
    }

    void setCameraOn(boolean on) {
        if (capturer == null || on == cameraOn) return;
        cameraOn = on;
        if (localVideo != null) localVideo.setEnabled(on);
        if (on) {
            capturer.startCapture(640, 480, 30);
        } else {
            try {
                capturer.stopCapture();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
    }

    void switchCamera(Runnable onSwitched) {
        if (capturer == null) return;
        capturer.switchCamera(new CameraVideoCapturer.CameraSwitchHandler() {
            @Override
            public void onCameraSwitchDone(boolean isFront) {
                post(() -> {
                    frontCamera = isFront;
                    onSwitched.run();
                });
            }

            @Override
            public void onCameraSwitchError(String error) {
            }
        });
    }

    boolean isSpeakerOn() {
        return speaker;
    }

    /** Loudspeaker or earpiece (a connected headset or Bluetooth device wins over the earpiece). */
    @SuppressWarnings("deprecation")
    void setSpeakerOn(boolean on) {
        speaker = on;
        if (Build.VERSION.SDK_INT >= 31) {
            AudioDeviceInfo target = null;
            for (AudioDeviceInfo device : audioManager.getAvailableCommunicationDevices()) {
                int type = device.getType();
                if (on && type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER) {
                    target = device;
                    break;
                }
                if (!on && (type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO
                        || type == AudioDeviceInfo.TYPE_BLE_HEADSET
                        || type == AudioDeviceInfo.TYPE_WIRED_HEADSET
                        || type == AudioDeviceInfo.TYPE_USB_HEADSET)) {
                    target = device;
                    break;
                }
            }
            if (target != null) {
                audioManager.setCommunicationDevice(target);
            } else {
                audioManager.clearCommunicationDevice();
            }
        } else {
            audioManager.setSpeakerphoneOn(on);
        }
        updateProximityLock();
    }

    // ---- Setup and teardown ---------------------------------------------------------------

    private void startCamera(PeerConnectionFactory f) {
        CameraEnumerator enumerator = Camera2Enumerator.isSupported(context)
                ? new Camera2Enumerator(context) : new Camera1Enumerator(true);
        String name = null;
        for (String device : enumerator.getDeviceNames()) {
            if (enumerator.isFrontFacing(device)) {
                name = device;
                break;
            }
        }
        if (name == null && enumerator.getDeviceNames().length > 0) {
            name = enumerator.getDeviceNames()[0];
            frontCamera = false;
        }
        if (name == null) return; // no camera: the call goes on with audio only
        capturer = enumerator.createCapturer(name, null);
        if (capturer == null) return;
        textureHelper = SurfaceTextureHelper.create("CallCapture", eglContext());
        videoSource = f.createVideoSource(false);
        capturer.initialize(textureHelper, context, videoSource.getCapturerObserver());
        capturer.startCapture(640, 480, 30);
        cameraOn = true;
        localVideo = f.createVideoTrack("video0", videoSource);
        if (peer != null) peer.addTrack(localVideo, Collections.singletonList(STREAM_ID));
    }

    @SuppressWarnings("deprecation")
    private void startAudio() {
        savedAudioMode = audioManager.getMode();
        if (Build.VERSION.SDK_INT >= 26) {
            focusRequest = new AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
                    .setAudioAttributes(new AudioAttributes.Builder()
                            .setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
                            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                            .build())
                    .build();
            audioManager.requestAudioFocus(focusRequest);
        } else {
            audioManager.requestAudioFocus(null, AudioManager.STREAM_VOICE_CALL,
                    AudioManager.AUDIOFOCUS_GAIN_TRANSIENT);
        }
        audioManager.setMode(AudioManager.MODE_IN_COMMUNICATION);
        setSpeakerOn(video); // like WhatsApp: video calls on the loudspeaker
    }

    /** Turns the screen off when a voice call is held to the ear. */
    private void updateProximityLock() {
        boolean want = !video && !speaker && !disposed;
        if (want && proximityLock == null) {
            PowerManager power = context.getSystemService(PowerManager.class);
            if (power != null && power.isWakeLockLevelSupported(PowerManager.PROXIMITY_SCREEN_OFF_WAKE_LOCK)) {
                proximityLock = power.newWakeLock(PowerManager.PROXIMITY_SCREEN_OFF_WAKE_LOCK, "talkflow:call");
                proximityLock.setReferenceCounted(false);
                proximityLock.acquire(4 * 60 * 60 * 1000L);
            }
        } else if (!want && proximityLock != null) {
            proximityLock.release();
            proximityLock = null;
        }
    }

    @SuppressWarnings("deprecation")
    void dispose() {
        if (disposed) return;
        disposed = true;
        updateProximityLock();
        if (peer != null) {
            peer.dispose(); // also disposes the tracks added to it
            peer = null;
        }
        if (capturer != null) {
            try {
                capturer.stopCapture();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            capturer.dispose();
            capturer = null;
        }
        if (videoSource != null) {
            videoSource.dispose();
            videoSource = null;
        }
        if (textureHelper != null) {
            textureHelper.dispose();
            textureHelper = null;
        }
        if (audioSource != null) {
            audioSource.dispose();
            audioSource = null;
        }
        audioTrack = null;
        localVideo = null;
        remoteVideo = null;
        if (Build.VERSION.SDK_INT >= 31) {
            audioManager.clearCommunicationDevice();
        } else {
            audioManager.setSpeakerphoneOn(false);
        }
        audioManager.setMode(savedAudioMode);
        if (Build.VERSION.SDK_INT >= 26 && focusRequest != null) {
            audioManager.abandonAudioFocusRequest(focusRequest);
        } else {
            audioManager.abandonAudioFocus(null);
        }
    }

    private void post(Runnable runnable) {
        main.post(runnable);
    }

    // ---- WebRTC callbacks (on WebRTC's threads) ---------------------------------------------

    private final class CreateObserver extends SdpAdapter {
        @Override
        public void onCreateSuccess(SessionDescription sdp) {
            PeerConnection pc = peer;
            if (pc == null) return;
            pc.setLocalDescription(new SdpAdapter() {
                @Override
                public void onSetSuccess() {
                    post(() -> {
                        if (!disposed) events.onLocalDescription(sdp);
                    });
                }
            }, sdp);
        }
    }

    private class SdpAdapter implements SdpObserver {
        @Override
        public void onCreateSuccess(SessionDescription sdp) {
        }

        @Override
        public void onSetSuccess() {
        }

        @Override
        public void onCreateFailure(String error) {
            post(() -> {
                if (!disposed) events.onError(error);
            });
        }

        @Override
        public void onSetFailure(String error) {
            post(() -> {
                if (!disposed) events.onError(error);
            });
        }
    }

    private final class PeerObserver implements PeerConnection.Observer {
        @Override
        public void onIceCandidate(IceCandidate candidate) {
            post(() -> {
                if (!disposed) events.onLocalCandidate(candidate);
            });
        }

        @Override
        public void onIceConnectionChange(PeerConnection.IceConnectionState state) {
            post(() -> {
                if (!disposed) events.onIceState(state);
            });
        }

        @Override
        public void onTrack(RtpTransceiver transceiver) {
            MediaStreamTrack track = transceiver.getReceiver().track();
            if (track instanceof VideoTrack) {
                post(() -> {
                    if (disposed) return;
                    remoteVideo = (VideoTrack) track;
                    events.onRemoteVideo(remoteVideo);
                });
            }
        }

        @Override
        public void onSignalingChange(PeerConnection.SignalingState state) {
        }

        @Override
        public void onIceConnectionReceivingChange(boolean receiving) {
        }

        @Override
        public void onIceGatheringChange(PeerConnection.IceGatheringState state) {
        }

        @Override
        public void onIceCandidatesRemoved(IceCandidate[] candidates) {
        }

        @Override
        public void onAddStream(MediaStream stream) {
        }

        @Override
        public void onRemoveStream(MediaStream stream) {
        }

        @Override
        public void onDataChannel(DataChannel channel) {
        }

        @Override
        public void onRenegotiationNeeded() {
        }

        @Override
        public void onAddTrack(RtpReceiver receiver, MediaStream[] streams) {
        }
    }
}
