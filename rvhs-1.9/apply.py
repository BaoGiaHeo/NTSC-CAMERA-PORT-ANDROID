#!/usr/bin/env python3
"""RVHS 1.9: NightShot CCD mode forces the phone LED torch and uses the native NTSCRT NightShot pipeline."""
from pathlib import Path

ROOT = Path.cwd()
APP = ROOT / "ntsc-android"
MAIN = APP / "app/src/main/java/com/ntscandroid/app/MainActivity.kt"
GRADLE = APP / "app/build.gradle.kts"

for p in (MAIN, GRADLE):
    if not p.is_file():
        raise SystemExit("RVHS 1.9 source missing: " + str(p))

def once(src: str, old: str, new: str, label: str) -> str:
    if new in src:
        return src
    if old not in src:
        raise SystemExit("RVHS 1.9 patch point missing: " + label)
    return src.replace(old, new, 1)

def replace_function(src: str, signature: str, replacement: str, label: str) -> str:
    start = src.find(signature)
    if start < 0:
        raise SystemExit("RVHS 1.9 function missing: " + label)
    opening = src.find("{", start + len(signature))
    if opening < 0:
        raise SystemExit("RVHS 1.9 function body missing: " + label)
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
    raise SystemExit("RVHS 1.9 function boundary missing: " + label)

g = GRADLE.read_text()
g = once(g, "versionCode = 11", "versionCode = 12", "version code")
g = once(g, 'versionName = "1.8"', 'versionName = "1.9"', "version name")
GRADLE.write_text(g)

m = MAIN.read_text()
m = once(
    m,
    '    private var lookBeforeNightshot: JSONObject? = null\n',
    '    private var lookBeforeNightshot: JSONObject? = null\n'
    '    private var lookBeforeNightshotKey = ""\n',
    "previous NightShot look key"
)

# Keep the previous filter available when NightShot is entered and restore it
# when the Night Vision/NightShot rocker is switched off.
IS_NIGHTSHOT = r'''    private fun isNtscrtNightshotActive(): Boolean =
        activeNtscrtLookKey.contains("nightshot", ignoreCase = true)

    private fun updateNightShotHardwareState() {
        val nightMode = nightVisionActive || isNtscrtNightshotActive()
        // FIR means the handset's visible LED flash/torch. No IR emitter or
        // hidden infrared camera is claimed or required.
        setTorch(flashEnabled || nightMode)
        setNightExposure(nightMode)
        if (::flashButton.isInitialized) updateFlashUi()
        if (::nightVisionButton.isInitialized) updateNightVisionUi()
    }

    private fun shouldUseLegacyNightGrade(): Boolean =
        nightVisionActive && !(isNtscrtNightshotActive() && ntscrtHandle != 0L)

'''
m = once(m, "    private fun updateFlashUi() {", IS_NIGHTSHOT + "    private fun updateFlashUi() {", "NightShot helpers")

FLASH_UI = r'''    private fun updateFlashUi() {
        if (!::flashButton.isInitialized) return
        flashButton.text = when {
            isNtscrtNightshotActive() && !flashEnabled -> "FIR\nAUTO"
            flashEnabled -> "FLASH\nON"
            else -> "FLASH"
        }
        flashButton.stateStyle(flashEnabled || isNtscrtNightshotActive(), VhsPalette.yellow)
    }'''
m = replace_function(m, "    private fun updateFlashUi()", FLASH_UI, "flash indication during NightShot")

NIGHT_UI = r'''    private fun updateNightVisionUi() {
        if (!::nightVisionButton.isInitialized) return
        val active = nightVisionActive || isNtscrtNightshotActive()
        nightVisionButton.text = if (active) "NIGHT\nON" else "VISION"
        nightVisionButton.stateStyle(active, 0xFFB7E9B7.toInt())
    }'''
m = replace_function(m, "    private fun updateNightVisionUi()", NIGHT_UI, "NightShot button state")

TOGGLE_FLASH = r'''    private fun toggleFlash() {
        if (!flashEnabled && !torchSupported()) {
            toast("Flash is not available on this camera")
            return
        }
        flashEnabled = !flashEnabled
        if (!flashNightSeparate) nightVisionActive = flashEnabled
        updateNightShotHardwareState()
        saveSavedSettings()
        playClick()
    }'''
