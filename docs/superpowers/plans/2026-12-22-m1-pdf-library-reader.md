# M1 — PDF kitaplığı ve okuyucu: uygulama planı

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** OkumaHane kimliğiyle imzalı, güncellenebilir APK; PDF içe aktarma, kitaplık, WPS benzeri sürekli kaydırmalı/zoomlu okuyucu, kalıcı okuma konumu ve yer imi; M2–M4 okuma takibi için overlay ve segment konumu hazır.

**Architecture:** Yeni kod `dev.davidv.translator.library` paketinde (Kotlin namespace değişmez, yalnız `applicationId` değişir). Veri Room'da; PDF erişimi `PdfRenderer` üzerine kurulu, belge başına tek iş parçacıklı bir soyutlama (`PdfDocumentHandle`) ile. Okuyucu Compose `LazyColumn` + düzen tabanlı zoom; sayfa üstünde PDF-nokta koordinatlı overlay katmanı. Gezinme mevcut NavHost'a iki rota ekler; dış PDF'ler `MainActivity` niyet akışından girer.

**Tech Stack:** Kotlin 2.2.21, Compose BOM 2024.12.01, Navigation Compose 2.8.5, Room 2.7.x + KSP, coroutines 1.7.3, JUnit4, Robolectric (JVM testleri), AndroidX Test + Compose UI test (emülatör), GitHub Actions (Docker derleme + KVM emülatör).

**Spec:** `docs/superpowers/specs/2026-12-22-m1-pdf-library-reader-design.md`

## Global Constraints
- Klavye: uygulama kullanıcının klavye düzenini (F/Q) veya klavye uygulamasını değiştirmez; metin alanları yalnız `KeyboardType` belirtir.
- Offline: yeni ağ izni, ağ çağrısı veya online bağımlılık yok.
- `minSdk = 23`, `targetSdk = 36`; release lint `NewApi` fatal — API 24+ çağrıları sürüm koşuluyla korunur.
- `applicationId = "dev.aliemree.okumahane"`, uygulama adı `OkumaHane`; `namespace = "dev.davidv.translator"` ve AIDL/intent action adları değişmez.
- Rust/translator-rs ve upstream çeviri/OCR/TTS kodu değişmez (yalnız aşağıda adı geçen satırlar).
- Tüm UI metinleri `res/values/strings.xml` (İngilizce, varsayılan) + `res/values-tr/strings.xml` (Türkçe) içinde; `detektHardcodedStrings` geçer.
- Yeni ekranlar Android 16 edge-to-edge altında `Scaffold`/`WindowInsets` ile sistem çubuklarının altında kalmaz.
- Kitap dosyaları `filesDir/books/`; mutlak yol veritabanına yazılmaz, yalnız dosya adı.
- Hedef cihaz: Galaxy Tab A9, 4 GB RAM, 1340×800. Geçici eşikler: ilk sayfa ≤ 1 sn; kaydırmada boş sayfa ≤ 300 ms; 300 sayfa içe aktarma ≤ 10 sn; Java heap ≤ 256 MB.
- Mac'te derleme yok ve kullanıcı kararıyla görev başına push yapılmaz. Görevler yerelde commit edilir; "Run" adımları tüm görevler bitince tek bir `git push origin develop` + `gh run watch <id> --exit-status` ile toplu doğrulanır (Task 12). Bu yüzden her görevde test ve kod dikkatle, derleme hatası bırakmadan yazılır; ara "FAIL beklenir" adımları CI'da ayrıca koşturulmaz. JVM testleri `debug-arm64`, cihaz testleri `emulator-tests` (Task 2) işinde çalışır.
- Anahtar deposu, parola ve kişisel PDF commit edilmez. Test PDF'leri testte üretilir; tek istisna sentetik şifreli PDF varlığı.
- Kod yorumları: kodun neyi garanti ettiğini ve nedenini yazar; issue/aşama kodu veya süreç notu içermez.

## Review Focus
1. Yakınlaştırılmış ve sayfa ortasındayken tableti döndürmek → aynı sayfa ve yaklaşık aynı konum korunur (Task 8, `rotationKeepsPage`).
2. Portre sayfalar arasında yatay (geniş) sayfa olan PDF → her sayfa kendi oranıyla, üst üste binmeden ve atlamadan çizilir (Task 4, `mixedPageSizesReported`; Task 8, `mixedSizeDocumentScrollsToLastPage`).
3. Çok büyük fiziksel sayfa (A0, 2384×3370 pt, taranmış dev görüntü) → bitmap istenen genişlikle sınırlı, OOM yok (Task 4, `hugePageRendersAtRequestedWidth`).
4. Kitaplıktaki kitabın dosyası eksik (yedekten geri yükleme, depolama temizliği) → okuyucu çökmez, Türkçe hata ve "Kitaplıktan kaldır" seçeneği gösterir (Task 8, `missingFileShowsError`).
5. Dil paketi kurulmamışken (açılış `no_languages`) dışarıdan "Birlikte aç" ile PDF gelmesi → okuyucu yine açılır (Task 10, `viewIntentOpensReaderWithoutLanguages`).

---

### Task 1: Kalıcı kimlik ve imza

**Files:**
- Modify: `app/build.gradle.kts` (defaultConfig `applicationId`; `signingConfigs`; `buildTypes.release.signingConfig`)
- Modify: `app/src/main/res/values/strings.xml:2` (`app_name` → `OkumaHane`)
- Modify: `app/src/main/res/xml/shortcuts.xml` (`android:targetPackage="dev.aliemree.okumahane"`)
- Modify: `app/src/main/java/dev/davidv/translator/FilePathManager.kt:21` (`"dev.davidv.translator"` → `context.packageName`)
- Modify: `app/src/androidTest/java/dev/davidv/translator/ExampleInstrumentedTest.kt:37`
- Modify: `.gitignore` (`.signing/`)

