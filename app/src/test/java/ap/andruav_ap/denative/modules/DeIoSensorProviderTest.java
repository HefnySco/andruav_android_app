package ap.andruav_ap.denative.modules;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import org.json.JSONObject;
import org.junit.Test;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;

import de.databus.CapSchema;
import de.databus.caps.CapabilityHost;

/** AN-0193: the DE-IO "sensor" namespace over a fake in-memory SPP stream. */
public class DeIoSensorProviderTest {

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

        FakeConnector(final Pair... pairs) {
            m_pairs = new ArrayList<>();
            for (Pair pair : pairs) m_pairs.add(pair);
        }

        @Override
        public synchronized DeIoLink open() throws IOException {
            if (m_index < m_pairs.size()) return m_pairs.get(m_index++).host_link;
            throw new IOException("no fake board");
        }
    }

    // ---------------------------------------------------------------
    // fake protocol-v1 board with one I2C bus and one sensor driver
    // ---------------------------------------------------------------

    private static final class FakeBoard implements Runnable {
        final Pair pair;
        final int[] tx_seq = new int[4];
        final List<byte[]> sensor_config_payloads = new ArrayList<>();
        volatile boolean running = true;
        int hello_count;
        int port_config_count;
        int sensor_config_count;
        // matches the uptime the hello advertises so board→host time
        // conversion lands near wall-clock time
        long board_now_ms = 123000;
        private Thread thread;
        private Thread heartbeat_thread;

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
                    try {
                        board_now_ms += 50;
                        sendFrame(DeIoCodec.CH_CONTROL, DeIoCodec.MSG_HEARTBEAT,
                                DeIoCodec.encodeHeartbeat(board_now_ms));
                    } catch (IOException ignored) {
                        return;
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
                        handle(frame);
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
                sendFrame(DeIoCodec.CH_GPIO, DeIoCodec.MSG_ACK,
                        DeIoCodec.encodeAck(DeIoCodec.MSG_PORT_CONFIG, cmd_id, DeIoCodec.ACK_OK));
                return;
            }
            if (frame.type == DeIoCodec.MSG_SENSOR_CONFIG && frame.channel == DeIoCodec.CH_SENSOR) {
                sensor_config_count++;
                synchronized (sensor_config_payloads) {
                    sensor_config_payloads.add(frame.payload);
                }
                final int cmd_id = DeIoCodec.u16(frame.payload, 0);
                sendFrame(DeIoCodec.CH_SENSOR, DeIoCodec.MSG_ACK,
                        DeIoCodec.encodeAck(DeIoCodec.MSG_SENSOR_CONFIG, cmd_id, DeIoCodec.ACK_OK));
            }
        }

        void sendData(final int sensor_id, final int status, final long t_ms,
                      final List<DeIoCodec.SensorValue> values) throws IOException {
            final List<DeIoCodec.SensorDataRec> records = new ArrayList<>(1);
            records.add(new DeIoCodec.SensorDataRec(sensor_id, status, t_ms, values));
            sendFrame(DeIoCodec.CH_SENSOR, DeIoCodec.MSG_SENSOR_DATA,
                    DeIoCodec.encodeSensorData(records));
        }

        private synchronized void sendFrame(final int channel, final int type,
                                            final byte[] payload) throws IOException {
            final byte[] wire = DeIoCodec.frameEncode(channel, tx_seq[channel] & 0xFF, type, payload);
            tx_seq[channel] = (tx_seq[channel] + 1) & 0xFF;
            pair.board_output.write(wire);
            pair.board_output.flush();
        }
    }

    private static byte[] boardHelloPayload() {
        final ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write(1); // dir board
        out.write(1); // proto major
        out.write(1); // proto min
        put32(out, 0x00010002);
        out.write(0); // power-on reset
        put32(out, 123000);
        tlv(out, DeIoCodec.CAP_BOARD_NAME, "de-io".getBytes());
        tlv(out, DeIoCodec.CAP_I2C_BUS, new byte[]{0, 0x01, (byte) 0x90, 'i', '2', 'c', '1'});
        tlv(out, DeIoCodec.CAP_SENSOR_DRIVER, new byte[]{1, 'B', 'M', 'E', '2', '8', '0'});
        tlv(out, DeIoCodec.CAP_SENSOR_DRIVER, new byte[]{5, 'I', 'N', 'A', '2', '1', '9'});
        tlv(out, DeIoCodec.CAP_LINK, new byte[]{1, 2});
        return out.toByteArray();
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
        }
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
                + "\"pins\":[],"
                + "\"sensors\":["
                + "{\"name\":\"Roof_Temp\",\"driver\":\"BME280\",\"bus\":\"i2c1\","
                + "\"addr\":118,\"qty\":1,\"period_ms\":1000,\"threshold\":30,\"hyst\":0.5},"
                + "{\"name\":\"bus_volt\",\"driver_id\":5,\"bus\":\"i2c1\",\"addr\":64,"
                + "\"qty\":5,\"period_ms\":500}"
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

    private static int countEvents(final FakeHost host, final String name) {
        int count = 0;
        for (String event : host.names) {
            if (event.equals(name)) count++;
        }
        return count;
    }

    // ---------------------------------------------------------------
    // tests
    // ---------------------------------------------------------------

    @Test
    public void codecMatchesSpecVectors() {
        final DeIoCodec.SensorConfigRec rec = new DeIoCodec.SensorConfigRec(0, 1, 0, 0x76, 1);
        rec.period_ms = 1000;
        rec.mode = DeIoCodec.SENSOR_MODE_RATE;
        final List<DeIoCodec.SensorConfigRec> records = new ArrayList<>(1);
        records.add(rec);
        assertEquals(hex("02 02 02 20 05 0e 07 d0 01 02 01 06 76 01 03 e8 01 "
                        + "01 01 01 01 01 01 01 03 1a ef 00"),
                hex(DeIoCodec.frameEncode(2, 0, DeIoCodec.MSG_SENSOR_CONFIG,
                        DeIoCodec.encodeSensorConfig(14, 2000, records))));

        final List<DeIoCodec.SensorDataRec> data = DeIoCodec.decodeSensorData(
                bytes("01 00 00 00 01 d4 c0 02 01 fe 00 00 08 69 02 00 00 01 8b cd"));
        assertNotNull(data);
        assertEquals(1, data.size());
        final DeIoCodec.SensorDataRec sample = data.get(0);
        assertEquals(0, sample.sensor_id);
        assertEquals(DeIoCodec.SENSOR_STATUS_OK, sample.status);
        assertEquals(120000L, sample.t_ms);
        assertEquals(2, sample.values.size());
        assertEquals(DeIoCodec.QTY_TEMPERATURE_C, sample.values.get(0).qty);
        assertEquals(-2, sample.values.get(0).scale);
        assertEquals(2153L, sample.values.get(0).value);
        assertEquals(21.53, sample.values.get(0).decoded(), 0.0001);
        assertEquals(DeIoCodec.QTY_PRESSURE_PA, sample.values.get(1).qty);
        assertEquals(101325.0, sample.values.get(1).decoded(), 0.0001);
    }

    @Test
    public void configParsesSensors() {
        final DeIoGpioConfig config = testConfig();
        assertEquals(2, config.sensors.size());
        final DeIoGpioConfig.Sensor temp = config.sensors.get(0);
        assertEquals("roof_temp", temp.name);
        assertEquals("BME280", temp.driver);
        assertEquals(118, temp.addr);
        assertEquals(1, temp.qty);
        assertTrue(temp.has_threshold);
        assertEquals(30.0, temp.threshold, 0.0001);
        assertEquals(0.5, temp.hyst, 0.0001);
        final DeIoGpioConfig.Sensor volt = config.sensors.get(1);
        assertEquals("bus_volt", volt.name);
        assertEquals(5, volt.driver_id);
        assertEquals(5, volt.qty);
        assertTrue(!volt.has_threshold);

        final DeIoGpioConfig bad = DeIoGpioConfig.parse("{\"enabled\":true,"
                + "\"bt_mac\":\"00:11:22:33:44:55\",\"sensors\":["
                + "{\"name\":\"no_driver\",\"addr\":118},"
                + "{\"name\":\"no_addr\",\"driver\":\"BME280\"},"
                + "{\"name\":\"bad_qty\",\"driver\":\"BME280\",\"addr\":118,\"qty\":9}"
                + "]}");
        assertEquals(0, bad.sensors.size());
        assertTrue(bad.warnings.size() >= 3);
    }

    @Test
    public void helloListsBusesAndDriversAndConfiguresSensors() throws Exception {
        final Harness h = new Harness();
        try {
            h.start();
            waitFor("initial state sync", () -> h.provider.controller().isReady());
            waitFor("sensor_config", () -> h.board.sensor_config_count == 1);

            final DeIoCodec.BoardHello board = h.provider.controller().board();
            assertNotNull(board);
            assertEquals(1, board.i2c_buses.size());
            assertEquals("i2c1", board.i2c_buses.get(0).name);
            assertEquals(2, board.sensor_drivers.size());
            assertEquals("BME280", board.sensor_drivers.get(0).name);
            assertEquals("INA219", board.sensor_drivers.get(1).name);

            final byte[] payload;
            synchronized (h.board.sensor_config_payloads) {
                payload = h.board.sensor_config_payloads.get(0);
            }
            // cmd_id u16, expiry u16, count u8, then 16-byte records
            assertEquals(2, payload[4] & 0xFF);
            assertEquals(5 + 2 * DeIoCodec.SENSOR_CONFIG_RECORD_LEN, payload.length);
            // sensor 0: driver 1 (BME280), bus 0 (i2c1), addr 0x76, qty 1, 1000 ms, mode 1
            assertEquals(0, payload[5] & 0xFF);
            assertEquals(1, payload[6] & 0xFF);
            assertEquals(0, payload[7] & 0xFF);
            assertEquals(0x76, payload[8] & 0xFF);
            assertEquals(1, payload[9] & 0xFF);
            assertEquals(1000, DeIoCodec.u16(payload, 10));
            assertEquals(DeIoCodec.SENSOR_MODE_RATE, payload[12] & 0xFF);
            // sensor 1: driver 5 (INA219), qty 5, 500 ms
            final int pos = 5 + DeIoCodec.SENSOR_CONFIG_RECORD_LEN;
            assertEquals(1, payload[pos] & 0xFF);
            assertEquals(5, payload[pos + 1] & 0xFF);
            assertEquals(64, payload[pos + 3] & 0xFF);
            assertEquals(5, payload[pos + 4] & 0xFF);
            assertEquals(500, DeIoCodec.u16(payload, pos + 5));
        } finally {
            h.stop();
        }
    }

    @Test
    public void valueFactDecodesSIAndConvertsBoardTime() throws Exception {
        final Harness h = new Harness();
        try {
            h.start();
            waitFor("initial state sync", () -> h.provider.controller().isReady());
            waitFor("sensor_config", () -> h.board.sensor_config_count == 1);

            final long before = System.currentTimeMillis();
            final List<DeIoCodec.SensorValue> values = new ArrayList<>();
            values.add(new DeIoCodec.SensorValue(DeIoCodec.QTY_TEMPERATURE_C, -2, 2153));
            values.add(new DeIoCodec.SensorValue(DeIoCodec.QTY_PRESSURE_PA, 0, 101325));
            h.board.sendData(0, DeIoCodec.SENSOR_STATUS_OK, h.board.board_now_ms, values);

            waitFor("value fact", () -> h.host.names.contains("sensor.roof_temp.value"));
            final int index = h.host.names.indexOf("sensor.roof_temp.value");
            final JSONObject payload = h.host.payloads.get(index);
            assertEquals(21.53, payload.getDouble("v"), 0.0001);
            assertEquals(DeIoCodec.QTY_TEMPERATURE_C, payload.getInt("q"));
            final long t = payload.getLong("t");
            assertTrue("board t_ms becomes host epoch ms",
                    t >= before - 1000 && t <= System.currentTimeMillis() + 1000);
            assertEquals(21.53, h.provider.state("sensor").getDouble("roof_temp"), 0.0001);
            assertEquals(0, h.provider.state("sensor").getInt("roof_temp_st"));

            // below is the initial crossing report: 21.53 < 30
            waitFor("initial below", () -> h.host.names.contains("sensor.roof_temp.below"));
        } finally {
            h.stop();
        }
    }

    @Test
    public void thresholdHysteresisDoesNotStormNearTheLevel() throws Exception {
        final Harness h = new Harness();
        try {
            h.start();
            waitFor("initial state sync", () -> h.provider.controller().isReady());
            waitFor("sensor_config", () -> h.board.sensor_config_count == 1);

            final double[] sequence = {29.9, 30.2, 30.6, 30.4, 30.1, 30.7, 29.6, 29.4, 29.7};
            for (double v : sequence) {
                final List<DeIoCodec.SensorValue> values = new ArrayList<>();
                values.add(new DeIoCodec.SensorValue(DeIoCodec.QTY_TEMPERATURE_C, -2,
                        Math.round(v * 100)));
                h.board.sendData(0, DeIoCodec.SENSOR_STATUS_OK, h.board.board_now_ms, values);
            }
            waitFor("all value facts",
                    () -> countEvents(h.host, "sensor.roof_temp.value") == 9);
            Thread.sleep(50);

            // threshold 30, hyst 0.5: below on first 29.9, above at 30.6
            // (>= 30.5), inside-band 30.4/30.1 stay silent, below at 29.4
            // (< 29.5); 29.6/29.7 stay inside the band
            assertEquals(2, countEvents(h.host, "sensor.roof_temp.below"));
            assertEquals(1, countEvents(h.host, "sensor.roof_temp.above"));

            final int above_index = h.host.names.indexOf("sensor.roof_temp.above");
            final JSONObject above = h.host.payloads.get(above_index);
            assertEquals(30.6, above.getDouble("v"), 0.0001);
            assertEquals(30.0, above.getDouble("th"), 0.0001);
        } finally {
            h.stop();
        }
    }

    @Test
    public void faultFiresOncePerEpisodeAndRecoveryClearsIt() throws Exception {
        final Harness h = new Harness();
        try {
            h.start();
            waitFor("initial state sync", () -> h.provider.controller().isReady());
            waitFor("sensor_config", () -> h.board.sensor_config_count == 1);

            h.board.sendData(0, DeIoCodec.SENSOR_STATUS_FAULT, h.board.board_now_ms,
                    new ArrayList<>());
            waitFor("fault", () -> h.host.names.contains("sensor.roof_temp.fault"));
            assertEquals(1, h.provider.state("sensor").getInt("roof_temp_st"));

            // a duplicate fault record (e.g. a second link episode) does not re-fire
            h.board.sendData(0, DeIoCodec.SENSOR_STATUS_FAULT, h.board.board_now_ms,
                    new ArrayList<>());
            Thread.sleep(100);
            assertEquals(1, countEvents(h.host, "sensor.roof_temp.fault"));

            // recovery, then a new fault episode fires again
            final List<DeIoCodec.SensorValue> values = new ArrayList<>();
            values.add(new DeIoCodec.SensorValue(DeIoCodec.QTY_TEMPERATURE_C, -2, 2153));
            h.board.sendData(0, DeIoCodec.SENSOR_STATUS_OK, h.board.board_now_ms, values);
            waitFor("recovery value", () -> h.host.names.contains("sensor.roof_temp.value"));
            h.board.sendData(0, DeIoCodec.SENSOR_STATUS_FAULT, h.board.board_now_ms,
                    new ArrayList<>());
            waitFor("second fault episode",
                    () -> countEvents(h.host, "sensor.roof_temp.fault") == 2);
        } finally {
            h.stop();
        }
    }

    @Test
    public void advertListsSensorNamespaceWithFactsAndEvents() throws Exception {
        final Harness h = new Harness();
        assertEquals(2, h.provider.adverts().size());
        final JSONObject advert = (JSONObject) h.provider.adverts().get(1);
        assertEquals("", CapSchema.cap_validate_advert(advert));
        assertEquals("sensor", advert.optString("ns"));

        final JSONObject state = advert.getJSONObject("state");
        assertTrue(state.has("linked"));
        assertTrue(state.has("roof_temp"));
        assertTrue(state.has("roof_temp_st"));
        assertTrue(state.has("bus_volt"));

        final JSONObject patterns = advert.getJSONObject("event_patterns");
        for (String verb : new String[]{"value", "above", "below", "fault"}) {
            assertTrue("missing *." + verb, patterns.has("*." + verb));
            assertEquals("fact", patterns.getJSONObject("*." + verb).optString("kind"));
        }
    }

    private static byte[] bytes(final String spaced) {
        final String hex = spaced.replace(" ", "");
        final byte[] out = new byte[hex.length() / 2];
        for (int i = 0; i < out.length; i++) {
            out[i] = (byte) Integer.parseInt(hex.substring(i * 2, i * 2 + 2), 16);
        }
        return out;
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
