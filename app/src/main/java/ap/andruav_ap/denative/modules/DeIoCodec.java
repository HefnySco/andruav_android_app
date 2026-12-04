package ap.andruav_ap.denative.modules;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/**
 * DE-IO protocol v1 codec: COBS, CRC16-CCITT-FALSE, frames and the GPIO
 * messages of HW/esp32_io/docs/10_protocol_v1.md. Pure Java so the fake
 * SPP stream tests drive the exact wire bytes.
 */
public final class DeIoCodec {

    public static final int CH_CONTROL = 0;
    public static final int CH_GPIO = 1;
    public static final int CH_SENSOR = 2;
    public static final int CH_LOG = 3;

    public static final int MSG_HELLO = 0x01;
    public static final int MSG_HEARTBEAT = 0x02;
    public static final int MSG_NET_CONFIG = 0x03;
    public static final int MSG_PORT_CONFIG = 0x10;
    public static final int MSG_SET = 0x11;
    public static final int MSG_READ = 0x12;
    public static final int MSG_EVENT = 0x13;
    public static final int MSG_SENSOR_CONFIG = 0x20;
    public static final int MSG_SENSOR_DATA = 0x21;
    public static final int MSG_LOG = 0x30;
    public static final int MSG_ACK = 0x7F;

    public static final int ACK_OK = 0;
    public static final int ACK_MALFORMED = 1;
    public static final int ACK_UNKNOWN_TYPE = 2;
    public static final int ACK_UNKNOWN_PORT = 3;
    public static final int ACK_PORT_KIND = 4;
    public static final int ACK_BAD_VALUE = 5;
    public static final int ACK_EXPIRED = 6;
    public static final int ACK_DUPLICATE = 7;
    public static final int ACK_NOT_CONTROLLER = 8;
    public static final int ACK_VERSION = 9;
    public static final int ACK_NO_DRIVER = 10;
    public static final int ACK_SENSOR_FAULT = 11;
    public static final int ACK_CONTROLLER_ACTIVE = 12;

    public static final int PORT_KIND_OUT = 1;
    public static final int PORT_KIND_SERVO = 2;
    public static final int PORT_KIND_LED = 3;
    public static final int PORT_KIND_IN = 4;
    public static final int FREQ_GROUP_NONE = 0xFF;

    public static final int FLAG_ACTIVE_LOW = 0x01;
    public static final int FLAG_EVENTS = 0x02;
    public static final int FLAG_PAYLOAD = 0x04;

    public static final int SAFE_OFF = 0;
    public static final int SAFE_HOLD = 1;
    public static final int SAFE_FIXED = 2;

    public static final int SET_OP_LEVEL = 0;
    public static final int SET_OP_TOGGLE = 1;
    public static final int SET_OP_PULSE = 2;
    public static final int SET_OP_WIDTH_US = 3;
    public static final int SET_OP_DUTY = 4;
    public static final int SET_OP_ARM = 5;
    public static final int SET_OP_FIRE = 6;

    public static final int EVENT_STATE = 0;
    public static final int EVENT_WENT_ON = 1;
    public static final int EVENT_WENT_OFF = 2;
    public static final int EVENT_CHANGED = 3;
    public static final int EVENT_FAULT = 4;

    public static final int SENSOR_STATUS_OK = 0;
    public static final int SENSOR_STATUS_FAULT = 1;
    public static final int SENSOR_STATUS_STALE = 2;

    public static final int SENSOR_MODE_OFF = 0;
    public static final int SENSOR_MODE_RATE = 1;
    public static final int SENSOR_MODE_ON_CHANGE = 2;
    public static final int SENSOR_MODE_THRESHOLD = 3;

    public static final int QTY_TEMPERATURE_C = 1;
    public static final int QTY_PRESSURE_PA = 2;
    public static final int QTY_HUMIDITY_RH = 3;
    public static final int QTY_RANGE_M = 4;
    public static final int QTY_VOLTAGE_V = 5;
    public static final int QTY_CURRENT_A = 6;
    public static final int QTY_RAW = 7;

