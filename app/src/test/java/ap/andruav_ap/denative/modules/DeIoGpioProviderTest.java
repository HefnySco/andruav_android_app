package ap.andruav_ap.denative.modules;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.json.JSONObject;
import org.junit.Test;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Callable;

import de.databus.CapSchema;
import de.databus.caps.CapabilityHost;
import de.databus.caps.DeCapabilityProvider;

/** AN-0190: DE-IO protocol and gpio provider over a fake in-memory SPP stream. */
public class DeIoGpioProviderTest {

    // ---------------------------------------------------------------
    // fake full-duplex SPP stream
    // ---------------------------------------------------------------

    private static final class BytePipe {
        private final ArrayDeque<Byte> m_bytes = new ArrayDeque<>();
        private boolean m_closed;

        synchronized int read(final byte[] buffer) throws IOException {
            while (m_bytes.isEmpty()) {
                if (m_closed) return -1;
                try {
                    wait();
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    throw new IOException("interrupted");
                }
            }
            int count = 0;
            while (count < buffer.length && !m_bytes.isEmpty()) {
                buffer[count++] = m_bytes.removeFirst();
            }
            return count;
        }

        synchronized void write(final byte[] buffer, final int off, final int len) throws IOException {
            if (m_closed) throw new IOException("pipe closed");
            for (int i = off; i < off + len; i++) m_bytes.addLast(buffer[i]);
            notifyAll();
        }

        synchronized void close() {
            m_closed = true;
            notifyAll();
        }
    }

    private static final class PipeInput extends InputStream {
        private final BytePipe m_pipe;

        PipeInput(final BytePipe pipe) { m_pipe = pipe; }

        @Override
        public int read() throws IOException {
            final byte[] one = new byte[1];
            final int count = read(one, 0, 1);
            return count == 1 ? one[0] & 0xFF : -1;
        }

        @Override
        public int read(final byte[] buffer, final int off, final int len) throws IOException {
            if (len == 0) return 0;
            final byte[] chunk = new byte[len];
            final int count = m_pipe.read(chunk);
            if (count > 0) System.arraycopy(chunk, 0, buffer, off, count);
            return count;
        }
    }

    private static final class PipeOutput extends OutputStream {
        private final BytePipe m_pipe;

        PipeOutput(final BytePipe pipe) { m_pipe = pipe; }

        @Override
        public void write(final int value) throws IOException {
            m_pipe.write(new byte[]{(byte) value}, 0, 1);
        }

        @Override
        public void write(final byte[] buffer, final int off, final int len) throws IOException {
            m_pipe.write(buffer, off, len);
        }
    }

    private static final class FakeLink implements DeIoLink {
        private final BytePipe m_host_to_board;
        private final BytePipe m_board_to_host;

        FakeLink(final BytePipe host_to_board, final BytePipe board_to_host) {
            m_host_to_board = host_to_board;
            m_board_to_host = board_to_host;
        }

        @Override
        public String name() { return "fake-spp"; }

        @Override
        public InputStream input() { return new PipeInput(m_board_to_host); }

        @Override
        public OutputStream output() { return new PipeOutput(m_host_to_board); }

        @Override
        public Integer rssiDbm() { return null; }

        @Override
        public void close() {
            m_host_to_board.close();
            m_board_to_host.close();
        }
    }

    private static final class Pair {
        final BytePipe host_to_board = new BytePipe();
        final BytePipe board_to_host = new BytePipe();
        final DeIoLink host_link = new FakeLink(host_to_board, board_to_host);
        final InputStream board_input = new PipeInput(host_to_board);
        final OutputStream board_output = new PipeOutput(board_to_host);
    }

    private static final class FakeConnector implements DeIoController.Connector {
        private final List<Pair> m_pairs;
        private int m_index;
        int opens;

        FakeConnector(final Pair... pairs) {
            m_pairs = new ArrayList<>();
            for (Pair pair : pairs) m_pairs.add(pair);
        }

        @Override
        public synchronized DeIoLink open() throws IOException {
            opens++;
            if (m_index < m_pairs.size()) return m_pairs.get(m_index++).host_link;
            throw new IOException("no fake board");
        }
    }

    // ---------------------------------------------------------------
    // fake protocol-v1 board
    // ---------------------------------------------------------------

