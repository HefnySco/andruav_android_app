package ap.andruavmiddlelibrary.webrtc.camera;

import android.annotation.SuppressLint;
import android.content.Context;
import android.graphics.ImageFormat;
import android.graphics.Matrix;
import android.graphics.Rect;
import android.hardware.camera2.CameraAccessException;
import android.hardware.camera2.CameraCaptureSession;
import android.hardware.camera2.CameraCharacteristics;
import android.hardware.camera2.CameraDevice;
import android.hardware.camera2.CameraManager;
import android.hardware.camera2.CameraMetadata;
import android.hardware.camera2.CaptureFailure;
import android.hardware.camera2.CaptureRequest;
import android.hardware.camera2.CaptureResult;
import android.hardware.camera2.TotalCaptureResult;
import android.hardware.camera2.params.StreamConfigurationMap;
import android.media.Image;
import android.media.ImageReader;
import android.os.Build;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.SystemClock;
import android.util.Range;
import android.view.Surface;
import android.view.WindowManager;

import org.webrtc.CameraEnumerationAndroid;
import org.webrtc.CameraEnumerationAndroid.CaptureFormat;
import org.webrtc.CapturerObserver;
import org.webrtc.Logging;
import org.webrtc.NV21Buffer;
import org.webrtc.Size;
import org.webrtc.SurfaceTextureHelper;
import org.webrtc.TextureBufferImpl;
import org.webrtc.VideoCapturer;
import org.webrtc.VideoFrame;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * App-owned camera capturer: a VideoCapturer fed by the Camera2 API, and the
 * AndruavCameraControl surface for it. All camera work runs on the
 * SurfaceTextureHelper thread (the "camera thread").
 *
 * Capture path (CameraManager -> CameraCaptureSession -> repeating request ->
 * SurfaceTexture -> CapturerObserver) plus the freeze watchdog and error
 * event mapping equivalent to the fork's CameraStatistics/StateCallback. The
 * AndruavCameraControl camera controls (flash, zoom, switch) are stubs for
 * now; setFixedOrientationDegrees already stores the value that replaces the
 * AndruavWebRTCGlobals.fixedDeviceOrientationDegrees global on this path.
 */
public class AndruavCameraCapturer implements VideoCapturer, AndruavCameraControl {

    private static final String TAG = "AndruavCameraCapturer";

    // Freeze watchdog - same cadence as the fork's CameraStatistics: a 2 s
    // observer that fires onCameraFreezed once two consecutive periods pass
    // with zero frames (i.e. no frames for >= 4 s).
    private static final int CAMERA_OBSERVER_PERIOD_MS = 2000;
    private static final int CAMERA_FREEZE_REPORT_TIMOUT_MS = 4000;

    /**
     * Frame-path selector (E1j): false delivers texture frames through the
     * SurfaceTextureHelper (default); true captures through an
     * ImageReader(YUV_420_888) -> NV21Buffer path instead, for phones whose
     * hardware encoder rejects texture frames. Set before startCapture.
     * Also flipped to true when a LEGACY-level camera refuses the frame
     * bus's second output stream (AN-0197).
     */
    public static boolean useYuvCapturePath = false;

    /**
     * Frame-bus output hook (AN-0197), installed by the app's frame-bus
     * owner. When active the Camera2 session carries a second
     * ImageReader(YUV_420_888) next to the WebRTC surface, and the
     * single-YUV path also copies its frames to the sink - so the bus is
     * fed by whichever capturer owns the camera, including the headless
     * one (initialized without a SurfaceTextureHelper).
     */
    public static volatile FrameBusSink frameBusSink = null;

    // Camera arbitration for the one-shared-camera rule (D5): the
    // headless bus-only capturer registers itself here and yields the
    // device while a WebRTC session wants it, resuming when the stream
    // stops. The static sink keeps the bus fed from either side.
    private static volatile AndruavCameraCapturer sBusOnlyInstance;
    // Capturer instance whose running session receives profile requests.
    private static volatile AndruavCameraCapturer sActiveProfileTarget;
    private static final int CAMERA_IN_USE_RETRY_MS = 300;
    private static final int CAMERA_IN_USE_RETRY_MAX = 10;
    private static final int BUS_RESUME_DELAY_MS = 500;
    // Bounded wait for the camera thread's answer in setOwnerFlash: a
    // wedged camera thread must not stall a phone-output caller or the
    // torch's blink loop forever (AN-0225).
    private static final int OWNER_FLASH_WAIT_MS = 250;
    // Bounded wait for the bus's device close in yieldForStream: a
    // same-uid open while the bus still holds the camera evicts its
    // session instead of failing CAMERA_IN_USE (AN-0219).
    private static final int BUS_YIELD_WAIT_MS = 1500;
    // Stream sessions that hold or are opening the camera (claimed in
    // openCameraSession, released in stopInternal). The bus never opens
    // while a claim exists - the stream's stopInternal schedules the
    // resume instead (AN-0219). A headless still capture borrows the
    // same counter while it owns the device (AN-0221).
    private static final AtomicInteger sStreamClaims = new AtomicInteger();
    private static final AtomicInteger sStreamCaptureClaims = new AtomicInteger();
    // The camera ids the stream claims sit on, as a multiset (several
    // capturers can claim the same id). A headless still refuses a
    // claimed camera instead of evicting the live session (AN-0221).
    private static final Map<String, Integer> sStreamClaimedIds = new HashMap<>();

    // Memory-pressure level (AN-0223), pushed by the app's device memory
    // monitor through setMemoryPressure. Sessions consult it at open for
    // the effective capture size and the bus second output; a level
    // change reopens a running session degraded or restored.
    private static volatile int sMemoryLevel = MemoryPressurePolicy.LEVEL_NORMAL;

    private final Context context;
    private final CameraManager cameraManager;
    private final Listener eventsListener;
    // Read off the camera thread by the still-capture arbitration.
    private volatile String cameraId;

    // Set by initialize(). The caller owns surfaceTextureHelper.
    private SurfaceTextureHelper surfaceTextureHelper;
    private Handler cameraThreadHandler;
    private Context applicationContext;
    private CapturerObserver capturerObserver;

    // Requested capture format - kept so a camera switch can reopen with it.
    private int requestedWidth;
    private int requestedHeight;
    private int requestedFps;
    // The effective request the running/last session was opened with -
    // the requested size scaled by the memory-pressure level (AN-0223).
    private int sessionWidth;
    private int sessionHeight;

    // Camera-session state. Camera thread only.
    private CameraDevice cameraDevice;
    private Surface surface;
    private ImageReader imageReader;
    private byte[] nv21Data;
    // DE-0276 overlay state (camera thread only): the GL composite path,
    // and the Bitmap scratch the YUV path blends into nv21Data.
    private OverlayGlComposer overlayComposer;
    private android.graphics.Bitmap overlayBitmap;
    private int[] overlayPixels;
    private CameraCaptureSession captureSession;
    private CaptureRequest.Builder captureRequestBuilder;
    private CameraCharacteristics cameraCharacteristics;
    private CaptureFormat captureFormat;

    // Frame-bus session state (AN-0197). Camera thread only.
    private ImageReader busImageReader;
    private byte[] busNv21Data;
    private boolean busStreamInSession;
    private boolean sessionYuvPath;
    private int cameraProfile = CameraProfile.DEFAULT;
    // AF trigger CANCEL goes out in one capture only (AN-0214).
    private boolean busAfCancelPending;
    // A lock-focus profile acquires focus before it locks (AN-0220).
    private final FocusLockSequencer focusLock = new FocusLockSequencer();
    // The bus stream fell back to single YUV for this session only (AN-0214).
    private boolean sessionYuvFallback;

    // Headless (bus-only) mode: initialized without a SurfaceTextureHelper,
    // runs its own camera thread and always takes the single-YUV session -
    // its frames feed only the frame bus (a CapturerObserver is optional).
    private boolean busOnly;
    private HandlerThread ownedCameraThread;
    private boolean wantsCapture;
    private boolean yieldedForStream;
    private volatile int yieldGeneration;
    private int openInUseRetries;
    // Latches stream capturers wait on while this bus capturer releases
    // the device - counted down by onClosed, or at once when no device
    // was held.
    private final List<CountDownLatch> yieldLatches = new CopyOnWriteArrayList<>();
    // Camera thread only: this capturer's slot in sStreamClaims.
    private boolean streamClaimed;
    // The id claimStream() registered in sStreamClaimedIds - cameraId may
    // already carry the next switch target when releaseStream() runs.
    private String claimedCameraId;

    // Camera switch state. Camera thread only.
    private List<String> cameraIds = Collections.emptyList();
    private CameraSwitchHandler pendingSwitchHandler;
    private int fpsUnitFactor = 1;
    private boolean sessionOpening;
    private boolean sessionRunning;
    private boolean firstFrameReported;
    // Camera-open generations. openCamera() bumps cameraOpenGeneration and
    // hands it to the callbacks it registers; stopInternal() raises the stale
    // cutoff so a stop landing while an openCamera -> onConfigured sequence is
    // still in flight marks that open (and every earlier one) stale - the late
    // HAL callbacks then close what they are handed instead of wiring a session
    // after onCapturerStopped() already ran. Same net effect as the fork, where
    // stopCapture() blocks on stateLock until the session open settles.
    private int cameraOpenGeneration;
    private int staleCameraOpenGeneration;

    // Freeze-watchdog state. Camera thread only.
    private int framesSinceLastCheck;
    private int freezePeriodCount;
    private boolean freezeReported;
    private int sensorOrientationDegrees;
    private boolean cameraFrontFacing;
    private float zoomMax = 0.0f;
    private Range<Float> zoomRatioRange;

    // Control state (stubs for E1d-E1g).
    private int flashMode = AndruavCameraControl.FLASH_OFF;
    private float zoomLevel = 0.0f;
    private int fixedOrientationDegrees = -1;

    // Lock zoom (AN-0205, AN-0261). Camera thread only. The steered crop
    // is cut from the stream frames on the GPU (cropAndScale on the
    // texture buffer, after the overlay compose). The camera keeps one
    // full-FOV repeating request that also feeds the frame bus, so the
    // detector keeps the whole view and the session is never split -
    // alternating a cropped and a full capture dropped the stream to
    // 0.5-2 fps on some HALs. frameCrop is read on the texture thread.
    private static final float FRAME_CROP_MAX_ZOOM = 3.0f;
    private LockZoomController lockZoom;
    private Rect lockCrop;
    private volatile Rect lockActiveArray;
    private volatile int[] frameCrop;

    /**
     * @param cameraId camera2 id to capture from, or null to auto-pick the
     *                 first back-facing camera (first id if none).
     * @param listener camera events, same shapes as the fork's
     *                 CameraEventsHandler. May be null.
     */
    public AndruavCameraCapturer(final Context context, final String cameraId,
                                 final Listener listener) {
        this.context = context;
        this.cameraId = cameraId;
        this.eventsListener = listener;
        cameraManager = (CameraManager) context.getSystemService(Context.CAMERA_SERVICE);
    }

