#!/usr/bin/env python3
"""Apply the separate NTSCRT 0.30.3 Android integration after Beta 1.3."""
from pathlib import Path
import os, shutil, sys

ROOT = Path.cwd()
APP = ROOT / "ntsc-android"
NTSCRT = Path(sys.argv[1] if len(sys.argv) > 1 else os.environ.get("NTSCRT_DIR", ""))
if not (APP / "app/src/main/java/com/ntscandroid/app/MainActivity.kt").is_file():
    raise SystemExit("ntsc-android app not found; run the Beta 1.3 assembly step first")
if not (NTSCRT / "port/engine/Cargo.toml").is_file():
    raise SystemExit("NTSCRT v0.30.3 source directory is missing")

# Keep the upstream engine as its own source tree and Cargo workspace.
port_cargo = NTSCRT / "port/Cargo.toml"
cargo_text = port_cargo.read_text()
if '"android-jni"' not in cargo_text:
    cargo_text = cargo_text.replace(
        'members = ["engine", "media", "codec", "spike", "app", "ae-glitch"]',
        'members = ["engine", "media", "codec", "spike", "app", "ae-glitch", "android-jni"]'
    )
    port_cargo.write_text(cargo_text)

jni_dest = NTSCRT / "port/android-jni"
if jni_dest.exists():
    shutil.rmtree(jni_dest)
shutil.copytree(ROOT / "beta-1.4/ntscrt-jni", jni_dest)

assets = APP / "app/src/main/assets/ntscrt"
(assets / "presets").mkdir(parents=True, exist_ok=True)
(assets / "shaders").mkdir(parents=True, exist_ok=True)
shutil.copytree(NTSCRT / "presets", assets / "presets", dirs_exist_ok=True)
shader_src = NTSCRT / "Vendor/slang-shaders"
for folder in ("crt", "include", "shaders"):
    src = shader_src / folder
    if src.is_dir():
        shutil.copytree(src, assets / "shaders" / folder, dirs_exist_ok=True)
for name in ("LICENSE", "THIRD_PARTY_NOTICES.md"):
    src = NTSCRT / name
    if src.is_file():
        shutil.copy2(src, assets / name)
licenses = NTSCRT / "port/licenses"
if licenses.is_dir():
    shutil.copytree(licenses, assets / "licenses", dirs_exist_ok=True)

java_dir = APP / "app/src/main/java/com/ntscandroid/app"
shutil.copy2(ROOT / "beta-1.4/src/NtscrtNative.kt", java_dir / "NtscrtNative.kt")
main = java_dir / "MainActivity.kt"
text = main.read_text()

def replace_once(old, new, label):
    global text
    if new in text:
        return
    if old not in text:
        raise SystemExit("Beta 1.3 MainActivity patch point missing: " + label)
    text = text.replace(old, new, 1)

replace_once("import android.widget.Button\n", "import android.widget.Button\nimport android.widget.CheckBox\n", "CheckBox import")
replace_once("import java.nio.ByteBuffer\n", "import java.nio.ByteBuffer\nimport java.io.File\nimport java.io.FileOutputStream\nimport org.json.JSONArray\nimport org.json.JSONObject\nimport java.util.Locale\n", "asset and JSON imports")
replace_once("private var nativeHandle = 0L\n", """private var nativeHandle = 0L
    private var ntscrtHandle = 0L
    @Volatile private var ntscrtFrame = 0L
    private var ntscrtShaderDirectory = ""
    private var ntscrtSchema: JSONObject? = null
    private var activeNtscrtLook = defaultNtscrtLook()
    private var lookBeforeNightshot: JSONObject? = null
""", "native handles")
replace_once("@Volatile private var fisheyeEnabled = true", "@Volatile private var fisheyeEnabled = false", "fisheye default")
replace_once("nativeHandle = NtscNative.create()\n        frameProcessor", """nativeHandle = NtscNative.create()
        ntscrtShaderDirectory = prepareNtscrtAssets()
        ntscrtHandle = try { NtscrtNative.nativeCreate(ntscrtShaderDirectory) } catch (_: Throwable) { 0L }
        ntscrtSchema = try { JSONObject(NtscrtNative.nativeDescribe(ntscrtShaderDirectory)) } catch (_: Throwable) { null }
        if (ntscrtHandle != 0L) NtscrtNative.nativeSetLook(ntscrtHandle, activeNtscrtLook.toString())
        frameProcessor""", "NTSCRT init")
