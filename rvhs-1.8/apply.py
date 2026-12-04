#!/usr/bin/env python3
"""RVHS 1.8: persist per-look state, reduce filter-slider allocations, and close native workers safely."""
from pathlib import Path

ROOT = Path.cwd()
APP = ROOT / "ntsc-android"
MAIN = APP / "app/src/main/java/com/ntscandroid/app/MainActivity.kt"
GRADLE = APP / "app/build.gradle.kts"

for p in (MAIN, GRADLE):
    if not p.is_file():
        raise SystemExit("RVHS 1.8 source missing: " + str(p))

def once(src: str, old: str, new: str, label: str) -> str:
    if new in src:
        return src
    if old not in src:
        raise SystemExit("RVHS 1.8 patch point missing: " + label)
    return src.replace(old, new, 1)

def replace_function(src: str, signature: str, replacement: str, label: str) -> str:
    start = src.find(signature)
    if start < 0:
        raise SystemExit("RVHS 1.8 function missing: " + label)
    opening = src.find("{", start + len(signature))
    if opening < 0:
        raise SystemExit("RVHS 1.8 function body missing: " + label)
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
    raise SystemExit("RVHS 1.8 function boundary missing: " + label)

g = GRADLE.read_text()
g = once(g, "versionCode = 10", "versionCode = 11", "version code")
g = once(g, 'versionName = "1.7"', 'versionName = "1.8"', "version name")
GRADLE.write_text(g)

m = MAIN.read_text()
m = once(
    m,
    "    private var pendingNtscrtApply: Runnable? = null\n",
    "    private var pendingNtscrtApply: Runnable? = null\n"
    "    private val ntscrtPersistHandler = Handler(Looper.getMainLooper())\n"
    "    private var pendingNtscrtPersist: Runnable? = null\n",
    "debounced persistence fields"
)

PERSIST = r'''
    private fun schedulePersistNtscrtLookStates() {
        pendingNtscrtPersist?.let { ntscrtPersistHandler.removeCallbacks(it) }
        val task = Runnable {
            pendingNtscrtPersist = null
            persistNtscrtLookStates()
        }
        pendingNtscrtPersist = task
        ntscrtPersistHandler.postDelayed(task, 400L)
    }

    private fun persistNtscrtLookStates() {
        pendingNtscrtPersist?.let { ntscrtPersistHandler.removeCallbacks(it) }
        pendingNtscrtPersist = null
        try {
            val snapshot = JSONObject()
            for ((key, look) in ntscrtLookStates) {
                snapshot.put(key, JSONObject(look.toString()))
            }
            snapshot.put(activeNtscrtLookKey, JSONObject(activeNtscrtLook.toString()))
            getSharedPreferences("rvhs_settings", MODE_PRIVATE).edit()
                .putString("ntscrt_look_states", snapshot.toString())
                .putString("ntscrt_active_look_key", activeNtscrtLookKey)
                .apply()
        } catch (_: Throwable) { }
    }

'''
m = once(m, "    private fun loadSavedSettings() {", PERSIST + "    private fun loadSavedSettings() {", "persistence helpers")

m = once(
    m,
    '            tapeAmbienceEnabled = p.getBoolean("tape_ambience_enabled", true)\n',
    '''            tapeAmbienceEnabled = p.getBoolean("tape_ambience_enabled", true)
            val savedLooks = p.getString("ntscrt_look_states", null)
            if (!savedLooks.isNullOrBlank()) {
                try {
                    val stored = JSONObject(savedLooks)
                    val keys = stored.keys()
                    while (keys.hasNext()) {
                        val key = keys.next()
                        val look = stored.optJSONObject(key) ?: continue
                        ntscrtLookStates[key] = JSONObject(look.toString())
                    }
                } catch (_: Throwable) { }
            }
            val savedActiveKey = p.getString("ntscrt_active_look_key", "NTSC · Default") ?: "NTSC · Default"
            val savedActiveLook = ntscrtLookStates[savedActiveKey]
            if (savedActiveLook != null) {
                activeNtscrtLook = JSONObject(savedActiveLook.toString())
                activeNtscrtLookKey = savedActiveKey
            }
''',
    "restore saved per-look state"
)

SET_ACTIVE = r'''    private fun setActiveNtscrtLook(value: JSONObject, label: String) {
        try {
            ntscrtLookStates[activeNtscrtLookKey] = JSONObject(activeNtscrtLook.toString())
        } catch (_: Exception) { }
        val restored = ntscrtLookStates[label] ?: value
        activeNtscrtLook = JSONObject(restored.toString())
        activeNtscrtLookKey = label
        ntscrtLookStates[label] = activeNtscrtLook
        scheduleNtscrtLookApply()
        schedulePersistNtscrtLookStates()
        filterButton.contentDescription = label
        toast(if (ntscrtHandle != 0L) label else "$label · NTSCRT unavailable")
    }'''
