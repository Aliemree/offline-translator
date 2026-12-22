# M2 — Sayfa metni, OCR, çeviri ve çift panel: uygulama planı

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Okur yabancı dildeki PDF kitabı tablette sayfa sayfa okurken solda orijinal sayfayı, sağda cümle cümle Türkçe çeviriyi görür; cümleye dokununca soldaki yeri mavi kutuyla işaretlenir; Türkçe kitap çevrilmez; taranmış sayfa OCR ile aynı akışa girer; her şey çevrimdışı.

**Architecture:** Rust (`app/src/main/bindings`) yalnız ham veriyi verir: mupdf stext satırları ve karakter x'leri (`page_layouts`), OCR satır kutuları (`ocr_page_lines`), sıra korumalı toplu çeviri (`translate_texts_ordered`). Temizleme, süs ayıklama, tire birleştirme, paragraf/cümle bölme ve kutu eşleme saf Kotlin'dedir (`library/text`) ve JVM testleriyle sınanır. `library/translate` dil çözümü, tek işçili ağır iş kuyruğu, Room önbelleği ve okuyucu paneli durumunu yönetir; UI mevcut `ZoomableDocument`'ın yanına `TranslationPane` koyar.

**Tech Stack:** Rust 1.88 + UniFFI 0.31, mupdf-rs (DavidVentura 6f695fa), translator-rs 3f0c4d1 (`translator`, `translator-ocr`), Kotlin 2.2.21, Compose BOM 2024.12.01, Room 2.7.2 + KSP (androidx.room Gradle eklentisi), kotlinx-serialization-json, coroutines, JUnit4 + Robolectric, AndroidX Test + Compose UI test, GitHub Actions (Docker derleme + KVM emülatör).

**Spec:** `docs/superpowers/specs/2026-12-23-m2-text-translation-dual-pane-design.md` (sondaki "Builder-check kararları" bağlayıcıdır).

## Global Constraints
- Klavye: uygulama klavye düzenini veya klavye uygulamasını değiştirmez; metin alanları yalnız `KeyboardType` belirtir.
- Offline: çeviri, OCR, dil algılama cihazda. Tek ağ kullanımı kullanıcının dokunduğu "Paketi indir" / "Kalite paketini indir" düğmeleridir (mevcut paket indirme altyapısı). Kitap metni hiçbir ağa gitmez.
- `minSdk = 23`; API 24+ çağrıları sürüm koşuluyla korunur (`java.text.BreakIterator`, `android.icu` değil).
- Tüm UI metinleri `res/values/strings.xml` (en) + `res/values-tr/strings.xml` (tr); `detektHardcodedStrings` geçer.
- Çeviri hedef dili sabit `TARGET_LANGUAGE_CODE = "tr"`; kitap dili `tr` ise çeviri çağrısı hiç yapılmaz.
- M1 sözleşmeleri korunur: `ReadingPositionEntity.segmentId` biçimi `p{sayfa}:s{sıra}`, `PdfPageView(highlights: List<PdfRect>)`, `ReaderViewModel.currentPage` tek kaynak.
- Koordinatlar: PDF noktası, sol üst köken, `PdfRect`. OCR pikseli `pt = px × widthPt / bitmapWidthPx` ile dönüştürülür.
- Rust: translator-rs fork'lanmaz; yeni kod yalnız `app/src/main/bindings/src/book_extract.rs`, `book_ocr.rs`, `book_translate.rs` (+ `lib.rs` mod satırları, `uniffi_catalog.rs`'te tek `pub(crate)`). Yeni bağımlılıklar mevcut `translator` girdisiyle **aynı git URL'si, `rev`/`branch` yazmadan** eklenir (`translator-ocr = { git = "https://github.com/DavidVentura/translator-rs.git", optional = true }`, `mupdf = { git = "https://github.com/DavidVentura/mupdf-rs", default-features = false, optional = true }`, `image = { version = "0.25", default-features = false, optional = true }`); böylece Cargo.lock aynı revizyonda kalır. `Cargo.lock`'ta yeni paket girdisi oluşmaz.
- `mupdf::Document` `Send` değildir: her `page_layouts` çağrısı belgeyi açar ve kapatır; `unsafe impl Send` yok.
- Mac'te Gradle çalışmaz; Kotlin/Android doğrulaması CI'dadır (Docker Linux). Rust Mac'te doğrulanır: her Rust görevi `$S/engine-test/mac-check.sh` (Task 1 Step 1) ile `cargo check` ve host testlerini koşar. `$S` = `/private/tmp/claude-501/-Users-ali-ali-workplace-offline-translator/93ff8a29-7334-4936-96ba-0feef714402c/scratchpad`. macOS yamaları (`mac-build.patch`, `slimt-mac.patch`, `toolwrap/`) yalnız scratchpad kopyasında ve `~/.cargo` checkout'unda uygulanır; depoya girmez.
- Kotlin biçimi: dokunulan her `.kt` dosyası için `$S/ktlint <dosyalar>` sıfır hata verir.
- Her görev yerelde commit edilir; push yalnız Task 14'te tek seferde `develop`'a. master'a dokunulmaz, force push yok.
- Kişisel PDF'ler (`/Users/ali/Downloads/Test_ceviri`) ve kitap alıntıları commit edilmez. Testler sentetik PDF kullanır: Kotlin `TestPdfs` (çalışma anında) ve commit edilen betiklerle üretilen küçük sabitler.
- Model dosyaları CI'da yoktur (`*.bin`, `*.spm` git-ignored). Gerçek model gerektiren testler `assumeTrue(...)` (Kotlin) veya `#[ignore]` + ortam değişkeni (Rust) ile işaretlenir ve Mac'te/yerel emülatörde koşturulup sonucu PROGRESS'e yazılır. CI kapısındaki testler sahte veya kayıtlı (`ScriptedBookEngine`) çeviri kullanır.
- Room: veritabanı sürümü 1 → 2, `AutoMigration(from = 1, to = 2)`; göç testi zorunlu. androidx.room Gradle eklentisi `schemaDirectory("$projectDir/schemas")` ile kuruludur ve `app/schemas/dev.davidv.translator.library.data.OkumaHaneDatabase/1.json` commit edilmiştir (ayrı CI düzeltmesi). Yoksa Task 7 BLOCKED raporlanır.
- Tek ağır iş: OCR ve çeviri yalnız `HeavyWorkQueue` içinden ve tek tek çalışır (4 GB RAM).
- Kod yorumları kodun neyi garanti ettiğini ve nedenini yazar; issue/aşama kodu, kişi adı, süreç notu yok.
- Commit mesajı sonu: boş satır + `Co-Authored-By: Claude Opus 5.5 <noreply@anthropic.com>`.

## Review Focus
1. Taranmış sayfanın üstünde yalnız filigran/başlık gibi birkaç harflik metin katmanı → sayfa yine OCR'a gider; filigran sayfa metni sayılmaz (Task 8, `watermarkOnlyScannedPageUsesOcr`).
2. Aynı sayfada aynı cümle iki kez ("Yes." … "Yes.") → iki segment de kendi yerinde çevrilir, sayı ve sıra korunur (Task 2, `order_by_input_keeps_duplicates_and_order`; Task 10, `duplicateSentencesKeepOrderAndCount`).
3. Okur hızla 20 sayfa çevirir → eski işler iptal edilir, panel yalnız son sayfanın sonucunu gösterir, başka sayfanın çevirisi asla görünmez (Task 11, `rapidPageChangesShowOnlyCurrentPage`).
4. Çeviri sürerken tablet döndürülür → panel aynı sayfada kalır, seçili cümle ve vurgu korunur, biten iş tekrar yapılmaz (Task 12, `rotationKeepsPaneAndSelection`).
5. Kitap açıkken/çeviri sürerken kitaplıktan silinir → çökme yok, önbellek yazımı yutulur ve loglanır (Task 10, `bookDeletedDuringTranslationDoesNotCrash`).

---

### Task 1: Rust — sayfa düzeni dışa aktarımı (`page_layouts`)

**Files:**
- Create: `app/src/main/bindings/src/book_extract.rs`
- Create: `app/src/main/bindings/src/test_pdf.rs` (`#[cfg(test)]` sentetik PDF yazıcı)
- Modify: `app/src/main/bindings/src/lib.rs` (`#[cfg(feature = "pdf")] pub mod book_extract;`, `#[cfg(test)] mod test_pdf;`)
- Modify: `app/src/main/bindings/Cargo.toml` (`mupdf` optional dep; `pdf = ["translator/pdf", "dep:mupdf"]`)
- Modify: `app/src/main/bindings/Cargo.lock` (yalnız `bindings` paketinin bağımlılık listesi)
- Create (depo dışı): `$S/engine-test/mac-check.sh`

