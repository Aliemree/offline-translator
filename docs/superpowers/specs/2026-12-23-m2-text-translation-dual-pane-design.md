# M2 — Sayfa metni, OCR, çeviri ve çift panel: tasarım

Durum: kullanıcı yolu Claude'a bıraktı (2026-12-23, DECISIONS.md). Bu belge araştırma notları ve 4 gerçek PDF üzerinde uygulamanın kendi motoruyla yapılan ölçümlere dayanır.

## Amaç ve neden
Okur, yabancı dildeki bir PDF kitabı tablette sayfa sayfa okurken solda orijinal sayfayı, sağda Türkçe çevirisini görür. Türkçe kitaplarda çeviri yapılmaz. Her cümlenin sayfadaki yeri bilinir; böylece sağdaki bir cümleye dokununca soldaki yeri mavi kutuyla gösterilir ve M4'te seslendirilen cümle iki panelde de vurgulanır. Taranmış kitaplar (resim PDF) OCR ile aynı akışa girer. Her şey çevrimdışı çalışır.

## Hedefler
1. Sayfa metni: metin katmanı olan sayfadan satırlar, karakter konumları ve yazı boyutuyla (PDF noktası, sol üst köken) çıkarılır.
2. Taranmış sayfa: metin katmanı boş ve sayfanın ≥ %50'sini resim kaplıyorsa OCR. Boş sayfa OCR'a gitmez.
3. Temizleme: NFC; tırnak/kesme birliği; U+FFFD atılır; kitap Türkçe ise bozuk font eşlemesi onarılır (Ġ→İ, ġ→ş, Ģ→Ş); sayfa süsleri (üst/alt %8 bölgede sayfa numarası, "- N -", sayfalar arası tekrar eden kısa satırlar, OCR kenar boşluğu dize numaraları) çeviri ve seslendirmeden çıkarılır ama görünümde kalır; dipnot üst simgeleri (yazı boyu < 0,7 × medyan ve yükseltilmiş taban çizgisi) cümleden ayrılır.
4. Satır sonu tire birleştirme: harf + "-"/yumuşak tire ve sonraki satır küçük harfle başlıyorsa birleştirilir; büyük harf veya rakamdan önceki tire korunur; " - " asla birleştirilmez. mupdf DEHYPHENATE kullanılmaz (ölçümde etkisiz).
5. Paragraf ve cümle: mupdf bloğu paragraf kabul edilir; terminal noktalaması olmayan blok, küçük harfle/“N,”/“N )” ile başlayan sonraki blokla birleşir; aynı kural sayfa sınırında da uygulanır (sayfa aşan cümle iki sayfaya ait kutular taşır). Cümle bölme `java.text.BreakIterator` (kitap dili yereliyle) + düzeltmeler: kısaltma listesi (tr/en: Dr., vb., Bkz., Mr., e.g. …), kapanış tırnak/parantez sonrası küçük harfle devam eden metin bölünmez.
6. Her cümle (segment) için kimlik `p{sayfa}:s{sıra}`, kaynak metin, sayfa başına kutu listesi (satır parçalarından, karakter x konumlarıyla).
7. Dil: kitap düzeyinde, metinli ilk 15 sayfanın çoğunluğu (mevcut `detectLanguageRobustCode`). `tr` ise çeviri kapalı. Okuyucu menüsünden kaynak dil elle değiştirilebilir ("Türkçe, çevirme" dahil); tercih kitapla saklanır.
8. Çeviri: cümle listesi, zorunlu kaynak dille (`translate_mixed_texts` + forced source), sonuç **sıra numarasıyla** eşlenir (otomatik kaynak modu kısa cümleleri düşürüyor; metinle anahtarlama tekrarları birleştiriyor). Sonuçlar Room'da önbelleğe alınır: anahtar (kitap, sayfa, segment sırası, kaynak metin karması, dil çifti, model sürümü).
9. Ön hazırlık: görünen sayfa + sonraki 2 sayfa; sayfa değişince eski işler iptal; tek seferde tek ağır iş (OCR ve çeviri aynı anda çalışmaz — 4 GB RAM).
10. Eksik paket: kaynak→hedef çeviri paketi veya OCR paketi yoksa sağ panelde açık mesaj ve mevcut dil yöneticisine giden "Paketi indir" düğmesi. Çeviri/OCR hatasında orijinal gösterilir, hata metni görünür; sessiz kayıp yok.
11. Çift panel: genişlik ≥ 840 dp veya yatay → yan yana (sol orijinal sayfa, sağ çeviri); dar/portre → alt alta. Araç çubuğunda görünüm seçici: "Orijinal", "Çeviri", "İkisi". Türkçe kitapta varsayılan "Orijinal"; "Metin" görünümü çıkarılan metni okunur biçimde gösterir.
12. Sağ panel: geçerli sayfanın cümleleri, paragraf aralarıyla; kaynak dil RTL ise kaynak alıntıları `TextDirection.Content`; Türkçe metin LTR. Cümleye dokununca soldaki kutular `highlights` katmanında mavi gösterilir ve sol panel o kutuya kaydırılır. Uzun basınca kopyala/paylaş (orijinal ve çeviri).
13. Sayfa senkronu: sol panelde sayfa değişince sağ panel o sayfaya geçer; sağ panelde kaydırma sol paneli değiştirmez (okur karşılaştırma yapabilsin) — "Eşitle" düğmesi ikisini hizalar.
14. Çift sayfa taramaları (İlyada: her PDF sayfası iki kitap sayfası): OCR satırları sayfanın ortasındaki cilt boşluğunda iki sütuna ayrılır; okuma sırası sol sütun sonra sağ sütun.