    private static final class FakeBoard implements Runnable {
        final Pair pair;
        final Map<Integer, Long> values = new HashMap<>();
        final Set<Integer> seen_set_cmds = new HashSet<>();
        final int[] tx_seq = new int[4];
        volatile boolean running = true;
        volatile boolean responsive = true;
        volatile boolean heartbeats = true;
        volatile boolean drop_first_set_ack;
        volatile int state_delay_ms;
        int hello_count;
        int port_config_count;
        int set_apply_count;
        int duplicate_ack_count;
        int last_set_cmd = -1;
        int last_set_op = -1;
        long last_set_value = -1;
        private Thread thread;
        private Thread heartbeat_thread;
        private boolean first_set_ack_dropped;

        FakeBoard(final Pair pair) {
            this.pair = pair;
        }

        void start() {
            thread = new Thread(this, "fake-deio-board");
            thread.start();
            heartbeat_thread = new Thread(() -> {
                while (running) {
                    try {
                        Thread.sleep(50);
                    } catch (InterruptedException e) {
                        return;
                    }
                    if (responsive && heartbeats) {
                        try {
                            sendFrame(DeIoCodec.CH_CONTROL, DeIoCodec.MSG_HEARTBEAT,
                                    DeIoCodec.encodeHeartbeat(System.currentTimeMillis()));
                        } catch (IOException ignored) {
                            return;
                        }
                    }
                }
            }, "fake-deio-heartbeat");
            heartbeat_thread.start();
        }

        void stop() {
            running = false;
            if (thread != null) thread.interrupt();
            if (heartbeat_thread != null) heartbeat_thread.interrupt();
        }

        @Override
        public void run() {
            final byte[] buffer = new byte[256];
            final DeIoCodec.FrameDecoder decoder = new DeIoCodec.FrameDecoder();
            try {
                while (running) {
                    final int count = pair.board_input.read(buffer);
                    if (count < 0) return;
                    if (count == 0) continue;
                    for (DeIoCodec.Frame frame : decoder.feed(buffer, count)) {
                        if (responsive) handle(frame);
                    }
                }
            } catch (IOException ignored) {
            }
        }

