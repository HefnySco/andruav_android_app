package ap.andruav_ap.denative.modules;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import de.databus.CapSchema;
import de.databus.caps.CapabilityHost;
import de.databus.caps.DeCapabilityProvider;

/**
 * de.cap/1 provider that owns the "gpio" namespace for a DE-IO board.
 * The mission surface mirrors de_rpi_gpio: gpio.write/read, one action per
 * output pin, gpio.<pin>.on|off|toggle|pulse|set commands and
 * gpio.<pin>.went_on|went_off|changed facts. Logical board ports (out1,
 * servo1, led1, in1) become the configured mission pin names.
 *
 * The same board link also owns the "sensor" namespace (AN-0193):
 * sensor.<name>.value facts stream the decoded SI readings, while
 * sensor.<name>.above|below (threshold + hysteresis from the config)
 * and sensor.<name>.fault events are evaluated on the host.
 */
public final class DeIoGpioProvider implements DeCapabilityProvider {

    public static final String NS = "gpio";
    public static final String SENSOR_NS = "sensor";
    public static final int SENSOR_STATUS_NONE = -1;
    private static final int MAX_PWM = 1024;
    private static final long HEALTH_PUBLISH_MS = 1000;
    private static final int READ_STATE_WAIT_EXTRA_MS = 250;

    private final DeIoGpioConfig m_config;
    private final DeIoController m_controller;
    private final String m_version;
    private final Object m_state_lock = new Object();
    private final Map<String, Integer> m_values = new HashMap<>();
    private final Map<String, Integer> m_freqs = new HashMap<>();
    private final Map<Integer, String> m_names_by_port_id = new HashMap<>();
    private final Map<String, Long> m_pin_state_seq = new HashMap<>();
    private final Map<String, String> m_event_sources = new HashMap<>();
    private final Set<String> m_ignored_once = new HashSet<>();
    private final Map<String, Double> m_sensor_values = new HashMap<>();
    private final Map<String, Integer> m_sensor_status = new HashMap<>();
    private final Map<String, Boolean> m_sensor_above = new HashMap<>();
    private final Map<String, Long> m_last_publish_ms = new HashMap<>();
    private final Set<String> m_full_published = new HashSet<>();

    private volatile CapabilityHost m_host;
    private ExecutorService m_executor;

    private static final class ResolvedPin {
        final DeIoGpioConfig.Pin pin;
        final DeIoCodec.PortDesc port;

        ResolvedPin(final DeIoGpioConfig.Pin pin, final DeIoCodec.PortDesc port) {
            this.pin = pin;
            this.port = port;
        }
    }

    public DeIoGpioProvider(final DeIoGpioConfig config,
                            final DeIoController.Connector connector,
                            final String version) {
        m_config = config;
        m_version = version;
        m_controller = new DeIoController(config, connector, new DeIoController.Listener() {
            @Override
            public void onHello(final DeIoCodec.BoardHello hello) {
                handleHello(hello);
            }

            @Override
            public void onEvent(final DeIoCodec.EventRec event) {
                handleBoardEvent(event);
            }

            @Override
            public void onSensorData(final DeIoCodec.SensorDataRec record) {
                handleSensorData(record);
            }

            @Override
            public void onLinkState(final boolean linked, final boolean state_synced) {
                requestPublishAll(true);
            }

            @Override
            public void onHealthChanged() {
                requestPublishAll(false);
            }

            @Override
            public void onError(final String error) {
                requestPublishAll(false);
            }
        });
        for (DeIoGpioConfig.Pin pin : config.pins) {
            m_values.put(pin.name, 0);
            m_freqs.put(pin.name, pin.value);
            m_pin_state_seq.put(pin.name, 0L);
        }
    }

    /** Test/cleanup handle. The provider owns the controller lifecycle. */
    public DeIoController controller() {
        return m_controller;
    }

    public void attach(final CapabilityHost host) {
        m_host = host;
    }

    public synchronized void start() {
        if (m_executor == null) {
            m_executor = Executors.newSingleThreadExecutor();
        }
        m_controller.start();
    }

    public synchronized void stop() {
        m_controller.stop();
        if (m_executor != null) {
            m_executor.shutdownNow();
            m_executor = null;
        }
        m_host = null;
    }

    @Override
    public List<Object> adverts() {
        final List<Object> adverts = new ArrayList<>(2);
        adverts.add(buildAdvert());
        if (!m_config.sensors.isEmpty()) adverts.add(buildSensorAdvert());
        return adverts;
    }

