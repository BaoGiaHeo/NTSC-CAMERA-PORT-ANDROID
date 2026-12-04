use std::path::PathBuf;
use std::sync::Mutex;

use jni::objects::{JByteBuffer, JClass, JString};
use jni::sys::{jboolean, jint, jlong};
use jni::JNIEnv;
use ntscrt_engine::{
    glitch::{GlitchParam, Kind as GlitchKind, PARAMS as GLITCH_PARAMS},
    codec::{DigitalFormat, DigitalParam, DigitalParamKind},
    ntsc_default_values, ntsc_settings, preset_parameters, CRT_SHADERS, Engine, Image, Look, NtscKind, NtscSetting,
};
use serde_json::{json, Map, Value};

struct Session {
    engine: Engine,
    look: Look,
    shader_dir: PathBuf,
    frame: usize,
}

fn default_look() -> Look {
    let mut look = Look::default();
    look.ntsc_enabled = Some(true);
    look.downscale_enabled = Some(false);
    look.shader_enabled = Some(false);
    look.glitch_enabled = false;
    look.digital = None;
    look
}

fn as_setting_value(setting: &NtscSetting, defaults: &Map<String, Value>) -> Value {
    let default = defaults.get(&setting.name).cloned().unwrap_or(Value::Null);
    let base = match &setting.kind {
        NtscKind::Boolean => json!({"type":"toggle","default":default.as_bool().unwrap_or(false)}),
        NtscKind::Percentage { logarithmic } => json!({
            "type":"slider","min":0.0,"max":1.0,"logarithmic":logarithmic,
            "default":default.as_f64().unwrap_or(0.0)
        }),
        NtscKind::Int { min, max } => json!({
            "type":"slider","min":min,"max":max,"step":1,
            "default":default.as_i64().unwrap_or(*min as i64)
        }),
        NtscKind::Float { min, max, logarithmic } => json!({
            "type":"slider","min":min,"max":max,"logarithmic":logarithmic,
            "default":default.as_f64().unwrap_or(*min as f64)
        }),
        NtscKind::Enumeration { options } => json!({
            "type":"choice","options":options.iter().map(|(name,index)|json!({"label":name,"value":index})).collect::<Vec<_>>(),
            "default":default.as_i64().unwrap_or(0)
        }),
        NtscKind::Group { children } => json!({
            "type":"group","children":children.iter().map(|c|as_setting_value(c,defaults)).collect::<Vec<_>>()
        }),
        NtscKind::Section { children } => json!({
            "type":"section","children":children.iter().map(|c|as_setting_value(c,defaults)).collect::<Vec<_>>()
        }),
    };
    let mut out = base.as_object().cloned().unwrap_or_default();
    out.insert("id".into(), Value::String(setting.name.clone()));
    out.insert("label".into(), Value::String(setting.label.clone()));
    out.insert("description".into(), setting.description.clone().map(Value::String).unwrap_or(Value::Null));
    Value::Object(out)
}


fn glitch_schema(param: &GlitchParam) -> Value {
    let kind = match param.kind {
        GlitchKind::Slider { min, max, percent, unit } => json!({
            "type":"slider","min":min,"max":max,"percent":percent,"unit":unit
        }),
        GlitchKind::Toggle => json!({"type":"toggle"}),
        GlitchKind::Seed => json!({"type":"seed"}),
        GlitchKind::Choice(options) => json!({"type":"choice","options":options}),
    };
    json!({
        "id":param.id,"label":param.label,"group":param.group.label(),
        "default":param.default,"help":param.help,"section":param.section,"control":kind
    })
}

fn digital_schema(param: &DigitalParam) -> Value {
    let kind = match param.kind {
        DigitalParamKind::Slider { min, max, percent, unit } => json!({
            "type":"slider","min":min,"max":max,"percent":percent,"unit":unit,"step":param.step
        }),
        DigitalParamKind::Choice(options) => json!({"type":"choice","options":options}),
    };
    json!({
        "id":param.id,"label":param.label,"group":param.group.label(),
        "default":param.default_value,"help":param.help,"control":kind
    })
}

