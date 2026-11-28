package ap.andruav_ap.communication;

import com.andruav.AndruavEngine;
import com.andruav.AndruavSettings;
import com.andruav.EmergencyBase;
import com.andruav.andruavUnit.AndruavUnitMe;
import com.andruav.event.networkEvent.EventSocketState;
import com.andruav.protocol.commands.ProtocolHeaders;
import com.andruav.protocol.commands.binaryMessages.AndruavBinary_2MR;
import com.andruav.protocol.commands.textMessages.AndruavMessage_ID;
import com.andruav.protocol.commands.textMessages.AndruavMessage_Signaling;
import com.andruav.protocol.commands.textMessages.Andruav_2MR;
import com.andruav.protocol.communication.websocket.AndruavWSClientBase;
import com.andruav.uavos.modules.UAVOSHelper;

import org.json.JSONArray;
import org.json.JSONObject;

import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.Executor;

import ap.andruav_ap.App;
import ap.andruav_ap.denative.GnssInjectStatus;
import ap.andruav_ap.guiEvent.GUIEvent_CommLineChanged;
import ap.andruav_ap.guiEvent.GUIEvent_GnssInjectStatus;
import de.databus.CModule;
import de.databus.Messages;

/**
 * F1 (C4a, AN-0068): {@link AndruavWSClientBase} over the DroneEngage
 * databus instead of a WebSocket. In native mode the unit's comm link is
 * de_comm's job; this client lets every {@code AndruavEngine.getAndruavWS()}
 * and {@code AndruavFacade} caller keep working unchanged:
 * <ul>
 *   <li>outbound: {@link #socketSendTextMessage}/{@link #socketSendBinaryMessage}
 *   receive the same frames the WS client would put on the wire
 *   ({@code ty/sd/gr/mt/tg/ms}), unwrap them, and hand
 *   {@code target/mt/ms} to {@link CModule#sendJMSG}/{@link CModule#sendBMSG}
 *   which add the bus envelope ({@code GU/tg/ty/mt/ms}) themselves;</li>
 *   <li>inbound: {@link CModule#setOnReceive} runs on the {@code de_databus-rx}
 *   UDP thread, so each datagram is posted to the WS handler thread before the
 *   inherited {@link #onTextMessage(String)}/{@link #onBinaryMessage(byte[])}
 *   run the normal parser + {@code Execute()} dispatch.</li>
 * </ul>
 * The module socket itself is owned by {@code DeAndroidModuleService} - this
 * class only borrows it: {@code connect}/{@code socketDisconnect} are
 * therefore no-ops, and {@code isConnected()} follows the module lifetime.
 */
public class AndruavDeBusClient extends AndruavWSClientBase implements CModule.OnReceiveCallback {

    /*** Owns inbound dispatch - same collaborator the WS client delegates to. */
    private final MessageDispatcher messageDispatcher;

    /*** The databus module this client rides on; owned by the hosting service. */
    private CModule mModule;

    /***
     * Executor that moves inbound datagrams off the UDP receive thread.
     * Null means "post on the WS handler thread" (see {@link #start()});
     * unit tests inject a direct executor.
     */
    private final Executor mInboundExecutor;

    /*** This unit's party id / group - used to stamp module-sourced frames. */
    private String mUnitPartyId;
    private String mUnitGroupName;

    /*** F2 (AN-0069): decodes de_mavlink's 6502 packed-MAVLink telemetry. */
    private final MavlinkTelemetryBridge mMavlinkTelemetryBridge = new MavlinkTelemetryBridge();

    /***
     * F3 (AN-0070): the {@code p} envelope stamp the real comm server
     * injects into every routed message from a locally logged-in party
     * ({@code m_prm = 0xffffffff}). On the unit databus there is no
     * server to stamp it, so we stamp it ourselves: this module IS the
     * unit. de_comm forwards the datagram to subscribed modules
     * verbatim, so de_mavlink sees full-control permission exactly as if
     * the command had come from a full-control GCS. The server relay leg
     * ({@code API_sendCMD}) rebuilds a clean frame without {@code p} -
     * the stamp never leaks off-unit.
     */
    // NOTE: serialized as an unsigned 32-bit value - de_* readers validate
    // "p" as number_unsigned, so it must leave as 4294967295, not -1.
    private static final long LOCAL_PERMISSION_FULL_CONTROL = 0xffffffffL;

