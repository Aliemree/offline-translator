# Osmanlıca modülü: tasarım

Durum: taslak, kullanıcı onayı bekliyor (2026-12-24). Kısa ad: **OS** kilometre taşı.
Kaynaklar: `docs/BACKLOG-osmanlica-elyazisi-tarama.md` (§1, §4–§10), Osmanlıca teknoloji araştırma notu (2026-12-23, ajan çalışma alanı), tarama ve el yazısı tasarımı (`2026-12-23-scanner-handwriting-design.md`) ve planı, kaynak kod (develop, a8dabab).

Bağlayıcı kullanıcı kararları:
1. Çevrimdışı önce gelir. Ücretsiz ve açık kaynak. Ücretli API yok.
2. Osmanlıca → günümüz Türkçesi: çevrimdışı sözlük + sadeleştirme. Kendi küçük modelimiz daha sonra gelir.
3. Osmanlıca el yazısı: yalnız Rika. Deneysel. Kullanıcı açarsa çalışır.
4. Paketler fork'un GitHub Release sayfasında durur. İlk yüklemeden önce kullanıcıya sorulur.
5. OCR/HTR ölçümü yalnız sentetik veya kamu malı veriyle yapılır. Kişisel belge asla kullanılmaz.
6. Sıra: Tarama + el yazısı (sürüyor) → Osmanlıca → M5–M7.
7. Her özellik gerçek kullanıcı gibi denenir. Ekran görüntüleri `~/OkumaHane-ekranlar/` altına. CER/WER dürüst raporlanır.
8. Kilometre taşı sonunda tek push.

M5–M7'ye ait olanlar burada yapılmaz: AIDL kapatma, upstream eklerini Ayarlar > Gelişmiş altına alma, açılış ekranı (kitaplık + Devam + hızlı eylemler), içindekiler/bölüm gezintisi. Bu tasarım onlara yalnız ek yer bırakır (bölüm "M5–M7 ilişkisi").

---

## 1. Amaç

Kullanıcı Osmanlıca bir kitabı, PDF'i veya kâğıt sayfayı açar. Uygulama metni üç ayrı katmanda gösterir:
- **Orijinal**: Arap harfli Osmanlıca metin, sağdan sola.
- **Latin harfli**: aynı metnin harf harf aktarımı.
- **Günümüz Türkçesi**: eski kelimelerin bugünkü karşılıkları ile sadeleştirilmiş taslak.

Her katman ayrı görünür. Kullanıcı istediği katmanı seçer. Günümüz Türkçesi Türkçe sesle okunur. Okunan cümle sayfada vurgulanır.

Neden: Osmanlıca metin bugün çoğu okur için kapalıdır. Çevrimiçi araçlar belgeyi sunucuya gönderir veya ücretlidir. Uygulama bunu cihazda, ücretsiz ve dürüst biçimde yapmalıdır.

## 2. Hedefler

1. Dil kodu `ota` (yazı `Arab`). Kitaplıkta "Osmanlıca" adıyla görünür.
2. Otomatik algılama: Osmanlıca metni Arapça, Farsça ve Urduca metinden ayırır. Kullanıcı her zaman elle değiştirebilir.
3. Dijital (metin katmanlı) Osmanlıca PDF okuma: sunum biçimi harfleri katlanır, metin kalite kapısından geçer. Kapıyı geçemeyen sayfa OCR'a gider.
4. Taranmış matbu Osmanlıca (Nesih) OCR: önce mevcut Arapça tanıyıcı, ölçümde daha iyi çıkarsa ince ayarlı Osmanlıca paket.
5. Latin harfe aktarım: sözlük + ek çözümleme + kurallar. Belirsiz kelimede seçenekler görünür.
6. Günümüz Türkçesi: kelime sadeleştirme taslağı. Kelimeye dokununca anlam kartı açılır.
7. Kelime düzeyinde güven işareti. Her katmanda kullanıcı düzeltmesi. Düzeltmeler yalnız cihazda kalır.
8. Kamera ve galeri girişi: mevcut tarayıcı oturumu kullanılır. Hibrit PDF'in görünmez katmanında orijinal metin durur.
9. Seslendirme: Günümüz Türkçesi (veya Latin harfli) katman Türkçe sesle okunur. Cümle vurgusu orijinal sayfada da çalışır.
10. Rika el yazısı: deneysel, isteğe bağlı, her satır "kontrol et" işaretli.
11. Telefon ve tablet; dikey ve yatay; RTL içerik doğru görünür.

## 3. Hedef dışı

- Divani, Talik ve Siyakat tanıma. Açık veri ve model yok. Arayüz bunu açıkça söyler.
- Nesih el yazması (yazma eser) tanıma. 3B üstü model gerekir; 4 GB cihazda olmaz.
- Cihazda büyük dil modeli ile akıcı çeviri (0,8B–4B). Bellek ve uydurma riski yüksek.
- Çevrimiçi Osmanlıca hizmeti. Bu modül ağ çağrısı eklemez (yalnız paket indirme).
- Akademik transkripsiyon (İA/IJMES: ḳ ḥ ṣ ʿ ā). v1 sade Latin üretir. Sözlük akademik biçimi de saklar; mod ileride açılabilir.
- Canlı kamera üstü Osmanlıca çeviri. Yalnız tarayıcı (çek → işle → oku).
- Arapça ayet ve Farsça beyitlerin aktarımı veya çevirisi. İşaretlenir, orijinal gösterilir.
- Cihazda model eğitimi.
- Kendi küçük sadeleştirme modelimiz (Marian tiny). Ayrı karar ve ayrı tasarım; bu taşta yalnız ek yeri vardır.

## 4. Anti-hedefler

- Güvenilmez tanımayı güvenilir gibi sunmak. Otomatik metnin yanında her zaman "otomatik, hata olabilir" notu ve işaret sayısı durur.
- Üç aşamayı tek çıktıda karıştırmak. OCR, aktarım ve sadeleştirme ayrı katmandır. Her biri ayrı görünür, ayrı düzeltilir.
- Günümüz Türkçesi katmanını orijinale ulaşılamayan biçimde göstermek. Orijinal her zaman tek dokunuşla görünür.
- Sözlükte olmayan kelimeye uydurma anlam yazmak. Anlam yoksa "sözlükte yok" yazar.
- Düşük güvenli kelimeyi sessizce atmak.
- NC (ticari olmayan) veya lisanssız veriyle eğitilmiş ağırlık göndermek.
- Kişisel belgeyi ölçüm setine, depoya veya ağa koymak.
- 4 GB cihazda bellek taşması; arayüz donması; iptal edilemeyen iş.
- Çalışan Türkçe/İngilizce okuma, çeviri, tarama ve anlatım yollarını bozmak veya yeniden yazmak.

## 5. Kısıtlar

- `minSdk 23`, `targetSdk 36`. Hedef cihaz Galaxy Tab A9 (Helio G99, 4 GB). Telefonlar da desteklenir.
- Yeni çıkarım motoru yok. Mevcut MNN (PP-OCR), MuPDF, `fst` (tarama planındaki sözcük listesi) kullanılır. Rika deneyi için MNN-LLM gerekir; uygunluğu O6'da ayrıca ölçülür.
- Rust değişikliği yalnız `app/src/main/bindings` içinde. translator-rs fork'lanmaz.
- Upstream katalog (`index_v7.json`, upstream sunucusundan güncellenir) değiştirilmez. `ota` ve Osmanlıca paketleri uygulamaya ait listede durur. Tarama planındaki "OkumaHane paketleri" deseni kullanılır (`TurkishWordListPack`).
- APK büyümesi: ABI başına ≤ 150 KB (Rust motoru + kurallar + algılama ipuçları + arayüz). Sözlük ve modeller pakettir.
- Paket bütünlüğü: her dosya `pack_digests.json` ile SHA-256 doğrulanır (tarama T0).
- Tek ağır iş kuyruğu (`HeavyWorkQueue`) ve tek TTS yuvası kuralı korunur.
- Room şeması bugün v3 (tarama). Osmanlıca v3→v4 elle göç ekler.

## 6. Kod gerçekleri (develop, doğrulandı)