fn schema_json(shader_dir: &std::path::Path) -> String {
    let defaults = ntsc_default_values();
    let ntsc = ntsc_settings().iter().map(|s|as_setting_value(s,&defaults)).collect::<Vec<_>>();
    let glitch = GLITCH_PARAMS.iter().map(glitch_schema).collect::<Vec<_>>();
    let digital = DigitalParam::all().iter().map(digital_schema).collect::<Vec<_>>();
    let formats = DigitalFormat::all().iter().map(|f|json!({
        "id":f.id,"name":f.name,"width":f.width,"description":f.blurb,"values":f.values_map()
    })).collect::<Vec<_>>();
    let shaders = CRT_SHADERS.iter().map(|(id,name,path)| {
        let params = preset_parameters(&shader_dir.join(path)).unwrap_or_default().iter().map(|p| json!({
            "id":p.name,"label":p.name,"description":p.description,
            "default":p.initial,
            "control":{"type":"slider","min":p.minimum,"max":p.maximum,"step":p.step,"unit":""}
        })).collect::<Vec<_>>();
        json!({"id":id,"name":name,"path":path,"params":params})
    }).collect::<Vec<_>>();
    json!({
        "version":"0.30.3",
        "ntsc":ntsc,
        "glitch":glitch,
        "digital":digital,
        "digitalFormats":formats,
        "crtShaders":shaders
    }).to_string()
}

fn rotate_rgba(
    src: &[u8], row_stride: usize, width: usize, height: usize, rotation: i32, front: bool
) -> (usize, usize, Vec<u8>) {
    let (out_w, out_h) = if rotation == 90 || rotation == 270 { (height,width) } else {(width,height)};
    let mut out = vec![0u8; out_w * out_h * 4];
    for sy in 0..height {
        for sx in 0..width {
            let si = sy * row_stride + sx * 4;
            if si + 3 >= src.len() { continue; }
            let (mut dx,dy) = match rotation {
                90 => (height - 1 - sy, sx),
                180 => (width - 1 - sx, height - 1 - sy),
                270 => (sy, width - 1 - sx),
                _ => (sx,sy),
            };
            if front { dx = out_w - 1 - dx; }
            let di = (dy * out_w + dx) * 4;
            out[di..di+4].copy_from_slice(&src[si..si+4]);
        }
    }
    (out_w,out_h,out)
}

fn resize_nearest(image: &Image, width: u32, height: u32) -> Vec<u8> {
    if image.width == width && image.height == height { return image.rgba.clone(); }
    let mut out = vec![0u8; (width * height * 4) as usize];
    for y in 0..height {
        let sy = (y as u64 * image.height as u64 / height.max(1) as u64) as u32;
        for x in 0..width {
            let sx = (x as u64 * image.width as u64 / width.max(1) as u64) as u32;
            let si = ((sy * image.width + sx) * 4) as usize;
            let di = ((y * width + x) * 4) as usize;
            out[di..di+4].copy_from_slice(&image.rgba[si..si+4]);
        }
    }
    out
}

#[no_mangle]
pub extern "system" fn Java_com_ntscandroid_app_NtscrtNative_nativeCreate(
    mut env: JNIEnv, _class: JClass, shader_dir: JString
) -> jlong {
    let result = std::panic::catch_unwind(std::panic::AssertUnwindSafe(|| -> anyhow::Result<jlong> {
        let shader_path: String = env.get_string(&shader_dir)?.into();
        let engine = Engine::new()?;
        let session = Session { engine, look:default_look(), shader_dir:PathBuf::from(shader_path), frame:0 };
        Ok(Box::into_raw(Box::new(Mutex::new(session))) as jlong)
    }));
    match result {
        Ok(Ok(ptr)) => ptr,
        Ok(Err(err)) => {
            let _ = env.throw_new("java/lang/RuntimeException", format!("NTSCRT init: {err:#}"));
            0
        }
        Err(_) => {
            let _ = env.throw_new("java/lang/RuntimeException","NTSCRT graphics driver failed during initialization");
            0
        }
    }
}

#[no_mangle]
pub extern "system" fn Java_com_ntscandroid_app_NtscrtNative_nativeSetLook(
    mut env: JNIEnv, _class: JClass, handle: jlong, raw: JString
) -> jboolean {
    if handle == 0 { return 0; }
    let parsed = (|| -> anyhow::Result<Look> {
        let text: String = env.get_string(&raw)?.into();
        Look::parse(&text)
    })();
    let look = match parsed {
        Ok(l) => l,
        Err(err) => {
            let _ = env.throw_new("java/lang/IllegalArgumentException", format!("NTSCRT look JSON: {err:#}"));
            return 0;
        }
    };
    let state = unsafe { &*(handle as *const Mutex<Session>) };
    match state.lock() {
        Ok(mut s) => { s.look = look; 1 }
        Err(_) => 0
    }
}