    /*** F5 (C4e, AN-0072): comm-line event names - de_common sync_fire_events.hpp. */
    private static final String EVENT_COMM_LINE_ONLINE          = "d_cl_on";
    private static final String EVENT_COMM_LINE_OFFLINE_REQUEST = "d_cl_off_r";
    private static final String EVENT_COMM_LINE_OFFLINE_ERROR   = "d_cl_off_e";

    /***
     * F5 (C4e, AN-0072): last definite comm-line state seen on the bus.
     * de_comm reports it two ways: {@code ms.g} on the 9100 module-ID
     * broadcast (refreshed on every server-status change) and a 1061
     * Sync_EventFire carrying {@code ms.d} = "d_cl_on" / "d_cl_off_*".
     * {@code null} = not yet reported; only definite edges fire the
     * emergency input, so repeated broadcasts do not retrigger alarms.
     * Volatile: written on the inbound dispatch thread, read on the UI
     * thread by the native-mode connection gating (AN-0052).
     */
    private volatile Boolean mCommLineOnline;


    public AndruavDeBusClient(final CModule module) {
        this(module, null);
    }

    /***
     * @param module          the databus module (already {@code defineModule}d).
     * @param inboundExecutor executor for inbound dispatch; {@code null} posts
     *                        each datagram on the WS handler thread created by
     *                        {@link #start()}.
     */
    public AndruavDeBusClient(final CModule module, final Executor inboundExecutor) {
        super();
        mModule = module;
        mInboundExecutor = inboundExecutor;
        messageDispatcher = new MessageDispatcher();

        // F3 (AN-0070): stamp the sender permission onto every datagram
        // this module emits. The real comm server injects "p" from the
        // login permission of the sending party; on the unit bus there is
        // no server, so the module stamps it itself - it IS the unit.
        module.appendOutboundEnvelopeField(
                Messages.ANDRUAV_PROTOCOL_MESSAGE_PERMISSION, LOCAL_PERMISSION_FULL_CONTROL);

        synchronized (mSocketStateSync) {
            mkillMe = false;
            setSocketState(SOCKETSTATE_CONNECTED);
            setSocketAction(SOCKETACTION_NONE);
        }
    }


    @Override
    public void Execute(final Andruav_2MR andruav2MR) {
        startVoiceServiceOnVoiceJoin(andruav2MR);
        super.Execute(andruav2MR);
    }

    private void startVoiceServiceOnVoiceJoin(final Andruav_2MR andruav2MR) {
        try {
            if ((andruav2MR == null) || !andruav2MR.IsReceived) return;
            if (!(andruav2MR.andruavMessageBase instanceof AndruavMessage_Signaling)) return;

            final JSONObject signaling = ((AndruavMessage_Signaling) andruav2MR.andruavMessageBase).getJsonResala();
            if (signaling == null) return;
            if (!UAVOSHelper.isVoiceChannel(signaling.optString("channel"))) return;
            final JSONObject packet = signaling.optJSONObject("packet");
            if ((packet == null) || !packet.optBoolean("joinme", false)) return;

            startVoiceStreamingService();
        } catch (Exception e) {
            AndruavEngine.log().logException("voice_start", e);
        }
    }

    protected void startVoiceStreamingService() {
        App.startFPVStreamingServiceForVoice();
    }


    /***
     * Identity used to stamp frames that arrive from a sibling module
     * (see {@link #stampBusSender}).
     */
    public void setUnitIdentity(final String partyId, final String groupName) {
        mUnitPartyId = partyId;
        mUnitGroupName = groupName;
        mMavlinkTelemetryBridge.setUnitIdentity(partyId);
    }


    /***
     * AN-0052: the comm-server link state as last reported by de_comm on
     * the bus ({@code ms.g} on the 9100 broadcast / {@code d_cl_*} on
     * 1061) - the "connected to the mission server" signal the UI must
     * gate on in native mode. {@code true} only after a definite online
     * edge: an unreported or offline line reads {@code false}.
     * <p>
     * The inherited socket state cannot stand in for this: it tracks the
     * module socket lifetime ({@link #isConnected}), which stays up after
     * the comm-server link drops.
     */
    public boolean isCommLineOnline() {
        return Boolean.TRUE.equals(mCommLineOnline);
    }


    /***
     * AN-0052: the comm-line state of the bus client installed as
     * {@link AndruavEngine#getAndruavWS()} - the read seam behind the
     * Com tile and the menu gating in native mode. {@code false} when
     * the transport is not a databus client (Java-stack mode) or none is
     * installed.
     */
    public static boolean commLineOnline() {
        final AndruavWSClientBase ws = AndruavEngine.getAndruavWS();
        return (ws instanceof AndruavDeBusClient) && ((AndruavDeBusClient) ws).isCommLineOnline();
    }


