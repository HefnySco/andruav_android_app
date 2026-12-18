package ap.andruavmiddlelibrary.webrtc.camera;

import android.graphics.Bitmap;
import android.graphics.Matrix;
import android.opengl.EGL14;
import android.opengl.GLES20;
import android.opengl.GLUtils;

import org.webrtc.GlRectDrawer;
import org.webrtc.GlShader;
import org.webrtc.GlTextureFrameBuffer;
import org.webrtc.GlUtil;
import org.webrtc.Logging;
import org.webrtc.TextureBufferImpl;
import org.webrtc.VideoFrame;
import org.webrtc.VideoFrameDrawer;

import java.nio.FloatBuffer;
import java.util.List;

/**
 * Burns OverlayShapeStore shapes into the texture-frame WebRTC path, the
 * de_camera role for Android: the source frame is rendered into an
 * offscreen framebuffer, the shapes are drawn on a Canvas, uploaded as a
 * texture and composited on top, and the result is handed downstream as a
 * new VideoFrame - the encoder and the remote GCS see the drawn box while
 * the frame bus keeps clean pixels.
 *
 * A small ring of framebuffers is kept because downstream (adaptation,
 * encoder) may hold a produced frame past the next capture; a slot is
 * reused only after its frame was released. Runs on the SurfaceTextureHelper
 * thread where the shared EGL context is current; when it is not, or no
 * slot is free, the source frame passes through untouched.
 */
public final class OverlayGlComposer {

    private static final String TAG = "OverlayGlComposer";
    private static final int SLOT_COUNT = 4;

    private static final String OVERLAY_VERTEX_SHADER =
            "attribute vec4 a_pos;\n" +
            "attribute vec2 a_tex;\n" +
            "varying vec2 v_tex;\n" +
            "void main() {\n" +
            "  gl_Position = a_pos;\n" +
            "  v_tex = a_tex;\n" +
            "}\n";

    private static final String OVERLAY_FRAGMENT_SHADER =
            "precision mediump float;\n" +
            "varying vec2 v_tex;\n" +
            "uniform sampler2D u_tex;\n" +
            "void main() {\n" +
            "  gl_FragColor = texture2D(u_tex, v_tex);\n" +
            "}\n";

    // Fullscreen quad; bitmap row 0 lands on texture v=0, so v is flipped
    // to keep the overlay upright.
    private static final float[] QUAD = {
            -1f, -1f, 0f, 1f,
             1f, -1f, 1f, 1f,
            -1f,  1f, 0f, 0f,
             1f,  1f, 1f, 0f,
    };

    private static final class Slot {
        GlTextureFrameBuffer frameBuffer;
        boolean busy;
    }

    private final Slot[] m_slots = new Slot[SLOT_COUNT];
    private VideoFrameDrawer m_frame_drawer;
    private GlRectDrawer m_frame_drawer_target;
    private GlShader m_overlay_shader;
    private int m_overlay_texture = -1;
    private Bitmap m_overlay_bitmap;
    private FloatBuffer m_quad;
    private boolean m_gl_failed;

    /** True once an EGL context problem was hit; the caller stops asking. */
    public boolean isFailed() {
        return m_gl_failed;
    }

