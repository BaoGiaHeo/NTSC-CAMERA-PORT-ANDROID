package com.ntsc.camera

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.SurfaceTexture
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.EGLContext
import android.opengl.EGLDisplay
import android.opengl.EGLExt
import android.opengl.EGLSurface
import android.opengl.GLES11Ext
import android.opengl.GLES20
import android.opengl.GLUtils
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import android.util.Size
import android.view.Surface
import androidx.camera.core.SurfaceOutput
import androidx.camera.core.SurfaceProcessor
import androidx.camera.core.SurfaceRequest
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.util.concurrent.Executor

/**
 * Real-time VHS / NTSC look for the CameraX preview AND the recorded MP4.
 *
 * Every camera frame goes through one GLES2 fragment shader that
 *  1. composites the OSD bitmap onto the frame (so the OSD is smeared by the tape too),
 *  2. converts to YIQ, band-limits luma, adds ringing halos, heavily smears chroma and shifts it right,
 *  3. adds per-line jitter, interlace comb, tracking band, head-switching noise, chroma/luma noise and snow.
 *
 * It is a GPU approximation of what ntsc-rs does (the full ntsc-rs processor is still used for still photos).
 */
class VhsSurfaceProcessor(
    /** 0..1, 0 = effect off (OSD is still composited). */
    private val strength: () -> Float,
    /** VHS preset: stronger tracking / head-switching / snow. */
    private val heavy: () -> Boolean,
    private val night: () -> Boolean,
    /** Changes whenever the OSD picture has to be redrawn. -1 = OSD disabled. */
    private val osdKey: () -> Long,
    private val drawOsd: (Canvas, Int, Int) -> Unit,
    /** Normalized ntsc-rs-inspired controls: tracking, composite noise, chroma noise, snow,
     * head switching, ringing, chroma smear, edge wave. */
    private val tuning: () -> FloatArray,
    private val onError: (Throwable) -> Unit
) : SurfaceProcessor, SurfaceTexture.OnFrameAvailableListener {

    private val thread = HandlerThread("NTSC-VHS-GL").apply { start() }
    private val handler = Handler(thread.looper)
    val executor: Executor = Executor { command -> handler.post(command) }

    @Volatile private var released = false
    private var errorReported = false

    // EGL / GL state (GL thread only)
    private var eglDisplay: EGLDisplay = EGL14.EGL_NO_DISPLAY
    private var eglContext: EGLContext = EGL14.EGL_NO_CONTEXT
    private var eglConfig: EGLConfig? = null
    private var pbuffer: EGLSurface = EGL14.EGL_NO_SURFACE
    private var glReady = false
    private var program = 0
    private var oesTexture = 0
    private var aPos = 0
    private var aUv = 0
    private var uCam = 0
    private var uOsd = 0
    private var uTex = 0
    private var uTime = 0
    private var uStrength = 0
    private var uHeavy = 0
    private var uNight = 0
    private var uHasOsd = 0
    private var uRes = 0
    private var uTracking = 0
    private var uCompositeNoise = 0
    private var uChromaNoise = 0
    private var uSnow = 0
    private var uHeadSwitch = 0
    private var uRinging = 0
    private var uChromaSmear = 0
    private var uEdgeWave = 0
    private var uBrightness = 0
    private var uContrast = 0
    private var uSaturation = 0
    private var uScanlines = 0
    private var uVignette = 0
    private var uRgbShift = 0

    private val posBuffer: FloatBuffer = floatBuffer(floatArrayOf(-1f, -1f, 1f, -1f, -1f, 1f, 1f, 1f))
    private val uvBuffer: FloatBuffer = floatBuffer(floatArrayOf(0f, 0f, 1f, 0f, 0f, 1f, 1f, 1f))

    private var inputTexture: SurfaceTexture? = null
    private val texMatrix = FloatArray(16)
    private val outMatrix = FloatArray(16)

    private class OutState(val eglSurface: EGLSurface, val size: Size) {
        var osdTexture = 0
        var bitmap: Bitmap? = null
        var lastKey = Long.MIN_VALUE
        var hasOsd = false
    }

    private val outputs = LinkedHashMap<SurfaceOutput, OutState>()

    // ---------------------------------------------------------------- SurfaceProcessor

    override fun onInputSurface(request: SurfaceRequest) {
        if (released) {
            request.willNotProvideSurface()
            return
        }
        try {
            ensureGl()
            makeCurrent(pbuffer)
            val size = request.resolution
            val texture = SurfaceTexture(oesTexture)
            texture.setDefaultBufferSize(size.width, size.height)
            val surface = Surface(texture)
            inputTexture = texture
            texture.setOnFrameAvailableListener(this, handler)
            request.provideSurface(surface, executor) { _ ->
                try { texture.setOnFrameAvailableListener(null) } catch (_: Throwable) {}
                if (inputTexture === texture) inputTexture = null
                try { texture.release() } catch (_: Throwable) {}
                try { surface.release() } catch (_: Throwable) {}
            }
        } catch (t: Throwable) {
            report(t)
            request.willNotProvideSurface()
        }
    }

    override fun onOutputSurface(output: SurfaceOutput) {
        if (released) {
            output.close()
            return
        }
        try {
            ensureGl()
            makeCurrent(pbuffer)
            val surface = output.getSurface(executor) { _ ->
                removeOutput(output)
                output.close()
            }
            val eglSurface = EGL14.eglCreateWindowSurface(
                eglDisplay, eglConfig, surface, intArrayOf(EGL14.EGL_NONE), 0
            )
            if (eglSurface == null || eglSurface == EGL14.EGL_NO_SURFACE) throw IllegalStateException("eglCreateWindowSurface failed")
            val state = OutState(eglSurface, output.size)
            val tex = IntArray(1)
            GLES20.glGenTextures(1, tex, 0)
            state.osdTexture = tex[0]
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, state.osdTexture)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
            outputs[output] = state
            uploadOsd(state, force = true)
        } catch (t: Throwable) {
            report(t)
            output.close()
        }
    }

    // ---------------------------------------------------------------- frames

    override fun onFrameAvailable(surfaceTexture: SurfaceTexture) {
        if (released) return
        try {
            makeCurrent(pbuffer)
            surfaceTexture.updateTexImage()
            if (outputs.isEmpty()) return
            surfaceTexture.getTransformMatrix(texMatrix)
            val timestamp = surfaceTexture.timestamp
            val time = (SystemClock.elapsedRealtime() % 1_000_000L) / 1000f
            val s = if (strength() <= 0f) 0f else strength().coerceIn(0f, 1f)
            val isHeavy = heavy()
            val isNight = night()
            val controls = tuning().let { values ->
                FloatArray(14) { index -> (values.getOrNull(index) ?: if (index == 11 || index == 12 || index == 13) 0f else 0.5f).coerceIn(0f, 1f) }
            }
            for ((output, state) in outputs.entries.toList()) {
                makeCurrent(state.eglSurface)
                output.updateTransformMatrix(outMatrix, texMatrix)
                uploadOsd(state, force = false)
                drawFrame(state, time, s, isHeavy, isNight, controls)
                EGLExt.eglPresentationTimeANDROID(eglDisplay, state.eglSurface, timestamp)
                EGL14.eglSwapBuffers(eglDisplay, state.eglSurface)
            }
        } catch (t: Throwable) {
            report(t)
        }
    }

    private fun drawFrame(state: OutState, time: Float, s: Float, isHeavy: Boolean, isNight: Boolean, controls: FloatArray) {
        GLES20.glViewport(0, 0, state.size.width, state.size.height)
        GLES20.glClearColor(0f, 0f, 0f, 1f)
        GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)
        GLES20.glUseProgram(program)

        GLES20.glEnableVertexAttribArray(aPos)
        GLES20.glVertexAttribPointer(aPos, 2, GLES20.GL_FLOAT, false, 0, posBuffer)
        GLES20.glEnableVertexAttribArray(aUv)
        GLES20.glVertexAttribPointer(aUv, 2, GLES20.GL_FLOAT, false, 0, uvBuffer)

        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, oesTexture)
        GLES20.glUniform1i(uCam, 0)
        GLES20.glActiveTexture(GLES20.GL_TEXTURE1)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, state.osdTexture)
        GLES20.glUniform1i(uOsd, 1)

        GLES20.glUniformMatrix4fv(uTex, 1, false, outMatrix, 0)
        GLES20.glUniform1f(uTime, time)
        GLES20.glUniform1f(uStrength, s)
        GLES20.glUniform1f(uHeavy, if (isHeavy) 1f else 0f)
        GLES20.glUniform1f(uNight, if (isNight) 1f else 0f)
        GLES20.glUniform1f(uHasOsd, if (state.hasOsd) 1f else 0f)
        GLES20.glUniform2f(uRes, state.size.width.toFloat(), state.size.height.toFloat())
        GLES20.glUniform1f(uTracking, controls[0])
        GLES20.glUniform1f(uCompositeNoise, controls[1])
        GLES20.glUniform1f(uChromaNoise, controls[2])
        GLES20.glUniform1f(uSnow, controls[3])
        GLES20.glUniform1f(uHeadSwitch, controls[4])
        GLES20.glUniform1f(uRinging, controls[5])
        GLES20.glUniform1f(uChromaSmear, controls[6])
        GLES20.glUniform1f(uEdgeWave, controls[7])
        GLES20.glUniform1f(uBrightness, controls[8])
        GLES20.glUniform1f(uContrast, controls[9])
        GLES20.glUniform1f(uSaturation, controls[10])
        GLES20.glUniform1f(uScanlines, controls[11])
        GLES20.glUniform1f(uVignette, controls[12])
        GLES20.glUniform1f(uRgbShift, controls[13])

        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
        GLES20.glDisableVertexAttribArray(aPos)
        GLES20.glDisableVertexAttribArray(aUv)
    }

    private fun uploadOsd(state: OutState, force: Boolean) {
        val key = osdKey()
        if (!force && key == state.lastKey) return
        state.lastKey = key
        val w = state.size.width
        val h = state.size.height
        if (key == -1L || w <= 0 || h <= 0) {
            state.hasOsd = false
            return
        }
        val bitmap = state.bitmap ?: Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).also { state.bitmap = it }
        bitmap.eraseColor(Color.TRANSPARENT)
        drawOsd(Canvas(bitmap), w, h)
        GLES20.glActiveTexture(GLES20.GL_TEXTURE1)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, state.osdTexture)
        GLUtils.texImage2D(GLES20.GL_TEXTURE_2D, 0, bitmap, 0)
        state.hasOsd = true
    }

    // ---------------------------------------------------------------- lifecycle

    private fun removeOutput(output: SurfaceOutput) {
        val state = outputs.remove(output) ?: return
        try {
            makeCurrent(pbuffer)
            if (state.osdTexture != 0) GLES20.glDeleteTextures(1, intArrayOf(state.osdTexture), 0)
            EGL14.eglDestroySurface(eglDisplay, state.eglSurface)
        } catch (_: Throwable) {}
        state.bitmap?.recycle()
        state.bitmap = null
    }

    fun release() {
        if (released) return
        released = true
        handler.post {
            try {
                for (output in outputs.keys.toList()) {
                    removeOutput(output)
                    try { output.close() } catch (_: Throwable) {}
                }
                inputTexture?.let { try { it.setOnFrameAvailableListener(null); it.release() } catch (_: Throwable) {} }
                inputTexture = null
                if (glReady) {
                    makeCurrent(pbuffer)
                    if (program != 0) GLES20.glDeleteProgram(program)
                    if (oesTexture != 0) GLES20.glDeleteTextures(1, intArrayOf(oesTexture), 0)
                    EGL14.eglMakeCurrent(eglDisplay, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
                    EGL14.eglDestroySurface(eglDisplay, pbuffer)
                    EGL14.eglDestroyContext(eglDisplay, eglContext)
                    EGL14.eglTerminate(eglDisplay)
                    glReady = false
                }
            } catch (_: Throwable) {}
        }
        // CameraX may still deliver close callbacks right after unbind: keep the thread alive briefly.
        handler.postDelayed({ thread.quitSafely() }, 1500L)
    }

    private fun report(t: Throwable) {
        if (errorReported) return
        errorReported = true
        try { onError(t) } catch (_: Throwable) {}
    }

    // ---------------------------------------------------------------- GL setup

    private fun ensureGl() {
        if (glReady) return
        eglDisplay = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
        check(eglDisplay != EGL14.EGL_NO_DISPLAY) { "No EGL display" }
        val version = IntArray(2)
        check(EGL14.eglInitialize(eglDisplay, version, 0, version, 1)) { "eglInitialize failed" }
        val attribs = intArrayOf(
            EGL14.EGL_RED_SIZE, 8, EGL14.EGL_GREEN_SIZE, 8, EGL14.EGL_BLUE_SIZE, 8, EGL14.EGL_ALPHA_SIZE, 8,
            EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT,
            EGLExt.EGL_RECORDABLE_ANDROID, 1,
            EGL14.EGL_NONE
        )
        val configs = arrayOfNulls<EGLConfig>(1)
        val count = IntArray(1)
        check(EGL14.eglChooseConfig(eglDisplay, attribs, 0, configs, 0, 1, count, 0) && count[0] > 0) { "No EGL config" }
        eglConfig = configs[0]
        eglContext = EGL14.eglCreateContext(
            eglDisplay, eglConfig, EGL14.EGL_NO_CONTEXT,
            intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 2, EGL14.EGL_NONE), 0
        )
        check(eglContext != EGL14.EGL_NO_CONTEXT) { "eglCreateContext failed" }
        pbuffer = EGL14.eglCreatePbufferSurface(
            eglDisplay, eglConfig, intArrayOf(EGL14.EGL_WIDTH, 1, EGL14.EGL_HEIGHT, 1, EGL14.EGL_NONE), 0
        )
        makeCurrent(pbuffer)

        program = buildProgram(VERTEX_SHADER, FRAGMENT_SHADER)
        aPos = GLES20.glGetAttribLocation(program, "aPos")
        aUv = GLES20.glGetAttribLocation(program, "aUv")
        uCam = GLES20.glGetUniformLocation(program, "uCam")
        uOsd = GLES20.glGetUniformLocation(program, "uOsd")
        uTex = GLES20.glGetUniformLocation(program, "uTex")
        uTime = GLES20.glGetUniformLocation(program, "uTime")
        uStrength = GLES20.glGetUniformLocation(program, "uStrength")
        uHeavy = GLES20.glGetUniformLocation(program, "uHeavy")
        uNight = GLES20.glGetUniformLocation(program, "uNight")
        uHasOsd = GLES20.glGetUniformLocation(program, "uHasOsd")
        uRes = GLES20.glGetUniformLocation(program, "uRes")
        uTracking = GLES20.glGetUniformLocation(program, "uTracking")
        uCompositeNoise = GLES20.glGetUniformLocation(program, "uCompositeNoise")
        uChromaNoise = GLES20.glGetUniformLocation(program, "uChromaNoise")
        uSnow = GLES20.glGetUniformLocation(program, "uSnow")
        uHeadSwitch = GLES20.glGetUniformLocation(program, "uHeadSwitch")
        uRinging = GLES20.glGetUniformLocation(program, "uRinging")
        uChromaSmear = GLES20.glGetUniformLocation(program, "uChromaSmear")
        uEdgeWave = GLES20.glGetUniformLocation(program, "uEdgeWave")
        uBrightness = GLES20.glGetUniformLocation(program, "uBrightness")
        uContrast = GLES20.glGetUniformLocation(program, "uContrast")
        uSaturation = GLES20.glGetUniformLocation(program, "uSaturation")
        uScanlines = GLES20.glGetUniformLocation(program, "uScanlines")
        uVignette = GLES20.glGetUniformLocation(program, "uVignette")
        uRgbShift = GLES20.glGetUniformLocation(program, "uRgbShift")

        val tex = IntArray(1)
        GLES20.glGenTextures(1, tex, 0)
        oesTexture = tex[0]
        GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, oesTexture)
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
        glReady = true
    }

    private fun makeCurrent(surface: EGLSurface) {
        check(EGL14.eglMakeCurrent(eglDisplay, surface, surface, eglContext)) { "eglMakeCurrent failed" }
    }

    private fun buildProgram(vertex: String, fragment: String): Int {
        val vs = compile(GLES20.GL_VERTEX_SHADER, vertex)
        val fs = compile(GLES20.GL_FRAGMENT_SHADER, fragment)
        val program = GLES20.glCreateProgram()
        GLES20.glAttachShader(program, vs)
        GLES20.glAttachShader(program, fs)
        GLES20.glLinkProgram(program)
        val status = IntArray(1)
        GLES20.glGetProgramiv(program, GLES20.GL_LINK_STATUS, status, 0)
        check(status[0] == GLES20.GL_TRUE) { "Shader link failed: " + GLES20.glGetProgramInfoLog(program) }
        GLES20.glDeleteShader(vs)
        GLES20.glDeleteShader(fs)
        return program
    }

    private fun compile(type: Int, source: String): Int {
        val shader = GLES20.glCreateShader(type)
        GLES20.glShaderSource(shader, source)
        GLES20.glCompileShader(shader)
        val status = IntArray(1)
        GLES20.glGetShaderiv(shader, GLES20.GL_COMPILE_STATUS, status, 0)
        check(status[0] == GLES20.GL_TRUE) { "Shader compile failed: " + GLES20.glGetShaderInfoLog(shader) }
        return shader
    }

    private companion object {
        fun floatBuffer(values: FloatArray): FloatBuffer =
            ByteBuffer.allocateDirect(values.size * 4).order(ByteOrder.nativeOrder()).asFloatBuffer().apply {
                put(values)
                position(0)
            }

        const val VERTEX_SHADER = """
attribute vec4 aPos;
attribute vec2 aUv;
varying vec2 vUv;
void main() {
    gl_Position = aPos;
    vUv = aUv;
}
"""

        const val FRAGMENT_SHADER = """
#extension GL_OES_EGL_image_external : require
precision highp float;
varying vec2 vUv;
uniform samplerExternalOES uCam;
uniform sampler2D uOsd;
uniform mat4 uTex;
uniform float uTime;
uniform float uStrength;
uniform float uHeavy;
uniform float uNight;
uniform float uHasOsd;
uniform vec2 uRes;
uniform float uTracking;
uniform float uCompositeNoise;
uniform float uChromaNoise;
uniform float uSnow;
uniform float uHeadSwitch;
uniform float uRinging;
uniform float uChromaSmear;
uniform float uEdgeWave;
uniform float uBrightness;
uniform float uContrast;
uniform float uSaturation;
uniform float uScanlines;
uniform float uVignette;
uniform float uRgbShift;

float hash(vec2 p) {
    vec3 p3 = fract(vec3(p.xyx) * 0.1031);
    p3 += dot(p3, p3.yzx + 33.33);
    return fract((p3.x + p3.y) * p3.z);
}

// camera frame + OSD (premultiplied) in output space; uv has y pointing up.
vec3 scene(vec2 uv) {
    vec2 u = clamp(uv, vec2(0.0015), vec2(0.9985));
    vec2 cuv = (uTex * vec4(u, 0.0, 1.0)).xy;
    vec3 c = texture2D(uCam, cuv).rgb;
    if (uHasOsd > 0.5) {
        vec4 o = texture2D(uOsd, vec2(u.x, 1.0 - u.y));
        c = c * (1.0 - o.a) + o.rgb;
    }
    return c;
}

vec3 toYiq(vec3 c) {
    return vec3(dot(c, vec3(0.299, 0.587, 0.114)),
                dot(c, vec3(0.596, -0.274, -0.322)),
                dot(c, vec3(0.211, -0.523, 0.312)));
}

vec3 fromYiq(vec3 q) {
    return vec3(q.x + 0.956 * q.y + 0.621 * q.z,
                q.x - 0.272 * q.y - 0.647 * q.z,
                q.x - 1.106 * q.y + 1.703 * q.z);
}

vec3 nightVision(vec3 c) {
    float y = dot(c, vec3(0.299, 0.587, 0.114));
    float lifted = clamp(sqrt(max(y, 0.0)) * 1.05, 0.0, 1.0);
    return mix(c, vec3(lifted * 0.24, lifted, lifted * 0.16), 0.88);
}

vec3 applyLook(vec3 c, vec2 uv) {
    float shift = uRgbShift * 0.006;
    if (shift > 0.0005) {
        c.r = scene(uv + vec2(shift, 0.0)).r;
        c.b = scene(uv - vec2(shift, 0.0)).b;
    }
    c += vec3((uBrightness - 0.5) * 0.55);
    c = (c - 0.5) * (0.55 + uContrast * 0.90) + 0.5;
    float y = dot(c, vec3(0.299, 0.587, 0.114));
    c = mix(vec3(y), c, uSaturation * 2.0);
    float scan = 1.0 - uScanlines * 0.20 * (0.5 + 0.5 * cos(6.2831853 * uv.y * 240.0));
    c *= scan;
    float d = distance(uv, vec2(0.5));
    c *= 1.0 - uVignette * smoothstep(0.25, 0.72, d) * 0.65;
    return clamp(c, 0.0, 1.0);
}

void main() {
    float s = uStrength;
    vec2 uv = vUv;

    if (s <= 0.001) {
        vec3 c0 = scene(uv);
        if (uNight > 0.5) c0 = nightVision(c0);
        gl_FragColor = vec4(applyLook(c0, uv), 1.0);
        return;
    }

    float t = mod(uTime, 997.0);
    float frame30 = floor(t * 30.0);
    float line = floor(uv.y * 480.0);     // virtual 480-line raster
    float field = mod(line, 2.0);

    // ---- horizontal timing errors (per line jitter, interlace comb, wobble) ----
    float jit = (hash(vec2(line, frame30)) - 0.5) * 0.0022 * s * uTracking;
    jit += (field - 0.5) * 0.0016 * s * uTracking * (0.6 + 0.4 * sin(t * 2.3));
    jit += 0.0018 * s * uTracking * sin(uv.y * 9.0 + t * 1.6);
    jit += sin(t * 2.0 + uv.y * 24.0) * 0.0035 * s * uEdgeWave;

    // head switching noise at the bottom of the frame
    float hs = smoothstep(0.075, 0.0, uv.y);
    jit += hs * (hash(vec2(line * 1.7, frame30 + 11.0)) - 0.5) * (0.035 + 0.045 * uHeavy) * s * uHeadSwitch;

    // slow rolling tracking band
    float bandPos = fract(t * 0.085);
    float bd = abs(uv.y - bandPos);
    float bandMask = smoothstep(0.03, 0.0, bd) * (0.35 + 0.65 * uHeavy) * uTracking;
    jit += bandMask * (hash(vec2(line, frame30 + 5.0)) - 0.5) * 0.03 * s;

    vec2 p = vec2(uv.x + jit, uv.y);

    // ---- luma: band-limited + ringing halo ----
    float lw = 0.0013 + 0.0017 * s;
    float yC = toYiq(scene(p)).x;
    float yL = toYiq(scene(p - vec2(lw, 0.0))).x;
    float yR = toYiq(scene(p + vec2(lw, 0.0))).x;
    float yBlur = yC * 0.42 + (yL + yR) * 0.29;
    float yW1 = toYiq(scene(p - vec2(lw * 4.0, 0.0))).x;
    float yW2 = toYiq(scene(p + vec2(lw * 4.0, 0.0))).x;
    float yWide = (yW1 + yW2) * 0.5;
    float y = yBlur + (yBlur - yWide) * (0.25 + 0.60 * s * uRinging);

    // ---- chroma: very low bandwidth, delayed to the right ----
    float cw = 0.0020 + 0.0100 * s * uChromaSmear;
    float cs = 0.0010 + 0.0060 * s * uChromaSmear;
    vec2 iq = vec2(0.0);
    float wsum = 0.0;
    for (int k = -3; k <= 3; k++) {
        float fk = float(k);
        float w = exp(-fk * fk * 0.20);
        vec3 q = toYiq(scene(p + vec2(fk * cw - cs, 0.0)));
        iq += q.yz * w;
        wsum += w;
    }
    iq /= wsum;
    iq *= 1.0 + 0.12 * s;

    // chroma noise (blocky, low frequency) + per line phase wobble
    float cx = floor(uv.x * 110.0);
    vec2 cn = vec2(hash(vec2(cx, line + frame30 * 7.0)), hash(vec2(cx + 31.0, line + frame30 * 7.0))) - 0.5;
    iq += cn * 0.22 * s * uChromaNoise;
    float ph = (hash(vec2(line, frame30 + 2.0)) - 0.5) * 0.10 * s;
    iq = vec2(iq.x * cos(ph) - iq.y * sin(ph), iq.x * sin(ph) + iq.y * cos(ph));

    // ---- luma noise, scanlines, snow, tracking snow ----
    vec2 g = floor(uv * vec2(640.0, 480.0));
    y += (hash(g + vec2(frame30 * 3.0, 17.0)) - 0.5) * 0.075 * s * uCompositeNoise;
    y *= 1.0 - 0.085 * s * (0.5 + 0.5 * cos(6.2831853 * uv.y * 240.0));
    float snow = step(0.9997 - 0.0012 * uSnow, hash(vec2(floor(uv.x * 320.0), line + frame30 * 13.0)));
    y += snow * 0.75 * s * uSnow;
    y += bandMask * (hash(g + vec2(frame30, 3.0)) - 0.35) * 0.45 * s * uTracking;
    y += hs * (hash(g + vec2(frame30, 9.0)) - 0.4) * 0.35 * s * uHeadSwitch;

    vec3 c = fromYiq(vec3(y, iq));

    // ---- tone: slightly crushed blacks / punchy highlights like a camcorder ----
    c = (c - 0.5) * (1.0 + 0.10 * s) + 0.5 + 0.015 * s;
    float luma = dot(c, vec3(0.299, 0.587, 0.114));
    c = mix(vec3(luma), c, 1.0 + 0.06 * s);
    if (uNight > 0.5) c = nightVision(c);
    gl_FragColor = vec4(applyLook(c, uv), 1.0);
}
"""
    }
}