    public static String qtyName(final int qty) {
        switch (qty) {
            case QTY_TEMPERATURE_C: return "degC";
            case QTY_PRESSURE_PA: return "Pa";
            case QTY_HUMIDITY_RH: return "%RH";
            case QTY_RANGE_M: return "m";
            case QTY_VOLTAGE_V: return "V";
            case QTY_CURRENT_A: return "A";
            case QTY_RAW: return "raw";
            default: return "qty_" + qty;
        }
    }

    public static final int CAP_BOARD_NAME = 0x01;
    public static final int CAP_PORT = 0x02;
    public static final int CAP_FREQ_GROUP = 0x03;
    public static final int CAP_I2C_BUS = 0x04;
    public static final int CAP_SENSOR_DRIVER = 0x05;
    public static final int CAP_LINK = 0x06;

    public static final int MAX_PAYLOAD = 249;
    public static final int MAX_FRAME = 255;
    public static final int MAX_WIRE = 258;
    public static final int READ_ALL_PORTS = 0xFF;
    public static final int PROTO_VER = 1;
    public static final int PORT_CONFIG_RECORD_LEN = 18;
    public static final int SET_RECORD_LEN = 6;
    public static final int EVENT_RECORD_LEN = 10;
    public static final int SENSOR_CONFIG_RECORD_LEN = 16;
    public static final int MAX_SENSOR_CONFIG_RECORDS = 15;
    public static final int MAX_SENSOR_ID = 31;

    private DeIoCodec() {
    }

    public static int crc16Ccitt(final byte[] data) {
        int crc = 0xFFFF;
        for (byte value : data) {
            crc ^= (value & 0xFF) << 8;
            for (int bit = 0; bit < 8; bit++) {
                if ((crc & 0x8000) != 0) {
                    crc = ((crc << 1) ^ 0x1021) & 0xFFFF;
                } else {
                    crc = (crc << 1) & 0xFFFF;
                }
            }
        }
        return crc;
    }

    public static byte[] cobsEncode(final byte[] data) {
        final ByteArrayOutputStream out = new ByteArrayOutputStream(data.length + data.length / 254 + 1);
        int code_pos = 0;
        int code = 1;
        final ByteArrayOutputStream raw = new ByteArrayOutputStream(data.length + data.length / 254 + 1);
        raw.write(0);
        for (byte value : data) {
            if (value == 0) {
                final byte[] encoded_so_far = raw.toByteArray();
                encoded_so_far[code_pos] = (byte) code;
                raw.reset();
                raw.write(encoded_so_far, 0, encoded_so_far.length);
                code_pos = raw.size();
                raw.write(0);
                code = 1;
            } else {
                raw.write(value & 0xFF);
                code++;
                if (code == 0xFF) {
                    final byte[] encoded_so_far = raw.toByteArray();
                    encoded_so_far[code_pos] = (byte) code;
                    raw.reset();
                    raw.write(encoded_so_far, 0, encoded_so_far.length);
                    code_pos = raw.size();
                    raw.write(0);
                    code = 1;
                }
            }
        }
        final byte[] encoded = raw.toByteArray();
        if (encoded.length > 0) encoded[code_pos] = (byte) code;
        out.write(encoded, 0, encoded.length);
        return out.toByteArray();
    }

    public static byte[] cobsDecode(final byte[] data) {
        return cobsDecode(data, MAX_FRAME);
    }

    public static byte[] cobsDecode(final byte[] data, final int cap) {
        final ByteArrayOutputStream out = new ByteArrayOutputStream();
        int index = 0;
        while (index < data.length) {
            final int code = data[index++] & 0xFF;
            if (code == 0) return null;
            for (int i = 1; i < code; i++) {
                if (index >= data.length || data[index] == 0 || out.size() >= cap) return null;
                out.write(data[index++] & 0xFF);
            }
            if (code != 0xFF && index < data.length) {
                if (out.size() >= cap) return null;
                out.write(0);
            }
        }
        return out.toByteArray();
    }

