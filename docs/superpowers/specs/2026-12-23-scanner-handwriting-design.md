# Akıllı belge tarama + Türkçe el yazısı → PDF: tasarım

Durum: builder-check sonrası (2026-12-23). Kaynaklar: `docs/BACKLOG-osmanlica-elyazisi-tarama.md` (§2, §3, §4, §6–§10), tarama/PDF ve Türkçe el yazısı araştırma notları, Osmanlıca notlarından yalnız ek yerleri, M5–M7 tasarımı ve kaynak kod (translator-rs 3f0c4d1, bindings crate, Kotlin). Kullanıcı kararları (2026-12-23): sıra Tarama → Türkçe el yazısı → Osmanlıca → M5–M7; sürüm yalnız CI artifact. AIDL kapatma ve upstream eklerini gizleme M5–M7'ye aittir; burada yoktur.

Bu belge tek bir kilometre taşıdır (kısaca **TE**). İçinde bağımsız teslim edilebilen aşamalar vardır (T0, T1, T2, E1, E2, T3). Osmanlıca kendi tasarımını alır. TE ona temiz ek yerleri bırakır.

## Amaç ve neden
Kullanıcı kâğıt belgeyi ve el yazısı notunu telefonla veya tabletle çeker. Uygulama sayfayı düzeltir, temizler ve PDF yapar. PDF kitaplığa kitap olarak girer. Okuyucu, panel, seslendirme ve vurgu onda da çalışır. El yazısı metne dönüşür. Kullanıcı metni düzeltir, kopyalar, paylaşır.

Hedef demo değildir. Hedef günlük ve güvenilir kullanımdır: çevrimdışı, ücretsiz, açık kaynak, güvenli. Bu yüzden üç kural her kararın üstündedir:
1. Hiçbir sayfa kaybolmaz. Çekilen her görüntü önce diske yazılır, sonra ekranda görünür.
2. Güvenilmez metin güvenilir gibi sunulmaz. Düşük güvenli kelime işaretlenir. Doğrulanmamış el yazısı metni her yerde "doğrulanmadı" notu taşır.
3. Tanıma hatası PDF oluşturmayı asla engellemez. Tanıma yoksa veya başarısızsa PDF görüntü olarak çıkar ve kullanıcıya açıkça söylenir.

## Hedefler
### Tarama (T)
1. Kamera ile çok sayfalı çekim. Galeriden çoklu seçim (Photo Picker).
2. Kenar algılama, otomatik kırpma, elle köşe düzeltme, perspektif ve eğiklik düzeltme.
3. Gölge ve gürültü azaltma; parlaklık, kontrast, keskinlik.
4. Renk modları: Renkli, Gri, Siyah-beyaz. Sayfa başına seçilir.
5. Sayfa düzenleyici: sırala, döndür, sil, yeniden çek, elle kırp, önizle.
6. PDF: Görüntü, Hibrit (görüntü + görünmez metin katmanı), Metin. Otomatik seçim ve elle değiştirme.
7. Boyut/kalite ön ayarı (Küçük, Dengeli, Yüksek) ve tahmini boyut.
8. İstenirse orijinal görüntüler saklanır.
9. Oluşan PDF kitaplığa girer; dışa aktarılır ve paylaşılır.

### El yazısı (E)
10. Türkçe el yazısını tanıma: Türkçe harfler, noktalama, sayı, paragraf.
11. Bütün satırlar korunur. Düşük güvenli satır atılmaz, işaretlenir.
12. Kelime güveni. İki düzey işaret: "kontrol et" ve "okunamadı".
13. İnceleme ekranı: görüntü ile metin yan yana; düzelt, seç, kopyala, yapıştır.
14. Kullanıcı sözlüğü ve düzeltme belleği (kişisel iyileştirme).
15. İsteğe bağlı Türkçe sözcük listesi paketi (hunspell-tr, MIT) ile öneri.

## Hedef dışı
- Osmanlıca tanıma, aktarım ve çeviri (ayrı tasarım).
- Cihaz üzerinde model eğitimi (ince ayar). Neden: G99'da CTC ince ayarı kanıtlanmamış; yüzlerce düzeltilmiş satır ve saatlerce CPU ister; pil ve ısı riski yüksektir. Araştırma maddesi olarak kalır.
- Karakter dil modeli ile CTC ışın araması. Neden: translator-ocr ham olasılıkları dışa vermiyor (aşağıda "Kod gerçekleri"). Upstream değişikliği gerekirdi; kullanıcı upstream PR'ı istemedi (Builder-check kararları).
- Büyük görü-dil modeli (VLM) ile "yavaş mod". 0,6–1 GB bellek, sayfa başı 1–3 dk; 4 GB cihazda rutin yol olamaz.
- PDF/A-2u, kitap sırtı kıvrım düzeltme (unwarp modeli), JBIG2.
- Uygulama içi tam metin arama (bugün kitap içi arama yok). Oluşan PDF'ler başka PDF uygulamalarında aranabilir; `page_texts` ileride aramayı mümkün kılar.
- Ekrana kalemle yazma (dijital mürekkep).

## Anti-hedefler
- Çekilen sayfanın çökme, iptal veya süreç ölümünde kaybolması.
- Düşük güvenli satırın sessizce düşmesi (bugünkü `rec_drop_score` davranışı).
- Doğrulanmamış el yazısının yalnız metin PDF'ine sessizce gömülmesi.
- PDF'e EXIF, GPS, cihaz modeli veya dosya yolu sızması.
- Taramanın model paketine bağımlı olması. Model yoksa elle kırpma ile çalışır.
- 4 GB cihazda bellek taşması; arayüz donması; iptal edilemeyen iş.
- Paylaşılan depoya kullanıcı seçmeden yazmak. Ağa belge veya görüntü göndermek.
- Çalışan özelliklerin (DocAlign, kamera çevirisi, okuyucu, anlatım) bozulması veya yeniden yazılması.

