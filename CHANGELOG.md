# Sürüm notları — OkumaHane

OkumaHane, DavidVentura/offline-translator (GPL-3.0) çatalıdır. Bu dosya yalnız OkumaHane sürümlerini anlatır. `fastlane/metadata` altındaki notlar upstream uygulamanındır ve değişmez.

## 1.0.0 (versionCode 34) — hazırlanıyor

Durum: yerel derleme ve emülatör kanıtı var. Push, CI ve Galaxy Tab A9 cihaz testi bekliyor (`docs/TESLIM_RAPORU.md`).

### Kitaplık ve açılış
- Açılış ekranı kitaplıktır: "Devam et" kartı, "Kitap ekle", "Belge tara", "El yazısı" kısayolları. Çevirmen kendi sekmesinde.
- PDF ekleme, kitap adı ve kapak, kitaplıkta arama, sıralama, yeniden adlandırma, geri alınabilir silme.
- Parolalı PDF: eklerken ve her açılışta parola sorulur; parola saklanmaz.
- Kitapta kaldığı sayfa ve cümle saklanır.

### Okuyucu
- Özgün sayfa, metin ve çeviri görünümü; tablette ve yatayda yan yana, telefonda alt alta.
- İçindekiler ve bölüm gezintisi (PDF anahattı, yoksa sayfa aralığı).
- Kitap içinde arama, sayfaya git, yer imi, gece modu, yakınlaştırma, çeviri yazı boyutu, sürüklenebilir bölücü.
- Cümleyi kopyalama ve paylaşma.

### Çeviri
- Çevrimdışı çeviri; hedef dil her girişte Türkçe.
- Eski yazımlı Japonca, çeviri motoruna modern yazımla gider.
- Belge çevirisi iptal edilince yarım dosya kalmaz.

### Sesli okuma
- Çevrimdışı Türkçe ses; cümle vurgusu duyulan sesle eşleşir.
- Arka planda okuma, bildirim ve kilit ekranı denetimleri, uyku zamanlayıcısı, otomatik sayfa geçişi (kapatılabilir), kesintiden devam.

### Tarama ve el yazısı
- Kamera veya galeriden belge tarama, köşe düzeltme, filtre, sayfa sırası.
- Matbu ve el yazısı tanıma, inceleme ekranı, kullanıcı sözlüğü.
- Görüntü, hibrit ve metin PDF'i; sonuç kitaplığa girer.

### Osmanlıca
- Osmanlıca kitap ve tarama: özgün katman, Latin harfli okunuş ve günümüz Türkçesi taslağı; sesli okuma.
- Makine okumasıdır; insan doğrulaması yoktur.

### Kalite, güvenlik, depolama
- Türkçe hata kataloğu; ham hata metni gösterilmez.
- Depolama ekranı, önbellek kotası, disk dolu uyarısı.
- Erişilebilirlik denetimi (48 dp, kontrast, TalkBack etiketleri), telefon/tablet ekran matrisi.
- Bozuk PDF sertleştirmesi ve çökme döngüsü koruması.
- Android 6 (API 23) uyumu: API 24 isteyen çağrılar kaldırıldı (release lint kapısı temiz).
- AIDL çeviri hizmeti dışa kapalı. Tarayıcı kaydı, HTTP sunucusu, asistan ve ekran çevirisi kutucuğu Ayarlar > Gelişmiş altında, varsayılan kapalı.
- Lisanslar ekranı ve üçüncü taraf envanteri.
- Uygulama içi "Nasıl kullanılır" ve yazdırılabilir kullanım kılavuzu (`docs/KULLANIM.pdf`).

### Bilinen sınırlar
- Çevrimiçi çeviri veya ses modu yok; uygulama yalnız çevrimdışı çalışır.
- Kitap favorisi, not, otomatik kaydırma, okuyucu içi genel sözlük ve kadın/erkek ses seçimi yok (`docs/ROADMAP.md`).