**Interfaces:**
- Produces (UniFFI, Kotlin'de `uniffi.bindings.*`):
  - `#[derive(uniffi::Record)] pub struct LayoutLine { pub text: String, pub x0: f32, pub y0: f32, pub x1: f32, pub y1: f32, pub font_size: f32, pub baseline: f32, pub char_x0: Vec<f32>, pub char_x1: Vec<f32> }` — `char_x*` uzunluğu `text.chars().count()`; `baseline` sayfa üstünden PDF noktası.
  - `#[derive(uniffi::Record)] pub struct LayoutBlock { pub lines: Vec<LayoutLine> }`
  - `#[derive(uniffi::Record)] pub struct PageLayout { pub page_index: u32, pub width_pt: f32, pub height_pt: f32, pub image_coverage: f32, pub image_px_per_pt: f32, pub blocks: Vec<LayoutBlock> }` — `image_px_per_pt`: en büyük resim bloğunun `image.width() / blok genişliği (pt)`; resim yoksa 0.
  - `#[derive(Debug, thiserror::Error, uniffi::Error)] pub enum BookExtractError { #[error("{reason}")] Open { reason: String }, #[error("password required")] NeedsPassword, #[error("page {index}: {reason}")] Page { index: u32, reason: String } }`
  - `#[uniffi::export] pub fn page_layouts(path: String, indices: Vec<u32>) -> Result<Vec<PageLayout>, BookExtractError>`
  - test: `pub(crate) struct TestPage { pub media: [f32; 4], pub crop: Option<[f32; 4]>, pub rotate: i32, pub texts: Vec<(f32, f32, f32, &'static str)> /* x, y (PDF alt köken), punto, metin */, pub image: Option<(u32, u32, [f32; 4])> /* px genişlik, px yükseklik, yerleşim pt */ }`, `pub(crate) fn write_test_pdf(pages: &[TestPage]) -> std::path::PathBuf`

Doğrulanmış mupdf API'si (6f695fa): `Document::open(&str)`, `doc.needs_password()`, `doc.page_count() -> i32`, `doc.load_page(i32)`, `page.bounds() -> Rect{x0,y0,x1,y1}`, `page.to_text_page(TextPageFlags)`, `stext.blocks()`, `block.r#type() -> TextBlockType::{Text, Image, ..}`, `block.bounds()`, `block.lines()`, `block.image() -> Option<Image>` (`width()`, `height()`), `line.bounds()`, `line.chars()`, `ch.char() -> Option<char>`, `ch.size()`, `ch.origin() -> Point`, `ch.quad() -> Quad{ul,ur,ll,lr}`.

Kurallar: bayraklar `PRESERVE_LIGATURES | PRESERVE_WHITESPACE | ACCURATE_BBOXES | PRESERVE_IMAGES` (DEHYPHENATE yok). `char()` `None` olan karakter metne de `char_x` dizilerine de girmez. Karakter x'i `quad` köşelerinin min/max x'i. Tüm koordinatlardan `bounds().x0/y0` çıkarılır. Boş (yalnız boşluk) satırlar atılır. `font_size` ve `baseline` satır karakterlerinin medyanı. `image_coverage` = resim bloklarının sayfa içine kırpılmış alanları toplamı ÷ sayfa alanı, 1'e sıkıştırılmış. Test PDF yazıcı: Helvetica, `/Encoding << /Differences [128 /scedilla /Scedilla /gbreve /Gbreve /dotlessi /Idotaccent /ccedilla /Ccedilla /odieresis /udieresis] >>` ile Türkçe harfler 128+ baytlarına yazılır; resim sıkıştırmasız `DeviceGray` XObject; xref ofsetleri doğru hesaplanır; dosya `std::env::temp_dir()` altına benzersiz adla.

- [ ] **Step 1: Mac kontrol betiği (depo dışı).** `$S/engine-test/mac-check.sh` yaz ve `chmod +x`:

```bash
#!/bin/bash
# Usage: mac-check.sh <cargo subcommand and args>. Runs against a scratch copy so Cargo.lock in the repo is untouched.
set -euo pipefail
S=/private/tmp/claude-501/-Users-ali-ali-workplace-offline-translator/93ff8a29-7334-4936-96ba-0feef714402c/scratchpad
SRC=/Users/ali/ali_workplace/offline-translator/app/src/main/bindings
SLIMT=$(ls -d "$HOME"/.cargo/git/checkouts/slimt-sys-*/06e2c00/vendor/slimt/slimt/qmm/Ruy.inl.cc)
export PATH="$S/engine-test/toolwrap:/opt/homebrew/opt/rustup/bin:$HOME/.cargo/bin:$PATH"
export CMAKE_POLICY_VERSION_MINIMUM=3.5 SLIMT_ENABLE_LTO=0 CARGO_TARGET_DIR="$S/mac-check/target"
patch -N -s "$SLIMT" < "$S/engine-test/slimt-mac.patch" || true
trap 'patch -R -s "$SLIMT" < "$S/engine-test/slimt-mac.patch" || true' EXIT
mkdir -p "$S/mac-check/bindings"
rsync -a --delete --exclude target "$SRC/" "$S/mac-check/bindings/"
cd "$S/mac-check/bindings"
TR="$S/engine-test/translator-rs-mac"
cargo "$@" \
  --config "patch.'https://github.com/DavidVentura/translator-rs.git'.translator.path='$TR'" \
  --config "patch.'https://github.com/DavidVentura/translator-rs.git'.translator-ocr.path='$TR/crates/translator-ocr'"
```

`translator-rs-mac` 3f0c4d1 + `mac-build.patch` uygulanmış kopyadır (`git -C $TR log -1` → 3f0c4d1, `git -C $TR status` yalnız `cpu_probe.rs`). Doğrula: `$S/engine-test/mac-check.sh check --lib --no-default-features --features pdf,ppocr` mevcut kodla başarılı. Varsayılan özelliklerle çalışmayan önceden var olan derleme hatası varsa bu özellik kümesi kullanılır ve durum DECISIONS'a yazılır.

- [ ] **Step 2: Failing host tests** (`book_extract.rs` içinde `#[cfg(test)] mod tests`):
  - `extracts_turkish_glyph_names` — `"Kışın İstanbul'da güneş."` (72, 700, 12pt, A4) → tek satır metni birebir aynı.
  - `char_x_arrays_align_with_scalars` — `char_x0.len() == char_x1.len() == text.chars().count()`; `char_x0` azalmayan; hepsi `[x0 - 0.5, x1 + 0.5]` içinde.
  - `coordinates_are_top_left_points` — A4'te taban y=700 → `y0 < 142.0 < y1`, `x0` ≈ 72 (±1).
  - `font_size_and_baseline_reported` — 12pt → `font_size` 12 (±0.5); `baseline` ≈ 142 (±1).
  - `cropbox_origin_is_subtracted` — MediaBox `[0 0 600 800]`, CropBox `[50 50 550 750]`, metin x=100 → `width_pt` 500, `height_pt` 700, `x0` ≈ 50 (±1).
  - `rotated_page_reports_rotated_size` — 595×842, `/Rotate 90` → `width_pt` 842, `height_pt` 595 (±1).
  - `image_coverage_and_resolution` — 500×500 sayfa, 1000×1000 px resim `[50 50 450 450]` → `image_coverage` 0.64 (±0.02), `image_px_per_pt` 2.5 (±0.05), metin bloğu yok.
  - `empty_page_has_no_blocks` — boş sayfa → `blocks` boş, `image_coverage` 0.
  - `returns_requested_pages_in_order` — 3 sayfa, `indices = [2, 0]` → `page_index` `[2, 0]`.
  - `invalid_index_is_page_error` — `indices = [5]` 1 sayfalık belgede → `BookExtractError::Page { index: 5, .. }`.
  - `missing_file_is_open_error`.
- [ ] **Step 3: Run** `$S/engine-test/mac-check.sh test --lib --no-default-features --features pdf,ppocr book_extract` — beklenen: derleme hatası (`page_layouts` yok).
- [ ] **Step 4:** `test_pdf.rs`, `book_extract.rs`, `lib.rs`, `Cargo.toml` değişikliklerini yaz.
- [ ] **Step 5: Run** aynı komut → 11/11 PASS. Sonra `$S/engine-test/mac-check.sh check --lib` (varsayılan özellikler; Step 1'deki karar geçerli) ve `$S/engine-test/mac-check.sh clippy --lib --no-default-features --features pdf,ppocr -- -D warnings` (yalnız yeni dosyalarda uyarı yok).
- [ ] **Step 6: Lock dosyası.** Depoda `cargo metadata --format-version 1 --manifest-path app/src/main/bindings/Cargo.toml > /dev/null`; `git diff app/src/main/bindings/Cargo.lock` yalnız `name = "bindings"` girdisinin `dependencies` listesine `"mupdf"` satırını ekler; `grep -c 'name = "mupdf"' Cargo.lock` = 1.
- [ ] **Step 7: Commit** `feat(bindings): page layout export with per-character positions for book text`

### Task 2: Rust — OCR satırları ve sıra korumalı çeviri

**Files:**
- Create: `app/src/main/bindings/src/book_ocr.rs`
- Create: `app/src/main/bindings/src/book_translate.rs`
- Modify: `app/src/main/bindings/src/lib.rs` (`#[cfg(feature = "ppocr")] pub mod book_ocr;`, `pub mod book_translate;`)
- Modify: `app/src/main/bindings/src/uniffi_catalog.rs:539` (`fn snapshot` → `pub(crate) fn snapshot`)
- Modify: `app/src/main/bindings/Cargo.toml` (`translator-ocr`, `image` optional; `ppocr = ["translator/ppocr", "dep:translator-ocr", "dep:image"]`), `Cargo.lock`

**Interfaces:**
- Consumes: `CatalogHandle { pub(crate) session: Arc<TranslatorSession> }`, `CatalogError`, Task 1 `write_test_pdf`.
- Produces:
  - `#[derive(uniffi::Record)] pub struct OcrLine { pub text: String, pub x0: f32, pub y0: f32, pub x1: f32, pub y1: f32, pub confidence: f32 }` (görüntü pikseli)
  - `#[derive(uniffi::Record, Clone, PartialEq, Eq)] pub struct LatinV5Models { pub detector_path: String, pub recognizer_path: String, pub keys_path: String }`
  - `#[uniffi::export] pub fn ocr_page_lines(catalog: Arc<CatalogHandle>, pixels_addr: u64, width: u32, height: u32, language_code: Option<String>, latin_v5: Option<LatinV5Models>) -> Result<Vec<OcrLine>, CatalogError>` — `pixels_addr`: `NativeBitmap.lockPixels` ile kilitli ARGB_8888 (bellekte RGBA) adresi; mevcut `OcrImage::from_pixels` deseni, piksel dizisi FFI'dan kopyalanmaz.
  - `#[uniffi::export] pub fn translate_texts_ordered(catalog: Arc<CatalogHandle>, from_code: String, to_code: String, texts: Vec<String>) -> Result<Vec<String>, CatalogError>`
  - iç: `fn rgba_image(bytes: Vec<u8>, width: u32, height: u32) -> Result<image::DynamicImage, CatalogError>`, `fn to_ocr_lines(lines: Vec<translator::ocr::RecognizedTextLine>) -> Vec<OcrLine>`, `fn order_by_input(inputs: &[String], result: translator::MixedTextTranslationResult) -> Result<Vec<String>, CatalogError>`

Doğrulanmış API (3f0c4d1): `translator_ocr::ppocr::PpocrEngine::load(det_path: &Path, classifier_path: Option<&Path>, textline_orientation_path: Option<&Path>, recognizer_specs: Vec<PpocrRecognizerSpec>, inference_threads: NonZeroUsize, ink_path: Option<&Path>) -> Result<Self, TranslatorError>`; `PpocrRecognizerSpec { script: PpocrScript, model_path: PathBuf, keys_path: PathBuf }`; `engine.detect_only_image(&DynamicImage, PpocrProfile::Still) -> Result<Vec<DetectedTextBox>, _>`; `engine.recognize_text_in_boxes_image(&DynamicImage, &[DetectedTextBox], &[PpocrScript], PpocrProfile::Still, None) -> Result<Vec<RecognizedTextLine>, _>` (çıktı kutularla 1:1, atılan satır boş metin; RTL tanıyıcı çıktısı mantıksal sıraya çevrilmiş); `engine.classify_text_boxes_image(&img, &boxes, None)` + `translator::ocr_runtime::route_ppocr_predictions(&engine, &predictions, &boxes) -> Result<Vec<PpocrScript>, _>`; `translator::ocr_runtime::recognizer_script_for_language(&snapshot, &LanguageCode) -> Result<PpocrScript, _>`; `translator_ocr::engine::OcrEngine::new(NonZeroUsize)` + `.engine(&CatalogSnapshot) -> Result<Arc<PpocrEngine>, _>`; `catalog.session.cpu_topology().performance_cores() -> NonZeroUsize`; `session.translate_mixed_texts(&[String], Option<&str>, &str, &[LanguageCode]) -> Result<MixedTextTranslationResult, _>` (zorunlu kaynakta boş olmayan her benzersiz girdi tam metniyle döner; yinelenenler tekilleşir; çift yoksa sessizce atlanır); `snapshot().can_translate(&LanguageCode, &LanguageCode)`. `RecognizedTextLine.rect` alanları `u32 left/top/right/bottom`.

Kurallar:
- `ocr_page_lines`: `latin_v5 = Some` → `static` `Mutex<Option<(LatinV5Models, Arc<PpocrEngine>)>>` önbelleğinden, yoksa `PpocrEngine::load(det, None, None, vec![Latin spec], threads, None)`; tüm kutular `PpocrScript::Latin`. Yol yoksa `CatalogError::MissingAsset`. `latin_v5 = None` → `static Mutex<OcrEngine>` ile `.engine(&catalog.snapshot())`; `language_code` varsa `recognizer_script_for_language`, yoksa sınıflandırıcı + `route_ppocr_predictions`. Boş metinli satırlar atılır; sıra dedektör sırası (sıralama Kotlin'de).
- `translate_texts_ordered`: `from == to` → girdinin kopyası. `!can_translate` → `MissingAsset { reason: "translation pack not installed for {from}->{to}" }`. Boş liste → boş liste. Aksi halde `translate_mixed_texts(&texts, Some(&from), &to, &[from])`, sonra `order_by_input`: her girdi için `trim().is_empty()` ise aynen; değilse kaynak metinle eşleşen çeviri; eşleşmeyen varsa `Other { reason: "translation dropped input {i}" }`. Çıktı uzunluğu daima girdi uzunluğu.

- [ ] **Step 1: Failing host tests**:
  - `book_translate`: `order_by_input_keeps_duplicates_and_order` (girdi `["Yes.", "No.", "Yes."]`, sonuç `[("No.","Hayır."),("Yes.","Evet.")]` → `["Evet.","Hayır.","Evet."]`), `blank_inputs_pass_through` (`["", "  ", "A."]` → `["", "  ", "a"]` sonuç `[("A.","a")]`), `missing_translation_is_error` (`["A.","B."]`, sonuçta yalnız A → `Other`), `empty_input_gives_empty_output`.
  - `book_ocr`: `rgba_length_mismatch_is_error` (`width*height*4 != len` → `Other`), `to_ocr_lines_drops_blank_and_keeps_order` (3 satır, ortadaki `"  "` → 2 satır, sıra ve kutular aynı, `confidence` korunur), `missing_v5_model_is_missing_asset` (var olmayan yollar → `MissingAsset`; `CatalogHandle` testte `TranslatorSession::open(index_v7.json, None, tmp, &FsPackInstallChecker::new(tmp), host_cpu())` ile kurulur, `host_cpu()` harness'teki gibi `CpuTopology::from_cores` 4 çekirdek).
  - Yerel model testleri (`#[ignore]`): `latin_v5_reads_rendered_turkish_line` — `OKUMAHANE_OCR_MODELS` (ör. `$S/engine-test/models_v5rec`) altında det `ppocr/PP-OCRv6/PP-OCRv6_tiny_det_int8.mnn`, rec+keys `ppocr/PP-OCRv5/latin_PP-OCRv5_*`; Task 1 yazıcısıyla 36pt `"Kışın İstanbul"` sayfası mupdf `page.to_pixmap` ile 200 dpi RGBA'ya çizilir → birleşik metin `"İstanbul"` içerir. `ordered_translation_with_local_models` — `OKUMAHANE_MODELS_DIR` (ör. `$S/engine-test/models`), katalog `app/src/main/assets/index_v7.json`; `en→tr` `["Yes.", "The river was calm.", "Yes."]` → 3 boş olmayan çıktı, `[0] == [2]`.
- [ ] **Step 2: Run** `$S/engine-test/mac-check.sh test --lib --no-default-features --features pdf,ppocr book_` → derleme hatası.
- [ ] **Step 3:** `book_ocr.rs`, `book_translate.rs`, `lib.rs`, `snapshot` görünürlüğü, `Cargo.toml`.
- [ ] **Step 4: Run** aynı komut → yeni testler PASS (ignored hariç). Sonra `... test --lib --no-default-features --features pdf,ppocr book_ -- --ignored` ortam değişkenleriyle → 2/2 PASS; süreler ve OCR çıktısı (yalnız sentetik metin) PROGRESS taslağına not edilir.
- [ ] **Step 5: Lock dosyası.** Task 1 Step 6 komutu; diff yalnız `bindings` girdisine `"image"`, `"translator-ocr"` ekler; `grep -c 'name = "translator-core"' Cargo.lock` = 1, `grep -c 'name = "translator-ocr"'` = 1.
- [ ] **Step 6: Commit** `feat(bindings): OCR line export with Latin v5 recognizer and order-preserving batch translation`

### Task 3: Kotlin motor bağdaştırıcısı ve Türkçe OCR kalite paketi

**Files:**
- Create: `app/src/main/java/dev/davidv/translator/library/text/TextModels.kt`
- Create: `app/src/main/java/dev/davidv/translator/library/text/BookEngine.kt`
- Create: `app/src/main/java/dev/davidv/translator/library/text/NativeBookEngine.kt`
- Create: `app/src/main/java/dev/davidv/translator/library/text/OcrQualityPack.kt`
- Modify: `app/src/main/java/dev/davidv/translator/library/reader/ReaderGeometry.kt` (`PdfRect`'e `@Serializable`)
- Modify: `app/src/main/java/dev/davidv/translator/CatalogModels.kt` (`LanguageCatalog`'a iki ince sarmalayıcı)
- Modify: `app/src/main/java/dev/davidv/translator/CatalogRepository.kt` (`fun currentIndexJson(): String` — disk dizini varsa o, yoksa paketli `index_v7.json`)
- Modify: `app/src/main/java/dev/davidv/translator/Downloads.kt`, `DownloadManager.kt` (+ derleyicinin gösterdiği her kapsamlı `when`)
- Modify: `strings.xml` (en/tr): `download_ocr_quality_pack`
- Test: `app/src/test/java/dev/davidv/translator/library/text/OcrQualityPackTest.kt`, `NativeBookEngineMappingTest.kt`

**Interfaces:**
- Consumes: Task 1–2 UniFFI: `uniffi.bindings.pageLayouts`, `ocrPageLines`, `translateTextsOrdered`; mevcut `LanguageCatalog.ocrEngineReady()`, `PageLayout`, `LatinV5Models`, `BookExtractException`, `CatalogException`; `detectLanguageRobustCodeRecord` (mevcut).
- Produces (`dev.davidv.translator.library.text`):
  - `data class RawLine(val text: String, val x0: Float, val y0: Float, val x1: Float, val y1: Float, val fontSize: Float, val baseline: Float, val charX0: List<Float>, val charX1: List<Float>)` — değişmez: `charX0.size == charX1.size == text.length` (UTF-16; vekil çiftte x iki kez yazılır).
  - `data class RawBlock(val lines: List<RawLine>)`
  - `data class RawPageLayout(val pageIndex: Int, val widthPt: Float, val heightPt: Float, val imageCoverage: Float, val imagePxPerPt: Float, val blocks: List<RawBlock>)`
  - `@Serializable enum class PageOrigin { TEXT, OCR, EMPTY }`
  - `@Serializable data class TextLine(val text: String, val rect: PdfRect, val fontSize: Float, val baseline: Float, val blockIndex: Int, val charX0: List<Float>, val charX1: List<Float>)`
  - `@Serializable data class PageText(val pageIndex: Int, val origin: PageOrigin, val lines: List<TextLine>, val furniture: List<TextLine>, val geometryTrusted: Boolean = true, val ocrModel: String? = null)` — `ocrModel`: `"latin-v5"` veya `"default"`.
  - `data class OcrTextLine(val text: String, val left: Float, val top: Float, val right: Float, val bottom: Float, val confidence: Float)` (piksel)
  - `data class OcrModelPaths(val detector: String, val recognizer: String, val keys: String)`
  - `enum class MissingPackKind { TRANSLATION, OCR }`; `class MissingPackException(val kind: MissingPackKind, val sourceLanguage: String?) : Exception()`; `class PageExtractionException(message: String, cause: Throwable? = null) : Exception(message, cause)`; `class TranslationFailedException(message: String, cause: Throwable? = null) : Exception(message, cause)`
  - `interface BookEngine { fun pageLayouts(file: File, indices: List<Int>): List<RawPageLayout>; fun ocrReady(): Boolean; fun ocrLines(bitmap: Bitmap, languageCode: String?, models: OcrModelPaths?): List<OcrTextLine>; fun detectLanguage(text: String): String?; fun canTranslate(from: String, to: String): Boolean; fun translateOrdered(from: String, to: String, texts: List<String>): List<String>; fun modelVersion(): String }` — engelleyen çağrılar; çağıran IO'da çalıştırır. Hata eşlemesi: `BookExtractException` → `PageExtractionException`; `CatalogException.MissingAsset` (çeviri) → `MissingPackException(TRANSLATION, from)`, (OCR) → `MissingPackException(OCR, languageCode)`; diğerleri → `PageExtractionException` (OCR) / `TranslationFailedException` (çeviri).
  - `class NativeBookEngine(private val catalog: () -> LanguageCatalog) : BookEngine` — `detectLanguage` aday listesi `catalog().languageList` (yalnız kurulu diller değil; Türkçe kitap `tr` döner). `modelVersion()` = `catalog().generatedAt.toString()`. `ocrLines` `NativeBitmap.lockPixels`/`unlockPixels` (try/finally); kilit 0 dönerse `PageExtractionException`.
  - `internal fun PageLayout.toRaw(): RawPageLayout`, `internal fun expandScalarPositions(text: String, scalar: List<Float>): List<Float>`
  - `LanguageCatalog`: `fun translateTextsOrdered(from: String, to: String, texts: List<String>): List<String>`, `fun ocrPageLines(pixelsAddr: Long, width: Int, height: Int, languageCode: String?, models: LatinV5Models?): List<OcrLine>` (`ocrReady()` mevcut `ocrEngineReady()`'yi kullanır)
  - `object OcrQualityPack { const val PACK_ID = "ocr-ppocr-latin"; const val DETECTOR_PACK_ID = "ocr-ppocr-detector"; const val RECOGNIZER_NAME = "latin_PP-OCRv5_mobile_rec_infer_int8.mnn"; const val KEYS_NAME = "latin_PP-OCRv5_keys.txt"; val LANGUAGES = setOf("tr", "az"); fun files(indexJson: String): List<CatalogFileEntry>; fun models(indexJson: String, baseDir: File): OcrModelPaths? }` — `files` bu iki adı `PACK_ID` girdisinden döner (yoksa boş). `models`: dedektör = `DETECTOR_PACK_ID` içinde `role == "detector"` dosyalarından en yüksek `priority` olup diskte bulunan; tanıyıcı ve anahtar dosyası diskte ve boyutu `sizeBytes`'e eşit; biri eksikse `null`.
  - `DownloadId.OcrQuality` (`data object`), `DownloadRequest.OcrQuality` (`data object`, `id = DownloadId.OcrQuality`). `DownloadManager.execute` bu isteği `installOcrQuality(run)` ile yürütür: `OcrQualityPack.files(catalogRepository.currentIndexJson())` boşsa hata; her dosya `installer.downloadFile(url, File(baseDir, installPath))`, ardından boyut kontrolü (uyuşmazsa dosya silinir, hata). İlerleme toplam `sizeBytes` üzerinden yayınlanır.

- [ ] **Step 1: Failing tests** `OcrQualityPackTest` (gerçek `app/src/main/assets/index_v7.json` metni test kaynağından okunur, `tmp` dizinine sahte dosyalar):
  - `filesListsV5RecognizerAndKeys` — iki dosya, URL'ler `https://offline-translator.davidv.dev/ocr/1/PP-OCRv5/…`, `installPath` `ppocr/PP-OCRv5/…`.
  - `modelsNullWhenRecognizerMissing`.
  - `modelsPickHighestPriorityDetectorPresent` — diskte v5 det ve v6 tiny det (priority 2) → `detector` v6 tiny yolu; yalnız v5 det varsa o.
  - `modelsNullWhenSizeMismatch` — tanıyıcı 10 bayt.
- [ ] **Step 2: Failing tests** `NativeBookEngineMappingTest`:
  - `scalarPositionsExpandedForSurrogatePairs` — `"a😀b"`, skaler x `[1,2,3]` → `[1,2,2,3]`.
  - `layoutMappedToRawWithAlignedArrays` — elle kurulan `PageLayout` → `RawPageLayout` alanları birebir; `charX0.size == text.length`.
- [ ] **Step 3:** Uygula. Metin: `download_ocr_quality_pack` = "Turkish OCR quality pack" / "Türkçe OCR kalite paketi" (indirme bildirimi/durum etiketi).
- [ ] **Step 4:** `$S/ktlint` dokunulan dosyalarda 0 hata.
- [ ] **Step 5: Commit** `feat(library): native book engine adapter and Turkish OCR quality pack download`

### Task 4: TextNormalizer

**Files:**
- Create: `app/src/main/java/dev/davidv/translator/library/text/TextNormalizer.kt`
- Test: `app/src/test/java/dev/davidv/translator/library/text/TextNormalizerTest.kt` (saf JVM)

**Interfaces:**
- Consumes: `RawLine` (Task 3).
- Produces:
  - `object TextNormalizer { fun normalizeLine(line: RawLine, bookLanguage: String?): RawLine?; fun joinKind(previous: String, next: String): LineJoin; fun isRtl(text: String): Boolean }` — `normalizeLine` sonucu boşsa `null`; `charX` değişmezi her düzenlemede korunur.
  - `enum class LineJoin { DROP_HYPHEN, KEEP_HYPHEN, SPACE }`

Kurallar (sırayla): (1) görsel→mantıksal RTL: güçlü yönlü karakterlerin ≥ %50'si R/AL ise ve `charX0` azalmayan ise (görsel sıra) karakter dizisi tersine çevrilir, sonra her ardışık LTR/rakam koşusu kendi içinde yeniden düzeltilir; `charX` dizileri aynı permütasyonla taşınır. (2) U+FFFD ve satır ortası U+00AD silinir. (3) `bookLanguage == "tr"` ise `Ġ→İ`, `ġ→ş`, `Ģ→Ş`. (4) Tırnak: `‘ ’ ‚ ‛ ′` → `'`, `“ ” „ ‟ ″` → `"`; `« »` korunur. (5) NFC: taban + birleşen işaret koşusu tek karaktere iner; x'i koşunun min x0 / max x1'i. (6) Baş/son boşluk kırpılır. `joinKind`: önceki satır `harf + "-"` veya `harf + U+00AD` ile bitiyor ve sonraki küçük harfle (`Character.isLowerCase`) başlıyorsa `DROP_HYPHEN`; harf + `-` ile bitip sonraki büyük harf/rakamla başlıyorsa `KEEP_HYPHEN`; boşluk + `-` ile bitiyorsa (`" -"`) `SPACE`; U+00AD ile bitiyorsa her durumda `DROP_HYPHEN`; diğer her şey `SPACE`.

- [ ] **Step 1: Failing tests**:
  - `nfcComposesAndMergesPositions` — `"şehir"`, x0 `[0,0,10,20,30,40]` → metin `"şehir"`, `charX0 == [0,10,20,30,40]`.
  - `replacementCharacterDropped` — `"ab�c"` → `"abc"`, dizi uzunluğu 3.
  - `turkishGlyphRepairOnlyForTurkishBooks` — `"ĠSTANBUL ġiir Ģeker"` tr → `"İSTANBUL şiir Şeker"`; en → değişmez.
  - `quotesUnified` — `"“Evet” dedi, ‘hayır’."` → `"\"Evet\" dedi, 'hayır'."`; `"«Söz»"` değişmez.
  - `visualRtlLineReversedToLogical` — görsel sırada `"םולש 12"` (x artan) → `"12 שלום"` değil, mantıksal `"שלום 12"`'nin depolama sırası: beklenen dize `"שלום 12"`; `charX0` yeni sırada azalan (RTL harfler için).
  - `logicalRtlLineUntouched` — x azalan RTL satır → metin değişmez.
  - `blankLineIsNull` — `"  � "` → `null`.
  - `joinKinds` — `("büyük ev-", "lerde")` → `DROP_HYPHEN`; `("Ali-", "Veli")` → `KEEP_HYPHEN`; `("sayfa -", "devam")` → `SPACE`; `("1914-", "1918")` → `KEEP_HYPHEN`; `("kel­", "Ime")` → `DROP_HYPHEN`; `("son.", "Yeni")` → `SPACE`.
- [ ] **Step 2:** Uygula.
- [ ] **Step 3:** ktlint 0 hata.
- [ ] **Step 4: Commit** `feat(library): line text normalization with RTL order, Turkish glyph repair and hyphen rules`

### Task 5: Sayfa süsleri, üst simgeler, OCR sütunları ve OCR düzeni

**Files:**
- Create: `app/src/main/java/dev/davidv/translator/library/text/PageFurniture.kt`
- Create: `app/src/main/java/dev/davidv/translator/library/text/OcrLayout.kt` (`SpreadSplitter`, `OcrLayout`)
- Test: `app/src/test/java/dev/davidv/translator/library/text/PageFurnitureTest.kt`, `OcrLayoutTest.kt`

**Interfaces:**
- Consumes: `RawPageLayout`, `RawLine`, `TextLine`, `OcrTextLine`, `PageOrigin` (Task 3), `TextNormalizer.normalizeLine` (Task 4).
- Produces:
  - `data class ClassifiedPage(val body: List<TextLine>, val furniture: List<TextLine>)`
  - `object PageFurniture { fun classify(page: RawPageLayout, neighbors: List<RawPageLayout>, origin: PageOrigin, bookLanguage: String?): ClassifiedPage }` — her satırı `normalizeLine`'dan geçirir; `TextLine.blockIndex` kaynak blok sırası; `rect = PdfRect(x0, y0, x1, y1)`.
  - `object SpreadSplitter { fun split(lines: List<OcrTextLine>, imageWidthPx: Int, imageHeightPx: Int, rtl: Boolean): List<List<OcrTextLine>> }` — 1 veya 2 sütun, her biri okuma sırasında.
  - `object OcrLayout { fun toRawLayout(pageIndex: Int, lines: List<OcrTextLine>, imageWidthPx: Int, imageHeightPx: Int, pageWidthPt: Float, pageHeightPt: Float, rtl: Boolean): RawPageLayout }` — piksel → pt; karakter x'leri satır genişliğine eşit aralıkla dağıtılır; `fontSize` = satır yüksekliği (pt) × 0.8; `imageCoverage = 1f`.

Varsayılan eşikler (spec bunları uygulayıcıya bırakır; değişirse testteki değerle birlikte DECISIONS'a yazılır):
- Süs bölgesi: satır merkezi sayfanın üst veya alt %8'inde.
- Sayfa numarası: bölgedeki satır `^[\s\-–—]*(\d{1,4}|[ivxlcdmIVXLCDM]{1,7})[\s\-–—]*$`.
- Yinelenen başlık/altbilgi: bölgedeki ≤ 60 karakterlik satırın rakamsız, küçük harfli, boşluk sıkıştırılmış hali komşu sayfalardan birinin bölgesinde de varsa.
- Üst simge: `fontSize < 0.7 × sayfa gövde medyanı`, metin ≤ 4 karakter ve `[\d*†‡]+`, tabanı dikeyde çakışan bir gövde satırının tabanından en az `0.25 × medyan` yukarıda.
- OCR kenar numarası (yalnız `OCR`): metin `^\d{1,4}$` ve yatay aralığı, aynı sütunun ≥ 10 karakterli gövde satırlarının `[p10(x0), p90(x1)]` aralığıyla çakışmıyor.
- Cilt boşluğu: yalnız `imageWidthPx / imageHeightPx ≥ 1.2`; aday x ∈ `[0.4W, 0.6W]` (W/100 adım), o x'i kesen satır sayısı en az olan; bu sayı ≤ `max(1, satırların %5'i)` ve iki yanda ≥ 3 satır varsa bölünür; kesen satırlar merkezine göre atanır. Okuma sırası: sol sonra sağ; `rtl = true` ise sağ sonra sol. Sütun içinde satırlar y merkezine göre; merkezleri `0.5 × medyan yükseklik` içinde olanlar aynı sıra, sıra içinde x (rtl'de azalan).
- OCR paragraf: ardışık satırlar arası dikey boşluk > `1.5 × medyan satır yüksekliği` veya satır başı girintisi > `1.5 × medyan karakter genişliği` → yeni blok.

- [ ] **Step 1: Failing tests** `PageFurnitureTest`:
  - `pageNumberInFooterIsFurniture` — alt %8'de `"- 12 -"` ve `"xiv"` → furniture; gövde değişmez.
  - `numberInsideBodyIsNotFurniture` — sayfa ortasında `"12"` → gövde.
  - `repeatedRunningHeaderIsFurniture` — üstte `"BÖLÜM 3 KARANLIK 41"`, komşu sayfada `"BÖLÜM 3 KARANLIK 43"` → furniture; komşuda yoksa gövde.
  - `footnoteSuperscriptSeparated` — 12pt satır tabanı 300, 6pt `"3"` tabanı 296 ve dikeyde çakışık → `"3"` furniture.
  - `ocrMarginVerseNumberIsFurniture` — sütun gövdesi x 100–400, `"25"` x 40–60 → furniture; x 200–220 → gövde.
  - `bodyLinesKeepBlockIndexAndOrder`.
- [ ] **Step 2: Failing tests** `OcrLayoutTest`:
  - `spreadSplitAtGutterLeftThenRight` — 1600×1000 px, sol sütun 10 satır x 100–700, sağ sütun 10 satır x 900–1500 → 2 grup, ilk grup sol, her grup y'ye göre sıralı.
  - `rtlSpreadReadsRightColumnFirst`.
  - `portraitPageNeverSplit` — 1000×1400 px iki sütunlu bile olsa → 1 grup.
  - `singleColumnSpreadNotSplit` — geniş görüntü, satırlar 200–1400 arası merkezi kesiyor → 1 grup.
  - `sameRowOrderedByX` — aynı y'de iki parça → x sırası.
  - `toRawLayoutConvertsPixelsToPoints` — 1190 px genişlik, sayfa 595 pt → kutu `(200,100,600,140)` px → `(100,50,300,70)` pt; `charX0.size == text.length`, ilk/son x satır kenarlarında.
  - `paragraphBreakOnLargeGap` — boşluk 3× medyan → iki blok.
- [ ] **Step 3:** Uygula.
- [ ] **Step 4:** ktlint 0 hata.
- [ ] **Step 5: Commit** `feat(library): page furniture, footnote markers, spread split and OCR layout`

### Task 6: Segmenter

**Files:**
- Create: `app/src/main/java/dev/davidv/translator/library/text/Segmenter.kt`
- Test: `app/src/test/java/dev/davidv/translator/library/text/SegmenterTest.kt`

**Interfaces:**
- Consumes: `PageText`, `TextLine` (Task 3), `TextNormalizer.joinKind`, `LineJoin` (Task 4), `PdfRect`.
- Produces:
  - `data class PageSpan(val pageIndex: Int, val rects: List<PdfRect>)`
  - `data class Segment(val id: String, val pageIndex: Int, val index: Int, val text: String, val paragraphIndex: Int, val pageSpans: List<PageSpan>)` — `id = "p$pageIndex:s$index"`; `pageIndex` cümlenin başladığı sayfa; `index` o sayfada başlayan cümleler arasındaki sıra; `paragraphIndex` bir hesap içinde paragraf sırası (panel ardışık değer değişiminde paragraf boşluğu koyar).
  - `object Segmenter { fun paneSegments(window: List<PageText>, pageIndex: Int, locale: Locale): List<Segment> }` — `window` artan, ardışık sayfalar (`pageIndex-2 .. pageIndex+1`, kitap sınırında eksik olabilir); dönen liste `pageSpans`'ından biri `pageIndex`'te olan segmentler, okuma sırasında.

Algoritma: Her `PageText.lines` `blockIndex`'e göre bloklara (paragraf adaylarına) ayrılır; furniture katılmaz. Paragraf metni satırlar `joinKind` ile birleştirilerek kurulur ve her karakter için `(sayfa, satır, satır içi indeks)` eşlemi tutulur (eklenen boşluk eşlemsiz). Blok birleştirme (sayfa sınırı dahil): önceki blok terminal noktalamayla (`. ! ? … :` ve ardından gelebilecek `" ' » ) ]`) bitmiyorsa ve sonraki blok küçük harfle, `^\d+,` ile veya `^\d+\s?\)` ile başlıyorsa iki blok tek paragraftır. Cümle bölme: `BreakIterator.getSentenceInstance(locale)`; ardından düzeltmeler: (a) sınırdan önceki son sözcük kısaltma listesindeyse (`tr`: Dr. Prof. Doç. Yrd. Av. Alb. vb. vs. bkz. Bkz. s. sf. No. Hz. M.Ö. M.S.; `en`: Mr. Mrs. Ms. Dr. Prof. St. Jr. Sr. e.g. i.e. etc. vs. cf. Fig. No. p. pp.; her dilde tek büyük harf + nokta) birleştir; (b) sınır kapanış tırnağı/parantezinden sonra ve sonraki parça küçük harfle başlıyorsa birleştir. Baş/son boşluk segment metninden kırpılır, eşlem buna göre kaydırılır. Kutular: eşlemde aynı satıra düşen ardışık karakter koşusu için `PdfRect(charX0[ilk], line.rect.top, charX1[son], line.rect.bottom)`; RTL'de `left = min`, `right = max`. Numaralandırma: `window[0]` bağlam sayfasıdır; onun segmentleri yalnız `window[1]`'in ilk bloğunun devam olup olmadığını belirlemek için kullanılır. Her sayfanın ilk paragrafı önceki sayfadan devam ediyorsa o sayfada başlamış sayılmaz.

- [ ] **Step 1: Failing tests** (yardımcı: satır başına eşit aralıklı `charX` üreten `pageText(pageIndex, vararg blocks: List<String>)`):
  - `splitsSentencesWithinParagraph` — `"Bir. İki? Üç!"` → 3 segment, id `p0:s0..s2`.
  - `turkishAbbreviationsDoNotSplit` — `"Dr. Ahmet geldi. Bkz. sayfa 5."` (tr) → `["Dr. Ahmet geldi.", "Bkz. sayfa 5."]`.
  - `englishAbbreviationsDoNotSplit` — `"Mr. Smith left, e.g. early. Then he slept."` → 2 segment.
  - `closingQuoteFollowedByLowercaseNotSplit` — `"\"Gel mi?\" dedi ve gitti."` → 1 segment.
  - `hyphenatedLineEndJoined` — satırlar `"büyük ev-"`, `"lerde oturdu."` → `"büyük evlerde oturdu."`; kutular iki satırda birer tane.
  - `blockWithoutTerminalPunctuationMergesWithLowercaseNext` — blok 1 `"Yağmur yağarken"`, blok 2 `"eve döndük."` → 1 segment.
  - `numberedVerseContinuationMerges` — blok 2 `"12, ve sonra"` → birleşir.
  - `sentenceCrossingPageHasTwoSpans` — sayfa 3 sonu `"Yaşlı adam köprüye"`, sayfa 4 başı `"yürüdü. Kimse yoktu."` → `paneSegments(window 2..4, 3)`'te son segment `p3:sN`, `pageSpans` sayfa 3 ve 4; `paneSegments(window 2..5, 4)` aynı id'li segmenti ilk sırada içerir, ardından `"Kimse yoktu."` `p4:s0`.
  - `idsStableAcrossWindows` — sayfa 2'nin segment id'leri `window 1..3` ve `window 0..3` hesaplarında aynı.
  - `furnitureExcluded` — furniture satırları segment metnine girmez.
  - `rectsFollowCharacterPositions` — `"Ab. Cd."` tek satır, x 0..70 → ikinci segment kutusu `left == charX0[4]`, `right == charX1[6]`.
  - `emptyPageGivesNoSegments`.
- [ ] **Step 2:** Uygula.
- [ ] **Step 3:** ktlint 0 hata.
- [ ] **Step 4: Commit** `feat(library): paragraph and sentence segmentation with cross-page sentences and boxes`

### Task 7: Room v2 ve göç testi

**Files:**
- Create: `app/src/main/java/dev/davidv/translator/library/data/BookTextEntities.kt`
- Create: `app/src/main/java/dev/davidv/translator/library/data/BookTextDaos.kt`
- Modify: `app/src/main/java/dev/davidv/translator/library/data/OkumaHaneDatabase.kt` (`version = 2`, `autoMigrations = [AutoMigration(from = 1, to = 2)]`, üç yeni varlık ve DAO)
- Create: `app/schemas/dev.davidv.translator.library.data.OkumaHaneDatabase/2.json` (Room üretir; CI artifact'inden alınıp commit edilir)
- Modify (gerekirse): `app/build.gradle.kts` (`sourceSets["androidTest"].assets.srcDir("$projectDir/schemas")` — Room eklentisi bunu zaten sağlamıyorsa)
- Test: `app/src/test/java/dev/davidv/translator/library/data/BookTextDaosTest.kt` (Robolectric, in-memory)
- Test: `app/src/androidTest/java/dev/davidv/translator/library/data/OkumaHaneMigrationTest.kt`

**Interfaces:**
- Produces:
  - `@Entity(tableName = "book_settings", foreignKeys = [ForeignKey(BookEntity::class, ["id"], ["bookId"], onDelete = CASCADE)]) data class BookSettingsEntity(@PrimaryKey val bookId: String, val sourceLanguage: String?, val translate: Boolean, val viewMode: String?)`
  - `@Entity(tableName = "page_texts", primaryKeys = ["bookId", "pageIndex"], foreignKeys = [… CASCADE]) data class PageTextEntity(val bookId: String, val pageIndex: Int, val origin: String, val json: String, val extractorVersion: String)`
  - `@Entity(tableName = "segment_translations", primaryKeys = ["bookId", "pageIndex", "segmentIndex", "sourceHash", "pair", "modelVersion"], foreignKeys = [… CASCADE]) data class SegmentTranslationEntity(val bookId: String, val pageIndex: Int, val segmentIndex: Int, val sourceHash: String, val pair: String, val modelVersion: String, val text: String)` — `pair = "$from>$to"`.
  - `BookSettingsDao`: `suspend fun get(bookId: String): BookSettingsEntity?`, `fun observe(bookId: String): Flow<BookSettingsEntity?>`, `@Upsert suspend fun upsert(settings: BookSettingsEntity)`
  - `PageTextDao`: `suspend fun get(bookId: String, pageIndex: Int): PageTextEntity?`, `@Upsert suspend fun upsert(page: PageTextEntity)`
  - `SegmentTranslationDao`: `suspend fun find(bookId: String, pageIndex: Int, pair: String, modelVersion: String): List<SegmentTranslationEntity>`, `@Upsert suspend fun upsertAll(rows: List<SegmentTranslationEntity>)`
  - `OkumaHaneDatabase`: `abstract fun bookSettingsDao()`, `pageTextDao()`, `segmentTranslationDao()`.

- [ ] **Step 1: Ön koşul.** `app/schemas/dev.davidv.translator.library.data.OkumaHaneDatabase/1.json` mevcut ve `version: 1`. Yoksa görev BLOCKED raporlanır (ayrı CI düzeltmesi bekleniyor).
- [ ] **Step 2: Failing tests** `BookTextDaosTest`:
  - `settingsUpsertAndObserve` — `observe` önce `null`, upsert sonrası değer, ikinci upsert değiştirir.
  - `pageTextRoundTrip`.
  - `translationsFoundOnlyForSamePairAndModel` — `en>tr`/`v1` yazılır; `find(..., "en>tr", "v2")` boş.
  - `deletingBookCascadesTextTables` — kitap silinince üç tablo da boş.
- [ ] **Step 3: Failing test** `OkumaHaneMigrationTest` (`MigrationTestHelper(InstrumentationRegistry.getInstrumentation(), OkumaHaneDatabase::class.java)`):
  - `migrates1To2KeepingLibraryData` — v1'de SQL ile 1 kitap, 1 konum (`segmentId = 'p2:s1'`), 1 yer imi; `runMigrationsAndValidate(name, 2, true)`; satırlar korunur; `book_settings`, `page_texts`, `segment_translations` var ve boş; göç edilmiş DB Room ile açılıp kitap silindiğinde yeni tablolara yazılan satırlar da silinir.
- [ ] **Step 4:** Varlıklar, DAO'lar, veritabanı.
- [ ] **Step 5:** ktlint 0 hata. Commit sonrası Task 14 CI'ında `2.json` üretilmiş olur; CI artifact'inden (`app/schemas`) alınıp ayrı commit'le eklenir (Task 14 Step 3).
- [ ] **Step 6: Commit** `feat(library): Room v2 tables for book settings, page texts and translation cache`

### Task 8: Sayfa geometrisi uyumu, ağır iş kuyruğu ve PageTextSource

**Files:**
- Create: `app/src/main/java/dev/davidv/translator/library/text/PageGeometry.kt`
- Create: `app/src/main/java/dev/davidv/translator/library/translate/HeavyWorkQueue.kt`
- Create: `app/src/main/java/dev/davidv/translator/library/text/PageTextSource.kt`
- Create: `tools/make_geometry_test_pdf.py` (reportlab + pypdf), `app/src/androidTest/assets/library/geometry.pdf`
- Test: `app/src/test/java/dev/davidv/translator/library/text/PageGeometryTest.kt`, `app/src/test/java/dev/davidv/translator/library/translate/HeavyWorkQueueTest.kt`, `app/src/test/java/dev/davidv/translator/library/text/PageTextSourceTest.kt` (Robolectric, in-memory DB, `FakeBookEngine`)
- Test: `app/src/androidTest/java/dev/davidv/translator/library/text/PageGeometryInstrumentedTest.kt`
- Create: `app/src/test/java/dev/davidv/translator/library/text/FakeBookEngine.kt` (sonraki görevler de kullanır)

**Interfaces:**
- Consumes: Task 3 türleri ve `BookEngine`, Task 5 `PageFurniture`, `OcrLayout`, Task 7 `PageTextDao`, M1 `PdfPageSize`.
- Produces:
  - `data class PageTransform(val scaleX: Float, val scaleY: Float)`; `data class PixelSize(val width: Int, val height: Int)`
  - `object PageGeometry { const val MIN_OCR_DPI = 200f; const val MAX_OCR_LONG_EDGE_PX = 2600; const val SIZE_TOLERANCE = 0.005f; fun reconcile(layoutWidthPt: Float, layoutHeightPt: Float, renderer: PdfPageSize): PageTransform?; fun ocrRenderSize(size: PdfPageSize, imagePxPerPt: Float): PixelSize }` — `reconcile`: iki boyut da tolerans içindeyse `(1,1)`; en/boy oranı ters (yönelim farkı) ise `null` (kutular güvenilmez); aksi halde `renderer / layout` ölçekleri. `ocrRenderSize`: `pxPerPt = max(imagePxPerPt, MIN_OCR_DPI / 72)`, uzun kenar `MAX_OCR_LONG_EDGE_PX`'i aşarsa orantılı küçültülür, `roundToInt`.
  - `class HeavyWorkQueue(scope: CoroutineScope, dispatcher: CoroutineDispatcher = Dispatchers.IO) { suspend fun <T> run(priority: Int, block: suspend () -> T): T }` — tek işçi; küçük `priority` önce, eşitlerde FIFO; başlamadan iptal edilen iş kuyruktan çıkar; aynı anda en fazla bir blok çalışır; blok istisnası çağırana iletilir.
  - `class PageTextSource(private val bookId: String, private val bookFile: File, private val rendererSizes: List<PdfPageSize>, private val engine: BookEngine, private val dao: PageTextDao, private val queue: HeavyWorkQueue, private val render: suspend (pageIndex: Int, widthPx: Int) -> Bitmap, private val ocrModels: () -> OcrModelPaths?, private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO) { suspend fun pageText(pageIndex: Int, bookLanguage: String?, priority: Int): PageText }`
  - `const val MIN_BODY_LETTERS = 20`; `extractorVersion` değerleri: `"text-1"`, `"ocr-1-latin-v5"`, `"ocr-1-default"`, `"empty-1"`.
  - test: `class FakeBookEngine : BookEngine` — `layouts: MutableMap<Int, RawPageLayout>`, `ocrResult: (Int) -> List<OcrTextLine>`, `ocrReady`, `pairs: Set<Pair<String,String>>`, `translate: (String) -> String`, `translateCalls: MutableList<List<String>>`, `ocrCalls: MutableList<Pair<String?, OcrModelPaths?>>`, `detect: (String) -> String?`, `failTranslationWith: Exception?`, isteğe bağlı `CompletableDeferred` kapısı (`translationGate`) ile beklemeli çeviri.

Akış (`pageText`): (1) DB'de kayıt varsa ve `extractorVersion` beklenenle uyuşuyorsa JSON'dan döner. OCR kaydı için beklenen sürüm: `bookLanguage ∈ OcrQualityPack.LANGUAGES` ve `ocrModels() != null` ise `"ocr-1-latin-v5"`, aksi halde `"ocr-1-default"`. (2) `engine.pageLayouts(bookFile, [p-2..p+2] ∩ geçerli)` IO'da. (3) `PageFurniture.classify(...)`; gövdedeki harf sayısı ≥ `MIN_BODY_LETTERS` → `TEXT`; geometri `reconcile(...)` ile ölçeklenir, `null` ise `geometryTrusted = false` ve `Log.w`. (4) Değilse ve `imageCoverage ≥ 0.5` → OCR: `engine.ocrReady()` yanlışsa `MissingPackException(OCR, bookLanguage)`; `queue.run(priority) { render(p, size.width) → engine.ocrLines(bitmap, bookLanguage, v5 ise ocrModels()) }`, bitmap `finally` içinde `recycle`; satırlar `SpreadSplitter` + `OcrLayout.toRawLayout` + `PageFurniture.classify(origin = OCR)`; `ocrModel` alanı doldurulur. (5) Aksi halde `EMPTY` (furniture görünür kalır). (6) Sonuç JSON (`Json { ignoreUnknownKeys = true }`) olarak upsert; yazım `SQLiteException` verirse loglanır ve sonuç yine döner.

- [ ] **Step 1: Failing tests** `PageGeometryTest`:
  - `identityWithinTolerance` — 595×842 vs 595.5×842 → `(1,1)`.
  - `scaledWhenSizesDiffer` — 500×700 vs 595×842 → `(1.19, 1.2029)` (±0.001).
  - `swappedOrientationUntrusted` — 842×595 vs 595×842 → `null`.
  - `ocrRenderSizeUsesNativeResolutionCapped` — A4, `300/72` → `(1837, 2600)`.
  - `ocrRenderSizeHasMinimumDpi` — A4, `100/72` → `(1653, 2339)`.
- [ ] **Step 2: Failing tests** `HeavyWorkQueueTest` (`StandardTestDispatcher`):
  - `runsOneAtATime` — 5 eşzamanlı iş, eşzamanlılık sayacı en fazla 1.
  - `lowerPriorityValueRunsFirst` — biri çalışırken 2, 0, 1 öncelikli işler eklenir → sıra 0, 1, 2.
  - `cancelledBeforeStartNeverRuns`.
  - `exceptionPropagatesAndQueueContinues`.
- [ ] **Step 3: Failing tests** `PageTextSourceTest`:
  - `textPageExtractedAndCached` — ikinci çağrıda `pageLayouts` çağrılmaz.
  - `watermarkOnlyScannedPageUsesOcr` — gövde `"TASLAK"` (6 harf), `imageCoverage = 0.9` → `origin == OCR`, OCR çağrıldı.
  - `blankPageIsEmptyAndSkipsOcr` — metin yok, `imageCoverage = 0.1` → `EMPTY`, OCR çağrılmadı.
  - `scannedPageWithoutOcrPackThrowsMissing` — `ocrReady = false` → `MissingPackException(OCR, "tr")`.
  - `turkishScanUsesLatinV5WhenInstalled` — `bookLanguage = "tr"`, `ocrModels()` dolu → `ocrCalls.last().second != null`, `ocrModel == "latin-v5"`.
  - `cachedDefaultOcrRedoneWhenQualityPackArrives` — önce `ocrModels() = null` ile kaydedilir; sonra dolu → yeniden OCR.
  - `ocrRenderWidthCapped` — 2384×3370 pt, `imagePxPerPt = 300/72` → `render` genişliği ≤ 1840 ve uzun kenar ≤ 2600.
  - `mismatchedRendererSizeScalesRects` — layout 500×700, renderer 595×842 → satır kutusu ölçekli; yönelim ters → `geometryTrusted == false`.
  - `extractionErrorSurfaces` — `pageLayouts` `PageExtractionException` atar → çağırana aynı istisna.
- [ ] **Step 4: Fixture.** `tools/make_geometry_test_pdf.py` (`Usage: python3 tools/make_geometry_test_pdf.py [output]`, `Requires: pip install reportlab pypdf`): sayfa 1 612×792, CropBox `[36 72 576 720]`, Helvetica 24pt `"GEOMETRY ONE"` (100, 600); sayfa 2 595×842, `/Rotate 90`, `"GEOMETRY TWO"` (100, 700). Çıktı `app/src/androidTest/assets/library/geometry.pdf`; betik ve çıktı commit edilir.
- [ ] **Step 5: Failing test** `PageGeometryInstrumentedTest` (gerçek `AndroidPdfOpener` + `NativeBookEngine({ app.catalogRepository.catalog.value })`):
  - `boxesLandOnRenderedText` — her sayfa için `reconcile` sonucu loglanır; `null` değilse "GEOMETRY" satır kutusu dönüştürülür, sayfa 1000 px genişlikte çizilir, kutu içindeki piksellerin ≥ %5'i parlaklık < 128. Sonuç `null` ise test, `PageTextSource`'un o sayfada `geometryTrusted == false` ürettiğini doğrular. Sayfa 1'de kırpma ofseti ölçekle açıklanamıyorsa (kutu metni ıskalıyorsa) görev durdurulur ve "spec kararı 4 yetersiz" olarak raporlanır.
- [ ] **Step 6:** Uygula.
- [ ] **Step 7:** ktlint 0 hata.
- [ ] **Step 8: Commit** `feat(library): page text source with text/OCR decision, geometry reconciliation and single heavy-work queue`

### Task 9: BookLanguageResolver

**Files:**
- Create: `app/src/main/java/dev/davidv/translator/library/translate/BookLanguageResolver.kt`
- Test: `app/src/test/java/dev/davidv/translator/library/translate/BookLanguageResolverTest.kt` (Robolectric, in-memory DB)

**Interfaces:**
- Consumes: `BookSettingsDao` (Task 7), `PageText`, `PageOrigin` (Task 3).
- Produces:
  - `const val TARGET_LANGUAGE_CODE = "tr"`
  - `data class BookLanguage(val code: String?, val translate: Boolean)`
  - `class BookLanguageResolver(private val dao: BookSettingsDao, private val pageText: suspend (pageIndex: Int, language: String?) -> PageText, private val detect: suspend (text: String) -> String?) { suspend fun resolve(bookId: String, pageCount: Int): BookLanguage; suspend fun setChoice(bookId: String, code: String, translate: Boolean) }`

Kurallar: Kayıtlı `book_settings.sourceLanguage` varsa yeniden algılama yok. Örnekleme: ilk 40 sayfa içinde `TEXT` olan ilk 15 sayfa; her sayfanın gövde metni ≥ 50 harfse `detect`; `null` olmayan oyların çoğunluğu; eşitlikte önce görülen. `TEXT` sayfa yoksa `pageCount / 5`, `/ 3`, `/ 2` (tekil) sayfalar `language = null` ile (OCR varsayılan motor) örneklenir. Sonuç `code == null` → `BookLanguage(null, false)` ve kayıt yazılmaz. Aksi halde `translate = code != TARGET_LANGUAGE_CODE`; `viewMode` `null` bırakılarak upsert. `setChoice` kullanıcının seçimini yazar ("Türkçe, çevirme" = `("tr", false)`), mevcut `viewMode`'u korur. `MissingPackException` örnekleme sırasında yutulmaz, çağırana iletilir.

- [ ] **Step 1: Failing tests**:
  - `majorityOfSampledTextPages` — 15 sayfa: 12 `tr`, 2 `en`, 1 `null` → `("tr", false)`, kaydedildi.
  - `englishBookTranslates` → `("en", true)`.
  - `samplesAtMostFifteenTextPages` — 100 metinli sayfa → `detect` 15 kez.
  - `shortPagesSkipped` — 40 harflik sayfalar oylamaya girmez.
  - `storedChoiceWins` — `setChoice("de", true)` sonrası `resolve` `detect` çağırmaz.
  - `scannedBookSamplesOcrPages` — tüm sayfalar `OCR` → `pageText` 20, 33, 50 (100 sayfa) ile çağrılır.
  - `undetectableBookNotStored` — tüm oylar `null` → `(null, false)`, DB boş.
  - `setChoiceKeepsViewMode`.
- [ ] **Step 2:** Uygula.
- [ ] **Step 3:** ktlint 0 hata.
- [ ] **Step 4: Commit** `feat(library): book-level source language from sampled pages with user override`

### Task 10: TranslationRepository

**Files:**
- Create: `app/src/main/java/dev/davidv/translator/library/translate/TranslationRepository.kt`
- Test: `app/src/test/java/dev/davidv/translator/library/translate/TranslationRepositoryTest.kt` (Robolectric, in-memory DB, `FakeBookEngine`)

**Interfaces:**
- Consumes: `Segment` (Task 6), `SegmentTranslationDao` (Task 7), `BookEngine`, `MissingPackException`, `TranslationFailedException` (Task 3), `HeavyWorkQueue` (Task 8), `TARGET_LANGUAGE_CODE` (Task 9).
- Produces:
  - `class TranslationRepository(private val dao: SegmentTranslationDao, private val engine: BookEngine, private val queue: HeavyWorkQueue, private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO) { suspend fun translations(bookId: String, segments: List<Segment>, sourceLanguage: String, priority: Int): List<String> }` — dönen liste `segments` ile aynı uzunluk ve sırada.
  - `internal fun sourceHash(text: String): String` — SHA-256 onaltılık ilk 16 karakter.

Kurallar: `sourceLanguage == TARGET_LANGUAGE_CODE` → `IllegalArgumentException` (çağıran Türkçe kitabı buraya göndermez). `!engine.canTranslate(source, "tr")` → `MissingPackException(TRANSLATION, source)` (motor çağrılmadan). Önbellek: segmentler `pageIndex`'e göre gruplanır, her grup için `dao.find(bookId, page, "$source>tr", engine.modelVersion())`; `(segmentIndex, sourceHash)` eşleşenler önbellekten. Eksikler tek `queue.run(priority) { engine.translateOrdered(...) }` çağrısıyla; çıktı uzunluğu farklıysa `TranslationFailedException`. Yeni satırlar `upsertAll`; yazım `SQLiteException` (ör. kitap silinmiş, FK) verirse loglanır, sonuç yine döner.

- [ ] **Step 1: Failing tests**:
  - `translatesInOrderAndCaches` — 3 segment; ikinci çağrıda motor çağrılmaz, sonuç aynı.
  - `duplicateSentencesKeepOrderAndCount` — `["Yes.", "No.", "Yes."]` → 3 sonuç, `[0] == [2]`, motora 3 girdi gider.
  - `onlyMissingSegmentsSentToEngine` — 1'i önbellekte → motora 2 girdi, sonuç sırası doğru.
  - `changedSourceTextInvalidatesEntry` — aynı `segmentIndex`, farklı metin → yeniden çevrilir.
  - `modelVersionChangeInvalidatesCache`.
  - `missingPairThrowsWithoutCallingEngine`.
  - `lengthMismatchFails` — sahte motor 2 sonuç döner → `TranslationFailedException`.
  - `engineErrorPropagates` — `failTranslationWith = TranslationFailedException("x")` → aynı mesaj.
  - `cancelledCallerLeavesNoPartialCache` — `translationGate` beklerken çağıran iptal → kapı açılınca DB'ye satır yazılmaz.
  - `bookDeletedDuringTranslationDoesNotCrash` — çeviri beklerken kitap silinir → çağrı sonuç döner, istisna yok, tablo boş.
- [ ] **Step 2:** Uygula.
- [ ] **Step 3:** ktlint 0 hata.
- [ ] **Step 4: Commit** `feat(library): cached, order-mapped page translation through the heavy-work queue`

### Task 11: BookTextViewModel ve TranslationPane

**Files:**
- Create: `app/src/main/java/dev/davidv/translator/library/translate/PaneModels.kt`
- Create: `app/src/main/java/dev/davidv/translator/library/translate/BookTextViewModel.kt`
- Create: `app/src/main/java/dev/davidv/translator/library/reader/TranslationPane.kt`
- Modify: `strings.xml` (en/tr)
- Test: `app/src/test/java/dev/davidv/translator/library/translate/BookTextViewModelTest.kt` (Robolectric, `StandardTestDispatcher`, in-memory DB, `FakeBookEngine`)
- Test: `app/src/androidTest/java/dev/davidv/translator/library/reader/TranslationPaneTest.kt` (yalnız composable, durum nesneleriyle)

**Interfaces:**
- Consumes: Task 3, 6, 7, 8, 9, 10.
- Produces:
  - `enum class ViewMode { ORIGINAL, PANE, BOTH }`
  - `enum class LoadingStage { PAGE_TEXT, OCR, TRANSLATION }`
  - `data class PaneSegment(val id: String, val source: String, val translation: String?, val paragraphIndex: Int, val pageSpans: List<PageSpan>)`
  - `sealed interface PaneState { data class Loading(val pageIndex: Int, val stage: LoadingStage); data class Ready(val pageIndex: Int, val segments: List<PaneSegment>, val translating: Boolean, val ocrQualityLow: Boolean); data class MissingPack(val pageIndex: Int, val kind: MissingPackKind, val sourceLanguage: String?); data class Failed(val pageIndex: Int, val message: String, val segments: List<PaneSegment>); data class EmptyPage(val pageIndex: Int); data object LanguageUnknown }` (hepsi `: PaneState`)
  - `data class SegmentSelection(val segmentId: String, val rectsByPage: Map<Int, List<PdfRect>>)` — yalnız `geometryTrusted` sayfaların kutuları.
  - `data class BookTextSettings(val sourceLanguage: String?, val translate: Boolean, val viewMode: ViewMode)`
  - `class BookTextViewModel(private val bookId: String, private val pageCount: Int, private val pages: PageTextSource, private val translations: TranslationRepository, private val resolver: BookLanguageResolver, private val settingsDao: BookSettingsDao, private val enqueueOcrQualityPack: () -> Unit, private val ocrQualityInstalled: () -> Boolean, private val savedStateHandle: SavedStateHandle) : ViewModel`
    - `val settings: StateFlow<BookTextSettings?>`, `val pane: StateFlow<PaneState>`, `val panePage: StateFlow<Int>`, `val selection: StateFlow<SegmentSelection?>`
    - `fun onReaderPage(pageIndex: Int)` — `panePage` buna eşitlenir, ön hazırlık yeniden planlanır.
    - `fun showPanePage(pageIndex: Int)` — yalnız sağ panel; `0..pageCount-1`'e sıkıştırılır.
    - `fun select(segmentId: String)`, `fun clearSelection()`, `fun setViewMode(mode: ViewMode)`, `fun setSourceLanguage(code: String, translate: Boolean)` (önbellekteki panel durumu sıfırlanır), `fun retry()`, `fun downloadOcrQualityPack()`
    - `companion fun factory(bookId: String, pageSizes: List<PdfPageSize>, document: () -> PdfDocumentHandle?): ViewModelProvider.Factory` — `TranslatorApplication`'dan `library`, `catalogRepository`, `downloadManager`, `filePathManager` ile `NativeBookEngine`, `HeavyWorkQueue(viewModelScope)` ve `OcrQualityPack.models(catalogRepository.currentIndexJson(), File(catalog.baseDir))` kurar.
  - `@Composable fun TranslationPane(state: PaneState, panePage: Int, readerPage: Int, pageCount: Int, selectedId: String?, onSelect: (String) -> Unit, onShowPage: (Int) -> Unit, onSync: () -> Unit, onRetry: () -> Unit, onDownloadPack: () -> Unit, onDownloadQualityPack: () -> Unit, onChooseLanguage: () -> Unit, modifier: Modifier = Modifier)`
  - Test etiketleri: `"pane-loading"`, `"pane-ready"`, `"pane-segment-$id"`, `"pane-missing-pack"`, `"pane-download-pack"`, `"pane-error"`, `"pane-retry"`, `"pane-empty"`, `"pane-language-unknown"`, `"pane-ocr-quality"`, `"pane-sync"`, `"pane-prev"`, `"pane-next"`.

Kurallar: Sayfa p için pencere `p-2..p+1`; `pageText` sırası p, p+1, p-1, p-2 (öncelik 0), sonra `Segmenter.paneSegments`. p'nin `origin == EMPTY` veya segment yoksa `EmptyPage`. `translate == false` → `Ready(translating = false)` ve çeviri çağrısı yok. Aksi halde `translations(..., priority = 0)`. Ön hazırlık p+1, p+2 aynı hesabı öncelik 1 ve 2 ile yapar (sonucu yalnız önbelleğe). `onReaderPage` çağrısı önceki planın tüm işlerini iptal eder; `pane` yalnız `pageIndex == panePage` olan sonucu yayar. Hatalar: `MissingPackException` → `MissingPack`; `PageExtractionException` → `Failed(message, emptyList())`; `TranslationFailedException` → `Failed(message, kaynak metinli segmentler)`. Dil `null` → `LanguageUnknown`. `ocrQualityLow = origin == OCR && kitap dili ∈ OcrQualityPack.LANGUAGES && !ocrQualityInstalled()`. `viewMode` varsayılanı: `translate == false` → `ORIGINAL`, aksi halde `BOTH`. `SavedStateHandle` anahtarları `"panePage"`, `"selected"` (döndürmede korunur). Panel UI: segmentler `LazyColumn`, paragraf değişiminde 12 dp boşluk; çeviri metni `TextDirection.Ltr`, kaynak metin (çeviri modunda altında küçük ve soluk, Türkçe kitapta tek metin) `TextDirection.Content`; seçili segment arka planı `MaterialTheme.colorScheme.secondaryContainer`; uzun basış menüsü "Kopyala" (`ClipboardManager`, kaynak + `\n` + çeviri) ve "Paylaş" (`Intent.ACTION_SEND`, `text/plain`, `Intent.createChooser`). `panePage != readerPage` iken "Eşitle" görünür. Altta önceki/sonraki sayfa düğmeleri ve `"Sayfa %1$d"` etiketi.

Metinler:

| key | en | tr |
|---|---|---|
| `pane_loading_text` | Preparing page text… | Sayfa metni hazırlanıyor… |
| `pane_loading_ocr` | Reading scanned page… | Taranmış sayfa okunuyor… |
| `pane_loading_translation` | Translating… | Çevriliyor… |
| `pane_empty_page` | This page has no text. | Bu sayfada metin yok. |
| `pane_missing_translation_pack` | The %1$s → Turkish translation pack isn't installed. | %1$s → Türkçe çeviri paketi yüklü değil. |
| `pane_missing_ocr_pack` | This page is scanned. Install the text recognition (OCR) pack to read it. | Bu sayfa taranmış. Okumak için metin tanıma (OCR) paketini yükleyin. |
| `pane_download_pack` | Download pack | Paketi indir |
| `pane_translation_failed` | Translation failed: %1$s | Çeviri başarısız: %1$s |
| `pane_page_text_failed` | Page text couldn't be read: %1$s | Sayfa metni okunamadı: %1$s |
| `pane_retry` | Retry | Yeniden dene |
| `pane_ocr_low_quality` | OCR quality is low. Download the quality pack for better text. | OCR kalitesi düşük. Daha iyi metin için kalite paketini indirin. |
| `pane_download_quality_pack` | Download quality pack | Kalite paketini indir |
| `pane_language_unknown` | The book's language couldn't be detected. | Kitabın dili algılanamadı. |
| `pane_choose_language` | Choose language | Dil seç |
| `pane_sync` | Sync | Eşitle |
| `pane_previous_page` | Previous page | Önceki sayfa |
| `pane_next_page` | Next page | Sonraki sayfa |
| `pane_page_label` | Page %1$d | Sayfa %1$d |
| `pane_copy` | Copy | Kopyala |
| `pane_share` | Share | Paylaş |
| `pane_copied` | Copied | Kopyalandı |

Dil adı `Language.localizedName()` ile.

- [ ] **Step 1: Failing tests** `BookTextViewModelTest`:
  - `readyWithTranslationsForVisiblePage` — en kitap, sayfa 0 → `Ready`, segment sırası ve çeviriler sahte motordan.
  - `turkishBookNeverCallsTranslation` — `translateCalls` boş, `translating == false`, `viewMode == ORIGINAL`.
  - `prefetchesNextTwoPagesAfterVisible` — sayfa 0'ın çevirisi ilk motor çağrısı; ardından 1 ve 2'nin segmentleri önbellekte.
  - `rapidPageChangesShowOnlyCurrentPage` — `translationGate` ile beklerken 0→1→…→19; kapılar açılınca son `pane` `pageIndex == 19`, hiçbir ara yayım `pageIndex != panePage` değil.
  - `missingPairShowsMissingPack`, `missingOcrShowsMissingPack`.
  - `translationErrorShowsOriginals` — `Failed`, `segments` kaynak metinli, `translation == null`.
  - `emptyPageState`, `unknownLanguageState`.
  - `panePageIndependentUntilReaderMoves` — `showPanePage(5)` sonra `onReaderPage(2)` → `panePage == 2`.
  - `selectionCarriesRectsOfAllSpans` — sayfa aşan segment seçilir → `rectsByPage` iki anahtar; `geometryTrusted == false` sayfa dışarıda.
  - `sourceLanguageChoicePersistsAndRecomputes` — `setSourceLanguage("tr", false)` → `Ready(translating = false)`, DB'de kayıt.
  - `ocrQualityLowWhenTurkishScanWithoutPack`.
  - `panePageAndSelectionRestoredFromSavedState`.
- [ ] **Step 2: Failing tests** `TranslationPaneTest`: `readyShowsSegmentsInOrder`, `tapSelectsSegment`, `missingPackButtonInvokesCallback`, `errorShowsMessageAndRetry`, `syncVisibleOnlyWhenPagesDiffer`, `longPressCopiesSourceAndTranslation` (pano içeriği), `rtlSourceUsesContentDirection` (Hebrew kaynak düğümü `LayoutDirection` RTL çizilir), `largeFontKeepsButtonsReachable` (`fontScale = 2f`).
- [ ] **Step 3:** Uygula.
- [ ] **Step 4:** ktlint 0 hata.
- [ ] **Step 5: Commit** `feat(reader): translation pane state, prefetch and pane UI with copy and share`

### Task 12: ReaderLayout — çift panel, görünüm seçici, dokun-vurgula, senkron

**Files:**
- Create: `app/src/main/java/dev/davidv/translator/library/reader/ReaderLayout.kt`
- Modify: `app/src/main/java/dev/davidv/translator/library/reader/ReaderScreen.kt` (`BookTextViewModel`, görünüm seçici ve kitap dili menüsü, `onOpenLanguageManager`)
- Modify: `app/src/main/java/dev/davidv/translator/library/reader/ZoomableDocument.kt` (`highlights: Map<Int, List<PdfRect>> = emptyMap()`, `focusRequests: Flow<FocusTarget> = emptyFlow()`; `PdfPageView`'e `highlights[pageIndex].orEmpty()`)
- Modify: `app/src/main/java/dev/davidv/translator/library/reader/ReaderGeometry.kt` (`focusScroll`)
- Modify: `app/src/main/java/dev/davidv/translator/library/reader/ReaderViewModel.kt` (`focusRequests`, `requestFocus`)
- Modify: `app/src/main/java/dev/davidv/translator/ui/screens/TranslatorApp.kt` (`ReaderScreen(..., onOpenLanguageManager = { navController.navigate("language_manager") })`)
- Modify: `strings.xml` (en/tr)
- Modify: `app/src/androidTest/java/dev/davidv/translator/library/TestPdfs.kt` (`textPages`, `scannedPage`)
- Create: `app/src/androidTest/java/dev/davidv/translator/library/ScriptedBookEngine.kt`
- Test: `app/src/test/java/dev/davidv/translator/library/reader/ReaderGeometryTest.kt` (yeni test), `ReaderViewModelTest.kt` (yeni test)
- Test: `app/src/androidTest/java/dev/davidv/translator/library/reader/ReaderLayoutTest.kt`

**Interfaces:**
- Consumes: Task 11 `BookTextViewModel`, `TranslationPane`, `ViewMode`, `SegmentSelection`; M1 `ZoomableDocument`, `PdfPageView`.
- Produces:
  - `data class FocusTarget(val pageIndex: Int, val rect: PdfRect)`; `ReaderViewModel`: `val focusRequests: Flow<FocusTarget>` (tamponlu kanal, `pageRequests` gibi), `fun requestFocus(target: FocusTarget)` (sayfa sıkıştırılır).
  - `data class FocusScroll(val itemOffsetPx: Int, val horizontalPx: Int)`; `fun focusScroll(rect: PdfRect, size: PdfPageSize, pageWidthPx: Float, viewportWidthPx: Float, viewportHeightPx: Float): FocusScroll` — `itemOffsetPx = round(rect.top × scale − viewportH / 3)` en az 0; `horizontalPx = round(rect.left × scale − (viewportW − rectW × scale) / 2)`, `[0, pageWidthPx − viewportW]`'e sıkıştırılmış.
  - `@Composable fun ReaderLayout(mode: ViewMode, original: @Composable (Modifier) -> Unit, pane: @Composable (Modifier) -> Unit, modifier: Modifier = Modifier)` — `BoxWithConstraints`; `maxWidth ≥ 840.dp || maxWidth > maxHeight` → `Row` (50/50), aksi halde `Column` (üst orijinal 55, alt panel 45); `ORIGINAL`/`PANE` tek panel tam alan. Etiketler `"reader-layout-row"`, `"reader-layout-column"`, `"reader-original"`, `"reader-pane"`.
  - `ReaderScreen(viewModel: ReaderViewModel, onBack: () -> Unit, onRemoveFromLibrary: () -> Unit, onOpenLanguageManager: () -> Unit)` — `BookTextViewModel` `Ready` durumunda `viewModel(key = "text-$bookId", factory = BookTextViewModel.factory(...))` ile; testler için `textViewModel: BookTextViewModel? = null` parametresi (verilirse fabrika kullanılmaz).
  - Etiketler: `"reader-view-mode"`, `"view-mode-ORIGINAL"`, `"view-mode-PANE"`, `"view-mode-BOTH"`, `"reader-source-language"`, `"source-language-$code"`, `"source-language-no-translate"`.
  - androidTest: `TestPdfs.textPages(context: Context, pages: List<String>, size: PdfPageSize = A4, textSizePt: Float = 16f): File` — her sayfa `StaticLayout` ile 56 pt kenar boşluklu; paragraflar `"\n\n"` ile ayrılır; gerçek metin katmanı. `TestPdfs.scannedPage(context: Context, text: String, size: PdfPageSize = A4): File` — metin 150 dpi `Bitmap`'e çizilir, sayfayı tamamen kaplayan resim olarak konur; metin katmanı yok.
  - androidTest: `class ScriptedBookEngine(private val real: BookEngine, var pairs: Set<Pair<String, String>>, var ocrReadyValue: Boolean = false) : BookEngine` — `pageLayouts`, `detectLanguage`, `ocrLines` gerçek motora; `translateOrdered` her metni `"⟦$it⟧"` yapar ve `translateCalls`'a kaydeder; `canTranslate` `pairs`'ten; `ocrReady` `ocrReadyValue`.

Bağlantılar: `currentPage` → `onReaderPage`. Panelde segmente dokunma → `select(id)`; seçim `rectsByPage` → `ZoomableDocument.highlights`; ilk kutu `requestFocus` ile sol panele kaydırılır (`focusScroll` → `scrollToItem(page, itemOffsetPx)` ve `hScroll.scrollTo(horizontalPx)`). "Eşitle" → `viewModel.requestPage(panePage)`. Sağ paneldeki önceki/sonraki → `showPanePage`; sol panel değişmez. Görünüm seçici `DropdownMenu`; `translate == false` iken `PANE` etiketi "Metin", aksi halde "Çeviri". Kitap dili menüsü: `AlertDialog` içinde `LazyColumn` (katalog dilleri, `localizedName` sıralı) + en üstte "Türkçe, çevirme". `MissingPack` "Paketi indir" → `onOpenLanguageManager`. Gece modu yalnız sol paneli etkiler.

Metinler:

| key | en | tr |
|---|---|---|
| `reader_view_mode` | View | Görünüm |
| `reader_view_original` | Original | Orijinal |
| `reader_view_translation` | Translation | Çeviri |
| `reader_view_text` | Text | Metin |
| `reader_view_both` | Both | İkisi |
| `reader_source_language` | Book language | Kitap dili |
| `reader_source_turkish_no_translate` | Turkish, don't translate | Türkçe, çevirme |

- [ ] **Step 1: Failing tests (JVM)**: `ReaderGeometryTest.focusScrollCentersRect` — A4, `pageWidthPx = 2380`, viewport 1190×800, rect `(297.5, 421, 397.5, 441)` → `FocusScroll(1417, 795)`; `focusScrollClampsAtPageStart` — rect top 10 → `itemOffsetPx == 0`, `horizontalPx ≥ 0`. `ReaderViewModelTest.requestFocusClampsPageAndEmits`.
- [ ] **Step 2: Failing tests** `ReaderLayoutTest` (gerçek repository, in-memory DB, `TestPdfs.textPages`, `ScriptedBookEngine` ile `BookTextViewModel`):
  - `tabletLandscapeShowsSideBySide` — `DeviceConfigurationOverride.ForcedSize(DpSize(1005.dp, 628.dp))` → `"reader-layout-row"`.
  - `portraitStacksPanes` — `DpSize(600.dp, 960.dp)` → `"reader-layout-column"`.
  - `viewModeSelectorSwitchesPanels` — `ORIGINAL` → `"reader-pane"` yok; `PANE` → `"reader-original"` yok; seçim yeniden açılışta korunur (DB).
  - `tapSegmentHighlightsAndScrollsLeft` — sayfa 2'deki segmente dokunma → `"highlight-2-0"` görünür ve sınırları sayfa düğümü içinde; gösterge `"3 / N"`.
  - `leftPageChangeMovesPane` — `requestPage(4)` → `"Sayfa 5"` etiketi.
  - `paneNavigationDoesNotMoveLeftAndSyncAligns` — `"pane-next"` → gösterge değişmez, `"pane-sync"` görünür; tıklayınca gösterge panel sayfasına eşit.
  - `rotationKeepsPaneAndSelection` — seçim yapılır, `ActivityScenario.recreate()` → aynı `panePage`, `"highlight-…"` yine görünür, `translateCalls` sayısı artmaz.
  - `missingPackOpensLanguageManager` — `"pane-download-pack"` → callback çağrıldı.
- [ ] **Step 3:** Uygula.
- [ ] **Step 4:** ktlint 0 hata.
- [ ] **Step 5: Commit** `feat(reader): dual-pane reader layout with view modes, tap-to-highlight and page sync`

### Task 13: Uçtan uca sentetik çok dilli PDF testleri

**Files:**
- Create: `app/src/androidTest/java/dev/davidv/translator/library/BookTextEndToEndTest.kt`

**Interfaces:**
- Consumes: tüm önceki görevler; `NativeBookEngine` (gerçek `page_layouts`), Task 12 `TestPdfs.textPages`, `TestPdfs.scannedPage`, `ScriptedBookEngine`.

Sentetik içerik (bu plan için yazılmış, kitap alıntısı değil):
- en, 2 sayfa: s1 `"The river was calm in the morning. Yes. The old man walked to the bridge and waited for his friend who"`, s2 `"had promised to come before noon. Yes. Nobody came."`
- he, 1 sayfa: `"שלום עולם. זה ספר בדיקה."`
- tr, 1 sayfa: `"Kışın İstanbul'da güneş erken batar. Çocuklar okuldan döner."`

- [ ] **Step 1: Failing tests** `BookTextEndToEndTest` (`ForcedSize(DpSize(1005.dp, 628.dp))`):
  - `englishBookShowsOrderedTranslationsSideBySide` — sayfa 1 paneli tam olarak `["⟦The river was calm in the morning.⟧", "⟦Yes.⟧", "⟦The old man walked to the bridge and waited for his friend who had promised to come before noon.⟧"]`; üçüncü segmente dokununca `"highlight-0-…"` ve `"highlight-1-…"` düğümleri var; sayfa 2 paneli `p0:s2`, `"⟦Yes.⟧"`, `"⟦Nobody came.⟧"`.
  - `hebrewBookShowsLogicalOrderRtlSource` — kitap dili `he`; `pairs` boş → `"pane-missing-pack"`; "Metin" görünümünde kaynak düğüm metni `"שלום עולם."` ile başlar.
  - `turkishBookDefaultsToOriginalAndNeverTranslates` — `"reader-pane"` yok; `PANE` seçilince `"Kışın İstanbul'da güneş erken batar."` görünür; `translateCalls` boş.
  - `scannedPageWithoutOcrPackShowsMissingPack` — `scannedPage` + `ocrReadyValue = false` → `"pane-missing-pack"`.
  - `scannedPageOcrWhenModelsInstalled` — `assumeTrue(app.catalogRepository.catalog.value.ocrEngineReady())`; gerçek OCR; panel `"river"` içerir (`scannedPage(context, "The river was calm.")`).
  - `realNativeTranslationWhenModelsInstalled` — `assumeTrue(canTranslate("es","en"))`; hedef dil enjeksiyonu yerine `NativeBookEngine.translateOrdered("es", "en", ["Sí.", "El río estaba tranquilo.", "Sí."])` → 3 boş olmayan, `[0] == [2]`.
- [ ] **Step 2:** Uygula (yalnız test kodu; üretim kodunda hata çıkarsa ilgili görevin dosyasında düzeltilir ve o görevin testleri de güncellenir).
- [ ] **Step 3:** ktlint 0 hata.
- [ ] **Step 4: Commit** `test(library): end-to-end dual-pane flows with synthetic English, Hebrew and Turkish PDFs`

### Task 14: Toplu gönderim, CI, yerel gerçek kitap turu ve belgeler

**Files:**
- Modify: `docs/PROGRESS.md`, `docs/DECISIONS.md`, `docs/TEST_PLAN.md` (M2 tablet kontrol listesi), `docs/ROADMAP.md` (M2 kutusu yalnız kanıtla), `docs/HANDOFF.md`
- Create: `app/schemas/dev.davidv.translator.library.data.OkumaHaneDatabase/2.json`

- [ ] **Step 1:** `git log origin/develop..develop` ve `git diff --stat origin/develop` gözden geçirilir; `git diff origin/develop | grep -iE 'password|BEGIN .*KEY|Test_ceviri'` boş; kişisel PDF veya kitap alıntısı yok.
- [ ] **Step 2:** `git push origin develop`; `gh run watch <id> --exit-status`. Beklenen: `build (…)` işleri yeşil (ktlint, detekt, `detektHardcodedStrings`, `testFullDebugUnitTest` dahil), `emulator-tests` kapısı yeşil (`dev.davidv.translator.library` paketi: M1 + M2 testleri).
- [ ] **Step 3:** CI artifact'inden Room `2.json` alınır, commit edilir (`build: Room schema v2`); kırmızı iş varsa superpowers:systematic-debugging ile kök neden, düzeltme commit'i, yeniden push; test silinmez veya atlanmaz.
- [ ] **Step 4: Yerel tur (Mac + `tabA9` AVD, depoya girmez).** Release APK kurulur; en→tr ve OCR modelleri `adb push` ile uygulama dizinine; 4 kitapla: Druid (tr: çeviri yok, varsayılan Orijinal, "Metin" görünümü), Odysseus (tr, Ġ/ġ onarımı, sayfa aşan cümle), İlyada (taranmış çift sayfa: v6 tiny ile "kalite düşük" notu → kalite paketi indir → v5 ile yeniden OCR, sol→sağ sütun sırası), blackmagic (en→tr, dokun-vurgula, hızlı sayfa çevirme, döndürme). `@ignore`/`assumeTrue` testleri yerel emülatörde koşturulur. Ekran görüntüleri `$S` altına.
- [ ] **Step 5:** PROGRESS'e yalnız sayılar ve bağlantılar: CI run bağlantısı ve iş sonuçları, JVM/emülatör test sayıları, Rust host test sonuçları (Task 1–2, ignored dahil), sayfa başı çıkarma/OCR/çeviri süreleri, OCR CER yalnız sayı, segment sayıları. DECISIONS'a planın uygulayıcı kararları (eşikler, `ocr_page_lines` imzası, segment numaralandırma penceresi, mac-check özellik kümesi). TEST_PLAN'a Galaxy Tab A9 M2 kontrol listesi (her madde "bekliyor"): uçak modunda en kitap çevirisi, Türkçe kitap çevrilmez, taranmış kitap OCR + kalite paketi, çift panel yatay/dikey, görünüm seçici, dokun-vurgula, Eşitle, kopyala/paylaş, kitap dili değiştirme, 4 GB'ta bellek (OCR + çeviri sırasında `dumpsys meminfo` PSS), ısınma ve pil gözlemi.
- [ ] **Step 6: Commit** `docs: M2 evidence, decisions and tablet checklist` ve push; CI yeniden yeşil.

---

## Self-review notları
- Spec kapsamı: Hedef 1 → T1; 2 → T8; 3 → T4–T5; 4 → T4/T6; 5–6 → T6; 7 → T9; 8 → T2/T10; 9 → T8/T11; 10 → T3/T11/T12; 11–12 → T11–T12; 13 → T11–T12; 14 → T5. Builder-check 1 → T2/T3/T8; 2 → T2/T10; 3 → T1; 4 → T8; 5 → T1.
- Spec'ten bilinçli ayrılmalar (spec ile çelişmez, inceltir): `ocr_lines(rgba, …, recognizer)` yerine `ocr_page_lines(catalog, pixels_addr, width, height, language_code, latin_v5)` — mevcut `lockPixels` deseni 20 MB'lık diziyi FFI'dan geçirmez; `LatinV5`/`Default` seçimi `latin_v5` parametresiyle. `PageTextSource.pageText` kitap kimliğini kurucudan alır (kitap başına örnek). `TranslationRepository` imzası segment listesi alır. `PageText`'e `geometryTrusted` ve `ocrModel` eklendi. Çift sayfa taramada RTL kitapta sütun sırası sağ→sol.
