#!/usr/bin/env python3
"""Apply NTSC Cam Beta 1.5 fixes on top of the isolated Beta 1.4 build."""
from pathlib import Path
import shutil

ROOT = Path.cwd()
APP = ROOT / "ntsc-android"
JAVA_DIR = APP / "app/src/main/java/com/ntscandroid/app"
MAIN = JAVA_DIR / "MainActivity.kt"

if not MAIN.is_file():
    raise SystemExit("Android project is missing; run the Beta 1.3/1.4 assembly steps first")

def replace_once(source, old, new, label):
    if new in source:
        return source
    if old not in source:
        raise SystemExit("Beta 1.5 patch point missing: " + label)
    return source.replace(old, new, 1)

def replace_method(source, start_sig, next_sig, replacement, label):
    start = source.find(start_sig)
    if start < 0:
        raise SystemExit("Beta 1.5 method not found: " + label)
    end = source.find(next_sig, start + len(start_sig))
    if end < 0:
        raise SystemExit("Beta 1.5 method boundary not found: " + label)
    return source[:start] + replacement + source[end:]

text = MAIN.read_text()
if "private var reusableNtscrtFrame: ByteBuffer? = null" not in text:
    position = text.find("private var reusableFrame: ByteBuffer? = null")
    if position < 0:
        raise SystemExit("Beta 1.5 input frame buffer declaration missing")
    line_end = text.find("\\n", position)
    if line_end < 0:
        raise SystemExit("Beta 1.5 input frame buffer declaration is incomplete")
    text = text[:line_end + 1] + "    private var reusableNtscrtFrame: ByteBuffer? = null\\n" + text[line_end + 1:]

# 1) Explicit error state. Never silently hide a failed native load / preset parse.
text = replace_once(
    text,
    '    private var ntscrtSchema: JSONObject? = null\n',
    '    private var ntscrtSchema: JSONObject? = null\n    private var ntscrtInitError: String? = null\n    private var ntscrtSchemaError: String? = null\n    private var ntscrtLookError: String? = null\n',
    "NTSCRT diagnostic state"
)
text = replace_once(
    text,
    'ntscrtHandle = try { NtscrtNative.nativeCreate(ntscrtShaderDirectory) } catch (_: Throwable) { 0L }\n'
    '        ntscrtSchema = try { JSONObject(NtscrtNative.nativeDescribe(ntscrtShaderDirectory)) } catch (_: Throwable) { null }',
    'ntscrtInitError = null\n'
    '        ntscrtSchemaError = null\n'
    '        ntscrtHandle = try { NtscrtNative.nativeCreate(ntscrtShaderDirectory) } catch (error: Throwable) { ntscrtInitError = error.message ?: error.toString(); 0L }\n'
    '        ntscrtSchema = try { JSONObject(NtscrtNative.nativeDescribe(ntscrtShaderDirectory)) } catch (error: Throwable) { ntscrtSchemaError = error.message ?: error.toString(); null }',
    "capture NTSCRT runtime initialization errors"
)

# 2) Separate Flash torch from Night Vision. They are now independent controls.
text = replace_once(
    text,
    '    private var lightMode = 0 // 0 = flash off, 1 = torch, 2 = Night Vision\n',
    '    @Volatile private var flashEnabled = false\n',
    "separate Flash and Night Vision state"
)
text = replace_once(text, 'setTorch(lightMode == 1)', 'setTorch(flashEnabled)', "restore torch state on camera bind")
text = replace_once(
    text,
    '    private lateinit var flashButton: VhsButton\n',
    '    private lateinit var flashButton: VhsButton\n    private lateinit var nightVisionButton: VhsButton\n',
    "Night Vision button property"
)
text = replace_once(
    text,
    '    override fun onPause() {\n        setTorch(false)\n        stopRecording()',
    '    override fun onPause() {\n        flashEnabled = false\n        setTorch(false)\n        if (::flashButton.isInitialized) updateFlashUi()\n        stopRecording()',
    "turn torch off on pause"
)

