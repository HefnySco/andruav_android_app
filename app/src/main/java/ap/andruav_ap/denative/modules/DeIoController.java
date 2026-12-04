package ap.andruav_ap.denative.modules;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/**
 * DE-IO protocol-v1 controller: owns the SPP reconnect supervisor, hello,
 * heartbeat, full port configuration after every connect, command ACKs
 * (with one same-cmd_id retry) and the link-health counters.
 *
 * Commands are refused while the post-reconnect state sync is open. This
 * is the host half of "no old command runs late".
 */
public final class DeIoController {

    private static final int BACKOFF_FIRST_MS = 500;
    private static final int BACKOFF_MAX_MS = 5000;
    private static final int TICK_MS = 100;
    private static final int MAX_PORT_CONFIG_RECORDS = 13;
    private static final int READ_BUF = 512;
    private static final int RSSI_UNKNOWN = -128;
    private static final long CLOCK_UNSET = Long.MIN_VALUE;

    public interface Connector {
        /** Open one board stream. Throw IOException when no board is reachable. */
        DeIoLink open() throws IOException;
    }

    public interface Listener {
        void onHello(DeIoCodec.BoardHello hello);

        void onEvent(DeIoCodec.EventRec event);

        void onSensorData(DeIoCodec.SensorDataRec record);

        void onLinkState(boolean linked, boolean state_synced);

        void onHealthChanged();

        void onError(String error);
    }

    public static final class CommandResult {
        public final boolean ok;
        public final boolean duplicate;
        public final String error;

        private CommandResult(final boolean ok, final boolean duplicate, final String error) {
            this.ok = ok;
            this.duplicate = duplicate;
            this.error = error;
        }

        static CommandResult ok(final boolean duplicate) {
            return new CommandResult(true, duplicate, null);
        }

        static CommandResult error(final String error) {
            return new CommandResult(false, false, error);
        }
    }

    public static final class Health {
        public final boolean linked;
        public final boolean state_synced;
        public final int rssi_dbm;
        public final int reconnects;
        public final long rtt_ms;
        public final String link_name;
        public final String board_name;
        public final String last_error;

        private Health(final boolean linked, final boolean state_synced, final int rssi_dbm,
                       final int reconnects, final long rtt_ms, final String link_name,
                       final String board_name, final String last_error) {
            this.linked = linked;
            this.state_synced = state_synced;
            this.rssi_dbm = rssi_dbm;
            this.reconnects = reconnects;
            this.rtt_ms = rtt_ms;
            this.link_name = link_name;
            this.board_name = board_name;
            this.last_error = last_error;
        }
    }

    private static final class Pending {
        final CountDownLatch done = new CountDownLatch(1);
        volatile DeIoCodec.Ack ack;
        volatile String fail_error;
        volatile long last_sent_ms;

        Pending(final int type, final int cmd_id, final long first_sent_ms) {
            this.last_sent_ms = first_sent_ms;
        }
    }

    private final DeIoGpioConfig m_config;
    private final Connector m_connector;
    private final Listener m_listener;
    private final Object m_lock = new Object();
    private final Object m_write_lock = new Object();
    private final Map<String, Pending> m_pending = new HashMap<>();
    private final Set<Integer> m_sync_pending = new HashSet<>();
    private final int[] m_tx_seq = new int[4];

    private Thread m_supervisor;
    private Thread m_ticker;
    private boolean m_stopped;
    private boolean m_running;
    private DeIoLink m_link;
    private OutputStream m_output;
    private DeIoCodec.BoardHello m_board;
    private boolean m_linked;
    private boolean m_state_synced;
    private boolean m_ever_linked;
    private int m_reconnects;
    private long m_rtt_ms = -1;
    private long m_last_rx_ms;
    private long m_last_hb_tx_ms;
    private volatile long m_board_clock_offset_ms = CLOCK_UNSET;
    private int m_cmd_id;
    private int m_session_generation;
    private String m_last_error = "";

