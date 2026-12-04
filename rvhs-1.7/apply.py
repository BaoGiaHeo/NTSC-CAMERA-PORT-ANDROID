#!/usr/bin/env python3
"""RVHS 1.7: native filter/setting sheets, isolated look editing, saved settings and VGA modes."""
from pathlib import Path

ROOT = Path.cwd()
APP = ROOT / "ntsc-android"
JAVA = APP / "app/src/main/java/com/ntscandroid/app"
MAIN = JAVA / "MainActivity.kt"
FRAME = JAVA / "VhsFrameProcessor.kt"
GRADLE = APP / "app/build.gradle.kts"

for path in (MAIN, FRAME, GRADLE):
    if not path.is_file():
        raise SystemExit("RVHS 1.7 missing source: " + str(path))

def once(src, old, new, label):
    if new in src:
        return src
    if old not in src:
        raise SystemExit("RVHS 1.7 patch point missing: " + label)
    return src.replace(old, new, 1)

def method(src, start, end, replacement, label):
    a = src.find(start)
    if a < 0:
        raise SystemExit("RVHS 1.7 method missing: " + label)
    b = src.find(end, a + len(start))
    if b < 0:
        raise SystemExit("RVHS 1.7 method boundary missing: " + label)
    return src[:a] + replacement + src[b:]


def replace_function(src, signature, replacement, label):
    start = src.find(signature)
    if start < 0:
        raise SystemExit("RVHS 1.7 function missing: " + label)
    opening = src.find("{", start + len(signature) - 1)
    if opening < 0:
        raise SystemExit("RVHS 1.7 function body missing: " + label)
    depth = 0
    i = opening
    in_string = False
    in_char = False
    line_comment = False
    block_comment = False
    escaped = False
    while i < len(src):
        ch = src[i]
        nxt = src[i + 1] if i + 1 < len(src) else ""
        if line_comment:
            if ch == "\n":
                line_comment = False
        elif block_comment:
            if ch == "*" and nxt == "/":
                block_comment = False
                i += 1
        elif in_string:
            if escaped:
                escaped = False
            elif ch == "\\":
                escaped = True
            elif ch == '"':
                in_string = False
        elif in_char:
            if escaped:
                escaped = False
            elif ch == "\\":
                escaped = True
            elif ch == "'":
                in_char = False
        elif ch == "/" and nxt == "/":
            line_comment = True
            i += 1
        elif ch == "/" and nxt == "*":
            block_comment = True
            i += 1
        elif ch == '"':
            in_string = True
        elif ch == "'":
            in_char = True
        elif ch == "{":
            depth += 1
        elif ch == "}":
            depth -= 1
            if depth == 0:
                return src[:start] + replacement + src[i + 1:]
        i += 1
    raise SystemExit("RVHS 1.7 unterminated function: " + label)

# Version/package: RVHS remains an update install of the previous app.
g = GRADLE.read_text()
g = once(g, "versionCode = 9", "versionCode = 10", "version code")
g = once(g, 'versionName = "1.6"', 'versionName = "1.7"', "version name")
if 'applicationId = "com.realvhscam.baoaka06"' not in g:
    raise SystemExit("Unexpected RVHS package id")
GRADLE.write_text(g)

# WGA is 480x360 (4:3), VGA is 640x480 (4:3). VGA stays the default.
m = MAIN.read_text()
m = once(
    m,
    "private val requestedSizes = arrayOf(Size(640, 360), Size(640, 480))",
    "private val requestedSizes = arrayOf(Size(480, 360), Size(640, 480))",
    "4:3 WGA size"
)
m = once(
    m,
    """.setAspectRatioStrategy(
                if (resolutionIndex == 0) AspectRatioStrategy.RATIO_16_9_FALLBACK_AUTO_STRATEGY
                else AspectRatioStrategy.RATIO_4_3_FALLBACK_AUTO_STRATEGY
            )""",
    ".setAspectRatioStrategy(AspectRatioStrategy.RATIO_4_3_FALLBACK_AUTO_STRATEGY)",
    "4:3 WGA/VGA aspect"
)
m = m.replace('"WGA 360P", "VGA 480P"', '"WGA 360P · 4:3", "VGA 480P · 4:3"')

# Native sheet widgets and persistent option state.
m = once(m, "import android.app.AlertDialog\n", "import android.app.AlertDialog\nimport android.app.Dialog\n", "Dialog import")
m = once(m, "import android.graphics.Color\n", "import android.graphics.Color\nimport android.graphics.drawable.ColorDrawable\n", "ColorDrawable import")
m = once(m, "import android.widget.SeekBar\n", "import android.widget.SeekBar\nimport android.widget.Switch\n", "Switch import")
m = once(
    m,
    "    @Volatile private var fisheyeEnabled = false\n",
    "    @Volatile private var fisheyeEnabled = false\n"
    "    @Volatile private var fisheyeStrength = 0.12f\n"
    "    @Volatile private var flashNightSeparate = true\n"
    "    private var resetPromptOpen = false\n",
    "saved camera option state"
)
m = once(
    m,
    "        nativeHandle = NtscNative.create()\n",
    "        loadSavedSettings()\n"
    "        nativeHandle = NtscNative.create()\n",
    "load camera preferences before binding"
)

