# M3 + M4 — Türkçe seslendirme, ses-vurgu senkronu ve arka plan okuma: uygulama planı

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Okur kitabı (Türkçe, yabancı, taranmış, RTL) dinlerken okunan cümle iki panelde de sesle aynı anda vurgulanır; Türkçe ses sayıları, tarihleri ve kısaltmaları doğru okur; ekran kapalıyken, kilit ekranından, Bluetooth ve kablolu kulaklıktan kontrol edilir; süreç ölse bile aynı cümleden devam eder.

**Architecture:** M3 metni ve sesi hazırlar: saf Kotlin `TurkishSpeechNormalizer` (+ `TurkishNumberSpeller`), M2 `BookTextServices.pageSegments`/`translatedPageSegments` üzerinden `NarrationScript`, `catalog.synthesizeSpeechPcm`'i açık ses/hızla çağıran `CatalogNarrationSynth`. M4 tek `AudioTrack` akışına PCM yazan `NarrationEngine`'dir: her cümlenin ilk karesi yazılırken `FrameTimeline`'a kaydedilir, vurgu yalnız oynatma başı (`AudioSink.headFrames()`) yoklanarak bulunur. `NarrationSession` (uygulama tekili, durum merkezi) motoru kitap ayarlarıyla kurar; Media3 `MediaSessionService` + özel `SimpleBasePlayer` bildirim, kilit ekranı, kulaklık ve süreç sonrası sürdürmeyi verir; okuyucu `MediaController` ile komut gönderir ve durumu `NarrationSession.state`'ten okur.

**Tech Stack:** Kotlin 2.2.21, coroutines 1.7.3, Compose BOM 2024.12.01, Room 2.7.2 (şema değişmez), AndroidX Media3 (`media3-session`, `media3-common`; en son kararlı, `compileSdk 36`/`minSdk 23` uyumlu), Rust 1.88 + UniFFI 0.31 + mupdf-rs 6f695fa (yalnız `book_outline`), JUnit4 + Robolectric 4.16.1 + kotlinx-coroutines-test, AndroidX Test + Compose UI test + UiAutomator, GitHub Actions (Docker derleme + KVM emülatör, `-no-audio`).

**Spec:** `docs/superpowers/specs/2026-12-23-m3-m4-narration-design.md` (sondaki "Builder-check kararları" bağlayıcıdır). M2 değişiklik notları: `.superpowers/sdd/2026-12-23-m2-text-translation-dual-pane/amendments.md` (R5–R8).

## Global Constraints
- Klavye: uygulama klavye düzenini veya klavye uygulamasını değiştirmez; metin alanları yalnız `KeyboardType` belirtir.
- Offline: TTS, çeviri, OCR cihazda. Tek ağ kullanımı kullanıcının dokunduğu indirme düğmeleridir (mevcut `DownloadManager`). Kitap metni ve sentezlenen ses hiçbir ağa ve diske gitmez (PCM yalnız bellekte).
- `minSdk = 23`; API 24+ Java çağrıları yasak (`Atomic*.getAndUpdate/updateAndGet/accumulateAndGet`, `java.util.function`, `Map.computeIfAbsent/getOrDefault/merge` (java.util.Map), Stream API, `java.time`). API 26+ Android çağrıları (`AudioFocusRequest`) `Build.VERSION.SDK_INT` koşuluyla. Commit öncesi değişen dosyalarda: `grep -nE 'getAndUpdate|updateAndGet|accumulateAndGet|computeIfAbsent|\.stream\(|java\.time|java\.util\.function'` boş.
- Tüm UI metinleri `res/values/strings.xml` (en) + `res/values-tr/strings.xml` (tr); kodda sabit UI metni yok; `detektHardcodedStrings` geçer.
- Çeviri hedefi `TARGET_LANGUAGE_CODE = "tr"`; Türkçe kitapta çeviri çağrısı hiç yapılmaz, kaynak metin okunur.
- Korunan sözleşmeler: `segmentId` biçimi `p{sayfa}:s{sıra}` (cümlenin başladığı sayfa); `PdfPageView(highlights)`/`ZoomableDocument(highlights: Map<Int, List<PdfRect>>)`; `ReaderViewModel.currentPage` tek kaynak, sayfa değişimi yalnız `requestPage`; `HeavyWorkQueue` uygulamada tek (`BookTextServices.heavyWork`), öncelikler `PRIORITY_NARRATION = 0`, `PRIORITY_NARRATED_PAGE = 1`, `PRIORITY_VISIBLE_PAGE = 2`, `PRIORITY_PREFETCH = 3`; anlatım cümleleri yalnız `BookTextServices.pageSegments`/`translatedPageSegments`'ten gelir; UI durumu ve önbellekler `Segment.paragraphIndex`'e bağlanmaz.
- Mevcut `SpeechService.synthesizeSpeech`, `PcmAudioPlayer`, `TranslatorTtsService` davranışı değişmez. Yeni kod `app/src/main/java/dev/davidv/translator/library/narration/` altındadır (paket `dev.davidv.translator.library.narration`, CI emülatör kapısı `-e package dev.davidv.translator.library` bunu kapsar).
- Room: veritabanı **v2 kalır**, göç yok. Kitaba özel anlatım ayarları mevcut v2 sütunlarıdır: `book_settings.voiceName` (`packId|voice`, `encodeVoiceOverride`), `speechSpeed`, `readMode` (`TRANSLATION`|`ORIGINAL`, varsayılan `TRANSLATION` = "Çeviriyi oku"). Yalnız `@Query` yöntemleri eklenir; `app/schemas/.../2.json` değişmez.
- Vurgu yalnız `AudioSink.headFrames()`'ten (gerçekte `AudioTrack.playbackHeadPosition`, istenirse `getTimestamp`) gelir. Sentez tamamlanması, yazma çağrısı veya `TextToSpeech` geri çağrısı vurguyu asla değiştirmez.
- Ön plan hizmeti yalnız kullanıcı eylemiyle (oynat) başlar. İzinler: `FOREGROUND_SERVICE` (var), `FOREGROUND_SERVICE_MEDIA_PLAYBACK` (eklenir). `POST_NOTIFICATIONS` anlatım için istenmez.
- Lisans: varsayılan ses `tr_TR-dfki-medium` (CC BY-NC-SA 4.0, kişisel kullanım). fahrettin/fettah ve Kikiri sesleri kullanılmaz.
- Rust: translator-rs fork'lanmaz; yeni kod yalnız `app/src/main/bindings/src/book_extract.rs` (+ `test_pdf.rs` test yazıcısı). Yeni Cargo bağımlılığı yok; `Cargo.lock` değişmez. Doğrulama `$S/engine-test/mac-check.sh` ile (M2 Task 1 Step 1). `$S` = `/private/tmp/claude-501/-Users-ali-ali-workplace-offline-translator/93ff8a29-7334-4936-96ba-0feef714402c/scratchpad`.
- Mac'te Gradle çalışmaz. Saf Kotlin görevleri yerelde `$S/nar/kt-test.sh` (Task 1 Step 1) ile kotlinc + JUnit koşar; Android/Robolectric/enstrümantasyon testleri yalnız CI'da (Task 15). Her dokunulan `.kt` için `$S/ktlint <dosyalar>` 0 hata.
- Testler zayıflatılmaz: kırmızı test silinmez, `@Ignore` edilmez, toleransı genişletilmez; kök neden superpowers:systematic-debugging ile bulunur.
- Gerçek model gerektiren testler `assumeTrue(...)` ile işaretlenir; CI'da sahte sentez (`FakeNarrationSynth`) ve sanal saatli ses çıkışı (`VirtualClockAudioSink`) kullanılır. Gerçek `AudioTrack` testi yerel emülatörde (ses açık) koşar ve PROGRESS'e "yerel" yazılır.
- Genelleme: normalleştirici ve anlatım kuralları tek kitaba göre ayarlanmaz; kural eşleşmezse metin aynen kalır. Dayanıklılık seti `$S/corpus` ile sınanır (depoya girmez).
- Kişisel PDF'ler (`/Users/ali/Downloads/Test_ceviri`), kitap alıntıları ve ses kayıtları commit edilmez. Testler sentetik metin ve `TestPdfs` kullanır.
- Ağ: alt ajan indirmeleri düz tarayıcı User-Agent kullanır; kullanıcı e-postası/kimliği isteklere girmez.
- Her görev yerelde commit edilir; push yalnız Task 15'te `develop`'a. master'a dokunulmaz, force push yok.
- Kod yorumları kodun neyi garanti ettiğini ve nedenini yazar; issue/aşama kodu, kişi adı, süreç notu yok.
- Commit mesajı sonu: boş satır + `Co-Authored-By: Claude Opus 5.5 <noreply@anthropic.com>`.

## Review Focus
1. Kulaklıktan art arda hızlı "sonraki" basışı → sesler üst üste binmez, ara cümlelerin sesi hiç duyulmaz, okuma son hedef cümleden başlar (Task 7, `rapidSkipsLandOnFinalTarget`).
2. Hız kaydırıcısı sürüklenirken onlarca hız değişimi → yalnız son hız sentezlenir, sentez işleri birikmez, vurgu kaymaz (Task 7, `speedChangesCoalesce`).
3. Anlatım sürerken kitap kitaplıktan silinir → anlatım temiz durur, hizmet boşa düşer, çökme ve yetim konum yazımı yok (Task 9, `bookDeletedWhileNarratingStopsCleanly`).
4. Anlatım sürerken tablet döndürülür veya okuyucu yeniden kurulur → ses kesilmez, baştan başlamaz, vurgu ve takip durumu geri gelir (Task 13, `rotationDuringNarrationKeepsPlayingAndHighlight`).
5. A kitabı arka planda okunurken B kitabı açılır → B'de A'nın vurgusu ve sayfa çevirmesi görünmez; B'de oynat A'yı durdurup B'yi başlatır (Task 13, `otherBookShowsNoNarrationHighlight`).

---

### Task 1: TurkishNumberSpeller

**Files:**
- Create: `app/src/main/java/dev/davidv/translator/library/narration/text/TurkishNumberSpeller.kt`
- Test: `app/src/test/java/dev/davidv/translator/library/narration/text/TurkishNumberSpellerTest.kt` (saf JVM)
- Create (depo dışı): `$S/nar/kt-test.sh`

**Interfaces:**
- Produces (`dev.davidv.translator.library.narration.text`):
  - `object TurkishNumberSpeller`
    - `const val MAX: Long = 1_000_000_000_000_000L` (10^15)
    - `fun cardinal(n: Long): String` — `0..MAX`, aksi `IllegalArgumentException`.
    - `fun ordinal(n: Long): String` — `0..MAX`.
    - `fun decimal(integerDigits: String, fractionDigits: String, separatorWord: String = "virgül"): String`
    - `fun digits(s: String): String` — her rakam ayrı kelime; rakam dışı karakter `IllegalArgumentException`.
    - `fun numeral(token: String): String?` — bir sayı belirtecini okur (tam, binlik gruplu, ondalık); okunamazsa `null`.
    - `fun withSuffix(spoken: String, suffix: String): String` — eki son kelimeye boşluksuz ekler.
    - `fun ablative(spoken: String): String`, `fun dative(spoken: String): String` — son sayı kelimesinin tablosundan.

Kurallar: kelimeler tek boşlukla; "bir yüz"/"bir bin" yazılmaz ("yüz", "bin", ama "bir milyon"); büyük birimler `bin, milyon, milyar, trilyon, katrilyon`. Sıra eki son kelimeye tablodan: `bir→birinci, iki→ikinci, üç→üçüncü, dört→dördüncü, beş→beşinci, altı→altıncı, yedi→yedinci, sekiz→sekizinci, dokuz→dokuzuncu, on→onuncu, yirmi→yirminci, otuz→otuzuncu, kırk→kırkıncı, elli→ellinci, altmış→altmışıncı, yetmiş→yetmişinci, seksen→sekseninci, doksan→doksanıncı, yüz→yüzüncü, bin→bininci, milyon→milyonuncu, milyar→milyarıncı, trilyon→trilyonuncu, katrilyon→katrilyonuncu, sıfır→sıfırıncı`. `withSuffix`: ek ünlüyle başlıyorsa son kelime `dört` → `dörd` (tek yumuşama girdisi); ek yazıldığı gibi kalır, ünlü uyumu hesaplanmaz. `ablative`/`dative` tablosu (son kelime → ayrılma, yönelme): `sıfır→sıfırdan/sıfıra, bir→birden/bire, iki→ikiden/ikiye, üç→üçten/üçe, dört→dörtten/dörde, beş→beşten/beşe, altı→altıdan/altıya, yedi→yediden/yediye, sekiz→sekizden/sekize, dokuz→dokuzdan/dokuza, on→ondan/ona, yirmi→yirmiden/yirmiye, otuz→otuzdan/otuza, kırk→kırktan/kırka, elli→elliden/elliye, altmış→altmıştan/altmışa, yetmiş→yetmişten/yetmişe, seksen→seksenden/seksene, doksan→doksandan/doksana, yüz→yüzden/yüze, bin→binden/bine, milyon→milyondan/milyona, milyar→milyardan/milyara, trilyon→trilyondan/trilyona, katrilyon→katrilyondan/katrilyona`. `numeral`: başında `0` olan çok haneli veya 15 haneden uzun rakam dizisi → `digits`; `\d{1,3}(\.\d{3})+` → binlik gruplu tam sayı; `\d{1,3}(\.\d{3})+,\d+` → gruplu tam + virgül; `\d+,\d+` → `decimal(…, "virgül")`; `\d+\.\d+` ve noktadan sonra tam 3 haneli grup değilse → `decimal(…, "nokta")`; değer `MAX`'ı aşarsa `digits`. `decimal` kesir kısmı: baştaki her sıfır "sıfır", kalan ≤ 3 hane `cardinal`, daha uzunsa `digits`.

- [ ] **Step 1: Yerel test betiği (depo dışı).** `$S/nar/kt-test.sh` yaz, `chmod +x`:

```bash
#!/bin/bash
# Usage: kt-test.sh <TestClassFqn> <kt files...>. Compiles the given files and runs one JUnit class.
set -euo pipefail
S=/private/tmp/claude-501/-Users-ali-ali-workplace-offline-translator/93ff8a29-7334-4936-96ba-0feef714402c/scratchpad
G=/Users/ali/.gradle/wrapper/dists/gradle-8.11.1-bin/bpt9gzteqjrbo1mjrsomdt32c/gradle-8.11.1/lib
CP=$G/junit-4.13.2.jar:$G/hamcrest-core-1.3.jar:$S/t8/lib/kotlinx-coroutines-core-jvm.jar:$S/t8/lib/kotlinx-coroutines-test-jvm.jar
OUT=$(mktemp -d "$S/nar/out.XXXX"); CLS=$1; shift
kotlinc "$@" -cp "$CP" -d "$OUT" 2>&1 | grep -v '^warning' || true
kotlin -J-ea -cp "$OUT:$CP" org.junit.runner.JUnitCore "$CLS"
```
Android türleri gereken dosyalar için `$S/t8/support2/PdfRect.kt` gibi saplar eklenir (M2 `t10/run.sh` deseni).

