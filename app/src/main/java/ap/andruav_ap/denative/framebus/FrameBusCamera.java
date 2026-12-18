package ap.andruav_ap.denative.framebus;

import android.content.Context;
import android.util.Log;

import java.io.File;

import ap.andruavmiddlelibrary.webrtc.camera.AndruavCameraCapturer;
import ap.andruavmiddlelibrary.webrtc.camera.AndruavCameraControl;
import ap.andruavmiddlelibrary.webrtc.camera.CameraProfile;
import ap.andruavmiddlelibrary.webrtc.camera.FrameBusSink;
import ap.andruavmiddlelibrary.webrtc.camera.Nv21Copy;
import ap.andruavmiddlelibrary.webrtc.camera.Nv21Scale;

/**
 * App-side owner of the frame bus (AN-0197): starts the native producer
 * ring, installs itself as {@link AndruavCameraCapturer#frameBusSink} so
 * whichever capturer owns the camera feeds the bus, runs the headless
 * bus-only capturer when no WebRTC session is up, and forwards consumer
 * profile requests to the running capture session.
 *
 * Started/stopped by NativeUnitController with the native stack - the
 * bus replaces v4l2loopback on Android, so it exists while the unit is
 * up even when nothing watches the video (headless, D2). A replay_file
 * in the config feeds an MP4 into the same ring instead of the camera,
 * for the emulator and SITL.
 */
public final class FrameBusCamera implements FrameBusSink {

    private static final String TAG = "FrameBusCamera";

    /** Consumers can always count on at least 720p payloads fitting. */
    private static final int MIN_PAYLOAD_BYTES = 1280 * 720 * 3 / 2;
    private static final long REQUEST_POLL_MS = 150;

    private static FrameBusCamera sInstance;

    private final FrameBusProducer mProducer = new FrameBusProducer();
    private volatile FrameBusConfig mConfig;
    private volatile boolean mRunning;
    private Thread mRequestThread;
    private AndruavCameraCapturer mBusCapturer;
    private ReplayFrameSource mReplay;
    private final StartStopGate mGate = new StartStopGate();
    private volatile int mMaxPayload;
    private int mLoggedScaleW;
    private int mLoggedScaleH;
    private byte[] mScaleBuf;
    private int mRefused;

    private FrameBusCamera() {
    }

    /**
     * Idempotent bring-up: config load and producer/camera start run on
     * a worker thread - start() itself returns right away.
     */
    public static synchronized void start(final Context context) {
        if (sInstance != null) {
            return;
        }
        final FrameBusCamera owner = new FrameBusCamera();
        sInstance = owner;
        final Context app = context.getApplicationContext();
        new Thread(() -> owner.startInternal(app), "de_frame_bus").start();
    }

    public static synchronized void stop() {
        final FrameBusCamera owner = sInstance;
        sInstance = null;
        if (owner != null) {
            owner.stopInternal();
        }
    }

    /** For tests and debug: the live owner, or null. */
    public static synchronized FrameBusCamera instance() {
        return sInstance;
    }

    private void startInternal(final Context app) {
        final FrameBusConfig config = FrameBusConfig.load(app);
        // stop() during the start leaves nothing running: the gate skips the
        // body after a stop and makes stop() wait for a running body.
        if (!mGate.runStart(() -> startBody(app, config))) {
            Log.i(TAG, "frame bus stopped before start finished");
        }
    }

    private void startBody(final Context app, final FrameBusConfig config) {
        mConfig = config;
        if (!config.enabled) {
            Log.i(TAG, "frame bus disabled in " + FrameBusConfig.FILE_NAME);
            return;
        }
        final File socketDir = new File(config.socketPath).getParentFile();
        if (socketDir != null) {
            socketDir.mkdirs();
        }
        final int payload = Math.max(MIN_PAYLOAD_BYTES,
                Nv21Copy.nv21Length(config.width, config.height));
        mMaxPayload = payload;
        if (!mProducer.start(config.socketPath, config.slotCount, payload)) {
            Log.e(TAG, "frame bus producer failed on " + config.socketPath);
            return;
        }
        mRunning = true;
        AndruavCameraCapturer.frameBusSink = this;
        // AN-0265: a stream that is already up adds the bus output
        AndruavCameraCapturer.onFrameBusSinkChanged();
        startRequestLoop();

        if (!config.replayFile.isEmpty()) {
            mReplay = new ReplayFrameSource(mProducer, config.replayFile,
                    config.replayFps, config.width, config.height);
            mReplay.start();
            Log.i(TAG, "frame bus replay source: " + config.replayFile);
        } else if (config.headless) {
            startHeadlessCapture(app, config);
        }
        if (config.selfTestMs > 0) {
            // bench hook: a texture-path capture next to the bus, the
            // same pipeline a WebRTC session drives
            ap.andruavmiddlelibrary.webrtc.camera.AndruavCameraDebug
                    .runCaptureSelfTest(app, null, config.selfTestMs);
        }
        Log.i(TAG, "frame bus on " + config.socketPath
                + " " + config.width + "x" + config.height);
    }