m = replace_function(m, "    private fun setActiveNtscrtLook(", SET_ACTIVE, "isolate and save selected look")

WRITE_VALUE = r'''    private fun writeNtscrtValue(stage: String, id: String, value: Any) {
        // Mutate only the active look. The state map keeps one independent JSON
        // object per look key; avoid serializing/copying the whole tree on every
        // SeekBar pixel while the user is dragging.
        val section = activeNtscrtLook.optJSONObject(stage) ?: JSONObject()
        val key = if (stage == "shader") "params" else if (stage == "ntsc") "settings" else "values"
        val values = section.optJSONObject(key) ?: JSONObject()
        values.put(id, value)
        section.put("enabled", true).put(key, values)
        activeNtscrtLook.put(stage, section)
        ntscrtLookStates[activeNtscrtLookKey] = activeNtscrtLook
        scheduleNtscrtLookApply(120L)
        schedulePersistNtscrtLookStates()
    }'''
m = replace_function(m, "    private fun writeNtscrtValue(", WRITE_VALUE, "low-allocation isolated filter writes")

m = once(
    m,
    '            ntscrtLookStates[activeNtscrtLookKey] = JSONObject(root.toString())\n            scheduleNtscrtLookApply(0L)',
    '            ntscrtLookStates[activeNtscrtLookKey] = activeNtscrtLook\n'
    '            scheduleNtscrtLookApply(0L)\n'
    '            schedulePersistNtscrtLookStates()',
    "tracking/noise look state persistence"
)

m = once(
    m,
    '            scheduleNtscrtLookApply(0L)\n            filterButton.contentDescription = originalKey',
    '            scheduleNtscrtLookApply(0L)\n'
    '            schedulePersistNtscrtLookStates()\n'
    '            filterButton.contentDescription = originalKey',
    "persist cancelled sheet restore"
)
m = once(
    m,
    '            ntscrtLookStates[activeNtscrtLookKey] = JSONObject(activeNtscrtLook.toString())\n'
    '            filterButton.stateStyle(true, phosphor)',
    '            ntscrtLookStates[activeNtscrtLookKey] = activeNtscrtLook\n'
    '            schedulePersistNtscrtLookStates()\n'
    '            filterButton.stateStyle(true, phosphor)',
    "persist applied sheet state"
)

ON_PAUSE = r'''    override fun onPause() {
        flashEnabled = false
        setTorch(false)
        persistNtscrtLookStates()
        if (::flashButton.isInitialized) updateFlashUi()
        stopRecording()
        tapeAudio.stop()
        if (::glView.isInitialized) glView.onPause()
        super.onPause()
    }'''
m = replace_function(m, "    override fun onPause()", ON_PAUSE, "persist look settings on pause")

ON_DESTROY = r'''    override fun onDestroy() {
        cameraProvider?.unbindAll()
        tapeAudio.stop()
        try { soundPool?.release() } catch (_: Exception) { }
        soundPool = null
        persistNtscrtLookStates()
        ntscrtApplyHandler.removeCallbacksAndMessages(null)
        pendingNtscrtApply = null
        ntscrtPersistHandler.removeCallbacksAndMessages(null)
        pendingNtscrtPersist = null

        // Stop the frame producer before releasing its bitmap and native renderer.
        cameraExecutor.shutdown()
        try { cameraExecutor.awaitTermination(4, TimeUnit.SECONDS) } catch (_: InterruptedException) { }
        ntscrtUpdateExecutor.shutdown()
        try { ntscrtUpdateExecutor.awaitTermination(4, TimeUnit.SECONDS) } catch (_: InterruptedException) { }

        if (::frameProcessor.isInitialized) frameProcessor.release()
        if (ntscrtHandle != 0L) NtscrtNative.nativeDestroy(ntscrtHandle)
        ntscrtHandle = 0L
        if (nativeHandle != 0L) NtscNative.destroy(nativeHandle)
        nativeHandle = 0L
        super.onDestroy()
    }'''
m = replace_function(m, "    override fun onDestroy()", ON_DESTROY, "safe native and frame shutdown")

checks = [
    'versionName = "1.8"',
    'versionCode = 11',
    'private fun schedulePersistNtscrtLookStates()',
    'private fun persistNtscrtLookStates()',
    'ntscrtLookStates[activeNtscrtLookKey] = activeNtscrtLook',
    'ntscrtUpdateExecutor.shutdown()',
    'cameraExecutor.awaitTermination(4, TimeUnit.SECONDS)',
]
for needle in checks:
    if needle not in m and needle not in g:
        raise SystemExit("RVHS 1.8 assertion failed: " + needle)

MAIN.write_text(m)
print("RVHS 1.8 patch applied: per-filter settings survive relaunch, slider edits mutate only the active look with debounced persistence, and native/frame workers shut down before renderer release.")