    @Override
    public void invoke(final String id, final String ns, final String act,
                       final JSONObject params, final long deadlineMs,
                       final ResultSink sink) {
        if (SENSOR_NS.equals(ns)) {
            sink.err("unknown action " + ns + "." + act);
            return;
        }
        if (!NS.equals(ns)) {
            sink.err("unknown namespace " + ns);
            return;
        }
        try {
            if ("write".equals(act)) {
                invokeWrite(params, sink);
                return;
            }
            if ("read".equals(act)) {
                invokeRead(params, sink);
                return;
            }
            final DeIoGpioConfig.Pin pin = m_config.pinByName(act);
            if (pin != null && pin.output()) {
                invokePin(pin, params, sink);
                return;
            }
            sink.err("unknown action " + ns + "." + act);
        } catch (Exception e) {
            sink.err(NS + "." + act + ": " + e);
        }
    }

    /** Consume gpio.<pin>.<verb> mission commands. Never blocks the bus
     *  receive thread; board writes run on the provider worker. */
    @Override
    public void onEvent(final String name, final JSONObject ed, final String nonce) {
        if (name == null || !name.startsWith(NS + ".")) return;
        final String key_verb = name.substring(NS.length() + 1).toLowerCase(Locale.US);
        final int dot = key_verb.lastIndexOf('.');
        if (dot <= 0 || dot == key_verb.length() - 1) return;
        final String key = key_verb.substring(0, dot);
        final String verb = key_verb.substring(dot + 1);
        final DeIoGpioConfig.Pin pin = m_config.pinByName(key);
        if (pin == null) {
            logIgnoredOnce(key_verb, "unknown pin");
            return;
        }
        if (!pin.events) {
            logIgnoredOnce(key_verb, "events disabled");
            return;
        }
        final JSONObject payload = ed != null ? ed : new JSONObject();
        final ExecutorService executor;
        synchronized (this) {
            executor = m_executor;
        }
        if (executor == null) return;
        executor.execute(() -> executeEventCommand(pin, verb, payload, key_verb));
    }

    @Override
    public JSONObject state(final String ns) {
        if (SENSOR_NS.equals(ns)) return sensorState();
        final JSONObject out = new JSONObject();
        final DeIoController.Health health = m_controller.health();
        try {
            out.put("linked", health.linked);
            out.put("rssi", health.rssi_dbm);
            out.put("reconnects", health.reconnects);
            out.put("rtt_ms", health.rtt_ms);
            out.put("state_synced", health.state_synced);
            synchronized (m_state_lock) {
                for (DeIoGpioConfig.Pin pin : m_config.pins) {
                    final String key = stateKey(pin);
                    if (key == null) continue;
                    out.put(key, m_values.getOrDefault(pin.name, 0));
                }
            }
        } catch (JSONException ignored) {
        }
        return out;
    }

