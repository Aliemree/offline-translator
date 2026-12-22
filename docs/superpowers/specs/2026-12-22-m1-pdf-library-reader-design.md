# M1 — PDF kitaplığı ve okuyucu: tasarım

Durum: kullanıcı onayı bekliyor. Tarih: 2026-12-22.

## Amaç ve neden
OkumaHane'nin ilk adımı: kullanıcı (asıl okuyucu kullanıcının dayısı) PDF kitaplarını tabletteki uygulamaya ekler, kitaplıktan seçer, sayfa sayfa okur, uygulamayı kapatıp açınca kaldığı sayfadan devam eder. Okuyucu uygulamayı kendisi için gerçek okumada kullanacak; tek bir öncelikli kaynak dil yok; desteklenen tüm diller Türkçeye çevrilecek (M2, gerekirse İngilizce üzerinden offline pivot). Hedef cihaz Samsung Galaxy Tab A9 (SM-X110, Helio G99, 8.7" 1340×800, Android 16, 4 GB RAM). Okuyucu bugün PDF'leri WPS Office ile açıyor; okuma deneyimi bu alışkanlığa yakın olmalı. M2'de çeviri, M3–M4'te Türkçe seslendirme bu kitaplık ve okuyucunun üzerine kurulacak.

## Hedefler
- PDF içe aktarma (sistem dosya seçici ve "Paylaş/Birlikte aç" ile), uygulama klasörüne kalıcı kopya.
- Kitaplık ekranı: kitap listesi (kapak küçük resmi, ad, sayfa sayısı, okuma yüzdesi), son açılan en üstte, ada göre arama, kitap silme (onay penceresiyle).
- Okuyucu ekranı: WPS'e benzer sürekli dikey kaydırma, iki parmakla zoom, sayfa göstergesi ("12 / 240"), sayfaya git, gece modu (renkleri ters çevirme).
- Okuma konumunu kaydetme: sayfa ve sayfa içi kaydırma oranı; uygulama kapanınca/öldürülünce kaybolmaz.
- Yer imi: sayfaya yer imi ekle/kaldır, yer imleri listesinden sayfaya git.
- Taranmış ve dijital PDF aynı şekilde açılır (sayfa resim olarak çizilir).
- Mevcut uygulama işlevleri (metin/dosya/kamera çevirisi, TTS, overlay) aynen çalışmaya devam eder.

- Kalıcı kimlik: paket kimliği `dev.aliemree.okumahane`, uygulama adı "OkumaHane", GitHub secret'ta saklanan sabit test imza anahtarı ile imzalı CI APK'sı; sonraki sürümler veriyi silmeden güncelleme olarak kurulur. Upstream ile yan yana kurulabilir. Sabit paket adı geçen yerler (`res/xml/shortcuts.xml`, `ExampleInstrumentedTest`, `FilePathManager` harici dizin adı) uyarlanır; AIDL/intent action adları upstream uyumu için değişmez.

## Hedef dışı (M1'de yok)
- EPUB (sonraki aşama), çeviri, çift panel, metin seçme/kopyalama, TTS, notlar, favoriler, kitap kapağı düzenleme, bulut/senkronizasyon.

## Anti-hedefler (çalışsa bile başarısızlık sayılır)
- Büyük PDF'te (300+ sayfa) takılma, bellek taşması veya çökme (hedef cihaz 4 GB RAM).
- Kitaplıktaki kitabın, kaynak dosya silinince açılmaması.
- Okuma konumunun kaybolması.
- Bozuk/şifreli PDF'te sessiz çökme; açık Türkçe hata mesajı gösterilmeli.
- Mevcut çeviri işlevlerinde gerileme.
- İnternet erişimi gerektiren herhangi bir şey.

## Kısıtlar
- Offline; yeni ağ izni yok.
- minSdk 23, mevcut Kotlin 2.2.21 / Compose BOM 2024.12.01 / Navigation Compose 2.8.5 korunur.
- Upstream Rust/translator-rs koduna M1'de dokunulmaz.
- UI metinleri kaynak dosyalarında (detekt `NoHardcodedUiString`); Türkçe birincil, İngilizce varsayılan kaynak korunur.
- Mac'te yerel derleme yok; doğrulama CI (Ubuntu/Docker) üzerinde. Gerçek cihaz testi cihaz bilgisi gelene kadar bekliyor olarak kaydedilir.

