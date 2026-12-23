# Bekleyen büyük iş: Osmanlıca, Türkçe el yazısı ve akıllı tarama

Durum: kullanıcı 2026-12-23 akşamı "tam istediğim bu, buna göre kur" dedi; araştırma başladı (Osmanlıca, Türkçe el yazısı, tarama+PDF).

Başlarken: superpowers:brainstorming → araştırma → tasarım → builder-check → plan → alt ajanlı uygulama. Üç bağımsız ama uyumlu modül.

## 1. Osmanlıca (bağımsız kaynak dil)
- Matbu Osmanlıca kitap ve PDF okuma; taranmış Osmanlıca PDF OCR; el yazısı belgeleri mümkün olduğunca tanıma.
- Ayrı aşamalar: karakter tanıma → Latin harflerine aktarım → günümüz Türkçesine çeviri.
- Orijinal, Latin aktarım ve günümüz Türkçesi ayrı ayrı görüntülenebilir. RTL destek.
- Kamera ve galeri girişi. Kullanıcı düzeltmesi. Düşük güvenilirlik işareti.
- Günümüz Türkçesi metin Türkçe sesle seslendirilir.

## 2. Türkçe el yazısı → PDF (Osmanlıcadan bağımsız)
- Kâğıttaki Türkçe el yazısını tanıma; düzenlenebilir metin; Türkçe karakterler; farklı yazı biçimleri; noktalama, sayı, paragraf korunur.
- Düşük güvenilirlikli kelimeler işaretlenir; kopyala/yapıştır/seç; uygunsa kişisel örneklerle iyileştirme.
- PDF modları: dijital metin, görüntü, hibrit (görüntü + görünmez metin katmanı). Otomatik seçim, elle değiştirme. Tanıma başarısızlığı PDF oluşturmayı asla engellemez; bilgi kaybolmaz; kullanıcı yanıltılmaz.

## 3. Akıllı belge tarama
- Kenar algılama, otomatik/elle kırpma, perspektif ve eğiklik düzeltme, gölge/gürültü azaltma, parlaklık/kontrast/keskinlik.
- Siyah-beyaz, gri, renkli. Kamera ve galeri. Çok sayfa; sırala, döndür, sil, yeniden çek. Boyut/kalite ayarı. Önizleme. Orijinal görüntüyü koruma.

## 4. Entegrasyon
PDF okuyucu, kitaplık, sayfa bazlı okuma/çeviri, çift panel, Türkçe seslendirme ve vurgu, arka plan, kaldığı yer, seçme/kopyalama, arama, oluşan PDF'lerin kitaplığa eklenmesi, dışa aktarma/paylaşma, kamera/anlık çeviri, dil ve model paketi yönetimi, telefon/tablet, yatay/dikey. Çalışan özellikler bozulmaz, yeniden yazılmaz.

## 5. Teknoloji araştırması (kendin seç, varsayma)
Osmanlıca: RikaOCR, Kraken, ByT5, Osmanlıca OCR/HTR, aktarım ve çeviri modelleri. Türkçe el yazısı: TrOCR, PaddleOCR, Tesseract, Google ML Kit, açık kaynak HTR. Tarama/çalıştırma: OpenCV, ONNX Runtime Mobile, LiteRT, belge algılama modelleri, Android PDF kütüphaneleri, mevcut OCR/çıkarım motorları.
Ölçütler: Türkçe/Osmanlıca destek, el yazısı doğruluğu, Android uyumu, çevrimdışı, model boyutu, RAM/CPU, hız, pil, kod ve model lisansı, güvenlik/gizlilik, sürdürülebilirlik, mimari uyum.

## 6. Çevrimdışı ve performans
Offline-first; cihaz üzerinde; modeller isteğe bağlı indirme, mevcut katalogla; silinebilir; boyut indirmeden önce gösterilir; APK şişmez; quantization; düşük/orta cihaz; büyük PDF'de bellek taşması yok; arayüz donmaz; ilerleme ve iptal; pil dostu; çevrimiçi yalnız isteğe bağlı; ücretli API/abonelik yok.

## 7. Güvenlik ve gizlilik
Açık onay olmadan harici sunucuya belge/görüntü yok; gereksiz izin yok; telemetri/reklam/izleme yok; üçüncü taraf kod incelenir; model kaynağı ve bütünlüğü doğrulanır; lisanslara uyulur; zararlı PDF'lere önlem; geçici dosyalar güvenli; gizli bilgiler depoya girmez.

## 8–10. Yöntem, test, teslim
Skill ve alt ajanlar; AGENTS/CLAUDE/belgeler; araştırma → risk → aşamalı plan; modüler ve test edilebilir kod; gereksiz bağımlılık yok; sahte/işlevsiz özellik yok; kök neden; regresyon kontrolü; performans ölçümü; dokümantasyon; anlamlı commit; develop + GitHub Actions.
Testler: matbu/taranmış/el yazısı Osmanlıca; farklı kişilerin Türkçe el yazısı; okunaklı/zor yazı; Türkçe karakterler; eğik/gölgeli/düşük kalite foto; çok sayfa; büyük PDF; dijital/görüntü/hibrit PDF; tanıma başarısızken görüntü PDF; internetsiz çalışma; model indirme/silme; seslendirme ve vurgu; kaldığı yer; ekran uyumu. CER/WER, boyut, süre, kaynak ölçümü. Cihazda doğrulanmayan özellik "çalışıyor" diye raporlanmaz.
Teslim raporu: özellikler, teknolojiler/modeller, kaynak/boyut/lisans, çevrimdışı/çevrimiçi özellikler, performans/doğruluk, testler, güvenlik değerlendirmesi, sınırlamalar, cihaz testleri, APK kurulum adımları.
Hedef: demo değil; günlük kullanımda güvenilir, çevrimdışı, ücretsiz, açık kaynaklı, güvenli, sürdürülebilir uygulama.

## Ek (kullanıcı, 2026-12-23): Ek Türkçe ses seçenekleri — en sonda
Şu an tek uygun ses `tr_TR-dfki-medium` (CC BY-NC-SA). Adaylar (araştırma notu): Okur v1.0 (CC-BY-4.0, ~23 MB), Zerre (Apache-2.0), Supertonic 3 (piper-rs'te MNN motoru var). fahrettin/fettah/Kikiri lisans nedeniyle kullanılmaz. En sonda: lisans + kalite dinleme + cihazda hız ölçümü, sonra ses ayarlarında seçenek olarak eklenir.