m = replace_function(m, "    private fun toggleFlash()", TOGGLE_FLASH, "flash does not turn off NightShot illuminator")

TOGGLE_NIGHT = r'''    private fun toggleNightVision() {
        if (isNtscrtNightshotActive()) {
            val restoreKey = lookBeforeNightshotKey.ifBlank { "NTSC · Default" }
            val restoreLook = lookBeforeNightshot ?: defaultNtscrtLook()
            setActiveNtscrtLook(JSONObject(restoreLook.toString()), restoreKey)
        } else {
            setActiveNtscrtLook(buildNightshotPlusLook(), "Sony NightShot Plus")
            if (!torchSupported()) toast("Flash LED unavailable. NightShot CCD effect remains enabled.")
        }
        updateNightShotHardwareState()
        saveSavedSettings()
        playClick()
    }'''
m = replace_function(m, "    private fun toggleNightVision()", TOGGLE_NIGHT, "NightShot button selects native CCD pipeline")

SET_ACTIVE = r'''    private fun setActiveNtscrtLook(value: JSONObject, label: String) {
        val wasNightshot = isNtscrtNightshotActive()
        val nextNightshot = label.contains("nightshot", ignoreCase = true)
        try {
            ntscrtLookStates[activeNtscrtLookKey] = JSONObject(activeNtscrtLook.toString())
        } catch (_: Exception) { }

        if (nextNightshot && !wasNightshot) {
            lookBeforeNightshot = JSONObject(activeNtscrtLook.toString())
            lookBeforeNightshotKey = activeNtscrtLookKey
        }
        val restored = ntscrtLookStates[label] ?: value
        activeNtscrtLook = JSONObject(restored.toString())
        activeNtscrtLookKey = label
        ntscrtLookStates[label] = activeNtscrtLook

        if (nextNightshot) {
            nightVisionActive = true
        } else if (wasNightshot) {
            nightVisionActive = false
            lookBeforeNightshot = null
            lookBeforeNightshotKey = ""
        }

        scheduleNtscrtLookApply()
        schedulePersistNtscrtLookStates()
        filterButton.contentDescription = label
        filterButton.stateStyle(label != "NTSC · Default", 0xFF5CFF7A.toInt())
        updateNightShotHardwareState()
        if (nextNightshot && !torchSupported()) {
            toast("Flash LED unavailable. NightShot CCD effect remains enabled.")
        }
        toast(if (ntscrtHandle != 0L) label else "$label · NTSCRT unavailable")
    }'''
m = replace_function(m, "    private fun setActiveNtscrtLook(", SET_ACTIVE, "activate torch on native NightShot filter selection")

# Persist the return filter so NightShot can be toggled off after an app restart.
PERSIST = r'''    private fun persistNtscrtLookStates() {
        pendingNtscrtPersist?.let { ntscrtPersistHandler.removeCallbacks(it) }
        pendingNtscrtPersist = null
        try {
            val snapshot = JSONObject()
            for ((key, look) in ntscrtLookStates) snapshot.put(key, JSONObject(look.toString()))
            snapshot.put(activeNtscrtLookKey, JSONObject(activeNtscrtLook.toString()))
            val editor = getSharedPreferences("rvhs_settings", MODE_PRIVATE).edit()
                .putString("ntscrt_look_states", snapshot.toString())
                .putString("ntscrt_active_look_key", activeNtscrtLookKey)
            val previous = lookBeforeNightshot
            if (previous != null && lookBeforeNightshotKey.isNotBlank()) {
                editor.putString("nightshot_previous_look", previous.toString())
                    .putString("nightshot_previous_look_key", lookBeforeNightshotKey)
            } else {
                editor.remove("nightshot_previous_look")
                    .remove("nightshot_previous_look_key")
            }
            editor.apply()
        } catch (_: Throwable) { }
    }'''
m = replace_function(m, "    private fun persistNtscrtLookStates()", PERSIST, "persist NightShot return look")

