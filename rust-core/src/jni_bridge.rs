//! JNI bridge exposing `renderGifNative` to Android and Desktop Compose JVM.

use std::panic::{catch_unwind, AssertUnwindSafe};
use std::path::PathBuf;
use std::sync::mpsc;
use std::thread;

use jni::objects::{JClass, JObject, JString, JValue};
use jni::sys::{jint, jstring};
use jni::JNIEnv;

use crate::shader::{
    render_holo_gif, HighlightEffect, HoloPattern, MetalTone, RenderMode, RenderOptions,
};

fn read_jstring(env: &mut JNIEnv, s: &JString) -> Result<String, String> {
    if s.is_null() {
        return Ok(String::new());
    }
    let jstr = env
        .get_string(s)
        .map_err(|e| format!("读取 JNI 字符串失败: {e}"))?;
    Ok(String::from(jstr))
}

fn make_jstring(env: &mut JNIEnv, text: &str) -> jstring {
    match env.new_string(text) {
        Ok(s) => s.into_raw(),
        Err(_) => std::ptr::null_mut(),
    }
}

#[no_mangle]
pub extern "system" fn Java_dev_holocard_nativebridge_HoloNative_renderGifNative<'local>(
    mut env: JNIEnv<'local>,
    _class: JClass<'local>,
    input_path: JString<'local>,
    output_path: JString<'local>,
    target_width: jint,
    mode: jint,
    holo_pattern: jint,
    metal_tone: jint,
    highlight_effect: jint,
    preview_path: JString<'local>,
    callback: JObject<'local>,
) -> jstring {
    let result = catch_unwind(AssertUnwindSafe(|| -> Result<(), String> {
        let in_str = read_jstring(&mut env, &input_path)?;
        let out_str = read_jstring(&mut env, &output_path)?;
        let prev_str = read_jstring(&mut env, &preview_path)?;

        let options = RenderOptions {
            input_path: PathBuf::from(in_str),
            output_path: PathBuf::from(out_str),
            target_width: (target_width.max(64)) as u32,
            mode: RenderMode::from_i32(mode),
            holo_pattern: HoloPattern::from_i32(holo_pattern),
            metal_tone: MetalTone::from_i32(metal_tone),
            highlight_effect: HighlightEffect::from_i32(highlight_effect),
            preview_path: if prev_str.trim().is_empty() {
                None
            } else {
                Some(PathBuf::from(prev_str))
            },
        };

        let (tx, rx) = mpsc::channel::<(usize, usize)>();
        let worker = thread::spawn(move || {
            render_holo_gif(&options, move |done, total| {
                let _ = tx.send((done, total));
            })
        });

        let has_cb = !callback.is_null();
        while let Ok((done, total)) = rx.recv() {
            if has_cb
                && env
                    .call_method(
                        &callback,
                        "onProgress",
                        "(II)V",
                        &[JValue::Int(done as i32), JValue::Int(total as i32)],
                    )
                    .is_err()
            {
                let _ = env.exception_clear();
            }
        }

        match worker.join() {
            Ok(res) => res.map(|_| ()),
            Err(_) => Err("渲染线程发生内部异常".to_string()),
        }
    }));

    let msg = match result {
        Ok(Ok(())) => String::new(),
        Ok(Err(err)) => err,
        Err(_) => "原生渲染核心发生未捕获异常".to_string(),
    };

    make_jstring(&mut env, &msg)
}