        private void handle(final DeIoCodec.Frame frame) throws IOException {
            if (frame.type == DeIoCodec.MSG_HELLO && frame.channel == DeIoCodec.CH_CONTROL) {
                hello_count++;
                sendFrame(DeIoCodec.CH_CONTROL, DeIoCodec.MSG_HELLO, boardHelloPayload());
                return;
            }
            if (frame.type == DeIoCodec.MSG_PORT_CONFIG && frame.channel == DeIoCodec.CH_GPIO) {
                port_config_count++;
                final int cmd_id = DeIoCodec.u16(frame.payload, 0);
                final int count = frame.payload[4] & 0xFF;
                final List<DeIoCodec.EventRec> states = new ArrayList<>();
                for (int i = 0; i < count; i++) {
                    final int port_id = frame.payload[5 + i * DeIoCodec.PORT_CONFIG_RECORD_LEN] & 0xFF;
                    values.putIfAbsent(port_id, 0L);
                    states.add(new DeIoCodec.EventRec(port_id, DeIoCodec.EVENT_STATE,
                            values.get(port_id), 10));
                }
                sendFrame(DeIoCodec.CH_GPIO, DeIoCodec.MSG_ACK,
                        DeIoCodec.encodeAck(DeIoCodec.MSG_PORT_CONFIG, cmd_id, DeIoCodec.ACK_OK));
                sendStatesAfterDelay(states);
                return;
            }
            if (frame.type == DeIoCodec.MSG_SET && frame.channel == DeIoCodec.CH_GPIO) {
                final int cmd_id = DeIoCodec.u16(frame.payload, 0);
                last_set_cmd = cmd_id;
                if (seen_set_cmds.contains(cmd_id)) {
                    duplicate_ack_count++;
                    sendFrame(DeIoCodec.CH_GPIO, DeIoCodec.MSG_ACK,
                            DeIoCodec.encodeAck(DeIoCodec.MSG_SET, cmd_id, DeIoCodec.ACK_DUPLICATE));
                    return;
                }
                seen_set_cmds.add(cmd_id);
                set_apply_count++;
                final int count = frame.payload[4] & 0xFF;
                final List<DeIoCodec.EventRec> events = new ArrayList<>();
                for (int i = 0; i < count; i++) {
                    final int pos = 5 + i * DeIoCodec.SET_RECORD_LEN;
                    final int port_id = frame.payload[pos] & 0xFF;
                    final int op = frame.payload[pos + 1] & 0xFF;
                    final long value = DeIoCodec.u32(frame.payload, pos + 2);
                    last_set_op = op;
                    last_set_value = value;
                    final long old = values.getOrDefault(port_id, 0L);
                    long now = value;
                    if (op == DeIoCodec.SET_OP_TOGGLE) now = old == 0 ? 1 : 0;
                    if (op == DeIoCodec.SET_OP_PULSE) now = 1;
                    values.put(port_id, now);
                    if (op == DeIoCodec.SET_OP_LEVEL || op == DeIoCodec.SET_OP_TOGGLE) {
                        events.add(new DeIoCodec.EventRec(port_id,
                                now != 0 ? DeIoCodec.EVENT_WENT_ON : DeIoCodec.EVENT_WENT_OFF,
                                now, 20));
                    } else {
                        events.add(new DeIoCodec.EventRec(port_id, DeIoCodec.EVENT_STATE, now, 20));
                    }
                }
                final boolean drop = drop_first_set_ack && !first_set_ack_dropped;
                if (drop) {
                    first_set_ack_dropped = true;
                } else {
                    sendFrame(DeIoCodec.CH_GPIO, DeIoCodec.MSG_ACK,
                            DeIoCodec.encodeAck(DeIoCodec.MSG_SET, cmd_id, DeIoCodec.ACK_OK));
                }
                for (DeIoCodec.EventRec event : events) {
                    sendFrame(DeIoCodec.CH_GPIO, DeIoCodec.MSG_EVENT,
                            DeIoCodec.encodeEvent(singleton(event)));
                }
                return;
            }
            if (frame.type == DeIoCodec.MSG_READ && frame.channel == DeIoCodec.CH_GPIO) {
                final int cmd_id = DeIoCodec.u16(frame.payload, 0);
                final int port_id = frame.payload[2] & 0xFF;
                sendFrame(DeIoCodec.CH_GPIO, DeIoCodec.MSG_ACK,
                        DeIoCodec.encodeAck(DeIoCodec.MSG_READ, cmd_id, DeIoCodec.ACK_OK));
                final List<DeIoCodec.EventRec> states = new ArrayList<>();
                if (port_id == DeIoCodec.READ_ALL_PORTS) {
                    for (Map.Entry<Integer, Long> entry : values.entrySet()) {
                        states.add(new DeIoCodec.EventRec(entry.getKey(), DeIoCodec.EVENT_STATE,
                                entry.getValue(), 30));
                    }
                } else {
                    states.add(new DeIoCodec.EventRec(port_id, DeIoCodec.EVENT_STATE,
                            values.getOrDefault(port_id, 0L), 30));
                }
                sendFrame(DeIoCodec.CH_GPIO, DeIoCodec.MSG_EVENT, DeIoCodec.encodeEvent(states));
            }
        }

        private void sendStatesAfterDelay(final List<DeIoCodec.EventRec> states) {
            if (state_delay_ms <= 0) {
                try {
                    sendFrame(DeIoCodec.CH_GPIO, DeIoCodec.MSG_EVENT, DeIoCodec.encodeEvent(states));
                } catch (IOException ignored) {
                }
                return;
            }
            new Thread(() -> {
                try {
                    Thread.sleep(state_delay_ms);
                    sendFrame(DeIoCodec.CH_GPIO, DeIoCodec.MSG_EVENT, DeIoCodec.encodeEvent(states));
                } catch (IOException | InterruptedException ignored) {
                }
            }).start();
        }

        void injectEvent(final int port_id, final int kind, final long value) throws IOException {
            values.put(port_id, value);
            sendFrame(DeIoCodec.CH_GPIO, DeIoCodec.MSG_EVENT,
                    DeIoCodec.encodeEvent(singleton(new DeIoCodec.EventRec(port_id, kind, value, 40))));
        }

        private synchronized void sendFrame(final int channel, final int type,
                                            final byte[] payload) throws IOException {
            final byte[] wire = DeIoCodec.frameEncode(channel, tx_seq[channel] & 0xFF, type, payload);
            tx_seq[channel] = (tx_seq[channel] + 1) & 0xFF;
            pair.board_output.write(wire);
            pair.board_output.flush();
        }
    }

    private static List<DeIoCodec.EventRec> singleton(final DeIoCodec.EventRec rec) {
        final List<DeIoCodec.EventRec> out = new ArrayList<>(1);
        out.add(rec);
        return out;
    }