# 3) Use software fisheye after crop zoom and before the OSD. Disable the old
#    GL fisheye path, which distorted the OSD and sampled outside the texture.
text = replace_once(
    text,
    '            frameProcessor.processInPlace(\n'
    '                dst, outWidth, outHeight, zoomTarget, false, osdMode,\n'
    '                recordingActive, recordingStartedAtMs\n'
    '            )',
    '            frameProcessor.processInPlace(\n'
    '                dst, outWidth, outHeight, zoomTarget, fisheyeEnabled, nightVisionActive, osdMode,\n'
    '                recordingActive, recordingStartedAtMs\n'
    '            )',
    "post-filter zoom/fisheye/Night Vision/OSD composition"
)
text = text.replace('glRenderer.setEffects(false, fisheyeEnabled)', 'glRenderer.setEffects(false, false)')

ANALYZE_PIPELINE = r'''    private fun analyze(image: ImageProxy) {
        try {
            val h = nativeHandle
            if (h == 0L && ntscrtHandle == 0L) return
            val plane = image.planes[0]
            val srcWidth = image.width
            val srcHeight = image.height
            val rotation = image.imageInfo.rotationDegrees
            val outWidth = if (rotation == 90 || rotation == 270) srcHeight else srcWidth
            val outHeight = if (rotation == 90 || rotation == 270) srcWidth else srcHeight

            var inputFrame = reusableFrame
            if (inputFrame == null || inputFrame.capacity() < outWidth * outHeight * 4) {
                inputFrame = ByteBuffer.allocateDirect(outWidth * outHeight * 4).order(ByteOrder.nativeOrder())
                reusableFrame = inputFrame
            }
            inputFrame.clear()
            val frontLens = availableCameras.getOrNull(selectedCameraIndex)?.lensFacing == CameraSelector.LENS_FACING_FRONT
            plane.buffer.position(0)

            // Rotate/mirror raw RGBA only. No NTSC filter is applied yet.
            val prepared = ntscrtHandle != 0L && try {
                NtscrtNative.nativePrepareFrame(
                    plane.buffer, plane.rowStride, srcWidth, srcHeight, rotation, frontLens, inputFrame
                )
            } catch (_: Throwable) { false }

            if (prepared) {
                // Crop zoom and fisheye the camera pixels, then draw OSD last.
                // OSD remains fixed in the preview and is not barrel-distorted.
                frameProcessor.processInPlace(
                    inputFrame, outWidth, outHeight, zoomTarget, fisheyeEnabled, nightVisionActive, osdMode,
                    recordingActive, recordingStartedAtMs
                )

                // Apply the selected NTSCRT look to the complete composite,
                // including OSD. This runs after fisheye and crop zoom.
                var filteredFrame = reusableNtscrtFrame
                if (filteredFrame == null || filteredFrame.capacity() < outWidth * outHeight * 4) {
                    filteredFrame = ByteBuffer.allocateDirect(outWidth * outHeight * 4).order(ByteOrder.nativeOrder())
                }
                filteredFrame.clear()
                val ntscrtOk = ntscrtHandle != 0L && try {
                    NtscrtNative.nativeProcess(
                        ntscrtHandle, inputFrame, outWidth * 4, outWidth, outHeight,
                        0, false, filteredFrame, ntscrtFrame++
                    )
                } catch (_: Throwable) { false }

                val finalFrame: ByteBuffer
                if (ntscrtOk) {
                    finalFrame = filteredFrame
                    reusableNtscrtFrame = frameStore.swap(finalFrame, outWidth, outHeight)
                    reusableFrame = inputFrame
                } else {
                    // A failed GPU frame can still use legacy NTSC on the
                    // same composite rather than dropping the camera frame.
                    val legacyOk = h != 0L && NtscNative.process(
                        h, inputFrame, outWidth * 4, outWidth, outHeight, 0, false, filteredFrame
                    )
                    if (legacyOk) {
                        finalFrame = filteredFrame
                        reusableNtscrtFrame = frameStore.swap(finalFrame, outWidth, outHeight)
                        reusableFrame = inputFrame
                    } else {
                        finalFrame = inputFrame
                        reusableFrame = frameStore.swap(finalFrame, outWidth, outHeight)
                        reusableNtscrtFrame = filteredFrame
                    }
                }
                publishCameraFrame(finalFrame, outWidth, outHeight)
            } else {
                // Safe fallback if the NTSCRT shared library itself cannot load.
                val ok = h != 0L && NtscNative.process(
                    h, plane.buffer, plane.rowStride, srcWidth, srcHeight, rotation, frontLens, inputFrame
                )
                if (!ok) { reusableFrame = inputFrame; return }
                frameProcessor.processInPlace(
                    inputFrame, outWidth, outHeight, zoomTarget, fisheyeEnabled, nightVisionActive, osdMode,
                    recordingActive, recordingStartedAtMs
                )
                reusableFrame = frameStore.swap(inputFrame, outWidth, outHeight)
                publishCameraFrame(inputFrame, outWidth, outHeight)
            }
        } catch (_: Exception) {
        } finally {
            image.close()
        }
    }

    private fun publishCameraFrame(frame: ByteBuffer, width: Int, height: Int) {
        outputWidth = width
        outputHeight = height
        frame.position(0)
        val recorder = videoRecorder
        if (recorder != null && recorder.matches(width, height)) {
            try { recorder.encodeFrame(frame) } catch (_: Exception) { }
        }
        if (photoRequested) {
            photoRequested = false
            savePhoto(frame, width, height)
        }
        frame.position(0)
        glView.requestRender()
    }

'''
text = replace_method(
    text,
    '    private fun analyze(image: ImageProxy) {',
    '    private fun savePhoto(frame: ByteBuffer, width: Int, height: Int) {',
    ANALYZE_PIPELINE,
    "filter OSD composite after zoom and fisheye"
)


