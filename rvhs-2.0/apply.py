#!/usr/bin/env python3
"""RVHS 2.0.0: isolate frame buffers, move fisheye to GPU, repair Filter sheet and neutral low-light mode."""
from pathlib import Path

ROOT = Path.cwd()
APP = ROOT / "ntsc-android"
JAVA = APP / "app/src/main/java/com/ntscandroid/app"
MAIN = JAVA / "MainActivity.kt"
FRAME = JAVA / "VhsFrameProcessor.kt"
RENDERER = JAVA / "FrameRenderer.kt"
RECORDER = JAVA / "VideoRecorder.kt"
GLUTIL = JAVA / "GlUtil.kt"
GRADLE = APP / "app/build.gradle.kts"

for p in (MAIN, FRAME, RENDERER, RECORDER, GLUTIL, GRADLE):
    if not p.is_file():
        raise SystemExit("RVHS 2.0.0 source missing: " + str(p))

def once(src: str, old: str, new: str, label: str) -> str:
    if new in src:
        return src
    if old not in src:
        raise SystemExit("RVHS 2.0.0 patch point missing: " + label)
    return src.replace(old, new, 1)

def replace_function(src: str, signature: str, replacement: str, label: str) -> str:
    start = src.find(signature)
    if start < 0:
        raise SystemExit("RVHS 2.0.0 function missing: " + label)
    opening = src.find("{", start + len(signature))
    if opening < 0:
        raise SystemExit("RVHS 2.0.0 function body missing: " + label)
    depth = 0
    i = opening
    in_string = False
    in_char = False
    triple = False
    escaped = False
    line_comment = False
    block_comment = False
    while i < len(src):
        c = src[i]
        n = src[i + 1] if i + 1 < len(src) else ""
        if line_comment:
            if c == "\n":
                line_comment = False
            i += 1
            continue
        if block_comment:
            if c == "*" and n == "/":
                block_comment = False
                i += 2
            else:
                i += 1
            continue
        if triple:
            if src[i:i+3] == '"""':
                triple = False
                i += 3
            else:
                i += 1
            continue
        if in_string:
            if escaped:
                escaped = False
            elif c == "\\":
                escaped = True
            elif c == '"':
                in_string = False
            i += 1
            continue
        if in_char:
            if escaped:
                escaped = False
            elif c == "\\":
                escaped = True
            elif c == "'":
                in_char = False
            i += 1
            continue
        if c == "/" and n == "/":
            line_comment = True
            i += 2
            continue
        if c == "/" and n == "*":
            block_comment = True
            i += 2
            continue
        if src[i:i+3] == '"""':
            triple = True
            i += 3
            continue
        if c == '"':
            in_string = True
            i += 1
            continue
        if c == "'":
            in_char = True
            i += 1
            continue
        if c == "{":
            depth += 1
        elif c == "}":
            depth -= 1
            if depth == 0:
                return src[:start] + replacement.rstrip() + src[i+1:]
        i += 1
    raise SystemExit("RVHS 2.0.0 function boundary missing: " + label)

# Version stays an in-place update of the genuine RVHS package.
g = GRADLE.read_text()
g = once(g, "versionCode = 12", "versionCode = 13", "version code")
g = once(g, 'versionName = "1.9"', 'versionName = "2.0.0"', "version name")
if 'applicationId = "com.realvhscam.baoaka06"' not in g:
    raise SystemExit("Unexpected package id; refusing to build a different app")
GRADLE.write_text(g)

m = MAIN.read_text()

# Night Vision is a software CCD/low-light look only. Never force the torch or
# raise exposure compensation; manual Flash remains its own control.
NIGHT_HARDWARE = r'''    private fun updateNightShotHardwareState() {
        // NightShot is a software look. It must not enable the visible LED or
        // request a longer exposure. Reset any compensation left by 1.9.
        setTorch(flashEnabled)
        setNightExposure(false)
        if (::flashButton.isInitialized) updateFlashUi()
        if (::nightVisionButton.isInitialized) updateNightVisionUi()
    }'''
m = replace_function(m, "    private fun updateNightShotHardwareState()", NIGHT_HARDWARE, "remove automatic flash and exposure")

FLASH_UI = r'''    private fun updateFlashUi() {
        if (!::flashButton.isInitialized) return
        flashButton.text = if (flashEnabled) "FLASH\nON" else "FLASH"
        flashButton.stateStyle(flashEnabled, VhsPalette.yellow)
    }'''
m = replace_function(m, "    private fun updateFlashUi()", FLASH_UI, "remove FIR auto indication")

