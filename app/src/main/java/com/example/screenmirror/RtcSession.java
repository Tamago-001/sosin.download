package com.example.screenmirror;

import android.content.Context;
import android.content.Intent;
import android.hardware.display.DisplayManager;
import android.hardware.display.VirtualDisplay;
import android.media.projection.MediaProjection;
import android.media.projection.MediaProjectionManager;
import android.os.Handler;
import android.os.Looper;
import android.util.DisplayMetrics;
import android.view.Display;
import android.view.Surface;

import org.webrtc.DataChannel;
import org.webrtc.DefaultVideoDecoderFactory;
import org.webrtc.DefaultVideoEncoderFactory;
import org.webrtc.EglBase;
import org.webrtc.IceCandidate;
import org.webrtc.MediaConstraints;
import org.webrtc.MediaStream;
import org.webrtc.PeerConnection;
import org.webrtc.PeerConnectionFactory;
import org.webrtc.RtpParameters;
import org.webrtc.RtpSender;
import org.webrtc.SdpObserver;
import org.webrtc.SessionDescription;
import org.webrtc.SurfaceTextureHelper;
import org.webrtc.VideoSource;
import org.webrtc.VideoTrack;

import java.util.ArrayList;
import java.util.Collections;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

final class RtcSession {
    private static final int MAX_SIDE = 1920;

    private final EglBase egl;
    private final PeerConnectionFactory factory;
    private final SurfaceTextureHelper helper;
    private final VideoSource source;
    private final VideoTrack track;
    private final MediaProjection projection;
    private final VirtualDisplay display;
    private final Surface surface;
    private final DisplayManager displays;
    private final DisplayManager.DisplayListener listener;
    private final int density;
    private int width;
    private int height;
    private PeerConnection peer;
    private boolean closed;

    RtcSession(Context context, int code, Intent data, Runnable onStopped) {
        PeerConnectionFactory.initialize(PeerConnectionFactory.InitializationOptions.builder(context.getApplicationContext()).createInitializationOptions());
        egl = EglBase.create();
        factory = PeerConnectionFactory.builder()
                .setVideoEncoderFactory(new DefaultVideoEncoderFactory(egl.getEglBaseContext(), true, true))
                .setVideoDecoderFactory(new DefaultVideoDecoderFactory(egl.getEglBaseContext()))
                .createPeerConnectionFactory();
        helper = SurfaceTextureHelper.create("capture", egl.getEglBaseContext());
        source = factory.createVideoSource(true);
        track = factory.createVideoTrack("screen", source);

        displays = context.getSystemService(DisplayManager.class);
        DisplayMetrics metrics = readMetrics();
        density = metrics.densityDpi;
        int[] size = fit(metrics);
        width = size[0];
        height = size[1];

        Handler main = new Handler(Looper.getMainLooper());
        projection = context.getSystemService(MediaProjectionManager.class).getMediaProjection(code, data);
        projection.registerCallback(new MediaProjection.Callback() {
            @Override
            public void onStop() {
                onStopped.run();
            }
        }, main);

        helper.setTextureSize(width, height);
        surface = new Surface(helper.getSurfaceTexture());
        display = projection.createVirtualDisplay("mirror", width, height, density,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, surface, null, null);
        source.getCapturerObserver().onCapturerStarted(true);
        helper.startListening(frame -> source.getCapturerObserver().onFrameCaptured(frame));

        listener = new DisplayManager.DisplayListener() {
            @Override
            public void onDisplayAdded(int id) {
            }

            @Override
            public void onDisplayRemoved(int id) {
            }

            @Override
            public void onDisplayChanged(int id) {
                if (id == Display.DEFAULT_DISPLAY) {
                    resize();
                }
            }
        };
        displays.registerDisplayListener(listener, main);
    }

    @SuppressWarnings("deprecation")
    private DisplayMetrics readMetrics() {
        DisplayMetrics metrics = new DisplayMetrics();
        displays.getDisplay(Display.DEFAULT_DISPLAY).getRealMetrics(metrics);
        return metrics;
    }