# 4) Replace the over-height rails with compact controls sized for short
#    landscape screens. The Filter launcher moves to the auxiliary rail.
LEFT_RAIL = r'''    private fun buildLeftRail(): View {
        val rail = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(4), dp(5), dp(4), dp(5))
            setBackgroundColor(VhsPalette.rail)
        }
        rail.addView(TextView(this).apply {
            text = "VHS\nCAM"
            gravity = Gravity.CENTER
            setTextColor(Color.WHITE)
            textSize = 14f
            typeface = android.graphics.Typeface.create("sans-serif-condensed", android.graphics.Typeface.BOLD)
        }, LinearLayout.LayoutParams(MATCH_PARENT, dp(40)))
        rail.addView(railLabel("CONFIG"), LinearLayout.LayoutParams(MATCH_PARENT, dp(18)))
        val config = VhsButton(this, "⚙").apply {
            textSize = 20f
            setOnClickListener { playClick(); showSettingsDialog() }
        }
        rail.addView(config, LinearLayout.LayoutParams(MATCH_PARENT, dp(44)).apply { bottomMargin = dp(5) })
        rail.addView(railLabel("ZOOM"), LinearLayout.LayoutParams(MATCH_PARENT, dp(18)))

        val rocker = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            background = android.graphics.drawable.GradientDrawable().apply {
                setColor(0xFF24262A.toInt())
                cornerRadius = dp(11).toFloat()
                setStroke(dp(2), 0xFF08090A.toInt())
            }
            setPadding(dp(3), dp(4), dp(3), dp(4))
        }
        val tele = VhsButton(this, "T").apply { textSize = 21f }
        val wide = VhsButton(this, "W").apply { textSize = 21f }
        installZoomHold(tele, +1f)
        installZoomHold(wide, -1f)
        rocker.addView(tele, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))
        rocker.addView(View(this).apply { setBackgroundColor(0xFF111214.toInt()) }, LinearLayout.LayoutParams(MATCH_PARENT, dp(1)))
        rocker.addView(wide, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))
        rail.addView(rocker, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))
        zoomReadout = TextView(this).apply {
            text = "T IN  /  W OUT"
            textSize = 7f
            gravity = Gravity.CENTER
            setTextColor(VhsPalette.muted)
            maxLines = 1
        }
        rail.addView(zoomReadout, LinearLayout.LayoutParams(MATCH_PARENT, dp(17)))
        return rail
    }

'''
text = replace_method(text, '    private fun buildLeftRail(): View {', '    private fun buildAuxRail(): View {', LEFT_RAIL, "compact left rail")