    public static final class Frame {
        public final int channel;
        public final int seq;
        public final int type;
        public final byte[] payload;

        public Frame(final int channel, final int seq, final int type, final byte[] payload) {
            this.channel = channel;
            this.seq = seq;
            this.type = type;
            this.payload = payload;
        }
    }

    public static byte[] frameEncode(final int channel, final int seq, final int type, final byte[] payload) {
        final int payload_len = payload != null ? payload.length : 0;
        if (payload_len > MAX_PAYLOAD) return new byte[0];
        final byte[] raw = new byte[3 + payload_len + 2];
        raw[0] = (byte) channel;
        raw[1] = (byte) seq;
        raw[2] = (byte) type;
        if (payload_len > 0) System.arraycopy(payload, 0, raw, 3, payload_len);
        final int crc = crc16Ccitt(raw_len(raw, raw.length - 2));
        raw[raw.length - 2] = (byte) (crc >> 8);
        raw[raw.length - 1] = (byte) crc;
        final byte[] encoded = cobsEncode(raw);
        final byte[] wire = new byte[encoded.length + 1];
        System.arraycopy(encoded, 0, wire, 0, encoded.length);
        wire[wire.length - 1] = 0;
        return wire;
    }

    private static byte[] raw_len(final byte[] data, final int len) {
        if (len == data.length) return data;
        final byte[] out = new byte[len];
        System.arraycopy(data, 0, out, 0, len);
        return out;
    }

    /** Streaming frame decoder. Bad COBS/CRC segments drop and count. */
    public static final class FrameDecoder {
        private final ByteArrayOutputStream m_buffer = new ByteArrayOutputStream();
        public int bad_frames;
        public int overflow_frames;

        public List<Frame> feed(final byte[] data, final int len) {
            final List<Frame> out = new ArrayList<>();
            for (int i = 0; i < len; i++) {
                final int value = data[i] & 0xFF;
                if (value == 0) {
                    final Frame frame = finishFrame();
                    if (frame != null) out.add(frame);
                } else {
                    if (m_buffer.size() >= MAX_WIRE) {
                        overflow_frames++;
                        m_buffer.reset();
                    }
                    m_buffer.write(value);
                }
            }
            return out;
        }

        public void reset() {
            m_buffer.reset();
            bad_frames = 0;
            overflow_frames = 0;
        }

        private Frame finishFrame() {
            if (m_buffer.size() == 0) return null;
            final byte[] segment = m_buffer.toByteArray();
            m_buffer.reset();
            final byte[] raw = cobsDecode(segment);
            if (raw == null || raw.length < 5) {
                bad_frames++;
                return null;
            }
            final int crc = ((raw[raw.length - 2] & 0xFF) << 8) | (raw[raw.length - 1] & 0xFF);
            if (crc != crc16Ccitt(raw_len(raw, raw.length - 2))) {
                bad_frames++;
                return null;
            }
            final byte[] payload = new byte[raw.length - 5];
            System.arraycopy(raw, 3, payload, 0, payload.length);
            return new Frame(raw[0] & 0xFF, raw[1] & 0xFF, raw[2] & 0xFF, payload);
        }
    }

    public static byte[] encodeHostHello(final String token, final boolean want_ctrl,
                                         final String host_name) {
        byte[] token_bytes = bytes32(token);
        byte[] name_bytes = bytes32(host_name);
        final ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write(0);
        out.write(PROTO_VER);
        out.write(token_bytes.length);
        out.write(token_bytes, 0, token_bytes.length);
        out.write(want_ctrl ? 1 : 0);
        out.write(name_bytes.length);
        out.write(name_bytes, 0, name_bytes.length);
        return out.toByteArray();
    }