    private static byte[] boardHelloPayload() {
        final ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write(1); // dir board
        out.write(1); // proto major
        out.write(1); // proto min
        put32(out, 0x00010002);
        out.write(0); // power-on reset
        put32(out, 1000);
        tlv(out, DeIoCodec.CAP_BOARD_NAME, "de-io".getBytes());
        tlv(out, DeIoCodec.CAP_PORT, portTlv(0, DeIoCodec.PORT_KIND_OUT, 0xFF, "out1"));
        tlv(out, DeIoCodec.CAP_PORT, portTlv(4, DeIoCodec.PORT_KIND_SERVO, 0, "servo1"));
        tlv(out, DeIoCodec.CAP_PORT, portTlv(8, DeIoCodec.PORT_KIND_LED, 1, "led1"));
        tlv(out, DeIoCodec.CAP_PORT, portTlv(12, DeIoCodec.PORT_KIND_IN, 0xFF, "in1"));
        tlv(out, DeIoCodec.CAP_FREQ_GROUP, new byte[]{0, 0, 50, 0, 50});
        tlv(out, DeIoCodec.CAP_FREQ_GROUP, new byte[]{1, 0, 100, 0x4e, 0x20});
        tlv(out, DeIoCodec.CAP_LINK, new byte[]{1, 2});
        return out.toByteArray();
    }

    private static byte[] portTlv(final int id, final int kind, final int group, final String name) {
        final byte[] text = name.getBytes();
        final byte[] out = new byte[3 + text.length];
        out[0] = (byte) id;
        out[1] = (byte) kind;
        out[2] = (byte) group;
        System.arraycopy(text, 0, out, 3, text.length);
        return out;
    }

    private static void tlv(final ByteArrayOutputStream out, final int tag, final byte[] value) {
        out.write(tag);
        out.write(value.length);
        out.write(value, 0, value.length);
    }

    private static void put32(final ByteArrayOutputStream out, final long value) {
        out.write((int) (value >> 24) & 0xFF);
        out.write((int) (value >> 16) & 0xFF);
        out.write((int) (value >> 8) & 0xFF);
        out.write((int) value & 0xFF);
    }

    // ---------------------------------------------------------------
    // provider harness
    // ---------------------------------------------------------------

    private static final class FakeHost extends CapabilityHost {
        final List<String> names = new ArrayList<>();
        final List<JSONObject> payloads = new ArrayList<>();
        int publishes;

        FakeHost() {
            super(null, null);
        }

        @Override
        public String fireEvent(final String ns, final String ev, final JSONObject payload) {
            names.add(ns + "." + ev);
            payloads.add(payload);
            return "nonce";
        }

        @Override
        public void publishState(final String ns, final boolean full) {
            publishes++;
        }
    }

    private static final class Sink implements DeCapabilityProvider.ResultSink {
        JSONObject ok;
        String err;

        @Override
        public void ok(final JSONObject data) { ok = data; }

        @Override
        public void err(final String error) { err = error; }
    }

    private static final class Harness {
        final Pair pair = new Pair();
        final FakeBoard board = new FakeBoard(pair);
        final FakeConnector connector = new FakeConnector(pair);
        final DeIoGpioConfig config = testConfig();
        final DeIoGpioProvider provider = new DeIoGpioProvider(config, connector, "test");
        final FakeHost host = new FakeHost();

        void start() {
            board.start();
            provider.attach(host);
            provider.start();
        }

        void stop() {
            provider.stop();
            board.stop();
        }
    }

    private static DeIoGpioConfig testConfig() {
        return DeIoGpioConfig.parse("{"
                + "\"enabled\":true,\"bt_mac\":\"00:11:22:33:44:55\",\"token\":\"DEIO\","
                + "\"heartbeat_ms\":100,\"link_timeout_ms\":500,"
                + "\"command_timeout_ms\":100,\"command_expiry_ms\":300,"
                + "\"pins\":["
                + "{\"port\":\"out1\",\"name\":\"gate_lock\",\"mode\":1,\"events\":true},"
                + "{\"port\":\"servo1\",\"name\":\"drop_servo\",\"mode\":2,\"value\":50,\"width\":512},"
                + "{\"port\":\"led1\",\"name\":\"lamp\",\"mode\":2,\"value\":5000,\"width\":256},"
                + "{\"port\":\"in1\",\"name\":\"gate_closed\",\"mode\":0,\"events\":true}"
                + "]}");
    }