AUX_RAIL = r'''    private fun buildAuxRail(): View {
        val rail = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(3), dp(5), dp(3), dp(5))
            setBackgroundColor(Color.BLACK)
        }
        osdButton = VhsButton(this, "OSD\n1").apply {
            textSize = 10f
            setOnClickListener { cycleOsd() }
        }
        rail.addView(osdButton, LinearLayout.LayoutParams(MATCH_PARENT, dp(44)).apply { bottomMargin = dp(5) })

        val tune = VhsButton(this, "☷\nTUNE").apply {
            textSize = 10f
            setOnClickListener { playClick(); showTuneDialog() }
        }
        rail.addView(tune, LinearLayout.LayoutParams(MATCH_PARENT, dp(48)).apply { bottomMargin = dp(5) })

        fpsButton = VhsButton(this, "30\nFPS").apply {
            textSize = 11f
            setOnClickListener {
                playClick()
                targetFps = if (targetFps == 30) 60 else 30
                fpsButton.text = if (targetFps == 60) "60\nFPS" else "30\nFPS"
                bindCamera()
            }
        }
        rail.addView(fpsButton, LinearLayout.LayoutParams(MATCH_PARENT, dp(44)).apply { bottomMargin = dp(5) })

        resolutionButton = VhsButton(this, "HD").apply {
            textSize = 13f
            setOnClickListener {
                playClick()
                resolutionIndex = (resolutionIndex + 1) % requestedSizes.size
                text = when (resolutionIndex) { 0 -> "SD"; 1 -> "HD"; else -> "FHD" }
                bindCamera()
            }
        }
        rail.addView(resolutionButton, LinearLayout.LayoutParams(MATCH_PARENT, dp(44)).apply { bottomMargin = dp(5) })

        filterButton = VhsButton(this, "FILTER", VhsPalette.purple).apply {
            textSize = 9f
            setOnClickListener { playClick(); showNtscrtFilterDialog() }
        }
        rail.addView(filterButton, LinearLayout.LayoutParams(MATCH_PARENT, dp(44)))
        return rail
    }

'''
text = replace_method(text, '    private fun buildAuxRail(): View {', '    private fun buildRightRail(): View {', AUX_RAIL, "compact auxiliary rail")

RIGHT_RAIL = r'''    private fun buildRightRail(): View {
        val rail = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(2), dp(3), dp(2), dp(3))
            setBackgroundColor(VhsPalette.rail)
        }

        rail.addView(railLabel("SWITCH"), LinearLayout.LayoutParams(MATCH_PARENT, dp(12)))
        cameraSwitchButton = VhsButton(this, "↔").apply {
            textSize = 20f
            setOnClickListener {
                playClick()
                if (availableCameras.isNotEmpty()) {
                    selectedCameraIndex = (selectedCameraIndex + 1) % availableCameras.size
                    bindCamera()
                }
            }
        }
        rail.addView(cameraSwitchButton, LinearLayout.LayoutParams(MATCH_PARENT, dp(34)).apply { bottomMargin = dp(2) })

        rail.addView(railLabel("FLASH", VhsPalette.yellow), LinearLayout.LayoutParams(MATCH_PARENT, dp(12)))
        flashButton = VhsButton(this, "FLASH", VhsPalette.yellow).apply {
            textSize = 10f
            setOnClickListener { toggleFlash() }
        }
        rail.addView(flashButton, LinearLayout.LayoutParams(MATCH_PARENT, dp(34)).apply { bottomMargin = dp(2) })

        rail.addView(railLabel("NIGHT"), LinearLayout.LayoutParams(MATCH_PARENT, dp(12)))
        nightVisionButton = VhsButton(this, "VISION", 0xFFB7E9B7.toInt()).apply {
            textSize = 10f
            setOnClickListener { toggleNightVision() }
        }
        rail.addView(nightVisionButton, LinearLayout.LayoutParams(MATCH_PARENT, dp(34)).apply { bottomMargin = dp(3) })

        captureButton = VhsButton(this, "●").apply {
            textSize = 30f
            setTextColor(0xFF242424.toInt())
            background = android.graphics.drawable.GradientDrawable().apply {
                shape = android.graphics.drawable.GradientDrawable.OVAL
                setColor(0xFFF4F4F4.toInt())
                setStroke(dp(3), 0xFF151619.toInt())
            }
            setOnClickListener { capture() }
        }
        rail.addView(captureButton, LinearLayout.LayoutParams(MATCH_PARENT, dp(42)).apply { bottomMargin = dp(2) })

        rail.addView(railLabel("MODE"), LinearLayout.LayoutParams(MATCH_PARENT, dp(12)))
        val modes = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
        }
        videoModeButton = VhsButton(this, "▶").apply {
            textSize = 15f
            setOnClickListener { videoMode = true; updateModeButtons(); playClick() }
        }
        photoModeButton = VhsButton(this, "▣").apply {
            textSize = 15f
            setOnClickListener { videoMode = false; updateModeButtons(); playClick() }
        }
        modes.addView(videoModeButton, LinearLayout.LayoutParams(0, dp(30), 1f).apply { marginEnd = dp(2) })
        modes.addView(photoModeButton, LinearLayout.LayoutParams(0, dp(30), 1f))
        rail.addView(modes, LinearLayout.LayoutParams(MATCH_PARENT, dp(32)))
        updateFlashUi()
        updateNightVisionUi()
        updateModeButtons()
        return rail
    }

'''
text = replace_method(text, '    private fun buildRightRail(): View {', '    private fun updateModeButtons() {', RIGHT_RAIL, "compact right rail with independent Night Vision")