    /** The de_rpi_gpio-shaped advert plus the DE-IO link-health state. */
    private JSONObject buildAdvert() {
        try {
            final JSONObject advert = new JSONObject()
                    .put("schema", CapSchema.CAP_SCHEMA_ID)
                    .put("ns", NS)
                    .put("module", "andruav_phone")
                    .put("ver", m_version)
                    .put("desc", "events: gpio.<pin>.went_on|went_off|changed {v,src}; "
                            + "commands: gpio.<pin>.on|off|toggle|pulse{ms}|set{v}; "
                            + "DE-IO link state: linked,rssi,reconnects,rtt_ms");
            final JSONObject state = new JSONObject()
                    .put("linked", param("type", "bool", "desc", "SPP link is open"))
                    .put("rssi", param("type", "int", "unit", "dBm",
                            "desc", "Bluetooth RSSI; -128 means unknown"))
                    .put("reconnects", param("type", "int",
                            "desc", "successful reconnect count after the first link"))
                    .put("rtt_ms", param("type", "int", "unit", "ms",
                            "desc", "last command ACK round-trip time; -1 before the first ACK"))
                    .put("state_synced", param("type", "bool",
                            "desc", "post-connect port state sync completed"));
            final JSONObject actions = new JSONObject();
            final JSONObject resources = new JSONObject();
            final JSONObject patterns = new JSONObject();
            final List<String> names = new ArrayList<>();

            for (DeIoGpioConfig.Pin pin : m_config.pins) {
                final String key = stateKey(pin);
                if (key == null) continue;
                names.add(pin.name);
                state.put(key, param("type", "int",
                        "desc", pin.port + " " + kindName(pin.mode)));
                if (pin.events) resources.put(key, resourceClass(pin.mode));
                if (!pin.output() || "write".equals(key) || "read".equals(key)) continue;
                if (pin.mode == DeIoGpioConfig.MODE_OUTPUT) {
                    actions.put(key, new JSONObject()
                            .put("desc", "switch '" + pin.name + "' on/off, or pulse it")
                            .put("timeout_s", 5)
                            .put("claim", "action")
                            .put("params", new JSONObject()
                                    .put("on", param("type", "bool",
                                            "desc", "logical level (active_low aware)"))
                                    .put("pulse_ms", param("type", "int", "min", 1,
                                            "max", DeIoGpioConfig.MAX_PULSE_MS, "unit", "ms",
                                            "optional", true,
                                            "desc", "pulse instead: assert, wait, restore"))));
                } else {
                    actions.put(key, new JSONObject()
                            .put("desc", "set PWM width of '" + pin.name + "' (0 = off)")
                            .put("claim", "action")
                            .put("params", new JSONObject()
                                    .put("pwm", param("type", "int", "min", 0, "max", MAX_PWM))
                                    .put("value", param("type", "int", "min", 1,
                                            "optional", true,
                                            "desc", "frequency; default = configured"))));
                }
            }

            final String pin_desc = names.isEmpty()
                    ? "logical port id"
                    : "pin name (" + joinNames(names) + ") or logical port id";
            final JSONObject pin_param = new JSONObject()
                    .put("type", new JSONArray().put("string").put("int"))
                    .put("desc", pin_desc);
            actions.put("write", new JSONObject()
                    .put("desc", "set an output pin (value) or a PWM pin "
                            + "(value = frequency, pwm = width 0..1024)")
                    .put("params", new JSONObject()
                            .put("pin", pin_param)
                            .put("value", param("type", "int", "min", 0))
                            .put("pwm", param("type", "int", "min", 0, "max", MAX_PWM,
                                    "optional", true,
                                    "desc", "PWM width, PWM pins only"))));
            actions.put("read", new JSONObject()
                    .put("desc", "read a pin")
                    .put("params", new JSONObject().put("pin", pin_param)));

            final JSONObject fact_payload = new JSONObject()
                    .put("v", param("type", "int",
                            "desc", "level for digital/input, width for PWM"))
                    .put("src", param("type", "string", "desc", "event source"));
            patterns.put("*.went_on", factPattern(fact_payload, null));
            patterns.put("*.went_off", factPattern(fact_payload, null));
            patterns.put("*.changed", factPattern(fact_payload,
                    new JSONArray().put("pwm")));
            patterns.put("*.on", commandPattern(new JSONArray().put("out").put("pwm")));
            patterns.put("*.off", commandPattern(new JSONArray().put("out").put("pwm")));
            patterns.put("*.toggle", commandPattern(new JSONArray().put("out")));
            patterns.put("*.pulse", commandPattern(new JSONArray().put("out"))
                    .put("payload", new JSONObject().put("ms", param("type", "int",
                            "min", 1, "max", DeIoGpioConfig.MAX_PULSE_MS, "unit", "ms",
                            "optional", true, "desc", "assert, wait, restore"))));
            patterns.put("*.set", commandPattern(new JSONArray().put("pwm"))
                    .put("payload", new JSONObject().put("v", param("type", "int",
                            "min", 0, "max", MAX_PWM, "desc", "PWM width"))));

            advert.put("state", state);
            advert.put("actions", actions);
            if (resources.length() > 0) advert.put("resources", resources);
            advert.put("event_patterns", patterns);
            return advert;
        } catch (JSONException e) {
            return new JSONObject();
        }
    }

    /** The sensor.* advert: one state entry per configured sensor plus the
     *  value/above/below/fault fact patterns. Sensors take no actions. */
    private JSONObject buildSensorAdvert() {
        try {
            final JSONObject advert = new JSONObject()
                    .put("schema", CapSchema.CAP_SCHEMA_ID)
                    .put("ns", SENSOR_NS)
                    .put("module", "andruav_phone")
                    .put("ver", m_version)
                    .put("desc", "facts: sensor.<name>.value {v,q,t}; events: "
                            + "sensor.<name>.above|below {v,q,t,th} (threshold+hyst from "
                            + "settings); sensor.<name>.fault {t}; t = host epoch ms");
            final JSONObject state = new JSONObject()
                    .put("linked", param("type", "bool", "desc", "SPP link is open"));
            final List<String> names = new ArrayList<>();
            for (DeIoGpioConfig.Sensor sensor : m_config.sensors) {
                if (!CapSchema.cap_is_valid_name(sensor.name)) continue;
                names.add(sensor.name);
                state.put(sensor.name, param("type", "number",
                        "unit", DeIoCodec.qtyName(sensor.qty),
                        "desc", sensor.driver + " @0x"
                                + String.format(Locale.US, "%02x", sensor.addr)));
                state.put(sensor.name + "_st", param("type", "int",
                        "desc", "last sensor_data status: -1 no data, 0 ok, 1 fault, 2 stale"));
            }
            final JSONObject value_payload = new JSONObject()
                    .put("v", param("type", "number", "desc", "decoded SI value"))
                    .put("q", param("type", "int", "min", 1, "max", 7,
                            "desc", "quantity code (1 degC, 2 Pa, 3 %RH, 4 m, 5 V, 6 A, 7 raw)"))
                    .put("t", param("type", "int", "unit", "ms",
                            "desc", "sample time, host epoch"));
            final JSONObject crossing_payload = new JSONObject()
                    .put("v", param("type", "number", "desc", "decoded SI value"))
                    .put("q", param("type", "int", "min", 1, "max", 7, "desc", "quantity code"))
                    .put("t", param("type", "int", "unit", "ms", "desc", "sample time, host epoch"))
                    .put("th", param("type", "number", "desc", "configured threshold"));
            final JSONObject patterns = new JSONObject();
            patterns.put("*.value", factPattern(value_payload, null));
            patterns.put("*.above", factPattern(crossing_payload, null));
            patterns.put("*.below", factPattern(crossing_payload, null));
            patterns.put("*.fault", factPattern(new JSONObject()
                    .put("t", param("type", "int", "unit", "ms",
                            "desc", "fault time, host epoch")), null));

            advert.put("state", state);
            advert.put("event_patterns", patterns);
            advert.put("desc", advert.optString("desc") + "; sensors: " + joinNames(names));
            return advert;
        } catch (JSONException e) {
            return new JSONObject();
        }
    }