TOGGLE_NIGHT = r'''    private fun toggleNightVision() {
        if (isNtscrtNightshotActive()) {
            val restoreKey = lookBeforeNightshotKey.ifBlank { "NTSC · Default" }
            val restoreLook = lookBeforeNightshot ?: defaultNtscrtLook()
            setActiveNtscrtLook(JSONObject(restoreLook.toString()), restoreKey)
        } else {
            setActiveNtscrtLook(buildNightshotPlusLook(), "Sony NightShot Plus")
        }
        updateNightShotHardwareState()
        saveSavedSettings()
        playClick()
    }'''
m = replace_function(m, "    private fun toggleNightVision()", TOGGLE_NIGHT, "software-only Night Vision toggle")

LOW_LIGHT = r'''    private fun buildNightshotPlusLook(): JSONObject {
        val look = defaultNtscrtLook()
        // Neutral-colour CCD/low-light emulation. No green tint, forced flash,
        // artificial slow shutter, downscale or added VCR glitch stage.
        val digital = JSONObject()
            .put("frame_rate", targetFps.toDouble())
            .put("fields", 0.0)
            .put("sensor", 2.0)
            .put("smear", 0.12)
            .put("aliasing", 0.06)
            .put("sensor_noise", 0.18)
            .put("low_light_noise", 0.28)
            .put("noise_reduction", 0.42)
            .put("ccd_response", 0.86)
            .put("white_balance", 0.0)
            .put("tint", 0.0)
            .put("saturation", 0.72)
            .put("sharpening", 0.10)
            .put("sharpening_width", 1.0)
        look.put("digital", JSONObject().put("enabled", true).put("values", digital))
        look.put("downscale", JSONObject().put("enabled", false).put("width", 640).put("method", "nearest"))
        look.put("glitch", JSONObject().put("enabled", false).put("values", JSONObject()))
        return look
    }'''
m = replace_function(m, "    private fun buildNightshotPlusLook()", LOW_LIGHT, "neutral NightShot CCD look")

# Remove the old no-flash warning: Night Vision no longer depends on the LED.
m = m.replace('''        if (nextNightshot && !torchSupported()) {
            toast("Flash LED unavailable. NightShot CCD effect remains enabled.")
        }
''', '')

# The camera pipeline and recorder share a published frame with the GL preview.
# Give every reader its own ByteBuffer cursor to prevent races during texture upload.
PUBLISH = r'''    private fun publishCameraFrame(frame: ByteBuffer, width: Int, height: Int) {
        outputWidth = width
        outputHeight = height
        val recorder = videoRecorder
        if (recorder != null && recorder.matches(width, height)) {
            try {
                recorder.encodeFrame(frame.duplicate().apply { clear() })
            } catch (_: Exception) { }
        }
        if (photoRequested) {
            photoRequested = false
            savePhoto(frame.duplicate().apply { clear() }, width, height)
        }
        glView.requestRender()
    }'''
m = replace_function(m, "    private fun publishCameraFrame(", PUBLISH, "independent preview/video buffer cursors")

SAVE_PHOTO = r'''    private fun savePhoto(frame: ByteBuffer, width: Int, height: Int) {
        var bitmap: Bitmap? = null
        try {
            bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
            frame.clear()
            bitmap.copyPixelsFromBuffer(frame)
            if (fisheyeEnabled) frameProcessor.applyFisheyeForPhoto(bitmap)
            val saved = MediaSaver.savePhoto(this, bitmap)
            runOnUiThread { toast(if (saved != null) "Photo saved to Pictures/NtscCam" else "Photo save failed") }
        } catch (e: Exception) {
            runOnUiThread { toast("Photo error: ${e.message}") }
        } finally {
            bitmap?.recycle()
        }
    }'''
m = replace_function(m, "    private fun savePhoto(", SAVE_PHOTO, "photo uses isolated frame and one fisheye pass")

# Fisheye was previously computed with a CPU pixel loop on every camera frame
# and applied a second time by the encoder. Keep it in the GPU preview/MP4 path;
# process a still photo only when the shutter is pressed.
needle = "inputFrame, outWidth, outHeight, zoomTarget, fisheyeEnabled, shouldUseLegacyNightGrade(), osdMode,"
if m.count(needle) != 2:
    raise SystemExit("Expected two camera frame processor calls; source changed")
m = m.replace(needle, "inputFrame, outWidth, outHeight, zoomTarget, false, shouldUseLegacyNightGrade(), osdMode,")

