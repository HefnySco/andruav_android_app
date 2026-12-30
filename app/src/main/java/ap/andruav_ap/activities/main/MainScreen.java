package ap.andruav_ap.activities.main;

import org.greenrobot.eventbus.Subscribe;

import android.Manifest;

import android.annotation.TargetApi;
import android.app.AlertDialog;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.DialogInterface;
import android.content.Intent;
import android.content.res.Configuration;
import android.hardware.usb.UsbManager;
import android.media.AudioManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Message;
import android.os.StrictMode;
import android.text.Html;
import android.text.SpannableString;
import android.text.style.ForegroundColorSpan;
import android.text.style.RelativeSizeSpan;
import android.util.Log;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.view.Gravity;
import android.view.LayoutInflater;
import android.view.Menu;
import android.view.MenuItem;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.ImageButton;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.PopupWindow;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.ColorInt;
import androidx.annotation.ColorRes;
import androidx.appcompat.app.AppCompatDelegate;
import androidx.core.content.ContextCompat;
import androidx.core.os.LocaleListCompat;

import java.io.UnsupportedEncodingException;

import org.greenrobot.eventbus.EventBus;
import ap.andruav_ap.activities.AppThemes;
import ap.andruav_ap.activities.ThemeColors;
import ap.andruav_ap.activities.settings.SettingsDrone;
import ap.andruav_ap.activities.baseview.BaseAndruavShasha;
import ap.andruav_ap.activities.phone.PhoneActivity;
import ap.andruav_ap.activities.fpv.FPVActivityFactory;

import ap.andruav_ap.App;
import ap.andruav_ap.BuildConfig;
import ap.andruav.denative.DeNativeDebugActivity;
import ap.andruav_ap.denative.NativeUnitController;
import ap.andruav_ap.communication.NativeUnitMirror;


import com.andruav.AndruavInternalCommands;
import com.andruav.AndruavFacade;
import com.andruav.controlBoard.shared.common.FlightMode;
import com.andruav.controlBoard.shared.common.VehicleTypes;

import ap.andruavmiddlelibrary.eventClasses.remoteControl.Event_ProtocolChanged;
import ap.andruavmiddlelibrary.eventClasses.remoteControl.Event_SSLVerifyFailed;
import ap.andruavmiddlelibrary.LoginClient;
import ap.andruav_ap.communication.telemetry.TelemetryModeer;
import ap.andruav_ap.DeviceManagerFacade;

import com.andruav.event.fcb_event.Event_UDP_Proxy;
import com.andruav.event.fpv7adath._7adath_FPVStreamingStatusChanged;
import com.andruav.event.networkEvent.EventLoginClient;
import com.andruav.event.networkEvent.EventSocketState;

import ap.andruav_ap.guiEvent.GUIEvent_CommLineChanged;
import ap.andruav_ap.guiEvent.GUIEvent_MissionServerChanged;
import ap.andruav_ap.guiEvent.GUIEvent_UpdateConnection;
import ap.andruav_ap.communication.UnitVoiceRegistry;
import ap.andruav_ap.helpers.CheckAppPermissions;
import ap.andruav_ap.helpers.GUI;
import ap.andruav_ap.helpers.RemoteControl;
import ap.andruav_ap.helpers.VoiceChannelController;
import com.andruav.FeatureSwitch;

import ap.andruavmiddlelibrary.preference.Preference;
import ap.andruavmiddlelibrary.preference.PreferenceValidator;
import ap.andruav_ap.R;
import ap.andruavmiddlelibrary.factory.communication.NetInfoAdapter;
import ap.andruavmiddlelibrary.factory.tts.TTS;
import ap.andruavmiddlelibrary.factory.util.GMail;
import ap.andruavmiddlelibrary.factory.tts.SoundManager;
import ap.andruavmiddlelibrary.factory.util.DialogHelper;
import ap.andruavmiddlelibrary.log.ExceptionDaoLogger;

import com.andruav.AndruavEngine;
import com.andruav.andruavUnit.AndruavUnitBase;
import com.andruav.event.droneReport_Event.Event_Battery_Ready;
import com.andruav.event.droneReport_Event.Event_GCSBlockedChanged;
import com.andruav.event.droneReport_Event.Event_GPS_Ready;
import com.andruav.event.droneReport_Event.Event_IMU_Ready;
import com.andruav.protocol.commands.textMessages.Andruav_2MR;

import com.andruav.AndruavSettings;
import com.andruav.interfaces.INotification;
import com.andruav.protocol.commands.textMessages.systemCommands.AndruavSystem_ConnectedCommServer;
import com.andruav.protocol.commands.textMessages.systemCommands.AndruavSystem_EnteredChatRoom;
import com.andruav.protocol.commands.textMessages.systemCommands.AndruavSystem_Ping;
import com.andruav.protocol.communication.tls.TlsTrustPolicy;
import com.andruav.protocol.communication.websocket.AndruavWSClientBase;

import static com.andruav.protocol.communication.websocket.AndruavWSClientBase.SOCKETACTION_CONNECTING;
import static com.andruav.protocol.communication.websocket.AndruavWSClientBase.SOCKETACTION_NONE;
import org.json.JSONObject;
import static com.andruav.protocol.communication.websocket.AndruavWSClientBase.SOCKETSTATE_CONNECTED;
import static com.andruav.protocol.communication.websocket.AndruavWSClientBase.SOCKETSTATE_DISCONNECTED;
import static com.andruav.protocol.communication.websocket.AndruavWSClientBase.SOCKETSTATE_ERROR;
import static com.andruav.protocol.communication.websocket.AndruavWSClientBase.SOCKETSTATE_FREASH;
import static com.andruav.protocol.communication.websocket.AndruavWSClientBase.SOCKETSTATE_REGISTERED;


public class MainScreen extends BaseAndruavShasha {

    //////// Attributes

    //////  Variables
    private MainScreen Me;
    // https://developers.google.com/+/mobile/android/recommend
    // The request code must be 0 or greater.
    private final boolean pauseToExit = false;

    private ImageButton mBtnMenu;
    private ImageButton mBtnSound;

    private View mCardServer;
    private View mDotServer;
    private TextView mTxtServerStatus;
    private TextView mTxtServerSubtitle;
    private TextView mBtnServerSignIn;
    private TextView mBtnServerConnect;
    private TextView mBtnServerDisconnect;
    private TextView mTxtServerConnecting;
    /*** AN-0104: pulses the status dot while the native unit is connecting. */
    private android.animation.ObjectAnimator mDotPulse;
    private int mConnectingStep;
    private boolean mConnectingShown;

    private TextView mTxtTelemetryStatus;
    private View mGroupTelemetryLinked;
    private TextView mTxtDroneName;
    private TextView mTxtDroneSubtitle;
    private TextView mTxtGps;
    private TextView mTxtBattery;
    private TextView mTxtSignal;
    private ImageView mImgGps;
    private ImageView mImgBattery;
    private ImageView mImgSignal;
    private ImageView mImgGlobe;
    private TextView mTxtTelemetryHelper;
    private TextView mTxtTelemetryUdp;
    private TextView mBtnEnableTelemetry;

    // module grid tiles: container (tap target), icon (runtime-tinted), state caption
    private View mTileImu;
    private View mTileFpv;
    private View mTileCom;
    private View mTileFcb;

    // VC-9: push-to-listen / push-to-talk voice row, shown when a remote unit on the
    // group advertises ns=microphone / ns=speaker (see UnitVoiceRegistry).
    private LinearLayout mVoiceRow;
    private Button mBtnVoiceListen;
    private Button mBtnVoiceTalk;
    private final VoiceChannelController mVoiceController = new VoiceChannelController();
    private ImageView mIconImu;
    private ImageView mIconFpv;
    private ImageView mIconCom;
    private ImageView mIconFcb;
    private TextView mStateImu;
    private TextView mStateFpv;
    private TextView mStateCom;
    private TextView mStateFcb;

    // mirrors the enabled-state the old ActionBar menu items carried, applied to the new kebab popup rows
    private boolean mMenuActionsEnabled = true;
    private boolean mSettingsEnabled = true;

    private Handler mhandle;

    private Menu mMenu;
    private MenuItem miConnect;

    private String text;
    private final int MSG_TEXT = 1;
    private final int MSG_ICON = 2;
    private final int MSG_BOTH = 3;
    private final int MSG_DONE = 4;

    private AlertDialog mprogressDialog;
    private TextView mprogressDialogMessage;

    private boolean onFinalConnectionSucceededCalled = false;

    /***
     * Enabled when press disconnect button
     * to prevent a connection lost error message
     */
    private boolean isDisconnect = false;
    private boolean autoConnect = false;
    private int mRetryCount = 0;

    /***
     * true when the app is called from a USB device.
     */
    private boolean isUSBIntent = false;
    ////// EOF ActivityMosa3ed Variables


    /////////// EOF Attributes


    //////////BUS EVENT



    @Subscribe
    public void onEvent(final Event_SSLVerifyFailed event) {
        maybeShowSslVerifyDialog();
    }

    @Subscribe
    public void onEvent(final NativeUnitMirror.Event_OwnUdpProxy event) {
        if (mhandle != null) mhandle.post(this::updateModuleTiles);
    }

    @Subscribe
    public void onEvent(Event_UDP_Proxy event_protocolChanged) {

        if (!event_protocolChanged.mAndruavWe7da.IsMe()) return ;

        Message msg = new Message();
        msg.obj = event_protocolChanged;
        mhandle.sendMessageDelayed(msg, 0);
    }

    @Subscribe
    public void onEvent (final Event_GCSBlockedChanged a7adath_gcsBlockedChanged)
    {

        Message msg = new Message();
        msg.obj = a7adath_gcsBlockedChanged;
        mhandle.sendMessageDelayed(msg, 0);
    }

    @Subscribe
    public void onEvent(Event_ProtocolChanged event_protocolChanged) {

        Message msg = new Message();
        msg.obj = event_protocolChanged;
        mhandle.sendMessageDelayed(msg, 0);
    }

    @Subscribe
    public void onEvent(GUIEvent_UpdateConnection guiEvent_updateConnection) {

        Message msg = new Message();
        msg.obj = guiEvent_updateConnection;
        mhandle.sendMessageDelayed(msg, 0);
    }

    @Subscribe
    public void onEvent(GUIEvent_MissionServerChanged guiEvent_missionServerChanged) {

        Message msg = new Message();
        msg.obj = guiEvent_missionServerChanged;
        mhandle.sendMessageDelayed(msg, 0);
    }

    /***
     * AN-0052: in native mode the comm-server link edges arrive from the
     * databus (AndruavDeBusClient), not as WS socket events - forward so
     * the Com tile and menu gating refresh on the UI thread.
     */
    @Subscribe
    public void onEvent(GUIEvent_CommLineChanged guiEvent_commLineChanged) {

        Message msg = new Message();
        msg.obj = guiEvent_commLineChanged;
        mhandle.sendMessageDelayed(msg, 0);
    }

    @Subscribe
    public void onEvent(final _7adath_FPVStreamingStatusChanged a7adath_fpvStreamingStatusChanged) {

        Message msg = new Message();
        msg.obj = a7adath_fpvStreamingStatusChanged;
        mhandle.sendMessageDelayed(msg, 0);
    }

    @Subscribe
    public void onEvent(EventLoginClient event_LoginClient) {

        Message msg = new Message();
        msg.obj = event_LoginClient;
        mhandle.sendMessageDelayed(msg, 0);
    }