# Persist settings with guarded SharedPreferences access.
PREFS = r'''
    private fun loadSavedSettings() {
        try {
            val p = getSharedPreferences("rvhs_settings", MODE_PRIVATE)
            flashNightSeparate = p.getBoolean("flash_night_separate", true)
            fisheyeEnabled = p.getBoolean("fisheye_enabled", false)
            fisheyeStrength = p.getFloat("fisheye_strength", 0.12f).coerceIn(0f, 0.35f)
            nightVisionActive = p.getBoolean("night_vision_enabled", false)
            tapeAmbienceEnabled = p.getBoolean("tape_ambience_enabled", true)
            if (::frameProcessor.isInitialized) frameProcessor.setFisheyeStrength(fisheyeStrength)
        } catch (_: Throwable) { }
    }

    private fun saveSavedSettings() {
        try {
            getSharedPreferences("rvhs_settings", MODE_PRIVATE).edit()
                .putBoolean("flash_night_separate", flashNightSeparate)
                .putBoolean("fisheye_enabled", fisheyeEnabled)
                .putFloat("fisheye_strength", fisheyeStrength)
                .putBoolean("night_vision_enabled", nightVisionActive)
                .putBoolean("tape_ambience_enabled", tapeAmbienceEnabled)
                .apply()
        } catch (_: Throwable) { }
    }

'''
if "private fun loadSavedSettings()" not in m:
    m = once(m, "    private fun buildUi() {", PREFS + "    private fun buildUi() {", "settings persistence helpers")

# Couple flash/night only when the user explicitly turns off independent mode.
m = method(
    m,
    "    private fun toggleFlash() {",
    "    private fun setTorch(enabled: Boolean) {",
    r'''    private fun toggleFlash() {
        if (!flashEnabled && !torchSupported()) {
            toast("Flash is not available on this camera")
            return
        }
        flashEnabled = !flashEnabled
        if (!flashNightSeparate) nightVisionActive = flashEnabled
        setTorch(flashEnabled)
        updateFlashUi()
        updateNightVisionUi()
        saveSavedSettings()
        playClick()
    }

    private fun toggleNightVision() {
        nightVisionActive = !nightVisionActive
        if (!flashNightSeparate) {
            flashEnabled = nightVisionActive
            setTorch(flashEnabled)
            updateFlashUi()
        }
        updateNightVisionUi()
        setNightExposure(nightVisionActive)
        saveSavedSettings()
        playClick()
    }

    private fun setNightExposure(enabled: Boolean) {
        try {
            val camera = boundCamera ?: return
            val range = camera.cameraInfo.exposureState.exposureCompensationRange
            val index = if (enabled) range.upper else 0.coerceIn(range.lower, range.upper)
            camera.cameraControl.setExposureCompensationIndex(index)
        } catch (_: Throwable) { }
    }

''',
    "independent Flash/NightShot state logic"
)