m = once(
    m,
    "        glRenderer.setEffects(false, false)",
    "        glRenderer.setEffects(false, fisheyeEnabled, fisheyeStrength)",
    "initialize GPU preview effects"
)
m = once(
    m,
    '''        toggleRow("Fisheye", "Hiệu ứng mắt cá phần mềm trên khung hình", fisheyeEnabled) {
            fisheyeEnabled = it
            if (::frameProcessor.isInitialized) frameProcessor.setFisheyeStrength(fisheyeStrength)
            saveSavedSettings()
        }''',
    '''        toggleRow("Fisheye", "Hiệu ứng mắt cá GPU cho preview/video; ảnh tĩnh xử lý khi chụp", fisheyeEnabled) {
            fisheyeEnabled = it
            glRenderer.setEffects(false, fisheyeEnabled, fisheyeStrength)
            if (::frameProcessor.isInitialized) frameProcessor.setFisheyeStrength(fisheyeStrength)
            saveSavedSettings()
        }''',
    "Fisheye GPU toggle"
)
m = once(
    m,
    '''                    fisheyeStrength = value / 100f
                    strengthValue.text = value.toString()
                    frameProcessor.setFisheyeStrength(fisheyeStrength)
                    saveSavedSettings()''',
    '''                    fisheyeStrength = value / 100f
                    strengthValue.text = value.toString()
                    frameProcessor.setFisheyeStrength(fisheyeStrength)
                    glRenderer.setEffects(false, fisheyeEnabled, fisheyeStrength)
                    saveSavedSettings()''',
    "live GPU fisheye strength"
)
m = once(
    m,
    '''            fisheyeEnabled = enabled
            strengthRow.visibility = if (enabled) View.VISIBLE else View.GONE
            saveSavedSettings()''',
    '''            fisheyeEnabled = enabled
            glRenderer.setEffects(false, fisheyeEnabled, fisheyeStrength)
            strengthRow.visibility = if (enabled) View.VISIBLE else View.GONE
            saveSavedSettings()''',
    "Fisheye switch row"
)
m = once(
    m,
    "val r = VideoRecorder(this, width and -2, height and -2, true, targetFps) { false to fisheyeEnabled }",
    "val r = VideoRecorder(this, width and -2, height and -2, true, targetFps) { Triple(false, fisheyeEnabled, fisheyeStrength) }",
    "single GPU fisheye pass in MP4"
)
MAIN.write_text(m)

# FrameStore.read must not hand the same mutable ByteBuffer position to both
# the render thread and the camera/encoder thread.
r = RENDERER.read_text()
r = once(
    r,
    '''    fun read(block: (ByteBuffer?, Int, Int, Long) -> Unit) = synchronized(lock) {
        block(front, w, h, version)
    }''',
    '''    fun read(block: (ByteBuffer?, Int, Int, Long) -> Unit) = synchronized(lock) {
        val readView = front?.duplicate()?.apply { clear() }
        block(readView, w, h, version)
    }''',
    "FrameStore reader cursor isolation"
)
r = once(
    r,
    '''    @Volatile private var nightVision = false
    @Volatile private var fisheye = true

    fun setEffects(night: Boolean, fish: Boolean) { nightVision = night; fisheye = fish }''',
    '''    @Volatile private var nightVision = false
    @Volatile private var fisheye = false
    @Volatile private var fisheyeStrength = 0.10f

    fun setEffects(night: Boolean, fish: Boolean, strength: Float = 0.10f) {
        nightVision = night
        fisheye = fish
        fisheyeStrength = strength.coerceIn(0f, 0.35f)
    }''',
    "GPU renderer effect state"
)
r = once(
    r,
    'GLES30.glUniform1f(GLES30.glGetUniformLocation(program, "u_fisheye"), if (fisheye) 0.10f else 0f)',
    'GLES30.glUniform1f(GLES30.glGetUniformLocation(program, "u_fisheye"), if (fisheye) fisheyeStrength else 0f)',
    "GPU renderer fisheye strength"
)
RENDERER.write_text(r)

# The camera pipeline supplies one already-processed frame. The encoder must
# not mutate the producer's ByteBuffer cursor or run fisheye a second time.
rec = RECORDER.read_text()
rec = once(
    rec,
    'private val effects: () -> Pair<Boolean, Boolean> = { false to false },',
    'private val effects: () -> Triple<Boolean, Boolean, Float> = { Triple(false, false, 0f) },',
    "encoder effect contract"
)
rec = once(rec, "        val fx = effects()", "        val fx = effects()", "encoder effects state")
rec = once(
    rec,
    'GLES30.glUniform1f(GLES30.glGetUniformLocation(glProgram, "u_fisheye"), if (fx.second) 0.10f else 0f)',
    'GLES30.glUniform1f(GLES30.glGetUniformLocation(glProgram, "u_fisheye"), if (fx.second) fx.third.coerceIn(0f, 0.35f) else 0f)',
    "encoder GPU fisheye strength"
)
RECORDER.write_text(rec)

