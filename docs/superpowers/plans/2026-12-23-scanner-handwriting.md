# TE — Akıllı belge tarama + Türkçe el yazısı → PDF: uygulama planı

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Kullanıcı kâğıt belgeyi ve el yazısı notunu telefon veya tabletle çeker ya da galeriden seçer; uygulama sayfayı düzeltir, temizler, Görüntü / Hibrit / Metin PDF'i yapar ve kitaplığa ekler; okuyucu, panel, seslendirme ve vurgu bu PDF'te çalışır; el yazısı metne dönüşür, düşük güvenli kelimeler işaretlenir, kullanıcı inceleme ekranında düzeltir.

**Architecture:** Rust tarafı yalnız bindings crate'inde yeni `scan` modülüdür: sayfa işleme (`enhance.rs`), köşe bulma (`detect.rs`, DocAligner + klasik yedek), akışlı PDF yazıcı (`pdf_writer.rs`, kendi serileştiricimiz), görünmez metin katmanı (`text_layer.rs`, glifsiz yazı tipi), tanıma (`recognize.rs` matbu, `handwriting.rs` el yazısı), sözcük listesi (`wordlist.rs`). Kotlin tarafı `dev.davidv.translator.library.scan` paketidir: Room v3 oturum/sayfa tabloları, `ScanRepository` (diske önce yaz, sonra satır), `ScanEngine` (uniffi sarmalayıcı), tarayıcı/düzenleyici/dışa aktarma/inceleme ekranları ve `PageRecognizer` uyarlayıcıları. Oluşan PDF `LibraryRepository` ile kitaplığa girer; Hibrit sayfa mevcut `PageTextSource` metin hattından okunur, böylece panel, çeviri, anlatım ve vurgu değişmeden çalışır.