    public DeIoController(final DeIoGpioConfig config, final Connector connector,
                          final Listener listener) {
        m_config = config;
        m_connector = connector;
        m_listener = listener;
    }

    public void start() {
        final Thread supervisor;
        final Thread ticker;
        synchronized (m_lock) {
            if (m_running || m_config == null || !m_config.enabled) return;
            m_running = true;
            m_stopped = false;
            m_supervisor = new Thread(this::supervisorLoop, "deio_link_supervisor");
            m_ticker = new Thread(this::tickerLoop, "deio_heartbeat");
            supervisor = m_supervisor;
            ticker = m_ticker;
        }
        supervisor.start();
        ticker.start();
    }

    public void stop() {
        final Thread supervisor;
        final Thread ticker;
        final DeIoLink link;
        synchronized (m_lock) {
            m_stopped = true;
            m_running = false;
            supervisor = m_supervisor;
            ticker = m_ticker;
            link = m_link;
        }
        if (link != null) link.close();
        if (supervisor != null) supervisor.interrupt();
        if (ticker != null) ticker.interrupt();
        joinQuiet(supervisor);
        joinQuiet(ticker);
        synchronized (m_lock) {
            failAllPending("controller stopped");
            m_link = null;
            m_output = null;
            m_linked = false;
            m_state_synced = false;
        }
    }

    public boolean isReady() {
        synchronized (m_lock) {
            return m_linked && m_state_synced;
        }
    }

    public DeIoCodec.BoardHello board() {
        synchronized (m_lock) {
            return m_board;
        }
    }

    /** Host-epoch ms for a board t_ms. The offset is set from the hello
     *  uptime and refreshed by every board heartbeat, so board crystal
     *  drift against the phone clock keeps correcting itself. */
    public long boardToFleetMs(final long t_ms) {
        final long offset = m_board_clock_offset_ms;
        if (offset == CLOCK_UNSET) return System.currentTimeMillis();
        return t_ms + offset;
    }

    public Health health() {
        synchronized (m_lock) {
            final DeIoLink link = m_link;
            final Integer rssi = link != null ? link.rssiDbm() : null;
            final DeIoCodec.BoardHello board = m_board;
            return new Health(m_linked, m_state_synced,
                    rssi != null ? rssi : RSSI_UNKNOWN,
                    m_reconnects, m_rtt_ms,
                    link != null ? link.name() : "",
                    board != null ? board.board_name : "",
                    m_last_error);
        }
    }

    /** Send one set command and wait for its ACK. A first ACK timeout
     *  retransmits the same cmd_id once; the board's duplicate drop makes
     *  that retry idempotent. */
    public CommandResult setRecords(final List<DeIoCodec.SetRec> records) {
        final int cmd_id = nextCmdId();
        final byte[] payload = DeIoCodec.encodeSet(cmd_id, m_config.command_expiry_ms, records);
        return sendCommandAndWait(DeIoCodec.MSG_SET, cmd_id, payload, true);
    }

    public CommandResult setOne(final int port_id, final int op, final long value) {
        final List<DeIoCodec.SetRec> records = new ArrayList<>(1);
        records.add(new DeIoCodec.SetRec(port_id, op, value));
        return setRecords(records);
    }

    public CommandResult readPort(final int port_id) {
        final int cmd_id = nextCmdId();
        final byte[] payload = DeIoCodec.encodeRead(cmd_id, port_id);
        return sendCommandAndWait(DeIoCodec.MSG_READ, cmd_id, payload, true);
    }

    /** Replace one port's configuration after the initial sync (used for
     *  an explicit PWM frequency in gpio.write / gpio.<pin>). */
    public CommandResult configurePort(final DeIoCodec.PortConfigRec record) {
        final List<DeIoCodec.PortConfigRec> records = new ArrayList<>(1);
        records.add(record);
        final int cmd_id = nextCmdId();
        final byte[] payload = DeIoCodec.encodePortConfig(cmd_id, m_config.command_expiry_ms, records);
        return sendCommandAndWait(DeIoCodec.MSG_PORT_CONFIG, cmd_id, payload, true);
    }

