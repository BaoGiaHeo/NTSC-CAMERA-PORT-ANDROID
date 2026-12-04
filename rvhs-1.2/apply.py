#!/usr/bin/env python3
"""Apply RVHS 1.2 real-time pipeline and per-filter control fixes."""
from pathlib import Path
import os

ROOT = Path.cwd()
APP = ROOT / "ntsc-android"
JAVA = APP / "app/src/main/java/com/ntscandroid/app"
MAIN = JAVA / "MainActivity.kt"
WRAPPER = JAVA / "NtscrtNative.kt"
GRADLE = APP / "app/build.gradle.kts"
NTSCRT = Path(os.environ.get("NTSCRT_DIR", ""))
JNI = NTSCRT / "port/android-jni/src/lib.rs"

for required in (MAIN, WRAPPER, GRADLE, JNI):
    if not required.is_file():
        raise SystemExit(f"RVHS 1.2 required file missing: {required}")

def once(src: str, old: str, new: str, label: str) -> str:
    if new in src:
        return src
    if old not in src:
        raise SystemExit(f"RVHS 1.2 patch point missing: {label}")
    return src.replace(old, new, 1)

def method(src: str, start: str, end: str, replacement: str, label: str) -> str:
    a = src.find(start)
    if a < 0:
        raise SystemExit(f"RVHS 1.2 method missing: {label}")
    b = src.find(end, a + len(start))
    if b < 0:
        raise SystemExit(f"RVHS 1.2 method boundary missing: {label}")
    return src[:a] + replacement + src[b:]

# Version identity.
g = GRADLE.read_text()
g = once(g, "versionCode = 7", "versionCode = 8", "version code")
g = once(g, 'versionName = "1.1"', 'versionName = "1.2"', "version name")
if 'applicationId = "com.realvhscam.baoaka06"' not in g:
    raise SystemExit("RVHS package ID changed unexpectedly")
GRADLE.write_text(g)

# The analyzer already rotates/mirrors into a tightly packed RGBA buffer.
# Run NTSCRT directly on that buffer instead of rotating and copying it again.
w = WRAPPER.read_text()
anchor = "        @JvmStatic external fun nativeDescribe(shaderDirectory: String): String"
decl = '''        @JvmStatic external fun nativeProcessPrepared(
            handle: Long,
            source: ByteBuffer,
            sourceWidth: Int,
            sourceHeight: Int,
            output: ByteBuffer,
            frameNumber: Long,
            maxProcessingWidth: Int
        ): Boolean

'''
w = once(w, anchor, decl + anchor, "prepared-frame JNI declaration")
WRAPPER.write_text(w)

m = MAIN.read_text()
old_call = '''                    NtscrtNative.nativeProcess(
                        ntscrtHandle, inputFrame, outWidth * 4, outWidth, outHeight,
                        0, false, filteredFrame, ntscrtFrame++
                    )'''
new_call = '''                    NtscrtNative.nativeProcessPrepared(
                        ntscrtHandle, inputFrame, outWidth, outHeight,
                        filteredFrame, ntscrtFrame++, if (targetFps >= 60) 480 else 640
                    )'''
m = once(m, old_call, new_call, "use prepared NTSCRT frame path")