# Fisheye now runs in OpenGL for preview and recording. Still photos invoke the
# same cached remap only on shutter, avoiding the full-frame CPU loop at 30/60fps.
f = FRAME.read_text()
f = once(
    f,
    '''        if (fisheyeEnabled) applyFisheye(dst, w, h)

        // OSD is the final layer.''',
    '''        // Fisheye is a GPU post-effect in preview/video. Do not remap every
        // camera frame on the CPU; still photos use applyFisheyeForPhoto().
        // OSD is the final layer.''',
    "remove per-frame CPU fisheye"
)
f = once(
    f,
    "    private fun applyFisheye(bitmap: Bitmap, w: Int, h: Int) {",
    '''    @Synchronized
    fun applyFisheyeForPhoto(bitmap: Bitmap) {
        val w = bitmap.width
        val h = bitmap.height
        if (w <= 0 || h <= 0) return
        ensureFisheyeMap(w, h)
        applyFisheye(bitmap, w, h)
    }

    private fun applyFisheye(bitmap: Bitmap, w: Int, h: Int) {''',
    "on-demand still photo fisheye"
)
f = once(
    f,
    '''        val matrix = ColorMatrix(floatArrayOf(
            0.138f, 0.465f, 0.047f, 0f, 150f,
            0.138f, 0.465f, 0.047f, 0f, 173f,
            0.090f, 0.303f, 0.031f, 0f, 140f,
            0f, 0f, 0f, 1f, 0f
        ))''',
    '''        // Neutral low-light lift; never paint the frame green.
        val matrix = ColorMatrix(floatArrayOf(
            1.10f, 0f, 0f, 0f, 12f,
            0f, 1.10f, 0f, 0f, 12f,
            0f, 0f, 1.10f, 0f, 12f,
            0f, 0f, 0f, 1f, 0f
        ))''',
    "neutral legacy Night Vision grade"
)
FRAME.write_text(f)

# Keep the shader's optional night fallback neutral as well.
gl = GLUTIL.read_text()
gl = once(
    gl,
    ' vec3 green=vec3(y*0.34,min(y*1.55+0.08,1.0),y*0.42);\n o_color=vec4(mix(c,green,u_night),1.0);',
    ' vec3 lifted=min(c*1.18+vec3(0.035),vec3(1.0));\n o_color=vec4(mix(c,lifted,u_night),1.0);',
    "neutral GL night grade"
)
GLUTIL.write_text(gl)