# Replace the basic settings AlertDialog with a native dark slate Setting sheet.
SETTINGS = r'''
    private fun showSettingsDialog() {
        val dialog = Dialog(this)
        val density = resources.displayMetrics.density
        fun d(v: Int) = (v * density).toInt()
        fun text(value: String, size: Float, color: Int, bold: Boolean = false) = TextView(this).apply {
            this.text = value
            textSize = size
            setTextColor(color)
            typeface = android.graphics.Typeface.create(
                "sans-serif-condensed",
                if (bold) android.graphics.Typeface.BOLD else android.graphics.Typeface.NORMAL
            )
        }
        fun button(value: String) = Button(this).apply {
            text = value
            isAllCaps = false
            textSize = 13f
            minHeight = d(48)
            setTextColor(0xFF5CFF7A.toInt())
            background = android.graphics.drawable.GradientDrawable().apply {
                setColor(0xFF24272B.toInt())
                cornerRadius = d(12).toFloat()
                setStroke(d(1), 0xFF41484A.toInt())
            }
        }
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(d(16), d(12), d(16), d(12))
            background = android.graphics.drawable.GradientDrawable().apply {
                setColor(0xF217181B.toInt())
                cornerRadius = d(22).toFloat()
                setStroke(d(1), 0xFF5CFF7A.toInt())
            }
        }
        val header = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        header.addView(text("Setting", 22f, Color.WHITE, true), LinearLayout.LayoutParams(0, d(48), 1f))
        val close = button("×").apply { textSize = 22f; minWidth = d(48); setOnClickListener { dialog.dismiss() } }
        header.addView(close, LinearLayout.LayoutParams(d(48), d(48)))
        root.addView(header)

        val scroll = ScrollView(this)
        val rows = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        scroll.addView(rows)
        root.addView(scroll, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))

        fun section(name: String) {
            rows.addView(text(name, 13f, 0xFF8FAE99.toInt(), true).apply {
                setPadding(0, d(15), 0, d(5))
            })
        }
        fun divider() {
            rows.addView(View(this).apply { setBackgroundColor(0xFF353A3D.toInt()) },
                LinearLayout.LayoutParams(MATCH_PARENT, d(1)))
        }
        fun toggleRow(title: String, subtitle: String, checked: Boolean, onChange: (Boolean) -> Unit): Switch {
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                minimumHeight = d(58)
                setPadding(d(2), d(5), d(2), d(5))
            }
            val labels = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
            labels.addView(text(title, 15f, Color.WHITE, true))
            labels.addView(text(subtitle, 11f, 0xFF9AA5A6.toInt()))
            row.addView(labels, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
            val sw = Switch(this).apply {
                isChecked = checked
                contentDescription = title
                setOnCheckedChangeListener { _, value -> onChange(value) }
            }
            row.addView(sw)
            row.setOnClickListener { sw.isChecked = !sw.isChecked }
            rows.addView(row)
            divider()
            return sw
        }

        section("Camera")
        toggleRow("Flash and Night Vision separate", "Bật hai chế độ độc lập với nhau", flashNightSeparate) {
            flashNightSeparate = it
            if (!it) {
                flashEnabled = nightVisionActive
                setTorch(flashEnabled)
                setNightExposure(nightVisionActive)
                updateFlashUi()
            }
            updateNightVisionUi()
            saveSavedSettings()
        }
        toggleRow("Fisheye", "Hiệu ứng mắt cá phần mềm trên khung hình", fisheyeEnabled) {
            fisheyeEnabled = it
            if (::frameProcessor.isInitialized) frameProcessor.setFisheyeStrength(fisheyeStrength)
            saveSavedSettings()
        }
        val strengthRow = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(d(2), d(7), d(2), d(7)) }
        val strengthHeader = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        strengthHeader.addView(text("Strength", 13f, Color.WHITE, true), LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        val strengthValue = text((fisheyeStrength * 100f).toInt().toString(), 12f, 0xFF5CFF7A.toInt(), true)
        strengthHeader.addView(strengthValue)
        strengthRow.addView(strengthHeader)
        val strengthSlider = SeekBar(this).apply {
            max = 35
            progress = (fisheyeStrength * 100f).toInt().coerceIn(0, 35)
            minHeight = d(44)
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(bar: SeekBar?, value: Int, fromUser: Boolean) {
                    if (!fromUser) return
                    fisheyeStrength = value / 100f
                    strengthValue.text = value.toString()
                    frameProcessor.setFisheyeStrength(fisheyeStrength)
                    saveSavedSettings()
                }
                override fun onStartTrackingTouch(bar: SeekBar?) {}
                override fun onStopTrackingTouch(bar: SeekBar?) {}
            })
        }
        strengthRow.addView(strengthSlider)
        strengthRow.visibility = if (fisheyeEnabled) View.VISIBLE else View.GONE
        // Keep the Strength control directly under the Fisheye switch.
        val fisheyeRow = rows.getChildAt(rows.childCount - 2)
        rows.removeView(strengthRow)
        rows.addView(strengthRow, rows.indexOfChild(fisheyeRow) + 1)
        val fisheyeContainer = fisheyeRow as? LinearLayout
        fisheyeContainer?.setOnClickListener {
            val sw = fisheyeContainer.getChildAt(1) as? Switch
            sw?.isChecked = !(sw?.isChecked ?: fisheyeEnabled)
        }
        val fisheyeSwitch = fisheyeContainer?.getChildAt(1) as? Switch
        fisheyeSwitch?.setOnCheckedChangeListener { _, enabled ->
            fisheyeEnabled = enabled
            strengthRow.visibility = if (enabled) View.VISIBLE else View.GONE
            saveSavedSettings()
        }

        section("Look")
        toggleRow("VHS tape ambience", "Hạt băng và tiếng rè nhẹ", tapeAmbienceEnabled) {
            tapeAmbienceEnabled = it
            if (it) tapeAudio.start() else tapeAudio.stop()
            saveSavedSettings()
        }
        val resetRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = d(56)
        }
        resetRow.addView(text("↺   Reset Tracking + Noise", 15f, Color.WHITE, true),
            LinearLayout.LayoutParams(0, d(56), 1f))
        val reset = button("RESET")
        resetRow.addView(reset, LinearLayout.LayoutParams(d(86), d(48)))
        rows.addView(resetRow)
        val confirmRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.END
            visibility = View.GONE
            setPadding(0, d(4), 0, d(6))
        }
        val confirmReset = button("Reset")
        val cancelReset = button("Cancel")
        confirmRow.addView(confirmReset, LinearLayout.LayoutParams(d(96), d(48)).apply { marginEnd = d(8) })
        confirmRow.addView(cancelReset, LinearLayout.LayoutParams(d(96), d(48)))
        rows.addView(confirmRow)
        reset.setOnClickListener { confirmRow.visibility = View.VISIBLE }
        cancelReset.setOnClickListener { confirmRow.visibility = View.GONE }
        confirmReset.setOnClickListener {
            resetTrackingAndNoise()
            confirmRow.visibility = View.GONE
            toast("Tracking + Noise reset")
        }
        divider()

        section("About")
        var aboutExpanded = false
        val aboutRow = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            minimumHeight = d(52)
            gravity = Gravity.CENTER_VERTICAL
        }
        aboutRow.addView(text("About", 15f, Color.WHITE, true))
        val aboutText = text("RVHS · 1.7", 12f, 0xFF9AA5A6.toInt()).apply { visibility = View.GONE }
        aboutRow.addView(aboutText)
        aboutRow.setOnClickListener {
            aboutExpanded = !aboutExpanded
            aboutText.visibility = if (aboutExpanded) View.VISIBLE else View.GONE
        }
        rows.addView(aboutRow)
        var sheetTouchY = 0f
        root.setOnTouchListener { _, event ->
            when (event.action) {
                MotionEvent.ACTION_DOWN -> { sheetTouchY = event.rawY; true }
                MotionEvent.ACTION_UP -> {
                    val dismiss = event.rawY - sheetTouchY > d(80)
                    if (dismiss) dialog.dismiss()
                    dismiss
                }
                else -> false
            }
        }
        dialog.setOnKeyListener { _, keyCode, event ->
            if (keyCode == android.view.KeyEvent.KEYCODE_ESCAPE && event.action == android.view.KeyEvent.ACTION_UP) {
                dialog.dismiss()
                true
            } else false
        }
        dialog.setContentView(root)
        dialog.setCanceledOnTouchOutside(true)
        dialog.setCancelable(true)
        dialog.window?.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
        dialog.window?.addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
        dialog.window?.setDimAmount(0.20f)
        dialog.show()
        dialog.window?.setLayout((resources.displayMetrics.widthPixels * 0.86f).toInt(),
            (resources.displayMetrics.heightPixels * 0.90f).toInt())
    }

    private fun resetTrackingAndNoise() {
        setTrackingNoise(0f, 0.15f)
        try {
            val root = JSONObject(activeNtscrtLook.toString())
            val glitch = root.optJSONObject("glitch") ?: JSONObject()
            val values = glitch.optJSONObject("values") ?: JSONObject()
            values.put("tracking_offset", 0.0)
                .put("signal_strength", 1.0)
                .put("head_switch", 0.0)
                .put("head_wear", 0.0)
            glitch.put("enabled", true).put("values", values)
            root.put("glitch", glitch)
            activeNtscrtLook = root
            ntscrtLookStates[activeNtscrtLookKey] = JSONObject(root.toString())
            scheduleNtscrtLookApply(0L)
        } catch (_: Throwable) { }
    }

'''
m = replace_function(m, "    private fun showSettingsDialog()", SETTINGS, "native Setting sheet")