replace_once("if (nativeHandle != 0L) NtscNative.destroy(nativeHandle)\n        nativeHandle = 0L", """if (ntscrtHandle != 0L) NtscrtNative.nativeDestroy(ntscrtHandle)
        ntscrtHandle = 0L
        if (nativeHandle != 0L) NtscNative.destroy(nativeHandle)
        nativeHandle = 0L""", "NTSCRT destroy")
replace_once("""            frameProcessor.processInPlace(
                dst, outWidth, outHeight, zoomTarget, nightVisionActive, osdMode,
                recordingActive, recordingStartedAtMs
            )""", """            frameProcessor.processInPlace(
                dst, outWidth, outHeight, zoomTarget, false, osdMode,
                recordingActive, recordingStartedAtMs
            )""", "use NTSCRT NightShot instead of legacy green tint")
replace_once("val ok = NtscNative.process(h, plane.buffer, plane.rowStride, srcWidth, srcHeight, rotation, frontLens, dst)\n            if (!ok)", """plane.buffer.position(0)
            val currentFrame = ntscrtFrame++
            val ntscrtOk = ntscrtHandle != 0L && try {
                NtscrtNative.nativeProcess(ntscrtHandle, plane.buffer, plane.rowStride, srcWidth, srcHeight,
                    rotation, frontLens, dst, currentFrame)
            } catch (_: Throwable) { false }
            val ok = ntscrtOk || NtscNative.process(h, plane.buffer, plane.rowStride, srcWidth, srcHeight, rotation, frontLens, dst)
            if (!ok)""", "camera NTSCRT frame processing")
replace_once("""        rail.addView(resolutionButton, LinearLayout.LayoutParams(MATCH_PARENT, dp(64)))
        return rail""", """        rail.addView(resolutionButton, LinearLayout.LayoutParams(MATCH_PARENT, dp(64)).apply { bottomMargin = dp(9) })
        filterButton = VhsButton(this, "FILTER", VhsPalette.purple).apply {
            textSize = 12f
            setOnClickListener { playClick(); showNtscrtFilterDialog() }
        }
        rail.addView(filterButton, LinearLayout.LayoutParams(MATCH_PARENT, dp(58)))
        return rail""", "move Filter below resolution")