    /***
     * Spins up the inherited handler thread (send queue + scheduled tasks).
     * Separate from the constructor so unit tests can use the client without
     * an Android Looper.
     */
    public void start() {
        if (mhandler == null) {
            initHandler();
        }
    }


    /***
     * The module's {@code m_message_filter} subscription list for native mode:
     * every type {@code Execute()} handles for a unit view - own-unit
     * telemetry/identity (shadow unit fed by de_mavlink), missions, geofence,
     * 1061 events, 1021 WebRTC signaling, and the GCS commands the Java side
     * still answers (camera, remote-execute, TTS, config).
     */
    public static JSONArray buildMessageFilter() {
        return new JSONArray()
                // intermodule: sibling modules' position reports (B8 gate)
                .put(Messages.TYPE_AndruavModule_Location_Info)
                // AN-0169: de_mavlink's GNSS injection status (intermodule copy)
                .put(Messages.TYPE_AndruavMessage_GNSS_INJECT_STATUS)
                // unit view: identity + telemetry
                .put(Messages.TYPE_AndruavMessage_ID)
                .put(Messages.TYPE_AndruavMessage_GPS)
                .put(Messages.TYPE_AndruavMessage_POWER)
                .put(Messages.TYPE_AndruavMessage_NAV_INFO)
                .put(Messages.TYPE_AndruavMessage_HomeLocation)
                .put(Messages.TYPE_AndruavMessage_SET_HOME_LOCATION)
                .put(Messages.TYPE_AndruavMessage_DistinationLocation)
                .put(Messages.TYPE_AndruavMessage_CommSignalsStatus)
                .put(Messages.TYPE_AndruavMessage_SensorsStatus)
                .put(Messages.TYPE_AndruavMessage_DroneReport)
                .put(Messages.TYPE_AndruavMessage_Error)
                // waypoints & mission status
                .put(Messages.TYPE_AndruavMessage_WayPoints)
                .put(Messages.TYPE_AndruavMessage_UploadWayPoints)
                .put(com.andruav.protocol.commands.textMessages.AndruavMessage_ExternalCommand_WayPoints
                        .TYPE_AndruavResala_ExternalCommand_WayPoints)
                .put(Messages.TYPE_AndruavMessage_Mission_Item_Sequence)
                // geofence
                .put(Messages.TYPE_AndruavMessage_GeoFence)
                .put(Messages.TYPE_AndruavMessage_ExternalGeoFence)
                .put(Messages.TYPE_AndruavMessage_GEOFenceHit)
                .put(Messages.TYPE_AndruavMessage_GeoFenceAttachStatus)
                // events + webrtc signaling
                .put(Messages.TYPE_AndruavMessage_Sync_EventFire)
                .put(Messages.TYPE_AndruavMessage_Signaling)
                .put(Messages.TYPE_AndruavMessage_UDPProxy_Info)
                // commands issued to the unit
                .put(Messages.TYPE_AndruavMessage_RemoteExecute)
                // F3 (AN-0070): the FC-command family (Arm 1030,
                // FlightControl 1010, ChangeAltitude 1031, Land 1032,
                // GuidedPoint 1033, CirclePoint 1034, DoYAW 1035,
                // ChangeSpeed 1040, GimbalCtrl 1045, UploadWayPoints 1046)
                // is deliberately NOT subscribed: in native mode
                // de_mavlink owns the FC and answers them; the inherited
                // Execute() would only re-dispatch them to
                // FCBoard.do_*, echoing each command back onto the bus
                // once. RC/remote-control types stay subscribed - their
                // Execute() branches post events, no board echo.
                .put(Messages.TYPE_AndruavMessage_RemoteControl2)
                .put(Messages.TYPE_AndruavMessage_RemoteControlSettings)
                .put(Messages.TYPE_AndruavMessage_CameraList)
                .put(Messages.TYPE_AndruavMessage_CameraZoom)
                .put(Messages.TYPE_AndruavMessage_CameraSwitch)
                .put(Messages.TYPE_AndruavMessage_CameraFlash)
                // 1041 take image (webclient Ctrl_Camera)
                .put(Messages.TYPE_AndruavMessage_Ctrl_Cameras)
                // 6511 text-to-speech belongs to the andruav_sound module
                // (AN-0107); subscribing here too would speak it twice.
                // GCS-driven config of the app itself
                .put(Messages.TYPE_AndruavMessage_ConfigCOM)
                .put(Messages.TYPE_AndruavMessage_ConfigFCB)
                .put(com.andruav.protocol.commands.textMessages.Configuration.AndruavMessage_Config_UnitID
                        .TYPE_AndruavMessage_Config_UnitID)
                .put(com.andruav.protocol.commands.textMessages.Configuration.AndruavMessage_Config_Preference
                        .TYPE_AndruavResala_Config_Preference)
                // binary family (ids not defined in de.databus.Messages)
                .put(Messages.TYPE_AndruavMessage_IMG)
                .put(com.andruav.protocol.commands.binaryMessages.AndruavResalaBinary_IMU
                        .TYPE_AndruavMessage_BinaryIMU)
                .put(com.andruav.protocol.commands.binaryMessages.AndruavResalaBinary_IMUStatistics
                        .TYPE_AndruavMessage_IMUStatistics)
                .put(com.andruav.protocol.commands.binaryMessages.AndruavResalaBinary_RemoteControlSettings
                        .TYPE_AndruavMessage_RemoteControlSettings)
                .put(Messages.TYPE_AndruavMessage_LightTelemetry)
                .put(Messages.TYPE_AndruavMessage_ServoChannel)
                // F2 (AN-0069): the packed-MAVLink carrier - the ONLY
                // telemetry channel de_mavlink emits (GPS/attitude/
                // battery/nav ride it; the legacy JSON GPS/NAV/POW types
                // above are dead on the DroneEngage side but stay
                // subscribed so a mixed Andruav fleet still resolves).
                .put(Messages.TYPE_AndruavMessage_MAVLINK);
    }


