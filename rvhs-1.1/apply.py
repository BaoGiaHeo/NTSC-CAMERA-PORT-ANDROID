#!/usr/bin/env python3
"""Apply RVHS 1.1 identity and performance fixes on top of the complete NTSC Cam Beta 1.5 source."""
from pathlib import Path

ROOT = Path.cwd()
APP = ROOT / "ntsc-android"
JAVA_DIR = APP / "app/src/main/java/com/ntscandroid/app"
MAIN = JAVA_DIR / "MainActivity.kt"
FRAME = JAVA_DIR / "VhsFrameProcessor.kt"

if not MAIN.is_file() or not FRAME.is_file():
    raise SystemExit("Beta 1.5 native Android source is missing; assemble Beta 1.1–1.5 first")

def replace_once(source: str, old: str, new: str, label: str) -> str:
    if new in source:
        return source
    if old not in source:
        raise SystemExit("RVHS 1.1 patch point missing: " + label)
    return source.replace(old, new, 1)

def replace_method(source: str, start_sig: str, next_sig: str, replacement: str, label: str) -> str:
    start = source.find(start_sig)
    if start < 0:
        raise SystemExit("RVHS 1.1 method not found: " + label)
    end = source.find(next_sig, start + len(start_sig))
    if end < 0:
        raise SystemExit("RVHS 1.1 method boundary not found: " + label)
    return source[:start] + replacement + source[end:]

# Keep the native Beta 1.5 camera/NTSCRT engine. Change only the installed
# application ID. The Kotlin namespace remains the original JNI namespace so
# existing native method symbols in ntsc-rs/NTSCRT continue to resolve.
gradle_file = APP / "app/build.gradle.kts"
g = gradle_file.read_text()
g = replace_once(g, 'applicationId = "com.ntscandroid.app"',
                 'applicationId = "com.realvhscam.baoaka06"', "RVHS application ID")
g = replace_once(g, "versionCode = 6", "versionCode = 7", "RVHS 1.1 version code")
g = replace_once(g, 'versionName = "1.5-beta"', 'versionName = "1.1"', "RVHS 1.1 version name")
if 'applicationId = "com.realvhscam.baoaka06"' not in g or 'versionName = "1.1"' not in g:
    raise SystemExit("Could not set RVHS 1.1 package/version")
gradle_file.write_text(g)

manifest = APP / "app/src/main/AndroidManifest.xml"
if not manifest.is_file():
    raise SystemExit("AndroidManifest.xml is missing")
m = manifest.read_text()
m = m.replace('android:label="NTSC Cam Beta 1.5"', 'android:label="RVHS"')
m = m.replace('android:label="NTSC Cam Beta 1.4"', 'android:label="RVHS"')
m = m.replace('android:label="NTSC Cam Beta 1.3"', 'android:label="RVHS"')
if 'android:label="RVHS"' not in m:
    raise SystemExit("Could not set RVHS launcher label")
manifest.write_text(m)

text = MAIN.read_text()

# Exact Camera2 FPS ranges. Never silently replace 60 FPS with 30 FPS.
text = replace_once(
    text,
    "import android.hardware.camera2.CaptureRequest\n",
    "import android.hardware.camera2.CaptureRequest\nimport android.hardware.camera2.CameraCharacteristics\n",
    "Camera2 FPS capability import"
)
text = replace_once(
    text,
    "    private var targetFps = 30\n",
    "    private var targetFps = 30\n"
    "    private var activeTargetFps = 30\n"
    "    private var activeResolutionIndex = 1\n"
    "    @Volatile private var measuredInputFps = 0\n"
    "    private var fpsWindowStartNs = 0L\n"
    "    private var fpsWindowFrames = 0\n"
    "    private var lastFpsWarningMs = 0L\n",
    "strict FPS state"
)

