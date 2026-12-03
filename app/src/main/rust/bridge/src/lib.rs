use std::{panic::catch_unwind, ptr};

use jni::{
    objects::{JByteArray, JClass},
    sys::{jbyteArray, jint, jfloat},
    JNIEnv,
};
use ntsc_rs::{
    ctx,
    settings::standard::{NtscEffect, UseField, VHSTapeSpeed},
    yiq_fielding::Rgbx,
};

const TRACKING: i32 = 1 << 0;
const VHS: i32 = 1 << 1;
const CHROMA_NOISE: i32 = 1 << 2;
const COMPOSITE_NOISE: i32 = 1 << 3;
const HEAD_SWITCHING: i32 = 1 << 4;
const SNOW: i32 = 1 << 5;

#[no_mangle]
pub extern "system" fn Java_com_ntsc_camera_NativeNtsc_processRgba(
    mut env: JNIEnv,
    _class: JClass,
    input: JByteArray,
    width: jint,
    height: jint,
    frame_number: jint,
    flags: jint,
    tape_speed: jint,
    tracking_intensity: jfloat,
) -> jbyteArray {
    let original = match env.convert_byte_array(&input) {
        Ok(bytes) => bytes,
        Err(_) => return ptr::null_mut(),
    };
    let w = width.max(0) as usize;
    let h = height.max(0) as usize;
    let expected = w.saturating_mul(h).saturating_mul(4);
    if w == 0 || h == 0 || expected != original.len() || w > 4096 || h > 4096 {
        return env.byte_array_from_slice(&original).map(|array| array.into_raw()).unwrap_or(ptr::null_mut());
    }

    let mut output = original.clone();
    let work = catch_unwind(std::panic::AssertUnwindSafe(|| {
        let mut effect = NtscEffect::default();
        effect.use_field = UseField::Both;
        effect.random_seed = 0x4E545343;
        effect.tracking_noise.enabled = flags & TRACKING != 0;
        effect.tracking_noise.settings.wave_intensity = (tracking_intensity.clamp(0.0, 100.0) / 100.0) * 24.0;
        effect.vhs_settings.enabled = flags & VHS != 0;
        effect.chroma_noise.enabled = flags & CHROMA_NOISE != 0;
        effect.composite_noise.enabled = flags & COMPOSITE_NOISE != 0;
        effect.head_switching.enabled = flags & HEAD_SWITCHING != 0;
        effect.snow_intensity = if flags & SNOW != 0 { 0.00025 } else { 0.0 };
        effect.vhs_settings.settings.tape_speed = match tape_speed {
            0 => VHSTapeSpeed::SP,
            2 => VHSTapeSpeed::EP,
            _ => VHSTapeSpeed::LP,
        };
        effect.apply_effect_to_buffer::<Rgbx, u8>(ctx::global(), (w, h), &mut output, frame_number.max(0) as usize, [1.0, 1.0]);
    }));
    if work.is_err() { output = original; }
    env.byte_array_from_slice(&output).map(|array| array.into_raw()).unwrap_or(ptr::null_mut())
}