    /** Build the wire config record of one configured pin against the
     *  board port descriptor. Null when the mode/kind pair is impossible. */
    public static DeIoCodec.PortConfigRec configRecord(final DeIoGpioConfig.Pin pin,
                                                       final DeIoCodec.PortDesc port) {
        if (!DeIoGpioUnits.kindMatches(pin.mode, port.kind)) return null;
        final DeIoCodec.PortConfigRec rec = new DeIoCodec.PortConfigRec(port.port_id, port.kind);
        if (pin.active_low) rec.flags |= DeIoCodec.FLAG_ACTIVE_LOW;
        if (pin.events) rec.flags |= DeIoCodec.FLAG_EVENTS;
        if (pin.payload) rec.flags |= DeIoCodec.FLAG_PAYLOAD;
        rec.freq_hz = port.kind == DeIoCodec.PORT_KIND_SERVO || port.kind == DeIoCodec.PORT_KIND_LED
                ? DeIoGpioUnits.configuredFreqHz(pin, port.kind) : 0;
        rec.debounce_ms = pin.debounce_ms;
        rec.pulse_ms = pin.pulse_ms;
        rec.grace_ms = pin.grace_ms;
        final int safe_mode = pin.safe_mode >= 0 ? pin.safe_mode
                : (port.kind == DeIoCodec.PORT_KIND_SERVO ? DeIoCodec.SAFE_HOLD : DeIoCodec.SAFE_OFF);
        rec.safe_mode = safe_mode;
        if (port.kind == DeIoCodec.PORT_KIND_SERVO || port.kind == DeIoCodec.PORT_KIND_LED) {
            rec.safe_value = DeIoGpioUnits.widthToWire(port.kind, (int) pin.safe_value, rec.freq_hz);
        } else {
            rec.safe_value = pin.safe_value != 0 ? 1 : 0;
        }
        return rec;
    }

    private void supervisorLoop() {
        int backoff_ms = BACKOFF_FIRST_MS;
        while (!isStopped()) {
            DeIoLink link = null;
            try {
                link = m_connector.open();
            } catch (IOException | RuntimeException e) {
                error("spp connect: " + errorText(e));
            }
            if (link == null) {
                sleepQuiet(backoff_ms);
                backoff_ms = Math.min(BACKOFF_MAX_MS, backoff_ms * 2);
                continue;
            }
            backoff_ms = BACKOFF_FIRST_MS;
            synchronized (m_lock) {
                if (m_ever_linked) {
                    m_reconnects++;
                } else {
                    m_ever_linked = true;
                }
            }
            notifyHealth();
            runSession(link);
        }
    }

    private void runSession(final DeIoLink link) {
        try {
            beginSession(link);
            final InputStream input = link.input();
            final byte[] buffer = new byte[READ_BUF];
            final DeIoCodec.FrameDecoder decoder = new DeIoCodec.FrameDecoder();
            while (!isStopped() && isCurrentLink(link)) {
                final int count = input.read(buffer);
                if (count < 0) throw new IOException("spp stream closed");
                if (count == 0) continue;
                synchronized (m_lock) {
                    m_last_rx_ms = System.currentTimeMillis();
                }
                final List<DeIoCodec.Frame> frames = decoder.feed(buffer, count);
                for (DeIoCodec.Frame frame : frames) {
                    handleFrame(link, frame);
                }
            }
        } catch (IOException | RuntimeException e) {
            if (!isStopped()) error("spp link: " + errorText(e));
        } finally {
            endSession(link);
        }
    }