BIND_CAMERA = r'''    private fun bindCamera() {
        val provider = cameraProvider ?: return
        refreshCameraList()
        val selected = availableCameras.getOrNull(selectedCameraIndex) ?: return
        val selectedId = cameraId(selected)
        val requestedRate = targetFps

        val supportedRanges = try {
            Camera2CameraInfo.from(selected).getCameraCharacteristic(
                CameraCharacteristics.CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES
            )?.toList() ?: emptyList()
        } catch (_: Exception) {
            emptyList()
        }
        val hasExactRate = supportedRanges.any { it.lower == requestedRate && it.upper == requestedRate }
        if (!hasExactRate) {
            targetFps = activeTargetFps
            fpsButton.text = "$activeTargetFps\nFPS"
            toast("$requestedRate FPS is not exposed as a fixed Camera2 mode on this lens. Kept $activeTargetFps FPS.")
            return
        }
        if (requestedRate == 60 && resolutionIndex > 1) {
            targetFps = activeTargetFps
            resolutionIndex = activeResolutionIndex
            fpsButton.text = "$activeTargetFps\nFPS"
            resolutionButton.text = resolutionLabels[activeResolutionIndex]
            toast("RVHS keeps 60 FPS at SD/HD analysis resolution. Select HD or use 30 FPS for FHD.")
            return
        }

        val selector = CameraSelector.Builder().addCameraFilter { infos ->
            infos.filter { cameraId(it) == selectedId }
        }.build()

        val resolutionSelector = ResolutionSelector.Builder()
            .setAspectRatioStrategy(AspectRatioStrategy.RATIO_4_3_FALLBACK_AUTO_STRATEGY)
            .setResolutionStrategy(
                ResolutionStrategy(
                    requestedSizes[resolutionIndex],
                    ResolutionStrategy.FALLBACK_RULE_CLOSEST_HIGHER_THEN_LOWER
                )
            )
            .build()

        fun createAnalysis(rate: Int): ImageAnalysis {
            val builder = ImageAnalysis.Builder()
                .setResolutionSelector(resolutionSelector)
                .setOutputImageFormat(ImageAnalysis.OUTPUT_IMAGE_FORMAT_RGBA_8888)
                .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
            Camera2Interop.Extender(builder).setCaptureRequestOption(
                CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE, Range(rate, rate)
            )
            return builder.build().also { useCase ->
                useCase.setAnalyzer(cameraExecutor) { image -> analyze(image) }
            }
        }

        provider.unbindAll()
        try {
            boundCamera = provider.bindToLifecycle(this, selector, createAnalysis(requestedRate))
            activeTargetFps = requestedRate
            activeResolutionIndex = resolutionIndex
            fpsWindowStartNs = 0L
            fpsWindowFrames = 0
            setTorch(flashEnabled)
            updateCameraStatus()
            fpsButton.text = "$activeTargetFps\nFPS"
            fpsButton.contentDescription = "Camera frame-rate target locked to $activeTargetFps FPS"
        } catch (error: Exception) {
            val failedRate = requestedRate
            targetFps = activeTargetFps
            resolutionIndex = activeResolutionIndex
            fpsButton.text = "$activeTargetFps\nFPS"
            resolutionButton.text = resolutionLabels[activeResolutionIndex]
            val reason = error.message ?: "unsupported mode"
            toast("Could not bind fixed $failedRate FPS at this resolution: " + reason)
            try {
                boundCamera = provider.bindToLifecycle(this, selector, createAnalysis(activeTargetFps))
                setTorch(flashEnabled)
                updateCameraStatus()
            } catch (restoreError: Exception) {
                toast("Camera restore failed: " + (restoreError.message ?: "unknown error"))
            }
        }
    }

'''
text = replace_method(
    text,
    "    private fun bindCamera() {",
    "    private fun analyze(image: ImageProxy) {",
    BIND_CAMERA,
    "strict Camera2 frame-rate binding"
)

FPS_MONITOR = r'''    private fun recordInputFrameRate() {
        val now = System.nanoTime()
        if (fpsWindowStartNs == 0L) {
            fpsWindowStartNs = now
            fpsWindowFrames = 1
            return
        }
        fpsWindowFrames += 1
        val elapsed = now - fpsWindowStartNs
        if (elapsed < 1_000_000_000L) return
        val measured = (fpsWindowFrames * 1_000_000_000.0 / elapsed).toInt()
        measuredInputFps = measured
        fpsWindowStartNs = now
        fpsWindowFrames = 0
        val expected = targetFps
        val wallTime = System.currentTimeMillis()
        if (measured < expected - 2 && wallTime - lastFpsWarningMs > 8000L) {
            lastFpsWarningMs = wallTime
            runOnUiThread {
                if (::fpsButton.isInitialized) {
                    fpsButton.contentDescription = "Target $expected FPS; analyzer currently receives $measured FPS"
                }
                toast("Effect pipeline receives $measured/$expected FPS. Device/GPU cannot sustain this effect load.")
            }
        }
    }

'''
if "private fun recordInputFrameRate()" not in text:
    anchor = "    private fun analyze(image: ImageProxy) {"
    if anchor not in text:
        raise SystemExit("Could not insert FPS monitor")
    text = text.replace(anchor, FPS_MONITOR + anchor, 1)