    private JSONObject sensorState() {
        final JSONObject out = new JSONObject();
        try {
            out.put("linked", m_controller.health().linked);
            synchronized (m_state_lock) {
                for (DeIoGpioConfig.Sensor sensor : m_config.sensors) {
                    if (!CapSchema.cap_is_valid_name(sensor.name)) continue;
                    final Double value = m_sensor_values.get(sensor.name);
                    if (value != null) out.put(sensor.name, value);
                    out.put(sensor.name + "_st",
                            m_sensor_status.getOrDefault(sensor.name, SENSOR_STATUS_NONE));
                }
            }
        } catch (JSONException ignored) {
        }
        return out;
    }

    /** One board sensor_data record: updates the .value fact, drives the
     *  host-side above/below hysteresis and turns faults into .fault. */
    private void handleSensorData(final DeIoCodec.SensorDataRec record) {
        final DeIoGpioConfig.Sensor sensor =
                record.sensor_id >= 0 && record.sensor_id < m_config.sensors.size()
                        ? m_config.sensors.get(record.sensor_id) : null;
        if (sensor == null || !CapSchema.cap_is_valid_name(sensor.name)) return;
        final long t_ms = m_controller.boardToFleetMs(record.t_ms);
        if (record.status == DeIoCodec.SENSOR_STATUS_FAULT) {
            final boolean was_fault;
            synchronized (m_state_lock) {
                was_fault = m_sensor_status.getOrDefault(sensor.name, SENSOR_STATUS_NONE)
                        == DeIoCodec.SENSOR_STATUS_FAULT;
                m_sensor_status.put(sensor.name, DeIoCodec.SENSOR_STATUS_FAULT);
            }
            if (!was_fault) fireSensorFact(sensor, "fault", kv("t", t_ms));
            requestPublish(SENSOR_NS, false);
            return;
        }
        DeIoCodec.SensorValue chosen = null;
        for (DeIoCodec.SensorValue value : record.values) {
            if (value.qty == sensor.qty) {
                chosen = value;
                break;
            }
        }
        // a chip variant may lack the trigger qty (BMP280 has no humidity):
        // fall back to the record's first value, like the firmware does
        if (chosen == null && !record.values.isEmpty()) chosen = record.values.get(0);
        if (chosen == null) return;
        final double decoded = chosen.decoded();
        synchronized (m_state_lock) {
            m_sensor_values.put(sensor.name, decoded);
            m_sensor_status.put(sensor.name, record.status);
        }
        fireSensorFact(sensor, "value", kv("v", decoded, "q", chosen.qty, "t", t_ms));
        if (sensor.has_threshold) evaluateThreshold(sensor, decoded, chosen.qty, t_ms);
        requestPublish(SENSOR_NS, false);
    }

    private void evaluateThreshold(final DeIoGpioConfig.Sensor sensor, final double value,
                                   final int qty, final long t_ms) {
        final String verb;
        synchronized (m_state_lock) {
            final Boolean above = m_sensor_above.get(sensor.name);
            if (above == null) {
                final boolean now_above = value >= sensor.threshold;
                m_sensor_above.put(sensor.name, now_above);
                verb = now_above ? "above" : "below";
            } else if (above && value < sensor.threshold - sensor.hyst) {
                m_sensor_above.put(sensor.name, false);
                verb = "below";
            } else if (!above && value >= sensor.threshold + sensor.hyst) {
                m_sensor_above.put(sensor.name, true);
                verb = "above";
            } else {
                return;
            }
        }
        fireSensorFact(sensor, verb,
                kv("v", value, "q", qty, "t", t_ms, "th", sensor.threshold));
    }

