# M5 + M6 + M7 — Kamera ve pano regresyonu, kalite, güvenlik ve teslim: tasarım

Durum: taslak (2026-12-23). Bu belge M0–M4 kodu, `docs/PROGRESS.md`, `docs/DECISIONS.md`, `docs/TEST_PLAN.md`, SDD defterlerindeki park edilmiş maddeler ve kaynak kod incelemesine dayanır. Tek bir SDD planına (14–16 görev) dönüşecek biçimde yazıldı. Builder-check ve kullanıcı soruları sonda.

## Amaç
OkumaHane'yi "çalışan kod"dan "dayının tabletinde güvenle kullanılan uygulama"ya taşımak.
- M5: upstream'den gelen kamera, görüntü, pano, paylaşım ve çeviri işlevleri bozulmadan çalışır. Türkçe varsayılandır. Testle kanıtlanır.
- M6: her ekran telefon ve tablette, portre ve yatayda, büyük yazıda ve TalkBack ile kullanılır. Hatalar Türkçe ve eylemlidir. Disk ve bellek sınırlıdır. Büyük ve taranmış kitaplar donmadan açılır.
- M7: güvenlik ve lisans denetimi biter. Kalıcı anahtarla imzalı sürüm APK'sı, gereksinimlere bağlı kabul listesi ve Türkçe kullanım belgesi hazırdır.

Yeni büyük özellik yoktur. İş çoğunlukla denetim, ölçüm, küçük düzeltme ve testtir.

## Hedefler
1. Upstream işlevlerinin otomatik regresyon kanıtı: CI'daki 11 upstream enstrümantasyon hatası (eksik test modeli) kapanır; upstream test paketleri CI kapısına girer.
2. Tüm çeviri girişlerinde hedef dil Türkçe (kuruluysa): ana ekran, kamera, görüntü, metin seçimi açılır penceresi, paylaşım, hızlı ayar kutucuğu, balon, AIDL, erişilebilirlik ve ekran çevirisi.
3. Kamera ve görüntü akışı R5'e göre doğrulanır: izin, dondurma (yakala), galeri, yakınlaştırma, ışık, kopyala, dinle, paylaş, elle dil.
4. Ekran denetimi: tüm ekranlar × 4 pencere boyutu × 3 yazı ölçeği, otomatik ekran görüntüsü testleriyle.
5. Erişilebilirlik: 48 dp, etiket ve kontrast otomatik denetlenir; TalkBack turu yapılır.
6. Hata kataloğu: her bilinen hata için Türkçe mesaj ve bir eylem (yeniden dene, indir, ayarlara git, kapat).
7. Önbellek kotaları ve "Depolama" bölümü; disk dolu davranışı tanımlı ve testli.
8. PERF-1: dev vektör sayfalar içe aktarmayı ve ilk görüntüyü bloklamaz. Taranmış kitap soğuk açılışı hızlanır.
9. Ölçülebilir hedefler emülatörde ölçülür; Tab A9 değerleri "bekliyor" olarak listelenir.
10. Güvenlik: zararlı PDF'e karşı sınırlar, geçici dosya kuralları, dışa açık bileşen ve izin envanteri, ağ çağrısı envanteri, model bütünlüğü.
11. Lisans envanteri (modeller dahil) ve uygulama içi "Lisanslar" ekranı.
12. Sürüm 1.0.0: kalıcı anahtarla imzalı arm64 APK, güncelleme kurulumu veri korur, SHA-256 kaydı.
13. Kabul matrisi (R1–R6 → test kimliği) ve Türkçe kullanım belgesi (`docs/KULLANIM.md`).

## Hedef dışı
- Osmanlıca, el yazısı ve akıllı tarama (`docs/BACKLOG-osmanlica-elyazisi-tarama.md`). Ayrı proje.
- Aday TTS motorları (Supertonic, Okur, Zerre). DECISIONS'ta ayrı plan.
- EPUB okuyucu, çevrimiçi çeviri veya ses, bulut yedeği.
- Canlı kamera GL/izleyici hattının yeniden yazımı.
- Play Store yayını. Kullanıcı onayı olmadan GitHub Release.

## Anti-hedefler
- Upstream işlevini "kullanılmıyor" diye silmek. Gizlemek veya kısıtlamak yalnız kayıtlı kararla.
- Test geçsin diye test silmek, atlamak veya toleransı genişletmek.
- Kullanıcının istemediği tek bir ağ bağlantısı.
- Önbellek temizliğinin açık kitabın, anlatılan kitabın, yer imlerinin, notların veya okuma konumunun verisini silmesi.
- Hata mesajında İngilizce, teknik yığın izi veya "Bilinmeyen hata" ile yetinmek.
- Zararlı PDF yüzünden açılışta çökme döngüsü.
- Ölçmeden "hızlandı" demek. Cihazda denenmeyeni "çalışıyor" diye yazmak.
- Backlog işini şimdiden kurmak (tarama boru hattı, Osmanlıca model kancası). Backlog'u engellemek de anti-hedeftir (aşağıda "Backlog uyumu").