| Alan | Durum | Sonuç |
|---|---|---|
| Arapça OCR paketi | `index_v7.json`: `ocr-ppocr-arabic` = `arabic_PP-OCRv5_mobile_rec_infer_int8.mnn` (2.178.136 B) + `arabic_PP-OCRv5_keys.txt` (2.369 B). `ar` ve `fa` bu pakete bağlı. Anahtar kümesi ڭ, پ, چ, ژ, گ, ۋ dahil tüm Osmanlıca harfleri kapsar (araştırma notu). | Yeni karakter kümesi gerekmez. İnce ayarlı model aynı anahtar dosyasıyla çalışır. |
| OCR girişi | `book_ocr.rs::ocr_page_lines(…, language_code)` dili `recognizer_script_for_language` ile katalogdan çözer. `latin_v5_engine` katalog dışı model yolu ile motor kurar. | `ota` katalogda yok. Osmanlıca için `latin_v5_engine` benzeri bir `ota_engine(models)` kurulur (`PpocrScript::Arabic`). |
| Harf güveni | Tarama planı (Task 14): `detect_only_image` + `dewarp_strips` + `recognize_strip_firings` → `StripChar { ch, score, at }`. Satır kapısı yok. | Osmanlıca tanıyıcı bu yolu kullanır: kelime güveni elde edilir. |
| PDF metni | `book_extract.rs`: `PRESERVE_LIGATURES | PRESERVE_WHITESPACE | ACCURATE_BBOXES | PRESERVE_IMAGES`. Arapça katlama yok. MuPDF 1.28 RTL koşularını mantıksal sıraya çevirir (araştırma, kaynak satırı). | Katlama ve kalite kapısı Kotlin metin hattında eklenir. |
| Metin temizleme | `TextNormalizer`: `java.text.Bidi` ile mantıksal sıra, RTL kümelerde eksik boşluk sezgisi, `expandLigatures` (harf kenarlarını korur). | Lam-elif ve sunum biçimi katlaması aynı kenar koruma kuralıyla eklenir. |
| Dil kodu | `LanguageCodes.canonical/toCatalog`: katalog biçimi. | `ota` olduğu gibi geçer. Uygulamaya ait dil kümesi katalog kümesine eklenir. |
| Kitap dili | `BookLanguageResolver(detect, catalog)`: ön ve gövde sayfaları oylar. CLD2 Osmanlıcayı bilmez (fa/ar/ur der). | `detect` sarmalanır: Arap harfli sonuçta Osmanlıca sınıflandırıcı çalışır. |
| Panel | `TranslationPane`: özgün metin `TextDirection.Content` ile, çeviri `TextDirection.Ltr` ile çizilir. `ViewMode { ORIGINAL, PANE, BOTH }`. | RTL içerik zaten doğru yönde. Panele katman seçici eklenir. |
| Anlatım | `NarrationSourceResolver.resolve(language, readMode)`: `ReadMode { TRANSLATION, ORIGINAL }`. Türkçe değilse ve çeviri açıksa Türkçeye çevirip okur. `NarrationItem.spans` kaynak cümlenin kutularıdır. | `ota` için yeni dal: metin Osmanlıca katmanlarından gelir, ses `tr`. Vurgu kaynak cümlenin kutularını kullanır. |
| Katalog | Uygulama katalogu `offline-translator.davidv.dev/index_v7.json`'dan günceller. Paketlerde özet yok; T0 `pack_digests.json` ekler. | Osmanlıca paketleri uygulamaya ait listede, fork Release'te, özet tablosunda. |
| Room v3 | `books(origin, originMeta, textRevision)`, `book_settings(sourceLanguage, translate, viewMode, voiceName, speechSpeed, readMode)`, `page_texts`, `segment_translations(…, pair, modelVersion)`, `scan_sessions`, `scan_pages`, `user_words`, `corrections`. | v4: Osmanlıca düzeltme ve kullanıcı sözlüğü tabloları, `book_settings.layer`. |
| Tarayıcı | `PageRecognizer { id, version, availability(), recognize() }`; `RecognizedPage` satırlarında `direction` (LTR/RTL) ve `script`; görünmez katmanda RTL kelime görsel sırayla yazılır, T2'de Arapça gidiş-dönüş testi var. | Osmanlıca üçüncü tanıyıcı olarak takılır. Hat, depolama ve PDF yazıcı değişmez. |

Doğrulanacak (kodda görülmedi): `bidi_reorder_rtl_line` (translator-core `ocr.rs`) public mi; algılayıcının `unclip` oranı dışarıdan ayarlanabilir mi; mevcut MNN derlemesinde LLM modülü var mı. Her biri ilgili aşamanın ilk adımıdır. Public değilse küçük bir eşdeğer bindings içinde yazılır.

## 7. Yaklaşımlar

### A. Seçilen: mevcut yığın + bindings'te deterministik Osmanlıca motoru
- OCR: mevcut PP-OCR (Arapça v5), sonra aynı mimaride ince ayarlı Osmanlıca paket.
- Aktarım: Rust'ta sözlük + ek çözümleme + harf kuralları. Mikro saniye düzeyinde. Aynı girdi her zaman aynı çıktıyı verir.
- Sadeleştirme: sözlükten kelime karşılıkları ve anlam kartı. Uydurma yok.
- Neden: 4 GB'ta rahat çalışır. APK büyümez. Lisans temiz. Her katman ölçülebilir ve açıklanabilir. Hata nerede olursa olsun kullanıcı orijinale döner.
- Bedel: Günümüz Türkçesi akıcı değildir. Sözdizimi aynı kalır. Bu yüzden "taslak" etiketi taşır.

### B. Elendi: tek büyük görü-dil modeli (sayfa → Latin → Türkçe)
Ottoman-Print-OCR-Qwen4B ve Ota-Translate-Qwen3.5-4B: 4B, int4'te ≈ 2,6 GB, 4 GB cihazda bellek taşar. Lisans CC-BY-NC-4.0. Aşamalar ayrı görünmez. Uydurma riski yüksek.

### C. Elendi: Tesseract `ara`/`fas`
`ota` traineddata yok. Ölçülen karakter doğruluğu ≈ %75–77 (CER ≈ %23–25). İkinci OCR yığını ve yeni yerel kütüphane ekler.

### D. Ertelendi: küçük seq2seq aktarım/sadeleştirme (Marian tiny, slimt)
Mevcut Bergamot/slimt çalışma zamanında çalışabilir (≈ 15–20 MB). Paralel veri yok. Kullanıcı kararı: önce sözlük, kendi küçük model sonra. Ek yeri: `segment_translations` (`pair = "ota_latn>tr"`).

## 8. Mimari

```
Giriş ─┬─ Dijital PDF ──► MuPDF metni ─► Arapça katlama ─► Kalite kapısı ──┐
       ├─ Taranmış PDF ─► sayfa görüntüsü ─────────────────────────────────┤
       └─ Kamera/galeri ► Tarayıcı oturumu (mevcut hat) ─► işlenmiş sayfa ─┤
                                                                           ▼
                                 Osmanlıca tanıyıcı (PP-OCR Arapça/ota, şerit yolu, harf güveni)
                                                                           ▼
                         Katman 1: ORİJİNAL (PageText, mantıksal sıra, kelime güveni)
                                                                           ▼
                     Belirteçleme + anahtar normalleştirme (kef/ye, hareke, tatvil, ZWNJ)
                                                                           ▼
                Katman 2: LATİN HARFLİ (sözlük → ek çözümleme → harf kuralı; seçenekler)
                                                                           ▼
          Katman 3: GÜNÜMÜZ TÜRKÇESİ (sadeleştirme sözlüğü; anlam kartı; "taslak")
                                                                           ▼
             Panel (katman seçici) · Alt alta görünüm · Anlatım (tr ses) · Vurgu
```

Kotlin paketi `dev.davidv.translator.library.ottoman`. Rust modülü `bindings/src/ota/`: `normalize.rs`, `detect.rs`, `ocr.rs`, `lexicon.rs`, `translit.rs`, `simplify.rs`. Cargo özelliği `ota` (varsayılan açık).

Katman 2 ve 3 deterministiktir ve hızlıdır (sayfa başı < 20 ms, tahmin). Bu yüzden önbelleğe yazılmaz. Sayfa metni + paket sürümü + kullanıcı düzeltmeleri her seferinde aynı sonucu verir. Bellekte sayfa başı LRU önbellek tutulur. Kalıcı olan yalnız kullanıcı düzeltmeleridir.

### 8.1 Dil kodu ve algılama
- `ota` uygulamaya ait dil listesindedir (`AppLanguages.OTTOMAN = "ota"`, ad "Osmanlıca", yazı `Arab`). `BookLanguageResolver`'a verilen `catalog()` kümesi bu kodu da içerir.
- İki düzeyli algılayıcı (Rust `ota/detect.rs`):
  1. **Yazı**: harflerin ≥ %60'ı Arap bloğundaysa ikinci düzey çalışır.
  2. **Dil, kural sezgisi** (kodda, ≈ 3 KB, paketsiz çalışır): normalleştirilmiş belirteçlerde ipucu sayımı.
     - Osmanlıca ipuçları: `لر`, `لری`, `لرك`, `ده`, `دن`, `ایله`, `ایچون`, `ایدی`, `ایدر`, `اولوب`, `اولان`, `دیو`, `بر`, `بو`, `شو`; `ڭ`; `-مق`/`-مك` mastar sonu.
     - Farsça: `را`, `است`, `می‌` öneki, ZWNJ ile ekler.
     - Arapça: `ال` yoğunluğu, `الذي`/`التي`, `ة` yoğunluğu.
     - Karar: 100 kelimede Osmanlıca ipucu ≥ 3 ve Osmanlıca puan > Farsça + Arapça puan → `ota`.
  3. **Küçük n-gram modeli** (paket içinde, < 0,5 MB, 1–4 harf n-gram Naive Bayes): kural sezgisi kararsız kaldığında çalışır.
