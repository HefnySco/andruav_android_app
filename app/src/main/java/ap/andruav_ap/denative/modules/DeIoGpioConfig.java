package ap.andruav_ap.denative.modules;

import android.content.Context;
import android.util.Log;

import androidx.preference.PreferenceManager;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Settings of the DE-IO GPIO provider. The file follows the app's module
 * override convention: de_override/andruav_phone/de_io_gpio.config.json
 * wins, then files/andruav_phone/de_io_gpio.config.json, then the
 * de_io_gpio_config_json app preference.
 *
 * pins[] keeps the de_rpi_gpio field names where they apply. "port" is
 * the board logical port from the DE-IO hello (out1, servo1, led1, in1);
 * "name" is the mission pin name. PWM "value" is frequency Hz and
 * "width" is the legacy duty scale 0..1024.
 *
 * sensors[] names the I2C sensors behind the sensor.* namespace: "name"
 * is the mission sensor name, "driver" the sensor_driver name from the
 * DE-IO hello (or "driver_id"), "bus" the i2c_bus name (or "bus_id";
 * absent = the first advertised bus), "addr" the 7-bit I2C address,
 * "qty" the quantity code the threshold and the .value fact report,
 * "period_ms" the board sample rate. "threshold"/"hyst" are real-unit
 * values the host uses for the .above/.below events.
 */
public final class DeIoGpioConfig {

    private static final String TAG = "DeIoGpioConfig";
    public static final String FILE_NAME = "de_io_gpio.config.json";
    public static final String MODULE_DIR = "andruav_phone";
    public static final String PREF_CONFIG_JSON = "de_io_gpio_config_json";

    public static final int MODE_INPUT = 0;
    public static final int MODE_OUTPUT = 1;
    public static final int MODE_PWM = 2;

    public static final int DEFAULT_HEARTBEAT_MS = 500;
    public static final int DEFAULT_LINK_TIMEOUT_MS = 1500;
    public static final int DEFAULT_COMMAND_TIMEOUT_MS = 2000;
    public static final int DEFAULT_COMMAND_EXPIRY_MS = 500;
    public static final int MAX_PULSE_MS = 4000;

    public boolean enabled;
    public String bt_mac = "";
    public String token = "DEIO";
    public String host_name = "andruav";
    public int heartbeat_ms = DEFAULT_HEARTBEAT_MS;
    public int link_timeout_ms = DEFAULT_LINK_TIMEOUT_MS;
    public int command_timeout_ms = DEFAULT_COMMAND_TIMEOUT_MS;
    public int command_expiry_ms = DEFAULT_COMMAND_EXPIRY_MS;
    public final List<Pin> pins = new ArrayList<>();
    public final List<Sensor> sensors = new ArrayList<>();
    public final List<String> warnings = new ArrayList<>();

    public static final class Pin {
        public String port = "";
        public String name = "";
        public int mode = MODE_INPUT;
        public int value;
        public int width;
        public boolean events = true;
        public int debounce_ms = 50;
        public int pulse_ms = 500;
        public boolean active_low;
        public int grace_ms;
        /** absent means the kind default: hold for servo, off otherwise. */
        public int safe_mode = -1;
        public long safe_value;
        public boolean payload;

        public boolean output() {
            return mode == MODE_OUTPUT || mode == MODE_PWM;
        }
    }

    public static final class Sensor {
        public String name = "";
        /** sensor_driver name from the DE-IO hello ("" when driver_id is set). */
        public String driver = "";
        /** numeric driver id; -1 means resolve the name against the hello. */
        public int driver_id = -1;
        /** i2c_bus name from the hello ("" when bus_id is set or unset). */
        public String bus = "";
        /** numeric bus id; -1 means resolve the name, else the first advertised bus. */
        public int bus_id = -1;
        /** 7-bit I2C address. */
        public int addr;
        /** quantity the .value fact and the threshold apply to (1..7). */
        public int qty = 1;
        public int period_ms = 1000;
        /** real-unit level the host uses for .above/.below; absent = no events. */
        public double threshold;
        public boolean has_threshold;
        /** real-unit hysteresis around threshold. */
        public double hyst;
    }

    private DeIoGpioConfig() {
    }

    public static DeIoGpioConfig disabled() {
        return new DeIoGpioConfig();
    }

