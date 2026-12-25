# Yol haritası
- [ ] M0: upstream baseline analizi, fork CI etkinliği, manuel derleme, kurulabilir test APK, cihaz smoke test; mevcut özellik matrisi.
  - CI derlemesi tamam (run 51155784710); cihaz testi bekliyor.
- [ ] M1: kitaplık, SAF, yerel veri, PDF/EPUB okuyucu, kaldığı konuma dönme.
- [ ] M2: sayfa extraction/OCR, çeviri ve cache, çift panel/RTL ve özgün sayfa navigasyonu.
- [ ] M3: Türkçe TTS kalite/performance benchmark, mevcut model katalogları ve alternatifler; karar belgesi.
  - [x] Kod: Türkçe konuşma normalleştirici, ses ve hız ayarları, Media3 oturumu, okuyucu anlatım çubuğu. CI: [51322145646](https://github.com/Aliemree/offline-translator/actions/runs/51322145646) (emülatör 155/155).
  - [x] Ölçüm kodu: `NarrationBenchActivity`; emülatör ölçümü PROGRESS'te (cihaz değil).
  - [ ] Aday motorlar (Supertonic, Okur, Zerre): ayrı plana bırakıldı (DECISIONS).
  - [ ] Cihaz kabulü: dinleme, TTFA, RTF, PSS, ısı ve pil — bekliyor (TEST_PLAN, M3/M4 listesi).
- [ ] M4: cümle eşleme/vurgu, arka plan oynatma ve kesintiden devam, otomatik sayfa.
  - [x] Kod: çıkış tabanlı senkron vurgu, arka plan oynatma ve kesintiden devam, otomatik sayfa, uyku zamanlayıcısı. CI: [51322145646](https://github.com/Aliemree/offline-translator/actions/runs/51322145646) (emülatör 155/155).
  - [x] Emülatör turu: release APK, run 51322145646; bulgular D1–D8 düzeltildi (PROGRESS). Düzeltmelerin CI'ı: [51354892766](https://github.com/Aliemree/offline-translator/actions/runs/51354892766) sonuç bekleniyor.
  - [ ] Cihaz kabulü: vurgu-ses uyumu (hoparlör, Bluetooth), kilit ekranı, bildirim, Bluetooth düğmeleri, arama kesintisi, süreç ölümü — bekliyor (TEST_PLAN).
- [ ] M5: kamera ve clipboard özellikleri; mevcut çeviri işlevlerinin regresyonu.
- [ ] M6: uyarlanabilir ekranlar, erişilebilirlik ve hata davranışları, önbellek kotaları, performans.
  - [ ] Açık iş (M5–M7 Task 11): upstream çevirmen yatay telefonda (360 dp yükseklik) giriş kartı algılanan dil önerisine yer bırakmaz; yazı 2,0'de telefonda dil satırı sıkışır. Düzen yeniden tasarlanmalı (DECISIONS).
  - [ ] Açık iş (Osmanlıca Task 19): açılış ekranından tarayıcıya dil ön seçimi (`scan?kind=&lang=`, test `scanRouteLangArgPreselectsOttoman`). M5–M7 Task 7 bunu yapmadı: `startSession` dil almıyor, `scan_sessions.language` Osmanlıca Task 8 (Room) işidir (preflight P11).
- [ ] M7: güvenlik/lisans kontrolü, tam kabul testi, imzalı APK ve kullanım belgesi.
Her aşamada plan, test sonuçları, gerçek cihazda test edilemeyen maddeler ve commit kanıtı kaydedilir.