    private void beginSession(final DeIoLink link) throws IOException {
        synchronized (m_lock) {
            m_session_generation++;
            m_link = link;
            m_output = link.output();
            m_board = null;
            m_linked = true;
            m_state_synced = false;
            m_sync_pending.clear();
            m_tx_seq[0] = m_tx_seq[1] = m_tx_seq[2] = m_tx_seq[3] = 0;
            m_last_rx_ms = System.currentTimeMillis();
            m_last_hb_tx_ms = 0;
            m_board_clock_offset_ms = CLOCK_UNSET;
            m_last_error = "";
            failAllPending("link restarted");
        }
        notifyLinkState();
        notifyHealth();
        writeFrame(DeIoCodec.CH_CONTROL, DeIoCodec.MSG_HELLO,
                DeIoCodec.encodeHostHello(m_config.token, true, m_config.host_name));
    }

    private void endSession(final DeIoLink link) {
        final boolean was_current;
        synchronized (m_lock) {
            was_current = m_link == link;
            if (was_current) {
                m_link = null;
                m_output = null;
                m_board = null;
                m_linked = false;
                m_state_synced = false;
                m_sync_pending.clear();
                failAllPending("link lost");
            }
        }
        link.close();
        if (was_current) {
            notifyLinkState();
            notifyHealth();
        }
    }

    private void handleFrame(final DeIoLink link, final DeIoCodec.Frame frame) {
        if (frame.type == DeIoCodec.MSG_HELLO && frame.channel == DeIoCodec.CH_CONTROL) {
            final DeIoCodec.BoardHello hello = DeIoCodec.decodeBoardHello(frame.payload);
            if (hello == null) {
                error("bad board hello");
                return;
            }
            if (hello.proto_min > DeIoCodec.PROTO_VER || hello.proto_ver < DeIoCodec.PROTO_VER) {
                error("unsupported protocol " + hello.proto_min + ".." + hello.proto_ver);
                link.close();
                return;
            }
            synchronized (m_lock) {
                m_board = hello;
            }
            m_board_clock_offset_ms = System.currentTimeMillis() - hello.uptime_ms;
            if (m_listener != null) m_listener.onHello(hello);
            notifyHealth();
            startPortConfig(link, hello);
            return;
        }
        if (frame.type == DeIoCodec.MSG_HEARTBEAT && frame.channel == DeIoCodec.CH_CONTROL) {
            if (frame.payload != null && frame.payload.length >= 4) {
                m_board_clock_offset_ms = System.currentTimeMillis()
                        - DeIoCodec.u32(frame.payload, 0);
            }
            return;
        }
        if (frame.type == DeIoCodec.MSG_ACK) {
            final DeIoCodec.Ack ack = DeIoCodec.decodeAck(frame.payload);
            if (ack != null && !handleAck(ack) && ack.ref_type == DeIoCodec.MSG_HELLO) {
                error("hello refused: " + DeIoCodec.ackName(ack.code));
                link.close();
            }
            return;
        }
        if (frame.type == DeIoCodec.MSG_EVENT && frame.channel == DeIoCodec.CH_GPIO) {
            final List<DeIoCodec.EventRec> events = DeIoCodec.decodeEvent(frame.payload);
            if (events == null) return;
            for (DeIoCodec.EventRec event : events) {
                handleEvent(event);
            }
            return;
        }
        if (frame.type == DeIoCodec.MSG_SENSOR_DATA && frame.channel == DeIoCodec.CH_SENSOR) {
            final List<DeIoCodec.SensorDataRec> records = DeIoCodec.decodeSensorData(frame.payload);
            if (records == null || m_listener == null) return;
            for (DeIoCodec.SensorDataRec record : records) {
                m_listener.onSensorData(record);
            }
        }
    }