    public static DeIoGpioConfig parse(final String text) {
        final DeIoGpioConfig config = new DeIoGpioConfig();
        if (text == null || text.trim().isEmpty()) return config;
        try {
            final JSONObject root = new JSONObject(text);
            config.enabled = root.optBoolean("enabled", false);
            config.bt_mac = root.optString("bt_mac", "").trim();
            config.token = root.optString("token", "DEIO");
            config.host_name = root.optString("host_name", "andruav");
            config.heartbeat_ms = bounded(root, "heartbeat_ms", config.heartbeat_ms, 100, 5000, config.warnings);
            config.link_timeout_ms = bounded(root, "link_timeout_ms", config.link_timeout_ms, 300, 20000, config.warnings);
            config.command_timeout_ms = bounded(root, "command_timeout_ms", config.command_timeout_ms, 100, 10000, config.warnings);
            config.command_expiry_ms = bounded(root, "command_expiry_ms", config.command_expiry_ms, 0, 10000, config.warnings);

            final JSONArray pin_array = root.optJSONArray("pins");
            final Map<String, Pin> names = new HashMap<>();
            final Map<String, Pin> ports = new HashMap<>();
            if (pin_array != null) {
                for (int i = 0; i < pin_array.length(); i++) {
                    final JSONObject entry = pin_array.optJSONObject(i);
                    if (entry == null) {
                        config.warnings.add("pins[" + i + "] is not an object");
                        continue;
                    }
                    final Pin pin = parsePin(entry, i, config.warnings);
                    if (pin == null) continue;
                    if (names.containsKey(pin.name)) {
                        config.warnings.add("pin name '" + pin.name + "' is duplicated; pins[" + i + "] ignored");
                        continue;
                    }
                    if (ports.containsKey(pin.port)) {
                        config.warnings.add("logical port '" + pin.port + "' is duplicated; pins[" + i + "] ignored");
                        continue;
                    }
                    names.put(pin.name, pin);
                    ports.put(pin.port, pin);
                    config.pins.add(pin);
                }
            }

            final JSONArray sensor_array = root.optJSONArray("sensors");
            final Set<String> sensor_names = new HashSet<>();
            if (sensor_array != null) {
                for (int i = 0; i < sensor_array.length(); i++) {
                    final JSONObject entry = sensor_array.optJSONObject(i);
                    if (entry == null) {
                        config.warnings.add("sensors[" + i + "] is not an object");
                        continue;
                    }
                    if (config.sensors.size() >= 32) {
                        config.warnings.add("sensor_id space is 0..31; sensors[" + i + "] ignored");
                        continue;
                    }
                    final Sensor sensor = parseSensor(entry, i, config.warnings);
                    if (sensor == null) continue;
                    if (!sensor_names.add(sensor.name)) {
                        config.warnings.add("sensor name '" + sensor.name
                                + "' is duplicated; sensors[" + i + "] ignored");
                        continue;
                    }
                    config.sensors.add(sensor);
                }
            }
            if (config.enabled && config.bt_mac.isEmpty()) {
                config.warnings.add("enabled with no bt_mac; provider disabled");
                config.enabled = false;
            }
        } catch (Exception e) {
            config.warnings.add("bad de_io_gpio config: " + e.getMessage());
            config.enabled = false;
            config.pins.clear();
            config.sensors.clear();
        }
        return config;
    }

    private static Sensor parseSensor(final JSONObject entry, final int index,
                                      final List<String> warnings) {
        final Sensor sensor = new Sensor();
        sensor.name = entry.optString("name", "").trim().toLowerCase(Locale.US);
        if (sensor.name.isEmpty()) {
            warnings.add("sensors[" + index + "] needs a 'name'");
            return null;
        }
        sensor.driver = entry.optString("driver", "").trim();
        if (entry.has("driver_id")) {
            sensor.driver_id = clamp(entry.optInt("driver_id", -1), 0, 255);
        }
        if (sensor.driver.isEmpty() && sensor.driver_id < 0) {
            warnings.add("sensor " + sensor.name + " needs a 'driver' name or 'driver_id'");
            return null;
        }
        sensor.bus = entry.optString("bus", "").trim();
        if (entry.has("bus_id")) {
            sensor.bus_id = clamp(entry.optInt("bus_id", -1), 0, 255);
        }
        sensor.addr = entry.optInt("addr", 0);
        if (sensor.addr < 0x08 || sensor.addr > 0x77) {
            warnings.add("sensor " + sensor.name + " needs an 'addr' in 0x08..0x77");
            return null;
        }
        sensor.qty = entry.optInt("qty", 1);
        if (sensor.qty < 1 || sensor.qty > 7) {
            warnings.add("sensor " + sensor.name + " needs a 'qty' in 1..7");
            return null;
        }
        sensor.period_ms = entry.optInt("period_ms", 1000);
        if (sensor.period_ms < 50 || sensor.period_ms > 10000) {
            warnings.add("sensor " + sensor.name + " period_ms must be 50..10000; using 1000");
            sensor.period_ms = 1000;
        }
        sensor.has_threshold = entry.has("threshold");
        sensor.threshold = entry.optDouble("threshold", 0);
        sensor.hyst = entry.optDouble("hyst", 0);
        if (sensor.hyst < 0) {
            warnings.add("sensor " + sensor.name + " hyst must be >= 0; using 0");
            sensor.hyst = 0;
        }
        return sensor;
    }

