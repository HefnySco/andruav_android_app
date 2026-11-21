package ap.andruav_ap.denative.framebus;

import android.media.Image;
import android.media.MediaCodec;
import android.media.MediaExtractor;
import android.media.MediaFormat;
import android.os.SystemClock;
import android.util.Log;

import java.io.IOException;
import java.nio.ByteBuffer;

import ap.andruavmiddlelibrary.webrtc.camera.Nv21Copy;

/**
 * Replay source (AN-0197): feeds a decoded MP4 into the frame-bus ring
 * instead of the camera - the emulator and SITL proof path (D2).
 * Decodes with MediaCodec in buffer mode (no Surface needed) and reads
 * each output buffer as a YUV_420_888 {@link Image}, then the same
 * Nv21Copy the camera path uses produces the NV21 payload.
 *
 * Playback loops the file. Pacing follows the buffers' presentation
 * timestamps by default; replay_fps in the config overrides with a
 * fixed rate. tm_capture is stamped at write time on the
 * CLOCK_MONOTONIC clock (SystemClock.elapsedRealtimeNanos).
 */
public final class ReplayFrameSource {

    private static final String TAG = "ReplayFrameSource";
    private static final long DEQUEUE_TIMEOUT_US = 10_000;

    private final FrameBusProducer mProducer;
    private final String mFile;
    private final int mFps;
    private final int mWidth;
    private final int mHeight;

    private volatile boolean mRunning;
    private Thread mThread;
    private byte[] mNv21;

    /**
     * @param fps pacing override, <=0 follows the file timestamps
     * @param width/height only used to pre-size the NV21 scratch buffer
     */
    public ReplayFrameSource(final FrameBusProducer producer, final String file,
                             final int fps, final int width, final int height) {
        mProducer = producer;
        mFile = file;
        mFps = fps;
        mWidth = width;
        mHeight = height;
    }

    public void start() {
        if (mThread != null) {
            return;
        }
        mRunning = true;
        mThread = new Thread(this::run, "de_frame_bus_replay");
        mThread.start();
    }

    public void stop() {
        mRunning = false;
        final Thread thread = mThread;
        mThread = null;
        if (thread != null) {
            thread.interrupt();
            try {
                thread.join(2000);
            } catch (InterruptedException ignored) {
                Thread.currentThread().interrupt();
            }
        }
    }

    private void run() {
        while (mRunning) {
            try {
                playOnce();
            } catch (Exception e) {
                if (!mRunning) {
                    return;
                }
                Log.e(TAG, "replay failed: " + e);
                // a missing/corrupt file retries after a pause instead of spinning
                sleepMs(2000);
            }
        }
    }

    private void playOnce() throws IOException {
        final MediaExtractor extractor = new MediaExtractor();
        extractor.setDataSource(mFile);
        int track = -1;
        MediaFormat format = null;
        for (int i = 0; i < extractor.getTrackCount(); ++i) {
            final MediaFormat candidate = extractor.getTrackFormat(i);
            final String mime = candidate.getString(MediaFormat.KEY_MIME);
            if (mime != null && mime.startsWith("video/")) {
                track = i;
                format = candidate;
                break;
            }
        }
        if (track < 0 || format == null) {
            extractor.release();
            throw new IOException("no video track in " + mFile);
        }
        extractor.selectTrack(track);
        final MediaCodec codec = MediaCodec.createDecoderByType(
                format.getString(MediaFormat.KEY_MIME));
        long firstPtsUs = -1;
        long firstWallUs = -1;
        long lastPtsUs = -1;
        try {
            codec.configure(format, null, null, 0);
            codec.start();
            final MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
            boolean inputDone = false;
            boolean outputDone = false;
            while (mRunning && !outputDone) {
                if (!inputDone) {
                    final int index = codec.dequeueInputBuffer(DEQUEUE_TIMEOUT_US);
                    if (index >= 0) {
                        final ByteBuffer buffer = codec.getInputBuffer(index);
                        final int size = buffer != null
                                ? extractor.readSampleData(buffer, 0) : -1;
                        if (size < 0) {
                            codec.queueInputBuffer(index, 0, 0, 0,
                                    MediaCodec.BUFFER_FLAG_END_OF_STREAM);
                            inputDone = true;
                        } else {
                            codec.queueInputBuffer(index, 0, size,
                                    extractor.getSampleTime(), 0);
                            extractor.advance();
                        }
                    }
                }
                final int outIndex = codec.dequeueOutputBuffer(info, DEQUEUE_TIMEOUT_US);
                if (outIndex >= 0) {
                    if ((info.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                        outputDone = true;
                    } else {
                        pace(info.presentationTimeUs,
                                firstPtsUs < 0 ? Long.MIN_VALUE : firstPtsUs,
                                firstWallUs < 0 ? Long.MIN_VALUE : firstWallUs);
                        if (firstPtsUs < 0) {
                            firstPtsUs = info.presentationTimeUs;
                            firstWallUs = SystemClock.elapsedRealtimeNanos() / 1000L;
                        }
                        lastPtsUs = info.presentationTimeUs;
                        writeImage(codec, outIndex);
                    }
                    codec.releaseOutputBuffer(outIndex, false);
                }
            }
        } finally {
            try {
                codec.stop();
            } catch (Exception ignored) {
            }
            codec.release();
            extractor.release();
        }
        if (mRunning) {
            Log.d(TAG, "replay loop done, pts to " + lastPtsUs + " us - restarting");
        }
    }

    /** Sleep so the frame lands near its file timestamp (or at replay_fps). */
    private void pace(final long ptsUs, final long firstPtsUs, final long firstWallUs) {
        final long targetMs;
        if (mFps > 0) {
            targetMs = 1000L / mFps;
            sleepMs(targetMs);
            return;
        }
        if (firstPtsUs == Long.MIN_VALUE || firstWallUs == Long.MIN_VALUE) {
            return;   // first frame goes out at once
        }
        final long wallNowUs = SystemClock.elapsedRealtimeNanos() / 1000L;
        final long dueUs = firstWallUs + (ptsUs - firstPtsUs);
        if (dueUs > wallNowUs) {
            sleepMs((dueUs - wallNowUs) / 1000L);
        }
    }

    private void writeImage(final MediaCodec codec, final int outIndex) {
        final Image image;
        try {
            image = codec.getOutputImage(outIndex);
        } catch (Exception e) {
            Log.w(TAG, "getOutputImage failed: " + e);
            return;
        }
        if (image == null) {
            return;
        }
        try {
            final int width = image.getWidth();
            final int height = image.getHeight();
            if (mNv21 == null || mNv21.length != Nv21Copy.nv21Length(width, height)) {
                mNv21 = new byte[Nv21Copy.nv21Length(width, height)];
            }
            final Image.Plane[] planes = image.getPlanes();
            Nv21Copy.copy(planes[0].getBuffer(), planes[0].getRowStride(),
                    planes[0].getPixelStride(),
                    planes[1].getBuffer(), planes[1].getRowStride(),
                    planes[1].getPixelStride(),
                    planes[2].getBuffer(), planes[2].getRowStride(),
                    planes[2].getPixelStride(),
                    width, height, mNv21);
            mProducer.writeFrame(mNv21, width, height,
                    FrameBusProducer.FORMAT_NV21, width,
                    SystemClock.elapsedRealtimeNanos() / 1000L);
        } finally {
            image.close();
        }
    }

    private void sleepMs(final long ms) {
        if (ms <= 0) {
            return;
        }
        try {
            Thread.sleep(ms);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