## Kısıtlar
- Cihaz: Galaxy Tab A9 (SM-X110, Helio G99, 4 GB, Android 16, 1340×800, 213 dpi ≈ 1006×600 dp). Telefonlar da desteklenir. `minSdk 23`, `targetSdk 36`.
- Offline varsayılan. Yeni ücretli hizmet yok. Yeni bağımlılık yalnız kayıtlı gerekçeyle; test bağımlılığı da dahil. Compose BOM 2024.12.01 kalır (ui-test 1.7; `enableAccessibilityChecks` yok, kendi denetleyicimiz yazılır).
- Geliştirme Mac'te; APK ve CI Ubuntu GitHub Actions'ta. Yerel emülatörler: `emulator-5554` = `tabA9` release uygulama (kullanıcı kitapları, tr ses, en→tr paketi); `emulator-5556` = `t14` debug, enstrümantasyon. 5554'e debug kurulmaz.
- translator-rs fork'lanmaz. Rust değişikliği yalnız uygulamanın `app/src/main/bindings` crate'inde (mupdf bağımlılığı burada zaten var).
- Tek ağır iş kuyruğu (`HeavyWorkQueue`) ve tek TTS yuvası kuralı korunur.
- Kişisel kitap, ses, anahtar ve parola depoya ve ağa gitmez. Test PDF'leri sentetik veya kamu malıdır.
- Push yalnız iş bitince, `develop` dalına. master'a dokunulmaz.