## Kısıtlar
- `minSdk 23`, `targetSdk 36`. Hedef cihaz Galaxy Tab A9 (Helio G99, 4 GB). Telefonlar da desteklenir.
- Yeni yerel kütüphane yok: OpenCV, ML Kit, ONNX Runtime, LiteRT, iText, PdfBox yok. Mevcut MNN, MuPDF, lopdf, subsetter, `image`, `fax` kullanılır.
- APK büyüme bütçesi: ABI başına ≤ 400 KB (Rust filtreleri, PDF yazıcı, UI, gömülü küçük yazı tipi). CI'da `apkanalyzer` ile ölçülür. Sözcük listesi ve modeller APK'ya girmez; katalog paketidir.
- Rust değişikliği yalnız `app/src/main/bindings` crate'inde. translator-rs fork'lanmaz; yalnız public API'si kullanılır.
- Çevrimdışı. Ağ yalnız kullanıcının başlattığı paket indirmesi içindir.
- İzinler: `CAMERA` yalnız tarayıcı açılınca istenir. Galeri Photo Picker ile (izin yok; API < 30'da `ACTION_OPEN_DOCUMENT` yedeği). Yeni depolama izni yok. 20 sayfadan uzun dışa aktarma yeni bir dışa aktarma hizmetinde, mevcut `dataSync` ön plan türüyle sürer; yeni izin yok.
- Geçici dosyalar uygulamaya özel dizindedir ve iş bitince silinir. Kamera çekimi ve galeri görüntüsü içe alınırken tüm üst veri (EXIF/GPS dahil) temizlenir; PDF'e üst veri taşınmaz.
- Model bütünlüğü: özet tablosu uygulamanın kullandığı her dosyayı kapsar (mevcut Türkçe/İngilizce/OCR/TTS paketleri + yeni paketler). Tabloda olmayan URL bozulmaz: boyutla kurulur ve "doğrulanmadı" diye loglanır (T0).
- Tek ağır iş kuyruğu (`HeavyWorkQueue`) ve tek TTS yuvası kuralları korunur. Sayfalar sırayla işlenir, paralel değil.
- Kişisel belge, el yazısı örneği ve düzeltme verisi depoya ve ağa gitmez.

## Kod gerçekleri (doğrulandı)
| Alan | Durum | Sonuç |
|---|---|---|
| Kenar algılama | `translator-align` (MIT): DocAligner LCNet050 MNN, `refine_quad_with_quality` (Sobel + RANSAC, Good/Weak/Bad), `warp` + CLAHE. Kotlin: `catalog.detectDocumentQuad`, `warpDocumentRgba` | Yeniden kullanılır. |
| Model paketi | `support-doc_detect-v1`: `docaligner_lcnet050.mnn`, 1.760.380 B, upstream sunucusu. Katalogda hiçbir dosyada özet yok (`sha256`/`md5` sayısı 0). `PackInstaller` yalnız boyuta bakar | T0'da özet tablosu. Ağırlık lisansı doğrulanmalı. |
| Köşe düzenleyici | `DocAlignActivity.kt` içinde `private QuadEditorCanvas` | Davranış değişmeden ortak dosyaya taşınır. |
| PDF yazma | `translator-pdf` (MIT, lopdf 0.40): `pdf_font_embed::embed_font` subset + Type0/Identity-H + ToUnicode üretir (dosya başı yorum "subset yok" diyor ama kod `subsetter` kullanıyor). lopdf belgeyi bellekte kurar | Akışlı yazıcı bindings'te yazılır. |
| G4 | `fax` 0.2.7 (encoder var), MuPDF `fz_compress_ccitt_fax_g4` var | `fax` birincil; MuPDF çözümü test kâhini. |
| OCR | `book_ocr.rs::ocr_page_lines` satır + güven döner. translator-ocr'da `REC_DROP_SCORE = 0.5` ve harf eşiği `REC_MIN_SCORE = 0.3` özel sabitlerdir; dışarıdan değişmez | El yazısı yolu `recognize_from_strips` yerine public `detect_only_image` + `dewarp_strips` + `recognize_strip_firings` ile kurulur: satır kapısı yoktur. 0,3 altı harfler yine düşer; "boşluk" sezgisiyle işaretlenir. Ham olasılık (logit) public değil. Matbu kelime kutuları için `ocr_page_lines` harf konumlarını da döndürecek biçimde genişletilir (ikinci tanıma yok). |
| Harf konumu | `StripChar { ch, score, at }`; `dewarp_contour_to_strip_rgb_with_map` kaynak koordinat haritası verir | Kelime kutuları sayfa koordinatına çevrilir. |
| Kitaplık | `LibraryRepository.import(openStream, …)`: kopya + SHA-256 + kapak. `BookEntity`'de köken alanı yok. Room sürümü 2 | Room v3: köken sütunları. |
| Okuyucu metni | `PageTextSource`: metin katmanında ≥ 20 gövde harfi varsa `PageOrigin.TEXT`; yoksa görüntülü sayfa OCR'a gider | Hibrit PDF mevcut hattan okunur; vurgu ve anlatım çalışır. |
| Kamera | CameraX 1.4.0; `LiveCameraScreen` GL hattı; kamera açıkken anlatım engelli (`setNarrationBlocked`) | Tarayıcı kendi `ImageCapture`'ını kullanır, aynı engel kuralı. |
| Yazı tipi | `android_font_provider.rs` sistem yazı tipini yazı sistemine göre seçer | Yalnız Metin modunda, izinli aileyle (aşağıda). |
| İzinler | `MANAGE_EXTERNAL_STORAGE`, `SYSTEM_ALERT_WINDOW` upstream içindir (`PermissionHelper`) | TE bunları kullanmaz. Kaldırma kararı M5–M7'de. |

## Yaklaşımlar
1. **Seçilen — mevcut yığın + bindings'te küçük Rust katmanı.** Algılama, warp, OCR, PDF yazı tipi ve katalog yeniden kullanılır. Yeni Rust: filtreler (~300–600 satır), akışlı PDF yazıcı (~300 satır), el yazısı tanıma yolu, metin katmanı. Kotlin: tarama oturumu, ekranlar, inceleme. Neden: APK büyümez, lisans temiz, her parça host testiyle sınanır, upstream'e dokunulmaz. Bedel: filtreleri kendimiz yazar ve ölçeriz.
2. OpenCV + ML Kit Document Scanner: Elendi. OpenCV ABI başına 3–25 MB; ML Kit kapalı kaynak, Google Play hizmetine bağlı, F-Droid/Google'sız cihazda çalışmaz, hat kontrolü vermez. ML Kit el yazısı da okumaz (yalnız matbu veya kalem izi).
3. Android `PdfDocument` + Tesseract/TrOCR: Elendi. `PdfDocument` görünmez metin (3 Tr) yazamaz. Tesseract el yazısında CER ≈ %78. TrOCR'ın Türkçe ağırlığı yok, büyük ve uydurma (halüsinasyon) riski taşır; "kullanıcı yanıltılmaz" kuralıyla çelişir. CTC tanıyıcı görüntüde olmayan metni üretemez.

## Mimari
```
Yakala/İçe al ─► Oturum (Room + dosya) ─► Sayfa işleme (Rust, yazıdan bağımsız)
   ─► Sayfa düzenleyici ─► [Tanıyıcı (takılabilir): Matbu | El yazısı | (Osmanlıca)]
   ─► İnceleme (yalnız el yazısı) ─► PDF yazıcı (Görüntü | Hibrit | Metin)
   ─► Kitaplık (köken üst verisi) ─► Okuyucu / panel / anlatım / paylaş
```
Kotlin paketi `dev.davidv.translator.scan`. Rust modülleri `bindings/src/scan/` altında: `enhance.rs`, `pdf_writer.rs`, `text_layer.rs`, `handwriting.rs`.

### 1. Yakalama ve içe alma
- `ScanCaptureScreen`: CameraX `ImageCapture`, `CAPTURE_MODE_MAXIMIZE_QUALITY`, `ResolutionSelector` ile ~8–12 MP üst sınır. Bitmap bellekte tutulmaz; JPEG doğrudan oturum dizinine yazılır.
- Her çekim: dosya yazılır ve `fsync` edilir → `scan_pages` satırı eklenir → küçük resim görünür. Sıra bu kadar katıdır (Kural 1).
- Çekimden sonra algılama çalışır (T1). Canlı köşe önizlemesi T3'tedir.
- Galeri: `PickMultipleVisualMedia` (en çok 50 görüntü). Görüntü uygulama dizinine kopyalanır.
- Üst veri temizleyici (kamera çekimi ve galeri için aynı): tüm üst veri (EXIF, GPS, XMP, IPTC) atılır. Yön 1 değilse yön piksele uygulanır ve JPEG q92 ile yeniden kodlanır; yön 1 ise üst veri bölümleri kayıpsız atılır. JPEG dışı (HEIC, PNG, WebP) çözülür ve JPEG q92 olarak yazılır.
- Kamera izni: ortak `CameraPermissionGate` (ret → açıklama + "Ayarları aç"; kalıcı ret → yalnız "Ayarları aç"). M5.3 aynı bileşeni canlı kamera için kullanır.
- Tarayıcı açıkken çalan anlatım duraklar, not kalır; çıkınca kendiliğinden başlamaz (M5.3 kuralıyla aynı).
- Oturum türü girişte seçilir: "Belge" veya "El yazısı". Tür yalnız varsayılanları değiştirir (renk modu, tanıyıcı, PDF modu); hat aynıdır.

### 2. Sayfa işleme (Rust, yazıdan bağımsız)
Girdi orijinal JPEG ve sayfa ayarlarıdır. Çıktı işlenmiş görüntüdür. Ayarlar Room'da saklanır; her sayfa orijinalden kayıpsız yeniden üretilebilir. Hat dil veya yazı sistemi bilmez; Osmanlıca aynı hattı kullanır.
1. Çöz: uzun kenar ≤ 3508 px (A4 300 dpi). Tek sayfa bellekte.
2. Algıla: ≤ 1024 px kopyada DocAligner, sonra `refine_quad_with_quality`. Paket yoksa veya kalite `Bad` ise: klasik algılayıcı (aşağıda) → o da yoksa %5 içeri dikdörtgen. Kullanıcı köşeleri her zaman düzeltebilir.
3. Warp: `translator_align::warp`; boyut `suggested_output_dims`; isteğe bağlı A4/Letter oran yakalama.
4. İnce eğiklik: ¼ ölçekli ikili görüntüde ±3°, 0,25° adımla izdüşüm profili araması. 90° döndürme elle (ve varsa OCR yön sınıflandırıcısının önerisi).
5. Aydınlatma/gölge (warp'tan sonra): ¼ ölçekte maksimum filtre + kutu bulanıklık ile arka plan tahmini; `çıktı = I / arkaplan × 255`. Renkte kanal başına.
6. Gürültü: Siyah-beyazda 3×3 medyan; gri/renkte hafif kutu-yönlendirmeli filtre.
7. Ayar: parlaklık, kontrast, keskinlik (ayrılabilir Gauss ile unsharp). CLAHE kendi Rust filtre modülümüzde yazılır (translator-align'ın özel fonksiyonu kullanılmaz). Sıra sabittir: warp → aydınlatma/gölge → CLAHE (gri/renkli) → ikilileştirme (SB).
8. Mod: Renkli (normalize), Gri (luma + normalize + CLAHE), Siyah-beyaz (normalize → Sauvola → 1 bit; CLAHE yok). Sauvola integral görüntüleri şeritler halinde tutulur (8 MP'de tam u64 integral ≈ 128 MB olurdu).
9. Her aşama arasında iptal bayrağı (`AtomicBool`) denetlenir.

Klasik algılayıcı (DocAligner yedeği, ~300 satır Rust): ≤ 640 px gri → Sobel → Hough çizgileri → dört çizgiden dörtgen adayları → alan, dışbükeylik ve kenar desteğiyle puan → `refine_quad_with_quality`. DocAligner ağırlık lisansı doğrulanamazsa varsayılan budur; paket yalnız lisans açıkça izinliyse önerilir.

### 3. Sayfa düzenleyici
- Izgara küçük resimler. Uzun bas + sürükle ile sıralama. TalkBack için "Öne al / Sona al" eylemleri.
- Sayfa eylemleri: Döndür (90°), Kırp (köşe düzenleyici), Mod (Renkli/Gri/SB), Ayar (kaydırıcılar), Yeniden çek (yerine çekim; eski orijinal yeni kaydedilene kadar silinmez), Sil (geri al çubuğu 5 sn; dosya ancak sonra silinir).
- Köşe düzenleyici: `QuadEditorCanvas` `DocAlignActivity`'den `ui/components/QuadEditor.kt`'ye taşınır. Davranış aynı kalır; DocAlign için regresyon testi taşımadan önce yazılır.
- Önizleme: işlenmiş sayfa tam ekran, yakınlaştırma; "Orijinali göster" basılı tutunca.

### 4. Tanıyıcı (takılabilir)
Kotlin arayüzü:
```
interface PageRecognizer {
  val id: String            // "printed-ppocr", "handwriting-tr", ileride "ottoman"
  val version: String       // model dosyası + algoritma sürümü
  fun availability(): Availability   // Ready | NeedsPack(packId, bytes) | Unsupported
  suspend fun recognize(page: ProcessedPage, cancel: CancelToken): RecognizedPage
}
```
`RecognizedPage` yazıdan bağımsızdır: satırlar → kelimeler; her kelime `text` (mantıksal sıra), `quad` (sayfa pikseli), `confidence` (0–1), `level` (OK | CHECK | UNREADABLE); her satırda `direction` (LTR | RTL) ve `script`. JSON olarak oturum dizinine yazılır.
- **Matbu (`printed-ppocr`)**: mevcut `ocr_page_lines` hattı (Türkçede Latin v5). Bindings'teki `ocr_page_lines` harf konumlarını (görsel firings) da döndürür; ikinci tanıma geçişi yoktur. Kelime kutuları bu konumlardan çıkar. Matbu metinde kelime güveni yoktur; yalnız satır puanı kullanılır. Belge oturumunun varsayılanıdır.
- **El yazısı (`handwriting-tr`)**: Bölüm "El yazısı tanıma".
- **Osmanlıca**: ileride üçüncü uygulama olarak eklenir; hat, depolama ve PDF yazıcı değişmez.

### 5. PDF yazıcı (Rust, akışlı)
- Akışlı yazıcı: kendi küçük PDF nesne serileştiricimiz. Başlık yazılır; her nesne yazıldıkça diske eklenir; bellekte yalnız nesne konumları tutulur; sonda xref ve trailer. Yazı tipi nesneleri yazı tipi başına küçük bir geçici lopdf `Document` içinde kurulur (`embed_font`), sonra nesneleri yeniden numaralanarak akışa kopyalanır. Bellek bir sayfa + yazı tipi nesneleriyle sınırlıdır.
- Görüntü: JPEG bir kez kodlanır ve `/DCTDecode` ile olduğu gibi gömülür. Siyah-beyaz: CCITT G4 (`/CCITTFaxDecode`, `K -1`).
- Sayfa boyutu: görüntü pikseli ÷ ön ayar dpi → punto. MediaBox görüntüyle aynı oran.
- Ön ayarlar:

| Ön ayar | Renkli/Gri dpi, JPEG | SB | Tahmini A4 sayfa |
|---|---|---|---|
| Küçük | 150, q60 | G4 300 dpi | SB 30–80 KB, gri 100–200 KB |
| Dengeli (varsayılan) | 200, q75 | G4 300 dpi | SB 30–80 KB, gri 150–300 KB, renkli 250–500 KB |
| Yüksek | 300, q85 | G4 300 dpi | gri 400–800 KB |

- **Görünmez metin katmanı (Hibrit)**: `BT 3 Tr … ET`. Her kelime kendi `Tm`'i ile kutusunun sol-alt köşesine yerleşir; `Tz` (yatay ölçek) kelime genişliğini kutuya eşitler; eğik satırda `Tm` döndürmesi kullanılır. Kelimeler arasına açık bir boşluk karakteri (U+0020) yazılır; böylece çıkarımda kelimeler birleşmez.
- Katman kuralları: OK ve CHECK kelimeler tanındığı gibi yazılır (CHECK inceleme ekranında görünür biçimde işaretlidir). UNREADABLE kelimeler katmana yazılmaz; metin uydurulmaz. Anlatım eksik kelimeyi atlar. "Doğrulanmadı" sayfa notu kullanıcı inceleyene kadar kalır.
- Katman yazı tipi: kendi ürettiğimiz tek glifli küçük TrueType ("glifsiz yazı tipi" yaklaşımı; Tesseract'taki fikir, kod kopyalanmaz). Her karakter aynı glife gider; CID = Unicode kod birimi; `/CIDToGIDMap /Identity`; sabit glif genişliği 500 (`/DW 500`), kutuya uyum `Tz` ile; ToUnicode birebir eşler. Glif tam em yüksekliğinde bir dikdörtgendir; böylece MuPDF `ACCURATE_BBOXES` sıfır kutu üretmez. Yararı: yazı sisteminden bağımsız (Türkçe, Arapça harfli Osmanlıca), cihaz yazı tipine ve lisansına bağlı değil, birkaç yüz bayt.
- ı/İ ayrı kod noktası kalır; ToUnicode'da büyük/küçük harf dönüşümü yoktur.
- RTL ek yeri: `direction = RTL` kelimede karakterler görsel sırayla yazılır; MuPDF çıkarımı (`reverse_bidi_line`) mantıksal sıraya çevirir. T2'de sentetik Arapça kelime ile gidiş-dönüş testi bu yeri şimdiden kanıtlar.
- Seçim ve arama bizim MuPDF tabanlı okuyucumuzda, anlatım vurgusu da kelime kutularında testle doğrulanır.
- **Metin modu (görünür)**: kullanıcının doğruladığı metin, sayfa düzeninde paragraf olarak dizilir; `pdf_font_embed::embed_font` ile subset gömülür. Yazı tipi yalnız lisansı bilinen sistem dosyalarından seçilir (Roboto: Apache-2.0, Noto: OFL; dosya adı izin listesi). Bulunamazsa Metin modu kapalıdır ve nedeni yazılır. "Orijinal sayfaları ekle" varsayılan açıktır: her metin sayfasından sonra görüntü sayfası gelir. Kapatılırsa uyarı gösterilir.
- Üst veri: Producer "OkumaHane", CreationDate, Title. Özel anahtarlar (`/OkumaHaneOrigin`, sayfa başı mod ve doğrulanma durumu, tanıyıcı kimliği). Doğrulanmamış el yazısında `/Subject`: "Metin katmanı otomatik el yazısı tanımadır; doğrulanmadı." EXIF, GPS, cihaz modeli, dosya yolu yazılmaz.
- Doğrulama: yazım bitince MuPDF ile açılır; sayfa sayısı ve ilk sayfa çizimi denetlenir. Başarısızsa dosya silinir, oturum aynen kalır.

### 6. PDF modu kuralı (sayfa başına)
| Durum | Otomatik mod |
|---|---|
| Tanıma yok, başarısız, iptal, paket yok veya metin bulunamadı | Görüntü |
| Matbu tanıma tamam | Hibrit |
| El yazısı tanıma tamam (doğrulanmış veya değil) | Hibrit |
| El yazısı sayfası incelendi, işaretli kelime kalmadı veya ≤ %2 | Hibrit; Metin modu önerilir (otomatik seçilmez) |
- Elle değiştirme her zaman vardır; belge karışık modda olabilir.
- Görüntü moduna düşüş sessiz olmaz: dışa aktarma özetinde "3 sayfa aranamaz (metin tanınamadı)" yazar.
- Doğrulanmamış el yazısı hiçbir zaman otomatik olarak Metin moduna girmez.

## El yazısı tanıma
### Hat
1. Sayfa işleme (Bölüm 2). Çizgili/kareli kâğıtta isteğe bağlı çizgi silme (uzun ince yatay/dikey morfolojik açma), yalnız tanıma kopyasında; PDF'teki görüntü değişmez.
2. Algılama: mevcut DB algılayıcı, `detect_only_image(Still)`.
3. Satır düzeltme: aynı taban çizgisindeki kutular birleşir (dikey örtüşme > medyan yüksekliğin %50'si, küçük yatay aralık); medyanın 1,8 katından yüksek kutu yatay izdüşümle bölünür. Algılayıcı hiçbir şey bulamazsa ikili sayfada izdüşüm ile satır kesilir.
4. Tanıma: `dewarp_strips` + satır başına `recognize_strip_firings`. Satır kapısı yoktur; her satır korunur. Tanıyıcı oturumu yeniden kullanılır; şerit genişlikleri kovalara yuvarlanır (MNN yeniden boyutlandırma maliyeti sınırlı kalır). Uzun satırlar, bindings'teki üretim bölme mantığı yeniden kullanılarak boşluklardan bölünür.
5. Tanıyıcı: temel model mevcut PP-OCRv5 Latin tanıyıcıdır (Türkçe kalite paketi, zaten kullanılıyor). PP-OCRv6 small yalnız çevrimdışı ölçüm aracında denenir; CJ paketi üzerinden uygulamaya hiç gönderilmez.
6. Kelime: satır boşluklardan bölünür. Kelime kutusu = ilk/son harfin `at` kesri × şerit genişliği → kaynak haritası → sayfa pikseli.
7. Okuma sırası ve paragraf: mevcut `OcrLayout` kuralları, el yazısı için daha gevşek girinti toleransı.

### Kelime güveni
- Ham güven = kelimedeki **en düşük** harf puanı.
- Boşluk cezası: komşu iki harfin `at` aralığı satır medyanının 2,5 katını aşıyorsa arada düşmüş harf olabilir (0,3 altı harfler translator-ocr'da atılır); kelime CHECK olur.
- Sözcük kanıtı (E2): kelime sözlükte veya kullanıcı sözlüğündeyse yükselir; sözlük dışıysa düşer.
- Eşikler değerlendirme setinde ayarlanır: işaretsiz kelimelerin ≥ %95'i doğru olmalı. Ayardan önce geçici eşikler: OK ≥ 0,80; CHECK 0,45–0,80; UNREADABLE < 0,45.
- Sayfa özeti kullanıcıya gösterilir: "23 kelime kontrol bekliyor".

### İnceleme ekranı
- Görüntü ile düzenlenebilir metin. Metin kelimeye dokununca görüntüde kutusu vurgulanır; görüntüde kutuya dokununca metinde kelime seçilir.
- CHECK sarı alt çizgi, UNREADABLE kırmızı kesik çerçeve; renk tek başına anlam taşımaz (simge + TalkBack etiketi "kontrol et").
- Kelimeye dokununca öneri şeridi: tanıyıcı metni, Türkçe harf geçişleri (ı/i, s/ş, c/ç, g/ğ, o/ö, u/ü) ile sözlükte bulunan biçimler, düzeltme belleğinden öneriler. Öneri hiçbir zaman kendiliğinden uygulanmaz.
- "Doğru" (işareti kaldırır), "Sözlüğe ekle", serbest düzenleme. Seç, kopyala, yapıştır standart metin alanıyla.
- "Sonraki işaret" düğmesi. Sayfa durumu: İncelenmedi / Kısmen / İncelendi.
- Düzeltme kelime kutusunu korur (metin değişir, geometri kalır). Satır ekleme/silme serbest metindir; yeni satırın kutusu yoksa Hibrit katmanda satırın kutusuna orantılı yayılır.

### Kişisel iyileştirme (gerçekçi kapsam)
1. Kullanıcı sözlüğü: eklenen ve düzeltilen kelimeler (adlar, yerler, terimler). Güveni ve öneriyi etkiler.
2. Düzeltme belleği: (tanınan → düzeltilen) çiftleri ve sayıları. Aynı hata tekrar edince öneri olarak gelir.
3. İsteğe bağlı yerel ölçüm: kullanıcı düzelttiği sayfalar için CER/WER'i cihazda görür. Veri cihazdan çıkmaz.
- Hepsi uygulamaya özel depodadır, Ayarlar'dan silinebilir, yedeğe girmez (`noBackupFilesDir`/Room `allowBackup` dışı).

### Türkçe sözcük listesi paketi (E2)
- Kaynak: `tdd-ai/hunspell-tr` (MIT). Derleme zamanında (CI, Mac) kelime biçimleri üretilir, sıklığa göre 200–500 bin biçimle sınırlanır, sıkıştırılmış trie olarak paketlenir (~2–5 MB tahmini).
- Katalogda ayrı paket "Türkçe el yazısı sözlüğü"; boyut indirmeden önce gösterilir; silinebilir; SHA-256 doğrulanır.
- Barındırma (kullanıcı kararı): fork'ta yalnız model paketleri için GitHub Release (APK değil); SHA-256 doğrulanır. İlk yüklemeden önce varlıklar hazırlanır ve kullanıcıdan yayın onayı alınır. E1 pakete bağlı değildir.

## Veri modeli ve depolama
Room v2→v3 elle yazılmış göç (`Migration`) + `MigrationTestHelper` testi:
- `books` + `origin` (`TEXT NOT NULL DEFAULT 'imported'`; değerler `imported` | `scan` | `handwriting`) + `originMeta` (JSON, boş olabilir: sayfa başı mod, tanıyıcı kimliği/sürümü, doğrulanma durumu, işaret sayısı).
- `scan_sessions`: id, başlık, tür (`DOCUMENT` | `HANDWRITING`), durum (`DRAFT` | `EXPORTING` | `DONE`), ön ayar, orijinalleri sakla, oluşturma/güncelleme zamanı, bağlı `bookId`.
- `scan_pages`: oturum, sıra, orijinal yol, köşeler, döndürme, renk modu, filtre parametreleri (JSON), işlenmiş yol + sürüm, tanıma JSON yolu, inceleme durumu, PDF modu (otomatik/elle).
- `user_words` (kelime, kaynak, zaman) ve `corrections` (tanınan, düzeltilen, sayı, son kullanım).
- Dosyalar: `noBackupFilesDir/scan/<oturum>/orig_N.jpg`, `proc_N.(jpg|png)`, `rec_N.json`. Yazım önce geçici ada, sonra atomik yeniden adlandırma.
- Taslaklar asla kendiliğinden silinmez. Tarayıcı girişinde "Yarım kalan taramalar" listelenir. Yalnız satırı olmayan artık dosyalar silinir (açılışta, `cleanupOrphans` ile birlikte).
- PDF kaydedilince: orijinaller "Orijinalleri sakla" açıksa `books/<id>_orig/` altına taşınır ve kitapla birlikte silinir; kapalıysa oturum dizini silinir. Varsayılan: Belge'de kapalı, El yazısı'nda açık (el yazısının kayıpsız tek kaydı görüntüdür). Ekranda kapladığı alan gösterilir.
- Kotalar: oturum başına en çok 200 sayfa; işlem öncesi boş alan denetimi (`MIN_FREE_BYTES` + tahmini çıktı). Tarama dizini M6.4 "Depolama" ekranında ayrı satır olur.

## Arayüz akışları
### Telefon, dikey
```
┌ Tara ───────── [Belge|El yazısı] ┐   ┌ Sayfalar (4) ────── [PDF yap] ┐
│                                   │   │ [1] [2] [3] [4]               │
│        kamera önizlemesi          │   │ [+ Çek] [+ Galeri]            │
│                                   │   │                               │
│                                   │   ├───────────────────────────────┤
│ [Galeri]     ( ● )     [▣ 4  ›]   │   │ Döndür Kırp Mod Ayar Yeniden Sil│
└───────────────────────────────────┘   └───────────────────────────────┘
```
Çekimden sonra köşe düzenleyici kısa süre açılır ("Kabul" / "Düzelt"); "Hep kabul et" seçilebilir.

### Tablet, yatay (Tab A9 ≈ 1006×600 dp)
```
┌ Tara ─────────────────────────────────────── [Belge|El yazısı] ┐
│                                            │ Sayfalar (4)      │
│            kamera önizlemesi               │ [1]  [2]          │
│                                            │ [3]  [4]          │
│                         ( ● )   [Galeri]   │ [PDF yap]         │
└────────────────────────────────────────────┴───────────────────┘
```
### İnceleme (el yazısı)
Okuyucunun yerleşim kuralı yeniden kullanılır: içerik alanı ≥ 840 dp veya genişlik > yükseklik ise yan yana; değilse görüntü üstte %45, metin altta %55.
```
┌ Sayfa 2/4 · 7 kelime kontrol bekliyor ─── [‹] [›] [Sonraki işaret] ┐
│ [görüntü, kutu vurgusu]       │ Bugün sabah ~~annemle~~ çarşıya    │
│                               │ gittik. Fiyatlar [?] yükselmiş.    │
│                               │ ┌ annemle · anneme · [Sözlüğe ekle]  │
└───────────────────────────────┴────────────────────────────────────┘
```
### PDF yap sayfası
PDF türü (Otomatik / Görüntü / Hibrit / Metin, sayfa başı özet), Kalite (Küçük / Dengeli / Yüksek + tahmini boyut), Başlık (varsayılan "Tarama 23 Ara 2026 14.05"), Orijinalleri sakla, Kitaplığa ekle (açık), sonra "Kaydet…" (SAF `CreateDocument`) ve "Paylaş". Dikey ve yatayda tek sütun; tablette ortada en çok 600 dp.

Erişilebilirlik: 48 dp hedef, tüm düğmelerde Türkçe etiket, büyük yazıda kırpılma yok, deklanşör ses tuşu ile de çalışır. Tüm metinler tr + en kaynaklarında.

## Entegrasyon
- **Kitaplık**: PDF `LibraryRepository.import` ile eklenir; sonra `origin` ve `originMeta` yazılır. Kitap kartında küçük simge: "Tarama" / "El yazısı".
- **Okuyucu**: değişiklik yok; PDF PdfRenderer ile çizilir (DCT ve G4 desteklenir).
- **Metin hattı**: Hibrit sayfa metin katmanından `PageOrigin.TEXT` olarak okunur. `origin != IMPORTED` kitapta metin katmanı yetkilidir: kısa sayfada da (< 20 harf) yeniden OCR yapılmaz. Görüntü modundaki sayfa mevcut taranmış kitap yolundan (OCR) okunur.
- **Panel, çeviri, seslendirme, vurgu, kaldığı yer**: metin katmanı olduğu için mevcut hatla çalışır. Vurgu kutuları kelime kutularından gelir. Türkçe metin çevrilmez (mevcut kural).
- **Doğrulanmamış el yazısı**: okuyucu ve panelde sayfa başı not: "Bu sayfanın metni el yazısından otomatik tanındı, doğrulanmadı." Notta "İncele" eylemi inceleme ekranını açar (oturum varsa). İncelemeden sonra PDF yeniden yazılır: yeni `LibraryRepository.replaceScanFile(bookId, tempFile)` geçici dosyayı yazar, `fsync` eder, atomik yeniden adlandırır, `sha256`/`fileSize`/`pageCount`'u günceller ve metin revizyonunu artırır. Revizyon değişince `page_texts` ve çeviri önbelleği geçersiz olur; `DocumentKeeper`/PdfRenderer belgeyi yeniden açar. Kitap kimliği ve okuma konumu korunur.
- **Seç/kopyala**: panelde mevcut; dış PDF uygulamalarında metin katmanıyla.
- **Paylaş/dışa aktar**: SAF `CreateDocument("application/pdf")` ve FileProvider paylaşımı (mevcut). Tek tek sayfa görüntüsü paylaşımı EXIF'siz yeniden kodlanmış dosyayla.
- **Paketler**: DocAligner, Latin v5 kalite paketi ve sözlük paketi mevcut Dil/paket yöneticisinde görünür; boyut önce gösterilir; silinebilir.
- **Ağır iş**: sayfa işleme ve tanıma `HeavyWorkQueue` öncelik 2 (görünen iş). Anlatım TTS'i (öncelik 0) önde kalır. Tarayıcı ekranı açıkken anlatım zaten durur. Tanıma OCR motor önbelleğini kitap OCR'ı ile paylaşır; tek model kopyası.
- **M5–M7 ilişkisi** (yinelenen iş yok): `CameraPermissionGate` ve geçici dosya temizleyici (`TempFileJanitor`) burada yazılır; M5.3 onları kullanır. Paket özet doğrulaması burada (T0) kurulur; M7.3 yalnız kalan paketleri ve dfki kaydını ekler. Yeni ekranlar M6.1 ekran matrisine, yeni bileşenler M7.4 lisans envanterine eklenir. `DocAlignActivity` M5.3'te olduğu gibi yalnız regresyon testi alır. M5–M7 tasarımındaki "M5–M7 tarama kodu eklemez" maddesi sıra değişikliğiyle uyumludur; o planın yazımında bu ilişki not edilir.

## Hata, iptal ve ilerleme
| Durum | Davranış |
|---|---|
| Kamera izni yok | Açıklama + "Ayarları aç"; galeri yine çalışır |
| Kamera açılamadı / yakalama hatası | "Kamera açılamadı." + "Tekrar dene"; sistem kamerası `ACTION_IMAGE_CAPTURE` yedeği (uygulama dosyasına) |
| Algılama paketi yok | Elle kırpma ile devam; bir kez "Otomatik kenar bulma için 1,8 MB paket indir" önerisi |
| Kenar bulunamadı | %5 içeri dikdörtgen + "Köşeleri elle ayarlayın" |
| Tanıma paketi yok | Görüntü PDF'i yapılabilir; "Metin tanıma için paket indir" |
| Tanıma hatası / iptal | Sayfa Görüntü moduna düşer, özette yazar |
| Disk dolu | İş başlamaz veya durur; yarım çıktı silinir; oturum korunur; "Yer açın" + Depolama |
| Bellek düşük (`onTrimMemory`) | Önbellekler boşalır; işleme tek sayfa ile sürer |
| Süreç öldü | Taslak ve sayfalar kalır; `EXPORTING` durumundaki oturum `DRAFT`'a döner, yarım PDF silinir |
- İptal: Kotlin `Job` + Rust `CancelToken` (uniffi nesnesi, `AtomicBool`); sayfalar ve aşamalar arasında denetlenir. İptal ≤ 1 sayfa süresinde sonuç verir.
- İlerleme: sayfa başına geri çağrı; "Sayfa 3/12 · metin tanınıyor". Dışa aktarma uygulama içi coroutine olarak ilerleme ve iptal ile çalışır. Yalnız 20 sayfadan uzun dışa aktarma yeni bir dışa aktarma `ForegroundService`'inde (`dataSync` türü) sürer; bildirimde iptal vardır. 6 saatlik `dataSync` sınırı bu iş için önemsizdir.

## Performans hedefleri (G99 tahmini; cihazda ölçülür)
| Ölçü | Hedef |
|---|---|
| Deklanşörden küçük resme | ≤ 1,0 sn |
| Algılama + iyileştirme (≤ 1024 px) | ≤ 80 ms |
| Warp + filtreler, 8 MP sayfa | Renkli/Gri ≤ 1,0 sn; SB ≤ 1,2 sn |
| Matbu tanıma | 1–3 sn/sayfa |
| El yazısı tanıma (20–30 satır) | 1–4 sn/sayfa |
| PDF yazımı (tanıma hariç) | ≤ 0,3 sn/sayfa |
| 20 sayfa Hibrit uçtan uca | ≤ 90 sn |
| İşleme sırasında ek tepe PSS | ≤ 200 MB |
| PDF yazıcı belleği | bir sayfa + yazı tipi nesneleriyle sınırlı, ≤ 50 MB |
| Pil | Tarayıcı dışında kamera ve analiz yok; duraklatınca CameraX bırakılır; 2–4 iş parçacığı |
Emülatör sayıları PROGRESS'e "emülatör" etiketiyle yazılır; cihaz değeri sayılmaz.

## Güvenlik ve gizlilik
- [ ] Ağa belge/görüntü gitmez; TE yeni ağ çağrısı eklemez (yalnız paket indirmesi).
- [ ] Yeni izin yok; `CAMERA` kullanımda; Photo Picker; depolama izni yok.
- [ ] Geçici ve oturum dosyaları `noBackupFilesDir` altında; paylaşılan depoya yalnız SAF ile kullanıcı seçimiyle yazılır.
- [ ] Üst veri temizliği (kamera ve galeri aynı temizleyici); test `GPS*`, `Make`, `Model` etiketlerinin yokluğunu doğrular (içe alınan görüntü, paylaşılan görüntü, PDF).
- [ ] `books/` yedek dışıdır (mevcut); `books/<id>_orig/` de bu kapsamda olduğu doğrulanır.
- [ ] PDF üst verisinde dosya yolu, cihaz adı, kullanıcı adı yok.
- [ ] Paketler SHA-256 ile doğrulanır; uyuşmazlıkta dosya silinir, Türkçe hata; katalog yalnız HTTPS.
- [ ] Oluşan PDF yeniden açılırken mevcut MuPDF sınırları (M7.1) geçerli.
- [ ] Günlüğe kitap metni, tanınan metin, dosya adı, URI yazılmaz.
- [ ] Kullanıcı sözlüğü ve düzeltmeler yedeğe girmez; Ayarlar'dan silinir.
- [ ] Değerlendirme yalnız sentetiktir; gönüllü veya kişisel el yazısı örneği toplanmaz. Kişisel notlar depoya girmez (`.gitignore` + CI kontrolü: `eval-data/` yolu reddedilir).
- [ ] Üçüncü taraf kod (hunspell-tr üretici betikleri dahil) incelenmeden çalıştırılmaz.

## Lisanslar
| Bileşen | Kod | Ağırlık/veri | Durum |
|---|---|---|---|
| translator-align, translator-pdf, translator-ocr | MIT | — | Doğrulandı (Cargo.toml) |
| DocAligner LCNet050 (DocsaidLab) | Apache-2.0 | **Doğrulanmalı** | Belirsizse klasik algılayıcı varsayılan; paket önerilmez |
| PP-OCRv5/v6 tanıyıcılar | Apache-2.0 | Apache-2.0 | Model kartından yeniden teyit |
| MNN | Apache-2.0 | — | Mevcut |
| MuPDF / mupdf-rs | AGPL-3.0 | — | Mevcut; GPL-3.0 ile birleşim izinli |
| lopdf, subsetter, image, fax | MIT / MIT-Apache | — | Mevcut bağımlılık ağacında |
| Glifsiz katman yazı tipi | Kendi üretimimiz (GPL-3.0) | — | Yeni |
| Roboto / Noto (yalnız Metin modu, sistemden) | Apache-2.0 / OFL-1.1 | — | Gömme izinli; izin listesi |
| hunspell-tr (E2) | MIT | MIT | Atıf Lisanslar ekranına |
Lisansı doğrulanamayan bileşen "doğrulanamadı" olarak DECISIONS'a yazılır ve kullanılmaz.

## Değerlendirme
### El yazısı (CER/WER)
- Ölçüm aracı: `tools/eval/htr` (Rust host ikilisi): görüntü + doğru metin → tanıyıcı → CER, WER, Türkçe harf hata oranı (ı/i, İ/I, ş/s, ç/c, ğ/g, ö/o, ü/u karışıklık tablosu), güven kalibrasyonu (işaretsiz kelimelerin doğruluğu), sayfa süresi.
- Sentetik set: kamu malı/CC0 Türkçe metin, Türkçe glifi doğrulanmış OFL el yazısı yazı tipleri, eğim/titreme/kâğıt dokusu, telefon bozulmaları (bulanıklık, gölge, perspektif). Üretici betik depoda, çıktı depoda değil. CI'da 50 sayfalık küçük alt küme duman testi.
- Gönüllü veya kişisel örnek yoktur (kullanıcı kararı). Değerlendirme yalnız sentetik örneklerle yapılır.
- Dürüstlük notu: sentetik veride ölçülen CER iyimserdir. Gerçek el yazısında doğruluk daha düşük olabilir. Gerçek doğruluk, kullanıcının cihazda yapacağı testtir ve "bekliyor" olarak raporlanır.
- Kişisel notlar hiçbir zaman sete girmez.
- Kabul ölçütü (E1 bitişi): ölçüm aracı çalışır; v5 Latin (temel) ile v6 small kıyası sentetik sette raporlanır; eşikler "işaretsiz kelime ≥ %95 doğru" hedefine göre ayarlanır. Eşikler sentetik sette ayarlanır, gerçek yazıda cihazda yeniden bakılır. Ham CER hedefi koymayız; tahmini aralık temiz el yazısında %10–25, el yazısı karalamasında %40–70'tir ve dürüstçe gösterilir.

### Tarama kalitesi
- Sentetik fotoğraf seti: temiz sayfa görüntüsü masa dokusuna perspektif, gölge, düşük ışık ve bulanıklıkla yerleştirilir; köşeler bilinir. CI'da çalışır.
- Ölçüler: köşe hatası (köşegenin %'si; hedef medyan ≤ %1,5, %95'lik ≤ %4), algılama başarısı (Good/Weak/Bad dağılımı), SB için F-ölçüsü (temiz ikiliye göre), işlenmiş sayfada matbu OCR CER'i (işlemesize göre düşmeli), sayfa başı bayt.
- Kendi çektiğimiz kamu malı belge fotoğrafları (eğik, gölgeli, loş) yerel set olarak tutulur; depoya girmez.

## Test stratejisi
- JVM: PDF modu kuralı, oturum durum makinesi (DRAFT/EXPORTING/DONE, süreç ölümü), kota ve boş alan, EXIF temizleyici, öneri üretimi (Türkçe harf geçişleri), düzeltme belleği.
- Rust host (Mac `mac-check.sh` + CI): homografi gidiş-dönüş; aydınlatma normalizasyonu sentetik gölgede; Sauvola şerit = tam integral sonucu; G4 kodla → MuPDF ve `fax` ile çöz = girdi; akışlı yazıcı 300 sayfada bellek bir sayfa + yazı tipi nesneleriyle sınırlı; boşluk karakteri sayesinde kelimeler ayrı çıkar; UNREADABLE kelime katmanda yok; MuPDF ile metin çıkarımı "ılık", "İstanbul", "ŞĞÜÇÖ" aynen; çıkarılan kelime kutuları ile OCR kutuları IoU ≥ 0,8; metin katmanlı ve katmansız çizim piksel olarak aynı; Arapça sentetik kelime RTL gidiş-dönüşü mantıksal sırada; PDF üst verisinde yasak alan yok; klasik algılayıcı sentetik sette.
- Robolectric: kamera izin akışı, düzenleyici görünüm modeli (sırala, sil-geri al, yeniden çek), inceleme ekranı modeli, Room v2→v3 göçü.
- CI emülatör (enstrümantasyon): sentetik görüntülerle oturum → işleme → Hibrit PDF → kitaplık → okuyucuda metin paneli dolu → anlatım ilk cümle vurgusu; Görüntü moduna düşüş (paket yokken); iptal ve süreç ölümü sonrası taslak; `DocAlignActivity` regresyonu; ekran görüntüsü testleri telefon ve tablet boyutu, dikey ve yatay.
- Yerel emülatör turları: 5554 (tabA9, release) ve 5556 (t14, debug); her ikisinde dikey ve yatay; galeri içe alma (`adb push` sentetik görüntü), sanal sahne kamerası, büyük yazı, TalkBack kısa turu, uçak modu.
- Her görev: önce kırmızı test, sonra yeşil; ktlint ve detekt temiz; CI yeşil olmadan görev kapanmaz.

## Yalnız cihazda (Tab A9 ve bir telefon) — bekliyor
- Gerçek kamera: odak, loş ışık, gölge, kâğıt türleri; algılama başarısı; deklanşör gecikmesi.
- Gerçek el yazısı (kullanıcının kendi denemesi, veri cihazda kalır): doğruluk, işaret kalibrasyonu, inceleme akıcılığı.
- Performans tablosunun tüm değerleri, tepe PSS, ısı ve pil (50 sayfalık oturum).
- Samsung CameraX tuhaflıkları; sistem kamerası yedeği.
- Oluşan PDF'in başka uygulamalarda (Samsung Notes, Drive PDF görüntüleyici) arama ve seçimi.

## Aşamalar (her biri tek başına teslim edilebilir)
- **T0 — Temel**: paket SHA-256 özet tablosu (`assets/pack_digests.json`, URL + boyut → indirilen baytların özeti, açmadan önce; uygulamanın kullandığı her dosya; tabloda olmayan URL boyutla kurulur ve "doğrulanmadı" loglanır; CI yalnız testlerin kullandığı paketlerin özetini doğrular) ve `PackInstaller`'da taşımadan önce doğrulama; `TempFileJanitor`; `CameraPermissionGate`; Room v2→v3 elle göç (köken sütunları, tarama tabloları) + `MigrationTestHelper`; `QuadEditorCanvas` taşıma (+ DocAlign regresyon testi); DocAligner ağırlık lisansı kararı.
- **T1 — Tarayıcı**: çekim, galeri, algılama (+ klasik yedek), warp, eğiklik, filtreler ve modlar, düzenleyici, Görüntü PDF'i (JPEG + G4, akışlı yazıcı), kitaplığa ekleme, paylaş/kaydet, orijinal saklama, taslaklar. Okuyucu taranmış kitap yolundan OCR ile okur.
- **T2 — Hibrit PDF**: matbu tanıyıcı uyarlayıcısı ve kelime kutuları, glifsiz yazı tipi, görünmez katman, RTL gidiş-dönüş testi, otomatik mod kuralı, ön ayarlar ve tahmini boyut, yeni dışa aktarma ön plan hizmeti (> 20 sayfa), metin katmanı yetkisi (`origin`).
- **E1 — El yazısı**: el yazısı tanıyıcı yolu (satır kapısız), satır düzeltme, kelime güveni, inceleme ekranı, kullanıcı sözlüğü, düzeltme belleği, Metin modu (izinli sistem yazı tipi + orijinal sayfa eki), "doğrulanmadı" notu ve `replaceScanFile` ile yeniden yazım, ölçüm aracı + sentetik set, v5/v6 kıyası (yalnız araçta).
- **E2 — Sözlük**: hunspell-tr paketi, Türkçe harf geçişi önerileri, sözlük kanıtı ile güven, kalibre eşikler. Paket fork GitHub Release'ten; ilk yükleme kullanıcı onayıyla.
- **T3 — İsteğe bağlı cila**: canlı köşe önizlemesi (`ImageAnalysis` ≤ 5 fps, yalnız tarayıcıda), çizgili kâğıt çizgi silme ayarı, otomatik çekim (köşeler sabitse). Ölçüm bütçesi tutarsa yapılır.

## Uygulayıcıya bırakılanlar
Filtre çekirdek boyutları ve Sauvola `k`, eğiklik arama adımı, klasik algılayıcının puan ağırlıkları, küçük resim boyutu, geri al süresi, ön ayarların kesin dpi/kalite değerleri (tablo aralığında, ölçüme göre), ilerleme metinleri, glifsiz yazı tipini üretme yolu (betik veya kod), simgeler.

## Builder-check kararları (2026-12-23)
1. Paket barındırma: fork'ta yalnız model paketleri için GitHub Release (APK değil); SHA-256 doğrulanır. Varlıklar hazırlanır; ilk yükleme kullanıcı onayıyla. (kullanıcı)
2. El yazısı değerlendirmesi yalnız sentetik örneklerle; gönüllü veya kişisel örnek yok. Sentetik CER iyimserdir; gerçek doğruluk kullanıcının cihaz testidir, "bekliyor". (kullanıcı)
3. Ham CTC olasılıkları için upstream translator-rs PR'ı yok; yeni API gerekmez. (kullanıcı)
4. Akışlı PDF yazıcı: kendi küçük nesne serileştiricimiz (başlık, diske akan nesneler ve konumları, xref, trailer). Yazı tipi nesneleri küçük geçici lopdf belgesinde kurulur, yeniden numaralanıp akışa kopyalanır. Bellek bir sayfa + yazı tipi nesneleriyle sınırlı. (benim kararım)
5. Matbu kelime kutuları: bindings `ocr_page_lines` görsel harf konumlarını da döndürür; ikinci tanıma yok. Matbu metinde kelime güveni yok, yalnız satır puanı. (benim kararım)
6. El yazısı tanıyıcı: temel model mevcut Latin v5. v6 small yalnız çevrimdışı ölçüm aracında; CJ paketiyle gönderilmez. Uzun satırlar üretimdeki bölme mantığıyla boşluktan bölünür; oturum yeniden kullanılır; genişlik kovaları. (benim kararım)
7. Özet tablosu uygulamanın kullandığı her dosyayı kapsar. Tabloda olmayan URL boyutla kurulur ve "doğrulanmadı" loglanır (upstream paketleri bozulmaz). Özet indirilen baytlar üzerindedir (açmadan önce). CI yalnız testlerin kullandığı paketleri doğrular. (benim kararım)
8. Hibrit katman: CHECK kelimeler tanındığı gibi yazılır ve inceleme ekranında görünür işaretlidir. UNREADABLE kelimeler katmana yazılmaz; anlatım onları atlar. "Doğrulanmadı" notu inceleme yapılana kadar kalır. (benim kararım)
9. Katmanda kelimeler arasında açık boşluk karakteri; `/CIDToGIDMap /Identity`; sabit glif genişliği 500 + `Tz`. Seçim/arama ve anlatım vurgusu okuyucumuzda testle doğrulanır. (benim kararım)
10. EXIF: yön ≠ 1 ise piksele uygulanır ve JPEG q92 ile yeniden kodlanır; tüm üst veri atılır; kamera ve galeri için aynı temizleyici. (benim kararım)
11. CLAHE kendi Rust filtre modülümüzde. Sıra: warp → aydınlatma/gölge → CLAHE (gri/renkli) → ikilileştirme (SB). (benim kararım)
12. İnceleme sonrası yeniden yazım: `LibraryRepository.replaceScanFile(bookId, tempFile)` (geçici yaz, `fsync`, atomik ad değiştir, `sha256`/`fileSize`/`pageCount` güncelle, metin revizyonunu artır); `DocumentKeeper`/PdfRenderer revizyon değişince yeniden açar. (benim kararım)
13. Dışa aktarma: uygulama içi coroutine, ilerleme ve iptal. Yalnız 20 sayfadan uzunsa yeni dışa aktarma `ForegroundService`'i (`dataSync`). (benim kararım)
14. Room v2→v3 elle göç (`origin TEXT NOT NULL DEFAULT 'imported'` vb.) + `MigrationTestHelper` testi. `books/` yedek dışı; `*_orig` dizinlerinin `books/` altında olduğu doğrulanır. (benim kararım)

## Kullanıcıya sorular
Yok. Önceki üç soru builder-check'te cevaplandı (kararlar 1–3).
