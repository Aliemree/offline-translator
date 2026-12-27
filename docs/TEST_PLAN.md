# Test ve kabul planı
Yalnız kamu malı veya sentetik test belgeleri kullan; kişisel kitapları commit etme.
## Cihaz matrisi
En az bir gerçek Android telefon (ARM64), bir tablet; eski/düşük RAM'li desteklenen cihaz olanaklıysa. Portre/yatay, ekran döndürme, process death, düşük depolama, izin reddi, uçak modu ve ağ değişimleri. Emülatör CI testleri gerçek cihaz doğrulamasının yerine geçmez.
## Kabul senaryoları
- 5+ farklı kitap içe aktar, ayrı konumları hatırla; yeniden aç/işlem öldür ve geri dön.
- 1, 50 ve 300+ sayfa; dijital, taranmış, karışık, RTL, çift sütun, bilimsel denklem, eksik font, şifreli/bozuk PDF; anlaşılır hata, veri kaybı yok, sınırlı RAM.
- en/fa/ar/he -> tr: kurulu modeller ile uçak modunda çevir; otomatik dil uygun değilse manuel, çözümlenmeyen metin için görünür hata. Cache hit, yanlış dile geçiş ve iptal testi.
- Orijinal/Türkçe segment eşleştirme: 1:1, çoklu, farklı cümle sayısı, sağdan sola. Cümleye dokunup okut; vurgu gerçekten duyulan segmentle eşleşir (sentez başlangıcıyla değil). Scroll ve sayfa bitişi, otomatik geçiş kapalı ve açık.
- TTS: doğal Türkçeyi ana dili Türkçe olan kişilerle roman, bilim, sayı/tarih/kısaltma/isim örnekleriyle değerlendir. TTS paket kurulumu, hız ve ses değişimi; başlangıç gecikmesi, real-time factor, RAM/ısı/batarya, hata/iptal; kaliteyi objektif test ve dinleme ile belgele.
- Ekran kapalı, kulaklık, audio focus, telefon görüşmesi, bildirim kontrolleri; yeniden açınca doğru cümle.
- Bluetooth kulaklık (Tab A9): vurgu ile duyulan ses arasındaki farkı ölç. `HEAD_POSITION` A2DP gecikmesini saymaz; `TIMESTAMP` kipiyle karşılaştır ve sonucu PROGRESS'e yaz.
- Kamera: hareket/ışık/odak, dondurma, izin reddi, arka plan/ön plan, OCR metin paylaşma, uçak modu, model eksikliği.
- UI: 360dp telefon ve geniş tablet, yön değişimi, büyük yazı, TalkBack, kontrast, hedef dil ve RTL.
- Online tercihe bağlı, varsayılan kapalı; offline modda izinsiz belge çıkışı yok; sırlar loglarda yok.
- CI artifact gerçekten kurulabilir; doğru ABI, imza, versionCode/artifact, güncelleme ve upstream APK ile yan yana kurulum. Upstream metin/dosya/fotoğraf çeviri, sözlük, TTS ve overlay regresyon testi.
## Bitti ölçütü
Unit/integration ve ilgili instrumentation testleri + CI sonucu + manuel kabul kaydı. Ölçüm hedefleri M0 cihaz benchmark sonrası belirlenir; doğrulanmamış özellik tamamlandı sayılmaz.