replace_once("""        rail.addView(railLabel("FILTER", VhsPalette.purple), LinearLayout.LayoutParams(MATCH_PARENT, dp(24)))
        filterButton = VhsButton(this, "▤", VhsPalette.purple).apply { textSize = 26f; setOnClickListener {
            filterIndex = (filterIndex + 1) % presets.size
            applyPreset(filterIndex)
            playClick()
            toast(presets[filterIndex].name)
        } }
        rail.addView(filterButton, LinearLayout.LayoutParams(MATCH_PARENT, dp(64)))
""", "", "remove old right rail filter")
replace_once("""    private fun setTrackingNoise(track: Float, noise: Float) {
        trackingLevel = track.coerceIn(0f, 1f)
        noiseLevel = noise.coerceIn(0f, 1f)
        parameterValues[6] = trackingLevel
        parameterValues[2] = noiseLevel
        if (nativeHandle != 0L) {
            NtscNative.setParam(nativeHandle, 6, trackingLevel)
            NtscNative.setParam(nativeHandle, 2, noiseLevel)
        }
        sliders.getOrNull(6)?.progress = (trackingLevel * 100f).toInt()
        sliders.getOrNull(2)?.progress = (noiseLevel * 100f).toInt()
    }""", """    private fun setTrackingNoise(track: Float, noise: Float) {
        trackingLevel = track.coerceIn(0f, 1f)
        noiseLevel = noise.coerceIn(0f, 1f)
        parameterValues[6] = trackingLevel
        parameterValues[2] = noiseLevel
        if (nativeHandle != 0L && ntscrtHandle == 0L) {
            NtscNative.setParam(nativeHandle, 6, trackingLevel)
            NtscNative.setParam(nativeHandle, 2, noiseLevel)
        }
        try {
            val root = JSONObject(activeNtscrtLook.toString())
            val glitch = root.optJSONObject("glitch") ?: JSONObject()
            val values = glitch.optJSONObject("values") ?: JSONObject()
            values.put("vcr", 1.0)
            values.put("tracking_offset", trackingLevel.toDouble() * 2.0 - 1.0)
            values.put("signal_strength", 1.0 - noiseLevel.toDouble())
            glitch.put("enabled", true).put("values", values)
            root.put("glitch", glitch)
            activeNtscrtLook = root
            if (ntscrtHandle != 0L) NtscrtNative.nativeSetLook(ntscrtHandle, root.toString())
        } catch (_: Throwable) { }
        sliders.getOrNull(6)?.progress = (trackingLevel * 100f).toInt()
        sliders.getOrNull(2)?.progress = (noiseLevel * 100f).toInt()
    }""", "map tracking gesture into NTSCRT VCR controls")
replace_once("""    private fun cycleFlashNightVision() {
        lightMode = (lightMode + 1) % 3
        when (lightMode) {
            0 -> {
                setTorch(false)
                nightVisionActive = false
                flashButton.text = "FLASH"
                flashButton.stateStyle(false, VhsPalette.yellow)
            }
            1 -> {
                nightVisionActive = false
                setTorch(true)
                flashButton.text = "FLASH\\nON"
                flashButton.stateStyle(true, VhsPalette.yellow)
                if (!torchSupported()) toast("Flash is not available on this camera")
            }
            2 -> {
                setTorch(false)
                nightVisionActive = true
                flashButton.text = "NIGHT\\nVISION"
                flashButton.stateStyle(true, 0xFFB7E9B7.toInt())
            }
        }
        glRenderer.setEffects(false, fisheyeEnabled)
        playClick()
    }""", """    private fun cycleFlashNightVision() {
        lightMode = (lightMode + 1) % 3
        when (lightMode) {
            0 -> {
                setTorch(false)
                nightVisionActive = false
                lookBeforeNightshot?.let { setActiveNtscrtLook(JSONObject(it.toString()), "Previous filter") }
                lookBeforeNightshot = null
                flashButton.text = "FLASH"
                flashButton.stateStyle(false, VhsPalette.yellow)
            }
            1 -> {
                if (nightVisionActive) {
                    lookBeforeNightshot?.let { setActiveNtscrtLook(JSONObject(it.toString()), "Previous filter") }
                    lookBeforeNightshot = null
                }
                nightVisionActive = false
                setTorch(true)
                flashButton.text = "FLASH\\nON"
                flashButton.stateStyle(true, VhsPalette.yellow)
                if (!torchSupported()) toast("Flash is not available on this camera")
            }
            2 -> {
                setTorch(false)
                if (!nightVisionActive) lookBeforeNightshot = JSONObject(activeNtscrtLook.toString())
                nightVisionActive = true
                setActiveNtscrtLook(buildNightshotPlusLook(), "Sony NightShot Plus")
                toast("CCD-style NightShot simulation · RGB approximation")
                flashButton.text = "NIGHT\\nSHOT"
                flashButton.stateStyle(true, 0xFFB7E9B7.toInt())
            }
        }
        glRenderer.setEffects(false, fisheyeEnabled)
        playClick()
    }""", "route Flash Night Vision only through NightShot Plus")
