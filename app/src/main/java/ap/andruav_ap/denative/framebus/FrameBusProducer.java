package ap.andruav_ap.denative.framebus;

import android.util.Log;

/**
 * JNI owner of the native frame-bus ring (AN-0197): a memfd ring in the
 * wire layout of droneengage_common de_framebus/frame_bus.hpp, served to
 * consumers on a Unix socket (FrameBusHello + SCM_RIGHTS fd handoff).
 * The C++ side lives in deNative/src/main/cpp/de_framebus.cpp
 * (libde_framebus).
 *
 * Consumers connect, map the ring and read the newest slot; up to 8 are
 * served at once so perceive and precland share the stream (D5). A
 * consumer may write one ASCII line on the socket after the handshake
 * ("profile=landing\n") - {@link #pollRequest()} hands it to Java.
 *
 * All methods are synchronized on this instance; writeFrame is called
 * on the camera thread at capture rate.
 */
public final class FrameBusProducer {

    private static final String TAG = "FrameBusProducer";

    /** Frame formats - wire ids from frame_bus.hpp. */
    public static final int FORMAT_NV21     = 1;
    public static final int FORMAT_GRAY8    = 2;
    public static final int FORMAT_YV12     = 3;
    public static final int FORMAT_RGBA8888 = 4;

    static {
        System.loadLibrary("de_framebus");
    }

    private long mHandle;

    /**
     * Create the ring and bind the socket. maxPayloadBytes is the ring's
     * per-slot capacity; larger frames are skipped (the seq gap is the
     * drop signal).
     */
    public synchronized boolean start(final String socketPath, final int slotCount,
                                      final int maxPayloadBytes) {
        if (mHandle != 0) {
            return true;
        }
        mHandle = nativeStart(socketPath, slotCount, maxPayloadBytes);
        if (mHandle == 0) {
            Log.e(TAG, "native start failed for " + socketPath);
            return false;
        }
        return true;
    }

    /**
     * Write one frame into the ring. tmCaptureUsec is CLOCK_MONOTONIC
     * microseconds (0 = stamped by native). Returns false when the
     * payload exceeded the ring capacity and was skipped.
     */
    public synchronized boolean writeFrame(final byte[] data, final int width, final int height,
                                           final int format, final int stride,
                                           final long tmCaptureUsec) {
        if (mHandle == 0) {
            return false;
        }
        return nativeWriteFrame(mHandle, data, data.length, width, height,
                format, stride, tmCaptureUsec) != 0;
    }

    /** One pending consumer request line, or null when none. */
    public synchronized String pollRequest() {
        if (mHandle == 0) {
            return null;
        }
        return nativePollRequest(mHandle);
    }

    /** Connected consumers right now. */
    public synchronized int clientCount() {
        if (mHandle == 0) {
            return 0;
        }
        return nativeClientCount(mHandle);
    }

    public synchronized boolean isRunning() {
        return mHandle != 0;
    }

    /** Close the socket (consumers see EOF), unmap and free the ring. */
    public synchronized void stop() {
        if (mHandle != 0) {
            nativeStop(mHandle);
            mHandle = 0;
        }
    }

    private native long nativeStart(String socketPath, int slotCount, int maxPayloadBytes);

    private native int nativeWriteFrame(long handle, byte[] data, int len,
                                        int width, int height, int format, int stride,
                                        long tmCaptureUsec);

    private native String nativePollRequest(long handle);

    private native int nativeClientCount(long handle);

    private native void nativeStop(long handle);
}