    private static byte[] bytes32(final String text) {
        if (text == null) return new byte[0];
        final byte[] raw = text.getBytes(StandardCharsets.UTF_8);
        final int len = Math.min(raw.length, 32);
        final byte[] out = new byte[len];
        System.arraycopy(raw, 0, out, 0, len);
        return out;
    }

    public static final class PortDesc {
        public final int port_id;
        public final int kind;
        public final int freq_group;
        public final String name;

        public PortDesc(final int port_id, final int kind, final int freq_group, final String name) {
            this.port_id = port_id;
            this.kind = kind;
            this.freq_group = freq_group;
            this.name = name;
        }
    }

    public static final class FreqGroupDesc {
        public final int group_id;
        public final int min_hz;
        public final int max_hz;

        public FreqGroupDesc(final int group_id, final int min_hz, final int max_hz) {
            this.group_id = group_id;
            this.min_hz = min_hz;
            this.max_hz = max_hz;
        }
    }

    public static final class I2cBusDesc {
        public final int bus_id;
        public final int max_khz;
        public final String name;

        public I2cBusDesc(final int bus_id, final int max_khz, final String name) {
            this.bus_id = bus_id;
            this.max_khz = max_khz;
            this.name = name;
        }
    }

    public static final class SensorDriverDesc {
        public final int driver_id;
        public final String name;

        public SensorDriverDesc(final int driver_id, final String name) {
            this.driver_id = driver_id;
            this.name = name;
        }
    }

    public static final class BoardHello {
        public int proto_ver;
        public int proto_min;
        public long fw_ver;
        public int reset_reason;
        public long uptime_ms;
        public String board_name = "";
        public final List<PortDesc> ports = new ArrayList<>();
        public final List<FreqGroupDesc> freq_groups = new ArrayList<>();
        public final List<I2cBusDesc> i2c_buses = new ArrayList<>();
        public final List<SensorDriverDesc> sensor_drivers = new ArrayList<>();
        public int link_id = -1;
        public int link_kind = 0;

        public PortDesc portByName(final String name) {
            for (PortDesc port : ports) {
                if (port.name.equals(name)) return port;
            }
            return null;
        }

        public PortDesc portById(final int port_id) {
            for (PortDesc port : ports) {
                if (port.port_id == port_id) return port;
            }
            return null;
        }

        public SensorDriverDesc driverByName(final String name) {
            for (SensorDriverDesc driver : sensor_drivers) {
                if (driver.name.equalsIgnoreCase(name)) return driver;
            }
            return null;
        }

        public SensorDriverDesc driverById(final int driver_id) {
            for (SensorDriverDesc driver : sensor_drivers) {
                if (driver.driver_id == driver_id) return driver;
            }
            return null;
        }

        public I2cBusDesc busByName(final String name) {
            for (I2cBusDesc bus : i2c_buses) {
                if (bus.name.equalsIgnoreCase(name)) return bus;
            }
            return null;
        }

        public I2cBusDesc busById(final int bus_id) {
            for (I2cBusDesc bus : i2c_buses) {
                if (bus.bus_id == bus_id) return bus;
            }
            return null;
        }
    }