    // ------------------------------------------------------------------
    // Transport hooks (AndruavWSClientBase)
    // ------------------------------------------------------------------

    /***
     * The payload is a complete Andruav WS frame built by
     * {@link Andruav_2MR#getJscon} ({@code ty/sd/gr/mt/tg/ts/ms}).
     * {@link CModule#sendJMSG} re-wraps {@code ms} with the bus envelope
     * ({@code GU/tg/ty/mt}), so a forwarded message is the same one a GCS
     * sends: non-intermodule, addressed by {@code tg} (empty = group).
     */
    @Override
    protected void socketSendTextMessage(final String payload) {
        final CModule module = mModule;
        if ((module == null) || (module.cUDPClient == null)) return;

        try {
            final JSONObject frame = new JSONObject(payload);
            if (!frame.has(ProtocolHeaders.Message)) return;

            final int messageType = frame.optInt(ProtocolHeaders.MessageType, -1);
            if (messageType < 0) {
                // string mt (de_auth & friends) has no bus equivalent
                return;
            }
            if (messageType == AndruavMessage_ID.TYPE_AndruavMessage_ID) {
                // In native mode the unit ID is owned by de_comm (fed by
                // de_mavlink); a Java-side ID payload lacks the fields its
                // 1004 handler reads unconditionally, so it must never
                // reach the bus.
                return;
            }

            final Object messageCmd = frame.get(ProtocolHeaders.Message);
            final JSONObject jmsg = (messageCmd instanceof JSONObject)
                    ? (JSONObject) messageCmd : new JSONObject();

            if (ProtocolHeaders.CMD_TYPE_SYS.equals(frame.optString(ProtocolHeaders.MSG_ROUTING))) {
                // system frames (ping & co) take the module sys path to _SYS_
                module.send_sys_msg(jmsg, messageType);
                return;
            }

            final String target = frame.optString(ProtocolHeaders.Target, "");
            module.sendJMSG(target, jmsg, messageType, false);
        } catch (Exception e) {
            AndruavEngine.log().logException("debus_sendtext", e);
        }
    }


    /***
     * The payload is {@code JSON header + 0x00 + binary} built by
     * {@link AndruavBinary_2MR#getJscon}. The header is unwrapped and the
     * binary body goes to {@link CModule#sendBMSG} which rebuilds the same
     * datagram on the bus.
     */
    @Override
    protected void socketSendBinaryMessage(final byte[] payload) {
        final CModule module = mModule;
        if ((module == null) || (module.cUDPClient == null) || (payload == null)) return;

        try {
            final int splitIndex = splitIndexOf(payload, payload.length);
            if (splitIndex < 0) return;

            final JSONObject header = new JSONObject(
                    new String(payload, 0, splitIndex, StandardCharsets.UTF_8));
            final int messageType = header.optInt(ProtocolHeaders.MessageType, -1);
            if (messageType < 0) return;

            final String target = header.optString(ProtocolHeaders.Target, "");
            final Object headerCmd = header.opt(ProtocolHeaders.Message);
            final Object[] split = toDeBinaryLayout(payload, splitIndex + 1, messageType,
                    (headerCmd instanceof JSONObject) ? (JSONObject) headerCmd : null);
            final byte[] body = (byte[]) split[1];

            module.sendBMSG(target, body, body.length, messageType, false, split[0]);
        } catch (Exception e) {
            AndruavEngine.log().logException("debus_sendbinary", e);
        }
    }


