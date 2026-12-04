#!/usr/bin/env python3
"""Apply RVHS 1.6 native Android improvements on top of RVHS 1.2."""
from pathlib import Path

ROOT = Path.cwd()
APP = ROOT / "ntsc-android"
MAIN = APP / "app/src/main/java/com/ntscandroid/app/MainActivity.kt"
GRADLE = APP / "app/build.gradle.kts"
MANIFEST = APP / "app/src/main/AndroidManifest.xml"
JNI = Path(__import__("os").environ.get("NTSCRT_DIR", "")) / "port/android-jni/src/lib.rs"

for path in (MAIN, GRADLE, MANIFEST, JNI):
    if not path.is_file():
        raise SystemExit(f"RVHS 1.6 source missing: {path}")

def once(src: str, old: str, new: str, label: str) -> str:
    if new in src:
        return src
    if old not in src:
        raise SystemExit(f"RVHS 1.6 patch point missing: {label}")
    return src.replace(old, new, 1)

# Version identity. RVHS 1.6 is an upgrade install over RVHS 1.2.
g = GRADLE.read_text()
g = once(g, "versionCode = 8", "versionCode = 9", "version code")
g = once(g, 'versionName = "1.2"', 'versionName = "1.6"', "version name")
if 'applicationId = "com.realvhscam.baoaka06"' not in g:
    raise SystemExit("Unexpected RVHS package ID")
GRADLE.write_text(g)

m = MANIFEST.read_text()
m = m.replace('android:label="NTSC Cam Beta 1.5"', 'android:label="RVHS"')
m = m.replace('android:label="NTSC Cam Beta 1.4"', 'android:label="RVHS"')
m = m.replace('android:label="NTSC Cam Beta 1.3"', 'android:label="RVHS"')
if 'android:label="RVHS"' not in m:
    raise SystemExit("Could not confirm RVHS app label")
MANIFEST.write_text(m)

main = MAIN.read_text()

# Camera output choices: WGA 640x360 and VGA 640x480. VGA is the default.
main = once(
    main,
    "private val requestedSizes = arrayOf(Size(640, 480), Size(960, 720), Size(1440, 1080))",
    "private val requestedSizes = arrayOf(Size(640, 360), Size(640, 480))",
    "WGA/VGA camera sizes"
)
main = once(
    main,
    'private val resolutionLabels = arrayOf("480P", "720P", "1080P")',
    'private val resolutionLabels = arrayOf("WGA 360P", "VGA 480P")',
    "WGA/VGA labels"
)
if "private var resolutionIndex = 1" not in main:
    raise SystemExit("VGA default index no longer equals one")

# Select the matching sensor aspect ratio for each native camera mode.
main = once(
    main,
    ".setAspectRatioStrategy(AspectRatioStrategy.RATIO_4_3_FALLBACK_AUTO_STRATEGY)",
    """.setAspectRatioStrategy(
                if (resolutionIndex == 0) AspectRatioStrategy.RATIO_16_9_FALLBACK_AUTO_STRATEGY
                else AspectRatioStrategy.RATIO_4_3_FALLBACK_AUTO_STRATEGY
            )""",
    "correct WGA/VGA aspect ratio"
)

# Replace Beta 1.5's obsolete SD/HD/FHD cycle with WGA/VGA.
main = once(
    main,
    'resolutionButton = VhsButton(this, "HD")',
    'resolutionButton = VhsButton(this, "VGA")',
    "initial VGA button label"
)
main = once(
    main,
    'text = when (resolutionIndex) { 0 -> "SD"; 1 -> "HD"; else -> "FHD" }',
    'text = resolutionLabels[resolutionIndex]',
    "WGA/VGA selector label"
)
main = main.replace(
    "RVHS keeps 60 FPS at SD/HD analysis resolution. Select HD or use 30 FPS for FHD.",
    "RVHS uses WGA/VGA analysis sizes. Select a fixed 30 or 60 FPS mode supported by this camera."
)

# RVHS 1.2 already uses KEEP_ONLY_LATEST, exact Camera2 FPS ranges, reusable
# direct buffers and a serialized debounced native settings executor. Reduce
# the NTSCRT working width one more step to lower per-frame shader/CPU cost.
main = once(
    main,
    "filteredFrame, ntscrtFrame++, if (targetFps >= 60) 480 else 640",
    "filteredFrame, ntscrtFrame++, if (targetFps >= 60) 360 else 480",
    "lower NTSCRT working width for 30/60 FPS"
)

# TUNE must open controls belonging to the currently selected filter family,
# not always NTSC controls. Values still flow through RVHS 1.2's per-look state
# and serialized/coalesced native apply path.
tune_old = 'private fun showTuneDialog() { showNtscrtStageControls("ntsc") }'
tune_new = r'''private fun showTuneDialog() {
        val label = activeNtscrtLookKey.lowercase(Locale.US)
        val stage = when {
            label.contains("nightshot") -> "digital"
            label.contains("crt") || label.contains("shader") -> "shader"
            label.contains("digital") || label.contains("minidv") || label.contains("webcam") -> "digital"
            label.contains("glitch") || label.contains("vcr") || label.contains("tracking") -> "glitch"
            else -> "ntsc"
        }
        showNtscrtStageControls(stage)
    }'''
main = once(main, tune_old, tune_new, "TUNE follows active filter stage")

# Update user-visible About/version caption from the previous RVHS release.
main = main.replace('"RVHS · 1.1"', '"RVHS · 1.6"')
main = main.replace('"About · RVHS 1.1"', '"About · RVHS 1.6"')
MAIN.write_text(main)

# Keep the native app strictly on the original JNI namespace and package ID.
# This patch does not add a WebView, HTML activity, or web-camera wrapper.
print("RVHS 1.6 native patch applied: package version, VGA/WGA-only camera sizes, matching aspect ratios, active-stage TUNE routing, and lower NTSCRT working width.")
