use std::num::NonZeroU32;
use std::sync::{Arc, Mutex, RwLock, Weak};

/// Master toggle for per-frame outer timing logs emitted to logcat
/// target `planar_timing` from the JNI per-frame fast path. Pair with
/// `translator::planar_tracker::PER_FRAME_TIMING_LOG` (separate
/// crate) to silence the corresponding `guided: ...` / `brute: ...`
/// lines.
#[allow(dead_code)]
#[cfg(feature = "planar-tracker")]
pub(crate) const PER_FRAME_TIMING_LOG: bool = false;

use thiserror::Error;
use translator::{
    CatalogSnapshot, Feature, FsPackInstallChecker, TranslatorError, TranslatorErrorKind,
    TranslatorSession, language_rows_in_snapshot,
};

#[derive(Debug, Error, uniffi::Error)]
pub enum CatalogOpenError {
    #[error("failed to parse any catalog")]
    ParseFailed,
    #[error("failed to read the CPU topology: {reason}")]
    CpuTopology { reason: String },
}

#[derive(Debug, Error, uniffi::Error)]
pub enum CatalogError {
    #[error("{reason}")]
    MissingAsset { reason: String },
    #[error("{reason}")]
    Other { reason: String },
    /// User-initiated cancel. The Kotlin side should treat this as a
    /// silent stop, not as a translation failure.
    #[error("cancelled")]
    Cancelled,
}

impl From<TranslatorError> for CatalogError {
    fn from(err: TranslatorError) -> Self {
        match err.kind {
            TranslatorErrorKind::MissingAsset => Self::MissingAsset {
                reason: err.message,
            },
            _ => Self::Other {
                reason: err.message,
            },
        }
    }
}

#[derive(Debug, Clone, uniffi::Enum)]
pub enum DocumentProgressEvent {
    Preparing,
    /// PDF-only: emitted once after inventory, before any pass starts.
    /// Lets the UI render three labelled progress lines (text / images /
    /// raster pages) with their image/raster totals up-front, instead of
    /// one bar that resets when each phase ends. The text bar is driven by
    /// `TranslatingText`, the image bar by `TranslatingImages`, the raster
    /// bar by `TranslatingRasterPages`.
    /// `raster_pages` is an upper bound; the raster pass refines it once the
    /// image pass has narrowed the actual set, by reporting the smaller
    /// `total` in its ticks.
    PdfPlan {
        text_pages: u32,
        image_xobjects: u32,
        raster_pages: u32,
    },
    /// Text-translation progress as a smooth completion fraction in
    /// `[0.0, 1.0]` (source-length weighted). Used for every text path
    /// (txt/odt/epub and the PDF text pass) — the per-paragraph/page counts it
    /// replaced were interpolated estimates, not real positions, so a fraction
    /// is the honest representation.
    TranslatingText {
        fraction: f32,
    },
    /// Image-XObject OCR+translation pass: real, in-order item counts.
    TranslatingImages {
        current: u32,
        total: u32,
    },
    /// Page-raster overlay OCR+translation pass: real, in-order item counts.
    TranslatingRasterPages {
        current: u32,
        total: u32,
    },
    Writing,
}

/// Caller-chosen layout for `.txt` translation. `wrap` of `0` (or absent)
/// means "do not re-wrap"; any positive value is the output column width.
/// Ignored for non-txt documents.
#[derive(Debug, Clone, uniffi::Enum)]
pub enum TxtLayout {
    Preserve,
    Reflow { wrap: Option<u32> },
}

#[derive(Debug, Clone, uniffi::Enum)]
pub enum PdfImages {
    Skip,
    Translate { max_image_size: u32 },
}

impl From<PdfImages> for translator::document::PdfImages {
    fn from(value: PdfImages) -> Self {
        match value {
            PdfImages::Skip => Self::Skip,
            PdfImages::Translate { max_image_size } => Self::Translate { max_image_size },
        }
    }
}

impl From<TxtLayout> for translator::txt::TxtLayout {
    fn from(value: TxtLayout) -> Self {
        match value {
            TxtLayout::Preserve => Self::Preserve,
            TxtLayout::Reflow { wrap } => Self::Reflow {
                wrap: wrap.and_then(NonZeroU32::new),
            },
        }
    }
}

#[uniffi::export(with_foreign)]
pub trait DocumentProgressSink: Send + Sync {
    fn on_progress(&self, event: DocumentProgressEvent);
    fn is_cancelled(&self) -> bool;
}

#[derive(Debug, Clone, PartialEq, uniffi::Enum)]
pub enum InferenceCpuProbe {
    /// Billions of int8 multiply-adds per second over every inference thread.
    Measured {
        giga_macs_per_second: f64,
    },
    NoDotProduct,
    OtherArchitecture,
}

#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct CpuCores {
    pub performance: u32,
    pub total: u32,
}

#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct DictionaryGlossRecord {
    pub gloss_lines: Vec<String>,
}

#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct DictionarySenseRecord {
    pub pos: String,
    pub glosses: Vec<DictionaryGlossRecord>,
}

#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct DictionaryWordEntryRecord {
    pub senses: Vec<DictionarySenseRecord>,
}

#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct DictionaryWordRecord {
    pub word: String,
    pub tag: i32,
    pub entries: Vec<DictionaryWordEntryRecord>,
    pub sounds: Option<String>,
    pub hyphenations: Vec<String>,
    pub redirects: Vec<String>,
}

#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct CatalogFileRecord {
    pub name: String,
    pub size_bytes: u64,
    pub install_path: String,
    pub url: String,
}

impl From<translator::catalog::AssetFileV2> for CatalogFileRecord {
    fn from(file: translator::catalog::AssetFileV2) -> Self {
        Self {
            name: file.name,
            size_bytes: file.size_bytes,
            install_path: file.install_path,
            url: file.url,
        }
    }
}

/// One on-device ONNX→MNN migration step. Paths are relative to the catalog's
/// `base_dir` (the same one passed to `CatalogHandle.open`). When `needs_convert`
/// is false the `.mnn` already exists and only the stray `.onnx` needs dropping.
/// The actual conversion runs in the separate converter native lib; deletion +
/// snapshot refresh go through `discard_migration`.
#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct MigrationJobRecord {
    pub onnx_path: String,
    pub mnn_path: String,
    pub quant_bits: i32,
    pub onnx_bytes: u64,
    pub mnn_bytes: u64,
    pub feature: String,
    pub needs_convert: bool,
}

impl From<translator::catalog::MigrationJob> for MigrationJobRecord {
    fn from(job: translator::catalog::MigrationJob) -> Self {
        Self {
            onnx_path: job.entry.onnx,
            mnn_path: job.entry.mnn,
            quant_bits: job.entry.quant_bits,
            onnx_bytes: job.entry.onnx_bytes,
            mnn_bytes: job.entry.mnn_bytes,
            feature: job.entry.feature,
            needs_convert: matches!(job.action, translator::catalog::MigrationAction::Convert),
        }
    }
}

impl From<MigrationJobRecord> for translator::catalog::MigrationJob {
    fn from(record: MigrationJobRecord) -> Self {
        translator::catalog::MigrationJob {
            entry: translator::catalog::MigrationEntry {
                onnx: record.onnx_path,
                mnn: record.mnn_path,
                quant_bits: record.quant_bits,
                onnx_bytes: record.onnx_bytes,
                mnn_bytes: record.mnn_bytes,
                feature: record.feature,
            },
            action: if record.needs_convert {
                translator::catalog::MigrationAction::Convert
            } else {
                translator::catalog::MigrationAction::CleanupOnly
            },
        }
    }
}

#[cfg(feature = "dictionary")]
fn map_dictionary_word(word: translator::tarkka::WordWithTaggedEntries) -> DictionaryWordRecord {
    DictionaryWordRecord {
        word: word.word,
        tag: word.tag as i32,
        entries: word
            .entries
            .into_iter()
            .map(|entry| DictionaryWordEntryRecord {
                senses: entry
                    .senses
                    .into_iter()
                    .map(|sense| DictionarySenseRecord {
                        pos: sense.pos.to_string(),
                        glosses: sense
                            .glosses
                            .into_iter()
                            .map(|gloss| DictionaryGlossRecord {
                                gloss_lines: gloss.gloss_lines,
                            })
                            .collect(),
                    })
                    .collect(),
            })
            .collect(),
        sounds: word.sounds,
        hyphenations: word.hyphenations,
        redirects: word.redirects,
    }
}

/// Rasterize the translated overlay onto `prepared`. Returns the new RGBA
/// buffer (same dimensions as `prepared.width` x `prepared.height`).
///
/// `language` is a BCP-47 hint for font selection (CJK regional variants);
/// `min_font_size_px` floors the fit-loop's shrink (caller should pass the
/// equivalent of the old Kotlin `minTextSize`, typically 8.0).
#[cfg(feature = "image-render")]
#[uniffi::export]
fn render_translated_overlay(
    prepared: translator::PreparedImageOverlay,
    language: String,
    min_font_size_px: f32,
) -> Result<translator::image_render::RenderedOverlay, CatalogError> {
    use translator::image_render::{RenderOptions, render_overlay};
    let opts = RenderOptions {
        language,
        min_font_size_px,
    };
    let provider = crate::android_font_provider::AndroidFontProvider;
    render_overlay(&prepared, &provider, &opts).map_err(|e| CatalogError::Other {
        reason: e.to_string(),
    })
}

#[derive(uniffi::Record)]
pub struct RetranslateResult {
    pub plan: translator::PreparedImageOverlay,
    pub words: Vec<translator::ocr::PositionedWord>,
}