    /***
     * Andruav binary frames carry their fields as JSON text inside the body
     * ({@code header 0x00 json-text 0x00 payload}); the DroneEngage layout
     * (de_camera, the webclient parser) carries them as {@code ms} and only
     * the payload after the header. Sending the Andruav body behind an
     * {@code ms} header made the webclient read the JSON text as image bytes.
     * Also IMG lat/lng go out as degrees * 1e7 like de_camera's.
     *
     * @return {ms, payload}
     */
    static Object[] toDeBinaryLayout(final byte[] frame, final int bodyStart,
                                     final int messageType, final JSONObject headerCmd) {
        int payloadStart = bodyStart;
        JSONObject ms = headerCmd;
        if (ms == null) {
            ms = new JSONObject();
            final int textEnd = indexOfNul(frame, bodyStart);
            if (textEnd > bodyStart) {
                try {
                    ms = new JSONObject(new String(frame, bodyStart, textEnd - bodyStart,
                            StandardCharsets.UTF_8));
                    payloadStart = textEnd + 1;
                } catch (Exception e) {
                    // not a JSON text - the whole body is payload
                    ms = new JSONObject();
                }
            }
        }
        if (messageType == Messages.TYPE_AndruavMessage_IMG) {
            scaleToE7(ms, "lat");
            scaleToE7(ms, "lng");
        }
        final int payloadLength = Math.max(0, frame.length - payloadStart);
        final byte[] payload = new byte[payloadLength];
        System.arraycopy(frame, payloadStart, payload, 0, payloadLength);
        return new Object[]{ms, payload};
    }

    private static void scaleToE7(final JSONObject ms, final String key) {
        if (!ms.has(key)) return;
        try {
            ms.put(key, Math.round(ms.getDouble(key) * 1e7));
        } catch (Exception ignored) {
            // non-numeric: leave as is
        }
    }

    private static int indexOfNul(final byte[] data, final int from) {
        for (int i = from; i < data.length; i++) {
            if (data[i] == 0) return i;
        }
        return -1;
    }


    /*** The module socket is owned by the hosting service - nothing to close here. */
    @Override
    protected void socketDisconnect() {
    }


    /***
     * F3 (AN-0070): direct {@code ms}->bus send for the bus-backed control
     * board. Same envelope shape as {@link #socketSendTextMessage} output
     * ({@code internal_message=false}, {@code p} stamped): de_comm fans the
     * datagram out to every subscribed local module - de_mavlink executes
     * the command with no server round trip - and relays it to the comm
     * server when one is connected.
     */
    public void sendBusCommand(final String target, final JSONObject ms, final int messageType) {
        final CModule module = mModule;
        if ((module == null) || (module.cUDPClient == null)) return;

        module.sendJMSG(target, ms, messageType, false);
    }


    // ------------------------------------------------------------------
    // Databus receive side
    // ------------------------------------------------------------------

    /***
     * {@link CModule.OnReceiveCallback} entry point - runs on the
     * {@code de_databus-rx} UDP thread, so the message is handed off before
     * {@link #dispatchBusMessage} does any parsing.
     */
    @Override
    public void onReceive(final byte[] message, final int len, final JSONObject jMsg) {
        if (mkillMe) return;

        final Runnable task = new Runnable() {
            @Override
            public void run() {
                dispatchBusMessage(message, len, jMsg);
            }
        };

        if (mInboundExecutor != null) {
            mInboundExecutor.execute(task);
            return;
        }
        if (mhandler != null) {
            mhandler.post(task);
        }
    }