# Use a separate serialized executor for settings changes. Camera analysis
# stays on cameraExecutor; native mutex still protects the Engine while it
# renders. Coalesce slider input at ~30 updates/s rather than waiting for the
# finger to stop moving.
m = once(
    m,
    "    private var pendingNtscrtApply: Runnable? = null\n",
    "    private var pendingNtscrtApply: Runnable? = null\n"
    "    private val ntscrtUpdateExecutor = Executors.newSingleThreadExecutor()\n"
    "    @Volatile private var ntscrtPendingLookJson = \"\"\n"
    "    @Volatile private var ntscrtPendingLookKey = \"NTSC · Default\"\n"
    "    @Volatile private var ntscrtApplyRevision = 0L\n"
    "    @Volatile private var ntscrtLastApplyMs = 0L\n"
    "    private var ntscrtApplyScheduled = false\n",
    "dedicated filter-update executor"
)
SCHEDULER = r'''    private fun scheduleNtscrtLookApply(delayMs: Long = 0L) {
        ntscrtPendingLookJson = try { activeNtscrtLook.toString() } catch (_: Exception) { return }
        ntscrtPendingLookKey = activeNtscrtLookKey
        ntscrtApplyRevision += 1L
        if (ntscrtApplyScheduled) return
        ntscrtApplyScheduled = true
        val elapsed = System.currentTimeMillis() - ntscrtLastApplyMs
        val throttle = (34L - elapsed).coerceAtLeast(0L)
        val wait = maxOf(delayMs, throttle)
        val task = Runnable {
            ntscrtApplyScheduled = false
            val key = ntscrtPendingLookKey
            val raw = ntscrtPendingLookJson
            val revision = ntscrtApplyRevision
            val handle = ntscrtHandle
            if (key != activeNtscrtLookKey || handle == 0L) return@Runnable
            try {
                ntscrtUpdateExecutor.execute {
                    if (handle != ntscrtHandle || key != activeNtscrtLookKey ||
                        revision != ntscrtApplyRevision) return@execute
                    val ok = try { NtscrtNative.nativeSetLook(handle, raw) } catch (_: Throwable) { false }
                    ntscrtLastApplyMs = System.currentTimeMillis()
                    if (!ok) runOnUiThread { toast("NTSCRT could not apply this filter value") }
                }
            } catch (_: Exception) {
                runOnUiThread { toast("Filter update queue is unavailable") }
            }
        }
        pendingNtscrtApply = task
        ntscrtApplyHandler.postDelayed(task, wait)
    }

'''
m = method(
    m,
    "    private fun scheduleNtscrtLookApply(delayMs: Long = 0L) {",
    "    private fun defaultNtscrtLook(): JSONObject =",
    SCHEDULER,
    "coalesced filter update scheduler"
)
m = once(m, "scheduleNtscrtLookApply(120L)", "scheduleNtscrtLookApply(0L)", "apply slider values while dragging")
# Remove the old per-frame toast. It measured completed analyzer throughput,
# not the camera sensor's locked capture mode, and interrupted the preview.
m = method(
    m,
    "    private fun recordInputFrameRate() {",
    "    private fun analyze(image: ImageProxy) {",
    "",
    "remove misleading analyzer-FPS toast"
)
m = m.replace("         recordInputFrameRate()\n", "")
m = m.replace("    @Volatile private var measuredInputFps = 0\n", "")
m = m.replace("    private var fpsWindowStartNs = 0L\n", "")
m = m.replace("    private var fpsWindowFrames = 0\n", "")
m = m.replace("    private var lastFpsWarningMs = 0L\n", "")
m = m.replace("            fpsWindowStartNs = 0L\n", "")
m = m.replace("            fpsWindowFrames = 0\n", "")
MAIN.write_text(m)

# Patch the Android JNI bridge. Prepared input is already rotated and packed.
# A reduced working image caps CPU-heavy NTSC/glitch work before the GPU CRT
# stage; the final frame is upscaled back into the original output buffer.
rs = JNI.read_text()
rs = once(
    rs,
    "    ntsc_default_values, ntsc_settings, preset_parameters, CRT_SHADERS, Engine, Image, Look, NtscKind, NtscSetting,",
    "    ntsc_default_values, ntsc_settings, preset_parameters, CRT_SHADERS, Engine, Image, Look, Settings, NtscKind, NtscSetting,",
    "import cached render settings type"
)
rs = once(
    rs,
    "    frame: usize,\n}",
    "    frame: usize,\n    settings_size: Option<(u32, u32)>,\n    settings_cache: Option<Settings>,\n}",
    "cache settings in JNI session"
)
rs = once(
    rs,
    "let session = Session { engine, look:default_look(), shader_dir:PathBuf::from(shader_path), frame:0 };",
    "let session = Session { engine, look:default_look(), shader_dir:PathBuf::from(shader_path), frame:0, settings_size:None, settings_cache:None };",
    "initialize settings cache"
)
rs = once(
    rs,
    "Ok(mut s) => { s.look = look; 1 }",
    "Ok(mut s) => { s.look = look; s.settings_cache = None; s.settings_size = None; 1 }",
    "invalidate settings after look changes"
)