/// Owns a copy of a still image's pixels rust-side so detection, OCR, and overlay rendering
/// run as separate FFI calls without re-marshalling the (multi-MB) image between them. The
/// source pixels are read-only after construction; `render_into` composes the translated
/// overlay into a *caller-provided* buffer, leaving the source intact (re-renderable).
#[derive(uniffi::Object)]
pub struct OcrImage {
    source: Vec<u8>,
    width: u32,
    height: u32,
    // Display-orient RGB + detector downscale, built once and shared by `detect` + `ocr` so the
    // staged pass doesn't rebuild it (`None` until the first detect/ocr).
    #[cfg(feature = "ppocr")]
    still: std::sync::Mutex<Option<Arc<translator::live_frame::StillImage>>>,
    // Erased background produced by `ocr`, kept rust-side so `render_into` draws onto it
    // without the erased image crossing the FFI boundary.
    erased: std::sync::Mutex<Option<Vec<u8>>>,
}

impl OcrImage {
    #[cfg(feature = "ppocr")]
    fn ensure_still(
        &self,
        catalog: &CatalogHandle,
        max_image_size: u32,
    ) -> Result<Arc<translator::live_frame::StillImage>, CatalogError> {
        let mut guard = self.still.lock().expect("ocr image still lock");
        if let Some(still) = guard.as_ref() {
            return Ok(still.clone());
        }
        let still = Arc::new(
            catalog
                .session()
                .build_still_image(&self.source, self.width, self.height, max_image_size)
                .map_err(CatalogError::from)?,
        );
        *guard = Some(still.clone());
        Ok(still)
    }
}

#[uniffi::export]
impl OcrImage {
    /// Copy the pixels at `pixels_addr` (a locked `ARGB_8888` bitmap, `width*height*4` bytes,
    /// from [`NativeBitmap.lockPixels`]) into an owned buffer. The caller may unlock immediately.
    #[uniffi::constructor]
    fn from_pixels(pixels_addr: u64, width: u32, height: u32) -> Arc<Self> {
        let len = (width as usize) * (height as usize) * 4;
        let source = unsafe { std::slice::from_raw_parts(pixels_addr as *const u8, len) }.to_vec();
        Arc::new(OcrImage {
            source,
            width,
            height,
            #[cfg(feature = "ppocr")]
            still: std::sync::Mutex::new(None),
            erased: std::sync::Mutex::new(None),
        })
    }

    #[cfg(feature = "ppocr")]
    fn detect(
        &self,
        catalog: Arc<CatalogHandle>,
        max_image_size: u32,
    ) -> Result<Vec<translator::DetectedTextBox>, CatalogError> {
        let still = self.ensure_still(&catalog, max_image_size)?;
        catalog
            .session()
            .detect_boxes_from_still(&still, self.width, self.height)
            .map_err(CatalogError::from)
    }

    #[cfg(feature = "ppocr")]
    #[allow(clippy::too_many_arguments)]
    fn ocr(
        &self,
        catalog: Arc<CatalogHandle>,
        max_image_size: u32,
        source_selection: translator::OcrSourceSelection,
        target_code: String,
        min_confidence: u32,
        reading_order: Option<translator::ReadingOrder>,
        background_mode: translator::BackgroundMode,
        detection: Option<Vec<translator::DetectedTextBox>>,
    ) -> Result<translator::RecognizedImageOverlay, CatalogError> {
        let still = self.ensure_still(&catalog, max_image_size)?;
        let mut recognized = catalog
            .session()
            .translate_from_still(
                &still,
                &self.source,
                self.width,
                self.height,
                source_selection,
                &target_code,
                min_confidence,
                reading_order,
                background_mode,
                detection,
            )
            .map_err(CatalogError::from)?;
        // Stash the erased background (move, no clone) and hand back metadata only.
        *self.erased.lock().expect("ocr image erased lock") =
            Some(std::mem::take(&mut recognized.overlay.rgba_bytes));
        Ok(recognized)
    }
}

// `#[uniffi::export]` ignores `#[cfg]` on single methods, so the
// image-render methods sit in their own block that is compiled out whole.
#[cfg(feature = "image-render")]
#[uniffi::export]
impl OcrImage {
    fn render_into(
        &self,
        plan: translator::PreparedImageOverlay,
        language: String,
        min_font_size_px: f32,
        dst_addr: u64,
    ) -> Result<Vec<translator::ocr::PositionedWord>, CatalogError> {
        use translator::image_render::{RenderOptions, render_overlay};
        let erased = self
            .erased
            .lock()
            .expect("ocr image erased lock")
            .clone()
            .ok_or_else(|| CatalogError::Other {
                reason: "render_into called before ocr".to_string(),
            })?;
        let mut prepared = plan;
        prepared.rgba_bytes = erased;
        let opts = RenderOptions {
            language,
            min_font_size_px,
        };
        let provider = crate::android_font_provider::AndroidFontProvider;
        let rendered =
            render_overlay(&prepared, &provider, &opts).map_err(|e| CatalogError::Other {
                reason: e.to_string(),
            })?;
        let len = (self.width as usize) * (self.height as usize) * 4;
        let dst = unsafe { std::slice::from_raw_parts_mut(dst_addr as *mut u8, len) };
        dst.copy_from_slice(&rendered.rgba_bytes);
        Ok(rendered.translated_words)
    }

    /// Re-translate the cached OCR result to a new language and compose it into `dst`, reusing
    /// the cached erased background — no re-OCR, and the erased image never crosses the FFI.
    fn retranslate_into(
        &self,
        catalog: Arc<CatalogHandle>,
        plan: translator::PreparedImageOverlay,
        source_code: String,
        target_code: String,
        min_font_size_px: f32,
        dst_addr: u64,
    ) -> Result<RetranslateResult, CatalogError> {
        use translator::image_render::{RenderOptions, render_overlay};
        let erased = self
            .erased
            .lock()
            .expect("ocr image erased lock")
            .clone()
            .ok_or_else(|| CatalogError::Other {
                reason: "retranslate_into called before ocr".to_string(),
            })?;
        let mut prepared = plan;
        prepared.rgba_bytes = erased;
        let mut retranslated = catalog
            .session()
            .retranslate_prepared_overlay(prepared, &source_code, &target_code)
            .map_err(CatalogError::from)?;
        let opts = RenderOptions {
            language: target_code,
            min_font_size_px,
        };
        let provider = crate::android_font_provider::AndroidFontProvider;
        let rendered =
            render_overlay(&retranslated, &provider, &opts).map_err(|e| CatalogError::Other {
                reason: e.to_string(),
            })?;
        let len = (self.width as usize) * (self.height as usize) * 4;
        let dst = unsafe { std::slice::from_raw_parts_mut(dst_addr as *mut u8, len) };
        dst.copy_from_slice(&rendered.rgba_bytes);
        retranslated.rgba_bytes = Vec::new();
        Ok(RetranslateResult {
            plan: retranslated,
            words: rendered.translated_words,
        })
    }
}

impl From<translator::document::DocumentProgress> for DocumentProgressEvent {
    fn from(progress: translator::document::DocumentProgress) -> Self {
        use translator::document::DocumentProgress as P;
        match progress {
            P::Preparing => Self::Preparing,
            P::PdfPlan {
                text_pages,
                image_xobjects,
                raster_pages,
            } => Self::PdfPlan {
                text_pages,
                image_xobjects,
                raster_pages,
            },
            P::TranslatingText { fraction } => Self::TranslatingText { fraction },
            P::TranslatingImages { current, total } => Self::TranslatingImages { current, total },
            P::TranslatingRasterPages { current, total } => {
                Self::TranslatingRasterPages { current, total }
            }
            P::Writing => Self::Writing,
        }
    }
}

impl From<translator::document::DocumentError> for CatalogError {
    fn from(error: translator::document::DocumentError) -> Self {
        match error {
            translator::document::DocumentError::Cancelled => Self::Cancelled,
            translator::document::DocumentError::Other(reason) => Self::Other { reason },
        }
    }
}

#[derive(uniffi::Object)]
pub struct PackInstallation(translator::Installation);

#[uniffi::export]
impl PackInstallation {
    fn stage_target(
        &self,
        task: translator::DownloadTask,
    ) -> Result<translator::StageTarget, translator::InstallError> {
        self.0.stage_target(&task)
    }

    fn mark_staged(&self, task: translator::DownloadTask) -> Result<(), translator::InstallError> {
        self.0.mark_staged(&task)
    }
}

#[derive(uniffi::Object)]
pub struct CatalogHandle {
    /// The session every call runs on. Releasing translation models replaces it with a new
    /// one (see [`CatalogHandle::replace_session`]).
    session: RwLock<Arc<TranslatorSession>>,
    /// Sessions that a release replaced, for as long as a call still holds them; a cancel
    /// reaches them as well as the current session.
    replaced: Mutex<Vec<Weak<TranslatorSession>>>,
    /// Held by every call that may change the catalog snapshot and by a session replacement,
    /// so a replacement starts from the changed snapshot. Readers of `session` never wait for it.
    changes: Mutex<()>,
    /// The inference thread setting last applied, applied again to a replacement session.
    inference_threads: Mutex<Option<translator::cpu::InferenceThreads>>,
    /// Orders concurrent thread settings, so the setting stored last is the one applied last.
    thread_setting: Mutex<()>,
}

impl CatalogHandle {
    pub(crate) fn new(session: TranslatorSession) -> Arc<Self> {
        Arc::new(CatalogHandle {
            session: RwLock::new(Arc::new(session)),
            replaced: Mutex::new(Vec::new()),
            changes: Mutex::new(()),
            inference_threads: Mutex::new(None),
            thread_setting: Mutex::new(()),
        })
    }

    /// The current session. A call keeps the session it started on to its end, even when a
    /// release replaces it meanwhile.
    pub(crate) fn session(&self) -> Arc<TranslatorSession> {
        self.session.read().expect("session lock poisoned").clone()
    }

