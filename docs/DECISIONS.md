# Karar günlüğü
- Kullanıcı kararı: public fork Aliemree/offline-translator; Mac geliştirme, GitHub Actions Ubuntu derleme; Android telefon ve tablet. Offline-first; isteğe bağlı internet kullanılabilir.
- Kullanıcı kararı: Türkçe ses kalitesi kritik, VoxCPM2 sesi örnek; belirli motor şart değil.
- Başlangıç önerisi: ayrı geliştirme dalı, master/upstream korunur; mevcut motorlar yeniden kullanılır.
- 2026-12-22 kullanıcı kararı: Uygulama adı **OkumaHane**.
- 2026-12-22 kullanıcı kararı: Yalnız offline. Online çeviri/ses sağlayıcısı eklenmez.
- 2026-12-22 kullanıcı kararı: Birincil cihaz 4 GB RAM'li tablet. Düşük gecikme öncelikli; model seçimi ve önceden hazırlama bu RAM sınırına göre yapılır.
- Öneri (onay bekliyor): paket kimliği `dev.aliemree.okumahane`.
- Açık: tablet modeli/SoC ve Android sürümü, sayısal gecikme hedefi (M0 cihaz ölçümünden sonra), TTS motoru ve lisansı, kalıcı test imza anahtarı.
- 2026-12-22 M0: İlk kurulabilir test APK'sı upstream koduna dokunmadan debug imzalı `fullDebug` arm64 olarak CI'da üretilir. Release imzası ve ayrı applicationId sonraki karar.