    private void startPortConfig(final DeIoLink link, final DeIoCodec.BoardHello hello) {
        final int generation;
        synchronized (m_lock) {
            generation = m_session_generation;
        }
        final List<DeIoCodec.PortConfigRec> records = new ArrayList<>();
        final List<String> missing = new ArrayList<>();
        for (DeIoGpioConfig.Pin pin : m_config.pins) {
            final DeIoCodec.PortDesc port = hello.portByName(pin.port);
            if (port == null) {
                missing.add(pin.port);
                continue;
            }
            final DeIoCodec.PortConfigRec rec = configRecord(pin, port);
            if (rec == null) {
                missing.add(pin.port + "(kind)");
                continue;
            }
            records.add(rec);
        }
        final List<DeIoCodec.SensorConfigRec> sensor_records = new ArrayList<>();
        final List<String> missing_sensors = new ArrayList<>();
        for (int i = 0; i < m_config.sensors.size(); i++) {
            final DeIoGpioConfig.Sensor sensor = m_config.sensors.get(i);
            final DeIoCodec.SensorDriverDesc driver = resolveDriver(sensor, hello);
            if (driver == null) {
                missing_sensors.add(sensor.name + "(driver)");
                continue;
            }
            final DeIoCodec.I2cBusDesc bus = resolveBus(sensor, hello);
            if (bus == null) {
                missing_sensors.add(sensor.name + "(bus)");
                continue;
            }
            final DeIoCodec.SensorConfigRec rec = new DeIoCodec.SensorConfigRec(
                    i, driver.driver_id, bus.bus_id, sensor.addr, sensor.qty);
            rec.period_ms = sensor.period_ms;
            // host-side threshold evaluation: the board streams rate reports
            rec.mode = DeIoCodec.SENSOR_MODE_RATE;
            sensor_records.add(rec);
        }
        synchronized (m_lock) {
            m_sync_pending.clear();
            for (DeIoCodec.PortConfigRec rec : records) m_sync_pending.add(rec.port_id);
            if (records.isEmpty()) m_state_synced = true;
        }
        if (!missing.isEmpty()) error("missing board ports: " + join(missing));
        if (!missing_sensors.isEmpty()) error("missing sensors: " + join(missing_sensors));
        if (records.isEmpty() && sensor_records.isEmpty()) {
            notifyLinkState();
            return;
        }
        new Thread(() -> configureSessionPorts(link, generation, records, sensor_records),
                "deio_port_config").start();
    }

    private void configureSessionPorts(final DeIoLink link, final int generation,
                                       final List<DeIoCodec.PortConfigRec> records,
                                       final List<DeIoCodec.SensorConfigRec> sensor_records) {
        for (int first = 0; first < records.size(); first += MAX_PORT_CONFIG_RECORDS) {
            if (!isCurrentGeneration(link, generation)) return;
            final int end = Math.min(records.size(), first + MAX_PORT_CONFIG_RECORDS);
            final List<DeIoCodec.PortConfigRec> batch = new ArrayList<>(records.subList(first, end));
            final int cmd_id = nextCmdId();
            final byte[] payload = DeIoCodec.encodePortConfig(cmd_id, m_config.command_expiry_ms, batch);
            final CommandResult result = sendCommandAndWait(DeIoCodec.MSG_PORT_CONFIG,
                    cmd_id, payload, false);
            if (!result.ok && isCurrentGeneration(link, generation)) {
                error("port_config: " + result.error);
                return;
            }
        }
        for (int first = 0; first < sensor_records.size();
             first += DeIoCodec.MAX_SENSOR_CONFIG_RECORDS) {
            if (!isCurrentGeneration(link, generation)) return;
            final int end = Math.min(sensor_records.size(),
                    first + DeIoCodec.MAX_SENSOR_CONFIG_RECORDS);
            final List<DeIoCodec.SensorConfigRec> batch =
                    new ArrayList<>(sensor_records.subList(first, end));
            final int cmd_id = nextCmdId();
            final byte[] payload = DeIoCodec.encodeSensorConfig(cmd_id,
                    m_config.command_expiry_ms, batch);
            final CommandResult result = sendCommandAndWait(DeIoCodec.MSG_SENSOR_CONFIG,
                    cmd_id, payload, false);
            if (!result.ok && isCurrentGeneration(link, generation)) {
                error("sensor_config: " + result.error);
                return;
            }
        }
    }

    private static DeIoCodec.SensorDriverDesc resolveDriver(final DeIoGpioConfig.Sensor sensor,
                                                          final DeIoCodec.BoardHello hello) {
        if (sensor.driver_id >= 0) return hello.driverById(sensor.driver_id);
        return hello.driverByName(sensor.driver);
    }

