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
- Kamera: hareket/ışık/odak, dondurma, izin reddi, arka plan/ön plan, OCR metin paylaşma, uçak modu, model eksikliği.
- UI: 360dp telefon ve geniş tablet, yön değişimi, büyük yazı, TalkBack, kontrast, hedef dil ve RTL.
- Online tercihe bağlı, varsayılan kapalı; offline modda izinsiz belge çıkışı yok; sırlar loglarda yok.
- CI artifact gerçekten kurulabilir; doğru ABI, imza, versionCode/artifact, güncelleme ve upstream APK ile yan yana kurulum. Upstream metin/dosya/fotoğraf çeviri, sözlük, TTS ve overlay regresyon testi.
## Bitti ölçütü
Unit/integration ve ilgili instrumentation testleri + CI sonucu + manuel kabul kaydı. Ölçüm hedefleri M0 cihaz benchmark sonrası belirlenir; doğrulanmamış özellik tamamlandı sayılmaz.