    private static void waitFor(final String what, final Callable<Boolean> condition) throws Exception {
        final long end = System.currentTimeMillis() + 5000;
        while (System.currentTimeMillis() < end) {
            if (condition.call()) return;
            Thread.sleep(20);
        }
        throw new AssertionError("timeout waiting for " + what);
    }

    // ---------------------------------------------------------------
    // tests
    // ---------------------------------------------------------------

    @Test
    public void codecMatchesSpecVectors() {
        final byte[] hello_payload = DeIoCodec.encodeHostHello("DEIO", true, "TOOL");
        assertEquals(hex("01 01 02 01 0f 01 04 44 45 49 4f 01 04 54 4f 4f 4c 9a f5 00"),
                hex(DeIoCodec.frameEncode(0, 0, DeIoCodec.MSG_HELLO, hello_payload)));

        final List<DeIoCodec.SetRec> set = new ArrayList<>(1);
        set.add(new DeIoCodec.SetRec(0, DeIoCodec.SET_OP_LEVEL, 1));
        assertEquals(hex("04 01 01 11 05 0a 01 f4 01 01 01 01 01 04 01 36 0f 00"),
                hex(DeIoCodec.frameEncode(1, 1, DeIoCodec.MSG_SET,
                        DeIoCodec.encodeSet(10, 500, set))));

        final List<DeIoCodec.SetRec> servo = new ArrayList<>(1);
        servo.add(new DeIoCodec.SetRec(4, DeIoCodec.SET_OP_WIDTH_US, 1500));
        assertEquals(hex("04 01 02 11 07 0b 01 f4 01 04 03 01 05 05 dc 9b b9 00"),
                hex(DeIoCodec.frameEncode(1, 2, DeIoCodec.MSG_SET,
                        DeIoCodec.encodeSet(11, 500, servo))));

        final List<DeIoCodec.SetRec> led = new ArrayList<>(1);
        led.add(new DeIoCodec.SetRec(8, DeIoCodec.SET_OP_DUTY, 5000));
        assertEquals(hex("04 01 03 11 07 0c 01 f4 01 08 04 01 05 13 88 1d b3 00"),
                hex(DeIoCodec.frameEncode(1, 3, DeIoCodec.MSG_SET,
                        DeIoCodec.encodeSet(12, 500, led))));

        assertEquals(hex("04 01 04 12 05 0d ff 5c d5 00"),
                hex(DeIoCodec.frameEncode(1, 4, DeIoCodec.MSG_READ,
                        DeIoCodec.encodeRead(13, DeIoCodec.READ_ALL_PORTS))));

        final DeIoCodec.PortConfigRec port_config = new DeIoCodec.PortConfigRec(0, DeIoCodec.PORT_KIND_OUT);
        port_config.flags = 0x03;
        port_config.debounce_ms = 0;
        port_config.pulse_ms = 500;
        final List<DeIoCodec.PortConfigRec> configs = new ArrayList<>(1);
        configs.add(port_config);
        assertEquals(hex("02 01 02 10 05 09 03 e8 01 03 01 03 01 01 01 01 01 03 01 f4 01 01 01 01 01 01 03 b2 c6 00"),
                hex(DeIoCodec.frameEncode(1, 0, DeIoCodec.MSG_PORT_CONFIG,
                        DeIoCodec.encodePortConfig(9, 1000, configs))));

        final List<DeIoCodec.EventRec> events = new ArrayList<>(1);
        events.add(new DeIoCodec.EventRec(12, DeIoCodec.EVENT_WENT_ON, 1, 900000));
        assertEquals(hex("07 01 05 13 01 0c 01 01 01 02 01 06 0d bb a0 eb 03 00"),
                hex(DeIoCodec.frameEncode(1, 5, DeIoCodec.MSG_EVENT,
                        DeIoCodec.encodeEvent(events))));

        assertEquals(hex("05 01 06 7f 11 02 0a 03 3e e9 00"),
                hex(DeIoCodec.frameEncode(1, 6, DeIoCodec.MSG_ACK,
                        DeIoCodec.encodeAck(DeIoCodec.MSG_SET, 10, DeIoCodec.ACK_OK))));
        assertEquals(hex("05 01 07 7f 11 05 0a 07 0b ae 00"),
                hex(DeIoCodec.frameEncode(1, 7, DeIoCodec.MSG_ACK,
                        DeIoCodec.encodeAck(DeIoCodec.MSG_SET, 10, DeIoCodec.ACK_DUPLICATE))));
    }