## Hedef dışı
Sesli okuma ve vurgu senkronu (M4), Türkçe ses seçimi (M3), EPUB, tablo/formül yeniden dizgisi (orijinal görünümde kalır), çevrimiçi çeviri.

## Anti-hedefler
Cümle kaybı veya sırası bozuk çeviri; Türkçe kitabı çevirmeye çalışmak; OCR'ın bellek taşırması; UI'ın çeviri beklerken donması; yanlış sayfaya ait vurgu; kişisel kitap metninin depoya veya ağa gitmesi.

## Kısıtlar
- Rust tarafı: upstream translator-rs fork'lanmaz; yeni UniFFI dışa aktarımları yalnız `app/src/main/bindings` crate'inde. Gerekirse `mupdf` (DavidVentura/mupdf-rs 6f695fa) ve `translator-translate` (3f0c4d1) git bağımlılıkları Cargo.lock'taki aynı revizyonla.
- OCR tanıyıcı: Türkçe/Azerice için PP-OCRv5 Latin (ölçüm: CER %1,4 / WER %9; v6 tiny CER %6,2 / WER %30). Diğer diller mevcut öncelik.
- OCR çözünürlüğü: sayfadaki görüntünün kendi çözünürlüğü (görüntü px ÷ sayfa pt), en az 200 dpi karşılığı, uzun kenar en çok 2600 px.
- Room şema sürümü 1 → 2 göçü; göç testi zorunlu.
- Mevcut M1 sözleşmeleri korunur (`ReadingPosition.segmentId`, `highlights`, `currentPage`).
- minSdk 23, offline, klavye düzenine dokunulmaz, metinler kaynak dosyalarda (tr + en).

## Yaklaşımlar
1. **Seçilen — Rust'ta ham sayfa düzeni + OCR satırları, Kotlin'de metin işleme.** Rust yalnız "ne var" verir (satırlar, karakter x'leri, yazı boyu, resim alanı; OCR satır kutuları). Temizleme, tire, paragraf, cümle, kutu eşleme Kotlin'de, JVM testleriyle. Neden: kurallar ölçümlerle sık ayarlanacak; JVM testleri hızlı; Rust dışa aktarımı ince ve kararlı kalır.
2. Hepsi Rust'ta (translator-rs styled pipeline'ı genişletmek): yeniden kullanım yüksek ama fork veya derin özel API gerektirir; segment/kutu kuralları Rust'ta test edilmesi CI döngüsüne bağlı. Elendi.
3. `translate_document_path_with_progress` ile tüm kitabı çevirip PDF çıktı almak: mevcut özellik olarak kalır; ama cümle kutusu ve okuyucu senkronu vermiyor. Elendi.

## Tasarım
### Rust dışa aktarımları (`bindings/src/book_extract.rs`, `bindings/src/book_ocr.rs`)
- `PdfBookHandle` (UniFFI object): `open(path) -> Result`, `page_count()`, `page_layout(index) -> PageLayout`.
  - `PageLayout { width_pt, height_pt, image_coverage: f32 (0..1), blocks: Vec<LayoutBlock> }`
  - `LayoutBlock { lines: Vec<LayoutLine> }`; `LayoutLine { text, x0, y0, x1, y1, font_size, baseline, char_x0: Vec<f32>, char_x1: Vec<f32> }` (karakter başına, `text` UTF-16 değil Unicode skaler sırasıyla; Kotlin tarafında kod noktası dizinleriyle eşlenir).
  - stext bayrakları: LIGATURES | WHITESPACE | ACCURATE_BBOXES (DEHYPHENATE yok). Koordinatlar f32, sayfa `bounds()` kökenine göre düzeltilmiş.
  - Tek doküman açık tutulur; çağrılar dahili kilitle sıralanır.
- `ocr_lines(rgba, width, height, recognizer: OcrRecognizer) -> Vec<OcrLine>`; `OcrLine { text, x0, y0, x1, y1, confidence }` piksel koordinatı; motor `PpocrEngine` bindings içinde önbelleğe alınır; `OcrRecognizer { LatinV5, Default }`.
- Dil algılama ve `translate_mixed_texts` mevcut dışa aktarımlar kullanılır.
- Mac'te `cargo check` + host testleri (engine-test harness'teki iki macOS yaması yalnız yerel derlemede) — CI öncesi derleme hatası yakalanır.