## Mevcut durum (incelemeden)
| Alan | Bileşen | Gözlem |
|---|---|---|
| Metin çevirisi | `MainScreen`, `TranslationCoordinator`, `TranslationSession` | D10 ile hedef varsayılanı `tr`, son çift hatırlanıyor (0f9bb45, 2f359e3). |
| Seçim/paylaşım metni | `ProcessTextActivity` (PROCESS_TEXT, SEND text/plain, TRANSLATE, OPEN_POPUP) | `ShareIntentInstrumentedTest` var; CI kapısında değil, model varlığı eksik. |
| Görüntü | `MainActivity` SEND image/*, `ImageCaptureComponent` (Photo Picker + `OpenDocument`), `AppCropActivity` (uCrop), `DocAlignActivity` | Galeri izin istemez (Photo Picker). `ImageShareIntentInstrumentedTest` var. |
| Canlı kamera | `LiveCameraScreen` (CameraX, sıkıştırma yakınlaştırma, dokun-odakla, ışık, yakala → görüntü çevirisi), `LivePlanarOcrEngine` | İzin yalnız ekrana girince. Ekrandayken anlatım engelli (`setNarrationBlocked`). Ayrı "dondur" yok; yakalama donmuş görüntüyü verir. Yakalama `cacheDir/camera_capture_*.jpg` yazar; silinmiyor. |
| Pano | `ActionButtons`, `TranslationField`, `WordSelectionOverlay`, `TranslationPane` (uzun bas kopyala) | Kopyala/yapıştır var; test yok. |
| Sistem | `QuickTranslateTileService`, `LiveScreenTileService`, `BubbleActivity`, `AidlTranslationService`, `TranslationApiService` (HTTP, varsayılan kapalı, localhost), ekran çevirisi (media projection), erişilebilirlik katmanı (yalnız `full`), asistan | AIDL dışa açık ve izinsiz. `TranslatorVoiceInteractionSessionService` dışa açık ve izinsiz. |
| Sayfa çizimi | `AndroidPdfOpener` (platform `PdfRenderer`, tek işçi, iptal edilemez), `PageBitmapCache` (64 MB üst sınır) | PERF-1: iki dev vektör harita 13–16 s (kapak + ilk çizim). |
| Veri | Room `okumahane.db`: `books`, `reading_positions`, `bookmarks`, `book_settings`, `page_texts`, `segment_translations` | Kota yok, önbellek yönetim ekranı yok. Yedekten hariç. |
| İndirme | `DownloadManager`, `PackInstaller`, katalog `https://offline-translator.davidv.dev/index_v7.json` | OCR kalite paketi yalnız boyutla doğrulanıyor. Diğer paketlerin özet (hash) doğrulaması translator-rs içinde mi, belirsiz (dfki md5 farkına rağmen emülatörde indirme başarılıydı). |
| İmza | CI `OKUMAHANE_KEYSTORE_B64` + `OKUMAHANE_CERT_SHA256` doğrulaması | Sürüm 0.8.8 (33). |

Park edilmiş ve bu plana alınanlar: PERF-1; D9 izi (ses sayfası, cihazda bakılacak); M1 "sıfır boyutlu yerleşimde konum geri sarma"; UI-6 küçükleri (ortak kimlikli iptal, yöneticide OCR kimliği, çift hata mesajı, pivot titremesi, `emptyOfferRetried`); UI-8 "aynı iletişim başlığı"; "2¼ km" birim okunmuyor; M2 "modelVersion için dizin JSON'u her istekte okunuyor" (performans, kapandıysa doğrulanır). Her biri ilgili görevde ya kapanır ya da gerekçeyle DECISIONS'a "kabul edildi" yazılır.

## Yaklaşımlar
1. **Seçilen — Denetim güdümlü, ölçüm önce, cerrahi düzeltme.** Her alan önce otomatik bir denetimle taranır (ekran görüntüsü matrisi, semantik ağacı yürüyücüsü, dize kapsama testi, ağ ve bileşen envanteri). Bulgular listeye girer. Yalnız bulunan kusur düzeltilir. Performansta önce ölçüm betiği, sonra hedefli değişiklik, sonra yeniden ölçüm. Neden: kod büyük ve çoğu çalışıyor; yeniden yazım regresyon getirir. Denetim araçları kalıcı testtir; sonraki işlerde (backlog) de koruma sağlar. Bedel: bulgu sayısı önceden bilinmez; plan her denetim görevine bir düzeltme turu sınırı koyar (en çok 2 tur, kalanlar kayıtlı karar).
2. Ekran ekran yeniden tasarım (tüm ekranlara `WindowSizeClass` tabanlı yeni yerleşim). Elendi. Neden: upstream ekranları (ana çevirmen, ayarlar, dil yöneticisi) çok büyük; yeniden tasarım M7'yi geciktirir ve upstream birleştirmelerini zorlaştırır. Okuyucu zaten uyarlanabilir.
3. Yalnız belge ve elle kabul. Elendi. Neden: kullanıcı "test edilmiş" ister; elle tur tekrarlanamaz ve sonraki değişiklikte koruma sağlamaz.

PERF-1 için alt yaklaşımlar:
- **Seçilen — A: işi ayır ve kademelendir.** İçe aktarma kapağı beklemez. Kapak arka planda, düşük çözünürlükte ve süre sınırıyla çizilir; olmazsa yer tutucu kalır. Okuyucuda önce küçük taban görüntü (ör. ekran genişliğinin 1/4'ü), hazır olunca tam taban, yakınlaştırınca mevcut bölge çizimi. Çizim süresi sınırı aşılırsa sayfada "Sayfa çok ayrıntılı, çiziliyor…" ve ilerleme görünür; uygulama donmaz.
- B: dev sayfaları MuPDF ile iptal edilebilir (`fz_cookie`) çizmek. Yedek yol. Yalnız A'dan sonra ölçüm hâlâ hedefi kaçırıyorsa ve `mupdf-rs` çerez (cookie) iptalini sunuyorsa. Bedel: ikinci çizim motoru, renk ve yazı tipi farkı riski.
- C: tile (döşeme) tabanlı tam çizim motoru. Elendi; `PdfRenderer` her döşemede sayfanın tüm içeriğini yine yürür, toplam süre artar.

## Tasarım — M5 (kamera, pano, paylaşım, çeviri regresyonu)
### M5.1 Regresyon altyapısı
- CI'da upstream testlerin beklediği varlıklar (ör. `model.enes.intgemm.alphas.bin` ve testlerin istediği diğer model dosyaları) derlemeden önce katalogdan indirilir. URL ve SHA-256 depoda sabit bir listededir (`.github/test-assets.txt`). Özet tutmazsa CI kırmızı olur. Dosyalar git-ignored dizine iner; depoya girmez. Bu indirme yalnız CI'dadır; uygulamada ağ davranışı değişmez.
- `emulator-instrument.sh` yeni kapılar alır: `ShareIntentInstrumentedTest`, `ImageShareIntentInstrumentedTest`, `AidlTranslationServiceInstrumentedTest`, `DictionaryUsageInstrumentedTest`, `LanguageDetectionInstrumentedTest`, `UiExportInstrumentedTest` ve M5'te eklenenler. Hedef: upstream tabanı 94/105 → 105/105 (veya geçmeyen her test için kayıtlı kök neden).
- Varlık indirmesi CI süresini uzatır; önbellek anahtarı = liste dosyasının özeti.

### M5.2 Türkçe hedef her girişte
- Tek kaynak: D10'daki `usableTargetCode` kuralı. Türkçe hedef kuruluysa varsayılan `tr`; değilse upstream kuralı (İngilizce). Kullanıcının seçtiği çift korunur.
- Denetlenen girişler: ana ekran, `ProcessTextActivity`, görüntü paylaşımı, kamera dil hapları (`TopLanguagePills`), kutucuk, balon, AIDL (çağıran hedef vermezse), erişilebilirlik ve ekran çevirisi katmanı, tarayıcı okuma modu.
- Test: her giriş için JVM veya Robolectric tablo testi ("tr kurulu → tr", "tr yok → en", "kullanıcı seçimi → korunur"). Kaynak "Otomatik" kalır.

### M5.3 Kamera ve görüntü
- R5 eşlemesi (var olanla):
  - Türkçe overlay: canlı katman hedef dili `tr` (M5.2).
  - Dondur: yakala düğmesi. TalkBack etiketi ve ipucu "Dondur ve çevir" olur. Yakalanan görüntü çeviri ekranında kalır. Yeni GL dondurma modu kurulmaz.
  - Fotoğraf/galeri: Photo Picker (izin istemez). `OpenDocument` yedek yolu API 23–29 için.
  - Yakınlaştırma ve ışık: mevcut. Işık yalnız flaşı olan cihazda görünür.
  - Kopyala, dinle, paylaş: görüntü çevirisi sonucunda `ActionButtons`. Doğrulanır.
  - Belge tarama: mevcut `DocAlignActivity` (dört köşe hizalama) yalnız regresyon olarak test edilir. Yeni tarama özelliği backlog'dadır.
  - Elle dil: kaynak ve hedef hapları.
- Anlatım etkileşimi:
  - Kamera ekranı açıkken anlatım engellidir (var). Kameraya girişte çalan anlatım duraklar ve bir not kalır ("Kamera açıkken okuma duraklatıldı").
  - Görüntü veya metin ekranında "Dinle", çalan anlatımı önce duraklatır (tek TTS yuvası, M3 kural 7). Otomatik devam etmez.
  - Kameradan çıkınca anlatım kendiliğinden başlamaz.
- Bellek: kamera açılırken `BookEngine.releaseOcr()` ve sayfa bitmap önbelleği yarıya indirilir. Tepe PSS ölçülür (M6.6).
- İzin: kamera izni yalnız kamera ekranına girince istenir. Ret → açıklama ve "Ayarları aç" düğmesi. Kalıcı ret (`shouldShowRequestPermissionRationale` false ve daha önce sorulmuş) → yalnız "Ayarları aç". Uygulama başlangıçta hiçbir izin istemez.
- Geçici dosya: yakalama JPG'si çeviri ekranından çıkınca silinir. Uygulama açılışında 24 saatten eski `camera_capture_*` ve paylaşım kopyaları silinir.
- Test: Robolectric izin durum makinesi; enstrümantasyon `pm revoke` ile ret yolu; görüntü paylaşımında sentetik metin görüntüsü (Türkçe karakterli, üretilmiş) → OCR → çeviri (CI'da M5.1 varlıklarıyla); anlatım engeli testi (`setNarrationBlocked` çalarken duraklatır).

### M5.4 Pano ve paylaşım
- Kapsam: PROCESS_TEXT ve SEND text, ana ekranda yapıştır, sonuçta kopyala, okuyucu panelinde uzun bas kopyala, okuyucuda seçimi paylaş.
- Kopyalanan kitap metni panoya düz metin olarak gider. Android 13+ pano önizleme bildirimi sistemindir; ek işlem yok.
- Uzun metin: PROCESS_TEXT ile gelen çok uzun metin (ör. 50 000 karakter) donmadan bölünür (`InputSplit`). Test eklenir.
- Test: Compose testi pano içeriğini okur; `am start -a android.intent.action.PROCESS_TEXT` ve SEND ile enstrümantasyon.

### M5.5 Emülatör regresyon turu
- 5554 (release, yerel): metin çevirisi en→tr, seçim açılır penceresi (tarayıcıda metin seç), paylaşım, görüntü paylaşımı (`adb push` sentetik görüntü), galeri, kamera ekranı (emülatör sanal sahne; OCR kalitesi cihaz işidir), kutucuk, sözlük, belge çevirisi (ODT/TXT), sistem TTS motoru, uçak modu.
- Sonuç tablosu PROGRESS'e. Kanıt ekran görüntüleri scratchpad'de kalır; depoya girmez.

## Tasarım — M6 (ekranlar, erişilebilirlik, hatalar, kotalar, performans)
### M6.1 Ekran denetimi
- Ekranlar: Kitaplık, Okuyucu (Sayfa / Metin / Çeviri / İkisi), anlatım çubuğu, ses ayarları sayfası, dil seç ve paket indirme pencereleri, silme onayı, sayfaya git, yer imleri, Ayarlar, Dil yöneticisi, ana çevirmen, görüntü çevirisi, kamera, açılır çeviri penceresi, Nasıl kullanılır, yeni Depolama ve Lisanslar.
- Pencereler: 360×640 dp portre telefon, 640×360 dp yatay telefon, 600×1006 dp portre tablet, 1006×600 dp yatay tablet (Tab A9).
- Yazı ölçeği: 1,0; 1,3; 2,0 (Android 14+ doğrusal olmayan ölçek).
- Yöntem: enstrümantasyon testi her bileşimde ekran görüntüsü alır ve şu kuralları denetler: kırpılan metin yok (`TextLayoutResult.hasVisualOverflow` veya düğüm sınırı pencere dışında), birincil eylem görünür veya kaydırılarak erişilir, sistem çubuklarının altında kalan denetim yok. Boyut değişimi D9'daki gibi `wm size`/`wm density` ile yapılır; `ForcedSize` yalnız tek pencereli bileşenlerde.
- CI'da yalnız kural denetimi kapıdır. Ekran görüntüleri artifact olarak yüklenir. Kitap içeriği yalnız sentetik PDF'lerden.
- Bilinen bulgular: D9 izi (yatayda ses sayfası) burada yeniden denetlenir; M1 sıfır boyut konum geri sarması düzeltilir (çok pencereli mod).

### M6.2 Erişilebilirlik
- `A11yAudit` (androidTest yardımcısı, yeni bağımlılık yok): semantik ağacını yürür.
  - Tıklanabilir her düğüm ≥ 48×48 dp (`touchTarget()` yuvarlaması dahil).
  - Tıklanabilir veya görüntü düğümünde boş olmayan Türkçe etiket.
  - Devre dışı denetimler "devre dışı" durumunu taşır.
- Kontrast: tema renk belirteçleri için JVM testi. Metin/arka plan çiftleri gündüz ve gece temasında WCAG AA (≥ 4,5:1 normal, ≥ 3:1 büyük metin ve simge). Vurgu renkleri (mavi seçim, turuncu anlatım) metinle birlikte de ölçülür.
- TalkBack turu (5556, elle): kitaplık → kitap aç → sayfa → cümle → anlatım başlat/duraklat → ayarlar. Bulgular düzeltilir; tur notu PROGRESS'e.
- Odak sırası: okuyucuda sol panel → sağ panel → çubuk. Mantıksal sıra testle sabitlenir.

### M6.3 Hata davranışları ve Türkçe mesajlar
- Hata kataloğu (`docs/` değil, kodda tek tablo + test): her hata = Türkçe kısa mesaj + en az bir eylem.
  | Durum | Mesaj (örnek) | Eylem |
  |---|---|---|
  | Bozuk/açılamayan PDF | "Bu dosya açılamadı. Dosya bozuk olabilir." | Kapat; kitaplıktan kaldır |
  | Parola isteyen PDF | "Bu kitap parolalı. Parolasız kopyasını ekleyin." | Kapat |
  | Disk dolu | "Depolama dolu. Yer açın veya önbelleği temizleyin." | Depolama'yı aç |
  | Paket eksik | "Bu dil için çeviri paketi yok (51 MB)." | İndir |
  | İndirme başarısız | "İndirme tamamlanamadı. İnternet bağlantısını kontrol edin." | Yeniden dene |
  | Kamera izni yok | "Kamera izni verilmedi." | Ayarları aç |
  | Sayfa çok ayrıntılı | "Sayfa çiziliyor, biraz sürebilir." | (ilerleme) |
  | OCR okunamadı | "Bu sayfadaki yazı okunamadı." | Sayfa görünümünde kal |
  | Ses hatası | mevcut anlatım notları | mevcut |
- Dize kapsama testi (JVM): OkumaHane ekranlarının kullandığı her dize anahtarının `values-tr` karşılığı var. Upstream ekranlarında eksik Türkçe anahtarlar listelenir ve doldurulur. `detektHardcodedStrings` kapsamı korunur.
- UI-6 "çift hata mesajı" ve UI-8 "aynı iletişim başlığı" burada kapanır.
- İptal: her uzun iş (indirme, içe aktarma, belge çevirisi, OCR) iptal edilebilir ve iptal sonrası yarım dosya kalmaz. Mevcut davranış testle doğrulanır.

### M6.4 Önbellek kotaları ve disk
| Önbellek | Yer | Sınır | Boşaltma |
|---|---|---|---|
| Sayfa bitmap | bellek, `PageBitmapCache` | mevcut: bellek sınıfına oranlı, en çok 64 MB | LRU; `onTrimMemory` ≥ BACKGROUND tamamen; kamera açılınca yarı |
| OCR motor önbelleği | yerel bellek (Rust) | mevcut | `releaseOcr()` (mevcut kurallar) |
| Sayfa metni (`page_texts`) | Room | kitap başına; toplam kotaya dahil | kitap silinince; çıkarıcı sürümü değişince eski satırlar |
| Çeviri (`segment_translations`) | Room | toplam DB yumuşak kota 300 MB | sıra aşağıda |
| PCM | yalnız bellek | mevcut: önde ≤ 60 s | diske hiç yazılmaz |
| Kapak | `books/<id>_cover.png` | kapak başına ≤ 200 KB (küçük çözünürlük) | kitapla silinir |
| Geçici dosyalar | `cacheDir` | — | iş bitince; açılışta 24 saatten eskiler |
| Paketler | katalog dizini | kullanıcı yönetir | Dil yöneticisi (mevcut) |
- Kota aşılınca silme sırası: (1) kitaplıkta olmayan kitaplara ait artık satırlar; (2) artık kurulu olmayan model sürümüne ait çeviriler; (3) en uzun süredir açılmayan kitabın çevirileri, sonra sayfa metinleri. Açık kitap, anlatılan kitap ve son 7 günde açılan kitap silinmez. Okuma konumu, yer imi ve ayarlar hiç silinmez.
- Kota denetimi uygulama açılışında ve her içe aktarmadan sonra arka planda, `HeavyWorkQueue` dışında, düşük öncelikte çalışır. `VACUUM` yalnız ≥ 50 MB silindiyse çalışır. Yalnız uygulama ön plandayken ve boştayken (okuma veya anlatım işi yokken) çalışır.
- Ayarlar → "Depolama": kitaplar (kitap başına dosya + metin + çeviri boyutu), paketler toplamı, boş alan. Eylemler: "Bu kitabın çevirilerini sil", "Tüm çeviri önbelleğini temizle" (onaylı). Paket silme Dil yöneticisine bağlanır.
- Disk dolu davranışı:
  - İçe aktarma: mevcut (`MIN_FREE_BYTES`, ENOSPC) + katalogdaki Türkçe mesaj.
  - Room yazımı `SQLiteFullException`: çeviri ekranda gösterilir ama önbelleğe yazılmaz; oturumda bir kez uyarı. Okuma konumu yazımı başarısızsa sessiz yeniden deneme, kayıp yok.
  - İndirme: başlamadan `usableSpace ≥ paket boyutu × 1,1 + 100 MB` denetimi; değilse indirme başlamaz, mesaj + Depolama.
  - Test: Robolectric ile sahte `usableSpace`; DAO'da `SQLiteFullException` enjekte edilir; emülatörde `fallocate` ile disk doldurma turu.

### M6.5 Performans — PERF-1 ve büyük belgeler
- İçe aktarma kapaktan ayrılır: kitap satırı ve dosya hazır olunca içe aktarma biter. Kapak `LibraryRepository` arka plan işinde, en çok 320 px genişlikte çizilir. 5 s içinde bitmezse yer tutucu kalır, sonraki açılışta yeniden denenmez (kitap başına bayrak).
- Okuyucu ilk görüntü: `PdfPageView` önce düşük çözünürlüklü taban (ekran genişliğinin 1/4'ü) ister, sonra tam taban. Düşük çözünürlük önbellekte ayrı anahtardır. Bölge yüksek çözünürlük kuralları değişmez.
- `PdfRenderer` çağrısı iptal edilemez. Bu yüzden: tek işçi kuyruğunda görünür sayfa önce gelir; ekrandan çıkan sayfanın bekleyen işi iptal edilir (başlamış olan biter); 2 s'den uzun süren çizimde sayfada ilerleme göstergesi.
- Sayfa "dev" sayılır (çizim süresi > 2 s): kitap başına not edilir. Dev sayfada ön hazırlık (komşu sayfa çizimi) kapanır.
- B yolu (MuPDF çerezli çizim) yalnız ölçüm sonrası: A ile hedef tutmazsa ayrı karar.
- Taranmış kitap soğuk açılış:
  - Ölçüm önce: açılıştan ilk görüntüye, ilk OCR metnine ve dil sonucuna kadar süre (İlyada ve kamu malı taranmış set).
  - Bilinen: OCR başarısız sayfalarda dil sonucu ~9 s (ffb3c95). Hedefli adaylar: dil örneklemesi en çok 3 sayfa ve görünür sayfa önce; OCR modeli yüklemesi ilk görüntü çiziminden sonra başlar; algılama sonucu kitap başına kalıcıdır (var mı doğrulanır).
- Başlangıç: soğuk başlangıçta ana iş parçacığında katalog JSON ayrıştırma, Room ve TTS yüklemesi yapılmaz. `StrictMode` (yalnız debug) disk/ağ ihlallerini kaydeder; bulgular düzeltilir.
- Ölçüm betikleri (`tools/perf/`, depoda; kitap içermez): `am start -W` (soğuk/ılık), `dumpsys meminfo` tepe PSS, `dumpsys gfxinfo` donmuş kare oranı, `dumpsys batterystats` (cihazda). Emülatör sonuçları PROGRESS'e "emülatör" etiketiyle.

### M6.6 Ölçülebilir hedefler
İlk hedeflerdir. İlk ölçümden sonra DECISIONS'ta sabitlenir. Emülatörde geçmek cihazda geçmek değildir.
| Ölçü | Hedef |
|---|---|
| Soğuk başlangıç → kitaplık görünür (`am start -W TotalTime`) | emülatör ≤ 1,5 s; Tab A9 ≤ 2,5 s |
| Dev vektör sayfa içe aktarma | ≤ 5 s (bugün 13–16 s) |
| Dev vektör sayfa ilk görünür içerik (düşük çözünürlük veya ilerleme) | ≤ 1 s; ANR yok |
| Normal sayfa ilk çizim | ≤ 1 s (M1 hedefi korunur) |
| Taranmış kitap: açılış → ilk sayfa görüntüsü | ≤ 1 s |
| Taranmış kitap: dil sonucu | ≤ 5 s (bugün ~9 s, OCR başarısız durumda) |
| Okuma + çeviri + anlatım tepe PSS | ≤ 900 MB (Tab A9 bekliyor) |
| Kamera + duraklatılmış anlatım tepe PSS | ≤ 900 MB |
| Okuyucu kaydırma donmuş kare oranı (`gfxinfo` janky) | ≤ %5 |
| 30 dk anlatım, ekran kapalı, pil | ≤ %6 (yalnız cihaz) |
| Ağ: boşta 30 dk, indirme yokken bayt | 0 |

## Tasarım — M7 (güvenlik, lisans, sürüm, belge)
### M7.1 PDF sertleştirme
- Tehdit: kullanıcı internetten bozuk veya kötü niyetli PDF indirir. Ayrıştırıcılar süreç içinde çalışır (platform `PdfRenderer` = pdfium; MuPDF bindings içinde).
- Önlemler:
  - Boyut: 1 GB üstü dosya içe aktarılmaz (mesaj). Sayfa sayısı 10 000 üstü uyarı.
  - Sayfa boyutu: çok büyük medya kutusu (ör. > 14 400 pt) çizimde ölçeklenir; bitmap boyutu sabit sınırla (ör. 4096 × 4096 taban, bölge kuralları ayrı). Bellek taşmasında `OutOfMemoryError` yakalanır, sayfa "çizilemedi" olur.
  - Süre: metin çıkarma ve OCR sayfa başına süre sınırı (çıkarma 10 s, OCR 30 s). Aşılırsa sayfa başarısız işaretlenir, kitap açık kalır.
  - Çökme döngüsü koruması: kitap açılırken "açılıyor" bayrağı yazılır, başarıyla ilk çizimde silinir. Bayrak açılışta duruyorsa uygulama son kitabı kendiliğinden açmaz ve "Bu kitap son açılışta uygulamayı kapattı" der.
  - Etkin içerik: JavaScript, gömülü dosya, başlatma (launch) eylemi asla çalışmaz. Dış bağlantılar (URI) kendiliğinden açılmaz; okuyucuda bağlantı açma varsa onaylı olur (kod denetimiyle doğrulanır).
  - Rust `catch_unwind` dalları korunur.
- Test: sentetik bozuk PDF derlemi (testte üretilir; kesik dosya, bozuk xref, döngülü sayfa ağacı, dev medya kutusu, sıfır sayfa, derin iç içe nesne, dev akış). Her biri: çökme yok, Türkçe hata, kitaplık bozulmaz. Mac'te Rust tarafı için aynı derlem (`mac-check.sh`).

### M7.2 Dosyalar, bileşenler, izinler
- Geçici dosyalar yalnız uygulamanın iç `cacheDir` altında. `FileProvider` `external-cache-path` girdisi denetlenir; gerekmiyorsa kaldırılır. Paylaşılan URI'ler yalnız tek seferlik okuma izniyle verilir.
- Dışa açık bileşen envanteri (karar tablosu DECISIONS'a):
  | Bileşen | Karar |
  |---|---|
  | `MainActivity`, `ProcessTextActivity`, `MainActivityBrowser` | korunur; gelen URI ve metin doğrulanır (boyut, MIME) |
  | `NarrationService`, `MediaButtonReceiver` | korunur; özel komutlar yalnız güvenilir denetleyiciye (var) |
  | Kutucuklar, erişilebilirlik, ses tanıma, `TranslatorVoiceInteractionService` | korunur; sistem izniyle korumalı |
  | `TranslatorVoiceInteractionSessionService` | izinsiz dışa açık; platformun bağlama izni eklenebiliyorsa eklenir, değilse gerekçe |
  | `AidlTranslationService` | izinsiz dışa açık (upstream API). Varsayılan: korunur, belgelenir. Kullanıcı sorusu 2. |
  | `TranslatorTtsDataActivity`, `TranslatorTtsSettingsRelayActivity`, `TranslatorTtsService` | sistem TTS sözleşmesi; korunur |
  | `BootReceiver` | korunur; yalnız BOOT_COMPLETED |
- İzinler: her izin için kullanan kod ve istenme anı tabloya yazılır. `FLASHLIGHT` kullanılmıyorsa kaldırılır (ışık CameraX ile). `MANAGE_EXTERNAL_STORAGE` yalnız upstream "dış depolama" ayarı içindir; OkumaHane akışları istemez. Başlangıçta izin istenmez.
- Günlük: kitap metni, dosya adı ve URI'ler release günlüğüne yazılmaz (`Log` taraması; gerekirse yalnız debug).

### M7.3 Ağ envanteri ve model bütünlüğü
- Envanter (kod taraması + emülatör trafiği): katalog dizini (kullanıcı "Yenile"ye basınca veya ilk paket indirmesinde), paket indirmeleri, adblock listesi, tarayıcı (kullanıcı bağlantı açınca), HTTP sunucusu (varsayılan kapalı, localhost), ayarlardaki dış bağlantılar (tarayıcıya devredilir), ses örneği (`SamplePlayer`). Her biri "kullanıcı dokunuşuyla mı?" sütunuyla.
- Doğrulama turu: 5554'te uçak modu kapalı, 30 dk normal kullanım (okuma, anlatım, kamera), indirme yok → uygulama UID'si için `dumpsys netstats` bayt sayısı 0. Kendiliğinden bağlantı bulunursa kaldırılır veya onaya bağlanır.
- Model bütünlüğü: önce translator-rs `commitInstall` ve indirme planının özet denetimi yapıp yapmadığı okunur. Yapmıyorsa veya yalnız boyutsa: katalogda özet varsa `PackInstaller` dosyayı geçici adla indirir, SHA-256 (yoksa md5) denetler, sonra taşır. Uyuşmazlıkta dosya silinir ve Türkçe hata. Katalog yalnız HTTPS. dfki kayıt farkı (DECISIONS "Katalog bakımı") bu görevde çözülür: yayındaki dosya indirilir, özet doğrulanır, kayıt ayrı commit ile yenilenir.

### M7.4 Lisans envanteri
- `docs/THIRD_PARTY.md` ve uygulamada Ayarlar → "Lisanslar" (Türkçe başlıklar, özgün lisans metinleri assets'ten).
- Her satır kaynaktan doğrulanır; varsayılmaz. Başlangıç listesi:
  | Bileşen | Lisans (doğrulanacak) | Not |
  |---|---|---|
  | Upstream offline-translator | GPL-3.0 | telif başlıkları korunur |
  | translator-rs ve alt crate'ler | doğrulanacak | `cargo about` veya elle |
  | MuPDF / mupdf-rs | AGPL-3.0 | GPL-3.0 ile birleşim AGPL koşulunu getirir; kaynak açık depoda; HTTP sunucusu notu |
  | Firefox çeviri modelleri | MPL-2.0 / model kartı | |
  | PaddleOCR modelleri, MNN | Apache-2.0 | |
  | `tr_TR-dfki-medium` | CC BY-NC-SA 4.0 | kişisel, ticari değil; uygulamaya gömülü değil, kullanıcı indirir |
  | espeak-ng ve `en_dict` | GPL-3.0 | D1 ile uygulama `en_dict` yazar |
  | AndroidX, Media3, Room, CameraX, Compose | Apache-2.0 | |
  | uCrop | Apache-2.0 | |
  | JNA | Apache-2.0 / LGPL-2.1 | |
  | Sözlük verisi (Tarkka/Wiktionary) | doğrulanacak | |
  | Adblock listeleri | listeye göre | yalnız tarayıcı |
- Kural: lisansı doğrulanamayan bileşen "doğrulanamadı" yazılır ve kullanıcıya sorulur; gizlenmez.

### M7.5 Sürüm APK'sı
- `versionName` 1.0.0, `versionCode` artar. CI kalıcı anahtarla imzalar ve sertifikayı `OKUMAHANE_CERT_SHA256` ile doğrular (var).
- Güncelleme testi: önceki CI release APK'sı (5554'te kurulu) üstüne yeni APK `adb install -r`; kitaplar, konumlar, paketler ve ayarlar korunur. Room göçü testleri (var) yeşil.
- APK SHA-256 ve CI run bağlantısı PROGRESS'e. GitHub Release yalnız kullanıcı onayıyla (soru 1).
- Yan yana kurulum: upstream APK ile çakışma yok (ayrı applicationId, M1).

### M7.6 Kabul matrisi ve kullanım belgesi
- `docs/TEST_PLAN.md` içine "Kabul matrisi": her R1–R6 maddesi → otomatik test sınıfı veya CI kapısı → emülatör turu satırı → Tab A9 maddesi (bekliyor). Boş hücre = eksik test; plan sonunda boş otomatik hücre kalmaz veya gerekçeli "yalnız cihaz" yazılır.
- Tam emülatör kabul turu (5554 release): matrisin emülatör sütunu baştan sona. Sonuç PROGRESS'e.
- `docs/KULLANIM.md` (Türkçe, yaşlı okur için): kısa cümle, büyük başlık, adım numarası, her adımda bir ekran görüntüsü (sentetik/kamu malı kitapla, emülatörden). Bölümler: kurulum (bilinmeyen kaynak izni, APK açma, güncelleme), ilk açılış ve paket indirme, kitap ekleme, okuma ve sayfa çevirme, çeviriyi görme, sesli okuma ve durdurma, kaldığı yerden devam, yazı büyütme ve gece modu, kamera ile çeviri, depolama temizliği, sık sorunlar. Yardımcı (kurulum yapan kişi) için ayrı kısa bölüm: `adb` kurulumu, yedek, imza uyarısı (debug APK kurma).
- Uygulama içi "Nasıl kullanılır" ekranı OkumaHane için kısa Türkçe bölüm alır ve belgeye bağlantı vermez (offline).

## Backlog uyumu (Osmanlıca, el yazısı, tarama)
- Engellememe kuralları: OCR model seçimi dil → model eşlemesi olarak kalır (Latin dışı yazı eklenebilir). `page_texts` şeması yazı sistemine varsayım eklemez. `DocAlignActivity` ve uCrop korunur. Kamera yakalama sonucu tek bir `Uri` olarak akar; ileride tarama hattı aynı noktaya bağlanabilir. Kitaplık PDF dışı kaynak eklemeyi yasaklayan yeni kural getirilmez.
- Önceden kurmama: M5–M7 hiçbir tarama, PDF oluşturma veya Osmanlıca kodu eklemez.

## Test stratejisi
- JVM: hedef dil tablosu, hata kataloğu (her giriş mesaj + eylem), dize kapsama, kontrast, kota sıralama ve koruma kuralları, disk denetimi, kapak süre sınırı mantığı, çökme döngüsü bayrağı, özet doğrulama.
- Robolectric: izin durum makinesi, `SQLiteFullException` yolu, depolama ekranı modeli, geçici dosya temizliği, AIDL/kutucuk varsayılan hedefi.
- Enstrümantasyon (CI kapısı): upstream paketleri (M5.1), ekran matrisi kuralları, `A11yAudit`, bozuk PDF derlemi, pano ve paylaşım intent'leri, görüntü OCR → çeviri, anlatım-kamera etkileşimi, dev vektör sayfada ilk görünür içerik ≤ 1 s (sentetik ağır PDF testte üretilir).
- Yerel emülatör turları: 5554 release (regresyon, PERF ölçümleri, ağ envanteri, kabul turu, güncelleme kurulumu); 5556 debug (TalkBack, `StrictMode`, disk doldurma).
- Rust (Mac): bozuk PDF derlemi `mac-check.sh` ile.
- Her görev: kırmızı önce, sonra yeşil; ktlint ve detekt temiz; CI yeşil olmadan görev kapanmaz. Test silinmez, atlanmaz, tolerans genişletilmez.

## Yalnız cihazda (Tab A9) — bekliyor
- Gerçek kamera: odak, ışık, hareket, düşük ışıkta OCR, ışık düğmesi, Türkçe katman okunurluğu.
- Kamera + anlatım tepe belleği ve ısı.
- Tüm ölçü hedeflerinin cihaz değerleri (başlangıç, PERF-1, taranmış açılış, PSS, kaydırma, 30 dk pil).
- TalkBack ile gerçek kullanım; Samsung yazı ölçeği ve ekran yakınlaştırma.
- Disk gerçekten dolu iken davranış.
- İmzalı 1.0.0 APK'nın tablete kurulumu ve önceki sürüm üstüne güncelleme.
- Kullanım belgesinin dayı ile denenmesi (anlaşılırlık).
- Önceki listeler (M1–M4) aynen bekliyor kalır.

## Önerilen görev dağılımı (tek SDD planı, 15 görev)
1. M5.1 CI test varlıkları + upstream paketleri kapıya.
2. M5.2 Türkçe hedef her girişte.
3. M5.3 Kamera/görüntü: izin, dondur etiketi, anlatım etkileşimi, geçici dosya.
4. M5.4 Pano ve paylaşım testleri + uzun metin.
5. M5.5 Emülatör regresyon turu + düzeltmeler (en çok 2 tur).
6. M6.1 Ekran matrisi testi + bulgu düzeltmeleri.
7. M6.2 `A11yAudit` + kontrast + TalkBack turu.
8. M6.3 Hata kataloğu + dize kapsama + park edilmiş UI küçükleri.
9. M6.4 Kotalar, Depolama ekranı, disk dolu.
10. M6.5a PERF-1: kapak ayrımı, kademeli çizim, iptal ve ilerleme.
11. M6.5b Taranmış soğuk açılış, başlangıç, `StrictMode`, ölçüm betikleri ve ölçümler.
12. M7.1 PDF sertleştirme + bozuk PDF derlemi + çökme döngüsü koruması.
13. M7.2 + M7.3 Bileşen/izin/günlük denetimi, ağ envanteri, model bütünlüğü, dfki kaydı.
14. M7.4 Lisans envanteri + Lisanslar ekranı.
15. M7.5 + M7.6 Sürüm 1.0.0, güncelleme testi, kabul matrisi, tam tur, `docs/KULLANIM.md`, PROGRESS/DECISIONS/ROADMAP/HANDOFF.

## Uygulayıcıya bırakılanlar
Düşük çözünürlük oranı (1/4–1/3), kota sayısı (250–400 MB arası, ölçüme göre), süre sınırlarının kesin değerleri, ekran görüntüsü artifact biçimi, `A11yAudit` iç yapısı, ölçüm betiklerinin dili (bash), Lisanslar ekranının yerleşimi, kullanım belgesindeki ekran görüntüsü sayısı.

## Kullanıcıya sorular
1. 1.0.0 için GitHub Release (herkese açık indirme sayfası) açılsın mı, yoksa APK yalnız CI artifact olarak mı kalsın? Varsayılan: yalnız artifact.
2. `AidlTranslationService` başka uygulamalara izinsiz çeviri sunuyor (upstream özelliği, offline). Korunsun mu, kapatılsın mı? Varsayılan: korunur.
3. Upstream'in tarayıcı, HTTP sunucusu, asistan ve ekran çevirisi özellikleri dayının tabletinde görünür kalsın mı? Varsayılan: kalır, dokunulmaz.
4. Kullanım belgesi yalnız depoda Markdown mı, yoksa yazdırılabilir büyük puntolu PDF de gerekiyor mu? Varsayılan: Markdown + emülatör ekran görüntüleri.