    private void fireSensorFact(final DeIoGpioConfig.Sensor sensor, final String verb,
                                final JSONObject payload) {
        final CapabilityHost host = m_host;
        if (host == null) return;
        host.fireEvent(SENSOR_NS, sensor.name + "." + verb, payload);
    }

    private void invokeWrite(final JSONObject params, final ResultSink sink) {
        final ResolvedPin resolved = resolvePin(params.opt("pin"));
        if (resolved == null) {
            sink.err("unknown pin " + params.opt("pin"));
            return;
        }
        if (!resolved.pin.output()) {
            sink.err("pin " + resolved.pin.name + " is not an output");
            return;
        }
        final int value = params.optInt("value", 0);
        if (resolved.pin.mode == DeIoGpioConfig.MODE_OUTPUT) {
            final String err = writeDigital(resolved, value != 0, "invoke");
            if (err != null) {
                sink.err(err);
                return;
            }
            sink.ok(kv("pin", stateKey(resolved.pin), "value", value != 0 ? 1 : 0));
            return;
        }

        if (!params.has("pwm")) {
            sink.err("pin " + resolved.pin.name + " is PWM: 'pwm' width is required");
            return;
        }
        final int width = params.optInt("pwm", 0);
        final String err = writePwm(resolved, width, value > 0 ? value : null, "invoke");
        if (err != null) {
            sink.err(err);
            return;
        }
        sink.ok(kv("pin", stateKey(resolved.pin), "value", width));
    }

    private void invokeRead(final JSONObject params, final ResultSink sink) {
        final ResolvedPin resolved = resolvePin(params.opt("pin"));
        if (resolved == null) {
            sink.err("unknown pin " + params.opt("pin"));
            return;
        }
        if (resolved.pin.mode != DeIoGpioConfig.MODE_INPUT) {
            sink.ok(kv("value", currentValue(resolved.pin)));
            return;
        }
        final long before = pinStateSeq(resolved.pin.name);
        final DeIoController.CommandResult result = m_controller.readPort(resolved.port.port_id);
        if (!result.ok) {
            sink.err(result.error);
            return;
        }
        if (!waitPinState(resolved.pin.name, before,
                m_config.command_timeout_ms + READ_STATE_WAIT_EXTRA_MS)) {
            sink.err("read state timeout");
            return;
        }
        sink.ok(kv("value", currentValue(resolved.pin)));
    }

    private void invokePin(final DeIoGpioConfig.Pin pin, final JSONObject params,
                           final ResultSink sink) {
        final ResolvedPin resolved = resolvePin(pin.name);
        if (resolved == null) {
            sink.err("pin " + pin.name + " is not available on the board");
            return;
        }
        if (pin.mode == DeIoGpioConfig.MODE_OUTPUT) {
            if (!params.has("on")) {
                sink.err(NS + "." + pin.name + " needs 'on' (bool)");
                return;
            }
            final boolean on = params.optBoolean("on", false);
            if (params.has("pulse_ms")) {
                if (!on) {
                    sink.err(NS + "." + pin.name
                            + ": a pulse asserts the on-level, 'on' must be true");
                    return;
                }
                final int pulse_ms = params.optInt("pulse_ms", pin.pulse_ms);
                if (pulse_ms < 1 || pulse_ms > DeIoGpioConfig.MAX_PULSE_MS) {
                    sink.err(NS + "." + pin.name + ": pulse_ms must be 1.."
                            + DeIoGpioConfig.MAX_PULSE_MS);
                    return;
                }
                final String err = pulseDigital(resolved, pulse_ms);
                if (err != null) {
                    sink.err(err);
                    return;
                }
                sink.ok(kv("pin", pin.name, "on", true, "value", 1));
                return;
            }
            final String err = writeDigital(resolved, on, "invoke");
            if (err != null) {
                sink.err(err);
                return;
            }
            sink.ok(kv("pin", pin.name, "on", on, "value", on ? 1 : 0));
            return;
        }

        if (!params.has("pwm")) {
            sink.err(NS + "." + pin.name + " needs 'pwm' (int 0.." + MAX_PWM + ")");
            return;
        }
        final Integer explicit_freq = params.has("value") && params.optInt("value", 0) > 0
                ? params.optInt("value") : null;
        final String err = writePwm(resolved, params.optInt("pwm", 0), explicit_freq, "invoke");
        if (err != null) {
            sink.err(err);
            return;
        }
        sink.ok(kv("pin", pin.name, "value", params.optInt("pwm", 0)));
    }