    @Subscribe
    public void onEvent(Andruav_2MR Andruav_2MR) {

        // sendMessageToModule all System messages and some of Communication messages
        Message msg = new Message();

        if (!Andruav_2MR.MessageRouting.equals(AndruavWSClientBase.MESSAGE_TYPE_SYSTEM)) {
            // only system message passes.
            return;
        }
        msg.obj = Andruav_2MR;
        mhandle.sendMessageDelayed(msg, 0);
    }


    @Subscribe
    public void onEvent(EventSocketState event) {
        Message msg = new Message();
        msg.obj = event;
        mhandle.sendMessageDelayed(msg, 100);
    }

    /***
     * AN-0069: in native mode de_mavlink telemetry arrives over the
     * databus and lands as the same *Ready events the WS path posts;
     * kick the FCB tile + Flight Telemetry card refresh on each beat.
     * In Java mode the DroneKit path already drives the refresh, so this
     * is gated to native mode to avoid double work at telemetry rates.
     */
    @Subscribe
    public void onEvent(final Event_IMU_Ready event) {
        if (NativeUnitController.isNativeMode()) {
            EventBus.getDefault().post(new GUIEvent_UpdateConnection(event.mAndruavWe7da));
        }
    }

    @Subscribe
    public void onEvent(final Event_GPS_Ready event) {
        if (NativeUnitController.isNativeMode()) {
            EventBus.getDefault().post(new GUIEvent_UpdateConnection(event.mAndruavWe7da));
        }
    }

    @Subscribe
    public void onEvent(final Event_Battery_Ready event) {
        if (NativeUnitController.isNativeMode()) {
            EventBus.getDefault().post(new GUIEvent_UpdateConnection(event.mAndruavWe7da));
        }
    }

    ///////////////////






    private void doProgressDialog() {

        if ((mprogressDialog != null) && (mprogressDialog.isShowing())) {
            // already showing while retrying: keep it up instead of flashing it off & on.
            return;
        }

        mRetryCount = 0;

        final View view = LayoutInflater.from(this).inflate(R.layout.dialog_connect_progress, null);
        mprogressDialogMessage = view.findViewById(R.id.dialogconnect_txtMessage);
        mprogressDialogMessage.setText(getString(ap.andruavmiddlelibrary.R.string.gen_step1) + getString(ap.andruavmiddlelibrary.R.string.action_init));

        final Button btnStop = view.findViewById(R.id.dialogconnect_btnStop);
        btnStop.setOnClickListener(v -> stopConnectionRetry());

        mprogressDialog = new AlertDialog.Builder(Me).setView(view).setCancelable(false).create();
        if (mprogressDialog.getWindow() != null) {
            mprogressDialog.getWindow().setBackgroundDrawable(new android.graphics.drawable.ColorDrawable(android.graphics.Color.TRANSPARENT));
        }
        mprogressDialog.show();
    }

    /***
     * Stops any pending connect/reconnect attempt so the user can change login settings
     * instead of waiting for a retry cycle to end.
     */
    private void stopConnectionRetry() {
        mRetryCount = 0;
        exitProgressDialog();
        doLogout();
        EventBus.getDefault().post(new EventSocketState(EventSocketState.ENUM_SOCKETSTATE.onDisconnect, "manual closing"));
    }

    protected void progressDialogSetMessage(CharSequence message) {
        if (mprogressDialogMessage != null) {   // as we can reach this point with other messages when  the dialog is off
            // http://localhost:8080/mantis/view.php?id=30

            mprogressDialogMessage.setText(message);
        }
    }


    /***
     * Blocks the home page with a spinner while the native module processes
     * shut down after Disconnect, so the user does not tap into a half-stopped
     * stack. Dismissed once de_comm and de_mavlink are gone.
     */
    private void showStoppingDialog() {
        final View view = LayoutInflater.from(this).inflate(R.layout.dialog_connect_progress, null);
        ((TextView) view.findViewById(R.id.dialogconnect_txtTitle)).setText(R.string.home_native_disconnecting);
        ((TextView) view.findViewById(R.id.dialogconnect_txtMessage)).setText(R.string.home_native_stopping);
        view.findViewById(R.id.dialogconnect_btnStop).setVisibility(View.GONE);
        final AlertDialog dialog = new AlertDialog.Builder(Me).setView(view).setCancelable(false).create();
        if (dialog.getWindow() != null) {
            dialog.getWindow().setBackgroundDrawable(new android.graphics.drawable.ColorDrawable(android.graphics.Color.TRANSPARENT));
        }
        dialog.show();
        NativeUnitController.whenNativeStackDown(() -> {
            if (!isFinishing() && !isDestroyed() && dialog.isShowing()) {
                dialog.dismiss();
            }
            updateServerCard();
            updateConnectionIconsStatus(AndruavEngine.getAndruavWSStatus(), AndruavEngine.getAndruavWSAction());
        });
    }

    private void exitProgressDialog() {
        //Update UI here if needed
        if (mprogressDialog != null) {
            mprogressDialog.dismiss();
        }
    }