# Replace the basic Filter/ preset dialogs by a landscape sheet. The camera's
# actual main preview remains live behind the translucent sheet; it is the
# same processed FrameStore output, not a generated still/mock preview.
FILTER = r'''
    private fun showNtscrtFilterDialog() { showFilterSheet("ntsc") }

    private fun showFilterSheet(initialStage: String = "ntsc") {
        val dialog = Dialog(this)
        val density = resources.displayMetrics.density
        fun d(v: Int) = (v * density).toInt()
        val phosphor = 0xFF5CFF7A.toInt()
        val muted = 0xFF9AA5A6.toInt()
        fun label(value: String, size: Float, color: Int, bold: Boolean = false) = TextView(this).apply {
            text = value
            textSize = size
            setTextColor(color)
            typeface = android.graphics.Typeface.create("sans-serif-condensed",
                if (bold) android.graphics.Typeface.BOLD else android.graphics.Typeface.NORMAL)
        }
        fun sheetButton(value: String, active: Boolean = false) = Button(this).apply {
            text = value
            isAllCaps = false
            textSize = 11f
            minHeight = d(48)
            setTextColor(if (active) phosphor else 0xFFE4E8E6.toInt())
            background = android.graphics.drawable.GradientDrawable().apply {
                setColor(if (active) 0xFF24372A.toInt() else 0xFF24272B.toInt())
                cornerRadius = d(10).toFloat()
                setStroke(d(1), if (active) phosphor else 0xFF41484A.toInt())
            }
        }

        val originalLook = JSONObject(activeNtscrtLook.toString())
        val originalKey = activeNtscrtLookKey
        var currentStage = initialStage
        var currentCategory = 0
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(d(12), d(10), d(12), d(10))
            background = android.graphics.drawable.GradientDrawable().apply {
                setColor(0xE817181B.toInt())
                cornerRadius = d(22).toFloat()
                setStroke(d(1), 0xFF3C5141.toInt())
            }
        }
        val header = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        header.addView(label("Filter", 22f, Color.WHITE, true), LinearLayout.LayoutParams(0, d(44), 1f))
        val close = sheetButton("×").apply { textSize = 22f; setOnClickListener { dialog.dismiss() } }
        header.addView(close, LinearLayout.LayoutParams(d(48), d(44)))
        root.addView(header)

        val body = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; }
        val nav = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, d(5), d(8), 0)
        }
        val right = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; }
        body.addView(nav, LinearLayout.LayoutParams(d(154), MATCH_PARENT))
        body.addView(right, LinearLayout.LayoutParams(0, MATCH_PARENT, 1f))
        root.addView(body, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))

        val preview = FrameLayout(this).apply {
            background = android.graphics.drawable.GradientDrawable().apply {
                setColor(0x33000000)
                cornerRadius = d(12).toFloat()
                setStroke(d(1), 0xFF43504A.toInt())
            }
        }
        preview.addView(label("LIVE CAMERA  ·  SAME FILTER PIPELINE", 11f, phosphor, true).apply {
            gravity = Gravity.TOP or Gravity.START
            setPadding(d(10), d(7), d(10), d(7))
        })
        right.addView(preview, LinearLayout.LayoutParams(MATCH_PARENT, d(118)).apply { bottomMargin = d(7) })

        val presetsScroll = android.widget.HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false }
        val presets = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        presetsScroll.addView(presets)
        right.addView(presetsScroll, LinearLayout.LayoutParams(MATCH_PARENT, d(50)).apply { bottomMargin = d(5) })

        val tabScroll = android.widget.HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false }
        val tabs = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        tabScroll.addView(tabs)
        right.addView(tabScroll, LinearLayout.LayoutParams(MATCH_PARENT, d(44)))
        val controlsScroll = ScrollView(this)
        val controls = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(d(4), d(3), d(4), d(8)) }
        controlsScroll.addView(controls)
        right.addView(controlsScroll, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))

        val footer = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.END or Gravity.CENTER_VERTICAL }
        val cancel = sheetButton("Cancel")
        val apply = sheetButton("Apply", true)
        footer.addView(cancel, LinearLayout.LayoutParams(d(104), d(48)).apply { marginEnd = d(8) })
        footer.addView(apply, LinearLayout.LayoutParams(d(112), d(48)))
        root.addView(footer, LinearLayout.LayoutParams(MATCH_PARENT, d(50)))

        val categoryNames = arrayOf(
            "NTSC\nDefault",
            "NTSCRT Looks\n46 presets",
            "Digital Video\n6 formats",
            "Glitch / VCR\n37 controls",
            "CRT Shader\n7 shaders",
            "Sony NightShot\nPlus"
        )
        val categoryStages = arrayOf("ntsc", "ntsc", "digital", "glitch", "shader", "digital")
        fun setActive(value: JSONObject, key: String) {
            setActiveNtscrtLook(value, key)
            filterButton.stateStyle(true, phosphor)
            filterButton.setTextColor(phosphor)
        }
        lateinit var renderControls: (String) -> Unit
        fun showPresetChips(items: List<Pair<String, () -> Unit>>) {
            presets.removeAllViews()
            for ((name, action) in items) {
                val chip = sheetButton(name)
                presets.addView(chip, LinearLayout.LayoutParams(WRAP_CONTENT, d(42)).apply { marginEnd = d(6) })
                chip.setOnClickListener { action() }
            }
        }
        fun schemaArray(key: String): JSONArray = ntscrtSchema?.optJSONArray(key) ?: JSONArray()
        fun jsonArrayNames(array: JSONArray, field: String): List<String> =
            (0 until array.length()).mapNotNull { i -> array.optJSONObject(i)?.optString(field)?.takeIf { it.isNotBlank() } }

        fun selectStagePreset(category: Int, itemIndex: Int) {
            when (category) {
                0 -> {
                    currentStage = "ntsc"
                    setActive(defaultNtscrtLook(), "NTSC · Default")
                    showPresetChips(listOf("NTSC Default" to { renderControls("ntsc") }))
                }
                1 -> {
                    val names = try { assets.list("ntscrt/presets")?.filter { it.endsWith(".json") }?.sorted() ?: emptyList() } catch (_: Throwable) { emptyList() }
                    if (names.isEmpty()) { toast("NTSCRT preset assets missing"); return }
                    val name = names.getOrNull(itemIndex) ?: return
                    try {
                        val value = JSONObject(assets.open("ntscrt/presets/" + name).bufferedReader().use { it.readText() })
                        val key = name.removeSuffix(".json")
                        setActive(value, key)
                        currentStage = when {
                            value.optJSONObject("shader")?.optBoolean("enabled", false) == true -> "shader"
                            value.optJSONObject("glitch")?.optBoolean("enabled", false) == true -> "glitch"
                            value.optJSONObject("digital")?.optBoolean("enabled", false) == true -> "digital"
                            else -> "ntsc"
                        }
                        renderControls(currentStage)
                    } catch (e: Throwable) { toast("Preset load failed: " + (e.message ?: "invalid preset")) }
                }
                2 -> {
                    val formats = schemaArray("digitalFormats")
                    val item = formats.optJSONObject(itemIndex) ?: return
                    val value = defaultNtscrtLook()
                    value.put("digital", JSONObject().put("enabled", true).put("values", item.optJSONObject("values") ?: JSONObject()))
                    value.put("downscale", JSONObject().put("enabled", true).put("width", item.optInt("width", 640)).put("method", "nearest"))
                    val key = item.optString("name", "Digital Video")
                    currentStage = "digital"
                    setActive(value, key)
                    renderControls("digital")
                }
                3 -> {
                    val value = defaultNtscrtLook()
                    val vcr = JSONObject().put("vcr", 1.0).put("tracking_offset", 0.0)
                        .put("signal_strength", 1.0).put("head_switch", 0.2)
                    value.put("glitch", JSONObject().put("enabled", true).put("values", vcr))
                    currentStage = "glitch"
                    setActive(value, "Glitch / VCR")
                    renderControls("glitch")
                }
                4 -> {
                    val shaders = schemaArray("crtShaders")
                    val item = shaders.optJSONObject(itemIndex) ?: return
                    val params = item.optJSONArray("params") ?: JSONArray()
                    ntscrtSchema?.put("shader", params)
                    val value = defaultNtscrtLook()
                    value.put("shader", JSONObject().put("enabled", true)
                        .put("preset", item.optString("id")).put("params", JSONObject()))
                    value.put("downscale", JSONObject().put("enabled", true).put("width", 640).put("method", "nearest"))
                    currentStage = "shader"
                    setActive(value, item.optString("name", "CRT Shader"))
                    renderControls("shader")
                }
                5 -> {
                    currentStage = "digital"
                    setActive(buildNightshotPlusLook(), "Sony NightShot Plus")
                    renderControls("digital")
                }
            }
        }

        fun categoryPresets(index: Int) {
            when (index) {
                0 -> showPresetChips(listOf("NTSC Default" to { selectStagePreset(0, 0) }))
                1 -> {
                    val names = try { assets.list("ntscrt/presets")?.filter { it.endsWith(".json") }?.sorted() ?: emptyList() } catch (_: Throwable) { emptyList() }
                    showPresetChips(names.mapIndexed { i, name ->
                        name.removeSuffix(".json") to { selectStagePreset(1, i) }
                    })
                    if (names.isEmpty()) toast("No NTSCRT looks found")
                }
                2 -> {
                    val items = schemaArray("digitalFormats")
                    showPresetChips((0 until items.length()).map { i ->
                        val name = items.optJSONObject(i)?.optString("name", "Format " + (i + 1)) ?: "Format " + (i + 1)
                        name to { selectStagePreset(2, i) }
                    })
                }
                3 -> showPresetChips(listOf("VCR / Tracking" to { selectStagePreset(3, 0) }))
                4 -> {
                    val items = schemaArray("crtShaders")
                    showPresetChips((0 until items.length()).map { i ->
                        val name = items.optJSONObject(i)?.optString("name", "Shader " + (i + 1)) ?: "Shader " + (i + 1)
                        name to { selectStagePreset(4, i) }
                    })
                }
                5 -> showPresetChips(listOf("NightShot Plus" to { selectStagePreset(5, 0) }))
            }
        }

        renderControls = render@{ stage ->
            controls.removeAllViews()
            tabs.removeAllViews()
            currentStage = stage
            val nodes = schemaArray(stage)
            val all = ArrayList<JSONObject>()
            flattenNtscrtSchema(nodes, all)
            if (all.isEmpty()) {
                controls.addView(label("Controls unavailable for this stage.", 13f, muted))
                return@render
            }
            val grouped = all.groupBy { it.optString("group", it.optString("section", "General")).ifBlank { "General" } }
            val groupNames = grouped.keys.toList()
            var selectedGroup = groupNames.firstOrNull() ?: ""
            fun drawRows() {
                controls.removeAllViews()
                val entries = grouped[selectedGroup] ?: all
                for (item in entries) {
                    val id = item.optString("id")
                    if (id.isBlank()) continue
                    val desc = item.optString("description")
                    val ctl = item.optJSONObject("control")
                    val kind = ctl?.optString("type") ?: item.optString("type")
                    val def = item.optDouble("default", ctl?.optDouble("default", 0.0) ?: 0.0)
                    val valuesKey = if (stage == "shader") "params" else if (stage == "ntsc") "settings" else "values"
                    val current = activeNtscrtLook.optJSONObject(stage)?.optJSONObject(valuesKey) ?: JSONObject()
                    val value = current.optDouble(id, def)
                    val head = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
                    head.addView(label(item.optString("label", id), 13f, Color.WHITE, true),
                        LinearLayout.LayoutParams(0, d(30), 1f))
                    val output = label(String.format(Locale.US, "%.3f", value), 11f, phosphor, true)
                    head.addView(output)
                    controls.addView(head)
                    when (kind) {
                        "slider" -> {
                            val minValue = ctl?.optDouble("min", item.optDouble("min", 0.0)) ?: item.optDouble("min", 0.0)
                            val maxValue = ctl?.optDouble("max", item.optDouble("max", 1.0)) ?: item.optDouble("max", 1.0)
                            if (maxValue <= minValue) continue
                            val seek = SeekBar(this).apply {
                                max = 1000
                                progress = (((value - minValue) / (maxValue - minValue)).coerceIn(0.0, 1.0) * 1000).toInt()
                                minHeight = d(48)
                                contentDescription = item.optString("label", id)
                            }
                            seek.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                                override fun onProgressChanged(bar: SeekBar?, progress: Int, fromUser: Boolean) {
                                    if (!fromUser) return
                                    val v = minValue + (maxValue - minValue) * progress / 1000.0
                                    output.text = String.format(Locale.US, "%.3f %s", v, ctl?.optString("unit", "") ?: "")
                                    writeNtscrtValue(stage, id, v)
                                }
                                override fun onStartTrackingTouch(bar: SeekBar?) {}
                                override fun onStopTrackingTouch(bar: SeekBar?) {}
                            })
                            controls.addView(seek, LinearLayout.LayoutParams(MATCH_PARENT, d(48)))
                        }
                        "toggle" -> {
                            val check = Switch(this).apply {
                                isChecked = if (current.has(id)) current.optBoolean(id) else value >= 0.5
                                contentDescription = item.optString("label", id)
                            }
                            check.setOnCheckedChangeListener { _, checked ->
                                writeNtscrtValue(stage, id, if (stage == "ntsc") checked else if (checked) 1.0 else 0.0)
                            }
                            controls.addView(check)
                        }
                        "choice" -> {
                            val options = ctl?.optJSONArray("options") ?: item.optJSONArray("options") ?: JSONArray()
                            val pairs = (0 until options.length()).map { i ->
                                val opt = options.opt(i)
                                if (opt is JSONObject) opt.optString("label", "Option " + i) to opt.optDouble("value", i.toDouble())
                                else opt.toString() to i.toDouble()
                            }
                            if (pairs.isNotEmpty()) {
                                var position = pairs.indexOfFirst { kotlin.math.abs(it.second - value) < 0.0001 }.coerceAtLeast(0)
                                val choice = sheetButton(pairs[position].first)
                                choice.setOnClickListener {
                                    position = (position + 1) % pairs.size
                                    choice.text = pairs[position].first
                                    writeNtscrtValue(stage, id, pairs[position].second)
                                }
                                controls.addView(choice, LinearLayout.LayoutParams(MATCH_PARENT, d(42)))
                            }
                        }
                        "seed" -> {
                            var seed = value.toInt().coerceAtLeast(1)
                            val next = sheetButton("CASSETTE #" + seed + " · NEXT")
                            next.setOnClickListener {
                                seed++
                                next.text = "CASSETTE #" + seed + " · NEXT"
                                writeNtscrtValue(stage, id, seed.toDouble())
                            }
                            controls.addView(next, LinearLayout.LayoutParams(MATCH_PARENT, d(42)))
                        }
                    }
                    if (desc.isNotBlank()) controls.addView(label(desc, 10f, muted))
                    controls.addView(View(this).apply { setBackgroundColor(0xFF353A3D.toInt()) },
                        LinearLayout.LayoutParams(MATCH_PARENT, d(1)).apply { topMargin = d(3); bottomMargin = d(4) })
                }
            }
            for (group in groupNames) {
                val tab = sheetButton(group)
                tabs.addView(tab, LinearLayout.LayoutParams(WRAP_CONTENT, d(38)).apply { marginEnd = d(5) })
                tab.setOnClickListener {
                    selectedGroup = group
                    for (i in 0 until tabs.childCount) {
                        val child = tabs.getChildAt(i) as? Button ?: continue
                        val selected = child.text.toString() == group
                        child.setTextColor(if (selected) phosphor else Color.WHITE)
                        child.background = android.graphics.drawable.GradientDrawable().apply {
                            setColor(if (selected) 0xFF24372A.toInt() else 0xFF24272B.toInt())
                            cornerRadius = d(10).toFloat()
                            setStroke(d(1), if (selected) phosphor else 0xFF41484A.toInt())
                        }
                    }
                    drawRows()
                }
            }
            drawRows()
        }

        lateinit var selectCategory: (Int) -> Unit
        selectCategory = { index ->
            currentCategory = index
            for (i in 0 until nav.childCount) {
                val child = nav.getChildAt(i) as? Button ?: continue
                val active = i == index
                child.setTextColor(if (active) phosphor else Color.WHITE)
                child.background = android.graphics.drawable.GradientDrawable().apply {
                    setColor(if (active) 0xFF24372A.toInt() else 0xFF24272B.toInt())
                    cornerRadius = d(10).toFloat()
                    setStroke(d(1), if (active) phosphor else 0xFF41484A.toInt())
                }
            }
            categoryPresets(index)
            val keepCurrentTrial =
                (initialStage == "digital" && index == 2 && !activeKey.contains("nightshot")) ||
                (initialStage == "digital" && index == 5 && activeKey.contains("nightshot")) ||
                (initialStage == "glitch" && index == 3) ||
                (initialStage == "shader" && index == 4)
            if (keepCurrentTrial) {
                // TUNE must edit the exact active native look, never replace it with the first item.
                renderControls(initialStage)
            } else when (index) {
                0 -> selectStagePreset(0, 0)
                1 -> {
                    val names = try { assets.list("ntscrt/presets")?.filter { it.endsWith(".json") }?.sorted() ?: emptyList() } catch (_: Throwable) { emptyList() }
                    if (names.isNotEmpty()) selectStagePreset(1, names.indexOfFirst { it.removeSuffix(".json").equals(activeNtscrtLookKey, true) }.let { if (it < 0) 0 else it })
                }
                2 -> if (schemaArray("digitalFormats").length() > 0) selectStagePreset(2, 0) else renderControls("digital")
                3 -> selectStagePreset(3, 0)
                4 -> if (schemaArray("crtShaders").length() > 0) selectStagePreset(4, 0) else renderControls("shader")
                5 -> selectStagePreset(5, 0)
            }
        }

        val names = arrayOf("NTSC", "NTSCRT Looks", "Digital Video", "Glitch / VCR", "CRT Shader", "Sony NightShot Plus")
        for (i in names.indices) {
            val count = arrayOf("Default", "46 presets", "6 formats", "37 controls", "7 shaders", "CCD simulation")[i]
            val navButton = sheetButton(names[i] + "\n" + count)
            navButton.gravity = Gravity.CENTER_VERTICAL or Gravity.START
            navButton.textSize = 12f
            nav.addView(navButton, LinearLayout.LayoutParams(MATCH_PARENT, d(54)).apply { bottomMargin = d(5) })
            navButton.setOnClickListener { selectCategory(i) }
        }

        cancel.setOnClickListener {
            activeNtscrtLook = JSONObject(originalLook.toString())
            activeNtscrtLookKey = originalKey
            ntscrtLookStates[originalKey] = JSONObject(originalLook.toString())
            scheduleNtscrtLookApply(0L)
            filterButton.contentDescription = originalKey
            filterButton.stateStyle(originalKey != "NTSC · Default", phosphor)
            dialog.dismiss()
        }
        apply.setOnClickListener {
            ntscrtLookStates[activeNtscrtLookKey] = JSONObject(activeNtscrtLook.toString())
            filterButton.stateStyle(true, phosphor)
            dialog.dismiss()
        }
        dialog.setOnDismissListener {
            // A tap outside closes the trial sheet but preserves the previewed filter.
            if (!dialog.isShowing && activeNtscrtLookKey != originalKey) {
                ntscrtLookStates[activeNtscrtLookKey] = JSONObject(activeNtscrtLook.toString())
            }
        }
        dialog.setContentView(root)
        dialog.setCanceledOnTouchOutside(true)
        dialog.setCancelable(true)
        dialog.window?.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
        dialog.window?.addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
        dialog.window?.setDimAmount(0.16f)
        dialog.show()
        dialog.window?.setLayout((resources.displayMetrics.widthPixels * 0.94f).toInt(),
            (resources.displayMetrics.heightPixels * 0.92f).toInt())
        val activeKey = activeNtscrtLookKey.lowercase(Locale.US)
        val initialCategory = when {
            initialStage == "shader" || activeKey.contains("crt") || activeKey.contains("shader") -> 4
            initialStage == "glitch" || activeKey.contains("glitch") || activeKey.contains("vcr") || activeKey.contains("tracking") -> 3
            activeKey.contains("nightshot") -> 5
            activeKey.contains("digital") || initialStage == "digital" -> 2
            else -> {
                val looks = try { assets.list("ntscrt/presets")?.filter { it.endsWith(".json") } ?: emptyList() } catch (_: Throwable) { emptyList() }
                if (looks.any { it.removeSuffix(".json").equals(activeNtscrtLookKey, true) }) 1 else 0
            }
        }
        selectCategory(initialCategory)
    }

'''
m = method(m, "    private fun showNtscrtFilterDialog() {", "    private fun showNtscrtPresetPicker() {", FILTER, "native Filter sheet")
# Tune opens same filter interface, already initialized to the active look's stage.
m = method(m, "    private fun showTuneDialog() {", "    private fun showLegacyTuneDialog() {",
    "    private fun showTuneDialog() {\n        val name = activeNtscrtLookKey.lowercase(Locale.US)\n        val stage = when {\n            name.contains(\"nightshot\") -> \"digital\"\n            activeNtscrtLook.optJSONObject(\"shader\")?.optBoolean(\"enabled\", false) == true -> \"shader\"\n            activeNtscrtLook.optJSONObject(\"glitch\")?.optBoolean(\"enabled\", false) == true -> \"glitch\"\n            activeNtscrtLook.optJSONObject(\"digital\")?.optBoolean(\"enabled\", false) == true -> \"digital\"\n            else -> \"ntsc\"\n        }\n        showFilterSheet(stage)\n    }\n\n",
    "TUNE uses active native filter sheet")