    /**
     * Renders source + the shapes into a produced VideoFrame, or null when
     * compositing is impossible this frame (no EGL, no free slot) - the
     * caller then forwards the source unchanged. Call on the
     * SurfaceTextureHelper thread.
     */
    public VideoFrame compose(final VideoFrame source,
                              final List<OverlayShapeStore.Shape> shapes) {
        if (m_gl_failed) {
            OverlayDiag.log("gl failed", "overlay off after an earlier GL error");
            return null;
        }
        if (!(source.getBuffer() instanceof TextureBufferImpl)) {
            OverlayDiag.log("not texture", "buffer " + source.getBuffer().getClass().getName());
            return null;
        }
        if (EGL14.eglGetCurrentContext() == EGL14.EGL_NO_CONTEXT) {
            Logging.w(TAG, "no current EGL context - overlay off");
            m_gl_failed = true;
            return null;
        }
        try {
            ensureGl();
            final TextureBufferImpl sourceBuffer = (TextureBufferImpl) source.getBuffer();
            final int width = sourceBuffer.getWidth();
            final int height = sourceBuffer.getHeight();
            final Slot slot = freeSlot();
            if (slot == null) {
                OverlayDiag.log("no free slot", "all " + SLOT_COUNT + " slots held downstream");
                return null; // downstream holds every slot - skip, don't stall
            }
            slot.frameBuffer.setSize(width, height);
            GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, slot.frameBuffer.getFrameBufferId());
            GLES20.glViewport(0, 0, width, height);
            GLES20.glClearColor(0f, 0f, 0f, 1f);
            GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT);
            m_frame_drawer.drawFrame(source, m_frame_drawer_target, null, 0, 0, width, height);
            drawOverlay(shapes, width, height);
            GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0);
            GlUtil.checkNoGLES2Error("OverlayGlComposer.compose");

            slot.busy = true;
            final TextureBufferImpl buffer = new TextureBufferImpl(width, height,
                    TextureBufferImpl.Type.RGB, slot.frameBuffer.getTextureId(),
                    new Matrix(), sourceBuffer.getToI420Handler(),
                    sourceBuffer.getYuvConverter(), () -> slot.busy = false);
            return new VideoFrame(buffer, source.getRotation(), source.getTimestampNs());
        } catch (RuntimeException e) {
            Logging.e(TAG, "compose failed - overlay off", e);
            m_gl_failed = true;
            return null;
        }
    }

    private void ensureGl() {
        if (m_frame_drawer == null) {
            m_frame_drawer = new VideoFrameDrawer();
            m_frame_drawer_target = new GlRectDrawer();
            m_overlay_shader = new GlShader(OVERLAY_VERTEX_SHADER, OVERLAY_FRAGMENT_SHADER);
            m_overlay_shader.useProgram();
            GLES20.glUniform1i(m_overlay_shader.getUniformLocation("u_tex"), 0);
            m_overlay_texture = GlUtil.generateTexture(GLES20.GL_TEXTURE_2D);
            m_quad = GlUtil.createFloatBuffer(QUAD);
            for (int i = 0; i < SLOT_COUNT; i++) {
                m_slots[i] = new Slot();
                m_slots[i].frameBuffer = new GlTextureFrameBuffer(GLES20.GL_RGBA);
            }
        }
    }

    private Slot freeSlot() {
        for (Slot slot : m_slots) {
            if (!slot.busy) return slot;
        }
        return null;
    }

    private void drawOverlay(final List<OverlayShapeStore.Shape> shapes,
                             final int width, final int height) {
        if (m_overlay_bitmap == null
                || m_overlay_bitmap.getWidth() != width
                || m_overlay_bitmap.getHeight() != height) {
            m_overlay_bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888);
        }
        m_overlay_bitmap.eraseColor(0);
        OverlayCanvasRenderer.render(shapes, m_overlay_bitmap);

        GLES20.glActiveTexture(GLES20.GL_TEXTURE0);
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, m_overlay_texture);
        GLUtils.texImage2D(GLES20.GL_TEXTURE_2D, 0, m_overlay_bitmap, 0);

        m_overlay_shader.useProgram();
        GLES20.glEnable(GLES20.GL_BLEND);
        GLES20.glBlendFunc(GLES20.GL_ONE, GLES20.GL_ONE_MINUS_SRC_ALPHA);
        final int pos = m_overlay_shader.getAttribLocation("a_pos");
        final int tex = m_overlay_shader.getAttribLocation("a_tex");
        m_quad.position(0);
        GLES20.glVertexAttribPointer(pos, 2, GLES20.GL_FLOAT, false, 16, m_quad);
        GLES20.glEnableVertexAttribArray(pos);
        m_quad.position(2);
        GLES20.glVertexAttribPointer(tex, 2, GLES20.GL_FLOAT, false, 16, m_quad);
        GLES20.glEnableVertexAttribArray(tex);
        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4);
        GLES20.glDisableVertexAttribArray(pos);
        GLES20.glDisableVertexAttribArray(tex);
        GLES20.glDisable(GLES20.GL_BLEND);
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, 0);
    }

    /** Frees GL objects; call on the camera thread while EGL is current. */
    public void release() {
        for (Slot slot : m_slots) {
            if (slot != null && slot.frameBuffer != null) {
                slot.frameBuffer.release();
                slot.frameBuffer = null;
            }
        }
        if (m_frame_drawer != null) {
            m_frame_drawer.release();
            m_frame_drawer = null;
        }
        if (m_frame_drawer_target != null) {
            m_frame_drawer_target.release();
            m_frame_drawer_target = null;
        }
        if (m_overlay_shader != null) {
            m_overlay_shader.release();
            m_overlay_shader = null;
        }
        if (m_overlay_texture >= 0) {
            GLES20.glDeleteTextures(1, new int[]{m_overlay_texture}, 0);
            m_overlay_texture = -1;
        }
        m_overlay_bitmap = null;
        m_gl_failed = false;
    }
}