    private void stopInternal() {
        mGate.stop(this::teardown);
    }

    private void teardown() {
        mRunning = false;
        if (AndruavCameraCapturer.frameBusSink == this) {
            AndruavCameraCapturer.frameBusSink = null;
            // AN-0265: a running stream drops the bus output
            AndruavCameraCapturer.onFrameBusSinkChanged();
        }
        final Thread requestThread = mRequestThread;
        mRequestThread = null;
        if (requestThread != null) {
            requestThread.interrupt();
        }
        if (mReplay != null) {
            mReplay.stop();
            mReplay = null;
        }
        if (mBusCapturer != null) {
            mBusCapturer.dispose();
            mBusCapturer = null;
        }
        mProducer.stop();
    }

    /**
     * The headless capturer: no SurfaceTextureHelper, so it runs its own
     * camera thread and takes the single-YUV session - frames feed only
     * the bus. It yields the device to a WebRTC session and resumes
     * after it (AndruavCameraCapturer's one-shared-camera arbitration).
     */
    private void startHeadlessCapture(final Context app, final FrameBusConfig config) {
        final AndruavCameraCapturer capturer =
                new AndruavCameraCapturer(app, null, mCameraEvents);
        capturer.initialize(null, app, null);
        mBusCapturer = capturer;
        capturer.startCapture(config.width, config.height, config.fps);
    }

    /** Consumer request lines -> camera profile changes. */
    private void startRequestLoop() {
        final Thread thread = new Thread(() -> {
            while (mRunning) {
                final String line = mProducer.pollRequest();
                if (line != null) {
                    final int profile = CameraProfile.parseRequest(line);
                    if (profile >= 0) {
                        Log.i(TAG, "consumer requested camera profile " + profile);
                        AndruavCameraCapturer.requestBusProfile(profile);
                    } else {
                        Log.w(TAG, "unknown frame-bus request '" + line + "'");
                    }
                    continue;
                }
                try {
                    Thread.sleep(REQUEST_POLL_MS);
                } catch (InterruptedException e) {
                    return;
                }
            }
        }, "de_frame_bus_req");
        mRequestThread = thread;
        thread.start();
    }

    // ---------------------------------------------------------- FrameBusSink

    @Override
    public int busWidth() {
        final FrameBusConfig config = mConfig;
        return config != null ? config.width : 0;
    }

    @Override
    public int busHeight() {
        final FrameBusConfig config = mConfig;
        return config != null ? config.height : 0;
    }

    @Override
    public boolean isActive() {
        return mRunning && mProducer.isRunning();
    }

    @Override
    public void writeFrame(final byte[] nv21, final int width, final int height,
                           final long tmCaptureUsec) {
        byte[] data = nv21;
        int w = width;
        int h = height;
        final int max = mMaxPayload;
        if (max > 0 && Nv21Copy.nv21Length(width, height) > max) {
            // Larger than a ring slot (single-YUV path): scale down instead
            // of writing an empty slot.
            final int[] fit = Nv21Scale.fitSize(width, height, max);
            w = fit[0];
            h = fit[1];
            final int len = Nv21Copy.nv21Length(w, h);
            if (mScaleBuf == null || mScaleBuf.length != len) {
                mScaleBuf = new byte[len];
            }
            Nv21Scale.scale(nv21, width, height, mScaleBuf, w, h);
            data = mScaleBuf;
            if (mLoggedScaleW != width || mLoggedScaleH != height) {
                mLoggedScaleW = width;
                mLoggedScaleH = height;
                Log.w(TAG, "frame " + width + "x" + height + " over the ring slot ("
                        + max + " bytes) - scaled to " + w + "x" + h);
            }
        }
        if (!mProducer.writeFrame(data, w, h,
                FrameBusProducer.FORMAT_NV21, w, tmCaptureUsec)
                && (mRefused++ % 100) == 0) {
            Log.w(TAG, "frame bus write refused (" + w + "x" + h + "), count " + mRefused);
        }
    }

    /** Camera events for the headless capturer - logged, not surfaced. */
    private final AndruavCameraControl.Listener mCameraEvents =
            new AndruavCameraControl.Listener() {
        @Override
        public void onCameraFlashChanged(final int onOff) {
        }

        @Override
        public void onCameraZoomChanged(final float zoom) {
        }

        @Override
        public void onCameraError(final String errorDescription) {
            Log.e(TAG, "bus camera error: " + errorDescription);
        }

        @Override
        public void onCameraFreezed(final String errorDescription) {
            Log.e(TAG, "bus camera frozen: " + errorDescription);
        }

        @Override
        public void onCameraOpening(final String cameraName) {
            Log.i(TAG, "bus camera opening: " + cameraName);
        }

        @Override
        public void onFirstFrameAvailable() {
            Log.i(TAG, "bus camera first frame");
        }

        @Override
        public void onCameraClosed() {
        }

        @Override
        public void onCameraDisconnected() {
            Log.w(TAG, "bus camera disconnected");
        }
    };
}