- [ ] **Step 2: Failing tests** `TurkishNumberSpellerTest`:
  - `cardinalZeroToNinetyNineLiteralTable` — testte 100 elemanlı açık yazılmış liste (`"sıfır", "bir", …, "on bir", …, "doksan dokuz"`) ile `cardinal(0..99)` birebir.
  - `cardinalHundredsToThousand` — `n in 100..999`: `(if (n/100 == 1) "yüz" else liste[n/100] + " yüz")` + (`n%100 == 0` ise boş, değilse `" " + liste[n%100]`); `cardinal(1000) == "bin"`.
  - `cardinalSelectedLarge` — `1001 → "bin bir"`, `1100 → "bin yüz"`, `1923 → "bin dokuz yüz yirmi üç"`, `2000 → "iki bin"`, `2024 → "iki bin yirmi dört"`, `10_000 → "on bin"`, `101_000 → "yüz bir bin"`, `1_000_000 → "bir milyon"`, `1_250_000 → "bir milyon iki yüz elli bin"`, `2_000_000_001 → "iki milyar bir"`, `10^12 → "bir trilyon"`, `MAX → "bir katrilyon"`; `MAX + 1` ve `-1` → `IllegalArgumentException`.
  - `ordinalTable` — `0 → "sıfırıncı"`, `1 → "birinci"`, `3 → "üçüncü"`, `4 → "dördüncü"`, `6 → "altıncı"`, `9 → "dokuzuncu"`, `10 → "onuncu"`, `19 → "on dokuzuncu"`, `40 → "kırkıncı"`, `60 → "altmışıncı"`, `80 → "sekseninci"`, `100 → "yüzüncü"`, `1000 → "bininci"`, `1923 → "bin dokuz yüz yirmi üçüncü"`, `1_000_000 → "bir milyonuncu"`.
  - `decimals` — `("3","5") → "üç virgül beş"`, `("3","05") → "üç virgül sıfır beş"`, `("0","25") → "sıfır virgül yirmi beş"`, `("12","1234") → "on iki virgül bir iki üç dört"`, `("1","5","nokta") → "bir nokta beş"`.
  - `numeralTokens` — `"1923" → "bin dokuz yüz yirmi üç"`, `"1.250.000" → "bir milyon iki yüz elli bin"`, `"1.250,75" → "bin iki yüz elli virgül yetmiş beş"`, `"3,5" → "üç virgül beş"`, `"1.5" → "bir nokta beş"`, `"1.25" → "bir nokta yirmi beş"`, `"0532" → "sıfır beş üç iki"`, 17 haneli `"12345678901234567"` → 17 rakam kelimesi, `"12a"` → `null`, `"1..2"` → `null`.
  - `suffixJoin` — `("bin dokuz yüz yirmi üç","te") → "bin dokuz yüz yirmi üçte"`, `("dört","e") → "dörde"`, `("dört","ü") → "dördü"`, `("dört","te") → "dörtte"`, `("üç","ü") → "üçü"`, `("bin dokuz yüz doksan","larda") → "bin dokuz yüz doksanlarda"`, `("kırk","a") → "kırka"`.
  - `ablativeDativeTable` — tablodaki her son kelime için ikili; `ablative("kırk beş") == "kırk beşten"`, `dative("elli") == "elliye"`, `dative("on dört") == "on dörde"`.
- [ ] **Step 3: Run** `$S/nar/kt-test.sh dev.davidv.translator.library.narration.text.TurkishNumberSpellerTest <test> <boş stub>` → derleme hatası veya FAIL.
- [ ] **Step 4:** `TurkishNumberSpeller` uygula (`Locale("tr")` yalnız gerekirse; `java.util.Locale` API 23 uyumlu).
- [ ] **Step 5: Run** aynı komut → `OK`. `$S/ktlint` iki dosyada 0 hata; minSdk grep boş.
- [ ] **Step 6: Commit** `feat(narration): Turkish number speller for cardinals, ordinals, decimals and suffixes`

### Task 2: TurkishSpeechNormalizer

**Files:**
- Create: `app/src/main/java/dev/davidv/translator/library/narration/text/TurkishSpeechNormalizer.kt`
- Test: `app/src/test/java/dev/davidv/translator/library/narration/text/TurkishSpeechNormalizerTest.kt` (saf JVM)
- Create (depo dışı): `$S/nar/corpus-normalize.sh`, `$S/nar/CorpusCheck.kt`

**Interfaces:**
- Consumes: Task 1 `TurkishNumberSpeller`.
- Produces:
  - `object TurkishSpeechNormalizer { fun normalize(sentence: String): String }` ve aynı nesnede sırayla uygulanan `internal fun abbreviations(s: String): String`, `romanNumerals`, `datesAndTimes`, `currencyPercentUnits`, `suffixedNumbers`, `ordinals`, `ranges`, `remainingNumbers` (hepsi `(String) -> String`).

