package ap.andruav_ap.denative.providers.phone;

import android.content.Context;
import android.hardware.camera2.CameraAccessException;
import android.hardware.camera2.CameraCharacteristics;
import android.hardware.camera2.CameraManager;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import com.andruav.AndruavEngine;
import com.andruav.event.fpv7adath.Event_FPV_CMD;

import ap.andruav_ap.App;
import ap.andruavmiddlelibrary.webrtc.camera.AndruavCameraCapturer;
import ap.andruavmiddlelibrary.webrtc.camera.AndruavCameraControl;

/**
 * {@code phone.torch} driver. The camera torch has exactly one owner at
 * a time: while a capture session holds the camera the flash goes
 * through that session's capturer - the FPV stream's one or the
 * headless frame-bus one (AN-0197) - via
 * {@link AndruavCameraCapturer#setOwnerFlash}; while the FPV stream is
 * still opening, the {@link Event_FPV_CMD#FPV_CMD_FLASHCAM} event stores
 * the flash on its capturer instead, so the session comes up with it.
 * Otherwise the torch is driven directly via
 * {@link CameraManager#setTorchMode} on the back camera's flash unit.
 *
 * {@code strobe_hz > 0} turns a steady "on" into a blink on the main
 * looper (TO-BE section 5.2 torch note).
 */
final class TorchDriver implements PhoneOutput.RateDriver {

    private static final String TAG = "TorchDriver";

    private final Context m_context;
    private final double m_strobe_hz;
    private final Handler m_handler = new Handler(Looper.getMainLooper());

    private boolean m_blink_lit;
    private Runnable m_blink_task;
    // bumped by every stop: a blink step from an older run must not toggle
    // or re-post itself (apply() may run off the main looper)
    private volatile int m_blink_gen;
    private int m_error_logs;

    TorchDriver(final Context context, final double strobe_hz) {
        this.m_context = context;
        this.m_strobe_hz = strobe_hz;
    }

    @Override
    public String apply(final boolean on) {
        if (m_strobe_hz > 0) return apply(on, m_strobe_hz, 512);
        // steady torch: the rate path below reads rate 0 as "off"
        _stop_blink();
        return _set_torch(on);
    }

    /**
     * AN-0119: timed blink with an explicit rate - {@code hz} is the
     * frequency (already clamped by the output), {@code duty} the lit
     * share 0..1024. Each phase keeps the 40 ms minimum half period;
     * a full duty is a steady on, a zero duty is off. A resolved rate of
     * zero is the steady-torch path: it holds the torch ON, never off
     * (AN-0130 regression fix - a zero configured rate used to read as
     * "off" through this overload).
     */
    @Override
    public String apply(final boolean on, final double hz, final int duty) {
        _stop_blink();
        final double[] rate_out = new double[1];
        switch (planApply(on, hz, duty, m_strobe_hz, rate_out)) {
            case PLAN_OFF:
                return _set_torch(false);
            case PLAN_STEADY:
                return _set_torch(true);
            default:
                // The blink loop cannot reach the ACTION_RESULT - prove
                // the hardware path now and report its failure here.
                final String err = _set_torch(true);
                if (err != null) {
                    return err;
                }
                _start_blink(rate_out[0], duty);
                return null;
        }
    }

    /** The three results {@link #apply(boolean, double, int)} can produce. */
    static final int PLAN_OFF = 0;
    static final int PLAN_STEADY = 1;
    static final int PLAN_BLINK = 2;

    /**
     * The apply() decision as pure data, kept Android-free for unit
     * tests: {@code on=false} or {@code duty<=0} is off; a resolved rate
     * {@code <=0} (no override and none configured) or a full duty is a
     * steady on; anything else blinks and {@code rate_out[0]} gets the
     * resolved rate.
     */
    static int planApply(final boolean on, final double hz, final int duty,
                         final double configured_hz, final double[] rate_out) {
        final double rate = (hz > 0) ? hz : configured_hz;
        if (!on || duty <= 0) return PLAN_OFF;
        if (rate <= 0 || duty >= 1024) return PLAN_STEADY;
        if (rate_out != null && rate_out.length > 0) rate_out[0] = rate;
        return PLAN_BLINK;
    }