## Yaklaşımlar
1. **Android `PdfRenderer` (seçilen).** Platform API'si, offline, native değişiklik yok, düşük bellek. Metin çıkarmaz; M2'de metin MuPDF/OCR ile ayrı alınır.
2. **MuPDF'i translator-rs fork'u üzerinden UniFFI ile açmak.** Görüntü ve metin tek motordan gelir; ancak upstream Rust kütüphanesinin fork'unu, CI süresini ve upstream'den erken ayrışmayı gerektirir. M2'de metin için yeniden değerlendirilecek.
3. **pdf.js/WebView.** Ağır ve yavaş; 4 GB tablette gecikme hedefine uymaz. Elendi.

Kullanıcı 1. yolu onayladı ("geliştir bakalım").

## Tasarım
### Veri (Room, KSP ile)
- `Book`: id, başlık (dosya adından; `PdfRenderer` metadata okuyamadığı için PDF başlık alanı kullanılmaz — uygulayıcı kararı), uygulama içi dosya yolu, içerik özeti (SHA-256, aynı kitabın iki kez eklenmesini önler), sayfa sayısı, eklenme ve son açılma zamanı, kapak küçük resmi yolu.
- `ReadingPosition`: bookId, sayfa indeksi, sayfa içi kaydırma oranı, güncellenme zamanı.
- `Bookmark`: id, bookId, sayfa indeksi, oluşturulma zamanı.
- Şema M2'de `Page`/`Segment`/`Translation` eklenecek şekilde genişletilebilir; Room migration testleri baştan kurulur.

### Dosyalar
- İçe aktarma: `OpenDocument` sonucu veya paylaşılan URI → `filesDir/books/<id>.pdf` kopyası (IO dispatcher, iptal edilebilir, ilerleme gösterilir). Kopya sonrası `PdfRenderer` ile açılabilirlik ve sayfa sayısı doğrulanır; başarısızsa kopya silinir ve hata gösterilir.
- Kapak: ilk sayfanın küçük resmi `filesDir/books/<id>_cover.png`.
- Silme: kitap kaydı, konum, yer imleri, PDF ve kapak birlikte silinir.

### Okuyucu
- `PdfRenderer` tek iş parçacığında kullanılır (API tek erişime izin verir); sayfa çizimi tek bir coroutine dispatcher üzerinden sıralanır.
- `LazyColumn` ile sürekli dikey sayfalar; yalnız görünür sayfalar ve bir önceki/sonraki sayfa çizilir; bitmap önbelleği bayt sınırlı `LruCache` (ilk değer: bellek sınıfına göre, örn. 4 GB cihazda ~48 MB) — ölçümle ayarlanır.
- Zoom (uygulayıcı kararı): WPS gibi bütün belge büyür; iki parmak ve çift dokunma, en fazla 3×, büyütülmüş hâlde yatay kaydırma. Bu nedenle okuyucu `LazyColumn` üzerinde ortak bir ölçek/kaydırma katmanıyla kurulur.
- Çizim: 1× düzeyinde sayfa genişliği kadar tam sayfa bitmap. Zoom > 1× iken tam sayfa yeniden çizilmez; yalnız ekranda görünen bölge `PdfRenderer.Page.render` dönüşüm matrisiyle ekran çözünürlüğünde çizilir (bitmap ekran boyutunu aşmaz).
- Konum kaydı: kaydırma durunca (debounce) ve ekran arka plana geçince.
- İbranice/Farsça/Arapça kitaplar sağdan sola okunur, ancak PDF sayfa sırası dosyadaki sıradır; M1'de sayfa sırası değiştirilmez.
- Ekran döndürme ve tablet/telefon genişliğinde çalışır; durum ViewModel + `SavedStateHandle` ile korunur.

