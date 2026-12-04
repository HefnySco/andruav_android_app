package ap.andruav_ap.denative;

import android.app.ActivityManager;
import android.content.Context;
import android.os.Debug;
import android.util.Log;

import java.io.BufferedReader;
import java.io.FileReader;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

import ap.andruav.denative.DeUnitSupervisor;
import ap.andruavmiddlelibrary.webrtc.camera.AndruavCameraCapturer;
import ap.andruavmiddlelibrary.webrtc.camera.MemoryPressurePolicy;

/**
 * AN-0223: watches where the memory goes while the native stack runs and
 * degrades the camera pipeline before the kernel's LMK kills the process.
 *
 * Each sample reports the system's view (ActivityManager.MemoryInfo:
 * availMem / threshold / lowMemory, plus /proc/meminfo MemAvailable), the
 * app process split (Java heap, native heap, PSS graphics) and every
 * :de_* module process's VmRSS - that one-line breakdown is the memory
 * map the task asks for, and it shows which side grows before a kill.
 *
 * The level comes from {@link MemoryPressurePolicy#levelFor}: ELEVATED
 * reopens the capture at 3/4 size; CRITICAL also drops the frame-bus
 * second output from the stream session and stops the three AI bus
 * consumers (de_precland, de_tracker, de_perceive), which hold the
 * biggest native heaps. Shed modules restart when the level recovers to
 * NORMAL; de_comm and de_mavlink always stay up.
 *
 * Started/stopped with the native stack from NativeUnitController.
 */
public final class DeviceMemoryMonitor {

    private static final String TAG = "DeMemory";
    private static final long POLL_MS = 2000;
    /** Full breakdown line at least this often, and on every level change. */
    private static final long DETAIL_LOG_MS = 30000;

    /** AI bus consumers shed at CRITICAL, least central first. */
    private static final DeUnitSupervisor.Module[] SHED_ORDER = {
            DeUnitSupervisor.Module.DE_PRECLAND,
            DeUnitSupervisor.Module.DE_TRACKER,
            DeUnitSupervisor.Module.DE_PERCEIVE,
    };

    private static DeviceMemoryMonitor s_instance;

    private final Context m_context;

    private ScheduledExecutorService m_executor;
    private volatile boolean m_stopped;
    /** Written on the poll thread, read from the main thread by the gate. */
    private volatile int m_level = MemoryPressurePolicy.LEVEL_NORMAL;
    private final List<DeUnitSupervisor.Module> m_shed = new ArrayList<>();
    private long m_last_detail_ms;

    private DeviceMemoryMonitor(final Context context) {
        this.m_context = context.getApplicationContext();
    }

    public static synchronized void start(final Context context) {
        if (s_instance == null) {
            s_instance = new DeviceMemoryMonitor(context);
        }
        s_instance.startLocked();
    }

    public static synchronized void stop() {
        final DeviceMemoryMonitor monitor = s_instance;
        s_instance = null;
        if (monitor != null) {
            monitor.stopLocked();
        }
    }

    private synchronized void startLocked() {
        m_stopped = false;
        m_level = MemoryPressurePolicy.LEVEL_NORMAL;
        m_shed.clear();
        if (m_executor != null) {
            return;
        }
        m_executor = Executors.newSingleThreadScheduledExecutor();
        m_executor.scheduleWithFixedDelay(this::_sample_safe,
                POLL_MS, POLL_MS, TimeUnit.MILLISECONDS);
        Log.i(TAG, "device memory monitor started");
    }

    private synchronized void stopLocked() {
        m_stopped = true;
        m_shed.clear();
        if (m_executor != null) {
            m_executor.shutdownNow();
            m_executor = null;
        }
    }

    /**
     * DE-0334: is this module kept down for memory right now - sitting
     * in the shed list, or the level still CRITICAL? When it is, the
     * module also joins the shed list (idempotent), so a recovery to
     * NORMAL still restarts it. DeConfigSync asks this when its queued
     * restart START fires: the START then drops instead of resurrecting
     * a shed module. Returns false while the monitor is off.
     */
    public static boolean holdIfShed(final DeUnitSupervisor.Module module) {
        final DeviceMemoryMonitor monitor;
        synchronized (DeviceMemoryMonitor.class) {
            monitor = s_instance;
        }
        return monitor != null && monitor._hold_if_shed(module);
    }

    private synchronized boolean _hold_if_shed(final DeUnitSupervisor.Module module) {
        if (m_stopped
                || (m_level != MemoryPressurePolicy.LEVEL_CRITICAL
                        && !m_shed.contains(module))) {
            return false;
        }
        if (!m_shed.contains(module)) {
            m_shed.add(module);
        }
        return true;
    }

    // ------------------------------------------------------------- poll

    private void _sample_safe() {
        try {
            _sample();
        } catch (Throwable t) {
            Log.w(TAG, "memory sample failed", t);
        }
    }

    private void _sample() {
        final ActivityManager am =
                (ActivityManager) m_context.getSystemService(Context.ACTIVITY_SERVICE);
        if (am == null) {
            return;
        }
        final ActivityManager.MemoryInfo info = new ActivityManager.MemoryInfo();
        am.getMemoryInfo(info);

        final int level = MemoryPressurePolicy.levelFor(
                info.availMem, info.totalMem, info.lowMemory, m_level);
        // Pushed every sample, not only on transitions: the capturer's
        // static survives a monitor restart inside the same process, so
        // a stale level from a previous run must be overwritten. The
        // call is a cheap no-op when the level is unchanged.
        AndruavCameraCapturer.setMemoryPressure(level);
        final boolean changed = level != m_level;
        if (changed) {
            m_level = level;
            Log.w(TAG, "memory level -> " + MemoryPressurePolicy.name(level));
            _apply_level(level);
        }
        final long now = android.os.SystemClock.elapsedRealtime();
        if (changed || now - m_last_detail_ms >= DETAIL_LOG_MS) {
            m_last_detail_ms = now;
            Log.i(TAG, _describe(info));
        }
    }