# Fit rails to the landscape viewport; the auxiliary buttons are narrower now.
text = replace_once(text, 'root.addView(buildLeftRail(), LinearLayout.LayoutParams(0, MATCH_PARENT, 0.105f))',
                    'root.addView(buildLeftRail(), LinearLayout.LayoutParams(0, MATCH_PARENT, 0.12f))', "left rail width")
text = replace_once(text, 'center.addView(buildAuxRail(), LinearLayout.LayoutParams(dp(74), MATCH_PARENT))',
                    'center.addView(buildAuxRail(), LinearLayout.LayoutParams(dp(60), MATCH_PARENT))', "aux rail width")
text = replace_once(text, 'root.addView(center, LinearLayout.LayoutParams(0, MATCH_PARENT, 0.79f))',
                    'root.addView(center, LinearLayout.LayoutParams(0, MATCH_PARENT, 0.76f))', "preview width")
text = replace_once(text, 'root.addView(buildRightRail(), LinearLayout.LayoutParams(0, MATCH_PARENT, 0.105f))',
                    'root.addView(buildRightRail(), LinearLayout.LayoutParams(0, MATCH_PARENT, 0.12f))', "right rail width")

# Replace the single three-state Flash/Night Vision rocker with two controls.
CYCLE_REPLACEMENT = r'''    private fun updateFlashUi() {
        if (!::flashButton.isInitialized) return
        flashButton.text = if (flashEnabled) "FLASH\nON" else "FLASH"
        flashButton.stateStyle(flashEnabled, VhsPalette.yellow)
    }

    private fun updateNightVisionUi() {
        if (!::nightVisionButton.isInitialized) return
        nightVisionButton.text = if (nightVisionActive) "NIGHT\nON" else "VISION"
        nightVisionButton.stateStyle(nightVisionActive, 0xFFB7E9B7.toInt())
    }

    private fun toggleFlash() {
        if (!flashEnabled && !torchSupported()) {
            toast("Flash is not available on this camera")
            return
        }
        flashEnabled = !flashEnabled
        setTorch(flashEnabled)
        updateFlashUi()
        playClick()
    }

    private fun toggleNightVision() {
        nightVisionActive = !nightVisionActive
        updateNightVisionUi()
        playClick()
    }

'''
text = replace_method(text, '    private fun cycleFlashNightVision() {', '    private fun setTorch(enabled: Boolean) {',
                     CYCLE_REPLACEMENT, "separate Flash and Night Vision handlers")