### Gezinme
- NavHost'a `library` ve `reader/{bookId}` rotaları eklenir. Ana ekrana "Kitaplık" girişi eklenir. Uygulamanın açılış ekranı M1'de değişmez (mevcut kullanıcı akışı korunur); OkumaHane markalamasında kitaplık açılış ekranı olabilir.
- Dışarıdan gelen PDF (uygulayıcı kararı, teknik olmayan okur için):
  - "Birlikte aç" (`ACTION_VIEW`, `application/pdf`) yeni eklenir: PDF kitaplığa eklenir (zaten varsa mevcut kayıt) ve doğrudan okuyucuda kaldığı sayfadan açılır.
  - "Paylaş" (`ACTION_SEND`) ile gelen PDF'te iki düğmeli pencere: "Kitaplığa ekle ve oku" / "Belgeyi çevir" (mevcut akış korunur).

### Hata durumları
- Şifreli PDF (`SecurityException`), bozuk PDF (`IOException`), yetersiz depolama, desteklenmeyen dosya: Türkçe, anlaşılır mesaj; kitaplığa yarım kayıt eklenmez.

## Geçici kabul eşikleri (uygulayıcı kararı; cihaz ölçümünden sonra güncellenir)
- Kitaplıktan açılışta ilk sayfanın görünmesi ≤ 1 sn.
- Normal kaydırmada sayfanın boş kalması ≤ 300 ms.
- 300 sayfalık PDF içe aktarma (kopya + doğrulama + kapak) ≤ 10 sn.
- Okuyucuda Java heap ≤ 256 MB; 300+ sayfada OOM yok.

## Sonraki aşamalara hazırlık (M1'de kurulur, M2–M4'te doldurulur)
Kullanıcı kararı: okuma takibi (seslendirilen cümlenin iki panelde vurgulanması, otomatik sayfa geçişi, kaldığı cümleden devam) gerçek kullanımda aktif çalışacak. M1 yapısı bunu engellememeli:
- Sayfa bileşeni, sayfa görüntüsünün üstüne PDF nokta koordinatında verilen kutuları çizen bir katman (overlay) kabul eder. M1'de boş; M4'te aktif cümle kutusu buradan çizilir. Koordinat dönüşümü (PDF noktası → ekran, zoom/kaydırma dahil) M1'de test edilir.
- `ReadingPosition` alanlarına null olabilen `segmentId` eklenir; M1 yalnız sayfa/kaydırma yazar, M4 cümle konumunu yazar. Şema değişikliği gerekmez.
- Okuyucu durumu tek bir ViewModel'de "geçerli sayfa" akışı olarak tutulur; M4'te seslendirme bu akışı sürerek otomatik sayfa geçişi yapar (kullanıcı kaydırması ile çakışma kuralı M4'te).
- M2 için kayıt: vurgu kutuları sayfa üzerindeki metin koordinatlarını gerektirir. `PdfRenderer` bunu vermez; dijital PDF'te MuPDF (translator-rs üzerinden yeni UniFFI dışa aktarımı), taranmış sayfada mevcut PaddleOCR kutuları kaynak olacak. Bu seçim M2 tasarımında yapılır.

## Test
- Unit: repository (içe aktarma, tekrar engelleme, silme), konum kaydetme mantığı, önbellek boyut hesabı.
- Room: DAO ve migration testleri (instrumentation).
- Instrumentation: kamu malı/sentetik 1, 50 ve 300+ sayfalık PDF, şifreli ve bozuk PDF ile içe aktarma ve açma.
- CI: mevcut debug APK + unit test işi.
- Cihaz (bekliyor): 4 GB tablet, yatay/dikey, işlem öldürme sonrası doğru sayfa, uçak modu, büyük PDF'te kaydırma akıcılığı ve bellek.

## Uygulayıcıya bırakılanlar
- Room/KSP sürümlerinin Kotlin 2.2.21 ile uyumlu seçimi.
- Kitaplık kartı ve okuyucu araç çubuğunun görsel ayrıntıları (mevcut Material3 teması).
- Önbellek ve çözünürlük sayılarının ölçümle ayarı.