    /// Runs `change`, which may change the catalog snapshot, on the current session while no
    /// replacement can start, so the replacement starts from the changed snapshot.
    fn changing<T>(&self, change: impl FnOnce(&TranslatorSession) -> T) -> T {
        let _changes = self.changes.lock().expect("changes lock poisoned");
        change(&self.session())
    }

    /// Releases every loaded translation model by replacing the current session with a new one
    /// on the same snapshot and inference thread setting. `on_new` runs on the new session
    /// before any other call can reach it.
    ///
    /// The translation engine's worker threads keep packed copies of model weights keyed by the
    /// weights' address and never drop them while they run. A model loaded on those threads at
    /// the address of an unloaded one would multiply with the unloaded model's weights and
    /// translate into nonsense. So no model is ever unloaded from a session a call may hold: the
    /// replaced session stays as it is, calls that hold it finish on its loaded models, and its
    /// models, worker threads and packed copies are freed together when the last holder drops it.
    fn replace_session<T>(&self, on_new: impl FnOnce(&TranslatorSession) -> T) -> T {
        let changes = self.changes.lock().expect("changes lock poisoned");
        let current = self.session();
        let fresh = TranslatorSession::from_snapshot(
            (*current.snapshot()).clone(),
            current.cpu_topology().clone(),
        );
        let threads = *self
            .inference_threads
            .lock()
            .expect("inference threads lock poisoned");
        if let Some(threads) = threads {
            fresh.set_inference_threads(threads);
        }
        let result = on_new(&fresh);
        {
            // Listed before it stops being current, so a cancel always reaches it.
            let mut replaced = self
                .replaced
                .lock()
                .expect("replaced sessions lock poisoned");
            replaced.retain(|session| session.strong_count() > 0);
            replaced.push(Arc::downgrade(&current));
        }
        *self.session.write().expect("session lock poisoned") = Arc::new(fresh);
        drop(changes);
        // Frees the replaced session here, outside every lock, unless a call still holds it.
        drop(current);
        result
    }

    /// Every session a call may be running on: the current one and the replaced ones still held.
    fn live_sessions(&self) -> Vec<Arc<TranslatorSession>> {
        let current = self.session();
        let replaced = self
            .replaced
            .lock()
            .expect("replaced sessions lock poisoned");
        std::iter::once(current)
            .chain(replaced.iter().filter_map(Weak::upgrade))
            .collect()
    }

    pub(crate) fn snapshot(&self) -> Arc<CatalogSnapshot> {
        self.session().snapshot()
    }

    /// Prepares `text` and the eSpeak-ng data of the voice that `language_code` and
    /// `pack_id` select before eSpeak-ng phonemizes it: when that voice phonemizes with
    /// eSpeak-ng, its `espeak-ng-data` directory gets the English dictionary that
    /// eSpeak-ng's fallback lookups read, and letters whose dictionary is missing are
    /// removed (see [`crate::espeak_data`]). Fails rather than letting eSpeak-ng run
    /// without the English dictionary.
    #[cfg(feature = "tts")]
    fn prepare_espeak<'a>(
        &self,
        language_code: &str,
        pack_id: Option<&str>,
        text: &'a str,
    ) -> Result<std::borrow::Cow<'a, str>, CatalogError> {
        let snapshot = self.snapshot();
        let uses_espeak = translator::catalog::resolve_tts_voice_files_for_pack(
            &snapshot,
            &translator::LanguageCode::from(language_code),
            pack_id,
        )
        .is_some_and(|files| files.engine.phonemizes_with_espeak());
        let espeak_data_dir = std::path::Path::new(&snapshot.base_dir)
            .join("bin")
            .join("espeak-ng-data");
        if !uses_espeak || !espeak_data_dir.is_dir() {
            return Ok(std::borrow::Cow::Borrowed(text));
        }
        crate::espeak_data::ensure_english_dictionary(&espeak_data_dir).map_err(|err| {
            CatalogError::Other {
                reason: format!(
                    "eSpeak English dictionary could not be written to {}: {err}",
                    espeak_data_dir.display()
                ),
            }
        })?;
        Ok(crate::espeak_data::without_unreadable_letters(
            text,
            &espeak_data_dir,
        ))
    }
}

#[uniffi::export]
impl CatalogHandle {
    #[uniffi::constructor]
    fn open(
        bundled_json: String,
        disk_json: Option<String>,
        base_dir: String,
    ) -> Result<Arc<Self>, CatalogOpenError> {
        crate::init_logging();
        let checker = FsPackInstallChecker::new(&base_dir);
        let cpu =
            translator::cpu::read_cpu_topology().map_err(|err| CatalogOpenError::CpuTopology {
                reason: err.to_string(),
            })?;
        log::info!("cpu topology: {cpu}");
        let session =
            TranslatorSession::open(&bundled_json, disk_json.as_deref(), base_dir, &checker, cpu)
                .map_err(|_| CatalogOpenError::ParseFailed)?;
        Ok(CatalogHandle::new(session))
    }

    fn replace_catalog(
        &self,
        bundled_json: String,
        disk_json: Option<String>,
        base_dir: String,
    ) -> Result<(), CatalogOpenError> {
        self.changing(|session| {
            session
                .replace_catalog(&bundled_json, disk_json.as_deref(), base_dir)
                .map_err(|_| CatalogOpenError::ParseFailed)
        })
    }

    fn refresh(&self) {
        self.changing(|session| session.refresh_snapshot());
    }

    fn apply_delete_plan(&self, plan: translator::DeletePlan) {
        self.changing(|session| session.apply_delete_plan(&plan));
    }

    fn begin_install(
        &self,
        plan: translator::DownloadPlan,
    ) -> Result<Arc<PackInstallation>, translator::InstallError> {
        Ok(Arc::new(PackInstallation(
            self.session().begin_install(plan)?,
        )))
    }

    fn commit_install(
        &self,
        installation: Arc<PackInstallation>,
    ) -> Result<(), translator::InstallError> {
        self.changing(|session| session.commit_install(&installation.0))
    }

    fn discard_abandoned_installs(&self) -> Result<(), translator::InstallError> {
        self.changing(|session| session.discard_abandoned_installs())
    }

    fn base_dir(&self) -> String {
        self.snapshot().base_dir.clone()
    }

    fn format_version(&self) -> i32 {
        self.snapshot().catalog.format_version
    }

    fn generated_at(&self) -> i64 {
        self.snapshot().catalog.generated_at
    }

    fn dictionary_version(&self) -> i32 {
        self.snapshot().catalog.dictionary_version
    }

    fn language_rows(&self) -> Vec<translator::LanguageAvailabilityRow> {
        language_rows_in_snapshot(&self.snapshot())
    }

    fn dictionary_info(&self, dictionary_code: String) -> Option<translator::DictionaryInfo> {
        self.snapshot()
            .catalog
            .dictionary_info(&translator::DictionaryCode::from(dictionary_code))
    }

    fn support_files_by_kind(&self, support_kind: String) -> Vec<CatalogFileRecord> {
        self.snapshot()
            .catalog
            .support_files_by_kind(&support_kind)
            .into_iter()
            .map(Into::into)
            .collect()
    }

    /// ONNX→MNN conversions needed to migrate this install to the MNN-only
    /// runtime (only entries whose `.onnx` is present on disk). The caller runs
    /// the `needs_convert` jobs through the converter native lib, then passes the
    /// finished jobs (plus any cleanup-only / discarded ones) to
    /// `discard_migration` to drop the `.onnx` and refresh.
    fn plan_migration(&self) -> Vec<MigrationJobRecord> {
        self.session()
            .plan_migration()
            .into_iter()
            .map(Into::into)
            .collect()
    }

    /// Delete the source `.onnx` of each job and refresh the catalog snapshot.
    /// Use after a successful conversion, for cleanup-only jobs, or when the user
    /// opts to drop models instead of migrating them.
    fn discard_migration(&self, jobs: Vec<MigrationJobRecord>) {
        let jobs: Vec<translator::catalog::MigrationJob> =
            jobs.into_iter().map(Into::into).collect();
        self.changing(|session| session.discard_migration(&jobs));
    }

    fn lookup_dictionary(
        &self,
        language_code: String,
        word: String,
    ) -> Result<Option<DictionaryWordRecord>, CatalogError> {
        #[cfg(not(feature = "dictionary"))]
        {
            let _ = (language_code, word);
            return Ok(None);
        }

        #[cfg(feature = "dictionary")]
        {
            self.session()
                .lookup_dictionary(&language_code, &word)
                .map(|opt| opt.map(map_dictionary_word))
                .map_err(CatalogError::from)
        }
    }

    fn has_tts_voices(&self, language_code: String) -> bool {
        self.snapshot()
            .catalog
            .has_tts_voices(&translator::LanguageCode::from(language_code))
    }

    fn installed_ocr_engines(&self, language_code: String) -> Vec<String> {
        translator::installed_ocr_engines_for_language(
            &self.snapshot(),
            &translator::LanguageCode::from(language_code),
        )
    }

    fn available_ocr_engines(&self, language_code: String) -> Vec<String> {
        translator::available_ocr_engines_for_language(
            &self.snapshot(),
            &translator::LanguageCode::from(language_code),
        )
    }

    fn plan_ocr_engine_download(
        &self,
        language_code: String,
        engine: String,
    ) -> Option<translator::DownloadPlan> {
        translator::plan_ocr_engine_download(
            &self.snapshot(),
            &translator::LanguageCode::from(language_code),
            &engine,
        )
    }

    fn plan_ocr_engine_downloads(
        &self,
        language_codes: Vec<String>,
        engine: String,
    ) -> translator::DownloadPlan {
        let language_codes = language_codes
            .into_iter()
            .map(translator::LanguageCode::from)
            .collect::<Vec<_>>();
        translator::plan_ocr_engine_downloads(&self.snapshot(), &language_codes, &engine)
    }