SETTINGS = r'''    private fun showSettingsDialog() {
        val items = arrayOf(
            "Fisheye: " + if (fisheyeEnabled) "ON" else "OFF",
            "Night Vision: " + if (nightVisionActive) "ON" else "OFF",
            "VHS tape ambience: " + if (tapeAmbienceEnabled) "ON" else "OFF",
            "Reset Tracking + Noise",
            "About · NTSC Cam Beta 1.5"
        )
        AlertDialog.Builder(this).setTitle("VCR CONFIGURATION").setItems(items) { _, which ->
            when (which) {
                0 -> {
                    fisheyeEnabled = !fisheyeEnabled
                    toast("Fisheye " + if (fisheyeEnabled) "ON" else "OFF")
                }
                1 -> toggleNightVision()
                2 -> {
                    tapeAmbienceEnabled = !tapeAmbienceEnabled
                    if (tapeAmbienceEnabled) tapeAudio.start() else tapeAudio.stop()
                    toast("VHS ambience " + if (tapeAmbienceEnabled) "ON" else "OFF")
                }
                3 -> setTrackingNoise(0f, 0.15f)
                4 -> AlertDialog.Builder(this)
                    .setTitle("NTSC CAM · BETA 1.5")
                    .setMessage("NTSCRT 0.30.3 filters and VHS camera pipeline\nFisheye follows crop zoom; OSD is composited last\nFlash torch and Night Vision are independent\nDeveloper: Baoaka06")
                    .setPositiveButton("OK", null).show()
            }
        }.setNegativeButton("CLOSE", null).show()
    }

'''
text = replace_method(text, '    private fun showSettingsDialog() {', '    private fun railLabel(', SETTINGS, "Beta 1.5 settings dialog")

# Detailed native initialization / JSON diagnostics, rather than generic
# "schema unavailable" toasts. Replace by function boundaries so whitespace in
# the assembled Beta 1.4 source cannot make the patch brittle.
SET_ACTIVE = r'''    private fun setActiveNtscrtLook(value: JSONObject, label: String) {
        activeNtscrtLook = value
        ntscrtLookError = null
        val ok = ntscrtHandle != 0L && try {
            NtscrtNative.nativeSetLook(ntscrtHandle, value.toString())
        } catch (error: Throwable) {
            ntscrtLookError = error.message ?: error.toString()
            false
        }
        filterButton.contentDescription = label
        val reason = if (ntscrtHandle == 0L) {
            ntscrtInitError ?: "native engine did not initialize"
        } else {
            ntscrtLookError ?: "look JSON rejected"
        }
        toast(if (ok) label else "$label · NTSCRT: " + reason.take(100))
    }

'''
text = replace_method(
    text,
    '    private fun setActiveNtscrtLook(value: JSONObject, label: String) {',
    '    private fun buildNightshotPlusLook(): JSONObject {',
    SET_ACTIVE,
    "surface actual NTSCRT init/parse failure"
)
text = text.replace(
    'toast("Digital Video schema unavailable")',
    'toast("Digital Video schema unavailable: " + (ntscrtSchemaError ?: "nativeDescribe returned no schema").take(90))'
)
text = text.replace(
    'toast("CRT shader list unavailable")',
    'toast("CRT shader list unavailable: " + (ntscrtSchemaError ?: "nativeDescribe returned no schema").take(90))'
)
text = text.replace(
    'toast("NTSCRT settings schema unavailable")',
    'toast("NTSCRT settings schema unavailable: " + (ntscrtSchemaError ?: "nativeDescribe returned no schema").take(90))'
)

MAIN.write_text(text)

# Use the new compositor with crop zoom -> fisheye -> OSD.
shutil.copy2(ROOT / "beta-1.5/src/VhsFrameProcessor.kt", JAVA_DIR / "VhsFrameProcessor.kt")

# Version bump from the Beta 1.4 staged app.
gradle_file = APP / "app/build.gradle.kts"
g = gradle_file.read_text()
g = g.replace("versionCode = 5", "versionCode = 6")
g = g.replace('versionName = "1.4-beta"', 'versionName = "1.5-beta"')
if 'versionName = "1.5-beta"' not in g:
    raise SystemExit("Could not bump app/build.gradle.kts to Beta 1.5")
gradle_file.write_text(g)

manifest = APP / "app/src/main/AndroidManifest.xml"
if manifest.exists():
    m = manifest.read_text().replace('android:label="NTSC Cam Beta 1.4"', 'android:label="NTSC Cam Beta 1.5"')
    manifest.write_text(m)

print("Beta 1.5 patch applied: compact controls, independent Flash/Night Vision, crop-aware fisheye and clean OSD.")