    /////////////////////////////////////////////////////////////////// VideoCapturer

    /**
     * @param surfaceTextureHelper the WebRTC texture helper, or null for a
     *        headless (bus-only) capturer that runs its own camera thread
     *        and always captures through the single-YUV path.
     */
    @Override
    public void initialize(final SurfaceTextureHelper surfaceTextureHelper,
                           final Context applicationContext,
                           final CapturerObserver capturerObserver) {
        this.surfaceTextureHelper = surfaceTextureHelper;
        this.applicationContext = applicationContext;
        this.capturerObserver = capturerObserver;
        if (surfaceTextureHelper != null) {
            cameraThreadHandler = surfaceTextureHelper.getHandler();
        } else {
            busOnly = true;
            if (ownedCameraThread == null) {
                ownedCameraThread = new HandlerThread("AndruavCameraBusThread");
                ownedCameraThread.start();
            }
            cameraThreadHandler = new Handler(ownedCameraThread.getLooper());
        }
    }

    @Override
    public void startCapture(final int width, final int height, final int framerate) {
        Logging.d(TAG, "startCapture: " + width + "x" + height + "@" + framerate);
        if (cameraThreadHandler == null) {
            throw new IllegalStateException("AndruavCameraCapturer must be initialized before startCapture.");
        }
        requestedWidth = width;
        requestedHeight = height;
        requestedFps = framerate;
        cameraThreadHandler.post(() -> {
            wantsCapture = true;
            openCameraSession(width, height, framerate);
        });
    }

    @Override
    public void stopCapture() {
        Logging.d(TAG, "stopCapture");
        runOnCameraThread(() -> {
            wantsCapture = false;
            stopInternal();
            if (capturerObserver != null) {
                capturerObserver.onCapturerStopped();
            }
        });
    }

    @Override
    public void changeCaptureFormat(final int width, final int height, final int framerate) {
        Logging.d(TAG, "changeCaptureFormat: " + width + "x" + height + "@" + framerate);
        requestedWidth = width;
        requestedHeight = height;
        requestedFps = framerate;
        cameraThreadHandler.post(() -> {
            if (!sessionRunning && !sessionOpening) {
                // Not capturing: the recorded request applies on the next
                // startCapture - reopening here would start the camera.
                return;
            }
            stopInternal();
            openCameraSession(width, height, framerate);
        });
    }

    @Override
    public void dispose() {
        Logging.d(TAG, "dispose");
        wantsCapture = false;
        if (sBusOnlyInstance == this) {
            sBusOnlyInstance = null;
        }
        stopCapture();
        if (ownedCameraThread != null) {
            ownedCameraThread.quitSafely();
            ownedCameraThread = null;
        }
    }

    @Override
    public boolean isScreencast() {
        return false;
    }

    //////////////////////////////////////////////////////////// AndruavCameraControl

    @Override
    public void switchCamera(final CameraSwitchHandler handler) {
        // May be called from any thread - like the fork, real work runs on the
        // camera thread.
        runOnCameraThread(() -> switchCameraInternal(handler));
    }

    private void switchCameraInternal(final CameraSwitchHandler handler) {
        checkIsOnCameraThread();
        cameraIds = orderedCameraIds(context);
        if (cameraIds.size() < 2) {
            reportSwitchError(handler, "No camera to switch to.");
            return;
        }
        if (pendingSwitchHandler != null) {
            reportSwitchError(handler, "Camera switch already in progress.");
            return;
        }
        if (!sessionRunning) {
            // Only a running session may switch (simpler than the fork's
            // switch-while-opening state machine).
            reportSwitchError(handler, "switchCamera: camera is not running.");
            return;
        }

        pendingSwitchHandler = handler;
        final int index = cameraIds.indexOf(cameraId);
        // A current id missing from the refreshed list (camera unplugged or
        // ids renumbered) falls back to the first entry - max(0,-1)+1 used to
        // skip straight to index 1.
        cameraId = cameraIds.get(index < 0 ? 0 : (index + 1) % cameraIds.size());
        Logging.d(TAG, "switchCamera: switching to camera " + cameraId);
        stopInternal();
        openCameraSession(requestedWidth, requestedHeight, requestedFps);
    }

    private void reportSwitchError(final CameraSwitchHandler handler, final String error) {
        Logging.e(TAG, "switchCamera: " + error);
        if (handler != null) {
            handler.onCameraSwitchError(error);
        }
    }

    private void finishPendingSwitch() {
        if (pendingSwitchHandler != null) {
            pendingSwitchHandler.onCameraSwitchDone(cameraFrontFacing);
            pendingSwitchHandler = null;
        }
    }

    private void failPendingSwitch(final String error) {
        if (pendingSwitchHandler != null) {
            pendingSwitchHandler.onCameraSwitchError(error);
            pendingSwitchHandler = null;
        }
    }

    /**
     * The camera id order this capturer cycles through - the single source of
     * truth for camera order, shared with CameraController's channel table.
     * CameraManager.getCameraIdList() order.
     */
    public static List<String> orderedCameraIds(final Context context) {
        final CameraManager manager =
                (CameraManager) context.getSystemService(Context.CAMERA_SERVICE);
        if (manager == null) {
            return Collections.emptyList();
        }
        try {
            return Arrays.asList(manager.getCameraIdList());
        } catch (CameraAccessException e) {
            Logging.e(TAG, "orderedCameraIds: " + e);
            return Collections.emptyList();
        }
    }