    fn plan_ocr_engine_upgrades(
        &self,
        language_codes: Vec<String>,
        engine: String,
    ) -> translator::DownloadPlan {
        let language_codes = language_codes
            .into_iter()
            .map(translator::LanguageCode::from)
            .collect::<Vec<_>>();
        translator::plan_ocr_engine_upgrades(&self.snapshot(), &language_codes, &engine)
    }

    fn plan_translation_upgrades(&self, language_codes: Vec<String>) -> translator::DownloadPlan {
        let language_codes = language_codes
            .into_iter()
            .map(translator::LanguageCode::from)
            .collect::<Vec<_>>();
        translator::plan_translation_upgrades(&self.snapshot(), &language_codes)
    }

    fn translation_upgrade_language_codes(&self) -> Vec<String> {
        translator::translation_upgrade_language_codes(&self.snapshot())
            .into_iter()
            .map(|language_code| language_code.code)
            .collect()
    }

    fn plan_tts_upgrades(&self, language_codes: Vec<String>) -> translator::DownloadPlan {
        let language_codes = language_codes
            .into_iter()
            .map(translator::LanguageCode::from)
            .collect::<Vec<_>>();
        translator::plan_tts_upgrades(&self.snapshot(), &language_codes)
    }

    fn tts_upgrade_language_codes(&self) -> Vec<String> {
        translator::tts_upgrade_language_codes(&self.snapshot())
            .into_iter()
            .map(|language_code| language_code.code)
            .collect()
    }

    fn plan_repair(&self) -> translator::DownloadPlan {
        translator::plan_repair(&self.snapshot())
    }

    fn ocr_engine_ready(&self) -> bool {
        translator::ocr_engine_ready(&self.snapshot())
    }

    fn tts_sample_text(&self, language_code: String) -> Option<String> {
        self.snapshot()
            .catalog
            .tts_sample_text(&translator::LanguageCode::from(language_code))
    }

    fn tts_voice_picker_regions(
        &self,
        language_code: String,
    ) -> Vec<translator::TtsVoicePickerRegion> {
        translator::tts_voice_picker_regions(
            &self.snapshot(),
            &translator::LanguageCode::from(language_code),
        )
    }

    fn installed_tts_voice_picker_regions(
        &self,
        language_code: String,
    ) -> Vec<translator::TtsVoicePickerRegion> {
        translator::installed_tts_voice_picker_regions(
            &self.snapshot(),
            &translator::LanguageCode::from(language_code),
        )
    }

    fn can_swap_languages(&self, from_code: String, to_code: String) -> bool {
        self.snapshot().catalog.can_swap_languages(
            &translator::LanguageCode::from(from_code),
            &translator::LanguageCode::from(to_code),
        )
    }

    fn can_translate(&self, from_code: String, to_code: String) -> bool {
        self.snapshot().can_translate(
            &translator::LanguageCode::from(from_code),
            &translator::LanguageCode::from(to_code),
        )
    }

    fn warm_translation_models(&self, from_code: String, to_code: String) -> bool {
        self.session().warm(&from_code, &to_code).is_ok()
    }

    fn translate_text(
        &self,
        from_code: String,
        to_code: String,
        text: String,
    ) -> Result<String, CatalogError> {
        self.session()
            .translate_text(&from_code, &to_code, &text)
            .map_err(CatalogError::from)
    }

    fn translate_html_fragments(
        &self,
        from_code: String,
        to_code: String,
        fragments: Vec<String>,
    ) -> Result<Vec<String>, CatalogError> {
        self.session()
            .translate_html_fragments(&from_code, &to_code, &fragments)
            .map_err(CatalogError::from)
    }

    fn translate_text_with_alternatives(
        &self,
        from_code: String,
        to_code: String,
        text: String,
    ) -> Result<translator::TranslationWithAlternatives, CatalogError> {
        self.session()
            .translate_text_with_alternatives(&from_code, &to_code, &text)
            .map_err(CatalogError::from)
    }

    fn steer(
        &self,
        from_code: String,
        to_code: String,
        source: String,
        forced_prefix: String,
    ) -> Result<translator::TranslationWithAlternatives, CatalogError> {
        self.session()
            .steer(&from_code, &to_code, &source, &forced_prefix)
            .map_err(CatalogError::from)
    }

    fn translate_mixed_texts(
        &self,
        inputs: Vec<String>,
        forced_source_code: Option<String>,
        target_code: String,
        available_language_codes: Vec<String>,
    ) -> translator::MixedTextTranslationResult {
        let available = available_language_codes
            .into_iter()
            .map(translator::LanguageCode::from)
            .collect::<Vec<_>>();
        self.session()
            .translate_mixed_texts(
                &inputs,
                forced_source_code.as_deref(),
                &target_code,
                &available,
            )
            .unwrap_or_else(|_| translator::MixedTextTranslationResult::default())
    }

    // The parameter list is the exported UniFFI signature the Kotlin bindings call.
    #[allow(clippy::too_many_arguments)]
    fn translate_image_plan(
        &self,
        rgba_bytes: Vec<u8>,
        width: u32,
        height: u32,
        max_image_size: u32,
        source_selection: translator::OcrSourceSelection,
        target_code: String,
        min_confidence: u32,
        reading_order: Option<translator::ReadingOrder>,
        background_mode: translator::BackgroundMode,
        detection: Option<Vec<translator::DetectedTextBox>>,
    ) -> Result<translator::RecognizedImageOverlay, CatalogError> {
        #[cfg(feature = "ppocr")]
        {
            self.session()
                .translate_image_rgba(
                    &rgba_bytes,
                    width,
                    height,
                    max_image_size,
                    source_selection,
                    &target_code,
                    min_confidence,
                    reading_order,
                    background_mode,
                    detection,
                )
                .map_err(CatalogError::from)
        }
        #[cfg(not(feature = "ppocr"))]
        {
            let _ = (
                rgba_bytes,
                width,
                height,
                max_image_size,
                source_selection,
                target_code,
                min_confidence,
                reading_order,
                background_mode,
                detection,
            );
            Err(CatalogError::Other {
                reason: "OCR feature disabled".to_string(),
            })
        }
    }

    fn detect_image_boxes(
        &self,
        rgba_bytes: Vec<u8>,
        width: u32,
        height: u32,
        max_image_size: u32,
    ) -> Result<Vec<translator::DetectedTextBox>, CatalogError> {
        #[cfg(feature = "ppocr")]
        {
            self.session()
                .detect_image_boxes(&rgba_bytes, width, height, max_image_size)
                .map_err(CatalogError::from)
        }
        #[cfg(not(feature = "ppocr"))]
        {
            let _ = (rgba_bytes, width, height, max_image_size);
            Err(CatalogError::Other {
                reason: "OCR feature disabled".to_string(),
            })
        }
    }

    fn retranslate_image_plan(
        &self,
        prepared: translator::PreparedImageOverlay,
        source_code: String,
        target_code: String,
    ) -> Result<translator::PreparedImageOverlay, CatalogError> {
        self.session()
            .retranslate_prepared_overlay(prepared, &source_code, &target_code)
            .map_err(CatalogError::from)
    }

    /// Request cancellation of an in-flight `translate_document_path*` call.
    /// Safe to call from another thread (e.g. a UI "cancel" tap) while a
    /// document translation is running — slimt's worker pool observes it and
    /// stops within ~one batch, and the call returns `CatalogError::Cancelled`.
    /// A no-op if nothing is translating; the next document translation clears
    /// the flag at its start. A document keeps the session it started on, so the
    /// cancel goes to every session still in use.
    fn cancel_ongoing_work(&self) {
        for session in self.live_sessions() {
            session.cancel_ongoing_work();
        }
    }

    // The parameter list is the exported UniFFI signature the Kotlin bindings call.
    #[allow(clippy::too_many_arguments)]
    fn translate_document_path_with_progress(
        &self,
        input_path: String,
        output_path: String,
        forced_source_code: Option<String>,
        target_code: String,
        pdf_images: PdfImages,
        txt_layout: TxtLayout,
        progress: Arc<dyn DocumentProgressSink>,
    ) -> Result<String, CatalogError> {
        let options = translator::document::DocumentOptions {
            forced_source_code: forced_source_code.as_deref(),
            target_code: &target_code,
            pdf_images: pdf_images.into(),
            txt_layout: txt_layout.into(),
            fonts: &crate::android_font_provider::AndroidFontProvider,
        };
        translator::document::translate_document_path(
            &self.session(),
            &input_path,
            &output_path,
            &options,
            &|event| progress.on_progress(event.into()),
            &|| progress.is_cancelled(),
        )?;
        Ok(output_path)
    }

    fn plan_download(
        &self,
        language_code: String,
        feature: Feature,
        selected_tts_pack_id: Option<String>,
    ) -> Option<translator::DownloadPlan> {
        self.session()
            .plan_download(&language_code, feature, selected_tts_pack_id.as_deref())
    }

    fn download_task_installed(&self, task: translator::DownloadTask) -> bool {
        self.session().download_task_installed(&task)
    }

    fn plan_support_download_by_kind(
        &self,
        support_kind: String,
    ) -> Option<translator::DownloadPlan> {
        self.session().plan_support_download_by_kind(&support_kind)
    }

    /// For [`Feature::Core`] every translation model is released: the session is replaced
    /// (see [`CatalogHandle::replace_session`]) and the plan is made on the new one, so every
    /// model loads again on a new translation engine.
    fn prepare_delete(&self, language_code: String, feature: Feature) -> translator::DeletePlan {
        if feature == Feature::Core {
            self.replace_session(|session| session.prepare_delete(&language_code, feature))
        } else {
            self.session().prepare_delete(&language_code, feature)
        }
    }