    private void executeEventCommand(final DeIoGpioConfig.Pin pin, final String verb,
                                     final JSONObject payload, final String key_verb) {
        final ResolvedPin resolved = resolvePin(pin.name);
        if (resolved == null) {
            logIgnoredOnce(key_verb, "board port not available");
            return;
        }
        String err = null;
        if (pin.mode == DeIoGpioConfig.MODE_OUTPUT) {
            switch (verb) {
                case "on":
                    err = writeDigital(resolved, true, "event");
                    break;
                case "off":
                    err = writeDigital(resolved, false, "event");
                    break;
                case "toggle":
                    err = toggleDigital(resolved, "event");
                    break;
                case "pulse": {
                    final int pulse_ms = payload.has("ms")
                            ? payload.optInt("ms", pin.pulse_ms) : pin.pulse_ms;
                    if (pulse_ms < 1 || pulse_ms > DeIoGpioConfig.MAX_PULSE_MS) {
                        logIgnoredOnce(key_verb, "pulse ms must be 1.."
                                + DeIoGpioConfig.MAX_PULSE_MS);
                        return;
                    }
                    err = pulseDigital(resolved, payload.has("ms") ? pulse_ms : null);
                    break;
                }
                default:
                    logIgnoredOnce(key_verb, "unsupported verb");
                    return;
            }
        } else if (pin.mode == DeIoGpioConfig.MODE_PWM) {
            switch (verb) {
                case "on":
                    if (pin.width == 0) {
                        logIgnoredOnce(key_verb, "no configured width for pwm on");
                        return;
                    }
                    err = writePwm(resolved, pin.width, null, "event");
                    break;
                case "off":
                    err = writePwm(resolved, 0, null, "event");
                    break;
                case "set":
                    if (!payload.has("v") || payload.optInt("v", -1) < 0
                            || payload.optInt("v", -1) > MAX_PWM) {
                        logIgnoredOnce(key_verb, "set needs v 0.." + MAX_PWM);
                        return;
                    }
                    err = writePwm(resolved, payload.optInt("v", 0), null, "event");
                    break;
                default:
                    logIgnoredOnce(key_verb, "unsupported verb");
                    return;
            }
        } else {
            logIgnoredOnce(key_verb, "input pin takes no commands");
            return;
        }
        if (err != null) logIgnoredOnce(key_verb, err);
    }

    private String writeDigital(final ResolvedPin resolved, final boolean on,
                                final String source) {
        if (!m_controller.isReady()) return "link not ready";
        markEventSource(resolved.pin, source);
        final DeIoController.CommandResult result = m_controller.setOne(
                resolved.port.port_id, DeIoCodec.SET_OP_LEVEL, on ? 1 : 0);
        if (!result.ok) {
            clearEventSource(resolved.pin, source);
            return result.error;
        }
        synchronized (m_state_lock) {
            m_values.put(resolved.pin.name, on ? 1 : 0);
        }
        return null;
    }

    private String toggleDigital(final ResolvedPin resolved, final String source) {
        if (!m_controller.isReady()) return "link not ready";
        final boolean new_value = currentValue(resolved.pin) == 0;
        markEventSource(resolved.pin, source);
        final DeIoController.CommandResult result = m_controller.setOne(
                resolved.port.port_id, DeIoCodec.SET_OP_TOGGLE, 0);
        if (!result.ok) {
            clearEventSource(resolved.pin, source);
            return result.error;
        }
        synchronized (m_state_lock) {
            m_values.put(resolved.pin.name, new_value ? 1 : 0);
        }
        return null;
    }

    private String pulseDigital(final ResolvedPin resolved, final Integer pulse_ms) {
        if (!m_controller.isReady()) return "link not ready";
        markEventSource(resolved.pin, "pulse");
        final DeIoController.CommandResult result = m_controller.setOne(
                resolved.port.port_id, DeIoCodec.SET_OP_PULSE,
                pulse_ms != null ? pulse_ms : 0);
        if (!result.ok) {
            clearEventSource(resolved.pin, "pulse");
            return result.error;
        }
        synchronized (m_state_lock) {
            m_values.put(resolved.pin.name, 1);
        }
        return null;
    }

