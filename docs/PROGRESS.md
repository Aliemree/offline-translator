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
- Ayrı applicationId (yan yana kurulum) için: `res/xml/shortcuts.xml` `targetPackage` sabit; `ExampleInstrumentedTest` paket adını sabit doğrular; `FilePathManager` harici depolamada `Documents/dev.davidv.translator` dizinini upstream ile paylaşır. Çözüldü (2026-12-23): OkumaHane applicationId değişikliği ile giderildi (M1 bölümüne bak).
- Debug APK her CI çalışmasında farklı geçici anahtarla imzalanır → güncelleme kurulumu başarısız, önce kaldırma gerekir (indirilen modeller silinir). Kalıcı test anahtarı GitHub secret olarak eklenmeli.
- Upstream release APK'sı kuruluysa aynı paket adlı debug APK imza çakışması nedeniyle kurulamaz.

## 2026-12-23 — M1 uygulaması (CI doğrulaması bekliyor)
### M0 kanıtı
- CI çalışması: https://github.com/Aliemree/offline-translator/actions/runs/51155784710 (workflow_dispatch, commit 1e75506, M1 öncesi kod). Başarılı.
- debug-arm64 (assembleFullDebug + birim testleri): 19 dk 11 sn. arm64 release: 24 dk 20 sn. armv7 release: 32 dk 1 sn.
- Artifact: apk-debug-arm64, apk-arm64, apk-armv7, unit-test-reports.
- M0 "kurulabilir test APK": CI üretti. Cihaz smoke testi: bekliyor.
### M1'de eklenenler (`git log --oneline 88d7838..HEAD`) — hepsi "kod tamam, CI bekliyor"
- Kimlik/imza: OkumaHane applicationId, uygulama adı, ortamdan isteğe bağlı release imzası; ekran görüntüsü testleri yeni pakete bağlandı.
- CI: imzalı release APK, build önbellekleri, lint ve emülatör testleri.
- Room: kitap, okuma konumu ve yer imi veritabanı.
- PDF erişimi: PdfRenderer tabanlı belge nesnesi, sıralı çizim, beyaz sayfa zemini, iptal desteği.
- Kitaplık deposu: içe aktarma, tekrar kontrolü, silme, yetim dosya temizliği, boş alan kontrolü.
- Okuyucu: ViewModel (gecikmeli konum kaydı), sayfa geometrisi, zoom, bitmap önbellek bütçesi, sürekli kaydırma, yer imi, gece modu, vurgu katmanı.
- Kitaplık ekranı: arama, ilerleme, içe aktarma, silme.
- Gezinme / dış PDF: kitaplık ve okuyucu rotaları, "Birlikte aç" ve Paylaş seçimi.
### İmza
- Release APK, repo dışındaki `~/OkumaHane-keys` anahtarıyla imzalanır. Kullanıcı bu anahtarı yedeklemeli.
- Sertifika SHA-256 değeri repo değişkeni `OKUMAHANE_CERT_SHA256` içinde. Anahtar parolası hiçbir yere yazılmaz.
### CI sonrası doldurulacak
- Son CI çalışması: (doldurulacak)
- JVM birim test sayısı: (doldurulacak)
- Emülatör test sayısı: (doldurulacak)
- Upstream cihaz testi tabanı: (doldurulacak)
### Kullanıcı kararları (2026-12-23)
- Türkçe PDF'ler çevrilmez.
- Klavye düzeni asla zorlanmaz.
- Ayrıntı: `docs/DECISIONS.md`.
### Durum
- Tablet kabul testi: bekliyor (`docs/TEST_PLAN.md`).
