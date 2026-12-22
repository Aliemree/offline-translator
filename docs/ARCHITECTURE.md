# Mimari — başlangıç tasarımı (onay ve keşfe tabi)
Upstream: Kotlin + Compose, Rust/UniFFI/JNI, Firefox çeviri modelleri/Slimt, PaddleOCR, MNN, MuPDF/lopdf, CameraX. Mevcut DocumentSession/DocumentTranslationService çıktı dosyası üretir; ReaderController web okuma modudur. SpeechService/SpeechController/PcmAudioPlayer ses üretim/oynatımı ve ses seçimini sağlar; LiveCameraScreen ve LivePlanarOcrEngine canlı OCR altyapısıdır.
## Yeni modüller
- Library: SAF + kalıcı izin/kopyalama, Room aday; Book, Page, Segment, Translation, ReadingPosition, Bookmark, Note, AudioCache. Model sürümü, dil, kaynak dosya kimliği ve ayarlarla cache anahtarı.
- Page extraction: native PDF API'yi incele; gerekirse translator-rs değişikliği ayrı fork ve sabit commit ile. Okuma sırası ve koordinatları sakla, OCR fallback, RTL/bidi, tablolar/formüller.
- Translation repository: mevcut TranslationCoordinator/TranslationRuntime üzerinden; sınırlı öncelikli kuyruk, cancellation, retry, cache. Optional online provider ayrı adapter, default off.
- Reader: Compose uyarlanabilir paneller, segment ID senkronizasyonu, manuel/otomatik sayfa geçişi. Gerekirse 1:N/N:1 hizalama. Orijinal fiziksel PDF sayfası ile reflow metin ayrımı.
- Narration: mevcut offline TTS servisinden yararlan, segment kuyruğu, gerçek playback başlangıç/bitiş veya PCM zaman işaretleri. Media3/MediaSession ve foreground mediaPlayback service değerlendir; audio focus, hata ve process death.
- Camera: mevcut CameraX/PaddleOCR/GL takip mimarisine ekle; izinler ve offline fallback.
- UI: state-flow/ViewModel, lifecycle, erişilebilirlik, telefon/tablet ekran boyutu.
## Derleme
Mevcut .github/workflows/build.yml Ubuntu ve Docker/NDK kullanıyor. Mac'te native Linux NDK yol varsayımı var; bu nedenle CI öncelikli. İlk görevde workflow_dispatch/feature branch ve debug/dev signing ihtiyacını incele, güvenli imzalama yap. Orijinal APK'yla yan yana kurulum için ayrı applicationId ve imza; FileProvider, intent, manifest ve veri dizini etkilerini doğrula.
## Kararlar
Room, Media3 ve yeni model seçimleri öneridir; mevcut alternatifler değerlendirilmeden eklenmez. Şimdilik Android minSdk ve upstream ABI desteği korunacak; hedef cihazlara göre ölçüm yapılacak.