    /**
     * Largest capture format a camera supports for FPV - biggest preview size
     * from the Camera2 stream map plus its achievable fps (plain fps). Used by
     * PeerConnectionManager's MAX resolution mode on the app capturer path.
     *
     * @return int[]{width, height, fps} or null when it cannot be determined.
     */
    public static int[] maxCaptureFormat(final Context context, final String cameraId) {
        final CameraManager manager =
                (CameraManager) context.getSystemService(Context.CAMERA_SERVICE);
        if (manager == null) {
            return null;
        }
        try {
            String id = cameraId;
            if (id == null) {
                // Same auto-pick as resolveCameraId: first back-facing, else first.
                final List<String> ids = orderedCameraIds(context);
                for (final String candidate : ids) {
                    if (manager.getCameraCharacteristics(candidate).get(CameraCharacteristics.LENS_FACING)
                            == CameraMetadata.LENS_FACING_BACK) {
                        id = candidate;
                        break;
                    }
                }
                if (id == null) {
                    if (ids.isEmpty()) {
                        return null;
                    }
                    id = ids.get(0);
                }
            }
            final CameraCharacteristics characteristics = manager.getCameraCharacteristics(id);
            final StreamConfigurationMap streamMap =
                    characteristics.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP);
            if (streamMap == null) {
                return null;
            }
            final android.util.Size[] sizes =
                    streamMap.getOutputSizes(android.graphics.SurfaceTexture.class);
            if (sizes == null || sizes.length == 0) {
                return null;
            }
            android.util.Size best = sizes[0];
            for (final android.util.Size size : sizes) {
                if ((long) size.getWidth() * size.getHeight()
                        > (long) best.getWidth() * best.getHeight()) {
                    best = size;
                }
            }
            int maxFps = 0;
            try {
                final long minFrameDurationNs = streamMap.getOutputMinFrameDuration(
                        android.graphics.SurfaceTexture.class, best);
                if (minFrameDurationNs > 0) {
                    maxFps = (int) Math.round(1e9 / minFrameDurationNs);
                }
            } catch (Exception ignored) {
                // getOutputMinFrameDuration() is not supported on all devices.
            }
            if (maxFps <= 0) {
                final Range<Integer>[] ranges = characteristics.get(
                        CameraCharacteristics.CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES);
                if (ranges != null) {
                    for (final Range<Integer> range : ranges) {
                        // Ranges are plain fps, except old Tegra2 devices that report x1000.
                        final int upper = range.getUpper();
                        maxFps = Math.max(maxFps, upper < 1000 ? upper : upper / 1000);
                    }
                }
            }
            return new int[] {best.getWidth(), best.getHeight(), maxFps};
        } catch (CameraAccessException e) {
            Logging.e(TAG, "maxCaptureFormat: " + e);
            return null;
        }
    }

    @Override
    public void setFlash(final int onOff) {
        runOnCameraThread(() -> setFlashOnCameraThread(onOff));
    }

    private String setFlashOnCameraThread(final int onOff) {
        if (cameraFrontFacing) {
            // Front camera has no torch - same FlashDisabled reply as the fork.
            if (eventsListener != null) {
                eventsListener.onCameraFlashChanged(AndruavCameraControl.FLASH_DISABLED);
            }
            return "front camera has no flash";
        }
        if (onOff != AndruavCameraControl.FLASH_ON && onOff != AndruavCameraControl.FLASH_OFF) {
            return "unknown flash mode " + onOff;
        }

        flashMode = onOff;
        if (sessionRunning && captureRequestBuilder != null) {
            applyFlashMode(captureRequestBuilder);
            if (!updateRepeatingRequest()) {
                return "capture request update failed";
            }
        }
        if (eventsListener != null) {
            eventsListener.onCameraFlashChanged(onOff);
        }
        return null;
    }

    private void applyFlashMode(final CaptureRequest.Builder requestBuilder) {
        requestBuilder.set(CaptureRequest.FLASH_MODE,
                flashMode == AndruavCameraControl.FLASH_ON
                        ? CameraMetadata.FLASH_MODE_TORCH : CameraMetadata.FLASH_MODE_OFF);
    }

    private boolean updateRepeatingRequest() {
        if (captureSession == null) {
            return false;
        }
        try {
            captureSession.setRepeatingRequest(
                    captureRequestBuilder.build(), captureCallback, cameraThreadHandler);
        } catch (CameraAccessException | IllegalStateException e) {
            reportError("Failed to update capture request. " + e);
            return false;
        }
        return true;
    }

    @Override
    public int getFlash() {
        if (cameraFrontFacing) {
            return AndruavCameraControl.FLASH_DISABLED;
        }
        return flashMode;
    }

    public static boolean hasStreamCaptureClaim() {
        return sStreamCaptureClaims.get() > 0;
    }

    /**
     * Flash for callers outside a streaming session (AN-0225): applies the
     * flash on whichever capturer's running session owns the camera - a
     * WebRTC stream or the headless frame-bus one - and waits, bounded by
     * {@link #OWNER_FLASH_WAIT_MS}, for the camera thread to apply it. A
     * bus-only session while a stream claims the camera does not count as
     * the owner: it is about to yield, so the caller routes the flash to
     * the stream side instead.
     *
     * @param errOut one-slot out param - the failure text, or null on
     *               success. May be null.
     * @return true when an owner applied (or refused) the flash; false
     *         means no capturer session owns the camera and the caller
     *         falls back to CameraManager.setTorchMode.
     */
    public static boolean setOwnerFlash(final int onOff, final String[] errOut) {
        AndruavCameraCapturer target = sActiveProfileTarget;
        if (target != null && target.busOnly && sStreamClaims.get() > 0) {
            target = null;
        }
        if (target == null || target.cameraThreadHandler == null) {
            return false;
        }
        final AndruavCameraCapturer owner = target;
        final boolean[] owned = {true};
        final CountDownLatch done = new CountDownLatch(1);
        final Runnable apply = () -> {
            if (!owner.sessionRunning) {
                // The session ended between the owner read and this run -
                // no owner anymore: the caller takes the direct torch path.
                owned[0] = false;
            } else if (errOut != null && errOut.length > 0) {
                errOut[0] = owner.setFlashOnCameraThread(onOff);
            } else {
                owner.setFlashOnCameraThread(onOff);
            }
            done.countDown();
        };
        if (Thread.currentThread() == owner.cameraThreadHandler.getLooper().getThread()) {
            apply.run();
        } else {
            owner.cameraThreadHandler.post(apply);
            try {
                if (!done.await(OWNER_FLASH_WAIT_MS, TimeUnit.MILLISECONDS)
                        && errOut != null && errOut.length > 0) {
                    errOut[0] = "camera session did not answer";
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                if (errOut != null && errOut.length > 0) {
                    errOut[0] = "interrupted";
                }
            }
        }
        return owned[0];
    }

    @Override
    public void setZoom(final float zoom) {
        runOnCameraThread(() -> setZoomOnCameraThread(zoom));
    }

    private void setZoomOnCameraThread(float zoom) {
        if (zoom > 1.0f) zoom = 1.0f;
        if (zoom < 0.0f) zoom = 0.0f;
        zoomLevel = zoom;

        final CameraProfile.Mods mods = CameraProfile.modsFor(cameraProfile);
        if (mods != null && mods.fixZoom) {
            // A locked profile (e.g. precision landing) owns the zoom -
            // the level is stored and applies when the profile clears.
            Logging.w(TAG, "setZoom ignored while camera profile locks the zoom.");
            return;
        }
        if (!isZoomSupported()) {
            // Fork reports this as a camera error, which would kill the
            // stream - a warning is friendlier and loses nothing.
            Logging.w(TAG, "setZoom: zoom not supported on this camera.");
            return;
        }
        if (sessionRunning && captureRequestBuilder != null) {
            applyZoom(captureRequestBuilder);
            if (!updateRepeatingRequest()) {
                return;
            }
        }
        if (eventsListener != null) {
            eventsListener.onCameraZoomChanged(zoom);
        }
    }

    private boolean useZoomRatio() {
        return zoomRatioRange != null && zoomRatioRange.getUpper() > 1.0f;
    }

    /**
     * True while the steered lock crop owns the stream's zoom: a lock crop
     * exists, the session can split the bus away from it (not the shared
     * single-YUV output), and no fixed-zoom profile is active.
     */
    private boolean lockCropEngaged() {
        if (lockCrop == null || sessionYuvPath) {
            return false;
        }
        final CameraProfile.Mods mods = CameraProfile.modsFor(cameraProfile);
        return mods == null || !mods.fixZoom;
    }

    private void applyZoom(final CaptureRequest.Builder requestBuilder) {
        if (lockCropEngaged()) {
            // AN-0261: the lock crop is cut from the stream frames, so the
            // request stays on the full view the crop is measured on - 1x
            // and the whole active array.
            if (useZoomRatio()) {
                requestBuilder.set(CaptureRequest.CONTROL_ZOOM_RATIO, 1.0f);
            }
            final Rect activeArray = cameraCharacteristics.get(
                    CameraCharacteristics.SENSOR_INFO_ACTIVE_ARRAY_SIZE);
            if (activeArray != null) {
                requestBuilder.set(CaptureRequest.SCALER_CROP_REGION, new Rect(activeArray));
            }
            return;
        }
        // API 30+: CONTROL_ZOOM_RATIO lets the HAL pick the lens (tele on
        // multi-lens phones) and wins over SCALER_CROP_REGION when both
        // are present, so only one mechanism is ever written.
        if (useZoomRatio()) {
            requestBuilder.set(CaptureRequest.CONTROL_ZOOM_RATIO,
                    ZoomMath.zoomRatio(zoomLevel,
                            zoomRatioRange.getLower(), zoomRatioRange.getUpper()));
            // A released lock must not leave its crop behind - reset it to
            // the whole array (the ratio still wins while it is not 1x).
            final Rect activeArray = cameraCharacteristics.get(
                    CameraCharacteristics.SENSOR_INFO_ACTIVE_ARRAY_SIZE);
            if (activeArray != null) {
                requestBuilder.set(CaptureRequest.SCALER_CROP_REGION, new Rect(activeArray));
            }
            return;
        }
        if (!isZoomSupported()) {
            return;
        }
        final Rect activeArray =
                cameraCharacteristics.get(CameraCharacteristics.SENSOR_INFO_ACTIVE_ARRAY_SIZE);
        if (activeArray == null) {
            return;
        }
        final int[] crop = ZoomMath.cropRegion(
                activeArray.left, activeArray.top, activeArray.width(), activeArray.height(),
                zoomLevel, zoomMax);
        requestBuilder.set(CaptureRequest.SCALER_CROP_REGION,
                new Rect(crop[0], crop[1], crop[2], crop[3]));
    }

    @Override
    public float getZoom() {
        return zoomLevel;
    }

    @Override
    public boolean isZoomSupported() {
        return useZoomRatio() || zoomMax > 0.0f;
    }

    @Override
    public void setFixedOrientationDegrees(final int degrees) {
        fixedOrientationDegrees = degrees;
    }

    /////////////////////////////////////////////////////////////////// camera profile (AN-0197)

    /**
     * Frame-bus entry point: a consumer's profile request applies to
     * whichever capturer's session is feeding the bus right now.
     */
    public static void requestBusProfile(final int profile) {
        // Kept process-wide so a later bus session applies it too.
        CameraProfileHolder.request(profile);
        final AndruavCameraCapturer target = sActiveProfileTarget;
        // The profile lands only on a headless bus session: a live stream
        // session feeds the user's video, and the landing mods (focus
        // lock, stab off, fixed zoom) freeze or reconfigure it mid-stream
        // (AN-0222). While FPV owns the camera the request stays stored
        // and the next bus session applies it.
        if (target != null && DualStreamPolicy.busProfileAppliesToSession(target.busOnly)) {
            target.requestCameraProfile(profile);
        }
    }

    /**
     * Memory-pressure push (AN-0223): the app's device memory monitor
     * calls this on a level change. Stored process-wide so new sessions
     * open degraded already; each live capturer re-evaluates its own
     * session on its camera thread.
     */
    public static void setMemoryPressure(final int level) {
        if (level == sMemoryLevel) {
            return;
        }
        sMemoryLevel = level;
        final AndruavCameraCapturer stream = sActiveProfileTarget;
        if (stream != null) {
            stream.runOnCameraThread(stream::applyMemoryLevelOnCameraThread);
        }
        final AndruavCameraCapturer bus = sBusOnlyInstance;
        if (bus != null && bus != stream) {
            bus.runOnCameraThread(bus::applyMemoryLevelOnCameraThread);
        }
    }

    /**
     * AN-0265: FrameBusCamera calls this after the frame-bus sink starts
     * or stops. A stream session decides at open whether it carries the
     * bus output, so a stream that opened before the bus never fed it
     * (the headless bus capturer yields to the stream) and de_perceive /
     * de_tracker got no frames until the stream stopped.
     */
    public static void onFrameBusSinkChanged() {
        final AndruavCameraCapturer stream = sActiveProfileTarget;
        if (stream != null && !stream.busOnly) {
            stream.runOnCameraThread(stream::applyBusSinkOnCameraThread);
        }
    }

    /** AN-0265: reopen a running stream session when the bus-output
     *  decision changed. The single-YUV path feeds the bus from its own
     *  copy, so it never needs the reopen. */
    private void applyBusSinkOnCameraThread() {
        checkIsOnCameraThread();
        if (busOnly || !sessionRunning || sessionYuvPath) {
            return;   // an opening session reads the sink itself
        }
        final FrameBusSink sink = frameBusSink;
        final boolean busWanted = sink != null && sink.isActive()
                && MemoryPressurePolicy.busStreamAllowed(sMemoryLevel);
        if (busWanted == busStreamInSession) {
            return;
        }
        Logging.w(TAG, "frame bus " + (busWanted ? "started" : "stopped")
                + " - the stream session reopens " + (busWanted ? "with" : "without")
                + " the frame-bus output");
        stopInternal();
        openCameraSession(requestedWidth, requestedHeight, requestedFps);
    }

    /**
     * Level changed while a session may be up: reopen it when the
     * effective capture size or the bus-second-output decision changed.
     * requestedWidth/Height/Fps stay the user's choice - the level only
     * shifts what the session actually opens, so a later NORMAL level
     * restores the full request.
     */
    private void applyMemoryLevelOnCameraThread() {
        checkIsOnCameraThread();
        if (!sessionRunning && !sessionOpening) {
            return;   // the next openCameraSession applies the level
        }
        final int[] eff = MemoryPressurePolicy.captureSize(
                requestedWidth, requestedHeight, sMemoryLevel);
        final FrameBusSink sink = frameBusSink;
        final boolean busWanted = sink != null && sink.isActive()
                && MemoryPressurePolicy.busStreamAllowed(sMemoryLevel);
        final boolean formatChanged = eff[0] != sessionWidth || eff[1] != sessionHeight;
        final boolean busChanged = !sessionYuvPath && busWanted != busStreamInSession;
        if (!formatChanged && !busChanged) {
            return;
        }
        Logging.w(TAG, "memory pressure " + MemoryPressurePolicy.name(sMemoryLevel)
                + " - capture " + sessionWidth + "x" + sessionHeight
                + " -> " + eff[0] + "x" + eff[1]
                + (busChanged ? ", frame-bus output " + (busWanted ? "restored" : "dropped") : ""));
        stopInternal();
        openCameraSession(requestedWidth, requestedHeight, requestedFps);
    }

    /** May be called from any thread; real work runs on the camera thread. */
    public void requestCameraProfile(final int profile) {
        runOnCameraThread(() -> setCameraProfileOnCameraThread(profile));
    }

    private void setCameraProfileOnCameraThread(final int profile) {
        if (!DualStreamPolicy.busProfileAppliesToSession(busOnly)) {
            // A stream session never takes a bus-consumer profile - its
            // lens-level mods would hit the user's video (AN-0222).
            return;
        }
        if (profile == cameraProfile) {
            return;
        }
        cameraProfile = profile;
        resetFocusLock();
        Logging.d(TAG, "camera profile " + profile + " requested");
        if (!sessionRunning || captureRequestBuilder == null) {
            return;   // applies when the next session is configured
        }
        // A fixed-zoom profile releases the lock crop (and back again on
        // clear), then the keys re-apply on the current builder.
        refreshFrameCrop();
        if (captureRequestBuilder != null) {
            applyZoom(captureRequestBuilder);
            chooseStabilizationMode(captureRequestBuilder);
            chooseFocusMode(captureRequestBuilder);
            applyCameraProfile(captureRequestBuilder);
        }
        updateRepeatingRequest();
        sendAfCancelOnce();
    }

    /**
     * Send the AF trigger CANCEL in one capture (not the repeating
     * request), when a lock-focus profile asked for it.
     */
    private void sendAfCancelOnce() {
        if (!busAfCancelPending) {
            return;
        }
        busAfCancelPending = false;
        if (captureSession == null || cameraDevice == null || captureRequestBuilder == null) {
            return;
        }
        try {
            final CaptureRequest.Builder once =
                    cameraDevice.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW);
            once.addTarget(surface);
            once.set(CaptureRequest.CONTROL_AF_MODE, CameraMetadata.CONTROL_AF_MODE_OFF);
            once.set(CaptureRequest.CONTROL_AF_TRIGGER,
                    CameraMetadata.CONTROL_AF_TRIGGER_CANCEL);
            captureSession.capture(once.build(), null, cameraThreadHandler);
            Logging.d(TAG, "AF trigger CANCEL sent in one capture.");
        } catch (CameraAccessException | IllegalStateException | IllegalArgumentException e) {
            Logging.w(TAG, "AF trigger CANCEL one-shot failed: " + e);
        }
    }

    /** Drops the acquire/lock state - a new profile or session re-runs it. */
    private void resetFocusLock() {
        focusLock.reset();
        busAfCancelPending = false;
        cameraThreadHandler.removeCallbacks(focusLockTimeoutRunnable);
    }

    /** CONTROL_AF_AVAILABLE_MODES holds `wanted` (null-safe). */
    private boolean afModeAvailable(final int wanted) {
        final int[] afModes = cameraCharacteristics.get(
                CameraCharacteristics.CONTROL_AF_AVAILABLE_MODES);
        if (afModes == null) {
            return false;
        }
        for (final int mode : afModes) {
            if (mode == wanted) {
                return true;
            }
        }
        return false;
    }

    /** Camera-thread deadline the sequencer armed via armFocusLockTimeout(). */
    private final Runnable focusLockTimeoutRunnable = new Runnable() {
        @Override
        public void run() {
            checkIsOnCameraThread();
            runFocusLockAction(focusLock.onTimeout());
        }
    };

    /** Posts the sequencer's next deadline on the camera thread, if any. */
    private void armFocusLockTimeout() {
        cameraThreadHandler.removeCallbacks(focusLockTimeoutRunnable);
        final long delay = focusLock.timeoutInMs(SystemClock.uptimeMillis());
        if (delay >= 0) {
            cameraThreadHandler.postDelayed(focusLockTimeoutRunnable, delay);
        }
    }

    /** Runs what the sequencer decided: freeze the lens or force a scan. */
    private void runFocusLockAction(final int action) {
        if (action == FocusLockSequencer.ACTION_LOCK) {
            lockFocusNow();
        } else if (action == FocusLockSequencer.ACTION_TRIGGER) {
            if (sendAfTriggerStartOnce()) {
                armFocusLockTimeout();
            } else {
                runFocusLockAction(focusLock.onTriggerFailed());
            }
        }
    }

    /**
     * Freeze the lens where it converged: AF_MODE_OFF + trigger IDLE on
     * the repeating request (and on the bus split's one-shot builder),
     * then the CANCEL that ends any scan still in flight (AN-0214).
     */
    private void lockFocusNow() {
        Logging.d(TAG, "focus converged - locking the lens.");
        if (captureRequestBuilder != null) {
            captureRequestBuilder.set(CaptureRequest.CONTROL_AF_TRIGGER,
                    CameraMetadata.CONTROL_AF_TRIGGER_IDLE);
            captureRequestBuilder.set(CaptureRequest.CONTROL_AF_MODE,
                    CameraMetadata.CONTROL_AF_MODE_OFF);
        }
        if (sessionRunning) {
            updateRepeatingRequest();
        }
        busAfCancelPending = true;
        sendAfCancelOnce();
    }

    /**
     * Forced convergence (AN-0220): one capture in AF_MODE_AUTO with
     * AF_TRIGGER_START - the scan it runs ends in FOCUSED_LOCKED or
     * NOT_FOCUSED_LOCKED, and the sequencer locks on either. False when
     * the camera cannot take it (no AUTO mode, no session).
     */
    private boolean sendAfTriggerStartOnce() {
        if (captureSession == null || cameraDevice == null || surface == null
                || !afModeAvailable(CameraMetadata.CONTROL_AF_MODE_AUTO)) {
            return false;
        }
        try {
            final CaptureRequest.Builder once =
                    cameraDevice.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW);
            once.addTarget(surface);
            once.set(CaptureRequest.CONTROL_AF_MODE,
                    CameraMetadata.CONTROL_AF_MODE_AUTO);
            once.set(CaptureRequest.CONTROL_AF_TRIGGER,
                    CameraMetadata.CONTROL_AF_TRIGGER_START);
            captureSession.capture(once.build(), captureCallback, cameraThreadHandler);
            Logging.d(TAG, "AF trigger START sent in one capture.");
            return true;
        } catch (CameraAccessException | IllegalStateException | IllegalArgumentException e) {
            Logging.w(TAG, "AF trigger START one-shot failed: " + e);
            return false;
        }
    }

    /**
     * Write the active {@link CameraProfile}'s overrides onto the capture
     * request builder. No-op for the default profile. Called after the
     * normal setup so each key it touches is decided.
     */
    private void applyCameraProfile(final CaptureRequest.Builder requestBuilder) {
        final CameraProfile.Mods mods = CameraProfile.modsFor(cameraProfile);
        if (mods == null) {
            return;
        }
        if (mods.oisOff) {
            requestBuilder.set(CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE,
                    CameraMetadata.LENS_OPTICAL_STABILIZATION_MODE_OFF);
        }
        if (mods.eisOff) {
            requestBuilder.set(CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE,
                    CameraMetadata.CONTROL_VIDEO_STABILIZATION_MODE_OFF);
        }
        if (mods.lockFocus) {
            if (afModeAvailable(CameraMetadata.CONTROL_AF_MODE_OFF)) {
                if (focusLock.locked()) {
                    // Converged already - rebuilt requests keep the frozen
                    // lens. The AF trigger CANCEL is NOT set here: it must
                    // not stay in the repeating request - sendAfCancelOnce()
                    // sends it in a single capture.
                    requestBuilder.set(CaptureRequest.CONTROL_AF_TRIGGER,
                            CameraMetadata.CONTROL_AF_TRIGGER_IDLE);
                    requestBuilder.set(CaptureRequest.CONTROL_AF_MODE,
                            CameraMetadata.CONTROL_AF_MODE_OFF);
                } else {
                    // AN-0220: acquire before the lock - an immediate
                    // AF_MODE_OFF freezes wherever the hunt happened to be.
                    // The auto mode chooseFocusMode() picked keeps running;
                    // the sequencer freezes the lens once CONTROL_AF_STATE
                    // reports a converged state.
                    focusLock.engage(SystemClock.uptimeMillis());
                    armFocusLockTimeout();
                }
            } else {
                Logging.w(TAG, "camera profile lock focus: AF_MODE_OFF is not available, "
                        + "focus stays automatic.");
            }
        }
        if (mods.fixZoom) {
            if (useZoomRatio()) {
                requestBuilder.set(CaptureRequest.CONTROL_ZOOM_RATIO, 1.0f);
            } else {
                final Rect activeArray = cameraCharacteristics.get(
                        CameraCharacteristics.SENSOR_INFO_ACTIVE_ARRAY_SIZE);
                if (activeArray != null) {
                    requestBuilder.set(CaptureRequest.SCALER_CROP_REGION,
                            new Rect(activeArray));
                }
            }
        }
    }

    /////////////////////////////////////////////////////////////////// lock zoom (AN-0205)

    /**
     * de_tracker target box for the held lock - normalized [0..1],
     * top-left origin, in the frame-bus image coordinates. May be called
     * from any thread; a headless bus capturer never takes it (its frames
     * ARE the bus and must stay full field of view).
     */
    public static void trackTargetBox(final float x, final float y,
                                      final float w, final float h) {
        final AndruavCameraCapturer target = sActiveProfileTarget;
        if (target != null && !target.busOnly) {
            target.runOnCameraThread(() -> target.onTrackTargetBox(x, y, w, h));
        }
    }

    /** Lock released or track lost - the crop returns to the full frame. */
    public static void trackTargetLost() {
        final AndruavCameraCapturer target = sActiveProfileTarget;
        if (target != null && !target.busOnly) {
            target.runOnCameraThread(target::onTrackTargetLost);
        }
    }

    /** Steering pulse - the driver's ticker calls it while the lock may move. */
    public static void trackTick(final long nowMs) {
        final AndruavCameraCapturer target = sActiveProfileTarget;
        if (target != null && !target.busOnly) {
            target.runOnCameraThread(() -> target.onTrackTick(nowMs));
        }
    }

    /** Creates the controller and maps it onto this session's active array. */
    private void ensureLockZoom() {
        if (lockZoom == null) {
            lockZoom = new LockZoomController();
        }
        if (cameraCharacteristics == null) {
            return;
        }
        final Rect activeArray =
                cameraCharacteristics.get(CameraCharacteristics.SENSOR_INFO_ACTIVE_ARRAY_SIZE);
        if (activeArray == null) {
            return;
        }
        // The crop keeps the stream aspect so the picture is not squeezed.
        final float aspect = captureFormat != null
                ? captureFormat.width / (float) captureFormat.height
                : activeArray.width() / (float) activeArray.height();
        // The frame crop needs no sensor zoom support; FRAME_CROP_MAX_ZOOM
        // keeps the upscaled crop sharp enough. The zoom moves in from
        // the full view instead of jumping (AN-0261).
        lockZoom.setFrame(activeArray.left, activeArray.top,
                activeArray.width(), activeArray.height(), FRAME_CROP_MAX_ZOOM, aspect);
        lockZoom.setSmoothEngage(true);
        lockActiveArray = new Rect(activeArray);
    }

    private void onTrackTargetBox(final float x, final float y,
                                  final float w, final float h) {
        checkIsOnCameraThread();
        // AN-0262: the Demo tab LOCK ZOOM switch - off ignores the boxes
        // for the zoom, and a held zoom returns to the full view
        if (!ap.andruavmiddlelibrary.preference.Preference.isLockZoomEnabled(null)) {
            if (lockZoom != null && lockZoom.zoomed()) {
                onTrackTargetLost();
            }
            return;
        }
        ensureLockZoom();
        lockZoom.onTargetBox(x, y, w, h, System.nanoTime() / 1000000L);
        onTrackTick(System.nanoTime() / 1000000L);
    }

    private void onTrackTargetLost() {
        checkIsOnCameraThread();
        if (lockZoom == null) {
            return;
        }
        lockZoom.onTargetLost();
        onTrackTick(System.nanoTime() / 1000000L);
    }

    private void onTrackTick(final long nowMs) {
        checkIsOnCameraThread();
        if (lockZoom == null) {
            return;
        }
        final int[] crop = lockZoom.tick(nowMs);
        setLockCropOnCameraThread(lockZoom.zoomed()
                ? new Rect(crop[0], crop[1], crop[2], crop[3]) : null);
    }

    /**
     * Stores the steered crop for the stream frames. The camera request
     * changes only when the lock engages or releases (the zoom ratio is
     * pinned to 1x while it drives), not on every steering step.
     */
    private void setLockCropOnCameraThread(final Rect crop) {
        checkIsOnCameraThread();
        if (crop == null ? lockCrop == null : crop.equals(lockCrop)) {
            return;
        }
        final boolean wasEngaged = lockCropEngaged();
        final boolean logged = (lockCrop == null) != (crop == null);
        lockCrop = crop == null ? null : new Rect(crop);
        if (logged) {
            Logging.d(TAG, "lock crop: " + (lockCrop == null ? "released" : "engaged " + lockCrop));
        }
        refreshFrameCrop();
        if (wasEngaged == lockCropEngaged()) {
            return;
        }
        if (!sessionRunning || captureRequestBuilder == null) {
            // Stored only - the next session applies it at configure.
            return;
        }
        applyZoom(captureRequestBuilder);
        updateRepeatingRequest();
    }

    /** Publishes the crop the texture thread cuts from each stream frame. */
    private void refreshFrameCrop() {
        frameCrop = lockCropEngaged()
                ? new int[] {lockCrop.left, lockCrop.top, lockCrop.right, lockCrop.bottom}
                : null;
    }

    /**
     * AN-0261: the stream frame cut to the lock crop, scaled back to the
     * frame size so the encoder keeps its resolution; null when the crop
     * covers the frame. A texture crop is a matrix change, no copy.
     */
    private static VideoFrame cropToLock(final VideoFrame frame, final int[] crop,
                                         final Rect array, final boolean mirrorX) {
        if (crop == null || array == null) {
            return null;
        }
        final VideoFrame.Buffer buffer = frame.getBuffer();
        final int width = buffer.getWidth();
        final int height = buffer.getHeight();
        final int[] cut = FrameCropMath.bufferCrop(array.left, array.top,
                array.width(), array.height(), crop[0], crop[1], crop[2], crop[3],
                width, height, mirrorX);
        if (cut == null) {
            return null;
        }
        return new VideoFrame(buffer.cropAndScale(cut[0], cut[1], cut[2], cut[3], width, height),
                frame.getRotation(), frame.getTimestampNs());
    }

    /**
     * The stream's repeating request: TEMPLATE_RECORD with the standard
     * keys, the texture/YUV surface, and the frame-bus surface too unless
     * the lock zoom split it away. Returns null when the device refuses
     * the build - callers keep the previous request then.
     */
    private CaptureRequest.Builder newStreamRequestBuilder(final boolean includeBusTarget) {
        try {
            final CaptureRequest.Builder builder =
                    cameraDevice.createCaptureRequest(CameraDevice.TEMPLATE_RECORD);
            builder.set(CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE,
                    new Range<>(captureFormat.framerate.min / fpsUnitFactor,
                            captureFormat.framerate.max / fpsUnitFactor));
            builder.set(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_ON);
            builder.set(CaptureRequest.CONTROL_AE_LOCK, false);
            applyFlashMode(builder);
            applyZoom(builder);
            chooseStabilizationMode(builder);
            chooseFocusMode(builder);
            applyCameraProfile(builder);
            builder.addTarget(surface);
            if (includeBusTarget && busStreamInSession && busImageReader != null) {
                builder.addTarget(busImageReader.getSurface());
            }
            return builder;
        } catch (CameraAccessException | IllegalStateException e) {
            Logging.e(TAG, "newStreamRequestBuilder: " + e);
            return null;
        }
    }

    /////////////////////////////////////////////////////////////////// camera session

    private void openCameraSession(final int width, final int height, final int framerate) {
        checkIsOnCameraThread();
        if (sessionRunning || sessionOpening) {
            Logging.w(TAG, "openCameraSession: session already running or opening.");
            return;
        }
        sessionOpening = true;
        openInUseRetries = 0;
        if (busOnly) {
            sBusOnlyInstance = this;
            if (sStreamClaims.get() > 0) {
                // A stream session holds or wants the camera - the bus
                // stays yielded instead of competing for the device; the
                // stream's stopInternal() schedules its resume (AN-0219).
                sessionOpening = false;
                yieldedForStream = true;
                Logging.d(TAG, "frame bus open skipped - a stream session holds the camera.");
                return;
            }
        }

        cameraId = resolveCameraId();
        if (cameraId == null) {
            reportError("No usable camera found.");
            return;
        }
        if (!busOnly) {
            // Claimed once the id is known so sStreamClaimedIds records
            // which camera the stream holds (AN-0221).
            claimStream();
        }

        try {
            cameraCharacteristics = cameraManager.getCameraCharacteristics(cameraId);
        } catch (CameraAccessException e) {
            reportError("getCameraCharacteristics(): " + e.getMessage());
            return;
        }

        sensorOrientationDegrees = cameraCharacteristics.get(CameraCharacteristics.SENSOR_ORIENTATION);
        cameraFrontFacing = cameraCharacteristics.get(CameraCharacteristics.LENS_FACING)
                == CameraMetadata.LENS_FACING_FRONT;
        final Float maxZoom = cameraCharacteristics.get(CameraCharacteristics.SCALER_AVAILABLE_MAX_DIGITAL_ZOOM);
        zoomMax = maxZoom == null ? 0.0f : maxZoom;
        zoomRatioRange = Build.VERSION.SDK_INT >= Build.VERSION_CODES.R
                ? cameraCharacteristics.get(CameraCharacteristics.CONTROL_ZOOM_RATIO_RANGE)
                : null;
        if (cameraFrontFacing) {
            flashMode = AndruavCameraControl.FLASH_DISABLED;
        }
        if (eventsListener != null) {
            eventsListener.onCameraFlashChanged(flashMode);
        }

        // AN-0223: the session opens at the request scaled by the memory
        // level - the recorded request stays untouched so a recovered
        // level reopens at the full size.
        final int[] eff = MemoryPressurePolicy.captureSize(width, height, sMemoryLevel);
        sessionWidth = eff[0];
        sessionHeight = eff[1];
        if (eff[0] != width || eff[1] != height) {
            Logging.w(TAG, "memory pressure " + MemoryPressurePolicy.name(sMemoryLevel)
                    + " - capture " + width + "x" + height + " opens at "
                    + eff[0] + "x" + eff[1]);
        }
        if (!findCaptureFormat(eff[0], eff[1], framerate)) {
            reportError("No supported capture formats.");
            return;
        }
        ensureLockZoom();

        openCamera();
    }

    private boolean findCaptureFormat(final int width, final int height, final int framerate) {
        final Range<Integer>[] fpsRanges =
                cameraCharacteristics.get(CameraCharacteristics.CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES);
        if (fpsRanges == null || fpsRanges.length == 0) {
            return false;
        }
        // Camera2 fps ranges are in fps, except old Tegra2-based devices which
        // report them x1000 - same normalization as the fork's Camera2Enumerator.
        fpsUnitFactor = fpsRanges[0].getUpper() < 1000 ? 1000 : 1;
        final List<CaptureFormat.FramerateRange> framerateRanges = new ArrayList<>();
        for (final Range<Integer> range : fpsRanges) {
            framerateRanges.add(new CaptureFormat.FramerateRange(
                    range.getLower() * fpsUnitFactor, range.getUpper() * fpsUnitFactor));
        }

        final StreamConfigurationMap streamMap =
                cameraCharacteristics.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP);
        if (streamMap == null) {
            return false;
        }
        final android.util.Size[] nativeSizes = streamMap.getOutputSizes(android.graphics.SurfaceTexture.class);
        if (nativeSizes == null || nativeSizes.length == 0) {
            return false;
        }
        final List<Size> sizes = new ArrayList<>(nativeSizes.length);
        for (final android.util.Size size : nativeSizes) {
            sizes.add(new Size(size.getWidth(), size.getHeight()));
        }
        Logging.d(TAG, "Available preview sizes: " + sizes);
        Logging.d(TAG, "Available fps ranges: " + framerateRanges);

        final CaptureFormat.FramerateRange bestFpsRange =
                CameraEnumerationAndroid.getClosestSupportedFramerateRange(framerateRanges, framerate);
        final Size bestSize =
                CameraEnumerationAndroid.getClosestSupportedSize(sizes, width, height);
        captureFormat = new CaptureFormat(bestSize.width, bestSize.height, bestFpsRange);
        Logging.d(TAG, "Using capture format: " + captureFormat);
        return true;
    }

    @SuppressLint("MissingPermission")
    private void openCamera() {
        checkIsOnCameraThread();
        Logging.d(TAG, "Opening camera " + cameraId);
        if (!busOnly) {
            // One shared camera (D5): a running headless bus capturer
            // yields so the stream session can open. yieldForStream()
            // waits for its device close first - a same-uid open while
            // it still holds the camera evicts its session instead of
            // failing CAMERA_IN_USE (AN-0219). The retry below covers
            // any residue.
            final AndruavCameraCapturer busOwner = sBusOnlyInstance;
            if (busOwner != null && busOwner != this && busOwner.isSessionActive()) {
                busOwner.yieldForStream();
            }
        }
        if (eventsListener != null) {
            eventsListener.onCameraOpening(cameraId);
        }
        try {
            cameraManager.openCamera(cameraId,
                    new CameraStateCallback(++cameraOpenGeneration), cameraThreadHandler);
        } catch (CameraAccessException e) {
            if (e.getReason() == CameraAccessException.CAMERA_IN_USE && retryOpenInUse()) {
                return;
            }
            reportError("Failed to open camera: " + e);
        } catch (IllegalArgumentException | SecurityException e) {
            reportError("Failed to open camera: " + e);
        }
    }

    /**
     * Camera2 denies an open while another client still holds the device
     * (the yielding bus capturer, a headless still capture). Retry a few
     * times on the camera thread before giving up.
     * @return true when a retry was scheduled.
     */
    private boolean retryOpenInUse() {
        if (openInUseRetries >= CAMERA_IN_USE_RETRY_MAX) {
            return false;
        }
        ++openInUseRetries;
        Logging.d(TAG, "camera in use - retrying open (" + openInUseRetries + ")");
        final int generation = cameraOpenGeneration;
        cameraThreadHandler.postDelayed(() -> {
            if (sessionOpening && generation >= staleCameraOpenGeneration) {
                openCamera();
            }
        }, CAMERA_IN_USE_RETRY_MS);
        return true;
    }

    private boolean isSessionActive() {
        return sessionRunning || sessionOpening;
    }

    /**
     * Stream-side claim on the one shared camera (AN-0219): held from a
     * session's open until stopInternal, so the headless bus never opens
     * (or resumes) into a live or starting stream session. Also records
     * the claimed camera id so a headless still can refuse it (AN-0221).
     * Camera thread only, once resolveCameraId() set cameraId.
     */
    private void claimStream() {
        if (!streamClaimed) {
            streamClaimed = true;
            claimedCameraId = cameraId;
            sStreamClaims.incrementAndGet();
            sStreamCaptureClaims.incrementAndGet();
            synchronized (sStreamClaimedIds) {
                final Integer count = sStreamClaimedIds.get(claimedCameraId);
                sStreamClaimedIds.put(claimedCameraId, count == null ? 1 : count + 1);
            }
        }
    }

    private void releaseStream() {
        if (streamClaimed) {
            streamClaimed = false;
            sStreamClaims.decrementAndGet();
            sStreamCaptureClaims.decrementAndGet();
            synchronized (sStreamClaimedIds) {
                final Integer count = sStreamClaimedIds.get(claimedCameraId);
                if (count != null) {
                    if (count <= 1) {
                        sStreamClaimedIds.remove(claimedCameraId);
                    } else {
                        sStreamClaimedIds.put(claimedCameraId, count - 1);
                    }
                }
            }
            claimedCameraId = null;
        }
    }

    /**
     * Bus-only capturer: a WebRTC session wants the camera - stop our
     * session and remember to resume it once the stream lets go
     * ({@link #scheduleResume}). The frame bus itself keeps running;
     * the stream's second output feeds it in the meantime.
     *
     * Called on the stream capturer's camera thread; blocks until the
     * bus's device close is confirmed by onClosed (bounded by
     * BUS_YIELD_WAIT_MS) so the stream's openCamera() cannot evict the
     * bus session (AN-0219).
     */
    private void yieldForStream() {
        final CountDownLatch done = new CountDownLatch(1);
        yieldLatches.add(done);
        runOnCameraThread(() -> {
            ++yieldGeneration;
            yieldedForStream = true;
            final boolean deviceHeld = cameraDevice != null;
            if (sessionRunning || sessionOpening || deviceHeld) {
                Logging.d(TAG, "frame bus yields the camera to a stream or still session.");
                stopInternal();
            }
            if (!deviceHeld) {
                // No device was held: no onClosed comes for this yield.
                yieldLatches.remove(done);
                done.countDown();
            }
        });
        try {
            if (!done.await(BUS_YIELD_WAIT_MS, TimeUnit.MILLISECONDS)) {
                Logging.w(TAG, "frame bus yield did not settle - opening anyway.");
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    /** Called on the streaming capturer's stop: re-open the bus camera. */
    private void scheduleResume() {
        if (cameraThreadHandler == null) {
            return;
        }
        final int generation = yieldGeneration;
        cameraThreadHandler.postDelayed(() -> {
            if (generation != yieldGeneration) {
                return;   // a newer yield superseded this resume
            }
            if (DualStreamPolicy.shouldResumeBus(yieldedForStream, wantsCapture,
                    sessionRunning, sessionOpening, sStreamClaims.get())) {
                yieldedForStream = false;
                Logging.d(TAG, "frame bus resumes the camera.");
                openCameraSession(requestedWidth, requestedHeight, requestedFps);
            }
        }, BUS_RESUME_DELAY_MS);
    }

    /**
     * Held by a headless still capture between {@link #beginStillCapture}
     * and {@link #endStillCapture} - opaque to the caller.
     */
    public static final class StillCaptureLease {
        private final AndruavCameraCapturer busOwner;

        private StillCaptureLease(final AndruavCameraCapturer busOwner) {
            this.busOwner = busOwner;
        }
    }

    /**
     * One-shared-camera arbitration for a headless still (AN-0221), the
     * same rule the stream open applies: a direct openCamera while the
     * bus or a stream session holds the device evicts that session.
     * Returns null when a stream session claims this camera - the caller
     * reports a clear error instead of opening it. Otherwise the call
     * borrows the stream-claim counter (the bus's resume gate stays
     * closed while it is up), makes the headless bus capturer yield the
     * device, and hands back the lease to end after the still's device
     * close.
     */
    public static StillCaptureLease beginStillCapture(final String cameraId) {
        synchronized (sStreamClaimedIds) {
            if (!DualStreamPolicy.stillMayOpenCamera(sStreamClaimedIds.containsKey(cameraId))) {
                return null;
            }
            sStreamClaims.incrementAndGet();
        }
        final AndruavCameraCapturer busOwner = sBusOnlyInstance;
        if (busOwner != null
                && DualStreamPolicy.busYieldsForStill(
                        busOwner.isSessionActive(), busOwner.cameraId, cameraId)) {
            busOwner.yieldForStream();
        }
        return new StillCaptureLease(busOwner);
    }

    /**
     * Drops the still's borrowed claim and schedules the bus resume.
     * Call once the still's camera device is closed.
     */
    public static void endStillCapture(final StillCaptureLease lease) {
        if (lease == null) {
            return;
        }
        sStreamClaims.decrementAndGet();
        if (lease.busOwner != null) {
            lease.busOwner.scheduleResume();
        }
    }

    private final class CameraStateCallback extends CameraDevice.StateCallback {
        private final int openGeneration;

        CameraStateCallback(final int openGeneration) {
            this.openGeneration = openGeneration;
        }

        @Override
        public void onOpened(final CameraDevice camera) {
            checkIsOnCameraThread();
            if (openGeneration <= staleCameraOpenGeneration) {
                // stopInternal() superseded this open while it was in flight -
                // drop the device instead of wiring a session behind a capturer
                // that already reported onCapturerStopped().
                Logging.d(TAG, "onOpened from a stopped camera open - closing it.");
                camera.close();
                return;
            }
            Logging.d(TAG, "Camera opened.");
            cameraDevice = camera;
            openSessionSurfaces(openGeneration);
        }

        @Override
        public void onDisconnected(final CameraDevice camera) {
            checkIsOnCameraThread();
            if (camera != cameraDevice
                    && !(sessionOpening && openGeneration > staleCameraOpenGeneration)) {
                // Stale callback from the pre-switch device - ignore it.
                Logging.d(TAG, "onDisconnected from a closed camera device.");
                return;
            }
            if (cameraDevice == null) {
                // The open this callback belongs to was still in flight -
                // the device was never adopted, so release it here or the
                // failed open leaks it.
                camera.close();
            }
            Logging.w(TAG, "Camera disconnected.");
            failPendingSwitch("Camera disconnected.");
            final boolean wasRunning = sessionRunning;
            final boolean wasOpening = sessionOpening;
            stopInternal();
            if (capturerObserver != null) {
                if (wasRunning) {
                    capturerObserver.onCapturerStopped();
                } else if (wasOpening) {
                    capturerObserver.onCapturerStarted(false);
                }
            }
            if (eventsListener != null) {
                eventsListener.onCameraDisconnected();
            }
            if (DualStreamPolicy.resumeAfterDisconnect(busOnly, wantsCapture)) {
                // Camera2StillCapture or another app took the camera: the
                // headless bus reopens it once the device is free again.
                yieldedForStream = true;
                scheduleResume();
            }
        }

        @Override
        public void onError(final CameraDevice camera, final int errorCode) {
            checkIsOnCameraThread();
            if (camera != cameraDevice
                    && !(sessionOpening && openGeneration > staleCameraOpenGeneration)) {
                Logging.d(TAG, "onError from a closed camera device.");
                return;
            }
            if (cameraDevice == null) {
                // In-flight open that never adopted the device - release it
                // before the error path clears sessionOpening.
                camera.close();
                if (errorCode == CameraDevice.StateCallback.ERROR_CAMERA_IN_USE
                        && retryOpenInUse()) {
                    return;
                }
            }
            reportError(cameraErrorDescription(errorCode));
        }

        @Override
        public void onClosed(final CameraDevice camera) {
            checkIsOnCameraThread();
            // The device is fully released - wake any stream capturer
            // waiting in yieldForStream() before opening the camera.
            for (final CountDownLatch latch : yieldLatches) {
                latch.countDown();
            }
            yieldLatches.clear();
            if (openGeneration <= staleCameraOpenGeneration) {
                // A superseded open's device closing must not fire the
                // listener during the cameraDevice==null window.
                Logging.d(TAG, "onClosed from a superseded camera open.");
                return;
            }
            if (camera != cameraDevice && cameraDevice != null) {
                Logging.d(TAG, "onClosed from a stale camera device.");
                return;
            }
            Logging.d(TAG, "Camera device closed.");
            if (eventsListener != null) {
                eventsListener.onCameraClosed();
            }
        }
    }

    /**
     * Build the session output surfaces and ask for a capture session.
     * The single-YUV shape serves WebRTC frames (NV21Buffer) and the
     * frame bus from one ImageReader; the normal shape adds a second
     * ImageReader at bus size next to the texture surface (AN-0197).
     * Called on the camera thread with cameraDevice set.
     */
    private void openSessionSurfaces(final int openGeneration) {
        // The consumer's profile outlives capturers: a new bus session
        // applies it. A stream session does not - its lens-level mods
        // belong to the headless feed, not the user's video (AN-0222).
        final int wantedProfile = DualStreamPolicy.busProfileAppliesToSession(busOnly)
                ? CameraProfileHolder.requested() : CameraProfile.DEFAULT;
        if (wantedProfile != cameraProfile) {
            Logging.d(TAG, "new session applies camera profile " + wantedProfile);
            cameraProfile = wantedProfile;
        }
        final FrameBusSink sink = frameBusSink;
        final boolean busActive = sink != null && sink.isActive()
                && MemoryPressurePolicy.busStreamAllowed(sMemoryLevel);
        final Integer hardwareLevel = cameraCharacteristics.get(
                CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL);
        final boolean legacyHardware = hardwareLevel != null
                && hardwareLevel == CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL_LEGACY;
        sessionYuvPath = DualStreamPolicy.useSingleYuvSession(
                useYuvCapturePath || sessionYuvFallback, busOnly, busActive, legacyHardware);
        if (sessionYuvPath && !useYuvCapturePath && !sessionYuvFallback && !busOnly && busActive && legacyHardware) {
            Logging.w(TAG, "LEGACY camera: frame bus uses the single YUV path.");
        }

        final List<Surface> surfaces = new ArrayList<>(2);
        final Surface captureSurface;
        if (sessionYuvPath) {
            imageReader = ImageReader.newInstance(captureFormat.width, captureFormat.height,
                    ImageFormat.YUV_420_888, 2);
            imageReader.setOnImageAvailableListener(yuvFrameListener, cameraThreadHandler);
            captureSurface = imageReader.getSurface();
            busStreamInSession = false;
        } else {
            surfaceTextureHelper.setTextureSize(captureFormat.width, captureFormat.height);
            captureSurface = new Surface(surfaceTextureHelper.getSurfaceTexture());
        }
        surfaces.add(captureSurface);
        if (!sessionYuvPath && sink != null && sink.isActive()
                && !MemoryPressurePolicy.busStreamAllowed(sMemoryLevel)) {
            Logging.w(TAG, "memory pressure critical - session drops the frame-bus output.");
        }
        if (!sessionYuvPath && busActive) {
            final int busWidth = sink.busWidth() > 0 ? sink.busWidth() : captureFormat.width;
            final int busHeight = sink.busHeight() > 0 ? sink.busHeight() : captureFormat.height;
            busImageReader = ImageReader.newInstance(busWidth, busHeight,
                    ImageFormat.YUV_420_888, 2);
            busImageReader.setOnImageAvailableListener(busFrameListener, cameraThreadHandler);
            surfaces.add(busImageReader.getSurface());
            busStreamInSession = true;
            Logging.d(TAG, "frame bus output: " + busWidth + "x" + busHeight);
        }
        surface = captureSurface;
        try {
            cameraDevice.createCaptureSession(surfaces,
                    new CaptureSessionStateCallback(openGeneration), cameraThreadHandler);
        } catch (CameraAccessException e) {
            reportError("Failed to create capture session. " + e);
        }
    }

    /**
     * onConfigureFailed fallback (AN-0197): a session that carried the
     * frame-bus second stream retries once as the single-YUV session -
     * LEGACY-level phones refuse the extra stream, and the YUV path
     * still feeds both WebRTC frames and the bus.
     * @return true when a fallback configure was requested.
     */
    private boolean retrySessionAsYuv(final int openGeneration) {
        if (!DualStreamPolicy.retryAsYuv(busStreamInSession) || cameraDevice == null) {
            return false;
        }
        Logging.w(TAG, "capture session with frame-bus stream refused - "
                + "falling back to the single YUV path.");
        busStreamInSession = false;
        sessionYuvFallback = true;   // this session only, not the whole process
        sessionYuvPath = true;
        if (busImageReader != null) {
            busImageReader.close();
            busImageReader = null;
        }
        imageReader = ImageReader.newInstance(captureFormat.width, captureFormat.height,
                ImageFormat.YUV_420_888, 2);
        imageReader.setOnImageAvailableListener(yuvFrameListener, cameraThreadHandler);
        if (surface != null) {
            surface.release();
        }
        surface = imageReader.getSurface();
        try {
            cameraDevice.createCaptureSession(Collections.singletonList(surface),
                    new CaptureSessionStateCallback(openGeneration), cameraThreadHandler);
        } catch (CameraAccessException | IllegalStateException e) {
            reportError("Failed to create capture session. " + e);
        }
        return true;
    }

    private final class CaptureSessionStateCallback extends CameraCaptureSession.StateCallback {
        private final int openGeneration;

        CaptureSessionStateCallback(final int openGeneration) {
            this.openGeneration = openGeneration;
        }

        @Override
        public void onConfigured(final CameraCaptureSession session) {
            checkIsOnCameraThread();
            Logging.d(TAG, "Camera capture session configured.");
            if (openGeneration <= staleCameraOpenGeneration || cameraDevice == null) {
                // A stop superseded this open before configure finished (the
                // camera device may already be closed and nulled) - drop the
                // session instead of starting capture / reporting started.
                session.close();
                return;
            }
            captureSession = session;
            // The frame bus always rides the stream request; a lock held
            // before this session opened is cut from the frames (AN-0261).
            captureRequestBuilder = newStreamRequestBuilder(true);
            if (captureRequestBuilder == null) {
                reportError("Failed to build capture request.");
                return;
            }
            try {
                session.setRepeatingRequest(captureRequestBuilder.build(), captureCallback, cameraThreadHandler);
            } catch (CameraAccessException | IllegalStateException e) {
                reportError("Failed to start capture request. " + e);
                return;
            }

            sessionOpening = false;
            sessionRunning = true;
            sActiveProfileTarget = AndruavCameraCapturer.this;
            sendAfCancelOnce();
            firstFrameReported = false;
            if (!sessionYuvPath) {
                startFrameListening();
            }
            framesSinceLastCheck = 0;
            freezePeriodCount = 0;
            freezeReported = false;
            cameraThreadHandler.postDelayed(freezeWatchdogRunnable, CAMERA_OBSERVER_PERIOD_MS);
            if (capturerObserver != null) {
                capturerObserver.onCapturerStarted(true);
            }
            finishPendingSwitch();
            Logging.d(TAG, "Camera device successfully started.");
        }

        @Override
        public void onConfigureFailed(final CameraCaptureSession session) {
            checkIsOnCameraThread();
            session.close();
            if (openGeneration <= staleCameraOpenGeneration) {
                // Aborted by a stop while configuring - not an error.
                return;
            }
            if (retrySessionAsYuv(openGeneration)) {
                return;
            }
            reportError("Failed to configure capture session.");
        }
    }

    private final CameraCaptureSession.CaptureCallback captureCallback =
            new CameraCaptureSession.CaptureCallback() {
        @Override
        public void onCaptureFailed(final CameraCaptureSession session, final CaptureRequest request,
                                    final CaptureFailure failure) {
            Logging.d(TAG, "Capture failed: " + failure);
        }

        @Override
        public void onCaptureCompleted(final CameraCaptureSession session,
                                       final CaptureRequest request,
                                       final TotalCaptureResult result) {
            final Integer afState = result.get(CaptureResult.CONTROL_AF_STATE);
            if (afState != null) {
                runFocusLockAction(focusLock.onAfState(afState));
            }
        }
    };

    // Camera observer - monitors the framerate like the fork's
    // CameraStatistics. Fires onCameraFreezed once, then stops.
    private final Runnable freezeWatchdogRunnable = new Runnable() {
        @Override
        public void run() {
            checkIsOnCameraThread();
            if (!sessionRunning) {
                return;
            }
            if (framesSinceLastCheck == 0) {
                ++freezePeriodCount;
                if (CAMERA_OBSERVER_PERIOD_MS * freezePeriodCount >= CAMERA_FREEZE_REPORT_TIMOUT_MS
                        && !freezeReported) {
                    freezeReported = true;
                    Logging.e(TAG, "Camera freezed.");
                    if (eventsListener != null) {
                        eventsListener.onCameraFreezed(
                                surfaceTextureHelper != null && surfaceTextureHelper.isTextureInUse()
                                        ? "Camera failure. Client must return video buffers."
                                        : "Camera failure.");
                    }
                    return;
                }
            } else {
                freezePeriodCount = 0;
            }
            framesSinceLastCheck = 0;
            cameraThreadHandler.postDelayed(this, CAMERA_OBSERVER_PERIOD_MS);
        }
    };

    private void startFrameListening() {
        surfaceTextureHelper.startListening(frame -> {
            checkIsOnCameraThread();
            if (!sessionRunning) {
                return;
            }
            ++framesSinceLastCheck;
            if (!firstFrameReported) {
                firstFrameReported = true;
                if (eventsListener != null) {
                    eventsListener.onFirstFrameAvailable();
                }
            }
            final VideoFrame modifiedFrame = new VideoFrame(
                    createTextureBufferWithModifiedTransformMatrix(
                            (TextureBufferImpl) frame.getBuffer(),
                            cameraFrontFacing, -sensorOrientationDegrees),
                    getFrameOrientation(), frame.getTimestampNs());
            // DE-0276: de_camera overlay - burn the shape store into the
            // frames that reach the encoder (the frame bus keeps clean
            // pixels; only this stream path is composited).
            VideoFrame delivered = modifiedFrame;
            if (!OverlayShapeStore.isEmpty()) {
                if (overlayComposer == null) {
                    overlayComposer = new OverlayGlComposer();
                }
                final List<OverlayShapeStore.Shape> shapes = OverlayShapeStore.snapshot();
                final VideoFrame overlaid = overlayComposer.compose(modifiedFrame, shapes);
                if (overlaid != null) {
                    delivered = overlaid;
                    OverlayDiag.log("texture composed", shapes.size() + " shapes "
                            + modifiedFrame.getBuffer().getWidth() + "x"
                            + modifiedFrame.getBuffer().getHeight());
                }
            } else {
                OverlayDiag.log("store empty", "texture stream frame without shapes");
            }
            // AN-0261: the lock zoom is cut here, after the overlay, so the
            // boxes stay on the target; the frame bus already has the full view.
            final VideoFrame zoomed = cropToLock(delivered, frameCrop, lockActiveArray,
                    cameraFrontFacing);
            final VideoFrame out = zoomed != null ? zoomed : delivered;
            capturerObserver.onFrameCaptured(out);
            if (out != delivered) {
                out.release();
            }
            delivered.release();
            if (delivered != modifiedFrame) {
                modifiedFrame.release();
            }
        });
    }

    // YUV fallback path (E1j): ImageReader frames -> NV21Buffer -> VideoFrame.
    // Front-camera mirror is not expressible in an NV21 buffer, so the mirror
    // is dropped on this path (rotation still reported on the VideoFrame).
    private final ImageReader.OnImageAvailableListener yuvFrameListener =
            new ImageReader.OnImageAvailableListener() {
        @Override
        public void onImageAvailable(final ImageReader reader) {
        checkIsOnCameraThread();
        if (!sessionRunning) {
            return;
        }
        try (Image image = reader.acquireLatestImage()) {
            if (image == null) {
                return;
            }
            ++framesSinceLastCheck;
            if (!firstFrameReported) {
                firstFrameReported = true;
                if (eventsListener != null) {
                    eventsListener.onFirstFrameAvailable();
                }
            }
            final int width = image.getWidth();
            final int height = image.getHeight();
            if (nv21Data == null || nv21Data.length != width * height * 3 / 2) {
                nv21Data = new byte[width * height * 3 / 2];
            }
            yuv420ToNv21(image, nv21Data);
            final FrameBusSink sink = frameBusSink;
            if (sink != null && sink.isActive()) {
                // The shared NV21 copy feeds the frame bus too - the bus
                // follows the capture size on the single-YUV path.
                sink.writeFrame(nv21Data, width, height, busTimestampUsec(image));
            }
            if (capturerObserver != null) {
                // DE-0276: the bus copy was already written above, so the
                // overlay lands only on the stream frames.
                if (!OverlayShapeStore.isEmpty()) {
                    if (overlayBitmap == null || overlayBitmap.getWidth() != width
                            || overlayBitmap.getHeight() != height) {
                        overlayBitmap = android.graphics.Bitmap.createBitmap(
                                width, height, android.graphics.Bitmap.Config.ARGB_8888);
                        overlayPixels = new int[width * height];
                    }
                    overlayBitmap.eraseColor(0);
                    OverlayCanvasRenderer.render(OverlayShapeStore.snapshot(), overlayBitmap);
                    overlayBitmap.getPixels(overlayPixels, 0, width, 0, 0, width, height);
                    Nv21OverlayBlender.blend(overlayPixels, nv21Data, width, height);
                    OverlayDiag.log("yuv blended", OverlayShapeStore.snapshot().size()
                            + " shapes " + width + "x" + height);
                } else {
                    OverlayDiag.log("store empty", "yuv stream frame without shapes");
                }
                final VideoFrame frame = new VideoFrame(
                        new NV21Buffer(nv21Data, width, height, null),
                        getFrameOrientation(), image.getTimestamp());
                capturerObserver.onFrameCaptured(frame);
                frame.release();
            }
        } catch (IllegalStateException e) {
            Logging.e(TAG, "yuvFrameListener: " + e);
        }
        }
    };

    // Frame-bus second output (AN-0197): a dedicated ImageReader at bus
    // size next to the texture surface. Frames feed only the ring;
    // they also count as camera activity for the freeze watchdog.
    private final ImageReader.OnImageAvailableListener busFrameListener =
            new ImageReader.OnImageAvailableListener() {
        @Override
        public void onImageAvailable(final ImageReader reader) {
        checkIsOnCameraThread();
        if (!sessionRunning) {
            return;
        }
        try (Image image = reader.acquireLatestImage()) {
            if (image == null) {
                return;
            }
            ++framesSinceLastCheck;
            feedBus(image);
        } catch (IllegalStateException e) {
            Logging.e(TAG, "busFrameListener: " + e);
        }
        }
    };

    /** YUV_420_888 image -> NV21 -> the installed frame-bus sink. */
    private void feedBus(final Image image) {
        final FrameBusSink sink = frameBusSink;
        if (sink == null || !sink.isActive()) {
            return;
        }
        final int width = image.getWidth();
        final int height = image.getHeight();
        if (busNv21Data == null || busNv21Data.length != Nv21Copy.nv21Length(width, height)) {
            busNv21Data = new byte[Nv21Copy.nv21Length(width, height)];
        }
        yuv420ToNv21(image, busNv21Data);
        sink.writeFrame(busNv21Data, width, height, busTimestampUsec(image));
    }

    /** Image timestamp as CLOCK_MONOTONIC us - the frame-bus tm_capture clock. */
    private long busTimestampUsec(final Image image) {
        boolean boottime = false;
        if (cameraCharacteristics != null) {
            final Integer source = cameraCharacteristics.get(
                    CameraCharacteristics.SENSOR_INFO_TIMESTAMP_SOURCE);
            boottime = source != null
                    && source == CameraMetadata.SENSOR_INFO_TIMESTAMP_SOURCE_REALTIME;
        }
        return FrameClock.toMonotonicUsec(image.getTimestamp(), boottime,
                android.os.SystemClock.elapsedRealtimeNanos(), System.nanoTime());
    }

    private static void yuv420ToNv21(final Image image, final byte[] nv21) {
        final Image.Plane[] planes = image.getPlanes();
        Nv21Copy.copy(planes[0].getBuffer(), planes[0].getRowStride(), planes[0].getPixelStride(),
                planes[1].getBuffer(), planes[1].getRowStride(), planes[1].getPixelStride(),
                planes[2].getBuffer(), planes[2].getRowStride(), planes[2].getPixelStride(),
                image.getWidth(), image.getHeight(), nv21);
    }

    private void stopInternal() {
        checkIsOnCameraThread();
        // Any openCamera() call still in flight is now stale - its callbacks
        // check this cutoff and drop what the HAL hands them.
        staleCameraOpenGeneration = cameraOpenGeneration;
        sessionOpening = false;
        sessionRunning = false;
        busStreamInSession = false;
        frameCrop = null;
        resetFocusLock();
        if (sActiveProfileTarget == this) {
            sActiveProfileTarget = null;
        }
        cameraThreadHandler.removeCallbacks(freezeWatchdogRunnable);
        if (surfaceTextureHelper != null) {
            surfaceTextureHelper.stopListening();
        }
        if (captureSession != null) {
            captureSession.close();
            captureSession = null;
        }
        captureRequestBuilder = null;
        sessionYuvFallback = false;
        if (imageReader != null) {
            imageReader.close();
            imageReader = null;
        }
        if (busImageReader != null) {
            busImageReader.close();
            busImageReader = null;
        }
        if (surface != null) {
            surface.release();
            surface = null;
        }
        if (overlayComposer != null) {
            overlayComposer.release();
            overlayComposer = null;
        }
        overlayBitmap = null;
        overlayPixels = null;
        if (cameraDevice != null) {
            cameraDevice.close();
            cameraDevice = null;
        }
        if (!busOnly) {
            // A streaming session let the camera go - the bus-only
            // capturer that yielded for it may resume now.
            releaseStream();
            final AndruavCameraCapturer busOwner = sBusOnlyInstance;
            if (busOwner != null && busOwner != this) {
                busOwner.scheduleResume();
            }
        }
    }

    private void reportError(final String error) {
        Logging.e(TAG, "Error: " + error);
        failPendingSwitch(error);
        // A failure before the session ran is a start failure - tell the
        // observer like the fork's CreateSessionCallback.onFailure does.
        final boolean startFailed = !sessionRunning;
        stopInternal();
        if (startFailed && capturerObserver != null) {
            capturerObserver.onCapturerStarted(false);
        }
        if (eventsListener != null) {
            eventsListener.onCameraError(error);
        }
    }

    // Prefers optical stabilization over software stabilization if available.
    // Only enables one of the stabilization modes at a time because having both
    // enabled can cause strange results - same as the fork's Camera2Session.
    private void chooseStabilizationMode(final CaptureRequest.Builder requestBuilder) {
        final int[] availableOpticalStabilization = cameraCharacteristics.get(
                CameraCharacteristics.LENS_INFO_AVAILABLE_OPTICAL_STABILIZATION);
        if (availableOpticalStabilization != null) {
            for (final int mode : availableOpticalStabilization) {
                if (mode == CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE_ON) {
                    requestBuilder.set(CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE,
                            CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE_ON);
                    requestBuilder.set(CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE,
                            CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE_OFF);
                    Logging.d(TAG, "Using optical stabilization.");
                    return;
                }
            }
        }
        // If no optical mode is available, try software.
        final int[] availableVideoStabilization = cameraCharacteristics.get(
                CameraCharacteristics.CONTROL_AVAILABLE_VIDEO_STABILIZATION_MODES);
        if (availableVideoStabilization != null) {
            for (final int mode : availableVideoStabilization) {
                if (mode == CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE_ON) {
                    requestBuilder.set(CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE,
                            CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE_ON);
                    requestBuilder.set(CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE,
                            CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE_OFF);
                    Logging.d(TAG, "Using video stabilization.");
                    return;
                }
            }
        }
        Logging.d(TAG, "Stabilization not available.");
    }

    private void chooseFocusMode(final CaptureRequest.Builder requestBuilder) {
        final int[] availableFocusModes =
                cameraCharacteristics.get(CameraCharacteristics.CONTROL_AF_AVAILABLE_MODES);
        if (availableFocusModes == null) {
            return;
        }
        for (final int mode : availableFocusModes) {
            if (mode == CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_VIDEO) {
                requestBuilder.set(
                        CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_VIDEO);
                Logging.d(TAG, "Using continuous video auto-focus.");
                return;
            }
        }
        Logging.d(TAG, "Auto-focus is not available.");
    }

    private String resolveCameraId() {
        if (cameraId != null) {
            return cameraId;
        }
        cameraIds = orderedCameraIds(context);
        try {
            for (final String id : cameraIds) {
                if (cameraManager.getCameraCharacteristics(id).get(CameraCharacteristics.LENS_FACING)
                        == CameraMetadata.LENS_FACING_BACK) {
                    return id;
                }
            }
            if (!cameraIds.isEmpty()) {
                return cameraIds.get(0);
            }
        } catch (CameraAccessException e) {
            Logging.e(TAG, "resolveCameraId: " + e);
        }
        return null;
    }

    /////////////////////////////////////////////////////////////////// frame helpers

    // Same math as the fork's CameraSession: undo the front-camera mirror and
    // fold the sensor orientation into the texture transform, then report the
    // residual rotation in the VideoFrame.
    private static VideoFrame.TextureBuffer createTextureBufferWithModifiedTransformMatrix(
            final TextureBufferImpl buffer, final boolean mirror, final int rotation) {
        final Matrix transformMatrix = new Matrix();
        transformMatrix.preTranslate(0.5f, 0.5f);
        if (mirror) {
            transformMatrix.preScale(-1f, 1f);
        }
        transformMatrix.preRotate(rotation);
        transformMatrix.preTranslate(-0.5f, -0.5f);
        return buffer.applyTransformMatrix(transformMatrix, buffer.getWidth(), buffer.getHeight());
    }

    private int getDeviceOrientation() {
        if (fixedOrientationDegrees >= 0) {
            return fixedOrientationDegrees;
        }
        final WindowManager wm = (WindowManager) applicationContext.getSystemService(Context.WINDOW_SERVICE);
        switch (wm.getDefaultDisplay().getRotation()) {
            case Surface.ROTATION_90:
                return 90;
            case Surface.ROTATION_180:
                return 180;
            case Surface.ROTATION_270:
                return 270;
            case Surface.ROTATION_0:
            default:
                return 0;
        }
    }

    private int getFrameOrientation() {
        int rotation = getDeviceOrientation();
        if (!cameraFrontFacing) {
            rotation = 360 - rotation;
        }
        return (sensorOrientationDegrees + rotation) % 360;
    }

    private void runOnCameraThread(final Runnable runnable) {
        if (cameraThreadHandler == null) {
            Logging.w(TAG, "runOnCameraThread: not initialized.");
            return;
        }
        if (Thread.currentThread() == cameraThreadHandler.getLooper().getThread()) {
            runnable.run();
        } else {
            cameraThreadHandler.post(runnable);
        }
    }

    private void checkIsOnCameraThread() {
        if (Thread.currentThread() != cameraThreadHandler.getLooper().getThread()) {
            throw new IllegalStateException("Not on camera thread.");
        }
    }

    private static String cameraErrorDescription(final int errorCode) {
        switch (errorCode) {
            case CameraDevice.StateCallback.ERROR_CAMERA_DEVICE:
                return "Camera device has encountered a fatal error.";
            case CameraDevice.StateCallback.ERROR_CAMERA_DISABLED:
                return "Camera device could not be opened due to a device policy.";
            case CameraDevice.StateCallback.ERROR_CAMERA_IN_USE:
                return "Camera device is in use already.";
            case CameraDevice.StateCallback.ERROR_CAMERA_SERVICE:
                return "Camera service has encountered a fatal error.";
            case CameraDevice.StateCallback.ERROR_MAX_CAMERAS_IN_USE:
                return "Camera device could not be opened because there are too many other open camera devices.";
            default:
                return "Unknown camera error: " + errorCode;
        }
    }
}