#[no_mangle]
pub extern "system" fn Java_com_ntscandroid_app_NtscrtNative_nativePrepareFrame(
    mut env: JNIEnv,
    _class: JClass,
    source: JByteBuffer,
    row_stride: jint,
    src_width: jint,
    src_height: jint,
    rotation: jint,
    front_lens: jboolean,
    output: JByteBuffer
) -> jboolean {
    if src_width <= 0 || src_height <= 0 || row_stride < src_width * 4 {
        return 0;
    }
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
    let input_len = (row_stride as usize).saturating_mul(src_height as usize).min(src_capacity);
    let input = unsafe { std::slice::from_raw_parts(src_ptr, input_len) };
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
    1
}

#[no_mangle]
pub extern "system" fn Java_com_ntscandroid_app_NtscrtNative_nativeProcess(
    mut env: JNIEnv,
    _class: JClass,
    handle: jlong,
    source: JByteBuffer,
    row_stride: jint,
    src_width: jint,
    src_height: jint,
    rotation: jint,
    front_lens: jboolean,
    output: JByteBuffer,
    frame_number: jlong
) -> jboolean {
    if handle == 0 || src_width <= 0 || src_height <= 0 || row_stride < src_width * 4 { return 0; }
    let src_capacity = match env.get_direct_buffer_capacity(&source) { Ok(v) if v > 0 => v as usize, _ => return 0 };
    let out_capacity = match env.get_direct_buffer_capacity(&output) { Ok(v) if v > 0 => v as usize, _ => return 0 };
    let src_ptr = match env.get_direct_buffer_address(&source) { Ok(v) if !v.is_null() => v, _ => return 0 };
    let out_ptr = match env.get_direct_buffer_address(&output) { Ok(v) if !v.is_null() => v, _ => return 0 };
    let input_len = (row_stride as usize).saturating_mul(src_height as usize).min(src_capacity);
    let input = unsafe { std::slice::from_raw_parts(src_ptr, input_len) };
    let (w,h,rgba) = rotate_rgba(input,row_stride as usize,src_width as usize,src_height as usize,rotation,front_lens != 0);
    if w.saturating_mul(h).saturating_mul(4) > out_capacity { return 0; }
    let state = unsafe { &*(handle as *const Mutex<Session>) };
    let result = std::panic::catch_unwind(std::panic::AssertUnwindSafe(|| -> anyhow::Result<Vec<u8>> {
        let mut session = state.lock().map_err(|_| anyhow::anyhow!("NTSCRT session lock poisoned"))?;
        session.engine.set_source(Image::new(w as u32,h as u32,rgba));
        let settings = session.look.render_settings((w as u32,h as u32),&session.shader_dir,frame_number.max(0) as usize)?;
        let rendered = session.engine.render(&settings,(w as u32,h as u32))?;
        session.frame = frame_number.max(0) as usize;
        Ok(resize_nearest(&rendered,w as u32,h as u32))
    }));
    match result {
        Ok(Ok(bytes)) => {
            unsafe { std::ptr::copy_nonoverlapping(bytes.as_ptr(),out_ptr,bytes.len()); }
            1
        }
        _ => 0
    }
}

#[no_mangle]
pub extern "system" fn Java_com_ntscandroid_app_NtscrtNative_nativeDescribe(
    mut env: JNIEnv, _class: JClass, shader_dir: JString
) -> jni::sys::jstring {
    let path: String = match env.get_string(&shader_dir) {
        Ok(v) => v.into(),
        Err(err) => {
            let _ = env.throw_new("java/lang/IllegalArgumentException", format!("NTSCRT shader path: {err}"));
            return std::ptr::null_mut();
        }
    };
    let result = std::panic::catch_unwind(std::panic::AssertUnwindSafe(|| {
        schema_json(std::path::Path::new(&path))
    }));
    let json = match result {
        Ok(value) => value,
        Err(_) => {
            let _ = env.throw_new("java/lang/RuntimeException", "NTSCRT metadata generation panicked");
            return std::ptr::null_mut();
        }
    };
    match env.new_string(json) {
        Ok(s) => s.into_raw(),
        Err(err) => {
            let _ = env.throw_new("java/lang/RuntimeException", format!("NTSCRT metadata string: {err}"));
            std::ptr::null_mut()
        }
    }
}

#[no_mangle]
pub extern "system" fn Java_com_ntscandroid_app_NtscrtNative_nativeDestroy(
    _env: JNIEnv, _class: JClass, handle: jlong
) {
    if handle != 0 {
        unsafe { drop(Box::from_raw(handle as *mut Mutex<Session>)); }
    }
}