    private String writePwm(final ResolvedPin resolved, final int width1024,
                            final Integer explicit_freq, final String source) {
        if (!m_controller.isReady()) return "link not ready";
        if (width1024 < 0 || width1024 > MAX_PWM) return "pwm width must be 0.." + MAX_PWM;
        final long freq = explicit_freq != null ? explicit_freq
                : configuredOrLiveFreq(resolved.pin, resolved.port.kind);
        if (freq <= 0) return "no frequency for pwm";
        if (explicit_freq != null && explicit_freq != configuredOrLiveFreq(resolved.pin, resolved.port.kind)) {
            final DeIoCodec.PortConfigRec rec = DeIoController.configRecord(resolved.pin, resolved.port);
            if (rec == null) return "pin kind does not match the board";
            rec.freq_hz = explicit_freq;
            final DeIoController.CommandResult config_result = m_controller.configurePort(rec);
            if (!config_result.ok) return config_result.error;
            synchronized (m_state_lock) {
                m_freqs.put(resolved.pin.name, explicit_freq);
            }
        }
        final int op = resolved.port.kind == DeIoCodec.PORT_KIND_SERVO
                ? DeIoCodec.SET_OP_WIDTH_US : DeIoCodec.SET_OP_DUTY;
        final long wire_value = DeIoGpioUnits.widthToWire(resolved.port.kind, width1024, freq);
        markEventSource(resolved.pin, source);
        final DeIoController.CommandResult result = m_controller.setOne(
                resolved.port.port_id, op, wire_value);
        if (!result.ok) {
            clearEventSource(resolved.pin, source);
            return result.error;
        }
        synchronized (m_state_lock) {
            m_values.put(resolved.pin.name, width1024);
            m_freqs.put(resolved.pin.name, (int) freq);
        }
        return null;
    }

    private long configuredOrLiveFreq(final DeIoGpioConfig.Pin pin, final int kind) {
        synchronized (m_state_lock) {
            final Integer live = m_freqs.get(pin.name);
            if (live != null && live > 0) return live;
        }
        return DeIoGpioUnits.configuredFreqHz(pin, kind);
    }

    private void handleHello(final DeIoCodec.BoardHello hello) {
        synchronized (m_state_lock) {
            m_names_by_port_id.clear();
            m_event_sources.clear();
            m_sensor_status.clear();
            for (DeIoGpioConfig.Pin pin : m_config.pins) {
                m_values.put(pin.name, 0);
                final DeIoCodec.PortDesc port = hello.portByName(pin.port);
                if (port == null || !DeIoGpioUnits.kindMatches(pin.mode, port.kind)) continue;
                m_names_by_port_id.put(port.port_id, pin.name);
                m_freqs.put(pin.name, (int) DeIoGpioUnits.configuredFreqHz(pin, port.kind));
            }
        }
    }

    private void handleBoardEvent(final DeIoCodec.EventRec event) {
        final String pin_name;
        final DeIoGpioConfig.Pin pin;
        final DeIoCodec.PortDesc port;
        synchronized (m_state_lock) {
            pin_name = m_names_by_port_id.get(event.port_id);
            pin = pin_name != null ? m_config.pinByName(pin_name) : null;
        }
        if (pin == null) return;
        final DeIoCodec.BoardHello board = m_controller.board();
        port = board != null ? board.portById(event.port_id) : null;
        if (port == null) return;

        final int legacy_value;
        if (port.kind == DeIoCodec.PORT_KIND_SERVO || port.kind == DeIoCodec.PORT_KIND_LED) {
            legacy_value = DeIoGpioUnits.widthFromWire(port.kind, event.value,
                    configuredOrLiveFreq(pin, port.kind));
        } else {
            legacy_value = event.value != 0 ? 1 : 0;
        }
        synchronized (m_state_lock) {
            m_values.put(pin.name, legacy_value);
            m_pin_state_seq.put(pin.name, m_pin_state_seq.getOrDefault(pin.name, 0L) + 1);
            m_state_lock.notifyAll();
        }

        if (event.kind == DeIoCodec.EVENT_WENT_ON || event.kind == DeIoCodec.EVENT_WENT_OFF
                || event.kind == DeIoCodec.EVENT_CHANGED) {
            final String verb;
            switch (event.kind) {
                case DeIoCodec.EVENT_WENT_ON: verb = "went_on"; break;
                case DeIoCodec.EVENT_WENT_OFF: verb = "went_off"; break;
                default: verb = "changed"; break;
            }
            if (pin.events) {
                fireFact(pin, verb, kv("v", legacy_value, "src", eventSource(pin)));
            }
            requestPublish(NS, true);
        } else if (event.kind == DeIoCodec.EVENT_STATE) {
            requestPublish(NS, true);
        }
    }

    private void markEventSource(final DeIoGpioConfig.Pin pin, final String source) {
        if (source == null) return;
        synchronized (m_state_lock) {
            m_event_sources.put(pin.name, source);
        }
    }

    private void clearEventSource(final DeIoGpioConfig.Pin pin, final String source) {
        if (source == null) return;
        synchronized (m_state_lock) {
            if (source.equals(m_event_sources.get(pin.name))) m_event_sources.remove(pin.name);
        }
    }

    private String eventSource(final DeIoGpioConfig.Pin pin) {
        if (pin.mode == DeIoGpioConfig.MODE_INPUT) return "input";
        synchronized (m_state_lock) {
            final String source = m_event_sources.remove(pin.name);
            if (source != null) return source;
        }
        return "legacy";
    }