# Repair the native Filter dialog for short landscape screens: vertically
# scrollable category rail, compact stacked panes and visible live camera below
# a lighter scrim. The schema-driven Digital Video controls remain interactive.
m = MAIN.read_text()
m = once(
    m,
    "        val phosphor = 0xFF5CFF7A.toInt()",
    "        val phosphor = 0xFF5CFF7A.toInt()\n        val compactSheet = resources.configuration.screenHeightDp <= 440",
    "compact Filter sheet mode"
)
m = once(
    m,
    "            setPadding(d(12), d(10), d(12), d(10))",
    "            setPadding(if (compactSheet) d(7) else d(12), if (compactSheet) d(6) else d(10), if (compactSheet) d(7) else d(12), if (compactSheet) d(6) else d(10))",
    "compact Filter sheet padding"
)
m = once(m, "setColor(0xE817181B.toInt())", "setColor(0xB817181B.toInt())", "show live camera through sheet")
m = once(m, "setColor(0x33000000)", "setColor(0x11000000)", "transparent live preview window")
m = once(m, '"LIVE CAMERA  ·  SAME FILTER PIPELINE"', '"LIVE CAMERA  ·  ACTIVE FILTER"', "preview label matches actual source")
m = once(
    m,
    "        body.addView(nav, LinearLayout.LayoutParams(d(154), MATCH_PARENT))",
    '''        val navScroll = ScrollView(this).apply {
            isFillViewport = false
            isVerticalScrollBarEnabled = true
            overScrollMode = View.OVER_SCROLL_IF_CONTENT_SCROLLS
            addView(nav, FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        }
        body.addView(navScroll, LinearLayout.LayoutParams(d(154), MATCH_PARENT))''',
    "scrollable Filter category rail"
)
m = once(
    m,
    "right.addView(preview, LinearLayout.LayoutParams(MATCH_PARENT, d(118)).apply { bottomMargin = d(7) })",
    "right.addView(preview, LinearLayout.LayoutParams(MATCH_PARENT, if (compactSheet) d(48) else d(118)).apply { bottomMargin = if (compactSheet) d(3) else d(7) })",
    "compact live preview height"
)
m = once(
    m,
    "right.addView(preview, LinearLayout.LayoutParams(MATCH_PARENT, if (compactSheet) d(48) else d(118)).apply { bottomMargin = if (compactSheet) d(3) else d(7) })",
    "        if (compactSheet) preview.visibility = View.GONE\n        right.addView(preview, LinearLayout.LayoutParams(MATCH_PARENT, if (compactSheet) d(48) else d(118)).apply { bottomMargin = if (compactSheet) d(3) else d(7) })",
    "hide redundant preview panel in compact landscape; camera remains visible through translucent sheet"
)
m = once(
    m,
    "right.addView(presetsScroll, LinearLayout.LayoutParams(MATCH_PARENT, d(50)).apply { bottomMargin = d(5) })",
    "right.addView(presetsScroll, LinearLayout.LayoutParams(MATCH_PARENT, if (compactSheet) d(38) else d(50)).apply { bottomMargin = if (compactSheet) d(2) else d(5) })",
    "compact digital preset strip"
)
m = once(
    m,
    "right.addView(tabScroll, LinearLayout.LayoutParams(MATCH_PARENT, d(44)))",
    "right.addView(tabScroll, LinearLayout.LayoutParams(MATCH_PARENT, if (compactSheet) d(32) else d(44)))",
    "compact control tabs"
)
m = once(
    m,
    "root.addView(footer, LinearLayout.LayoutParams(MATCH_PARENT, d(50)))",
    "root.addView(footer, LinearLayout.LayoutParams(MATCH_PARENT, if (compactSheet) d(42) else d(50)))",
    "compact Filter actions"
)
m = once(
    m,
    "nav.addView(navButton, LinearLayout.LayoutParams(MATCH_PARENT, d(54)).apply { bottomMargin = d(5) })",
    "nav.addView(navButton, LinearLayout.LayoutParams(MATCH_PARENT, if (compactSheet) d(46) else d(54)).apply { bottomMargin = if (compactSheet) d(3) else d(5) })",
    "compact scrollable category rows"
)
m = once(
    m,
    "dialog.window?.setDimAmount(0.16f)",
    "dialog.window?.setDimAmount(if (compactSheet) 0.05f else 0.12f)",
    "keep live camera visible behind Filter"
)
m = once(
    m,
    "(resources.displayMetrics.heightPixels * 0.92f).toInt())",
    "(resources.displayMetrics.heightPixels * 0.96f).toInt())",
    "maximize landscape Filter height"
)
MAIN.write_text(m)

# Static assertions: fail CI rather than ship an incomplete/partially patched build.
checks = {
    "RVHS 2.0.0 version": 'versionName = "2.0.0"' in GRADLE.read_text() and "versionCode = 13" in GRADLE.read_text(),
    "correct RVHS package": 'applicationId = "com.realvhscam.baoaka06"' in GRADLE.read_text(),
    "no forced NightShot torch": "setTorch(flashEnabled || nightMode)" not in m,
    "NightShot resets exposure compensation": "setNightExposure(false)" in m,
    "neutral NightShot tint": '.put("tint", 0.0)' in m,
    "no NightShot glitch stage": '.put("glitch", JSONObject().put("enabled", false)' in m,
    "FrameStore buffer duplication": "front?.duplicate()?.apply { clear() }" in RENDERER.read_text(),
    "recorder receives duplicate": "recorder.encodeFrame(frame.duplicate().apply { clear() })" in m,
    "no duplicated fisheye": "{ Triple(false, fisheyeEnabled, fisheyeStrength) }" in m,
    "GPU fisheye configurable": "fx.third.coerceIn(0f, 0.35f)" in RECORDER.read_text(),
    "photo-only CPU fisheye": "applyFisheyeForPhoto(bitmap)" in m,
    "scrollable category rail": "val navScroll = ScrollView(this)" in m,
    "compact Filter preview": "if (compactSheet) d(48)" in m,
    "locked camera FPS": "Range(rate, rate)" in m,
}
for name, ok in checks.items():
    print(("PASS" if ok else "FAIL") + ": " + name)
if not all(checks.values()):
    raise SystemExit("RVHS 2.0.0 static assertions failed")

print("RVHS 2.0.0 patch applied: race-free preview/recorder buffer views, single GPU fisheye pass, neutral software NightShot, compact scrollable Filter sheet and preserved fixed camera FPS.")