    /***
     * Runs one received datagram through the inherited WS receive path.
     * Intermodule ({@code "uv"}) traffic belongs to the capability host -
     * except the 9100 module-ID reply, which is the bus equivalent of the
     * server's registration welcome and flips the socket state to
     * {@link #SOCKETSTATE_REGISTERED}.
     */
    void dispatchBusMessage(final byte[] message, final int len, final JSONObject jMsg) {
        try {
            TotalPacketsRecieved += 1;
            TotalBytesRecieved += len;

            if (Messages.CMD_TYPE_INTERMODULE.equals(jMsg.optString(Messages.INTERMODULE_ROUTING_TYPE))) {
                final int messageType = jMsg.optInt(Messages.ANDRUAV_PROTOCOL_MESSAGE_TYPE);
                if (messageType == Messages.TYPE_AndruavModule_ID) {
                    adoptUnitIdentity(jMsg);
                    // F5 (C4e, AN-0072): ms.g reports the comm-server link
                    // status on every change - the registration ack is
                    // only the first broadcast.
                    applyServerLinkStatus(jMsg);
                    if (getSocketState() != SOCKETSTATE_REGISTERED) {
                        setSocketState(SOCKETSTATE_REGISTERED);
                        setSocketAction(SOCKETACTION_NONE);
                    }
                } else if (messageType == Messages.TYPE_AndruavMessage_Sync_EventFire) {
                    applyCommLineEvent(jMsg);
                } else if (messageType == Messages.TYPE_AndruavMessage_GNSS_INJECT_STATUS) {
                    // AN-0169: de_mavlink emits 6549 twice - this local copy
                    // feeds Settings + the PHONE > GPS tab; the group-route
                    // copy goes to GCSs and needs no handling here.
                    final Object cmd = jMsg.opt(Messages.ANDRUAV_PROTOCOL_MESSAGE_CMD);
                    if (cmd instanceof JSONObject) {
                        GnssInjectStatus.getInstance().update((JSONObject) cmd);
                        AndruavEngine.getEventBus().post(new GUIEvent_GnssInjectStatus());
                    }
                }
                return;
            }

            if (jMsg.optInt(Messages.ANDRUAV_PROTOCOL_MESSAGE_TYPE)
                    == Messages.TYPE_AndruavMessage_Sync_EventFire) {
                // a Sync_EventFire can also ride the non-intermodule
                // path; the d_cl_* check runs here and the message still
                // falls through to the parser below.
                applyCommLineEvent(jMsg);
            }

            stampBusSender(jMsg);

            final int splitIndex = splitIndexOf(message, len);
            if (splitIndex >= 0
                    && jMsg.optInt(Messages.ANDRUAV_PROTOCOL_MESSAGE_TYPE)
                        == Messages.TYPE_AndruavMessage_MAVLINK) {
                // 6502 body is raw packed MAVLink - no Andruav binary
                // message can represent it; the bridge feeds the unit map
                // (shadow unit) directly.
                mMavlinkTelemetryBridge.feed(
                        jMsg.optString(ProtocolHeaders.Sender, ""),
                        message, splitIndex + 1, len - splitIndex - 1);
                return;
            }
            if ((splitIndex < 0) || onlyPaddingAfter(message, splitIndex, len)) {
                // pure JSON text frame - CUDPClient NUL-terminates EVERY
                // inbound datagram, and a frame de_comm forwards from
                // another module (e.g. de_mavlink's 1071) carries its own
                // NUL too; only a non-NUL byte after the split means binary.
                onTextMessage(jMsg.toString());
            } else {
                // JSON header + 0x00 + binary payload: re-serialize the
                // (possibly sender-stamped) header, keep the binary bytes.
                final byte[] jsonPart = jMsg.toString().getBytes(StandardCharsets.UTF_8);
                final int binaryLength = len - splitIndex - 1;
                final byte[] fullMessage = new byte[jsonPart.length + 1 + binaryLength];
                System.arraycopy(jsonPart, 0, fullMessage, 0, jsonPart.length);
                if (binaryLength > 0) {
                    System.arraycopy(message, splitIndex + 1, fullMessage, jsonPart.length + 1, binaryLength);
                }
                onBinaryMessage(fullMessage);
            }
        } catch (Exception e) {
            AndruavEngine.log().logException("debus_receive", e);
        }
    }