    public static BoardHello decodeBoardHello(final byte[] payload) {
        if (payload == null || payload.length < 12 || (payload[0] & 0xFF) != 1) return null;
        final BoardHello out = new BoardHello();
        out.proto_ver = payload[1] & 0xFF;
        out.proto_min = payload[2] & 0xFF;
        out.fw_ver = u32(payload, 3);
        out.reset_reason = payload[7] & 0xFF;
        out.uptime_ms = u32(payload, 8);
        int pos = 12;
        while (pos + 2 <= payload.length) {
            final int tag = payload[pos] & 0xFF;
            final int len = payload[pos + 1] & 0xFF;
            pos += 2;
            if (pos + len > payload.length) return null;
            if (tag == CAP_BOARD_NAME) {
                out.board_name = new String(payload, pos, len, StandardCharsets.UTF_8);
            } else if (tag == CAP_PORT && len >= 3) {
                out.ports.add(new PortDesc(payload[pos] & 0xFF, payload[pos + 1] & 0xFF,
                        payload[pos + 2] & 0xFF,
                        new String(payload, pos + 3, len - 3, StandardCharsets.UTF_8)));
            } else if (tag == CAP_FREQ_GROUP && len >= 5) {
                out.freq_groups.add(new FreqGroupDesc(payload[pos] & 0xFF,
                        u16(payload, pos + 1), u16(payload, pos + 3)));
            } else if (tag == CAP_I2C_BUS && len >= 3) {
                out.i2c_buses.add(new I2cBusDesc(payload[pos] & 0xFF, u16(payload, pos + 1),
                        new String(payload, pos + 3, len - 3, StandardCharsets.UTF_8)));
            } else if (tag == CAP_SENSOR_DRIVER && len >= 1) {
                out.sensor_drivers.add(new SensorDriverDesc(payload[pos] & 0xFF,
                        new String(payload, pos + 1, len - 1, StandardCharsets.UTF_8)));
            } else if (tag == CAP_LINK && len >= 2) {
                out.link_id = payload[pos] & 0xFF;
                out.link_kind = payload[pos + 1] & 0xFF;
            }
            pos += len;
        }
        return out;
    }

    public static byte[] encodeHeartbeat(final long t_ms) {
        final byte[] out = new byte[4];
        putU32(out, 0, t_ms);
        return out;
    }

    public static final class PortConfigRec {
        public final int port_id;
        public final int kind;
        public int flags;
        public long freq_hz;
        public int debounce_ms = 50;
        public int pulse_ms = 500;
        public int grace_ms;
        public int safe_mode = SAFE_OFF;
        public long safe_value;

        public PortConfigRec(final int port_id, final int kind) {
            this.port_id = port_id;
            this.kind = kind;
        }
    }

    public static byte[] encodePortConfig(final int cmd_id, final int expiry_ms,
                                          final List<PortConfigRec> records) {
        final ByteArrayOutputStream out = new ByteArrayOutputStream();
        putU16Stream(out, cmd_id);
        putU16Stream(out, expiry_ms);
        out.write(records.size());
        for (PortConfigRec rec : records) {
            out.write(rec.port_id);
            out.write(rec.kind);
            out.write(rec.flags);
            putU32Stream(out, rec.freq_hz);
            putU16Stream(out, rec.debounce_ms);
            putU16Stream(out, rec.pulse_ms);
            putU16Stream(out, rec.grace_ms);
            out.write(rec.safe_mode);
            putU32Stream(out, rec.safe_value);
        }
        return out.toByteArray();
    }

    public static final class SetRec {
        public final int port_id;
        public final int op;
        public final long value;

        public SetRec(final int port_id, final int op, final long value) {
            this.port_id = port_id;
            this.op = op;
            this.value = value;
        }
    }

    public static byte[] encodeSet(final int cmd_id, final int expiry_ms,
                                   final List<SetRec> records) {
        final ByteArrayOutputStream out = new ByteArrayOutputStream();
        putU16Stream(out, cmd_id);
        putU16Stream(out, expiry_ms);
        out.write(records.size());
        for (SetRec rec : records) {
            out.write(rec.port_id);
            out.write(rec.op);
            putU32Stream(out, rec.value);
        }
        return out.toByteArray();
    }

    public static byte[] encodeRead(final int cmd_id, final int port_id) {
        final ByteArrayOutputStream out = new ByteArrayOutputStream();
        putU16Stream(out, cmd_id);
        out.write(port_id);
        return out.toByteArray();
    }

    public static final class EventRec {
        public final int port_id;
        public final int kind;
        public final long value;
        public final long t_ms;

        public EventRec(final int port_id, final int kind, final long value, final long t_ms) {
            this.port_id = port_id;
            this.kind = kind;
            this.value = value;
            this.t_ms = t_ms;
        }
    }