    private void UIHandler() {

        mhandle = new Handler() {
            @Override
            public void handleMessage(Message msg) {

                if (msg.obj instanceof Event_ProtocolChanged)
                {
                    updateFCBButton();
                }
                else if (msg.obj instanceof GUIEvent_UpdateConnection)
                {
                    // FCB connect/disconnect (e.g. FcbConnectionSheet's Disconnect button)
                    // posts this - refresh the FCB/IMU/FPV tiles and Flight Telemetry card.
                    updateFCBButton();
                }
                else if (msg.obj instanceof GUIEvent_MissionServerChanged)
                {
                    // HubConnectionSheet posts this after Save - refresh the Mission Server card.
                    updateServerCard();
                }
                else if (msg.obj instanceof GUIEvent_CommLineChanged)
                {
                    // AN-0052: de_comm's comm-server link edged - re-gate
                    // the Com tile + menu items on the new link state.
                    updateConnectionIconsStatus(AndruavEngine.getAndruavWSStatus(), AndruavEngine.getAndruavWSAction());
                }
                else if (msg.obj instanceof _7adath_FPVStreamingStatusChanged)
                {
                    updateFPVButton();
                }
                else if (msg.obj instanceof Event_UDP_Proxy)
                {
                    Event_UDP_Proxy event_udp_proxy = (Event_UDP_Proxy) msg.obj;
                    if (AndruavSettings.andruavWe7daBase.isUdpProxyEnabled()) {
                        AndruavEngine.notification().Speak(getString(com.andruav.protocol.R.string.udp_proxy_en));
                    }
                    else
                    {
                        AndruavEngine.notification().Speak(getString(com.andruav.protocol.R.string.udp_proxy_dis));
                    }

                    AndruavFacade.sendUdpProxyStatus(null);

                }
                else if (msg.obj instanceof Event_GCSBlockedChanged)
                {
                    updateFCBButton();
                }
                else if (msg.obj instanceof EventLoginClient) {   //Event Login Client Handling

                    EventLoginClient eventLoginClient = (EventLoginClient) msg.obj;
                    switch (eventLoginClient.LastError) {
                        case LoginClient.ERR_SUCCESS:
                            exitProgressDialog();
                            AndruavSettings.Account_SID = eventLoginClient.Parameters.get(LoginClient.CONST_SENDER_ID);
                            AndruavSettings.andruavWe7daBase.setPermissions(eventLoginClient.Parameters.get(LoginClient.CONST_PERMISSION));
                            if (!AndruavSettings.andruavWe7daBase.canBeDrone())
                            {
                                // cannot be in this Mode
                                progressDialogSetMessage(getString(ap.andruavmiddlelibrary.R.string.gen_step2) + getString(ap.andruavmiddlelibrary.R.string.err_per_bad_mode));
                                AndruavEngine.notification().Speak(getString(ap.andruavmiddlelibrary.R.string.err_per_bad_mode));
                                return ;
                            }

                            // used when logging using authentication server.
                            // till now the only authentication server is Andruav.com
                            AndruavSettings.WebServerURL = eventLoginClient.Parameters.get(LoginClient.CONST_COMM_SERVER_PUBLIC_HOST);
                            AndruavSettings.WebServerPort = eventLoginClient.Parameters.get(LoginClient.CONST_COMM_SERVER_PORT);
                            AndruavSettings.WEBMOFTA7 = eventLoginClient.Parameters.get(LoginClient.CONST_COMM_SERVER_LOGIN_TEMP_KEY);

                            progressDialogSetMessage(getString(ap.andruavmiddlelibrary.R.string.gen_step2) + getString(ap.andruavmiddlelibrary.R.string.gen_accesscodevalid));
                            AndruavEngine.notification().Speak(getString(ap.andruavmiddlelibrary.R.string.gen_accesscodevalid));
                            startAndruavConnection();
                            break;
                        case LoginClient.ERR_OLD_APP_VERSION:
                            exitProgressDialog();
                            AndruavEngine.notification().Speak(getString(ap.andruavmiddlelibrary.R.string.err_old_app_version));
                            final String appPackageName = getPackageName(); // getPackageName() from Context or Activity object
                            try {
                                startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse("market://details?id=" + appPackageName)));
                            } catch (android.content.ActivityNotFoundException anfe) {
                                startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse("http://play.google.com/store/apps/details?id=" + appPackageName)));
                            }
                            break;
                        case LoginClient.ERR_SUCCESS_DISPLAY_MESSAGE:
                            exitProgressDialog();
                            AndruavEngine.notification().Speak(eventLoginClient.LastMessage);
                            DialogHelper.doModalDialog(Me, "Login", eventLoginClient.LastMessage, null);
                            break;
                        case LoginClient.ERR_SERVER_UNREACHABLE:
                            mRetryCount++;
                            maybeShowUntrustedCertDialog();
                            progressDialogSetMessage(getString(ap.andruavmiddlelibrary.R.string.gen_retrying) + " (" + mRetryCount + ")");
                            mhandle.postDelayed(new Runnable() {
                                @Override
                                public void run() {
                                    if (pauseToExit || isDisconnect)
                                    {
                                        // user pressed Stop while we were waiting to retry.
                                        exitProgressDialog();
                                        return;
                                    }
                                    doLogin(true);

                                }
                            },1000);
                            break;
                        default:
                            Intent intent = new Intent(Me, GUI.getLoginActivity());
                            intent.setFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP);
                            intent.putExtra(LoginClient.CONST_ERROR, (byte) LoginClient.ERR_ACCOUNT_NOT_FOUND);
                            startActivity(intent);
                            break;
                    }

                }   // EOF EventLoginClient
                else if (msg.obj instanceof EventSocketState) {
                    EventSocketState eventSocketState = (EventSocketState) msg.obj;
                    if (eventSocketState.SocketState == EventSocketState.ENUM_SOCKETSTATE.onConnect) {
                        updateConnectionIconsStatus(AndruavEngine.getAndruavWSStatus(), AndruavEngine.getAndruavWSAction());
                        progressDialogSetMessage(getString(ap.andruavmiddlelibrary.R.string.gen_step3) + getString(ap.andruavmiddlelibrary.R.string.gen_hostfound));
                    } else if (eventSocketState.SocketState == EventSocketState.ENUM_SOCKETSTATE.onDisconnect) {
                        if (isDisconnect || (mprogressDialog == null) || (!mprogressDialog.isShowing())) {
                            // user-initiated stop, or we were not in the middle of a connect attempt.
                            exitProgressDialog();
                        } else {
                            // mid-connect failure: keep the dialog (with its Stop button) up while it retries in the background.
                            mRetryCount++;
                            progressDialogSetMessage(getString(ap.andruavmiddlelibrary.R.string.gen_retrying) + " (" + mRetryCount + ")");
                        }
                        updateConnectionIconsStatus(AndruavEngine.getAndruavWSStatus(), AndruavEngine.getAndruavWSAction());


                    } else if (eventSocketState.SocketState == EventSocketState.ENUM_SOCKETSTATE.onError) {
                        maybeShowUntrustedCertDialog();
                        if (isDisconnect || (mprogressDialog == null) || (!mprogressDialog.isShowing())) {
                            exitProgressDialog();
                        } else {
                            mRetryCount++;
                            progressDialogSetMessage(getString(ap.andruavmiddlelibrary.R.string.gen_retrying) + " (" + mRetryCount + ")");
                        }
                        updateConnectionIconsStatus(AndruavEngine.getAndruavWSStatus(), AndruavEngine.getAndruavWSAction());


                    } else if (eventSocketState.SocketState == EventSocketState.ENUM_SOCKETSTATE.onMessage) {

                    }
                } else if (msg.obj instanceof Andruav_2MR) {
                    //onFinalConnectionSucceededCalled = false;
                    Andruav_2MR eventWSComm = (Andruav_2MR) msg.obj;

                    if ((eventWSComm.IsReceived) && (eventWSComm.MessageRouting.equals(AndruavWSClientBase.MESSAGE_TYPE_SYSTEM))) { // Pass system messages only as this part is used for login.
                        if (eventWSComm.andruavMessageBase instanceof AndruavSystem_ConnectedCommServer) {
                            onFinalConnectionSucceededCalled = false;
                            if (!eventWSComm.IsErr) {
                                text = getString(ap.andruavmiddlelibrary.R.string.gen_step4) + getString(ap.andruavmiddlelibrary.R.string.gen_hostfound);
                            } else {
                                text = "<br><font color=#F75050>" + getString(ap.andruavmiddlelibrary.R.string.err_hostnotfound) + "</font>";
                                AndruavEngine.notification().Speak(getString(ap.andruavmiddlelibrary.R.string.gen_connectionlost));
                            }
                            progressDialogSetMessage(Html.fromHtml(text));
                            if (!eventWSComm.IsErr) {
                                text += "<br><font color=#75A4D3>" + getString(ap.andruavmiddlelibrary.R.string.gen_ws_registered) + "</font'>";
                                updateConnectionIconsStatus(AndruavEngine.getAndruavWSStatus(),AndruavEngine.getAndruavWSAction());
                                AndruavEngine.getAndruavWS().sendPing();

                            } else {
                                text += "<br><font color=#F75050>" + getString(ap.andruavmiddlelibrary.R.string.err_ws_replicatedid) + "</font'>";
                                AndruavEngine.notification().Speak(getString(ap.andruavmiddlelibrary.R.string.err_ws_replicatedid));
                                AndruavEngine.getAndruavWS().disconnect();
                            }

                            progressDialogSetMessage(Html.fromHtml(text));
                            return;

                        }

                        //text = "<br><font color=#36AB36>" + eventWSComm.GroupName + "</font>.<font color=#75A4D3>" + eventWSComm.PartyID + "</font>.";
                        text = "<br><font color=#36AB36>" + eventWSComm.groupName + "</font>.<font color=#75A4D3>" + AndruavSettings.andruavWe7daBase.UnitID + "</font>.";

                        if ((eventWSComm.andruavMessageBase instanceof AndruavSystem_EnteredChatRoom)) {
                            if (!eventWSComm.IsErr) {
                                text += "<br><font color=#75A4D3>" + getString(ap.andruavmiddlelibrary.R.string.gen_ws_registered) + "</font'>";
                                updateConnectionIconsStatus(AndruavEngine.getAndruavWSStatus(),AndruavEngine.getAndruavWSAction());
                                AndruavEngine.getAndruavWS().sendPing();

                            } else {
                                text += "<br><font color=#F75050>" + getString(ap.andruavmiddlelibrary.R.string.err_ws_replicatedid) + "</font'>";
                                AndruavEngine.notification().Speak(getString(ap.andruavmiddlelibrary.R.string.err_ws_replicatedid));
                                AndruavEngine.getAndruavWS().disconnect();
                            }

                            progressDialogSetMessage(Html.fromHtml(text));

                        } else if (eventWSComm.andruavMessageBase instanceof AndruavSystem_Ping) {
                            if (!eventWSComm.IsErr) {


                                text += "<br><font color=#75A4D3>" + getString(R.string.toast_msg_duration, eventWSComm.timeStamp) + "</font'>";
                                Toast.makeText(Me, getString(R.string.toast_ping_time, eventWSComm.timeStamp), Toast.LENGTH_LONG).show();
                                if (!onFinalConnectionSucceededCalled) onFinalConnectionSucceeded();
                            } else {
                                text += "<br><font color=F75050>" + getString(ap.andruavmiddlelibrary.R.string.err_ws_cmd_ping) + "</font'>";
                            }

                            progressDialogSetMessage(Html.fromHtml(text));

                            exitProgressDialog();

                        }
                    }  // end IsRecieved = true
                }
            }
        };
    }

    /***
     * Called after Register and successful ping
     */
    private void onFinalConnectionSucceeded() {
        App.nextTimeEvent =0; //reset
        App.isDone =false; //reset
        onFinalConnectionSucceededCalled = true;
        AndruavSettings.andruavWe7daBase.setShutdown(false);
        AndruavFacade.broadcastID(); // tell them I am online
        AndruavFacade.requestID();  // guys !! who are there ?
        AndruavFacade.sendID((AndruavUnitBase)null); // guys I am here
        App.startSensorService();



        AndruavSettings.loadGenericPermanentTasks();
        AndruavSettings.loadMyPermanentTasksByPartyID();

        if (Preference.isAutoFCBConnect(null))
        {
            TelemetryModeer.connectToPreferredConnection(Me,false);
        }
    }


    private void init() {
    }

    private void initGUI() {


        if (isInEditMode) return;

        mBtnMenu = findViewById(R.id.home_btn_menu);
        mBtnMenu.setOnClickListener(this::showOverflowMenu);

        mBtnSound = findViewById(R.id.home_btn_sound);
        mBtnSound.setOnClickListener(v -> onToggleSound());
        updateSoundIcon();

        // cycles Dark -> Light -> Sun and recreates so it applies at once
        findViewById(R.id.home_btn_theme).setOnClickListener(v -> {
            AppThemes.cycle(this);
            AppThemes.markThemeSwitch(this);
            recreate();
        });

        mCardServer = findViewById(R.id.home_card_server);
        mDotServer = findViewById(R.id.home_dot_server);
        mTxtServerStatus = findViewById(R.id.home_txt_server_status);
        mTxtServerSubtitle = findViewById(R.id.home_txt_server_subtitle);
        mBtnServerSignIn = findViewById(R.id.home_btn_server_signin);
        mBtnServerConnect = findViewById(R.id.home_btn_server_connect);
        mBtnServerDisconnect = findViewById(R.id.home_btn_server_disconnect);
        mTxtServerConnecting = findViewById(R.id.home_txt_server_connecting);
        mBtnServerSignIn.setOnClickListener(v -> doSignOut());
        mBtnServerConnect.setOnClickListener(v -> onServerConnectToggle(true));
        mBtnServerDisconnect.setOnClickListener(v -> onServerConnectToggle(false));

        mTxtTelemetryStatus = findViewById(R.id.home_txt_telemetry_status);
        mGroupTelemetryLinked = findViewById(R.id.home_group_telemetry_linked);
        mTxtDroneName = findViewById(R.id.home_txt_drone_name);
        mTxtDroneSubtitle = findViewById(R.id.home_txt_drone_subtitle);
        mTxtGps = findViewById(R.id.home_txt_gps);
        mTxtBattery = findViewById(R.id.home_txt_battery);
        mTxtSignal = findViewById(R.id.home_txt_signal);
        mImgGps = findViewById(R.id.home_img_gps);
        mImgBattery = findViewById(R.id.home_img_battery);
        mImgSignal = findViewById(R.id.home_img_signal);
        mImgGlobe = findViewById(R.id.home_img_globe);
        mTxtTelemetryHelper = findViewById(R.id.home_txt_telemetry_helper);
        mTxtTelemetryUdp = findViewById(R.id.home_txt_telemetry_udp);
        mBtnEnableTelemetry = findViewById(R.id.home_btn_enable_telemetry);
        if (mBtnEnableTelemetry != null) {
            mBtnEnableTelemetry.setOnClickListener(v -> requestTelemetryProxyToggle());
        }

        mTileImu = findViewById(R.id.home_tile_imu);
        mTileFpv = findViewById(R.id.home_tile_fpv);
        mTileCom = findViewById(R.id.home_tile_com);
        mTileFcb = findViewById(R.id.home_tile_fcb);
        mIconImu = findViewById(R.id.home_icon_imu);
        mIconFpv = findViewById(R.id.home_icon_fpv);
        mIconCom = findViewById(R.id.home_icon_com);
        mIconFcb = findViewById(R.id.home_icon_fcb);
        mStateImu = findViewById(R.id.home_state_imu);
        mStateFpv = findViewById(R.id.home_state_fpv);
        mStateCom = findViewById(R.id.home_state_com);
        mStateFcb = findViewById(R.id.home_state_fcb);

        // AN-0134: the IMU tile became PHONE - same tile ids, new label/icon and
        // the tabbed PhoneActivity behind it. The label TextView has no id; it is
        // the first child of the caption group that also holds home_state_imu.
        mIconImu.setImageResource(R.drawable.ic_home_phone);
        final View captionGroup = (View) mStateImu.getParent();
        if ((captionGroup instanceof ViewGroup)
                && (((ViewGroup) captionGroup).getChildAt(0) instanceof TextView)) {
            ((TextView) ((ViewGroup) captionGroup).getChildAt(0)).setText(R.string.home_tile_phone);
        }

        mTileImu.setOnClickListener(v -> startActivity(new Intent(MainScreen.this, PhoneActivity.class)));
        mTileFpv.setOnClickListener(v -> FPVActivityFactory.startFPVActivity(MainScreen.this));
        mTileCom.setOnClickListener(v -> HubConnectionSheet.newInstance().show(getSupportFragmentManager(), HubConnectionSheet.TAG));
        mTileFcb.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View view) {

                FcbConnectionSheet.newInstance().show(getSupportFragmentManager(), FcbConnectionSheet.TAG);

            }
        });

        // Define UI Handler
        UIHandler();

        App.notification.showSnack(INotification.NOTIFICATION_TYPE_NORMAL, "Info", "Andruav version: " + App.versionName);

        updateServerCard();
        buildVoiceRow();
        updateModuleTiles();
    }


    /**
     * VC-9: builds the push-to-listen / push-to-talk row under the module tiles. It is
     * added programmatically (no layout change) and stays hidden until a remote unit
     * advertises ns=microphone or ns=speaker - see updateVoiceRow().
     */
    private void buildVoiceRow() {
        final View tilesGrid = (View) mTileFcb.getParent();
        final ViewGroup contentColumn = (ViewGroup) tilesGrid.getParent();
        if (contentColumn == null) return;

        final int margin = (int) (10 * getResources().getDisplayMetrics().density);

        mVoiceRow = new LinearLayout(this);
        mVoiceRow.setOrientation(LinearLayout.HORIZONTAL);
        final LinearLayout.LayoutParams rowParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        rowParams.topMargin = margin;
        mVoiceRow.setLayoutParams(rowParams);
        mVoiceRow.setVisibility(View.GONE);

        mBtnVoiceListen = buildVoiceButton("LISTEN", VoiceChannelController.CHANNEL_LISTEN, margin);
        mBtnVoiceTalk = buildVoiceButton("TALK", VoiceChannelController.CHANNEL_TALK, margin);
        mVoiceRow.addView(mBtnVoiceListen);
        mVoiceRow.addView(mBtnVoiceTalk);

        contentColumn.addView(mVoiceRow, contentColumn.indexOfChild(tilesGrid) + 1);

        mVoiceController.setStateListener(this::updateVoiceRow);
    }

    private Button buildVoiceButton(final String label, final String channel, final int margin) {
        final Button button = new Button(this, null, android.R.attr.buttonStyleSmall);
        final LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        params.setMarginStart(margin / 2);
        params.setMarginEnd(margin / 2);
        button.setLayoutParams(params);
        button.setText(label);
        button.setOnTouchListener((view, event) -> {
            final int action = event.getActionMasked();
            if (action == MotionEvent.ACTION_DOWN) {
                onVoicePressed(channel);
            }
            else if ((action == MotionEvent.ACTION_UP) || (action == MotionEvent.ACTION_CANCEL)) {
                mVoiceController.release();
            }
            return true;
        });
        return button;
    }

    private void onVoicePressed(final String channel) {
        if (VoiceChannelController.CHANNEL_TALK.equals(channel)
                && !CheckAppPermissions.checkPermission(this, Manifest.permission.RECORD_AUDIO)) {
            CheckAppPermissions.checkPermissionAndRequest(this,
                    Manifest.permission.RECORD_AUDIO, "Voice talk needs the microphone.");
            return;
        }
        mVoiceController.press(this, channel);
    }

    /**
     * Gates the voice row on the remote-unit capability registry: Listen shows only when
     * a remote unit advertises ns=microphone, Talk only for ns=speaker; the row hides
     * when neither exists. Held buttons stay pressed-looking via isEnabled gating - one
     * channel at a time (half duplex).
     */
    private void updateVoiceRow() {
        if (mVoiceRow == null) return;

        final UnitVoiceRegistry registry = UnitVoiceRegistry.getInstance();
        final boolean micAvailable = registry.findUnitWith(UnitVoiceRegistry.NS_MICROPHONE) != null;
        final boolean spkAvailable = registry.findUnitWith(UnitVoiceRegistry.NS_SPEAKER) != null;

        mVoiceRow.setVisibility((micAvailable || spkAvailable) ? View.VISIBLE : View.GONE);

        final String heldChannel = mVoiceController.getHeldChannel();
        mBtnVoiceListen.setEnabled(micAvailable && (heldChannel == null
                || VoiceChannelController.CHANNEL_LISTEN.equals(heldChannel)));
        mBtnVoiceTalk.setEnabled(spkAvailable && (heldChannel == null
                || VoiceChannelController.CHANNEL_TALK.equals(heldChannel)));
    }




    /**
     * Login to AndruavAuthenticator
     * @param Connect
     */
    protected void doLogin(boolean Connect) {
        Log.d("ws","doLogin");

        onFinalConnectionSucceededCalled = false;

        /* GARBAGE http://www.scriptscoop.net/t/9fc9e0b24f55/how-can-i-turn-off-on-4g-data-programmatically-on-android.html
        try {


            final ConnectivityManager conman = (ConnectivityManager) this.getSystemService(Context.CONNECTIVITY_SERVICE);
        final Class conmanClass = Class.forName(conman.getClass().getName());
        final Field iConnectivityManagerField = conmanClass.getDeclaredField("mService");
        iConnectivityManagerField.setAccessible(true);
        final Object iConnectivityManager = iConnectivityManagerField.get(conman);
        final Class iConnectivityManagerClass = Class.forName(iConnectivityManager.getClass().getName());
        final Method setMobileDataEnabledMethod = iConnectivityManagerClass.getDeclaredMethod("isNetworkTypeValid", Integer.TYPE);
        setMobileDataEnabledMethod.setAccessible(true);

            setMobileDataEnabledMethod.invoke(iConnectivityManager, true);
        } catch (Exception e) {
            e.printStackTrace();
        }
        */

        //final JSch jsch = new JSch();
        //SshConnection ssh = new SshConnection("192.168.1.2","ss","ss",null);
        RemoteControl.loadDualRates();



//        if (DeviceManagerFacade.isRunningOnEmulator()) {
//            AndruavEngine.log().logException(AndruavSettings.Account_SID, "emulator", new Exception("I am on a simulator"));
//
//        }

        if (AndruavEngine.isAndruavWSStatus(SOCKETSTATE_REGISTERED)) {
            return; // I am already connected.
        }


        if (!PreferenceValidator.isValidWebRTC())
        {
            DialogHelper.doModalDialog(this, getString(ap.andruavmiddlelibrary.R.string.pref_gr_fpv_stunserver), getString(ap.andruavmiddlelibrary.R.string.err_rtc_nostunserver), null,
                    new DialogInterface.OnClickListener() {
                        public void onClick(DialogInterface dialog, int whichButton) {

                            doSettings();
                        }
                    });
            return;
        }



        // Test IP connection Including Tethering
        NetInfoAdapter.Update();

        if (!NetInfoAdapter.isConnected()) {   // No Internet Access
            Log.d("ws","isConnected is false");
            DialogHelper.doModalDialog(this, getString(ap.andruavmiddlelibrary.R.string.gen_connection), getString(ap.andruavmiddlelibrary.R.string.err_no_internet), null);
            return;
        }

        if (Connect) {
            Log.d("ws","isConnected Connect");

            AndruavInternalCommands.init();
            isDisconnect = false;

            if (PreferenceValidator.isInvalidLoginCode()) {
                // you need internt connection here to register for the first time
                if ((!FeatureSwitch.IGNORE_NO_INTERNET_CONNECTION) && (!NetInfoAdapter.isHasValidIPAddress())) {   // No Internet Access
                    DialogHelper.doModalDialog(this, getString(ap.andruavmiddlelibrary.R.string.gen_connection), getString(ap.andruavmiddlelibrary.R.string.err_no_internet), null);
                    //   AndruavMo7arek.log().log(AndruavSettings.AccessCode, "No-Net", NetInfoAdapter.DebugStr);

                    return;
                }

                startActivity(new Intent(MainScreen.this, GUI.getLoginActivity()));

                return;
            }


            // Connect Globally
            try {
                AndruavSettings.AuthIp = Preference.getAuthServerURL(null);
                AndruavSettings.AuthPort =Preference.getAuthServerPort(null);

                LoginClient.ValidateAccount(Preference.getLoginUserName(null), Preference.getLoginAccessCode(null),Preference.getWebServerGroupName(null), null);

                doProgressDialog();
            } catch (UnsupportedEncodingException e) {
                AndruavEngine.log().logException("exception_log", e);
                DialogHelper.doModalDialog(this, getString(ap.andruavmiddlelibrary.R.string.action_login), getString(ap.andruavmiddlelibrary.R.string.err_loginfailed), null);
            }

        }
    }

    /***
     * logout from AndruavAuthenticator & AndruavServer
     */
    protected void doLogout() {

        isDisconnect = true;
        AndruavSettings.andruavWe7daBase.setShutdown(true);
        App.stopAndruavWS(false);

        AndruavSettings.andruavWe7daBase.getMohemmaMapBase().clear();
        AndruavEngine.getAndruavWe7daMapBase().clear();
        App.stopSensorService();
    }

    protected void updateConnectionIconsStatus(final int status, final int  action) {
        if (miConnect == null) return; // issue 42
        // AN-0052: in native mode the WS socket state follows the databus
        // module lifetime - it stays up after the comm-server link drops.
        // Gate on the comm line de_comm reports (ms.g / d_cl_*) instead.
        final boolean nativeMode = NativeUnitController.isNativeMode();
        final int effectiveStatus = nativeMode ? NativeUnitController.effectiveSocketState() : status;
        final int effectiveAction = nativeMode ? SOCKETACTION_NONE : action;
        updateButtonsStatus(effectiveStatus, effectiveAction);
        if (nativeMode && effectiveStatus == SOCKETSTATE_CONNECTED) {
            // CONNECTED in native mode means module procs are still
            // settling to STOPPED - re-gate once they land so a DISCONNECT
            // does not leave the menu/tiles stuck in CONNECTED.
            mhandle.postDelayed(() -> updateConnectionIconsStatus(
                    AndruavEngine.getAndruavWSStatus(), AndruavEngine.getAndruavWSAction()), 1500);
        }
        updateServerCard();
        updateModuleTiles(); // Com tile (and dependents) track server link too - keep in sync.
        // server-card globe mirrors the comm-line state - green only once online
        tintStatIcon(mImgGlobe, ThemeColors.get(this,
                effectiveStatus == SOCKETSTATE_REGISTERED
                        ? R.attr.deGood : R.attr.deIconMuted));
        switch (effectiveStatus) {
            case SOCKETSTATE_CONNECTED:
                miConnect.setIcon(R.drawable.connected_w_32x32);
              break;
            case SOCKETSTATE_DISCONNECTED:
                miConnect.setIcon(R.drawable.connect_w_32x32);
                AndruavEngine.notification().Speak(getString(ap.andruavmiddlelibrary.R.string.gen_connectiondisconnected));
                break;
            case SOCKETSTATE_ERROR:
                if (!isDisconnect) {
                    miConnect.setIcon(R.drawable.connected_error_32x32);
               } else {
                    miConnect.setIcon(R.drawable.connect_w_32x32);
                    AndruavEngine.notification().Speak(getString(ap.andruavmiddlelibrary.R.string.gen_connectiondisconnected));
                }
                break;
            case SOCKETSTATE_FREASH:
                miConnect.setIcon(R.drawable.connect_w_32x32);
                App.soundManager.playSound(SoundManager.SND_ERR);
                break;
            case SOCKETSTATE_REGISTERED:
                miConnect.setIcon(R.drawable.connected_color_32x32);
                break;
        }
    }

    protected void updateButtonsStatus(final int status, final int action) {

        boolean enabled = true;
        boolean BigButtonsenabled = true;

        if (action == SOCKETACTION_CONNECTING)
        {
            BigButtonsenabled = false;
            enabled = false;

        }
        else {

            switch (status) {
                case SOCKETSTATE_CONNECTED:
                    BigButtonsenabled = false;
                    enabled = false;
                    break;
                case SOCKETSTATE_REGISTERED:
                    enabled = false;
                    BigButtonsenabled = true;
                    break;

                case SOCKETSTATE_ERROR:
                    enabled = true;
                    BigButtonsenabled = false;
                    break;
                case SOCKETSTATE_FREASH:
                    enabled = true;
                    BigButtonsenabled = true;
                    break;
                case SOCKETSTATE_DISCONNECTED:
                    enabled = true;
                    BigButtonsenabled = true;
                    break;
            }

        }
        mMenu.findItem(R.id.mi_main_ResetFactory).setEnabled(enabled);
        mMenu.findItem(R.id.mi_main_signout).setEnabled(enabled);
        mMenuActionsEnabled = enabled;

        mTileCom.setEnabled(BigButtonsenabled && enabled);

        mTileFcb.setEnabled(BigButtonsenabled);
        /* AN-0141: the PHONE tile gates like the FCB tile - the SMS tab's
         * editors and the DRY RUN / LIVE TEST sheet are meant to be used
         * during a live link, so the tile stays enabled when connected. */
        mTileImu.setEnabled(BigButtonsenabled);
        mTileFpv.setEnabled(BigButtonsenabled);

        mMenu.findItem(R.id.mi_main_Settings_drone).setEnabled(enabled);
        mSettingsEnabled = enabled;
    }

    protected void updateFCBButton() {
        updateModuleTiles();
    }

    protected void updateFPVButton() {
        updateModuleTiles();
    }

    /***
     * Recomputes the PHONE/FPV/Com/FCB module tile styling and the Flight Telemetry
     * card from current connection state, per the Home screen redesign state rules:
     * PHONE shows the SMS gate state (green SMS ON · N CONTACTS when SMS commands
     * are enabled, gray OFFLINE otherwise), FPV follows the FCB link, Com follows
     * the Mission Server link, FCB reflects both (green when linked, blue when
     * server-connected but not yet linked, gray otherwise).
     */
    private void updateModuleTiles() {
        final boolean nativeMode = NativeUnitController.isNativeMode();
        // AN-0052: in native mode "server live" is the comm line de_comm
        // reports (ms.g / d_cl_*), not module processes running or the
        // bus client's socket state - both survive a dropped server link.
        final boolean serverConnected = nativeMode
                ? NativeUnitController.effectiveSocketState() == SOCKETSTATE_REGISTERED
                : AndruavEngine.isAndruavWSStatus(SOCKETSTATE_REGISTERED);
        // AN-0069: in native mode "FC linked" means de_mavlink reports a
        // real FC (1004 TP) and its 6502 stream is arriving for this unit.
        final boolean fcbConnected = nativeMode
                ? NativeUnitMirror.isOwnFcLinked()
                : TelemetryModeer.getConnectionInfo() != TelemetryModeer.CURRENTCONNECTION_NON;

        // AN-0134: the PHONE tile subtitle reports the SMS gate, not the FCB
        // link - the same key_sms_rx_* preferences Settings edits.
        final boolean smsOn = Preference.isSMSRXEnabled(null);
        setTileState(mTileImu, mIconImu, mStateImu,
                smsOn ? TileState.GREEN : TileState.GRAY,
                smsOn ? getString(R.string.home_tile_state_sms_on, Preference.getSmsAllowedContacts(null).size())
                        : getString(R.string.home_tile_state_offline));
        setTileState(mTileFpv, mIconFpv, mStateFpv,
                fcbConnected ? TileState.BLUE : TileState.GRAY,
                fcbConnected ? R.string.home_tile_state_ready : R.string.home_tile_state_offline);
        setTileState(mTileCom, mIconCom, mStateCom,
                serverConnected ? TileState.GREEN : TileState.GRAY,
                serverConnected ? R.string.home_tile_state_live : R.string.home_tile_state_offline);

        final TileState fcbState = fcbConnected ? TileState.GREEN : (serverConnected ? TileState.BLUE : TileState.GRAY);
        final float fcbOpacity = fcbConnected ? 1f : (serverConnected ? 0.85f : 0.55f);
        final int fcbCaption = fcbConnected ? R.string.home_tile_state_linked : R.string.home_tile_state_tap_to_link;
        setTileState(mTileFcb, mIconFcb, mStateFcb, fcbState, fcbCaption, fcbOpacity);

        updateTelemetryCard(fcbConnected);
        updateVoiceRow();
    }

    private enum TileState {
        GRAY(R.drawable.bg_home_tile_gray, R.attr.deIconGray, 0.55f),
        BLUE(R.drawable.bg_home_tile_blue, R.attr.deBlueIcon, 1f),
        GREEN(R.drawable.bg_home_tile_green, R.attr.deGood, 1f);

        final int background;
        final int colorAttr;
        final float opacity;

        TileState(int background, int colorAttr, float opacity) {
            this.background = background;
            this.colorAttr = colorAttr;
            this.opacity = opacity;
        }
    }

    private void setTileState(View tile, ImageView icon, TextView caption, TileState state, int captionRes) {
        setTileState(tile, icon, caption, state, getString(captionRes), state.opacity);
    }

    private void setTileState(View tile, ImageView icon, TextView caption, TileState state, CharSequence captionText) {
        setTileState(tile, icon, caption, state, captionText, state.opacity);
    }

    private void setTileState(View tile, ImageView icon, TextView caption, TileState state, int captionRes, float opacity) {
        setTileState(tile, icon, caption, state, getString(captionRes), opacity);
    }

    private void setTileState(View tile, ImageView icon, TextView caption, TileState state, CharSequence captionText, float opacity) {
        tile.setBackgroundResource(state.background);
        final int color = ThemeColors.get(this, state.colorAttr);
        icon.setColorFilter(color, android.graphics.PorterDuff.Mode.SRC_IN);
        icon.setAlpha(opacity);
        caption.setText(captionText);
        caption.setTextColor(color);
        caption.setAlpha(opacity);
    }

    private void updateTelemetryCard(boolean fcbConnected) {
        mTxtTelemetryStatus.setText(fcbConnected ? R.string.home_telemetry_linked : R.string.home_telemetry_not_linked);
        mTxtTelemetryStatus.setTextColor(ThemeColors.get(this,
                fcbConnected ? R.attr.deGood : R.attr.deTextDim));

        mGroupTelemetryLinked.setVisibility(fcbConnected ? View.VISIBLE : View.GONE);
        mTxtTelemetryHelper.setVisibility(fcbConnected ? View.GONE : View.VISIBLE);

        if (!fcbConnected) {
            mImgBattery.setImageResource(R.drawable.ic_home_battery);
            tintStatIcon(mImgGps, ThemeColors.get(this, R.attr.deIconMuted));
            tintStatIcon(mImgBattery, ThemeColors.get(this, R.attr.deIconMuted));
            tintStatIcon(mImgSignal, ThemeColors.get(this, R.attr.deIconMuted));
            return;
        }

        final com.andruav.andruavUnit.AndruavUnitBase unit = AndruavSettings.andruavWe7daBase;

        mTxtDroneName.setText(unit.UnitID);

        final int vehicleType = unit.getVehicleType();
        final String vehicleLabel = (vehicleType >= 0 && vehicleType < VehicleTypes.vechicleTypes.length)
                ? VehicleTypes.vechicleTypes[vehicleType] : "";
        if (NativeUnitController.isNativeMode()) {
            // AN-0069: FC link is de_mavlink's; the me-unit's mirrored
            // fields carry live mode/arm from the 6502/1004 stream.
            final String state = FlightMode.getFlightModeText(unit.getFlightModeFromBoard())
                    + " · " + (unit.IsArmed() ? "ARMED" : "DISARMED");
            mTxtDroneSubtitle.setText(getString(R.string.home_telemetry_subtitle_format,
                    vehicleLabel, "native · " + state));
        } else {
            mTxtDroneSubtitle.setText(getString(R.string.home_telemetry_subtitle_format,
                    vehicleLabel, linkTypeLabel(Preference.getFCBTargetComm(null))));
        }

        final int sats = unit.getActiveIMU().SATC;
        final int batteryPct = (int) unit.LastEvent_Battery.FCB_BatteryRemaining;
        final int signalDbm = unit.getSignalLevel();

        mTxtGps.setText(getString(R.string.home_sats_format, sats));
        mTxtBattery.setText(getString(R.string.home_battery_format, batteryPct));
        // dBm is always negative; Integer.MAX_VALUE / >= 0 means no reading yet
        final boolean signalKnown = signalDbm < 0;
        mTxtSignal.setText(signalKnown
                ? getString(R.string.home_signal_format, signalDbm)
                : getString(R.string.home_signal_unknown));

        tintStatIcon(mImgGps, ThemeColors.get(this, sats >= 8 ? R.attr.deGood
                : sats >= 4 ? R.attr.deAccent : R.attr.deBadText));
        mImgBattery.setImageResource(batteryPct > 50 ? R.drawable.ic_home_battery_full
                : batteryPct > 20 ? R.drawable.ic_home_battery_mid
                : R.drawable.ic_home_battery_low);
        tintStatIcon(mImgBattery, ThemeColors.get(this, batteryPct > 50 ? R.attr.deGood
                : batteryPct > 20 ? R.attr.deAccent : R.attr.deBadText));
        tintStatIcon(mImgSignal, ThemeColors.get(this, !signalKnown ? R.attr.deIconMuted
                : signalDbm > -60 ? R.attr.deGood
                : signalDbm > -70 ? R.attr.deAccent : R.attr.deBadText));

        final boolean proxyOn;
        final boolean streaming;
        final String proxyIp;
        final int proxyPort;
        if (NativeUnitController.isNativeMode()) {
            // the proxy is de_mavlink's: its 1071 status is the only source
            final com.andruav.protocol.commands.textMessages.AndruavMessage_UDPProxy_Info proxy =
                    NativeUnitMirror.ownUdpProxy();
            proxyOn = (proxy != null) && proxy.udp_enabled && (proxy.udp_port != 0);
            streaming = proxyOn && !proxy.udp_paused;
            proxyIp = proxyOn ? proxy.udp_ip : null;
            proxyPort = proxyOn ? proxy.udp_port : 0;
        } else {
            proxyOn = unit.isUdpProxyEnabled()
                    && unit.getUdp_socket_port_3rdparty() != 0;
            final com.andruav.protocol.communication.udpproxy.UDPProxy udpProxy =
                    AndruavEngine.getUDPProxy();
            streaming = proxyOn && (udpProxy != null) && !udpProxy.isPaused();
            proxyIp = unit.getUdp_socket_ip_3rdparty();
            proxyPort = unit.getUdp_socket_port_3rdparty();
        }
        if (proxyOn) {
            mTxtTelemetryUdp.setText(getString(R.string.home_telemetry_udp_format,
                    proxyIp, proxyPort));
            mTxtTelemetryUdp.setTextColor(ThemeColors.get(this,
                    streaming ? R.attr.deGood : R.attr.deBlueIcon));
        } else {
            mTxtTelemetryUdp.setText(R.string.home_telemetry_udp_unavailable);
            mTxtTelemetryUdp.setTextColor(ThemeColors.get(this, R.attr.deAccentText));
        }
        if (mBtnEnableTelemetry != null) {
            mBtnEnableTelemetry.setVisibility(View.VISIBLE);
            mBtnEnableTelemetry.setText(streaming ? R.string.home_btn_disable_telemetry
                    : R.string.home_btn_enable_telemetry);
            mBtnEnableTelemetry.setTextColor(ThemeColors.get(this,
                    streaming ? R.attr.deIconGray : R.attr.deAccentText));
        }
    }

    /**
     * Toggles this unit's own de_mavlink UDP telemetry proxy pair
     * (RemoteExecute 506). The pair reply lands back as a 9008 config,
     * so the card flips to the relay endpoint on the next refresh.
     */
    private void requestTelemetryProxyToggle() {
        final com.andruav.protocol.communication.websocket.AndruavWSClientBase ws =
                AndruavEngine.getAndruavWS();
        if (!(ws instanceof ap.andruav_ap.communication.AndruavDeBusClient)) {
            return;
        }
        try {
            // Same wire messages a GCS sends over {C:108 TELEMETRYCTRL}:
            // streaming -> Act:2 REQUEST_END closes the pair;
            // idle      -> Act:1 REQUEST_START opens it, Act:3 REQUEST_RESUME unpauses.
            final com.andruav.protocol.commands.textMessages.AndruavMessage_UDPProxy_Info proxy =
                    NativeUnitMirror.ownUdpProxy();
            final boolean streaming = (proxy != null) && proxy.udp_enabled
                    && (proxy.udp_port != 0) && !proxy.udp_paused;
            final ap.andruav_ap.communication.AndruavDeBusClient bus =
                    (ap.andruav_ap.communication.AndruavDeBusClient) ws;
            final String target = AndruavSettings.andruavWe7daBase.PartyID;
            for (final int act : (streaming ? new int[]{2} : new int[]{1, 3})) {
                final JSONObject ms = new JSONObject();
                ms.put("C", 108);
                ms.put("Act", act);
                bus.sendBusCommand(target, ms, 1005);
            }
        } catch (Exception ignored) {
        }
    }

    /*** Status tint for the telemetry stat glyphs (gps/battery/signal). */
    private void tintStatIcon(final ImageView icon, @ColorInt final int color) {
        if (icon != null) {
            icon.setColorFilter(color);
        }
    }

    private String linkTypeLabel(int fcbTargetComm) {
        if (fcbTargetComm == Preference.FCB_COM_BT) return "Bluetooth";
        if (fcbTargetComm == Preference.FCB_COM_USB) return "USB";
        if (fcbTargetComm == Preference.FCB_COM_TCP) return "Wi-Fi";
        if (fcbTargetComm == Preference.FCB_COM_UDP) return "UDP";
        return "";
    }

    /**
     * AN-0065: the WS socket events that normally refresh this card never fire
     * in native mode, so the subtitle would freeze on a stale state. While
     * native mode is on, re-arm a short poll so module state stays live.
     */
    private final Runnable mNativeCardRefresh = new Runnable() {
        @Override
        public void run() {
            if (!NativeUnitController.isNativeMode() || isFinishing() || isDestroyed()) {
                return;
            }
            updateServerCard();
            // AN-0301: the FCB sheet DISCONNECT stops the stack with no
            // event, and a lost FC sends none - re-read the FC link here
            // too, so LINKED clears once the 6502 stream ends (4 s).
            updateModuleTiles();
        }
    };

    private void updateServerCard() {
        // C3 (AN-0051): the card must say which stack is active. In native mode
        // the WS socket never connects, so the "connected" state and label come
        // from the module supervisor instead of the Java client.
        final boolean nativeMode = NativeUnitController.isNativeMode();
        // DE-0028: "online" must mean the comm line is up (de_comm's 9100/1061
        // link state via effectiveSocketState), not merely that the module
        // processes run - modules RUNNING while the server socket is dead is
        // an offline unit, and so is a stack whose bus client never attached.
        final boolean connected = nativeMode
                ? NativeUnitController.effectiveSocketState() == AndruavWSClientBase.SOCKETSTATE_REGISTERED
                : AndruavEngine.isAndruavWSStatus(SOCKETSTATE_REGISTERED);

        final String subtitle = Preference.getAuthServerURL(null);
        mTxtServerSubtitle.setText(nativeMode
                ? subtitle + "  ·  " + NativeUnitController.describeNativeState()
                : subtitle);

        mCardServer.setBackgroundResource(connected ? R.drawable.bg_home_card : R.drawable.bg_home_card_warning);
        setViewColor(mDotServer, ThemeColors.get(this,
                connected ? R.attr.deGood : R.attr.deBad));

        // Normal green status text; only a verified-TLS connection gets a
        // small red "SECURED" sub-line. Non-secure shows nothing extra.
        // AN-0132: "SECURED" shows the real state - the --auth_verify_ssl
        // value the running de_comm was started with - not the req_ssl
        // pref. An IP-literal auth host runs with verify off, so no badge.
        final boolean secureConn = connected
                && (nativeMode
                        ? NativeUnitController.isCommTlsVerified()
                        : TlsTrustPolicy.isLastConnectionSecure());
        final String mainText;
        if (nativeMode) {
            mainText = connected ? "Native Unit Online" : "Native Unit Offline";
        } else if (connected) {
            mainText = getString(TlsTrustPolicy.isLastConnectionSecure()
                    ? R.string.home_server_status_connected_secure
                    : R.string.home_server_status_connected_nonsecure);
        } else {
            mainText = getString(R.string.home_server_status_disconnected);
        }
        final int mainColor = ThemeColors.get(this,
                connected ? R.attr.deGood : R.attr.deBadText);
        if (secureConn) {
            final String tail = "SECURED";
            final SpannableString status = new SpannableString(mainText + "\n" + tail);
            status.setSpan(new ForegroundColorSpan(mainColor),
                    0, mainText.length(), 0);
            status.setSpan(new ForegroundColorSpan(ThemeColors.get(this, R.attr.deBadText)),
                    mainText.length() + 1, status.length(), 0);
            status.setSpan(new RelativeSizeSpan(0.7f),
                    mainText.length() + 1, status.length(), 0);
            mTxtServerStatus.setText(status);
        } else {
            mTxtServerStatus.setText(mainText);
            mTxtServerStatus.setTextColor(mainColor);
        }

        // AN-0103: in native mode the buttons follow whether the module stack
        // runs, not the comm line - modules RUNNING with the server unreachable
        // must still offer DISCONNECT (a CONNECT there would mislead).
        // AN-0301: a stack up for the FCB only has the server disconnected.
        final boolean showDisconnect = nativeMode
                ? NativeUnitController.isServerLineWanted()
                : connected;
        // AN-0104: modules up but no comm line yet is "connecting" - SIGN-IN
        // there only confuses (de_comm is already trying), so the row shows an
        // animated Connecting label instead, next to DISCONNECT.
        final boolean connecting = nativeMode && showDisconnect && !connected;
        mBtnServerSignIn.setVisibility((connected || connecting) ? View.GONE : View.VISIBLE);
        mBtnServerConnect.setVisibility(showDisconnect ? View.GONE : View.VISIBLE);
        mBtnServerDisconnect.setVisibility(showDisconnect ? View.VISIBLE : View.GONE);
        setConnectingAnimation(connecting);

        // AN-0065: no socket events fire in native mode, so re-arm a poll to
        // keep the module state live. onPause's removeCallbacksAndMessages
        // stops it while the screen is not visible.
        mhandle.removeCallbacks(mNativeCardRefresh);
        if (nativeMode) {
            mhandle.postDelayed(mNativeCardRefresh, 1500);
        }
    }

    /**
     * AN-0104: cycling "Connecting . . ." label plus a pulsing status dot.
     * The label ticks on mhandle, so onPause's removeCallbacksAndMessages
     * stops it; onResume's updateServerCard restarts it when still needed.
     */
    private final Runnable mConnectingTick = new Runnable() {
        @Override
        public void run() {
            mConnectingStep = (mConnectingStep + 1) % 4;
            final StringBuilder text = new StringBuilder("Connecting");
            for (int i = 0; i < mConnectingStep; ++i) text.append(" .");
            mTxtServerConnecting.setText(text);
            mhandle.postDelayed(this, 450);
        }
    };

    private void setConnectingAnimation(final boolean on) {
        // updateServerCard re-runs every 1.5 s in native mode - start once,
        // or the dots would jump on every refresh.
        if (on == mConnectingShown) return;
        mConnectingShown = on;
        mhandle.removeCallbacks(mConnectingTick);
        if (on) {
            mTxtServerConnecting.setVisibility(View.VISIBLE);
            mConnectingStep = -1;
            mhandle.post(mConnectingTick);
            if (mDotPulse == null) {
                mDotPulse = android.animation.ObjectAnimator.ofFloat(mDotServer, View.ALPHA, 1f, 0.25f);
                mDotPulse.setDuration(700);
                mDotPulse.setRepeatMode(android.animation.ValueAnimator.REVERSE);
                mDotPulse.setRepeatCount(android.animation.ValueAnimator.INFINITE);
            }
            if (!mDotPulse.isStarted()) mDotPulse.start();
        } else {
            mTxtServerConnecting.setVisibility(View.GONE);
            if (mDotPulse != null) mDotPulse.cancel();
            mDotServer.setAlpha(1f);
        }
    }

    private void setViewColor(View view, @ColorInt int color) {
        final Drawable bg = view.getBackground();
        if (bg instanceof GradientDrawable) {
            ((GradientDrawable) bg.mutate()).setColor(color);
        }
    }

    /***
     * AN-0018 TOFU prompt: when TLS verification rejects a certificate on a public
     * endpoint, TlsTrustPolicy holds it as pending-untrusted. Offer the user a
     * trust-on-first-use choice; accepting pins the cert so the next auto-retry
     * connects. Shows once per pending cert - declined certs are not re-asked
     * this session.
     */
    private boolean mTlsDialogShowing = false;

    private void maybeShowUntrustedCertDialog() {
        if (mTlsDialogShowing || isFinishing() || !TlsTrustPolicy.hasPendingUntrusted()) return;

        final TlsTrustPolicy.PendingUntrusted pending = TlsTrustPolicy.getPendingUntrusted();
        mTlsDialogShowing = true;
        final int messageRes = pending.certChanged ? R.string.tls_untrusted_msg_changed : R.string.tls_untrusted_msg;
        new AlertDialog.Builder(this)
                .setTitle(R.string.tls_untrusted_title)
                .setMessage(getString(messageRes, pending.host, pending.subject, pending.fingerprint))
                .setCancelable(false)
                .setPositiveButton(R.string.tls_trust, new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface dialog, int which) {
                        TlsTrustPolicy.trustPending();
                        mTlsDialogShowing = false;
                        // login/WS auto-retry loops keep re-attempting and now pass the pin check
                    }
                })
                .setNegativeButton(R.string.tls_reject, new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface dialog, int which) {
                        TlsTrustPolicy.declinePending();
                        mTlsDialogShowing = false;
                    }
                })
                .show();
    }

    /***
     * de_comm's auth call fails inside the native library - Java only sees that
     * the comm line never came online while "Require SSL" is on. Offer to drop
     * back to unverified connections; confirming flips the preference and the
     * config sync restarts de_comm with the new flag.
     */
    private boolean mSslVerifyDialogShowing = false;

    private void maybeShowSslVerifyDialog() {
        if (mSslVerifyDialogShowing || isFinishing()) return;

        mSslVerifyDialogShowing = true;
        new AlertDialog.Builder(this)
                .setTitle("SSL verification failing")
                .setMessage("The unit cannot connect while \"Require SSL\" is enabled - the server certificate could not be verified. Turn SSL verification off and retry?")
                .setCancelable(false)
                .setPositiveButton("Turn SSL off", new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface dialog, int which) {
                        mSslVerifyDialogShowing = false;
                        // null context writes the DEFAULT shared prefs, where
                        // TlsTrustPolicy/DeConfigGenerator read req_ssl; a
                        // non-null context writes the named RCMOBILE_FPV file
                        // and the change never reaches the readers.
                        Preference.isRequireSSL(null, false);
                        NativeUnitController.connectNative(MainScreen.this);
                    }
                })
                .setNegativeButton("Keep SSL on", new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface dialog, int which) {
                        mSslVerifyDialogShowing = false;
                    }
                })
                .show();
    }

    /***
     * Mirrors the previous ActionBar "connect" icon behavior (now the Mission Server
     * card's CONNECT/DISCONNECT control): toggles the server link and briefly disables
     * itself to guard against double taps while the tap is being processed.
     *
     * @param wantConnect true from CONNECT, false from DISCONNECT. Native mode
     *                    acts on it explicitly (AN-0103); the Java path keeps
     *                    its socket-state toggle.
     */
    private void onServerConnectToggle(final boolean wantConnect) {
        mBtnServerConnect.setEnabled(false);
        mBtnServerDisconnect.setEnabled(false);
        mhandle.postDelayed(() -> {
            mBtnServerConnect.setEnabled(true);
            mBtnServerDisconnect.setEnabled(true);
        }, 1500);

        // C3 (AN-0051): in native mode the connect toggle drives the module
        // stack directly - de_comm authenticates itself, no Java login round.
        if (NativeUnitController.isNativeMode()) {
            // AN-0103: act on the button pressed, never on a toggle - a stale
            // CONNECT must not tear down a running stack, nor DISCONNECT start one.
            // AN-0301: the server card acts on the server line - the FCB
            // CONNECT may keep the stack up while the server is disconnected.
            final boolean active = NativeUnitController.isServerLineWanted();
            if (!wantConnect && active) {
                if (NativeUnitController.disconnectServer(this)) {
                    showStoppingDialog();
                }
            } else if (wantConnect && !active) {
                // DE-0138: no Java login round exists here - check for an
                // account first, as doLogin does on the Java path.
                if (PreferenceValidator.isInvalidLoginCode()) {
                    // You need an internet connection here to register
                    // for the first time.
                    NetInfoAdapter.Update();
                    if ((!FeatureSwitch.IGNORE_NO_INTERNET_CONNECTION) && (!NetInfoAdapter.isHasValidIPAddress())) {
                        DialogHelper.doModalDialog(this, getString(ap.andruavmiddlelibrary.R.string.gen_connection), getString(ap.andruavmiddlelibrary.R.string.err_no_internet), null);
                    } else {
                        startActivity(new Intent(this, GUI.getLoginActivity()));
                    }
                } else {
                    NativeUnitController.connectNative(this);
                }
            }
            updateServerCard();
            // AN-0052: re-gate the Com tile + menu items now; the
            // comm-line edge event covers the async module teardown.
            updateConnectionIconsStatus(AndruavEngine.getAndruavWSStatus(), AndruavEngine.getAndruavWSAction());
            return;
        }

        final int status = AndruavEngine.getAndruavWSStatus();
        final int action = AndruavEngine.getAndruavWSAction();

        if ((status == SOCKETSTATE_CONNECTED) || (status == SOCKETSTATE_REGISTERED)) {
            doLogout();
        } else if ((status == SOCKETSTATE_DISCONNECTED) || (status == SOCKETSTATE_FREASH)) {
            doLogin(true);
        } else if ((status == SOCKETSTATE_ERROR) || (action == SOCKETACTION_CONNECTING)) {
            doLogout();
            EventBus.getDefault().post(new EventSocketState(EventSocketState.ENUM_SOCKETSTATE.onDisconnect, "manual closing"));
        }
    }

    private void onToggleSound() {
        final boolean enabled = !App.soundManager.isEnabled();
        App.soundManager.setEnabled(enabled);
        TTS.getInstance().setSoundEnabled(enabled);
        Preference.isSoundEnabled(this, enabled);
        updateSoundIcon();
    }

    private void updateSoundIcon() {
        mBtnSound.setImageResource(App.soundManager.isEnabled() ? R.drawable.ic_home_sound_on : R.drawable.ic_home_sound_off);
    }

    private void showOverflowMenu(View anchor) {
        // Menu rows bind the cached enable flags - recompute from the live
        // state first so a stale flag (e.g. a re-gate that ran before the
        // native stack finished stopping) never shows a greyed-out row.
        if (NativeUnitController.isNativeMode()) {
            final int status = NativeUnitController.effectiveSocketState();
            final boolean enabled = status != SOCKETSTATE_REGISTERED
                    && status != SOCKETSTATE_CONNECTED;
            mMenuActionsEnabled = enabled;
            mSettingsEnabled = enabled;
        }
        final View content = LayoutInflater.from(this).inflate(R.layout.popup_home_overflow, null);

        final PopupWindow popup = new PopupWindow(content, ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, true);
        popup.setOutsideTouchable(true);
        popup.setElevation(12f);

        bindMenuRow(content, R.id.home_menu_row_help, popup, this::doHelp, true);
        bindMenuRow(content, R.id.home_menu_row_settings, popup, this::doSettings_Drone, mSettingsEnabled);
        bindMenuRow(content, R.id.home_menu_row_language, popup, this::doLanguage, true);
        bindMenuRow(content, R.id.home_menu_row_theme, popup,
                () -> AppThemeSheet.newInstance().show(getSupportFragmentManager(), AppThemeSheet.TAG), true);
        bindMenuRow(content, R.id.home_menu_row_reset, popup, this::doFactoryReset, mMenuActionsEnabled);
        bindMenuRow(content, R.id.home_menu_row_export_logs, popup, this::doExportErrorLogs, true);
        bindMenuRow(content, R.id.home_menu_row_clear_logs, popup, this::doClearErrorLogs, true);
        bindMenuRow(content, R.id.home_menu_row_about, popup, this::showAboutDialog, true);
        bindMenuRow(content, R.id.home_menu_row_exit, popup, this::doExit, true);

        popup.showAsDropDown(anchor, -150, 4, Gravity.END);
    }

    private void bindMenuRow(View content, int rowId, PopupWindow popup, Runnable action, boolean enabled) {
        final View row = content.findViewById(rowId);
        row.setEnabled(enabled);
        row.setAlpha(enabled ? 1f : 0.4f);
        row.setOnClickListener(v -> {
            popup.dismiss();
            if (enabled) action.run();
        });
    }

    private void doHelp() {
        GMail.sendGMail(this, getString(ap.andruavmiddlelibrary.R.string.email_title), getString(ap.andruavmiddlelibrary.R.string.email_to), getString(ap.andruavmiddlelibrary.R.string.email_subject), getString(ap.andruavmiddlelibrary.R.string.email_body), null);
    }

    private void doFactoryReset() {
        AlertDialog.Builder builder = new AlertDialog.Builder(Me);
        builder.setMessage(getString(ap.andruavmiddlelibrary.R.string.conf_factoryReset))
                .setCancelable(false)
                .setPositiveButton(android.R.string.yes, new DialogInterface.OnClickListener() {
                    public void onClick(DialogInterface dialog, int id) {
                        Preference.FactoryReset(null);
                        finish();
                    }
                })
                .setNegativeButton(android.R.string.no, new DialogInterface.OnClickListener() {
                    public void onClick(DialogInterface dialog, int id) {
                        dialog.cancel();
                    }
                });
        AlertDialog alert = builder.create();
        alert.show();
    }

    protected void doSignOut() {


        App.stopAndruavWS(false);
        startActivity(new Intent(MainScreen.this, GUI.getLoginActivity()));
    }


    @Override
    protected void attachBaseContext(final Context newBase) {
        super.attachBaseContext(AppThemes.wrapFontScale(newBase));
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        AppThemes.apply(this, false);
        super.onCreate(savedInstanceState);

        //IntentFilter filter = new IntentFilter(UsbManager.ACTION_USB_DEVICE_ATTACHED);
        //registerReceiver(mUsbAttachReceiver , filter);
        //filter = new IntentFilter(UsbManager.ACTION_USB_DEVICE_DETACHED);
        //registerReceiver(mUsbDetachReceiver , filter);

        Me = this;


        //http://stackoverflow.com/questions/23703778/exit-android-application-programmatically
        final Intent localIntent = getIntent();
        if (localIntent.getBooleanExtra("EXIT", false)) {
            finish();
            return;
        }


        ((App)(getApplication())).initSignalMonitor();
        isUSBIntent = localIntent.getBooleanExtra("USBConnect", false);


       /* Bundle b= getIntent().getExtras();
        if (b!= null) {
            String Error = b.getString("Error");
            if (Error != null) {
                Log.e(App.TAG, "Report:" + Error);
                GMail.sendGMail(this, "Please Report Error Via GMAIL", "rcmobilestuff@gmail.com", "Error Report", Error.toString());
            }
        }
        */
        if (App.MainIntent == null) {
            App.MainIntent = new Intent(this, MainScreen.class);
            App.MainPendingIntent = PendingIntent.getActivity(this, 0, App.MainIntent, PendingIntent.FLAG_ONE_SHOT | PendingIntent.FLAG_IMMUTABLE);

        }


        setContentView(R.layout.activity_main);

        StrictMode.ThreadPolicy policy = new StrictMode.ThreadPolicy.Builder().permitAll().build();
        StrictMode.setThreadPolicy(policy);


        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);

        disableButtonBar();
        // Make sure we're running on Honeycomb or higher to use ActionBar APIs


        ////// Set Content View Here
        AndruavEngine.notification().Speak(getString(ap.andruavmiddlelibrary.R.string.hello_world));
        init();
        initGUI();





        if (!AppThemes.isThemeSwitch(this) &&
                (getIntent().getBooleanExtra("autoconnect",false)  || Preference.isAutoStart(null)))
        {

            autoConnect = true;
            Log.d("ac","autoconnect onCreate  true");
        }
        else if (!AppThemes.isThemeSwitch(this)) {
            // login to test if there is an account.
            doLogin(false);  // true makes a bg
        }
    }

    @TargetApi(Build.VERSION_CODES.HONEYCOMB)
    protected void disableButtonBar() {
        try {
            // For the main activity, make sure the app icon in the action bar
            // does not behave as a button
            androidx.appcompat.app.ActionBar actionBar = getSupportActionBar();
            if (actionBar == null) return;
            actionBar.setHomeButtonEnabled(false);
            // the Home screen redesign draws its own in-layout header; hide the system one.
            actionBar.hide();
        } catch (Throwable I) {
            // https://github.com/google/iosched/issues/79 SAMSUNG ISSUE
        }
    }

    @Override
    public void onConfigurationChanged(Configuration newConfig) {
        super.onConfigurationChanged(newConfig);
    }

    @Override
    public void onSaveInstanceState(Bundle outState) {
        super.onSaveInstanceState(outState);
    }

    @Override
    public void onRestoreInstanceState(Bundle savedInstanceState) {
        super.onRestoreInstanceState(savedInstanceState);
    }

    @Override
    public boolean onCreateOptionsMenu(Menu menu) {
        // Inflate the menu; this adds items to the action bar if it is present.
        getMenuInflater().inflate(R.menu.menu_main, menu);
        mMenu = menu;
        miConnect = mMenu.findItem(R.id.action_main_wsconnect);
        miConnect.setIcon(App.gui_ConnectionIconID);

        if (DeviceManagerFacade.canBeDroneAndruav()) {
            activateDroneMode();
        } else {
            final String msg = getString(ap.andruavmiddlelibrary.R.string.err_config_drone);
            AndruavEngine.notification().Speak(msg);
            DialogHelper.doModalDialog(this, "Limitation", msg, null);
        }

        return true;
    }


    @Override
    public boolean onPrepareOptionsMenu(final Menu menu) {

        TTS.getInstance().muteTTS = true; // we dont want to speak of update status of buttons
        updateConnectionIconsStatus(AndruavEngine.getAndruavWSStatus(), AndruavEngine.getAndruavWSAction());
        TTS.getInstance().muteTTS = false;

        return  super.onPrepareOptionsMenu(menu);
    }

    @Override
    public boolean onOptionsItemSelected(final MenuItem item) {


        final  MenuItem mi_wsconnect = item;


        // Handle action bar item clicks here. The action bar will
        // automatically handle clicks on the Home/Up button, so long
        // as you specify a parent activity in AndroidManifest.xml.
        int id = item.getItemId();
        if (id == R.id.action_main_wsconnect) {

            mi_wsconnect.setEnabled(false);
            this.mhandle.postDelayed(new Runnable() {
                @Override
                public void run() {
                    mi_wsconnect.setEnabled(true);
                }
            },1500);


            final int status = AndruavEngine.getAndruavWSStatus();
            final int action = AndruavEngine.getAndruavWSAction();

            if ((status == SOCKETSTATE_CONNECTED) || (status == SOCKETSTATE_REGISTERED))
            {
                doLogout();
            }
            else  if ((status == SOCKETSTATE_DISCONNECTED) || (status == SOCKETSTATE_FREASH))
            {

                doLogin(true);

            }
            else  if ((status == SOCKETSTATE_ERROR) || (action == SOCKETACTION_CONNECTING))
            {
                doLogout();
                EventBus.getDefault().post(new EventSocketState(EventSocketState.ENUM_SOCKETSTATE.onDisconnect, "manual closing"));
            }

        } else if (id == R.id.mi_main_signout) {
            doSignOut();
        } else if (id == R.id.mi_main_Exit) {
            doExit();
        } else if (id == R.id.mi_main_Settings_drone) {
            doSettings_Drone();
        } else if (id == R.id.mi_main_ResetFactory) {
            doFactoryReset();
        } else if (id == R.id.mi_main_Help) {
            doHelp();
        } else if (id == R.id.mi_main_About) {

            showAboutDialog();

        }
        return super.onOptionsItemSelected(item);
    }

    private void startAndruavConnection() {

        if (!PreferenceValidator.isValidWebSocket()) {
            HubConnectionSheet.newInstance().show(getSupportFragmentManager(), HubConnectionSheet.TAG);
        }
        if (!App.isAndruavWSConnected()) {
            doProgressDialog();
            App.startAndruavWS();
            App.startAndruavSMS();
        } else {
            App.stopAndruavWS(false);
        }

    }

    protected void activateDroneMode() {


        if (AndruavSettings.andruavWe7daBase == null) {
            App.defineAndruavUnit();
        }
        mTileImu.setEnabled(true);
        mTileFpv.setEnabled(true);
        mTileFcb.setEnabled(true);
        // Dont Reset Vehicle Type if Connected to FCB.
        if (!AndruavSettings.andruavWe7daBase.useFCBIMU()) {
            AndruavSettings.andruavWe7daBase.setVehicleType(Preference.getVehicleType(null));
        }

        // AN-0175: no "Drone Mode activated" voice - it ran on every screen
        // open/rotation and sounded like a flight-mode change or an armed drone.
    }


    private void doSettings_Drone() {
        startActivity(new Intent(MainScreen.this, SettingsDrone.class));
    }

    private void showAboutDialog() {

        final View view = LayoutInflater.from(this).inflate(R.layout.dialog_about, null);

        TextView txtVersion = view.findViewById(R.id.dialogabout_txtVersion);
        TextView txtInfo = view.findViewById(R.id.dialogabout_txtInfo);
        Button btnOk = view.findViewById(R.id.dialogabout_btnOk);

        txtVersion.setText(String.format("version %s", App.versionName));
        txtInfo.setText(Html.fromHtml(String.format("<font color=#75A4D3><b>email:</b></font><font color=#36AB36>%s</font><br><font color=#75A4D3><b>access code:</b></font><font color=#36AB36>%s</font><br><font color=#75A4D3><b>pin code:</b></font><font color=#36AB36>%s</font><br>%s",
                GUI.writeTextEmail(),
                GUI.writeTextAccessCode(),
                AndruavSettings.andruavWe7daBase.PartyID,
                GUI.writeUdpProxy()
        )));

        final AlertDialog dialog = new AlertDialog.Builder(Me).setView(view).create();
        if (dialog.getWindow() != null) {
            dialog.getWindow().setBackgroundDrawable(new android.graphics.drawable.ColorDrawable(android.graphics.Color.TRANSPARENT));
        }
        btnOk.setOnClickListener(v -> dialog.dismiss());
        if (BuildConfig.DEBUG) {
            Button btnNative = new Button(Me);
            btnNative.setText("Native modules");
            btnNative.setOnClickListener(v -> {
                dialog.dismiss();
                startActivity(new Intent(Me, DeNativeDebugActivity.class));
            });
            ((ViewGroup) view).addView(btnNative);
        }
        dialog.show();
    }

    private void doExportErrorLogs() {
        final ExceptionDaoLogger logger = App.exceptionDaoLogger;
        if (logger == null) {
            Toast.makeText(Me, getString(R.string.toast_logger_unavailable, getString(R.string.home_menu_export_logs)), Toast.LENGTH_SHORT).show();
            return;
        }
        new Thread(() -> {
            final Uri uri = logger.exportExceptionLogAsCSV();
            runOnUiThread(() -> {
                if (uri != null) {
                    Toast.makeText(Me, getString(R.string.toast_logs_exported_to, uri), Toast.LENGTH_LONG).show();
                } else {
                    Toast.makeText(Me, getString(R.string.toast_no_logs_to_export), Toast.LENGTH_SHORT).show();
                }
            });
        }).start();
    }

    private void doClearErrorLogs() {
        final ExceptionDaoLogger logger = App.exceptionDaoLogger;
        if (logger == null) {
            Toast.makeText(Me, getString(R.string.toast_logger_unavailable, getString(R.string.home_menu_clear_logs)), Toast.LENGTH_SHORT).show();
            return;
        }
        AlertDialog.Builder builder = new AlertDialog.Builder(Me);
        builder.setMessage(getString(R.string.dialog_delete_all_logs))
                .setCancelable(false)
                .setPositiveButton(android.R.string.yes, (dialog, id) -> {
                    new Thread(() -> {
                        final boolean ok = logger.clearExceptionLog();
                        runOnUiThread(() -> Toast.makeText(Me,
                                ok ? getString(R.string.toast_logs_deleted) : getString(R.string.toast_logs_delete_failed),
                                Toast.LENGTH_SHORT).show());
                    }).start();
                })
                .setNegativeButton(android.R.string.no, (dialog, id) -> dialog.cancel());
        builder.create().show();
    }

    private void doSettings() {
       doSettings_Drone();
    }

    private void doLanguage() {
        final String[] labels = {
            getString(R.string.lang_system_default),
            getString(R.string.lang_english),
            getString(R.string.lang_arabic),
            getString(R.string.lang_spanish),
            getString(R.string.lang_russian)
        };
        final LocaleListCompat current = AppCompatDelegate.getApplicationLocales();
        final int checked;
        if (current.isEmpty()) {
            checked = 0; // System Default
        } else {
            String tag = current.toLanguageTags();
            if (tag.startsWith("ar")) checked = 2;
            else if (tag.startsWith("es")) checked = 3;
            else if (tag.startsWith("ru")) checked = 4;
            else checked = 1; // English
        }
        new AlertDialog.Builder(Me)
                .setTitle(getString(R.string.dialog_select_language))
                .setSingleChoiceItems(labels, checked, (dialog, which) -> {
                    LocaleListCompat locales;
                    switch (which) {
                        case 1:  locales = LocaleListCompat.forLanguageTags("en"); break;
                        case 2:  locales = LocaleListCompat.forLanguageTags("ar"); break;
                        case 3:  locales = LocaleListCompat.forLanguageTags("es"); break;
                        case 4:  locales = LocaleListCompat.forLanguageTags("ru"); break;
                        default: locales = LocaleListCompat.getEmptyLocaleList(); break; // System Default
                    }
                    AppCompatDelegate.setApplicationLocales(locales);
                    dialog.dismiss();
                })
                .setNegativeButton(android.R.string.cancel, (dialog, id) -> dialog.cancel())
                .show();
    }


    /***
     * The final call you receive before your activity is destroyed.
     * This can happen either because the activity is finishing (someone called finish() on it,
     * or because the system is temporarily destroying this instance of the activity to save space.
     * You can distinguish between these two scenarios with the isFinishing() method.
     *
     * @html http://developer.android.com/reference/android/app/Activity.html
     */
    @Override
    protected void onDestroy() {
        super.onDestroy();

        if (isFinishing()) {
            App.shutDown();
        }
    }

    @Override
    protected void onStop() {
        super.onStop();
        // The activity is no longer visible (it is now "stopped")

        //http://stackoverflow.com/questions/3611457/android-temporarily-disable-orientation-changes-in-an-activity


    }

    @Override
    protected void onResume() {
        // The activity has become visible (it is now "resumed").
        super.onResume();
        AppThemes.recreateIfChanged(this, false);
        //http://stackoverflow.com/questions/3611457/android-temporarily-disable-orientation-changes-in-an-activity
        // setRequestedOrientation(ActivityInfo.SCREEN_ORIENTATION_PORTRAIT);
        invalidateOptionsMenu();
        updateFCBButton();
        updateFPVButton();
        // VC-9: pick up a PeerConnectionManager if the streaming service is already
        // running (bind flag 0 never creates it), then refresh the voice row gate.
        mVoiceController.bindQuiet(this);
        updateVoiceRow();
        setVolumeControlStream(AudioManager.STREAM_MUSIC);

        // onPause calls mhandle.removeCallbacksAndMessages(null) which cancels
        // the postDelayed re-enable from onServerConnectToggle. Re-enable here
        // so the buttons are not stuck disabled after returning from a sub-activity
        // (e.g. login screen opened by doLogin).
        if (mBtnServerConnect != null) mBtnServerConnect.setEnabled(true);
        if (mBtnServerDisconnect != null) mBtnServerDisconnect.setEnabled(true);
        // Re-arms the native-mode card poll that onPause cancelled.
        updateServerCard();

        EventBus.getDefault().register(this);
        //SMS.sendSMS("01029000028","HI that is me ANdroid");

        if (AndruavSettings.andruavWe7daBase.mIsModule)
        {
            doExit(true, getString(ap.andruavmiddlelibrary.R.string.gen_must_exit));
        }

       if (autoConnect)
        {

           // Toast.makeText(Me,"SHOULD  COnnect",Toast.LENGTH_LONG).show();
            Log.d("ac","autoconnect resume true");
            mhandle.postDelayed(new Runnable() {
                @Override
                public void run() {

                    if (!NetInfoAdapter.isConnected())
                    {
                        Toast.makeText(getApplicationContext(), "no connection", Toast.LENGTH_LONG).show();
                        mhandle.postDelayed(this, 1000);
                        return ;
                    }
                    autoConnect = false; /// toggle it back
                    Log.d("ac","autoconnect doLogin Resume  true");
                    doLogin(true);

                }
            },100);

            // FCB auto-connect: posted with a longer delay so it runs after the
            // WS-connect runnable above. Kept as a separate post so the FCB
            // attempt does not block on network availability checks.
            mhandle.postDelayed(new Runnable() {
                @Override
                public void run() {
                    TelemetryModeer.startAutoConnection(isUSBIntent);
                    isUSBIntent = false;

                }
            },300);
        }
        else
       {
           Log.d("ac","autoconnect resume false");
       }
    }

    @Override
    protected void onPause() {
        // Another activity is taking focus (this activity is about to be "paused").
        EventBus.getDefault().unregister(this);
        mhandle.removeCallbacksAndMessages(null);
        // AN-0104: the dot pulse is an animator, not a handler post.
        setConnectingAnimation(false);
        // VC-9: leaving the screen drops any held voice channel and the service binding.
        mVoiceController.unbind(this);
        super.onPause();


    }

    @Override
    public void onBackPressed() {
        /*
        ************ IMPORTANT
        http://stackoverflow.com/questions/23703778/exit-android-application-programmatically
        For Other forms please use this
            Intent intent = new Intent(getApplicationContext(), FirstShasha.class);
            intent.setFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP);
            intent.putExtra("EXIT", true);
            startActivity(intent);
         */
        doExit();
    }


    BroadcastReceiver mUsbAttachReceiver = new BroadcastReceiver() {
        public void onReceive(Context context, Intent intent) {
            String action = intent.getAction();

            if (UsbManager.ACTION_USB_DEVICE_ATTACHED.equals(action)) {
                Toast.makeText(Me, getString(R.string.toast_usb_attached), Toast.LENGTH_LONG).show();
                TelemetryModeer.connectToPreferredConnection(Me,false);
            }
        }
    };

    BroadcastReceiver mUsbDetachReceiver = new BroadcastReceiver() {
        public void onReceive(Context context, Intent intent) {
            String action = intent.getAction();

            if (UsbManager.ACTION_USB_DEVICE_DETACHED.equals(action)) {
                Toast.makeText(Me, getString(R.string.toast_usb_detached), Toast.LENGTH_LONG).show();

            }
        }
    };
}