# Replace per-frame allocation in the prepare stage with a direct write into
# the caller's reusable ByteBuffer.
rotate_helper = r'''
fn rotate_rgba_into(
    src: &[u8], row_stride: usize, width: usize, height: usize,
    rotation: i32, front: bool, output: &mut [u8]
) -> (usize, usize) {
    let (out_w, out_h) = if rotation == 90 || rotation == 270 { (height, width) } else { (width, height) };
    let needed = out_w.saturating_mul(out_h).saturating_mul(4);
    if needed > output.len() { return (0, 0); }
    for sy in 0..height {
        for sx in 0..width {
            let si = sy * row_stride + sx * 4;
            if si + 3 >= src.len() { continue; }
            let (mut dx, dy) = match rotation {
                90 => (height - 1 - sy, sx),
                180 => (width - 1 - sx, height - 1 - sy),
                270 => (sy, width - 1 - sx),
                _ => (sx, sy),
            };
            if front { dx = out_w - 1 - dx; }
            let di = (dy * out_w + dx) * 4;
            output[di..di + 4].copy_from_slice(&src[si..si + 4]);
        }
    }
    (out_w, out_h)
}

fn resize_raw_nearest(src: &[u8], sw: usize, sh: usize, dw: usize, dh: usize) -> Vec<u8> {
    let mut out = vec![0u8; dw.saturating_mul(dh).saturating_mul(4)];
    if sw == 0 || sh == 0 || dw == 0 || dh == 0 { return out; }
    for y in 0..dh {
        let sy = (y as u64 * sh as u64 / dh as u64) as usize;
        for x in 0..dw {
            let sx = (x as u64 * sw as u64 / dw as u64) as usize;
            let si = (sy * sw + sx) * 4;
            let di = (y * dw + x) * 4;
            out[di..di + 4].copy_from_slice(&src[si..si + 4]);
        }
    }
    out
}

'''
if "fn rotate_rgba_into(" not in rs:
    rs = once(
        rs,
        "fn resize_nearest(image: &Image, width: u32, height: u32) -> Vec<u8> {",
        rotate_helper + "fn resize_nearest(image: &Image, width: u32, height: u32) -> Vec<u8> {",
        "insert zero-allocation rotation and working-size scaler"
    )

old_prepare = '''    let input = unsafe { std::slice::from_raw_parts(src_ptr, input_len) };
    let (width, height, rgba) = rotate_rgba(
        input,
        row_stride as usize,
        src_width as usize,
        src_height as usize,
        rotation,
        front_lens != 0
    );
    if width.saturating_mul(height).saturating_mul(4) > out_capacity {
        return 0;
    }
    unsafe { std::ptr::copy_nonoverlapping(rgba.as_ptr(), out_ptr, rgba.len()); }
    1'''
new_prepare = '''    let input = unsafe { std::slice::from_raw_parts(src_ptr, input_len) };
    let output = unsafe { std::slice::from_raw_parts_mut(out_ptr, out_capacity) };
    let (width, height) = rotate_rgba_into(
        input, row_stride as usize, src_width as usize, src_height as usize,
        rotation, front_lens != 0, output
    );
    if width == 0 || height == 0 { return 0; }
    1'''