replace_once("private fun showTuneDialog() {", 'private fun showTuneDialog() { showNtscrtStageControls("ntsc") }\n\n    private fun showLegacyTuneDialog() {', "route TUNE to NTSCRT")
replace_once('setTitle("NTSC CAM · BETA 1.3")', 'setTitle("NTSC CAM · BETA 1.4")', "Beta version title")
replace_once('Night Vision is toggled from the Flash button', 'NightShot Plus is toggled from the Flash button', "NightShot menu text")
replace_once('android.widget.Toast.LENGTH_SHORT)', 'android.widget.Toast.LENGTH_SHORT)', "sanity")

HELPERS = r'''
    private fun prepareNtscrtAssets(): String {
        val root = File(filesDir, "ntscrt")
        fun copyTree(assetPath: String, dest: File) {
            val children = try { assets.list(assetPath) ?: emptyArray() } catch (_: Exception) { emptyArray() }
            if (children.isNotEmpty()) {
                dest.mkdirs()
                for (child in children) copyTree("$assetPath/$child", File(dest, child))
            } else {
                try {
                    dest.parentFile?.mkdirs()
                    assets.open(assetPath).use { input -> FileOutputStream(dest).use { output -> input.copyTo(output) } }
                } catch (_: Exception) { }
            }
        }
        copyTree("ntscrt/shaders", File(root, "shaders"))
        copyTree("ntscrt/presets", File(root, "presets"))
        return File(root, "shaders").absolutePath
    }

    private fun defaultNtscrtLook(): JSONObject = JSONObject()
        .put("version", 3)
        .put("ntsc", JSONObject().put("enabled", true).put("settings", JSONObject()))
        .put("downscale", JSONObject().put("enabled", false).put("width", 720).put("method", "nearest"))
        .put("digital", JSONObject().put("enabled", false).put("values", JSONObject()))
        .put("glitch", JSONObject().put("enabled", false).put("values", JSONObject()))
        .put("shader", JSONObject().put("enabled", false).put("preset", "glow_gauss").put("params", JSONObject()))

    private fun setActiveNtscrtLook(value: JSONObject, label: String) {
        activeNtscrtLook = value
        val ok = ntscrtHandle != 0L && try { NtscrtNative.nativeSetLook(ntscrtHandle, value.toString()) } catch (_: Throwable) { false }
        filterButton.contentDescription = label
        toast(if (ok) label else "$label · NTSCRT unavailable, using legacy NTSC")
    }

    private fun buildNightshotPlusLook(): JSONObject {
        val look = defaultNtscrtLook()
        // NTSCRT's CCD/video path: one-chip camcorder sensor, low-light
        // gain/noise and interline vertical smear, followed by analog VCR.
        val digital = JSONObject()
            .put("frame_rate", 30.0)
            .put("fields", 0.0)
            .put("sensor", 2.0)
            .put("smear", 0.9)
            .put("aliasing", 0.12)
            .put("sensor_noise", 0.5)
            .put("low_light_noise", 0.8)
            .put("noise_reduction", 0.12)
            .put("ccd_response", 0.7)
            .put("white_balance", 0.0)
            .put("tint", -0.9)
            .put("saturation", 0.22)
            .put("sharpening", 0.15)
            .put("sharpening_width", 2.0)
        look.put("digital", JSONObject().put("enabled", true).put("values", digital))
        look.put("downscale", JSONObject().put("enabled", true).put("width", 640).put("method", "nearest"))
        val vcr = JSONObject()
            .put("vcr", 1.0)
            .put("tracking_offset", 0.45)
            .put("signal_strength", 0.85)
            .put("head_switch", 0.5)
            .put("head_wear", 0.2)
            .put("tape_wear", 0.25)
            .put("tape_dropouts", 0.12)
            .put("tape_scratches", 0.05)
            .put("transport_flutter", 0.15)
            .put("brightness", 0.0)
        look.put("glitch", JSONObject().put("enabled", true).put("values", vcr))
        return look
    }

    private fun showNtscrtFilterDialog() {
        val choices = arrayOf(
            "NTSC · Default",
            "NTSCRT Looks · 51 presets",
            "Digital Video · 6 formats",
            "Glitch / VCR · 37 controls",
            "CRT Shader · 7 shaders",
            "NTSC controls",
            "Sony NightShot Plus",
            "Source code & licenses"
        )
        AlertDialog.Builder(this).setTitle("FILTER · NTSCRT 0.30.3")
            .setItems(choices) { _, which ->
                when (which) {
                    0 -> setActiveNtscrtLook(defaultNtscrtLook(), "NTSC · Default")
                    1 -> showNtscrtPresetPicker()
                    2 -> showNtscrtDigitalFormats()
                    3 -> {
                        val look = defaultNtscrtLook()
                        look.put("glitch", JSONObject().put("enabled", true).put("values", JSONObject().put("vcr", 1.0)))
                        setActiveNtscrtLook(look, "Glitch / VCR")
                        showNtscrtStageControls("glitch")
                    }
                    4 -> showNtscrtShaderPicker()
                    5 -> showNtscrtStageControls("ntsc")
                    6 -> {
                        lookBeforeNightshot = JSONObject(activeNtscrtLook.toString())
                        setActiveNtscrtLook(buildNightshotPlusLook(), "Sony NightShot Plus")
                        toast("CCD-style NightShot simulation · RGB approximation; phone IR-cut filter remains")
                    }
                    7 -> showNtscrtSources()
                }
            }.setNegativeButton("CLOSE", null).show()
    }

    private fun showNtscrtPresetPicker() {
        val names = try { assets.list("ntscrt/presets")?.filter { it.endsWith(".json") }?.sorted() ?: emptyList() } catch (_: Exception) { emptyList() }
        if (names.isEmpty()) { toast("NTSCRT presets are missing"); return }
        AlertDialog.Builder(this).setTitle("NTSCRT LOOKS · \${names.size}")
            .setItems(names.map { it.removeSuffix(".json") }.toTypedArray()) { _, index ->
                try {
                    val raw = assets.open("ntscrt/presets/\${names[index]}").bufferedReader().use { it.readText() }
                    val look = JSONObject(raw)
                    setActiveNtscrtLook(look, names[index].removeSuffix(".json"))
                } catch (e: Exception) { toast("Preset load failed: \${e.message}") }
            }.setNegativeButton("BACK", null).show()
    }

    private fun showNtscrtDigitalFormats() {
        val formats = ntscrtSchema?.optJSONArray("digitalFormats") ?: JSONArray()
        if (formats.length() == 0) { toast("Digital Video schema unavailable"); return }
        val items = Array(formats.length()) { i -> formats.optJSONObject(i)?.optString("name", "Format $i") ?: "Format $i" }
        AlertDialog.Builder(this).setTitle("DIGITAL VIDEO FORMAT")
            .setItems(items) { _, index ->
                val f = formats.optJSONObject(index) ?: return@setItems
                val look = defaultNtscrtLook()
                look.put("digital", JSONObject().put("enabled", true).put("values", f.optJSONObject("values") ?: JSONObject()))
                look.put("downscale", JSONObject().put("enabled", true).put("width", f.optInt("width", 640)).put("method", "nearest"))
                setActiveNtscrtLook(look, f.optString("name", "Digital Video"))
                showNtscrtStageControls("digital")
            }.setNegativeButton("BACK", null).show()
    }

    private fun showNtscrtShaderPicker() {
        val shaders = ntscrtSchema?.optJSONArray("crtShaders") ?: JSONArray()
        if (shaders.length() == 0) { toast("CRT shader list unavailable"); return }
        val items = Array(shaders.length()) { i -> shaders.optJSONObject(i)?.optString("name", "Shader $i") ?: "Shader $i" }
        AlertDialog.Builder(this).setTitle("CRT SHADER")
            .setItems(items) { _, index ->
                val shader = shaders.optJSONObject(index) ?: return@setItems
                ntscrtSchema?.put("shader", shader.optJSONArray("params") ?: JSONArray())
                val look = defaultNtscrtLook()
                look.put("shader", JSONObject().put("enabled", true).put("preset", shader.optString("id")).put("params", JSONObject()))
                look.put("downscale", JSONObject().put("enabled", true).put("width", 640).put("method", "nearest"))
                setActiveNtscrtLook(look, shader.optString("name", "CRT"))
                showNtscrtStageControls("shader")
            }.setNegativeButton("BACK", null).show()
    }

    private fun flattenNtscrtSchema(nodes: JSONArray, out: MutableList<JSONObject>) {
        for (i in 0 until nodes.length()) {
            val node = nodes.optJSONObject(i) ?: continue
            val kind = node.optString("type")
            if (kind == "group" || kind == "section") flattenNtscrtSchema(node.optJSONArray("children") ?: JSONArray(), out)
            else out.add(node)
        }
    }

    private fun writeNtscrtValue(stage: String, id: String, value: Any) {
        val root = JSONObject(activeNtscrtLook.toString())
        val section = root.optJSONObject(stage) ?: JSONObject()
        val key = if (stage == "shader") "params" else if (stage == "ntsc") "settings" else "values"
        val values = section.optJSONObject(key) ?: JSONObject()
        values.put(id, value)
        section.put("enabled", true).put(key, values)
        root.put(stage, section)
        activeNtscrtLook = root
        if (ntscrtHandle != 0L) try { NtscrtNative.nativeSetLook(ntscrtHandle, root.toString()) } catch (_: Throwable) { }
    }

    private fun showNtscrtStageControls(stage: String) {
        val schema = ntscrtSchema ?: run { toast("NTSCRT settings schema unavailable"); return }
        val nodes = schema.optJSONArray(stage) ?: JSONArray()
        val controls = ArrayList<JSONObject>()
        flattenNtscrtSchema(nodes, controls)
        if (controls.isEmpty()) { toast("No $stage controls found"); return }

        val section = activeNtscrtLook.optJSONObject(stage) ?: JSONObject()
        val valuesKey = if (stage == "shader") "params" else if (stage == "ntsc") "settings" else "values"
        val current = section.optJSONObject(valuesKey) ?: JSONObject()
        val scroll = ScrollView(this)
        val list = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(8), dp(16), dp(8))
        }
        val grouped = controls.groupBy { it.optString("group", it.optString("section", "")) }
        for ((group, entries) in grouped) {
            if (group.isNotBlank()) list.addView(TextView(this).apply {
                text = group.uppercase(); textSize = 12f; setTextColor(VhsPalette.purple)
                setPadding(0, dp(12), 0, dp(4))
            })
            for (item in entries) {
                val id = item.optString("id")
                val label = item.optString("label", id)
                val control = item.optJSONObject("control")
                val type = control?.optString("type") ?: item.optString("type")
                val defaultValue = item.optDouble("default", control?.optDouble("default", 0.0) ?: 0.0)
                val value = current.optDouble(id, defaultValue)
                list.addView(TextView(this).apply { text = label; textSize = 12f; setTextColor(Color.WHITE) })
                when (type) {
                    "slider" -> {
                        val min = control?.optDouble("min", item.optDouble("min", 0.0)) ?: item.optDouble("min", 0.0)
                        val max = control?.optDouble("max", item.optDouble("max", 1.0)) ?: item.optDouble("max", 1.0)
                        if (max <= min) continue
                        val unit = control?.optString("unit", "") ?: ""
                        val valueText = TextView(this).apply { textSize = 10f; setTextColor(VhsPalette.muted) }
                        fun updateText(v: Double) { valueText.text = String.format(Locale.US, "%.3f %s", v, unit).trim() }
                        updateText(value)
                        list.addView(valueText)
                        val seek = SeekBar(this).apply {
                            max = 1000
                            progress = (((value - min) / (max - min)).coerceIn(0.0, 1.0) * 1000).toInt()
                        }
                        seek.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                            override fun onProgressChanged(bar: SeekBar?, progress: Int, fromUser: Boolean) {
                                if (!fromUser) return
                                val v = min + (max - min) * progress / 1000.0
                                updateText(v)
                                writeNtscrtValue(stage, id, v)
                            }
                            override fun onStartTrackingTouch(bar: SeekBar?) {}
                            override fun onStopTrackingTouch(bar: SeekBar?) {}
                        })
                        list.addView(seek)
                    }
                    "toggle" -> {
                        val check = CheckBox(this).apply {
                            text = "Enabled"; setTextColor(Color.WHITE)
                            isChecked = if (current.has(id)) current.optBoolean(id) else value >= 0.5
                        }
                        check.setOnCheckedChangeListener { _, checked ->
                            writeNtscrtValue(stage, id, if (stage == "ntsc") checked else if (checked) 1.0 else 0.0)
                        }
                        list.addView(check)
                    }
                    "choice" -> {
                        val options = control?.optJSONArray("options") ?: item.optJSONArray("options") ?: JSONArray()
                        val labels = ArrayList<String>()
                        val rawValues = ArrayList<Double>()
                        for (k in 0 until options.length()) {
                            val option = options.opt(k)
                            if (option is JSONObject) {
                                labels.add(option.optString("label", "Option $k"))
                                rawValues.add(option.optDouble("value", k.toDouble()))
                            } else {
                                labels.add(option.toString())
                                rawValues.add(k.toDouble())
                            }
                        }
                        if (labels.isNotEmpty()) {
                            var index = rawValues.indexOfFirst { kotlin.math.abs(it - value) < 0.0001 }.coerceAtLeast(0)
                            val choice = VhsButton(this, labels[index])
                            choice.setOnClickListener {
                                index = (index + 1) % labels.size
                                choice.text = labels[index]
                                writeNtscrtValue(stage, id, rawValues[index])
                            }
                            list.addView(choice, LinearLayout.LayoutParams(MATCH_PARENT, dp(40)))
                        }
                    }
                    "seed" -> {
                        var seed = value.toInt().coerceAtLeast(1)
                        val next = VhsButton(this, "CASSETTE #$seed · NEXT")
                        next.setOnClickListener { seed++; next.text = "CASSETTE #$seed · NEXT"; writeNtscrtValue(stage, id, seed.toDouble()) }
                        list.addView(next, LinearLayout.LayoutParams(MATCH_PARENT, dp(40)))
                    }
                }
                item.optString("description").takeIf { it.isNotBlank() }?.let { help ->
                    list.addView(TextView(this).apply { text = help; textSize = 10f; setTextColor(VhsPalette.muted) })
                }
            }
        }
        scroll.addView(list)
        AlertDialog.Builder(this).setTitle("NTSCRT · $stage CONTROLS")
            .setView(scroll).setPositiveButton("DONE", null).show()
    }

    private fun showNtscrtSources() {
        val items = arrayOf(
            "NTSCRT 0.30.3 · Source",
            "PowerShot Three.js · NightShot Plus",
            "VHS Decode · TBC to Video Export Guide"
        )
        val urls = arrayOf(
            "https://github.com/finnmckenty/NTSCRT/tree/v0.30.3",
            "https://github.com/cl0nazepamm/powershot-threejs/blob/master/src/nightshot.js",
            "https://github.com/oyvindln/vhs-decode/wiki/TBC-to-Video-Export-Guide"
        )
        AlertDialog.Builder(this).setTitle("SOURCE CODE & LICENSES").setItems(items) { _, which ->
            try { startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse(urls[which]))) }
            catch (_: Exception) { toast("Cannot open source link") }
        }.setNegativeButton("CLOSE", null).show()
    }
'''
HELPERS = HELPERS.replace(r"\${", "${")
if '    private fun railLabel' not in text:
    raise SystemExit("MainActivity injection point not found")
text = text.replace('    private fun railLabel', HELPERS + '\n    private fun railLabel', 1)
main.write_text(text)

gradle_file = APP / "app/build.gradle.kts"
g = gradle_file.read_text().replace("versionCode = 4", "versionCode = 5").replace('versionName = "1.3-beta"', 'versionName = "1.4-beta"')
gradle_file.write_text(g)
print("NTSCRT Android integration sources and 51 look assets staged.")
