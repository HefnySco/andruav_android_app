package ap.andruav_ap.denative.modules;

/** Unit and kind conversions at the de_rpi_gpio <-> DE-IO boundary. */
final class DeIoGpioUnits {

    private DeIoGpioUnits() {
    }

    static boolean kindMatches(final int mode, final int port_kind) {
        if (mode == DeIoGpioConfig.MODE_INPUT) return port_kind == DeIoCodec.PORT_KIND_IN;
        if (mode == DeIoGpioConfig.MODE_OUTPUT) return port_kind == DeIoCodec.PORT_KIND_OUT;
        if (mode == DeIoGpioConfig.MODE_PWM) {
            return port_kind == DeIoCodec.PORT_KIND_SERVO || port_kind == DeIoCodec.PORT_KIND_LED;
        }
        return false;
    }

    static boolean isPwmKind(final int port_kind) {
        return port_kind == DeIoCodec.PORT_KIND_SERVO || port_kind == DeIoCodec.PORT_KIND_LED;
    }

    static long defaultFreqHz(final int port_kind) {
        return port_kind == DeIoCodec.PORT_KIND_LED ? 5000 : 50;
    }

    static long configuredFreqHz(final DeIoGpioConfig.Pin pin, final int port_kind) {
        return pin.value > 0 ? pin.value : defaultFreqHz(port_kind);
    }

    /** legacy width 0..1024 -> wire width_us (servo) or permyriad (led). */
    static long widthToWire(final int port_kind, final int width1024, final long freq_hz) {
        final int width = Math.max(0, Math.min(1024, width1024));
        if (port_kind == DeIoCodec.PORT_KIND_SERVO) {
            final long freq = freq_hz > 0 ? freq_hz : defaultFreqHz(port_kind);
            return Math.round((width / 1024.0) * (1000000.0 / freq));
        }
        if (port_kind == DeIoCodec.PORT_KIND_LED) {
            return Math.round(width * 10000.0 / 1024.0);
        }
        return width;
    }

    /** wire width_us/permyriad -> legacy width scale 0..1024. */
    static int widthFromWire(final int port_kind, final long wire_value, final long freq_hz) {
        if (port_kind == DeIoCodec.PORT_KIND_SERVO) {
            final long freq = freq_hz > 0 ? freq_hz : defaultFreqHz(port_kind);
            return clamp1024((int) Math.round(wire_value * freq * 1024.0 / 1000000.0));
        }
        if (port_kind == DeIoCodec.PORT_KIND_LED) {
            return clamp1024((int) Math.round(wire_value * 1024.0 / 10000.0));
        }
        return clamp1024((int) wire_value);
    }

    private static int clamp1024(final int value) {
        return Math.max(0, Math.min(1024, value));
    }
}