    /// Releases every loaded translation model, OCR engine, dictionary and voice with one
    /// session replacement (see [`CatalogHandle::replace_session`]); the next call loads what it
    /// needs again.
    fn release_all_translation_models(&self) {
        self.replace_session(|_| ());
    }

    fn prepare_delete_support_by_kind(&self, support_kind: String) -> translator::DeletePlan {
        self.session().prepare_delete_support_by_kind(&support_kind)
    }

    fn prepare_delete_superseded_tts(
        &self,
        language_code: String,
        selected_pack_id: String,
    ) -> translator::DeletePlan {
        self.session()
            .prepare_delete_superseded_tts(&language_code, &selected_pack_id)
    }

    fn prepare_delete_tts_pack(&self, pack_id: String) -> translator::DeletePlan {
        self.session().prepare_delete_tts_pack(&pack_id)
    }

    fn size_bytes(&self, language_code: String, feature: Feature) -> u64 {
        self.session().size_bytes(&language_code, feature)
    }

    fn support_size_bytes_by_kind(&self, support_kind: String) -> u64 {
        self.session().support_size_bytes_by_kind(&support_kind)
    }

    fn cpu_cores(&self) -> CpuCores {
        let session = self.session();
        let cpu = session.cpu_topology();
        CpuCores {
            performance: u32::try_from(cpu.performance_cores().get())
                .expect("core count fits in u32"),
            total: u32::try_from(cpu.total_cores().get()).expect("core count fits in u32"),
        }
    }

    fn probe_inference_cpu(&self) -> Result<InferenceCpuProbe, CatalogError> {
        use translator::cpu_probe::DotProbe;
        let probe = self
            .session()
            .probe_inference_cpu()
            .map_err(|err| CatalogError::Other {
                reason: format!("CPU probe failed: {err}"),
            })?;
        Ok(match probe {
            DotProbe::Measured(throughput) => InferenceCpuProbe::Measured {
                giga_macs_per_second: throughput.0,
            },
            DotProbe::NoDotProduct => InferenceCpuProbe::NoDotProduct,
            DotProbe::OtherArchitecture => InferenceCpuProbe::OtherArchitecture,
        })
    }

    /// `None` follows the CPU topology; `Some(n)` runs every model that splits
    /// its layers across threads on `n` of them.
    fn set_inference_threads(&self, threads: Option<u32>) -> Result<(), CatalogError> {
        let threads = match threads {
            None => translator::cpu::InferenceThreads::Auto,
            Some(count) => {
                let count = usize::try_from(count).expect("u32 fits in usize");
                let count =
                    std::num::NonZeroUsize::new(count).ok_or_else(|| CatalogError::Other {
                        reason: "inference needs at least one thread".to_owned(),
                    })?;
                translator::cpu::InferenceThreads::Fixed(count)
            }
        };
        let _order = self
            .thread_setting
            .lock()
            .expect("thread setting lock poisoned");
        // A replacement reads the setting while it holds `changes`, so it either sees the new
        // setting or is already current when the session is taken below.
        let session = {
            let _changes = self.changes.lock().expect("changes lock poisoned");
            *self
                .inference_threads
                .lock()
                .expect("inference threads lock poisoned") = Some(threads);
            self.session()
        };
        // Waits for the engines' running calls without holding any lock of the handle.
        session.set_inference_threads(threads);
        Ok(())
    }

    fn default_tts_pack_id(&self, language_code: String) -> Option<String> {
        self.snapshot()
            .catalog
            .default_tts_pack_id_for_language(&translator::LanguageCode::from(language_code))
    }

    fn available_tts_voices(&self, language_code: String) -> Vec<translator::TtsVoiceOption> {
        #[cfg(feature = "tts")]
        {
            self.session()
                .available_tts_voices(&language_code)
                .inspect_err(|err| {
                    log::error!("listing TTS voices for `{language_code}` failed: {err}")
                })
                .unwrap_or_default()
        }

        #[cfg(not(feature = "tts"))]
        {
            let _ = language_code;
            Vec::new()
        }
    }

    fn plan_speech_chunks(
        &self,
        language_code: String,
        text: String,
        pack_id: Option<String>,
        urls_and_hashtags: translator::UrlsAndHashtags,
    ) -> Result<Vec<translator::SpeechChunk>, CatalogError> {
        #[cfg(feature = "tts")]
        {
            let text = self.prepare_espeak(&language_code, pack_id.as_deref(), &text)?;
            self.session()
                .plan_speech_chunks(&language_code, &text, pack_id.as_deref(), urls_and_hashtags)
                .map_err(CatalogError::from)
        }

        #[cfg(not(feature = "tts"))]
        {
            let _ = (language_code, text, pack_id, urls_and_hashtags);
            Err(CatalogError::Other {
                reason: "tts feature disabled".to_string(),
            })
        }
    }

    fn synthesize_speech_pcm(
        &self,
        language_code: String,
        text: String,
        speech_speed: f32,
        voice_name: Option<String>,
        is_phonemes: bool,
        pack_id: Option<String>,
    ) -> Result<translator::PcmAudio, CatalogError> {
        #[cfg(feature = "tts")]
        {
            let text = self.prepare_espeak(&language_code, pack_id.as_deref(), &text)?;
            self.session()
                .synthesize_pcm(
                    &language_code,
                    &text,
                    speech_speed,
                    voice_name.as_deref(),
                    is_phonemes,
                    pack_id.as_deref(),
                )
                .map_err(CatalogError::from)
        }

        #[cfg(not(feature = "tts"))]
        {
            let _ = (
                language_code,
                text,
                speech_speed,
                voice_name,
                is_phonemes,
                pack_id,
            );
            Err(CatalogError::Other {
                reason: "tts feature disabled".to_string(),
            })
        }
    }

    fn installed_tts_voices(&self, language_code: String) -> Vec<translator::InstalledTtsPack> {
        #[cfg(feature = "tts")]
        {
            self.session().installed_tts_voices(&language_code)
        }

        #[cfg(not(feature = "tts"))]
        {
            let _ = language_code;
            Vec::new()
        }
    }

    fn detect_document_quad(
        &self,
        rgba_bytes: Vec<u8>,
        width: u32,
        height: u32,
    ) -> Result<Option<translator::doc_align::DocumentDetection>, CatalogError> {
        #[cfg(feature = "doc-align")]
        {
            self.session()
                .detect_document_quad(&rgba_bytes, width, height)
                .map_err(CatalogError::from)
        }
        #[cfg(not(feature = "doc-align"))]
        {
            let _ = (rgba_bytes, width, height);
            Err(CatalogError::Other {
                reason: "doc-align feature disabled".to_string(),
            })
        }
    }

    // The parameter list is the exported UniFFI signature the Kotlin bindings call.
    #[allow(clippy::too_many_arguments)]
    fn warp_document_rgba(
        &self,
        rgba_bytes: Vec<u8>,
        width: u32,
        height: u32,
        quad: translator::doc_align::DocumentQuad,
        out_width: Option<u32>,
        out_height: Option<u32>,
        postprocess: bool,
    ) -> Result<translator::doc_align::WarpedImageRgba, CatalogError> {
        #[cfg(feature = "doc-align")]
        {
            self.session()
                .warp_document_rgba(
                    &rgba_bytes,
                    width,
                    height,
                    &quad,
                    out_width,
                    out_height,
                    postprocess,
                )
                .map_err(CatalogError::from)
        }
        #[cfg(not(feature = "doc-align"))]
        {
            let _ = (
                rgba_bytes,
                width,
                height,
                quad,
                out_width,
                out_height,
                postprocess,
            );
            Err(CatalogError::Other {
                reason: "doc-align feature disabled".to_string(),
            })
        }
    }
}

// =========================================================================
// Planar-surface OCR pipeline (uniffi wrapper).
//
// All the orchestration logic — tracker step, smoothed-H, composite,
// async acquire/refresh dispatch — lives in
// `translator::live_tracker_pipeline::LiveTrackerPipeline`. This
// uniffi `LivePlanarTracker` is a thin shim that holds an `Arc` to it
// + forwards a handful of uniffi-facing methods (set config, reset,
// telemetry getter). The hot per-frame entry is the JNI extern fn
// `Java_..._LivePipelineJni_processFrameGl`, which dereferences the
// raw address from `raw_address_for_jni`, GPU-renders canonical luma
// from the camera's external-OES texture into a fresh `LiveFrame`,
// runs `LiveTrackerPipeline::process_frame` with an
// `ExternalPresentTarget`, and on acquire reads back full-res RGBA
// from the same texture.
// =========================================================================

#[cfg(feature = "planar-tracker")]
#[derive(uniffi::Enum, Clone, Copy, Debug, PartialEq, Eq)]
pub enum PlanarTrackerState {
    Idle,
    Acquiring,
    Locked,
    Lost,
}

#[cfg(feature = "planar-tracker")]
impl From<translator::live_tracker_pipeline::PlanarTrackerState> for PlanarTrackerState {
    fn from(s: translator::live_tracker_pipeline::PlanarTrackerState) -> Self {
        use translator::live_tracker_pipeline::PlanarTrackerState as S;
        match s {
            S::Idle => Self::Idle,
            S::Acquiring => Self::Acquiring,
            S::Locked => Self::Locked,
            S::Lost => Self::Lost,
        }
    }
}

#[cfg(feature = "planar-tracker")]
#[derive(uniffi::Enum, Clone, Copy, Debug, PartialEq, Eq)]
pub enum PipelineTargetMode {
    /// Normal operation: tracker step + composite + async acquire/refresh.
    Active,
    /// Suppress: every frame bumps generation + clears engine + smoothed H.
    /// Used during camera AF scans so any in-flight acquire bails at its
    /// next gen-check and the stable-window restarts on every frame.
    Suppressed,
}

