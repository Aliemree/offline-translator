uniffi::setup_scaffolding!();

pub mod adblock;
pub mod android_font_provider;
#[cfg(feature = "tts")]
pub mod antalia;
pub mod bergamot;
#[cfg(feature = "pdf")]
pub mod book_extract;
#[cfg(feature = "ppocr")]
pub mod book_ocr;
pub mod book_translate;
#[cfg(feature = "tts")]
pub mod ema;
#[cfg(feature = "tts")]
mod espeak_data;
#[cfg(feature = "http")]
pub mod http_server;
#[cfg_attr(not(target_os = "android"), allow(dead_code))]
mod log_policy;
#[cfg(feature = "ota")]
pub mod ota;
#[cfg(feature = "pdf")]
pub mod pdf_unlock;
#[cfg(feature = "scan")]
pub mod scan;
pub mod selection;
#[cfg(feature = "tts")]
pub mod supertonic;
pub mod transliterate;
pub mod uniffi_catalog;

// The synthetic scan set renders its pages from these PDFs, so the writer is
// also built for the `scan-eval` example.
#[cfg(any(test, feature = "scan-eval"))]
#[cfg_attr(not(test), allow(dead_code))]
mod test_pdf;

#[cfg(all(feature = "planar-tracker", target_os = "android"))]
mod live_pipeline_jni;

#[cfg(target_os = "android")]
mod bitmap_jni;

/// Idempotent logger init. Called from the first uniffi entry point
/// (`CatalogHandle::open`) because uniffi 0.29 for Kotlin loads the
/// .so via JNA, which does *not* invoke `JNI_OnLoad` — so a JNI-style
/// init never fires and `log::set_max_level` stays at its default
/// `Off`, silently dropping every `log::*!` call. Calling it on every
/// constructor invocation is safe (`init_once` is idempotent and skips
/// after the first successful registration).
#[cfg(target_os = "android")]
pub(crate) fn init_logging() {
    // The filter and ceiling come from `log_policy`: dev-profile builds keep
    // `info`; APK builds (always `--release`) log failures only and never the
    // text-bearing `info` lines of upstream crates.
    let debug = cfg!(debug_assertions);
    let filter = android_logger::FilterBuilder::new()
        .parse(log_policy::filter_spec(debug))
        .build();
    android_logger::init_once(
        android_logger::Config::default()
            .with_max_level(log_policy::max_level(debug))
            .with_filter(filter)
            .with_tag("rust-bindings"),
    );
    std::panic::set_hook(Box::new(move |info| {
        let message = info
            .payload()
            .downcast_ref::<&str>()
            .copied()
            .or_else(|| info.payload().downcast_ref::<String>().map(String::as_str))
            .unwrap_or("non-string payload");
        log::error!(
            "{}",
            log_policy::panic_record(info.location(), &message, debug)
        );
    }));
}

#[cfg(not(target_os = "android"))]
pub(crate) fn init_logging() {}