Kurallar (spec "M3 — TurkishSpeechNormalizer"; burada yalnız spec'in açık bıraktıkları):
- Belirteç sınırı: rakam/harf dizileri; harfe bitişik sayı (`A4`, `H2O`, `COVID-19`) hiçbir adımda değişmez.
- Büyük/küçük harf `Locale("tr")` ile (`i→İ`). Kısaltmanın büyük harfi korunur (`Örn.` → `Örneğin`). Kısaltmanın noktası cümlenin son karakteriyse açılımdan sonra `.` kalır.
- Kısaltma + kesme eki: açılım + ek birleşir (`Dr.'a` → `Doktora`).
- Roma rakamı: geçerli Roma rakamı (1–3999, katı biçim). Tek harf (`I V X L C D M`) yalnız spec bağlamlarında çevrilir: ardından `.` + büyük harfli kelime, ardından (`.` olsun olmasın) `yüzyıl`/`yy.`/`bölüm`/`cilt`, önünde `Bölüm`/`Cilt`/`Kısım`. **İki ve daha çok harfli** geçerli Roma rakamı ayrıca `.` + herhangi bir kelimeden önce de sıra sayısıdır (spec önizleme örneği "II. kitabın" bunu gerektirir). Sıra sayısı, sonraki kelime büyük harfle başlıyorsa büyük harfle başlar (`İkinci Abdülhamit`), değilse küçük. `Bölüm/Cilt/Kısım` sonrası asıl sayı (`Bölüm dört`).
- Tarih: `d{1,2}[./]d{1,2}[./]d{4}`, gün 1–31 ve ay 1–12 değilse belirteç **hiç değişmez** (sonraki adımlar da dokunmaz). Ay adları `Ocak … Aralık` büyük harfle. Kesme eki son kelimeye.
- Saat: `HH:MM` (saat 0–23, dakika 00–59, dakika tam iki hane); dakika < 10 ise "sıfır" + rakam (`09:05` → `dokuz sıfır beş`). `HH.MM` yalnız hemen önce `saat` kelimesi varsa.
- Para: sembol önde veya arkada (`₺50`, `50₺`, `$20`, `20 $`, `€`, `£`), `TL` yalnız sayıdan sonra. Kuruş yalnız `,dd` iki haneli kesirde. Para birimi **kesme ekli** ise (`50 TL'ye`) yalnız sayı okunur, birim ve ek aynen kalır (ek "tele" okunuşuna göre yazılmıştır; sessiz yanlış okuma yerine muhafazakâr).
- Yüzde: `%25`, `% 25`, `%3,5`; ek sayıya bağlanır (`%25'i` → `yüzde yirmi beşi`).
- Birim yalnız sayıdan sonra ve tam belirteç olarak: `km kilometre, m metre, cm santimetre, mm milimetre, kg kilogram, g gram, lt litre, °C santigrat derece, ° derece, sn saniye, dk dakika, sa saat`; birimin kesme eki açılıma bağlanır (`5 km'lik` → `beş kilometrelik`).
- Aralık: iki sayı arasında boşluksuz `-` veya `–`; sonraki kelime `arası|arasında|yılları|yıllarında` ise `X ile Y`, değilse `ablative(X) dative(Y)`. Baştaki sıfırlı sayı aralık sayılmaz.
- Sıra sayısı: `\d+\.` + boşluk + kelime ve sayı cümlenin son belirteci değil.
- `normalize` sonunda art arda boşluklar teke iner; boş girdi boş döner; hiçbir adım istisna fırlatmaz (yakalanmayan istisna = test hatası).

- [ ] **Step 1: Failing tests** `TurkishSpeechNormalizerTest` — her kategori için `@Test` başına tablo; toplam **en az 150 durum**, kategori başına en az 12; aşağıdakiler aynen yer alır:
  - kısaltma: `"Dr. Ayşe geldi." → "Doktor Ayşe geldi."`, `"Prof. Dr. Ali Yılmaz konuştu." → "Profesör Doktor Ali Yılmaz konuştu."`, `"Kalem, defter vb. aldık." → "Kalem, defter ve benzeri aldık."`, `"Elma, armut vs." → "Elma, armut vesaire."`, `"Örn. şu cümle." → "Örneğin şu cümle."`, `"T.C. Anayasası" → "Türkiye Cumhuriyeti Anayasası"`, `"M.Ö. 500 yılında" → "milattan önce beş yüz yılında"`, `"Hz. Ömer" → "Hazreti Ömer"`, `"bkz. s. 45" → "bakınız sayfa kırk beş"`, `"No. 7" → "numara yedi"`, `"Dr.'a sordum." → "Doktora sordum."`; olumsuz: `"Ali s. dedi."`, `"No. bir"`, `"s harfi"` aynen.
  - Roma: `"II. Abdülhamit tahta çıktı." → "İkinci Abdülhamit tahta çıktı."`, `"Sultan V. Mehmet" → "Sultan Beşinci Mehmet"`, `"XIX. yüzyıl" → "on dokuzuncu yüzyıl"`, `"XIX. yy. sonları" → "on dokuzuncu yüzyıl sonları"`, `"Bölüm IV" → "Bölüm dört"`, `"IV. bölüm" → "dördüncü bölüm"`, `"II. kitabın" → "ikinci kitabın"`; olumsuz: `"I am here."`, `"V harfi"`, `"CD çalar"`, `"MIX kaydı"`, `"IIII. kat"` aynen.
  - tarih/saat: `"29.10.1923" → "yirmi dokuz Ekim bin dokuz yüz yirmi üç"`, `"29/10/1923"` aynı, `"1.1.2000" → "bir Ocak iki bin"`, `"29.10.1923'te" → "yirmi dokuz Ekim bin dokuz yüz yirmi üçte"`, `"14:30" → "on dört otuz"`, `"09:05" → "dokuz sıfır beş"`, `"saat 14.30'da" → "saat on dört otuzda"`; olumsuz: `"32.10.1923"`, `"12.13.2000"`, `"25:70"` aynen.
  - para/yüzde/birim: `"50 TL" → "elli lira"`, `"₺50" → "elli lira"`, `"$20" → "yirmi dolar"`, `"€15" → "on beş avro"`, `"£3" → "üç sterlin"`, `"12,50 TL" → "on iki lira elli kuruş"`, `"1.250 TL" → "bin iki yüz elli lira"`, `"50 TL'ye" → "elli TL'ye"`, `"%25" → "yüzde yirmi beş"`, `"% 25" → "yüzde yirmi beş"`, `"%25'i" → "yüzde yirmi beşi"`, `"%3,5" → "yüzde üç virgül beş"`, `"5 km" → "beş kilometre"`, `"3,5 kg" → "üç virgül beş kilogram"`, `"20 °C" → "yirmi santigrat derece"`, `"90°" → "doksan derece"`, `"15 dk" → "on beş dakika"`, `"5 km'lik" → "beş kilometrelik"`; olumsuz: `"m harfi"`, `"km yol"` aynen.
  - kesme ekli: `"1923'te" → "bin dokuz yüz yirmi üçte"`, `"3'ü" → "üçü"`, `"4'e" → "dörde"`, `"1990'larda" → "bin dokuz yüz doksanlarda"`, `"5'inci" → "beşinci"`, `"2'nci" → "ikinci"`, `"4'üncü" → "dördüncü"`, `"100'ün" → "yüzün"`.
  - sıra: `"1. Dünya Savaşı başladı." → "Birinci Dünya Savaşı başladı."`, `"19. yüzyıl" → "on dokuzuncu yüzyıl"`, `"3. bölümde" → "üçüncü bölümde"`, `"1923. yıl" → "bin dokuz yüz yirmi üçüncü yıl"`, `"Cumhuriyet 1923." → "Cumhuriyet bin dokuz yüz yirmi üç."`.
  - aralık: `"1914-1918 yılları arasında" → "bin dokuz yüz on dört ile bin dokuz yüz on sekiz yılları arasında"`, `"1914–1918 arası" → "bin dokuz yüz on dört ile bin dokuz yüz on sekiz arası"`, `"45-50 sayfa" → "kırk beşten elliye sayfa"`, `"s. 12-14" → "sayfa on ikiden on dörde"`.
  - kalan sayılar: `"1.250.000 kişi" → "bir milyon iki yüz elli bin kişi"`, `"1.5 kat" → "bir nokta beş kat"`, `"0532 123 45 67" → "sıfır beş üç iki yüz yirmi üç kırk beş altmış yedi"`, `"A4 kâğıt"`, `"COVID-19 salgını"`, `"H2O"` aynen.
  - bileşik (önizleme örneği): `"Dr. Ayşe, 29 Ekim 1923'te II. kitabın %75'ini okudu." → "Doktor Ayşe, yirmi dokuz Ekim bin dokuz yüz yirmi üçte ikinci kitabın yüzde yetmiş beşini okudu."`
  - `idempotentOnAllCases` — her tablo girdisi için `normalize(normalize(x)) == normalize(x)`.
  - `noLetterWordLost` — her girdide, kısaltma/birim/Roma tablosunda olmayan her harf dizisi çıktıda alt dize olarak, aynı sırada bulunur.
  - `neverThrows` — sabit tohumlu 5000 rastgele dize (rakam, nokta, virgül, `%₺$€£'-–/:`, Türkçe harf, boşluk karışımı) → istisna yok, harf dizisi kaybı yok.
- [ ] **Step 2: Run** `$S/nar/kt-test.sh …TurkishSpeechNormalizerTest <Task 1 dosyası> <test> <stub>` → FAIL.
- [ ] **Step 3:** Uygula.
- [ ] **Step 4: Run** → `OK`.
- [ ] **Step 5: Dayanıklılık (depo dışı).** `$S/nar/corpus-normalize.sh`: `pdftotext -enc UTF-8` ile `$S/corpus/tr_*.pdf` ve `/Users/ali/Downloads/Test_ceviri/*.pdf` (Druid, Odysseus, İlyada metin katmanı) → satırlar `. ` sonrası kaba cümlelere → `CorpusCheck.kt` (`main`) her cümlede `normalize` çağırır; çıktı: cümle sayısı, istisna sayısı (0 olmalı), harf dizisi kaybı (0 olmalı), idempotans ihlali (0 olmalı), değişen cümle oranı ve rastgele 30 değişiklik örneği yalnız terminale. Sayılar Task 15'te PROGRESS'e (alıntı yok).
- [ ] **Step 6:** `$S/ktlint`, minSdk grep.
- [ ] **Step 7: Commit** `feat(narration): Turkish speech normalizer for numbers, dates, currency, units, abbreviations and Roman numerals`

### Task 3: Bölüm sınırları — Rust `book_outline` ve `ChapterIndex`

**Files:**
- Modify: `app/src/main/bindings/src/book_extract.rs` (`OutlineEntry`, `book_outline`, testler)
- Modify: `app/src/main/bindings/src/test_pdf.rs` (`write_test_pdf_with_outline`)
- Modify: `app/src/main/java/dev/davidv/translator/library/text/BookEngine.kt` (`outline`), `NativeBookEngine.kt`
- Create: `app/src/main/java/dev/davidv/translator/library/text/ChapterIndex.kt`
- Modify: `app/src/main/java/dev/davidv/translator/library/BookTextServices.kt` (`chapterIndex`)
- Modify: `app/src/test/java/dev/davidv/translator/library/text/FakeBookEngine.kt`, `app/src/androidTest/java/dev/davidv/translator/library/ScriptedBookEngine.kt` (yeni yöntem)
- Test: `app/src/test/java/dev/davidv/translator/library/text/ChapterIndexTest.kt` (saf JVM)

**Interfaces:**
- Produces (Rust/UniFFI): `#[derive(uniffi::Record)] pub struct OutlineEntry { pub title: String, pub page_index: u32, pub depth: u32 }`; `#[uniffi::export] pub fn book_outline(path: String) -> Result<Vec<OutlineEntry>, BookExtractError>` — `Document::outlines()` ön sıralı düzleştirilir; `dest` yok veya dış bağlantı olan girdi atlanır (çocukları derinliği korunarak işlenir); `page_index = dest.loc.page_number`; sayfa sayısı dışı girdi atlanır; parola gerekiyorsa `NeedsPassword`. Test yazıcısı: `pub(crate) fn write_test_pdf_with_outline(pages: &[TestPage], outline: &[(&'static str, u32, u32)] /* başlık, sayfa, derinlik */) -> PathBuf` (`/Outlines`, `/First`/`/Next`/`/Parent`, `/Dest [page /XYZ null null null]`).
- Produces (Kotlin, `dev.davidv.translator.library.text`):
  - `data class BookOutlineEntry(val title: String, val pageIndex: Int, val depth: Int)`
  - `BookEngine.fun outline(file: File): List<BookOutlineEntry>` — hata → `PageExtractionException`.
  - `class ChapterIndex(entries: List<BookOutlineEntry>, pageCount: Int) { val available: Boolean; fun lastPageOfChapter(pageIndex: Int): Int? }` — bölüm düzeyi: en az 2 girdisi olan en sığ derinlik; başlangıç sayfaları sıralı ve tekil; `available` = en az 2 başlangıç; `lastPageOfChapter(p)` = p'den büyük ilk başlangıç − 1, yoksa `pageCount − 1`; ilk başlangıçtan önceki sayfalar için de bir sonraki başlangıç − 1; `available == false` → `null`.
  - `BookTextServices.suspend fun chapterIndex(bookId: String): ChapterIndex` — kitap başına bir kez (IO'da), `evict` ile silinir; okunamayan içindekiler → `ChapterIndex(emptyList(), pageCount)`.

- [ ] **Step 1: Failing Rust tests** (`book_extract.rs`): `outline_flattens_in_order_with_depth` (3 sayfa; `[("Bir",0,0),("Alt",1,1),("İki",2,0)]` → aynı üçlüler, Türkçe başlık birebir), `no_outline_is_empty`, `out_of_range_entry_dropped` (sayfa 9 → atlanır), `missing_file_is_open_error`.
- [ ] **Step 2: Run** `$S/engine-test/mac-check.sh test --lib --no-default-features --features pdf,ppocr book_extract` → derleme hatası.
- [ ] **Step 3:** Rust uygula; **Run** aynı komut → PASS; `… clippy --lib --no-default-features --features pdf,ppocr -- -D warnings` yeni kodda uyarısız; `git diff --stat app/src/main/bindings/Cargo.lock` boş.
- [ ] **Step 4: Failing JVM tests** `ChapterIndexTest`: `topLevelChaptersGiveLastPages` (`[("A",2,0),("a1",3,1),("B",10,0)]`, 20 sayfa → `lastPageOfChapter(4) == 9`, `(10) == 19`, `(0) == 1`), `singleEntryIsUnavailable`, `deeperLevelUsedWhenTopHasOne` (`[("Kitap",0,0),("1",0,1),("2",5,1)]` → `(1) == 4`), `duplicateStartsCollapse`, `emptyIsUnavailable`.
- [ ] **Step 5:** Kotlin uygula (`NativeBookEngine.outline` → `uniffi.bindings.bookOutline(file.path)`); **Run** `$S/nar/kt-test.sh …ChapterIndexTest …` → `OK`.
- [ ] **Step 6:** `$S/ktlint`, minSdk grep.
- [ ] **Step 7: Commit** `feat(library): PDF outline export and chapter boundaries for the sleep timer`

### Task 4: Anlatım modelleri, kaynak çözümü ve `NarrationScript`

**Files:**
- Create: `app/src/main/java/dev/davidv/translator/library/narration/NarrationModels.kt`
- Create: `app/src/main/java/dev/davidv/translator/library/narration/NarrationScript.kt`
- Test: `app/src/test/java/dev/davidv/translator/library/narration/NarrationScriptTest.kt` (saf JVM, sahte `BookTextAccess`)

**Interfaces:**
- Consumes: `BookTextAccess` (`pageSegments`, `translatedPageSegments`), `PageSegments(pageIndex, origin, segments, window)`, `Segment`, `PageSpan`, `PageText.geometryTrusted`, `TranslatedSegment`/`TranslationStatus`, `LanguageCodes.primary`, Task 2 `TurkishSpeechNormalizer.normalize`.
- Produces (`dev.davidv.translator.library.narration`):
  - `enum class ReadMode { TRANSLATION, ORIGINAL }` (adlar `book_settings.readMode` değerleridir)
  - `data class NarrationSource(val bookLanguage: String, val voiceLanguage: String, val translate: Boolean, val normalize: Boolean)`
  - `object NarrationSourceResolver { fun resolve(bookLanguage: String, readMode: ReadMode): NarrationSource }` — `primary(bookLanguage) == "tr"` → `(tr, "tr", false, true)` (`readMode` yok sayılır); yabancı + `TRANSLATION` → `(lang, "tr", true, true)`; yabancı + `ORIGINAL` → `(lang, lang, false, false)`.
  - `data class NarrationItem(val segmentId: String, val pageIndex: Int, val index: Int, val spokenText: String, val language: String, val spans: List<PageSpan>)` — `spans` yalnız `geometryTrusted` sayfaların kutuları.
  - `enum class SkipReason { SYNTHESIS, TRANSLATION }`; `data class SkippedSegment(val segmentId: String, val pageIndex: Int, val reason: SkipReason)`
  - `sealed interface PageScript { val pageIndex: Int; data class Items(override val pageIndex: Int, val items: List<NarrationItem>, val skipped: List<SkippedSegment>) : PageScript; data class NoText(override val pageIndex: Int) : PageScript }`
  - `interface NarrationPages { val pageCount: Int; suspend fun page(pageIndex: Int, priority: Int): PageScript }` — `MissingPackException`, `PageExtractionException`, `TranslationFailedException` çağırana gider.
  - `class NarrationScript(private val text: BookTextAccess, override val pageCount: Int, private val source: NarrationSource, private val normalize: (String) -> String = TurkishSpeechNormalizer::normalize) : NarrationPages`
  - `data class NarrationStart(val pageIndex: Int, val segmentId: String?)`
  - `fun segmentPage(segmentId: String): Int?` — `p{n}:s{i}` ayrıştırır, biçim dışı → `null`.

Kurallar: `page(p)` → `text.pageSegments(p, source.bookLanguage, priority)`; `segments` boşsa `NoText(p)`. Okunacaklar yalnız `segment.pageIndex == p` olanlar (sayfa aşan cümle başladığı sayfada bir kez); bunlar boşsa `Items(p, emptyList(), emptyList())` (yalnız devam parçası olan sayfa not üretmez). `translate` → yalnız bu segmentler `translatedPageSegments(…, priority)` ile; `FAILED` → `SkippedSegment(TRANSLATION)`, `SUSPECT` okunur. `spokenText` = (normalize açıksa `normalize(text)`, değilse `text`); harf veya rakam içermeyen `spokenText` öğe olmaz (not da üretmez). `language` = `source.voiceLanguage`.

- [ ] **Step 1: Failing tests** `NarrationScriptTest` (sahte `BookTextAccess` segment ve çeviri listeleri döndürür, çağrıları kaydeder):
  - `turkishBookReadsSourceNormalizedWithoutTranslation` — `"1923'te geldi."` → `spokenText == "bin dokuz yüz yirmi üçte geldi."`, `language == "tr"`, çeviri çağrısı 0.
  - `foreignTranslationModeReadsTurkishTranslation` — en, `TRANSLATION`; çeviri `"Saat 14:30."` → `"Saat on dört otuz."`, `language == "tr"`, çeviri yalnız başlangıcı p olan segmentlerle çağrılır.
  - `foreignOriginalModeReadsSourceWithSourceVoice` — en, `ORIGINAL` → `spokenText` kaynak metin aynen (`"It is 14:30."`), `language == "en"`, çeviri çağrısı 0.
  - `crossPageSentenceBelongsToStartPage` — sayfa 4 segmentleri `[p3:s7 (spans 3,4), p4:s0]` → `items` yalnız `p4:s0`.
  - `continuationOnlyPageIsEmptyItemsNotNoText`.
  - `emptyPageIsNoText`.
  - `failedTranslationIsSkippedSuspectIsRead`.
  - `punctuationOnlySegmentDropped` — `"* * *"` öğe değil.
  - `untrustedGeometrySpansDropped` — `window`'da sayfa 5 `geometryTrusted = false` → o sayfanın `PageSpan`'ı yok.
  - `resolverTable` — `("tr", ORIGINAL)` → `translate == false, voiceLanguage == "tr"`; `("en", TRANSLATION)`, `("he", ORIGINAL)` → `voiceLanguage == "he"`.
  - `segmentPageParses` — `"p12:s3" → 12`, `"x" → null`.
- [ ] **Step 2: Run** `$S/nar/kt-test.sh …NarrationScriptTest` (M2 `TextModels.kt`, `Segmenter.kt` `PageSpan`/`Segment`, `PagePipeline.kt`'den `PageSegments` için `$S/t10` saplarıyla) → FAIL.
- [ ] **Step 3:** Uygula. **Step 4: Run** → `OK`. `$S/ktlint`, minSdk grep.
- [ ] **Step 5: Commit** `feat(narration): narration items from shared page segments with source and read-mode resolution`

### Task 5: Ses çıkışı ve `FrameTimeline`

**Files:**
- Create: `app/src/main/java/dev/davidv/translator/library/narration/audio/FrameTimeline.kt`
- Create: `app/src/main/java/dev/davidv/translator/library/narration/audio/AudioSink.kt`
- Create: `app/src/main/java/dev/davidv/translator/library/narration/audio/AudioTrackSink.kt`
- Create: `app/src/debug/java/dev/davidv/translator/library/narration/testing/VirtualClockAudioSink.kt`
- Test: `app/src/test/java/dev/davidv/translator/library/narration/audio/FrameTimelineTest.kt`, `AudioClockTest.kt`, `VirtualClockAudioSinkTest.kt` (saf JVM); `AudioTrackSinkTest.kt` (Robolectric)

**Interfaces:**
- Produces (`dev.davidv.translator.library.narration.audio`):
  - `class FrameTimeline { fun reset(baseFrame: Long); fun mark(segmentId: String, startFrame: Long); fun segmentAt(headFrame: Long): String?; fun startOf(segmentId: String): Long?; val epoch: Int }` — `mark` azalmayan kare ister (aksi `IllegalArgumentException`); `segmentAt` ikili arama, `head < ilk işaret` → `null`; `reset` işaretleri siler, `epoch`'u artırır, sonraki işaretler `baseFrame`'den küçük olamaz.
  - `interface AudioSink { val sampleRate: Int; fun write(pcm: ShortArray, offset: Int, length: Int): Int; fun play(); fun pause(); fun flush(); fun headFrames(): Long; fun release() }` — `write` engellemez, yazılan kare sayısını döner (tampon doluysa 0 olabilir); `headFrames` bu çıkışın kendi döneminde monoton `Long`; `flush` sonrası değer çıkıştan okunur (sıfır varsayılmaz).
  - `fun interface AudioSinkFactory { fun create(sampleRate: Int): AudioSink }`
  - `class WrappingFrameCounter { fun update(raw: Int): Long; fun reset(raw: Int) }` — `raw` 32 bit işaretsiz okunur; küçülme taşma sayılır (+2^32).
  - `fun timestampHeadFrames(nowNanos: Long, timestampFrame: Long, timestampNanos: Long, sampleRate: Int): Long` — `getTimestamp` tabanlı saat (BT gecikmesi > 150 ms ölçülürse seçilir).
  - `enum class PlaybackClockKind { HEAD_POSITION, TIMESTAMP }`
  - `class AudioTrackSink(override val sampleRate: Int, clock: PlaybackClockKind = PlaybackClockKind.HEAD_POSITION) : AudioSink` — `AudioTrack.Builder`, `USAGE_MEDIA` + `CONTENT_TYPE_SPEECH`, mono `ENCODING_PCM_16BIT`, `MODE_STREAM`, tampon `max(minBuffer, sampleRate / 2)` kare; `write(..., WRITE_NON_BLOCKING)`.
- Produces (debug kaynak kümesi, `…narration.testing`):
  - `fun interface VirtualClock { fun nowMs(): Long }`
  - `class PollSteppedClock(private val stepMs: Long) : VirtualClock` — her `nowMs()` çağrısı zamanı `stepMs` ilerletir.
  - `class VirtualClockAudioSink(override val sampleRate: Int, private val capacityFrames: Int, private val clock: VirtualClock, private val resetHeadOnFlush: Boolean = true) : AudioSink` — oynarken baş = `min(yazılan, duraklatmadaki baş + (now − playStart) × rate / 1000)`; saat **yalnız** `headFrames()` içinde okunur; kapasite son okunan başa göre; `flush` sıradaki kareleri atar, `resetHeadOnFlush` ise baş ve yazılan 0 olur, değilse baş korunur; `writes` (yazılan PCM'in kopyası, sıra ile) testler için açık.

- [ ] **Step 1: Failing tests**:
  - `FrameTimelineTest`: `exactBoundaryFrameBelongsToNewSegment` (`mark(a,0)`, `mark(b,22050)` → `segmentAt(22049) == a`, `segmentAt(22050) == b`), `beforeFirstMarkIsNull`, `decreasingMarkRejected`, `resetStartsNewEpochFromDeviceBase` (`reset(500_000)`, `mark(c, 500_000)` → `segmentAt(500_000) == c`, `segmentAt(10) == null`, `epoch == 1`), `multiChunkItemIsOneSegment` (tek işaret + sonraki öğe 3 parça sonra → aradaki her kare aynı öğe), `largeFramesBeyondIntRange` (`mark` 5×10^9).
  - `AudioClockTest`: `wrapCountedAsUnsigned` (`update(Int.MAX_VALUE)` → 2147483647; `update(Int.MIN_VALUE)` → 2147483648; `update(-1)` → 4294967295; `update(5)` → 4294967301), `resetRebasesWithoutWrap`, `timestampExtrapolates` (`(2_000_000_000, 44100, 1_000_000_000, 44100)` → 88200).
  - `VirtualClockAudioSinkTest`: `headAdvancesOnlyWhilePlaying`, `headNeverPassesWritten`, `writeLimitedByCapacity`, `flushDropsQueuedAndResetsHead`, `flushKeepsHeadWhenConfigured`, `steppedClockAdvancesPerRead` (`PollSteppedClock(50)`, 22050 Hz, oynarken iki `headFrames()` farkı 1102 veya 1103).
  - `AudioTrackSinkTest` (Robolectric, `ShadowAudioTrack`): `usesSpeechMediaAttributesAndMono`, `writeIsNonBlocking` (`WRITE_NON_BLOCKING` ile çağrı), `flushRebasesCounter`.
- [ ] **Step 2: Run** saf JVM sınıfları `$S/nar/kt-test.sh` ile → FAIL.
- [ ] **Step 3:** Uygula. **Step 4: Run** → saf JVM `OK` (Robolectric testi CI'da, Task 15).
- [ ] **Step 5:** `$S/ktlint`, minSdk grep (`AudioTrack.Builder`, `WRITE_NON_BLOCKING` API 23 — koşul gerekmez).
- [ ] **Step 6: Commit** `feat(narration): frame timeline, wrapping head counter and audio sinks with a virtual clock for tests`

### Task 6: Sentez — `NarrationSynth`, ses çözümü ve sahte sentez

**Files:**
- Create: `app/src/main/java/dev/davidv/translator/library/narration/NarrationSynth.kt`
- Modify: `app/src/main/java/dev/davidv/translator/SpeechService.kt` (saf `resolveSpeechVoice` + `fun resolveVoice(...)`; `synthesizeSpeech` bunu kullanır, davranış aynı)
- Create: `app/src/debug/java/dev/davidv/translator/library/narration/testing/FakeNarrationSynth.kt`
- Test: `app/src/test/java/dev/davidv/translator/SpeechVoiceResolutionTest.kt` (saf JVM), `app/src/test/java/dev/davidv/translator/library/narration/CatalogNarrationSynthTest.kt` (saf JVM, sahte katalog işlevleri)

**Interfaces:**
- Consumes: `AppSettings` (`ttsVoiceOverrides`, `ttsPlaybackSpeedOverrides`, `ttsPlaybackSpeed`, `ttsReadUrlsAndHashtags`), `parseVoiceOverride`, `VoiceOverride`, `LanguageCatalog.planSpeechChunks/synthesizeSpeechPcm/hasTtsVoices/availableTtsVoices`, `PcmAudio`, `HeavyWorkQueue.PRIORITY_NARRATION`.
- Produces:
  - `dev.davidv.translator`: `data class ResolvedVoice(val language: String, val packId: String?, val voiceName: String?, val speed: Float)`; `internal fun resolveSpeechVoice(settings: AppSettings, languageCode: String, firstAvailableVoice: String?, override: VoiceOverride? = null, speedOverride: Float? = null): ResolvedVoice` — `override ?: settings.ttsVoiceOverrides[lang]`; hız `speedOverride ?: ttsPlaybackSpeedOverrides["$lang:$voice"] ?: ttsPlaybackSpeed`, `0.5f..2.0f`'a sıkıştırılmış (mevcut kodla aynı). `SpeechService.suspend fun resolveVoice(languageCode: String, override: VoiceOverride? = null, speedOverride: Float? = null): ResolvedVoice`.
  - `dev.davidv.translator.library.narration`:
    - `data class NarrationVoice(val packId: String?, val voiceName: String?)`
    - `class NarrationSynthException(val kind: Kind, message: String, cause: Throwable? = null) : Exception(message, cause) { enum class Kind { NO_VOICE, FAILED } }`
    - `interface NarrationSynth { suspend fun synthesize(text: String, language: String, voice: NarrationVoice, speed: Float): List<PcmAudio> }` — dönen liste bir öğenin tüm parçaları ve `pauseAfterMs` sessizlikleri, sırayla; hepsi aynı örnekleme hızında.
    - `class CatalogNarrationSynth(private val catalog: () -> LanguageCatalog, private val queue: HeavyWorkQueue, private val readUrlsAndHashtags: () -> Boolean, private val memoryLow: () -> Boolean, private val releaseOcr: suspend () -> Unit) : NarrationSynth` — `hasTtsVoices(language)` değilse `NO_VOICE`; `planSpeechChunks` bir kez; **her parça ayrı** `queue.run(PRIORITY_NARRATION)` işi; her parçadan önce `memoryLow()` ise `releaseOcr()`; `CatalogException` → `FAILED`; iptal yayılır.
  - debug `…narration.testing`: `class FakeNarrationSynth(val sampleRate: Int = 22050, private val framesFor: (text: String, speed: Float) -> Int = { t, s -> ((0.4 + 0.02 * t.length) * 22050 / s).toInt() }) : NarrationSynth` — her öğe için `framesFor` uzunluğunda, öğe sırasına göre farklı frekansta ton; `var chunksPerItem: (String) -> Int = { 1 }`, `var delayMs: (String) -> Long = { 0 }` (sanal `delay`), `var failWhen: (String) -> Boolean = { false }` (`FAILED` fırlatır), `val calls: List<Pair<String, Float>>`.

- [ ] **Step 1: Failing tests** `SpeechVoiceResolutionTest`: `defaultsMatchExistingBehaviour` (geçersiz kılma yok → `packId`/`voiceName` ayardan, hız `ttsPlaybackSpeed`), `perVoiceSpeedOverrideUsed` (`"tr:dfki" → 1.4f`), `explicitOverrideWins` (kitabın `VoiceOverride("p","v")` + `speedOverride = 0.8f`), `speedClamped` (`3f → 2f`, `0.1f → 0.5f`).
- [ ] **Step 2: Failing tests** `CatalogNarrationSynthTest` (katalog işlevleri lambdalarla taklit): `eachChunkIsOneQueueJobAtNarrationPriority` (3 parça → 3 `run(0)`), `pauseAfterAddsSilenceChunk` (`pauseAfterMs = 200`, 22050 Hz → 4410 karelik sıfır parça), `noVoiceIsNoVoiceError`, `catalogErrorIsFailed`, `lowMemoryReleasesOcrBeforeSynthesis`, `explicitVoiceAndSpeedPassedThrough`.
- [ ] **Step 3: Run** `$S/nar/kt-test.sh` (her iki sınıf; `LanguageCatalog` yerine test içi arayüz sapı) → FAIL.
- [ ] **Step 4:** Uygula; `SpeechService.synthesizeSpeech` yalnız `resolveSpeechVoice(settings, lang, catalog.availableTtsVoices(lang).firstOrNull()?.name)` çağırır, log ve akış aynen. **Run** → `OK`.
- [ ] **Step 5:** `$S/ktlint`, minSdk grep.
- [ ] **Step 6: Commit** `feat(narration): catalog synthesis with explicit voice and speed through the heavy-work queue`

### Task 7: `NarrationEngine` — oynatma çekirdeği

**Files:**
- Create: `app/src/main/java/dev/davidv/translator/library/narration/NarrationEngine.kt`
- Modify: `app/src/main/java/dev/davidv/translator/library/narration/NarrationModels.kt` (durum türleri)
- Test: `app/src/test/java/dev/davidv/translator/library/narration/NarrationEnginePlaybackTest.kt` (saf JVM, `runTest` + `StandardTestDispatcher`, `FakeNarrationSynth`, `VirtualClockAudioSink(clock = { testScheduler.currentTime })`, tek sayfalık sabit `NarrationPages`)

**Interfaces:**
- Consumes: Task 4 `NarrationItem`, `NarrationPages`, `PageScript`, `NarrationStart`, `SkippedSegment`; Task 5 `FrameTimeline`, `AudioSink`, `AudioSinkFactory`; Task 6 `NarrationSynth`, `NarrationVoice`, `NarrationSynthException`.
- Produces:
  - `enum class NarrationStatus { IDLE, PREPARING, PLAYING, BUFFERING, PAUSED, ENDED, ERROR }`
  - `sealed interface NarrationError { data class NoVoice(val language: String); data class MissingPack(val kind: MissingPackKind, val sourceLanguage: String?); data class TranslationFailed(val pageIndex: Int); data class PageUnreadable(val pageIndex: Int, val reason: FailureReason); data object RepeatedSynthesisFailure }` (hepsi `: NarrationError`)
  - `sealed interface NarrationNote { data class NoTextPages(val first: Int, val last: Int) : NarrationNote }`
  - `sealed interface SleepTimer { data class AtTime(val deadlineMs: Long) : SleepTimer; data object EndOfPage : SleepTimer; data class EndOfChapter(val lastPage: Int) : SleepTimer }`
  - `data class NarrationSnapshot(val status: NarrationStatus = IDLE, val active: NarrationItem? = null, val activeObservedFrame: Long? = null, val skipped: List<SkippedSegment> = emptyList(), val notes: List<NarrationNote> = emptyList(), val speed: Float = 1f, val sleep: SleepTimer? = null, val error: NarrationError? = null)` — `activeObservedFrame`: etkin öğenin değiştiği yoklamadaki baş karesi (senkron testleri bunu ölçer).
  - `data class EngineConfig(val pollMs: Long = 50, val sliceMs: Long = 100, val maxAheadItems: Int = 3, val maxAheadMs: Long = 60_000, val prefetchAheadMs: Long = 30_000, val prefetchLastItems: Int = 3, val maxConsecutiveFailures: Int = 3)`
  - `class NarrationEngine(private val scope: CoroutineScope, private val synth: NarrationSynth, private val sinkFactory: AudioSinkFactory, pages: NarrationPages, voice: NarrationVoice, speed: Float, private val nowMs: () -> Long, private val config: EngineConfig = EngineConfig(), private val onPosition: (pageIndex: Int, segmentId: String) -> Unit = { _, _ -> }, private val chapterEnd: (pageIndex: Int) -> Int? = { null })`
    - `val state: StateFlow<NarrationSnapshot>`; `val readyAudioMs: StateFlow<Long>` (sentezlenmiş ama çalınmamış ses: sırada + çıkışta)
    - `fun start(at: NarrationStart)`, `fun play()`, `fun pause()`, `fun stop()`, `fun release()`
    - `fun nextSentence()`, `fun previousSentence()`, `fun nextPage()`, `fun previousPage()`, `fun seekTo(at: NarrationStart)`
    - `fun setSpeed(speed: Float)`, `fun setVoice(voice: NarrationVoice)`, `fun setPages(pages: NarrationPages)`, `fun setSleepTimer(timer: SleepTimer?)`

Bu görevin kuralları (spec "NarrationEngine"):
- Üç coroutine: sentez işçisi (tek; önde en çok `maxAheadItems` öğe ve `maxAheadMs` ses), yazıcı (öğe PCM'ini `sliceMs` dilimlerle `write`; tampon doluysa `delay(pollMs)`; öğenin ilk karesi yazılmadan hemen önce `timeline.mark(id, yazılanKare)`; başlamış öğe aynı PCM ile biter), yoklayıcı (oynarken her `pollMs`'de **yalnız** `headFrames()` okur; `segmentAt` değişince `active`, `activeObservedFrame` yayar ve `onPosition` çağırır).
- `headFrames()` oynarken yalnız yoklayıcıda çağrılır; `readyAudioMs`, yetersiz besleme ve uyku kararı son okunan değeri kullanır (çıkış durmuşken atlama tabanı için okuma serbesttir). Böylece `PollSteppedClock` her yoklamada tam bir adım ilerler.
- Yetersiz besleme: baş ≥ yazılan ve sırada PCM yok → `BUFFERING`; vurgu son öğede kalır; veri gelince `PLAYING`.
- Duraklat: `sink.pause()`, baş ve tampon korunur, `onPosition`; devam: `sink.play()`.
- Atla/ara: `pause → flush → sentez işini iptal → timeline.reset(sink.headFrames()) → hedeften sıra → ilk PCM hazır olunca play`. Hedef öğe hesaplanırken art arda gelen atlamalar biriktirilir (yalnız son hedef sentezlenir).
- Önceki cümle: etkin öğeden bir önceki öğe (sayfa başındaysa önceki sayfanın son öğesi); ilk öğede kalır ve baştan çalar.
- Hız/ses değişimi: yazılmaya başlamamış PCM ve sürmekte olan sentez atılır, yeni değerle yeniden sentezlenir; çalan öğe eski hızla biter; art arda değişimlerde yalnız sonuncusu sentezlenir. Örnekleme hızı değişirse çıkış boşalınca yeni `sinkFactory.create(rate)` ve `timeline.reset(newSink.headFrames())`.
- TTS hatası: öğe atlanır (`SkippedSegment(SYNTHESIS)`), art arda `maxConsecutiveFailures` → `ERROR(RepeatedSynthesisFailure)` ve dur; başarılı öğe sayacı sıfırlar. `NO_VOICE` → hemen `ERROR(NoVoice(language))`.

- [ ] **Step 1: Failing tests** `NarrationEnginePlaybackTest` (öğe k: `framesFor` ile bilinen uzunluk; sınır karesi `B_k` = önceki öğelerin kare toplamı; `pollFrames = pollMs × rate / 1000`):
  - `highlightChangesExactlyAtFrameBoundaries` — 6 öğe; her değişimde `B_k ≤ activeObservedFrame < B_k + pollFrames` ve değişim sanal zamanı `≤ start + B_k/rate + pollMs`.
  - `highlightIgnoresSynthesisCompletion` — öğe 2'nin sentezi öğe 1 çalarken biter (`delayMs`); öğe 2'ye geçiş yalnız `B_2`'de.
  - `pauseKeepsHeadAndHighlight` — `pause()` sonra 5 s sanal zaman → `headFrames()` ve `active` değişmez; `play()` → kaldığı kareden sürer; `onPosition` duraklatmada çağrılır.
  - `seekFlushesAndRebuildsFromTarget` — `seekTo(item4)` → çıkışa öğe 4'ten önce başka PCM yazılmaz, `timeline.epoch` artar, vurgu öğe 4.
  - `rebaseUsesDeviceHeadNotZero` — `resetHeadOnFlush = false` çıkışla atla → sınırlar yeni tabana göre doğru.
  - `speedChangeDoesNotShiftBoundaries` — öğe 1 çalarken `setSpeed(2f)` → öğe 1 eski uzunlukta biter; öğe 2+ `FakeNarrationSynth` 2× hızla (yarım kare) yeniden sentezlenir (`calls` içinde `(öğe2, 2f)`); sınır testi yeni uzunluklarla geçer.
  - `speedChangesCoalesce` — 50 ms içinde 10 `setSpeed` → öğe 2 için tamamlanan sentez yalnız son hızla; yazılan PCM'in tamamı son hızla.
  - `rapidSkipsLandOnFinalTarget` — 10 ms içinde 5 `nextSentence()` öğe 0'dan → `active` öğe 5; `writes` içinde öğe 1–4 PCM'i yok; tek `flush` sonrası öğe 5'ten başlar.
  - `previousSentenceGoesBackOne`.
  - `underrunShowsBufferingAndKeepsHighlight` — öğe 3 sentezi 5 s gecikir → `BUFFERING`, `active` öğe 2; veri gelince `PLAYING` ve öğe 3'e `B_3`'te geçiş.
  - `longItemChunksShareOneHighlight` — öğe 2 `chunksPerItem = 4` → öğe 2 boyunca tek `active`, tek `mark`.
  - `synthesisFailureSkipsWithNote` — öğe 2 başarısız → `skipped == [SkippedSegment(id2, p, SYNTHESIS)]`, öğe 3 okunur.
  - `threeConsecutiveFailuresStop` → `ERROR(RepeatedSynthesisFailure)`, çıkış duraklatıldı.
  - `noVoiceStopsWithNoVoiceError`.
  - `sampleRateChangeOpensNewSinkAfterDrain` — öğe 3 16000 Hz → ikinci çıkış yaratılır, öğe 2'nin tüm kareleri ilk çıkışta çalınmıştır, öğe 3 vurgusu yeni dönemde doğru.
- [ ] **Step 2: Run** `$S/nar/kt-test.sh …NarrationEnginePlaybackTest <Task 4–6 dosyaları, debug test kaynakları, PcmAudio.kt, saplar>` → FAIL.
- [ ] **Step 3:** Uygula. **Step 4: Run** → `OK`; testi 20 kez art arda koş (`for i in $(seq 20)`), hepsi `OK`.
- [ ] **Step 5:** `$S/ktlint`, minSdk grep.
- [ ] **Step 6: Commit** `feat(narration): playback engine with head-position highlight, seek, speed change and buffering`

### Task 8: `NarrationEngine` — kitap boyunca okuma, ön hazırlık, uyku zamanlayıcısı ve ağır iş kapısı

**Files:**
- Modify: `app/src/main/java/dev/davidv/translator/library/narration/NarrationEngine.kt`
- Create: `app/src/main/java/dev/davidv/translator/library/narration/NarrationWorkGate.kt`
- Modify: `app/src/main/java/dev/davidv/translator/library/translate/HeavyWorkQueue.kt` (`setAdmission`)
- Test: `app/src/test/java/dev/davidv/translator/library/narration/NarrationEngineBookTest.kt` (saf JVM), `app/src/test/java/dev/davidv/translator/library/translate/HeavyWorkQueueTest.kt` (yeni testler), `app/src/test/java/dev/davidv/translator/library/narration/NarrationWorkGateTest.kt`

**Interfaces:**
- Consumes: Task 7 tümü; `HeavyWorkQueue`; `MissingPackException`, `PageExtractionException`, `TranslationFailedException`, `failureReason(e)` (M2 `BookTextViewModel.kt`).
- Produces:
  - `HeavyWorkQueue.fun setAdmission(policy: ((priority: Int) -> Boolean)?)` — iş seçilirken `ticket.admit()` ile birlikte `policy(ticket.priority.current)`; ayarlanınca `reevaluate()`.
  - `class NarrationWorkGate(private val queue: HeavyWorkQueue, private val thresholdMs: Long = 10_000) { fun attach(scope: CoroutineScope, playing: StateFlow<Boolean>, readyAudioMs: StateFlow<Long>): Job }` — politika `p <= PRIORITY_NARRATED_PAGE || !playing || readyAudioMs >= thresholdMs`; eşik geçişinde ve `playing` değişiminde `queue.reevaluate()`; iş iptal edilince `setAdmission(null)`.

Kurallar:
- Sayfa sırası: `start(at)` → `pages.page(at.pageIndex, PRIORITY_NARRATED_PAGE)`; `segmentId` yoksa veya sayfada yoksa sayfanın ilk öğesi. Sayfa bitince sonraki; `Items(empty)` sessizce geçilir; ardışık `NoText` sayfaları tek `NoTextPages(first, last)` notu; kitap sonu → `ENDED`.
- Ön hazırlık (builder-check 6): `readyAudioMs ≤ prefetchAheadMs` **veya** etkin öğe sayfanın son `prefetchLastItems` öğesinden biri olduğunda (önce hangisi olursa) sonraki sayfa `page(p+1, PRIORITY_NARRATED_PAGE)` istenir ve öğeleri sentez sırasına girer; böylece sayfa geçişinde çıkış boşalmaz.
- Sayfa hataları: `MissingPackException` → `ERROR(MissingPack)`; `TranslationFailedException` → `ERROR(TranslationFailed(p))`; `PageExtractionException` → `ERROR(PageUnreadable(p, reason))`; hepsinde o ana dek yazılmış ses biter, sonra durur.
- `nextPage()`/`previousPage()`: hedef sayfanın ilk öğesine ara (Task 7 ara yolu).
- Uyku: `AtTime` → `nowMs() ≥ deadline` olduğu anki etkin öğenin son karesine (sonraki öğenin `mark`'ı) baş ulaşınca `pause()`+`flush()`, durum `PAUSED`, `sleep = null`, `onPosition` sonraki öğeyle (devamda yarım cümle tekrarlanmaz). `EndOfPage` → ayarlandığı andaki sayfanın son öğesi bitince; `EndOfChapter(lastPage)` → `pageIndex ≤ lastPage` olan son öğe bitince. Sonraki öğenin sesi en çok bir yoklama aralığı duyulabilir.
- `setPages` (kaynak değişimi): etkin öğe biter; sonraki öğe yeni kaynaktan etkin öğenin sayfasında `index`'i daha büyük ilk öğedir.

- [ ] **Step 1: Failing tests** `NarrationEngineBookTest` (çok sayfalı sahte `NarrationPages`, sayfa başına ayarlanabilir gecikme ve hata):
  - `readsAcrossPagesWithoutUnderrun` — 3 sayfa × 4 öğe, sayfa metni gecikmesi 2 s, öğe ~3 s → durum hiç `BUFFERING` olmaz; sayfa sınırlarında çıkışa sessizlik dışında boşluk yazılmaz.
  - `prefetchStartsInLastThreeItems` — `readyAudioMs` yüksekken etkin öğe sondan üçüncü olunca `page(p+1, 1)` çağrılır, öncesinde çağrılmaz.
  - `prefetchStartsWhenReadyAudioLow` — sayfada 10 uzun öğe, `readyAudioMs ≤ 30 s` olunca son 3'ten önce istenir.
  - `consecutiveEmptyPagesGiveOneNote` — sayfa 2–4 `NoText` → `notes == [NoTextPages(2, 4)]`, okuma sayfa 5'ten sürer.
  - `startsFromSavedSegmentOrPageStart` — `NarrationStart(3, "p3:s2")` → ilk `active` `p3:s2`; `NarrationStart(3, "p3:s99")` → sayfa 3 ilk öğe.
  - `nextAndPreviousPageJump`.
  - `translationFailureStopsAfterCurrentAudio`, `missingPackStopsWithMissingPack`, `unreadablePageStopsWithReason`.
  - `endOfBookEnds`.
  - `sleepTimerStopsAtSentenceEnd` — deadline öğe 2'nin ortasında → durma anındaki baş `∈ [B_3, B_3 + pollFrames]`, `status == PAUSED`, `onPosition` son çağrısı öğe 3.
  - `sleepEndOfPageAndEndOfChapter` — `EndOfPage` sayfa 1'de → sayfa 1'in son öğesinden sonra durur; `EndOfChapter(2)` → sayfa 2'nin son öğesinden sonra.
  - `sourceChangeContinuesWithNextItemOfNewSource`.
  - `positionReportedOnEveryItemChangeAndPause` — `onPosition` çağrı listesi = öğe sırası + duraklatma.
- [ ] **Step 2: Failing tests** `HeavyWorkQueueTest`: `admissionPolicyHoldsLowPriorityJobs` (politika `p < 2` → öncelik 3 iş bekler, öncelik 1 iş çalışır), `policyClearedReleasesWaitingJobs`, `policyComposesWithTicketAdmit`. `NarrationWorkGateTest`: `visiblePageWaitsWhileNarrationBufferLow` (`playing = true`, `ready = 4000` → öncelik 2 bekler), `releasesWhenBufferRefills` (`ready = 12000` → başlar), `narrationAndNarratedPageAlwaysAdmitted`, `pausedNarrationAdmitsEverything`, `detachClearsPolicy`.
- [ ] **Step 3: Run** `$S/nar/kt-test.sh` (üç sınıf) → FAIL. **Step 4:** Uygula. **Step 5: Run** → `OK`; `NarrationEngineBookTest` 20 kez `OK`.
- [ ] **Step 6:** `$S/ktlint`, minSdk grep.
- [ ] **Step 7: Commit** `feat(narration): whole-book narration with page prefetch, sleep timer and heavy-work admission gate`

### Task 9: `NarrationSession` — kitap bağlama, ayarlar, konum ve sürdürme

**Files:**
- Create: `app/src/main/java/dev/davidv/translator/library/narration/NarrationSession.kt` (`NarrationHost`, `NarrationUiState`, `NarrationSession`)
- Create: `app/src/main/java/dev/davidv/translator/library/narration/NarrationPreferences.kt`
- Create: `app/src/main/java/dev/davidv/translator/library/narration/NarrationResume.kt`
- Modify: `app/src/main/java/dev/davidv/translator/library/data/BookTextDaos.kt` (`BookSettingsDao.setNarrationVoice`, `setReadMode`)
- Modify: `app/src/main/java/dev/davidv/translator/library/data/LibraryEntities.kt` (`ReadingPositionEntity.segmentId` belgesi: anlatımın son cümlesi)
- Modify: `app/src/main/java/dev/davidv/translator/library/LibraryRepository.kt` (`saveNarrationPosition`)
- Modify: `app/src/main/java/dev/davidv/translator/TranslatorApplication.kt` (`lateinit var narration: NarrationSession`, `@VisibleForTesting var narrationSynthOverride: NarrationSynth?`, `var narrationSinkOverride: AudioSinkFactory?`)
- Test: `app/src/test/java/dev/davidv/translator/library/narration/NarrationSessionTest.kt` (Robolectric, in-memory DB, `FakeBookEngine`, `FakeNarrationSynth`, `VirtualClockAudioSink`), `NarrationResumeTest.kt` (saf JVM)

**Interfaces:**
- Consumes: Task 3 `BookTextServices.chapterIndex`; Task 4 `NarrationScript`, `NarrationSourceResolver`, `ReadMode`, `NarrationStart`, `segmentPage`; Task 6 `ResolvedVoice`, `SpeechService.resolveVoice`, `NarrationSynth`; Task 7–8 `NarrationEngine`, `NarrationSnapshot`, `SleepTimer`, `NarrationWorkGate`; `BookTextServices.access(bookId)`, `bookLanguage`, `LibraryRepository.addDeleteListener`, `position`, `book`.
- Produces:
  - `fun resumePoint(position: ReadingPositionEntity?): NarrationStart` — kayıt yoksa `(0, null)`; `segmentPage(segmentId) ∈ {pageIndex, pageIndex − 1}` → `(segmentPage, segmentId)`; değilse `(pageIndex, null)`.
  - `LibraryRepository.suspend fun saveNarrationPosition(bookId: String, pageIndex: Int, segmentId: String)` — tek işlem, `pageOffsetFraction` korunur; `SQLiteException` loglanır.
  - `BookSettingsDao`: `@Query("UPDATE book_settings SET voiceName = :voiceName, speechSpeed = :speed WHERE bookId = :bookId") suspend fun setNarrationVoice(bookId: String, voiceName: String?, speed: Float?): Int`; `@Query("UPDATE book_settings SET readMode = :mode WHERE bookId = :bookId") suspend fun setReadMode(bookId: String, mode: String): Int` (satır yoksa önce `insertIfAbsent`).
  - `class NarrationPreferences(context: Context) { var autoPageTurn: Boolean /* varsayılan true */; var lastBookId: String? }` (`SharedPreferences` `"okumahane_narration"`).
  - `data class NarrationUiState(val bookId: String? = null, val bookTitle: String? = null, val readMode: ReadMode = ReadMode.TRANSLATION, val voiceLanguage: String? = null, val chapters: Boolean = false, val snapshot: NarrationSnapshot = NarrationSnapshot())`
  - `interface NarrationHost { val state: StateFlow<NarrationUiState>; suspend fun startBook(bookId: String, at: NarrationStart? = null); fun play(); fun pause(); fun stop(); fun nextSentence(); fun previousSentence(); fun nextPage(); fun previousPage(); fun seekTo(at: NarrationStart); fun setSpeed(speed: Float); fun setSleepTimer(choice: SleepChoice?) }`
  - `sealed interface SleepChoice { data class Minutes(val minutes: Int) : SleepChoice; data object EndOfPage : SleepChoice; data object EndOfChapter : SleepChoice }` — `Minutes` yalnız 15, 30, 45, 60.
  - `class NarrationSession(private val bookText: BookTextServices, private val library: LibraryRepository, private val settingsDao: BookSettingsDao, private val speech: SpeechService, private val hasVoice: (language: String) -> Boolean, private val synth: () -> NarrationSynth, private val sinkFactory: () -> AudioSinkFactory, private val prefs: NarrationPreferences, private val scope: CoroutineScope, private val nowMs: () -> Long = SystemClock::elapsedRealtime) : NarrationHost` ek olarak: `suspend fun setReadMode(mode: ReadMode)`, `suspend fun setVoice(override: VoiceOverride?, speed: Float, bookOnly: Boolean)`, `fun lastBook(): Pair<String, NarrationStart>?`.

Kurallar: `startBook` başka kitap çalıyorsa önce onu durdurur. Dil `bookText.bookLanguage(id)`; `code == null` → motor kurulmaz, `state = NarrationUiState(bookId, title, voiceLanguage = null)` (`status == IDLE`, hata yok); Task 13 bunu "Kitap dili" iletişimine bağlar. `MissingPackException` (OCR paketi yok, dil çözülemedi) → `ERROR(MissingPack(OCR, null))`. Okuma modu `book_settings.readMode`; ses dili `NarrationSourceResolver`. `hasVoice(voiceLanguage)` değilse `ERROR(NoVoice(voiceLanguage))` ve motor kurulmaz. Ses: kitabın `voiceName` geçersiz kılması yalnız ses diline ait kurulu bir pakete aitse (`parseVoiceOverride`), hız `speechSpeed ?: genel`; `speech.resolveVoice(voiceLanguage, override, speed)`. `chapterEnd` = `chapterIndex.lastPageOfChapter`. Konum: `onPosition` → `scope.launch(NonCancellable) { saveNarrationPosition }` (geciktirme yok) ve `prefs.lastBookId`. `NarrationWorkGate` motorla birlikte bağlanır, durdurmada çözülür. Kitap silinirse (`addDeleteListener`) o kitabın anlatımı durur, `state` boş kitaba döner, konum yazılmaz.

- [ ] **Step 1: Failing tests** `NarrationResumeTest`: `noPositionStartsAtZero`, `segmentOnSamePageResumes`, `crossPageSegmentOnPreviousPageResumes` (`pageIndex 4, "p3:s7"` → `(3, "p3:s7")`), `staleSegmentFallsBackToPageStart` (`pageIndex 9, "p3:s7"` → `(9, null)`), `malformedSegmentFallsBack`.
- [ ] **Step 2: Failing tests** `NarrationSessionTest`:
  - `turkishBookNarratesSourceWithTurkishVoice` — `voiceLanguage == "tr"`, motor `PLAYING`, çeviri çağrısı 0.
  - `foreignBookDefaultsToTranslation` — `readMode == TRANSLATION`, `voiceLanguage == "tr"`.
  - `originalModeWithoutSourceVoiceIsNoVoice` — `ORIGINAL`, `hasVoice("en") == false` → `error == NoVoice("en")`.
  - `missingTurkishVoiceIsNoVoice`.
  - `positionWrittenOnEveryItemChange` — 3 öğe sonra DB `segmentId` son öğe, `pageIndex` onun sayfası.
  - `freshSessionResumesFromSavedSegment` — ikinci `NarrationSession` (aynı DB) `startBook(id)` → ilk `active` kayıtlı öğe.
  - `bookVoiceOverridesGlobalOnlyForItsLanguage`.
  - `setVoiceBookOnlyWritesBookSettingsElseGlobal`.
  - `startingOtherBookStopsFirst`.
  - `bookDeletedWhileNarratingStopsCleanly` — çalarken `library.delete(id)` → `state.bookId == null`, `status == IDLE`, istisna yok, `reading_positions`'ta satır yok.
  - `workGateAttachedWhilePlaying` — çalarken `ready` düşükken öncelik 3 iş bekler; `stop()` sonrası başlar.
- [ ] **Step 3: Run** `NarrationResumeTest` `$S/nar/kt-test.sh` ile → FAIL; **Step 4:** Uygula; **Run** → `OK`. Robolectric testi CI'da (Task 15).
- [ ] **Step 5:** `TranslatorApplication.initializeServices` içinde `narration` kurulur: `synth = { narrationSynthOverride ?: CatalogNarrationSynth({ catalogRepository.catalog.value }, bookText.heavyWork, { settingsManager.settings.value.ttsReadUrlsAndHashtags }, ::memoryLow, { bookEngine.releaseOcr() }) }`, `sinkFactory = { narrationSinkOverride ?: AudioSinkFactory { AudioTrackSink(it) } }`, `hasVoice = { catalogRepository.catalog.value.hasTtsVoices(it) }`; `memoryLow` = `ActivityManager.MemoryInfo().lowMemory`.
- [ ] **Step 6:** `$S/ktlint`, minSdk grep.
- [ ] **Step 7: Commit** `feat(narration): app-wide narration session with book settings, immediate position saving and resume`

### Task 10: Ses odağı ve `BECOMING_NOISY`

**Files:**
- Create: `app/src/main/java/dev/davidv/translator/library/narration/focus/FocusPolicy.kt`
- Create: `app/src/main/java/dev/davidv/translator/library/narration/focus/NarrationAudioFocus.kt`
- Create: `app/src/main/java/dev/davidv/translator/library/narration/focus/BecomingNoisyReceiver.kt`
- Test: `app/src/test/java/dev/davidv/translator/library/narration/focus/FocusPolicyTest.kt` (saf JVM), `NarrationAudioFocusTest.kt` (Robolectric)

**Interfaces:**
- Produces (`…narration.focus`):
  - `enum class FocusAction { NONE, PAUSE, RESUME }`
  - `class FocusPolicy { fun onUserPlay(); fun onUserPause(); fun onFocusChange(change: Int, playing: Boolean): FocusAction }` — `AUDIOFOCUS_LOSS` → `PAUSE`, devam beklenmez; `LOSS_TRANSIENT` ve `LOSS_TRANSIENT_CAN_DUCK` (duck'ta duraklat) → `PAUSE`, yalnız `playing` idiyse devam beklenir; `GAIN` → devam bekleniyorsa `RESUME`, değilse `NONE`; `onUserPause` bekleyen devamı siler.
  - `class NarrationAudioFocus(audioManager: AudioManager, handler: Handler, private val onAction: (FocusAction) -> Unit) { fun request(): Boolean; fun abandon() }` — API ≥ 26: `AudioFocusRequest.Builder(AUDIOFOCUS_GAIN).setAudioAttributes(USAGE_MEDIA + CONTENT_TYPE_SPEECH).setWillPauseWhenDucked(true).setOnAudioFocusChangeListener(…, handler)`; altında `requestAudioFocus(listener, STREAM_MUSIC, AUDIOFOCUS_GAIN)` (mevcut `SpeechAudioFocus.Legacy` deseni).
  - `class BecomingNoisyReceiver(private val context: Context, private val onNoisy: () -> Unit) { fun setActive(playing: Boolean) }` — yalnız çalarken `ACTION_AUDIO_BECOMING_NOISY` kayıtlı.

- [ ] **Step 1: Failing tests** `FocusPolicyTest`: `permanentLossPausesWithoutResume`, `transientLossPausesAndResumesOnGain`, `duckLossPausesAndResumes`, `transientLossWhilePausedDoesNotResume`, `userPauseDuringTransientLossCancelsResume`, `gainWithoutLossDoesNothing`.
- [ ] **Step 2: Failing tests** `NarrationAudioFocusTest` (Robolectric): `requestUsesGainWithPauseWhenDucked` (`ShadowAudioManager.lastAudioFocusRequest`: `focusGain == AUDIOFOCUS_GAIN`, `willPauseWhenDucked()`, `USAGE_MEDIA`, `CONTENT_TYPE_SPEECH`), `@Config(sdk = [25]) legacyRequestUsesStreamMusic`, `noisyPausesOnlyWhileRegistered` (çalarken yayın → `onNoisy` 1; `setActive(false)` sonrası yayın → 0, alıcı kayıtlı değil).
- [ ] **Step 3: Run** `FocusPolicyTest` yerelde → FAIL; **Step 4:** Uygula; **Run** → `OK`.
- [ ] **Step 5:** `$S/ktlint`, minSdk grep (API 26 çağrıları koşullu).
- [ ] **Step 6: Commit** `feat(narration): audio focus with pause-and-resume on calls and pause on headphone unplug`

### Task 11: Media3 — `NarrationPlayer`, `NarrationService`, `NarrationRemote`

**Files:**
- Modify: `gradle/libs.versions.toml` (`media3`, `androidx-media3-session`, `androidx-media3-common`), `app/build.gradle.kts` (bağımlılıklar)
- Create: `app/src/main/java/dev/davidv/translator/library/narration/media/NarrationCommands.kt`
- Create: `app/src/main/java/dev/davidv/translator/library/narration/media/NarrationPlayer.kt`
- Create: `app/src/main/java/dev/davidv/translator/library/narration/media/NarrationService.kt`
- Create: `app/src/main/java/dev/davidv/translator/library/narration/media/NarrationRemote.kt`
- Modify: `app/src/main/AndroidManifest.xml` (`FOREGROUND_SERVICE_MEDIA_PLAYBACK`; `NarrationService` `exported="true"`, `foregroundServiceType="mediaPlayback"`, `androidx.media3.session.MediaSessionService` eylemi; `androidx.media3.session.MediaButtonReceiver` + `MEDIA_BUTTON`)
- Modify: `strings.xml` (en/tr)
- Test: `app/src/test/java/dev/davidv/translator/library/narration/media/NarrationPlayerTest.kt`, `NarrationServiceTest.kt` (Robolectric)

**Interfaces:**
- Consumes: Task 9 `NarrationHost`, `NarrationUiState`, `NarrationStart`, `SleepChoice`, `NarrationPreferences.lastBookId`, `NarrationSession.lastBook`; Task 10 `NarrationAudioFocus`, `FocusPolicy`, `BecomingNoisyReceiver`.
- Produces (`…narration.media`):
  - `object NarrationCommands { const val PREVIOUS_PAGE = "dev.aliemree.okumahane.narration.PREVIOUS_PAGE"; const val NEXT_PAGE = "…NEXT_PAGE"; const val START = "…START"; const val SEEK = "…SEEK"; const val SLEEP = "…SLEEP"; const val KEY_BOOK_ID = "bookId"; const val KEY_PAGE = "pageIndex"; const val KEY_SEGMENT = "segmentId"; const val KEY_SLEEP_KIND = "sleepKind" /* "minutes"|"page"|"chapter"|"off" */; const val KEY_SLEEP_MINUTES = "minutes"; val all: List<SessionCommand> }`
  - `class NarrationPlayer(looper: Looper, private val host: NarrationHost, private val pageLabel: (Int) -> String, private val focus: NarrationAudioFocus, private val policy: FocusPolicy, private val noisy: BecomingNoisyReceiver) : SimpleBasePlayer(looper)` — `getState()`: `IDLE → STATE_IDLE`; `PREPARING`, `BUFFERING → STATE_BUFFERING`; `PLAYING → STATE_READY, playWhenReady = true`; `PAUSED → STATE_READY, playWhenReady = false`; `ENDED → STATE_ENDED`; `ERROR → STATE_IDLE` + `PlaybackException(ERROR_CODE_UNSPECIFIED)`. Tek medya öğesi: `mediaId = bookId`, başlık = kitap adı, sanatçı/alt başlık = `pageLabel(activePage + 1)`, `durationUs = C.TIME_UNSET`, `isSeekable = false`. Komutlar: `PLAY_PAUSE, STOP, SEEK_TO_NEXT, SEEK_TO_PREVIOUS, SET_SPEED_AND_PITCH, GET_CURRENT_MEDIA_ITEM, GET_METADATA, GET_TIMELINE`. `handleSeek(…, COMMAND_SEEK_TO_NEXT)` → `host.nextSentence()`, `…PREVIOUS` → `previousSentence()`; `handleSetPlaybackParameters` → `host.setSpeed(speed.coerceIn(0.5f, 2f))`; `handleSetPlayWhenReady(true)` → `focus.request()` başarılıysa `policy.onUserPlay(); host.play()`; `false` → `policy.onUserPause(); host.pause()`; odak eylemleri `PAUSE`/`RESUME` host'a; `noisy.setActive(status == PLAYING)`; `host.state` değişince `invalidateState()`.
  - `class NarrationService : MediaSessionService` — `onCreate`: `NarrationPlayer(mainLooper, app.narration, …)`, `MediaSession.Builder(this, player).setCallback(callback)`; bildirim düğmeleri önceki/sonraki sayfa `CommandButton` (`setMediaButtonPreferences` veya sürümdeki karşılığı). Geri çağrı: `onConnect` özel komutları ekler; `onCustomCommand` → `PREVIOUS_PAGE/NEXT_PAGE/START/SEEK/SLEEP` host'a; `onPlaybackResumption` → `app.narration.lastBook()` ile `MediaItemsWithStartPosition` (öğe kimliği kitap) ve oynatma o kitabı kayıtlı cümleden başlatır. Oynatma durunca Media3 ön plandan çıkar; boşta (`!PLAYING`) 10 dk sonra `pauseAllPlayersAndStopSelf()`/`stopSelf()`; `onTaskRemoved` çalmıyorsa durur; `onDestroy` oturum + oyuncu bırakılır.
  - `class NarrationRemote(context: Context) { suspend fun controller(): MediaController; suspend fun start(bookId: String, at: NarrationStart?); suspend fun seek(at: NarrationStart); suspend fun sleep(choice: SleepChoice?); suspend fun previousPage(); suspend fun nextPage(); fun release() }` — `SessionToken(context, ComponentName(context, NarrationService::class.java))`.

Media3 sürümü: uygulama anında en son kararlı 1.x; AAR `minSdk ≤ 23` ve `compileSdk 36` ile `checkFullDebugAarMetadata` geçer; seçilen sürüm ve `CommandButton` API'si DECISIONS'a. Ek bağımlılık (Guava `ListenableFuture`) yalnız Media3'ün getirdiği.

Metinler:

| key | en | tr |
|---|---|---|
| `narration_notification_page` | Page %1$d | Sayfa %1$d |
| `narration_previous_page` | Previous page | Önceki sayfa |
| `narration_next_page` | Next page | Sonraki sayfa |
| `narration_channel_name` | Narration | Seslendirme |

- [ ] **Step 1: Failing tests** `NarrationPlayerTest` (Robolectric, sahte `NarrationHost` `MutableStateFlow` ile): `stateMapsEngineStatus` (tablo: yedi durum → beklenen `playbackState`/`playWhenReady`/`playerError`), `metadataShowsBookTitleAndPage` (`activePage = 3` → `"Sayfa 4"`, `duration == C.TIME_UNSET`, `!isCurrentMediaItemSeekable`), `seekToNextIsNextSentence`, `seekToPreviousIsPreviousSentence`, `speedMapsAndClamps` (`setPlaybackSpeed(2.5f)` → `host.setSpeed(2f)`), `playRequestsFocusFirst` (odak reddedilirse `host.play()` çağrılmaz), `transientLossPausesAndResumes`, `noisyRegisteredOnlyWhilePlaying`, `availableCommandsIncludeNextPreviousAndSpeed`.
- [ ] **Step 2: Failing tests** `NarrationServiceTest` (Robolectric `ServiceController`): `sessionHasPageButtonsAndCustomCommands`, `customCommandsReachHost` (`NEXT_PAGE`, `START` (bundle) → host çağrıları), `idleTimeoutStopsService` (duraklatılmış, `ShadowLooper.idleFor(10 dk)` → servis durdu), `playbackResumptionReturnsLastBook` (`lastBookId = "b1"` → öğe `mediaId == "b1"`).
- [ ] **Step 3:** Uygula; manifest ve metinler.
- [ ] **Step 4:** `$S/ktlint`, minSdk grep.
- [ ] **Step 5: Commit** `feat(narration): Media3 session service with notification, lock screen, headset buttons and resumption`

### Task 12: Ses ayarları sayfası, okuma kaynağı ve eksik ses paketi

**Files:**
- Create: `app/src/main/java/dev/davidv/translator/library/narration/ui/VoiceTraits.kt`
- Create: `app/src/main/java/dev/davidv/translator/library/narration/ui/VoiceSettingsModel.kt`
- Create: `app/src/main/java/dev/davidv/translator/library/narration/ui/VoiceSettingsSheet.kt`
- Create: `app/src/main/java/dev/davidv/translator/library/narration/ui/MissingVoiceDialog.kt`
- Modify: `app/src/main/java/dev/davidv/translator/ui/screens/SettingsScreen.kt` ("Seslendirme" satırı → sayfa, genel kip)
- Modify: `strings.xml` (en/tr; `values/strings.xml`'e ayrıca `translatable="false"` `voice_preview_sample_tr`)
- Test: `app/src/test/java/dev/davidv/translator/library/narration/ui/VoiceSettingsModelTest.kt` (Robolectric), `app/src/androidTest/java/dev/davidv/translator/library/narration/VoiceSettingsSheetTest.kt`

**Interfaces:**
- Consumes: Task 6 `ResolvedVoice`, `SpeechService.installedTtsVoices/resolveVoice`, `encodeVoiceOverride`; Task 9 `NarrationSession.setVoice/setReadMode/pause`, `NarrationUiState`; `PcmAudioPlayer`; `LanguageCatalog.hasTtsVoices`, `defaultTtsPackIdForLanguage`, `sizeBytesForFeature(lang, Feature.TTS)`; `DownloadManager.enqueue(DownloadRequest.Tts(language, packId))`.
- Produces (`…narration.ui`):
  - `enum class VoiceGender { FEMALE, MALE }`; `object VoiceTraits { fun gender(packId: String, voiceName: String): VoiceGender?; fun licenseRes(packId: String): Int? }` — cinsiyet yalnız model kartında yazıyorsa (Piper `MODEL_CARD`, düz UA ile `huggingface.co/rhasspy/piper-voices/.../MODEL_CARD`); yazmıyorsa tabloya girmez; `tts-piper-tr-tr-dfki-medium` lisansı `R.string.voice_license_dfki`.
  - `data class VoiceOptionUi(val packId: String, val voiceName: String, val displayName: String, val gender: VoiceGender?, val licenseRes: Int?)`
  - `data class VoiceSheetState(val bookId: String?, val voices: List<VoiceOptionUi>, val selected: VoiceOptionUi?, val speed: Float, val bookOnly: Boolean, val readMode: ReadMode?, val originalAvailable: Boolean, val sourceLanguage: String?, val previewing: Boolean)` — `readMode == null` Türkçe kitapta ve genel kipte (seçim gösterilmez).
  - `class VoiceSettingsModel(private val bookId: String?, …) { val state: StateFlow<VoiceSheetState>; fun select(option: VoiceOptionUi); fun setSpeed(speed: Float); fun setBookOnly(value: Boolean); fun setReadMode(mode: ReadMode); fun preview(); fun stopPreview() }` — hız 0,5–2,0, 0,1 adıma yuvarlanır; `preview()` önce `narration.pause()`, sonra seçili ses/hızla `voice_preview_sample_tr` metnini normalleştirip sentezler ve `PcmAudioPlayer` ile çalar (builder-check 7: farklı paket önizlemesi anlatımı duraklatır; tek model yuvası).
  - `@Composable fun VoiceSettingsSheet(state: VoiceSheetState, onSelect: (VoiceOptionUi) -> Unit, onSpeed: (Float) -> Unit, onBookOnly: (Boolean) -> Unit, onReadMode: (ReadMode) -> Unit, onPreview: () -> Unit, onDownloadSourceVoice: () -> Unit, onDismiss: () -> Unit)` — `ModalBottomSheet`; etiketler `"voice-sheet"`, `"voice-option-$voiceName"`, `"voice-preview"`, `"voice-speed"`, `"voice-book-only"`, `"read-mode-TRANSLATION"`, `"read-mode-ORIGINAL"`, `"voice-license"`.
  - `@Composable fun MissingVoiceDialog(languageName: String, sizeBytes: Long, licenseRes: Int?, onDownload: () -> Unit, onDismiss: () -> Unit)` — etiket `"missing-voice-dialog"`, `"missing-voice-download"`.

Metinler:

| key | en | tr |
|---|---|---|
| `voice_settings_title` | Voice | Ses |
| `voice_preview` | Listen | Dinle |
| `voice_speed` | Speed: %1$s× | Hız: %1$s× |
| `voice_book_only` | Only for this book | Yalnız bu kitap için |
| `voice_gender_female` | Female voice | Kadın sesi |
| `voice_gender_male` | Male voice | Erkek sesi |
| `voice_license_dfki` | CC BY-NC-SA 4.0 — personal, non-commercial use | CC BY-NC-SA 4.0 — kişisel, ticari olmayan kullanım |
| `narration_source_translation` | Read translation | Çeviriyi oku |
| `narration_source_original` | Read original | Orijinali oku |
| `narration_source_no_voice` | No voice for this language — download | Bu dil için ses yok — indir |
| `missing_voice_title` | Voice pack needed | Ses paketi gerekli |
| `missing_voice_body` | Download the %1$s voice pack (%2$s)? | %1$s ses paketi (%2$s) indirilsin mi? |
| `missing_voice_download` | Download | İndir |
| `settings_narration` | Narration | Seslendirme |
| `voice_preview_sample_tr` (yalnız `values`, çevrilmez) | Dr. Ayşe, 29 Ekim 1923'te II. kitabın %75'ini okudu. | — |

- [ ] **Step 1: Failing tests** `VoiceSettingsModelTest`: `listsInstalledVoicesWithLicenseAndOnlyKnownGender` (dfki → `licenseRes != null`, `gender` yalnız tabloda varsa), `speedRoundedToTenthAndClamped` (`1.234f → 1.2f`, `2.6f → 2.0f`), `bookOnlyWritesBookSettings`, `globalWritesSettingsManager`, `readModeHiddenForTurkishBook`, `originalDisabledWithoutSourceVoice`, `previewPausesNarrationFirst`.
- [ ] **Step 2: Failing tests** `VoiceSettingsSheetTest`: `showsVoicesSpeedAndLicense`, `originalOptionWithoutVoiceOpensDownload`, `largeFontKeepsControlsReachable` (`fontScale = 2f`, tüm etiketler görünür ve dokunma alanı ≥ 48 dp), `missingVoiceDialogShowsSizeAndDownloads`.
- [ ] **Step 3:** Uygula; dfki `MODEL_CARD` cinsiyet bilgisini (düz UA) kontrol et; yoksa tabloya girdi ekleme ve DECISIONS'a yaz.
- [ ] **Step 4:** `$S/ktlint`, minSdk grep.
- [ ] **Step 5: Commit** `feat(narration): voice settings sheet with preview, speed, per-book choice, read source and voice download prompt`

### Task 13: Okuyucu — `NarrationBar`, iki panel vurgusu, takip ve otomatik sayfa

**Files:**
- Create: `app/src/main/java/dev/davidv/translator/library/reader/FollowController.kt`
- Create: `app/src/main/java/dev/davidv/translator/library/narration/ui/NarrationBar.kt`
- Modify: `app/src/main/java/dev/davidv/translator/library/reader/ReaderScreen.kt` (çubuk, vurgu birleştirme, takip, iletişimler)
- Modify: `app/src/main/java/dev/davidv/translator/library/reader/ZoomableDocument.kt` (`onUserScroll: () -> Unit = {}`)
- Modify: `app/src/main/java/dev/davidv/translator/library/reader/TranslationPane.kt` (`narratedId: String? = null`, `follow: Boolean = false`, `onUserScroll: () -> Unit = {}`)
- Modify: `strings.xml` (en/tr)
- Test: `app/src/test/java/dev/davidv/translator/library/reader/FollowControllerTest.kt` (saf JVM)
- Test: `app/src/androidTest/java/dev/davidv/translator/library/narration/ReaderNarrationTest.kt`

**Interfaces:**
- Consumes: Task 9 `NarrationSession.state`, `NarrationPreferences.autoPageTurn`; Task 11 `NarrationRemote`; Task 12 `VoiceSettingsSheet`, `MissingVoiceDialog`, `VoiceSettingsModel`; M2 `ReaderViewModel.currentPage/requestPage/requestFocus`, `BookTextViewModel.selection/panePage/onReaderPage`, `ReaderLayout`, `TranslationPane`, `ZoomableDocument(highlights, focusRequests)`, `FocusTarget`.
- Produces:
  - `enum class FollowChip { FOLLOW, GO_TO_NARRATED_PAGE }`
  - `data class FollowDecision(val turnToPage: Int?, val scrollToActive: Boolean, val chip: FollowChip?)`
  - `class FollowController(autoPageTurn: Boolean) { val following: StateFlow<Boolean>; fun setAutoPageTurn(value: Boolean); fun onUserInteraction(); fun resume(); fun decide(activePage: Int?, currentPage: Int): FollowDecision }` — kurallar: `activePage == null` → `(null, false, null)`; takip kapalı → `(null, false, FOLLOW)`; takip açık + `autoPageTurn` + `activePage != currentPage` → `(activePage, true, null)`; takip açık + `!autoPageTurn` + farklı sayfa → `(null, false, GO_TO_NARRATED_PAGE)`; aynı sayfa → `(null, true, null)`. `onUserInteraction` takibi kapatır; `resume` açar.
  - `@Composable fun NarrationBar(state: NarrationUiState, chip: FollowChip?, canReadFromSelection: Boolean, chaptersAvailable: Boolean, autoPageTurn: Boolean, onAutoPageTurn: (Boolean) -> Unit, onPlayPause: () -> Unit, onPreviousSentence: () -> Unit, onNextSentence: () -> Unit, onPreviousPage: () -> Unit, onNextPage: () -> Unit, onSpeed: () -> Unit, onVoiceMenu: () -> Unit, onSleep: (SleepChoice?) -> Unit, onChip: () -> Unit, onReadFromSelection: () -> Unit, modifier: Modifier = Modifier)` — dokunma alanları ≥ 48 dp, her düğmenin `contentDescription`'ı; etiketler `"narration-bar"`, `"narration-play"`, `"narration-prev-sentence"`, `"narration-next-sentence"`, `"narration-prev-page"`, `"narration-next-page"`, `"narration-speed"`, `"narration-voice"`, `"narration-sleep"`, `"sleep-15"`, `"sleep-30"`, `"sleep-45"`, `"sleep-60"`, `"sleep-page"`, `"sleep-chapter"` (yalnız `chaptersAvailable`), `"sleep-off"`, `"narration-auto-page"` (ses menüsünde anahtar; `NarrationPreferences.autoPageTurn` + `FollowController.setAutoPageTurn`), `"narration-chip"`, `"narration-read-here"`, `"narration-note"`, `"narration-error"`.
  - Anlatım vurgusu semantiği: `val NarrationActiveKey = SemanticsPropertyKey<Boolean>("NarrationActive")` (`TranslationPane` öğesinde ve test için).

Bağlantılar: Okuyucu yalnız `state.bookId == bu kitap` iken anlatım durumunu kullanır. Sol panel vurgusu: anlatım etkinse `active.spans` (`pageIndex → rects`) seçimin önündedir, yoksa M2 seçimi. Sağ panel: `narratedId = active.segmentId` (sayfa aşan cümle iki panel sayfasında da aynı kimlikle). `FollowController.decide(activePage, currentPage)` her etkin öğe değişiminde: `turnToPage` → `viewModel.requestPage`; `scrollToActive` → sol panelde ilk kutu için `requestFocus(FocusTarget)` (yalnız kutu ekranda değilse; M2 `focusScroll` kuralı) ve sağda `LazyColumn.animateScrollToItem` (öğe tümüyle görünmüyorsa). Kullanıcı sürüklemesi (`NestedScrollSource.UserInput`), yakınlaştırma veya elle sayfa değişimi (çubuk/gösterge/yer imi) → `onUserInteraction`; programla kaydırma takibi kapatmaz. Çip `FOLLOW` → `resume()` ve hemen `decide`; `GO_TO_NARRATED_PAGE` → `requestPage(activePage)`. "Bu cümleden oku" → `remote.start(bookId, NarrationStart(segmentPage(id), id))`. Oynat: kitap dili yoksa M2 "Kitap dili" iletişimi; `error == NoVoice(lang)` → `MissingVoiceDialog` → indirme; indirme bitip `hasTtsVoices(lang)` doğru olunca aynı `NarrationStart` ile `start`. `MissingPack(TRANSLATION)` → panelin mevcut "Paketi indir" yolu; `TranslationFailed` → not + "Yeniden dene" (`start` aynı cümle) + "Orijinali oku" (`setReadMode(ORIGINAL)` + `start`). `notes`/`skipped` çubukta görünür not satırı.

Metinler:

| key | en | tr |
|---|---|---|
| `narration_play` | Read aloud | Sesli oku |
| `narration_pause` | Pause | Duraklat |
| `narration_prev_sentence` | Previous sentence | Önceki cümle |
| `narration_next_sentence` | Next sentence | Sonraki cümle |
| `narration_speed_value` | %1$s× | %1$s× |
| `narration_voice_menu` | Voice and source | Ses ve kaynak |
| `narration_sleep` | Sleep timer | Uyku zamanlayıcısı |
| `narration_sleep_minutes` | %1$d min | %1$d dk |
| `narration_sleep_page` | At end of page | Sayfa sonunda |
| `narration_sleep_chapter` | At end of chapter | Bölüm sonunda |
| `narration_sleep_off` | Off | Kapalı |
| `narration_follow` | Follow | Takip et |
| `narration_go_to_page` | Go to page being read | Okunan sayfaya git |
| `narration_read_here` | Read from this sentence | Bu cümleden oku |
| `narration_note_no_text` | Pages %1$d–%2$d: no text to read | Sayfa %1$d–%2$d: okunacak metin yok |
| `narration_note_no_text_one` | Page %1$d: no text to read | Sayfa %1$d: okunacak metin yok |
| `narration_note_skipped` | %1$d sentences couldn't be read and were skipped | %1$d cümle okunamadı, atlandı |
| `narration_error_translation` | This page couldn't be translated. | Bu sayfa çevrilemedi. |
| `narration_error_repeated` | Narration stopped: several sentences in a row couldn't be read. | Seslendirme durdu: art arda okunamayan cümleler var. |
| `narration_retry` | Retry | Yeniden dene |
| `narration_auto_page` | Turn pages automatically | Sayfaları kendiliğinden çevir |

Sayfa okunamadı hataları M2 `FailureReason` metinlerini kullanır.

- [ ] **Step 1: Failing tests** `FollowControllerTest`: `followingTurnsPageWhenActiveMoves` (`decide(5, 4)` → `FollowDecision(5, true, null)`), `samePageOnlyScrolls`, `userInteractionStopsFollowAndShowsChip`, `resumeRestoresFollowing`, `autoPageTurnOffOffersGoToPage` (`decide(5, 4)` → `(null, false, GO_TO_NARRATED_PAGE)`), `noActiveNoChip`.
- [ ] **Step 2: Run** `$S/nar/kt-test.sh …FollowControllerTest` → FAIL; uygula; → `OK`.
- [ ] **Step 3: Failing tests** `ReaderNarrationTest` (`ForcedSize(DpSize(1005.dp, 628.dp))`, `TestPdfs.textPages` ile 3 sayfalık Türkçe kitap, sayfa 1 sonundaki cümle sayfa 2'ye taşar; `app.narrationSynthOverride = FakeNarrationSynth()`, `app.narrationSinkOverride = VirtualClockAudioSink(…, PollSteppedClock(50))`):
  - `playHighlightsBothPanels` — oynat → `"highlight-0-0"` düğümü var ve sağdaki etkin öğe `NarrationActiveKey == true`.
  - `crossPageSentenceHighlightedOnBothPages` — sayfa aşan cümle etkinken `"highlight-0-…"` ve `"highlight-1-…"` düğümleri; panel sayfası 1 ve 2'de aynı kimlik etkin.
  - `autoPageTurnFollowsNarration` — sayfa 2'nin ilk cümlesi etkin olunca gösterge `"2 / 3"`.
  - `userScrollStopsFollowAndChipResumes` — `"reader-original"` üzerinde `swipeUp` → `"narration-chip"` "Takip et"; sayfa artık kendiliğinden değişmez; çipe dokun → gösterge okunan sayfaya döner.
  - `readFromSelectedSentence` — paneldeki 3. cümleye dokun, `"narration-read-here"` → ilk etkin öğe o kimlik.
  - `rotationDuringNarrationKeepsPlayingAndHighlight` — çalarken `ActivityScenario.recreate()` → `status == PLAYING`, etkin kimlik ilk cümleye dönmedi, vurgu düğümü yine var.
  - `otherBookShowsNoNarrationHighlight` — A kitabı çalarken B okuyucusu açılır → B'de `"highlight-…"` ve `NarrationActiveKey` yok, gösterge kendiliğinden değişmez; B'de oynat → `state.bookId == B`.
  - `missingVoiceShowsDownloadDialog` — sentez `NO_VOICE` → `"missing-voice-dialog"`.
  - `sleepChapterHiddenWithoutOutline`.
  - `barReachableAtLargeFontOnPhone` — `DpSize(400.dp, 800.dp)`, `fontScale = 2f` → oynat ve sonraki cümle görünür, ≥ 48 dp.
- [ ] **Step 4:** Uygula.
- [ ] **Step 5:** `$S/ktlint`, minSdk grep.
- [ ] **Step 6: Commit** `feat(reader): narration bar with two-pane highlight, follow chip and automatic page turning`

### Task 14: Uçtan uca anlatım testleri ve debug ölçüm ekranı

**Files:**
- Create: `app/src/androidTest/java/dev/davidv/translator/library/narration/NarrationSyncInstrumentedTest.kt`
- Create: `app/src/androidTest/java/dev/davidv/translator/library/narration/NarrationServiceInstrumentedTest.kt`
- Create: `app/src/androidTest/java/dev/davidv/translator/library/narration/NarrationRealAudioTest.kt` (yalnız yerel)
- Create: `app/src/debug/java/dev/davidv/translator/library/narration/bench/NarrationBenchActivity.kt`, `app/src/debug/AndroidManifest.xml`
- Modify: `.github/scripts/emulator-instrument.sh` yalnız gerekirse (paket filtresi `dev.davidv.translator.library` zaten kapsar; değişiklik gerekmezse dokunulmaz)

**Interfaces:**
- Consumes: Task 5 `VirtualClockAudioSink`, `PollSteppedClock`, `AudioTrackSink`; Task 6 `FakeNarrationSynth`, `CatalogNarrationSynth`; Task 9 `NarrationSession`; Task 11 `NarrationService`, `NarrationRemote`, `NarrationCommands`; M2 `TestPdfs.textPages`.
- Produces: `NarrationBenchActivity` (debug, dışa açık değil): kurulu Türkçe sesle sabit 20 cümlelik sentetik metni okur ve ekrana/günlüğe yazar: model yükleme süresi (ilk sentez − ikinci sentez farkı), TTFA (tek kısa cümle), RTF (sentez süresi ÷ ses süresi), `Debug.getPss()` farkı, `PowerManager.getCurrentThermalStatus()` (API 29+), sayfa geçişinde yazılmamış ses boşluğu (ms). Aday motorlar (Supertonic 3, Okur, Zerre) bu planın dışındadır (spec: ayrı, isteğe bağlı iz); DECISIONS'a not.

- [ ] **Step 1: Failing tests** `NarrationSyncInstrumentedTest` (`PollSteppedClock(50)` sanal saat; senkron ölçümü `activeObservedFrame` ile):
  - `highlightChangesAtFrameBoundariesThroughService` — `NarrationRemote.start` ile 10 öğe (biri 4 parçalı, biri sayfa sınırında) → her değişimde `B_k ≤ activeObservedFrame < B_k + pollFrames`.
  - `boundariesHoldAfterSpeedChangeAndPauseResume` — öğe 3'te `controller.setPlaybackSpeed(1.5f)`, öğe 5'te `pause()`/`play()` → aynı koşul tüm öğelerde.
- [ ] **Step 2: Failing tests** `NarrationServiceInstrumentedTest`:
  - `controllerPlayPauseNextPrevious` — `MediaController`: `START` → `PLAYING`; `pause()` → `PAUSED` ve 1 s boyunca `headFrames` sabit; `seekToNext()` → sonraki kimlik; `seekToPrevious()` → geri; `setPlaybackSpeed(1.5f)` → `snapshot.speed == 1.5f`.
  - `mediaKeysControlPlayback` — `UiDevice.executeShellCommand("input keyevent KEYCODE_MEDIA_PAUSE")` → `PAUSED`; `KEYCODE_MEDIA_PLAY` → `PLAYING`; `KEYCODE_MEDIA_NEXT` → sonraki cümle.
  - `serviceIsForegroundMediaPlaybackWhilePlaying` — `dumpsys activity services dev.aliemree.okumahane/…NarrationService` çıktısındaki servis kaydında `isForeground=true` ve ön plan türü `mediaPlayback` (`0x00000002`); duraklatınca `isForeground=false`, oturum sürer.
  - (`ACTION_AUDIO_BECOMING_NOISY` korumalı yayındır, uygulama veya kabuk gönderemez; alıcı Task 10 Robolectric testinde, gerçek kulaklık çıkarma cihaz listesinde sınanır.)
  - `positionSurvivesNewSession` — 3 öğe sonra durdur; yeni `NarrationSession` (aynı DB) `startBook(id)` → ilk etkin kimlik son kayıtlı kimlik.
- [ ] **Step 3: Yerel test** `NarrationRealAudioTest`: `assumeTrue(InstrumentationRegistry.getArguments().getString("localAudio") == "true")`; gerçek `AudioTrackSink` + `FakeNarrationSynth` tonları; baş ilerler (2 s'de ≥ 1,5 s kare) ve her değişimde `B_k ≤ activeObservedFrame < B_k + 2 × pollFrames` (gerçek zamanlayıcı; sınır aşılırsa sayılar yazılır, test kırmızı). CI'da atlanır.
- [ ] **Step 4:** Uygula (yalnız test ve debug kodu; üretimde hata çıkarsa sahibi olan görevin dosyasında düzeltilir, o görevin testleri güncellenir).
- [ ] **Step 5:** `$S/ktlint`, minSdk grep.
- [ ] **Step 6: Commit** `test(narration): end-to-end sync, media session and media key tests; debug narration benchmark`

### Task 15: Gönderim, CI, yerel tur ve belgeler

**Files:**
- Modify: `docs/PROGRESS.md`, `docs/DECISIONS.md`, `docs/TEST_PLAN.md`, `docs/ROADMAP.md` (M3/M4 kutuları yalnız kanıtla), `docs/HANDOFF.md`
- Modify (yalnız fark varsa, ayrı commit): `data_sources/piper_voices.json` ve `catalog_tts.py` çıktısı

- [ ] **Step 1:** `git log origin/develop..develop`, `git diff --stat origin/develop`; `git diff origin/develop | grep -iE 'password|BEGIN .*KEY|Test_ceviri|\.wav|\.pcm'` boş; `git diff --stat origin/develop -- app/schemas app/src/main/bindings/Cargo.lock` boş.
- [ ] **Step 2:** `git push origin develop`; `gh run watch <id> --exit-status`. Beklenen: `build` işleri yeşil (`assembleFullDebug testFullDebugUnitTest ktlintCheck detekt detektHardcodedStrings`, release `NewApi` kapısı), `emulator-tests` kapısı yeşil (`dev.davidv.translator.library`: M1 + M2 + M3/M4). Kırmızıda superpowers:systematic-debugging, düzeltme commit'i, yeniden push; test silinmez, atlanmaz, toleransı genişletilmez.
- [ ] **Step 3: Yerel tur (Mac + `tabA9` AVD ses açık: `emulator -avd tabA9 -no-window -gpu swiftshader_indirect`; depoya girmez).** Release APK; Türkçe TTS paketi ve en→tr paketi uygulamanın dil yöneticisinden indirilir. `adb shell am instrument -w -e class dev.davidv.translator.library.narration.NarrationRealAudioTest -e localAudio true dev.aliemree.okumahane.test/androidx.test.runner.AndroidJUnitRunner` → sonuç "yerel". Kitaplar: Druid (tr), Odysseus (tr, şifreli), İlyada (tr, taranmış çift sayfa), blackmagic (en; çeviri ve orijinal), corpus'tan bir RTL ve bir boş sayfalı PDF. Akışlar: oynat, iki panel vurgu, sayfa aşan cümle, otomatik sayfa, kaydır → "Takip et", "Bu cümleden oku", hız değişimi, uyku 15 dk ve "sayfa sonunda", ekran kilidi + `adb shell input keyevent KEYCODE_MEDIA_PLAY_PAUSE`, `adb shell am kill dev.aliemree.okumahane` (arka planda) sonra yeniden açınca aynı cümle, `KEYCODE_MEDIA_PLAY` ile süreç ölüyken sürdürme, `NarrationBenchActivity` ölçümü. Ekran görüntüleri `$S/emu-nar/`.
- [ ] **Step 4: Katalog bakımı.** `data_sources/piper_voices.json` içindeki `tr_TR-dfki-medium` md5'leri yayındaki dosyalarla (düz UA, `huggingface.co/rhasspy/piper-voices` `voices.json`) karşılaştırılır. Fark varsa `catalog_tts.py` ile yenilenir ve uygulamanın indirdiği paket URL'si ile boyutu doğrulanırsa ayrı commit (`chore(catalog): refresh Turkish dfki voice entry`); doğrulanamazsa değişiklik yapılmaz, durum DECISIONS'a.
- [ ] **Step 5:** PROGRESS'e yalnız sayılar ve bağlantılar: CI run bağlantısı ve iş sonuçları; JVM/Robolectric/emülatör test sayıları; normalleştirici durum sayısı ve dayanıklılık sayıları (Task 2 Step 5); senkron testlerinin en büyük `activeObservedFrame − B_k` değeri (CI sanal, yerel gerçek); bench ölçümleri (emülatör; cihaz değil). DECISIONS'a: Media3 sürümü, `autoPageTurn` genel tercih kararı, para birimi + kesme eki muhafazakâr kuralı, iki harfli Roma rakamı kuralı, `PlaybackClockKind` varsayılanı, aday motorların ayrı plana kalması, dfki model kartı cinsiyet sonucu. TEST_PLAN'a Galaxy Tab A9 M3/M4 kontrol listesi (her madde **bekliyor**): en az 5 ana dil konuşucusuyla dinleme ve normalleştirici örnek listesi; duraklama doğallığı; vurgu-ses uyumu hoparlör ve Bluetooth (> 150 ms ise `TIMESTAMP` saati); TTFA ≤ 400 ms, RTF, PSS (okuma + çeviri birlikte), sayfa geçişi boşluğu < 300 ms; 30 dk ısı ve pil; 60 dk uyku zamanlayıcısı; kilit ekranı, bildirim, Bluetooth düğmeleri, sesli arama kesintisi, kulaklık çıkarma, süreç öldürme sonrası devam.
- [ ] **Step 6: Commit** `docs: M3/M4 evidence, decisions and tablet checklist` ve push; CI yeniden yeşil.

---

## Self-review notları
- Spec kapsamı: Hedef 1 → T1–T2; 2 → T12; 3 → T12 (lisans), T9 (varsayılan çözüm); 4 → T4, T9, T12; 5 → T14 (yalnız dfki temel ölçümü; adaylar ayrı plan); 6 → T11; 7 → T10–T11; 8 → T7; 9 → T5, T7; 10 → T7; 11 → T13; 12 → T4 (`spans`), T13; 13 → T9; 14 → T3, T8, T13; 15 → T7; 16 → T7–T8, T13; 17 → T7, T9, T12–T13. Ağır iş kuyruğu → T6, T8; Media3 katmanı → T11; genelleme (taranmış, RTL, boş sayfa, uzun cümle) → T4, T7, T8, T15. Test bölümü: JVM → T1–T8, T10, T13; Robolectric → T5, T9–T12; enstrümantasyon → T12–T14; yerel → T14–T15; cihaz listesi → T15.
- Spec ile çelişkilerin çözümü (builder-check bağlayıcıdır):
  1. Spec "kitaba özel sütunlar `narrationVoice`, `narrationSpeed`, `narrationSource`, `autoPageTurn` + göç" ↔ builder-check 4 (v2 sütunları, v3 yok): v2'deki `voiceName`, `speechSpeed`, `readMode` kullanılır; `autoPageTurn` kitaba özel değil, genel `NarrationPreferences` tercihidir; şema değişmez.
  2. Spec "`NarrationSynth` gerçek uygulaması `SpeechService` planlayıcı + sentez" ↔ builder-check 5: `CatalogNarrationSynth` `catalog.planSpeechChunks`/`synthesizeSpeechPcm`'i açık ses ve hızla doğrudan çağırır; `SpeechService` yalnız ortak ses/hız çözümünü (`resolveSpeechVoice`) paylaşır, davranışı değişmez.
  3. Spec "ön hazırlık son 3 öğede" ↔ builder-check 6: "önde ≤ 30 s ses **veya** son 3 cümle, hangisi önce"; sentez önü (≤ 3 öğe, ≤ 60 s) ayrı bir sınırdır.
  4. Spec "`Segmenter` sıra sayısı değişikliği ve `extractorVersion` artışı" ve "`HeavyWorkQueue`'yu uygulama düzeyine taşı": M2'de (A1, A3) yapıldı; bu planda iş yok.
  5. Spec Roma kuralı (tek bağlamlar) ↔ spec önizleme örneği "II. kitabın": iki ve daha çok harfli geçerli Roma rakamı `.` + herhangi bir kelimeden önce de sıra sayısıdır; tek harfler yalnız spec bağlamlarında.
  6. Spec "aday motor kıyası `TtsBenchActivity`": isteğe bağlı iz ve M3 bitiş ölçütü değil; bu plan yalnız dfki temel ölçümünü yapan `NarrationBenchActivity`'yi kurar, adaylar ayrı plan.
- Bilinçli inceltmeler: para birimi kesme ekli ise yalnız sayı okunur (muhafazakâr); CI senkron testinde saat her yoklamada sabit adım ilerler (`PollSteppedClock`), böylece "sınır + 1 yoklama" ölçütü emülatör yükünden bağımsız ve kesin; gerçek zaman ölçümü yerel `NarrationRealAudioTest`'tedir.
- Tür tutarlılığı: `NarrationStart`, `NarrationItem`, `PageScript`, `NarrationPages` (T4) → T7–T9; `NarrationSnapshot`, `SleepTimer`, `NarrationError` (T7) → T8–T13; `SleepChoice`, `NarrationHost`, `NarrationUiState` (T9) → T11–T13; `AudioSinkFactory`, `VirtualClockAudioSink`, `PollSteppedClock` (T5) → T7, T9, T13–T14; `FakeNarrationSynth` (T6) → T7–T9, T13–T14.