#[cfg(feature = "planar-tracker")]
impl From<PipelineTargetMode> for translator::live_tracker_pipeline::TargetMode {
    fn from(m: PipelineTargetMode) -> Self {
        match m {
            PipelineTargetMode::Active => Self::Active,
            PipelineTargetMode::Suppressed => Self::Suppressed,
        }
    }
}

/// Surfaced to Kotlin for the on-screen debug tracker pill. Drained
/// from the pipeline (take-and-clear) on each poll, so a subsequent
/// poll without a new acquire returns `None`.
#[cfg(feature = "planar-tracker")]
#[derive(uniffi::Record, Clone, Debug)]
pub struct AcquireTelemetryRecord {
    pub anchor_id: u64,
    pub detected_count: u32,
    pub rec_ok_count: u32,
    pub rec_empty_count: u32,
    pub cache_hits: u32,
    pub rec_called_count: u32,
    pub total_ms: f64,
    pub canceled: bool,
    pub error: Option<String>,
    pub is_refresh: bool,
}

#[cfg(feature = "planar-tracker")]
impl From<translator::live_tracker_pipeline::AcquireTelemetry> for AcquireTelemetryRecord {
    fn from(t: translator::live_tracker_pipeline::AcquireTelemetry) -> Self {
        AcquireTelemetryRecord {
            anchor_id: t.anchor_id,
            detected_count: t.detected_count,
            rec_ok_count: t.rec_ok_count,
            rec_empty_count: t.rec_empty_count,
            cache_hits: t.cache_hits,
            rec_called_count: t.rec_called_count,
            total_ms: t.total_ms,
            canceled: t.canceled,
            error: t.error,
            is_refresh: t.is_refresh,
        }
    }
}

#[cfg(feature = "planar-tracker")]
#[derive(uniffi::Object)]
pub struct LivePlanarTracker {
    pub(crate) pipeline: Arc<translator::live_tracker_pipeline::LiveTrackerPipeline>,
}

#[cfg(feature = "planar-tracker")]
#[uniffi::export]
impl LivePlanarTracker {
    #[uniffi::constructor]
    fn new(catalog: Arc<CatalogHandle>) -> Arc<Self> {
        let provider: Arc<dyn translator::font_provider::FontProvider + Send + Sync> =
            Arc::new(crate::android_font_provider::AndroidFontProvider);
        Arc::new(Self {
            pipeline: translator::live_tracker_pipeline::LiveTrackerPipeline::new(
                Arc::new(CurrentSessionHost(catalog)),
                provider,
            ),
        })
    }

    /// Address of the underlying pipeline on the Rust heap. Used by
    /// the JNI per-frame fast path to cast back to
    /// `&LiveTrackerPipeline` without a uniffi marshalling hop.
    fn raw_address_for_jni(&self) -> u64 {
        Arc::as_ptr(&self.pipeline) as u64
    }

    fn set_languages(&self, from_code: String, to_code: String, is_auto_source: bool) {
        self.pipeline
            .set_languages(&from_code, &to_code, is_auto_source);
    }

    fn set_target_mode(&self, mode: PipelineTargetMode) {
        self.pipeline.set_target_mode(mode.into());
    }

    /// Bump generation, clear engine + smoothed H + session state.
    /// Tap-to-focus / language change / session teardown call this.
    fn reset(&self) {
        self.pipeline.reset();
    }

    /// Drop all resident overlay items without resetting the tracker
    /// engine. The compositor will draw camera-only frames after this
    /// until a fresh acquire completes.
    fn clear_overlay(&self) {
        self.pipeline.clear_overlay();
    }

    /// Pull (and clear) the most recent async-job telemetry. Returns
    /// `None` when no new acquire/refresh has finished since the last
    /// poll. Used by Kotlin to update the debug status pill.
    fn last_acquire_telemetry(&self) -> Option<AcquireTelemetryRecord> {
        self.pipeline.last_acquire_telemetry().map(Into::into)
    }
}

/// No-tracker screen-translate pipeline (flat fronto-parallel capture →
/// identity placement). Thin uniffi shim over
/// `translator::live_screen::LiveScreenPipeline`, mirroring
/// [`LivePlanarTracker`]: the per-frame fast path grabs the raw address from
/// `raw_address_for_jni` and calls `processScreenFrameGl`.
#[cfg(feature = "planar-tracker")]
#[derive(uniffi::Object)]
pub struct LiveScreenTracker {
    pub(crate) pipeline: Arc<translator::live_screen::LiveScreenPipeline>,
}

#[cfg(feature = "planar-tracker")]
#[uniffi::export]
impl LiveScreenTracker {
    #[uniffi::constructor]
    fn new(catalog: Arc<CatalogHandle>) -> Arc<Self> {
        let provider: Arc<dyn translator::font_provider::FontProvider + Send + Sync> =
            Arc::new(crate::android_font_provider::AndroidFontProvider);
        Arc::new(Self {
            pipeline: translator::live_screen::LiveScreenPipeline::new(
                Arc::new(CurrentSessionHost(catalog)),
                provider,
            ),
        })
    }

    fn raw_address_for_jni(&self) -> u64 {
        Arc::as_ptr(&self.pipeline) as u64
    }

    fn set_languages(&self, from_code: String, to_code: String, is_auto_source: bool) {
        self.pipeline
            .set_languages(&from_code, &to_code, is_auto_source);
    }

    fn reset(&self) {
        self.pipeline.reset();
    }

    fn clear_overlay(&self) {
        self.pipeline.clear_overlay();
    }

    /// Restrict OCR + the motion monitor to a normalized `[0,1]` region, or pass
    /// `None` to translate the whole screen.
    fn set_region(&self, region: Option<ScreenRegion>) {
        self.pipeline.set_region(region.map(Into::into));
    }
}

/// A capture region in normalized `[0,1]` coordinates (origin top-left).
#[cfg(feature = "planar-tracker")]
#[derive(uniffi::Record, Clone, Copy, Debug)]
pub struct ScreenRegion {
    pub left: f32,
    pub top: f32,
    pub right: f32,
    pub bottom: f32,
}

#[cfg(feature = "planar-tracker")]
impl From<ScreenRegion> for translator::live_screen::NormRect {
    fn from(r: ScreenRegion) -> Self {
        translator::live_screen::NormRect {
            left: r.left,
            top: r.top,
            right: r.right,
            bottom: r.bottom,
        }
    }
}

/// The OCR and translation host of the live camera and screen pipelines. Each call runs on the
/// session current at that moment, so a pipeline that lives as long as its screen never keeps a
/// released session (see [`CatalogHandle::replace_session`]).
#[cfg(feature = "planar-tracker")]
struct CurrentSessionHost(Arc<CatalogHandle>);

#[cfg(feature = "planar-tracker")]
impl translator::live_session::LiveRecognizer for CurrentSessionHost {
    fn recognize(
        &self,
        oriented: &translator::live_frame::OrientedImage,
        boxes: &[translator::ocr::DetectedTextBox],
        source_selection: &translator::ocr::OcrSourceSelection,
        canonical_quadrant: Option<translator::coords::Quadrant>,
    ) -> Result<Vec<translator::ocr::RecognizedTextLine>, String> {
        translator::live_session::LiveRecognizer::recognize(
            &*self.0.session(),
            oriented,
            boxes,
            source_selection,
            canonical_quadrant,
        )
    }
}

#[cfg(feature = "planar-tracker")]
impl translator::live_session::LiveTranslator for CurrentSessionHost {
    fn translate_mixed_texts_with_alignment(
        &self,
        inputs: &[String],
        forced_source_code: Option<&str>,
        target_code: &str,
        available_language_codes: &[translator::LanguageCode],
    ) -> Result<Vec<translator::translate::TranslationWithAlignment>, String> {
        translator::live_session::LiveTranslator::translate_mixed_texts_with_alignment(
            &*self.0.session(),
            inputs,
            forced_source_code,
            target_code,
            available_language_codes,
        )
    }
}

#[cfg(feature = "planar-tracker")]
impl translator::live_session::LiveOcrHost for CurrentSessionHost {
    fn ppocr_engine(&self) -> Result<Arc<translator::ppocr::PpocrEngine>, String> {
        translator::live_session::LiveOcrHost::ppocr_engine(&*self.0.session())
    }

    fn orient_script(
        &self,
        from_lang: &str,
        is_auto_source: bool,
    ) -> Option<translator::catalog::PpocrScript> {
        translator::live_session::LiveOcrHost::orient_script(
            &*self.0.session(),
            from_lang,
            is_auto_source,
        )
    }

    fn available_language_codes(&self) -> Vec<translator::LanguageCode> {
        translator::live_session::LiveOcrHost::available_language_codes(&*self.0.session())
    }
}

#[cfg(test)]
mod session_release_tests {
    use std::sync::Arc;

    use translator::Feature;

    use crate::book_translate::test_support::{catalog_handle, empty_base_dir};

    #[test]
    fn releasing_translation_models_starts_a_new_session_on_the_same_snapshot() {
        let catalog = catalog_handle(&empty_base_dir());
        catalog
            .set_inference_threads(Some(1))
            .expect("one inference thread");
        let released = catalog.session();

        catalog.prepare_delete("tr".to_owned(), Feature::Core);

        let current = catalog.session();
        assert!(!Arc::ptr_eq(&released, &current));
        assert_eq!(*released.snapshot(), *current.snapshot());
        let one = std::num::NonZeroUsize::new(1).unwrap();
        assert_eq!(
            *catalog.inference_threads.lock().unwrap(),
            Some(translator::cpu::InferenceThreads::Fixed(one))
        );
    }

    #[test]
    fn planning_other_removals_keeps_the_session() {
        let catalog = catalog_handle(&empty_base_dir());
        let session = catalog.session();

        catalog.prepare_delete("tr".to_owned(), Feature::Tts);
        catalog.prepare_delete("tr".to_owned(), Feature::Dictionary);
        catalog.refresh();

        assert!(Arc::ptr_eq(&session, &catalog.session()));
    }