text = replace_once(
    text,
    "    private fun analyze(image: ImageProxy) {\n        try {\n",
    "    private fun analyze(image: ImageProxy) {\n         recordInputFrameRate()\n         try {\n",
    "measure processed camera frames"
)

# Debounce NTSCRT look updates. SeekBar emits many values while dragging;
# nativeSetLook can rebuild a filter graph, so only apply the latest value
# after the drag pauses. Keep native calls serialized on cameraExecutor.
text = replace_once(
    text,
    "    private var activeNtscrtLook = defaultNtscrtLook()\n",
    "    private var activeNtscrtLook = defaultNtscrtLook()\n"
    "    private val ntscrtLookStates = LinkedHashMap<String, JSONObject>()\n"
    "    @Volatile private var activeNtscrtLookKey = \"NTSC · Default\"\n"
    "    private val ntscrtApplyHandler = Handler(Looper.getMainLooper())\n"
    "    private var pendingNtscrtApply: Runnable? = null\n",
    "per-filter state and debounced native apply"
)

SCHEDULE_APPLY = r'''    private fun scheduleNtscrtLookApply(delayMs: Long = 0L) {
        pendingNtscrtApply?.let { ntscrtApplyHandler.removeCallbacks(it) }
        val key = activeNtscrtLookKey
        val task = Runnable {
            if (key != activeNtscrtLookKey || ntscrtHandle == 0L) return@Runnable
            val snapshot = try { JSONObject(activeNtscrtLook.toString()) } catch (_: Exception) { return@Runnable }
            val handle = ntscrtHandle
            try {
                cameraExecutor.execute {
                    if (handle == ntscrtHandle && handle != 0L && key == activeNtscrtLookKey) {
                        val ok = try { NtscrtNative.nativeSetLook(handle, snapshot.toString()) } catch (_: Throwable) { false }
                        if (!ok) runOnUiThread { toast("NTSCRT could not apply this filter value") }
                    }
                }
            } catch (_: Exception) {
                runOnUiThread { toast("NTSCRT update queue is unavailable") }
            }
        }
        pendingNtscrtApply = task
        if (delayMs <= 0L) ntscrtApplyHandler.post(task)
        else ntscrtApplyHandler.postDelayed(task, delayMs)
    }

'''
if "private fun scheduleNtscrtLookApply(" not in text:
    anchor = "    private fun defaultNtscrtLook(): JSONObject ="
    if anchor not in text:
        raise SystemExit("NTSCRT helper insertion point missing")
    text = text.replace(anchor, SCHEDULE_APPLY + anchor, 1)

SET_ACTIVE = r'''    private fun setActiveNtscrtLook(value: JSONObject, label: String) {
        try {
            ntscrtLookStates[activeNtscrtLookKey] = JSONObject(activeNtscrtLook.toString())
        } catch (_: Exception) { }
        val restored = ntscrtLookStates[label] ?: value
        activeNtscrtLook = JSONObject(restored.toString())
        activeNtscrtLookKey = label
        ntscrtLookStates[label] = JSONObject(activeNtscrtLook.toString())
        scheduleNtscrtLookApply()
        filterButton.contentDescription = label
        toast(if (ntscrtHandle != 0L) label else "$label · NTSCRT unavailable")
    }

'''
text = replace_method(
    text,
    "    private fun setActiveNtscrtLook(value: JSONObject, label: String) {",
    "    private fun buildNightshotPlusLook(): JSONObject {",
    SET_ACTIVE,
    "preserve look state independently by filter"
)

WRITE_VALUE = r'''    private fun writeNtscrtValue(stage: String, id: String, value: Any) {
        val root = JSONObject(activeNtscrtLook.toString())
        val section = root.optJSONObject(stage) ?: JSONObject()
        val key = if (stage == "shader") "params" else if (stage == "ntsc") "settings" else "values"
        val values = section.optJSONObject(key) ?: JSONObject()
        values.put(id, value)
        section.put("enabled", true).put(key, values)
        root.put(stage, section)
        activeNtscrtLook = root
        ntscrtLookStates[activeNtscrtLookKey] = JSONObject(root.toString())
        scheduleNtscrtLookApply(120L)
    }

'''
text = replace_method(
    text,
    "    private fun writeNtscrtValue(stage: String, id: String, value: Any) {",
    "    private fun showNtscrtStageControls(stage: String) {",
    WRITE_VALUE,
    "debounce per-filter parameter writes"
)