**Tech Stack:** Kotlin 2.2.21, coroutines 1.7.3, Compose BOM 2024.12.01, Room 2.7.2 (v2→v3 elle göç), CameraX 1.4.0 (`ImageCapture`, T3'te `ImageAnalysis`), AndroidX Activity Photo Picker, ExifInterface 1.4.1, Rust 1.88 + UniFFI 0.31, translator-rs 3f0c4d1 (`translator::doc_align`, `doc_align_refine`, `ppocr`, `pdf_font_embed`, `font_metrics`), mupdf-rs, lopdf 0.40, fax 0.2.7, fst 0.4.7, image 0.25 (jpeg, png), JUnit4 + Robolectric 4.16.1 (`@GraphicsMode(NATIVE)`), AndroidX Test + Compose UI test + UiAutomator + Room `MigrationTestHelper`, GitHub Actions (Docker derleme + KVM emülatör API 34 x86_64), Python 3 + Pillow + fontTools (yalnız sentetik değerlendirme üretici betiği).

**Spec:** `docs/superpowers/specs/2026-12-23-scanner-handwriting-design.md` (sondaki "Builder-check kararları" bağlayıcıdır). Ek: `.superpowers/sdd/2026-12-23-m3-m4-narration/te-builder-check-rulings.md`.

## Global Constraints
- `$S` = `/private/tmp/claude-501/-Users-ali-ali-workplace-offline-translator/93ff8a29-7334-4936-96ba-0feef714402c/scratchpad`. Yerel betikler (`$S/te/…`) depoya girmez.
- Offline: tarama, işleme, tanıma, PDF ve sözlük cihazda. Tek ağ kullanımı kullanıcının dokunduğu paket indirmesidir (mevcut indirme altyapısı). Belge, görüntü, tanınan metin ve düzeltmeler hiçbir ağa gitmez. TE yeni ağ çağrısı eklemez.
- Klavye: uygulama klavye düzenini veya klavye uygulamasını değiştirmez; metin alanları yalnız `KeyboardType` belirtir.
- `minSdk = 23`, `targetSdk = 36`; API 24+ Java çağrıları yasak (`Atomic*.getAndUpdate/updateAndGet/accumulateAndGet`, `java.util.function`, `Map.computeIfAbsent/getOrDefault/merge` (java.util.Map), Stream API, `java.time`). API 26+/28+/30+ Android çağrıları (`ImageDecoder`, HEIC çözümü, `ACTION_OPEN_DOCUMENT` yedeği) `Build.VERSION.SDK_INT` koşuluyla. Commit öncesi değişen dosyalarda: `grep -nE 'getAndUpdate|updateAndGet|accumulateAndGet|computeIfAbsent|\.stream\(|java\.time|java\.util\.function'` boş.
- Tüm UI metinleri `res/values/strings.xml` (en) + `res/values-tr/strings.xml` (tr); kodda sabit UI metni yok; `detektHardcodedStrings` geçer. Spec'te sabitlenen Türkçe metinler aynen kullanılır (görev tablolarında). PDF `/Subject` metni de kaynak dosyasından gelir, Rust'a parametre olarak geçer.
- Erişilebilirlik: her dokunma hedefi ≥ 48 dp, her düğmede Türkçe `contentDescription`/etiket, renk tek başına anlam taşımaz, `fontScale = 1.3` ve `2.0`'da kırpılma yok, deklanşör ses tuşuyla da çalışır.
- Yerleşim: telefon ve tablet, dikey ve yatay. Okuyucunun mevcut kuralı yeniden kullanılır: içerik alanı ≥ 840 dp veya genişlik > yükseklik → yan yana; aksi alt alta. Tablet formları ortada en çok 600 dp.
- Paket: Kotlin üretim kodu `app/src/main/java/dev/davidv/translator/library/scan/` (`dev.davidv.translator.library.scan`); yeni enstrümantasyon testleri `app/src/androidTest/java/dev/davidv/translator/library/scan/` altında (CI kapısı `-e package dev.davidv.translator.library` bunları kapsar). Ortak bileşenler `ui/components/QuadEditor.kt`, `ui/components/CameraPermissionGate.kt`, `storage/TempFileJanitor.kt`.
- Rust: translator-rs fork'lanmaz; yeni kod yalnız `app/src/main/bindings/src/scan/` (+ `lib.rs` mod satırı, `book_ocr.rs` iç yeniden düzenleme, `Cargo.toml`, `examples/`, `tests/`). Yeni Cargo bağımlılıkları yalnız `Cargo.lock`'ta zaten olan sürümlerdir: `lopdf = { version = "0.40", default-features = false, optional = true }`, `fax = { version = "0.2", optional = true }`, `fst = { version = "0.4", optional = true }`, `serde = { version = "1", features = ["derive"] }`; `image` girdisine `features = ["jpeg", "png"]` eklenir. Yeni özellik `scan = ["pdf", "ppocr", "doc-align", "dep:lopdf", "dep:fax", "dep:fst"]` `default` listesine eklenir. Her Rust görevinde `git diff app/src/main/bindings/Cargo.lock | grep -c '^+name'` → `0`.
- `mupdf::Document` `Send` değildir: her çağrı belgeyi açar ve kapatır; `unsafe impl Send` yok.
- Yeni yerel kütüphane yok (OpenCV, ML Kit, ONNX Runtime, LiteRT, iText, PdfBox yok); yeni Gradle bağımlılığı yok. APK büyümesi ABI başına ≤ 400 KB (Task 11 kapısı).
- İzinler: yeni izin yok. `CAMERA` yalnız tarayıcı açılınca; galeri Photo Picker; `FOREGROUND_SERVICE_DATA_SYNC` mevcut. `MANAGE_EXTERNAL_STORAGE`/`SYSTEM_ALERT_WINDOW` TE'de kullanılmaz.
- Depolama: oturum dosyaları `noBackupFilesDir/scan/<oturum>/`; geçici dosyalar `cacheDir/okumahane-tmp/`; yazım önce `.part`/geçici ada, `fsync`, sonra atomik `renameTo`. Paylaşılan depoya yalnız SAF ile kullanıcı seçimiyle yazılır. EXIF/GPS/XMP/IPTC hiçbir çıktıya (içe alınan görüntü, paylaşılan görüntü, PDF) taşınmaz.
- Ağır iş: sayfa işleme ve tanıma `BookTextServices.heavyWork` üzerinden `HeavyWorkQueue.PRIORITY_VISIBLE_PAGE` (2) ile, sayfa sayfa, paralel değil. Tanıma `book_ocr.rs`'in `LATIN_V5_ENGINE` önbelleğini paylaşır (tek model kopyası). Tarayıcı açıkken `TranslatorApplication.setNarrationBlocked(true)`; çıkınca anlatım kendiliğinden başlamaz.
- Günlük: kitap metni, tanınan metin, dosya adı, URI, başlık günlüğe yazılmaz (yalnız sayılar, süreler, durum kodları).
- Kişisel veri: kişisel belge, el yazısı örneği, düzeltme verisi, `/Users/ali/Downloads/Test_ceviri` içeriği commit edilmez. Değerlendirme yalnız sentetik ve kamu malı veriyle; çıktılar `eval-data/` altında (git-ignored, CI reddeder). Tarama kalite seti sentetik veya kendi çektiğimiz kamu malı belge fotoğraflarıdır ve depoya girmez.
- Model dosyaları CI uygulama testlerinde yoktur; gerçek model gerektiren testler Kotlin'de `assumeTrue(...)`, Rust'ta `#[ignore]` + ortam değişkeni (`OKUMAHANE_OCR_MODELS=<dizin>`) ile işaretlenir ve Mac'te/yerel emülatörde koşturulur.
- Testler zayıflatılmaz: kırmızı test silinmez, `@Ignore` edilmez, toleransı genişletilmez; kök neden superpowers:systematic-debugging ile bulunur.
- Yerel doğrulama komutları (Task 1 Step 1'de kurulur):
  - Rust: `$S/engine-test/mac-check.sh test --lib --no-default-features --features scan <filtre>`; clippy: `$S/engine-test/mac-check.sh clippy --lib --no-default-features --features scan -- -D warnings` (yeni kodda uyarı yok).
  - Kotlin birim/Robolectric: `$S/te/gtest.sh testFullDebugUnitTest --tests '<desen>'` (Rust'sız Gradle; bağlamalar Mac host derlemesinden üretilir).
  - Enstrümantasyon (yerel): `$S/emu-lock.sh emulator-5556 $S/te/run.sh <sınıf>` (betik emulator-5556'ya sabittir; emulator-5558 için seri parametreli kopyası aynı kilitle `$S/emu-lock.sh emulator-5558 …` çağrılır). Kilit, aynı emülatöre iki ajanın aynı anda kurulum yapmasını önler (arm64 `.so` son CI artifact'inden; Rust o artifact'ten beri değiştiyse önce o aşamanın CI artifact'i gerekir).
  - Biçim: dokunulan her `.kt` için `$S/ktlint <dosyalar>` 0 hata.
- Aşama turu yordamı (her aşamanın son görevi; ekran listesi görevde):
  1. Testler ve turlar emulator-5558 ve emulator-5556 (debug, `-no-window`, gerekirse `-camera-back virtualscene`) üzerinde; her kurulum ve enstrümantasyon komutu `$S/emu-lock.sh <seri> …` ile. emulator-5554 (`tabA9`, release) **yalnız kullanıcı açıkça izin verirse** kullanılır; izin yoksa 5554 turu PROGRESS'e "bekliyor" yazılır. 5554'teki release uygulama asla kaldırılmaz; yalnız `adb -s emulator-5554 install -r <CI release arm64 APK>`.
  2. Boyutlar: tablet (5558/5556 `wm size 1340x800` + `wm density 213`; 5554 izinliyse doğal), telefon (5558/5556 `wm size 1080x2400` + `wm density 440`); dikey/yatay `settings put system accelerometer_rotation 0` + `user_rotation 0|1`; tur sonunda `wm size reset`, `wm density reset`.
  3. Galeri girdisi: sentetik sayfalar (`$S/te/synth/*.jpg`, Task 6 üretici) `adb push` ile `/sdcard/Pictures/OkumaHane/` + `content call --uri content://media --method scan_volume --arg external_primary`.
  4. Ekran görüntüleri `~/OkumaHane-ekranlar/<aşama>/<NN>-<ekran>-<5558|5556|5554>-<telefon|tablet>-<dikey|yatay>.png` (`adb -s <cihaz> exec-out screencap -p`). Her görüntü açılıp bakılır: kırpılma, Türkçe etiket, 48 dp, iki yönde yerleşim. `font_scale 1.3` ile bir tekrar. Uçak modunda (`cmd connectivity airplane-mode enable`) tüm akış çalışır.
  5. Bulunan hata, sahibi olan görevin dosyasında test + düzeltme commit'i ile kapanır.
  6. Ölçümler debug `ScanBenchActivity` ile (Task 11): sayfa başı ms ve `Debug.getPss()` farkı; PROGRESS'e "emülatör, cihaz değil" etiketiyle.
- Yalnız cihazda yapılabilen kontroller `docs/TEST_PLAN.md`'ye **bekliyor** olarak yazılır; emülatör sonucu cihaz sonucu sayılmaz.
- Push: kilometre taşı başına tek push, en sonda (Task 20), belgeler commit edildikten sonra. İkinci push yalnız o push'un kırmızı CI'ını düzeltmek için yapılır. Aşama başına push yok. master'a dokunulmaz, merge ve force push yok. Rust'a bağlı aşama turları yerel arm64 `.so` yoksa ertelenir (Task 11 Step 9). Ağ: alt ajan indirmeleri düz tarayıcı User-Agent kullanır; kullanıcı e-postası/kimliği isteklere girmez.
- Lisans: GPL-3.0 ve upstream telif başlıkları korunur; yeni Kotlin dosyaları depo düzenindeki başlığı taşır. Lisansı doğrulanamayan bileşen kullanılmaz ve DECISIONS'a "doğrulanamadı" yazılır.
- Kod yorumları kodun neyi garanti ettiğini ve nedenini yazar; issue/aşama kodu, kişi adı, süreç notu yok.
- Her görev yerelde commit edilir. Commit mesajı sonu: boş satır + `Co-Authored-By: Claude Opus 5.5 <noreply@anthropic.com>`.

## Review Focus
1. Türkçe büyük/küçük harf: "İSTANBUL", "Istanbul", "ılık", "IŞIK" sözlükte, kullanıcı sözlüğünde, düzeltme belleğinde ve öneri üretiminde `Locale("tr")` ile katlanır; `Locale.ROOT` "i̇" (birleşik nokta) üretmez, ı/i karışmaz (Task 16 `turkishCaseFoldingForLookups`, Task 18 `wordListLookupFoldsTurkishCase`).
2. Galeriden 10 görüntü seçildi: biri 0 bayt, biri bozuk, biri EXIF yön 6'lı PNG → iki bozuk olan atlanır ve sayısı söylenir, diğer 8 sayfa doğru yönde ve üst verisiz eklenir, oturum bozulmaz (Task 8 `corruptPickedImageIsSkippedOthersImported`).
3. Dışa aktarma sürerken tablet döndürülür veya uygulama arka plana gider → iş sürer, ilerleme kaybolmaz, ikinci dışa aktarma başlamaz (Task 11 `rotationDuringExportKeepsProgress`).
4. Aynı oturum ikinci kez dışa aktarılır veya aynı içerik zaten kitaplıktadır → `AlreadyInLibrary`; mevcut kitap açılır, orijinaller ikinci kez taşınmaz, oturum DONE'da kalır (Task 11 `exportingSameSessionTwiceOpensExistingBook`).
5. Galeriden 50 MP veya 12000×1000 px görüntü → çözüm uzun kenar ≤ 3508 px, bellek taşmaz, en-boy korunur, köşe yedeği çalışır (Task 5 `extremeAspectAndHugeImageAreCapped`).

---

## T0 — Temel

### Task 1: Paket SHA-256 özet tablosu ve `PackInstaller` doğrulaması

**Files:**
- Create: `tools/packs/make_digests.py`, `app/src/main/assets/pack_digests.json`
- Create: `app/src/main/java/dev/davidv/translator/PackDigests.kt`
- Modify: `app/src/main/java/dev/davidv/translator/PackInstaller.kt` (`download`), çağıranlar (`DownloadService.kt`/`TranslatorApplication.kt` yapıcı)
- Test: `app/src/test/java/dev/davidv/translator/PackDigestsTest.kt` (saf JVM), `app/src/test/java/dev/davidv/translator/PackInstallerDigestTest.kt` (Robolectric, yerel `file:` URL'si), `app/src/test/java/dev/davidv/translator/PackDigestTableTest.kt` (tablo ↔ `index_v7.json`)
- Create (depo dışı): `$S/te/genbind.sh`, `$S/te/gtest.sh`, `$S/te/gbuild.sh`, `$S/te/run.sh`

**Interfaces:**
- Produces (`dev.davidv.translator`):
  - `class PackDigests(entries: Map<String, Entry>) { data class Entry(val sizeBytes: Long, val sha256: String); fun expected(url: String, sizeBytes: Long): String?; companion object { fun parse(json: String): PackDigests; fun load(assets: AssetManager): PackDigests } }` — anahtar URL; boyut tablodakinden farklıysa `expected` `null` döner.
  - `sealed interface DigestCheck { object Verified; object Unlisted; data class Mismatch(val expected: String, val actual: String) }`; `fun checkDigest(url: String, sizeBytes: Long, actualSha256: String, table: PackDigests): DigestCheck`.
  - `class PackDigestMismatchException(val url: String) : IOException`.
  - `PackInstaller(catalogRepository, digests: PackDigests)`; `download(...)` indirilen ham baytları (GZIP çözmeden önce, `CountingInputStream` altında `DigestInputStream`) özetler; `Mismatch` → geçici dosya silinir, hedef oluşmaz, `PackDigestMismatchException`; `Unlisted` → kurulur ve `Log.w(TAG, "pack digest unverified (doğrulanmadı)")` (URL günlüğe yazılabilir, kişisel değildir).
- `pack_digests.json` biçimi: `{"version":1,"files":[{"url":"https://…","sizeBytes":1760380,"sha256":"<64 hex>"}]}`. Kapsam: `index_v7.json`'daki `translate-en-tr`, `translate-tr-en`, `dict-tr`, `tts-piper-tr-tr-dfki-medium`, `tts-espeak-dict-tr`, `ocr-ppocr-detector`, `ocr-ppocr-latin`, `support-doc_detect-v1` ve bunların `dependsOn` kapanışındaki her dosya (Latin v5 tanıyıcı + anahtarlar dahil).

- [ ] **Step 1: Yerel betikler (depo dışı).** `$S/te/genbind.sh`: `$S/engine-test/mac-check.sh build --lib --features scan` (feature yoksa varsayılan) → host `libbindings.dylib`; `app/bindings-bindgen` host derlemesiyle `uniffi-bindgen generate --library <dylib> --language kotlin --out-dir $S/te/gen` (t14 `gen3` yöntemi). `$S/te/gtest.sh`: bindings kaynağı `$S/te/gen`'den yeniyse `genbind.sh`; sonra `$S/t13n/gcompile.sh` deseni (scratch SDK, yerel Rust görevleri `-x` ile hariç, `$S/te/gen` → `app/build/generated/source/uniffi/kotlin`). `$S/te/gbuild.sh` ve `$S/te/run.sh`: `$S/t14/gbuild.sh`/`run.sh` kopyası, bağlamalar `$S/te/gen`'den, `.so` `app/src/main/jniLibs/arm64-v8a` (git-ignored) içindeki son CI artifact'inden. `$S/te/gtest.sh testFullDebugUnitTest --tests 'dev.davidv.translator.PackInstallerTest'` → mevcut testler yeşil.
- [ ] **Step 2: Tablo üretici.** `tools/packs/make_digests.py <index_v7.json> <çıktı>`: paket kapanışını çözer, her URL'yi düz tarayıcı User-Agent ile indirir, boyutu katalogla karşılaştırır (farklıysa hata), SHA-256 yazar; URL'ye göre sıralı, kararlı çıktı. Çalıştır → `app/src/main/assets/pack_digests.json`. Betik incelenmiş kendi kodumuzdur; kullanıcı kimliği gönderilmez.
- [ ] **Step 3: Failing tests.**
  - `PackDigestsTest`: `parsesTableAndMatchesBySize` (`expected(url, 1760380)` == hex; `expected(url, 1)` == null), `unknownUrlIsUnlisted`, `mismatchCarriesBothDigests`, `rejectsMalformedHex` (63 hane → `IllegalArgumentException`).
  - `PackDigestTableTest`: `everyTableEntryExistsInCatalogWithSameSize` (`assets/index_v7.json` okunur), `coversEveryFileOfRequiredPacks` (yukarıdaki paket listesi + `dependsOn` kapanışı), `allDigestsAre64LowercaseHex`.
  - `PackInstallerDigestTest` (Robolectric, `file:` URL ile yerel kaynak): `matchingDigestInstalls`, `mismatchDeletesTempAndThrows` (hedef yok, `.tmp` yok), `unlistedUrlInstallsAndLogsUnverified` (`ShadowLog` "doğrulanmadı"), `gzipDigestIsOverDownloadedBytes` (tablo gzip baytlarının özetini taşır → kurulur).
- [ ] **Step 4: Run** `$S/te/gtest.sh testFullDebugUnitTest --tests 'dev.davidv.translator.PackDigest*' --tests 'dev.davidv.translator.PackInstallerDigestTest'` → FAIL (derleme).
- [ ] **Step 5:** Uygula (`PackDigests.load` uygulama açılışında bir kez, `PackInstaller` yapıcısına geçer).
- [ ] **Step 6: Run** aynı komut → PASS; tüm birim paketi `$S/te/gtest.sh testFullDebugUnitTest` yeşil. `$S/ktlint`, minSdk grep.
- [ ] **Step 7: Commit** `feat(packs): verify downloaded pack bytes against a SHA-256 digest table`

### Task 2: Ortak bileşenler — `TempFileJanitor`, `MetadataStripper`, `CameraPermissionGate`

**Files:**
- Create: `app/src/main/java/dev/davidv/translator/storage/TempFileJanitor.kt`
- Create: `app/src/main/java/dev/davidv/translator/library/scan/files/MetadataStripper.kt`, `JpegSegments.kt`
- Create: `app/src/main/java/dev/davidv/translator/ui/components/CameraPermissionGate.kt`
- Modify: `TranslatorApplication.kt` (açılışta `janitor.sweep()`), `res/values*/strings.xml`
- Test: `app/src/test/java/dev/davidv/translator/storage/TempFileJanitorTest.kt` (saf JVM), `app/src/test/java/dev/davidv/translator/library/scan/files/JpegSegmentsTest.kt` (saf JVM), `MetadataStripperTest.kt` (Robolectric `@GraphicsMode(NATIVE)`), `app/src/test/java/dev/davidv/translator/ui/components/CameraPermissionDecisionTest.kt` (saf JVM), `app/src/androidTest/java/dev/davidv/translator/library/scan/CameraPermissionGateTest.kt`

**Interfaces:**
- Produces:
  - `class TempFileJanitor(private val root: File /* cacheDir/okumahane-tmp */, private val maxAgeMs: Long = 24 * 3_600_000L, private val clock: () -> Long = System::currentTimeMillis) { fun newFile(prefix: String, suffix: String): File; fun sweep(): Int }` — `sweep` `root` altında `maxAgeMs`'den eski dosyaları siler, silinen sayısını döner; `root` dışına dokunmaz.
  - `object JpegSegments { fun stripMetadata(jpeg: ByteArray): ByteArray; fun orientation(jpeg: ByteArray): Int }` — `SOI` sonrası `APP1`…`APP15` ve `COM` atılır, `APP0` (JFIF), `DQT/SOF/DHT/SOS` ve görüntü verisi bayt bayt korunur; geçersiz JPEG → `IllegalArgumentException`.
  - `class MetadataStripper(private val janitor: TempFileJanitor) { fun importImage(open: () -> InputStream, mimeType: String?, target: File): StripResult }`; `sealed interface StripResult { data class Written(val width: Int, val height: Int) ; data class Rejected(val reason: RejectReason) }`; `enum class RejectReason { UNREADABLE, UNSUPPORTED, EMPTY }`. Kural (spec 10): JPEG ve yön 1 → `stripMetadata` kayıpsız; JPEG ve yön ≠ 1 → piksele uygula, `Bitmap.compress(JPEG, 92)`; JPEG dışı (PNG, WebP, HEIC API 28+ `ImageDecoder`, altında `BitmapFactory`) → çöz, yönü uygula, JPEG q92. Hedefe önce `.part`, `FileDescriptor.sync()`, sonra `renameTo`.
  - `enum class CameraPermissionUi { REQUEST, RATIONALE, SETTINGS_ONLY, GRANTED }`; `fun cameraPermissionUi(granted: Boolean, shouldShowRationale: Boolean, askedBefore: Boolean): CameraPermissionUi` (`askedBefore && !rationale && !granted` → `SETTINGS_ONLY`).
  - `@Composable fun CameraPermissionGate(modifier: Modifier = Modifier, onGallery: (() -> Unit)?, content: @Composable () -> Unit)` — "sorulmuş" bilgisi `SharedPreferences("camera_permission")`; ret → açıklama + "İzin ver" + "Ayarları aç"; kalıcı ret → yalnız "Ayarları aç"; `onGallery` varsa "Galeriden seç" her durumda görünür. Etiketler: `camera_permission_rationale`, `camera_permission_allow`, `camera_open_settings`.

| Anahtar | en | tr |
|---|---|---|
| `camera_permission_rationale` | The camera is used only to photograph pages. Photos stay on this device. | Kamera yalnız sayfa çekmek için kullanılır. Fotoğraflar bu cihazda kalır. |
| `camera_permission_allow` | Allow | İzin ver |
| `camera_open_settings` | Open settings | Ayarları aç |
| `scan_pick_from_gallery` | Pick from gallery | Galeriden seç |

- [ ] **Step 1: Failing tests.**
  - `TempFileJanitorTest`: `sweepDeletesOnlyOldFilesUnderRoot` (eski 2, yeni 1, kök dışı 1 → `sweep() == 2`, kök dışı durur), `newFileIsUnderRoot`.
  - `JpegSegmentsTest` (test içinde elle kurulan JPEG: SOI + APP0 + APP1 Exif(`Make`, `Model`, `GPSLatitude`, Orientation=6) + APP13 + COM + en küçük geçerli tarama): `stripRemovesApp1ToApp15AndComment` (çıktıda `"Exif"`, `"GPS"`, `"Make"`, `"Photoshop"` bayt dizileri yok), `stripKeepsScanDataByteForByte`, `orientationReadFromExif` (6), `notJpegRejected`.
  - `MetadataStripperTest` (Robolectric, NATIVE grafik; `ExifInterface.saveAttributes` ile GPS/Make/Model/Orientation yazılmış test JPEG'i): `orientation1IsLosslessAndMetadataFree` (çıktı ExifInterface: `TAG_GPS_LATITUDE`, `TAG_MAKE`, `TAG_MODEL` null; tarama baytları girdideki ile aynı), `orientation6IsRotatedAndReencoded` (100×60 girdi → 60×100 çıktı, yön etiketi yok veya 1), `pngWithAlphaBecomesJpeg`, `emptyStreamRejectedAsEmpty`, `garbageRejectedAsUnreadable`, `partFileNeverLeftBehind`.
  - `CameraPermissionDecisionTest`: dört durumun tablosu.
  - `CameraPermissionGateTest` (enstrümantasyon, `GrantPermissionRule` yok; `UiAutomator` ile sistem diyaloğu): `deniedShowsRationaleAndSettings`, `galleryStaysAvailableWhenDenied`, `grantedShowsContent` (`pm grant` sonrası).
- [ ] **Step 2: Run** `$S/te/gtest.sh testFullDebugUnitTest --tests 'dev.davidv.translator.storage.*' --tests 'dev.davidv.translator.library.scan.files.*' --tests 'dev.davidv.translator.ui.components.CameraPermissionDecisionTest'` → FAIL.
- [ ] **Step 3:** Uygula; `TranslatorApplication.onCreate` arka planda `janitor.sweep()` (hata yutulur, günlük yalnız sayı).
- [ ] **Step 4: Run** → PASS. `$S/te/run.sh dev.davidv.translator.library.scan.CameraPermissionGateTest` → OK. `$S/ktlint`, minSdk grep (`ImageDecoder` koşulu).
- [ ] **Step 5: Commit** `feat(scan): temp-file janitor, metadata-free image import and camera permission gate`

### Task 3: Room v2→v3 elle göç

**Files:**
- Modify: `app/src/main/java/dev/davidv/translator/library/data/LibraryEntities.kt` (`BookEntity`), `OkumaHaneDatabase.kt`, `LibraryDaos.kt`
- Create: `app/src/main/java/dev/davidv/translator/library/data/ScanEntities.kt`, `ScanDaos.kt`, `Migrations.kt`
- Create: `app/schemas/dev.davidv.translator.library.data.OkumaHaneDatabase/3.json` (Room üretir)
- Test: `app/src/androidTest/java/dev/davidv/translator/library/data/OkumaHaneMigrationTest.kt` (yeni test yöntemleri), `app/src/test/java/dev/davidv/translator/library/data/ScanDaoTest.kt` (Robolectric, bellek içi DB)

**Interfaces:**
- Produces (`dev.davidv.translator.library.data`):
  - `BookEntity` + `@ColumnInfo(defaultValue = "'imported'") val origin: String = "imported"`, `val originMeta: String? = null`, `@ColumnInfo(defaultValue = "0") val textRevision: Int = 0`.
  - `enum class BookOrigin(val dbValue: String) { IMPORTED("imported"), SCAN("scan"), HANDWRITING("handwriting"); companion object { fun of(value: String): BookOrigin } }` (bilinmeyen → `IMPORTED`).
  - `@Entity("scan_sessions") data class ScanSessionEntity(@PrimaryKey val id: String, val title: String, val kind: String /* DOCUMENT|HANDWRITING */, val state: String /* DRAFT|EXPORTING|DONE */, val preset: String /* SMALL|BALANCED|HIGH */, val keepOriginals: Boolean, val createdAt: Long, val updatedAt: Long, val bookId: String?)` — `bookId` → `books.id` `ON DELETE CASCADE`, indeks `bookId`.
  - `@Entity("scan_pages") data class ScanPageEntity(@PrimaryKey val id: String, val sessionId: String, val position: Int, val originalName: String, val quadJson: String?, val quadSource: String? /* MODEL|CLASSIC|FALLBACK|USER */, val rotation: Int /* 0..3 çeyrek */, val colorMode: String /* COLOR|GRAY|BLACK_WHITE */, val filterJson: String, val processedName: String?, val processedVersion: Int, val recognitionName: String?, val recognitionStatus: String /* NONE|DONE|FAILED|CANCELLED|NO_PACK|NO_TEXT */, val reviewState: String /* NOT_REVIEWED|PARTIAL|REVIEWED */, val pdfMode: String? /* null=otomatik, IMAGE|HYBRID|TEXT */)` — `sessionId` → `scan_sessions.id` `CASCADE`; indeks `(sessionId, position)`.
  - `@Entity("user_words") data class UserWordEntity(@PrimaryKey val word: String, val source: String /* ADDED|CORRECTED */, val createdAt: Long)`; `@Entity("corrections", primaryKeys = ["recognized","corrected"]) data class CorrectionEntity(val recognized: String, val corrected: String, val count: Int, val lastUsedAt: Long)`.
  - `val MIGRATION_2_3: Migration` (`Migrations.kt`) — SQL birebir: `ALTER TABLE books ADD COLUMN origin TEXT NOT NULL DEFAULT 'imported'`, `ALTER TABLE books ADD COLUMN originMeta TEXT`, `ALTER TABLE books ADD COLUMN textRevision INTEGER NOT NULL DEFAULT 0`, ardından Room'un `3.json`'daki `createSql`'i ile dört tablo ve indeksler.
  - DAO'lar: `ScanSessionDao { insert, update, get(id), observeDrafts(): Flow<List<ScanSessionEntity>> (state != DONE, updatedAt desc), byBook(bookId), setState(id, state, now), resetExporting(): Int, delete(id) }`; `ScanPageDao { insert, update, pages(sessionId) sıralı, observe(sessionId), count(sessionId), maxPosition(sessionId), updatePositions(List<Pair<id,pos>>) @Transaction, delete(id) }`; `UserWordDao { upsert, all(): List, contains(word), clear() }`; `CorrectionDao { bump(recognized, corrected, now) @Transaction, forRecognized(recognized): List (count desc), clear() }`; `BookDao` + `setOrigin(id, origin, meta)`, `replaceFile(id, sha256, size, pageCount)` (`textRevision = textRevision + 1`), `observeById(id): Flow<BookEntity?>`.
  - `OkumaHaneDatabase` `version = 3`, `autoMigrations = [AutoMigration(1, 2)]`, `get()`/`inMemory()` `.addMigrations(MIGRATION_2_3)`.

- [ ] **Step 1: Failing tests** `OkumaHaneMigrationTest` (mevcut sınıfa): `migrates2To3KeepingBooksAndAddingOrigin` (v2'de kitap + `page_texts` + `segment_translations` + `book_settings` satırı → v3'te hepsi aynen; `origin == 'imported'`, `originMeta IS NULL`, `textRevision == 0`), `scanTablesExistAfterMigration` (oturum + sayfa eklenir, kitap silinince `bookId`'li oturum ve sayfaları da silinir), `migrates1To3` (1→2 otomatik + 2→3 elle zincir).
- [ ] **Step 2: Failing tests** `ScanDaoTest` (Robolectric): `draftsExcludeDoneAndSortByUpdated`, `pagesOrderedByPosition`, `updatePositionsIsAtomic`, `resetExportingTurnsExportingIntoDraft`, `correctionBumpCountsRepeats` (iki `bump` → `count == 2`), `userWordUpsertKeepsFirstCreatedAt`.
- [ ] **Step 3: Run** `$S/te/gtest.sh testFullDebugUnitTest --tests 'dev.davidv.translator.library.data.ScanDaoTest'` → FAIL.
- [ ] **Step 4:** Uygula. `$S/te/gtest.sh kspFullDebugKotlin` → `app/schemas/…/3.json` oluşur; `MIGRATION_2_3` içindeki `CREATE TABLE`/`CREATE INDEX` metinleri `3.json`'daki `createSql` ile karakter karakter aynı (`{TABLE_NAME}` yerine ad).
- [ ] **Step 5: Run** birim testleri → PASS; `$S/te/run.sh dev.davidv.translator.library.data.OkumaHaneMigrationTest` → OK (3 yeni + mevcut). Tüm birim paketi yeşil (BookEntity kurucuları varsayılan değerli olduğundan mevcut testler değişmez).
- [ ] **Step 6:** `$S/ktlint`, minSdk grep. `docs/DECISIONS.md`: "Room v3 elle göç; `textRevision` sütunu `replaceScanFile` önbellek geçersizliği için".
- [ ] **Step 7: Commit** `feat(library): Room v3 with book origin, text revision and scan session tables` (CI artifact `room-schemas` ile fark Task 11 Step 10'da denetlenir; fark varsa CI'nın 3.json'ı ayrı commit: `build: commit Room schema v3 generated by CI`).

### Task 4: `QuadEditorCanvas` taşıma, DocAlign regresyonu, DocAligner lisans kararı, T0 turu

**Files:**
- Test (önce): `app/src/androidTest/java/dev/davidv/translator/library/scan/DocAlignRegressionTest.kt`
- Create: `app/src/main/java/dev/davidv/translator/ui/components/QuadEditor.kt`
- Modify: `app/src/main/java/dev/davidv/translator/ui/components/DocAlignActivity.kt` (yalnız taşınan kodu siler, `import` ekler)
- Create: `app/src/main/java/dev/davidv/translator/library/scan/DetectorPolicy.kt`
- Modify: `docs/DECISIONS.md`, `docs/PROGRESS.md`

**Interfaces:**
- Produces (`dev.davidv.translator.ui.components`, `internal`): `QuadEditorCanvas(image: ImageBitmap, originalBitmap: Bitmap, imageSize: IntSize, corners: List<Offset>, onCornersChange: (List<Offset>) -> Unit, detectQuad: suspend (Bitmap) -> DocumentDetection?, onDetectingChange: (Boolean) -> Unit, modifier: Modifier = Modifier)` ve yardımcıları `computeFitCenter`, `imageToScreen`, `screenToImage`, `drawQuadOverlay`, `quadToOffsets`, `offsetsToQuad` — gövdeler aynen taşınır; tek fark `modifier` parametresi (varsayılan, DocAlign geçmez). Köşe tutamaçlarına `semantics { contentDescription = "Sol üst köşe" … }` + `testTag("quad-corner-0..3")`.
- Produces (`dev.davidv.translator.library.scan`): `object DetectorPolicy { const val DOC_ALIGNER_WEIGHTS_LICENSE_VERIFIED: Boolean; fun useModel(packInstalled: Boolean): Boolean = DOC_ALIGNER_WEIGHTS_LICENSE_VERIFIED && packInstalled; fun offerPack(): Boolean = DOC_ALIGNER_WEIGHTS_LICENSE_VERIFIED }`.

- [ ] **Step 1: Failing/kanıt testi önce (taşımadan).** `DocAlignRegressionTest`: test içinde 1200×900 sentetik "masa + beyaz sayfa" JPEG'i (Canvas) cache'e yazılır, `DocAlignActivity` `EXTRA_INPUT_URI`/`EXTRA_OUTPUT_URI` ile başlatılır: `cornerDragMovesQuadAndConfirmWritesWarpedImage` (köşe 0 sürüklenir → onay → `RESULT_OK`, çıktı görüntüsünün boyutları sürüklenmiş dörtgenin `suggested_output_dims`'ine ±2 px), `cancelReturnsCanceled`, `switchToRectReturnsSwitchResult`. Etiketler mevcut değilse önce yalnız `testTag` eklenir (davranış aynı). `$S/te/run.sh dev.davidv.translator.library.scan.DocAlignRegressionTest` → **taşımadan önce OK**.
- [ ] **Step 2:** Taşı. Aynı komut → OK (değişmeden). `git diff --stat` DocAlign dosyasında yalnız silme ve import.
- [ ] **Step 3: DocAligner ağırlık lisansı.** DocsaidLab DocAligner deposu ve model kartı (düz UA) okunur: kod lisansı, ağırlık lisansı, eğitim verisi kısıtı. Ağırlık için açık, GPL-3.0 ile uyumlu izin yazılıysa `DOC_ALIGNER_WEIGHTS_LICENSE_VERIFIED = true`; aksi her durumda `false` (klasik algılayıcı varsayılan, paket önerilmez). Kaynak bağlantıları ve sonuç DECISIONS'a.
- [ ] **Step 4:** `$S/ktlint`, minSdk grep. Birim paketi yeşil.
- [ ] **Step 5: T0 turu** (Global "Aşama turu yordamı"; Rust değişmediği için son CI `.so`'su yeterli): Dil yöneticisinden Türkçe paket indirme (özet doğrulandı günlüğü `adb logcat -s PackInstaller`), DocAlign akışı (görüntü çevirisi → köşe düzenleyici), kamera izni ret/kalıcı ret ekranları (`pm revoke`), mevcut kitaplık ve okuyucu (göç sonrası kitaplar duruyor: 5556'da v2 DB'li önceki sürüm kuruluyken güncelleme kurulumu). Ekranlar `~/OkumaHane-ekranlar/T0/`.
- [ ] **Step 6:** PROGRESS'e T0 sonuçları (test sayıları, tur, "5554 bekliyor" ise belirtilir). **Commit** `refactor(ui): move the quad editor to a shared component behind a DocAlign regression test`

## T1 — Tarayıcı

### Task 5: Rust sayfa işleme — `scan/enhance.rs`

**Files:**
- Modify: `app/src/main/bindings/Cargo.toml` (Global Constraints'teki bağımlılıklar ve `scan` özelliği), `app/src/main/bindings/src/lib.rs` (`#[cfg(feature = "scan")] pub mod scan;`)
- Create: `app/src/main/bindings/src/scan/mod.rs`, `scan/enhance.rs`
- Test: aynı dosyalarda `#[cfg(test)] mod tests`

**Interfaces:**
- Produces (`bindings::scan`):
  - `#[derive(uniffi::Object)] pub struct CancelToken` — `#[uniffi::constructor] fn new() -> Arc<Self>`, `fn cancel(&self)`, `fn is_cancelled(&self) -> bool`; içerde `AtomicBool`.
  - `#[derive(Debug, thiserror::Error, uniffi::Error)] pub enum ScanError { Cancelled, Io { reason: String }, InvalidInput { reason: String }, Model { reason: String }, Pdf { reason: String } }`.
  - `#[derive(uniffi::Enum)] pub enum ColorMode { Color, Gray, BlackWhite }`; `#[derive(uniffi::Enum)] pub enum PageEncoding { Jpeg, Bilevel }`.
  - `#[derive(uniffi::Record)] pub struct FilterParams { pub brightness: f32 /* -1..1, 0 */, pub contrast: f32 /* 0.5..2, 1 */, pub sharpness: f32 /* 0..2, 0.5 */, pub shadow_removal: bool, pub denoise: bool, pub deskew: bool }`.
  - `#[derive(uniffi::Record)] pub struct ProcessRequest { pub original_path: String, pub quad: DocumentQuad /* orijinal piksel */, pub rotation_quarters: u8, pub mode: ColorMode, pub params: FilterParams, pub output_path: String }`.
  - `#[derive(uniffi::Record)] pub struct ProcessedPageInfo { pub width: u32, pub height: u32, pub encoding: PageEncoding, pub deskew_degrees: f32 }`.
  - `#[uniffi::export] pub fn process_page(request: ProcessRequest, cancel: Arc<CancelToken>) -> Result<ProcessedPageInfo, ScanError>` — sıra sabit: çöz (uzun kenar ≤ `MAX_LONG_SIDE = 3508`; quad aynı ölçekle) → `translator::doc_align::warp(…, postprocess = false)` (`suggested_output_dims`, sonra 3508 sınırı) → çeyrek döndürme → ince eğiklik (¼ ölçek ikili, ±3°, 0,25° adım, izdüşüm profili varyansı en büyük açı; `deskew` kapalıysa 0) → aydınlatma (¼ ölçek maksimum filtre + kutu bulanıklık arka plan, `out = I / bg × 255`, renkte kanal başına) → gürültü (SB: 3×3 medyan; gri/renk: kutu-yönlendirmeli) → ayar (parlaklık, kontrast, ayrılabilir Gauss unsharp) → CLAHE (Gri/Renk luma; SB'de yok) → SB ise Sauvola şeritli → çıktı: Renk/Gri `JPEG q92`, SB `PNG L8 (0/255)`. Yazım `output_path + ".part"` → `sync_all` → `rename`. Her aşama arasında `cancel` → `ScanError::Cancelled` ve `.part` silinir.
  - İç (test edilir, `pub(crate)`): `decode_capped(path: &Path, max_long: u32) -> Result<(RgbImage, f32 /*ölçek*/), ScanError>`, `normalize_illumination_gray(img: &mut GrayImage)`, `normalize_illumination_rgb(img: &mut RgbImage)`, `clahe_gray(img: &mut GrayImage, clip_limit: f32, tiles: u32)`, `sauvola(img: &GrayImage, window: u32, k: f32, strip_rows: u32) -> GrayImage`, `sauvola_full_reference(img: &GrayImage, window: u32, k: f32) -> GrayImage` (yalnız test), `median3(img: &GrayImage) -> GrayImage`, `unsharp_gray(img: &mut GrayImage, sigma: f32, amount: f32)`, `estimate_skew_degrees(binary_quarter: &GrayImage) -> f32`, `rotate_small(img, degrees)`.

- [ ] **Step 1: Failing tests** (`enhance.rs`):
  - `homography_round_trip` — bilinen dörtgenle çarpıtılmış sentetik ızgara `warp` ile düzelir; köşe pikselleri ±1,5 px.
  - `illumination_removes_synthetic_shadow` — düz gri 200 sayfa × doğrusal gölge (sol 0,4 → sağ 1,0) → normalize sonrası arka plan standart sapması < 6 ve metin pikselleri ≤ 80.
  - `clahe_raises_low_contrast` — 110–140 aralıklı görüntü → çıktı aralığı ≥ 120 seviye; tek renkli görüntü değişmez (±1).
  - `sauvola_strips_equal_full_integral` — rastgele (tohumlu) 1700×2300 gri: `sauvola(…, strip_rows = 64)` == `sauvola_full_reference` piksel piksel; ve `strip_rows` 1, 37, 2300 için de eşit.
  - `sauvola_memory_is_strip_bounded` — 2480×3508'de şerit tamponu bayt sayısı (`SauvolaScratch::bytes()`) < 16 MB.
  - `median_removes_salt_and_pepper`; `unsharp_increases_edge_contrast`.
  - `skew_estimate_recovers_rotation` — yatay çizgili sentetik metin `+1,75°` döndürülür → tahmin `-1,75 ± 0,25`.
  - `process_page_writes_jpeg_or_png_by_mode` — Renk → JPEG (SOI `FF D8`), SB → PNG yalnız 0/255; `.part` kalmaz.
  - `cancel_between_stages_removes_part` — önceden iptal edilmiş token → `Cancelled`, çıktı ve `.part` yok.
  - `extremeAspectAndHugeImageAreCapped` (Review Focus 5) — 12000×1000 JPEG ve 8200×6150 JPEG → `decode_capped` uzun kenar 3508, en-boy ±0,5 %; `process_page` panik yok.
  - `output_has_no_metadata` — çıktı dosyasında `Exif`, `GPS` baytları yok.
- [ ] **Step 2: Run** `$S/engine-test/mac-check.sh test --lib --no-default-features --features scan scan::enhance` → derleme hatası.
- [ ] **Step 3:** Uygula. Varsayılanlar (`DEFAULT_*` sabitleri) uygulayıcının; Sauvola `k` ve pencere test görüntülerinde doğrulanır.
- [ ] **Step 4: Run** aynı komut → PASS; clippy temiz; `Cargo.lock` `+name` sayısı 0.
- [ ] **Step 5: Commit** `feat(scan): page processing with warp, deskew, shadow removal, CLAHE and strip Sauvola`

### Task 6: Rust köşe bulma, sentetik tarama seti ve CI Rust host işi

**Files:**
- Create: `app/src/main/bindings/src/scan/detect.rs`, `app/src/main/bindings/src/scan/synth.rs` (`#[cfg(any(test, feature = "scan-eval"))]`), `app/src/main/bindings/examples/scan_eval.rs`
- Modify: `app/src/main/bindings/Cargo.toml` (`scan-eval = ["scan"]`, `[[example]] scan_eval required-features = ["scan-eval"]`)
- Modify: `.github/workflows/build.yml` (yeni iş `rust-host`)

**Interfaces:**
- Consumes: Task 5 `ScanError`, `decode_capped`; `CatalogHandle::detect_document_quad` (bindings `uniffi_catalog.rs`), `translator::doc_align_refine::{refine_quad_with_quality, QuadQuality}`.
- Produces:
  - `#[derive(uniffi::Enum)] pub enum QuadSource { Model, Classic, Fallback }`
  - `#[derive(uniffi::Record)] pub struct QuadDetection { pub quad: DocumentQuad /* orijinal piksel */, pub source: QuadSource, pub quality: QuadQuality }`
  - `#[uniffi::export] pub fn detect_page_quad(catalog: Option<Arc<CatalogHandle>>, image_path: String, use_model: bool) -> Result<QuadDetection, ScanError>` — ≤ 1024 px kopya; `use_model && catalog` → DocAligner + `refine_quad_with_quality`; `Bad`/hata/paket yok → `classic_quad`; o da `None` → `inset_quad` (%5 içeri, `Fallback`, `Bad`).
  - `#[uniffi::export] pub fn detect_quad_rgba(rgba: Vec<u8>, width: u32, height: u32) -> QuadDetection` (yalnız klasik; T3 canlı önizleme).
  - `pub(crate) fn classic_quad(gray: &GrayImage) -> Option<(DocumentQuad, f32)>` — ≤ 640 px; Sobel → Hough çizgileri → dört çizgi kesişiminden dörtgen adayları → alan (≥ %20), dışbükeylik, kenar desteği puanı → `refine_quad_with_quality`.
  - `pub(crate) fn inset_quad(w: u32, h: u32) -> DocumentQuad`.
  - `synth.rs`: `pub fn synth_scan_photo(seed: u64, w: u32, h: u32) -> SynthPhoto { pub rgb: RgbImage, pub truth: DocumentQuad, pub clean: GrayImage }` — temiz sayfa `test_pdf.rs` ile yazılan Türkçe metinli PDF'in MuPDF çizimidir; masa dokusu, rastgele perspektif, yumuşak gölge, düşük ışık, Gauss bulanıklık, JPEG q80.
  - `examples/scan_eval.rs`: `--count N --seed S --out DIR` → köşe hatası (köşegenin %'si; medyan, %95'lik), kaynak/kalite dağılımı, SB F-ölçüsü (temiz ikiliye göre), sayfa başı bayt; `--write-jpegs` ile tur için `$S/te/synth/`.

- [ ] **Step 1: Failing tests** (`detect.rs`):
  - `classic_detector_meets_corner_targets_on_synthetic_set` — tohum 1..=40: medyan köşe hatası ≤ %1,5, %95'lik ≤ %4, `Fallback` sayısı ≤ 2.
  - `no_document_falls_back_to_inset` — düz doku → `Fallback`, köşeler %5 içeride.
  - `model_missing_uses_classic` — `use_model = true`, `catalog = None` → `Classic`.
  - `quad_is_in_original_pixels` — 4000×3000 girdide dönen köşeler 4000×3000 ölçeğinde.
  - `bw_f_measure_on_shadowed_synthetic` — 10 sentetik sayfa `process_page(BlackWhite)` → temiz ikiliye karşı F ≥ 0,90.
  - `#[ignore] printed_ocr_cer_drops_after_processing` (`OKUMAHANE_OCR_MODELS`) — işlenmiş sayfada Latin v5 CER < işlenmemiş CER.
- [ ] **Step 2: Run** `$S/engine-test/mac-check.sh test --lib --no-default-features --features scan scan::detect` → FAIL. Uygula. → PASS; clippy.
- [ ] **Step 3:** `$S/engine-test/mac-check.sh run --no-default-features --features scan-eval --example scan_eval -- --count 200 --seed 7 --out $S/te/eval-scan --write-jpegs $S/te/synth` → rapor terminale ve `$S/te/eval-scan/report.json`; sayılar Task 11'de PROGRESS'e.
- [ ] **Step 4: CI işi `rust-host`.** `build.yml`'e `rust-host` işi: aynı Docker görüntüsü, `cargo test --manifest-path app/src/main/bindings/Cargo.toml --lib --no-default-features --features scan scan::` ve `cargo run … --example scan_eval -- --count 40 --seed 7 --out eval-data/scan` (köşe hedefleri `scan_eval --assert-targets` ile kapı). `eval-data/` `.gitignore`'a eklenir. Linux host derlemesi translator-rs/MNN/MuPDF nedeniyle kırılırsa iş `continue-on-error` yapılmaz: neden PROGRESS'e "BLOCKED" yazılır, Mac doğrulaması sürer ve Task 11 push'unda kullanıcıya bildirilir.
- [ ] **Step 5: Commit** `feat(scan): document corner detection with a classic fallback and a synthetic scan-quality set`

### Task 7: Rust akışlı PDF yazıcı — Görüntü modu

**Files:**
- Create: `app/src/main/bindings/src/scan/pdf_writer.rs`, `app/src/main/bindings/src/scan/g4.rs`
- Create: `app/src/main/bindings/tests/pdf_writer_memory.rs` (kendi `#[global_allocator]` sayacıyla ayrı test ikilisi)

**Interfaces:**
- Consumes: Task 5 `PageEncoding`, `ScanError`, `CancelToken`.
- Produces:
  - `#[derive(uniffi::Enum)] pub enum QualityPreset { Small, Balanced, High }` — Renk/Gri: `Small` 150 dpi q60, `Balanced` 200 dpi q75, `High` 300 dpi q85; SB her ön ayarda G4 300 dpi. İşlenmiş görüntü nominal 300 dpi sayılır: dışa aktarmada `scale = preset_dpi / 300`, `MediaBox = işlenmiş_px / 300 × 72` pt (ön ayardan bağımsız sayfa boyutu).
  - `#[derive(uniffi::Enum)] pub enum PdfPageMode { Image, Hybrid, Text }`
  - `#[derive(uniffi::Record)] pub struct PdfMeta { pub title: String, pub created_at_epoch_s: i64, pub origin: String /* scan|handwriting */, pub subject: Option<String> }`
  - `#[derive(uniffi::Record)] pub struct PdfPageInput { pub processed_path: String, pub encoding: PageEncoding, pub mode: PdfPageMode, pub verified: bool, pub recognizer: Option<String> }` — bu görevde yalnız `Image`; `Hybrid`/`Text` → `InvalidInput`. Task 12 kayda `pub recognized: Option<RecognizedPage>`, Task 17 `pub append_original: bool` ekler.
  - `#[derive(uniffi::Object)] pub struct ScanPdfWriter` — `#[uniffi::constructor] fn create(output_path: String, meta: PdfMeta, preset: QualityPreset) -> Result<Arc<Self>, ScanError>` (`output_path + ".part"` açılır, başlık yazılır); `fn add_page(&self, page: PdfPageInput, cancel: Arc<CancelToken>) -> Result<PageWriteResult, ScanError>`; `fn finish(&self) -> Result<PdfWriteSummary, ScanError>` (sayfa ağacı, Info, xref, trailer, `sync_all`, `rename`); `fn abort(&self)` (`.part` siler; `Drop` da siler).
  - `#[derive(uniffi::Record)] pub struct PageWriteResult { pub pdf_pages: u32, pub bytes: u64, pub searchable: bool }`; `#[derive(uniffi::Record)] pub struct PdfWriteSummary { pub page_count: u32, pub bytes: u64, pub searchable_pages: u32 }`.
  - `#[uniffi::export] pub fn estimate_page_bytes(processed_path: String, encoding: PageEncoding, preset: QualityPreset) -> Result<u64, ScanError>` (sayfayı ön ayarla belleğe kodlar, uzunluğu döner).
  - `#[uniffi::export] pub fn verify_scan_pdf(path: String, expected_pages: u32) -> Result<(), ScanError>` — MuPDF açar, sayfa sayısı eşit, ilk sayfa 72 dpi çizilir ve tamamen tek renk değil.
  - İç: `pub(crate) struct PdfStream<W: Write> { offsets: Vec<u64>, pos: u64, … }` — `fn new(w) -> io::Result<Self>`, `fn reserve(&mut self) -> u32`, `fn object(&mut self, id: u32, body: &[u8])`, `fn stream(&mut self, id: u32, dict: &str, data: &[u8])`, `fn finish(self, root: u32, info: u32) -> io::Result<W>`. Bellekte yalnız ofsetler, sayfa nesne kimlikleri ve yazı tipi nesneleri tutulur.
  - `g4.rs`: `pub(crate) fn encode_g4(bilevel: &GrayImage) -> Vec<u8>` (`fax::encoder`, `K -1`, `BlackIs1 false`); `pub(crate) fn decode_g4(data: &[u8], w: u32, h: u32) -> GrayImage` (yalnız test, `fax::decoder`).
  - Üst veri: Info yalnız `/Producer (OkumaHane)`, `/CreationDate (D:YYYYMMDDHHmmSSZ)`, `/Title` (UTF-16BE + BOM), varsa `/Subject`, `/OkumaHaneOrigin`. Sayfa sözlüğünde `/OkumaHaneMode`, `/OkumaHaneVerified`, varsa `/OkumaHaneRecognizer`. XMP yok.

- [ ] **Step 1: Failing tests** (`pdf_writer.rs`, `g4.rs`):
  - `g4_round_trip_with_fax_and_mupdf` — sentetik 2480×3508 ikili sayfa: `decode_g4(encode_g4(x)) == x`; aynı veriyle yazılan tek sayfalık PDF MuPDF ile 300 dpi çizilince piksel piksel `x`.
  - `jpeg_embedded_as_is` — PDF'teki `/DCTDecode` akışı `estimate_page_bytes` ile aynı kodlayıcı çıktısına bayt bayt eşit (tek kodlama).
  - `mediabox_from_processed_pixels` — 2480×3508 → `[0 0 595.2 841.92]` ±0,01, üç ön ayarda aynı.
  - `three_pages_open_in_mupdf_and_verify` — `verify_scan_pdf(path, 3)` Ok; `(path, 4)` Err.
  - `metadata_has_no_forbidden_fields` — kaynak yol `…/gizlidizin/orig_1.jpg`: çıktı baytlarında `gizlidizin`, `Exif`, `GPS`, `Make`, `Model`, `/Author`, `XMP` yok; MuPDF ile okunan `Title` "Tarama 23 Ara 2026 14.05 — Çğış" aynen.
  - `abort_and_drop_remove_part`; `cancelled_add_page_keeps_writer_abortable`.
  - `writer_io_error_removes_part` — yazımı N. bayttan sonra hata veren `Write` → `ScanError::Io`, `.part` yok.
  - `tests/pdf_writer_memory.rs`: `three_hundred_pages_peak_is_bounded` — aynı 2480×3508 gri JPEG baytlarıyla 300 sayfa; ilk sayfadan sonra tepe tahsis artışı < 50 MB ve sayfa 10 ile sayfa 300 tepe farkı < 1 MB.
- [ ] **Step 2: Run** `$S/engine-test/mac-check.sh test --lib --no-default-features --features scan scan::pdf_writer scan::g4` ve `$S/engine-test/mac-check.sh test --no-default-features --features scan --test pdf_writer_memory` → FAIL. Uygula. → PASS; clippy; `Cargo.lock` `+name` 0.
- [ ] **Step 3:** `rust-host` CI işine `--test pdf_writer_memory` eklenir.
- [ ] **Step 4: Commit** `feat(scan): streaming PDF writer with JPEG passthrough and CCITT G4 pages`

### Task 8: Kotlin oturum katmanı — `ScanRepository`, `ScanEngine`

**Files:**
- Create: `app/src/main/java/dev/davidv/translator/library/scan/session/ScanRepository.kt`, `ScanModels.kt`, `ScanFiles.kt`, `ScanDefaults.kt`
- Create: `app/src/main/java/dev/davidv/translator/library/scan/engine/ScanEngine.kt`, `NativeScanEngine.kt`
- Create: `app/src/debug/java/dev/davidv/translator/library/scan/testing/FakeScanEngine.kt`
- Modify: `TranslatorApplication.kt` (`scanRepository`, `scanEngine`, `@VisibleForTesting scanEngineOverride`; açılışta `recoverInterrupted()` + `cleanupOrphans()`)
- Test: `app/src/test/java/dev/davidv/translator/library/scan/session/ScanRepositoryTest.kt` (Robolectric, bellek içi DB + geçici dizin), `ScanDefaultsTest.kt` (saf JVM)

**Interfaces:**
- Consumes: Task 2 `MetadataStripper`, Task 3 DAO'lar, Task 5–7 uniffi türleri.
- Produces (`dev.davidv.translator.library.scan.session`):
  - `enum class ScanKind { DOCUMENT, HANDWRITING }`, `enum class ScanState { DRAFT, EXPORTING, DONE }`, `enum class ReviewState { NOT_REVIEWED, PARTIAL, REVIEWED }`, `enum class RecognitionStatus { NONE, DONE, FAILED, CANCELLED, NO_PACK, NO_TEXT }`.
  - `data class ScanDefaults(val colorMode: ColorMode, val recognizerId: String, val keepOriginals: Boolean)`; `fun scanDefaults(kind: ScanKind): ScanDefaults` — `DOCUMENT → (GRAY, "printed-ppocr", false)`, `HANDWRITING → (COLOR, "handwriting-tr", true)`.
  - `sealed interface AddPageResult { data class Added(val page: ScanPageEntity); data class Rejected(val reason: RejectReason); object SessionFull; object NoSpace }`.
  - `class ScanRepository(db: OkumaHaneDatabase, scanRoot: File /* noBackupFilesDir/scan */, stripper: MetadataStripper, clock: () -> Long, ioDispatcher: CoroutineDispatcher)`:
    - `suspend fun createSession(kind: ScanKind, title: String): ScanSessionEntity`
    - `fun observeDrafts(): Flow<List<ScanSessionEntity>>`; `fun observePages(sessionId: String): Flow<List<ScanPageEntity>>`
    - `suspend fun addCapturedPage(sessionId: String, write: (File) -> Unit): AddPageResult` — sıra katı: `orig_<uuid>.jpg.part`'a yaz → `sync` → `rename` → satır ekle (`position = max + 1`). Satır eklenemezse dosya silinir.
    - `suspend fun importPickedImages(sessionId: String, items: List<PickedImage>): ImportPickedResult` — `PickedImage(open: () -> InputStream, mimeType: String?)`; her biri `MetadataStripper` ile; `ImportPickedResult(added: Int, rejected: Int, stoppedFull: Boolean)`.
    - `suspend fun updatePage(page: ScanPageEntity)`; `suspend fun reorder(sessionId: String, orderedIds: List<String>)`
    - `suspend fun replaceOriginal(pageId: String, write: (File) -> Unit): AddPageResult` — yeni orijinal yazılıp satır güncellenir, ancak sonra eski dosya silinir; quad/işlenmiş sıfırlanır.
    - `suspend fun deletePage(pageId: String)` (satır + dosyalar; geri alma penceresini düzenleyici VM tutar).
    - `suspend fun setState(sessionId: String, state: ScanState)`; `suspend fun recoverInterrupted(): Int` (EXPORTING → DRAFT, `*.part` silinir); `suspend fun cleanupOrphans(): Int` (satırı olmayan oturum dizinleri ve satırların göstermediği dosyalar; taslaklar asla).
    - `suspend fun finishSession(sessionId: String, bookId: String, keepOriginals: Boolean, originalsDir: File)` — açıksa `orig_*`, `rec_*` → `originalsDir` (`books/<id>_orig/`), oturum `DONE` + `bookId`; kapalıysa oturum dizini ve satırı silinir.
    - `fun hasSpaceFor(estimatedBytes: Long): Boolean` (`usableSpace ≥ estimated + LibraryRepository.MIN_FREE_BYTES`); `fun sessionBytes(sessionId: String): Long`.
    - `companion object { const val MAX_PAGES = 200 }`.
  - `ScanFiles`: `fun sessionDir(id)`, `fun original(sessionId, name)`, `fun processed(…)`, `fun recognition(…)`.
- Produces (`…scan.engine`): `interface ScanEngine { fun detectQuad(imagePath: String, useModel: Boolean): QuadDetection; fun processPage(request: ProcessRequest, cancel: CancelToken): ProcessedPageInfo; fun estimatePageBytes(path: String, encoding: PageEncoding, preset: QualityPreset): Long; fun openWriter(outputPath: String, meta: PdfMeta, preset: QualityPreset): ScanPdfWriter; fun verifyPdf(path: String, expectedPages: Int) }`; `class NativeScanEngine(catalog: () -> CatalogHandle?) : ScanEngine`. `FakeScanEngine` (debug): gerçek `.so` gerektirmez; `processPage` girdiyi kopyalar, `detectQuad` `%5` içeri döner, çağrıları kaydeder.

- [ ] **Step 1: Failing tests** `ScanRepositoryTest`:
  - `captureWritesFileBeforeRow` — `write` içinde satır yok (DAO sorgusu boş), dönüşte dosya + satır var; `write` fırlatırsa satır yok, `.part` yok.
  - `corruptPickedImageIsSkippedOthersImported` (Review Focus 2) — 10 öğe: 1 boş, 1 bozuk, 1 PNG (yön 6), 7 JPEG → `added == 8`, `rejected == 2`; PNG'den gelen sayfa dikey; hiçbir sayfada üst veri yok; `position` 0..7 boşluksuz.
  - `sessionFullAt200` — 200. sayfadan sonra `SessionFull`, dosya yazılmaz.
  - `noSpaceRejectsBeforeWriting` (`usableSpace` enjekte edilir).
  - `recaptureKeepsOldOriginalUntilNewIsStored` — `write` fırlatınca eski dosya ve satır aynen.
  - `reorderIsAtomic`, `deleteRemovesRowAndFiles`.
  - `recoverInterruptedResetsExportingAndDeletesParts`.
  - `cleanupOrphansNeverDeletesDrafts` — satırlı taslak dizini kalır; satırsız dizin ve satırların göstermediği `orig_x.jpg` silinir.
  - `finishMovesOriginalsWhenKept` / `finishDeletesSessionWhenNotKept`.
  - `ScanDefaultsTest`: iki türün tablosu.
- [ ] **Step 2: Run** `$S/te/gtest.sh testFullDebugUnitTest --tests 'dev.davidv.translator.library.scan.session.*'` → FAIL. Uygula. → PASS. `$S/ktlint`, minSdk grep.
- [ ] **Step 3: Commit** `feat(scan): scan sessions with disk-first page capture, drafts and recovery`

### Task 9: Tarayıcı ekranı — çekim, galeri, köşe onayı

**Files:**
- Create: `app/src/main/java/dev/davidv/translator/library/scan/capture/ScanCaptureScreen.kt`, `ScanCaptureViewModel.kt`, `CameraController.kt`, `QuadConfirmSheet.kt`, `ScanDraftsScreen.kt`
- Modify: `ui/screens/TranslatorApp.kt` (rotalar `scan`, `scan/{sessionId}`), `library/ui/LibraryScreen.kt` ("Tara" eylemi, `testTag("library-scan")`), `res/values*/strings.xml`
- Test: `app/src/test/java/dev/davidv/translator/library/scan/capture/ScanCaptureViewModelTest.kt` (Robolectric, `FakeScanEngine`), `app/src/androidTest/java/dev/davidv/translator/library/scan/ScanCaptureScreenTest.kt`

**Interfaces:**
- Consumes: Task 2 `CameraPermissionGate`, Task 4 `QuadEditorCanvas`, `DetectorPolicy`, Task 8 `ScanRepository`, `ScanEngine`.
- Produces:
  - `class ScanCaptureViewModel(repo: ScanRepository, engine: ScanEngine, heavy: HeavyWorkQueue, policy: DetectorPolicy, prefs: SharedPreferences)` — `val state: StateFlow<CaptureUiState>`; `fun startSession(kind: ScanKind)`, `fun resume(sessionId: String)`, `fun onCaptured(write: (File) -> Unit)`, `fun onPicked(items: List<PickedImage>)`, `fun acceptQuad(pageId, quad, alwaysAccept: Boolean)`, `fun correctQuad(pageId)`. Algılama çekimden sonra `heavy.run(PRIORITY_VISIBLE_PAGE)` içinde; sonuç `quadSource`'a yazılır.
  - `data class CaptureUiState(val sessionId: String?, val kind: ScanKind, val pageCount: Int, val lastThumbnail: File?, val pendingQuad: PendingQuad?, val message: CaptureMessage?, val busy: Boolean)`; `enum class CaptureMessage { CAMERA_FAILED, PICK_REJECTED, SESSION_FULL, NO_SPACE, EDGES_NOT_FOUND, OFFER_DETECT_PACK }`.
  - `@Composable fun ScanCaptureScreen(sessionId: String?, onOpenEditor: (String) -> Unit, onBack: () -> Unit)` — CameraX `ImageCapture` (`CAPTURE_MODE_MAXIMIZE_QUALITY`, `ResolutionSelector` en çok 12 MP), `OutputFileOptions` doğrudan `orig_*.jpg.part`'a (Bitmap yok); ses tuşları deklanşör; `PickMultipleVisualMedia(50)`; kamera hatasında "Kamera açılamadı." + "Tekrar dene" + sistem kamerası (`ACTION_IMAGE_CAPTURE`, FileProvider `cache-path`) yedeği; `DisposableEffect` ile `setNarrationBlocked(true/false)`; duraklatınca CameraX bırakılır. Telefon dikey: önizleme + alt çubuk; tablet yatay: önizleme + sağda 2 sütunlu sayfa ızgarası (spec çizimleri).
  - `@Composable fun ScanDraftsScreen(onResume: (String) -> Unit, onNew: (ScanKind) -> Unit)` — "Yarım kalan taramalar".

| Anahtar | en | tr |
|---|---|---|
| `scan_title` | Scan | Tara |
| `scan_kind_document` | Document | Belge |
| `scan_kind_handwriting` | Handwriting | El yazısı |
| `scan_capture` | Take photo | Çek |
| `scan_gallery` | Gallery | Galeri |
| `scan_camera_failed` | Camera couldn't be opened. | Kamera açılamadı. |
| `scan_retry` | Try again | Tekrar dene |
| `scan_quad_accept` | Accept | Kabul |
| `scan_quad_correct` | Adjust | Düzelt |
| `scan_quad_always_accept` | Always accept | Hep kabul et |
| `scan_edges_manual` | Adjust the corners by hand | Köşeleri elle ayarlayın |
| `scan_offer_detect_pack` | Download %1$s pack for automatic edge finding | Otomatik kenar bulma için %1$s paket indir |
| `scan_drafts` | Unfinished scans | Yarım kalan taramalar |
| `scan_pick_rejected` | %1$d images couldn't be read and were skipped | %1$d görüntü okunamadı, atlandı |
| `scan_session_full` | A scan can have at most %1$d pages | Bir taramada en çok %1$d sayfa olur |
| `scan_no_space` | Not enough space. Free up space. | Yer yok. Yer açın. |

- [ ] **Step 1: Failing tests** `ScanCaptureViewModelTest`: `captureAddsPageThenDetects` (sayfa sayısı önce artar, algılama sonra `heavy`'de öncelik 2), `badQualityShowsManualCornersMessage`, `packOfferShownOnceWhenPolicyAllows` (`DetectorPolicy.offerPack()` false iken hiç), `alwaysAcceptSkipsSheetNextTime`, `pickedRejectedCountShown`, `sessionFullStopsCapture`.
- [ ] **Step 2: Failing tests** `ScanCaptureScreenTest` (`app.scanEngineOverride = FakeScanEngine()`, kamera izni `pm grant`): `galleryPickAddsPages` (Photo Picker yerine `ActivityResultRegistry` sahte sonucu), `narrationBlockedWhileOpenAndNotResumedAfter` (anlatım `FakeNarrationSynth` ile çalarken ekran açılır → `PAUSED`; çıkınca `PAUSED` kalır), `draftsListedAndResumable`, `controlsAre48dpAndLabelledAtFontScale2` (telefon `DpSize(400.dp, 800.dp)` ve tablet `DpSize(1006.dp, 600.dp)`), `permissionDeniedStillOffersGallery`.
- [ ] **Step 3: Run** `$S/te/gtest.sh testFullDebugUnitTest --tests '*.scan.capture.*'` → FAIL. Uygula. → PASS. `$S/te/run.sh dev.davidv.translator.library.scan.ScanCaptureScreenTest` → OK. `$S/ktlint`, minSdk grep.
- [ ] **Step 4: Commit** `feat(scan): scanner screen with camera capture, gallery import and corner confirmation`

### Task 10: Sayfa düzenleyici

**Files:**
- Create: `app/src/main/java/dev/davidv/translator/library/scan/editor/PageEditorScreen.kt`, `PageEditorViewModel.kt`, `PagePreviewScreen.kt`, `FilterSheet.kt`
- Modify: `TranslatorApp.kt` (rota `scan/{sessionId}/pages`), `res/values*/strings.xml`
- Test: `app/src/test/java/dev/davidv/translator/library/scan/editor/PageEditorViewModelTest.kt` (Robolectric + sanal zaman), `app/src/androidTest/java/dev/davidv/translator/library/scan/PageEditorScreenTest.kt`

**Interfaces:**
- Consumes: Task 4 `QuadEditorCanvas`, Task 8 `ScanRepository`, `ScanEngine`.
- Produces:
  - `class PageEditorViewModel(sessionId: String, repo: ScanRepository, engine: ScanEngine, heavy: HeavyWorkQueue, scope: CoroutineScope, undoWindowMs: Long = 5_000)` — `val pages: StateFlow<List<EditorPage>>`; `fun move(pageId: String, toIndex: Int)`, `fun moveToFront(pageId)`, `fun moveToEnd(pageId)`, `fun rotate(pageId)` (+1 çeyrek), `fun setQuad(pageId, quad)`, `fun setMode(pageId, mode)`, `fun setFilters(pageId, params)`, `fun delete(pageId)` (sayfa gizlenir, satır ve dosya ancak pencere bitince silinir), `fun undoDelete()`, `fun recapture(pageId)` (tarayıcıya "yerine çek" ile gider). Ayar değişince sayfa yeniden işlenir (`heavy.run(PRIORITY_VISIBLE_PAGE)`, `processedVersion + 1`, eski iş iptal).
  - `data class EditorPage(val id: String, val index: Int, val thumbnail: File?, val processing: Boolean, val mode: ColorMode, val rotation: Int, val failed: Boolean)`.
  - `@Composable fun PageEditorScreen(sessionId: String, onAddCapture: () -> Unit, onAddGallery: () -> Unit, onExport: () -> Unit)` — ızgara; uzun bas + sürükle; her küçük resimde `customActions` "Öne al"/"Sona al"; eylem çubuğu Döndür, Kırp, Mod, Ayar, Yeniden çek, Sil; 5 sn "Geri al" çubuğu.
  - `@Composable fun PagePreviewScreen(pageId: String)` — işlenmiş sayfa tam ekran, yakınlaştırma; "Orijinali göster" basılı tutunca orijinal.

| Anahtar | en | tr |
|---|---|---|
| `scan_pages_title` | Pages (%1$d) | Sayfalar (%1$d) |
| `scan_make_pdf` | Make PDF | PDF yap |
| `scan_add_capture` | + Capture | + Çek |
| `scan_add_gallery` | + Gallery | + Galeri |
| `scan_rotate` | Rotate | Döndür |
| `scan_crop` | Crop | Kırp |
| `scan_mode` | Mode | Mod |
| `scan_adjust` | Adjust | Ayar |
| `scan_recapture` | Retake | Yeniden çek |
| `scan_delete` | Delete | Sil |
| `scan_undo` | Undo | Geri al |
| `scan_page_deleted` | Page deleted | Sayfa silindi |
| `scan_mode_color` / `scan_mode_gray` / `scan_mode_bw` | Color / Gray / Black and white | Renkli / Gri / Siyah-beyaz |
| `scan_move_front` / `scan_move_end` | Move to front / Move to end | Öne al / Sona al |
| `scan_show_original` | Show original | Orijinali göster |

- [ ] **Step 1: Failing tests** `PageEditorViewModelTest`: `moveReordersAndPersists`, `accessibilityMovesToFrontAndEnd`, `rotateReprocessesWithNewVersion`, `settingChangeCancelsPreviousProcessing` (iki hızlı ayar → tek tamamlanan iş, son ayarla), `deleteIsOnlyCommittedAfterUndoWindow` (4,9 sn'de satır ve dosya var; `undoDelete` → sayfa geri; 5 sn sonra silinir; ViewModel temizlenirse bekleyen silme uygulanır), `processingFailureMarksPageNotLost`.
- [ ] **Step 2: Failing tests** `PageEditorScreenTest` (`FakeScanEngine`, 4 sayfa): `dragReorder`, `talkBackCustomActionsReorder`, `cropOpensQuadEditorAndSaves`, `undoBarRestoresPage`, `previewHoldShowsOriginal`, `layoutPhoneAndTabletBothOrientations` (4 boyut; eylem çubuğu görünür, ≥ 48 dp).
- [ ] **Step 3: Run** birim → FAIL; uygula; → PASS; `$S/te/run.sh …PageEditorScreenTest` → OK. `$S/ktlint`, minSdk grep.
- [ ] **Step 4: Commit** `feat(scan): page editor with reorder, rotate, crop, color modes, adjustments and undoable delete`

### Task 11: Görüntü PDF'i dışa aktarma, kitaplık, paylaş/kaydet, ölçüm ve T1 turu

**Files:**
- Create: `app/src/main/java/dev/davidv/translator/library/scan/export/ScanExporter.kt`, `ExportSheet.kt`, `ExportViewModel.kt`, `ExportOptions.kt`
- Create: `app/src/debug/java/dev/davidv/translator/library/scan/bench/ScanBenchActivity.kt` (+ `app/src/debug/AndroidManifest.xml` girdisi, `exported=false`)
- Modify: `library/LibraryRepository.kt` (`importScan`, `originalsDir`, `delete`, `cleanupOrphans`), `library/ui/LibraryScreen.kt` (kart simgesi), `TranslatorApp.kt`, `res/values*/strings.xml`
- Create: `.github/scripts/apk-size.sh`, `docs/apk-size-baseline.txt`; Modify: `.github/workflows/build.yml` (release arm64 adımı sonrası boyut kapısı)
- Test: `app/src/test/java/dev/davidv/translator/library/scan/export/ScanExporterTest.kt` (Robolectric, `FakeScanEngine`), `app/src/test/java/dev/davidv/translator/library/LibraryRepositoryTest.kt` (yeni yöntemler), `app/src/androidTest/java/dev/davidv/translator/library/scan/ScanImagePdfEndToEndTest.kt`

**Interfaces:**
- Consumes: Task 3 `BookOrigin`, `BookDao.setOrigin`; Task 7 `ScanPdfWriter`; Task 8 `ScanRepository`.
- Produces:
  - `LibraryRepository.suspend fun importScan(pdf: File, title: String, origin: BookOrigin, originMeta: String): ImportResult` — `import(openStream = { pdf.inputStream() }, displayName = null, sizeHintBytes = pdf.length(), fallbackTitle = title)`, `Imported` ise `setOrigin`; `fun originalsDir(bookId: String): File = File(booksDir, "${bookId}_orig")`; `delete` bu dizini de siler; `cleanupOrphans` hiçbir kitaba ait olmayan `*_orig` dizinlerini siler.
  - `data class ExportOptions(val title: String, val preset: QualityPreset, val keepOriginals: Boolean, val addToLibrary: Boolean, val modeOverrides: Map<String, PdfPageMode>)`.
  - `sealed interface ExportProgress { data class Page(val index: Int, val total: Int, val stage: ExportStage); data class Done(val result: ExportResult); data class Failed(val reason: ExportFailure) }`; `enum class ExportStage { PROCESSING, RECOGNIZING, WRITING, VERIFYING }`; `enum class ExportFailure { NO_SPACE, WRITE_FAILED, VERIFY_FAILED, CANCELLED }`.
  - `data class ExportResult(val bookId: String?, val pdf: File, val pageCount: Int, val unsearchablePages: Int, val alreadyInLibrary: Boolean)`.
  - `class ScanExporter(repo: ScanRepository, library: LibraryRepository, engine: ScanEngine, heavy: HeavyWorkQueue, recognizers: (ScanKind) -> PageRecognizer? /* Task 13'e kadar null */, files: ScanFiles, clock: () -> Long) { fun export(sessionId: String, options: ExportOptions): Flow<ExportProgress> }` — durum `EXPORTING`; işlenmemiş sayfalar işlenir; yazar `noBackupFilesDir/scan/<id>/out.pdf`; `verifyPdf`; `addToLibrary` ise `importScan` → `finishSession`; hata/iptal: `writer.abort()`, durum `DRAFT`, oturum aynen. Boş alan işten önce `estimatePageBytes` (ilk 3 sayfanın ortalaması × sayfa sayısı) ile denetlenir.
  - `class ExportViewModel(…)` uygulama düzeyi `CoroutineScope`'ta (`TranslatorApplication.appScope`) çalışır; ekran yeniden kurulunca aynı akışa bağlanır.
  - `ExportSheet`: PDF türü (bu görevde yalnız Görüntü etkin; diğerleri Task 13/17), Kalite (Küçük/Dengeli/Yüksek + tahmini boyut), Başlık (varsayılan `getString(R.string.scan_default_title, SimpleDateFormat("d MMM yyyy HH.mm", Locale("tr")).format(now))` → "Tarama 23 Ara 2026 14.05"), Orijinalleri sakla (+ kapladığı alan), Kitaplığa ekle (açık), "Kaydet…" (`CreateDocument("application/pdf")`), "Paylaş" (FileProvider, `cacheDir/okumahane-tmp/share/<başlık>.pdf`); tek sütun, tablette ortada ≤ 600 dp.
  - Sayfa görüntüsü paylaşımı: işlenmiş sayfa `estimate`/kodlayıcı ile yeniden kodlanmış, üst verisiz JPEG.
  - Kitap kartı: `origin == SCAN` → "Tarama", `HANDWRITING` → "El yazısı" simgesi + `contentDescription`.
  - `ScanBenchActivity` (debug): sentetik 8 MP sayfayla deklanşör→küçük resim (yazım + satır), algılama, işleme (Renk/Gri/SB), PDF yazımı sayfa başı ms, `Debug.getPss()` tepe farkı; logcat etiketi `ScanBench`.
  - `apk-size.sh <release arm64 APK>`: `apkanalyzer files list` ile `lib/arm64-v8a/libbindings.so` ve APK toplam indirme boyutu; `docs/apk-size-baseline.txt` (TE öncesi son CI artifact'inden: `$S/apk-51375165876`) ile fark > 409600 bayt → çıkış 1.

| Anahtar | en | tr |
|---|---|---|
| `scan_default_title` | Scan %1$s | Tarama %1$s |
| `scan_pdf_type` | PDF type | PDF türü |
| `scan_pdf_auto` / `scan_pdf_image` / `scan_pdf_hybrid` / `scan_pdf_text` | Automatic / Image / Hybrid / Text | Otomatik / Görüntü / Hibrit / Metin |
| `scan_quality` | Quality | Kalite |
| `scan_preset_small` / `scan_preset_balanced` / `scan_preset_high` | Small / Balanced / High | Küçük / Dengeli / Yüksek |
| `scan_estimated_size` | About %1$s | Yaklaşık %1$s |
| `scan_keep_originals` | Keep original photos (%1$s) | Orijinalleri sakla (%1$s) |
| `scan_add_to_library` | Add to library | Kitaplığa ekle |
| `scan_save_as` | Save… | Kaydet… |
| `scan_share` | Share | Paylaş |
| `scan_progress` | Page %1$d/%2$d · %3$s | Sayfa %1$d/%2$d · %3$s |
| `scan_stage_processing` / `scan_stage_recognizing` / `scan_stage_writing` / `scan_stage_verifying` | processing / recognizing text / writing PDF / checking | işleniyor / metin tanınıyor / PDF yazılıyor / denetleniyor |
| `scan_unsearchable_pages` | %1$d pages are not searchable (text not recognized) | %1$d sayfa aranamaz (metin tanınamadı) |
| `scan_export_failed` | The PDF couldn't be made. Your pages are kept. | PDF yapılamadı. Sayfalarınız duruyor. |
| `scan_already_in_library` | This PDF is already in the library. | Bu PDF zaten kitaplıkta. |
| `library_origin_scan` / `library_origin_handwriting` | Scan / Handwriting | Tarama / El yazısı |

- [ ] **Step 1: Failing tests** `LibraryRepositoryTest`: `importScanSetsOriginAndMeta`, `deleteRemovesOriginalsDir`, `cleanupRemovesOrphanOriginalsDirsOnly`, `originalsDirIsUnderBooksSoExcludedFromBackup` (yol `books/` ile başlar; `backup_rules.xml` ve `data_extraction_rules.xml` `books/` dışlamasını içerir — XML okunarak).
- [ ] **Step 2: Failing tests** `ScanExporterTest`: `exportWritesVerifiesImportsAndFinishes` (durum sırası DRAFT→EXPORTING→DONE, ilerleme sayfa başı), `verifyFailureDeletesPdfAndKeepsDraft`, `cancelMidwayAbortsWriterKeepsDraft` (≤ 1 sayfa içinde biter), `writerIoErrorRemovesPartAndKeepsDraft`, `noSpaceStopsBeforeWriting`, `exportingSameSessionTwiceOpensExistingBook` (Review Focus 4: ikinci dışa aktarma `alreadyInLibrary = true`, aynı `bookId`, orijinaller bir kez taşınır), `processDeathDuringExportRecoversToDraft` (`recoverInterrupted` sonrası `DRAFT`, `out.pdf.part` yok), `addToLibraryOffWritesOnlyFile`.
- [ ] **Step 3: Failing tests** `ScanImagePdfEndToEndTest` (gerçek Rust işleme + yazıcı; sentetik 3 sayfa Canvas JPEG): `imagePdfEntersLibraryAndOpensInReader` (kitap kartında "Tarama", okuyucu 3 sayfa çizer, taranmış kitap yolu: OCR paketi yok → mevcut "OCR paketi" önerisi), `rotationDuringExportKeepsProgress` (Review Focus 3: dışa aktarma sürerken `ActivityScenario.recreate()` → ilerleme sürer, tek PDF, tek kitap), `shareProducesMetadataFreeJpeg` (paylaşılan sayfa görüntüsü ExifInterface'te `GPS*`/`Make`/`Model` yok), `saveAsUsesSafOnly` (`CreateDocument` sahte URI'ye yazılır; paylaşılan depoda başka dosya yok).
- [ ] **Step 4: Run** birim → FAIL; uygula; → PASS. `$S/ktlint`, minSdk grep.
- [ ] **Step 5: Run** `$S/te/run.sh dev.davidv.translator.library.scan.ScanImagePdfEndToEndTest` → yalnız yerel `.so` güncelse; değilse Task 20 push'undan sonraki CI artifact'iyle koşulur (Step 9).
- [ ] **Step 6: Commit** `feat(scan): image PDF export into the library with share, save and kept originals`
- [ ] **Step 7:** DECISIONS: tür varsayılanları, ön ayar/dpi kuralı, oturum DONE davranışı, klasik algılayıcı varsayılanı. PROGRESS: Task 6 `scan_eval` sayıları.
- [ ] **Step 8: Commit** `docs: scanner phase decisions and evaluation numbers`
- [ ] **Step 9: `.so` kuralı (push yok).** T1 Rust kodu içerir; emülatör turu yeni kodu içeren arm64 `.so` ister. Aşama başına push yapılmaz (Global Push). Yerel `.so` yolu varsa (CI ile aynı Docker görüntüsüyle derleme; Mac'e Android NDK kurulumu yalnız kullanıcının ayrı onayıyla) turlar yereldir. Yoksa T1–T3, E1, E2 turlarının Rust'a bağlı ekranları PROGRESS'e "ertelendi: CI .so" yazılır ve Task 20'deki tek push'tan sonra CI artifact'iyle yapılır; Rust'a bağlı olmayan ekranlar şimdi son CI `.so`'suyla turlanır.
- [ ] **Step 10: CI beklentisi** (Task 20 push'unda doğrulanır; burada yerel karşılıkları koşulur): `build` (debug-arm64 birim + ktlint + detekt + `detektHardcodedStrings`; release `NewApi`; APK boyut kapısı), `rust-host`, `emulator-tests` (`dev.davidv.translator.library`). `room-schemas` artifact'i ile `3.json` karşılaştırılır. Kırmızıda superpowers:systematic-debugging.
- [ ] **Step 11: T1 turu** (yordam): tarayıcı (Belge/El yazısı seçici, izin, sanal sahne çekim, galeri çoklu seçim), köşe onay sayfası, düzenleyici (sırala, döndür, kırp, mod, ayar, sil-geri al, önizleme), PDF yap sayfası, kitaplık kartı, okuyucuda taranmış PDF, paylaş/kaydet, yarım kalan taramalar (uygulama `am kill` sonrası), uçak modu. `ScanBenchActivity` ölçümleri (emülatör, cihaz değil). Ekranlar `~/OkumaHane-ekranlar/T1/`.
- [ ] **Step 12:** PROGRESS (CI bağlantısı, test sayıları, APK boyut farkı, bench, tur) ve TEST_PLAN'a T1 cihaz listesi (gerçek kamera, odak, loş ışık, gölge, kâğıt türleri, deklanşör gecikmesi, Samsung CameraX, sistem kamerası yedeği; her biri **bekliyor**). **Commit** `docs: scanner phase evidence and tablet checklist`.

## T2 — Hibrit PDF

### Task 12: Rust matbu tanıyıcı, kelime kutuları ve görünmez metin katmanı

**Files:**
- Modify: `app/src/main/bindings/src/book_ocr.rs` (iç yeniden düzenleme: `pub(crate) fn recognize_lines(…) -> Result<Vec<RecognizedTextLine>, CatalogError>`; `ocr_page_lines` bunu çağırır, çıktısı değişmez)
- Create: `app/src/main/bindings/src/scan/recognized.rs`, `scan/recognize.rs`, `scan/text_layer.rs`
- Modify: `scan/pdf_writer.rs` (`Hybrid`)
- Ortak sıcak dosya: `book_ocr.rs`'e bellek düzeltmeleri (ayrı ajan: OCR önbelleği bırakma, bütçe) de dokunur. Başlamadan `git log -5 -- app/src/main/bindings/src/book_ocr.rs` okunur; bellek düzeltmeleri develop'a girdiyse `recognize_lines` yeniden düzenlemesi onların üzerine yapılır, önbellek/bırakma davranışı korunur ve geri alınmaz (`LATIN_V5_ENGINE` paylaşımı aynı kalır). Girmediyse çakışmayı küçük tutmak için yalnız `recognize_lines` çıkarımı yapılır; önbellek koduna dokunulmaz.

**Interfaces:**
- Produces:
  - `recognized.rs`: `#[derive(uniffi::Enum)] pub enum WordLevel { Ok, Check, Unreadable }`; `#[derive(uniffi::Enum)] pub enum TextDirection { Ltr, Rtl }`; `#[derive(uniffi::Record)] pub struct RecognizedWord { pub text: String /* mantıksal sıra */, pub quad: DocumentQuad /* işlenmiş sayfa pikseli */, pub confidence: f32, pub level: WordLevel }`; `#[derive(uniffi::Record)] pub struct RecognizedLine { pub words: Vec<RecognizedWord>, pub direction: TextDirection, pub script: String, pub line_confidence: f32, pub quad: DocumentQuad }`; `#[derive(uniffi::Record)] pub struct RecognizedPage { pub recognizer_id: String, pub recognizer_version: String, pub width: u32, pub height: u32, pub lines: Vec<RecognizedLine> }`.
  - `recognize.rs`: `#[uniffi::export] pub fn recognize_printed_page(catalog: Arc<CatalogHandle>, processed_path: String, language_code: Option<String>, latin_v5: Option<LatinV5Models>, cancel: Arc<CancelToken>) -> Result<RecognizedPage, ScanError>` — `recognize_lines` bir kez (ikinci tanıma yok); `recognizer_id = "printed-ppocr"`; kelimeler `visual_firings` + `oriented_box`'tan: satır boşluktan bölünür, kelime ekseni aralığı `[at(ilk) − d/2, at(son) + d/2]` (`d` = satırdaki komşu `at` farklarının medyanı), yönlü kutuya eşlenir; `visual_firings` boşsa (çok parçalı satır) kelimeler satır kutusuna harf sayısıyla orantılı yayılır. Matbu kelimede `confidence = line_confidence`, `level = Ok` (kelime güveni yok, builder-check 5).
  - `text_layer.rs`: `pub(crate) fn glyphless_font() -> &'static [u8]` (kodla üretilen TrueType: `head, hhea, maxp, hmtx, loca, glyf, cmap, name, post, OS/2`; 2 glif: `.notdef` ve 1 numara, ikisi de tam em yüksekliğinde dikdörtgen; birkaç yüz bayt); `pub(crate) fn write_glyphless_font_objects(pdf: &mut PdfStream<impl Write>) -> io::Result<u32 /* Type0 nesnesi */>` — `/Type0 /Encoding /Identity-H`, `CIDFontType2`, `/CIDToGIDMap /Identity`, `/DW 500`, ToUnicode birebir (UTF-16 kod birimi → aynı kod birimi; büyük/küçük dönüşümü yok); `pub(crate) fn hybrid_ops(page: &RecognizedPage, page_h_pt: f32, pt_per_px: f32) -> Vec<u8>` — `BT 3 Tr`; her yazılan kelime kendi `Tm` (yönlü kutunun sol-alt köşesi, eğik satırda döndürme) + `Tz` (kelime genişliği = kutu genişliği) + `<hex> Tj`; kelimeler arasında açık U+0020; `Unreadable` yazılmaz; `Rtl` kelimede karakterler görsel sırayla; `ET`.
  - `pdf_writer.rs`: `PdfPageInput` + `pub recognized: Option<RecognizedPage>`; `Hybrid` sayfa = görüntü + `hybrid_ops`; yazı tipi nesneleri belgede bir kez; `recognized == None` veya yazılacak kelime yoksa sayfa `Image` olarak yazılır ve `PageWriteResult.searchable = false`.
  - **Karar ölçütü (spec builder-check 9 ile ilgili):** `extracted_word_boxes_match_ocr_boxes` testi `/CIDToGIDMap /Identity` ile MuPDF'te sıfır/bozuk kutu verirse (`.notdef` dışı GID aralık dışı), aynı test yeşil olacak tek değişiklik `/CIDToGIDMap` akışıdır (kullanılan her CID → GID 1); bu sapma ölçümle birlikte DECISIONS'a yazılır.

- [ ] **Step 1: Failing tests** (`text_layer.rs`, `recognize.rs`, `pdf_writer.rs`; tanıma sonucu testte elle kurulan `RecognizedPage`):
  - `glyphless_font_parses_and_is_small` (`ttf-parser` ile açılır, ≤ 1024 bayt, 2 glif).
  - `turkish_text_round_trips_through_mupdf` — kelimeler "ılık", "İstanbul", "ŞĞÜÇÖ", "çarşıya" → MuPDF metin çıkarımı aynı dizeler, ı/İ ayrı kod noktası.
  - `words_extract_separately` — "Bugün sabah" iki kelime, çıkarılan metin `"Bugün sabah"` (birleşmez).
  - `unreadable_word_absent_from_layer` — `Unreadable` kelime çıkarımda yok, komşular var.
  - `extracted_word_boxes_match_ocr_boxes` — MuPDF `ACCURATE_BBOXES` kelime kutuları ↔ girdi kutuları IoU ≥ 0,8 (yatay ve 2° eğik satır).
  - `render_is_pixel_identical_with_and_without_layer` — aynı sayfa Image ve Hybrid, 150 dpi çizim piksel piksel eşit.
  - `arabic_rtl_word_round_trips_in_logical_order` — sentetik Arapça kelime "كتاب" `Rtl` → MuPDF çıkarımı mantıksal sırada "كتاب".
  - `hybrid_without_words_falls_back_to_image`.
  - `words_from_firings_split_on_spaces` (saf; sentetik `visual_firings`), `multi_chunk_line_spreads_by_letters`.
  - `#[ignore] printed_recognizer_reads_rendered_page` (`OKUMAHANE_OCR_MODELS`) — `test_pdf.rs` ile çizilen Türkçe sayfa → kelime kutuları gerçek konuma IoU ≥ 0,8; `ocr_page_lines` çıktısı yeniden düzenleme öncesiyle aynı.
- [ ] **Step 2: Run** `$S/engine-test/mac-check.sh test --lib --no-default-features --features scan scan:: book_ocr` → FAIL. Uygula. → PASS (ignore'lu test yerel modellerle ayrıca: `OKUMAHANE_OCR_MODELS=… mac-check.sh test … -- --ignored`). clippy; `Cargo.lock` `+name` 0.
- [ ] **Step 3: Commit** `feat(scan): printed word boxes and an invisible glyphless text layer for hybrid PDFs`

### Task 13: Kotlin tanıyıcı katmanı, PDF modu kuralı, ön ayarlar, dışa aktarma hizmeti ve metin katmanı yetkisi

**Files:**
- Create: `app/src/main/java/dev/davidv/translator/library/scan/recognize/PageRecognizer.kt`, `PrintedRecognizer.kt`, `RecognizedPageJson.kt`, `PdfModeRule.kt`, `ScanOriginMeta.kt`
- Create: `app/src/main/java/dev/davidv/translator/library/scan/export/ScanExportService.kt`
- Create: `app/src/debug/java/dev/davidv/translator/library/scan/testing/ScriptedRecognizer.kt`
- Modify: `ScanExporter.kt`, `ExportSheet.kt`, `AndroidManifest.xml` (`ScanExportService`, `foregroundServiceType="dataSync"`, `exported=false`), `library/text/PageTextSource.kt`, `library/BookTextServices.kt`, `TranslatorApplication.kt` (`scanRecognizerOverride`, `onTrimMemory` → `releaseBookOcrCache`), `res/values*/strings.xml`
- Test: `app/src/test/java/dev/davidv/translator/library/scan/recognize/PdfModeRuleTest.kt`, `RecognizedPageJsonTest.kt`, `ScanOriginMetaTest.kt` (saf JVM); `app/src/test/java/dev/davidv/translator/library/text/PageTextSourceTest.kt` (yeni durumlar); `ScanExporterTest.kt` (yeni durumlar); `app/src/androidTest/java/dev/davidv/translator/library/scan/ScanHybridEndToEndTest.kt`

**Interfaces:**
- Produces (`…scan.recognize`):
  - `interface PageRecognizer { val id: String; val version: String; fun availability(): Availability; suspend fun recognize(page: ProcessedPage, cancel: CancelToken): RecognizedPage }`; `sealed interface Availability { object Ready; data class NeedsPack(val packId: String, val bytes: Long); object Unsupported }`; `data class ProcessedPage(val pageId: String, val path: String, val width: Int, val height: Int)`.
  - `class PrintedRecognizer(catalog: () -> CatalogHandle, models: () -> OcrModelPaths?, language: String?) : PageRecognizer` — `id = "printed-ppocr"`, `version = "latin-v5:" + recognizer dosya boyutu`; `availability` `OcrQualityPack.models` veya katalog OCR kuruluysa `Ready`, aksi `NeedsPack(OcrQualityPack.PACK_ID, boyut)`.
  - `object RecognizedPageJson { fun encode(page: RecognizedPage): String; fun decode(json: String): RecognizedPage }` (kotlinx `JsonObject`; tek kodlayıcı; `rec_N.json` yalnız bununla yazılır/okunur).
  - `enum class AutoReason { NO_RECOGNITION, FAILED, CANCELLED, NO_PACK, NO_TEXT, PRINTED_OK, HANDWRITING_OK, HANDWRITING_REVIEWED }`; `data class ModeDecision(val mode: PdfPageMode, val reason: AutoReason, val suggestText: Boolean)`; `object PdfModeRule { fun decide(status: RecognitionStatus, kind: ScanKind, recognized: RecognizedPage?, review: ReviewState, override: PdfPageMode?, textModeAvailable: Boolean): ModeDecision }` — spec tablosu: tanıma yok/başarısız/iptal/paket yok/metin yok → `IMAGE`; matbu tamam → `HYBRID`; el yazısı tamam → `HYBRID`; el yazısı `REVIEWED` ve işaretli (CHECK+UNREADABLE) oranı ≤ %2 → `HYBRID` + `suggestText = true`; `override` her zaman kazanır, **ancak** `TEXT` yalnız `textModeAvailable` ise; doğrulanmamış el yazısı hiçbir otomatik yolda `TEXT` olmaz.
  - `@Serializable data class ScanOriginMeta(val recognizer: String?, val recognizerVersion: String?, val pdfPages: List<PdfPageMeta>)`; `@Serializable data class PdfPageMeta(val scanPage: Int, val mode: String, val verified: Boolean, val flagged: Int, val appendedOriginal: Boolean)`; `fun ScanOriginMeta.unverified(pdfPage: Int): Boolean`.
  - `ScanExporter`: sayfa başı `PdfModeRule.decide` → tanıyıcı `heavy.run(PRIORITY_VISIBLE_PAGE)` → `rec_N.json` → yazara `recognized`; `ExportResult.unsearchablePages` = Görüntü'ye düşen sayfa sayısı (özet: `scan_unsearchable_pages`); `originMeta` = `ScanOriginMeta` JSON. Sayfa > 20 ise iş `ScanExportService` içinde (`dataSync`; bildirimde ilerleme + "İptal"); ≤ 20 uygulama içi coroutine.
  - `ExportSheet`: PDF türü Otomatik/Görüntü/Hibrit seçilebilir, sayfa başı özet ("12 Hibrit · 3 Görüntü"); tahmini boyut ön ayara göre (`estimatePageBytes` ilk 3 sayfa ortalaması × sayfa) ve Hibrit için +2 KB/sayfa.
  - `PageTextSource(…, textLayerAuthoritative: Boolean)`: `true` iken `letters > 0` → `TEXT` (20 harf sınırı uygulanmaz, OCR'a gitmez); `letters == 0` → mevcut yol (görüntü sayfası OCR'a). `BookTextServices.create` `BookOrigin.of(book.origin) != IMPORTED` ile geçirir.
  - debug `ScriptedRecognizer(pages: Map<Int, RecognizedPage>, fail: Set<Int>)`.

| Anahtar | en | tr |
|---|---|---|
| `scan_mode_summary` | %1$d Hybrid · %2$d Image | %1$d Hibrit · %2$d Görüntü |
| `scan_need_ocr_pack` | Download a pack for text recognition | Metin tanıma için paket indir |
| `scan_export_notification` | Making PDF | PDF yapılıyor |
| `scan_cancel` | Cancel | İptal |

- **Task 12'den devreden zorunlu maddeler (engelleyici):**
  - Eski tanıma sonucu: işlenmiş dosya yeniden üretildiğinde (180° döndürme, filtre, kırpma) `rec_N.json` silinir ya da işlenmiş dosyanın parmak iziyle eşleşmezse yok sayılır; yazıcının boyut denetimi bunu yakalamaz. Test: `ScanExporterTest.rotatedPageDiscardsOldRecognition` (dışa aktar → sayfa 180° döndür → yeniden dışa aktar → eski kelime kutuları yazılmaz, sayfa yeniden tanınır).
  - RTL sayfa metni: MuPDF, uygulamanın kendi katmanındaki karışık RTL satırı soldan sağa koşu sırasıyla verir ("كتاب سنة 1290" → "1290 كتاب سنة"). `RecognizedLine.direction == Rtl` olan sayfalarda `PageTextSource` mantıksal sırayı `rec_N.json`'dan alır; ya da seçilen davranış `PageTextSourceTest.rtlScanPageKeepsLogicalRunOrder` ile kilitlenir.
  - Cihaz ölçümleri (tabA9): `recognize_printed_page` sayfa süresi, tanıma sırasında tepe RSS (kırpma aşamasında kısa süreli RGB kopya var) ve iptal gecikmesi (iptal yalnız motor aşamaları arasında denetlenir). Sonuçlar TEST_PLAN'a.
- [ ] **Step 1: Failing tests** `PdfModeRuleTest`: spec tablosunun her satırı; `overrideAlwaysWins`; `textOverrideRefusedWhenUnavailable`; `unverifiedHandwritingNeverAutoText` (tüm durum × tür kombinasyonları üzerinde döngü: `kind == HANDWRITING && review != REVIEWED` → `mode != TEXT`); `reviewedWithTwoPercentFlagsSuggestsText` (100 kelime, 2 işaret → `suggestText`; 3 işaret → değil).
- [ ] **Step 2: Failing tests** `RecognizedPageJsonTest` (`roundTripKeepsTurkishAndQuads`, `unknownFieldsIgnored`, `levelsAndDirectionPreserved`), `ScanOriginMetaTest` (`unverifiedByPdfPageWithAppendedOriginals`), `PageTextSourceTest` (`authoritativeLayerKeepsShortText` — 12 harfli metin katmanı + tam sayfa görüntü → `TEXT`, OCR çağrısı 0; `authoritativeEmptyLayerStillOcrs`; `importedBookUnchanged`), `ScanExporterTest` (`failedRecognitionFallsBackToImageAndCounts`, `moreThanTwentyPagesRunsInForegroundService`, `twentyPagesStaysInApp`, `cancelFromNotificationKeepsDraft`).
- [ ] **Step 3: Failing tests** `ScanHybridEndToEndTest` (gerçek işleme + yazıcı + `ScriptedRecognizer` + `FakeNarrationSynth`/`VirtualClockAudioSink` + `PollSteppedClock(50)`): `hybridPdfTextReachesPaneAndNarrationHighlights` (oturum → Hibrit PDF → kitaplık → okuyucu panelinde "Bugün sabah çarşıya gittik." → oynat → `narration-highlight-0-0` ve etkin cümle), `unreadableWordSkippedByNarration` (UNREADABLE kelime panel metninde ve okunan metinde yok), `missingPackFallsBackToImageWithSummary` (tanıyıcı `NeedsPack` → özet "3 sayfa aranamaz"), `processDeathKeepsDraft` (`am kill` benzeri: dışa aktarma sırasında süreç durdurulur → yeniden açılışta taslak `DRAFT`, sayfalar tam), `selectionComesFromTextLayer` (paneldeki seçili cümlenin metni katmandaki metne eşit; `PageTextSource` çıkarımı "çarşıya" içerir; uygulama içi arama spec hedefi dışıdır).
- [ ] **Step 4: Run** birim → FAIL; uygula; → PASS. `$S/ktlint`, minSdk grep.
- [ ] **Step 5: Commit** `feat(scan): pluggable recognizers, per-page PDF mode rule, hybrid export and authoritative text layers`
- [ ] **Step 6: Aşama sonu.** Push yok (Global Push); CI kapıları (`rust-host`, `emulator-tests` dahil) Task 20 push'unda. Yerel kapılar yeşil. **T2 turu** (Rust'a bağlı ekranlar Task 11 Step 9 `.so` kuralına göre) (yordam): Türkçe Latin v5 paketi indirilir; matbu belge (sentetik + kendi çektiğimiz kamu malı belge fotoğrafı, depo dışı) → Hibrit PDF → okuyucu panelinde metin, seslendirme ve vurgu; Görüntü'ye düşüş özeti; > 20 sayfalık oturumda bildirim ve iptal; dış uygulama yok (emülatörde Drive/Notes yoksa TEST_PLAN'a bekliyor). Ekranlar `~/OkumaHane-ekranlar/T2/`. Bench: matbu tanıma sayfa başı ms, 20 sayfa Hibrit uçtan uca (emülatör, cihaz değil).
- [ ] **Step 7:** PROGRESS, DECISIONS (glifsiz yazı tipi + CIDToGIDMap sonucu, metin katmanı yetkisi), TEST_PLAN (Samsung Notes / Drive'da arama ve seçim — bekliyor). **Commit** `docs: hybrid PDF phase evidence and decisions`.

## E1 — El yazısı

### Task 14: Rust el yazısı tanıma yolu — `scan/handwriting.rs`

**Files:**
- Create: `app/src/main/bindings/src/scan/handwriting.rs`, `scan/split.rs`
- Modify: `book_ocr.rs` (`latin_v5_engine` `pub(crate)`)

**Interfaces:**
- Consumes: Task 12 `RecognizedPage`/`RecognizedWord`/`WordLevel`; translator-ocr `PpocrEngine::{detect_only_image, dewarp_strips, recognize_strip_firings}`, `StripChar { ch, score, at }`, `DewarpedStrip { image, src_map }`.
- Produces:
  - `#[derive(uniffi::Record)] pub struct HandwritingOptions { pub remove_rules: bool, pub ok_threshold: f32 /* 0.80 */, pub unreadable_threshold: f32 /* 0.45 */, pub gap_factor: f32 /* 2.5 */ }` + `#[uniffi::export] fn default_handwriting_options() -> HandwritingOptions`.
  - `#[uniffi::export] pub fn recognize_handwriting_page(models: LatinV5Models, processed_path: String, options: HandwritingOptions, user_words: Vec<String>, cancel: Arc<CancelToken>) -> Result<RecognizedPage, ScanError>` (Task 18 `user_words`'ten önce `lexicon: Option<Arc<WordList>>` parametresini ekler) — `recognizer_id = "handwriting-tr"`; hat: (`remove_rules` ise yalnız tanıma kopyasında uzun ince yatay/dikey morfolojik açma ile çizgi silme) → `detect_only_image(Still)` → `merge_and_split_lines` → boşsa `projection_lines` (ikili sayfada yatay izdüşüm) → `dewarp_strips` → `split_strip_on_whitespace(strip, 960)` → genişlik kovası `{256, 384, 512, 768, 960}`'a sağdan arka planla doldurma (`at_content = at × padded_w / content_w`, `> 1` atılır) → satır başına `recognize_strip_firings(Latin)` (satır kapısı yok; her satır korunur, boş satır kelimesiz kalır) → kelimeler → okuma sırası.
  - `pub(crate) fn merge_and_split_lines(boxes: &[DetectedTextBox]) -> Vec<LineBox>` — dikey örtüşme > medyan yüksekliğin %50'si ve yatay aralık < 1,5 × medyan yükseklik → birleş; yükseklik > 1,8 × medyan → yatay izdüşümle böl.
  - `pub(crate) fn projection_lines(binary: &GrayImage) -> Vec<LineBox>`.
  - `split.rs`: `pub(crate) fn split_strip_on_whitespace(strip: &RgbImage, max_resized_width: u32) -> Vec<StripChunk { image, src_x0, src_x1, join_before: &'static str }>` — translator-ocr `split_crop_on_whitespace_for_rec_width` (MIT, özel fonksiyon) algoritmasının aynı davranışlı kopyası; dosya başında MIT telif ve kaynak notu.
  - `pub(crate) fn words_from_chars(chars: &[StripChar], chunk: &StripChunk, map: StripMap) -> Vec<RecognizedWord>` — boşluk karakterinden böl; kutu = ilk/son harfin `at` × şerit genişliği → `src_map` (yoksa yönlü kutu) → işlenmiş sayfa pikseli.
  - `#[uniffi::export] pub fn word_level(confidence: f32, gap_suspect: bool, lexicon_hit: Option<bool>, options: HandwritingOptions) -> WordLevel` — ham güven = kelimedeki en düşük harf puanı; komşu iki harfin `at` aralığı satır medyanının `gap_factor` katını aşıyorsa `gap_suspect` → en iyi `Check`; `lexicon_hit` Task 18'de güveni ayarlar (bu görevde `None`); `≥ ok` → `Ok`, `< unreadable` → `Unreadable`, arası `Check`. Kotlin ve değerlendirme aracı bu tek fonksiyonu kullanır.

- [ ] **Step 1: Failing tests** (`handwriting.rs`, `split.rs`; şeritler testte çizilen sentetik görüntülerdir, model gerekmez):
  - `merge_same_baseline_boxes`, `split_tall_box_into_two_lines`, `projection_fallback_finds_lines_when_detector_empty`.
  - `rule_removal_only_on_recognition_copy` — çizgili sentetik sayfa: tanıma kopyasında yatay çizgi pikselleri gider, işlenmiş dosya bayt bayt aynı kalır.
  - `split_matches_production_behaviour` — 3000 px şerit, 4 boşluk: parçalar ≤ 960 yeniden boyutlu genişlik, hiçbir kesim mürekkep sütunundan geçmez, `src_x` aralıkları boşluksuz ve örtüşmesiz (translator-ocr'daki aynı girdili davranışla aynı beklenen değerler testte sabit).
  - `bucket_padding_maps_at_back_to_content`.
  - `words_split_on_spaces_with_boxes` (sentetik `StripChar` listesi → 3 kelime, kutular sırayla soldan sağa).
  - `word_level_table` — `(0.9,false) → Ok`, `(0.9,true) → Check`, `(0.6,false) → Check`, `(0.3,false) → Unreadable`, `(0.3,true) → Unreadable`.
  - `low_confidence_line_is_kept` — tüm harfleri 0,35 olan satır kelimeleriyle döner (satır kapısı yok).
  - `cancel_between_lines`.
  - `#[ignore] recognizes_rendered_handwriting_font_line` (`OKUMAHANE_OCR_MODELS` + `OKUMAHANE_HTR_FONT`) — "Bugün sabah çarşıya gittik" satırı en az 3 kelime ve kutular IoU ≥ 0,6.
- [ ] **Step 2: Run** `$S/engine-test/mac-check.sh test --lib --no-default-features --features scan scan::handwriting scan::split` → FAIL. Uygula. → PASS; clippy; `Cargo.lock` `+name` 0.
- [ ] **Step 3: Commit** `feat(scan): handwriting recognition path without a line gate, with word confidence and line repair`

### Task 15: El yazısı değerlendirme aracı, sentetik set ve CI duman testi

**Files:**
- Create: `tools/eval/htr/make_synth.py`, `tools/eval/htr/texts_pd_tr.txt`, `tools/eval/htr/models.sha256`
- Create: `app/src/main/bindings/examples/htr_eval.rs` (`required-features = ["scan-eval"]`)
- Modify: `.gitignore` (`eval-data/`), `.github/workflows/build.yml` (iş `htr-smoke`, `eval-data` koruması)
- Test: `htr_eval.rs` içindeki `#[cfg(test)]` metrik testleri; `tools/eval/htr/test_make_synth.py`

**Interfaces:**
- `make_synth.py --count N --seed S --out eval-data/htr/<ad>`: metin `texts_pd_tr.txt` (kamu malı Türkçe: Ömer Seyfettin öyküleri, ö. 1920; dosya başında kaynak bağlantısı ve "kamu malı" notu); yazı tipleri betikteki sabit listeden (OFL el yazısı aileleri, URL + SHA-256 sabit; indirme düz UA; `fontTools` ile `çğıİöşüÇĞÖŞÜâîû` glifleri yoksa reddedilir; en az 4 yazı tipi geçmeli); satır başına eğim ±6°, harf titremesi, mürekkep kalınlığı, kâğıt dokusu, çizgili/kareli/boş kâğıt; sayfa bozulmaları: bulanıklık, gölge, perspektif, JPEG q70–90. Çıktı: `page_NNNN.jpg` + `page_NNNN.gt.txt` (satır satır doğru metin) + `manifest.json` (tohum, yazı tipi, bozulmalar).
- `htr_eval --set DIR --models DIR [--rec v5|v6small] [--thresholds ok,unreadable] [--tune] --out report.json`: her sayfa `process_page(Color)` + `recognize_handwriting_page` → CER, WER (Levenshtein, satır hizalı), Türkçe harf karışıklık tablosu (ı/i, İ/I, ş/s, ç/c, ğ/g, ö/o, ü/u), güven kalibrasyonu (işaretsiz kelimelerin doğruluk oranı), işaret oranı, sayfa başı ms. `--tune`: `ok_threshold` ızgarası 0,50–0,95 (0,01 adım) içinde "işaretsiz kelime ≥ %95 doğru" koşulunu sağlayan en küçük eşik ve `unreadable_threshold` önerisi.
- `models.sha256`: araç-yalnız modeller (`PP-OCRv6_small_rec_int8.mnn`, `PP-OCRv6_small_keys.txt`, katalog URL'leri) — uygulamaya hiç gönderilmez.

- [ ] **Step 1: Failing tests** (`htr_eval.rs`): `cer_wer_known_values` (`("ılık su","ilik su")` → CER 1/7, WER 1/2), `turkish_confusion_counts_dotless_i`, `calibration_counts_only_unflagged_words`, `tune_picks_smallest_threshold_meeting_target` (sentetik güven/doğruluk listesi). `test_make_synth.py`: `same_seed_same_output`, `rejects_font_without_turkish_glyphs`, `writes_ground_truth_per_line`.
- [ ] **Step 2: Run** `$S/engine-test/mac-check.sh test --no-default-features --features scan-eval --example htr_eval` ve `$S/venv/bin/python -m pytest tools/eval/htr` → FAIL. Uygula. → PASS.
- [ ] **Step 3: Ölçüm (yerel).** 500 sayfalık set (`--seed 11`); modeller katalogdan (düz UA) indirilir, `pack_digests.json` / `models.sha256` ile `shasum -a 256 -c`. `htr_eval --rec v5` ve `--rec v6small`; `--tune` ile eşikler. Sonuç: `default_handwriting_options` değerleri ölçülen eşiklere güncellenir (test `word_level_table` yeni sınırlarla güncellenmez — tablo uç değerleri seçilerek eşik değişiminden bağımsız yazılmıştır; değişirse superpowers:systematic-debugging). DECISIONS'a: v5/v6 small CER/WER/kalibrasyon tablosu, seçilen eşikler, "sentetik CER iyimserdir; gerçek doğruluk cihazda kullanıcı testidir — bekliyor".
- [ ] **Step 4: CI `htr-smoke` işi.** Ubuntu koşucusunda `pip install pillow fonttools` + `make_synth.py --count 50 --seed 3`; Docker içinde Latin v5 tanıyıcı + anahtarlar + algılayıcı katalog URL'lerinden indirilir ve `pack_digests.json`'dan çıkarılan özetlerle `sha256sum -c` (uyuşmazlık → iş kırmızı); `htr_eval --set eval-data/htr/smoke` → 50 sayfa raporu, tüm metrikler sonlu, çıkış 0. Aynı işte koruma: `git ls-files eval-data | wc -l` → 0, değilse kırmızı.
- [ ] **Step 5: Commit** `feat(eval): synthetic Turkish handwriting set, CER/WER harness and a CI smoke run`

### Task 16: İnceleme ekranı, kullanıcı sözlüğü, düzeltme belleği ve öneriler

**Files:**
- Create: `app/src/main/java/dev/davidv/translator/library/scan/recognize/HandwritingRecognizer.kt`
- Create: `app/src/main/java/dev/davidv/translator/library/scan/review/ReviewScreen.kt`, `ReviewViewModel.kt`, `ReviewText.kt`, `SuggestionStrip.kt`
- Create: `app/src/main/java/dev/davidv/translator/library/scan/lexicon/TurkishText.kt`, `UserLexicon.kt`, `CorrectionMemory.kt`, `SuggestionEngine.kt`, `LocalAccuracy.kt`
- Modify: `ScanExporter.kt` (El yazısı türünde `HandwritingRecognizer`), `ui/screens/SettingsScreen.kt` ("El yazısı verilerini sil"), `TranslatorApp.kt` (rota `scan/{sessionId}/review?page={n}`), `res/values*/strings.xml`
- Test: `app/src/test/java/dev/davidv/translator/library/scan/lexicon/*Test.kt` (saf JVM: `TurkishTextTest`, `SuggestionEngineTest`, `LocalAccuracyTest`), `app/src/test/java/dev/davidv/translator/library/scan/review/ReviewTextTest.kt` (saf JVM), `ReviewViewModelTest.kt` (Robolectric), `app/src/androidTest/java/dev/davidv/translator/library/scan/ReviewScreenTest.kt`

**Interfaces:**
- Produces:
  - `class HandwritingRecognizer(models: () -> OcrModelPaths?, options: () -> HandwritingOptions, userWords: suspend () -> List<String>) : PageRecognizer` (Task 18 `wordList: () -> WordList?` ekler) — `id = "handwriting-tr"`, `version = "latin-v5:<boyut>;t=<ok>/<unreadable>"`.
  - `object TurkishText { val TR: Locale; fun fold(word: String): String /* lowercase(TR), noktalama kırpılır */; fun toggles(word: String, maxVariants: Int = 256): List<String> }` — geçişler ı↔i, s↔ş, c↔ç, g↔ğ, o↔ö, u↔ü (ve büyük harf karşılıkları I↔İ, S↔Ş, C↔Ç, G↔Ğ, O↔Ö, U↔Ü); orijinal hariç, kararlı sıra.
  - `class UserLexicon(dao: UserWordDao, clock) { suspend fun add(word: String, source: String); suspend fun contains(word: String): Boolean; suspend fun all(): List<String>; suspend fun clear() }` — anahtar `TurkishText.fold`.
  - `class CorrectionMemory(dao: CorrectionDao, clock) { suspend fun record(recognized: String, corrected: String); suspend fun suggestions(recognized: String): List<String>; suspend fun clear() }` — anahtar `fold(recognized)`.
  - `data class Suggestion(val text: String, val source: SuggestionSource)`; `enum class SuggestionSource { RECOGNIZED, CORRECTION, USER_WORD, WORD_LIST }`; `class SuggestionEngine(memory: CorrectionMemory, lexicon: UserLexicon, wordList: () -> WordLookup?) { suspend fun suggest(recognized: String): List<Suggestion> }` — sıra: tanınan metin, düzeltme belleği (sayı azalan), geçişlerden kullanıcı sözlüğünde olanlar, geçişlerden sözcük listesinde olanlar; tekrarsız; en çok 6; hiçbir zaman kendiliğinden uygulanmaz. `fun interface WordLookup { fun contains(word: String): Boolean }`.
  - `object ReviewText { fun applyLineEdit(original: RecognizedLine, edited: String): RecognizedLine }` — boşlukla belirteçler; belirteç sayısı aynıysa her kelimenin metni değişir, kutu kalır, değişen kelime `Ok`; farklıysa yeni kelimeler satır kutusuna harf sayısıyla orantılı yayılır, hepsi `Ok`; boş satır kelimesiz kalır.
  - `data class CerWer(val cer: Double, val wer: Double)`; `object LocalAccuracy { fun compute(recognized: String, corrected: String): CerWer }`.
  - `class ReviewViewModel(sessionId: String, repo: ScanRepository, suggestions: SuggestionEngine, lexicon: UserLexicon, memory: CorrectionMemory)` — `val state: StateFlow<ReviewUiState>` (sayfa, satırlar, seçili kelime, işaret sayısı, sayfa durumu, yerel CER/WER); `fun selectWord(line: Int, word: Int)`, `fun selectBox(x: Float, y: Float)`, `fun confirm()` ("Doğru": işaret kalkar), `fun addToDictionary()`, `fun applySuggestion(s: Suggestion)` (düzeltme belleğine yazılır), `fun editLine(line: Int, text: String)`, `fun nextFlag()`, `fun goToPage(n: Int)`; her değişiklik `rec_N.json` + `reviewState` (`PARTIAL`; işaret kalmadıysa ve kullanıcı her sayfayı açtıysa `REVIEWED`).
  - `ReviewScreen`: okuyucunun yerleşim kuralı (yan yana / üstte görüntü %45, altta metin %55); görüntüde kelime kutusu vurgusu; CHECK sarı alt çizgi + "?" simgesi, UNREADABLE kırmızı kesik çerçeve + "!" simgesi; TalkBack "kontrol et"/"okunamadı"; standart `TextField` seçim/kopyala/yapıştır; üst çubuk "Sayfa 2/4 · 7 kelime kontrol bekliyor", "‹", "›", "Sonraki işaret".
  - Ayarlar: "El yazısı verilerini sil" (kullanıcı sözlüğü + düzeltme belleği; onay diyaloğu).

| Anahtar | en | tr |
|---|---|---|
| `review_flags_waiting` | %1$d words need checking | %1$d kelime kontrol bekliyor |
| `review_page_of` | Page %1$d/%2$d | Sayfa %1$d/%2$d |
| `review_next_flag` | Next mark | Sonraki işaret |
| `review_correct` | Correct | Doğru |
| `review_add_to_dictionary` | Add to dictionary | Sözlüğe ekle |
| `review_check_word` | check | kontrol et |
| `review_unreadable_word` | unreadable | okunamadı |
| `review_state_not_reviewed` / `_partial` / `_reviewed` | Not reviewed / Partly reviewed / Reviewed | İncelenmedi / Kısmen / İncelendi |
| `review_local_accuracy` | On this page: %1$s%% character, %2$s%% word errors | Bu sayfada: %%%1$s harf, %%%2$s kelime hatası |
| `settings_clear_handwriting_data` | Delete handwriting data | El yazısı verilerini sil |

- [ ] **Step 1: Failing tests** saf JVM:
  - `TurkishTextTest`: `turkishCaseFoldingForLookups` (Review Focus 1: `fold("İSTANBUL") == "istanbul"`, `fold("IŞIK") == "ışık"`, `fold("Istanbul") == "ıstanbul"`, sonuçta U+0307 yok), `togglesCoverAllPairs` (`"sis"` → `"şis","siş","şiş","sıs",…` beklenen küme), `togglesCapped`.
  - `SuggestionEngineTest` (bellek içi sahte DAO'lar): `orderIsRecognizedThenMemoryThenUserThenWordList`, `neverMoreThanSix`, `noDuplicates`, `foldedLookupFindsDotlessForms` ("annemle" düzeltmesi "ANNEMLE" tanınınca gelir).
  - `ReviewTextTest`: `sameTokenCountKeepsBoxes`, `extraTokenSpreadsOverLine`, `removedTokenSpreadsOverLine`, `emptyEditLeavesNoWords`.
  - `LocalAccuracyTest`: `knownValues`.
- [ ] **Step 2: Failing tests** `ReviewViewModelTest` (Robolectric): `tapWordHighlightsBoxAndTapBoxSelectsWord`, `confirmRemovesFlagAndUpdatesCount`, `suggestionNeverAppliedAutomatically` (öneri listesi gelir, metin değişmez), `applySuggestionRecordsCorrection`, `addToDictionaryRaisesLaterPages` (aynı kelime sonraki sayfada `UserLexicon`'da), `nextFlagCyclesAcrossPages`, `pageStateMovesNotReviewedPartialReviewed`, `editsPersistToRecognitionJson`.
- [ ] **Step 3: Failing tests** `ReviewScreenTest` (sahte `rec_N.json`): `checkAndUnreadableMarksHaveIconsAndLabels` (renk dışı işaret), `copyPasteSelectWorkInTextField`, `sideBySideOnTabletStackedOnPhonePortrait`, `largeFontNoClipping`.
- [ ] **Step 4: Run** → FAIL; uygula; → PASS (birim + `$S/te/run.sh …ReviewScreenTest`). `$S/ktlint`, minSdk grep.
- [ ] **Step 5: Commit** `feat(scan): handwriting review with confidence marks, suggestions, user dictionary and correction memory`

### Task 17: Metin modu, "doğrulanmadı" notu, `replaceScanFile` ve E1 turu

**Files:**
- Modify: `app/src/main/bindings/src/scan/pdf_writer.rs` (`Text`), `scan/text_layer.rs` (`text_mode_ops`)
- Create: `app/src/main/bindings/src/scan/fonts.rs`
- Modify: `library/LibraryRepository.kt` (`replaceScanFile`, `addReplaceListener`), `library/BookTextServices.kt`, `library/reader/ReaderViewModel.kt`, `library/reader/ReaderScreen.kt`, `library/reader/TranslationPane.kt`, `library/data/BookTextDaos.kt` (`deleteForBook`), `ScanExporter.kt` (yeniden yazım yolu), `ExportSheet.kt` (Metin + "Orijinal sayfaları ekle"), `res/values*/strings.xml`
- Create: `app/src/main/java/dev/davidv/translator/library/scan/review/UnverifiedNote.kt`
- Test: Rust testleri; `LibraryRepositoryTest.kt` (yeni), `ScanExporterTest.kt` (yeni), `app/src/androidTest/java/dev/davidv/translator/library/scan/HandwritingEndToEndTest.kt`

**Interfaces:**
- Produces:
  - `fonts.rs`: `#[uniffi::export] pub fn text_mode_font() -> Option<String>` — yalnız izin listesindeki sistem dosyaları: `/system/fonts/Roboto-Regular.ttf`, `/system/fonts/RobotoStatic-Regular.ttf`, `/system/fonts/NotoSans-Regular.ttf`, `/system/fonts/NotoSerif-Regular.ttf` (ilk bulunan ve `çğıİöşüÇĞÖŞÜ` kapsayan); yoksa `None`. Lisanslar: Roboto Apache-2.0, Noto OFL-1.1.
  - `PdfPageInput` + `pub append_original: bool`; `Text` sayfası: doğrulanmış metin `OcrLayout` paragraf sırasıyla, sol hizalı, sayfa kenar boşluğu 54 pt, 11 pt; yazı tipi `FontMetrics::from_file_for_text` + `pdf_font_embed::embed_font` küçük geçici lopdf `Document`'te, nesneler yeniden numaralanarak akışa kopyalanır (yazı tipi başına bir kez); taşan metin yeni sayfaya; `append_original` ise ardından aynı sayfanın Görüntü sayfası. `text_mode_font() == None` iken `Text` → `InvalidInput`.
  - `LibraryRepository.suspend fun replaceScanFile(bookId: String, tempFile: File): ReplaceResult` (`storageLock` altında: hash, aç + sayfa sayısı, `sync`, `renameTo(<id>.pdf)`, `BookDao.replaceFile` (`textRevision + 1`), `PageTextDao.deleteForBook`, `SegmentTranslationDao.deleteForBook`, kapak yeniden çizilir, dinleyiciler); `sealed interface ReplaceResult { object Replaced; object Unreadable; object NotFound; data class Failed(val e: Exception) }`; `fun addReplaceListener(listener: suspend (bookId: String) -> Unit)`. `BookTextServices` `evict(bookId)` ile (DocumentKeeper dahil) kaydolur. Kitap kimliği ve `reading_positions` korunur.
  - `ReaderViewModel`: `BookDao.observeById` → `textRevision` değişince belge yeniden açılır, `currentPage` korunur.
  - `ScanExporter.rewrite(sessionId: String): Flow<ExportProgress>` — DONE oturumun `bookId`'si için aynı seçeneklerle yeni PDF → `replaceScanFile`; `originMeta` güncellenir (incelenen sayfalar `verified = true`).
  - `@Composable fun UnverifiedNote(onReview: (() -> Unit)?)` — okuyucu sayfasında ve panelde, `origin == HANDWRITING && meta.unverified(page)` iken; "İncele" yalnız oturum varsa.

| Anahtar | en | tr |
|---|---|---|
| `scan_unverified_note` | The text of this page was recognized automatically from handwriting and has not been checked. | Bu sayfanın metni el yazısından otomatik tanındı, doğrulanmadı. |
| `scan_review_action` | Review | İncele |
| `scan_pdf_subject_unverified` | The text layer is automatic handwriting recognition; not verified. | Metin katmanı otomatik el yazısı tanımadır; doğrulanmadı. |
| `scan_append_originals` | Add the original pages | Orijinal sayfaları ekle |
| `scan_append_originals_off_warning` | Without the original pages, the text is the only record of the handwriting. | Orijinal sayfalar eklenmezse el yazısının tek kaydı metin olur. |
| `scan_text_mode_unavailable` | Text PDF is off: no permitted font was found on this device. | Metin PDF'i kapalı: bu cihazda izinli yazı tipi bulunamadı. |
| `scan_text_mode_suggested` | This page is reviewed. A text PDF is possible. | Bu sayfa incelendi. Metin PDF'i yapılabilir. |
| `scan_rewrite_pdf` | Update PDF | PDF'i güncelle |

- [ ] **Step 1: Failing Rust tests**: `text_mode_extracts_verified_text_in_order` (Mac'te izin listesi yerine test yazı tipi yolu enjekte edilir: `text_mode_font_from(candidates)`), `text_mode_followed_by_original_page_when_appended` (sayfa sayısı 2), `text_mode_refused_without_font`, `text_font_objects_written_once_for_many_pages`, `unverified_subject_written_when_given`. Run `$S/engine-test/mac-check.sh test … scan::` → FAIL → uygula → PASS; clippy.
- [ ] **Step 2: Failing Kotlin tests** `LibraryRepositoryTest`: `replaceScanFileKeepsIdAndPositionAndBumpsRevision`, `replaceDropsPageTextsAndTranslations`, `replaceNotifiesListeners`, `unreadableTempLeavesBookUntouched`, `replaceIsAtomicOnCrash` (rename öncesi istisna → eski dosya bayt bayt aynı). `ScanExporterTest`: `rewriteMarksReviewedPagesVerified`, `textModeOnlyWithFontAndReview`.
- [ ] **Step 3: Failing tests** `HandwritingEndToEndTest` (`ScriptedRecognizer` el yazısı sonucu, CHECK ve UNREADABLE kelimeli): `unverifiedNoteInReaderAndPaneThenGoneAfterReview` (not + "İncele" → inceleme ekranı → "Doğru" → "PDF'i güncelle" → not yok, aynı kitap kimliği, aynı okuma konumu, panel metni düzeltilmiş), `rewriteReopensDocumentWithNewText`, `textModePdfReadsVerifiedText`, `keptOriginalsLiveUnderBooksOrig`.
- [ ] **Step 4:** Uygula. Birim → PASS; `$S/ktlint`, minSdk grep.
- [ ] **Step 5: Commit** `feat(scan): text-mode PDF, unverified-handwriting note and in-place PDF rewrite after review`
- [ ] **Step 6: Aşama sonu.** Push yok (Global Push); CI kapıları (`htr-smoke` dahil) Task 20 push'unda. **E1 turu** (Rust'a bağlı ekranlar Task 11 Step 9 `.so` kuralına göre) (yordam): El yazısı oturumu (sentetik el yazısı sayfaları `eval-data/htr` örneklerinden galeriye), tanıma ilerlemesi, inceleme ekranı (tablet yan yana, telefon alt alta, iki yön, büyük yazı), öneri şeridi, Sözlüğe ekle, Sonraki işaret, okuyucuda "doğrulanmadı" notu, PDF güncelleme, Metin PDF'i + orijinal sayfa eki, Ayarlar'dan silme. Bench: el yazısı tanıma sayfa başı ms (emülatör, cihaz değil). Ekranlar `~/OkumaHane-ekranlar/E1/`.
- [ ] **Step 7:** PROGRESS (Task 15 ölçüm tablosu, testler, tur), DECISIONS (Metin modu yazı tipi izin listesi, DONE oturumların saklanması), TEST_PLAN (gerçek el yazısı — kullanıcının kendi denemesi, veri cihazda kalır; işaret kalibrasyonu; inceleme akıcılığı — **bekliyor**). **Commit** `docs: handwriting phase evidence, decisions and device checklist`.

## E2 — Sözlük

### Task 18: Türkçe sözcük listesi paketi (hunspell-tr), sözlük kanıtı, yayın hazırlığı

**Files:**
- Create: `tools/wordlist/build_tr_wordlist.sh`, `app/src/main/bindings/examples/wordlist_fst.rs` (`required-features = ["scan-eval"]`)
- Create: `app/src/main/bindings/src/scan/wordlist.rs`
- Modify: `scan/handwriting.rs` (`word_level` sözlük kanıtı), `default_handwriting_options` (kalibre eşikler)
- Create: `app/src/main/java/dev/davidv/translator/library/scan/lexicon/TurkishWordListPack.kt`, `WordListSection.kt`
- Modify: `ui/screens/LanguageAssetManagerScreen.kt` ("OkumaHane paketleri" bölümü), `HandwritingRecognizer.kt`, `SuggestionEngine` bağlantısı, `app/src/main/assets/pack_digests.json` (yeni girdi), `res/values*/strings.xml`, `docs/DECISIONS.md`
- Test: Rust `wordlist.rs` testleri; `app/src/test/java/dev/davidv/translator/library/scan/lexicon/TurkishWordListPackTest.kt` (Robolectric), `app/src/androidTest/java/dev/davidv/translator/library/scan/WordListPackTest.kt`

**Interfaces:**
- Produces:
  - `build_tr_wordlist.sh <hunspell-tr dizini> <çıktı>`: `tdd-ai/hunspell-tr` belirli bir commit'te (SHA betikte sabit) klonlanır; **çalıştırmadan önce** deponun betikleri ve `.aff`/`.dic` dosyaları incelenir, yalnız veri dosyaları kullanılır; genişletme hunspell `unmunch` (yalnız derleme aracı, uygulamaya girmez) ile; sıralama: ek derinliği artan, sonra uzunluk artan, sonra `LC_ALL=C` sözlük sırası; ilk 300 000 biçim; `TurkishText.fold` ile aynı kurala göre küçültülmüş; tekrarsız; `LC_ALL=C sort -u` → `wordlist_fst` → `tr_words_v1.fst`. Sıklık listesi yalnız lisansı doğrulanmış açık bir kaynak bulunursa (DECISIONS'a kaynak + lisans); bulunmazsa yukarıdaki sıra kullanılır.
  - `wordlist.rs`: `#[derive(uniffi::Object)] pub struct WordList` — `#[uniffi::constructor] fn open(path: String) -> Result<Arc<Self>, ScanError>` (dosya belleğe okunur, `fst::Set`), `fn contains(&self, word: String) -> bool` (Rust tarafı Türkçe katlama: `İ→i`, `I→ı`, sonra `to_lowercase`), `fn present_toggles(&self, word: String, max: u32) -> Vec<String>`, `fn len(&self) -> u64`.
  - `recognize_handwriting_page(models, processed_path, options, lexicon: Option<Arc<WordList>>, user_words, cancel)`; `HandwritingRecognizer(…, wordList: () -> WordList?)`; `SuggestionEngine`'in `WordLookup`'ı `WordList.contains`'e bağlanır.
  - `word_level` sözlük kanıtı: `lexicon_hit == Some(true)` (sözlükte veya kullanıcı sözlüğünde) → güven `min(1, c + 0.10)`; `Some(false)` → `c − 0.10`; `None` → değişmez; sonra eşikler. Kanıt adımı eşik ayarından önce `htr_eval --lexicon` ile yeniden ölçülür ve eşikler yeniden ayarlanır.
  - `object TurkishWordListPack { const val PACK_ID = "okumahane-wordlist-tr-v1"; const val URL = "https://github.com/Aliemree/offline-translator/releases/download/wordlist-tr-v1/tr_words_v1.fst"; const val SIZE_BYTES: Long; const val INSTALL_PATH = "okumahane/wordlist/tr_words_v1.fst"; fun installed(baseDir: File): File?; suspend fun download(installer: PackInstaller, baseDir: File, onProgress: (Long) -> Unit); fun delete(baseDir: File) }` — indirme `PackInstaller.downloadFile` (özet tablosuyla doğrulanır; tabloya girdi eklenir).
  - `WordListSection`: Dil yöneticisinde "Türkçe el yazısı sözlüğü" satırı; boyut indirmeden önce; İndir / Sil; atıf satırı "hunspell-tr, MIT".

| Anahtar | en | tr |
|---|---|---|
| `wordlist_title` | Turkish handwriting dictionary | Türkçe el yazısı sözlüğü |
| `wordlist_size` | %1$s download | %1$s indirme |
| `wordlist_attribution` | Word list: hunspell-tr, MIT license | Sözcük listesi: hunspell-tr, MIT lisansı |
| `okumahane_packs` | OkumaHane packs | OkumaHane paketleri |

- [ ] **Step 1: Failing tests** `wordlist.rs` (testte küçük fst kurulur): `wordListLookupFoldsTurkishCase` ("İSTANBUL" ve "istanbul" bulunur; "ıstanbul" bulunmaz), `present_toggles_only_returns_listed_forms` ("cars" → yalnız listedeki "çarş…"), `open_rejects_non_fst`. `handwriting.rs`: `lexicon_hit_raises_and_lowers_confidence` (0,75 + hit → `Ok`; 0,50 − miss → eşiğe göre `Unreadable`).
- [ ] **Step 2: Failing tests** `TurkishWordListPackTest`: `downloadVerifiesDigestThenInstalls`, `deleteRemovesFile`, `sizeShownBeforeDownload`; `WordListPackTest` (enstrümantasyon, yerel `file:` kaynağı): `sectionShowsSizeDownloadsAndDeletes`.
- [ ] **Step 3: Run** Rust + Kotlin → FAIL; uygula; → PASS. `$S/ktlint`, minSdk grep; `Cargo.lock` `+name` 0.
- [ ] **Step 4: Varlık hazırlığı (yerel).** hunspell-tr incelemesi (lisans dosyası MIT, betik içeriği) DECISIONS'a; `build_tr_wordlist.sh` → `$S/te/release/tr_words_v1.fst`; testler: içerir "evlerimizden", "gittik", "kitaplar", "çarşıya", "annemle"; ≥ 200 000 biçim; ≤ 5 MB. SHA-256 ve boyut hesaplanır; `TurkishWordListPack.SIZE_BYTES` ve `pack_digests.json` girdisi yazılır. `htr_eval --lexicon $S/te/release/tr_words_v1.fst --tune` → eşikler güncellenir, tablo DECISIONS'a.
- [ ] **Step 5: Commit** `feat(scan): optional Turkish word-list pack with lexicon evidence and diacritic suggestions`
- [ ] **Step 6: STOP — kullanıcı onayı.** Kullanıcıya gösterilir: dosya adı, boyut, SHA-256, kaynak commit'i, lisans (MIT), yayın yeri (`Aliemree/offline-translator` Release `wordlist-tr-v1`, yalnız model paketi, APK değil). Açık onaydan sonra: `gh release create wordlist-tr-v1 $S/te/release/tr_words_v1.fst --repo Aliemree/offline-translator --title "Türkçe el yazısı sözlüğü v1" --notes "<kaynak, lisans, SHA-256>"`; yüklenen dosya düz UA ile geri indirilip özet karşılaştırılır. Onay yoksa paket "yayın bekliyor" kalır; uygulama sözlüksüz çalışır (E1 pakete bağlı değil).
- [ ] **Step 7: Aşama sonu.** Push yok (Global Push); CI Task 20 push'unda. **E2 turu**: Dil yöneticisinde sözlük satırı (boyut, indir, sil), inceleme öneri şeridinde sözlük biçimleri ("cars" → "çarşı"), sözlük indirilmeden ve indirildikten sonra işaret sayısı. Ekranlar `~/OkumaHane-ekranlar/E2/`.
- [ ] **Step 8:** PROGRESS/DECISIONS; **Commit** `docs: word-list pack evidence and calibrated thresholds`.

## T3 — İsteğe bağlı cila

### Task 19: Canlı köşe önizlemesi, otomatik çekim, çizgili kâğıt ayarı

**Files:**
- Create: `app/src/main/java/dev/davidv/translator/library/scan/capture/LiveQuadAnalyzer.kt`, `StableQuadDetector.kt`
- Modify: `ScanCaptureScreen.kt`, `ScanCaptureViewModel.kt`, `HandwritingRecognizer.kt` (`remove_rules` ayarı), `res/values*/strings.xml`
- Test: `app/src/test/java/dev/davidv/translator/library/scan/capture/StableQuadDetectorTest.kt` (saf JVM), `app/src/androidTest/java/dev/davidv/translator/library/scan/LiveQuadTest.kt`

**Interfaces:**
- Consumes: Task 6 `detect_quad_rgba`.
- Produces:
  - `class LiveQuadAnalyzer(engine: (ByteArray, Int, Int) -> QuadDetection, maxFps: Int = 5) : ImageAnalysis.Analyzer` — `ImageAnalysis` 640×480, `STRATEGY_KEEP_ONLY_LATEST`, `OUTPUT_IMAGE_FORMAT_RGBA_8888`; satır adımı sıkıştırılır; yalnız tarayıcı ekranı görünürken bağlanır, duraklatınca bırakılır.
  - `class StableQuadDetector(windowMs: Long = 1_000, maxMovePercentOfDiagonal: Float = 1.5f, clock: () -> Long) { fun offer(q: QuadDetection): Boolean /* true = otomatik çekim zamanı */ ; fun reset() }` — `Fallback` kaynaklı dörtgen sayılmaz; çekimden sonra `reset`, aynı sayfa için ikinci tetik yok (2 sn bekleme).
  - Ayarlar (tarayıcı menüsü): "Otomatik çek" (varsayılan kapalı), "Çizgili kâğıt çizgilerini yok say" (El yazısı türünde, varsayılan açık).

| Anahtar | en | tr |
|---|---|---|
| `scan_auto_capture` | Capture automatically | Otomatik çek |
| `scan_ignore_ruling` | Ignore lines on ruled paper | Çizgili kâğıt çizgilerini yok say |

- [ ] **Step 1: Bütçe kapısı.** `ScanBenchActivity`'ye canlı kare ölçümü eklenir: 640×480 RGBA `detect_quad_rgba` medyan ms ve kare başı PSS artışı (5556). Medyan > 150 ms ise **STOP**: T3 ertelenir, sayılar ve karar PROGRESS/DECISIONS'a, Task 20'ye geçilir.
- [ ] **Step 2: Failing tests** `StableQuadDetectorTest`: `stableForOneSecondTriggersOnce`, `movementResetsWindow`, `fallbackNeverTriggers`, `noSecondTriggerWithinCooldown`. `LiveQuadTest` (sanal sahne kamerası varsa; yoksa `assumeTrue`): `overlayShownOnlyWhileScannerVisible`, `analysisUnboundOnPause`, `fpsCappedAtFive` (1 sn'de ≤ 5 analiz).
- [ ] **Step 3: Run** → FAIL; uygula; → PASS. `$S/ktlint`, minSdk grep.
- [ ] **Step 4: Commit** `feat(scan): live corner preview, stable-corner auto capture and ruled-paper setting`
- [ ] **Step 5: T3 turu** (yordam; sanal sahne kamerası): canlı dörtgen, otomatik çekim, ayar menüsü. Ekranlar `~/OkumaHane-ekranlar/T3/`. PROGRESS; TEST_PLAN (gerçek kamerada canlı önizleme, pil/ısı — bekliyor). **Commit** `docs: live preview evidence`.

## Son

### Task 20: Tam regresyon turu, belgeler, push ve CI

**Files:**
- Modify: `docs/PROGRESS.md`, `docs/DECISIONS.md`, `docs/TEST_PLAN.md`, `docs/ROADMAP.md` (TE kutuları yalnız kanıtla), `docs/HANDOFF.md`, `docs/ARCHITECTURE.md` (scan modülü bölümü)

- [ ] **Step 1:** `git log origin/develop..develop`, `git diff --stat origin/develop`; `git diff origin/develop | grep -iE 'password|BEGIN .*KEY|Test_ceviri|eval-data/|\.wav|\.pcm|aliemre@'` boş; `git ls-files eval-data` boş; `git diff origin/develop -- app/src/main/bindings/Cargo.lock | grep -c '^+name'` → 0; `app/schemas/…/3.json` CI artifact'iyle aynı.
- [ ] **Step 2:** Tüm yerel kapılar: `$S/engine-test/mac-check.sh test --lib --no-default-features --features scan scan::` + `--test pdf_writer_memory` + clippy; `$S/te/gtest.sh testFullDebugUnitTest ktlintCheck detekt detektHardcodedStrings`; `$S/emu-lock.sh emulator-5556 $S/te/run.sh` ile `dev.davidv.translator.library` paketinin tamamı → OK.
- [ ] **Step 3: Tam regresyon turu** (yordam; 5558/5556 debug ve — kullanıcı açıkça izin verirse — 5554 release; telefon + tablet, dikey + yatay, uçak modu). Rust'a bağlı ekranlar yerel `.so` ile; yerel `.so` yoksa Step 6'daki push'tan sonra CI artifact'iyle (Task 11 Step 9). Mevcut özellikler: ana çeviri ekranı (metin), görüntü çevirisi + DocAlign köşe düzenleyici, canlı kamera çevirisi, Dil yöneticisi (indir, özet doğrulandı, sil), sözlük, Ayarlar, kitaplık (PDF ekle, ara, sil), okuyucu (yakınlaştırma, sayfa git, yer imi), iki panel çeviri, taranmış kitap OCR'ı, seslendirme (oynat, vurgu, takip, uyku zamanlayıcısı, kilit ekranı medya tuşları), paylaşım hedefleri. Yeni: tarayıcı (izin, çekim, galeri, köşe), düzenleyici, Görüntü/Hibrit/Metin PDF'i, > 20 sayfa bildirimli dışa aktarma, kitaplık simgeleri, okuyucu + panel + anlatım taranmış PDF'te, inceleme ekranı, doğrulanmadı notu ve güncelleme, sözlük paketi, canlı önizleme (T3 yapıldıysa), yarım kalan taramalar (`am kill` sonrası). Ekranlar `~/OkumaHane-ekranlar/TE-son/`; bulunan hata → sahibi olan dosyada test + düzeltme commit'i (push yok).
- [ ] **Step 4: Belgeler.** PROGRESS: test sayıları (JVM/Robolectric/enstrümantasyon/Rust host), `scan_eval` ve `htr_eval` tabloları (sentetik; iyimser notu), APK boyut farkı, bench (emülatör, cihaz değil), tur özeti, ertelenen ekranlar. DECISIONS: TE kararlarının özeti (paket, DocAligner lisansı, CIDToGIDMap sonucu, eşikler, sözlük sıralama kaynağı, push kuralı) ve sınır satırı: "Kişisel el yazısı örnekleri yalnız kullanıcı sözlüğü ve düzeltme belleğiyle iyileşir; model uyarlaması (ince ayar, kişiye özel eğitim) yok." El yazısı değerlendirmesi kullanıcı kararıyla yalnız sentetiktir; gönüllü/kişisel örnek oturumu kurulmaz. TEST_PLAN: spec "Yalnız cihazda" listesinin tamamı Tab A9 ve bir telefon için **bekliyor** (gerçek kamera, gerçek el yazısı doğruluğu — sentetik sayı gerçek el yazısı sonucu sayılmaz —, performans tablosu ve 50 sayfalık oturumda tepe PSS/ısı/pil, Samsung CameraX, dış uygulamalarda arama/seçim). HANDOFF: sonraki adım Osmanlıca tasarımı, M5–M7 ilişkisi (`CameraPermissionGate`, `TempFileJanitor`, özet tablosu M5.3/M7.3'te yeniden kullanılır; yeni ekranlar M6.1 matrisine, yeni bileşenler M7.4 lisans envanterine). ARCHITECTURE: scan katmanı diyagramı.
- [ ] **Step 5: Commit** `docs: TE evidence, decisions, device checklist and handoff`.
- [ ] **Step 6: Tek push ve CI.** Belgeler commit edildikten sonra bir kez `git push origin develop`; `gh run watch <id> --exit-status`. Beklenen: `build` (4 bacak), APK boyut kapısı (≤ 400 KB/ABI), `rust-host`, `htr-smoke`, `emulator-tests` (`dev.davidv.translator.library`: M1–M4 + TE) yeşil. Kırmızıda superpowers:systematic-debugging; düzeltme commit'i + yalnız bu kırmızıyı gidermek için bir push; test silinmez/atlanmaz/gevşetilmez. CI yeşilse ertelenen Rust'a bağlı tur ekranları CI artifact'iyle yapılır; bulgular ve PROGRESS satırı yerelde commit edilir, ayrı push açılmaz (sonraki kilometre taşının tek push'una biner).

---

## Self-review notları
- Spec kapsamı: Hedef 1 → T9; 2 → T5, T6, T9, T10; 3 → T5; 4 → T5, T10; 5 → T10; 6 → T7, T12, T13, T17; 7 → T7, T11, T13; 8 → T8, T11; 9 → T11; 10 → T14; 11 → T14 (satır kapısı yok); 12 → T14, T16, T18; 13 → T16; 14 → T16; 15 → T18. Anti-hedefler: sayfa kaybı → T8, T10, T11; sessiz düşme → T13, T14; doğrulanmamış Metin → T13, T17; EXIF → T2, T5, T7, T11; pakete bağımlılık → T6; bellek → T5, T7; paylaşılan depo/ağ → T11; DocAlign regresyonu → T4. Veri modeli → T3, T8, T17. Hata tablosu → T8, T9, T11, T13. Performans → T11 (bench), T13, T17, T19. Güvenlik listesi → T1, T2, T7, T11, T15, T16, T18. Değerlendirme → T6, T15. Test stratejisi → her görev; yerel turlar → T4, T11, T13, T17, T18, T19, T20. Aşamalar T0 → T1–T4; T1 → T5–T11; T2 → T12–T13; E1 → T14–T17; E2 → T18; T3 → T19.
- Spec ile çelişkilerin çözümü:
  1. Kotlin paketi `dev.davidv.translator.scan` ↔ CI kapısı yalnız `dev.davidv.translator.library` paketini koşar: üretim kodu ve testler `dev.davidv.translator.library.scan` altında (anlatımda `library.narration` ile aynı yol).
  2. "Uzun satırlar bindings'teki üretim bölme mantığıyla": bu mantık translator-ocr'da özel (`split_crop_on_whitespace_for_rec_width`); public değil. Davranışı aynı bir kopya `scan/split.rs`'de, MIT kaynak notuyla; davranış testi sabit beklenen değerlerle.
  3. "Matbu kelime kutuları için `ocr_page_lines` genişletilir": `OcrLine` kaydı mevcut Kotlin çağıranlarını bozmasın diye değişmez; tanıma iç fonksiyona (`recognize_lines`) alınır, `recognize_printed_page` aynı tek geçişten `visual_firings`'i kullanır. İkinci tanıma yok kuralı korunur.
  4. `/CIDToGIDMap /Identity` + tek glifli yazı tipi: aralık dışı GID'lerde MuPDF kutusu sıfır çıkarsa (Task 12 testi), tek değişiklik olarak `CIDToGIDMap` akışı (her CID → 1) kullanılır ve DECISIONS'a yazılır.
  5. Spec `tools/eval/htr` Rust ikilisi ↔ bindings crate'i dışında ayrı `Cargo.lock` yeni paket kilidi demektir: ikili `bindings/examples/htr_eval.rs` (aynı kilit), üretici betik ve metinler `tools/eval/htr/`.
  6. "Metin revizyonunu artır": v2'de böyle bir sütun yok; v3 göçüne `books.textRevision` eklendi.
  7. Sözcük listesi "sıklığa göre": hunspell-tr sıklık vermez; lisansı doğrulanmış açık sıklık kaynağı yoksa ek derinliği/uzunluk sırası (Task 18, DECISIONS).
  8. Aşama turları ↔ "kilometre taşı başına tek push, en sonda": yeni Rust kodu `.so` ister; aşama başına push yok. Yerel `.so` yoksa Rust'a bağlı tur ekranları Task 20'deki tek push'tan sonra CI artifact'iyle yapılır (Task 11 Step 9).
  9. Spec "Robolectric: Room v2→v3 göçü" ↔ mevcut desen: göç testi `MigrationTestHelper` ile enstrümantasyonda (şemalar androidTest varlıklarında); DAO davranışı Robolectric'te.
- Bilinçli inceltmeler: işlenmiş görüntü nominal 300 dpi sayılır (sayfa boyutu ön ayardan bağımsız); DONE oturum yalnız "Orijinalleri sakla" açıksa kalır (İncele eylemi ancak o zaman); kelime düzeyi kararı (`word_level`) tek Rust fonksiyonudur, Kotlin ve değerlendirme aracı aynı kuralı kullanır.
- Tür tutarlılığı: `CancelToken`, `ScanError`, `ColorMode`, `PageEncoding`, `FilterParams`, `ProcessRequest` (T5) → T7–T14; `QuadDetection`, `QuadSource` (T6) → T9, T19; `ScanPdfWriter`, `PdfPageInput`, `PdfMeta`, `QualityPreset`, `PdfPageMode` (T7) → T11–T13, T17; `RecognizedPage`/`RecognizedLine`/`RecognizedWord`/`WordLevel`/`TextDirection` (T12) → T13–T17; `HandwritingOptions`, `word_level` (T14) → T15, T16, T18; `WordList` (T18) → T18'de `recognize_handwriting_page`, `HandwritingRecognizer` ve `SuggestionEngine`'e eklenir; `PdfPageInput` T7'de kurulur, T12 `recognized`, T17 `append_original` alanlarını ekler; `ScanRepository`, `ScanKind`, `ScanState`, `RecognitionStatus`, `ReviewState` (T8) → T9–T17; `PageRecognizer`, `Availability`, `PdfModeRule`, `ScanOriginMeta` (T13) → T16, T17; `BookOrigin`, `textRevision` (T3) → T11, T13, T17.
