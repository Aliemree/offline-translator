# Geliştirme standardı

Ürün işlevleri: docs/PROJECT_REQUIREMENTS.md. Mimari: docs/ARCHITECTURE.md.
- Kotlin/Compose ve Rust sınırlarını koru; lifecycle-safe coroutine, cancellation, bounded concurrency, hata durumları ve erişilebilirlik.
- Önce mevcut kodu oku, yaklaşımı ve kabul kriterlerini yaz, küçük değişiklik yap, test et, diff incele.
- Çevrimdışı işlevleri ağ kapalıyken test et; online servis seçimi açık ve kullanıcı kontrollü olsun.
- Bir özellik için unit/integration test ve gerçek cihaz kabul testi gerektiğinde ayrı raporla.
- Orijinal GPL-3.0 lisansını ve telif başlıklarını koru; üçüncü taraf model/lisanslarını kontrol et.
- Public repoya kişisel PDF/ses, sır, anahtar, imzalama dosyası veya yerel konfigürasyon yükleme.
- master/upstream korunsun; kullanıcının onayı olmadan release/merge veya force push yok.
- Mevcut CI başarısızsa hatayı gizleme veya testleri kaldırma; nedeni çöz veya engeli raporla.