    /***
     * F5 (C4e, AN-0072): the de_comm module-ID broadcast carries
     * {@code ms.g} - the comm-server socket status - refreshed on every
     * status change (the "link status in id-ack" of DE-0009). Only
     * definite edges count: {@code SOCKET_STATUS_REGISTERED} is online,
     * {@code SOCKET_STATUS_ERROR}/{@code SOCKET_STATUS_DISCONNECTED} is
     * offline; the transient states (CONNECTING, DISCONNECTING, ...) do
     * not flap the alarm. Mirrors de_mavlink's
     * OnConnectionStatusChangedWithAndruavServer mapping.
     */
    /***
     * AN-0106: de_comm owns the unit's identity (its party_id from
     * de_comm.local, or one it generated) and reports it on every 9100 in
     * {@code ms.f.sd/gr} - the record every C++ module adopts. The app's
     * login party id can differ, and de_comm's own 1004 arrives keyed by
     * de_comm's id, so stamping sibling frames (de_mavlink 6502) with the
     * login id leaves them on a unit-map entry that never exists. Adopt
     * the reported id for stamping, the telemetry bridge and the in-memory
     * me-unit; the login party-id preference is never written - leaving
     * native mode reloads me from preferences.
     */
    private void adoptUnitIdentity(final JSONObject jMsg) {
        final JSONObject cmd = jMsg.optJSONObject(Messages.ANDRUAV_PROTOCOL_MESSAGE_CMD);
        if (cmd == null) return;
        final JSONObject record = cmd.optJSONObject(Messages.JSON_INTERMODULE_PARTY_RECORD);
        if (record == null) return;

        final String partyId = record.optString(ProtocolHeaders.Sender, "");
        final String groupName = record.optString(ProtocolHeaders.Group, "");
        if (partyId.isEmpty()) return;
        if (partyId.equals(mUnitPartyId) && groupName.equals(mUnitGroupName)) return;

        setUnitIdentity(partyId, groupName.isEmpty() ? mUnitGroupName : groupName);

        final AndruavUnitMe me = AndruavSettings.andruavWe7daBase;
        if (me != null) {
            me.PartyID = partyId;
            if (!groupName.isEmpty()) me.GroupName = groupName;
        }
    }


    private void applyServerLinkStatus(final JSONObject jMsg) {
        final Object cmdObj = jMsg.opt(Messages.ANDRUAV_PROTOCOL_MESSAGE_CMD);
        if (!(cmdObj instanceof JSONObject)) return;

        final int status = ((JSONObject) cmdObj)
                .optInt(Messages.JSON_INTERMODULE_SOCKET_STATUS, -1);
        switch (status) {
            case Messages.SOCKET_STATUS_REGISTERED:
                applyCommLineState(true);
                break;
            case Messages.SOCKET_STATUS_ERROR:
            case Messages.SOCKET_STATUS_DISCONNECTED:
                applyCommLineState(false);
                break;
            default:
                break;
        }
    }


    /***
     * F5 (C4e, AN-0072): a 1061 Sync_EventFire carrying a comm-line
     * event ({@code ms.d} = "d_cl_off_r" / "d_cl_off_e" / "d_cl_on" -
     * de_common sync_fire_events.hpp) maps onto the same emergency input
     * as the {@code ms.g} link status.
     */
    private void applyCommLineEvent(final JSONObject jMsg) {
        final Object cmdObj = jMsg.opt(Messages.ANDRUAV_PROTOCOL_MESSAGE_CMD);
        if (!(cmdObj instanceof JSONObject)) return;

        final String eventName = ((JSONObject) cmdObj).optString("d", "");
        if (EVENT_COMM_LINE_ONLINE.equals(eventName)) {
            applyCommLineState(true);
        } else if (EVENT_COMM_LINE_OFFLINE_REQUEST.equals(eventName)
                || EVENT_COMM_LINE_OFFLINE_ERROR.equals(eventName)) {
            applyCommLineState(false);
        }
    }


    /***
     * F5 (C4e, AN-0072): edge-only delivery of the comm-line state into
     * the Java {@link EmergencyBase} connection trigger - siren / flash /
     * vibrate stay local through the B4 choke points.
     * <p>
     * The comm-loss FLIGHT-MODE failsafe is deliberately NOT fired here:
     * in native mode de_mavlink owns it (config
     * {@code failsafe_on_comm_lost}, C4g/F6) so it still fires with the
     * app process dead. No mode change is sent from Java for comm-loss.
     */
    private void applyCommLineState(final boolean online) {
        if ((mCommLineOnline != null) && (mCommLineOnline == online)) return;
        mCommLineOnline = online;

        // AN-0052: the comm line is the UI's connection state in native
        // mode - the Com tile and menu gating re-read it on each edge.
        AndruavEngine.getEventBus().post(new GUIEvent_CommLineChanged(online));

        final EmergencyBase emergency = AndruavEngine.getEmergency();
        if (emergency == null) return;

        if (online) {
            emergency.triggerConnectionEmergency(false);
        } else {
            emergency.sendSMS(false); // recovery SMS - its own gates apply
            emergency.triggerConnectionEmergency(true);
        }
    }