    public static byte[] encodeEvent(final List<EventRec> records) {
        final ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write(records.size());
        for (EventRec rec : records) {
            out.write(rec.port_id);
            out.write(rec.kind);
            putU32Stream(out, rec.value);
            putU32Stream(out, rec.t_ms);
        }
        return out.toByteArray();
    }

    public static List<EventRec> decodeEvent(final byte[] payload) {
        if (payload == null || payload.length < 1) return null;
        final int count = payload[0] & 0xFF;
        if (payload.length != 1 + count * EVENT_RECORD_LEN) return null;
        final List<EventRec> out = new ArrayList<>(count);
        for (int i = 0; i < count; i++) {
            final int pos = 1 + i * EVENT_RECORD_LEN;
            out.add(new EventRec(payload[pos] & 0xFF, payload[pos + 1] & 0xFF,
                    u32(payload, pos + 2), u32(payload, pos + 6)));
        }
        return out;
    }

    public static final class SensorConfigRec {
        public final int sensor_id;
        public final int driver_id;
        public final int bus_id;
        public final int addr;
        public final int qty;
        public int period_ms = 1000;
        public int mode = SENSOR_MODE_RATE;
        public long threshold;
        public long hyst;

        public SensorConfigRec(final int sensor_id, final int driver_id, final int bus_id,
                               final int addr, final int qty) {
            this.sensor_id = sensor_id;
            this.driver_id = driver_id;
            this.bus_id = bus_id;
            this.addr = addr;
            this.qty = qty;
        }
    }

    public static byte[] encodeSensorConfig(final int cmd_id, final int expiry_ms,
                                            final List<SensorConfigRec> records) {
        final ByteArrayOutputStream out = new ByteArrayOutputStream();
        putU16Stream(out, cmd_id);
        putU16Stream(out, expiry_ms);
        out.write(records.size());
        for (SensorConfigRec rec : records) {
            out.write(rec.sensor_id);
            out.write(rec.driver_id);
            out.write(rec.bus_id);
            out.write(rec.addr);
            out.write(rec.qty);
            putU16Stream(out, rec.period_ms);
            out.write(rec.mode);
            putU32Stream(out, rec.threshold);
            putU32Stream(out, rec.hyst);
        }
        return out.toByteArray();
    }

    public static final class SensorValue {
        public final int qty;
        public final int scale;
        public final long value;

        public SensorValue(final int qty, final int scale, final long value) {
            this.qty = qty;
            this.scale = scale;
            this.value = value;
        }

        /** SI-decoded reading: value x 10^scale in the qty's unit. */
        public double decoded() {
            return value * Math.pow(10.0, scale);
        }
    }

    public static final class SensorDataRec {
        public final int sensor_id;
        public final int status;
        public final long t_ms;
        public final List<SensorValue> values;

        public SensorDataRec(final int sensor_id, final int status, final long t_ms,
                             final List<SensorValue> values) {
            this.sensor_id = sensor_id;
            this.status = status;
            this.t_ms = t_ms;
            this.values = values;
        }
    }

    public static byte[] encodeSensorData(final List<SensorDataRec> records) {
        final ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write(records.size());
        for (SensorDataRec rec : records) {
            out.write(rec.sensor_id);
            out.write(rec.status);
            putU32Stream(out, rec.t_ms);
            out.write(rec.values.size());
            for (SensorValue value : rec.values) {
                out.write(value.qty);
                out.write(value.scale & 0xFF);
                putU32Stream(out, value.value);
            }
        }
        return out.toByteArray();
    }