    private void fireFact(final DeIoGpioConfig.Pin pin, final String verb,
                          final JSONObject payload) {
        final CapabilityHost host = m_host;
        final String key = stateKey(pin);
        if (host == null || key == null) return;
        host.fireEvent(NS, key + "." + verb, payload);
    }

    private void requestPublishAll(final boolean force) {
        requestPublish(NS, force);
        if (!m_config.sensors.isEmpty()) requestPublish(SENSOR_NS, force);
    }

    private void requestPublish(final String ns, final boolean force) {
        final CapabilityHost host = m_host;
        if (host == null) return;
        final long now = System.currentTimeMillis();
        final boolean full;
        synchronized (m_state_lock) {
            final Long last = m_last_publish_ms.get(ns);
            if (!force && last != null && now - last < HEALTH_PUBLISH_MS) return;
            m_last_publish_ms.put(ns, now);
            full = m_full_published.add(ns);
        }
        host.publishState(ns, full);
    }

    private ResolvedPin resolvePin(final Object pin_ref) {
        DeIoGpioConfig.Pin pin = null;
        if (pin_ref instanceof String) {
            pin = m_config.pinByName(((String) pin_ref).toLowerCase(Locale.US));
        } else if (pin_ref instanceof Number) {
            final int port_id = ((Number) pin_ref).intValue();
            synchronized (m_state_lock) {
                final String name = m_names_by_port_id.get(port_id);
                if (name != null) pin = m_config.pinByName(name);
            }
        }
        if (pin == null) return null;
        final DeIoCodec.PortDesc port = connectedPort(pin);
        return port != null ? new ResolvedPin(pin, port) : null;
    }

    private DeIoCodec.PortDesc connectedPort(final DeIoGpioConfig.Pin pin) {
        final DeIoCodec.BoardHello board = m_controller.board();
        if (board == null) return null;
        final DeIoCodec.PortDesc port = board.portByName(pin.port);
        if (port == null || !DeIoGpioUnits.kindMatches(pin.mode, port.kind)) return null;
        return port;
    }

    private int currentValue(final DeIoGpioConfig.Pin pin) {
        synchronized (m_state_lock) {
            return m_values.getOrDefault(pin.name, 0);
        }
    }

    private long pinStateSeq(final String pin_name) {
        synchronized (m_state_lock) {
            return m_pin_state_seq.getOrDefault(pin_name, 0L);
        }
    }

    private boolean waitPinState(final String pin_name, final long before, final long timeout_ms) {
        final long end = System.currentTimeMillis() + timeout_ms;
        synchronized (m_state_lock) {
            while (m_pin_state_seq.getOrDefault(pin_name, 0L) == before) {
                final long left = end - System.currentTimeMillis();
                if (left <= 0) return false;
                try {
                    m_state_lock.wait(left);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    return false;
                }
            }
            return true;
        }
    }

    private String stateKey(final DeIoGpioConfig.Pin pin) {
        return CapSchema.cap_is_valid_name(pin.name) ? pin.name : null;
    }

    private void logIgnoredOnce(final String key_verb, final String reason) {
        final String tag = key_verb + ": " + reason;
        synchronized (m_ignored_once) {
            if (!m_ignored_once.add(tag)) return;
        }
        System.out.println("gpio event ignored " + tag);
    }

    private static String resourceClass(final int mode) {
        switch (mode) {
            case DeIoGpioConfig.MODE_OUTPUT: return "out";
            case DeIoGpioConfig.MODE_PWM: return "pwm";
            case DeIoGpioConfig.MODE_INPUT: return "in";
            default: return "other";
        }
    }

    private static String kindName(final int mode) {
        switch (mode) {
            case DeIoGpioConfig.MODE_OUTPUT: return "level";
            case DeIoGpioConfig.MODE_PWM: return "PWM width";
            case DeIoGpioConfig.MODE_INPUT: return "input level";
            default: return "value";
        }
    }

    private static JSONObject commandPattern(final JSONArray resources) {
        return kv("kind", "command", "res", resources);
    }

    private static JSONObject factPattern(final JSONObject payload, final JSONArray resources) {
        final JSONObject out = kv("kind", "fact", "payload", payload);
        if (resources != null) {
            try {
                out.put("res", resources);
            } catch (JSONException ignored) {
            }
        }
        return out;
    }

    private static JSONObject param(final Object... kv) {
        return kv(kv);
    }

    private static JSONObject kv(final Object... values) {
        final JSONObject out = new JSONObject();
        try {
            for (int i = 0; i + 1 < values.length; i += 2) {
                out.put(String.valueOf(values[i]), values[i + 1]);
            }
        } catch (JSONException ignored) {
        }
        return out;
    }

    private static String joinNames(final List<String> names) {
        final StringBuilder out = new StringBuilder();
        for (String name : names) {
            if (out.length() > 0) out.append(", ");
            out.append(name);
        }
        return out.toString();
    }
}