m = once(
    m,
    '            val savedActiveKey = p.getString("ntscrt_active_look_key", "NTSC · Default") ?: "NTSC · Default"\n',
    '            val savedActiveKey = p.getString("ntscrt_active_look_key", "NTSC · Default") ?: "NTSC · Default"\n'
    '            lookBeforeNightshotKey = p.getString("nightshot_previous_look_key", "") ?: ""\n'
    '            val previousLookJson = p.getString("nightshot_previous_look", null)\n'
    '            lookBeforeNightshot = try { if (previousLookJson.isNullOrBlank()) null else JSONObject(previousLookJson) } catch (_: Throwable) { null }\n',
    "restore previous look on start"
)

m = once(
    m,
    '            setTorch(flashEnabled)\n            setNightExposure(nightVisionActive)\n            updateCameraStatus()',
    '            updateNightShotHardwareState()\n            updateCameraStatus()',
    "apply NightShot torch after camera bind"
)
m = once(
    m,
    '                setTorch(flashEnabled)\n                updateCameraStatus()',
    '                updateNightShotHardwareState()\n                updateCameraStatus()',
    "apply NightShot torch after camera restore"
)
m = once(
    m,
    '                setTorch(flashEnabled)\n                setNightExposure(nightVisionActive)\n                updateFlashUi()',
    '                updateNightShotHardwareState()\n                updateFlashUi()',
    "settings switch preserves NightShot torch"
)

ON_RESUME = r'''    override fun onResume() {
        super.onResume()
        if (::glView.isInitialized) glView.onResume()
        if (tapeAmbienceEnabled) tapeAudio.start()
        updateNightShotHardwareState()
    }'''
m = replace_function(m, "    override fun onResume()", ON_RESUME, "restore NightShot torch on resume")

m = m.replace(
    "inputFrame, outWidth, outHeight, zoomTarget, fisheyeEnabled, nightVisionActive, osdMode,",
    "inputFrame, outWidth, outHeight, zoomTarget, fisheyeEnabled, shouldUseLegacyNightGrade(), osdMode,"
)
if m.count("shouldUseLegacyNightGrade()") < 2:
    raise SystemExit("RVHS 1.9 expected both camera processing paths to bypass legacy tint when native NightShot is active")

m = once(
    m,
    '        val originalLook = JSONObject(activeNtscrtLook.toString())\n        val originalKey = activeNtscrtLookKey\n',
    '        val originalLook = JSONObject(activeNtscrtLook.toString())\n'
    '        val originalKey = activeNtscrtLookKey\n'
    '        val originalNightshotPreviousLook = lookBeforeNightshot?.let { JSONObject(it.toString()) }\n'
    '        val originalNightshotPreviousKey = lookBeforeNightshotKey\n',
    "snapshot previous look for Cancel"
)

CANCEL_HELPER = '            activeNtscrtLookKey = originalKey\n            ntscrtLookStates[originalKey] = JSONObject(originalLook.toString())\n'
m = once(
    m,
    CANCEL_HELPER,
    CANCEL_HELPER +
    '            lookBeforeNightshot = originalNightshotPreviousLook?.let { JSONObject(it.toString()) }\n'
    '            lookBeforeNightshotKey = originalNightshotPreviousKey\n'
    '            nightVisionActive = isNtscrtNightshotActive()\n',
    "restore NightShot return filter on Cancel"
)

m = once(
    m,
    '            scheduleNtscrtLookApply(0L)\n            schedulePersistNtscrtLookStates()\n            filterButton.contentDescription = originalKey',
    '            scheduleNtscrtLookApply(0L)\n            schedulePersistNtscrtLookStates()\n            updateNightShotHardwareState()\n            filterButton.contentDescription = originalKey',
    "restore torch after filter-sheet cancel"
)

checks = [
    'versionName = "1.9"',
    'versionCode = 12',
    'private fun isNtscrtNightshotActive()',
    'setTorch(flashEnabled || nightMode)',
    'Sony NightShot Plus',
    'private fun shouldUseLegacyNightGrade()',
    'nightshot_previous_look',
]
for needle in checks:
    if needle not in m and needle not in g:
        raise SystemExit("RVHS 1.9 assertion failed: " + needle)

MAIN.write_text(m)
print("RVHS 1.9 patch applied: native Sony NightShot CCD look now forces FIR phone LED torch, avoids the obsolete green-tint double-pass, remembers/restores previous filters, and keeps the NightShot panel and FPS lock on the original RVHS engine.")