    private static DeIoCodec.I2cBusDesc resolveBus(final DeIoGpioConfig.Sensor sensor,
                                                   final DeIoCodec.BoardHello hello) {
        if (sensor.bus_id >= 0) return hello.busById(sensor.bus_id);
        if (!sensor.bus.isEmpty()) return hello.busByName(sensor.bus);
        return hello.i2c_buses.isEmpty() ? null : hello.i2c_buses.get(0);
    }

    private void handleEvent(final DeIoCodec.EventRec event) {
        boolean sync_complete = false;
        synchronized (m_lock) {
            if (event.kind == DeIoCodec.EVENT_STATE) {
                m_sync_pending.remove(event.port_id);
                if (!m_state_synced && m_sync_pending.isEmpty() && m_board != null) {
                    m_state_synced = true;
                    sync_complete = true;
                }
            }
        }
        if (m_listener != null) m_listener.onEvent(event);
        if (sync_complete) notifyLinkState();
    }

    private boolean handleAck(final DeIoCodec.Ack ack) {
        final Pending pending;
        synchronized (m_lock) {
            pending = m_pending.get(pendingKey(ack.ref_type, ack.ref_cmd_id));
            if (pending != null) {
                m_rtt_ms = Math.max(0, System.currentTimeMillis() - pending.last_sent_ms);
            }
        }
        if (pending != null) {
            pending.ack = ack;
            pending.done.countDown();
            notifyHealth();
            return true;
        }
        return false;
    }

    private CommandResult sendCommandAndWait(final int type, final int cmd_id,
                                             final byte[] payload, final boolean require_ready) {
        if (require_ready && !isReady()) return CommandResult.error("link not ready");
        final DeIoLink link;
        synchronized (m_lock) {
            link = m_link;
            if (link == null || m_output == null) return CommandResult.error("link down");
        }
        final Pending pending = new Pending(type, cmd_id, System.currentTimeMillis());
        final String key = pendingKey(type, cmd_id);
        synchronized (m_lock) {
            m_pending.put(key, pending);
        }
        try {
            for (int attempt = 0; attempt < 2; attempt++) {
                pending.last_sent_ms = System.currentTimeMillis();
                try {
                    writeFrame(commandChannel(type), type, payload);
                } catch (IOException e) {
                    removePending(key, pending);
                    return CommandResult.error("write: " + errorText(e));
                }
                final boolean answered;
                try {
                    answered = pending.done.await(m_config.command_timeout_ms, TimeUnit.MILLISECONDS);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    removePending(key, pending);
                    return CommandResult.error("interrupted");
                }
                if (answered && pending.fail_error != null) {
                    removePending(key, pending);
                    return CommandResult.error(pending.fail_error);
                }
                if (answered && pending.ack != null) {
                    removePending(key, pending);
                    if (pending.ack.code == DeIoCodec.ACK_OK) return CommandResult.ok(false);
                    if (pending.ack.code == DeIoCodec.ACK_DUPLICATE) return CommandResult.ok(true);
                    return CommandResult.error(DeIoCodec.ackName(pending.ack.code));
                }
                if (!isCurrentLink(link)) {
                    removePending(key, pending);
                    return CommandResult.error("link lost");
                }
            }
            removePending(key, pending);
            return CommandResult.error("ack timeout");
        } catch (RuntimeException e) {
            removePending(key, pending);
            return CommandResult.error(errorText(e));
        }
    }

