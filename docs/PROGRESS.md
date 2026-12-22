# İlerleme
2026-12-22: Fork oluşturuldu. Proje gereksinimleri, yol haritası, başlangıç mimarisi, test planı ve projeye özel başlangıç skill'leri eklendi. Uygulama kaynak kodu değişmedi; model araştırması, CI derlemesi, kurulabilir APK ve cihaz testleri henüz yapılmadı.
Sıradaki görev M0. Başlangıç commit: fe751ae426035629aab64de5f5065535b9357dd4.

## 2026-12-22 — M0 baseline (devam ediyor)
### Yapılan
- CI: `.github/workflows/build.yml` develop dalı ve `workflow_dispatch` ile tetiklenir. Yeni `debug-arm64` matris girdisi `assembleFullDebug` ve `testFullDebugUnitTest` çalıştırır (`--continue`), test raporlarını artifact olarak yükler. Commit: 1e75506. Uygulama kodu değişmedi.
### Engel
- Fork'ta workflow kayıtlı değil: `gh api .../actions/workflows` → `total_count: 0`; `gh workflow run` → 404. Push sonrası run oluşmadı. Çözüm: GitHub → Actions sekmesi → "I understand my workflows, go ahead and enable them". Sonra develop için `gh workflow run build.yml --ref develop`.
- Mac'te `adb` yok, bağlı cihaz yok. Cihaz smoke testi bekliyor.
### Derleme bulguları
- Yerel Mac derlemesi desteklenmez: `app/build.gradle.kts` NDK yolunda `prebuilt/linux-x86_64` sabit. Derleme Docker (F-Droid buildserver imajı) içinde Ubuntu CI'da.
- Rust/UniFFI kütüphaneleri her build tipinde `--release` profiliyle derlenir; debug APK native tarafta release ile aynıdır.
- Release APK'larda `signingConfig` yok → imzasız, kurulamaz. Test için debug imzalı APK kullanılır.
- CI her çalışmada GHCR'a `translator-build` imajı iter (upstream davranışı).
### Başlangıç özellik matrisi (kaynak koddan; cihazda doğrulanmadı)
| Alan | Mevcut bileşenler | Durum |
|---|---|---|
| Metin çevirisi | MainScreen, TranslationCoordinator, TranslationRuntime, BatchTextTranslator | var, test bekliyor |
| Sistem entegrasyonu | ProcessTextActivity (PROCESS_TEXT, SEND, TRANSLATE), QuickTranslateTileService, BubbleActivity, AIDL/TranslationApiService | var, test bekliyor |
| Belge çevirisi | DocumentImport, DocumentTranslationService, DocAlignActivity, MuPDF/lopdf (Rust) | var (çıktı dosyası üretir; okuyucu yok) |
| OCR / kamera | LiveCameraScreen, LivePlanarOcrEngine, LivePipelineJni, ImageProcessor, AppCropActivity | var, test bekliyor |
| Ekran çevirisi | screenTranslate/*, accessibilityOverlay/* (yalnız full flavor), assistantOverlay/* | var, test bekliyor |
| TTS | SpeechService, PcmAudioPlayer, TranslatorTtsService (sistem TTS motoru) | var; Türkçe kalite ölçülmedi |
| Model yönetimi | CatalogRepository, DownloadService, PackInstaller, LanguageAssetManagerScreen | var |
| Sözlük | DictionaryIndex, TarkkaData | var |
| Tarayıcı / okuma modu | browser/*, adblock/* | var |
| Kitaplık, kalıcı okuma konumu, çift panel okuyucu | — | yok (M1–M4) |
### Riskler
- Ayrı applicationId (yan yana kurulum) için: `res/xml/shortcuts.xml` `targetPackage` sabit; `ExampleInstrumentedTest` paket adını sabit doğrular; `FilePathManager` harici depolamada `Documents/dev.davidv.translator` dizinini upstream ile paylaşır. Değişiklik ayrı karar ister.
- Debug APK her CI çalışmasında farklı geçici anahtarla imzalanır → güncelleme kurulumu başarısız, önce kaldırma gerekir (indirilen modeller silinir). Kalıcı test anahtarı GitHub secret olarak eklenmeli.
- Upstream release APK'sı kuruluysa aynı paket adlı debug APK imza çakışması nedeniyle kurulamaz.
