package ap.andruav_ap.services.fpv;

import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.net.Uri;
import android.os.Binder;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.PowerManager;

import androidx.core.app.NotificationCompat;

import org.greenrobot.eventbus.EventBus;
import org.greenrobot.eventbus.Subscribe;
import org.json.JSONArray;
import org.json.JSONObject;
import org.webrtc.ContextUtils;
import org.webrtc.MediaStream;
import org.webrtc.SurfaceViewRenderer;
import org.webrtc.VideoFrame;
import org.webrtc.VideoSink;

import java.io.IOException;
import java.nio.ByteBuffer;

import com.andruav.AndruavEngine;
import com.andruav.AndruavFacade;
import com.andruav.AndruavSettings;
import com.andruav.andruavUnit.AndruavUnitBase;
import com.andruav.event.fpv7adath.Event_FPV_CMD;
import com.andruav.event.fpv7adath._7adath_FPVStreamingStatusChanged;
import com.andruav.event.fpv7adath._7adath_StopAndroidCamera;
import com.andruav.notification.PanicFacade;
import com.andruav.uavos.modules.UAVOSConstants;
import com.andruav.uavos.modules.UAVOSModuleCamera;

import ap.andruav_ap.App;
import ap.andruav_ap.DeviceManagerFacade;
import ap.andruav_ap.R;
import ap.andruav_ap.activities.camera.CameraRecorder;
import ap.andruav_ap.activities.camera.Event_RecordVideoStatus;
import ap.andruavmiddlelibrary.Voting;
import ap.andruavmiddlelibrary.com.serenegiant.encoder.MediaVideoEncoder;
import ap.andruavmiddlelibrary.factory.io.FileHelper;
import ap.andruavmiddlelibrary.factory.util.Time_Helper;
import ap.andruavmiddlelibrary.preference.Preference;
import ap.andruavmiddlelibrary.webrtc.IRTCListener;
import ap.andruavmiddlelibrary.webrtc.camera.AndruavCameraCapturer;
import ap.andruavmiddlelibrary.webrtc.camera.AndruavCameraControl;
import ap.andruavmiddlelibrary.webrtc.classes.AndruavVideoFileRenderer;
import ap.andruavmiddlelibrary.webrtc.classes.PeerConnectionManager;
import ap.andruavmiddlelibrary.webrtc.classes.PnPeer;
import ap.andruavmiddlelibrary.webrtc.classes.VSink;
import ap.andruavmiddlelibrary.webrtc.classes.VideoByteRenderer;

/**
 * Owns the WebRTC camera capture/publish pipeline ({@link PeerConnectionManager}) and the local
 * MP4 recorder ({@link CameraRecorder}) independently of any FPV Activity's lifecycle, running as
 * a {@code camera|microphone} foreground service so both survive the screen turning off (e.g. an
 * accidental power-button press against a drone mount) instead of being torn down in Activity
 * onPause() as before. FPVDroneRTCWebCamActivity/FPVModuleRTCWebCamActivity bind to this service
 * only to attach/detach their local-preview SurfaceViewRenderer; they never stop capture directly.
 * Streaming stops only through the {@link _7adath_StopAndroidCamera} event (UI stop button).
 * A remote RemoteCommand_STREAMVIDEO Act:false command closes only that viewer's peer, so the
 * service stays ready for a later join while the camera suspends when no consumer remains.
 */