    /***
     * Comm frames de_comm fans out to modules are forwarded unchanged:
     * server-sourced ones carry {@code sd/gr}; module-sourced ones carry
     * {@code GU} (sender module key) and no {@code sd} at all - de_comm
     * only adds the sender fields on the server leg. On a unit-local bus a
     * module-sourced comm message IS this unit talking, so stamp the
     * unit's own party id/group for the unit-map path (the "shadow unit"
     * of the C1 spike).
     */
    private void stampBusSender(final JSONObject jMsg) throws org.json.JSONException {
        if ((mUnitPartyId != null) && !jMsg.has(ProtocolHeaders.Sender)) {
            jMsg.put(ProtocolHeaders.Sender, mUnitPartyId);
        }
        if ((mUnitGroupName != null) && !jMsg.has(ProtocolHeaders.Group)) {
            jMsg.put(ProtocolHeaders.Group, mUnitGroupName);
        }
    }


    /*** True when every byte after {@code splitIndex} is a NUL terminator, not binary payload. */
    static boolean onlyPaddingAfter(final byte[] message, final int splitIndex, final int len) {
        final int limit = Math.min(len, message.length);
        for (int i = splitIndex + 1; i < limit; i++) {
            if (message[i] != 0) return false;
        }
        return true;
    }

    /*** Index of the {@code 0x00} separating a JSON header from binary data; -1 for pure text. */
    private static int splitIndexOf(final byte[] message, final int len) {
        final int limit = Math.min(len, message.length);
        for (int i = 0; i < limit; i++) {
            if (message[i] == 0) return i;
        }
        return -1;
    }


    // ------------------------------------------------------------------
    // Connection lifecycle - the transport is the service's module socket.
    // ------------------------------------------------------------------

    @Override
    public boolean isConnected() {
        return (mModule != null) && (mModule.cUDPClient != null) && !mkillMe;
    }

    /*** "Connect" only re-marks the client alive; the module link is not ours. */
    @Override
    public void connect(final String url) {
        synchronized (mSocketStateSync) {
            mkillMe = false;
            setSocketState(SOCKETSTATE_CONNECTED);
            setSocketAction(SOCKETACTION_NONE);
        }
    }

    @Override
    public void connect(final URI url) {
        connect(url != null ? url.toString() : null);
    }

    @Override
    public void shutDown() {
        super.shutDown();
        mModule = null;
        if (mCommLineOnline != null) {
            // AN-0052: the comm-line report dies with this client - the
            // UI drops to offline on the edge.
            mCommLineOnline = null;
            AndruavEngine.getEventBus().post(new GUIEvent_CommLineChanged(false));
        }
        if (AndruavEngine.getAndruavWS() == this) {
            AndruavEngine.setAndruavWS(null);
        }
    }

    @Override
    protected void onError(final int code, final String reason) {
        AndruavEngine.getEventBus().post(
                new EventSocketState(EventSocketState.ENUM_SOCKETSTATE.onError, reason));
    }


    // ------------------------------------------------------------------
    // Inbound dispatch - delegated to MessageDispatcher like the WS client.
    // ------------------------------------------------------------------

    @Override
    protected void onBinaryMessage(final AndruavBinary_2MR andruavBinary2MR) {
        messageDispatcher.onBinaryMessage(andruavBinary2MR);
    }

    /***
     * F2 (AN-0069): after {@code Execute()} has updated the unit map, a
     * message from this unit's own party id (the shadow unit) is mirrored
     * onto {@code AndruavSettings.andruavWe7daBase} so the screens that
     * read the me-unit stay live.
     */
    @Override
    protected void onTextMessage(final Andruav_2MR andruav2MR) {
        NativeUnitMirror.onOwnUnitMessage(andruav2MR);
    }

    @Override
    protected void executeInternalBinaryCommand(final AndruavBinary_2MR andruav_2MR) {
        messageDispatcher.executeInternalBinaryCommand(andruav_2MR);
    }

    @Override
    protected void executeInternalCommand(final Andruav_2MR andruav2MR) {
        messageDispatcher.executeInternalCommand(andruav2MR);
    }

    @Override
    protected void executeRemoteExecuteCMD(final Andruav_2MR andruav_2MR) {
        messageDispatcher.executeRemoteExecuteCMD(andruav_2MR);
    }
}
