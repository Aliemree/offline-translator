# Ürün gereksinimleri
Durum: plan, henüz geliştirilmedi. Amaç: çok dilli kitapları Türkçeye çevirip doğal Türkçe seslendirmeyle telefon/tablette okumak.

## R1 Kitaplık
Birden çok PDF/EPUB içe aktar, kalıcı URI veya yerel kopya, kitap adı/kapak, arama, favori, not, yer imi, son açılan sayfa/cümle/konum. Silmede açık kullanıcı onayı; çeviri ve ses önbelleği yönetimi. Mevcut ODT/TXT/SRT çeviri işlevleri korunur.
## R2 Belge ve çeviri
Metin tabanlı, taranmış ve karışık PDF; sayfa bazlı metin çıkarma/OCR, okuma sırası, kaynak dil seçimi ve otomatik algılama uygunsa. Türkçe varsayılan hedef; İngilizce, Farsça, Arapça, İbranice öncelikli, diğer mevcut diller korunur. İlk kullanımda gerekli çeviri/OCR/TTS paketleri indirilebilir, çevrimdışı açılış ve okuma. Cümleler/paragraflar için eşleşme kimlikleri; paragraf bağlamı korunur. Gerekirse birden fazla cümleyi bir grup halinde eşleştir. Sonraki sayfaları sınırlı önceden hazırla; yeniden çeviriyi önle. Karmaşık tablo, formül, şekil, bozuk/şifreli dosya ve OCR yetersizliğinde açık hata veya orijinal görünüm; hiçbir belgeyi kusursuz çevirme garantisi yok. Tam belge çeviri/çıktı işlevi korunur.
## R3 Okuyucu
Sayfa sayfa navigasyon, orijinal PDF görünümü ve okunabilir metin modu, senkron orijinal/Türkçe paneller; telefon portrede alt alta veya tek panel, yatay ve tablette yan yana, kullanıcı seçebilir. RTL kaynak metni doğru render; zoom, font, gece modu, otomatik kaydırma, sayfaya gitme, metin seçme/kopyalama/yapıştırma/paylaşma ve sözlük.
## R4 TTS
Doğal Türkçe sesler (kadın/erkek, varsa anlatım seçenekleri); ses önizleme, seçme, hız, duraklat/oynat, cümleden başlat, önceki/sonraki cümle ve sayfa, otomatik geçiş (kapatılabilir), uyku zamanlayıcısı, arka plan/ekran kapalı/Bluetooth/kilit ekranı, audio focus. Aktif cümle her iki panelde mavi kutuyla gerçek oynatma konumuna göre vurgulanır; seçili sayfa okuma tamamlanana kadar kalır. Kesintide ve yeniden başlatmada doğru cümleden devam. Ses kalitesi: doğal Türkçe vurgu, duraklama, sayı/tarih/kısaltma, teknik terim ve uzun metin; VoxCPM2 Modern Kurumsal yalnız kalite referansı, zorunlu motor değil. Offline model kıyasla; isteğe bağlı online ses açık rıza ve maliyet bilgisiyle. Ağ yoksa offline alternatif. Ses önbelleğine kota.
## R5 Kamera ve metin
Mevcut canlı kamera/OCR katmanını koru ve geliştir: Türkçe overlay, dondur, fotoğraf/galeri, zoom/ışık, algılanan/çevrilen metni kopyala ve dinle, belge tarama, manuel dil, kayıt/paylaşım ve erişim izinleri. Normal metin çevirisi ve Android paylaşım entegrasyonu korunur.
## R6 Kalite
Telefon/tablet adaptif UI, büyük dokunma alanları, TalkBack/kontrast, Türkçe UI, hata/ilerleme/iptal modeli, düşük RAM/batarya/ısı, sınırlı disk; sır saklama; internetli mod açıkça etiketlenir. Kurulabilir APK, lisans bildirimi, güncelleme ve imza planı, otomatik test/CI. Kişisel belge ve sesler public repoda bulunmaz.