### Kotlin katmanı (`library/text/`, `library/translate/`)
- `PageTextSource`: `suspend fun pageText(bookId, pageIndex): PageText` — önbellekte yoksa metin katmanı/OCR kararını verir, `PageText { pageIndex, origin: TEXT|OCR|EMPTY, lines: List<TextLine>, furniture: List<TextLine> }`.
- `TextNormalizer` (saf Kotlin): NFC, tırnak, FFFD, Türkçe glif onarımı, süs tespiti, üst simge tespiti, tire birleştirme.
- `Segmenter` (saf Kotlin): paragraflar + `BreakIterator` + düzeltmeler → `Segment { id, pageSpans: List<PageSpan(pageIndex, rects: List<PdfRect>)>, text, paragraphIndex }`; sayfa aşan cümle.
- `SpreadSplitter`: OCR satırlarını cilt boşluğunda iki sütuna böler.
- `BookLanguageResolver`: örnekleme + çoğunluk + kullanıcı tercihi.
- `TranslationRepository`: sıra eşlemeli toplu çeviri, Room önbelleği, öncelikli tek işçi kuyruğu (görünen sayfa > sonraki sayfalar), iptal, eksik paket durumu.
- Room v2: `book_settings(bookId PK, sourceLanguage, translate, viewMode)`, `page_texts(bookId, pageIndex, origin, json, extractorVersion)`, `segment_translations(bookId, pageIndex, segmentIndex, sourceHash, pair, modelVersion, text)`.

### UI
- `ReaderScreen` → `ReaderLayout` (BoxWithConstraints): `Row` veya `Column` içinde mevcut `ZoomableDocument` + yeni `TranslationPane`.
- `TranslationPane` durumları: Yükleniyor (sayfa metni / çeviri, ilerleme), Hazır, Türkçe kitap (metin görünümü), Paket eksik (indirme düğmesi), Hata (mesaj + yeniden dene), Boş sayfa.
- Seçili segmentin kutuları `ZoomableDocument`'a `highlights` olarak geçer.

## Test
- JVM: `TextNormalizer`, `Segmenter`, `SpreadSplitter`, `BookLanguageResolver`, `TranslationRepository` (sahte motor; sıra eşleme, önbellek, iptal, paket eksik), Room 1→2 göçü.
- Rust host testleri: sentetik PDF ile `page_layout` koordinatları, Türkçe karakterler.
- Emülatör (CI): sentetik PDF'lerle çift panel, dokun-vurgula, görünüm seçici, döndürme.
- Yerel gerçek kitap testi (Mac + emülatör, depoya girmez): 4 PDF ile sayfa örnekleri; ölçüm tabloları PROGRESS'e yalnız sayı olarak yazılır.

## Uygulayıcıya bırakılanlar
Süs tespiti eşikleri, kısaltma listesi genişliği, panel oranı, yükleme animasyonu.

## Builder-check kararları (2026-12-23, uygulayıcı kararı)
1. **v5 Latin tanıyıcı nasıl gelir:** Katalog `ocr-ppocr-latin` paketinde yalnız en yüksek öncelikli dosyayı (v6 tiny rec) kurar. OCR paketi kuruluyken uygulama ayrıca katalog girdisindeki URL ve installPath ile `latin_PP-OCRv5_mobile_rec_infer_int8.mnn` ve anahtar dosyasını indirir ("Türkçe OCR kalite paketi"). `book_ocr.rs`, `PpocrEngine::load` fonksiyonunu açık yollarla çağırır: dedektör v6 tiny (ölçüm bu dedektörle yapıldı), tanıyıcı v5 Latin. Dosyalar yoksa v6 tiny kullanılır ve panelde "OCR kalitesi düşük, kalite paketini indir" notu gösterilir. Bindings crate'ine `translator-ocr` (3f0c4d1) ve `image` doğrudan bağımlılık olarak eklenir.
2. **Sıralı çeviri:** Yeni ince dışa aktarım `translate_texts_ordered(from, to, texts) -> Result<Vec<String>, CatalogError>`. Uzunluk ve sıra korunur. Boş girdi boş çıktı verir. Çift yoksa `can_translate` hatası açıkça döner. Kotlin tarafı `canTranslate`'i önceden kontrol eder.
3. **mupdf belge yaşam süresi:** `mupdf::Document` Send değil. `page_layouts(path, indices) -> Vec<PageLayout>` her çağrıda belgeyi açar ve kapatır (sayfa başı 0,2–14 ms ölçüldü). Sonuç Room'a yazılır. Kalıcı açık belge yok, unsafe Send yok.
4. **Koordinat uyumu:** Kitap açılışında mupdf `bounds()` boyutu ile PdfRenderer `pageSizes` karşılaştırılır. Fark %0,5'i aşarsa kutular PdfRenderer boyutuna ölçeklenir ve loglanır. `/Rotate` veya CropBox içeren sentetik test PDF'i eklenir.
5. **Resim kapsama:** stext bayraklarına `PRESERVE_IMAGES` eklenir. `char()` None dönen karakterler atlanır, `char_x` dizileri metindeki karakterlerle birebir hizalı tutulur.