# Retire legacy dialog implementation, which previously could open a competing
# tuner with stale data. Keep its signature for source compatibility only.
m = method(m, "    private fun showLegacyTuneDialog() {", "    private fun showSettingsDialog() {",
    "    private fun showLegacyTuneDialog() { }\n\n",
    "remove competing legacy tuner")
# Make Filter LED phosphor green instead of the old purple accent.
m = m.replace('VhsButton(this, "FILTER", VhsPalette.purple)', 'VhsButton(this, "FILTER", 0xFF5CFF7A.toInt())')
m = m.replace('railLabel("FILTER", VhsPalette.purple)', 'railLabel("FILTER", 0xFF5CFF7A.toInt())')
# When changing Night Vision/Fisheye settings, update state UI after main controls exist.
m = once(m, '        updateFlashUi()\n        updateNightVisionUi()\n        updateModeButtons()',
    '        updateFlashUi()\n        updateNightVisionUi()\n        updateModeButtons()',
    "confirm main camera toggle UI")
# Enforce minimum native camera-button touch targets on compact landscape rails.
def replace_in_method(source, start_sig, end_sig, old, new, label):
    a = source.find(start_sig)
    b = source.find(end_sig, a + len(start_sig)) if a >= 0 else -1
    if a < 0 or b < 0:
        raise SystemExit("RVHS 1.7 UI method boundary missing: " + label)
    part = source[a:b]
    if old not in part:
        raise SystemExit("RVHS 1.7 UI size patch point missing: " + label)
    return source[:a] + part.replace(old, new) + source[b:]