public class FPVStreamingService extends Service implements IRTCListener, VideoSink, VSink,
        CameraController.StreamingLink {

    /**
     * Distinct from {@code SensorService}'s 120 - both foreground services can run concurrently.
     */
    // AN-0114: shared "DroneEngage unit" notification id
    private static final int FOREGROUND_ID = ap.andruav_ap.Notification.UNIT_NOTIFICATION_ID;
    public static final String EXTRA_AUDIO_ONLY = "ap.andruav_ap.extra.AUDIO_ONLY";
    private static final long AUDIO_ONLY_IDLE_STOP_MS = 10_000;

    private final Handler mHandle = new Handler(Looper.getMainLooper());

    private PeerConnectionManager mPeerConnectionManager;
    /**
     * Remembers the last renderer attached via {@link #attachRenderer}, independent of
     * {@link #mPeerConnectionManager}'s lifetime, so {@link #initRTC()} can restore the local
     * preview on a freshly-created PeerConnectionManager (e.g. after a capture-source switch)
     * without needing a rebind/new onServiceConnected() callback from the Activity.
     */
    private SurfaceViewRenderer mCurrentRenderer;
    private CameraRecorder mcameraRecorder;
    private AndruavVideoFileRenderer mVideoFileRenderer;
    private Uri mVideoFileRendererUri; // scoped storage (API 29+) MediaStore entry backing mVideoFileRenderer
    private VideoByteRenderer mVideoByteRenderer;
    private boolean mRecordVideo = false;

    private PowerManager.WakeLock mWakeLock;

    /**
     * Direct in-process reference for the Activity to attach/detach its SurfaceViewRenderer -
     * EventBus (used for every other command in this app) has no request/response semantics and
     * cannot marshal a View reference, so a minimal Binder is used for this one need only.
     */
    public class LocalBinder extends Binder {
        public FPVStreamingService getService() {
            return FPVStreamingService.this;
        }
    }

    private final LocalBinder mBinder = new LocalBinder();

    @Override
    public IBinder onBind(Intent intent) {
        return mBinder;
    }

    @Override
    public void onCreate() {
        super.onCreate();
        EventBus.getDefault().register(this);
        // App.iFPVStreamingService is already set by App.startFPVStreamingService() (the caller
        // that started us) by the time onCreate() runs, so subscribers re-querying
        // App.isFPVStreamingServiceRunning() now will see the correct "running" state.
        EventBus.getDefault().post(new _7adath_FPVStreamingStatusChanged());
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        // Must promote to foreground with the camera/microphone type before touching the camera -
        // required ordering on API 34.
        final boolean audioOnly = (intent != null)
                && intent.getBooleanExtra(EXTRA_AUDIO_ONLY, false);
        promoteToForeground(audioOnly);
        acquireWakeLock();
        initRTC(audioOnly);
        return START_STICKY;
    }

    private void promoteToForeground(final boolean audioOnly) {
        android.app.Notification notification = new NotificationCompat.Builder(this, ap.andruav_ap.Notification.UNIT_CHANNEL_ID)
                .setContentTitle("DroneEngage unit")
                .setContentText("Streaming camera")
                .setSmallIcon(R.drawable.ic_logo2)
                .setPriority(NotificationCompat.PRIORITY_MIN)
                .setOngoing(true)
                .build();

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            // On Android 14+ the typed startForeground throws ForegroundServiceTypeNotAllowed
            // if the permission backing a passed type isn't granted. Gate each type on its
            // runtime permission so a START_STICKY restart after a partial revocation doesn't
            // crash; fall back to the untyped overload when no type permission is held.
            //
            int cameraType = 0;
            if (checkSelfPermission(android.Manifest.permission.CAMERA) == android.content.pm.PackageManager.PERMISSION_GRANTED) {
                cameraType = ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA;
            }
            int microphoneType = 0;
            if (checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) == android.content.pm.PackageManager.PERMISSION_GRANTED) {
                microphoneType = ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE;
            }
            final int type = (audioOnly ? 0 : cameraType) | microphoneType;
            try {
                if (type != 0) {
                    startForeground(FOREGROUND_ID, notification, type);
                } else {
                    startForeground(FOREGROUND_ID, notification);
                }
            } catch (SecurityException e) {
                AndruavEngine.log().logException("fpv_fgs", e);
                try {
                    if (!audioOnly && (cameraType != 0) && (type != cameraType)) {
                        startForeground(FOREGROUND_ID, notification, cameraType);
                    } else {
                        startForeground(FOREGROUND_ID, notification);
                    }
                } catch (SecurityException e2) {
                    // Both the typed and untyped calls were rejected (e.g. background-start
                    // restriction with no eligible exemption). Give up on this start rather than
                    // let the exception propagate uncaught and kill the process; initRTC() below
                    // will still run and fail safely via its own init() try/catch, and
                    // PanicFacade/stopStreamingAndSelf() clean up the half-started service.
                    AndruavEngine.log().logException("fpv_fgs_fallback", e2);
                }
            }
        } else {
            startForeground(FOREGROUND_ID, notification);
        }
    }

    private void acquireWakeLock() {
        if (mWakeLock != null) return;
        final PowerManager pm = (PowerManager) getSystemService(Context.POWER_SERVICE);
        if (pm == null) return;
        mWakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "andruav:FPVStreamingWakeLock");
        mWakeLock.setReferenceCounted(false);
        // Bounded as a crash-path safety net; the normal release path is explicit (stop funnel/onDestroy).
        mWakeLock.acquire(6 * 60 * 60 * 1000L);
    }

    private void releaseWakeLock() {
        if (mWakeLock != null && mWakeLock.isHeld()) {
            mWakeLock.release();
        }
        mWakeLock = null;
    }

    private void initRTC(final boolean audioOnly) {
        final String streamChannel = CameraController.getInstance().streamChannelKey();
        final String videoChannel = (streamChannel != null) ? streamChannel : AndruavSettings.andruavWe7daBase.PartyID;

        if (mPeerConnectionManager != null) {
            if (!audioOnly && mPeerConnectionManager.isAudioOnly()) {
                promoteToForeground(false);
                if (mPeerConnectionManager.ensureVideoCapture(videoChannel, this)) {
                    CameraController.getInstance().attachStreamingLink(this);
                } else {
                    PanicFacade.cannotStartCamera();
                    Voting.onCameraIssue();
                }
            }
            return;
        }

        ContextUtils.initialize(AndruavEngine.AppContext);

        mPeerConnectionManager = new PeerConnectionManager();
        // The stream's wire channel: the B7 camera channel key of the camera
        // about to be captured (same value the CameraList entry publishes as
        // "id"), so the channel the GCS dials equals the video track id.
        // Falls back to the PartyID - the pre-F4 published id - when the
        // camera surface has no channels.
        final boolean res = audioOnly
                ? mPeerConnectionManager.initAudioOnly(this, this, AndruavSettings.andruavWe7daBase.PartyID)
                : mPeerConnectionManager.init(this, this, this, null, true, videoChannel);
        if (!res) {
            PanicFacade.cannotStartCamera();
            Voting.onCameraIssue();
            stopStreamingAndSelf();
            return;
        }
        // Restore the local preview on this fresh instance if one was attached before this
        // PeerConnectionManager was (re)created - e.g. a capture-source switch that stopped the
        // old instance and started this one without the Activity ever unbinding, so no new
        // onServiceConnected() callback happens to attach it for us.
        if (mCurrentRenderer != null) {
            mPeerConnectionManager.attachLocalRenderer(mCurrentRenderer);
        }
        if (!audioOnly) {
            CameraController.getInstance().attachStreamingLink(this);
        } else {
            scheduleAudioOnlyIdleStop();
        }
    }

    private void scheduleAudioOnlyIdleStop() {
        mHandle.postDelayed(() -> {
            if ((mPeerConnectionManager != null)
                    && mPeerConnectionManager.isAudioOnly()
                    && !mPeerConnectionManager.hasActivePeers()) {
                stopStreamingAndSelf();
            }
        }, AUDIO_ONLY_IDLE_STOP_MS);
    }

    public PeerConnectionManager getPeerConnectionManager() {
        return mPeerConnectionManager;
    }

    public void attachRenderer(final SurfaceViewRenderer renderer) {
        mCurrentRenderer = renderer;
        if (mPeerConnectionManager != null) {
            mPeerConnectionManager.attachLocalRenderer(renderer);
        }
    }

    public void detachRenderer() {
        mCurrentRenderer = null;
        if (mPeerConnectionManager != null) {
            mPeerConnectionManager.detachLocalRenderer();
        }
    }

    public boolean isRecording() {
        return mRecordVideo;
    }

    @Subscribe
    public void onEvent(final Event_FPV_CMD a7adath_FPV_CMD) {
        if (!DeviceManagerFacade.hasCamera()) return;
        if (mPeerConnectionManager == null) return;

        switch (a7adath_FPV_CMD.CMD_ID) {
            case Event_FPV_CMD.FPV_CMD_FLASHCAM:
                if (AndruavCameraCapturer.hasStreamCaptureClaim()) {
                    mPeerConnectionManager.setFlash(a7adath_FPV_CMD.ACT ? AndruavCameraControl.FLASH_ON : AndruavCameraControl.FLASH_OFF);
                }
                break;

            case Event_FPV_CMD.FPV_CMD_SWITCHCAM:
                mPeerConnectionManager.switchCamera();
                break;

            case Event_FPV_CMD.FPV_CMD_RECORDVIDEO:
                // Route through the single recording choke point so a GCS
                // record toggle emits the same went_recording/went_idle
                // {src:'gcs'} facts as an invoke or event command.
                CameraController.getInstance().queueSetRecording(null,
                        a7adath_FPV_CMD.ACT != null && a7adath_FPV_CMD.ACT,
                        CameraController.SRC_GCS);
                break;

            case Event_FPV_CMD.FPV_CMD_STREAMVIDEO:
                if ((a7adath_FPV_CMD.ACT == null || !a7adath_FPV_CMD.ACT)
                        && (a7adath_FPV_CMD.Requester != null)) {
                    mPeerConnectionManager.disconnectVideoPeer(a7adath_FPV_CMD.Requester.PartyID);
                    pauseCaptureIfIdle();
                }
                break;
        }
    }

    /**
     * Single funnel for real stop - posted by the UI stop button.
     */
    @Subscribe
    public void onEvent(final _7adath_StopAndroidCamera event) {
        stopStreamingAndSelf();
    }

    private void stopStreamingAndSelf() {
        // Clear the "is streaming" flag FIRST, before any WebRTC teardown that might throw
        // (e.g. disposing an already-disposed MediaSource).
        // If onDestroy() throws, the lines below it never run — leaving App.iFPVStreamingService
        // non-null, which makes startFPVStreamingService() a silent no-op on the next FPV open,
        // trapping the user in a "can't restart streaming" state.
        App.iFPVStreamingService = null;
        // Choke-point stop: a still-on recording is finalized through
        // CameraController (went_idle {src:'shutdown'}) before the capturer
        // is torn down; also detaches this service's streaming link.
        CameraController.getInstance().onStreamingStopping(this);
        if (mRecordVideo) {
            stopRecording();
        }
        if (mPeerConnectionManager != null) {
            try {
                mPeerConnectionManager.stopStreaming();
                mPeerConnectionManager.onDestroy();
            } catch (Exception e) {
                AndruavEngine.log().logException("rtc-stop", e);
            }
            mPeerConnectionManager = null;
        }
        releaseWakeLock();
        stopForeground(true);
        stopSelf();
        // stopSelf() only *requests* destruction - an FPV Activity still bound with BIND_AUTO_CREATE
        // keeps this instance alive, so onDestroy() (previously the only place clearing App's "is
        // streaming" flag and announcing the change) does not run yet. That is exactly the
        // browser-side close case: the viewer hangs up while the FPV screen is in the foreground and
        // bound, so the Activity never learned the stream died and stayed open, and
        // App.startFPVStreamingService() stayed a no-op - no later remote start could revive
        // streaming until the user pressed exit on the phone (which unbinds and finally lets us be
        // destroyed). Announce from this funnel too; onDestroy() repeating it is harmless.
        // The flag is cleared inline (a concurrent startFPVStreamingService() must not be skipped),
        // the announcement is marshalled to the main thread because this funnel runs on whichever
        // thread posted the stop - the websocket thread for a remote command - while subscribers
        // react with UI calls (Activity.finish()).
        mHandle.post(() -> EventBus.getDefault().post(new _7adath_FPVStreamingStatusChanged()));
    }

    @Override
    public void onTaskRemoved(Intent rootIntent) {
        // Deliberately NOT stopping here: a remote GCS operator may still be viewing/recording
        // after the app is swiped from Recents on a drone mount. Streaming stops only through an
        // explicit _7adath_StopAndroidCamera event (see onEvent above) - this is a product
        // decision worth re-confirming, not an obviously "correct" default.
        super.onTaskRemoved(rootIntent);
    }

    @Override
    public void onDestroy() {
        App.iFPVStreamingService = null;
        CameraController.getInstance().onStreamingStopping(this);
        if (mPeerConnectionManager != null) {
            try {
                mPeerConnectionManager.stopStreaming();
                mPeerConnectionManager.onDestroy();
            } catch (Exception e) {
                AndruavEngine.log().logException("rtc-destroy", e);
            }
            mPeerConnectionManager = null;
        }
        releaseWakeLock();
        // We can stop via stopSelf() (the _7adath_StopAndroidCamera funnel) as well as by the
        // system, so this is the one place guaranteed to run regardless of how we stop - keep
        // App's "is streaming" flag in sync and let subscribers (e.g. the home screen's FPV
        // button) know.
        EventBus.getDefault().post(new _7adath_FPVStreamingStatusChanged());
        EventBus.getDefault().unregister(this);
        super.onDestroy();
    }

    ///////////////////////  IRTCListener

    @Override
    public void onLocalStream(final MediaStream localStream) {
        if (!App.isAndruavWSConnected()) return;

        mHandle.postDelayed(() -> {
            final int t = Preference.getFirstServer(null);
            Preference.setFirstServer(null, t + 1);
        }, (long) (Math.random() + 1) * 2000);
    }

    @Override
    public void onAddRemoteStream(MediaStream remoteStream, PnPeer peer) {
    }

    @Override
    public void onRemoveRemoteStream(MediaStream remoteStream, PnPeer peer) {
    }

    @Override
    public void onPeerConnectionClosed(final PnPeer peer) {
        // Posted (not run inline): the peer that just hung up is still in PeerConnectionManager's
        // peers map at this exact callback point (its own removal is a separately-posted Runnable
        // on the same main-thread queue, enqueued just before this listener call - see
        // PeerConnectionClientBase.removePeer()/PnPeer.hangup()). Posting here queues us behind
        // that pending removal so hasActivePeers() below reflects the post-hangup peer count.
        mHandle.post(() -> {
            AndruavSettings.mVideoRequests.remove(peer.getConnectedPeer().PartyID);
            if ((mPeerConnectionManager != null)
                    && mPeerConnectionManager.isAudioOnly()) {
                // Peer removal runs on the signaling thread, so this main-thread callback can
                // run before hasActivePeers() changes. Re-check after the normal idle delay.
                scheduleAudioOnlyIdleStop();
                return;
            }

            // The browser's own "close" button drives this via the WebRTC hangup signal, not the
            // RemoteCommand_STREAMVIDEO Act:false path (mVideoRequests is only ever populated by
            // that command's Act:true branch, which this webclient never sends - it starts a view
            // with a bare "joinme"). Relying solely on that command's mVideoRequests bookkeeping
            // left the camera running (and this Activity stuck open) after every browser-side close.
            // The peer count is the one signal a plain hangup always produces, regardless of which
            // command flow the viewer used to start - release the camera once nobody is left watching.
            //
            // Keep the service and PeerConnectionManager alive so the next join can reuse them,
            // but release the camera hardware once no viewer remains. This preserves the restream
            // path without keeping the camera active in private.
            pauseCaptureIfIdle();
        });
    }

    @Override
    public void onPeerConnected(final String userId) {
    }

    ///////////////////////  Recording

    /** Last MP4 label produced by startRecording, surfaced in went_* facts. */
    private String mLastRecordingFile;

    /**
     * Recorder implementation behind the CameraController.setRecording choke
     * point. Returns the MP4 file label on success, null when no recorder
     * could be started (never leaves mRecordVideo true after a failed start).
     */
    private String startRecording() {
        mRecordVideo = false;
        if ((mPeerConnectionManager == null) || !mPeerConnectionManager.resumeVideoCapture()) {
            return null;
        }
        mLastRecordingFile = null;
        final int[] recordDimensions = Preference.getActiveCameraDimensions(null);
        final int width = recordDimensions[0];
        final int height = recordDimensions[1];
        String videoName = null;
        try {
            try {
                if (MediaVideoEncoder.VIDEO_FORMAT == MediaVideoEncoder.MOBILE_WORK_FOR_ALL) {
                    videoName = "v_" + Time_Helper.getDateTimeString() + ".mp4";
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                        // Scoped storage: write to a MediaStore Downloads entry so the video
                        // survives uninstall and is browsable in a File Manager.
                        mVideoFileRendererUri = FileHelper.createDownloadsEntry(App.KMLFile.getVideoPath(), videoName, "video/mp4");
                        if (mVideoFileRendererUri == null) {
                            throw new IOException("Unable to create video file in Downloads");
                        }
                        // MP4 muxing seeks back to write the header: "rw", not a stream
                        final android.os.ParcelFileDescriptor pfd =
                                getContentResolver().openFileDescriptor(mVideoFileRendererUri, "rw");
                        if (pfd == null) {
                            throw new IOException("Unable to open video file for writing");
                        }
                        mVideoFileRenderer = new AndruavVideoFileRenderer(pfd, videoName, 15, width, height, mPeerConnectionManager.getEglBaseContextTX());
                    } else {
                        mVideoFileRenderer = new AndruavVideoFileRenderer(App.KMLFile.getVideoPath() + "/v_" + Time_Helper.getDateTimeString() + ".mp4", 15, width, height, mPeerConnectionManager.getEglBaseContextTX());
                    }
                } else {
                    mcameraRecorder = new CameraRecorder();
                    mcameraRecorder.init();
                    mcameraRecorder.startRecording(width, height, 15, false, false, mPeerConnectionManager.getSurfaceTX(), mPeerConnectionManager.getDefaultVideoEncoderFactory());

                    mVideoByteRenderer = new VideoByteRenderer(this, width, height, mPeerConnectionManager.getEglBaseContextTX());
                }
            } catch (Exception e) {
                e.printStackTrace();
                mRecordVideo = false;
            }

            // a recorder must actually exist - a failed setup above must not
            // be reported as recording to the choke point
            if (mVideoFileRenderer == null && mcameraRecorder == null) {
                mRecordVideo = false;
                pauseCaptureIfIdle();
                return null;
            }

            // must be last
            mRecordVideo = true;
            mLastRecordingFile = videoName;

            AndruavSettings.andruavWe7daBase.VideoRecording = AndruavUnitBase.VIDEORECORDING_ON;
            try {
                UAVOSModuleCamera uavosModuleCamera = (UAVOSModuleCamera) AndruavEngine.getUAVOSMapBase().get(AndruavSettings.andruavLocalCameraModuleID);
                JSONArray json_tracks = (JSONArray) (uavosModuleCamera.getModuleMessages());
                JSONObject camera = json_tracks.getJSONObject(0);
                camera.put(UAVOSConstants.CAMERA_RECORDING_NOW, true);
            } catch (Exception ex) {
                // failed to update camera module.
            }
            AndruavEngine.getEventBus().post(new Event_RecordVideoStatus(Event_RecordVideoStatus.CONST_IS_RECORDING));
            AndruavFacade.broadcastID();
            // the GCS record button follows the track's "r" in the camera list;
            // the ID broadcast never leaves a native unit, so push the list
            com.andruav.AndruavDroneFacade.sendCameraList(false, null);
            return videoName;
        } catch (Exception e) {
            e.printStackTrace();
            mRecordVideo = false;
            pauseCaptureIfIdle();
            return null;
        }
    }

    private String stopRecording() {
        mRecordVideo = false;
        final String file = mLastRecordingFile;
        mLastRecordingFile = null;
        if (mVideoFileRenderer != null) {
            mVideoFileRenderer.release();
            mVideoFileRenderer = null;
        }
        if (mVideoFileRendererUri != null) {
            FileHelper.markMediaStoreEntryComplete(mVideoFileRendererUri);
            mVideoFileRendererUri = null;
        }
        if (mVideoByteRenderer != null) {
            mVideoByteRenderer.release();
            mVideoByteRenderer = null;
            mcameraRecorder.stopRecording();
            mcameraRecorder = null;
        }

        AndruavSettings.andruavWe7daBase.VideoRecording = AndruavUnitBase.VIDEORECORDING_OFF;

        try {
            UAVOSModuleCamera uavosModuleCamera = (UAVOSModuleCamera) AndruavEngine.getUAVOSMapBase().get(AndruavSettings.andruavLocalCameraModuleID);
            JSONArray json_tracks = (JSONArray) (uavosModuleCamera.getModuleMessages());
            JSONObject camera = json_tracks.getJSONObject(0);
            camera.put(UAVOSConstants.CAMERA_RECORDING_NOW, false);
        } catch (Exception ex) {
            // failed to update camera module.
        }
        AndruavFacade.broadcastID();
        com.andruav.AndruavDroneFacade.sendCameraList(false, null);
        pauseCaptureIfIdle();
        return file;
    }

    private void pauseCaptureIfIdle() {
        if (mRecordVideo || (mPeerConnectionManager == null)) return;
        if (!mPeerConnectionManager.hasActiveVideoPeers()) {
            mPeerConnectionManager.suspendVideoCapture();
        }
    }

    ///////////////////////  CameraController.StreamingLink

    @Override
    public boolean isCapturing() {
        return (mPeerConnectionManager != null) && mPeerConnectionManager.isVideoCapturing();
    }

    @Override
    public String captureDeviceName() {
        return mPeerConnectionManager != null ? mPeerConnectionManager.getCaptureDeviceName() : null;
    }

    @Override
    public boolean isCaptureFrontFacing() {
        return mPeerConnectionManager != null && mPeerConnectionManager.isCaptureFrontFacing();
    }

    @Override
    public String startVideoRecording() {
        return startRecording();
    }

    @Override
    public String stopVideoRecording() {
        return stopRecording();
    }

    @Override
    public boolean isVideoRecording() {
        return mRecordVideo;
    }

    @Override
    public void setZoomFraction(final float fraction) {
        if (mPeerConnectionManager != null) {
            mPeerConnectionManager.setZoom(fraction);
        }
    }

    @Override
    public float getZoomFraction() {
        return mPeerConnectionManager != null ? mPeerConnectionManager.getZoom() : 0f;
    }

    ///////////////////////  VSink / VideoSink (recording feed)

    @Override
    public void onFrame(final byte[] frame, final int offset, final int size) {
        // Called on VideoByteRenderer's own render HandlerThread, not the UI thread - encode here
        // directly instead of hopping to mHandle (main looper), which only added UI-thread
        // contention during recording for no benefit.
        if (mRecordVideo && (mcameraRecorder != null) && (mcameraRecorder.isRecording())) {
            mcameraRecorder.encodeFeed(ByteBuffer.wrap(frame, offset, size));
        }
    }

    private long lastTimeFrame = 0;

    @Override
    public void onFrame(VideoFrame videoFrame) {
        // Headless still capture: hand the frame to the camera controller,
        // which consumes it only while a still burst is waiting.
        CameraController.getInstance().onVideoFrame(videoFrame);
        if (mRecordVideo) {
            if (MediaVideoEncoder.VIDEO_FORMAT == MediaVideoEncoder.MOBILE_WORK_FOR_ALL) {
                if (mVideoFileRenderer != null) {
                    long now = System.currentTimeMillis();
                    if ((now - lastTimeFrame) > 50) {
                        lastTimeFrame = now;
                        mVideoFileRenderer.onFrame(videoFrame);
                    }
                }
            } else {
                if (mVideoByteRenderer != null) {
                    mVideoByteRenderer.onFrame(videoFrame);
                }
            }
        }
    }
}