    private static int[] fit(DisplayMetrics metrics) {
        float scale = Math.min(1f, MAX_SIDE / (float) Math.max(metrics.widthPixels, metrics.heightPixels));
        int w = Math.round(metrics.widthPixels * scale) / 16 * 16;
        int h = Math.round(metrics.heightPixels * scale) / 16 * 16;
        return new int[]{w, h};
    }

    private synchronized void resize() {
        if (closed) {
            return;
        }
        int[] size = fit(readMetrics());
        if (size[0] == width && size[1] == height) {
            return;
        }
        width = size[0];
        height = size[1];
        helper.setTextureSize(width, height);
        display.resize(width, height, density);
    }

    synchronized String answer(String offer) throws Exception {
        if (closed) {
            throw new IllegalStateException("closed");
        }
        closePeer();
        PeerConnection.RTCConfiguration config = new PeerConnection.RTCConfiguration(new ArrayList<>());
        config.sdpSemantics = PeerConnection.SdpSemantics.UNIFIED_PLAN;
        CountDownLatch gathered = new CountDownLatch(1);
        peer = factory.createPeerConnection(config, new PeerConnection.Observer() {
            @Override
            public void onIceGatheringChange(PeerConnection.IceGatheringState state) {
                if (state == PeerConnection.IceGatheringState.COMPLETE) {
                    gathered.countDown();
                }
            }

            @Override
            public void onSignalingChange(PeerConnection.SignalingState state) {
            }

            @Override
            public void onIceConnectionChange(PeerConnection.IceConnectionState state) {
                if (state == PeerConnection.IceConnectionState.CONNECTED) {
                    helper.forceFrame();
                }
            }

            @Override
            public void onIceConnectionReceivingChange(boolean receiving) {
            }

            @Override
            public void onIceCandidate(IceCandidate candidate) {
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
        });

        Result remote = new Result();
        peer.setRemoteDescription(remote, new SessionDescription(SessionDescription.Type.OFFER, offer));
        remote.await();

        RtpSender sender = peer.addTrack(track, Collections.singletonList("screen"));

        Result created = new Result();
        peer.createAnswer(created, new MediaConstraints());
        SessionDescription answer = created.await();

        Result local = new Result();
        peer.setLocalDescription(local, answer);
        local.await();

        RtpParameters parameters = sender.getParameters();
        parameters.degradationPreference = RtpParameters.DegradationPreference.MAINTAIN_FRAMERATE;
        for (RtpParameters.Encoding encoding : parameters.encodings) {
            encoding.maxBitrateBps = 12_000_000;
            encoding.maxFramerate = 60;
        }
        sender.setParameters(parameters);

        gathered.await(3, TimeUnit.SECONDS);
        return peer.getLocalDescription().description;
    }

    private void closePeer() {
        if (peer != null) {
            peer.dispose();
            peer = null;
        }
    }

    synchronized void close() {
        if (closed) {
            return;
        }
        closed = true;
        displays.unregisterDisplayListener(listener);
        display.release();
        projection.stop();
        helper.stopListening();
        source.getCapturerObserver().onCapturerStopped();
        closePeer();
        track.dispose();
        source.dispose();
        surface.release();
        helper.dispose();
        factory.dispose();
        egl.release();
    }

    private static final class Result implements SdpObserver {
        private final CountDownLatch latch = new CountDownLatch(1);
        private final AtomicReference<SessionDescription> value = new AtomicReference<>();
        private final AtomicReference<String> failure = new AtomicReference<>();

        SessionDescription await() throws Exception {
            if (!latch.await(5, TimeUnit.SECONDS)) {
                throw new IllegalStateException("timeout");
            }
            if (failure.get() != null) {
                throw new IllegalStateException(failure.get());
            }
            return value.get();
        }

        @Override
        public void onCreateSuccess(SessionDescription description) {
            value.set(description);
            latch.countDown();
        }

        @Override
        public void onSetSuccess() {
            latch.countDown();
        }

        @Override
        public void onCreateFailure(String message) {
            failure.set(message);
            latch.countDown();
        }

        @Override
        public void onSetFailure(String message) {
            failure.set(message);
            latch.countDown();
        }
    }
}