rs = once(rs, old_prepare, new_prepare, "write rotated pixels directly into reusable buffer")

prepared_jni = r'''

#[no_mangle]
pub extern "system" fn Java_com_ntscandroid_app_NtscrtNative_nativeProcessPrepared(
    mut env: JNIEnv,
    _class: JClass,
    handle: jlong,
    source: JByteBuffer,
    src_width: jint,
    src_height: jint,
    output: JByteBuffer,
    frame_number: jlong,
    max_processing_width: jint
) -> jboolean {
    if handle == 0 || src_width <= 0 || src_height <= 0 { return 0; }
    let src_capacity = match env.get_direct_buffer_capacity(&source) {
        Ok(v) if v > 0 => v as usize, _ => return 0
    };
    let out_capacity = match env.get_direct_buffer_capacity(&output) {
        Ok(v) if v > 0 => v as usize, _ => return 0
    };
    let src_ptr = match env.get_direct_buffer_address(&source) {
        Ok(v) if !v.is_null() => v, _ => return 0
    };
    let out_ptr = match env.get_direct_buffer_address(&output) {
        Ok(v) if !v.is_null() => v, _ => return 0
    };
    let sw = src_width as usize;
    let sh = src_height as usize;
    let required = sw.saturating_mul(sh).saturating_mul(4);
    if required > src_capacity || required > out_capacity { return 0; }
    let input = unsafe { std::slice::from_raw_parts(src_ptr, required) };
    let state = unsafe { &*(handle as *const Mutex<Session>) };

    let result = std::panic::catch_unwind(std::panic::AssertUnwindSafe(|| -> anyhow::Result<Vec<u8>> {
        let mut session = state.lock().map_err(|_| anyhow::anyhow!("NTSCRT session lock poisoned"))?;
        let cap = (max_processing_width.max(160) as usize).min(sw);
        let pw = cap.max(1);
        let ph = ((sh as u64 * pw as u64 + sw as u64 / 2) / sw as u64).max(1) as usize;
        let reduced = resize_raw_nearest(input, sw, sh, pw, ph);
        session.engine.set_source(Image::new(pw as u32, ph as u32, reduced));

        let frame = frame_number.max(0) as usize;
        if session.settings_cache.is_none() || session.settings_size != Some((pw as u32, ph as u32)) {
            session.settings_cache = Some(session.look.render_settings(
                (pw as u32, ph as u32), &session.shader_dir, frame
            )?);
            session.settings_size = Some((pw as u32, ph as u32));
        }
        let mut settings = session.settings_cache.take().expect("settings cache created");
        settings.frame = frame;
        if let Some(digital) = settings.digital.as_mut() {
            digital.frame = frame as i64;
        }

        let rendered_result = session.engine.render(&settings, (pw as u32, ph as u32));
        session.settings_cache = Some(settings);
        let rendered = rendered_result?;
        let full = if rendered.width == sw as u32 && rendered.height == sh as u32 {
            rendered.rgba
        } else {
            resize_nearest(&rendered, sw as u32, sh as u32)
        };
        Ok(full)
    }));

    match result {
        Ok(Ok(bytes)) if bytes.len() == required => {
            unsafe { std::ptr::copy_nonoverlapping(bytes.as_ptr(), out_ptr, bytes.len()); }
            1
        }
        _ => 0
    }
}
'''
if "Java_com_ntscandroid_app_NtscrtNative_nativeProcessPrepared" not in rs:
    anchor = "#[no_mangle]\npub extern \"system\" fn Java_com_ntscandroid_app_NtscrtNative_nativeDescribe("
    rs = once(rs, anchor, prepared_jni + "\n" + anchor, "prepared frame JNI entry point")
JNI.write_text(rs)

print("RVHS 1.2 patch applied: prepared-frame path, cached settings, reduced effect working width (640 at 30 FPS / 480 at 60 FPS), direct frame rotation, and responsive isolated filter updates.")