**Interfaces:**
- Produces: imza ortam değişkenleri `OKUMAHANE_KEYSTORE_PATH`, `OKUMAHANE_KEYSTORE_PASSWORD`, `OKUMAHANE_KEY_ALIAS`, `OKUMAHANE_KEY_PASSWORD` (Task 2 bunları Docker'a geçirir).

- [ ] **Step 1:** `ExampleInstrumentedTest` beklenen paket adını `"dev.aliemree.okumahane"` yap.
- [ ] **Step 2:** `applicationId = "dev.aliemree.okumahane"`. `signingConfigs` yalnız `OKUMAHANE_KEYSTORE_PATH` tanımlı ve dosya varsa `okumahane` adlı yapılandırmayı oluşturur; release `signingConfig = signingConfigs.findByName("okumahane")` (yoksa imzasız kalır, mevcut davranış). Değerler `providers.environmentVariable(...)` ile okunur.
- [ ] **Step 3:** `app_name`, `shortcuts.xml`, `FilePathManager` değişiklikleri; `.gitignore`'a `.signing/`.
- [ ] **Step 4:** Kontrol: `grep -rn '"dev.davidv.translator"' app/src/main app/src/androidTest` yalnız AIDL/intent action ve sınıf adı referanslarını gösterir (manifest `OPEN_POPUP`, `ITranslationService`, `res/xml/*` sınıf adları, `MainActivity` sabitleri).
- [ ] **Step 5: Commit** `build: OkumaHane application id, app name and optional release signing from environment`

### Task 2: CI — imzalı release, önbellek, lint ve emülatör testleri

**Files:**
- Modify: `.github/workflows/build.yml`

**Interfaces:**
- Consumes: Task 1 ortam değişkenleri.
- Produces: artifact'ler `apk-arm64` (imzalı `app-full-release.apk` ve `noAccessibility`), `apk-debug-arm64`, `unit-test-reports`, `emulator-test-reports`; iş adları `build (…)` ve `emulator-tests`.

- [ ] **Step 1: Anahtar (kullanıcı onayıyla, yerelde).** `keytool -genkeypair -v -keystore ~/OkumaHane-keys/okumahane-release.jks -alias okumahane -keyalg RSA -keysize 4096 -validity 10000` (parolalar rastgele üretilir, `~/OkumaHane-keys/README.txt` içine yazılır). Sonra `gh secret set` ile `OKUMAHANE_KEYSTORE_B64` (`base64 -i`), `OKUMAHANE_KEYSTORE_PASSWORD`, `OKUMAHANE_KEY_ALIAS`, `OKUMAHANE_KEY_PASSWORD`. Kullanıcıya klasörü yedeklemesi söylenir: anahtar kaybolursa güncelleme kurulamaz. Anahtar depoya girmez.
- [ ] **Step 2: Release imzası.** Release matris girdilerinde derlemeden önce secret varsa `.signing/okumahane.jks` dosyasına decode edilir; `docker run` komutuna `-e OKUMAHANE_KEYSTORE_PATH=/build/build/dev.davidv.translator/.signing/okumahane.jks` ve üç parola değişkeni eklenir. Secret yoksa (fork PR) adım atlanır ve APK imzasız kalır. İmza doğrulaması: Docker içinde `apksigner verify --print-certs` çıktısı loga yazılır ve sertifika SHA-256 `OKUMAHANE_CERT_SHA256` repo değişkeniyle karşılaştırılır.
- [ ] **Step 3: Önbellek.** `actions/cache@v4` ile `~/.gradle-docker` (Docker'a `-e GRADLE_USER_HOME=/build/build/dev.davidv.translator/.gradle-home` ile bağlanan dizin) ve `app/src/main/bindings/target`, `app/bindings-bindgen/target`; anahtar `hashFiles('**/Cargo.lock', '**/*.gradle.kts', 'gradle/libs.versions.toml')` + matris etiketi. `.gradle-home/` `.gitignore`'a eklenir.
- [ ] **Step 4: Lint.** `debug-arm64` görev listesine `ktlintCheck detekt detektHardcodedStrings` eklenir (`--continue` korunur).
- [ ] **Step 5: Emülatör işi.** Yeni matris girdisi `label: emu-x86_64`, `abi: x86_64`, görevler `assembleFullDebug assembleFullDebugAndroidTest`; APK'lar `emu-apks` artifact'i olur. Yeni iş `emulator-tests` (`needs: build`, `runs-on: ubuntu-latest`): KVM izni (`/dev/kvm` udev kuralı), `reactivecircus/android-emulator-runner@v2` (`api-level: 34`, `arch: x86_64`, `target: google_apis`, `disable-animations: true`), script: iki APK'yı `adb install -r`, ardından `adb shell am instrument -w -r -e package dev.davidv.translator.library dev.aliemree.okumahane.test/androidx.test.runner.AndroidJUnitRunner | tee instrument.txt`; çıktıda `OK (` yoksa veya `FAILURES!!!` varsa iş başarısız. İkinci çalıştırma `-e class dev.davidv.translator.ExampleInstrumentedTest` aynı kuralla.
- [ ] **Step 6: Upstream cihaz testleri tabanı.** Ayrı adım tüm `androidTest` paketini bir kez çalıştırır, sonucu `emulator-test-reports` artifact'ine koyar; bu adım M1 kapısı değildir ve sonucu `docs/PROGRESS.md`'ye "upstream cihaz testi tabanı" olarak yazılır (geçen/kalan test adları). Kapı olarak tutulmayan her başarısız test nedeniyle birlikte kaydedilir.
- [ ] **Step 7: Run** — push, `gh run watch --exit-status`. Beklenen: tüm `build` işleri yeşil, `emulator-tests` yeşil (henüz `library` paketinde test yoksa `am instrument` `OK (0 tests)` verir), release APK imza sertifikası eşleşir.
- [ ] **Step 8: Commit** `ci: signed release APK, build caches, lint and emulator instrumentation tests`

### Task 3: Room veri katmanı

**Files:**
- Modify: `gradle/libs.versions.toml`, `app/build.gradle.kts` (KSP eklentisi; `room-runtime`, `room-ktx`, `room-compiler` (ksp), `room-testing`; `testImplementation` robolectric, `androidx.test:core`, `kotlinx-coroutines-test`; `ksp { arg("room.schemaLocation", "$projectDir/schemas") }`; `testOptions.unitTests.isIncludeAndroidResources = true`)
- Create: `app/src/main/java/dev/davidv/translator/library/data/LibraryEntities.kt`
- Create: `app/src/main/java/dev/davidv/translator/library/data/LibraryDaos.kt`
- Create: `app/src/main/java/dev/davidv/translator/library/data/OkumaHaneDatabase.kt`
- Create: `app/schemas/…/1.json` (Room üretir, commit edilir)
- Test: `app/src/test/java/dev/davidv/translator/library/data/LibraryDaosTest.kt` (Robolectric, `@Config(sdk = [34])`, in-memory DB)

Sürüm seçimi: Room 2.7.x'in son kararlı sürümü; KSP sürümü `2.2.21-*` ile başlayan son kararlı sürüm (Maven Central'da doğrula). Robolectric'in SDK 34'ü destekleyen son kararlı sürümü.

**Interfaces:**
- Produces:
  - `@Entity(tableName = "books", indices = [Index(value = ["sha256"], unique = true)]) data class BookEntity(@PrimaryKey val id: String, val title: String, val fileName: String, val sha256: String, val fileSizeBytes: Long, val pageCount: Int, val addedAt: Long, val lastOpenedAt: Long?, val coverFileName: String?)`
  - `@Entity(tableName = "reading_positions", foreignKeys = [ForeignKey(BookEntity::class, ["id"], ["bookId"], onDelete = CASCADE)]) data class ReadingPositionEntity(@PrimaryKey val bookId: String, val pageIndex: Int, val pageOffsetFraction: Float, val segmentId: String?, val updatedAt: Long)`
  - `@Entity(tableName = "bookmarks", foreignKeys = [… CASCADE], indices = [Index(value = ["bookId", "pageIndex"], unique = true)]) data class BookmarkEntity(@PrimaryKey(autoGenerate = true) val id: Long = 0, val bookId: String, val pageIndex: Int, val createdAt: Long)`
  - `data class BookWithPosition(@Embedded val book: BookEntity, @Relation(parentColumn = "id", entityColumn = "bookId") val position: ReadingPositionEntity?)`
  - `BookDao`: `fun observeAll(): Flow<List<BookWithPosition>>` (sıralama: `lastOpenedAt` DESC NULLS LAST, sonra `addedAt` DESC), `suspend fun getById(id: String): BookEntity?`, `suspend fun findBySha256(sha: String): BookEntity?`, `suspend fun insert(book: BookEntity)`, `suspend fun deleteById(id: String)`, `suspend fun markOpened(id: String, at: Long)`
  - `ReadingPositionDao`: `suspend fun get(bookId: String): ReadingPositionEntity?`, `suspend fun upsert(position: ReadingPositionEntity)`
  - `BookmarkDao`: `fun observe(bookId: String): Flow<List<BookmarkEntity>>` (pageIndex ASC), `suspend fun add(b: BookmarkEntity)` (`OnConflictStrategy.IGNORE`), `suspend fun remove(bookId: String, pageIndex: Int)`
  - `abstract class OkumaHaneDatabase : RoomDatabase` (`version = 1`, `exportSchema = true`), `companion fun get(context: Context): OkumaHaneDatabase` (tekil, `"okumahane.db"`), `fun inMemory(context: Context): OkumaHaneDatabase` (testler için, `allowMainThreadQueries` yok).

Arama `observeAll` sonucunda Kotlin tarafında yapılır (Task 9); DAO'da `LIKE` yok.

- [ ] **Step 1: Failing tests** `LibraryDaosTest`:
  - `insertAndObserveOrdersByLastOpenedThenAdded` — 3 kitap: A(added=1, opened=null), B(added=2, opened=10), C(added=3, opened=null) → sıra `[B, C, A]`.
  - `duplicateSha256Rejected` — aynı sha ile ikinci `insert` `SQLiteConstraintException` fırlatır.
  - `deletingBookCascadesPositionAndBookmarks` — silme sonrası `ReadingPositionDao.get` null, `BookmarkDao.observe(...).first()` boş.
  - `upsertPositionReplacesAndKeepsSegmentId` — `segmentId = "p3:s7"` yazılır, ikinci upsert page 4 ile yazılır, okunan `pageIndex == 4`, `segmentId` ikinci yazımdaki değer.
  - `bookmarkAddIsIdempotent` — aynı (book, page) iki kez → tek kayıt.
- [ ] **Step 2: Run** — push; beklenen `debug-arm64` derleme hatası (sınıflar yok).
- [ ] **Step 3:** Varlıklar, DAO'lar, veritabanı ve Gradle bağımlılıkları.
- [ ] **Step 4: Run** — beklenen `LibraryDaosTest` 5/5 PASS, şema dosyası üretildi (`app/schemas` commit edilir).
- [ ] **Step 5: Commit** `feat(library): Room database for books, reading positions and bookmarks`

### Task 4: PDF erişim katmanı

**Files:**
- Create: `app/src/main/java/dev/davidv/translator/library/pdf/PdfDocumentHandle.kt`
- Create: `app/src/main/java/dev/davidv/translator/library/pdf/AndroidPdfOpener.kt`
- Create: `app/src/androidTest/java/dev/davidv/translator/library/TestPdfs.kt`
- Create: `app/src/androidTest/assets/library/encrypted.pdf` (sentetik, parola `test`; `tools/make_encrypted_test_pdf.py` ile pypdf kullanılarak üretilir, betik commit edilir)
- Test: `app/src/androidTest/java/dev/davidv/translator/library/pdf/AndroidPdfOpenerTest.kt`

**Interfaces:**
- Produces:
  - `data class PdfPageSize(val widthPt: Float, val heightPt: Float)`
  - `data class PageRegion(val left: Float, val top: Float, val right: Float, val bottom: Float)` — sayfa genişliği/yüksekliğine göre 0..1 kesirler.
  - `interface PdfDocumentHandle : Closeable { val pageCount: Int; val pageSizes: List<PdfPageSize>; suspend fun renderPage(pageIndex: Int, widthPx: Int): Bitmap; suspend fun renderRegion(pageIndex: Int, region: PageRegion, outWidthPx: Int, outHeightPx: Int): Bitmap }`
  - `sealed interface PdfOpenResult { data class Opened(val document: PdfDocumentHandle) : PdfOpenResult; data object PasswordProtected : PdfOpenResult; data object Unreadable : PdfOpenResult; data object Empty : PdfOpenResult }`
  - `fun interface PdfOpener { suspend fun open(file: File): PdfOpenResult }`
  - `class AndroidPdfOpener : PdfOpener`
  - androidTest: `object TestPdfs { fun create(context: Context, pageSizes: List<PdfPageSize>): File; fun uniform(context: Context, pages: Int, size: PdfPageSize = A4): File; val A4: PdfPageSize /* 595×842 */ }` — `android.graphics.pdf.PdfDocument` ile, her sayfaya büyük sayfa numarası yazar.

Uygulama kuralları: belge başına `Executors.newSingleThreadExecutor().asCoroutineDispatcher()`; tüm `PdfRenderer` çağrıları bu dispatcher'da; `close()` renderer, PFD ve dispatcher'ı kapatır ve tekrar çağrılabilir. `pageSizes` açılışta tüm sayfalar bir kez açılarak okunur. Bitmap `ARGB_8888`, çizimden önce beyaz doldurulur (PdfRenderer saydam arka plan bırakır). Yükseklik `round(widthPx * h / w)`. `renderRegion` dönüşüm matrisi: ölçek `sx = outWidthPx / (region genişliği × widthPt)`, öteleme `-region.left × widthPt × sx`. `SecurityException` → `PasswordProtected`; `IOException`/`IllegalArgumentException`/`IllegalStateException` → `Unreadable`; `pageCount == 0` → `Empty`.

- [ ] **Step 1: Failing tests** `AndroidPdfOpenerTest`:
  - `opensAndReportsPageCount` — `uniform(3)` → `pageCount == 3`.
  - `mixedPageSizesReported` — `[A4, (842×595), A4]` → `pageSizes[1] == PdfPageSize(842f, 595f)` (±1).
  - `renderPageUsesRequestedWidthAndAspect` — A4, `widthPx = 600` → bitmap 600×849 (±1); köşe pikseli opak beyaz.
  - `hugePageRendersAtRequestedWidth` — 2384×3370 pt, `widthPx = 1340` → bitmap genişliği 1340, `byteCount ≤ 1340 × 1895 × 4 + 4096`.
  - `renderRegionMatchesFullRenderCrop` — sayfa 1'i 1000 px çiz; bölge `(0.5, 0.5, 1, 1)` 500×(eşleşen yükseklik) çiz; aynı noktalarda 10 örnek pikselin RGB farkı ≤ 16.
  - `passwordProtectedDetected` — `encrypted.pdf` → `PasswordProtected`.
  - `corruptFileUnreadable` — `%PDF-1.4` + 2 KB rastgele bayt → `Unreadable`.
  - `concurrentRendersAreSerialized` — 20 eşzamanlı `renderPage` (`async`) istisnasız tamamlanır.
  - `closeIsIdempotent` — iki kez `close()` istisnasız.
- [ ] **Step 2: Run** — beklenen `emulator-tests` derleme hatası.
- [ ] **Step 3:** `PdfDocumentHandle.kt`, `AndroidPdfOpener.kt`, test PDF betiği ve varlığı.
- [ ] **Step 4: Run** — beklenen 9/9 PASS.
- [ ] **Step 5: Commit** `feat(library): PdfRenderer-backed document handle with serialized rendering`

### Task 5: Kitaplık deposu — içe aktarma ve silme

**Files:**
- Create: `app/src/main/java/dev/davidv/translator/library/LibraryRepository.kt`
- Create: `app/src/main/java/dev/davidv/translator/library/ImportResult.kt`
- Modify: `app/src/main/java/dev/davidv/translator/TranslatorApplication.kt` (`lateinit var library: LibraryRepository`, mevcut servis başlatma akışında oluşturulur; başlatmada `cleanupOrphans()` uygulama kapsamında çağrılır)
- Test: `app/src/test/java/dev/davidv/translator/library/LibraryRepositoryTest.kt` (Robolectric, sahte `PdfOpener`)
- Test: `app/src/androidTest/java/dev/davidv/translator/library/LibraryImportInstrumentedTest.kt` (gerçek opener)

**Interfaces:**
- Consumes: Task 3 DAO'ları, Task 4 `PdfOpener`/`PdfDocumentHandle`.
- Produces:
  - `sealed interface ImportResult { data class Imported(val bookId: String) ; data class AlreadyInLibrary(val bookId: String) ; data object NotPdf ; data object PasswordProtected ; data object Unreadable ; data object InsufficientStorage ; data class Failed(val cause: Throwable) }` (hepsi `: ImportResult`)
  - `class LibraryRepository(private val booksDir: File, private val db: OkumaHaneDatabase, private val opener: PdfOpener, private val clock: () -> Long = System::currentTimeMillis, private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO)`
  - `suspend fun import(openStream: () -> InputStream, displayName: String?, sizeHintBytes: Long?, fallbackTitle: String): ImportResult`
  - `suspend fun importUri(context: Context, uri: Uri, fallbackTitle: String): ImportResult` (DISPLAY_NAME ve SIZE'ı `OpenableColumns` ile okur, `import`'a devreder)
  - `fun observeBooks(): Flow<List<BookWithPosition>>`
  - `suspend fun book(id: String): BookEntity?`
  - `fun bookFile(book: BookEntity): File`, `fun coverFile(book: BookEntity): File?`
  - `suspend fun open(bookId: String): PdfOpenResult` (dosya yoksa `Unreadable`)
  - `suspend fun markOpened(bookId: String)`
  - `suspend fun savePosition(bookId: String, pageIndex: Int, pageOffsetFraction: Float)` (mevcut `segmentId`'yi korur)
  - `suspend fun position(bookId: String): ReadingPositionEntity?`
  - `fun observeBookmarks(bookId: String): Flow<List<BookmarkEntity>>`, `suspend fun toggleBookmark(bookId: String, pageIndex: Int): Boolean` (sonuç: eklendi mi)
  - `suspend fun delete(bookId: String)`
  - `suspend fun cleanupOrphans()`

Akış (`import`): `sizeHintBytes != null` ve `booksDir.usableSpace < sizeHintBytes + 50 MB` → `InsufficientStorage`. Akış `booksDir/tmp_<uuid>.pdf`'e kopyalanırken SHA-256 hesaplanır (`DigestInputStream`); ilk 1024 baytta `%PDF-` yoksa `NotPdf`; kopya sırasında `IOException` ve yer kalmadı (`ENOSPC` mesajı veya `usableSpace` 0) → `InsufficientStorage`. Aynı sha varsa geçici dosya silinir → `AlreadyInLibrary`. `opener.open` → `PasswordProtected`/`Unreadable`/`Empty`(→`Unreadable`) durumlarında geçici dosya silinir. Kapak: sayfa 0, 300 px genişlik, `<id>_cover.png` (kapak hatası içe aktarmayı düşürmez; `coverFileName = null`). Geçici dosya `<id>.pdf` olarak yeniden adlandırılır, sonra kayıt eklenir; ekleme başarısızsa dosyalar silinir. Başlık: `displayName` sonundaki `.pdf` (büyük/küçük harf duyarsız) atılır; boşsa `fallbackTitle`. Her hata yolunda ve iptalde (`CancellationException`) `finally` geçici dosyayı siler. `delete`: önce kayıt (cascade), sonra PDF ve kapak dosyaları. `cleanupOrphans`: `tmp_*` dosyaları ve kaydı olmayan `*.pdf`/`*_cover.png` dosyalarını siler.

- [ ] **Step 1: Failing tests** `LibraryRepositoryTest` (sahte opener `Opened` döndürür, sahte handle 1 sayfa ve sabit 300×424 bitmap):
  - `importCopiesFileAndInsertsBook` — kayıt var, `bookFile` içeriği girdiyle aynı bayt, `pageCount` sahte handle'dan, başlık `"Kitap Adı"` (`"Kitap Adı.PDF"`'ten).
  - `sameContentDifferentNameIsAlreadyInLibrary` — ikinci import `AlreadyInLibrary(firstId)`, `booksDir` içinde tek `.pdf`.
  - `nonPdfRejectedAndTempRemoved` — `"hello"` → `NotPdf`, `booksDir` boş.
  - `passwordProtectedLeavesNoTrace` / `unreadableLeavesNoTrace` — opener sonucu döner, kayıt yok, dizin boş.
  - `insufficientStorageWhenHintExceedsSpace` — `sizeHintBytes = Long.MAX_VALUE / 2` → `InsufficientStorage`.
  - `cancelledImportLeavesNoTrace` — akış 1 MB sonra askıya alınır, iş iptal edilir → dizin boş, kayıt yok.
  - `blankDisplayNameUsesFallbackTitle` — `displayName = null` → `fallbackTitle`.
  - `deleteRemovesRowAndFiles` — kayıt, PDF, kapak yok.
  - `cleanupOrphansRemovesTempAndUnreferencedFiles` — `tmp_x.pdf`, `ghost.pdf` silinir; kayıtlı kitabın dosyaları kalır.
  - `savePositionPreservesSegmentId` — DAO'ya `segmentId = "p0:s1"` yazılmışken `savePosition` sonrası değer korunur.
  - `toggleBookmarkAddsThenRemoves` — `true`, sonra `false`; liste boş.
  - `openMissingFileIsUnreadable` — kitap dosyası silinmiş → `Unreadable`.
- [ ] **Step 2: Failing test** `LibraryImportInstrumentedTest`:
  - `imports300PagePdfWithinBudget` — `TestPdfs.uniform(300)` → `Imported`, süre ≤ 10 000 ms (emülatörde bilgi amaçlı loglanır; sınır aşılırsa test başarısız), kapak dosyası var.
  - `realEncryptedPdfRejected` — `encrypted.pdf` → `PasswordProtected`.
- [ ] **Step 3: Run** — beklenen derleme hatası.
- [ ] **Step 4:** `ImportResult.kt`, `LibraryRepository.kt`, uygulama bağlantısı.
- [ ] **Step 5: Run** — beklenen tüm testler PASS.
- [ ] **Step 6: Commit** `feat(library): import, dedupe, delete and orphan cleanup for PDF books`

### Task 6: Okuyucu geometrisi ve bellek bütçesi (saf Kotlin)

**Files:**
- Create: `app/src/main/java/dev/davidv/translator/library/reader/ReaderGeometry.kt`
- Create: `app/src/main/java/dev/davidv/translator/library/reader/PageBitmapCache.kt`
- Test: `app/src/test/java/dev/davidv/translator/library/reader/ReaderGeometryTest.kt`
- Test: `app/src/test/java/dev/davidv/translator/library/reader/PageBitmapCacheTest.kt` (Robolectric)

**Interfaces:**
- Consumes: `PdfPageSize`, `PageRegion` (Task 4).
- Produces:
  - `data class PdfRect(val left: Float, val top: Float, val right: Float, val bottom: Float)` — PDF noktası, sol üst köken.
  - `const val MIN_ZOOM = 1f`, `const val MAX_ZOOM = 3f`, `const val PAGE_GAP_DP = 8`
  - `fun clampZoom(z: Float): Float`
  - `fun pageHeightPx(size: PdfPageSize, pageWidthPx: Float): Float`
  - `fun pdfRectToPagePx(rect: PdfRect, size: PdfPageSize, pageWidthPx: Float): androidx.compose.ui.geometry.Rect` — overlay kutusu sayfa yerel pikselleri.
  - `fun visibleRegion(pageTopPx: Float, pageHeightPx: Float, pageWidthPx: Float, viewportWidthPx: Float, viewportHeightPx: Float, horizontalScrollPx: Float): PageRegion?` — sayfa ekranda hiç görünmüyorsa `null`; aksi halde görünen kısmın sayfa kesirleri.
  - `fun pageOffsetFraction(firstVisibleItemScrollOffsetPx: Int, pageHeightPx: Float): Float` (0..1'e sıkıştırılmış) ve tersi `fun scrollOffsetFor(fraction: Float, pageHeightPx: Float): Int`
  - `fun zoomAnchoredScroll(oldZoom: Float, newZoom: Float, focusX: Float, focusY: Float, scrollX: Float, scrollY: Float): Pair<Float, Float>` — odak noktası ekranda sabit kalacak yeni kaydırma: `new = (old + focus) * newZoom / oldZoom - focus`.
  - `fun pageCacheBudgetBytes(memoryClassMb: Int): Int` = `memoryClassMb × 1 MiB / 6`, `16 MiB..64 MiB` aralığına sıkıştırılmış.
  - `class PageBitmapCache(maxBytes: Int) { fun get(key: PageBitmapKey): Bitmap?; fun put(key: PageBitmapKey, bitmap: Bitmap); fun clear() }`, `data class PageBitmapKey(val pageIndex: Int, val widthPx: Int)`; boyut = `bitmap.allocationByteCount`; çıkarılan bitmap geri dönüştürülmez (Compose hâlâ çiziyor olabilir).

- [ ] **Step 1: Failing tests** `ReaderGeometryTest`:
  - `clampZoomBounds` — `0.5→1`, `2→2`, `5→3`.
  - `pdfRectMapsWithUniformScale` — A4, genişlik 1190 px, rect `(59.5, 84.2, 297.5, 168.4)` → `(119, 168.4, 595, 336.8)` (±0.5).
  - `visibleRegionPartiallyVisible` — sayfa top −500, yükseklik 2000, genişlik 3000, viewport 1000×800, yatay kaydırma 1000 → `(1/3, 0.25, 2/3, 0.65)`.
  - `visibleRegionNullWhenOffscreen` — top 900, viewport yüksekliği 800 → `null`.
  - `offsetFractionRoundTrip` — 0.37 → px → 0.37 (±0.005); negatif ve aşan değerler sıkıştırılır.
  - `zoomAnchorKeepsFocusFixed` — eski 1×, yeni 2×, odak (500, 400), kaydırma (0, 1000) → `(500, 2400)`.
  - `cacheBudgetBounds` — 64 → 16 MiB (alt sınır), 256 → 44 739 242 bayt (256 MiB / 6), 1024 → 64 MiB (üst sınır).
- [ ] **Step 2: Failing tests** `PageBitmapCacheTest`: `evictsLeastRecentlyUsedOverBudget` (3 × 4 MB bitmap, bütçe 10 MB → ilk eklenen düşer), `getRefreshesRecency`.
- [ ] **Step 3: Run** — derleme hatası.
- [ ] **Step 4:** Uygula.
- [ ] **Step 5: Run** — PASS.
- [ ] **Step 6: Commit** `feat(reader): page geometry, zoom anchoring and bitmap cache budget`

### Task 7: ReaderViewModel

**Files:**
- Create: `app/src/main/java/dev/davidv/translator/library/reader/ReaderViewModel.kt`
- Create: `app/src/main/java/dev/davidv/translator/library/reader/ReaderPreferences.kt`
- Test: `app/src/test/java/dev/davidv/translator/library/reader/ReaderViewModelTest.kt` (Robolectric + `StandardTestDispatcher`, gerçek in-memory DB, sahte opener)

**Interfaces:**
- Consumes: `LibraryRepository` (Task 5), `PdfDocumentHandle` (Task 4).
- Produces:
  - `sealed interface ReaderUiState { data object Loading; data class Ready(val bookId: String, val title: String, val pageSizes: List<PdfPageSize>, val initialPageIndex: Int, val initialOffsetFraction: Float, val bookmarks: Set<Int>, val nightMode: Boolean); data class Error(val reason: ReaderError) }`; `enum class ReaderError { FileMissingOrUnreadable, PasswordProtected }`
  - `class ReaderViewModel(bookId: String, repository: LibraryRepository, preferences: ReaderPreferences, savedStateHandle: SavedStateHandle) : ViewModel`
  - `val state: StateFlow<ReaderUiState>`
  - `val currentPage: StateFlow<Int>` — okuyucu konumunun tek kaynağı; ileride seslendirme bu akışı okuyup `requestPage` ile sürer.
  - `val pageRequests: Flow<Int>` — kaydırma isteği olayları (sayfaya git, yer imi, ileride TTS).
  - `val document: PdfDocumentHandle?` (Ready durumunda dolu)
  - `fun onVisiblePositionChanged(pageIndex: Int, offsetFraction: Float)` — `currentPage` günceller; 500 ms debounce ile `savePosition`.
  - `fun flushPosition()` — bekleyen konumu hemen yazar (ON_STOP).
  - `fun requestPage(pageIndex: Int)` — `0..pageCount-1`'e sıkıştırır, `pageRequests`'e yayar.
  - `fun toggleBookmark(pageIndex: Int)`, `fun toggleNightMode()`
  - `onCleared()` — `flushPosition` (NonCancellable, uygulama kapsamı) ve `document.close()`.
  - `class ReaderPreferences(context: Context)` — `SharedPreferences("okumahane_reader")`, `var nightMode: Boolean`.
  - Fabrika: `ReaderViewModel.factory(bookId: String): ViewModelProvider.Factory` (`TranslatorApplication.library` kullanır).

`SavedStateHandle` anahtarları `"page"`, `"offset"`: süreç yeniden yaratılırsa DB'den daha yeni olan bunlardır ve öncelik alır. Açılışta `markOpened`.

- [ ] **Step 1: Failing tests**:
  - `restoresSavedPositionOnOpen` — DB konumu (7, 0.4) → `Ready.initialPageIndex == 7`, `initialOffsetFraction == 0.4f`.
  - `newBookStartsAtFirstPage` — konum yok → (0, 0f).
  - `positionSavedAfterDebounce` — `onVisiblePositionChanged(3, 0.2)`; 400 ms ilerlet → DB'de yok; 600 ms → (3, 0.2).
  - `rapidChangesWriteOnlyLast` — 10 değişiklik 100 ms arayla → tek yazım, son değer.
  - `flushWritesImmediately`.
  - `savedStateWinsOverDatabase` — handle (5, 0.1), DB (2, 0) → başlangıç 5.
  - `missingFileGivesError` — dosya yok → `Error(FileMissingOrUnreadable)`.
  - `requestPageClampsAndEmits` — `requestPage(999)` 10 sayfalık belgede `9` yayar.
  - `bookmarkToggleReflectedInState`.
  - `nightModePersistsAcrossInstances`.
  - `openingMarksBookOpened` — `lastOpenedAt` saat değeriyle güncellenir.
- [ ] **Step 2: Run** — derleme hatası.
- [ ] **Step 3:** Uygula.
- [ ] **Step 4: Run** — 11/11 PASS.
- [ ] **Step 5: Commit** `feat(reader): reader view model with debounced position persistence and page flow`

### Task 8: Okuyucu ekranı

**Files:**
- Create: `app/src/main/java/dev/davidv/translator/library/reader/ReaderScreen.kt` (Scaffold, üst çubuk, sayfa göstergesi, sayfaya git penceresi, yer imleri sayfası, hata görünümü)
- Create: `app/src/main/java/dev/davidv/translator/library/reader/ZoomableDocument.kt` (LazyColumn + zoom + yatay kaydırma)
- Create: `app/src/main/java/dev/davidv/translator/library/reader/PdfPageView.kt` (sayfa bitmap'i, bölge bitmap'i, overlay)
- Modify: `app/src/main/res/values/strings.xml`, `app/src/main/res/values-tr/strings.xml`
- Test: `app/src/androidTest/java/dev/davidv/translator/library/reader/ReaderScreenTest.kt`

**Interfaces:**
- Consumes: Task 6 geometri ve önbellek, Task 7 `ReaderViewModel`.
- Produces:
  - `@Composable fun ReaderScreen(viewModel: ReaderViewModel, onBack: () -> Unit, onRemoveFromLibrary: () -> Unit)`
  - `@Composable fun PdfPageView(document: PdfDocumentHandle, pageIndex: Int, size: PdfPageSize, pageWidthPx: Int, cache: PageBitmapCache, highRes: PageRegion?, highResSizePx: IntSize?, highlights: List<PdfRect>, nightMode: Boolean, modifier: Modifier)` — `highlights` M1'de her zaman boş liste; çizimi sayfa yerel koordinatta `pdfRectToPagePx` ile yapılır (mavi `0xFF1E88E5` 2 dp kenarlı, %15 dolgulu kutu). Test etiketleri: `"page-$pageIndex"`, `"highlight-$pageIndex-$i"`.
  - Test etiketleri: `"reader-page-indicator"`, `"reader-goto"`, `"reader-bookmark"`, `"reader-night"`, `"reader-bookmarks-list"`, `"reader-error"`.

Zoom algoritması: hareket sırasında tüm belgeye `graphicsLayer` ölçeği (geçici, yeniden düzen yok); hareket bitince ölçek düzen zoom'una işlenir — sayfa genişliği `viewportWidth × zoom`, `Modifier.horizontalScroll` ile yatay kaydırma, dikey ve yatay kaydırma `zoomAnchoredScroll` ile odak sabit tutularak ayarlanır. Çift dokunma 1× ↔ 2× (dokunulan nokta odak). Taban bitmap genişliği `viewportWidth` (1× çözünürlük; zoom > 1'de ölçeklenerek çizilir); zoom > 1 iken her görünür sayfa için `visibleRegion` sonucunun ekran çözünürlüğünde `renderRegion` çizimi taban bitmap'in üstüne konur, kaydırma durduktan 150 ms sonra yenilenir. Çizimler `LaunchedEffect` içinde, görünmeyen sayfanın işi iptal edilir; önceki/sonraki sayfa önceden çizilir. Gece modu: `ColorFilter.colorMatrix` ile ters çevirme (sayfa ve bölge bitmap'ine; overlay'e değil). Konum: `snapshotFlow { firstVisibleItemIndex to firstVisibleItemScrollOffset }` → `onVisiblePositionChanged`; `pageRequests` → `scrollToItem`. `LifecycleEventEffect(ON_STOP)` → `flushPosition`. Sayfa göstergesi `"%1$d / %2$d"` biçimli, 1 tabanlı; göstergeye dokunmak sayfaya git penceresini açar (sayı klavyesi, geçersiz girişte düğme pasif).

Metinler (`values` / `values-tr`):

| key | en | tr |
|---|---|---|
| `reader_page_indicator` | `%1$d / %2$d` | `%1$d / %2$d` |
| `reader_go_to_page` | Go to page | Sayfaya git |
| `reader_go_to_page_hint` | Page (1–%1$d) | Sayfa (1–%1$d) |
| `reader_go` | Go | Git |
| `reader_add_bookmark` | Add bookmark | Yer imi ekle |
| `reader_remove_bookmark` | Remove bookmark | Yer imini kaldır |
| `reader_bookmarks` | Bookmarks | Yer imleri |
| `reader_no_bookmarks` | No bookmarks yet | Henüz yer imi yok |
| `reader_bookmark_page` | Page %1$d | Sayfa %1$d |
| `reader_night_mode` | Night mode | Gece modu |
| `reader_error_unreadable` | This book file is missing or can't be read. | Bu kitabın dosyası bulunamadı ya da okunamıyor. |
| `reader_error_password` | This PDF is password-protected. | Bu PDF parola korumalı. |
| `reader_remove_from_library` | Remove from library | Kitaplıktan kaldır |
| `common_back` (yoksa) | Back | Geri |

- [ ] **Step 1: Failing tests** `ReaderScreenTest` (gerçek repository, in-memory DB, `TestPdfs`):
  - `opensAtSavedPage` — 50 sayfa, konum 20 → `"page-20"` görünür, gösterge `"21 / 50"`.
  - `firstPageVisibleWithinOneSecond` — açılıştan `"page-0"` bitmap'i çizilene kadar ≤ 1000 ms (emülatörde loglanır ve sınır uygulanır).
  - `goToPageScrollsAndUpdatesIndicator` — pencereye `"35"` → gösterge `"35 / 50"`; `"0"` ve `"51"` için Git düğmesi pasif.
  - `bookmarkToggleAndJump` — sayfa 10'da yer imi, sayfa 0'a git, listeden "Sayfa 11" → gösterge `"11 / 50"`.
  - `mixedSizeDocumentScrollsToLastPage` — `[A4, 842×595, A4] × 10` → son sayfaya git, `"page-29"` görünür, yatay sayfanın düğüm yüksekliği genişliğin 595/842'si (±2 px).
  - `rotationKeepsPage` — sayfa 30, `ActivityScenario.recreate()` → gösterge `"31 / 50"`.
  - `pinchZoomClampedAtThree` — `performTouchInput { pinch(...) }` büyük ölçek → sayfa düğümü genişliği ≤ viewport × 3 (+2 px).
  - `doubleTapTogglesZoom` — çift dokunma sonrası sayfa genişliği ≈ 2× viewport, tekrarında ≈ 1×.
  - `highlightOverlayDrawnInPageCoordinates` — test için `highlights = [PdfRect(59.5f, 84.2f, 297.5f, 168.4f)]` verilen `PdfPageView` 1190 px genişlikte → `"highlight-0-0"` sınırları `(119, 168, 595, 337)` (±2 px); 2× zoomda sınırlar 2 katı.
  - `nightModeToggles` — düğme durumu ve tercih kalıcı.
  - `missingFileShowsError` — dosya silinmiş kitap → `"reader-error"` ve "Kitaplıktan kaldır" düğmesi görünür, çökme yok.
  - `scrolling300PagesNoBlankBeyondBudget` — 300 sayfalık belgede 30 hızlı `swipeUp`; her durmadan sonra görünür sayfaların bitmap'i ≤ 300 ms içinde çizilir; `Runtime.totalMemory()-freeMemory() ≤ 256 MB`.
- [ ] **Step 2: Run** — derleme hatası.
- [ ] **Step 3:** `PdfPageView`, `ZoomableDocument`, `ReaderScreen`, metinler.
- [ ] **Step 4: Run** — 12/12 PASS; `detektHardcodedStrings` geçer.
- [ ] **Step 5: Commit** `feat(reader): continuous zoomable PDF reader with bookmarks, night mode and highlight overlay`

### Task 9: Kitaplık ekranı

**Files:**
- Create: `app/src/main/java/dev/davidv/translator/library/ui/LibraryViewModel.kt`
- Create: `app/src/main/java/dev/davidv/translator/library/ui/LibraryScreen.kt`
- Create: `app/src/main/java/dev/davidv/translator/library/ui/ImportResultMessages.kt` (`@StringRes fun messageFor(result: ImportResult): Int?`)
- Modify: `strings.xml` (en/tr)
- Test: `app/src/test/java/dev/davidv/translator/library/ui/LibraryViewModelTest.kt`
- Test: `app/src/androidTest/java/dev/davidv/translator/library/ui/LibraryScreenTest.kt`

**Interfaces:**
- Consumes: `LibraryRepository`.
- Produces:
  - `data class LibraryItem(val id: String, val title: String, val pageCount: Int, val currentPage: Int, val progressPercent: Int, val coverFile: File?)` — `progressPercent = round((currentPage + 1) × 100 / pageCount)`, konum yoksa 0.
  - `data class LibraryUiState(val items: List<LibraryItem>, val query: String, val importing: Boolean, val isEmpty: Boolean)`
  - `class LibraryViewModel(repository: LibraryRepository, fallbackTitle: String) : ViewModel` — `state: StateFlow<LibraryUiState>`, `events: Flow<LibraryEvent>`, `fun setQuery(q: String)`, `fun import(context: Context, uri: Uri)`, `fun delete(id: String)`.
  - `sealed interface LibraryEvent { data class OpenBook(val bookId: String); data class ShowMessage(@StringRes val messageRes: Int) }` — `Imported` ve `AlreadyInLibrary` → `OpenBook`; `AlreadyInLibrary` ayrıca `library_already_added` mesajı.
  - `@Composable fun LibraryScreen(viewModel: LibraryViewModel, onOpenBook: (String) -> Unit, onBack: () -> Unit)`
  - Test etiketleri: `"library-import"`, `"library-search"`, `"library-item-$id"`, `"library-delete-$id"`, `"library-empty"`, `"library-importing"`.

Arama: `title` içinde Türkçe yerel ayarla büyük/küçük harf duyarsız (`lowercase(Locale("tr"))`) alt dize; böylece "ışık" ↔ "IŞIK" ve "istanbul" ↔ "İSTANBUL" eşleşir. Düzen: genişlik ≥ 600 dp → `LazyVerticalGrid(GridCells.Adaptive(160.dp))`; aksi halde liste. Kapak `BitmapFactory` ile IO'da çözülür; yoksa yer tutucu ikon. Silme: onay penceresi, kitap adı metinde. Dosya seçici: `ActivityResultContracts.OpenDocument()` `arrayOf("application/pdf")`. İçe aktarma sürerken `"library-importing"` göstergesi ve içe aktarma düğmesi pasif.

Metinler:

| key | en | tr |
|---|---|---|
| `library_title` | Library | Kitaplık |
| `library_add_book` | Add PDF | PDF ekle |
| `library_search_hint` | Search books | Kitaplarda ara |
| `library_empty` | No books yet. Tap "Add PDF" to add one. | Henüz kitap yok. Eklemek için "PDF ekle"ye dokunun. |
| `library_importing` | Adding book… | Kitap ekleniyor… |
| `library_pages_progress` | Page %1$d of %2$d · %3$d%% | Sayfa %1$d / %2$d · %%%3$d |
| `library_delete` | Delete | Sil |
| `library_delete_title` | Delete book? | Kitap silinsin mi? |
| `library_delete_message` | "%1$s" and its reading position and bookmarks will be deleted from this device. | "%1$s" ve okuma konumu ile yer imleri bu cihazdan silinecek. |
| `library_cancel` | Cancel | Vazgeç |
| `library_untitled` | Untitled book | Adsız kitap |
| `library_already_added` | This book is already in your library. | Bu kitap zaten kitaplığınızda. |
| `library_error_not_pdf` | This file is not a PDF. | Bu dosya PDF değil. |
| `library_error_password` | Password-protected PDFs can't be added yet. | Parola korumalı PDF'ler henüz eklenemiyor. |
| `library_error_unreadable` | This PDF is damaged or can't be read. | Bu PDF bozuk ya da okunamıyor. |
| `library_error_storage` | Not enough storage space to add this book. | Bu kitabı eklemek için yeterli depolama alanı yok. |
| `library_error_failed` | The book couldn't be added. | Kitap eklenemedi. |

- [ ] **Step 1: Failing tests** `LibraryViewModelTest`: `progressPercentComputed` (sayfa 49/100 → 50), `turkishCaseInsensitiveSearch` (`"ışık"` sorgusu `"IŞIK ÇAĞI"` bulur; `"istanbul"` `"İSTANBUL"` bulur), `importingFlagWhileRunning`, `alreadyInLibraryOpensAndMessages`, `errorResultsMapToMessages` (her `ImportResult` hata türü doğru string kaynağına), `deleteRemovesItem`.
- [ ] **Step 2: Failing tests** `LibraryScreenTest`: `emptyStateShown`, `itemsShowTitleAndProgress`, `searchFilters`, `deleteRequiresConfirmation` (Vazgeç → kalır; Sil → gider), `tabletWidthUsesGrid` (`DeviceConfigurationOverride.ForcedSize(DpSize(1005.dp, 600.dp))` altında en az 2 öğe aynı satırda), `largeFontScaleKeepsActionsReachable` (`fontScale = 2f` → içe aktarma ve sil düğmeleri görüntülenir ve tıklanabilir).
- [ ] **Step 3: Run** — derleme hatası.
- [ ] **Step 4:** Uygula.
- [ ] **Step 5: Run** — PASS.
- [ ] **Step 6: Commit** `feat(library): library screen with search, progress, import and delete`

### Task 10: Gezinme ve dış PDF akışları

**Files:**
- Modify: `app/src/main/java/dev/davidv/translator/ui/screens/TranslatorApp.kt` (NavHost'a `"library"` ve `"reader/{bookId}"`; `libraryOpenRequests` toplayıcısı; Paylaş seçim penceresi)
- Modify: `app/src/main/java/dev/davidv/translator/ui/screens/MainScreen.kt` (ayarlar düğmesinin yanında `onLibrary` ikon düğmesi, `contentDescription = library_title`)
- Modify: `app/src/main/java/dev/davidv/translator/ui/screens/NoLanguagesScreen.kt` (aynı `onLibrary` girişi; dil paketi olmadan da okunabilir)
- Modify: `app/src/main/java/dev/davidv/translator/ui/TranslatorViewModel.kt` (`openBookRequests: Flow<String>`, `pendingSharedPdf: StateFlow<Uri?>`, `fun importAndOpen(uri: Uri)`, `fun chooseSharedPdfAction(addToLibrary: Boolean)`)
- Modify: `app/src/main/java/dev/davidv/translator/MainActivity.kt` (`ACTION_VIEW` + `application/pdf` → `importAndOpen`; `ACTION_SEND` PDF → `pendingSharedPdf`; diğer belge türleri mevcut akışta)
- Modify: `app/src/main/AndroidManifest.xml` (MainActivity'ye `VIEW` filtresi: `DEFAULT`, `scheme="content"`, `mimeType="application/pdf"`)
- Modify: `strings.xml` (en/tr)
- Test: `app/src/androidTest/java/dev/davidv/translator/library/LibraryIntentInstrumentedTest.kt`

**Interfaces:**
- Consumes: Task 5 `importUri`, Task 8 `ReaderScreen`, Task 9 `LibraryScreen`.
- Produces: rotalar `"library"`, `"reader/{bookId}"`; `TranslatorViewModel.openBookRequests`.

`importAndOpen` içe aktarma hatasında `Toast` ile Task 9 mesajını gösterir. `openBookRequests` toplayıcısı mevcut `languageManagerRequests` deseniyle (`currentBackStackEntryFlow.first()` sonrası) `"reader/$id"`'ye gider; okuyucudan geri tuşu kitaplığa döner (`navigate("library")` + `navigate("reader/$id")`). Paylaş penceresi: "Kitaplığa ekle ve oku" → `importAndOpen`; "Belgeyi çevir" → mevcut `viewModel.documents.importShared(uri)`; pencere kapatılırsa hiçbir şey yapılmaz. Okuyucudaki "Kitaplıktan kaldır" → `delete` + `popBackStack`.

Metinler: `share_pdf_title` (What do you want to do with this PDF? / Bu PDF ile ne yapmak istersiniz?), `share_pdf_read` (Add to library and read / Kitaplığa ekle ve oku), `share_pdf_translate` (Translate document / Belgeyi çevir).

- [ ] **Step 1: Failing tests** `LibraryIntentInstrumentedTest` (`ActivityScenario` + `FileProvider` URI'si, `FLAG_GRANT_READ_URI_PERMISSION`):
  - `viewIntentImportsAndOpensReader` — reader göstergesi `"1 / 5"` görünür; kitaplıkta 1 kitap.
  - `viewIntentSamePdfTwiceOpensExistingAtSavedPage` — konum 3 kaydedilir, aynı PDF tekrar → `"4 / 5"`, kitaplıkta hâlâ 1 kitap.
  - `viewIntentOpensReaderWithoutLanguages` — dil paketi yokken (`no_languages` başlangıcı) aynı sonuç.
  - `sendPdfShowsChoiceAndReadPathOpensReader`.
  - `sendPdfTranslatePathUsesExistingDocumentFlow` — "Belgeyi çevir" sonrası kitaplıkta kitap yok, belge çekmecesi durumu `importShared` ile dolar.
  - `viewIntentNonPdfIgnoredByLibrary` — `text/plain` VIEW mevcut davranışı değiştirmez.
  - `backFromReaderReturnsToLibrary`.
  - `manifestDeclaresPdfViewFilter` — `packageManager.queryIntentActivities(Intent(ACTION_VIEW).setDataAndType(contentUri, "application/pdf"), 0)` uygulamamızı içerir.
- [ ] **Step 2: Run** — FAIL.
- [ ] **Step 3:** Uygula.
- [ ] **Step 4: Run** — PASS; upstream cihaz testleri tabanı (Task 2 Step 6) önceki sonuca göre yeni başarısızlık içermez.
- [ ] **Step 5: Commit** `feat(library): library and reader routes, open-with PDF and share choice`

### Task 11: Kabul kaydı ve cihaz kontrol listesi

**Files:**
- Modify: `docs/PROGRESS.md`, `docs/ROADMAP.md` (M1 kutusu yalnız tüm CI kanıtı varsa ve cihaz maddeleri "bekliyor" olarak işaretlenerek), `docs/TEST_PLAN.md` (M1 cihaz kontrol listesi)

- [ ] **Step 1:** Son CI çalışmasının bağlantısı, her işin sonucu, test sayıları (JVM ve emülatör), release APK sertifika SHA-256'sı, upstream cihaz testi tabanı `PROGRESS.md`'ye yazılır.
- [ ] **Step 2:** `TEST_PLAN.md`'ye Galaxy Tab A9 kontrol listesi: APK kurulumu (`adb install` veya dosyadan), uçak modunda PDF ekle/aç, 300+ sayfa kaydırma akıcılığı, 3× zoom ve yatay kaydırma, döndürme, uygulamayı kapat/aç ve son sayfa, "Birlikte aç" (Dosyalarım ve WPS'ten), Paylaş penceresi, gece modu, yer imi, silme onayı, mevcut metin/kamera/belge çevirisi regresyonu, bir sonraki CI sürümünün veri silmeden güncelleme olarak kurulması. Her madde "bekliyor".
- [ ] **Step 3: Commit** `docs: M1 evidence, upstream device-test baseline and tablet acceptance checklist`

### Task 12: Toplu gönderim ve CI doğrulaması

- [ ] **Step 1:** Yerel commit'ler gözden geçirilir (`git log origin/develop..develop`, `git diff --stat origin/develop`); sır, anahtar veya kişisel dosya yok (`git diff origin/develop | grep -iE 'password|BEGIN .*KEY'` boş).
- [ ] **Step 2:** Tek `git push origin develop`; `gh run watch <id> --exit-status`.
- [ ] **Step 3:** Başarısız iş varsa nedeni systematic-debugging ile bulunur, düzeltme commit'lenir ve yeniden gönderilir; tüm işler yeşil olana kadar. Hiçbir test silinmez veya atlanmaz.
- [ ] **Step 4:** Task 11 kanıtları son başarılı çalışmaya göre güncellenir ve gönderilir.
