# Mimari — başlangıç tasarımı (onay ve keşfe tabi)
Upstream: Kotlin + Compose, Rust/UniFFI/JNI, Firefox çeviri modelleri/Slimt, PaddleOCR, MNN, MuPDF/lopdf, CameraX. Mevcut DocumentSession/DocumentTranslationService çıktı dosyası üretir; ReaderController web okuma modudur. SpeechService/SpeechController/PcmAudioPlayer ses üretim/oynatımı ve ses seçimini sağlar; LiveCameraScreen ve LivePlanarOcrEngine canlı OCR altyapısıdır.
## Yeni modüller
- Library: SAF + kalıcı izin/kopyalama, Room aday; Book, Page, Segment, Translation, ReadingPosition, Bookmark, Note, AudioCache. Model sürümü, dil, kaynak dosya kimliği ve ayarlarla cache anahtarı.
- Page extraction: native PDF API'yi incele; gerekirse translator-rs değişikliği ayrı fork ve sabit commit ile. Okuma sırası ve koordinatları sakla, OCR fallback, RTL/bidi, tablolar/formüller.
- Translation repository: mevcut TranslationCoordinator/TranslationRuntime üzerinden; sınırlı öncelikli kuyruk, cancellation, retry, cache. Optional online provider ayrı adapter, default off.
- Reader: Compose uyarlanabilir paneller, segment ID senkronizasyonu, manuel/otomatik sayfa geçişi. Gerekirse 1:N/N:1 hizalama. Orijinal fiziksel PDF sayfası ile reflow metin ayrımı.
- Narration: mevcut offline TTS servisinden yararlan, segment kuyruğu, gerçek playback başlangıç/bitiş veya PCM zaman işaretleri. Media3/MediaSession ve foreground mediaPlayback service değerlendir; audio focus, hata ve process death.
- Camera: mevcut CameraX/PaddleOCR/GL takip mimarisine ekle; izinler ve offline fallback.
- UI: state-flow/ViewModel, lifecycle, erişilebilirlik, telefon/tablet ekran boyutu.
## Derleme
Mevcut .github/workflows/build.yml Ubuntu ve Docker/NDK kullanıyor. Mac'te native Linux NDK yol varsayımı var; bu nedenle CI öncelikli. İlk görevde workflow_dispatch/feature branch ve debug/dev signing ihtiyacını incele, güvenli imzalama yap. Orijinal APK'yla yan yana kurulum için ayrı applicationId ve imza; FileProvider, intent, manifest ve veri dizini etkilerini doğrula.
## Kararlar
Room, Media3 ve yeni model seçimleri öneridir; mevcut alternatifler değerlendirilmeden eklenmez. Şimdilik Android minSdk ve upstream ABI desteği korunacak; hedef cihazlara göre ölçüm yapılacak.

## Tarama ve el yazısı katmanı (TE)
Kotlin `dev.davidv.translator.library.scan`, Rust `app/src/main/bindings/src/scan/` (`scan` özelliği). Ağır iş `BookTextServices.heavyWork` kuyruğunda sayfa sayfa; tanıma `book_ocr.rs`'in Latin v5 motorunu paylaşır.

```
 Kamera (CameraX) ─┐                       ┌─ LiveQuadAnalyzer → StableQuadDetector (canlı çerçeve, otomatik çekim)
 Galeri (Picker) ──┼─ capture/ScanCaptureScreen ─┤
                   │     │ MetadataStripper (EXIF/GPS yok)
                   │     ▼
                   │  session/ScanRepository (Room: scan_sessions, scan_pages; dosyalar noBackupFilesDir/scan/<oturum>/)
                   │     │ PageOutlines (köşe + kalite) ── engine/ScanEngine → Rust scan::detect, scan::enhance
                   │     ▼
                   │  editor/PageEditorScreen (köşe, döndür, filtre, sıra, sil + geri al)
                   │     ▼
                   │  recognize/PageRecognizer ── PrintedRecognizer → scan::recognize (matbu kelime kutuları)
                   │     │                    └─ HandwritingRecognizer → scan::handwriting (+ scan::wordlist sözlüğü)
                   │     ▼ rec_N.json (tanıyıcı sürümüne bağlı)
                   │  review/ReviewScreen (işaretler, öneriler: lexicon/SuggestionEngine, UserLexicon, CorrectionMemory)
                   │     ▼
                   └─ export/ScanExporter (+ ScanExportService, ön plan bildirimi) → scan::pdf_writer
                         Görüntü / Hibrit (görünmez metin katmanı) / Metin PDF'i → kitaplık kitabı (BookOrigin=scan)
                         → okuyucu, iki panel ve anlatım mevcut yoldan (PageTextSource: metin katmanı yetkili)
```
Ortak bileşenler: `ui/components/QuadEditor.kt`, `ui/components/CameraPermissionGate.kt`, `storage/TempFileJanitor.kt`. Ayrıntılı kararlar DECISIONS'ta (Tarama Task 1–20).

