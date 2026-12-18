package ap.andruav_ap.services;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.Service;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.os.Build;
import android.os.IBinder;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;

import ap.andruav_ap.BuildConfig;
import ap.andruav_ap.R;
import ap.andruav_ap.communication.AndruavDeBusClient;
import ap.andruav_ap.communication.telemetry.AndruavSMSClientParser;
import ap.andruav_ap.communication.telemetry.SmsKeywords;
import ap.andruav_ap.denative.NativeUnitController;
import ap.andruav_ap.denative.config.DeConfigGenerator;
import ap.andruav_ap.denative.modules.DeIoGpioConfig;
import ap.andruav_ap.denative.modules.DeIoGpioProvider;
import ap.andruav_ap.denative.modules.DeIoSppConnector;
import ap.andruav_ap.denative.modules.PhoneAudioModule;
import ap.andruav_ap.denative.modules.PhoneBusModules;
import ap.andruav_ap.denative.modules.PhoneCameraModule;
import ap.andruav_ap.denative.position.PhoneGnssFixSource;
import ap.andruav_ap.denative.position.PhonePositionSource;
import ap.andruav_ap.denative.providers.camera.CameraProvider;
import ap.andruav_ap.denative.providers.phone.PhoneDevices;
import ap.andruav_ap.denative.providers.phone.PhoneHealthConfig;
import ap.andruav_ap.denative.providers.phone.PhoneHealthMonitor;
import ap.andruav_ap.denative.providers.phone.PhoneProvider;
import ap.andruav_ap.denative.providers.phone.PhoneSmsConfig;
import ap.andruav_ap.denative.providers.phone.ScreenMarker;
import ap.andruav_ap.denative.providers.sound.AndroidSoundBackend;
import ap.andruav_ap.denative.providers.sound.SoundProvider;
import ap.andruav_ap.denative.providers.sound.SoundProviderConfig;
import ap.andruav_ap.guiEvent.GUIEvent_GnssInjectStatus;
import ap.andruav_ap.services.fpv.CameraController;
import ap.andruavmiddlelibrary.factory.DeviceFeatures;
import ap.andruavmiddlelibrary.factory.communication.SMS;
import ap.andruavmiddlelibrary.preference.Preference;
import ap.andruavmiddlelibrary.webrtc.classes.PeerConnectionManager;
import com.andruav.AndruavEngine;
import com.andruav.uavos.modules.UAVOSHelper;
import com.andruav.andruavUnit.AndruavUnitBase;
import de.databus.CModule;
import de.databus.Messages;
import de.databus.caps.CapabilityHost;
import de.databus.caps.DeCapabilityProvider;
import de.databus.caps.TestEchoProvider;

/**
 * Foreground service hosting the deDatabus module "andruav_phone" in the
 * app's MAIN process (unlike the native DE modules, which run one per
 * process under {@code :de_<module>}). The module talks to the on-device
 * de_comm over UDP loopback (its s2s_udp_listening_port) and exposes the
 * app's de.cap/1 capability surface through a {@link CapabilityHost}.
 * In debug builds a {@link TestEchoProvider} ("test_echo" namespace) is
 * registered so the invoke/state/event path can be exercised end to end.
 * <p>
 * Start: intent action {@link #ACTION_START} on this component, optional
 * int extra {@link #EXTRA_S2S_PORT} overriding {@link #s2sPort}. Stop:
 * {@link #ACTION_STOP}.
 */
public class DeAndroidModuleService extends Service {

    public static final String ACTION_START = "ap.andruav_ap.action.DE_MODULE_START";
    public static final String ACTION_STOP = "ap.andruav_ap.action.DE_MODULE_STOP";

    /** Int extra on ACTION_START: de_comm's s2s UDP port (default {@link #s2sPort}). */
    public static final String EXTRA_S2S_PORT = "s2s_port";

    /**
     * Static config hook: de_comm's s2s_udp_listening_port when the start
     * intent carries no {@link #EXTRA_S2S_PORT}. Matches the stock
     * deNative asset de_comm.config.module.json (60000).
     */
    public static int s2sPort = 60000;

    private static final String TAG = "DeAndroidModuleSvc";
    // AN-0114: shared "DroneEngage unit" channel + id (ap.andruav_ap.Notification)
    private static final String CHANNEL_ID = "de_unit";
    private static final int FOREGROUND_ID = 62008;