    #[test]
    fn releasing_every_translation_model_replaces_the_session_once() {
        let catalog = catalog_handle(&empty_base_dir());
        let released = catalog.session();

        catalog.release_all_translation_models();

        let current = catalog.session();
        assert!(!Arc::ptr_eq(&released, &current));
        assert_eq!(*released.snapshot(), *current.snapshot());
    }

    #[test]
    fn a_released_session_is_freed_once_its_last_holder_drops_it() {
        let catalog = catalog_handle(&empty_base_dir());
        let held = catalog.session();
        let released = Arc::downgrade(&held);

        catalog.prepare_delete("tr".to_owned(), Feature::Core);
        assert!(released.upgrade().is_some());

        drop(held);
        assert!(released.upgrade().is_none());
    }

    /// The camera and screen trackers live as long as their screen; they must not keep the
    /// session they were built on, or every later frame would run on a released session.
    #[cfg(feature = "planar-tracker")]
    #[test]
    fn live_trackers_do_not_keep_a_released_session() {
        let catalog = catalog_handle(&empty_base_dir());
        let released = Arc::downgrade(&catalog.session());
        let camera = super::LivePlanarTracker::new(catalog.clone());
        let screen = super::LiveScreenTracker::new(catalog.clone());

        catalog.prepare_delete("tr".to_owned(), Feature::Core);

        assert!(released.upgrade().is_none());
        drop((camera, screen));
    }

    fn strings(items: &[&str]) -> Vec<String> {
        items.iter().map(|s| s.to_string()).collect()
    }

    /// Needs the en->tr and tr->en packs under `OKUMAHANE_MODELS_DIR`. Each round releases
    /// every model and loads the two directions in the other order, so a direction tends to map
    /// where the other one was; it must still translate exactly as in the first round.
    #[test]
    #[ignore = "needs local translation models"]
    fn released_models_translate_as_before_when_loaded_again() {
        let base = std::env::var("OKUMAHANE_MODELS_DIR").expect("OKUMAHANE_MODELS_DIR");
        let catalog = catalog_handle(&base);
        let english = strings(&[
            "Mr. Utterson the lawyer was a man of a rugged countenance.",
            "The Strange Case of Dr. Jekyll and Mr. Hyde",
        ]);
        let turkish = strings(&[
            "Yaşlı adam yavaşça denize yürüdü ama tekneyi görmedi.",
            "Bu kitap çok güzel.",
        ]);
        let translate = |from: &str, to: &str, texts: &[String]| {
            let texts = texts.to_vec();
            crate::book_translate::translate_texts_ordered(
                catalog.clone(),
                from.into(),
                to.into(),
                texts,
            )
            .expect("translate")
        };
        let first_english = translate("en", "tr", &english);
        let first_turkish = translate("tr", "en", &turkish);

        for round in 1..=4 {
            catalog.prepare_delete("tr".to_owned(), Feature::Core);
            if round % 2 == 1 {
                assert_eq!(
                    translate("tr", "en", &turkish),
                    first_turkish,
                    "round {round}"
                );
                assert_eq!(
                    translate("en", "tr", &english),
                    first_english,
                    "round {round}"
                );
            } else {
                assert_eq!(
                    translate("en", "tr", &english),
                    first_english,
                    "round {round}"
                );
                assert_eq!(
                    translate("tr", "en", &turkish),
                    first_turkish,
                    "round {round}"
                );
            }
        }
    }

    fn models_dir() -> std::path::PathBuf {
        std::path::PathBuf::from(
            std::env::var("OKUMAHANE_MODELS_DIR").expect("OKUMAHANE_MODELS_DIR"),
        )
    }

    fn copy_tree(from: &std::path::Path, to: &std::path::Path) {
        std::fs::create_dir_all(to).unwrap();
        for entry in std::fs::read_dir(from).unwrap() {
            let entry = entry.unwrap();
            let target = to.join(entry.file_name());
            if entry.file_type().unwrap().is_dir() {
                copy_tree(&entry.path(), &target);
            } else {
                std::fs::copy(entry.path(), target).unwrap();
            }
        }
    }

    /// A private copy of the packs under `OKUMAHANE_MODELS_DIR`, so a test may remove files.
    fn models_copy(name: &str) -> std::path::PathBuf {
        let dir = std::env::temp_dir().join(format!("release-{name}-{}", std::process::id()));
        let _ = std::fs::remove_dir_all(&dir);
        copy_tree(&models_dir(), &dir);
        dir
    }

    fn translate_on(
        session: &translator::TranslatorSession,
        from: &str,
        to: &str,
        texts: &[String],
    ) -> Vec<String> {
        session
            .translate_mixed_texts(
                texts,
                Some(from),
                to,
                &[translator::LanguageCode::from(from)],
            )
            .expect("translate")
            .translations
            .into_iter()
            .map(|translation| translation.translated_text)
            .collect()
    }

    fn english() -> Vec<String> {
        strings(&[
            "Mr. Utterson the lawyer was a man of a rugged countenance.",
            "The Strange Case of Dr. Jekyll and Mr. Hyde",
        ])
    }

    fn turkish() -> Vec<String> {
        strings(&[
            "Yaşlı adam yavaşça denize yürüdü ama tekneyi görmedi.",
            "Bu kitap çok güzel.",
        ])
    }

    /// Needs the en->tr pack under `OKUMAHANE_MODELS_DIR`. A call that took the session before a
    /// release keeps the models it loaded: the release must not unload them, so the call never
    /// loads a model again on the released session's worker threads. The model file is removed
    /// after the release, so a model loaded again would fail.
    #[test]
    #[ignore = "needs local translation models"]
    fn a_release_leaves_the_models_of_a_held_session_loaded() {
        let base = models_copy("held");
        let catalog = catalog_handle(base.to_str().unwrap());
        let held = catalog.session();
        let before = translate_on(&held, "en", "tr", &english());

        catalog.prepare_delete("tr".to_owned(), Feature::Core);
        std::fs::remove_file(base.join("bin/model.entr.intgemm.alphas.bin")).unwrap();

        assert_eq!(translate_on(&held, "en", "tr", &english()), before);
        drop((held, catalog));
        std::fs::remove_dir_all(&base).unwrap();
    }

    /// Releases the translation models and cancels from another thread once the document reports
    /// its first translated text.
    struct ReleaseThenCancel {
        catalog: Arc<super::CatalogHandle>,
        started: std::sync::Mutex<Option<std::thread::JoinHandle<()>>>,
    }

    impl super::DocumentProgressSink for ReleaseThenCancel {
        fn on_progress(&self, event: super::DocumentProgressEvent) {
            if !matches!(event, super::DocumentProgressEvent::TranslatingText { .. }) {
                return;
            }
            let mut started = self.started.lock().unwrap();
            if started.is_none() {
                let catalog = self.catalog.clone();
                *started = Some(std::thread::spawn(move || {
                    catalog.prepare_delete("tr".to_owned(), Feature::Core);
                    catalog.cancel_ongoing_work();
                }));
            }
        }

        fn is_cancelled(&self) -> bool {
            false
        }
    }

    /// Needs the en->tr pack under `OKUMAHANE_MODELS_DIR`. A document keeps the session it
    /// started on; a cancel sent after a release replaced that session still stops it.
    #[test]
    #[ignore = "needs local translation models"]
    fn a_cancel_reaches_a_document_running_on_a_released_session() {
        let base = models_copy("cancel");
        let catalog = catalog_handle(base.to_str().unwrap());
        let input = base.join("long.txt");
        let lines: Vec<String> = (0..400)
            .map(|i| {
                format!(
                    "On day {i} the old man walked slowly into the sea and looked for his boat."
                )
            })
            .collect();
        std::fs::write(&input, lines.join("\n\n")).unwrap();
        let sink = Arc::new(ReleaseThenCancel {
            catalog: catalog.clone(),
            started: std::sync::Mutex::new(None),
        });

        let result = catalog.translate_document_path_with_progress(
            input.to_string_lossy().into_owned(),
            base.join("long.tr.txt").to_string_lossy().into_owned(),
            Some("en".to_owned()),
            "tr".to_owned(),
            super::PdfImages::Skip,
            super::TxtLayout::Preserve,
            sink.clone(),
        );

        let releaser = sink.started.lock().unwrap().take();
        releaser
            .expect("the document reported text progress")
            .join()
            .unwrap();
        assert!(
            matches!(result, Err(super::CatalogError::Cancelled)),
            "{result:?}"
        );
        drop((sink, catalog));
        std::fs::remove_dir_all(&base).unwrap();
    }

    /// Needs a Turkish voice under `OKUMAHANE_MODELS_DIR`. A thread setting waits for the speech
    /// call that holds the voice, and a release waits behind it; neither makes other calls wait.
    #[cfg(feature = "tts")]
    #[test]
    #[ignore = "needs a local Turkish voice"]
    fn calls_do_not_wait_for_a_thread_setting_that_waits_for_speech() {
        use std::time::{Duration, Instant};

        let catalog = catalog_handle(models_dir().to_str().unwrap());
        let speak = |catalog: &super::CatalogHandle, text: String| {
            catalog
                .synthesize_speech_pcm("tr".to_owned(), text, 1.0, None, false, None)
                .expect("speech")
        };
        speak(&catalog, "Merhaba.".to_owned());
        let long = "Yaşlı adam yavaşça denize yürüdü ama tekneyi görmedi. ".repeat(40);
        let speaking = std::thread::spawn({
            let catalog = catalog.clone();
            move || {
                speak(&catalog, long);
                Instant::now()
            }
        });
        std::thread::sleep(Duration::from_millis(300));
        let setting = std::thread::spawn({
            let catalog = catalog.clone();
            move || {
                catalog
                    .set_inference_threads(Some(2))
                    .expect("thread setting")
            }
        });
        std::thread::sleep(Duration::from_millis(100));
        let release = std::thread::spawn({
            let catalog = catalog.clone();
            move || {
                catalog.prepare_delete("tr".to_owned(), Feature::Core);
                Instant::now()
            }
        });
        std::thread::sleep(Duration::from_millis(100));

        let start = Instant::now();
        let _ = catalog.snapshot();
        let waited = start.elapsed();
        let still_speaking = !speaking.is_finished();

        let spoken = speaking.join().unwrap();
        setting.join().unwrap();
        let released = release.join().unwrap();
        assert!(
            still_speaking,
            "speech ended before the check; use a longer text"
        );
        assert!(released < spoken, "the release waited for the speech call");
        assert!(
            waited < Duration::from_millis(50),
            "snapshot waited {waited:?}"
        );
    }