## M1 tablet kabul kontrol listesi (Galaxy Tab A9, SM-X110, Android 16, 4 GB)
### Kurulum
- CI artifact `apk-arm64` içindeki imzalı `app-full-arm64-v8a-release.apk` dosyasını kur.
- Yol 1: Ayarlar → bilinmeyen kaynaklardan yükleme izni ver, APK'yı dosyadan aç.
- Yol 2: `adb install -r app-full-arm64-v8a-release.apk`.
- Debug APK ile release APK aynı paket adını taşır ama imzaları farklıdır. Tablete debug APK kurma.
### Maddeler (her biri bekliyor)
- [ ] APK kurulumu (`adb install` veya dosyadan) — bekliyor
- [ ] Uçak modunda PDF ekle ve aç — bekliyor
- [ ] 300+ sayfalık PDF'te kaydırma akıcılığı — bekliyor
- [ ] 3× zoom ve yatay kaydırma — bekliyor
- [ ] Ekranı döndürme — bekliyor
- [ ] Uygulamayı kapat/aç, son sayfaya dönüş — bekliyor
- [ ] "Birlikte aç" (Dosyalarım'dan) — bekliyor
- [ ] "Birlikte aç" (WPS'ten) — bekliyor
- [ ] Paylaş penceresi — bekliyor
- [ ] Gece modu — bekliyor
- [ ] Yer imi — bekliyor
- [ ] Silme onayı — bekliyor
- [ ] Mevcut metin çevirisi regresyonu — bekliyor
- [ ] Mevcut kamera çevirisi regresyonu — bekliyor
- [ ] Mevcut belge çevirisi regresyonu — bekliyor
- [ ] Sonraki CI sürümü veri silmeden güncelleme olarak kurulur — bekliyor

## M2 Galaxy Tab A9 kontrol listesi (SM-X110, Android 16, 4 GB)
Emülatör turları (yerel) ve CI bu listenin yerine geçmez.
- [ ] En az iki kaynak dilde (ör. en, he/ar) kitap açılır; dil algılanır — bekliyor
- [ ] Çeviri paketi panelden indirilir (onay boyutu görünür, ilerleme, iptal ve yeniden dene) — bekliyor
- [ ] Uçak modunda sayfa çevirisi (Metin, Çeviri, İkisi görünümü) — bekliyor
- [ ] Cümleye dokununca sayfada doğru kutu; uzun basınca kopyala — bekliyor
- [ ] Türkçe kitapta çeviri yok, metin temiz bölünmüş — bekliyor
- [ ] Taranmış kitapta OCR; kalite paketi önerisi ve kurulumu — bekliyor
- [ ] Şifreli PDF ve RTL kitap (okuma sırası, sağdan sola panel) — bekliyor
- [ ] Yan yana (yatay) ve alt alta (portre) düzen; döndürmede sayfa korunur — bekliyor
- [ ] Sayfaya git (sayı tuş takımı; klavye düzeni değişmez) — bekliyor
- [ ] Büyük yazı ve 360 dp telefon düzeni; TalkBack ile cümle gezintisi — bekliyor
- [ ] 4 GB cihazda çeviri sırasında bellek ve ısı (`dumpsys meminfo`) — bekliyor

## M3/M4 Galaxy Tab A9 kontrol listesi (SM-X110, Android 16, 4 GB)
Her madde bekliyor. Emülatör sonuçları cihaz kanıtı değildir. Sonuçlar `docs/PROGRESS.md`'ye yazılır.
### Ses kalitesi
- [ ] Ana dili Türkçe en az 5 kişiyle dinleme (roman, bilim, sayı, tarih, kısaltma, isim); normalleştirici örnek listesi (Roma rakamı, aralık, para, simge, ½ ¼ ¾, dipnot) kayda geçer — bekliyor
- [ ] Duraklama doğallığı (virgül, nokta, paragraf, tire) — bekliyor
### Senkron
- [ ] Vurgu-ses uyumu, hoparlör: kayma görünür değil — bekliyor
- [ ] Vurgu-ses uyumu, Bluetooth kulaklık: `HEAD_POSITION` ile `TIMESTAMP` karşılaştır; fark > 150 ms ise varsayılan `TIMESTAMP` olur — bekliyor
### Ölçüm (`NarrationBenchActivity`, `NarrationRealAudioTest -e localAudio true`)
- [ ] TTFA ≤ 400 ms — bekliyor
- [ ] RTF (gerçek zamanlı çarpan) — bekliyor
- [ ] PSS, anlatım ve çeviri birlikte çalışırken (`dumpsys meminfo`) — bekliyor
- [ ] Sayfa geçişi boşluğu < 300 ms (gerçek kitap) — bekliyor
- [ ] `NarrationBenchActivity` ölçümü ve `NarrationRealAudioTest` cihazda koşar — bekliyor
### Dayanıklılık
- [ ] 30 dk kesintisiz okuma: ısı ve pil tüketimi — bekliyor
- [ ] 60 dk uyku zamanlayıcısı: durur, kalan süre ve işaret doğru — bekliyor
### Arka plan ve kesintiler
- [ ] Kilit ekranı kontrolleri — bekliyor
- [ ] Bildirim kontrolleri; bildirime dokununca anlatılan kitap açılır — bekliyor
- [ ] Bluetooth düğmeleri (oynat/duraklat, sonraki/önceki cümle) — bekliyor
- [ ] Sesli arama kesintisi ve sonrası devam — bekliyor
- [ ] Kulaklık çıkarınca duraklar — bekliyor
- [ ] Süreç öldürülünce aynı cümleden devam (uygulamayı ve süreci öldür, oynat) — bekliyor
- [ ] Bildirimi kaydırıp atma: duraklatılmışken bildirim kalkar, çalarken kalır — bekliyor
- [ ] Önizleme, odak kaybıyla duraklamış anlatımı duraklatılmış tutar — bekliyor
### Kamera ve bellek
- [ ] Gerçek arka kamera ile "Dondur ve çevir" (Tab A9): odak, yakınlaştırma, net Türkçe metin — bekliyor
- [ ] Düşük ışıkta kamera ve ışık düğmesi (flaşlı cihaz) — bekliyor
- [ ] Depolama doluyken "Dondur ve çevir": "Fotoğraf kaydedilemedi. Depolama dolu olabilir." uyarısı, TalkBack okur (emülatörde yazılamaz klasörle denendi; gerçek dolu depolama) — bekliyor
- [ ] İzin reddi ve kalıcı ret gerçek cihazda (Ayarlar'a gidip dönünce kamera açılır) — bekliyor
- [ ] Kamera hatası (kapanan kamera, çekim hatası): "Fotoğraf çekilemedi. Tekrar deneyin." uyarısı, düğme yeniden etkin — bekliyor
- [ ] Galeriden paylaşılan görüntü, "Modeller iyileştiriliyor" ekranında süreç öldürülünce: geri dönüşte kırpma yine açılır (gerçek gönderen uygulamanın okuma izni süreç ölümünden sonra da geçerli mi) — bekliyor
- [ ] Kameradan "Dondur ve çevir" fotoğrafı: TranslatorApp onImageReady(uri, true) eşlemesi; sonuçtan çıkınca dosya silinir (enstrümanlı test görüntüyü doğrudan verir) — bekliyor
- [ ] Paylaşılan görüntü başka uygulamada (Galeri/WhatsApp) açılıyor; çeviri ekranından çıkınca kopya siliniyor — bekliyor
- [ ] Anlatım çalarken kamerayı aç: "Kamera açıkken sesli okuma duraklatıldı. Kitaba dönünce "Sesli oku" düğmesine dokunun." notu, çıkınca anlatım kendiliğinden başlamaz — bekliyor
- [ ] Anlatım sırasında kamera ve fotoğraf OCR (4 GB): `dumpsys meminfo` tepe değeri ve uygulama sağlığı — bekliyor
- [ ] Tab A9 (4 GB): `tools/perf/mem_scenarios.sh <seri> dev.aliemree.okumahane S1 S2 S3 S4 S5`; debug (debuggable) paket gerekir, release pakette `OCR_MODEL_MB=<ocr+ppocr MB>` verilir. S1–S4 tepe TOTAL PSS ≤ 900 MB, S5: aynı süreç (tek PID) ölçüm boyunca canlı, günlükte `Released [OCR] [] on trim level 15` satırı var ve `Releasing OCR failed` yok, düşüş ≥ OCR modelinin %80'i (kaba alt sınır) (emülatör 5560, 3 GB, yalnız yol gösterici: S1 584, S2 432, S3 352; S5 güncel betikle 665 → 159 MB) — bekliyor
- [ ] S4 Osmanlıca kitap + panel bellek ölçümü (emülatör ve Tab A9) — bekliyor
### Pano, paylaşım ve uzun metin (M5–M7 Task 4)
- [ ] Tab A9: 50 000 karakterlik metni başka uygulamadan "OkumaHane ile çevir" (PROCESS_TEXT); açılır pencere donmadan açılır, çeviri kaydırılır — emülatörde geçti, cihazda bekliyor
- [ ] Tab A9: uzun çeviride (4 000+ karakter) seçim ve sözlük parça içinde çalışır; "Çeviriyi kopyala" tamamını kopyalar — bekliyor
- [ ] Tab A9: okuyucuda cümleye uzun bas → Kopyala/Paylaş; başka uygulamaya düz metin yapıştırılır — emülatörde geçti, cihazda bekliyor
- [ ] Telefon dikey, yazı 1,3: yapıştır/kopyala ve uzun metin açılır penceresi — uzun metin açılır penceresi emülatörde turlandı (düzeltme turu 1, kalem simgesi görünür); yapıştır/kopyala telefon turu ve gerçek telefon bekliyor
- [ ] Tab A9, yazı 1,3: 50 000 karakter PROCESS_TEXT açılışı ve döndürme süresi (açılış ve döndürmede donma yok; giriş "Metni düzenle" önizlemesi) — bekliyor
- [ ] Tab A9, yazı 1,3: uzun çeviride parça sınırını geçen seçim (tutamaç sınırda durur; tek seçim görünür) ve TalkBack ile parçaların okunması — bekliyor
- [ ] CI ya da Tab A9: uzun metin testine duvar saati sınırı (yığın örneği kapısına ek) — bekliyor
- Not: 100 ms ana iş parçacığı denetimi ve "tüm parçalar çevrildi" denetimi `ClipboardShareInstrumentedTest.fiftyThousandCharsTranslateWithoutBlockingMain` içindedir (açılış, çeviri, döndürme); Robolectric `LongProcessTextTest` parça yapısını denetler.
### Kitap çeşitleri ve ekran
- [ ] Tab A9, TalkBack (M5–M7 Task 11): kitaplık → kitap aç → sayfa → cümle → anlatım başlat/duraklat → içindekiler → ayarlar; ana sayfa hızlı eylemleri; tarayıcı çekimi. Yan yana panelde önce sayfa paneli, sonra metin paneli, sonra çubuk okunur; Ayarlar anahtar satırları adıyla okunur — bekliyor
- [ ] Tab A9: gerçek duvar kâğıdından türeyen dinamik renklerde metin kontrastı (açık ve koyu tema) — bekliyor
- [ ] Tab A9, yazı 2,0: çevirmen dil satırında kitaplık ve ayarlar düğmeleri 48 dp ve görünür — bekliyor
- [ ] RTL kitap anlatımı — bekliyor
- [ ] Taranmış kitap anlatımı (OCR kutuları, sayfa boşluğu) — bekliyor
- [ ] Büyük yazı, telefon düzeni (anlatım çubuğu ekranın %35'ini aşmaz, denetimler görünür) — bekliyor

## TE Task 13 Hibrit PDF — Galaxy Tab A9 kontrol listesi (her biri bekliyor)
- [ ] Matbu sayfa tanıma süresi (`recognize_printed_page`, sayfa başı ms; Latin v5 paketiyle ve paketsiz) — bekliyor
- [ ] Tanıma sırasında tepe RSS ve dışa aktarmadan sonra kalan bellek (emülatörde 946 MB tepe, 822 MB kalan; modeller dışa aktarma bitince bırakıldıktan sonra emülatörde 950–1017 MB tepe, 346–365 MB kalan) — Tab A9 bekliyor, bir sonraki cihaz turunda zorunlu
- [ ] Bildirimden İptal gecikmesi (emülatörde 20 s; motor aşamaları arasında denetlenir) — bekliyor
- [ ] Hibrit PDF'i Samsung Notes ve Google Drive'da aç; kelime ara ve seç — bekliyor
- [ ] Metin tanımalı ya da 5 sayfadan uzun dışa aktarmada bildirim izni penceresi, ilerleme ve bitiş bildirimi (kilit ekranında başlık görünmez) — emülatör 5558'de hizmet ve bildirim doğrulandı, Tab A9 bekliyor
- [ ] 20 sayfalık matbu tarama Otomatik'te dışa aktarılırken Ana ekran ve 2–3 başka uygulama: ya PDF hizmetle biter ya da taslakta "PDF yapımı yarıda kaldı" görünür; sessiz kayıp yok — emülatörde süreç öldürülerek doğrulandı, Tab A9 bekliyor
- [ ] "Yarım dakika" durma ipucu Tab A9'da ölçülen İptal gecikmesiyle doğrulanır — bekliyor
- [ ] İptal'den sonra ekranda ve bildirimde "Durduruluyor…" görünür, ikinci İptal yok; durma süresi ölçülür — bekliyor
- [ ] Dışa aktarmadan sonra OCR modelleri bırakılıyor mu (son dışa aktarma bitince `releaseBookOcrWhenIdle`; PSS ölçümü) — emülatörde VmRSS 346 MB'a indi, Tab A9 bekliyor
- [ ] Latin v5 kuruluyken dil vermeden Osmanlıca sayfa: Görüntü olarak yazılır; Türkçe sayfa Hibrit kalır; tepe RSS (katalog motoru da yüklenir) — bekliyor
- [ ] Wi-Fi kapalıyken kalite paketi indir: hata metni ve "Tekrar dene" ekranda kalır; 60 s içinde takılma biter — bekliyor
- [ ] Cihaz tarihi yanlışken (ör. 2015) kalite paketi indir: "Güvenli bağlantı kurulamadı… tarih ve saati kontrol edin" metni çıkar; tarih düzelince "Tekrar dene" paketi kurar — emülatör 5558'de geçti (tablet yatay ve telefon dikey, yazı 1,3), Tab A9 bekliyor
- [ ] El yazısı taramasında dışa aktarma: "El yazısı tanıma henüz yok" notu, Hibrit seçilemez, kalite paketi önerisi yok — emülatör 5558'de geçti, Tab A9 bekliyor
- [ ] Paket indirme listesinde yokken (eski/bozuk liste): metin listenin yeniden indirildiğini söyler; liste bitince "Tekrar dene" paketi bulur — yalnız birim testi, cihazda bekliyor
- [ ] Tab A9: derlemden 3 bozuk PDF Dosyalar'dan; Türkçe uyarı, çökme yok; dev medya kutulu sayfada bellek — bekliyor
- [ ] Tab A9: her OCR motoru için sayfa başına OCR p95 süresi; `OCR_TIMEOUT_MS` bu ölçümle ayarlanır — bekliyor
- [ ] Tab A9: 3×14400 pt sayfa ve Flate bombası Dosyalar'dan; okuyucu açılır, çökme yok — yalnız emülatörde doğrulandı, cihazda bekliyor
- [ ] Tab A9: Dosyalar'dan açılan kitap çökünce, aynı dosya yeniden açıldığında okuyucu yerine kitaplık uyarısı — emülatörde doğrulandı, cihazda bekliyor
- [ ] Tab A9: gerçek bellek taşmasında "Bu sayfa çizilemedi." ve kitabın açık kalması — bekliyor
- [ ] Tab A9: 10 000+ sayfalık meşru kitap yük altında açılır (`OPEN_TIMEOUT_MS` 30 s + sayfa başına 2 ms); açılış süresi ölçülür — bekliyor
- [ ] Tab A9: metin çıkarımında çöken kitap (sayfa çizildikten sonra) yeniden açılınca kitaplık uyarısı — yalnız birim testi, cihazda bekliyor
- Bilinen sınır: görünüm 2666 px'ten genişse (büyük tablet yatay) sayfa genişliğe sığdırılınca en büyük yakınlaştırma 3'ün altında kalır; düzen genişliği 8000 px ile sınırlı (`MAX_LAYOUT_WIDTH_PX`).
- Bilinen sınır: 1:15'ten uzun sayfa (fiş, webtoon şeridi) kısa kenarından gerilmiş çizilir.
- [ ] Dayı ile deneme: yazdırılmış `docs/KULLANIM.pdf` ile Tab A9'da kitap ekleme, okuma, çeviri görme, sesli okuma ve durdurma, kaldığı yerden devam; takıldığı adımlar not edilir — bekliyor (son görevin yeniden ürettiği, "[eklenecek]" bölümü kalmamış PDF ile)
- [ ] Tab A9: kılavuzdaki Samsung yolları (Tablet hakkında > Yazılım bilgileri > Yapım numarası; Ekran > Yazı tipi boyutu) cihazda doğrulanır — bekliyor

## TE Task 17 El yazısı — Galaxy Tab A9 kontrol listesi (her biri bekliyor)
- [ ] Gerçek el yazısı: kullanıcının kendi sayfası (veri cihazda kalır, paylaşılmaz); not, İncele, düzeltme, PDF'i güncelle — bekliyor
- [ ] İşaret kalibrasyonu: Kontrol/Okunamaz işaretleri gerçek hatalarla örtüşüyor mu — bekliyor
- [ ] Yayın öncesi kapı (Tarama Task 20): gerçek yaşlı el yazısı, en az 5 sayfa / 300 kelime; işaretsiz kelimelerde doğruluk ≥ 0,80, Okunamaz kelimelerin en çok %20'si doğru (DECISIONS Tarama Task 15 (5a)) — bekliyor
- [ ] İnceleme akıcılığı: 20+ işaretli sayfada Sonraki işaret / Doğru gecikmesi — bekliyor
- [ ] Metin PDF'i: cihazda hangi yazı tipi seçildi (Roboto / RobotoStatic / Noto), PDF boyutu, Samsung Notes ve Drive'da metin seçimi — bekliyor
- [ ] PDF'i güncelle: 20 sayfalık kitapta süre ve tepe bellek; okuyucu aynı sayfada yeniden açılır — bekliyor

## TE Task 19 Canlı önizleme — Galaxy Tab A9 kontrol listesi (her biri bekliyor)
- [ ] Canlı çerçeve gerçek sayfanın kenarına oturuyor mu (dikey ve yatay; döndürme kilidi açık ve kapalı) — bekliyor
- [ ] `ScanBenchActivity` canlı satırları: medyan ≤ 150 ms; 10 dk tarayıcı açıkken PSS düz kalıyor — bekliyor
- [ ] Pil ve ısı: tarayıcı 10 dk açık, canlı çerçeve çalışırken pil düşüşü ve cihaz sıcaklığı — bekliyor
- [ ] Otomatik çekim: elde tutulan sayfa 1 sn sabitken çekilir; aynı sayfa ikinci kez çekilmez; sayfa çevrilince 2 sn sonra yeni sayfa çekilir — bekliyor
- [ ] Çizgili kâğıt ayarı: çizgili defter sayfası ayar açık ve kapalı okunur; çizgiler kelime sanılmıyor — bekliyor
- [ ] ENGELLEYİCİ — gerçek kitapla otomatik çekim: (a) kitap sehpada/masada, tablet üstünde tutulur; sayfa çevrilince yeni sayfa çekilir, açık kitabın çerçevesi yerinde kalsa bile; (b) titreyen elde tutma; (c) el hızlıca kadrajdan geçerken "Bu sayfa çekildi" ipucu yeni sayfada yanlış kalmıyor — bekliyor
- [ ] Depolama dolu iken otomatik çekim açık ve sayfa sabit: 10 sn'de tek deneme, ardından "Otomatik çekim şu an çalışmıyor" — bekliyor
- [ ] Tarayıcı arka planda süreç kapatılıp geri gelince kadrajdaki sayfa ikinci kez çekilmiyor — bekliyor

## TE Task 20 — tarama ve el yazısı, yalnız cihazda (Galaxy Tab A9 ve bir telefon; her biri bekliyor)
Emülatör sonucu cihaz sonucu sayılmaz. Sentetik el yazısı sayıları (PROGRESS, `htr_eval`) gerçek el yazısı sonucu sayılmaz.
- [ ] Gerçek kamera, Tab A9 ve telefon: odak, loş ışık, gölge, kâğıt türleri (beyaz, sarı, çizgili, ince); köşe algılama başarısı; deklanşörden onaya gecikme — bekliyor
- [ ] Samsung CameraX tuhaflıkları (Tab A9): önizleme yönü, çekim çözünürlüğü, ses tuşuyla deklanşör; kamera açılamazsa galeri yolu — bekliyor
- [ ] Gerçek el yazısı (kullanıcının kendi sayfası; veri cihazda kalır, paylaşılmaz): doğruluk, işaret kalibrasyonu, inceleme akıcılığı — bekliyor (yayın öncesi kapı: TE Task 17 listesi)
- [ ] Performans tablosu (`ScanBenchActivity`): sayfa başı işleme ve tanıma ms, canlı çerçeve medyanı; 50 sayfalık oturumda tepe PSS, ısı ve pil düşüşü — bekliyor
- [ ] Oluşan Görüntü/Hibrit/Metin PDF'i Samsung Notes ve Google Drive PDF görüntüleyicide: açılır, kelime aranır ve seçilir — bekliyor
- [ ] Telefon yatay, yazı 1,3: inceleme ekranında başlık ve "PDF'i güncelle" tek satırda; sayfa ve metin yüksekliğin çoğunu alır; yazarken "Klavyeyi kapat" klavyeyi kapatır — emülatör 5556 (telefon boyutu) ve 5558'de doğrulandı, gerçek telefonda bekliyor. Yazarken (telefon yatay) üst çubuk, başlık ve sayfa görüntüsü çekilir, "Klavyeyi kapat" alanın yanındadır; kelime alanı, Uygula ve "Klavyeyi kapat" klavyenin üstünde tam görünür — emülatör 5558'de Gboard ile doğrulandı: 872×392 dp yazı 1,3 ve 2,0, 780×360 dp yazı 1,3 ve 2,0. Gerçek telefonda, başka klavyelerde ve 360 dp'den kısa pencerede bekliyor. "PDF'i güncelle" sürerken tek satır başlıkta ilerleme yazısı tek satırdır (780×360 dp, yazı 2,0, emülatör).
- [ ] Kelime alanına başka kelime yazılınca düğme "Yazdığımı kaydet" olur; "Sözlüğe ekle" yazılan kelimeyi koyar ve sözlüğe onu ekler (tanınan yanlış kelimeyi değil); TalkBack düğmeyi "“kelime” kelimesini sözlüğe ekle" diye okur — emülatörde doğrulandı (TalkBack hariç), cihazda bekliyor.
- [ ] İncelemede kelime yazıp "Doğru"ya dokunmak yazılan kelimeyi saklar — birim + emülatör 5556 turu ve 5558 testi, cihazda bekliyor
- [ ] Uçak modunda baştan sona akış (tarayıcı → düzenleyici → dışa aktarma → okuyucu → inceleme), Tab A9 — bekliyor

## Osmanlıca Task 15 Latin harfli katman — yalnız cihazda (Galaxy Tab A9 ve bir telefon; her biri bekliyor)
Emülatör sonucu cihaz sonucu sayılmaz.
- [ ] Okunmuş sayfada katman geçişi (Orijinal ↔ Latin harfli ↔ Günümüz) ≤ 100 ms: `OttomanLatinLayerTest#layerSwitchTakesAtMost100msOnADevice` Tab A9 ve telefonda geçer (beş geçişin ortancası) — bekliyor (cihaz). Test emülatörde atlanır (`assumeFalse`), CI'daki `library` kapısı zaman sınırına bakmaz; emülatörde `layerSelectorSwitchesBetweenTheGivenLayers` yalnız doğru katmanın çizildiğini denetler.
- [ ] TalkBack Türkçe ses: uygulama İngilizceyken Latin harfli ve Günümüz metni Türkçe okunur (LocaleSpan "tr"); Osmanlıca metin Arapça okunur — bekliyor (cihaz)
- [ ] İlk Osmanlıca sayfa açılışında ana iş parçacığı takılmaz (StrictMode disk okuma uyarısı yok; sözlük paketi kuruluyken ve kurulu değilken) — bekliyor (cihaz)
- [ ] Osmanlıca Günümüz katmanı: her cümlede "Taslak · sözcük sadeleştirme"; değiştirilen kelimede noktalı çizgi; TalkBack kelimeden sonra "sadeleştirildi" der — bekliyor (cihaz, TalkBack)
- [ ] Anlam kartı ve "Karşılığı değiştir": kart Türkçe okunur, Arapça başlık `ar` yerel ayarıyla okunur; kayıt sonrası sayfa yeni karşılığı gösterir — bekliyor (Tab A9)
- [ ] Alt alta görünüm ve Ayarlar > Osmanlıca: tablet yatay/dikey ve telefon, yazı 1,3 ve 2,0'da kırpılma yok; yazı boyutu ayarı kitap yeniden açılınca uygulanır — bekliyor (Tab A9 + telefon)
- [ ] Sözlük paketi yayınlandığında: dil yöneticisinden indir, ekrandan çık, indirme sürer; uçak modunda hata dize kaynağıyla görünür; kitap açıkken sil → panel kurallara döner — bekliyor (paket yayını ve cihaz)

## M5–M7 Task 13 Depolama ve disk dolu — yalnız cihazda (Galaxy Tab A9 ve bir telefon; her biri bekliyor)
Emülatör sonucu cihaz sonucu sayılmaz.
- [ ] Ayarlar > Depolama: kitap başına dosya, metin ve çeviri boyutu; paketler; yarım taramalar; boş alan. Telefon dikey/yatay, yazı 1,3 ve 2,0'da kırpılma yok; TalkBack başlıkları ve düğmeleri Türkçe okur — bekliyor (cihaz)
- [ ] "Bu kitabın çevirilerini sil" ve "Tüm çeviri önbelleğini temizle" önce sorar; sonra kitap açılınca çeviriler yeniden yapılır; okuma yeri ve yer imleri aynı kalır — bekliyor (cihaz)
- [ ] Gerçek dolu disk: içe aktarma "Depolama dolu…" ve "Depolamayı aç" (Depolama ekranı açılır); paket indirmesi başlamaz ve disk dolu mesajını gösterir; çeviri ekranda kalır ve bir kez "Depolama dolu. Çeviriler gösteriliyor ama kaydedilmiyor." uyarısı çıkar; okuma yeri kaybolmaz — bekliyor (cihaz)
- [ ] 300 MB'ı aşan çeviri önbelleği: açılıştan sonra uygulama boştayken temizlik çalışır (logcat `CacheQuota`), açık ve son 7 günde açılan kitaplar etkilenmez — bekliyor (cihaz, büyük kitaplık)

## M5–M7 Task 15 PERF-1 dev vektör sayfa — yalnız cihazda (Galaxy Tab A9 ve bir telefon; her biri bekliyor)

- [ ] Dev vektör sayfalı PDF (sentetik ya da kamu malı harita) içe aktarma ≤ 5 sn; kitap kapaksız eklenir, kapak sonra gelir ya da 5 sn'de yer tutucu kalır ve sonraki açılışta yeniden denenmez — bekliyor (cihaz)
- [ ] Okuyucuda ≤ 1 sn'de gösterge ya da düşük çözünürlüklü resim; 2 sn'de "Sayfa çiziliyor, biraz sürebilir."; uygulama donmaz (ANR yok); tam resim süresi `PdfRender` günlüğünden yazılır — bekliyor (cihaz). Süre hedefi kaçarsa B yolu (MuPDF çerez iptali) ayrı karar.
- [ ] Telefon yatay: gösterge görünür; TalkBack "Sayfa çiziliyor" metnini bir kez okur — bekliyor (cihaz)
- [ ] Ağır sayfada hızlı kaydırma: ekrandan çıkıp dönen sayfa yeniden uzun çizim beklemez; ön çizim döngüsü takılmaz (sonraki ve önceki sayfa çizilir) — bekliyor (cihaz)
- [ ] Tarama kitabında art arda iki dosya değişimi: kapak son dosyanın ilk sayfasını gösterir — bekliyor (cihaz)
- [ ] Tarama kitabını ekledikten hemen sonra (kapak gelmeden) dosyasını değiştir: kapak yeni dosyanın ilk sayfasını gösterir — bekliyor (cihaz); Robolectric `CoverJobTest.replaceBeforeTheImportCoverIsDrawnShowsTheNewFile` yeşil
- [ ] Dosya değişiminden hemen sonra kitabı sil: kitaplık klasöründe `<id>_cover.png` kalmaz — bekliyor (cihaz); Robolectric `CoverJobTest.bookDeletedWhileItsReplacementCoverDrawsLeavesNoCover` yeşil

### Osmanlıca seslendirme (Task 18)
- [ ] Türkçe sesin â/î/û ve eski kelimeleri okuması (Latin harfli ve Günümüz katmanı, DFKI ve Piper sesi) — cihazda bekliyor
- [ ] Osmanlıca kitapta uyku zamanlayıcısı ve kilit ekranı kontrolleri değişmeden çalışır — cihazda bekliyor
- [ ] Telefon dikeyde anlatım sırasında panel etkin cümleyi takip eder — cihazda bekliyor
- [ ] Türkçe sesle `hâlâ`, `kâğıt`, `lâzım` dinlenir; katlama (`hala`, kalın k/g/l) anlamı bozuyorsa yalnız sesin bilmediği harfler katlanır — cihazda bekliyor
- [ ] Osmanlıca anlatımda TalkBack, telefon yatay ve yazı 2,0 — cihazda bekliyor (O3 turunda yapılmadı)
- [x] Gerçek okuyucuda alıntı cümlesi sessiz geçer, çubuk ve panel notu görünür — emülatör 5556, `OttomanNarrationTest.quotationOnTheRealPageIsSilentWithNotes` (sentetik sayfa; cihazda bekliyor)

## M5–M7 Task 16 Başlangıç, taranmış kitap açılışı ve ölçüm hedefleri — yalnız cihazda (Galaxy Tab A9 ve bir telefon; her biri bekliyor)

Betikler `tools/perf/` (README). `scanned_open.sh` debug APK ister; Tab A9'a debug kurulmaz, orada süreler elle (kronometre) ya da bir telefonda debug APK ile alınır.

- [ ] Soğuk başlangıç → kitaplık görünür ≤ 2,5 sn (Tab A9): `start.sh <seri> dev.aliemree.okumahane soğuk`, 5 tekrar ortanca — bekliyor (cihaz)
- [ ] Taranmış kamu malı kitap (ör. Pinocchio 1902 taraması), dil ayarı boş: kitap açılınca ilk sayfa resmi ≤ 1 sn, dil sonucu ≤ 5 sn; OCR en çok 3 sayfada (açık sayfa, kitabın üçte biri ve yarısı; `PageTextSource` günlüğü) — bekliyor (cihaz)
- [ ] Okuyucu kaydırma donmuş kare ≤ %5: `frames.sh` (önce okuyucuyu metin sayfasında açın) — bekliyor (cihaz)
- [ ] Boşta 30 dk, indirme yokken uygulama UID'si 0 bayt: `netstats.sh <seri> dev.aliemree.okumahane 30` — bekliyor (cihaz)
- [ ] 30 dk anlatım, ekran kapalı, pil ≤ %6 (`dumpsys batterystats` sıfırlanır, başında/sonunda pil yüzdesi) — bekliyor (yalnız cihaz)
- [ ] Debug telefonda soğuk başlangıç: logcat'te `MainThreadPolicy` uyarısı yok (StrictMode ana iş parçacığı kuralı) — bekliyor (cihaz)
- [ ] Osmanlıca baskı taraması, Arapça paket kurulu değil: "PDF yap" ekranı açıkken Ayarlar > Osmanlıca'dan paket kurulur; ekrana dönünce "Resim + metin" seçilebilir olur (yeniden okuma) — bekliyor (cihaz)
- [ ] TalkBack ile ana sayfa → kitaplık → taranmış kitap: ilk resim gelmeden "Sayfa çiziliyor" bir kez okunur; dışa aktarma notu okunur (emülatörde adb dokunuşu TalkBack odağını taşımadı) — bekliyor (cihaz)
- [ ] Ağır vektör sayfa ya da büyük taranmış sayfa okunurken uygulama kapanmaz: Android 15'te `PdfRenderer$Page.finalize() timed out` çökmesi aranır (logcat `FinalizerDaemon`) — bekliyor (cihaz; emülatörde aşırı yükte bir kez görüldü, DECISIONS)

## Kabul matrisi — sürüm 1.0.0 (M5–M7 Task 21)

Kaynak: `docs/PROJECT_REQUIREMENTS.md` R1–R6. Sütunlar:
- **Durum:** `var` (kod ve otomatik test var), `kısmen` (bir bölümü yok; açıklaması satırda), `yok` (uygulama yok; ROADMAP'te açık madde), `kapsam dışı` (bu sürümde bilerek kurulmadı; DECISIONS).
- **Otomatik:** birim/Robolectric sınıfı (`app/src/test`), enstrümantasyon sınıfı (`app/src/androidTest`, CI `emulator-tests`) ya da CI kapısı. "yalnız cihaz" gerekçelidir.
- **21-kabul:** emülatör 5560 turu (debug, API 35, tablet 1340×800 ve telefon 1080×2400 boyutu; uçak modu). Kod: `K..` adımı; sonuç bu bölümün altındaki tur tablosunda. `—` = turda denenmedi, gerekçe satırda. Plan 5558/5556'yı adlandırır; tur 5560'ta koştu, çünkü denetleyicinin görev ataması Task 21'e 5560'ı verdi ve 5558/5556 o sırada tarayıcı ve Osmanlıca hatlarının turlarındaydı.
- **Tab A9:** Galaxy Tab A9 (SM-X110) maddesi. Hepsi **bekliyor**; cihaz turu sürüm sonrasında kullanıcı izniyle yapılır.

"Yok" ya da "kısmen" bir madde "tamam" sayılmaz.

### R1 Kitaplık
| Madde | Durum | Otomatik | 21-kabul | Tab A9 |
|---|---|---|---|---|
| PDF içe aktarma (birden çok kitap, yerel kopya) | var | `LibraryRepositoryTest`, `LibraryImportInstrumentedTest`, `PdfImportLimitsTest` | K02 | M1 listesi "Uçak modunda PDF ekle" — bekliyor |
| EPUB içe aktarma | yok | — (kitaplık yalnız PDF açar; paylaşılan EPUB için uyarı: `SharedDocumentsTest`) | — | — |
| Kitap adı ve kapak | var | `BookTitleTest`, `CoverJobTest` | K02 | bekliyor |
| Kitaplıkta arama, sıralama, yeniden adlandırma | var | `LibraryViewModelTest`, `LibraryScreenTest` | K02 | bekliyor |
| Favori | yok | — | — | — |
| Not | yok | — | — | — |
| Yer imi | var | `LibraryDaosTest`, `ReaderScreenTest` | K05 | M1 "Yer imi" — bekliyor |
| Son sayfa / cümle / konum | var | `ReaderViewModelTest`, `NarrationResumeTest`, `LibraryIntentInstrumentedTest` | K01, K03 | M1 "kapat/aç, son sayfa" — bekliyor |
| Silmede açık onay (geri alınabilir) | var | `LibraryScreenTest`, `PendingBookDeletesTest` | K02 | M1 "Silme onayı" — bekliyor |
| Çeviri önbelleği yönetimi (kota, Depolama ekranı) | var | `CacheQuotaTest`, `CacheQuotaRunnerTest`, `StorageViewModelTest`, `StorageScreenTest` | K11 | Task 13 listesi — bekliyor |
| Ses önbelleği yönetimi | kapsam dışı | Anlatım sesi diske yazılmaz (önbellek yok); kota gerekmez | — | — |
| Parolalı PDF | var | `LibraryPasswordTest`, `LibraryPasswordImportTest`, `PasswordPdfInstrumentedTest`, `PasswordDialogTest` | — (Task G5 turu) | bekliyor |
| Açılış ekranı kitaplık temelli ("Devam et", hızlı eylemler) | var | `HomeViewModelTest`, `StartRouteTest`, `HomeScreenTest` | K01 | bekliyor |
| Upstream ODT/TXT/SRT belge çevirisi korunur | var | `CancelLeavesNoPartialFilesTest`, `FileShareInstrumentedTest` | — (Task 9/12 turları) | M1 "belge çevirisi regresyonu" — bekliyor |

### R2 Belge ve çeviri
| Madde | Durum | Otomatik | 21-kabul | Tab A9 |
|---|---|---|---|---|
| Metin tabanlı PDF'ten sayfa metni ve okuma sırası | var | `PageTextSourceTest`, `BookTextEndToEndTest`, Rust `book_extract` (CI `rust-host`) | K03 | M2 listesi — bekliyor |
| Taranmış ve karışık PDF: OCR | var | `OcrLayoutTest`, `OcrQualityPackTest`, `LanguageSamplingTest`, `HeavyPageTest` | — (OCR paketi 5560'ta yok; Task 16 turu) | Task 16 "taranmış kitap" — bekliyor |
| Kaynak dil seçimi ve otomatik algılama | var | `BookLanguageResolverTest`, `LanguageDetectionInstrumentedTest` | K03 | M2 "dil algılanır" — bekliyor |
| Türkçe varsayılan hedef (her giriş) | var | `DefaultTargetTest`, `EntryPointTargetTest` | K08 | bekliyor |
| Paket indirme (boyut onayı, ilerleme, iptal, özet doğrulama) | var | `PackInstallerDigestTest`, `PackDigestsTest`, `PackDownloadStateTest`, `PackDownloaderTimeoutTest` | — (uçak modunda tur; indirme Task 12/13 turlarında) | M2 "paket indirilir" — bekliyor |
| Çevrimdışı açılış ve okuma | var | `NetworkCallInventoryTest`, `LicensesScreenTest.worksOffline` | K12 (tüm tur uçak modunda) | M1 "Uçak modunda PDF ekle ve aç" — bekliyor |
| Cümle/paragraf eşleme kimlikleri, çoklu eşleme | var | `SegmenterTest`, `PaneModelsTest`, `PaneParagraphsTest`, `NarrationSyncInstrumentedTest` | K03 | M2 "cümleye dokununca doğru kutu" — bekliyor |
| Sınırlı ön hazırlık, yeniden çeviri yok | var | `TranslationRepositoryTest`, `RevisionCacheTest`, `HeavyWorkQueueTest` | — (yalnız birim; görünür davranış yok) | bekliyor |
| Bozuk/şifreli dosya, OCR yetersizliği: açık hata | var | `MalformedPdfTest`, `OpenGuardTest`, `TimeLimitedBookEngineTest`, `UserErrorsTest`, `ErrorViewTest` | — (Task 12/17 turları) | Task 17 listesi — bekliyor |
| Tam belge çevirisi korunur | var | `CancelLeavesNoPartialFilesTest` | — | bekliyor |
| İsteğe bağlı çevrimiçi çeviri | kapsam dışı | `NetworkCallInventoryTest` (yeni ağ çağrısı kırmızı) | — | — |

### R3 Okuyucu
| Madde | Durum | Otomatik | 21-kabul | Tab A9 |
|---|---|---|---|---|
| Sayfa sayfa gezinti, sayfaya git | var | `ReaderScreenTest`, `ReaderViewModelTest` | K05 | M2 "Sayfaya git" — bekliyor |
| Özgün PDF görünümü ve metin/çeviri görünümü | var | `ReaderScreenTest`, `TranslationPaneTest`, `PdfModeRuleTest` | K03 | M2 "Metin, Çeviri, İkisi" — bekliyor |
| Senkron paneller; tablet/yatay yan yana, telefon alt alta | var | `ReaderLayoutTest`, `SplitDragTest`, `ScreenMatrixTest` | K03, K13 | M2 "Yan yana ve alt alta" — bekliyor |
| Sağdan sola kaynak metin | var | `BookTextViewModelTest`, `NarrationSyncInstrumentedTest` | — (RTL paketi 5560'ta yok) | M2 "RTL kitap" — bekliyor |
| Yakınlaştırma | var | `ReaderGeometryTest`, `PageGeometryTest`, `HeavyPageTest` | K05 | M1 "3× zoom" — bekliyor |
| Yazı boyutu (çeviri paneli) | var | `PaneDisplayTest` | K05 | bekliyor |
| Gece modu | var | `ReaderScreenTest`, `ReaderViewModelTest` | K05 | M1 "Gece modu" — bekliyor |
| Otomatik kaydırma | yok | — (anlatımda otomatik sayfa geçişi var; okurken kendiliğinden kaydırma yok) | — | — |
| Metin seçme, kopyalama, paylaşma | var | `TranslationPaneTest` (cümle Kopyala/Paylaş), `ClipboardShareInstrumentedTest` | K03 | Pano listesi — bekliyor |
| Okuyucu içi sözlük | yok | — (sözlük yalnız çevirmen ekranında; okuyucuda yalnız Osmanlıca anlam kartı) | — | — |
| İçindekiler ve bölüm gezintisi | var | `TocModelTest`, `ChapterIndexTest`, `TocSheetTest` | K04 | bekliyor |
| Kitapta arama | var | `BookSearchTest`, `ReaderToolsTest` | K07 | bekliyor |

### R4 Sesli okuma
| Madde | Durum | Otomatik | 21-kabul | Tab A9 |
|---|---|---|---|---|
| Doğal Türkçe ses, sayı/tarih/kısaltma okunuşu | var | `TurkishSpeechNormalizerTest`, `TurkishNumberSpellerTest`, `NarrationScriptTest` | K06 (dinleme yok: emülatör sesi) | M3/M4 "Ses kalitesi" — bekliyor (yalnız cihaz: insan dinlemesi) |
| Kadın/erkek ses seçimi | yok | — (tek Türkçe ses `tr_TR-dfki-medium`; cinsiyet etiketi gösterilir, seçenek yok; ek sesler Task 22) | — | — |
| Ses önizleme, seçme, hız | var | `VoiceSettingsModelTest`, `VoiceSettingsSheetTest`, `VoiceSheetLandscapeTest` | K06 | bekliyor |
| Oynat/duraklat, cümleden başlat, önceki/sonraki cümle ve sayfa | var | `NarrationPlayerTest`, `ReaderNarrationTest`, `ReaderNarrationControllerTest` | K06 | bekliyor |
| Otomatik sayfa geçişi (kapatılabilir) | var | `NarrationPreferencesTest`, `FollowControllerTest` | — | bekliyor |
| Uyku zamanlayıcısı | var | `SleepDisplayTest`, `NarrationSessionTest` | — | M3/M4 "60 dk uyku" — bekliyor |
| Arka plan, ekran kapalı, kilit ekranı, Bluetooth | var | `NarrationServiceTest`, `NarrationServiceInstrumentedTest` | — | yalnız cihaz (kilit, BT düğmeleri) — bekliyor |
| Audio focus ve kesinti | var | `NarrationAudioFocusTest` | — | yalnız cihaz (arama kesintisi) — bekliyor |
| Vurgu gerçek oynatma konumuna göre, iki panelde | var | `NarrationSyncInstrumentedTest`, `AudioClockTest`, `TimestampHeadEstimatorTest`, `TextHighlightDrawTest` | K06 | M3/M4 "Senkron" — bekliyor |
| Kesintide ve yeniden başlatmada doğru cümleden devam | var | `NarrationResumeTest`, `LastExitTest` | — | M3/M4 "süreç öldürülünce" — bekliyor |
| İsteğe bağlı çevrimiçi ses | kapsam dışı | `NetworkCallInventoryTest` | — | — |
| Ses önbelleği kotası | kapsam dışı | Ses diske yazılmaz | — | — |

### R5 Kamera ve metin
| Madde | Durum | Otomatik | 21-kabul | Tab A9 |
|---|---|---|---|---|
| Canlı kamera OCR katmanı, Türkçe | var | `CameraFlowInstrumentedTest`, `LiveCameraControlsTest` | K09 | Kamera listesi — bekliyor |
| Dondur, fotoğraf/galeri | var | `CameraCaptureScratchInstrumentedTest`, `ImageOcrTranslateInstrumentedTest`, `ImageShareIntentInstrumentedTest` | K09 | bekliyor |
| Yakınlaştırma ve ışık | var | `CameraControllerTest`, `LiveCameraControlsTest` | — (emülatör kamerası) | yalnız cihaz — bekliyor |
| Metni kopyala ve dinle | var | `LiveCameraNarrationTest`, `ClipboardShareInstrumentedTest` | — | bekliyor |
| Belge tarama ve el yazısı | var | `ScanCaptureScreenTest`, `ScanHybridEndToEndTest`, `ScanImagePdfEndToEndTest`, `HandwritingEndToEndTest`, `ReviewScreenTest` | K10 | TE Task 20 listesi — bekliyor |
| Manuel dil | var | `OverlayLanguageSelectionTest` | K08 | bekliyor |
| İzinler (kamera reddi, galeri yolu) | var | `CameraPermissionFlowTest`, `CameraPermissionDecisionTest`, `CameraPermissionGateTest` | — (Task 3 turu) | "İzin reddi" — bekliyor |
| Metin çevirisi ve paylaşım entegrasyonu korunur | var | `ShareIntentInstrumentedTest`, `SharedTextTest`, `LongProcessTextTest`, `DictionaryUsageInstrumentedTest` | K08 | Pano listesi — bekliyor |

### R6 Kalite
| Madde | Durum | Otomatik | 21-kabul | Tab A9 |
|---|---|---|---|---|
| Telefon/tablet uyarlanabilir arayüz | var | `ScreenMatrixTest` (CI `audit` paketi), `LayoutDensityTest` | K13 | bekliyor |
| 48 dp dokunma, TalkBack etiketi, kontrast | var | `A11yAuditTest`, `ContrastTest`, `SettingsSwitchRowTest`, `TranslationCardGeometryTest` | K13 | TalkBack turu — yalnız cihaz, bekliyor |
| Türkçe arayüz | var | `StringCoverageTest`, CI `detektHardcodedStrings` | K01–K13 | bekliyor |
| Hata, ilerleme, iptal modeli | var | `UserErrorsTest`, `ErrorViewTest`, `CancelLeavesNoPartialFilesTest`, `UserGuideMessagesTest` | — (Task 12 turu) | bekliyor |
| Düşük RAM | var | `MemoryBudgetTest`, `EngineMemoryGovernorTest`, `MemorySmokeInstrumentedTest`, `tools/perf/mem_scenarios.sh` | — (Task 14 ölçümü) | S1–S5 ölçümü — bekliyor |
| Batarya ve ısı | yalnız cihaz | Emülatör pil ve ısı ölçmez | — | M3/M4 "30 dk okuma", Task 16 "pil" — bekliyor |
| Sınırlı disk | var | `CacheQuotaTest`, `DiskSpaceTest`, `StorageScreenTest` | K11 | Task 13 "gerçek dolu disk" — bekliyor |
| Sır saklama, günlükte içerik yok, yedek kuralları | var | `LogScanTest`, `BackupRulesTest`, `ManifestInventoryTest`, `ManifestExportsTest` | — | release günlük turu — bekliyor |
| İnternetli mod etiketi | kapsam dışı | Çevrimiçi mod yok; tek ağ kullanımı kullanıcının dokunduğu paket indirmesi (`NetworkCallInventoryTest`) | K12 | Task 16 "boşta 0 bayt" — bekliyor |
| Kurulabilir APK, imza | var | CI `build` (imza SHA-256 = `OKUMAHANE_CERT_SHA256`), APK boyut kapısı | — (push sonrası) | M1 "APK kurulumu" — bekliyor |
| Güncelleme (veri korunur) | kısmen (release güncellemesi bekliyor; yalnız debug üstüne debug denendi) | `OkumaHaneMigrationTest`, `SchemaFreezeTest` | — (Task 21 Step 7: CI release APK'sı gerekir) | M1 "veri silmeden güncelleme" — bekliyor |
| Lisans bildirimi | var | `LicenseIndexTest`, `LicensesScreenTest` | K11 | bekliyor |
| Otomatik test ve CI | var | CI `build`, `rust-host`, `htr-smoke`, `emulator-tests` | — | — |
| Kişisel belge/ses depoda yok | var | Güvenlik taraması (Task 21 Step 2), CI `eval-data` kapısı | — | — |

### Ek: Osmanlıca (Osmanlıca planı; R2/R3/R4 kapsamında)
| Madde | Durum | Otomatik | 21-kabul | Tab A9 |
|---|---|---|---|---|
| Osmanlıca kitap: özgün, Latin harfli, Günümüz katmanı | var (insan doğrulaması yok) | `OttomanLayersTest`, `OttomanOriginalLayerTest`, `OttomanLatinLayerTest`, `OttomanModernLayerTest`, `OttomanReadingEndToEndTest` | — (Osmanlıca hattı 5556'da turluyor) | Osmanlıca Task 15 listesi — bekliyor |
| Osmanlıca seslendirme | var | `OttomanSpeechTest`, `OttomanNarrationTest` | — | Osmanlıca Task 18 listesi — bekliyor |
| Osmanlıca tarama | var | `OttomanScanEndToEndTest` | — | bekliyor |

### 21-kabul turu (emülatör 5560, debug 1.0.0, uçak modu açık; 2026-12-26; cihaz değil)
Ekran görüntüleri: `~/OkumaHane-ekranlar/m5-m7/21-kabul/` (depoya girmez).

| Adım | Ne denendi | Sonuç |
|---|---|---|
| K00 | 0.8.8 (332) debug üzerine 1.0.0 (342) debug `adb install -r` | geçti: kitaplık, kaldığı sayfa, yarım taramalar kaldı; UniFFI özet denetimi geçti (debug imza; release güncellemesi bekliyor) |
| K01 | Soğuk açılış, uçak modu | geçti: kitaplık temelli açılış, "Devam et", hızlı eylemler; TotalTime 1 469 ms (emülatör) |
| K02 | Kitaplıkta arama ("Strange") | geçti: tek sonuç |
| K03 | Kitabı aç, kaldığı sayfa, yan yana çeviri | geçti: sayfa 7'de açıldı; çeviri uçak modunda; cümle eşli |
| K04 | İçindekiler → "SEARCH FOR MR. HYDE" | geçti: sayfa 10, başlık çubukta |
| K05 | Yer imi ekle, gece modu, Sayfaya git (40) | geçti |
| K06 | Sesli oku / Duraklat | geçti: iki panelde vurgu, medya oturumu PLAYING |
| K07 | Kitapta ara ("Lanyon") | geçti: 18 sayfada bulundu |
| K08 | Çevir sekmesi: "The book is on the table." | geçti: "Kitap masada.", hedef Türkçe, kaynak otomatik İngilizce |
| K09 | Canlı kamera | geçti: açıldı, Dondur ve çevir, fener, canlı katman (emülatör kamerası) |
| K10 | Açılıştan Belge tara | geçti: tarayıcı, Türkçe/Osmanlıca seçimi, Galeri. Bulgu (küçük, açık): tarayıcı ekranında durum çubuğu açık zemin üstünde açık simgeler (düşük kontrast) |
| K11 | Ayarlar > Depolama, Lisanslar | geçti |
| K12 | Bütün tur uçak modunda | geçti: ağ isteyen hiçbir adım yok |
| K13 | Telefon dikey 1080×2400, yazı 1,3: açılış ve okuyucu | geçti: açılış tek sütun, okuyucu alt alta; uzun başlık üç noktayla kısalır |

## Osmanlıca kilometre taşı — yalnız cihazda (Galaxy Tab A9 ve bir telefon; her biri bekliyor)
Emülatör sonucu cihaz sonucu sayılmaz. Spec 14 "Yalnız cihazda" listesi ve Task 22 turunda emülatörde yapılamayanlar.
- [ ] Sistem Noto Naskh'ta ڭ, ۋ, پ, چ, ژ, گ çizimi (Orijinal katman, anlam kartı, Ayarlar örnek satırı) — bekliyor
- [ ] Gerçek matbu kitap fotoğrafıyla Osmanlıca tarama ve OCR (kullanıcının kamu malı kitabı; veri cihazda kalır) — bekliyor
- [ ] Performans: Osmanlıca taranmış sayfa okuma süresi, katman geçişi, tepe PSS, ısı, pil — bekliyor
- [ ] Tur 2 Osmanlıca düzeltmeleri cihazda: ilk açılış notu ve katman paneli, "… olarak oku" önerisi (Rübâb, Takvîm), notların katlanması, telefon yazı 2,0 katman menüsü, Done ile okunuş kaydı, şiir satırları — emülatörde geçti, Tab A9 bekliyor
- [ ] 500 sayfalık sentetik Osmanlıca PDF (metin katmanlı + görüntü sayfaları karışık): açılış (içe aktarma → ilk sayfa), sayfa atlama 1 → 250 → 500, katman geçişinde tepe PSS (1 sn örnek), ANR yok — bekliyor (emülatörde de yapılmadı)
- [ ] Türkçe sesin Latin harfli ve Günümüz katmanını okuması (â/î/û, eski kelimeler) — bekliyor
- [ ] Rika: "desteklenmiyor" notu ve el yazısı tarama akışı (görüntü PDF + elle metin) — bekliyor
- [ ] Soluk baskılı gerçek sayfa: soluk satırın düşüp düşmediği (150 dpi kararı, DECISIONS) — bekliyor
- [ ] TalkBack kısa turu: katman seçici "Katman: Orijinal, 3'te 1", işaretli kelime "(kontrol et)", anlam kartı, anlatımda alt alta görünüm — bekliyor (emülatörde TTS hazır değildi)
- [ ] Alt alta görünümde anlatım: okunan cümle dolu renkle işaretli ve görünür kalır; elle kaydırınca takip durur, "Takip et" geri getirir — emülatör 5556'da geçti, cihazda bekliyor
- [ ] Türkçe ve İngilizce kitaplarda çeviri ve anlatım Osmanlıca hattından sonra değişmeden çalışır — bekliyor

### Son temizlik (2026-12-26) — Galaxy Tab A9
- [ ] Android 6 (API 23) cihaz ya da emülatörde açılış, kitap ekleme, Japonca/Tayca metinli sayfa ve lisans ekranı çökmeden çalışır (release NewApi lint'i temiz; çalışma kanıtı yok) — bekliyor
- [ ] Yatay tablette kitapta arama: klavyedeki Ara tuşu ve "Ara" düğmesi klavyeyi kapatır, sonuçlar sayfayı doldurur; alana yeniden dokununca klavyenin üstünde en az 3 sonuç görünür; okuma düzeltme ve el yazısı yazma sayfasında Kaydet kaydırınca klavyenin üstüne gelir — emülatör 5558'de (1340×800 yatay, telefon yatay ve dikey) `ReaderToolsTest` ve ekran turuyla geçti (`~/OkumaHane-ekranlar/final/search-landscape/`), cihazda bekliyor

### Tur 2 okuyucu ve ses düzeltmeleri (emülatör 5558, 2026-12-27; cihaz değil)
| Madde | Otomatik | Emülatör | Tab A9 |
|---|---|---|---|
| Eksik paket: ilk sayfada dur, paket kurulunca baştan oku | `NarrationEngineBookTest`, `ReaderNarrationControllerTest` | indirme ile yeniden koşulmadı | bekliyor |
| Ses indirildikten sonra pencere kapalı | `ReaderNarrationControllerTest` | koşulmadı | bekliyor |
| Duraklat → başka sayfa → Oynat gösterilen sayfayı okur | `ReaderNarrationControllerTest` | geçti (`11-B04`) | bekliyor |
| Sayfada cümleye dokunma seçer | `PageTapTest` | geçti (`07-B05`, `08-B05`) | bekliyor |
| "Orijinali oku" indirmeden sonra kalır | `VoiceSettingsModelTest` | koşulmadı | bekliyor |
| Tablet yatay kitaplık araması | `HomeTwoPaneTest` | geçti (`01`, `13`) | bekliyor |
| Tek kitaplık (tarayıcıdan Geri ana ekrana) | `LibraryAnchorTest`, `HomeScreenTest` | geçti (`15`) | bekliyor |
| Gece modu tüm okuyucu, yana kaydırma | `PageTapTest` | geçti (`16`, `17`) | bekliyor |
| Telefon 2.0: başlık, yazı boyutu penceresi | — | başlık geçti (`20-B11-*`), pencere düzeni geçti (`22`, `23`), sabit yükseklik son APK'da bekliyor | bekliyor |
| 30 dk anlatımda bellek | — | 12 dk: PSS +69 MB (`B21-bellek.tsv`) | bekliyor |

### Tur 2 tarama düzeltmeleri (emülatör 5556 t14, 1340×800 ve 1080×2400 yazı 2,0; 2026-12-27; cihaz değil)
| Madde | Otomatik | Emülatör | Tab A9 |
|---|---|---|---|
| Yarım tarama ana ekranda; Belge tara taslak listesini açar | `StartRouteTest` | geçti (`01`, `02`) | bekliyor |
| Çift sayfa işareti ve İkiye ayır | `PageSpreadTest`, `PageEditorViewModelTest` | geçti (`04`, `05`) | bekliyor |
| Ayar sayfasında canlı önizleme; yazı 2,0'da Tamam/Sıfırla görünür | — | geçti (`06`, `07`, `30`, `31`) | bekliyor |
| Silinen sayfa 10 sn geri alınır | `PageEditorViewModelTest` | geçti (`08`, `09`) | bekliyor |
| Önizleme yakınlaşınca çubuk görünür | — | geçti (`12`) | bekliyor |
| Köşe onayında sürükleme, ipucu, Düzelt'te İptal; kırpmada büyüteç | — | geçti (`11`, `16`, `17`) | gerçek parmakla bekliyor |
| İzinsiz deklanşör açıklar | — | geçti (`22`) | bekliyor |
| Kontrol edilmemiş sayfa uyarısı; dışa aktarma bitince PDF hazır | `ExportRecognitionPacksTest` | geçti (`19`, `20`, `21`) | bekliyor |
| OCR yokken PDF hazır nedeni | `ScanExporterTest` | geçti (`24`) | bekliyor |
| Taranmış kitapta Paketi indir → Türkçe OCR | `BookTextViewModelTest` | geçti (`25`) | bekliyor |
| İnceleme: metinsiz sayfa görüntüsü; düzeltme sözlüğe girmez | `ReviewViewModelTest` | geçti (`27`, `28`, `29`) | bekliyor |
| Dil paketleri: döndürmede filtre ve açık satır | — | geçti (`32`, `33`) | bekliyor |
| Türkçe OCR ı/i düzeltmesi (sözlük paketiyle) | `TurkishDottedITest` | sözlük paketi kurulu değildi, koşulmadı | bekliyor |

### Tur 2 çeviri ve ayarlar düzeltmeleri (emülatör 5558 t15, 1340×800; 2026-12-27; cihaz değil)
| Madde | Otomatik | Emülatör | Tab A9 |
|---|---|---|---|
| Kamera, kırpma, sonuç tablet yatayda; kırpınca fotoğraf görünür | — | geçti (`17`, `18`, `19`) | bekliyor |
| Kamera dikey tutuşta görüntü dik | — | emülatörde doğrulanamaz (`20`) | bekliyor |
| Yazı boyutu tüm ekranlarda, Küçült/Büyüt, yüzde | `AppTextScaleTest` | geçti (`01`–`06`) | bekliyor |
| Paket silme onayı (dil ve bölüm) | `DeletePackDialogTest` | geçti (`23`, `30`) | bekliyor |
| Bildirim izni ilk indirmede, cevaplanana kadar | `NotificationPermissionPromptTest` | geçti (`32`, `33`) | bekliyor |
| "Çeviri paketi kuruldu" kartı, ses teklifi kalır | `HomePackOfferTest`, `HomeScreenTest` | gerçek indirme ile koşulmadı | bekliyor |
| Dil satırı TalkBack etiketleri dil adıyla | — | uiautomator dökümü (`21`, `22`) | TalkBack ile bekliyor |
| Boş filtre "Sonuç yok" + Osmanlıca yönlendirmesi | `DeletePackDialogTest` | geçti (`24`) | bekliyor |
| Türkçe seçim menüsü ve sözlük mesajları | — | geçti (`09`, `10`) | bekliyor |
| Otomatik algılama kapalıyken çip | — | geçti (`37`) | bekliyor |
| Sesle giriş notu | — | geçti (`11`) | bekliyor |
| Katalog adresi doğrulaması | `CatalogUrlTest` | geçti (`26`) | bekliyor |
| Ayarlar geri oku, Nasıl kullanılır metni | `HowToUseScreenTest` | geçti (`07`, `25`) | bekliyor |
| "Metni değiştir" yalnız bekleyen çağıranla | `ProcessTextReplyTest` | geçti (`38`) | bekliyor |
| Klavye açıkken çeviri görünür | `InputSplitTest` | geçti (`35`, `39`) | bekliyor |

### Tur 2 çeviri kalitesi düzeltmeleri (emülatör 5558, 1340×800; 2026-12-27; cihaz değil)
| Madde | Otomatik | Emülatör | Tab A9 |
|---|---|---|---|
| Almanca tarih "Am 4. Mai 1771" → "4 Mayıs 1771'de" | `TranslationInputTest`, `TranslationRepositoryTest` | geçti (`02`) | bekliyor |
| Çince basitleştirilmiş satır geleneksel modelde çevrilir | `ChineseScriptTest` | geçti (`03`); klasik Çince motor sınırı | bekliyor |
| "I." bölüm numarası metnini korur (önbellek dahil) | `TranslationInputTest`, `TranslationRepositoryTest` | geçti (`10`) | bekliyor |
| Arapça başlıkta "<" süs işareti çeviriye gitmez | `TranslationInputTest` | geçti (`04`) | bekliyor |
| İtalyanca tarama: sayfa başlığı, resim altı, kapak | `OcrLayoutTest`, `PageFurnitureTest` | geçti (`05`, `06`); imza ayrı segment | bekliyor |
| Japonca 「…」 tek segment | `SegmenterTest` | geçti (`07`) | bekliyor |
| Gutenberg başlığı, İbranice başlık yönü | `BookTitleTest` | geçti (`01`, `08`) | bekliyor |
| Tek adlı içindekiler | `TocModelTest` | geçti (`09`) | bekliyor |
| Arap harfleri Türk alfabesiyle, ayar açık/kapalı | `TurkishArabicLettersTest` | geçti (`11`, `12`, `13`) | bekliyor |

### Ek Türkçe sesler ve anlatım duraklamaları (emülatör 5558, 1340×800; 2026-12-27; cihaz değil)
| Madde | Otomatik | Emülatör | Tab A9 |
|---|---|---|---|
| Virgül 200 ms, cümle 500 ms, paragraf 800 ms; sesin kendi sessizliği sayılır | `NarrationPausesTest`, `CatalogNarrationSynthTest`, `NarrationEnginePlaybackTest`, `NarrationScriptTest` | geçti (`NarrationSyncInstrumentedTest`) | dinleyerek bekliyor |
| Ayar 1,0'da ~122 kelime/dk, ayar göreli | `VoiceRoutingSynthTest` | geçti (`*-cihaz-ornek.wav`: 122–123) | bekliyor |
| dfki varsayılan; kurulum varsayılanı değiştirmez | `VoiceSettingsModelTest` | geçti (`03`, `09`, `15`) | bekliyor |
| Antalia/EMA seçilir, Dinle çalar | `VoiceSettingsModelTest` | geçti (`04`, `05`, `10`) | bekliyor |
| Okuma vurgusu Antalia/EMA sesiyle eşzamanlı | `ExtraVoiceInstrumentedTest` (10/10 cümle) | geçti (`07`, `08`, `16`, `17`) | bekliyor |
| Kaldır onayı, yayın bekliyor, yeniden kurulunca varsayılan | `VoiceSettingsModelTest`, `ExtraVoicesTest` | geçti (`12`, `13`, `15`) | bekliyor |
| Paket manifest/özet denetimi, yayımlanmamış paket indirilmez | `ExtraVoicesTest`, `PackDigestTableTest`, `tools/tts/*` pytest | — | — |
| Rust motorları paketin referansına eşit | `antalia::`, `ema::` Rust testleri, `voice_say` örneği | Mac: korelasyon ≥ 0,9999 | — |
| Bellek ve hız 4 GB'ta | `ExtraVoiceInstrumentedTest` (log) | t15: PSS +124–135 MB, RTF 0,035–0,059 | bekliyor |
