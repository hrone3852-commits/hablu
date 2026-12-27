package com.example.vr

import android.graphics.SurfaceTexture
import android.opengl.EGL14
import android.opengl.GLES11Ext
import android.opengl.GLES20
import android.opengl.GLSurfaceView
import android.opengl.Matrix
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.Surface
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.util.concurrent.atomic.AtomicBoolean
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.opengles.GL10

/**
 * Dual-lens OpenGL ES 2.0 renderer.
 *
 * In single-video mode, only ONE [SurfaceTexture] (`textureIdL`) is created and sampled twice
 * across the left and right eye viewports — so the hardware video decoder runs only ONCE.
 * In dual-video mode, the second [SurfaceTexture] (`textureIdR`) is created lazily on the GL
 * thread when needed, with instant zero-rebuffering eye swap.
 */
class VrVideoRenderer(
    private val displayDensity: Float,
    private val onRequestRender: () -> Unit,
    private val onLeftSurfaceReady: (surfaceL: Surface) -> Unit,
    private val onRightSurfaceReady: (surfaceR: Surface) -> Unit,
) : GLSurfaceView.Renderer {

    private data class RenderConfig(
        val zoom: Float = VrSettings.DEFAULT_ZOOM,
        val ipdDp: Float = VrSettings.DEFAULT_IPD,
        val vOffsetDp: Float = VrSettings.DEFAULT_V_OFFSET,
        val dualMode: Boolean = false,
        val eyesSwapped: Boolean = false,
        val leftReady: Boolean = false,
        val rightReady: Boolean = false,
        val leftWidth: Int = 0,
        val leftHeight: Int = 0,
        val rightWidth: Int = 0,
        val rightHeight: Int = 0,
    )

    @Volatile
    private var config = RenderConfig()

    private val mainHandler = Handler(Looper.getMainLooper())

    private var programId = 0
    private var aPositionLoc = 0
    private var aTexCoordLoc = 0
    private var uTexMatrixLoc = 0
    private var uScaleLoc = 0
    private var uOffsetLoc = 0
    private var uTextureLoc = 0

    private var textureIdL = 0
    private var textureIdR = 0

    private var surfaceTextureL: SurfaceTexture? = null
    private var surfaceTextureR: SurfaceTexture? = null
    private var surfaceL: Surface? = null
    private var surfaceR: Surface? = null

    private val frameAvailableL = AtomicBoolean(false)
    private val frameAvailableR = AtomicBoolean(false)
    private var hasFrameL = false
    private var hasFrameR = false

    private val stMatrixL = FloatArray(16).also { Matrix.setIdentityM(it, 0) }
    private val stMatrixR = FloatArray(16).also { Matrix.setIdentityM(it, 0) }

    private var surfaceWidth = 1
    private var surfaceHeight = 1

    private val vertexBuffer: FloatBuffer = ByteBuffer
        .allocateDirect(QUAD_VERTICES.size * 4)
        .order(ByteOrder.nativeOrder())
        .asFloatBuffer()
        .apply {
            put(QUAD_VERTICES)
            position(0)
        }

    private val texCoordBuffer: FloatBuffer = ByteBuffer
        .allocateDirect(QUAD_TEX_COORDS.size * 4)
        .order(ByteOrder.nativeOrder())
        .asFloatBuffer()
        .apply {
            put(QUAD_TEX_COORDS)
            position(0)
        }

    fun updateState(
        settings: VrSettings,
        dualMode: Boolean,
        eyesSwapped: Boolean,
        leftVideo: VideoSlotState,
        rightVideo: VideoSlotState,
    ) {
        config = RenderConfig(
            zoom = settings.zoom,
            ipdDp = settings.ipd,
            vOffsetDp = settings.vOffset,
            dualMode = dualMode,
            eyesSwapped = eyesSwapped,
            leftReady = leftVideo.isReady,
            rightReady = rightVideo.isReady,
            leftWidth = leftVideo.width,
            leftHeight = leftVideo.height,
            rightWidth = rightVideo.width,
            rightHeight = rightVideo.height,
        )
        onRequestRender()
    }

    fun resetFrameFlags(clearLeft: Boolean, clearRight: Boolean) {
        if (clearLeft) {
            hasFrameL = false
            frameAvailableL.set(false)
        }
        if (clearRight) {
            hasFrameR = false
            frameAvailableR.set(false)
        }
        onRequestRender()
    }

    override fun onSurfaceCreated(gl: GL10?, eglConfig: EGLConfig?) {
        GLES20.glClearColor(0f, 0f, 0f, 1f)
        GLES20.glDisable(GLES20.GL_DEPTH_TEST)

        programId = createProgram(VERTEX_SHADER, FRAGMENT_SHADER)
        aPositionLoc = GLES20.glGetAttribLocation(programId, "aPosition")
        aTexCoordLoc = GLES20.glGetAttribLocation(programId, "aTexCoord")
        uTexMatrixLoc = GLES20.glGetUniformLocation(programId, "uTexMatrix")
        uScaleLoc = GLES20.glGetUniformLocation(programId, "uScale")
        uOffsetLoc = GLES20.glGetUniformLocation(programId, "uOffset")
        uTextureLoc = GLES20.glGetUniformLocation(programId, "uTexture")

        releaseSurfaces()

        hasFrameL = false
        hasFrameR = false
        frameAvailableL.set(false)
        frameAvailableR.set(false)

        ensureLeftSurface()
        if (config.dualMode) {
            ensureRightSurface()
        }
    }

    private fun hasActiveEglContext(): Boolean {
        return EGL14.eglGetCurrentContext() != EGL14.EGL_NO_CONTEXT
    }

    private fun ensureLeftSurface() {
        if (surfaceL != null && surfaceL!!.isValid) return
        if (!hasActiveEglContext()) return

        val texIds = IntArray(1)
        GLES20.glGenTextures(1, texIds, 0)
        textureIdL = texIds[0]
        configureExternalTexture(textureIdL)

        val stL = SurfaceTexture(textureIdL).apply {
            setOnFrameAvailableListener {
                frameAvailableL.set(true)
                onRequestRender()
            }
        }
        surfaceTextureL = stL
        val sL = Surface(stL)
        surfaceL = sL
        mainHandler.post { onLeftSurfaceReady(sL) }
    }

    private fun ensureRightSurface() {
        if (surfaceR != null && surfaceR!!.isValid) return
        if (!hasActiveEglContext()) return

        val texIds = IntArray(1)
        GLES20.glGenTextures(1, texIds, 0)
        textureIdR = texIds[0]
        configureExternalTexture(textureIdR)

        val stR = SurfaceTexture(textureIdR).apply {
            setOnFrameAvailableListener {
                frameAvailableR.set(true)
                onRequestRender()
            }
        }
        surfaceTextureR = stR
        val sR = Surface(stR)
        surfaceR = sR
        mainHandler.post { onRightSurfaceReady(sR) }
    }

    override fun onSurfaceChanged(gl: GL10?, width: Int, height: Int) {
        surfaceWidth = width.coerceAtLeast(1)
        surfaceHeight = height.coerceAtLeast(1)
        onRequestRender()
    }

    override fun onDrawFrame(gl: GL10?) {
        val current = config

        // Lazily create right-eye SurfaceTexture only when dual-video mode is active
        if (current.dualMode) {
            ensureRightSurface()
        }

        if (frameAvailableL.compareAndSet(true, false)) {
            surfaceTextureL?.let { st ->
                runCatching {
                    st.updateTexImage()
                    st.getTransformMatrix(stMatrixL)
                    hasFrameL = true
                }.onFailure {
                    Log.w(TAG, "Left SurfaceTexture update failed", it)
                }
            }
        }
        if (current.dualMode && frameAvailableR.compareAndSet(true, false)) {
            surfaceTextureR?.let { st ->
                runCatching {
                    st.updateTexImage()
                    st.getTransformMatrix(stMatrixR)
                    hasFrameR = true
                }.onFailure {
                    Log.w(TAG, "Right SurfaceTexture update failed", it)
                }
            }
        }

        GLES20.glDisable(GLES20.GL_SCISSOR_TEST)
        GLES20.glViewport(0, 0, surfaceWidth, surfaceHeight)
        GLES20.glClearColor(0f, 0f, 0f, 1f)
        GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)

        if (programId == 0) return

        val halfW = (surfaceWidth / 2).coerceAtLeast(1)
        val rightW = (surfaceWidth - halfW).coerceAtLeast(1)

        val useRightForRightEye = current.dualMode
        val swap = current.dualMode && current.eyesSwapped

        // Left eye source
        val leftSrcIsR = swap
        val leftTexId = if (leftSrcIsR) textureIdR else textureIdL
        val leftMatrix = if (leftSrcIsR) stMatrixR else stMatrixL
        val leftHasFrame = if (leftSrcIsR) hasFrameR && current.rightReady else hasFrameL && current.leftReady
        val leftVidW = if (leftSrcIsR) current.rightWidth else current.leftWidth
        val leftVidH = if (leftSrcIsR) current.rightHeight else current.leftHeight

        // Right eye source
        val rightSrcIsR = if (useRightForRightEye) !swap else false
        val rightTexId = if (rightSrcIsR) textureIdR else textureIdL
        val rightMatrix = if (rightSrcIsR) stMatrixR else stMatrixL
        val rightHasFrame = if (rightSrcIsR) hasFrameR && current.rightReady else hasFrameL && current.leftReady
        val rightVidW = if (rightSrcIsR) current.rightWidth else current.leftWidth
        val rightVidH = if (rightSrcIsR) current.rightHeight else current.leftHeight

        GLES20.glEnable(GLES20.GL_SCISSOR_TEST)
        GLES20.glUseProgram(programId)

        GLES20.glEnableVertexAttribArray(aPositionLoc)
        GLES20.glVertexAttribPointer(aPositionLoc, 2, GLES20.GL_FLOAT, false, 0, vertexBuffer)
        GLES20.glEnableVertexAttribArray(aTexCoordLoc)
        GLES20.glVertexAttribPointer(aTexCoordLoc, 2, GLES20.GL_FLOAT, false, 0, texCoordBuffer)

        // Draw LEFT eye
        if (leftHasFrame && leftTexId != 0) {
            drawEye(
                vx = 0,
                vy = 0,
                vw = halfW,
                vh = surfaceHeight,
                texId = leftTexId,
                stMatrix = leftMatrix,
                videoW = leftVidW,
                videoH = leftVidH,
                eyeSign = -1f,
                zoom = current.zoom,
                ipdDp = current.ipdDp,
                vOffsetDp = current.vOffsetDp,
            )
        }

        // Draw RIGHT eye
        if (rightHasFrame && rightTexId != 0) {
            drawEye(
                vx = halfW,
                vy = 0,
                vw = rightW,
                vh = surfaceHeight,
                texId = rightTexId,
                stMatrix = rightMatrix,
                videoW = rightVidW,
                videoH = rightVidH,
                eyeSign = 1f,
                zoom = current.zoom,
                ipdDp = current.ipdDp,
                vOffsetDp = current.vOffsetDp,
            )
        }

        GLES20.glDisableVertexAttribArray(aPositionLoc)
        GLES20.glDisableVertexAttribArray(aTexCoordLoc)
        GLES20.glDisable(GLES20.GL_SCISSOR_TEST)
    }

    private fun drawEye(
        vx: Int,
        vy: Int,
        vw: Int,
        vh: Int,
        texId: Int,
        stMatrix: FloatArray,
        videoW: Int,
        videoH: Int,
        eyeSign: Float,
        zoom: Float,
        ipdDp: Float,
        vOffsetDp: Float,
    ) {
        GLES20.glViewport(vx, vy, vw, vh)
        GLES20.glScissor(vx, vy, vw, vh)

        // Compute cover-fit scale in NDC relative to this eye's viewport
        val eyeAspect = vw.toFloat() / vh.coerceAtLeast(1).toFloat()
        val videoAspect = if (videoW > 0 && videoH > 0) {
            videoW.toFloat() / videoH.toFloat()
        } else {
            eyeAspect
        }

        val baseScaleX: Float
        val baseScaleY: Float
        if (videoAspect > eyeAspect) {
            baseScaleX = videoAspect / eyeAspect
            baseScaleY = 1f
        } else {
            baseScaleX = 1f
            baseScaleY = eyeAspect / videoAspect
        }

        val scaleX = baseScaleX * zoom
        val scaleY = baseScaleY * zoom

        // Translate in logical pixels (dp -> px) to match the Flutter Matrix4.translate feel
        val shiftXPx = eyeSign * ipdDp * displayDensity
        // Positive vOffset shifts image downward on screen, matching screen coordinates
        val shiftYPx = -vOffsetDp * displayDensity
        val offsetNdcX = (shiftXPx / vw.coerceAtLeast(1)) * 2f
        val offsetNdcY = (shiftYPx / vh.coerceAtLeast(1)) * 2f

        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, texId)
        GLES20.glUniform1i(uTextureLoc, 0)
        GLES20.glUniformMatrix4fv(uTexMatrixLoc, 1, false, stMatrix, 0)
        GLES20.glUniform2f(uScaleLoc, scaleX, scaleY)
        GLES20.glUniform2f(uOffsetLoc, offsetNdcX, offsetNdcY)

        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
    }

    fun releaseSurfaces() {
        surfaceL?.release()
        surfaceL = null
        surfaceR?.release()
        surfaceR = null
        surfaceTextureL?.setOnFrameAvailableListener(null)
        surfaceTextureL?.release()
        surfaceTextureL = null
        surfaceTextureR?.setOnFrameAvailableListener(null)
        surfaceTextureR?.release()
        surfaceTextureR = null
        if (textureIdL != 0 && hasActiveEglContext()) {
            GLES20.glDeleteTextures(1, intArrayOf(textureIdL), 0)
        }
        textureIdL = 0
        if (textureIdR != 0 && hasActiveEglContext()) {
            GLES20.glDeleteTextures(1, intArrayOf(textureIdR), 0)
        }
        textureIdR = 0
    }

    private fun configureExternalTexture(texId: Int) {
        GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, texId)
        GLES20.glTexParameteri(
            GLES11Ext.GL_TEXTURE_EXTERNAL_OES,
            GLES20.GL_TEXTURE_MIN_FILTER,
            GLES20.GL_LINEAR,
        )
        GLES20.glTexParameteri(
            GLES11Ext.GL_TEXTURE_EXTERNAL_OES,
            GLES20.GL_TEXTURE_MAG_FILTER,
            GLES20.GL_LINEAR,
        )
        GLES20.glTexParameteri(
            GLES11Ext.GL_TEXTURE_EXTERNAL_OES,
            GLES20.GL_TEXTURE_WRAP_S,
            GLES20.GL_CLAMP_TO_EDGE,
        )
        GLES20.glTexParameteri(
            GLES11Ext.GL_TEXTURE_EXTERNAL_OES,
            GLES20.GL_TEXTURE_WRAP_T,
            GLES20.GL_CLAMP_TO_EDGE,
        )
    }

    private fun createProgram(vertexSrc: String, fragmentSrc: String): Int {
        val vs = compileShader(GLES20.GL_VERTEX_SHADER, vertexSrc)
        val fs = compileShader(GLES20.GL_FRAGMENT_SHADER, fragmentSrc)
        val program = GLES20.glCreateProgram()
        GLES20.glAttachShader(program, vs)
        GLES20.glAttachShader(program, fs)
        GLES20.glLinkProgram(program)
        val linked = IntArray(1)
        GLES20.glGetProgramiv(program, GLES20.GL_LINK_STATUS, linked, 0)
        if (linked[0] == 0) {
            Log.e(TAG, "Program link failed: ${GLES20.glGetProgramInfoLog(program)}")
            GLES20.glDeleteProgram(program)
            return 0
        }
        GLES20.glDeleteShader(vs)
        GLES20.glDeleteShader(fs)
        return program
    }

    private fun compileShader(type: Int, src: String): Int {
        val shader = GLES20.glCreateShader(type)
        GLES20.glShaderSource(shader, src)
        GLES20.glCompileShader(shader)
        val compiled = IntArray(1)
        GLES20.glGetShaderiv(shader, GLES20.GL_COMPILE_STATUS, compiled, 0)
        if (compiled[0] == 0) {
            Log.e(TAG, "Shader compile failed: ${GLES20.glGetShaderInfoLog(shader)}")
        }
        return shader
    }

    companion object {
        private const val TAG = "VrVideoRenderer"

        private val QUAD_VERTICES = floatArrayOf(
            -1f, -1f,
             1f, -1f,
            -1f,  1f,
             1f,  1f,
        )

        private val QUAD_TEX_COORDS = floatArrayOf(
            0f, 0f,
            1f, 0f,
            0f, 1f,
            1f, 1f,
        )

        private const val VERTEX_SHADER = """
            attribute vec2 aPosition;
            attribute vec2 aTexCoord;
            uniform mat4 uTexMatrix;
            uniform vec2 uScale;
            uniform vec2 uOffset;
            varying vec2 vTexCoord;
            void main() {
                vec2 pos = aPosition * uScale + uOffset;
                gl_Position = vec4(pos, 0.0, 1.0);
                vTexCoord = (uTexMatrix * vec4(aTexCoord, 0.0, 1.0)).xy;
            }
        """

        private const val FRAGMENT_SHADER = """
            #extension GL_OES_EGL_image_external : require
            precision mediump float;
            varying vec2 vTexCoord;
            uniform samplerExternalOES uTexture;
            void main() {
                gl_FragColor = texture2D(uTexture, vTexCoord);
            }
        """
    }
}