text = replace_once(
    text,
    "            activeNtscrtLook = root\n"
    "            if (ntscrtHandle != 0L) NtscrtNative.nativeSetLook(ntscrtHandle, root.toString())",
    "            activeNtscrtLook = root\n"
    "            ntscrtLookStates[activeNtscrtLookKey] = JSONObject(root.toString())\n"
    "            scheduleNtscrtLookApply(120L)",
    "trackpad tracking/noise per-look state"
)

text = replace_once(
    text,
    "                            max = 1000\n"
    "                            progress = (((value - minValue) / (maxValue - minValue)).coerceIn(0.0, 1.0) * 1000).toInt()",
    "                            max = 1000\n"
    "                            minHeight = dp(44)\n"
    "                            isEnabled = true\n"
    "                            progress = (((value - minValue) / (maxValue - minValue)).coerceIn(0.0, 1.0) * 1000).toInt()",
    "larger active filter sliders"
)
text = replace_once(
    text,
    "                        list.addView(seek)\n",
    "                        list.addView(seek, LinearLayout.LayoutParams(MATCH_PARENT, dp(48)))\n",
    "slider layout touch area"
)

# Remove the source/license menu entry completely.
text = replace_once(
    text,
    '            "Sony NightShot Plus",\n            "Source code & licenses"\n',
    '            "Sony NightShot Plus"\n',
    "remove source menu entry"
)
text = replace_once(
    text,
    '                    7 -> showNtscrtSources()\n',
    "",
    "remove source menu action"
)
text = replace_method(
    text,
    "    private fun showNtscrtSources() {",
    "    private fun railLabel(",
    "",
    "remove source/license dialog method"
)

# Remove any remaining dispatch reference to the removed source/license screen.
text = text.replace("showNtscrtSources()", "Unit")
if "showNtscrtSources" in text:
    raise SystemExit("Source/license UI reference remains in MainActivity")

# Rename user-facing app titles, but keep NTSCRT/NTSC engine identifiers.
for old, new in [
    ('"NTSC CAM · BETA 1.5"', '"RVHS · 1.1"'),
    ('"NTSC CAM · BETA 1.4"', '"RVHS · 1.1"'),
    ('"NTSC CAM · BETA 1.3"', '"RVHS · 1.1"'),
    ('"FILTER · NTSCRT 0.30.3"', '"Filter"'),
    ('"VCR CONFIGURATION"', '"Setting"'),
]:
    text = text.replace(old, new)

MAIN.write_text(text)

# Avoid rebuilding date/time formatters on every processed frame.
frame = FRAME.read_text()
frame = replace_once(
    frame,
    "    private var smoothZoom = 1f\n",
    "    private var smoothZoom = 1f\n"
    "    private var cachedMinute = Long.MIN_VALUE\n"
    "    private var cachedDate = \"\"\n"
    "    private var cachedTime = \"\"\n",
    "cache OSD clock fields"
)
frame = replace_once(
    frame,
    '        val now = Date()\n'
    '        val date = SimpleDateFormat("MMM dd \'\'yy", Locale.US).format(now).uppercase(Locale.US)\n'
    '        val time = SimpleDateFormat("a  h:mm", Locale.US).format(now).uppercase(Locale.US)\n',
    '        val nowMs = System.currentTimeMillis()\n'
    '        val minute = nowMs / 60000L\n'
    '        if (minute != cachedMinute) {\n'
    '            val now = Date(nowMs)\n'
    '            cachedDate = SimpleDateFormat("MMM dd \'\'yy", Locale.US).format(now).uppercase(Locale.US)\n'
    '            cachedTime = SimpleDateFormat("a  h:mm", Locale.US).format(now).uppercase(Locale.US)\n'
    '            cachedMinute = minute\n'
    '        }\n'
    '        val date = cachedDate\n'
    '        val time = cachedTime\n',
    "cache OSD date/time formatting"
)
FRAME.write_text(frame)

print("RVHS 1.1 applied: native Beta 1.5/NTSCRT preserved, exact FPS mode with rollback, debounced filter sliders and independent per-look state.")