m = replace_in_method(m, "    private fun buildLeftRail(): View {", "    private fun buildAuxRail(): View {", "dp(44)", "dp(48)", "left rail controls")
m = replace_in_method(m, "    private fun buildAuxRail(): View {", "    private fun buildRightRail(): View {", "dp(44)", "dp(48)", "auxiliary controls")
m = replace_in_method(m, "    private fun buildRightRail(): View {", "    private fun updateModeButtons() {", "dp(34)", "dp(48)", "right rail switches")
m = replace_in_method(m, "    private fun buildRightRail(): View {", "    private fun updateModeButtons() {", "dp(42)", "dp(48)", "shutter control")
m = replace_in_method(m, "    private fun buildRightRail(): View {", "    private fun updateModeButtons() {", "dp(30)", "dp(48)", "mode buttons")
m = replace_in_method(m, "    private fun buildRightRail(): View {", "    private fun updateModeButtons() {", "dp(32)", "dp(50)", "mode container")
# Camera-bound exposure compensation is reapplied after a lens switch.
m = once(m, "            setTorch(flashEnabled)\n            updateCameraStatus()",
    "            setTorch(flashEnabled)\n            setNightExposure(nightVisionActive)\n            updateCameraStatus()",
    "restore NightShot exposure on camera bind")
