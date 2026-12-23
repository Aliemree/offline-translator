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

## 2026-12-23 — M1 uygulaması (CI doğrulandı; tablet testi bekliyor)
### M0 kanıtı
- CI çalışması: https://github.com/Aliemree/offline-translator/actions/runs/51155784710 (workflow_dispatch, commit 1e75506, M1 öncesi kod). Başarılı.
- debug-arm64 (assembleFullDebug + birim testleri): 19 dk 11 sn. arm64 release: 24 dk 20 sn. armv7 release: 32 dk 1 sn.
- Artifact: apk-debug-arm64, apk-arm64, apk-armv7, unit-test-reports.
- M0 "kurulabilir test APK": CI üretti. Cihaz smoke testi: bekliyor.
### M1'de eklenenler (`git log --oneline 88d7838..HEAD`) — kod tamam, CI yeşil (run 51191442530)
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
### CI kanıtı
- Son yeşil CI: https://github.com/Aliemree/offline-translator/actions/runs/51191442530 (commit 6038c89): release arm64 + armv7 + debug arm64 + emülatör x86_64 derlemeleri başarılı; release APK imza sertifikası `OKUMAHANE_CERT_SHA256` ile eşleşti.
- JVM birim testleri: 159 test, 0 hata (Robolectric dahil). ktlintCheck, detekt, detektHardcodedStrings temiz.
- Emülatör (API 34 x86_64) kütüphane kapısı: 42/42 OK; ExampleInstrumentedTest 1/1 OK.
- Upstream cihaz testi tabanı: 43/54 geçiyor; 11 hata upstream'in depoda olmayan `model.enes.intgemm.alphas.bin` test varlığından (AIDL, sözlük, OCR paylaşım, dil algılama, ekran dışa aktarma testleri). M1 kaynaklı değil.
- Ara CI hataları ve düzeltmeleri: Robolectric kilit dosyası (`user.home` = `/`) → çalışma alanına yönlendirildi; ktlint ↔ UniFFI üretimi görev sırası; Room şeması iki varyantta yarış → `androidx.room` Gradle eklentisi + şema v1 commit; klavye kitap açılınca açık kalıyordu → kapatılıyor.
### Yerel emülatör turu (Tab A9 benzeri AVD 1340×800, 4 GB, tr-TR; release ve debug APK; kullanıcının 4 PDF'i — depoya girmedi)
- Çalışan akışlar: kitaplık, PDF seçici, içe aktarma (Odysseus 340 s ~8 s; İlyada 72 MB taranmış 312 s 5,9 s; Druid 557 s 9,1 s), sahip-parolalı AES-256 ve RC4 şifreli PDF'ler açılıyor, okuyucu kaydırma, sayfaya git (rakam tuş takımı, klavye düzeni değişmiyor), yer imi + listeden atlama, gece modu (piksel ölçümüyle doğrulandı), 2× zoom ve bölge yüksek çözünürlük, döndürme (sayfa korunuyor), zorla kapat/aç sonrası konum (Sayfa 170/340 %50), Türkçe büyük/küçük harf araması (ilyada→İlyada), silme onayı (kayıt + dosyalar siliniyor), Dosyalar → "Şununla aç" → OkumaHane (soğuk başlangıç), Paylaş → seçim penceresi → "Kitaplığa ekle ve oku".
- Tur sonrası düzeltmeler: etiketli "PDF ekle" düğmeleri, sayfa göstergesi üst çubukta (metni kapatmıyor, TalkBack etiketi korunuyor), klavye kapanması — emülatörde doğrulandı; "Sayfayı sığdır" modu, OkumaHane simgesi, büyük yazıda genişleyen kartlar — kod + inceleme tamam, CI bekliyor.
- Gözlenen ANR yalnız Mac'te yoğun derleme sırasında (yük 49) oldu; normal yükte tekrarlanmadı.
### Kullanıcı kararları (2026-12-23)
- Türkçe PDF'ler çevrilmez.
- Klavye düzeni asla zorlanmaz.
- Ayrıntı: `docs/DECISIONS.md`.
### Durum
- Tablet kabul testi: bekliyor (`docs/TEST_PLAN.md`).

## 2026-12-23 — M2 son inceleme düzeltme turu (kod tamam; CI ve cihaz testi bekliyor)
- Düzeltilen bulgular: katalog dizini önbelleği, gizli panelde ağır iş yok, bitmiş çeviri toplusunun korunması, yerelleştirilmiş hata nedenleri, kitapların yedekten çıkarılması, sayfa yönüne göre RTL sırası, tek normalleştirici revizyonu (4), silmede tek boşaltma yeri, bölme hatasında çökme yok, satır içi dipnot işaretleri, OCR indirme düğmesi, sayfa boru hattının `BookTextServices`e taşınması, bağlı harflerin açılması, iki kararsız cihaz testi.
- Yerel kanıt: Rust `book_extract` testleri ve tüm crate testleri Mac'te geçti; saf Kotlin testleri (metin, sayfa kaynağı, çeviri deposu, panel view modeli, boru hattı, dil çözücü, önbellekler, yedek kuralları) yerel kotlinc + JUnit ile geçti. Ayrıntı: `.superpowers/sdd/2026-12-23-m2-text-translation-dual-pane/final-fix-report.md`.
- Bekliyor: Robolectric/Room/Compose testleri ve emülatör kapısı CI'da; tablet kabul testi.

