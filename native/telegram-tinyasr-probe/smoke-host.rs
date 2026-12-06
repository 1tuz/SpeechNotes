use std::ffi::{CStr, c_char, c_void};
use std::fs;
use std::io;
use std::path::Path;

#[link(name = "tinyasr", kind = "static")]
unsafe extern "C" {
    fn tinyasr_load(
        asr: *const u8,
        asr_len: usize,
        vad: *const u8,
        vad_len: usize,
        err: *mut c_char,
        err_len: usize,
    ) -> *mut c_void;
    fn tinyasr_free(models: *mut c_void);
    fn tinyasr_session_new(
        models: *const c_void,
        langs: *const c_char,
        start_lang: *const c_char,
        clock: Option<unsafe extern "C" fn() -> f64>,
        beam: u32,
        low_cpu: i32,
    ) -> *mut c_void;
    fn tinyasr_session_push(session: *mut c_void, pcm: *const f32, n: usize) -> *const c_char;
    fn tinyasr_session_finish(session: *mut c_void) -> *const c_char;
    fn tinyasr_session_lang(session: *const c_void) -> *const c_char;
    fn tinyasr_session_free(session: *mut c_void);
}

fn read_events(events: *const c_char) {
    if !events.is_null() {
        // The returned C string is owned by the session and remains valid until
        // the next call on that session.
        let value = unsafe { CStr::from_ptr(events) };
        println!("{}", value.to_string_lossy());
    }
}

fn read_f32(path: &Path) -> io::Result<Vec<f32>> {
    let bytes = fs::read(path)?;
    if bytes.len() % 4 != 0 {
        return Err(io::Error::new(io::ErrorKind::InvalidData, "PCM file length is not divisible by 4"));
    }
    Ok(bytes
        .chunks_exact(4)
        .map(|chunk| f32::from_le_bytes([chunk[0], chunk[1], chunk[2], chunk[3]]))
        .collect())
}

fn main() -> Result<(), Box<dyn std::error::Error>> {
    let args: Vec<String> = std::env::args().collect();
    if args.len() != 4 {
        return Err("usage: smoke-host <models-dir> <pcm-f32le-16k> <start-lang>".into());
    }
    let models_dir = Path::new(&args[1]);
    let asr = fs::read(models_dir.join("en-ru-uk.tzf"))?;
    let vad = fs::read(models_dir.join("silero_vad.onnx"))?;
    let pcm = read_f32(Path::new(&args[2]))?;
    let langs = std::ffi::CString::new("en,ru,uk")?;
    let start_lang = std::ffi::CString::new(args[3].as_str())?;
    let mut error = vec![0_i8; 1024];

    let models = unsafe {
        tinyasr_load(
            asr.as_ptr(), asr.len(),
            vad.as_ptr(), vad.len(),
            error.as_mut_ptr(), error.len(),
        )
    };
    if models.is_null() {
        let message = unsafe { CStr::from_ptr(error.as_ptr()) }.to_string_lossy();
        return Err(format!("tinyasr_load failed: {message}").into());
    }

    let session = unsafe { tinyasr_session_new(models, langs.as_ptr(), start_lang.as_ptr(), None, 2, 1) };
    if session.is_null() {
        unsafe { tinyasr_free(models) };
        return Err("tinyasr_session_new failed".into());
    }

    for chunk in pcm.chunks(16_000 * 320 / 1_000) {
        read_events(unsafe { tinyasr_session_push(session, chunk.as_ptr(), chunk.len()) });
    }
    read_events(unsafe { tinyasr_session_finish(session) });
    let final_lang = unsafe { CStr::from_ptr(tinyasr_session_lang(session)) }.to_string_lossy();
    println!("FINAL_LANG={final_lang}");
    unsafe {
        tinyasr_session_free(session);
        tinyasr_free(models);
    }
    Ok(())
}