    /**
     * Shed/restore the AI modules on a level transition. Called from the
     * poll thread; every call is idempotent.
     */
    private void _apply_level(final int level) {
        if (m_stopped) {
            return;
        }
        if (level == MemoryPressurePolicy.LEVEL_CRITICAL) {
            _shed_modules();
        } else if (level == MemoryPressurePolicy.LEVEL_NORMAL) {
            _restore_modules();
        }
    }

    /**
     * Stop the AI bus consumers so their native heaps come back before
     * the kernel picks us. Only modules that were running are shed, so a
     * module the user had off is never resurrected on recovery.
     */
    private synchronized void _shed_modules() {
        final DeUnitSupervisor supervisor = DeUnitSupervisor.get();
        for (final DeUnitSupervisor.Module module : SHED_ORDER) {
            if (supervisor.getState(module) != DeUnitSupervisor.State.RUNNING) {
                continue;
            }
            Log.w(TAG, "memory critical - stopping " + module);
            if (!m_shed.contains(module)) {
                m_shed.add(module);
            }
            supervisor.stop(module);
        }
    }

    /** Restart exactly the modules this monitor shed, on recovery to NORMAL. */
    private synchronized void _restore_modules() {
        if (m_shed.isEmpty()) {
            return;
        }
        final DeUnitSupervisor supervisor = DeUnitSupervisor.get();
        for (final DeUnitSupervisor.Module module : new ArrayList<>(m_shed)) {
            // AN-0226: a module disabled while shed stays down - a
            // disabled module never restarts.
            if (!NativeUnitController.isModuleEnabled(m_context, module)) {
                continue;
            }
            Log.i(TAG, "memory recovered - restarting " + module);
            supervisor.start(module);
        }
        m_shed.clear();
    }

    // ----------------------------------------------------- sample detail

    /**
     * The one-line memory map (all values MB): system memory vs the
     * app's own split vs each :de_* module's RSS. Java heap from
     * Runtime, native heap from Debug, graphics from the PSS summary
     * (camera/encoder buffers land there), module heaps from
     * /proc/<pid>/status VmRSS.
     */
    private String _describe(final ActivityManager.MemoryInfo info) {
        final Runtime rt = Runtime.getRuntime();
        final Debug.MemoryInfo own = new Debug.MemoryInfo();
        Debug.getMemoryInfo(own);
        final StringBuilder line = new StringBuilder(256);
        line.append("mem avail=").append(_mb(info.availMem))
                .append('/').append(_mb(info.totalMem))
                .append(" memAvail=").append(_mb(_mem_available_kb() * 1024L))
                .append(" thr=").append(_mb(info.threshold))
                .append(" low=").append(info.lowMemory ? 1 : 0)
                .append(" | app pss=").append(own.getTotalPss() / 1024)
                .append(" java=").append(_mb(rt.totalMemory() - rt.freeMemory()))
                .append('/').append(_mb(rt.maxMemory()))
                .append(" native=").append(_mb(Debug.getNativeHeapAllocatedSize()))
                .append(" gfx=").append(_stat_mb(own, "summary.graphics"));
        final DeUnitSupervisor supervisor = DeUnitSupervisor.get();
        for (final DeUnitSupervisor.Module module : DeUnitSupervisor.Module.values()) {
            final long rss = _vm_rss_kb(supervisor.getPid(module));
            line.append(' ').append(module.name().toLowerCase())
                    .append('=').append(rss < 0 ? -1 : rss / 1024);
        }
        return line.toString();
    }

    /** VmRSS kB of a pid from /proc/<pid>/status; -1 when unreadable. */
    private static long _vm_rss_kb(final int pid) {
        if (pid <= 0) {
            return -1;
        }
        try (BufferedReader reader =
                     new BufferedReader(new FileReader("/proc/" + pid + "/status"))) {
            String line;
            while ((line = reader.readLine()) != null) {
                if (line.startsWith("VmRSS:")) {
                    return _kb_value(line);
                }
            }
        } catch (Exception ignored) {
        }
        return -1;
    }

    /** MemAvailable kB from /proc/meminfo; -1 when unreadable. */
    private static long _mem_available_kb() {
        try (BufferedReader reader = new BufferedReader(new FileReader("/proc/meminfo"))) {
            String line;
            while ((line = reader.readLine()) != null) {
                if (line.startsWith("MemAvailable:")) {
                    return _kb_value(line);
                }
            }
        } catch (Exception ignored) {
        }
        return -1;
    }

    /** "Name: 123 kB" -> 123; -1 on a bad line. */
    private static long _kb_value(final String line) {
        try {
            final String[] parts = line.trim().split("\\s+");
            return parts.length >= 2 ? Long.parseLong(parts[1]) : -1;
        } catch (NumberFormatException e) {
            return -1;
        }
    }

    /** A summary.* PSS stat (kB) as an MB string, "?" when absent. */
    private static String _stat_mb(final Debug.MemoryInfo info, final String key) {
        try {
            final String value = info.getMemoryStat(key);
            return value != null ? String.valueOf(Long.parseLong(value) / 1024) : "?";
        } catch (Exception e) {
            return "?";
        }
    }

    private static long _mb(final long bytes) {
        return bytes < 0 ? -1 : bytes / (1024 * 1024);
    }
}