    @Test
    public void configNormalizesNamesAndRejectsDuplicateLogicalPorts() {
        final DeIoGpioConfig config = DeIoGpioConfig.parse("{"
                + "\"enabled\":true,\"bt_mac\":\"00:11:22:33:44:55\","
                + "\"pins\":["
                + "{\"port\":\"OUT1\",\"name\":\"Gate_Lock\",\"mode\":1},"
                + "{\"port\":\"out1\",\"name\":\"other\",\"mode\":1}"
                + "]}");
        assertTrue(config.enabled);
        assertEquals(1, config.pins.size());
        assertEquals("out1", config.pins.get(0).port);
        assertEquals("gate_lock", config.pins.get(0).name);
        assertTrue(config.warnings.toString().contains("duplicated"));

        final DeIoGpioConfig no_mac = DeIoGpioConfig.parse("{\"enabled\":true,\"pins\":[]}");
        assertFalse(no_mac.enabled);
    }

    @Test
    public void advertValidatesAndListsGpioPinsVerbsEventsAndHealth() throws Exception {
        final Harness h = new Harness();
        final JSONObject advert = (JSONObject) h.provider.adverts().get(0);
        assertEquals("", CapSchema.cap_validate_advert(advert));
        assertEquals("gpio", advert.getString("ns"));

        final JSONObject state = advert.getJSONObject("state");
        assertTrue(state.has("linked"));
        assertTrue(state.has("rssi"));
        assertTrue(state.has("reconnects"));
        assertTrue(state.has("rtt_ms"));
        assertTrue(state.has("gate_lock"));
        assertTrue(state.has("drop_servo"));
        assertTrue(state.has("lamp"));
        assertTrue(state.has("gate_closed"));

        final JSONObject actions = advert.getJSONObject("actions");
        assertTrue(actions.has("write"));
        assertTrue(actions.has("read"));
        assertTrue(actions.has("gate_lock"));
        assertTrue(actions.has("drop_servo"));
        assertTrue(actions.has("lamp"));

        final JSONObject patterns = advert.getJSONObject("event_patterns");
        for (String verb : new String[]{"went_on", "went_off", "changed", "on", "off", "toggle", "pulse", "set"}) {
            assertTrue("missing *." + verb, patterns.has("*." + verb));
        }
    }

    @Test
    public void helloSetAndBoardEventPassThroughFakeSpp() throws Exception {
        final Harness h = new Harness();
        try {
            h.start();
            waitFor("initial state sync", () -> h.provider.controller().isReady());
            assertEquals(1, h.board.hello_count);
            assertEquals(1, h.board.port_config_count);

            final Sink sink = new Sink();
            h.provider.invoke("set1", "gpio", "write",
                    new JSONObject().put("pin", "gate_lock").put("value", 1), 5000, sink);
            assertNull(sink.err);
            assertNotNull(sink.ok);
            assertEquals(1L, h.board.values.get(0).longValue());
            assertEquals(DeIoCodec.SET_OP_LEVEL, h.board.last_set_op);

            waitFor("invoke fact", () -> h.host.names.contains("gpio.gate_lock.went_on"));
            final int invoke_index = h.host.names.indexOf("gpio.gate_lock.went_on");
            assertEquals("invoke", h.host.payloads.get(invoke_index).getString("src"));

            h.board.injectEvent(12, DeIoCodec.EVENT_WENT_ON, 1);
            waitFor("went_on fact", () -> h.host.names.contains("gpio.gate_closed.went_on"));
            final int input_index = h.host.names.indexOf("gpio.gate_closed.went_on");
            assertEquals("input", h.host.payloads.get(input_index).getString("src"));
            assertEquals(1, h.provider.state("gpio").getInt("gate_closed"));
        } finally {
            h.stop();
        }
    }