MAIN.write_text(m)

# Configurable fisheye amount; the remap table is rebuilt only if size or strength changes. the remap table is rebuilt only if size or strength changes.
f = FRAME.read_text()
f = once(f, "    private var smoothZoom = 1f\n",
    "    private var smoothZoom = 1f\n    @Volatile private var requestedFisheyeStrength = 0.12f\n    private var cachedFisheyeStrength = -1f\n",
    "fisheye strength state")
f = once(f, "    private fun applyFisheye(bitmap: Bitmap, w: Int, h: Int) {",
    "    fun setFisheyeStrength(value: Float) { requestedFisheyeStrength = value.coerceIn(0f, 0.35f) }\n\n    private fun applyFisheye(bitmap: Bitmap, w: Int, h: Int) {",
    "fisheye setting method")
f = f.replace("        val strength = 0.12f\n", "", 1)
f = once(f, "    private fun ensureFisheyeMap(w: Int, h: Int) {\n        if (remapWidth == w && remapHeight == h && fisheyeMap.size == w * h) return",
    "    private fun ensureFisheyeMap(w: Int, h: Int) {\n        val strength = requestedFisheyeStrength.coerceIn(0f, 0.35f)\n        if (remapWidth == w && remapHeight == h && fisheyeMap.size == w * h && cachedFisheyeStrength == strength) return",
    "move strength before fisheye cache guard")