## Sürüm 1.0.0 katmanları (M5–M7)
- Açılış: `library/home` (`HomeScreen`, `ContinueCard`, `QuickActions`, `StartRoute`). Uygulama kitaplıkla açılır; çevirmen "Çevir" sekmesindedir. Dil paketi yoksa yalnız "Çevir" sekmesi kurulumu ister.
- Okuyucu: içindekiler `library/reader/TocSheet` + `library/text/ChapterIndex` (PDF anahattı, yoksa sayfa aralıkları); kitapta arama `BookSearch`.
- Hatalar: `errors/UserErrors` (Türkçe hata kataloğu, eylemli) ve `ErrorView`. Ham istisna metni kullanıcıya gösterilmez.
- Depolama: `storage/CacheQuota` + `CacheQuotaRunner` (çeviri önbelleği kotası; okuma yeri, yer imi, taramalar ve Osmanlıca kullanıcı verisi hiç silinmez), `StorageScreen`, `DiskSpace`, `TempFileJanitor`/`ScratchFiles` (geçici dosyalar `okumahane-tmp/`).
- Güvenlik: `library/PdfLimits`, `OpenGuard` (çökme döngüsü koruması), `library/text/TimeLimitedBookEngine` (sayfa başına süre sınırı); AIDL hizmeti dışa kapalı; upstream ekleri `AdvancedComponents` ile Ayarlar > Gelişmiş altında, varsayılan kapalı.
- Lisanslar: `licenses/LicenseIndex` + `assets/licenses/index.json` → Ayarlar > Hakkında > Lisanslar; envanter `docs/THIRD_PARTY.md`.
- Denetim testleri (CI `emulator-tests`): `audit/ScreenMatrixTest` (ekran × pencere × yazı ölçeği), `audit/A11yAuditTest`; birim tarafında `security/ManifestInventoryTest`, `LogScanTest`, `NetworkCallInventoryTest`, `StringCoverageTest`, `SchemaFreezeTest`.
- Teslim: kabul matrisi `docs/TEST_PLAN.md`, teslim raporu `docs/TESLIM_RAPORU.md`, sürüm notları `CHANGELOG.md`.

## Osmanlıca (ota) katmanı
```
PDF sayfası ─ metin katmanı ─ OttomanTextGate (kapı) ─ geçti → Orijinal metin
            └ resim (150 dpi) ─ OttomanPrintedRecognizer ─ Kraken paketi (MNN) ─ zayıf sayfa → Arapça v5 şerit yolu
Orijinal metin → Segmenter (ota kuralı) → OtaEngine (Rust ota::engine: translit + lexicon + suffix)
             → OttomanLayers (LRU önbellek, OttomanFixes) → Orijinal | Latin harfli | Günümüz (TranslationPane, StackedLayersView, MeaningCard)
             → NarrationScript (readMode: Latin/Günümüz; alıntı atlanır) → anlatım + vurgu
Tarayıcı (scan_sessions.language = ota) → OttomanPrintedRecognizer → Hibrit PDF RTL katman → kitaplık
Paketler: okumahane-ota-lex-v1 (forms.fst, records.bin, langid.bin), okumahane-ota-rec-kraken-v1 (recognizer.mnn) — `files/okumahane/ota/`
```
Rust `app/src/main/bindings/src/ota/`, Kotlin `library/ottoman/`. Kararlar DECISIONS (Osmanlıca Task 1–22).