- Bağlantı: `BookLanguageResolver`'a verilen `detect` sarmalanır: CLD2 `fa`/`ar`/`ur` derse veya metin Arap harfliyse sonuç Osmanlıca algılayıcıya sorulur. Mevcut oylama kuralları (ön + gövde, çoğunluk) aynen geçerlidir.
- Kısa satırda algılama güvenilmez. Bu yüzden kitap düzeyinde karar verilir. Kullanıcı "Kaynak dil" seçiminden "Osmanlıca"yı elle seçebilir; seçim `book_settings.sourceLanguage` içinde saklanır (mevcut).
- Bölüm düzeyi: Osmanlıca kitap içindeki Arapça/Farsça alıntı cümleleri aynı sınıflandırıcıyla işaretlenir (`quote = AR | FA`). Bu cümleler aktarılmaz; panelde "Arapça alıntı — aktarılmadı" notu ile orijinal gösterilir.
- Tarayıcıda çekilen Osmanlıca oturumda dil girişte seçildiği için algılama gerekmez.

### 8.2 Dijital Osmanlıca PDF
1. MuPDF çıkarımı değişmez (`book_extract.rs`).
2. **Arapça katlama** (`TextNormalizer`, yalnız Arap harfli satırlarda): U+FB50–U+FDFF ve U+FE70–U+FEFF sunum biçimleri temel harfe çevrilir. Lam-elif bağları (U+FEF5–U+FEFC) iki harfe açılır; harf kenarı `expandLigatures` kuralıyla bölünür. Böylece vurgu kutuları bozulmaz.
3. **Kalite kapısı** (`OttomanTextGate`, yalnız `ota` kitapta, sayfa başına):
   - Arap bloğu harf payı ≥ %70,
   - Özel kullanım alanı (PUA) ve U+FFFD payı ≤ %2,
   - Sözlük paketi kuruluysa sözlük isabet oranı ≥ %40.
   - Geçemezse sayfa "metin katmanı güvenilmez" sayılır ve OCR'a gider. Panelde not çıkar: "Bu sayfanın metin katmanı bozuk. Sayfa görüntüden okundu." Kullanıcı "Metin katmanını kullan" ile geri dönebilir; seçim kitap için saklanır (`book_settings.layer` JSON içinde `trustTextLayer`).
4. Kütüphane PDF'lerindeki görünmez OCR katmanı (Internet Archive vb.) aynı kapıdan geçer. Kullanıcı her sayfada "Yeniden tanı" diyebilir.
5. Karışık satırlar (Osmanlıca + Latin/Fransızca): `java.text.Bidi` yolu bugün de çalışır; regresyon testi eklenir.
6. Kapı eşikleri O0 ölçümünde ayarlanır. `page_texts.extractorVersion` artırılır; eski önbellek geçersiz olur.

### 8.3 Matbu Nesih OCR
- **Tanıyıcı**: `OttomanPrintedRecognizer` (Kotlin) → `ota/ocr.rs::recognize_ottoman_page(models, image, options, cancel)`.
- Hat: `detect_only_image(Still)` → kutular dikeyde %15 genişletilir (nokta, hareke ve ی/ن kuyrukları kırpılmasın) → `dewarp_strips` → satır başına `recognize_strip_firings(PpocrScript::Arabic)` → görsel sıradan mantıksal sıraya çevrim → kelimeler boşluktan bölünür.
- Model seçimi:
  1. İnce ayarlı `okumahane-ota-rec` paketi kuruluysa o.
  2. Değilse upstream `ocr-ppocr-arabic` paketi (2,18 MB; özet tablosuna eklenir).
  3. İkisi de yoksa `NeedsPack`. Arayüz boyutu gösterir.
- **Kelime güveni**: kelimedeki en düşük harf puanı. Harf aralığı satır medyanının 2,5 katını aşarsa (düşmüş harf olabilir) kelime CHECK olur (tarama kuralıyla aynı). Sözlük isabeti +0,10, ıska −0,10. Başlangıç eşikleri: OK ≥ 0,80; CHECK 0,45–0,80; UNREADABLE < 0,45. Eşikler ölçüm setinde "işaretsiz kelimelerin ≥ %95'i doğru" hedefine göre ayarlanır.
- Sonuç iki yere gider:
  - Kitap okuyucu: `PageText` (mevcut OCR yolu gibi) + kelime güvenleri. `page_texts.json` yeni isteğe bağlı alan `wordLevels` taşır; eski okuyucu bunu yok sayar.
  - Tarayıcı: `RecognizedPage` (`direction = RTL`, `script = "Arab"`, `recognizer_id = "ottoman-print"`).
- İnce ayarlı paket ancak ölçüm kapısını geçerse gönderilir (bölüm 11).

### 8.4 Latin harfe aktarım motoru
**Girdi**: Orijinal katmanın bir cümlesi (mantıksal sıra) + kelime güvenleri.
**Çıktı**: belirteç listesi. Her belirteç:
```
OtaToken {
  index, srcStart, srcEnd        // orijinal cümlede UTF-16 aralığı
  form                           // anahtar biçimi (normalleştirilmiş)
  latin: [Candidate]             // en çok 4 seçenek, puan sıralı
  chosen                         // seçilen aday (kullanıcı düzeltmesi önce gelir)
  source: LEXICON | MORPH | RULE | USER | QUOTE | NUMBER | PUNCT
  level: OK | CHECK | GUESS      // GUESS = harf kuralıyla tahmin
  ocrLevel: OK | CHECK | UNREADABLE
}
Candidate { text, score, stem?, suffixes?, lexId? }
```