    private static Pin parsePin(final JSONObject entry, final int index, final List<String> warnings) {
        final Pin pin = new Pin();
        pin.port = entry.optString("port", "").trim().toLowerCase(Locale.US);
        if (pin.port.isEmpty()) {
            warnings.add("pins[" + index + "] needs a logical 'port'");
            return null;
        }
        pin.name = entry.optString("name", pin.port).trim().toLowerCase(Locale.US);
        if (!entry.has("mode")) {
            warnings.add("pin " + pin.name + " has no mode; input assumed");
        }
        pin.mode = entry.optInt("mode", MODE_INPUT);
        if (pin.mode != MODE_INPUT && pin.mode != MODE_OUTPUT && pin.mode != MODE_PWM) {
            warnings.add("pin " + pin.name + " has unsupported mode " + pin.mode);
            return null;
        }
        pin.value = entry.optInt("value", 0);
        pin.width = clamp(entry.optInt("width", 0), 0, 1024);
        pin.events = entry.optBoolean("events", true);
        pin.debounce_ms = clamp(entry.optInt("debounce_ms", 50), 0, 1000);
        pin.pulse_ms = clamp(entry.optInt("pulse_ms", 500), 1, MAX_PULSE_MS);
        pin.active_low = entry.optBoolean("active_low", false);
        pin.grace_ms = clamp(entry.optInt("grace_ms", 0), 0, 60000);
        pin.safe_mode = entry.has("safe_mode") ? clamp(entry.optInt("safe_mode", 0), 0, 2) : -1;
        pin.safe_value = Math.max(0, entry.optLong("safe_value", 0));
        pin.payload = entry.optBoolean("payload", false);
        return pin;
    }

    private static int bounded(final JSONObject root, final String key, final int fallback,
                               final int min, final int max, final List<String> warnings) {
        if (!root.has(key)) return fallback;
        final int value = root.optInt(key, fallback);
        if (value < min || value > max) {
            warnings.add(key + " must be " + min + ".." + max + "; using " + fallback);
            return fallback;
        }
        return value;
    }

    private static int clamp(final int value, final int min, final int max) {
        return Math.max(min, Math.min(max, value));
    }

    public Pin pinByName(final String name) {
        for (Pin pin : pins) {
            if (pin.name.equals(name)) return pin;
        }
        return null;
    }

    public Pin pinByPort(final String port) {
        for (Pin pin : pins) {
            if (pin.port.equals(port)) return pin;
        }
        return null;
    }

    public static DeIoGpioConfig load(final Context context) {
        if (context == null) return disabled();
        final File override_dir = context.getExternalFilesDir("de_override");
        if (override_dir != null) {
            final JSONObject override = readJson(new File(new File(override_dir, MODULE_DIR), FILE_NAME));
            if (override != null) return parse(override.toString());
        }
        final JSONObject local = readJson(new File(new File(context.getFilesDir(), MODULE_DIR), FILE_NAME));
        if (local != null) return parse(local.toString());
        final String settings_json = PreferenceManager.getDefaultSharedPreferences(context)
                .getString(PREF_CONFIG_JSON, "");
        return settings_json != null && !settings_json.trim().isEmpty()
                ? parse(settings_json) : disabled();
    }

    private static JSONObject readJson(final File file) {
        if (file == null || !file.isFile()) return null;
        try (InputStream in = new FileInputStream(file)) {
            final byte[] buffer = new byte[(int) Math.min(file.length(), 1 << 20)];
            int total = 0;
            int read;
            while (total < buffer.length && (read = in.read(buffer, total, buffer.length - total)) > 0) {
                total += read;
            }
            return new JSONObject(new String(buffer, 0, total, "UTF-8"));
        } catch (Exception e) {
            Log.e(TAG, "failed to read " + file, e);
            return null;
        }
    }
}