    private static final String MODULE_ID = "andruav_phone";
    private static final String MODULE_KEY = "andruav_phone";

    private CModule mModule;
    private CapabilityHost mCapabilityHost;
    private AndruavDeBusClient mDeBusClient;
    private PhoneProvider mPhoneProvider;
    private PhoneHealthMonitor mHealthMonitor;
    private SoundProvider mSoundProvider;
    private PhonePositionSource mPositionSource;
    private PhoneGnssFixSource mGnssFixSource;
    private PhoneBusModules mBusModules;
    private DeIoGpioProvider mDeIoGpioProvider;
    private volatile boolean mModuleRunning;
    private String mStatusText = "starting";

    private static volatile DeAndroidModuleService sInstance;

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    @Override
    public void onCreate() {
        super.onCreate();
        sInstance = this;
        // AN-0168: an NTRIP-only settings change reaches the running
        // de_mavlink as CONFIG_ACTION_APPLY_CONFIG instead of a restart.
        DeConfigGenerator.setRuntimeConfigListener(config -> {
            final DeAndroidModuleService svc = sInstance;
            if (svc != null) {
                svc.sendMavlinkApplyConfig(config);
            }
        });
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            NotificationChannel channel = new NotificationChannel(
                    CHANNEL_ID, "DroneEngage unit", NotificationManager.IMPORTANCE_MIN);
            getSystemService(NotificationManager.class).createNotificationChannel(channel);
        }
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        promoteToForeground();
        if (intent != null && ACTION_STOP.equals(intent.getAction())) {
            stopModule();
            stopForeground(STOP_FOREGROUND_REMOVE);
            stopSelf();
            return START_NOT_STICKY;
        }
        startModule(intent != null ? intent.getIntExtra(EXTRA_S2S_PORT, s2sPort) : s2sPort);
        return START_STICKY;
    }

    @Override
    public void onDestroy() {
        sInstance = null;
        stopModule();
        super.onDestroy();
    }

    /** AN-0168: sends the NTRIP keys to the running de_mavlink as
     *  CONFIG_ACTION_APPLY_CONFIG (6525, intermodule). A no-op while the
     *  module is down - the config file already carries the values, and
     *  de_mavlink's own file watch applies them anyway. */
    private void sendMavlinkApplyConfig(final JSONObject config) {
        final CModule module;
        synchronized (this) {
            module = mModuleRunning ? mModule : null;
        }
        if (module == null) {
            return;
        }
        try {
            final JSONObject apply = new JSONObject()
                    .put("a", Messages.CONFIG_ACTION_APPLY_CONFIG)
                    .put("c", config);
            module.sendJMSG("", apply, Messages.TYPE_AndruavMessage_CONFIG_ACTION, true);
        } catch (Exception e) {
            Log.w(TAG, "NTRIP apply-config send failed", e);
        }
    }

    /** A repeated START re-initializes the module so new config applies. */
    private void startModule(final int port) {
        if (mModuleRunning) {
            /* DE-0048: a repeated START used to be a near no-op, so a
             * stale module kept its old config forever. Stop the running
             * module and fall through to a fresh init. The bus-client
             * revive case is covered too - a restart re-attaches it. */
            Log.i(TAG, "restart on repeated START");
            stopModule();
        }

        // F1 (AN-0068): in native mode the module also becomes the app's
        // comm transport - the full message subscription is only wanted then.
        final boolean busClientActive = NativeUnitController.isNativeMode();

        final CModule module = new CModule();
        module.defineModule(
                CModule.MODULE_CLASS_GENERIC,
                MODULE_ID,
                MODULE_KEY,
                BuildConfig.VERSION_NAME,
                busClientActive
                        // The whole unit-view/command surface AndruavDeBusClient
                        // consumes (see its buildMessageFilter()).
                        ? AndruavDeBusClient.buildMessageFilter()
                        // Subscribed to 9102 so de_comm fans other modules'
                        // position reports out to us - the "FC position present"
                        // signal for the phone-GPS gate (B8).
                        : new JSONArray().put(Messages.TYPE_AndruavModule_Location_Info));

        final List<DeCapabilityProvider> providers = new ArrayList<>();
        if (BuildConfig.DEBUG) {
            providers.add(new TestEchoProvider());
        }
        // "phone" namespace: output resources (screen strobe / torch /
        // vibrate - TO-BE section 5.2) + health state and edge facts
        // (battery_low, overheat, net_lost, net_back - section 5.6). The
        // outputs bank is process-wide so Emergency drives the same
        // choke points the bus sees.
        // AN-0128 SMS surface: keywords + the "name=number" contact book
        // come from the phone settings; the parser's keyword listener
        // below routes matched messages into provider facts.
        final PhoneSmsConfig smsConfig = new PhoneSmsConfig();
        /* WC-0070: read the SMS keys from the default prefs (null
         * context) - the file PhoneSmsFragment writes and the SMS gate
         * reads. The old `this` read RCMOBILE_FPV, so a keyword the gate
         * matched could be missing here and the fact dropped. keywords_live
         * re-parses the same live source on every SMS so a keyword
         * configured while the service runs fires at once. */
        smsConfig.keywords = SmsKeywords.parse(Preference.getSmsKeywords(null));
        smsConfig.keywords_live =
                () -> SmsKeywords.parse(Preference.getSmsKeywords(null));
        smsConfig.contacts = SmsKeywords.contactBook(
                Preference.getSmsAllowedContacts(null));
        smsConfig.sender = (number, text) -> SMS.sendSMS(number, text);
        // AN-0208: the screen landing target joins the same provider as
        // the show_marker/hide_marker actions - a real display, wired
        // always, like the sound namespace.
        final PhoneProvider phoneProvider = new PhoneProvider(
                PhoneHealthConfig.defaults(), PhoneDevices.shared(this), smsConfig,
                new ScreenMarker(this));
        providers.add(phoneProvider);
        // "sound" namespace: say/play/stop + per-clip actions and the
        // sound.<clip>.* event surface - TO-BE section 5.1. Registered
        // always (a real capability, unlike debug-only test_echo).
        final SoundProvider soundProvider = new SoundProvider(
                SoundProviderConfig.load(this),
                BuildConfig.VERSION_NAME,
                new AndroidSoundBackend(this, getExternalFilesDir("sounds")),
                AndroidSoundBackend.deviceTtsLanguages(),
                () -> !Preference.isSoundEnabled(this));
        providers.add(soundProvider);
        // "camera" namespace: capture/record/zoom + the camera.<ch>.*
        // command/fact surface - TO-BE section 5.4. Shares the app-wide
        // CameraController, so capability invokes and the legacy GCS path
        // reach the same headless still-capture and recording choke point.
        final CameraProvider cameraProvider =
                new CameraProvider(CameraController.getInstance(), BuildConfig.VERSION_NAME);
        providers.add(cameraProvider);
        // "microphone" + "speaker" namespaces: the VC-7/VC-8 voice-chat
        // adverts - the audio itself rides the WebRTC stream
        // PeerConnectionManager owns. AN-0234 creates the mic track lazily
        // when a GCS dials channel=mic, so a granted RECORD_AUDIO permission
        // is enough for the mic advert; the track-ready hook still refreshes
        // the advert set after a late grant.
        final PhoneAudioModule phoneAudioModule = new PhoneAudioModule(
                () -> PeerConnectionManager.microphoneTrackReady()
                        || (checkSelfPermission(android.Manifest.permission.RECORD_AUDIO)
                            == android.content.pm.PackageManager.PERMISSION_GRANTED),
                new PhoneAudioModule.Speaker() {
                    @Override
                    public void setMuted(final boolean muted) {
                        PeerConnectionManager.setSpeakerMuted(muted);
                    }

                    @Override
                    public boolean muted() {
                        return PeerConnectionManager.isSpeakerMuted();
                    }
                },
                BuildConfig.VERSION_NAME);
        providers.add(phoneAudioModule);
        // "gpio" namespace: a DE-IO board over Bluetooth SPP. The module
        // override config carries the board MAC, token and logical-port to
        // mission-pin mapping; absent or disabled config means no provider.
        final DeIoGpioConfig deio_config = DeIoGpioConfig.load(this);
        DeIoGpioProvider deio_provider = null;
        if (deio_config.enabled && NativeUnitController.isExperimentalFeaturesEnabled(this)) {
            if (!deio_config.warnings.isEmpty()) {
                Log.w(TAG, "de-io config: " + deio_config.warnings);
            }
            deio_provider = new DeIoGpioProvider(deio_config,
                    new DeIoSppConnector(deio_config.bt_mac), BuildConfig.VERSION_NAME);
            providers.add(deio_provider);
            Log.i(TAG, "DE-IO gpio provider starting");
        } else if (deio_config.enabled) {
            Log.i(TAG, "DE-IO gpio provider skipped - experimental features off");
        }
        final CapabilityHost host = new CapabilityHost(module, providers);
        // Registers adverts + takes over invoke/event routing before the
        // socket exists; the advert goes out on the first ID reply.
        host.start();
        phoneProvider.attach(host);
        soundProvider.attach(host);
        cameraProvider.attach(host);
        phoneAudioModule.attach(host);
        if (deio_provider != null) {
            deio_provider.attach(host);
            deio_provider.start();
        }
        // DE-0199: a RECORD_AUDIO grant that lands after init creates the
        // mic track on the next PCM trigger - republish the adverts then.
        PeerConnectionManager.setMicrophoneTrackReadyHook(host::refreshAdverts);
        soundProvider.setSirenHook(whistling -> {
            if (com.andruav.AndruavSettings.andruavWe7daBase != null) {
                com.andruav.AndruavSettings.andruavWe7daBase.setIsWhisling(whistling);
            }
        });

        // Broadcast + poll driven sampler feeding the phone health tracker.
        final PhoneHealthMonitor monitor = new PhoneHealthMonitor(this, phoneProvider.tracker());
        monitor.start();

        // B8: phone GPS as the unit position (9102) when no FC position is
        // being reported. The source watches other modules' 9102s through
        // the composite receive callback below and emits at 1 Hz when the
        // gate opens (AUTO: after 5 s of silence; MOBILE: always; FCB:
        // never). GPS mode comes from the app-side unit setting.
        final PhonePositionSource positionSource = new PhonePositionSource(
                this, module, MODULE_KEY,
                () -> (com.andruav.AndruavSettings.andruavWe7daBase != null)
                        ? com.andruav.AndruavSettings.andruavWe7daBase.getGPSMode()
                        : AndruavUnitBase.GPS_MODE_AUTO);
        // host.start() claimed the module's single OnReceive callback -
        // replace it with a composite that still serves the capability
        // host and also feeds the position gate.
        module.setOnReceive((message, len, jMsg) -> {
            host.onReceive(message, len, jMsg);
            positionSource.onModuleMessage(jMsg);
            final AndruavDeBusClient busClient = mDeBusClient;
            if (busClient != null) {
                busClient.onReceive(message, len, jMsg);
            }
        });

        // AN-0167: the phone is also a GNSS source for the FC. Each new
        // GPS_PROVIDER fix goes out once as a 9103; de_mavlink repeats it
        // as GPS_INPUT at 10 Hz. The sender is a no-op while gps_inject
        // or "Ignore Mobile Sensors" says so - Sensor_GPS then keeps no
        // fix copy to send anyway.
        final PhoneGnssFixSource gnssFixSource = new PhoneGnssFixSource(
                this, module);

        final PhoneBusModules busModules = new PhoneBusModules();
        // Socket bind + receiver threads off the main thread, mirroring
        // DeModuleService's moduleThread pattern.
        new Thread(() -> {
            try {
                module.init("127.0.0.1", port, "0.0.0.0", 0, 0);
                synchronized (DeAndroidModuleService.this) {
                    if (mModule != module) {
                        // STOP raced the init: drop this module's socket.
                        module.uninit();
                        return;
                    }
                    mModuleRunning = true;
                }
                // AN-0128: SMS keyword messages become
                // phone.sms_<kw>.received facts only while this service
                // runs on a live socket; with no listener the parser
                // logs the drop and sends the sender a failure reply.
                AndruavSMSClientParser.setKeywordFactListener(
                        (keyword, contact, age_s) ->
                                phoneProvider.onSmsKeyword(keyword, contact, age_s));
                // F1 (AN-0068): socket is up - install the bus client as the
                // app's getAndruavWS() transport so the UI/parser layer works
                // exactly as if a WebSocket client were connected.
                if (busClientActive) {
                    mDeBusClient = attachBusClient(module);
                }
                // AN-0107: torch/strobe/vibrate as a "gpio" module and sound
                // as a "snd" module, so the webclient's flash button and
                // Audio tab work for this (DE) unit. The camera rides a
                // "camera" module so de_comm grants the unit its C/V
                // permission letters and lists the phone camera.
                if (busClientActive) {
                    busModules.start(port, BuildConfig.VERSION_NAME, soundProvider,
                            new PhoneCameraModule.Cameras() {
                                @Override
                                public boolean usable() {
                                    return DeviceFeatures.hasCamera
                                            && (checkSelfPermission(android.Manifest.permission.CAMERA)
                                                == android.content.pm.PackageManager.PERMISSION_GRANTED);
                                }

                                @Override
                                public JSONArray list() {
                                    return UAVOSHelper.getCameraList();
                                }

                                @Override
                                public java.util.Set<String> channelKeys() {
                                    final java.util.Set<String> keys = new java.util.LinkedHashSet<>();
                                    for (final ap.andruav_ap.denative.providers.camera.CameraBackend.CameraChannel c
                                            : ap.andruav_ap.services.fpv.CameraController.getInstance().channels()) {
                                        keys.add(c.key);
                                    }
                                    return keys;
                                }

                                @Override
                                public String liveName() {
                                    final ap.andruav_ap.services.fpv.CameraController controller =
                                            ap.andruav_ap.services.fpv.CameraController.getInstance();
                                    final String key = controller.activeChannelKey();
                                    if (key == null) return null;
                                    for (final ap.andruav_ap.denative.providers.camera.CameraBackend.CameraChannel c
                                            : controller.channels()) {
                                        if (key.equals(c.key)) return c.name;
                                    }
                                    return null;
                                }
                            });
                }
                // Socket is up: start the location feed + 1 Hz emitter.
                positionSource.start();
                gnssFixSource.start();
                mStatusText = MODULE_ID + " on 127.0.0.1:" + port;
                Log.i(TAG, mStatusText);
                updateNotificationText(mStatusText);
            } catch (Exception e) {
                Log.e(TAG, "module init failed", e);
                mStatusText = MODULE_ID + " init failed: " + e;
                updateNotificationText(mStatusText);
            }
        }, "de_" + MODULE_ID).start();

        mModule = module;
        mCapabilityHost = host;
        mPhoneProvider = phoneProvider;
        mHealthMonitor = monitor;
        mSoundProvider = soundProvider;
        mDeIoGpioProvider = deio_provider;
        mPositionSource = positionSource;
        mGnssFixSource = gnssFixSource;
        mBusModules = busModules;
    }

    /**
     * F1 (AN-0068): creates the {@link AndruavDeBusClient} riding on {@code module},
     * stamps it with the unit identity used to label module-sourced frames, and
     * installs it as {@link AndruavEngine#getAndruavWS()} so the whole
     * unit-map/EventBus layer works unchanged.
     */
    private AndruavDeBusClient attachBusClient(final CModule module) {
        final AndruavDeBusClient busClient = new AndruavDeBusClient(module);
        final com.andruav.andruavUnit.AndruavUnitMe me = com.andruav.AndruavSettings.andruavWe7daBase;
        if (me != null) {
            busClient.setUnitIdentity(me.PartyID, me.GroupName);
        }
        busClient.start();
        AndruavEngine.setAndruavWS(busClient);
        // F3 (AN-0070): install the bus-backed control board so
        // FCBoard.do_* commands reach de_mavlink over the databus. The
        // DroneKit board is never built in native mode (FC belongs to
        // de_mavlink).
        if (me != null) {
            AndruavEngine.getLo7etTa7akomMasna3().getFlightControlBoard(me);
        }
        Log.i(TAG, "AndruavDeBusClient installed as AndruavWS transport");
        return busClient;
    }

    private void stopModule() {
        final CModule module;
        final PhoneProvider phoneProvider;
        final PhoneHealthMonitor monitor;
        final SoundProvider soundProvider;
        final PhonePositionSource positionSource;
        final PhoneGnssFixSource gnssFixSource;
        final AndruavDeBusClient busClient;
        final PhoneBusModules busModules;
        final DeIoGpioProvider deioProvider;
        synchronized (this) {
            module = mModule;
            phoneProvider = mPhoneProvider;
            monitor = mHealthMonitor;
            soundProvider = mSoundProvider;
            positionSource = mPositionSource;
            gnssFixSource = mGnssFixSource;
            busClient = mDeBusClient;
            busModules = mBusModules;
            deioProvider = mDeIoGpioProvider;
            mDeIoGpioProvider = null;
            mBusModules = null;
            mModule = null;
            // DE-0199: no host to refresh once the capability surface is gone.
            PeerConnectionManager.setMicrophoneTrackReadyHook(null);
            mCapabilityHost = null;
            mPhoneProvider = null;
            mHealthMonitor = null;
            mSoundProvider = null;
            mPositionSource = null;
            mGnssFixSource = null;
            mDeBusClient = null;
            mModuleRunning = false;
        }
        if (busClient != null) {
            // shutDown() also clears the AndruavEngine.getAndruavWS() ref.
            busClient.shutDown();
        }
        // AN-0169: the stack is down, so no 6549 will follow. The status is
        // NOT cleared - Settings is only reachable while disconnected, and
        // its summary should still show the FC's last-reported GPS type.
        // isFresh() flips the UIs to "not connected" after the freshness
        // window.
        AndruavEngine.getEventBus().post(new GUIEvent_GnssInjectStatus());
        // F3 (AN-0070): drop the bus-backed board; the Java stack rebuilds
        // its own FCBoard when the DroneKit link comes back.
        final com.andruav.andruavUnit.AndruavUnitMe me = com.andruav.AndruavSettings.andruavWe7daBase;
        if ((me != null) && (me.FCBoard instanceof ap.andruav_ap.communication.controlBoard.ControlBoard_DeBus)) {
            me.FCBoard = null;
        }
        if (busModules != null) {
            busModules.stop();
        }
        if (positionSource != null) {
            positionSource.stop();
        }
        if (gnssFixSource != null) {
            gnssFixSource.stop();
        }
        if (monitor != null) {
            monitor.stop();
        }
        if (phoneProvider != null) {
            // AN-0128: drop the keyword listener before the provider so
            // no fact can fire into a stopped host.
            AndruavSMSClientParser.setKeywordFactListener(null);
            phoneProvider.stop();
        }
        if (deioProvider != null) {
            deioProvider.stop();
        }
        if (soundProvider != null) {
            soundProvider.stop();
        }
        if (module != null) {
            try {
                module.uninit();
            } catch (Exception e) {
                Log.e(TAG, "module uninit failed", e);
            }
        }
    }

    private void promoteToForeground() {
        final Notification notification = buildNotification(mStatusText);
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                // The camera type is additive and permission-gated: while it
                // is set, the app can still open the camera with the screen
                // off / in background, which is what makes databus-invoked
                // headless still capture work. Fall back to the plain type
                // when CAMERA is not granted.
                int type = ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE;
                if (checkSelfPermission(android.Manifest.permission.CAMERA)
                        == android.content.pm.PackageManager.PERMISSION_GRANTED) {
                    type |= ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA;
                }
                try {
                    startForeground(FOREGROUND_ID, notification, type);
                } catch (SecurityException e) {
                    startForeground(FOREGROUND_ID, notification,
                            ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE);
                }
            } else {
                startForeground(FOREGROUND_ID, notification);
            }
        } catch (Exception e) {
            Log.e(TAG, "startForeground failed", e);
        }
    }

    private Notification buildNotification(final String text) {
        final Notification.Builder builder;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            builder = new Notification.Builder(this, CHANNEL_ID);
        } else {
            builder = new Notification.Builder(this);
        }
        return builder
                .setContentTitle("DroneEngage unit")
                .setContentText(text)
                .setSmallIcon(R.drawable.ic_logo2)
                .setOngoing(true)
                .build();
    }

    private void updateNotificationText(final String text) {
        final NotificationManager nm = getSystemService(NotificationManager.class);
        if (nm == null) {
            return;
        }
        nm.notify(FOREGROUND_ID, buildNotification(text));
    }
}