**Adımlar** (Rust `ota/translit.rs`):
1. **Anahtar normalleştirme** (yalnız arama için; görünen metin değişmez): `ك`/`ک` → `ک`; `ي`/`ى`/`ی` → `ی`; harekeler ve tatvil (ـ) silinir; ZWNJ/ZWJ silinir; Fars rakamları ↔ Arap rakamları tek biçime.
2. **Kullanıcı sözlüğü**: biçim `ota_user_lexicon` içindeyse o seçilir (`USER`, OK).
3. **Tam kelime sözlükte**: adaylar sıklık sırasıyla (`LEXICON`). Tek aday → OK. Birden çok aday ve fark küçük → CHECK, seçenekler görünür.
4. **Ek çözümleme** (`MORPH`): en uzun sözlük kökü + sağdan ek zinciri. Ek tablosu pakettedir (örnek: `لر` → -lar/-ler, `ده` → -da/-de, `دن` → -dan/-den, `لری` → -ları/-leri, `ك` → -ın/-in/-un/-ün). Ünlü uyumu kökün Latin biçimindeki son ünlüden seçilir. Kök Arapça/Farsça ise uyum istisnaları sözlükteki işaretten gelir (`kalın`/`ince` zorlaması; ör. saat → saatler, hayal → hayaller; istisna sözlükte işaretli).
5. **İzafet**: iki ardışık Arapça/Farsça kökenli ad ve ilkinin sonunda yazılmayan kesre: aday "-ı/-i" ekli ve eksiz üretilir; izafet eklenmişse CHECK. Sözlükte kalıplaşmış tamlama (`devlet-i aliyye`) varsa tam eşleşme önce gelir.
6. **Harf kuralı** (`RULE`, son çare): ünsüz tablosu (ب b/p, ت t, ث s, ج c, چ ç, ح h, خ h, د d, ذ z, ر r, ز z, ژ j, س s, ش ş, ص s, ض z, ط t, ظ z, ع ', غ ğ/g, ف f, ق k, ک k/g/ğ/n, گ g, ڭ n, ل l, م m, ن n, و v/o/ö/u/ü, ه h/a/e, ی y/ı/i). Yazılmayan ünlüler uyumla tahmin edilir. Sonuç her zaman GUESS işaretlidir ve panelde "?" taşır.
7. **Sayı ve noktalama**: Arap/Fars rakamları Latin rakama; `،` → `,`, `؛` → `;`, `؟` → `?`, `۔` → `.`.
8. **Alıntı**: cümle `quote` işaretliyse aktarılmaz (`QUOTE`).
9. OCR düzeyi UNREADABLE olan kelime aktarılmaz; Latin katmanda "[okunamadı]" yer tutucusu durur. Uydurma yapılmaz.

**Hedef yazım**: sade Latin (ç ş ğ ı ö ü). Anlamı değiştiren yerde düzeltme işareti (kâtib, hâl, âlem). Akademik biçim sözlükte ayrı alan olarak saklanır; v1'de gösterilmez.

### 8.5 Sözlük paketi: biçim, kaynak, lisans, üretim
**Paket** `okumahane-ota-lex-v1` (tahmin 4–10 MB, sıkıştırılmış):
```
ota_lex_v1/
  manifest.json      sürüm, kaynak listesi + lisans + commit/özet, üretim tarihi, kayıt sayıları
  forms.fst          fst::Map: anahtar biçim → kayıt kümesi başlangıcı
  records.bin        kayıt dizisi (uzunluk önekli, küçük ikili):
                     latin[] (sade), latinScholarly?, origin(AR|FA|TR|MIX), harmony(KALIN|İNCE|?),
                     pos?, freq (u16), modern[] (sadeleştirme karşılıkları), gloss (kısa anlam),
                     sourceIds[] (manifest'teki kaynak sırası)
  suffixes.tsv       ek tablosu: Arap yazımı, Latin biçimleri, uyum sınıfı, sıra kısıtı
  phrases.fst        kalıplaşmış tamlama ve deyimler → kayıt
  langid.bin         1–4 harf n-gram modeli (ota/fa/ar/ur)
  LICENSES/          her kaynağın lisans metni + atıf
```
Okuma: `fst` kütüphanesi (tarama planı E2'de bindings'e girer). Dosya bir kez belleğe okunur; açık tutulan bellek ≤ 15 MB.

**Kaynaklar** (yalnız ticari kullanıma açık lisans veya kamu malı):

| Kaynak | İçerik | Lisans | Kullanım | Durum |
|---|---|---|---|---|
| `TurkOpenDataOrg/Ottoman2Turkish_dictionary` (HF) | Osmanlıca kelime → anlam çiftleri | Apache-2.0 (araştırma notu) | Sadeleştirme ve anlam tohumu | Lisans dosyası yeniden doğrulanacak |
| LATOC (Zenodo 19445113) | 13,2 M kelime Latin harfli Osmanlıca metin | CC-BY-4.0 | Latin baş kelime listesi ve sıklık; ek istatistiği | Atıf zorunlu |
| Redhouse, *A Turkish and English Lexicon* (1890) | Arap harfli madde + okunuş + İngilizce anlam | Kamu malı (yayın 1890, yazar ö. 1892) | Arap yazım ↔ Latin okunuş çiftlerinin ana kaynağı | Tarama kaynağının (IA/HathiTrust) kullanım koşulu doğrulanacak |
| Şemseddin Sâmi, *Kâmûs-ı Türkî* (1899–1901, özgün baskı) | Arap harfli madde + Osmanlıca tanım | Kamu malı (yazar ö. 1904) | Köken işareti, anlam, sadeleştirme | Yalnız özgün baskı. Modern Latin baskılar telifli, kullanılmaz |
| Ahmed Vefik Paşa, *Lehçe-i Osmânî* (1876) | Türkçe kökenli kelimeler | Kamu malı | Türkçe kök ve uyum bilgisi | Tarama kaynağı doğrulanacak |
| Kendi kurallarımız (ek tablosu, harf tablosu) | — | GPL-3.0 (bizim) | — | — |
| `Anadilorg/Anadil_Ottoman_Wordlist` | Kelime listesi | Belirsiz | Lisans netleşene kadar kullanılmaz | — |
| Vikisözlük Osmanlıca maddeleri | Yazım + okunuş | CC-BY-SA | Kullanıcı kararına bağlı (açık soru 2) | Kullanılmıyor |

Kullanılmaz: Kubbealtı ve diğer ticari sözlükler, osmanlica.com, OTC/HisTR/OTA-BOUN (CC BY-NC-ND), tüm `enesyila` NC verileri, Kotek37 setleri (yanlış yön, NC/lisanssız).

**Üretim** (`tools/ota/`, Mac/CI, çıktı depoya girmez, pakete girer):
1. Kamu malı sözlük taramaları indirilir (kaynak URL ve SHA-256 manifest'e yazılır).
2. Sayfalar kendi OCR'ımızla okunur: Arap harfli sütun Osmanlıca tanıyıcı ile, Latin/İngilizce sütun Latin v5 ile. Madde ayrıştırıcı baş kelime, okunuş ve anlamı ayırır.
3. Elle doğrulama: rastgele %5 örnek gözle kontrol edilir; madde hata oranı manifest'e yazılır. Doğrulanmamış madde `freq` düşük ve "doğrulanmadı" bitiyle girer.
4. Redhouse akademik okunuşu sade Latin'e mekanik çevrilir (ḳ→k, ā→a/â kuralı).
5. LATOC sıklığı Latin biçimlere eklenir. Arap yazımı olmayan LATOC kelimesi tek başına girmez (yalnız sıklık kanıtı).
6. Sadeleştirme karşılıkları: Ottoman2Turkish + Kâmûs tanımlarından kısa karşılık. Bir kelimeye en çok 3 karşılık. Karşılık seçimi kuralı belgelenir.
7. Derleme betiği kararlıdır: aynı girdi → aynı bayt. Paket özeti `pack_digests.json`'a yazılır.
8. Üçüncü taraf betik çalıştırılmaz; yalnız veri dosyaları kullanılır.

Gerçekçi not: Kamu malı sözlüklerin OCR'ı ve ayrıştırılması bu modülün en uzun işidir. İlk sürüm 20–40 bin madde hedefler. 126 bin maddelik akademik sistemlerin doğruluğuna ilk sürümde ulaşılmaz. Sayılar ölçülür ve dürüstçe yazılır.

### 8.6 Günümüz Türkçesi katmanı (sadeleştirme)
- v1 = **kelime sadeleştirme**: Latin katmanın her belirteci için kayıtta `modern[0]` varsa ve kayıt "güvenli değiştirme" işaretliyse kelime değiştirilir. Değilse Latin biçim kalır.
- Ekler korunur: kök değişince ek, yeni kökün ünlü uyumuna göre yeniden üretilir (ör. "kütübhâneler" → "kitaplıklar"). Ek üretimi başarısızsa değiştirme yapılmaz.
- İzafet zincirleri ve kalıplaşmış tamlamalar `phrases.fst`'ten gelir ("hükûmet-i seniyye" → "Osmanlı hükümeti"). Eşleşme yoksa dokunulmaz.
- Sözdizimi değiştirilmez. Akıcı çeviri iddiası yoktur.
- Her cümle başında küçük etiket: "Taslak · sözcük sadeleştirme". Değiştirilen kelimenin altı noktalı çizgilidir.
- **Anlam kartı**: herhangi bir katmanda kelimeye dokununca alt sayfa açılır:
```
┌ ‏کتبخانه‏ ────────────────────────────── ✕ ┐
│ Latin harfli: kütübhâne                     │
│ Günümüz: kitaplık, kütüphane                │
│ Köken: Arapça + Farsça                      │
│ Anlam: Kitapların saklandığı yer.           │
│ Kaynak: Kâmûs-ı Türkî (1901)                │
│ [Okunuşu düzelt] [Karşılığı değiştir]       │
└─────────────────────────────────────────────┘
```
- Sözlükte olmayan kelimede kart "Sözlükte yok" der. Anlam uydurulmaz.
- Kendi küçük modelimiz geldiğinde (ayrı tasarım) çıktısı aynı katmanda "Taslak · model" etiketiyle gösterilir ve `segment_translations` (`pair = "ota_latn>tr"`) içinde önbelleğe alınır.

### 8.7 Güven işareti ve kullanıcı düzeltmesi
Üç katmanın her biri kendi işaretini taşır. İşaretler birbirine karışmaz:

| Katman | İşaret | Anlam |
|---|---|---|
| Orijinal | sarı alt çizgi (CHECK), kırmızı kesik çerçeve (UNREADABLE) | OCR emin değil |
| Latin harfli | "?" üst simge (GUESS), iki nokta (seçenek var, CHECK) | Okunuş tahmin veya belirsiz |
| Günümüz | noktalı alt çizgi | Kelime değiştirildi; dokununca kaynak görünür |

- Renk tek başına anlam taşımaz: simge + TalkBack etiketi ("kontrol et", "okunuş tahmini", "sadeleştirildi").
- Sayfa özeti panelin üstünde: "Otomatik tanıma · 12 kelime kontrol bekliyor · 5 okunuş tahmini".
- **Düzeltme türleri**:
  1. Orijinal kelime (OCR hatası): satır içi düzenleme. Kayıt `ota_fixes(layer = ORIG)`. Latin ve Günümüz katmanı hemen yeniden üretilir.
  2. Latin okunuş: seçenek şeridinden seçim veya serbest yazım. "Her yerde böyle oku" seçilirse `ota_user_lexicon` içine; değilse yalnız bu yer (`ota_fixes(layer = LATN)`).
  3. Günümüz karşılığı: "Karşılığı değiştir". Aynı iki seçenek.
- Düzeltme hiçbir zaman otomatik uygulanmaz. Öneri her zaman kullanıcı onayı ister.
- Düzeltmeler cihazda kalır, yedeğe girmez, Ayarlar'dan silinir. Ağa gitmez.
- Bağlantı: düzeltme kaydı (sayfa, karakter başlangıcı, kaynak kelime) taşır. Sayfa yeniden tanınırsa yalnız kaynak kelimesi hâlâ aynı olan düzeltmeler uygulanır. Uygulanamayanların sayısı gösterilir: "3 düzeltme yeni metne uymadı."

### 8.8 Kamera ve galeri (tarayıcı ek yeri)
- Tarayıcı girişinde "Belge / El yazısı" seçiminin yanında "Dil: Türkçe / Osmanlıca" seçimi. Seçim oturumda saklanır (`scan_sessions.language`, v4 göçünde eklenir; varsayılan `tr`).
- Osmanlıca + Belge → `OttomanPrintedRecognizer` (`id = "ottoman-print"`).
- Osmanlıca + El yazısı → Rika paketi kuruluysa `OttomanRikaRecognizer` (`id = "ottoman-rika-exp"`); değilse `Unsupported`. Sayfa Görüntü PDF olur, kullanıcıya "Rika tanıma deneysel ve kurulu değil" denir, elle yazım alanı sunulur.
- Sayfa işleme hattı aynıdır (yazıdan bağımsız).
- Hibrit PDF: görünmez katmana **orijinal** (Arap harfli) metin yazılır. Tarama T2'deki RTL gidiş-dönüş testi bu yolu kanıtlar. Latin ve Günümüz katmanları PDF'e girmez; kitap okuyucuda üretilir.
- Kitaplığa giren tarama `origin = scan` (veya `handwriting`), `originMeta.lang = "ota"`. `book_settings.sourceLanguage = "ota"` içe alırken yazılır; algılama atlanır.
- İnceleme ekranı (tarama E1) Osmanlıca sayfada RTL metin alanı ve Osmanlıca harf geçişleri önerir (ك/ک, ه/ة, ی/ى, nokta sayısı karışıklıkları: ب/ت/ث/ن/ی).

### 8.9 Rika el yazısı (deneysel)
- Aday: Azra-1-Mini-0.8B (Apache-2.0, Qwen3.5 tabanı; bildirilen karakter doğruluğu ≈ %67, CER ≈ %33). MNN int4'e çevrilir (≈ 0,55–0,65 GB, tahmin).
- Önkoşul (O6 başı): mevcut MNN derlemesinde LLM modülü var mı; yoksa eklenmesinin APK ve lisans bedeli. Bedel kabul edilemezse Rika "desteklenmiyor" kalır ve bu belgeye yazılır.
- Açılış: Ayarlar > Osmanlıca > "Rika el yazısı (deneysel)". Açıklama: boyut, bellek, yavaşlık, doğruluk. Kullanıcı açık onay verir. Sonra paket iner.
- Yetenek kapısı: toplam RAM ≥ 3,5 GB ve iş başında boş bellek ≥ 1,5 GB. Değilse "Bu cihazda bellek yetmez" der, çalışmaz.
- Çalışma: önce OCR motor önbellekleri bırakılır (`release_book_ocr_cache`), anlatım duraklatılır. Satır kesme mevcut el yazısı satır düzeltme kuralıyla. Satır başı 3–8 sn (tahmin), sayfa 1,5–4 dk. İlerleme ve iptal var.
- Çıktı: her satır CHECK; model güveni yoksa kelime güveni yoktur. Panel üstünde kalıcı not: "Deneysel el yazısı tanıma. Metin büyük olasılıkla hatalı. Görüntü ile karşılaştırın."
- Görüntü ile yan yana inceleme ekranı (tarama E1) zorunlu adımdır; incelenmemiş Rika sayfası Hibrit PDF'te "doğrulanmadı" notu taşır.

### 8.10 Seslendirme ve vurgu
- `NarrationSourceResolver`'a Osmanlıca dalı:
  - `ReadMode.TRANSLATION` → Günümüz Türkçesi katmanı, ses `tr`, `normalize = true`.
  - `ReadMode.ORIGINAL` → Latin harfli katman, ses `tr`, `normalize = true`. Arap harfli metin seslendirilmez (Osmanlıca ses yok).
- Metin `OttomanLayers.sentence(segment, layer)` ile alınır. Bergamot çağrılmaz.
- UNREADABLE kelime ve alıntı cümle atlanır. Atlanan alıntıda kısa ses yerine sessizlik + panelde not.
- Vurgu: `NarrationItem.spans` kaynak cümlenin kutularıdır (bugünkü çeviri anlatımı ile aynı kural). Okunan Günümüz cümlesi panelde, kaynak Osmanlıca cümle sayfa görüntüsünde vurgulanır. Cümle kimliği (`segmentId`) üç katmanda aynıdır; kaldığı yer bozulmaz.
- Kelime düzeyi eşleme belirteç tablosunda vardır (`srcStart/srcEnd` ↔ Latin/Günümüz aralığı). v1 bunu dokunma ve katmanlar arası seçim için kullanır. Kelime düzeyi anlatım vurgusu bu taşın dışındadır.
- Sesli okumada eski kelime okunuşu: Latin katmandaki düzeltme işaretli harfler (â, î, û) Türkçe ses normalleştiricisinde düz harfe çevrilir; espeak/Piper bunu doğal okur (cihazda dinleme testi).

### 8.11 Bileşen sınırları
| Bileşen | Sorumluluk | Bağımlılık |
|---|---|---|
| `ota/normalize.rs` | Anahtar biçim, sunum biçimi katlama tablosu | yok |
| `ota/detect.rs` | Yazı + dil sezgisi, n-gram modeli | `langid.bin` (isteğe bağlı) |
| `ota/ocr.rs` | Şerit yolu, harf güveni, mantıksal sıra | translator-ocr public API |
| `ota/lexicon.rs` | Paket açma, arama, sürüm | `fst` |
| `ota/translit.rs` | Belirteçleme, aday üretimi, ek çözümleme, kurallar | `lexicon`, `normalize` |
| `ota/simplify.rs` | Güvenli değiştirme, ek yeniden üretimi, tamlama | `lexicon`, `translit` |
| `OttomanLayers` (Kotlin) | Katman üretimi, LRU, düzeltme uygulama | uniffi, Room |
| `OttomanPrintedRecognizer`, `OttomanRikaRecognizer` | `PageRecognizer` uygulamaları | `ota/ocr.rs`, paketler |
| `OttomanPacks` | Paket listesi, indirme/silme, özet | `PackInstaller` |
| Panel/okuyucu değişiklikleri | Katman seçici, işaretler, anlam kartı, alt alta görünüm | `OttomanLayers` |

Her Rust modülü host testleriyle tek başına sınanır. Kotlin tarafı JVM testleriyle (uniffi sahte nesneleri).

## 9. Veri modeli

Room v3 → v4 elle göç (`Migration(3, 4)`) + `MigrationTestHelper` testi:

```
ALTER TABLE book_settings ADD COLUMN layer TEXT          -- null | "ORIG" | "LATN" | "MODERN" | JSON ayarlar
ALTER TABLE scan_sessions ADD COLUMN language TEXT NOT NULL DEFAULT 'tr'   -- tr | ota
CREATE TABLE ota_fixes (
  id INTEGER PRIMARY KEY AUTOINCREMENT,
  bookId TEXT NOT NULL, pageIndex INTEGER NOT NULL,
  charStart INTEGER NOT NULL,      -- sayfa metninde UTF-16 konum
  layer TEXT NOT NULL,             -- ORIG | LATN | MODERN
  source TEXT NOT NULL,            -- düzeltilen kelime (bağlantı denetimi için)
  corrected TEXT NOT NULL,
  updatedAt INTEGER NOT NULL,
  FOREIGN KEY(bookId) REFERENCES books(id) ON DELETE CASCADE)
CREATE INDEX index_ota_fixes_book_page ON ota_fixes(bookId, pageIndex)
CREATE TABLE ota_user_lexicon (
  form TEXT PRIMARY KEY NOT NULL,  -- anahtar biçim
  latin TEXT, modern TEXT,
  count INTEGER NOT NULL DEFAULT 1,
  updatedAt INTEGER NOT NULL)
```

- Katman 2 ve 3 saklanmaz (deterministik). Bellek önbelleği anahtarı: (bookId, pageIndex, textRevision, lexicon sürümü, düzeltme sürümü).
- `page_texts.json` geriye uyumlu yeni alanlar: `wordLevels` (OCR kelime güveni), `gate` (kalite kapısı sonucu). Eski satırlar okunmaya devam eder.
- `ota_fixes` ve `ota_user_lexicon` yedek dışıdır (tarama `user_words`/`corrections` ile aynı kural). Ayarlar > Osmanlıca > "Düzeltmeleri sil".
- Kitap silinince `ota_fixes` satırları kademeli silinir.
- Paket dosyaları: `filesDir/okumahane/ota/<paket>/`. Bellek önbelleği `onTrimMemory`'de boşalır.

## 10. Arayüz akışları

Ortak kural: Uygulama arayüzü Türkçe ve soldan sağadır. Yalnız Osmanlıca içerik sağdan soladır. Osmanlıca metin varsayılan olarak gövde yazısının 1,15 katı boyutta ve 1,6 satır aralığında çizilir (noktalar ve harekeler okunur kalsın). Yazı tipi sistem Noto Naskh; ڭ ve ۋ gibi harfler cihazda doğrulanır. Eksikse Amiri (OFL) isteğe bağlı yazı tipi paketi önerilir.

### 10.1 Telefon, dikey: okuyucu + panel
```
┌ Kitap adı ───────────────────── [⋮] ┐
│                                      │
│     sayfa görüntüsü (PDF)            │
│     okunan cümle vurgulu             │
│                                      │
├──────────────────────────────────────┤
│ [Orijinal][Latin harfli][Günümüz] ◀  │  katman seçici (segmented)
│ Otomatik tanıma · 12 kontrol · 5 ?   │
│ Taslak · sözcük sadeleştirme         │
│ Bu kitaplık, şehrin en eski          │
│ kitaplığıdır. ...                    │
│ [‹ 12/240 ›]          [▶ Dinle]      │
└──────────────────────────────────────┘
```
"Orijinal" seçiliyken panel metni sağa yaslı ve sağdan soladır:
```
│ ‏بو کتبخانه، شهرڭ اڭ اسکی‏           │
│ ‏کتبخانه‌سیدر.‏ ~~~~~ (sarı)          │
```

### 10.2 Alt alta görünüm (her cümle üç satır)
Katman seçicinin yanındaki "≡" ile açılır. Öğrenme ve karşılaştırma içindir.
```
│ ‏بو کتبخانه شهرڭ اڭ اسکی کتبخانه‌سیدر‏ │  Orijinal (RTL)
│ Bu kütübhâne şehrin en eski          │  Latin harfli
│ kütübhânesidir.                      │
│ Bu kitaplık şehrin en eski           │  Günümüz (taslak)
│ kitaplığıdır.                        │
│ ──────────────────────────────────── │
```
Kelimeye dokununca aynı kelime diğer iki satırda da vurgulanır (belirteç eşlemesi).

### 10.3 Tablet, yatay (Tab A9 ≈ 1006×600 dp)
```
┌ Kitap adı ─────────────────────────────────────────────────── [⋮] ┐
│                                │ [Orijinal][Latin][Günümüz] [≡]   │
│   sayfa görüntüsü              │ Otomatik tanıma · 12 kontrol      │
│   (vurgulu cümle)              │ Taslak · sözcük sadeleştirme      │
│                                │ Bu kitaplık, şehrin en eski ...   │
│                                │                                   │
│                                │ [‹ 12/240 ›]          [▶ Dinle]   │
└────────────────────────────────┴───────────────────────────────────┘
```
Yerleşim kuralı okuyucuda bugün nasılsa öyle kalır (genişlik ≥ 840 dp veya yatay → yan yana). Tablet dikeyde panel altta.

### 10.4 Kaynak dil seçimi
Kitap dili bilinmiyorsa veya kullanıcı değiştirmek isterse mevcut dil seçimi açılır. Listede "Osmanlıca (Arap harfli)" en üstte, Türkçenin hemen altında durur. Algılama Osmanlıca derse panelde bir kez not: "Bu kitap Osmanlıca olarak algılandı. [Değiştir]".

### 10.5 Paket gerektiğinde
```
│ [Orijinal][Latin harfli][Günümüz]    │
│ Latin harfli metin için Osmanlıca    │
│ sözlük paketi gerekli (6,2 MB).      │
│ [İndir]                              │
```
Boyut indirmeden önce görünür. İndirme iptal edilebilir. Paket silinince katman yine bu karta döner.

### 10.6 Düzeltme
Kelimeye uzun basınca:
```
┌ Okunuşu düzelt ─────────────────────── ┐
│ ‏کتبخانه‏   →  kütübhâne                 │
│ Seçenekler: [kütüphane] [kitabhâne]     │
│ [ ____________ ] serbest yazım           │
│ ( ) Yalnız burada   (•) Her yerde        │
│                    [Vazgeç] [Kaydet]     │
└──────────────────────────────────────────┘
```

### 10.7 Tarayıcı girişi
```
┌ Tara ── [Belge|El yazısı] [Türkçe|Osmanlıca] ┐
```
Osmanlıca + El yazısı seçilince tek satırlık not: "Yalnız Rika, deneysel. Kurulu değil. [Ayrıntı]".

### 10.8 Ayarlar > Osmanlıca
- Varsayılan katman: Günümüz / Latin harfli / Orijinal.
- Seslendirilecek katman: Günümüz / Latin harfli.
- Osmanlıca yazı boyutu.
- Paketler: Sözlük, Tanıyıcı, Rika (deneysel) — boyut, sürüm, kaynak, lisans, Sil.
- Düzeltmeleri ve kullanıcı sözlüğünü sil.

Erişilebilirlik: 48 dp hedef; katman seçicide TalkBack "Katman: Latin harfli, 3'te 2"; RTL metin TalkBack'te Arapça yerel ayarı ile okunur (`LocaleSpan("ar")`), Latin katman `tr`; büyük yazıda kırpılma yok. Tüm metinler `tr` ve `en` kaynaklarında.

## 11. Değerlendirme planı

Kural: yalnız sentetik veya kamu malı veri. Kişisel belge yok. NC veri yalnız yerel ölçüm içindir, depoya ve pakete girmez. Sayılar emülatör/host ve cihaz olarak ayrı etiketlenir.

### 11.1 Ölçüm aracı
`tools/eval/ota` (Rust host ikilisi, `bindings/examples/ota_eval.rs`, özellik `scan-eval`): görüntü + doğru metin → tanıyıcı → CER, WER, harf karışıklık tablosu (nokta grupları ب/ت/ث/ن/ی, ك/ک/گ, ه/ة, و/ۋ), güven kalibrasyonu (işaretsiz kelimelerin doğruluğu), sayfa süresi, tepe bellek. Aynı araç aktarım (Arap → Latin) ve uçtan uca (görüntü → Latin) ölçer.

Normalleştirme (ölçümden önce, iki tarafa aynı): kef/ye birleştirme, hareke silme, ZWNJ silme, boşluk sadeleştirme. Latin tarafında ayrıca düzeltme işareti katlamalı ve katlamasız iki sayı.

### 11.2 Veri setleri

| Set | İçerik | Lisans | Kullanım |
|---|---|---|---|
| S1 Sentetik matbu | Kamu malı Osmanlıca metin (ör. 1928 öncesi basılı eserlerin sözlükten doğrulanmış satırları) OFL Nesih yazı tipleriyle (Amiri, Noto Naskh Arabic, Scheherazade New) çizilir; kâğıt dokusu, bulanıklık, eğim, mürekkep taşması | OFL + kamu malı | Depoda üretici betik; çıktı depoda değil. CI'da 50 satırlık duman testi |
| S2 Akis test bölümü | 8.037 matbu Nesih satırı (1870–1928), Latin harfli doğru metin | Apache-2.0 | Uçtan uca (görüntü → Latin) CER/WER |
| S3 Kamu malı sayfalar | LoC / Internet Archive'dan 30–50 matbu sayfa; doğru metin S5 sözlükleri ve elle doğrulama ile | Kamu malı görüntü | Gerçek baskı CER. Doğru metin kalitesi açık soru 1'e bağlı |
| S4 OpenITI MAKHZAN Osmanlıca satırları, OttomanNLP matbu sayfalar | Arap harfli doğru metin | CC-BY-NC-SA / CC-BY-NC | **Yalnız yerel ölçüm**. Eğitimde ve pakette yok |
| S5 Aktarım test seti | 300–500 cümle: kamu malı Arap harfli metin + bizim Latin aktarımımız, sözlüklerle doğrulanmış | Kamu malı + bizim | Aktarım CER/WER |
| S6 Sentetik Rika | Aref Ruqaa (OFL) yazı tipi ile çizilmiş satırlar | OFL | Yalnız Rika duman testi. İyimserdir; gerçek el yazısını temsil etmez |
| S7 CHURRO Osmanlıca alt kümesi | 236 yazma sayfa (Nesih el yazısı) | CC-BY-4.0 | Yalnız bilgi amaçlı: "desteklenmiyor" kararının kanıtı |

`asparius/ottoman-ocr-8k` lisanssız olduğu için kullanılmaz. `bilirkesi/osmanlica-bench-v1` güveni düşük; en fazla duman testi.

### 11.3 Hedefler ve kapılar

| Ölçü | Set | Kapı / hedef |
|---|---|---|
| Arapça v5 sıfır atış CER | S1, S2 (uçtan uca), S3, S4 | Hedef yok. Taban çizgisi olarak ölçülür ve raporlanır |
| İnce ayarlı `ota-rec` CER | S3 temiz baskı | ≤ %8 **ve** tabana göre ≥ %30 göreli iyileşme. Geçmezse paket gönderilmez |
| İnce ayarlı `ota-rec` CER | S4 (görülmemiş dizgi) | Raporlanır. Beklenti %10–20. Kapı değil |
| Kelime güven kalibrasyonu | S1 + S3 | İşaretsiz kelimelerin ≥ %95'i doğru |
| Aktarım CER / WER (Arap doğru metinden) | S5 | v1 hedefi CER ≤ %8, WER ≤ %30 (katlamalı). Kapı: GUESS oranı ve hatalı OK oranı raporlanır; hatalı OK ≤ %5 |
| Uçtan uca CER (görüntü → Latin) | S2 | Raporlanır. Kapı değil |
| Algılama doğruluğu (ota/fa/ar/ur) | Paragraf düzeyi: Vikipedi fa/ar/ur + S1/S3 Osmanlıca | ≥ %95 paragraf; tek satır sonucu ayrıca raporlanır |
| Kalite kapısı | 10+ dijital Osmanlıca PDF (kamu malı, kütüphane OCR katmanlı ve sentetik bozuk ToUnicode) | Bozuk sayfaların ≥ %90'ı OCR'a gider; sağlam sayfaların ≤ %5'i gereksiz OCR'a gider |
| Sadeleştirme kontrolü | Rastgele 200 değiştirilmiş kelime (5 farklı kitap) | Kaynak sözlüğe göre doğru karşılık ≥ %90. Yanlışlar listelenir |
| Rika (deneysel) | S6 | Yalnız raporlanır. Arayüz her durumda "deneysel" der |

Dürüstlük kuralları:
- Sentetik sette ölçülen CER iyimserdir. Raporda bu cümle her zaman yer alır.
- Gerçek baskıda doğruluk cihazda, kullanıcının kendi kamu malı kitabıyla denenir ve "bekliyor" olarak raporlanır.
- Tahmin edilen sayı ölçülmüş gibi yazılmaz. Tablolar "ölçüldü / tahmin / bildirilen" etiketi taşır.

## 12. Güvenlik ve lisans

### 12.1 Güvenlik ve gizlilik
- [ ] Modül ağ çağrısı eklemez. Ağ yalnız kullanıcının başlattığı paket indirmesidir.
- [ ] Yeni izin yok.
- [ ] Paketler SHA-256 ile doğrulanır; uyuşmazlıkta dosya silinir, Türkçe hata.
- [ ] Paket dosyaları ayrıştırılırken sınırlar denetlenir: `manifest.json` sürümü, kayıt uzunluğu, dosya boyutu üst sınırı. Bozuk paket uygulamayı çökertmez; "paket bozuk, yeniden indir" der (host bulanık test, `records.bin` rastgele bayt).
- [ ] Düzeltmeler ve kullanıcı sözlüğü yedek dışı; Ayarlar'dan silinir.
- [ ] Günlüğe kitap metni, tanınan kelime, düzeltme yazılmaz.
- [ ] Ölçüm verisi `eval-data/` altında; `.gitignore` ve CI kontrolü bu yolu reddeder. NC setler hiçbir commit'e girmez.
- [ ] Rika modeli yüklenmeden önce bellek kapısı; bellek baskısında model bırakılır.
- [ ] Üçüncü taraf betik (Kraken, PaddleOCR eğitim betikleri) incelenmeden çalıştırılmaz; yalnız eğitim makinesinde, uygulamaya girmez.

### 12.2 Lisans tablosu

| Bileşen | Kod | Ağırlık / veri | Ticari kullanım | Durum |
|---|---|---|---|---|
| PP-OCRv5 Arapça tanıyıcı (upstream paket) | Apache-2.0 | Apache-2.0 | Evet | Gönderilir (upstream sunucudan) |
| İnce ayarlı `okumahane-ota-rec` | — | Bizim; yalnız CC0/Apache/CC-BY/kamu malı veri + sentetik | Evet | O5; eğitim veri manifestosu ile |
| Kraken Osmanlıca matbu model (Zenodo 7050342) | Apache-2.0 | CC0 | Evet | Yalnız öğretmen / sözde etiketleyici, eğitim makinesinde |
| Akis veri seti | — | Apache-2.0 | Evet | Ölçüm ve eğitim |
| LATOC | — | CC-BY-4.0 | Evet (atıf) | Sözlük sıklığı, sentetik metin |
| Ottoman2Turkish_dictionary | — | Apache-2.0 | Evet | Sözlük; lisans yeniden doğrulanacak |
| Redhouse 1890, Kâmûs-ı Türkî 1901, Lehçe-i Osmânî 1876 | — | Kamu malı | Evet | Tarama kaynağının koşulu doğrulanacak |
| Amiri, Noto Naskh Arabic, Scheherazade New, Aref Ruqaa | — | OFL-1.1 | Evet | Sentetik veri; Amiri isteğe bağlı yazı tipi paketi olabilir |
| CHURRO Osmanlıca alt kümesi | — | CC-BY-4.0 | Evet (atıf) | Yalnız ölçüm |
| Azra-1-Mini-0.8B | — | Apache-2.0 (bildirilen) | Evet | O6; model kartı ve taban model lisansı yeniden doğrulanacak |
| `fst` | MIT/Unlicense | — | Evet | Tarama E2 ile gelir |
| OpenITI MAKHZAN | — | CC-BY-NC-SA-4.0 | **Hayır** | Yalnız yerel ölçüm |
| OttomanNLP matbu sayfalar | — | CC-BY-NC-4.0 | **Hayır** | Yalnız yerel ölçüm |
| `enesyila` modelleri ve verileri | — | CC-BY-NC-4.0 | **Hayır** | Kullanılmaz |
| OTC, HisTR, OTA-BOUN | — | CC BY-NC-ND | **Hayır** | Kullanılmaz |
| YOLO Osmanlıca satır modeli | AGPL | NC | **Hayır** | Kullanılmaz |
| `asparius/ottoman-ocr-8k`, `MuhammetKasim/osmanli-ocr-trocr`, Kotek 4M | — | Lisans yok | **Hayır** | Kullanılmaz |
| Transkribus, ML Kit, osmanlica.com | özel | — | — | Kullanılmaz (bulut / kapalı) |

Her paketin içinde `LICENSES/` ve `MODEL_CARD.md` (kaynak URL, özet, lisans, eğitim verisi, ölçülen CER) bulunur. M7.4 lisans ekranına Osmanlıca bileşenleri eklenir.

## 13. Performans (4 GB)

| Ölçü | Hedef (G99, cihazda ölçülür) |
|---|---|
| Matbu OCR, 25–35 satırlık sayfa | 1–3 sn |
| OCR tepe ek PSS | ≤ 150 MB |
| Aktarım + sadeleştirme, sayfa | ≤ 30 ms |
| Sözlük paketi açık bellek | ≤ 15 MB |
| Algılama (kitap) | mevcut örnekleme süresine ≤ %10 ek |
| Katman değiştirme | ≤ 100 ms (bellek önbelleğinden) |
| Rika satır (deneysel) | 3–8 sn; tepe ≤ 1,2 GB; yalnız bellek kapısı geçerse |

- Sayfalar tek tek işlenir; büyük PDF'te bellek sayfa sayısıyla büyümez.
- OCR `HeavyWorkQueue` öncelik 2; anlatım TTS'i öncelik 0 önde kalır. Ön yükleme mevcut `PRIORITY_PREFETCH` ile.
- Katman 2/3 ana iş parçacığında çalışmaz (`Dispatchers.Default`).
- `onTrimMemory`: katman önbelleği ve sözlük kayıt önbelleği boşalır; sözlük yeniden açılabilir.
- Pil: sürekli iş yok. OCR yalnız görünen ve ön yüklenen sayfada.

## 14. Test stratejisi

- **Rust host** (`mac-check.sh` + CI): anahtar normalleştirme tablosu; sunum biçimi katlama (her blok için örnek); ek çözümleme (uyum, kalın/ince istisna); izafet adayları; harf kuralının GUESS döndürmesi; UNREADABLE kelimenin aktarılmaması; alıntı cümle atlama; paket ayrıştırıcı bulanık testi; algılayıcı (ota/fa/ar/ur örnek paragrafları); OCR şerit yolu S1 duman testi; mantıksal sıra (rakam koşusu içeren RTL satır); Hibrit PDF RTL gidiş-dönüş (tarama T2 testine Osmanlıca kelimeler).
- **JVM**: `OttomanTextGate` eşikleri; `TextNormalizer` lam-elif açma ve kenar bölme; `NarrationSourceResolver` Osmanlıca dalı; düzeltme bağlantısı (kelime değişince uygulanmama); `BookLanguageResolver` sarmalı (CLD2 `fa` + Osmanlıca ipucu → `ota`); katman önbellek anahtarı.
- **Robolectric**: Room v3→v4 göçü; paket indirme/silme/özet; Ayarlar > Osmanlıca modeli.
- **Enstrümantasyon (CI emülatör)**: sentetik Osmanlıca PDF (dijital) → algılama → panelde üç katman → anlam kartı → anlatım ilk cümle vurgusu; sentetik taranmış sayfa → OCR → işaretler; tarayıcıda Osmanlıca oturum → Hibrit PDF → kitaplık → panel; paket yokken kartlar; ekran görüntüsü testleri telefon/tablet, dikey/yatay.
- **Gerçek kullanıcı turu** (her aşama sonunda): yerel emülatörler 5554 (tabA9, release) ve 5556 (t14, debug), dikey ve yatay, büyük yazı, TalkBack kısa turu, uçak modu. Ekranlar `~/OkumaHane-ekranlar/OS/<aşama>/`.
- Her görev: önce kırmızı test, sonra yeşil; ktlint ve detekt temiz.

### Yalnız cihazda (Tab A9 ve bir telefon) — bekliyor
- Sistem Noto Naskh'ta ڭ, ۋ, پ, چ, ژ, گ çizimi (API 23–36 aralığında elde ne varsa).
- Gerçek matbu kitap fotoğrafı ile OCR (kullanıcının kamu malı kitabı; veri cihazda kalır).
- Performans tablosu, tepe PSS, ısı, pil.
- Türkçe sesin Günümüz/Latin katmanı okuması (â/î/û, eski kelimeler).
- Rika: gerçek süre ve bellek; bellek kapısının gerçek davranışı.

## 15. Aşamalar

Tüm aşamalar tek kilometre taşıdır (OS). Push yalnız OS sonunda yapılır. Her aşama yerel commit'lerle ilerler ve kendi turunu yapar.

| Aşama | İçerik | Bağımlılık | Kabul |
|---|---|---|---|
| **O0 Ölçüm** | `ota_eval` aracı; S1 üretici; Arapça v5 taban ölçümü (S1, S2, S3, S4); MuPDF ile dijital Osmanlıca PDF denemesi; doğrulanacak üç kod sorusu (bidi, unclip, MNN-LLM) | Tarama T2 (strip yolu) | Taban tablosu DECISIONS'ta |
| **O1 Dil ve orijinal katman** | `ota` kodu; algılayıcı (kural); kaynak dil seçimi; Arapça katlama; kalite kapısı; Osmanlıca tanıyıcı (Arapça v5, harf güveni); `page_texts` yeni alanları; panel Orijinal katmanı ve işaretler; Segmenter Osmanlıca kuralı (seyrek noktalamada satır sonu ve en çok 40 kelime ile bölme) | O0 | Dijital ve taranmış sentetik kitap panelde doğru RTL; işaretler görünür |
| **O2 Latin harfli katman** | Sözlük üretim araçları; `okumahane-ota-lex-v1` (ilk sürüm); `ota/translit.rs`; katman seçici; seçenekler; düzeltme; Room v4; n-gram algılayıcı | O1 | S5 aktarım sonuçları raporlandı; düzeltme kalıcı |
| **O3 Günümüz Türkçesi + ses** | `ota/simplify.rs`; anlam kartı; alt alta görünüm; anlatım dalı; vurgu; Ayarlar > Osmanlıca | O2 | 200 kelime kontrolü; anlatım + vurgu turu |
| **O4 Tarayıcı entegrasyonu** | Dil seçimi; `OttomanPrintedRecognizer` tarayıcıda; Hibrit PDF RTL katman; inceleme ekranında Osmanlıca öneriler | O1, Tarama E1 | Çek → PDF → kitaplık → panel turu |
| **O5 İnce ayarlı tanıyıcı** | Eğitim (kendi makine / ücretsiz GPU): Kraken CC0 sözde etiket + S1 sentetik + Akis; Paddle → ONNX → MNN int8; kapı (bölüm 11.3) | O0 | Kapı geçti → paket; geçmedi → Arapça v5 kalır, sonuç yazılır |
| **O6 Rika (deneysel)** | MNN-LLM fizibilitesi; dönüşüm; yetenek kapısı; deneysel akış | O4 | Fizibilite yoksa "desteklenmiyor" kararı da geçerli sonuçtur |

Yayın: O2 (sözlük), O5 (tanıyıcı) ve O6 (Rika) paketleri fork GitHub Release'e yüklenir. **Her ilk yüklemeden önce** kullanıcıya dosya adı, boyut, SHA-256, kaynaklar ve lisans gösterilir; açık onay beklenir. Onay yoksa paket "yayın bekliyor" kalır, uygulama paketsiz yolla çalışır.

Tahmini süre (önceki özetle uyumlu): 12–16 saat ajan çalışması; sözlük üretimi (O2) ve eğitim (O5) en belirsiz kalemlerdir.

## 16. Riskler

1. **Veri kıtlığı ve lisans.** En iyi Osmanlıca setler NC. Önlem: CC0 öğretmen, kamu malı tarama, sentetik veri, paket başına eğitim veri manifestosu.
2. **Görülmemiş dizgide tavan.** 4B model bile ≈ %10 CER. Önlem: işaretler, dürüst metin, orijinal her zaman görünür.
3. **Aktarım belirsizliği** (yazılmayan ünlüler, eşyazımlılar, bitişik kelimeler). Önlem: seçenekler, GUESS işareti, kullanıcı sözlüğü.
4. **Sözlük üretim yükü.** Kamu malı sözlüklerin OCR'ı uzun sürer. Önlem: ilk sürüm 20–40 bin madde; kapsama oranı ölçülür ve yazılır.
5. **Algılayıcı kırpması** (noktalar, harekeler). Önlem: kutu genişletme, S1/S3 ölçümü.
6. **Yazı tipi kapsamı** (ڭ). Önlem: cihazda test; gerekirse Amiri paketi.
7. **Seyrek noktalama.** Çok uzun cümleler anlatımı ve paneli bozar. Önlem: Segmenter kuralı, test.
8. **MNN-LLM yokluğu** Rika'yı engelleyebilir. Önlem: O6 fizibilite adımı; "desteklenmiyor" meşru sonuçtur.
9. **Upstream katalog ayrışması.** `ota` upstream'de yok. Önlem: uygulamaya ait liste; upstream katalog değişmez.
10. **Ekip içi bilgi.** Osmanlıca okuyabilen bir doğrulayıcı olmadan gerçek CER doğru metni zayıf kalır (açık soru 1).

## 17. M5–M7 ilişkisi

- Açılış ekranı hızlı eylemleri (Kitap ekle / Belge tara / El yazısı): "Belge tara" ve "El yazısı" tarayıcıyı açar; Osmanlıca seçimi tarayıcı girişindeki dil seçimidir. M5–M7 ek iş yapmaz.
- İçindekiler / bölüm gezintisi: Osmanlıca PDF'in anahatları (outline) mevcut `flatten_outline` ile gelir; başlıklar RTL çizilir. Anahat yoksa M5–M7'nin sayfa tabanlı gezintisi geçerlidir.
- AIDL kapatılır; `ota` dışa açılmaz.
- Ayarlar > Osmanlıca, M5–M7'deki Ayarlar düzenine bir bölüm olarak girer (Gelişmiş altında değil).
- Yeni ekranlar M6.1 ekran matrisine, yeni bileşenler M7.4 lisans envanterine eklenir.

## 18. Kullanıcıya açık sorular

1. **Gerçek baskı doğru metni.** Kamu malı 30–50 Osmanlıca sayfanın doğru metnini kim doğrulayacak? Seçenekler: (a) siz veya Osmanlıca okuyan bir tanıdığınız kısa bir kontrol yapar; (b) yalnız sözlük destekli ajan kontrolü yapılır ve sonuç "doğrulayıcısız" diye etiketlenir. (b) seçilirse gerçek baskı CER'i zayıf kanıt sayılır.
2. **Vikisözlük (CC-BY-SA) verisi.** Sözlük paketine Vikisözlük Osmanlıca maddeleri girsin mi? Girerse paket CC-BY-SA olur (atıf + aynı lisans). Girmezse yalnız kamu malı ve Apache/CC-BY kaynaklar kalır; kapsama daha düşük olur.
3. **Varsayılan katman.** Panel ilk açılışta hangi katmanı göstersin: Günümüz Türkçesi (okuması kolay, taslak) mı, Latin harfli (daha güvenilir) mi? Önerim: Latin harfli; Günümüz tek dokunuşta.
