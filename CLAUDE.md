# Claude Code — Android kitap ve çeviri projesi

Proje: Aliemree/offline-translator, upstream DavidVentura/offline-translator (GPL-3.0).
Bu fork mevcut çeviri motorunu koruyarak telefon ve tabletler için Türkçe odaklı, offline-first, çift dilli kitap okuyucuya dönüşecek.

## Çalışma kuralları
- Önce AGENTS.md ve docs/PROJECT_REQUIREMENTS.md, ARCHITECTURE.md, ROADMAP.md, TEST_PLAN.md, PROGRESS.md dosyalarını oku.
- Var olan Kotlin/Compose, Rust/UniFFI/JNI, OCR, TTS, belge ve kamera altyapısını incele; yeniden kullanılabileni koru. Gereksiz yeniden yazma yok.
- Mac üzerinde kodla; APK derlemesi ve CI Ubuntu GitHub Actions üzerinde. Mac Docker/NDK kurulumu zorunlu değil.
- Ana dil Türkçe. Telefon, tablet, portre ve yatay ekran; offline varsayılan. İnternetli mod yalnızca açık rıza ile, opsiyonel ve ücretli hizmet zorunluluğu olmadan.
- Her aşama için küçük değişiklikler, ilgili testler, derleme kanıtı ve gerçek cihaz testleri. Sahte sonuç ve işlevsiz UI yok.
- master ve upstream üzerinde doğrudan değişiklik yapma; geliştirme dalında çalış. Kullanıcının izni olmadan yayınlama, ana dala birleştirme, force push veya harici servise belge gönderme.
- API anahtarları, keystore, kişisel kitaplar ve ses referansları commit edilmez. Üçüncü taraf skill/hook/MCP kodunu incelemeden çalıştırma. Yetkileri minimumda tut.
- Model lisanslarını ayrı doğrula; upstream lisans ve atıflarını koru.
- Her oturumda PROGRESS ve DECISIONS güncelle; tamamlandı durumunu ancak delille koy. Fiziksel cihaz yoksa testi bekliyor olarak belirt.
- İlgili .claude/skills altındaki skill'i kullan. ECC ve Android skill kurulumu için docs/CLAUDE_SETUP.md'ye bak.

## İlk görev
Mevcut kaynak kod ve CI'ı incele, başlangıç özellik matrisi ve riskleri çıkar. Fork Actions etkinliğini kontrol et. Upstream koduna dokunmadan ilk derlemeyi hedefle; kurulabilir test APK'sını doğrula. Sonra ROADMAP sırasıyla ilerle.
