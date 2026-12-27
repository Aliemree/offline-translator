# OkumaHane 1.0.0 — teslim raporu

Tarih: 2026-12-26. Dal: `develop`. Sürüm: `versionName 1.0.0`, `versionCode 34` (ABI APK'larında 34×10 + ABI kodu; arm64 = 342).

Durum: yerel derleme, birim testleri ve emülatör kanıtı hazır. Push, CI ve Galaxy Tab A9 cihaz testi **bekliyor**. GitHub Release yapılmadı; yalnız kullanıcı onayıyla yapılır.

Her sayı ya "emülatör" ya "sentetik" ya da "Mac" etiketlidir. Ölçülmeyen sayı yazılmadı. Emülatör sonucu cihaz sonucu değildir.

## 1. Özellikler (R1–R6)

Ayrıntılı tablo: `docs/TEST_PLAN.md`, "Kabul matrisi — sürüm 1.0.0". Özet:

| Alan | Durum | Eksik ("yok" ya da "kapsam dışı") |
|---|---|---|
| R1 Kitaplık | var: PDF ekleme, ad ve kapak, arama, sıralama, yeniden adlandırma, geri alınabilir silme, yer imi, kaldığı yer, parolalı PDF, Depolama ekranı, kitaplık temelli açılış ekranı | EPUB kitaplığa eklenmez; favori yok; not yok |
| R2 Belge ve çeviri | var: metinli ve taranmış PDF, OCR, dil algılama, Türkçe varsayılan hedef, paket indirme ve doğrulama, çevrimdışı okuma, cümle eşleme, açık hata mesajları, belge çevirisi | çevrimiçi çeviri kapsam dışı |
| R3 Okuyucu | var: sayfa gezintisi, sayfaya git, özgün/metin/çeviri görünümü, yan yana ve alt alta düzen, sağdan sola metin, yakınlaştırma, yazı boyutu, gece modu, cümle kopyala/paylaş, içindekiler, kitapta arama | otomatik kaydırma yok; okuyucu içi genel sözlük yok |
| R4 Sesli okuma | var: Türkçe ses, hız, önizleme, oynat/duraklat, cümle ve sayfa atlama, otomatik sayfa geçişi, uyku zamanlayıcısı, arka plan ve bildirim, audio focus, senkron vurgu, kaldığı cümleden devam | kadın/erkek ses seçimi yok (tek Türkçe ses); çevrimiçi ses kapsam dışı; ses önbelleği yok (ses diske yazılmaz) |
| R5 Kamera ve metin | var: canlı kamera çevirisi, dondur, fotoğraf ve galeri, yakınlaştırma ve ışık, kopyala ve dinle, belge tarama ve el yazısı, elle dil seçimi, izinler, paylaşım | — |
| R6 Kalite | var: telefon/tablet ekran matrisi, 48 dp ve kontrast denetimi, Türkçe arayüz, hata kataloğu, bellek bütçesi, disk kotası, günlük ve yedek kuralları, lisans ekranı, imza kapısı, CI | batarya ve ısı yalnız cihazda ölçülür (bekliyor); "internetli mod" etiketi gerekmez, çünkü çevrimiçi mod yok |
| Osmanlıca (ek) | var: özgün, Latin harfli ve Günümüz katmanı, seslendirme, tarama | makine okumasıdır, insan doğrulaması yoktur; Kraken tanıyıcı paketi yayımlandı, sözlük paketi yayımlanmadı |

Kullanıcıya soru listesi (bu sürümde mi, sonra mı?): bölüm 7.

## 2. Modeller ve kaynaklar

Uygulamaya model gömülü değildir. Kullanıcı paketi Ayarlar > Dil paketleri'nden indirir. Boyutlar `app/src/main/assets/pack_digests.json` kayıtlarıdır (sıkıştırılmış indirme boyutu). Lisansların tamamı ve kaynakları: `docs/THIRD_PARTY.md` ve uygulamada Ayarlar > Hakkında > Lisanslar.

| Paket | Sürüm / kaynak | İndirme boyutu | Lisans |
|---|---|---|---|
| Çeviri İngilizce → Türkçe (Firefox Translations, Mozilla) | `spring-2024_LiFGeNrEQpKdNlziG2qP_A` | 15,1 MB (model 13,2 + sözlük 1,5 + vocab 0,4) | MPL-2.0 |
| Çeviri Türkçe → İngilizce (Mozilla) | `statmt_xxxxxxxxRxSxxxxxxxxxxA` (upstream kimliği bu maskeli biçimde yayımlar; `pack_digests.json` aynısını kaydeder) | 15,2 MB | MPL-2.0 |
| Türkçe ses `tr_TR-dfki-medium` (Piper, MNN) | aynadaki `.mnn`, SHA-256 `60d50d2e…` | 16,9 MB + `onnx.json` 5 KB + eSpeak NG verisi 0,4 MB | CC-BY-NC-SA-4.0 (kişisel, ticari olmayan); eSpeak NG GPL-3.0 |
| Metin tanıma PP-OCRv5 (algılayıcı + Latin tanıyıcı) | PaddleOCR PP-OCRv5 int8 | 1,3 MB + 2,2 MB | Apache-2.0 |
| Metin tanıma PP-OCRv5 Arapça (Osmanlıca okuma) | PaddleOCR PP-OCRv5 int8 | 2,2 MB | Apache-2.0 |
| Türkçe sözcük listesi (el yazısı önerileri) | `wordlist-tr-v1` (fork Release), hunspell-tr `90d96b05` | 16,1 MB | MIT |
| Türkçe sözlük (Vikisözlük, Kaikki) | `dictionaries/1/tr.dict` | 4,3 MB | CC-BY-SA-4.0 |
| Osmanlıca sözlük `ota_lex_v1` | Vikisözlük döküm 20261201 | 0,3 MB | CC-BY-SA-4.0 — **yayımlanmadı** (kapılar geçmedi, PROGRESS) |
| Osmanlıca Kraken satır tanıyıcısı | `ota-rec-kraken-v1` (fork Release), OpenITI `all_arabic_scripts` (Zenodo 7050270) | 3,9 MB | CC0-1.0 |

Lisansı doğrulanamayan bileşenler (DECISIONS, "Lisans doğrulanamadı"): tarkka, mucab-data, DocAligner ağırlıkları (kullanılmıyor), Türkçe dışı diğer sesler, upstream'in kendi OCR ince ayarları. Uygulama bunları Lisanslar ekranında "Lisans doğrulanamadı" diye gösterir. Karar kullanıcıda.

## 3. Çevrimdışı ve çevrimiçi

- Uygulama varsayılan olarak ve yalnız çevrimdışı çalışır. Çevrimiçi çeviri ya da ses modu yoktur. Ücretli API yoktur (DECISIONS).
- Tek ağ kullanımı: kullanıcının dokunduğu paket indirmesi (`PackDownloader`; boyut onayı, SHA-256 doğrulaması `PackDigests`). Ses örneği yalnız "oynat" dokunuşuyla iner.
- Upstream ekleri (tarayıcı kaydı, HTTP sunucusu, asistan, ekran çevirisi kutucuğu) Ayarlar > Gelişmiş altındadır ve varsayılan kapalıdır. HTTP sunucusu açılırsa yalnız cihazın içinden (localhost) erişilir.
- Kanıt: `NetworkCallInventoryTest` her ağ çağrısını listeler; yeni çağrı testi kırmızı yapar. Emülatörde 30 dk boşta uygulama 0 bayt aldı ve gönderdi (Task 16; emülatör). 13,5 dk okuma + anlatım + çevirmen ekranı 0 bayt (Task 18; debug, emülatör).

## 4. Performans ve doğruluk

Hepsi emülatör (5560, API 35, 3 GB RAM, paylaşılan Mac) ya da sentetik/Mac ölçümüdür; cihaz değildir.

| Ölçü | Sonuç | Etiket |
|---|---|---|
| Soğuk başlangıç → kitaplık | 1 188 ms (sakin), 2 274 ms (yükte) | emülatör |
| Taranmış kitap: ilk sayfa resmi | 0,91–1,00 sn (hedef ≤ 1 sn) | emülatör |
| Taranmış kitap: dil sonucu | 4,35–5,89 sn (hedef ≤ 5 sn, sınırda geçmedi) | emülatör |
| Dev vektör sayfa: içe aktarma / ilk içerik | 38–338 ms / 193–761 ms | emülatör |
| Tepe bellek: okuma + çeviri + anlatım | 584 MB PSS (sınır 900 MB) | emülatör |
| Tepe bellek: kamera + duraklatılmış anlatım | 432 MB PSS | emülatör |
| Okuyucu kaydırma takılan kare | %18–38 (hedef ≤ %5, geçmedi; yazılım GPU ve yük) | emülatör |
| Anlatım ilk ses (TTFA) / gerçek zaman çarpanı | 41 ms / 0,040 | emülatör |
| El yazısı tanıma (500 sayfa) | CER 0,064, WER 0,298 (PP-OCRv5) | sentetik, Mac |
| Osmanlıca matbu tanıma (30 kamu malı sayfa) | Kraken CER 0,054; Arapça v5 CER 0,167 | Mac, insan doğrulaması yok |
| Eski yazımlı Japonca → Türkçe | chrF 43,4 → 49,0 | Mac, FLORES-200 |

Batarya, ısı ve gerçek kamera yalnız cihazda ölçülür: **bekliyor**.

## 5. Testler ve CI kapıları

Yerel kanıt, 1.0.0 commit'i (`cf9f4786`) ve bu görevin düzeltmeleri üzerinde, temiz çalışma ağacında:

| Kapı | Sonuç |
|---|---|
| JVM/Robolectric birim testleri (`testFullDebugUnitTest`) | 2 365 test, 0 kırmızı, 1 atlandı. İlk koşuda 1 kırmızı (`LicenseIndexTest.rustCratesMatchCargoLock`, Cargo.lock özeti), `cf9f4786`'de düzeldi |
| `ktlintCheck`, `detekt`, `detektHardcodedStrings` | geçti |
| Rust `cargo test --lib` (Mac) | 510 geçti, 0 kırmızı, 29 yok sayıldı (model ya da uzun ölçüm ister) |
| Enstrümantasyon `security` (emülatör 5560) | 5/5. İlk koşuda 4/5 (`MalformedPdfTest` kapak yarışı), `3b1312ef`'de düzeldi |
| Enstrümantasyon `audit` (emülatör 5560) | 39/40. Kırmızı: yarım taramalar ekranında telefon dikey 1,3'te başlık kırpılıyordu; `f87a6212`'de düzeldi, `SCAN_DRAFTS` 36/36 |
| Enstrümantasyon `library` (emülatör 5560, 5 parçada) | 394 test, 392 geçti. 2 kırmızı: `CameraPermissionGateTest.galleryStaysAvailableWhenDenied` (önceden bilinen, eski tabanda da kırmızı; kamera hattına devredildi), `ScanHybridEndToEndTest.processDeathKeepsDraft` (paket koşusunda önceki testin bıraktığı oturum; tek başına 1/1 geçti) |
| Kabul turu `21-kabul` (emülatör 5560, uçak modu) | 14 adım geçti; 1 küçük açık bulgu (tarayıcıda durum çubuğu kontrastı) — `docs/TEST_PLAN.md` |
| Depo güvenlik taraması | temiz (bölüm 6) |
| Son temizlik (0ff73ab3) | `cargo fmt --check` ve iki özellik kümesinde `clippy -D warnings` temiz; release NewApi lint'i 30 hatadan 0'a; birim 2 443/0 (1 atlandı, iki koşu); Rust varsayılan 519/0, `ota` 508/0; `library` emülatör 5558'de 398/398 — PROGRESS "Kilometre taşı öncesi son temizlik" |

CI kapıları (`.github/workflows/build.yml`): `build` (birim testleri, imza SHA-256 = `OKUMAHANE_CERT_SHA256`, APK boyut kapısı), `rust-host`, `htr-smoke`, `emulator-tests` (upstream kapı sınıfları, `library` ve `audit` paketleri). Push yapılmadı; CI sonucu **bekliyor**. Bilinen risk: APK boyut kapısı yerel ölçümde sınırın üstündeydi (HANDOFF, TE bitişi); push öncesi ölçülmeli.

## 6. Güvenlik değerlendirmesi

- Bozuk PDF (Task 17): içe aktarma sınırı 1 GB, sayfa uyarısı 10 000, çizim kenarı 4096 px, sayfa başına süre sınırı; yerel kodda `catch_unwind`; çökme döngüsü koruması ("Bu kitap son açılışta uygulamayı kapattı."). `MalformedPdfTest` 5/5 (emülatör), Rust `malformed_pdf` 4/4.
- Bileşenler (Task 18): AIDL çeviri hizmeti dışa kapalı; asistan oturum hizmeti `BIND_VOICE_INTERACTION` ister; dışa açık bileşen tablosu `ManifestInventoryTest` ile kilitli.
- İzinler: INTERNET (paket indirme), CAMERA (kamera ve tarama, ilk kullanımda sorulur), POST_NOTIFICATIONS (anlatım ve dışa aktarma bildirimi), ön plan hizmeti izinleri (anlatım, indirme, dışa aktarma), RECEIVE_BOOT_COMPLETED, SYSTEM_ALERT_WINDOW ve harici depolama izinleri (upstream, Gelişmiş özellikler). FLASHLIGHT kaldırıldı. Açılışta izin istenmez (`ManifestInventoryTest`).
- Günlük: release günlüğüne kitap metni, tanınan metin, dosya adı, URI ve başlık yazılmaz (`LogScanTest`).
- Ağ envanteri: bölüm 3.
- Model bütünlüğü: her indirilen dosya SHA-256 ile doğrulanır (`PackDigestTableTest`, `PackDigestsTest`).
- Depo taraması (bu görev): `origin/develop..HEAD` farkında anahtar, kişisel kitap (`Test_ceviri`), ses kaydı ya da e-posta yok. Eşleşen satırlar yalnız plan metinleri, test parolaları ("gizli", "doğru") ve CI'ın `GITHUB_TOKEN` girdisi. Depodaki test PDF'leri sentetiktir (ReportLab ya da PyMuPDF; `ota_no_tounicode*.pdf` içine Amiri'nin OFL alt kümesi gömülüdür).

## 7. Sınırlar ve açık sorular

Uygulaması olmayan maddeler (ROADMAP'te açık iş). Kullanıcıya soru: **bu sürümde mi, sonra mı?**

1. Kitap favorisi (R1).
2. Kitaba not (R1).
3. EPUB kitaplığa ekleme (R1; bugün yalnız PDF).
4. Okurken otomatik kaydırma (R3; anlatımda otomatik sayfa geçişi var).
5. Okuyucu içinde sözlük (R3; sözlük yalnız çevirmen ekranında).
6. Kadın/erkek ses seçimi (R4; ek Türkçe sesler Task 22'de dinlemeyle karar).

Bilinen eksikler (ROADMAP ve DECISIONS):
- Android 15'te çok uzun bir sayfa çizimi sırasında süreç kapanabilir (`PdfRenderer$Page.finalize()`; emülatörde aşırı yükte bir kez).
- Yatay telefonda okuyucunun ilk çizimi yanlış genişlikte başlıyor (gereksiz bekleme).
- Katalog dizini başlangıçta ana iş parçacığında okunuyor (izinli okuma; karar kullanıcıda).
- Upstream çevirmen: yatay telefonda giriş kartı sıkışık; yapıştırmadan sonra eski dil adı görünüyor.
- Taranmış kitapta dil sonucu 5 sn hedefini sınırda aşıyor (emülatör).
- Osmanlıca okuma ve el yazısı tanıma insan doğrulamasından geçmedi.
- Tarayıcı ekranında durum çubuğu simgeleri açık zemin üstünde açık renkte (düşük kontrast; emülatör turu K10).
- 1.0.0 kılavuzunda bilinen boşluk: Osmanlıca bölümü (13) "[eklenecek]" olarak duruyor (`docs/KULLANIM.md` ve `docs/KULLANIM.pdf`). Osmanlıca hattı bitince Task 22'de yazılır; 1.0.0 ile verilen kılavuz bu bölüm olmadan eksiksiz sayılmaz.
- Taranmış sayfa kırpılır ya da yeniden çekilirse, okuyucunun düzelttiği sayfanın tüm metni yeni fotoğrafa taşınır ve sayfa "kısmen incelendi" olur. İnceleme ekranı taşınan tanıyıcı kelimelerini işaretlemez; okuyucu sayfayı yeni fotoğrafa göre kendisi kontrol eder (dışa aktarma uyarır). Yanlış sayfa çekildiyse metin incelemede silinmeli ya da sayfa yeniden tanınmalı.
- Klavye açıkken el yazısı yazma düzenleyicisinde Kaydet klavyenin altında kalır, kaydırınca görünür (emülatör 5558; Tab A9 bekliyor). Kitapta arama (arama klavyeyi kapatır; yatay tablette klavye açıkken 3 sonuç görünür) ve okuma düzeltme sayfası (Kaydet klavyenin üstüne kaydırılır) düzeltildi; emülatör 5558'de doğrulandı, Tab A9 bekliyor.

## 8. Cihaz testleri (Galaxy Tab A9) — hepsi bekliyor

Liste `docs/TEST_PLAN.md`'dedir: M1, M2, M3/M4, kamera ve bellek, pano, TE Task 13/17/19/20, Osmanlıca Task 15/18, M5–M7 Task 13/15/16 listeleri ve kabul matrisinin "Tab A9" sütunu. Öncelik:

1. Release APK'yı `adb install -r` ile güncelleme olarak kur; kitaplar, konumlar, paketler, ayarlar ve yarım taramalar kalır.
2. Uçak modunda kitap ekle, oku, çeviri gör, sesli oku, kaldığı yerden devam.
3. Ses kalitesi dinlemesi, Bluetooth ve kilit ekranı.
4. TalkBack turu.
5. 30 dk anlatımda pil ve ısı.
6. Gerçek kamera ve gerçek el yazısı.

Güncelleme testi (Task 21 Step 7) CI release APK'sı gerektirir; push sonrası yapılır. Yerel ön kanıt: emülatör 5560'ta debug 0.8.8 (332) üzerine debug 1.0.0 (342) `adb install -r` ile kuruldu; kitaplık (28 dosya), kaldığı sayfa ve yarım tarama kaldı (debug imza; release değil).

## 9. APK derleme ve kurulum

1. CI: `develop` dalına push sonrası GitHub Actions `build` işi imzalı release APK'larını `apk-arm64` artifact'ine koyar. Tab A9 için dosya: `app-full-arm64-v8a-release.apk`.
2. İmza doğrulaması: CI, APK imza sertifikasının SHA-256 özetini `OKUMAHANE_CERT_SHA256` değişkeniyle karşılaştırır. Elle: `apksigner verify --print-certs app-full-arm64-v8a-release.apk` çıktısındaki "SHA-256 digest" aynı olmalı.
3. Kurulum yolu 1: tablette Ayarlar > Uygulamalar > Dosyalarım > Bilinmeyen uygulamaları yükle izni; APK'yı Dosyalarım'dan aç.
4. Kurulum yolu 2: `adb install -r app-full-arm64-v8a-release.apk` (`-r` veriyi korur).
5. Debug APK'yı tablete kurma: imzası farklıdır, güncelleme olarak kurulmaz.
6. Kurulumdan önce yedek: `docs/KULLANIM.md` bölüm 16.

Kullanım kılavuzu: `docs/KULLANIM.md` ve yazdırılabilir `docs/KULLANIM.pdf` (Osmanlıca bölümü 13 henüz "[eklenecek]"; bkz. bilinen eksikler).