    fn resident_kib() -> u64 {
        let out = std::process::Command::new("ps")
            .args(["-o", "rss=", "-p", &std::process::id().to_string()])
            .output()
            .expect("ps");
        String::from_utf8_lossy(&out.stdout)
            .trim()
            .parse()
            .expect("rss")
    }

    fn thread_count() -> usize {
        if let Ok(tasks) = std::fs::read_dir("/proc/self/task") {
            return tasks.count();
        }
        let out = std::process::Command::new("ps")
            .args(["-M", "-p", &std::process::id().to_string()])
            .output()
            .expect("ps");
        String::from_utf8_lossy(&out.stdout).lines().count() - 1
    }

    /// Needs the en->tr and tr->en packs under `OKUMAHANE_MODELS_DIR`. Each round holds the
    /// session across a release and translates on both the held and the new session, so two
    /// copies of the models are loaded at once. Once the holder drops it, the released session
    /// is gone with its worker threads, and memory stops growing after the allocator warms up.
    #[test]
    #[ignore = "needs local translation models"]
    fn released_sessions_return_their_memory_after_the_last_holder() {
        const ROUNDS: usize = 40;
        let catalog = catalog_handle(models_dir().to_str().unwrap());
        let first_english = translate_on(&catalog.session(), "en", "tr", &english());
        let first_turkish = translate_on(&catalog.session(), "tr", "en", &turkish());
        let mut resident = Vec::new();
        let mut threads = Vec::new();
        for round in 0..=ROUNDS {
            let held = catalog.session();
            let released = Arc::downgrade(&held);
            assert_eq!(translate_on(&held, "en", "tr", &english()), first_english);
            catalog.prepare_delete("tr".to_owned(), Feature::Core);
            let current = catalog.session();
            assert_eq!(
                translate_on(&current, "tr", "en", &turkish()),
                first_turkish,
                "round {round}"
            );
            assert_eq!(
                translate_on(&current, "en", "tr", &english()),
                first_english,
                "round {round}"
            );
            assert_eq!(
                translate_on(&held, "tr", "en", &turkish()),
                first_turkish,
                "round {round}"
            );
            let (both_kib, both_threads) = (resident_kib(), thread_count());
            drop((held, current));
            assert!(
                released.upgrade().is_none(),
                "round {round}: the released session is still alive"
            );
            resident.push(resident_kib());
            threads.push(thread_count());
            eprintln!(
                "round {round}: both sessions {both_kib} KiB / {both_threads} threads, after drop {} KiB / {} threads",
                resident[round], threads[round]
            );
        }
        assert!(
            threads[ROUNDS] <= threads[1],
            "threads grew from {} to {}",
            threads[1],
            threads[ROUNDS]
        );
        assert!(
            resident[ROUNDS] <= resident[ROUNDS / 2] + 16 * 1024,
            "resident memory grew from {} KiB to {} KiB",
            resident[ROUNDS / 2],
            resident[ROUNDS]
        );
    }
}

#[cfg(all(test, feature = "tts"))]
mod speech_tests {
    use std::path::{Path, PathBuf};

    use crate::book_translate::test_support::catalog_handle;

    const TURKISH_VOICE: &str = "tts-piper-tr-tr-dfki-medium";

    fn bundled_catalog() -> serde_json::Value {
        let path = PathBuf::from(env!("CARGO_MANIFEST_DIR")).join("../assets/index_v7.json");
        serde_json::from_str(&std::fs::read_to_string(path).unwrap()).unwrap()
    }

    /// Writes an empty placeholder for every file of `pack_id` and its dependencies (the
    /// install marker for an extracted archive), so the catalog reports the pack
    /// installed without real model data.
    fn install_placeholders(base: &Path, catalog: &serde_json::Value, pack_id: &str) {
        let pack = &catalog["packs"][pack_id];
        for file in pack["files"].as_array().unwrap() {
            let (path, contents) = match file["installMarkerPath"].as_str() {
                Some(marker) => (
                    marker,
                    format!("{{\"version\":{}}}", file["installMarkerVersion"]),
                ),
                None => (file["installPath"].as_str().unwrap(), String::new()),
            };
            let path = base.join(path);
            std::fs::create_dir_all(path.parent().unwrap()).unwrap();
            std::fs::write(path, contents).unwrap();
        }
        for dependency in pack["dependsOn"].as_array().unwrap() {
            install_placeholders(base, catalog, dependency.as_str().unwrap());
        }
    }

    fn scratch_base(name: &str) -> PathBuf {
        let dir = std::env::temp_dir().join(format!("speech-{name}-{}", std::process::id()));
        let _ = std::fs::remove_dir_all(&dir);
        std::fs::create_dir_all(&dir).unwrap();
        dir
    }

    #[test]
    fn espeak_voice_gets_the_english_dictionary_before_phonemizing() {
        let base = scratch_base("espeak-voice");
        install_placeholders(&base, &bundled_catalog(), TURKISH_VOICE);
        let en_dict = base.join("bin/espeak-ng-data/en_dict");
        assert!(!en_dict.exists());
        let catalog = catalog_handle(base.to_str().unwrap());

        // The placeholder model cannot load, so both calls fail after the preparation.
        let _ = catalog.plan_speech_chunks(
            "tr".into(),
            "Merhaba.".into(),
            None,
            translator::UrlsAndHashtags::Read,
        );
        assert_eq!(std::fs::metadata(&en_dict).unwrap().len(), 168_204);

        std::fs::remove_file(&en_dict).unwrap();
        let _ = catalog.synthesize_speech_pcm(
            "tr".into(),
            "Merhaba.".into(),
            1.0,
            None,
            false,
            Some(TURKISH_VOICE.into()),
        );
        assert!(en_dict.is_file());
        std::fs::remove_dir_all(&base).unwrap();
    }

    #[test]
    fn language_without_an_espeak_voice_leaves_the_data_untouched() {
        let base = scratch_base("no-voice");
        install_placeholders(&base, &bundled_catalog(), "tts-espeak-dict-tr");
        let catalog = catalog_handle(base.to_str().unwrap());
        let _ = catalog.plan_speech_chunks(
            "tr".into(),
            "Merhaba.".into(),
            None,
            translator::UrlsAndHashtags::Read,
        );
        assert!(!base.join("bin/espeak-ng-data/en_dict").exists());
        std::fs::remove_dir_all(&base).unwrap();
    }

    fn copy_tree(from: &Path, to: &Path) {
        std::fs::create_dir_all(to).unwrap();
        for entry in std::fs::read_dir(from).unwrap() {
            let entry = entry.unwrap();
            let target = to.join(entry.file_name());
            if entry.file_type().unwrap().is_dir() {
                copy_tree(&entry.path(), &target);
            } else {
                std::fs::copy(entry.path(), target).unwrap();
            }
        }
    }

    /// Needs an installed eSpeak-ng voice for `OKUMAHANE_TTS_LANG` (default `tr`) under
    /// `OKUMAHANE_TTS_DIR` without `bin/espeak-ng-data/en_dict`; the directory is copied
    /// and left unchanged. Without the English dictionary eSpeak-ng's fallback reads an
    /// uninitialised table, which crashes only when fresh allocations are not zero, so
    /// run with `MallocScribble=1` (macOS) or `MALLOC_PERTURB_=170` (glibc).
    #[test]
    #[ignore = "needs a local eSpeak-ng voice"]
    fn speech_planning_survives_letters_and_symbols_named_only_in_english() {
        let source = PathBuf::from(std::env::var("OKUMAHANE_TTS_DIR").expect("OKUMAHANE_TTS_DIR"));
        let language = std::env::var("OKUMAHANE_TTS_LANG").unwrap_or_else(|_| "tr".into());
        assert!(
            !source.join("bin/espeak-ng-data/en_dict").exists(),
            "the test needs a voice directory without en_dict"
        );
        let base = scratch_base("local-voice");
        copy_tree(&source.join("bin"), &base.join("bin"));
        let catalog = catalog_handle(base.to_str().unwrap());
        for text in [
            "“Evet” dedi — sonra «hayır» diye ekledi…",
            "Đoković, Øresund, Łódź, Straße, Æsir ve Œuvre.",
            "Telugu yazısı: \u{0C24}\u{0C46}\u{0C32}\u{0C41}\u{0C17}\u{0C41}.",
            "a>b <c> [d] {e} f|g • h × ½ m² ﬁnal 10µs † № ± ≥ √ → ★ ■ \u{FFFD}",
        ] {
            let chunks = catalog
                .plan_speech_chunks(
                    language.clone(),
                    text.to_string(),
                    None,
                    translator::UrlsAndHashtags::Read,
                )
                .expect("plan speech chunks");
            assert!(!chunks.is_empty(), "no speech planned for {text:?}");
        }
        std::fs::remove_dir_all(&base).unwrap();
    }
}