## 2026-12-23 — M2 emülatör turu hata düzeltmeleri (kod tamam; CI ve cihaz testi bekliyor)
- Bozuk Türkçe glif onarımı harfin büyük/küçük durumunu kelimeden alır ("ġAN" → "ŞAN"). `NORMALIZER_REVISION` 5 oldu.
- Başlık satırı altındaki paragrafın ilk cümlesine katılmaz; kendi cümlesidir.
- Yerel kanıt: `TextNormalizerTest` + `SegmenterTest` 77/77, `PageFurnitureTest` + `OcrLayoutTest` 40/40 (kotlinc + JUnit); ktlint 0 hata. Gerçek kitaplar ve dayanıklılık seti üzerinde karşılaştırma: `.superpowers/sdd/2026-12-23-m2-text-translation-dual-pane/tour-fix-report.md`.
- Bekliyor: CI ve emülatörde Odysseus sayfa 56 kontrolü.

## 2026-12-23 — M2 panelden paket indirme ve emülatör turu düzeltmeleri (kod tamam; CI bekliyor)
- UI-6 panelden doğrudan paket indirme: 7c80857, da07da0. CI 51256727035 tamamen yeşil (4 derleme, emülatör kütüphane 97/97, örnek 1/1). Emülatör turu (yerel, release APK): Odysseus s.56/59/120/250 başlık ve ş/Ş doğru, çeviri yok; Almanca kitapta onay penceresi "(51 MB)", ilerleme, otomatik çeviri; Fransızca kitapta iptal → yeniden dene → indirme → çeviri. FATAL/ANR yok.
- Glif durumu bağlamdan (b1c5856, NORMALIZER_REVISION 6): TextNormalizer + Segmenter 81/81 yerel.
- UI-7 tur hataları: b8b547d, b5779b5, 2957606, b572c61, a3c30a4, 757dbfe, 0e93476, fcf1079 (paragraf akışı, Türkçe simge açıklamaları, paket boyut satırı, klavyede sayfaya git, 48 dp düğmeler, vurgu kaydırma). Yerel: PaneParagraphsTest 9/9, Segmenter + Normalizer 82. androidTest'ler yalnız CI'da — bekliyor.
- Bekliyor: CI derlemesi (Compose kodu Mac'te derlenmedi); emülatörde klavye penceresi, bağlantı üstünde uzun basma, TalkBack; Tab A9 cihaz testi.

## 2026-12-23 — M3/M4 D1: anlatımda yerel çökme (kod tamam; cihaz doğrulaması CI APK'sı bekliyor)
- Kök neden: eSpeak-ng, sesin kendi sözlüğünde olmayan bir karakteri veya harfi İngilizce sözlükle okumaya çalışır. `en_dict` yoksa ilklenmemiş tabloyu okur ve SIGSEGV verir. Cihazda yalnız `tr_dict` var. Çeviri metnindeki `“ ” — « » •` ve `Ø Ł Đ` gibi harfler bunu tetikler. Eşzamanlılık değil. Kanıt: üç tombstone, Mac'te `MallocScribble` ile birebir tekrar, tüm BMP taraması. Ayrıntı: `.superpowers/sdd/2026-12-23-m3-m4-narration/d1-report.md`.
- Düzeltme: `bindings/src/espeak_data.rs` katalogdaki `en_dict` dosyasını (bayt bayt aynı) sesin `espeak-ng-data` klasörüne yazar. `te_dict` yoksa Telugu harflerini çıkarır. `plan_speech_chunks` ve `synthesize_speech_pcm` önce bunu çalıştırır.
- Mac testleri: 45 geçti, 3 yok sayıldı. Son korumayla tüm BMP taraması (tr/de/ru/hi): 0 çökme. Uçtan uca test: düzeltmesiz SIGSEGV, düzeltmeyle 3/3 geçti.
- Türkçe anlatımda İngilizce simge adı yok: `TurkishSpeechNormalizer` iki adım kazandı. `operators`: sayılar arasında × ÷ < > → çarpı, bölü, küçüktür, büyüktür; ± → artı eksi. `symbols`: tırnak, köşeli ayraç, madde imi, § ¶ © ® ™, ok ve kalan işlemler kaldırılır; tire virgül duraklaması olur; ß Æ Ø Œ Ł Đ en yakın Latin harfine döner. Ölçüm (Mac, tr sesi): önce `< > ± ↑ ↓` ve tek başına yabancı harfler İngilizce okunuyordu, × ÷ sessizdi; sonra hepsi Türkçe ya da sessiz. Yerel testler 25/25. Derlem 25767 cümle: 0 istisna, 0 harf kaybı, 0 idempotans ihlali.
- İnceleme düzeltmeleri: `en_dict` yazımı süreç içinde kilitli; geçici dosya adı çağrıya özel; dosya yazıldıktan sonra doğrulanır; hata olursa geçici dosya silinir. Rust eşzamanlılık testi (6 iş parçacığı × 150 tur) 5 kez koştu: 0 hata, eksik dosya yok. Rust testleri 50 geçti, 3 yok sayıldı. Normalizer: sayılar arası tire aralık olarak okunur; § ¶ ≤ ≥ ≈ √ ½ Türkçe okunur; dipnot "[1]" kaldırılır. Yerel testler 25/25. Derlem 25767 cümle: 0 istisna, 0 harf kaybı, 0 idempotans ihlali.
- Bekliyor: CI APK ile emulator-5554'te blackmagic çeviri modu ve İlyada s.67 anlatımı.