    public static List<SensorDataRec> decodeSensorData(final byte[] payload) {
        if (payload == null || payload.length < 1) return null;
        final int count = payload[0] & 0xFF;
        int pos = 1;
        final List<SensorDataRec> out = new ArrayList<>(count);
        for (int i = 0; i < count; i++) {
            if (pos + 7 > payload.length) return null;
            final int sensor_id = payload[pos] & 0xFF;
            final int status = payload[pos + 1] & 0xFF;
            final long t_ms = u32(payload, pos + 2);
            final int n = payload[pos + 6] & 0xFF;
            pos += 7;
            if (pos + n * 6 > payload.length) return null;
            final List<SensorValue> values = new ArrayList<>(n);
            for (int v = 0; v < n; v++) {
                values.add(new SensorValue(payload[pos] & 0xFF, payload[pos + 1],
                        s32(payload, pos + 2)));
                pos += 6;
            }
            out.add(new SensorDataRec(sensor_id, status, t_ms, values));
        }
        if (pos != payload.length) return null;
        return out;
    }

    public static final class Ack {
        public final int ref_type;
        public final int ref_cmd_id;
        public final int code;

        public Ack(final int ref_type, final int ref_cmd_id, final int code) {
            this.ref_type = ref_type;
            this.ref_cmd_id = ref_cmd_id;
            this.code = code;
        }
    }

    public static byte[] encodeAck(final int ref_type, final int ref_cmd_id, final int code) {
        final ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write(ref_type);
        putU16Stream(out, ref_cmd_id);
        out.write(code);
        return out.toByteArray();
    }

    public static Ack decodeAck(final byte[] payload) {
        if (payload == null || payload.length != 4) return null;
        return new Ack(payload[0] & 0xFF, u16(payload, 1), payload[3] & 0xFF);
    }

    public static String ackName(final int code) {
        switch (code) {
            case ACK_OK: return "ok";
            case ACK_MALFORMED: return "malformed";
            case ACK_UNKNOWN_TYPE: return "unknown_type";
            case ACK_UNKNOWN_PORT: return "unknown_port";
            case ACK_PORT_KIND: return "port_kind";
            case ACK_BAD_VALUE: return "bad_value";
            case ACK_EXPIRED: return "expired";
            case ACK_DUPLICATE: return "duplicate";
            case ACK_NOT_CONTROLLER: return "not_controller";
            case ACK_VERSION: return "version";
            case ACK_NO_DRIVER: return "no_driver";
            case ACK_SENSOR_FAULT: return "sensor_fault";
            case ACK_CONTROLLER_ACTIVE: return "controller_active";
            default: return "error_" + code;
        }
    }

    public static int u16(final byte[] data, final int pos) {
        return ((data[pos] & 0xFF) << 8) | (data[pos + 1] & 0xFF);
    }

    public static long u32(final byte[] data, final int pos) {
        return ((long) (data[pos] & 0xFF) << 24)
                | ((long) (data[pos + 1] & 0xFF) << 16)
                | ((long) (data[pos + 2] & 0xFF) << 8)
                | (long) (data[pos + 3] & 0xFF);
    }

    public static long s32(final byte[] data, final int pos) {
        return (data[pos] << 24)
                | ((data[pos + 1] & 0xFF) << 16)
                | ((data[pos + 2] & 0xFF) << 8)
                | (data[pos + 3] & 0xFF);
    }

    private static void putU16(final byte[] out, final int pos, final int value) {
        out[pos] = (byte) (value >> 8);
        out[pos + 1] = (byte) value;
    }

    private static void putU32(final byte[] out, final int pos, final long value) {
        out[pos] = (byte) (value >> 24);
        out[pos + 1] = (byte) (value >> 16);
        out[pos + 2] = (byte) (value >> 8);
        out[pos + 3] = (byte) value;
    }

    private static void putU16Stream(final ByteArrayOutputStream out, final int value) {
        out.write((value >> 8) & 0xFF);
        out.write(value & 0xFF);
    }

    private static void putU32Stream(final ByteArrayOutputStream out, final long value) {
        out.write((int) ((value >> 24) & 0xFF));
        out.write((int) ((value >> 16) & 0xFF));
        out.write((int) ((value >> 8) & 0xFF));
        out.write((int) (value & 0xFF));
    }
}