    @Test
    public void eventCommandsActuateDigitalAndPwmPins() throws Exception {
        final Harness h = new Harness();
        try {
            h.start();
            waitFor("initial state sync", () -> h.provider.controller().isReady());
            h.board.values.put(0, 1L);

            h.provider.onEvent("gpio.gate_lock.off", new JSONObject(), "n1");
            waitFor("digital event command", () -> h.board.values.get(0) == 0
                    && h.board.last_set_op == DeIoCodec.SET_OP_LEVEL);

            h.provider.onEvent("gpio.drop_servo.set", new JSONObject().put("v", 256), "n2");
            waitFor("pwm event command", () -> h.board.last_set_op == DeIoCodec.SET_OP_WIDTH_US
                    && h.board.last_set_value == 5000);
        } finally {
            h.stop();
        }
    }

    @Test
    public void heartbeatLossDropsTheLink() throws Exception {
        final Harness h = new Harness();
        try {
            h.start();
            waitFor("initial state sync", () -> h.provider.controller().isReady());
            h.board.heartbeats = false;
            h.board.responsive = false;
            waitFor("heartbeat timeout", () -> !h.provider.controller().health().linked);
            assertFalse(h.provider.controller().isReady());
        } finally {
            h.stop();
        }
    }

    @Test
    public void reconnectRunsPortConfigAndWaitsForStateSync() throws Exception {
        final Pair first_pair = new Pair();
        final Pair second_pair = new Pair();
        final FakeBoard first_board = new FakeBoard(first_pair);
        final FakeBoard second_board = new FakeBoard(second_pair);
        second_board.state_delay_ms = 250;
        final FakeConnector connector = new FakeConnector(first_pair, second_pair);
        final DeIoGpioProvider provider = new DeIoGpioProvider(testConfig(), connector, "test");
        try {
            first_board.start();
            second_board.start();
            provider.start();
            waitFor("first state sync", () -> provider.controller().isReady());
            first_pair.host_link.close();
            first_board.stop();

            waitFor("second hello", () -> second_board.hello_count == 1);
            waitFor("second port config", () -> second_board.port_config_count == 1);
            assertFalse("commands stay closed while the state sync is delayed",
                    provider.controller().isReady());
            waitFor("reconnect state sync", () -> provider.controller().isReady());
            assertTrue(provider.controller().health().reconnects >= 1);
        } finally {
            provider.stop();
            first_board.stop();
            second_board.stop();
        }
    }

    @Test
    public void ackRetryUsesSameCommandIdAndDuplicateDropsSecondApply() throws Exception {
        final Harness h = new Harness();
        h.board.drop_first_set_ack = true;
        try {
            h.start();
            waitFor("initial state sync", () -> h.provider.controller().isReady());
            final int applies_before = h.board.set_apply_count;

            final Sink sink = new Sink();
            h.provider.invoke("set-retry", "gpio", "write",
                    new JSONObject().put("pin", "gate_lock").put("value", 1), 5000, sink);
            assertNull(sink.err);
            assertNotNull(sink.ok);
            assertEquals("the board applied the command once", applies_before + 1, h.board.set_apply_count);
            assertEquals("the retry got a duplicate ack", 1, h.board.duplicate_ack_count);
        } finally {
            h.stop();
        }
    }

    @Test
    public void pwmWriteConvertsLegacyWidthAndReadReturnsInputState() throws Exception {
        final Harness h = new Harness();
        try {
            h.start();
            waitFor("initial state sync", () -> h.provider.controller().isReady());

            final Sink servo_sink = new Sink();
            h.provider.invoke("pwm1", "gpio", "write", new JSONObject()
                    .put("pin", "drop_servo").put("value", 50).put("pwm", 512), 5000, servo_sink);
            assertNull(servo_sink.err);
            assertEquals(DeIoCodec.SET_OP_WIDTH_US, h.board.last_set_op);
            assertEquals(10000L, h.board.last_set_value);

            h.board.injectEvent(12, DeIoCodec.EVENT_STATE, 1);
            waitFor("input state", () -> h.provider.state("gpio").getInt("gate_closed") == 1);
            final Sink read_sink = new Sink();
            h.provider.invoke("read1", "gpio", "read",
                    new JSONObject().put("pin", "gate_closed"), 5000, read_sink);
            assertNull(read_sink.err);
            assertNotNull(read_sink.ok);
            assertEquals(1, read_sink.ok.getInt("value"));
        } finally {
            h.stop();
        }
    }

    private static String hex(final String spaced) {
        return spaced.replace(" ", "").toLowerCase();
    }

    private static String hex(final byte[] bytes) {
        final StringBuilder out = new StringBuilder();
        for (byte value : bytes) out.append(String.format("%02x", value & 0xFF));
        return out.toString();
    }
}