f = once(f, "        remapWidth = w\n        remapHeight = h\n",
    "        remapWidth = w\n        remapHeight = h\n        cachedFisheyeStrength = strength\n",
    "remember fisheye map strength")
FRAME.write_text(f)

# Static assertions prevent regressions into the previous partial build.
checks = [
    'versionName = "1.7"',
    'Size(480, 360), Size(640, 480)',
    'setAspectRatioStrategy(AspectRatioStrategy.RATIO_4_3_FALLBACK_AUTO_STRATEGY)',
    'private fun showFilterSheet(',
    'private fun showSettingsDialog()',
    'scheduleNtscrtLookApply',
    'private fun resetTrackingAndNoise()',
    'flashNightSeparate',
    'setFisheyeStrength',
]
combined = MAIN.read_text() + GRADLE.read_text() + FRAME.read_text()
for check in checks:
    if check not in combined:
        raise SystemExit("RVHS 1.7 assertion failed: " + check)
if "Source code & licenses" in MAIN.read_text():
    raise SystemExit("Removed Source code & licenses menu unexpectedly returned")
print("RVHS 1.7 native patch applied: 4:3 WGA/VGA, phosphor Filter sheet, schema-driven controls, same live camera preview, Apply/Cancel, Setting sheet, persisted toggles, Fisheye strength, inline reset, and isolated filter state.")