    static boolean useFpvFlashPath(final boolean fpvServiceRunning,
                                   final boolean streamCaptureClaimed) {
        return fpvServiceRunning && streamCaptureClaimed;
    }

    private synchronized void _start_blink(final double hz, final int duty) {
        final long period_ms = (long) (1000.0 / hz);
        final long lit_ms = Math.max(40L, (long) (period_ms * duty / 1024.0));
        final long off_ms = Math.max(40L, period_ms - lit_ms);
        final int gen = m_blink_gen;
        m_blink_task = new Runnable() {
            @Override
            public void run() {
                synchronized (TorchDriver.this) {
                    if (gen != m_blink_gen) return;
                }
                m_blink_lit = !m_blink_lit;
                final String err = _set_torch(m_blink_lit);
                if (err != null && (m_error_logs++ % 100) == 0) {
                    Log.w(TAG, "torch blink step failed: " + err
                            + " (count " + m_error_logs + ")");
                }
                m_handler.postDelayed(this, m_blink_lit ? lit_ms : off_ms);
            }
        };
        m_handler.post(m_blink_task);
    }

    private synchronized void _stop_blink() {
        m_blink_gen++;
        if (m_blink_task != null) {
            m_handler.removeCallbacks(m_blink_task);
            m_blink_task = null;
        }
    }

    private String _set_torch(final boolean on) {
        // Whichever capture session owns the camera drives the torch on
        // its repeating request - a direct setTorchMode would be refused
        // while a session holds the device. Covers the FPV stream's
        // capturer and the headless frame-bus one (AN-0197); a bus-only
        // session a stream already claims is skipped inside the call.
        final String[] err = new String[1];
        if (AndruavCameraCapturer.setOwnerFlash(
                on ? AndruavCameraControl.FLASH_ON : AndruavCameraControl.FLASH_OFF,
                err)) {
            return err[0];
        }
        if (useFpvFlashPath(App.isFPVStreamingServiceRunning(),
                AndruavCameraCapturer.hasStreamCaptureClaim())) {
            // FPV is up but its session still opens (the bus capturer
            // yielded for it): the event stores the flash on the stream
            // capturer so the session comes up with the torch set.
            final Event_FPV_CMD cmd = new Event_FPV_CMD(Event_FPV_CMD.FPV_CMD_FLASHCAM);
            cmd.ACT = on;
            AndruavEngine.getEventBus().post(cmd);
            return null;
        }
        try {
            // No capturer holds the camera - drive the torch directly.
            final CameraManager camera_manager =
                    (CameraManager) m_context.getSystemService(Context.CAMERA_SERVICE);
            final String camera_id = _flash_camera_id(camera_manager);
            if (camera_id == null) return "no camera with a flash unit";
            camera_manager.setTorchMode(camera_id, on);
            return null;
        } catch (Exception e) {
            return "torch: " + e;
        }
    }

    private static String _flash_camera_id(final CameraManager camera_manager)
            throws CameraAccessException {
        if (camera_manager == null) return null;
        String fallback = null;
        for (final String id : camera_manager.getCameraIdList()) {
            try {
                final CameraCharacteristics c = camera_manager.getCameraCharacteristics(id);
                final Boolean has_flash = c.get(CameraCharacteristics.FLASH_INFO_AVAILABLE);
                if (!Boolean.TRUE.equals(has_flash)) continue;
                final Integer facing = c.get(CameraCharacteristics.LENS_FACING);
                if (facing != null && facing == CameraCharacteristics.LENS_FACING_BACK) return id;
                if (fallback == null) fallback = id;
            } catch (Exception ignored) {
            }
        }
        return fallback;
    }
}
