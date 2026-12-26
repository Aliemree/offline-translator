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