    private void tickerLoop() {
        while (!isStopped()) {
            sleepQuiet(TICK_MS);
            if (isStopped()) return;
            final long now = System.currentTimeMillis();
            final DeIoLink link;
            final boolean linked;
            final long last_rx;
            final long last_hb;
            synchronized (m_lock) {
                link = m_link;
                linked = m_linked;
                last_rx = m_last_rx_ms;
                last_hb = m_last_hb_tx_ms;
            }
            if (!linked || link == null) continue;
            if (now - last_rx > m_config.link_timeout_ms) {
                error("heartbeat timeout");
                link.close();
                continue;
            }
            if (now - last_hb >= m_config.heartbeat_ms) {
                try {
                    writeFrame(DeIoCodec.CH_CONTROL, DeIoCodec.MSG_HEARTBEAT,
                            DeIoCodec.encodeHeartbeat(now));
                } catch (IOException e) {
                    error("heartbeat write: " + errorText(e));
                    link.close();
                }
            }
        }
    }

    private static int commandChannel(final int type) {
        if (type == DeIoCodec.MSG_READ || type == DeIoCodec.MSG_SET
                || type == DeIoCodec.MSG_PORT_CONFIG) return DeIoCodec.CH_GPIO;
        if (type == DeIoCodec.MSG_SENSOR_CONFIG) return DeIoCodec.CH_SENSOR;
        return DeIoCodec.CH_CONTROL;
    }

    private void writeFrame(final int channel, final int type, final byte[] payload) throws IOException {
        final OutputStream output;
        synchronized (m_lock) {
            output = m_output;
        }
        if (output == null) throw new IOException("link down");
        final byte[] wire;
        synchronized (m_write_lock) {
            final int seq;
            synchronized (m_lock) {
                seq = m_tx_seq[channel] & 0xFF;
                m_tx_seq[channel] = (m_tx_seq[channel] + 1) & 0xFF;
                if (channel == DeIoCodec.CH_CONTROL) {
                    m_last_hb_tx_ms = System.currentTimeMillis();
                }
            }
            wire = DeIoCodec.frameEncode(channel, seq, type, payload);
            if (wire.length == 0) throw new IOException("frame too large");
            output.write(wire);
            output.flush();
        }
    }

    private boolean isCurrentLink(final DeIoLink link) {
        synchronized (m_lock) {
            return m_link == link;
        }
    }

    private boolean isCurrentGeneration(final DeIoLink link, final int generation) {
        synchronized (m_lock) {
            return m_link == link && m_session_generation == generation && !m_stopped;
        }
    }

    private int nextCmdId() {
        synchronized (m_lock) {
            final int out = m_cmd_id & 0xFFFF;
            m_cmd_id = (m_cmd_id + 1) & 0xFFFF;
            return out;
        }
    }

    private static String pendingKey(final int type, final int cmd_id) {
        return type + ":" + cmd_id;
    }

    private void removePending(final String key, final Pending pending) {
        synchronized (m_lock) {
            if (m_pending.get(key) == pending) m_pending.remove(key);
        }
    }

    private void failAllPending(final String error) {
        for (Pending pending : m_pending.values()) {
            pending.fail_error = error;
            pending.done.countDown();
        }
        m_pending.clear();
    }

    private void error(final String error) {
        synchronized (m_lock) {
            m_last_error = error != null ? error : "";
        }
        if (m_listener != null) m_listener.onError(error);
        notifyHealth();
    }

    private void notifyLinkState() {
        final boolean linked;
        final boolean synced;
        synchronized (m_lock) {
            linked = m_linked;
            synced = m_state_synced;
        }
        if (m_listener != null) m_listener.onLinkState(linked, synced);
    }

    private void notifyHealth() {
        if (m_listener != null) m_listener.onHealthChanged();
    }

    private boolean isStopped() {
        synchronized (m_lock) {
            return m_stopped;
        }
    }

    private static void sleepQuiet(final long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private static void joinQuiet(final Thread thread) {
        if (thread == null) return;
        try {
            thread.join(700);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private static String errorText(final Exception e) {
        final String message = e.getMessage();
        return message != null ? message : e.getClass().getSimpleName();
    }

    private static String join(final List<String> parts) {
        final StringBuilder out = new StringBuilder();
        for (String part : parts) {
            if (out.length() > 0) out.append(", ");
            out.append(part);
        }
        return out.toString();
    }
}
