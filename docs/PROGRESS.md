# İlerleme
2026-12-22: Fork oluşturuldu. Proje gereksinimleri, yol haritası, başlangıç mimarisi, test planı ve projeye özel başlangıç skill'leri eklendi. Uygulama kaynak kodu değişmedi; model araştırması, CI derlemesi, kurulabilir APK ve cihaz testleri henüz yapılmadı.
Sıradaki görev M0. Başlangıç commit: fe751ae426035629aab64de5f5065535b9357dd4.

## 2026-12-22 — M0 baseline (devam ediyor)
### Yapılan
- CI: `.github/workflows/build.yml` develop dalı ve `workflow_dispatch` ile tetiklenir. Yeni `debug-arm64` matris girdisi `assembleFullDebug` ve `testFullDebugUnitTest` çalıştırır (`--continue`), test raporlarını artifact olarak yükler. Commit: 1e75506. Uygulama kodu değişmedi.
### Engel
- Fork'ta workflow kayıtlı değil: `gh api .../actions/workflows` → `total_count: 0`; `gh workflow run` → 404. Push sonrası run oluşmadı. Çözüm: GitHub → Actions sekmesi → "I understand my workflows, go ahead and enable them". Sonra develop için `gh workflow run build.yml --ref develop`.
- Mac'te `adb` yok, bağlı cihaz yok. Cihaz smoke testi bekliyor.
### Derleme bulguları
- Yerel Mac derlemesi desteklenmez: `app/build.gradle.kts` NDK yolunda `prebuilt/linux-x86_64` sabit. Derleme Docker (F-Droid buildserver imajı) içinde Ubuntu CI'da.
- Rust/UniFFI kütüphaneleri her build tipinde `--release` profiliyle derlenir; debug APK native tarafta release ile aynıdır.
- Release APK'larda `signingConfig` yok → imzasız, kurulamaz. Test için debug imzalı APK kullanılır.
- CI her çalışmada GHCR'a `translator-build` imajı iter (upstream davranışı).
### Başlangıç özellik matrisi (kaynak koddan; cihazda doğrulanmadı)
| Alan | Mevcut bileşenler | Durum |
|---|---|---|
| Metin çevirisi | MainScreen, TranslationCoordinator, TranslationRuntime, BatchTextTranslator | var, test bekliyor |
| Sistem entegrasyonu | ProcessTextActivity (PROCESS_TEXT, SEND, TRANSLATE), QuickTranslateTileService, BubbleActivity, AIDL/TranslationApiService | var, test bekliyor |
| Belge çevirisi | DocumentImport, DocumentTranslationService, DocAlignActivity, MuPDF/lopdf (Rust) | var (çıktı dosyası üretir; okuyucu yok) |
| OCR / kamera | LiveCameraScreen, LivePlanarOcrEngine, LivePipelineJni, ImageProcessor, AppCropActivity | var, test bekliyor |
| Ekran çevirisi | screenTranslate/*, accessibilityOverlay/* (yalnız full flavor), assistantOverlay/* | var, test bekliyor |
| TTS | SpeechService, PcmAudioPlayer, TranslatorTtsService (sistem TTS motoru) | var; Türkçe kalite ölçülmedi |
| Model yönetimi | CatalogRepository, DownloadService, PackInstaller, LanguageAssetManagerScreen | var |
| Sözlük | DictionaryIndex, TarkkaData | var |
| Tarayıcı / okuma modu | browser/*, adblock/* | var |
| Kitaplık, kalıcı okuma konumu, çift panel okuyucu | — | yok (M1–M4) |
### Riskler
- Ayrı applicationId (yan yana kurulum) için: `res/xml/shortcuts.xml` `targetPackage` sabit; `ExampleInstrumentedTest` paket adını sabit doğrular; `FilePathManager` harici depolamada `Documents/dev.davidv.translator` dizinini upstream ile paylaşır. Çözüldü (2026-12-23): OkumaHane applicationId değişikliği ile giderildi (M1 bölümüne bak).
- Debug APK her CI çalışmasında farklı geçici anahtarla imzalanır → güncelleme kurulumu başarısız, önce kaldırma gerekir (indirilen modeller silinir). Kalıcı test anahtarı GitHub secret olarak eklenmeli.
- Upstream release APK'sı kuruluysa aynı paket adlı debug APK imza çakışması nedeniyle kurulamaz.

## 2026-12-23 — M1 uygulaması (CI doğrulandı; tablet testi bekliyor)
### M0 kanıtı
- CI çalışması: https://github.com/Aliemree/offline-translator/actions/runs/51155784710 (workflow_dispatch, commit 1e75506, M1 öncesi kod). Başarılı.
- debug-arm64 (assembleFullDebug + birim testleri): 19 dk 11 sn. arm64 release: 24 dk 20 sn. armv7 release: 32 dk 1 sn.
- Artifact: apk-debug-arm64, apk-arm64, apk-armv7, unit-test-reports.
- M0 "kurulabilir test APK": CI üretti. Cihaz smoke testi: bekliyor.
### M1'de eklenenler (`git log --oneline 88d7838..HEAD`) — kod tamam, CI yeşil (run 51191442530)
- Kimlik/imza: OkumaHane applicationId, uygulama adı, ortamdan isteğe bağlı release imzası; ekran görüntüsü testleri yeni pakete bağlandı.
- CI: imzalı release APK, build önbellekleri, lint ve emülatör testleri.
- Room: kitap, okuma konumu ve yer imi veritabanı.
- PDF erişimi: PdfRenderer tabanlı belge nesnesi, sıralı çizim, beyaz sayfa zemini, iptal desteği.
- Kitaplık deposu: içe aktarma, tekrar kontrolü, silme, yetim dosya temizliği, boş alan kontrolü.
- Okuyucu: ViewModel (gecikmeli konum kaydı), sayfa geometrisi, zoom, bitmap önbellek bütçesi, sürekli kaydırma, yer imi, gece modu, vurgu katmanı.
- Kitaplık ekranı: arama, ilerleme, içe aktarma, silme.
- Gezinme / dış PDF: kitaplık ve okuyucu rotaları, "Birlikte aç" ve Paylaş seçimi.
### İmza
- Release APK, repo dışındaki `~/OkumaHane-keys` anahtarıyla imzalanır. Kullanıcı bu anahtarı yedeklemeli.
- Sertifika SHA-256 değeri repo değişkeni `OKUMAHANE_CERT_SHA256` içinde. Anahtar parolası hiçbir yere yazılmaz.
### CI kanıtı
- Son yeşil CI: https://github.com/Aliemree/offline-translator/actions/runs/51191442530 (commit 6038c89): release arm64 + armv7 + debug arm64 + emülatör x86_64 derlemeleri başarılı; release APK imza sertifikası `OKUMAHANE_CERT_SHA256` ile eşleşti.
- JVM birim testleri: 159 test, 0 hata (Robolectric dahil). ktlintCheck, detekt, detektHardcodedStrings temiz.
- Emülatör (API 34 x86_64) kütüphane kapısı: 42/42 OK; ExampleInstrumentedTest 1/1 OK.
- Upstream cihaz testi tabanı: 43/54 geçiyor; 11 hata upstream'in depoda olmayan `model.enes.intgemm.alphas.bin` test varlığından (AIDL, sözlük, OCR paylaşım, dil algılama, ekran dışa aktarma testleri). M1 kaynaklı değil.
- Ara CI hataları ve düzeltmeleri: Robolectric kilit dosyası (`user.home` = `/`) → çalışma alanına yönlendirildi; ktlint ↔ UniFFI üretimi görev sırası; Room şeması iki varyantta yarış → `androidx.room` Gradle eklentisi + şema v1 commit; klavye kitap açılınca açık kalıyordu → kapatılıyor.
### Yerel emülatör turu (Tab A9 benzeri AVD 1340×800, 4 GB, tr-TR; release ve debug APK; kullanıcının 4 PDF'i — depoya girmedi)
- Çalışan akışlar: kitaplık, PDF seçici, içe aktarma (Odysseus 340 s ~8 s; İlyada 72 MB taranmış 312 s 5,9 s; Druid 557 s 9,1 s), sahip-parolalı AES-256 ve RC4 şifreli PDF'ler açılıyor, okuyucu kaydırma, sayfaya git (rakam tuş takımı, klavye düzeni değişmiyor), yer imi + listeden atlama, gece modu (piksel ölçümüyle doğrulandı), 2× zoom ve bölge yüksek çözünürlük, döndürme (sayfa korunuyor), zorla kapat/aç sonrası konum (Sayfa 170/340 %50), Türkçe büyük/küçük harf araması (ilyada→İlyada), silme onayı (kayıt + dosyalar siliniyor), Dosyalar → "Şununla aç" → OkumaHane (soğuk başlangıç), Paylaş → seçim penceresi → "Kitaplığa ekle ve oku".
- Tur sonrası düzeltmeler: etiketli "PDF ekle" düğmeleri, sayfa göstergesi üst çubukta (metni kapatmıyor, TalkBack etiketi korunuyor), klavye kapanması — emülatörde doğrulandı; "Sayfayı sığdır" modu, OkumaHane simgesi, büyük yazıda genişleyen kartlar — kod + inceleme tamam, CI bekliyor.
- Gözlenen ANR yalnız Mac'te yoğun derleme sırasında (yük 49) oldu; normal yükte tekrarlanmadı.
### Kullanıcı kararları (2026-12-23)
- Türkçe PDF'ler çevrilmez.
- Klavye düzeni asla zorlanmaz.
- Ayrıntı: `docs/DECISIONS.md`.
### Durum
- Tablet kabul testi: bekliyor (`docs/TEST_PLAN.md`).

## 2026-12-23 — M2 son inceleme düzeltme turu (kod tamam; CI ve cihaz testi bekliyor)
- Düzeltilen bulgular: katalog dizini önbelleği, gizli panelde ağır iş yok, bitmiş çeviri toplusunun korunması, yerelleştirilmiş hata nedenleri, kitapların yedekten çıkarılması, sayfa yönüne göre RTL sırası, tek normalleştirici revizyonu (4), silmede tek boşaltma yeri, bölme hatasında çökme yok, satır içi dipnot işaretleri, OCR indirme düğmesi, sayfa boru hattının `BookTextServices`e taşınması, bağlı harflerin açılması, iki kararsız cihaz testi.
- Yerel kanıt: Rust `book_extract` testleri ve tüm crate testleri Mac'te geçti; saf Kotlin testleri (metin, sayfa kaynağı, çeviri deposu, panel view modeli, boru hattı, dil çözücü, önbellekler, yedek kuralları) yerel kotlinc + JUnit ile geçti. Ayrıntı: `.superpowers/sdd/2026-12-23-m2-text-translation-dual-pane/final-fix-report.md`.
- Bekliyor: Robolectric/Room/Compose testleri ve emülatör kapısı CI'da; tablet kabul testi.

## 2026-12-23 — M2 emülatör turu hata düzeltmeleri (kod tamam; CI ve cihaz testi bekliyor)
- Bozuk Türkçe glif onarımı harfin büyük/küçük durumunu kelimeden alır ("ġAN" → "ŞAN"). `NORMALIZER_REVISION` 5 oldu.
- Başlık satırı altındaki paragrafın ilk cümlesine katılmaz; kendi cümlesidir.
- Yerel kanıt: `TextNormalizerTest` + `SegmenterTest` 77/77, `PageFurnitureTest` + `OcrLayoutTest` 40/40 (kotlinc + JUnit); ktlint 0 hata. Gerçek kitaplar ve dayanıklılık seti üzerinde karşılaştırma: `.superpowers/sdd/2026-12-23-m2-text-translation-dual-pane/tour-fix-report.md`.
- Bekliyor: CI ve emülatörde Odysseus sayfa 56 kontrolü.

## 2026-12-23 — M2 panelden paket indirme ve emülatör turu düzeltmeleri (kod tamam; CI bekliyor)
- UI-6 panelden doğrudan paket indirme: 7c80857, da07da0. CI 51256727035 tamamen yeşil (4 derleme, emülatör kütüphane 97/97, örnek 1/1). Emülatör turu (yerel, release APK): Odysseus s.56/59/120/250 başlık ve ş/Ş doğru, çeviri yok; Almanca kitapta onay penceresi "(51 MB)", ilerleme, otomatik çeviri; Fransızca kitapta iptal → yeniden dene → indirme → çeviri. FATAL/ANR yok.
- Glif durumu bağlamdan (b1c5856, NORMALIZER_REVISION 6): TextNormalizer + Segmenter 81/81 yerel.
- UI-7 tur hataları: b8b547d, b5779b5, 2957606, b572c61, a3c30a4, 757dbfe, 0e93476, fcf1079 (paragraf akışı, Türkçe simge açıklamaları, paket boyut satırı, klavyede sayfaya git, 48 dp düğmeler, vurgu kaydırma). Yerel: PaneParagraphsTest 9/9, Segmenter + Normalizer 82. androidTest'ler yalnız CI'da — bekliyor.
- Bekliyor: CI derlemesi (Compose kodu Mac'te derlenmedi); emülatörde klavye penceresi, bağlantı üstünde uzun basma, TalkBack; Tab A9 cihaz testi.

## 2026-12-23 — M3/M4 D1: anlatımda yerel çökme (kod tamam; cihaz doğrulaması CI APK'sı bekliyor)
- Kök neden: eSpeak-ng, sesin kendi sözlüğünde olmayan bir karakteri veya harfi İngilizce sözlükle okumaya çalışır. `en_dict` yoksa ilklenmemiş tabloyu okur ve SIGSEGV verir. Cihazda yalnız `tr_dict` var. Çeviri metnindeki `“ ” — « » •` ve `Ø Ł Đ` gibi harfler bunu tetikler. Eşzamanlılık değil. Kanıt: üç tombstone, Mac'te `MallocScribble` ile birebir tekrar, tüm BMP taraması. Ayrıntı: `.superpowers/sdd/2026-12-23-m3-m4-narration/d1-report.md`.
- Düzeltme: `bindings/src/espeak_data.rs` katalogdaki `en_dict` dosyasını (bayt bayt aynı) sesin `espeak-ng-data` klasörüne yazar. `te_dict` yoksa Telugu harflerini çıkarır. `plan_speech_chunks` ve `synthesize_speech_pcm` önce bunu çalıştırır.
- Mac testleri: 45 geçti, 3 yok sayıldı. Son korumayla tüm BMP taraması (tr/de/ru/hi): 0 çökme. Uçtan uca test: düzeltmesiz SIGSEGV, düzeltmeyle 3/3 geçti.
- Türkçe anlatımda İngilizce simge adı yok: `TurkishSpeechNormalizer` iki adım kazandı. `operators`: sayılar arasında × ÷ < > → çarpı, bölü, küçüktür, büyüktür; ± → artı eksi. `symbols`: tırnak, köşeli ayraç, madde imi, § ¶ © ® ™, ok ve kalan işlemler kaldırılır; tire virgül duraklaması olur; ß Æ Ø Œ Ł Đ en yakın Latin harfine döner. Ölçüm (Mac, tr sesi): önce `< > ± ↑ ↓` ve tek başına yabancı harfler İngilizce okunuyordu, × ÷ sessizdi; sonra hepsi Türkçe ya da sessiz. Yerel testler 25/25. Derlem 25767 cümle: 0 istisna, 0 harf kaybı, 0 idempotans ihlali.
- İnceleme düzeltmeleri: `en_dict` yazımı süreç içinde kilitli; geçici dosya adı çağrıya özel; dosya yazıldıktan sonra doğrulanır; hata olursa geçici dosya silinir. Rust eşzamanlılık testi (6 iş parçacığı × 150 tur) 5 kez koştu: 0 hata, eksik dosya yok. Rust testleri 50 geçti, 3 yok sayıldı. Normalizer: sayılar arası tire aralık olarak okunur; § ¶ ≤ ≥ ≈ √ ½ Türkçe okunur; dipnot "[1]" kaldırılır. Yerel testler 25/25. Derlem 25767 cümle: 0 istisna, 0 harf kaybı, 0 idempotans ihlali.
- Bekliyor: CI APK ile emulator-5554'te blackmagic çeviri modu ve İlyada s.67 anlatımı.

## 2026-12-23 — M2 Task 14: yerel emülatör turları (UI-6/7/8)
- CI https://github.com/Aliemree/offline-translator/actions/runs/51245667879 (M2 son düzeltme dalgası): 4 derleme + emülatör kütüphane 93/93 + örnek 1/1 yeşil. Upstream tabanı 94/105 (aynı 11 upstream varlık hatası).
- Tur 1 (release APK, emülatör tabA9 AVD, tr-TR): İngilizce kitap → dil algılandı, paket yok bildirimi, "Paketi indir" → dil yöneticisi → en→tr 50 MB → panel kendi yeniden denedi → gerçek offline çeviri, cümleye dokunma sayfada kutu çiziyor. Druid (tr) çevrilmedi. İlyada (taranmış) OCR v6 → v5 kalite paketi. Odysseus s.56: glif büyük/küçük harf ve başlık birleşme hataları bulundu → düzeltildi (NORMALIZER_REVISION 6).
- UI-6 panelden doğrudan paket indirme: CI https://github.com/Aliemree/offline-translator/actions/runs/51256727035 tamamen yeşil (emülatör kütüphane 97/97). Tur: Almanca kitapta onay "(51 MB)", ilerleme, otomatik çeviri; Fransızca kitapta iptal → yeniden dene → indirme → çeviri.
- UI-7 paragraf akışı ve UI-8 metin düzeltmeleri (boşluk ve tırnak düzeni): CI https://github.com/Aliemree/offline-translator/actions/runs/51267490625 tamamen yeşil (emülatör kütüphane 110/110). Tur 9/9 geçti (akan panel, dokunma ve boşluk seçimi, uzun basma kopyalama, Çeviri akışı, portre, sayfaya git ve klavye, Ayarlar açıklaması, paket boyut satırı, FATAL/ANR yok). Küçük bulgular UI-8'de kapandı.
- Cihaz testi: bekliyor (Tab A9 M2 listesi: `docs/TEST_PLAN.md`).

## 2026-12-23 — M3/M4 anlatım, senkron vurgu, arka plan oynatma (kod tamam; yalnız emülatör kanıtı; cihaz testi bekliyor)
Kaynak: `.superpowers/sdd/2026-12-23-m3-m4-narration/` (defter, görev raporları).
### CI çalışmaları
| Run | Commit | Sonuç |
|---|---|---|
| [51256727035](https://github.com/Aliemree/offline-translator/actions/runs/51256727035) | da07da0 | tüm işler yeşil; emülatör 97/97 |
| [51267490625](https://github.com/Aliemree/offline-translator/actions/runs/51267490625) | 36934c8 | tüm işler yeşil; emülatör 110/110 |
| [51274253086](https://github.com/Aliemree/offline-translator/actions/runs/51274253086) | 1668a14 | 4 derleme yeşil; 2 birim test kırmızı (UI-8 boşluk beklentisi); emülatör 112/112 |
| [51279215333](https://github.com/Aliemree/offline-translator/actions/runs/51279215333) | 17c8c7f | tüm işler yeşil; emülatör 112/112 |
| [51287276475](https://github.com/Aliemree/offline-translator/actions/runs/51287276475) | 37144fa | 1 birim test kırmızı (`NarrationResumeTest`, düz JVM'de `Log.w`); emülatör 112/112 |
| [51292706954](https://github.com/Aliemree/offline-translator/actions/runs/51292706954) | 5c552ce | tüm işler yeşil (Media3 1.11.2 release derlemesi dahil); emülatör 112/112 |
| [51299827260](https://github.com/Aliemree/offline-translator/actions/runs/51299827260) | ff59860 | emülatör kırmızı: 2 `VoiceSettingsSheetTest` |
| [51305090889](https://github.com/Aliemree/offline-translator/actions/runs/51305090889) | 2df496d | emülatör kırmızı: 7 `ReaderNarrationTest` + 1 `VoiceSettingsSheetTest` |
| [51314694381](https://github.com/Aliemree/offline-translator/actions/runs/51314694381) | 32fb5ed | tüm işler yeşil; emülatör 146/146 |
| [51322145646](https://github.com/Aliemree/offline-translator/actions/runs/51322145646) | ab2f43a | tüm M3/M4 görevleri + son inceleme düzeltmeleri: 4 derleme, birim, emülatör 155/155, örnek 1/1 yeşil |
| [51344911560](https://github.com/Aliemree/offline-translator/actions/runs/51344911560) | eb9fcf1 | yeni push ile iptal edildi |
| [51346770374](https://github.com/Aliemree/offline-translator/actions/runs/51346770374) | 8b73d6e | derleme + birim yeşil; emülatör 2 hata (`ReaderNarrationTest.errorLine…` 47,1 dp, `LibraryIntentInstrumentedTest.backFromReaderReturnsToLibrary`) |
- CI [51354892766](https://github.com/Aliemree/offline-translator/actions/runs/51354892766) (bde4c6f, yukarıdaki iki hatanın düzeltmesi): sonuç bekleniyor.
- Kırmızı çalışmaların hepsi düzeltme commit'iyle kapandı; test silinmedi, atlanmadı, tolerans genişletilmedi (CI `-no-audio` emülatöründe medya tuşu testi `assumeTrue` ile atlanır; yerelde koşar).
### Test sayıları
- JVM birim testleri (`testFullDebugUnitTest`): son 908, 0 hata. Seyir: 880 → 892 → 904 → 908.
- Emülatör kütüphane kapısı (`dev.davidv.translator.library`): en son yeşil 155/155 (ab2f43a). bde4c6f sonrası sayı run 51354892766'da.
- Yerel emülatör (arm64, AVD `t14`): `library.narration` 50/50, `library.reader` 68/68 (düzeltme sonrası).
- Robolectric (CI): `AudioTrackSinkTest`, `NarrationSessionTest`, `NarrationServiceTest`, `NarrationPlayerTest`, odak testleri yeşil.
### Konuşma normalleştirici (`TurkishSpeechNormalizer`)
- Tablo durumları: 184 (Task 2) + sonraki turlarda eklenenler; `idempotentOnAllCases`, `noLetterWordLost`, `neverThrows` (5000 rastgele metin).
- Kamu malı dayanıklılık seti: 25767 cümle, 0 istisna, 0 harf kaybı, 0 idempotence ihlali. Gözden geçirici sondajı: 200000 metin, 0 idempotence ihlali.
### Senkron ölçümü (`NarrationSyncInstrumentedTest`)
- Her vurgu değişimi `B_k ≤ activeObservedFrame < B_k + yoklama` (yoklama 1103 kare).
- En büyük `activeObservedFrame − B_k`: CI sanal saat: sınır içinde (testin kendisi kapı); yerel sanal 882 / 955 / 0 kare. Yerel gerçek saat (`NarrationRealAudioTest`, emülatör): en çok 1469 kare ≈ 67 ms (sınır 2 yoklama).
- Mutasyon: okuma `head + 2205` kaydırılınca 3 senkron testi de kırılır.
- Sayfa geçişi boşluğu: 0 ms (sentetik sayfalar).
### Ölçüm (emülatör arm64 API 35, ev sahibi CPU; cihaz DEĞİL)
- Model yükleme 2095 ms; TTFA 41 ms; RTF 0,040; PSS +114 MB (+116769 KB); ısıl durum 0; sayfa boşluğu 0 ms.
- Tab A9 değerleri: bekliyor.
### Emülatör anlatım turu (release APK run 51322145646, emulator-5554)
- Geçti: Druid oynatma ve iki panel vurgusu, otomatik sayfa, "Takip et", "Bu cümleden oku", duraklat/devam/sonraki cümle/sayfa, bildirim ve oturum kartı, süreç öldürülünce aynı cümleden devam, `KEYCODE_MEDIA_PLAY` ile süreç yokken başlatma, ilerlerken kaydırıp çıkarma (oynarken kalır, duraklatılmışken bildirim kalkar). Dil bilinmeyen ve paket eksik kitaplarda hata çubuğu, çökme yok.
- Kısmi: uyku zamanlayıcısı, çeviri modu, taranmış kitap. Denenmedi: boş sayfalı PDF, portre.
- Bulgular ve düzeltmeler:
  - D1 (engelleyici, yerel SIGSEGV): 4aa78b3, eb9fcf1, e93e434, 8b73d6e.
  - D2 sayfa sonunda uyku imleci, D4 duraklatılmışken kutu: ed0d1b8.
  - D3 bildirim açılmıyor, D8 bildirim simgeleri ve adları: e5e145f, 3acf375.
  - D5 uyku göstergesi, D6 "Bu cümleden oku" önerisi, D7 hata satırı: 9dfe6ae.
  - D9 ses sayfası yatay ekranda alta kadar uzuyor: düzeltilmedi, cihazda bakılacak. D10 çevirmen ana ekranı dil çifti: anlatımla ilgisiz, düzeltilmedi.
- D1 kök neden: eSpeak-ng bilinmeyen karakter için İngilizce sözlüğe düşer; cihazda `en_dict` yok → ilklenmemiş tablo → SIGSEGV. Düzeltme: `en_dict` gömülü ve eksikse yazılıyor.
- Tur düzeltmeleri sonrası (D2–D8 + D1) yeniden tur: bekliyor (CI 51354892766 APK'sı).
### Bekleyen
- Tablet kabul testi: bekliyor (`docs/TEST_PLAN.md` → "M3/M4 Galaxy Tab A9 kontrol listesi").
- Katalog bakımı: `tr_TR-dfki-medium` kaydı yayındakinden farklı; değişiklik yapılmadı (`docs/DECISIONS.md`).

## 2026-12-24 — R2–R7 çok dilli metin: inceleme düzeltmeleri (kod tamam; masaüstü korpus ve birim test kanıtı; cihaz testi bekliyor)
- Commitler: 71e7bf8 (bölütleme), b03a6b3 (Arapça bağlı harf sırası, e-metin sayfa işaretleri, OCR blokları), 5121f3f (çeviri girdisi ve sayı yeniden denemesi).
- Birim testler: `testFullDebugUnitTest detektHardcodedStrings` 1150/1150, BUILD SUCCESSFUL. ktlint 0, minSdk API taraması boş.
- Korpus (önce → sonra): ja_udekurabe 2615 → 2327 bölüt (bitmemiş 454 → 179); Sindbad bağlı harf ters sırası 906 → 0; tek başına "」" bölütü 13 → 0; OCR it 687 → 571, tr 334 → 311 bölüt. Pencere kimlikleri kitap kimlikleriyle aynı (ar, he, fa, ja, en, el, it, OCR).
- Bekleyen: kayıtlı `segmentId` eski bölütlemeden kalırsa başka cümleye düşebilir (göç yok); RTL sayı ve ayna parantez sırası (eski kusur) düzeltilmedi.

## 2026-12-24 — B21 Arapça çeviri çöpü: kök neden ve düzeltme (emülatörde doğrulandı; Tab A9 bekliyor)
- Kök neden: slimt, model ağırlıklarının paketlenmiş kopyalarını adrese göre, işçi iş parçacığı başına saklar ve hiç silmez. Bellek yöneticisi bir modeli bırakınca aynı adrese yüklenen başka model eski modelin ağırlıklarıyla çalışır. Çıktı anlamsız ya da boş olur. Arapça girdi, paket dosyaları ve TranslationInput doğru.
- Düzeltme: `CatalogHandle.prepare_delete(.., Core)` sonrası oturum yenilenir (aynı katalog, yeni çeviri motoru, yeni iş parçacıkları).
- Testler: `TranslationModelReleaseInstrumentedTest` eski APK'da kırmızı (`[, , ]`), düzeltmeyle 3/3 yeşil. Rust: `cargo test --lib` 118/118; yerel modelli regresyon testi önce kırmızı, sonra yeşil. ktlint temiz.
- Emülatör: Sindbad sayfa 1–2 okunur; fa, he, ja, de paketleri okuyucudan indirildi, çeviriler okunur. Ekran görüntüleri `~/OkumaHane-ekranlar/manuel-tur-1/arapca-duzeltme/`.
- Rapor: `.superpowers/sdd/2026-12-23-scanner-handwriting/arabic-garbage-report.md`.
- Bekleyen: Tab A9'da tekrar; canlı kamera izleyicisi eski oturumu tutar (düzeltilmedi); asıl düzeltme slimt'te (fork kararı kullanıcıda).

## 2026-12-24 — Osmanlıca O0 Task 1: `ota` normalleştirme ve `ota_eval` (kod tamam; masaüstü birim test kanıtı; cihaz işi yok)
- Commitler: df92ba6 (ilk), inceleme düzeltmeleri bu bölümün commit'inde.
- Yerel `.so` denemesi: so-build.sh 50 s, 41.3 MB, undefined-symbol check OK (Gradle `buildBindingsAarch64`, varsayılan özellikler, `ota` dahil). Yerel Rust gerektiren turlar yerelde yapılabilir.
- Plan farkı: `htr_eval` örneği depoda yoktu (TE Task 15 gelmedi). `examples/common/metrics.rs` sıfırdan yazıldı; "htr_eval ile aynı davranış" doğrulanamaz. Plan vektörü ("ılık su","ilik su") CER 1/7 değil 2/7; test 2/7 bekler, TE T15 de 2/7 kullanmalı.
- Testler (inceleme turu 3, e06f47a sonrası): `cargo test --lib ota::` 16/16; `--features scan-eval --example ota_eval` 14/14; clippy temiz. e06f47a'da 15/15 ve 13/13 idi. CI `rust-host` adımı ikisini de koşar.
- Bilinen risk: translator-ocr `reverse_visual_to_logical` Arapça-Hint ve Fars rakamlarını LTR dizisi saymaz; bu rakamlar ters sırada çıkar (resim ١٢٩٣ → ٣٩٢١). ASCII rakamlar doğru kalır. Arapça-Hint rakamla basılmış her sayı etkilenir; bugünkü Arapça/Farsça OCR yolu da. Kanıt sentetik (tek deneme seti, CER 0,235). Düzeltme O2 (Task 7): `is_ltr_run_char` içine U+0660–U+0669 ve U+06F0–U+06F9 ya da aynı kurala sahip uygulama son işlemi. Spec bölüm 16, madde 11.
- `ota_eval` yalnız tek sütunlu sayfa okur; manifest `"columns" > 1` reddedilir (Takvîm-i Vekâyi gibi iki sütunlu sayfa için sütun bölme yok).

## 2026-12-24 — Osmanlıca O0 Task 2: sentetik matbu ve Rika setleri, PDF'ler, CI duman ölçümü (masaüstü kanıtı; CI sonucu Task 22'de; cihaz işi yok)
- Commitler: 51486a0 (ilk), 1c68b24 ve 380aee5 (inceleme düzeltmeleri), son küçük düzeltmeler bu bölümün commit'inde.
- Araçlar: `tools/eval/ota/make_synth.py` (matbu ve Rika satır/sayfa görüntüleri), `make_synth_pdf.py` (dört PDF), ortak şekillendirici `ota_shaping.py`, Rika için HarfBuzz yolu `ota_hb.py`. Pytest 19/19 (Mac, sabitlenmiş yazı tipleriyle). Manifest `notMeasured` ASCII ve Farsça rakam eksikliğini de yazar; hareke sayısı `key_form` aralığını (U+064B–065F, U+0670) sayar: 20 477 karakterde 23.
- S1 duman ölçümü (sentetik, Mac masaüstü, cihaz değil): 55 öğe, baseline-ar WER 0,435, 18 ms/öğe, tepe bellek 220 MB. Satırlar dört metin grubundan eşit alınır (12/13/13/12). **Sentetik CER iyimserdir.** CER üç sayıyla okunur:
  - Tüm öğeler: 0,223. Bu sayı çoğunlukla algılayıcı kaybıdır, tanıyıcı kalitesi değildir.
  - Kutu bulunan satırlar (31/50): ortalama 0,064.
  - Sayfalar (5): ortalama 0,045 (0,023–0,086).
  - 50 dar satır kırpımının 19'unda algılayıcı kutu bulmaz; her biri CER 1,0 sayılır. Bu, değerlendirme girdisinin (dar kırpım) özelliğidir; uygulama algılamayı tam sayfada çalıştırır. Sonraki görevler (T3, T7) tanıyıcıyı 0,064 ve sayfa sayısıyla karşılaştırır, 0,223 ile değil.
  - Bu ölçüm hareke, ڭ ۋ گ harfleri ve Nesih bağları için kanıt değildir; metinlerde bunlar yok ya da çok az. Rakamlar da zayıf kanıttır: metinlerde 57 Arap-Hint rakamı var, S1'de yalnız 6 öğede 23 rakam geçer; Farsça ve ASCII rakam yoktur. Rakam sırası (W4, risk 11) asıl olarak birim testleriyle kanıtlıdır.
- Rika (S6): Aref Ruqaa artık HarfBuzz ile çizilir. Metinlerde ڭ ۋ geçmediği için bu harfler Rika yazı tipinde aranmaz. Göz kontrolü: harfler bitişik, noktalar yerinde, rakamlar soldan sağa. Rika tanıma ölçülmedi (Task 21).
- PDF'ler: `ota_digital.pdf` görsel sırada çizilir, ToUnicode temel harf verir; pypdf çıkarımı doğru metne eşit (hareke ve ZWNJ hariç). `ota_visual_forms.pdf` sunum biçimi verir. `ota_broken_tounicode.pdf` PUA verir. `ota_scanned.pdf` metinsizdir. MuPDF davranışı yalnız kaynak okumayla incelendi; cihazda Task 10'da doğrulanır. pdftotext lam-elifi ters verir (ال); MuPDF'te de olabilir. Task 10 için not: `ota_digital` çıkarımında ZWNJ yoktur (metinlerde 942 ZWNJ; örn. عثمانیه‌نك → عثمانیهنك). Okuyucu ve harf çevirisi testleri çıkan metni ham doğru metinle değil, ZWNJ'yi katlayan `key_form` benzeri anahtarla karşılaştırır.
- CI: Osmanlıca adımları `rust-host` işine taşındı (aynı debug hedef klasörü; ayrı release derlemesi yok). `eval-data` için commit koruması eklendi. Debug ve release CER aynı (0,223).

## 2026-12-24 — Osmanlıca O0 Task 3: taban ölçümü, kaynak denetimi, S3 manifesti (masaüstü kanıtı; emülatör okuyucu denemesi bekliyor; Tab A9 yok)
- Commitler: 8580930 (kaynaklar, S3 manifesti, `.gitignore` zinciri, CI koruma istisnası, `tools/eval/ota/test_sources.py`), sayılar bu bölümün commit'inde.
- Testler: `test_sources.py` önce 6/6 kırmızı (dosyalar yok), sonra 6/6 yeşil. `git check-ignore`: yalnız `eval-data/ota/s3/manifest.json` izlenir; görüntüler, doğru metinler, S1 seti ve modeller yok sayılır. CI koruması `bash -eo pipefail` altında üç durumla denendi (boş, yalnız manifest, fazladan dosya).
- Kaynaklar `tools/ota/sources.json`: Redhouse 1890 (iki cilt), Kâmûs-ı Türkî, Lehçe-i Osmânî (iki cilt), Ottoman2Turkish (Arap harfli biçim yok), LATOC (metin yok), Akis test (Apache-2.0), Vikisözlük (8417 madde, CC BY-SA 4.0). Her SHA-256 indirilen dosyadan; Akis'te LFS kaydından.
- S3: 5 eserden 46 sayfa + 3 iki sütunlu düzen sayfası. Arap harfli doğru metin yalnız 5 sayfada (2 eser). Hedef 30–50 doğru metinli sayfa karşılanmadı; Task 20'den önce tamamlanır.
- Taban (baseline-ar, Mac release, cihaz değil): S1 500+50 öğe CER 0,179 (kutulu satır 0,065, sayfa 0,042), **sentetik CER iyimserdir**; S3 5 sayfa CER 0,176, WER 0,630, 363 ms/sayfa (yeniden ölçüm 258), **insan doğrulaması yok**. S2 ve S4 ölçülmedi. Tablo DECISIONS'ta.
- Dijital PDF: `ota_digital` mantıksal sıra CER 0,132, PUA 0; bozuk ToUnicode PUA %100; IA gizli katmanları CER 0,72–0,77 (güvenilmez). Emülatör 5558'de `VIEW` denemesi `SecurityException` verdi; okuyucu doğrulaması Task 10'da (bekliyor).
- Kod soruları: `unclip` oranı translator-rs'te özel sabit (1,2), ayarlanamaz; MNN derlemesinde LLM modülü yok.
- İnceleme düzeltmesi (8dc1c02 + bu bölümün ikinci commit'i): İntibâh IA öğesi bir cilttir; s. 250 Duhter-i Hindû'dan (Abdülhak Hâmid, 1292) çıktı, yerine İntibâh s. 190 kondu; İntibâh yılı 1876 (nüshada tarih yok; IA'nın 1870'i yanlış). Eser sayımı `work` alanına göre. Manifest her PNG'nin ve her doğru metnin SHA-256'sını tutar. `ota_eval` artık `wer_joined` verir: S3 WER 0,630, bitişik yazım farkı sayılmadan 0,558; CER aynı 0,176. S3'ün kapsamadığı durumlar ve S1–S3 karşılaştırılamazlığı DECISIONS'ta. `.gitignore` alt klasördeki `eval-data/` klasörlerini de yok sayar. Testler: `ota_eval` 15/15, `test_sources.py` 9 geçti + 1 beklenen başarısızlık (30 doğru metinli sayfa hedefi, Task 20), Osmanlıca pytest 27 geçti, 1 atlandı, 1 xfail. Doğru metin hâlâ 5 sayfa: O5 S3 kapısı en az 30 sayfa doğru metin olmadan verilmez.

## 2026-12-24 — B21 inceleme düzeltmeleri: bırakılan oturum boşaltılmaz (masaüstü testleri yeşil; emülatör sonucu aşağıda; Tab A9 bekliyor)
- Bırakma artık eski oturumda model boşaltmaz; yeni oturum kurulur, plan orada yapılır, eski oturum son tutan bırakınca serbest kalır. Canlı kamera ve ekran çevirisi her çağrıda güncel oturumu kullanır. İptal tutulan eski oturuma da ulaşır. `set_inference_threads` ve katalog değişiklikleri okuyucuları bekletmez. Tüm modelleri bırakma tek oturum yenilemesidir.
- Testler: 4 yeni etkileşim testi eski kodda kırmızı, yeni kodda yeşil. `cargo test --lib --release` 136/136; modelli `session_release_tests` 10/10.
- Bellek (masaüstü, 40 tur): iki oturum yüklüyken ~375 MB/10 iş parçacığı, tutan bırakınca ~339 MB/6 iş parçacığı; 40 turda 338,5 → 345,3 MB (tur başına büyüme yok sayılacak kadar küçük).
- Rapor: `.superpowers/sdd/2026-12-23-scanner-handwriting/arabic-garbage-report.md` "Review fixes".

## 2026-12-24 — Osmanlıca O0 Task 4: kurallı dil algılama ve alıntı sınıfı (`ota/detect.rs`; masaüstü birim test kanıtı; cihaz işi yok, Kotlin tüketicisi Task 5'te)
- Commit d3ec9419 ve inceleme düzeltmesi (bu bölümün commit'i). `detect_ottoman` sayfa/kitap örneği için Osmanlıca, Farsça, Arapça, Urduca, Kararsız, Arap harfli değil verir. `classify_sentence` tek cümle için Arapça/Farsça alıntı ya da yok verir.
- İnceleme düzeltmesi: `بر` Osmanlıca ipucu değil (Farsça edat); ده/دن sonu en az 3 harften sonra ve Farsça ـیده/ـرده/ـیدن/ـردن değilse sayılır; Farsça ZWNJ'siz ipuçları (هست, نیست, ayrı می/نمی, bitişik میکند türü fiil); seçilen dil en az 2 ipucu önde olmalı; Osmanlıca ipucu oranı (100 kelimede ≥ 3) olan metin Farsça/Arapça sayılmaz. Cümlede Arapça alıntı için kelimelerin ≥ %60'ı Arapça ipucu taşımalı; harekeli cümlede Osmanlıca ipucu payı ≥ %30 ise alıntı değil; ال ile başlayan Türkçe kelimeler (الدم, التنجی, اللی) Arapça sayılmaz; ayrı yazılmış لر eki Osmanlıca ipucudur.
- Ölçüm (etiket doğruluğu, metin başına; kurallar ayarlandığı metinlerle ayrı):
  - Ayar metinleri: Osmanlıca 3 paragraf + S1 4 grup → Osmanlıca 7/7; Mecelle tarzı paragraf (hafızadan yazıldı) → Kararsız (ilk ölçümde Arapça çıktı, kural sonra eklendi); Farsça 2 paragraf ZWNJ'li ve ZWNJ'siz → Farsça 4/4; Arapça 1/1; Urduca 1/1.
  - Ayar dışı: Farsça Gülistan hikâyesi ZWNJ'li/ZWNJ'siz → Farsça 2/2; Arapça (ة→ه bozulması dahil) → Arapça 3/3; Farsça harfle Urduca → Urduca 1/1; Güney Azerbaycan Türkçesi → Osmanlıca (ayrı etiket yok). Hepsi ajanın yazdığı ya da hafızadan yazılmış tek paragraftır; doğruluk oranı değildir.
  - S3 gerçek baskı doğru metni (5 sayfa, insan doğrulaması yok): 5/5 Osmanlıca.
  - Farsça önde olma payı ince: modern Farsça ZWNJ'siz 4'e 2, Gülistan hikâyesi ZWNJ'siz 6'ya 4 (en az pay 2). Task 14 n-gram katmanı Farsça düzyazıda ölçülmeli.
  - Yanlış alıntı (S1, Osmanlıca metin): önce 56 cümlede 1, 530 satırda 16; şimdi 0 ve 0. S3 doğru metni 57 satırda önce 1, şimdi 0. Not: S1 satırlarındaki ayet parçaları ("فاعتبروا یا اولی الابصار") artık alıntı sayılmaz; karışık satır aktarılır.
- Testler: `cargo test --lib ota::detect` 27 (1 ölçüm testi yok sayılır); S1 grup testi `ota_eval` örnek testlerine taşındı (dosyayı çalışırken okur; `--lib` derlemesi depo dışı dosyaya bağlı değil).
- İkinci inceleme düzeltmesi: ده/دن sonu uzun ünlü harften sonra (ـیده, ـاده, ـوده, ـینده, ـانده, ـونده, ـادن, ـودن), -nd/-mad köklerinde (ـاندن, ـکنده, آمده) ve Farsça -ande fail adlarında (کننده, نویسنده, خواننده…) sayılmaz. Bedel testle sabit: زمانده, عثماندن, شهرده, اعضادن ipucu değil. Sayfa ipuçlarına Osmanlıca fiil sonları eklendi (ـمغله, ـیوب, ـلنوب, ـلدی, ـتدی, ـلمش, ـیور, ـلور, ـمشدر…) ve ایسه, اشبو, ایدن, یوق, دکل. Farsça, Arapça, Urduca etiketi için 100 kelimede en çok 1 Osmanlıca ipucu olmalı. Urduca için en az bir Urduca işlev kelimesi (کے, ہے, میں…) gerekir. Tek başına می yalnız ardından fiil sonu gelirse Farsçadır (اولور می soru eki değil). Cümlede son kelime Osmanlıca fiil/yüklem ise alıntı değil; از جمله, با وجود, به هر حال, از قبیل Farsça ipucu değil; harekeli cümle Arapça ipucu yoksa alıntı değil.
- İkinci düzeltme ölçümü (Mac masaüstü, kural sayımı; doğruluk oranı değil):
  - Farsça fail/sıfat-fiil yoğun paragraf (ajan yazdı) ZWNJ'li/ZWNJ'siz: önce Osmanlıca (ott 12, fa 9), şimdi Farsça (ott 0, fa 9 / fa 3). Farsça mastar paragrafı ZWNJ'li/ZWNJ'siz → Farsça 2/2. Eski Farsça paragraflarda Osmanlıca ipucu 0 (modern Farsça önce 2).
  - S1 100 kelimelik pencereler (0 ve 50 kaydırma, `ota_eval` testi): Arapça/Farsça/Urduca 0; kaydırma 0'da 34 Osmanlıca, 2 Kararsız (önce 33/3).
  - IA metin katmanı (pdftotext, 20+ kelimeli sayfa, gürültülü): Mecelle 621 sayfa önce Osmanlıca 439, Kararsız 165, Arapça 16; şimdi 468, 148, 4 (kalan 4 sayfada Osmanlıca ipucu 0). Rübâb sayıları yalnız 94 sayfalık inceleme alt kümesindendir (önce Osmanlıca 42, Kararsız 44, Urduca 7; sonra 43, 50, 0). Tam kitap (IA katmanı, 20+ kelimeli sayfalar): Osmanlıca 142, Kararsız 239, Urduca 9, Arapça 1; ilk düzeltmede Urduca 59. Düşüş gerçek ama tam değil: gürültülü katman Urduca etiketi alabilir. Örnek: s. 361 gerçek Osmanlıca şiirdir, katmanında `کے` vardır ve Urduca çıkar.
  - Uygulamanın kendi OCR çıktısı (PP-OCRv5 Arapça, S3 46 sayfa, Mac; insan doğrulaması yok): önce 37 Osmanlıca, 9 Kararsız, yanlış etiket 0; şimdi 39 Osmanlıca, 7 Kararsız, yanlış etiket 0. Kararsız bedeli %15 (önce %20): tanıyıcı ه'yi ة okur (çıktıda 81 ة), bu Arapça ipucu ekler (Endülüs s. 80–200: ar 13–19, ott 13–19). 896 OCR satırında yanlış alıntı 0.
  - S1 satır ve cümlelerinde, S3 doğru metin satırlarında yanlış alıntı 0; S3 doğru metni 5/5 Osmanlıca.
  - Güney Azerbaycan Türkçesi paragrafı artık Kararsız (önce Osmanlıca; ayrı etiket yok).
- Testler (ikinci düzeltme): `cargo test --lib ota::` 50 geçti, 1 yok sayıldı; `ota_eval` örnek testleri 16/16; clippy (R2) temiz.
- Park edilen bulguların düzeltmesi (kullanıcı kararı: kurallı algılama kusursuz olamaz; doğruluk adımı Task 14 n-gram modelidir, kayıtlı kullanıcı seçimi algılamayı ezer):
  - Farsça/Arapça/Urduca etiketi için Osmanlıca ipucu sınırı tam her 100 kelimede 1'dir, en az 100 kelime üzerinden (`n.max(100) / 100`; yönetici kararıyla yukarı yuvarlamanın yerine). İkinci düzeltmede 100 kelimeden kısa sayfa hiç ipucu taşıyamıyordu. İnceleyicinin 90 kelimelik Farsça sağlık haberi (tek ipucu مشاهده) yeniden Farsça; 100–199 kelimelik sayfa da yalnız 1 ipucu taşır. Testler: `short_page_allows_one_ottoman_cue_for_foreign_label`, `page_under_200_words_allows_one_ottoman_cue_for_foreign_label` (yukarı yuvarlamada kırmızı).
  - Farsça ده listesine inceleyicinin ayar dışı kelimeleri eklendi: دانشکده, دهکده, مشاهده, معاهده, قاعده, مساعده, فائده, برنده, شرمنده, ارزنده, درخشنده, متمدن; ـشده/ـزده bileşikleri ZWNJ'den sonra ya da en az 4 harflik kökten sonra. Osmanlıca karşılıklar ipucu kalır (اولمقده, ایتمکده, مدرسه‌ده, موقعده, پادشاهده, ایشده, یوزده, دکزده, کونشده, اوزرنده, یوزنده, قسمدن). Testler: `persian_held_out_de_words_are_not_ottoman_cues`, `ottoman_de_words_near_persian_endings_stay_cues`.
  - Ölçüm (Mac masaüstü, kural sayımı; doğruluk oranı değil). İnceleyici paragrafları: Tahran Üniversitesi ZWNJ'li Farsça, ZWNJ'siz Kararsız (önce Osmanlıca); akademik Farsça ZWNJ'li/ZWNJ'siz Farsça (önce Osmanlıca, ott 15); sağlık haberi ve Firdevsî ZWNJ'li/ZWNJ'siz Farsça; Arapça ve ة→ه bozuk Arapça → Arapça; Osmanlıca divan beyitleri ve Latin rakamlı Osmanlıca → Osmanlıca.
  - Bedel (IA katmanı, tam kitap, 20+ kelimeli sayfalar): Mecelle Osmanlıca 468 → 464, Kararsız 148 → 151, Arapça 4 → 5; Rübâb Osmanlıca 142 → 139, Kararsız 239 → 234, Urduca 9 → 17, Arapça 1. Yeni Arapça/Urduca sayfaların hepsi tek Osmanlıca ipuçlu gürültülü Osmanlıca sayfadır. Yukarı yuvarlama (3b853701) Arapça 10, Urduca 20 veriyordu; `n.max(100)` bunların 5 + 3 sayfasını Kararsız'a geri alır. Osmanlıca → Kararsız 7 sayfa; kaybolan ipuçları: Osmanlıca برنده (birinde, 3 kez), اوموزده (omuzda; 4+ harflik kök kuralı), Osmanlıcada isim olan شرمنده ve bozuk katman kelimeleri (واعده, تماائده).
  - Kalan sınır: listede olmayan ـنده/ـکده kelimeli ZWNJ'siz Farsça (تابنده, پاینده, میکده, بتکده) kurallı katmanda Osmanlıca çıkabilir. Bu durum ve yukarıdaki paragraflar Task 14 kabul setindedir: `app/src/test/resources/ota/langid_acceptance.tsv` (beklenen etiket + bugünkü kural etiketi). Test `acceptance_probes_keep_recorded_rule_labels` kural etiketlerini sabitler. Güvence: Task 5 kayıtlı kullanıcı seçimi ve en az 2 Osmanlıca sayfa eşiği.
  - Testler: `ota::` 55 geçti, 1 yok sayıldı; clippy `-D warnings` temiz. `n.max(100)` kararından sonra `ota::` 56 geçti, 1 yok sayıldı; kabul setinin kural etiketleri değişmedi. Ortam notu: paylaşılan ağaçta `mac-check.sh` derlemesi başka işin `translator::http`/`OcrImage` değişikliği nedeniyle kırık; testler `ota/detect.rs` ve `normalize.rs` uniffi'siz bağımsız bir crate'te koşturuldu. `ota_eval` örnek testleri bu turda koşturulamadı.

## 2026-12-24 — M5–M7 Task 1: CI test varlıkları ve upstream paketleri kapıda (yerel kanıt; CI kanıtı Task 9 push'unda; Tab A9 bekliyor)
- Commitler: a6da70eb (varlık listesi, indirme betiği, liste testi, CI adımı), 971faf76 (kapı geçen paketlere daraltıldı) ve inceleme düzeltmesi (curl süre/boyut sınırı, gzip boyut kesmesi, tek `#` kuralı, kapı öncesi `pm clear`).
- `.github/test-assets.txt`: en→es model, lex, vocab; boyut ve SHA-256 kurulu dosyanındır. `fetch-test-assets.sh` yalnız https, uyuşmayan dosyayı kurmaz, hata varsa çıkış 1.
- Kanıt: `TestAssetListTest` 3/3 (önce 3/3 kırmızı); `#` parçalı URL satırında 3/3 kırmızı. Betik: taze 0, önbellek 0, bozuk özet 1, satır içi yorum 1, URL parçası 1, boyut sınırı aşımı 1 (curl 56), kesilen gzip boyut uyuşmazlığı 1.
- Emülatör 5560 (arm64, emülatör, cihaz değil): `pm clear` sonrası AIDL 3/3 + UiExport 1/1 geçti.
- Kapıda olmayan dört paket ve kök nedenleri DECISIONS'tadır. Taşınan: Task 2 (paylaşılan "Hello World" en/es kuruluyken İspanyolca etiketli aynı metin döner; İtalyanca uyarısız İspanyolca sayılır), Task 9 öncesi (dört paket düzeltilip kapıya eklenir ya da kök nedenle listelenir).
- Bekliyor: CI önbellek/indirme adımının gerçek koşusu (Task 9 push), Tab A9 turu.

## 2026-12-24 — Osmanlıca O0 Task 5: `ota` dil kodu, algılayıcı sarmalı, kaynak dil seçimi (masaüstü Robolectric kanıtı; emülatör turu Task 10'da; Tab A9 bekliyor)
- Commitler: 2c3655b3 (`AppLanguages`, `OttomanDetector`, `BookTextServices` sarmalı, katalog kodları), 97d767fd (dil listesinde Osmanlıca satırı, panelde bir kez not).
- `OttomanDetector`: CLD2 `fa`/`ar`/`ur` derse ya da metin Arap harfliyse (sağdan sola ve sağdan sola harflerin en az yarısı Arap bloğunda) Rust `detect_ottoman` sorulur. Osmanlıca → `ota`; Farsça/Arapça/Urduca → kendi kodu; Kararsız → oy yok (inceleme düzeltmesi 1). Latin ve İbrani metin algılayıcıya gitmez.
- `ota` katalog kodlarına yalnız katalog yüklendikten sonra eklenir. Neden: boş küme "katalog yükleniyor" anlamına gelir; bilinmeyen dil o sırada saklanmaz.
- Kayıtlı seçim algılamayı ezer: kayıtlı `fa` → algılama `ota` dese de `fa` (Review Focus 5). Task 4'ün açık bulgusu (ZWNJ'siz Farsça Osmanlıca çıkabilir) için güvence budur.
- Arayüz: "Osmanlıca (Arap harfli)" satırı "Türkçe, çevirme" satırının hemen altında. Algılama `ota` derse ve panel açıksa not bir kez çıkar ("Bu kitap Osmanlıca olarak algılandı." + Kapat + Değiştir). Gösterildi bilgisi `SharedPreferences("ota_detect_note")`, anahtar kitap kimliği. Kullanıcının seçtiği dil notu hiç açmaz.
- Testler (Mac, Robolectric, cihaz değil): `OttomanDetectorTest` 10/10, `OttomanLanguageChoiceTest` 4/4, `BookLanguageResolverTest` 38/38 (yeni 4), `BookTextViewModelTest` 59/59 (yeni 5), `library.translate.*` ve `NarrationSessionTest` yeşil. İlk koşu derleme hatasıyla kırmızıydı (sınıflar yoktu). `detektHardcodedStrings` ve androidTest derlemesi geçti; ktlint 0.
- İnceleme düzeltmesi 1:
  - Kararsız Arap harfli sayfa artık oy vermez (`null`). CLD2 sonucu tutulmaz. Neden: Osmanlıca sayfayı CLD2 `fa`/`ar` okur; Kararsız sayfalar kitabı sorulmadan `fa` olarak saklıyordu. Çoğu sayfası Kararsız kitap bilinmeyen kalır, kullanıcı seçer.
  - CLD2 başka bir Arap harfli dil derse (`ps`, `ku`, `ckb`, `sd`, `ug`, `ks`, `pnb`, `bal`, `azb`), yalnız Osmanlıca sonucu onu değiştirir.
  - `ota` kitabında çeviri paketi eksik durumu artık indirme önermez. Panel "Osmanlıca çeviri henüz yok" der ve yalnız dil seçimi sunar. Anlatım çubuğu da aynı metni ve dil seçimini gösterir. `offerPacks` `ota` çeviri paketi için hiçbir şey yapmaz (dil yöneticisi de açılmaz).
  - Not bayrağı yalnız `ota` seçilince yazılır; başka dil seçimi tercih dosyasına kayıt eklemez.
  - Testler (Mac, Robolectric, cihaz değil): `OttomanDetectorTest` 11/11, `OttomanLanguageChoiceTest` 6/6, `BookLanguageResolverTest` 40/40, `BookTextViewModelTest` 61/61; `library.ottoman.*`, `library.translate.*`, `library.narration.*` 35 sınıf, 513 test yeşil. `detektHardcodedStrings` geçti; ktlint 0.
- İnceleme düzeltmesi 2:
  - `ota` kaydedilmiş taranmış kitapta yeni sayfa artık OCR ile okunur. Katalogda Osmanlıca OCR paketi yok; `AppLanguages.ocrLanguage` `ota`'yı Arapça tanıyıcıya (`ar`) çevirir. `PageTextSource` OCR çağrısında ve OCR motoru yokken bunu kullanır. `offerPacks` OCR için `ota` yerine Arapça OCR paketini önerir. Task 10'da `OttomanPrintedRecognizer` bunun yerini alır.
  - `ota` yalnız en az 2 sayfa Osmanlıca oy verdiyse saklanır. Daha zayıf sonuç döner ama saklanmaz. Neden: Kararsız sayfalar oy vermez; Farsça kitabın tek uzun "Osmanlıca" sayfası kitabı kalıcı `ota` yapmamalı.
  - Osmanlıca çeviri paneli artık süren ya da başarısız bir paket indirmesini de gösterir.
  - Testler (Mac, Robolectric, cihaz değil): yeni `OttomanPageOcrTest` 3/3, `BookLanguageResolverTest` 41/41, `BookTextViewModelTest` 62/62, `OttomanLanguageChoiceTest` 7/7. Düzeltme geri alınınca 4 yeni test kırmızı. `library.ottoman.*`, `library.translate.*`, `library.text.*`, `library.narration.*` 48 sınıf, 764 test yeşil. `detektHardcodedStrings` geçti; ktlint 0.
- Bekliyor: Osmanlıca çeviri katmanı (Task 10/15). Taranmış gerçek Osmanlıca kitapta örnekleme OCR'ının Arap harfli metin verdiği ve çözümün `ota`'ya ulaştığı Task 10 emülatör turunda doğrulanacak. Tab A9 turu kullanıcıyla.
- Task 10 turu ön koşulu: bu değişiklikten önce içe aktarılmış kitapta `fa`/`ar` saklıdır ve algılamayı ezer. Algılamayı denemeden önce kitabı yeniden içe aktar ya da `book_settings` satırını sil.
- Task 10 turunda ölç: gerçek Farsça ve Arapça kitaplarda Kararsız sayfa oranı (çok yüksekse açık Arapça ipuçlu sayfada CLD2 `ar` tutulur ya da hiç Osmanlıca oy yoksa CLD2 çoğunluğu kazanır); Kararsız ön sayfaların `MAX_SAMPLED_PAGES` bütçesini tüketip tüketmediği (tüketiyorsa yalnız kararlı sayfalar bütçeye sayılır).

## 2026-12-24 — M5–M7 Task 2: Türkçe hedef her girişte (birim kanıtı + emülatör turu; Tab A9 bekliyor)
- Commit: 09a3f35a. Tek kural `defaultTargetFor(entry, settings, availability, callerTarget)` (`DefaultTarget.kt`); `usableDefaults`'a yaslanır: seçilmiş hedef kuruluysa o, değilse Türkçe, yoksa İngilizce, yoksa ilk kurulu hedef.
- Bağlanan girişler: ana ekran, metin seçimi ve metin paylaşımı (`ProcessTextActivity`), kutucuk/bildirim açılır penceresi, balon, görüntü paylaşımı ve kamera kısayolu (`MainActivity` → `MainSelectionRules`), AIDL, erişilebilirlik katmanı, ekran çevirisi hizmeti ve kutucuğu, asistan, tarayıcı okuma modu. Kamera hapları oturum seçimini gösterir; `LiveCameraScreen.kt` değişmedi.
- Testler (Mac, JVM/Robolectric, cihaz değil): kırmızı 9/12 (eski yerel kural taslağıyla), yeşil `DefaultTargetTest` 5/5, `EntryPointTargetTest` 7/7; tüm birim paketi 1385/1385. ktlint 0; minSdk grep temiz.
- Tur (emulator-5560, debug, emülatör, cihaz değil; Mac yükü 35–80): Türkçe yokken ana ekran "Auto → English". Türkçe kurulduktan sonra eski `en` (seçilmemiş) ayarı geri yazılarak: metin seçimi, metin paylaşımı, kutucuk penceresi, kamera hapları, görüntü paylaşımı (Dosyalar → Paylaş), telefon dikey ana ekran ve metin seçimi → hedef "Turkish". Görüntüler `~/OkumaHane-ekranlar/m5-m7/02-turkce-hedef/`.
- Bekliyor: balon ekranı (dışa kapalı etkinlik, bildirim balonu turu yapılmadı; birim testiyle kapsandı), erişilebilirlik ve ekran çevirisi katmanları (yalnız birim testi), Tab A9.
- İnceleme düzeltmesi 3: erişilebilirlik katmanında uygulamanın kendi yaptığı varsayılan değişikliği hedefi seçilmiş yapmaz; bayraksız `en` hedef, varsayılan hedef seçilmemişse otomatik okunur. Testler: kırmızı 1/9 (`SettingsManagerLanguagePairTest`), yeşil tüm birim paketi 1448/1448, ktlint temiz. Cihaz turu yok (görünür arayüz değişmedi). Test notu: APK'yı yerinde yükselten testçi, upstream sürümünden geliyorsa katman ve ana ekran İngilizce kalabilir; Türkçeyi bir kez elle seçin.

## 2026-12-24 — Osmanlıca O1 Task 6: Arapça katlama, Osmanlıca cümle bölme, kaynak eşlemesi, metin kapısı (masaüstü JVM/Robolectric kanıtı; emülatör turu Task 10'da; Tab A9 bekliyor)
- Commit: 1b3b4049.
- `TextNormalizer`: U+FB50–U+FDFF ve U+FE70–U+FEFF sunum biçimleri temel harfe çevrilir. Lam-elif gibi bağlar tüm harflerine açılır; glif kutusu okuma sırasıyla bölünür (sağdan sola harfte ilk harf sağ parçayı alır). Harf ve kenar sayısı eşit kalır.
- Tablo: `ArabicPresentationForms.kt` (`gen_presentation_forms.py --kotlin`, Unicode 15.1, 731 madde). Rust tablosu ve Kotlin tablosu aynı vektöre karşı test edilir: `app/src/test/resources/ota/presentation_forms.tsv`.
- `Segmenter`: `CharSource` ve `Segment.sources` (`paneSegments(..., keepSources = true)`); eklenen satır birleştirme boşluğu `null`. `ota` dilinde 40 kelimeyi aşan cümle, 40 kelime içindeki son satır sonundan, yoksa 40. kelimeden bölünür. Bölme, sayfa başlangıçları bulunduktan sonra yapılır; cümle yine en çok iki sayfaya yayılır, kimlikler pencereden bağımsızdır.
- `OttomanTextGate`/`GateResult`: Arap bloğu harf payı ≥ 0,70; PUA + U+FFFD payı ≤ 0,02; sözlük varsa isabet ≥ 0,40; harfsiz sayfa geçmez. Henüz hiçbir yol kapıyı çağırmaz (Task 10).
- `PageTextSource.NORMALIZER_REVISION` 7 → 8: önbellekteki sayfalar yeniden çıkarılır.
- Testler (Mac, JVM/Robolectric, cihaz değil): yeni `TextNormalizerTest` 4, `SegmenterTest` 5, `OttomanTextGateTest` 5. İlk koşu derleme hatasıyla kırmızı; kurallar kapatılınca 4 davranış testi kırmızı. Yeşil: `TextNormalizerTest` 41/41, `SegmenterTest` 76/76, `OttomanTextGateTest` 5/5; `library.text.*` + `library.ottoman.*` 280 test; tüm `library.*` 88 sınıf, 1249 test yeşil (yalnız bu görevin dosyalarını taşıyan temiz çalışma ağacında; paylaşılan ağaçta başka bir iş akışının yarım `PrintedRecognizerTest`'i derlenmiyordu). Rust `ota::normalize` 17/17 (yeni `table_matches_shared_tsv`), clippy (R2) temiz, `Cargo.lock +name` 0; ktlint 0; minSdk grep temiz.
- Bekliyor: gerçek Osmanlıca PDF'te katlama ve kapı ölçümü, eşik ayarı (Task 10 Step 6), emülatör turu, Tab A9.
- İnceleme düzeltmesi 1:
  - Kapı, ham katmandaki bozuk glifi `PageText.textDamaged` ile görür. Satır temizliği U+FFFD'yi siler; bu yüzden temiz metinde sayılamaz.
  - Kapıya sözlüksüz iki sinyal eklendi. Sayfa görüntüsü üstündeki katman (`overPageImage`) geçmez; bu, eski bir OCR çıktısıdır. Tek harfli Arap harfli kelime payı ("و" hariç) %3'ü aşarsa sayfa geçmez (en az 20 kelime).
  - Ölçüm (yerel derlem, `pdftotext` ile aynı kurallar, Mac; cihaz değil): kamu malı IA taramalarının gizli katmanı Arap harfli ama bozuk. Görüntü kuralı: İntibâh s. 40'ta tam sayfa görüntü doğrulandı (1607×2714 px, 300 dpi = sayfa boyu); örneklenen 61 sayfanın görüntü kapsamı ölçümü bekliyor (Task 10 Step 6). Yalnız parça kuralı: İntibâh 16/20, Mecelle 20/21, Rübâb 18/20 sayfa düşer. Temiz Vikikaynak metni (23 blok, ~25 satır) 0/23 düşer; en yüksek pay 0,007. Bu temiz taban düz metindir, PDF çıkarımı değildir: `pdftotext`/PDFium bitişmeyen harflerden (ا د ر ز و) sonra boşluk koyabilir. Dizgi ile üretilmiş dijital Osmanlıca PDF'te yanlış düşme oranı ölçülmedi (Task 10 Step 6). Harekeli "وَ" bağlacı harf sayısıyla tanınır ve parça sayılmaz; tarih kısaltmaları ("١٣٢٦ ه", "م") parça sayılır, eşik ölçümünde bakılacak.
  - Kelimeler her boşluk türünde (NBSP, ince boşluk, U+202F) ayrılır.
  - Yalnız işaret taşıyan ayrık harekeler (U+FE70–U+FE7F) satır sıralanmadan önce birleşen işarete çevrilir; harfinin önüne geçmez. `NORMALIZER_REVISION` 8 → 9.
  - Üreteç başlığı Unicode sürümü taşımaz (15.1 ve 16.0'da tablo aynı).
  - Testler (Mac, JVM/Robolectric): `OttomanTextGateTest` 9/9, `TextNormalizerTest` 42/42 (yeni harekeli test düzeltme kapalıyken kırmızı), `SegmenterTest` 76/76; tüm `library.*` 88 sınıf, 1257 test yeşil (temiz çalışma ağacı). Rust `ota::normalize` 17/17; ktlint 0.

## 2026-12-24 — TE Task 13: tanıyıcı katmanı, sayfa başı PDF modu, Hibrit dışa aktarma, metin katmanı yetkisi (birim + emülatör kanıtı; Tab A9 bekliyor)
- Commitler: 43193155 (özellik), 4dc40f8c, cfd2d462, ffded0d4, 2e110a92, ac0adddf, 7c21fd6a.
- Turda bulunan ve düzeltilen hatalar:
  - Dil verilmeyen matbu sayfada betik sınıflandırıcı hiçbir satıra etiket vermedi; tanıma "could not classify script for any detected text strip" ile düştü. Her Türkçe tarama sayfası Görüntü'ye düşüyordu, okuyucu da "Kitabın dili algılanamadı" diyordu. Artık etiketsiz sayfa Latin tanıyıcıyla (yoksa tek kurulu tanıyıcıyla) okunur (2e110a92). Mac masaüstünde emülatörden alınan model dosyalarıyla yeniden üretildi: önce hata, sonra 40 satır.
  - Hazırlık denetimi yalnız OCR algılayıcısına bakıyordu; artık Türkçe (Latin) tanıyıcısını arar (ffded0d4).
  - 20 sayfadan uzun dışa aktarmanın ilerleme ve İptal bildirimi Android 13+ üzerinde bildirim izni olmadan görünmüyordu; dışa aktarma başlarken izin bir kez sorulur (7c21fd6a).
- Testler (Mac JVM/Robolectric): scan + PageTextSource 242/242; yeni `PrintedRecognizerTest` 3/3, `ExportNotificationPermissionTest` 3/3. Rust (Mac): 197 geçti; 3 hata yalnız kopya dizindeki yol sorunu (`ota/normalize` tsv, `speech_tests` katalog yolu), değişiklikle ilgisiz. `ScanHybridEndToEndTest` 5558'de 6/6 (önceki deneme, 11 test toplam OK).
- Tur (emulator-5558, debug, emülatör; Mac yük ortalaması 40–147, süreler gürültülü). Görüntüler `~/OkumaHane-ekranlar/te/13/`.
  - 3 sayfa matbu Türkçe (sentetik fotoğraf) → Otomatik → "3 Hibrit · 0 Görüntü"; 84 s. Okuyucu panelinde metin, seslendirme, sayfa görüntüsünde satır vurgusu ve panel vurgusu doğru.
  - 21 sayfa: hizmet bildirimi "PDF yapılıyor · Sayfa 17/21 · metin tanınıyor" + İptal. Bildirimden İptal → hizmet 20 s sonra durdu (iptal motor aşamaları arasında denetlenir; bir sayfanın tanıması bu yükte 27 s'ye kadar sürdü). Taslak 21 sayfayla kaldı. Yeniden dışa aktarma 145 s (17 sayfanın tanıması yeniden kullanıldı), "21 Hibrit · 0 Görüntü", bitiş bildirimi "PDF hazır".
  - 23 sayfa, izin yokken: izin penceresi çıktı; "İzin ver" sonrası bildirim ve ilerleme göründü; "23 Hibrit · 0 Görüntü". Süreç RSS tepe 946 MB (örnek), VmHWM 998 MB; bitişten sonra 822 MB.
  - Telefon dikey (720×1560, 320 dpi, yazı 1,3): dışa aktarma ekranı tek sütun, düğmeler ≥ 48 dp; Görüntü modu "0 Hibrit · 3 Görüntü".
- Açık bulgular (bu görevde düzeltilmedi):
  - Tanıma kalitesi: kalite paketi yokken katalog tanıyıcısı (PP-OCRv6 tiny) Türkçe noktalı/noktasız i'yi sık karıştırır ("kanalin", "akardi", "kõyün"). Panel ve seslendirme bu metni kullanır. Latin v5 kalite paketi kurulu değilse dışa aktarma ekranı bu paketi önermez.
  - Bellek: dışa aktarmadan sonra süreç 822 MB'ta kalır; 4 GB cihazda risk. Tab A9'da ölçülmeli.
  - Galeriden 22 ve 24 fotoğraf seçildi; tarayıcı 21 ve 23 sayfa ekledi, uyarı yok (Task 9–11 alanı).
  - Yön değiştirme (wm size) sırasında sistem genelinde "pencere odaklı değil" ANR görüldü; uygulamanın ana iş parçacığı boştaydı (yük kaynaklı, uygulama hatası sayılmadı).
- Bekliyor (Tab A9): `recognize_printed_page` sayfa süresi, tanıma sırasında tepe RSS, iptal gecikmesi; Samsung Notes / Drive'da Hibrit PDF arama ve seçim.

## 2026-12-25 — TE Task 13 düzeltme turu 1 (birim + Mac gerçek sayfa kanıtı; Tab A9 bekliyor)
- Commit: 26fd6c3d.
- Kayıtlı tanıma yalnız aynı tanıyıcı kimliği ve sürümüyle yeniden kullanılır ("catalog" ↔ "latin-v5:<boyut>"); NO_TEXT de sürüm değişince yeniden denenir. Gözden geçirilmiş sayfa ve yeni tanıyıcısı çalışamayan sayfa eski sözcüklerini korur. Sayfa başı tanıyıcı sürümü `PdfPageMeta.recognizerVersion`'da; metin katmanı olmayan sayfa IMAGE yazılır.
- Latin v5 + dil yok: satırlar betik sınıflandırıcıdan geçer. Latin (ve sınıflandırıcının Türkçe satırlara verdiği Kiril etiketi) Latin v5'e, kurulu başka betik katalog motoruna gider; tanıyıcısı olmayan betik okunmaz. Mac, gerçek sayfa (yalnız yerel ölçüm): Mecelle s.40, s.42, İntibâh s.20 → 0 satır (önce Latin çöp); Takvîm s.1 → 1 kısa sözcük ("nee"); sentetik Türkçe sayfa 7/7 satır, dil verilmiş okumayla aynı 235 harf.
- Hibrit için en az 2 harfli okunur sözcüklerde toplam en az 4 harf gerekir ("l", "|", "nee" sayfası Görüntü kalır). Okuyucuda yetkili katman en az bir 2 harfli sözcük ister.
- Okuyucu: katmanı katalog tanıyıcısıyla okunmuş tarama sayfası, Latin v5 o dili okuyorsa yeniden OCR'lanır (önbellek de).
- Dışa aktarma ekranı: katalog tanıyıcı hazırken kalite paketi önerilir; indirme hatası ve listede olmayan paket ekranda kalır, "Tekrar dene" gösterilir. El yazısında tanıyıcı yoksa not gösterilir, Hibrit kapalı.
- İptal sonrası "Durduruluyor…" durumu: ekranda düğme kapalı ve gösterge, bildirimde İptal yok.
- Paket indirmesine bağlantı (30 s) ve okuma (60 s) zaman aşımı: takılan TLS el sıkışması (kullanıcının bildirdiği SSL hatası) artık sonsuza kadar beklemez, hata ve "Tekrar dene" gösterilir.
- Testler (Mac): scan.* + PageTextSourceTest + indirme testleri 282/282; Rust book_ocr 13 + gerçek sayfa testi (ignored, ortam değişkenleriyle) geçti.
- Açık: Latin v5 + dil yok yolunda katalog motoru da yüklenir (sınıflandırıcı + kurulu tanıyıcılar); bellek tepesi Tab A9'da ölçülmeli. Kiril sayfa Latin v5 kuruluyken Latin okunur (sınıflandırıcı Türkçeyi Kiril sanıyor; ölçüldü). Tab A9: tanıma süresi, tepe RSS, iptal gecikmesi, dışa aktarma sonrası modellerin bırakılması — bekliyor.

## 2026-12-24 — M5–M7 Task 3: kamera ve görüntü — izin, dondur, anlatım, geçici dosya, bellek (birim + emülatör kanıtı; Tab A9 bekliyor)
- Commitler: 04fff787 (özellik), 0ae76a66 (turda bulunan iki hata). Kamera ortak `CameraPermissionGate` ile açılır (galeri yedeği her ret durumunda), görünür "Geri" düğmesi, etiketli "Dondur ve çevir" düğmesi; flaşsız cihazda ışık düğmesi gizli.
- Kamera girişinde anlatım engellenir; çalıyorsa "Kamera açıkken okuma duraklatıldı" notu çıkar; çıkışta kendiliğinden başlamaz. Tüm sayfa önbellekleri yarı bütçe (`PageBitmapCache.halve/restore`), boştaki kitap OCR modelleri yönetici üstünden bırakılır.
- FileProvider yalnız `cacheDir/okumahane-tmp/`. Çağıran listesi ve taşıma: `$S/m57/03-fileprovider-callers.md`. Kamera fotoğrafı kırpma bitince, paylaşım kopyası çeviri ekranından çıkınca silinir.
- Testler (Mac, Robolectric, cihaz değil): kırmızı 7/10 (`LiveCameraNarrationTest`, `FileProviderPathsTest`), yeşil; `CameraOrientationLockTest` kırmızı 1/2 → yeşil; `PendingImageImportStateTest` kırmızı 1/1 → yeşil. Tüm birim paketi 1461/1461 (ilk commit üzerinde). ktlint 0, minSdk grep temiz.
- Enstrümantasyon (emulator-5560, emülatör, cihaz değil; Mac yükü 40–90, başlangıç ANR'leri yeniden denendi): `FileShareInstrumentedTest` 3/3, `ImageOcrTranslateInstrumentedTest` 1/1, `CameraFlowInstrumentedTest` 5/6 — `captureFileDeletedAfterLeavingResult` yüklü emülatörde kırpma ekranı zamanında açılmadığı için kırmızı (test kopyalanan modelleri "Modeller iyileştiriliyor" ekranında bekledi); aynı yol elle turda doğrulandı.
- Sentetik Türkçe görüntü CER: 0,028 ("Işık, göğüs, şarkı, İstanbul, çiçek.", tr→en, PP-OCRv6; sentetik, emülatör, cihaz değil). Tur: galeriden sentetik görüntü "Light, chest, song, istanbul, flower. / It's a beautiful day."
- Tur (`~/OkumaHane-ekranlar/m5-m7/03-kamera/`, tablet yatay + telefon dikey, yazı 1,3): izin iletisi, ret, kalıcı ret → Ayarlar, kabul, kamera, dondur → kırpma → sonuç, paylaş, çeviri ekranından çıkınca kopya silindi, elle hedef dil, galeri. Bulunan ve düzeltilen: dikey kilit döngüsü, döndürmede kaybolan kırpma durumu.
- Bekliyor: anlatım notu turu (emülatörde anlatım tura yetecek kadar çalmadı; yalnız Robolectric), gerçek kamera, düşük ışık, gerçek cihazda izin akışı (TEST_PLAN). Kamera ekranı canlı önizleme yüzünden UiAutomator/Compose testinde boşta olmuyor; düğme denetimi ayrık bileşenle test edildi.

## 2026-12-25 — Osmanlıca O1 Task 7: matbu Osmanlıca şerit tanıyıcı ve Arap harfli rakam sırası (Mac birim + Mac model ölçümü; cihaz değil; emülatör turu Task 9/10'da; Tab A9 bekliyor)
- Tamamlandı, kapılar açık (IoU kapısı satır 8'de 0,570 < 0,6 ve kalibrasyon hedefi tutmadı; user-questions 23/24, düzeltme turu 1 ve 2) (kanıt: `ota::ocr` 16 birim testi, `book_ocr` ve `scan::recognized` rakam testleri, `ota_eval` 19 test, Mac'te; önce kırmızı görüldü): `ota/ocr.rs::recognize_ottoman_page` — algılama → satır onarımı (parça birleştirme, uzun kutu bölme) → kontur düzleştirme → satır başına Arapça v5 harf ateşlemeleri (960 px üstü şerit boş sütundan parçalanır) → kelimeler görsel sıradan mantıksal sıraya; Latin ve Arap-Hint/Farsça rakam koşuları soldan sağa kalır. Kelime kutusu `[min(at) − d/2, max(at) + d/2]`, dikeyde şeritteki mürekkep bandı; güven = en düşük harf puanı; harf aralığı > 2,5 × medyan → CHECK; OK ≥ 0,80, UNREADABLE < 0,45. Motor önbelleği `release_book_ocr_cache` ile bırakılır.
- Düzeltildi: Arap-Hint (U+0660–0669) ve Farsça (U+06F0–06F9) rakamlar kitap OCR'ında ve tarama matbu yolunda ters çıkıyordu (`١٣٢٦` → `٦٢٣١`). `book_ocr::restore_eastern_digit_runs` Arapça betikli her satıra uygulanır; `scan::rtl_reorder` bu rakamları ileri tutar, kelime kutuları ateşlemelerle eşleşmeye devam eder.
- Ölçüm (Mac, release, model SHA-256 DECISIONS'taki taban kaydıyla aynı; cihaz değil):
  - Rakam düzeltmesi, `baseline-ar`: S3 (kamu malı, 5 sayfa, insan doğrulaması yok) CER 0,176 → 0,165; S1 (sentetik, 550 öğe) 0,179 → 0,178. Sentetik CER iyimserdir.
  - Şerit yolu (`--engine arabic-v5`, dikey büyüme 0): S1 CER 0,179 (taban 0,178), WER 0,385; S3 CER 0,171 (taban 0,165), WER 0,591, `wer_joined` 0,521. Kalibrasyon (işaretsiz kelimelerin doğru payı) S1 0,855, S3 0,683; işaret oranı S1 0,407, S3 0,698. Hedef ≥ 0,95 tutmadı; `--tune` 0,30–0,99 arasında hedefe ulaşan eşik bulamadı (S1 en iyi 0,918 / işaret 0,914 @ 0,99).
  - Planın %15 dikey büyütmesi ölçüldü ve bırakıldı: S3 CER 0 / %5 / %10 / %15 → 0,171 / 0,199 / 0,236 / 0,257; S1 0,179 / 0,190 / 0,203 / 0,221.
  - Sentetik satır testi (`#[ignore]`, iki S1 satırı, yerel): şerit CER 0,026 ve 0,200 (kitap OCR'ı 0,026 ve 0,200); tanınan kutuların kapsadığı doğru kelimelerle IoU ortalaması 0,774 ve 0,648; doğru kelime başına en iyi IoU ortalaması 0,660 ve 0,570 (boşluk kaçırınca birleşen kelimeler düşük).
- Ölçülmedi: S4 (NC set indirilmedi), S2. Tab A9 süre ve bellek ölçümü bekliyor.
- Bekliyor: sözlük isabeti (±0,10) ve dil modeli eklenmeden eşik kalibrasyonu (Task 13/14/18); tarama Task 14 gelince yerel `word_level`/satır onarımı ortak koda bağlanır (Task 9).

## 2026-12-25 — M5–M7 Task 3 düzeltme turu 1: kamera çıkışı, kayıt hatası, paylaşılan görüntü (birim + emülatör kanıtı; Tab A9 bekliyor)
- İzin reddedilen kamera ekranında etiketli "Geri" düğmesi (en az 48 dp). Kamera kısayoldan açıldıysa Geri uygulamadan çıkar, çeviri ekranından açıldıysa oraya döner.
- Fotoğraf kaydedilemezse "Fotoğraf kaydedilemedi. Depolama dolu olabilir." uyarısı; yarım dosya silinir.
- Kırpma sonrası yalnız kameranın kendi fotoğrafı silinir (ayrı mesaj `setCapturedImage`); dış paylaşım uygulamanın kendi dosyasını sildiremez.
- Paylaşılan görüntü/belge yalnız ilk `onCreate`'te teslim edilir; döndürme ve dikey kilit aynı görüntüyü yeniden kırpmaya göndermez.
- Paylaşım kopyası 1 saat korunur; kamera fotoğrafı çeviri ekranından çıkınca silinir. Çevrilen belgeler 24 saatlik açılış süpürmesine girer (DECISIONS).
- Kamera alt sırası: yan düğmeler 48 dp'yi korur, etiket kalan yerde kırılır. Anlatım notu metni netleşti.
- Testler (Mac, Robolectric): yeni `ScratchFilesTest` 4 + `LiveCameraControlsTest` 6; eski davranış taklidiyle kırmızı 7/10 → yeşil. Tüm birim paketi 1499/1499.
- Enstrümantasyon (emulator-5560, emülatör, cihaz değil): `CameraFlowInstrumentedTest` 6/6, `CameraCaptureScratchInstrumentedTest` 2/2 (`captureFileDeletedAfterLeavingResult` artık yeşil; eski MainActivity ile `sharedImageCroppedOnceAcrossRecreation` kırmızı), `FileShareInstrumentedTest` 3/3, `ImageOcrTranslateInstrumentedTest` 1/1 (CER 0,028, sentetik, emülatör). Toplam 12/12.
- Kök neden: kırmızı yakalama testi model iyileştirmesi değil, Compose test kuralıydı. Kural, uygulamanın efektlerini yalnız test Compose'u beklerken çalıştırır; MainActivity "Optimizing models" ekranında kalıyordu.
- Tur (`~/OkumaHane-ekranlar/m5-m7/03-kamera/duzeltme-1/`, tablet yatay + telefon dikey, yazı 1,3 ve 2,0): ret ekranında Geri, Geri ile çeviri ekranına dönüş, yazılamaz geçici klasörle kayıt hatası uyarısı, başarılı yakalama → kırpma → iptal (fotoğraf ve kırpma çıktısı silindi), yazı 2,0'da alt sıra.
- Bekliyor: gerçek dolu depolama ve TalkBack duyurusu, gerçek kamera, Tab A9.

## 2026-12-25 — Osmanlıca O1 Task 7 düzeltme turu 1 (Mac birim + Mac model ölçümü; cihaz değil; Tab A9 bekliyor)
- Düzeltildi: önbellekteki eski OCR sayfaları ters rakamla kalmasın diye `NORMALIZER_REVISION` 10, tarayıcı katalog sürümü `catalog-2` (DECISIONS). Rakam düzeltmesinin upstream ön koşulu `Cargo.lock` revizyon testiyle bağlı.
- Düzeltildi: parça kesimine boşluk yalnız kelime arası genişlikte boş koşuda eklenir; satır güveni boşlukları saymaz; mantıksal sıradaki boşluk, iki kelimenin şeritte buluştuğu yerdeki ateşlemeyi taşır (Latin ifade arası); motor kilit dışında yüklenir.
- `ota_eval`: rakam geri çağırımı (`digits`), `gt_marks`, şüpheli aralık bayrağı `--tune`'a gerçek değerle geçer; boş değerlerin `_reason` alanı var. CI `--engine arabic-v5`'i de koşar.
- Testler (Mac): `ota:: book_ocr scan::` 180 geçti / 8 yok sayıldı; yeni 5 davranış testi düzeltme kapalıyken kırmızıydı; `ota_eval` 22; clippy kendi kodda temiz (TE `book_ocr.rs` clone_on_copy dışında); rustfmt temiz. Kotlin `library.text/scan/ottoman` 38 sınıf, 530 test, 0 hata (Robolectric). İlk koşuda `PageEditorViewModelTest.accessibilityMovesToFrontAndEnd` makine yükünde 10 s süre sınırına takıldı; boşta yeniden koşuda geçti.
- Ölçüm (Mac, release; sentetik CER iyimserdir): S1 550 öğe taban 0,178 / şerit 0,179; S3 5 sayfa (2 eser, ajan okuması, insan doğrulaması yok) taban 0,165 / şerit 0,171 (fark değil). Rakam geri çağırımı S1 0,705 / 0,695, S3 0,951 / 0,902. Kalibrasyon S1 0,855, S3 0,683; S3 `--tune` en iyi 0,781 @ 0,94. Sentetik 55 öğelik CI seti: taban 0,220, şerit 0,226.
- AÇIK: sentetik satır testinde brief'in IoU kapısı satır 8'de 0,570 (< 0,6). Kök neden tanıma (boşluk ve tire ateşlenmiyor), kutu değil. Yok sayılan test bu satırda kırmızı.
- Bekliyor: harekeli alt set ölçümü; Arapça/Farsça kitapta rakam düzeltmesi ölçümü; S4; Tab A9.

## 2026-12-25 — Osmanlıca O1 Task 7 düzeltme turu 2 (Mac birim + Mac model ölçümü; cihaz değil; Tab A9 bekliyor)
- Düzeltildi: Arap-Hint/Farsça rakamlı aralıkta iki sayı yer değiştiriyordu (basılı `١٣٢٦-١٣٢٧` metinde `١٣٢٧-١٣٢٦` çıkıyordu). Tire bu rakamları artık tek koşuda birleştirmez: `book_ocr`, tarayıcı `rtl_reorder` ve şerit yolu. ASCII aralık tek koşu kalır. Yeni testler önce kırmızıydı (3 test), sonra yeşil.
- Düzeltildi: aynı modellerle iki çağrı motoru bir kez yükler (yükleme kilidi). Yükleme sırasında bırakma ya da başka model gelirse ikinci motor yüklenebilir (düzeltme turu 3).
- Ölçüldü: 960 px parça kesimi kuralı gerçek baskıda (Takvîm-i Vekâyi s. 1, kamu malı, yerel). 19 geniş şerit, 19 kesim: 18 "boşluk" kararı gerçekten boş yerde (sütun arası, süs), 1 "bitişik" kararı iki nokta üst üste ile kelime arasında; orada boşluk kayboldu. Yanlış eklenen boşluk görülmedi. Bütün geniş şeritler iki sütunun birleşmesinden geldi; sütun içi geniş satır yok. Bulgu: satır birleştirme iki sütunu tek satır yapıyor (user-questions 27).
- AÇIK: IoU kapısı satır 8'de 0,570 (user-questions 23); kalibrasyon (24); denetleyici onayı (28).
- Testler (Mac): `ota:: book_ocr scan::` 199 geçti / 9 yok sayıldı; `ota_eval` 22; clippy kendi kodda temiz; rustfmt temiz. Yok sayılan sentetik satır testi bilinen satır 8 hatasıyla kırmızı (0,570).
- Ölçüm (Mac, release; sentetik CER iyimserdir; S3 insan doğrulaması yok): düzeltme turu 1 ile aynı. S1 taban 0,178 / şerit 0,179; S3 taban 0,165 / şerit 0,171; rakam geri çağırımı S1 0,705 / 0,695, S3 0,951 / 0,902. Setlerde Arap-Hint aralık az (S1 2, S3 0); aralık kuralı bu sayılarla gösterilemez.

## 2026-12-25 — Osmanlıca O1 Task 7 düzeltme turu 3 (Mac birim; cihaz değil; Tab A9 bekliyor)
- Düzeltildi: tur 2 aralık kuralından sonra önbellek sürümleri yükseldi: `NORMALIZER_REVISION` 11, katalog `catalog-3`. Eski sayfalar bir kez yeniden çıkarılır (DECISIONS).
- Düzeltildi: motor yüklemesini bekleyen çağrı kilidi alınca iptali denetler. Belge düzeltildi: yükleme sırasında bırakma ya da başka model gelirse tek motor garantisi yok.
- CI: Osmanlıca adımının çıktı satırı eksik anahtarda `None` yazar, KeyError vermez. İkinci `arabic-v5` koşusu yalnız yerelde koştu; push yapılmadı.
- Testler (Mac): `ota:: book_ocr scan::` 205 geçti / 9 yok sayıldı; yeni iptal testi düzeltme yokken kırmızıydı (`Model` hatası döndü). `ota_eval` 22; clippy kendi kodda temiz; rustfmt temiz. Kotlin (temiz çalışma kopyası): `ScanOriginMetaTest` 5/5, `PageTextSourceTest` 39/39 yeşil.
- Ölçüm değişmedi; OCR çıktısı değişmedi. S1 taban 0,178 / şerit 0,179; S3 taban 0,165 / şerit 0,171. Sentetik CER iyimserdir; S3 insan doğrulaması yok.
- AÇIK: IoU kapısı (user-questions 23), kalibrasyon (24), denetleyici onayı (28), basılı rakam aralığı doğrulaması (26).
- Task 9 giriş kapısı: sütun koruması ve ortak `scan::handwriting` satır birleştirmesine geçiş (user-questions 27/28). O gelmeden `recognize_ottoman_page` arayüze bağlanmaz.
- Bekliyor: ilk push sonrası CI'da Osmanlıca adımının süresi; Tab A9.

## 2026-12-25 — M5–M7 Task 17: bozuk PDF'e karşı sertleştirme (birim + emülatör kanıtı; Tab A9 bekliyor)
- 1 GB üstü dosya kitaplığa eklenmez ("Bu dosya 1 GB'tan büyük. Kitaplığa eklenemez."); boyutu bildirilmeyen akış sınırda kesilir, yarım dosya kalmaz. 10 000 sayfa üstü kitap uyarıyla eklenir.
- Sayfa bitmap'i kenar başına en çok 4096 px. Sıfır, eksi veya sonsuz sayfa kutusu A4 sayılır. Bellek yetmezse sayfada "Bu sayfa çizilemedi." yazar, kitap açık kalır.
- Sayfa başına süre sınırı: metin çıkarma ve içindekiler 10 s, OCR 30 s (`TimeLimitedBookEngine`). OCR yerel kodu sayfanın kopyasını okur; süre aşılınca serbest bırakılan piksel okunmaz.
- Çökme döngüsü koruması (`OpenGuard`): kitap açılırken bayrak yazılır; ilk çizilen sayfa veya okuyucudan çıkış onu siler. Bayrak kalırsa kitaplık "Bu kitap son açılışta uygulamayı kapattı." der; "Kapat" ve "Kitaplıktan kaldır" düğmeleri var.
- Rust: `page_layouts`, `book_outline`, `book_metadata` panikleri hata değerine çevrilir (`guarded`).
- Testler: `OpenGuardTest` 6, `PdfImportLimitsTest` 7, `TimeLimitedBookEngineTest` 5; `dev.davidv.translator.library.*` 1307 testten 1306 yeşil. Tek kırmızı `PageEditorViewModelTest.accessibilityMovesToFrontAndEnd` (tarama düzenleyici; yük ortalaması 85 iken 10 s bekleme aşıldı; bu görevin dosyalarına dokunmuyor; tek başına koşu başka ajanın Gradle'ı ile çakıştı, XML'de hata yok).
- Rust (Mac): `malformed_pdf` 4/4 yeşil; önce `guarded` yokken derleme kırmızı. Clippy: bu görevin dosyalarında uyarı yok (`write_with_newline` düzeltildi).
- Enstrümantasyon (emulator-5560, emülatör, cihaz değil): `MalformedPdfTest` 4/4 (derlem 9 öğe: kesik, bozuk xref, döngülü sayfa ağacı, dev medya kutusu, sıfır sayfa, derin iç içe nesne, dev akış, JavaScript+launch+gömülü dosya, dış bağlantı). Çökme günlüğü boş.
- Tur (`~/OkumaHane-ekranlar/m5-m7/17-bozuk-pdf/`, tablet yatay + telefon dikey yazı 1,3): Dosyalar'dan kesik ve sıfır sayfalı PDF → Türkçe uyarı, kitaplık bozulmadı; dev medya kutulu PDF açıldı; `am crash` ile açılışta çökme → yeniden açılışta uyarı; "Kapat" bayrağı sildi, sonraki açılışta uyarı yok; telefonda "Kitaplıktan kaldır" kitabı sildi.
- Tur bulgusu (başka görev): kitaplık ilk yüklenirken bir an "Henüz kitap yok" görünür (`LibraryUiState` varsayılanı boş). Task 7/12'ye taşındı.
- Bekliyor: Tab A9'da gerçek bozuk PDF ve bellek taşması; gerçek kullanıcı kitabıyla çökme döngüsü.

### Task 17 düzeltme turu 1
- Takılan yerel çağrılar artık iş parçacığı biriktirmez: çıkarma en çok 2, OCR 1 iş parçacığında. Takılan çağrı bitene dek aynı dosyanın yeni isteği ve yeni OCR hemen "okunamadı" döner.
- Çökme döngüsü koruması bütün kendiliğinden açma yollarında: Dosyalar'dan açma, aynı dosyayı yeniden ekleme, `EXTRA_OPEN_BOOK`. Bayrak varsa okuyucu yerine kitaplık ve uyarı açılır.
- Aşırı en/boy oranlı sayfa (3×14400 pt) okuyucuyu kapatmaz: oran 1:15 ile sınırlı, yakınlaştırma en çok 8000 px genişlik.
- 50 000 sayfa üstü PDF ve 30 s içinde açılamayan PDF "okunamıyor". 1 GB üstü dosya, yer olmasa da "çok büyük" uyarısı alır.
- Çıkarma sınırı istenen sayfa başına 10 s; OCR sınırı 4 MP üstünde sayfa alanıyla büyür.
- Günlüğe kitap adresi yazılmaz.
- Derlem 14 öğe (Kotlin ve Rust aynı): yeni öğeler Flate bombası (128 MiB boşluk, ~128 KiB), 100 000×100 000 görüntü, şifreli PDF, sayfa ağacı DAG bombası (2^24 sayfa), 3×14400 pt sayfa. Dış bağlantı izleyicisi MIME türlü niyetleri de yakalar.
- Kanıt: `library.*` birim testleri 1317/1317 yeşil (`TimeLimitedBookEngineTest` 11, `PdfImportLimitsTest` 10, `LibraryViewModelTest` yeni çökme döngüsü testi). Kırmızı kanıtı: aşırı oran testi eski kenar sınırıyla `Can't represent a width of 8400 and height of 126000` verdi. Rust `malformed_pdf` 5/5 (şifreli → `NeedsPassword`; Flate bombası metni okunur). Emülatör (emulator-5560, cihaz değil): `MalformedPdfTest` 5/5 ve `AndroidPdfOpenerTest` dahil 16/16, çökme günlüğü boş.
- Tur (emulator-5560, `~/OkumaHane-ekranlar/m5-m7/17-bozuk-pdf/duzeltme-1/`): kitap Dosyalar'dan (`ACTION_VIEW`) açıldı; açılışta kalan çökme bayrağıyla aynı dosya yeniden açılınca okuyucu açılmadı, kitaplık "Bu kitap son açılışta uygulamayı kapattı." uyarısını gösterdi. Bayrak `run-as` ile yazıldı: küçük PDF `am crash` gelmeden çiziliyor. Ana bilgisayar yükü 50–64 iken emülatörde süreç başlatma zaman aşımı ve bir ANR görüldü; ANR kaydı okunamadı (root yok).
- Sınır: `catch_unwind` C düzeyi abort'u ve yerel bellek taşmasını yakalamaz. "Çökmez" iddiası yalnız derlemdeki girdiler içindir.
- Bekliyor: Tab A9'da OCR p95 süresi (sınır ölçümle ayarlanacak); Tab A9'da aşırı oranlı sayfa ve Flate bombası.

### Task 17 düzeltme turu 2
- Çökme koruması metin çıkarımını da kapsar: sayfa çizildikten sonra MuPDF ya da OCR içinde çöken kitap, sonraki açılışta kendiliğinden açılmaz; kitaplık uyarısı çıkar.
- Kitaba dokunup hemen Geri'ye basmak artık yanlış "uygulamayı kapattı" uyarısı bırakmaz.
- İçe aktarma takılmaz: kapak çizimi ve PDF başlığı 10 s'de bitmezse kitap kapaksız ya da dosya adıyla eklenir. PDF açılışı tek sayfada asılı kalsa da süre sınırında biter (30 s + sayfa başına 2 ms).
- Paylaşılan belgeyi "Çevir" ile açma ve dosya seçici de 1 GB sınırını uygular; yarım dosya kalmaz, Türkçe uyarı çıkar. Bu yolların günlüğünde adres ve dosya adı yok.
- Metin çıkarma süresi çağrı başladığında başlar; sırada beklemek sayılmaz. Aynı dosyanın çağrıları sırayla çalışır. Okuyucu kapanınca bekleyen iş parçacığı hemen serbest kalır. Süre aşımıyla boş kalan içindekiler saklanmaz.
- CI: Rust `malformed_pdf` ve emülatörde `dev.davidv.translator.security` paketi (`MalformedPdfTest`) artık koşar.
- Kabul edilen sınırlar (DECISIONS): 1:15'ten uzun sayfa gerilmiş çizilir; sayfa boyutları her açılışta yeniden okunur (veritabanında saklamak şema değişikliği ister).

### Task 17 bekleyen bulgular
- Çökme koruması artık yerel çağrının gerçek süresini izler. İşaret, çağrıyı yapan işçi iş parçacığında konur ve çağrı dönünce kalkar. Süresi aşan ya da okuyucu kapandığı için bırakılan çağrı sürerken işaret yerinde kalır; MuPDF sonradan çökerse kitap kendiliğinden açılmaz.
- Çökme olmayan süreç ölümleri sayılmaz (API 30+): arka planda bellek için kapatma, zorla durdurma, uygulama güncellemesi. Önceki sürecin çıkış kaydı (`ApplicationExitInfo`) okunur; çökme, ANR ya da ekrandayken bellek için kapatma sayılır. API 23–29'da kayıt yok; eski davranış sürer (temkinli).
- Testler (Mac, Robolectric): `LastExitTest` 9, `OpenGuardTest` 17, `TimeLimitedBookEngineTest` 19 geçti. `library.*` 1414/1414. Kırmızı: süre aşımı sonrası bayrak `null` (eski kod), yeni testler önce derlenmedi.
- Bekliyor: emülatörde gerçek yerel çökme turu, Tab A9.

### Task 17 bekleyen bulgular, tur 2
- Gerçek çökmenin işareti artık sonraki bir arka plan sürecinin olağan kapanışıyla silinmez. Karar, işareti yazan sürecin kendi çıkış kaydından verilir (pid ve başlangıç zamanı ile). Her süreç işaretlerini kendi anahtarına yazar; sonraki süreç onları ezemez.
- Ekran kapalıyken sesli okuma (ön plan hizmeti) ya da çoklu pencerede görünürken bellek için kapatma çökme sayılır.
- Testler (Mac, Robolectric): `LastExitTest` 17, `OpenGuardTest` 27 geçti; `ReaderViewModelTest` 21, `LibraryViewModelTest` 10, `TimeLimitedBookEngineTest` 19 geçti. `library.*` 1443/1443. Kırmızı (eski kod): A çöktü + B olağan kapandı → `NOT_A_CRASH`; ön plan hizmetinde bellek için kapatma → `NOT_A_CRASH`.
- Bekliyor: emülatörde gerçek yerel çökme turu, Tab A9.

## 2026-12-25 — Osmanlıca O2 Task 11: sözlük paket biçimi (Mac birim; cihaz değil)
- `ota::lexicon`: `ota_lex_v1` paketini yazar ve açar. Dosyalar: `records.bin` (OTAR başlığı, konum dizini, uzunluk önekli kayıt), `forms.fst`, `phrases.fst`, `suffixes.tsv`, `manifest.json` (her dosyanın boyutu ve SHA-256'sı).
- Okuyucu: bilinmeyen ana sürümü reddeder (`PackVersion`). Her özeti, uzunluğu ve FST değerini denetler. Ara sürümün kayıt sonuna eklediği alanları atlar. Açık bellek tahmini 15 MB'ı geçerse paketi açmaz.
- `ota_lex_build` örneği: TSV girdiden paket dizini ve tekrarlanabilir zip üretir (sabit sıra, 1980-01-01 tarihi, deflate).
- Testler (Mac): `ota::lexicon` 12/12 (önce 12/12 kırmızı); `ota::` 89 geçti / 2 yok sayıldı; varsayılan özelliklerle `ota::lexicon` 12/12; `ota_lex_build` örnek testi 2/2. Clippy kendi kodda temiz (başka dosyalardaki eski uyarılar ayrık). `Cargo.lock` yeni paket 0.
- Zip dışarıdan doğrulandı: `unzip -t` ve Python `zipfile` hatasız.
- Ölçek denemesi (sentetik, gerçek sözlük değil): 30 000 rastgele kayıt, zip 0,68 MB. Açık bellek: ilk turdaki "tahmin 7,2 MB" yanlıştı; sayan ayırıcıyla ölçülen canlı bellek 11,4 MB, açılış tepesi 13,5 MB idi. Düzeltme turu 1 sonrası (aşağıda) aynı pakette ölçüm: tahmin 8,98 MB, canlı 7,44 MB, tepe 9,55 MB. Gerçek sözlük Task 12'de ölçülür.
- CI: `ota_lex_build` örnek testi Rust adımına eklendi. Push yapılmadı.

### Task 11 düzeltme turu 1
- Bellek: okuma listeleri tam kapasiteyle ayrılır (eskiden 1 öğe için 4 yer). Tahmin her yığın bloğunu kapasitesiyle ve 16 bayta yuvarlayarak sayar. 15 MB sınırı artık açılış tepesini de kapsar: çekirdek dosyaların baytları + çözülen kayıtlar. Test sayan bir ayırıcıyla ölçer: canlı ≤ tahmin ≤ canlı × 4/3, tepe ≤ dosyalar + tahmin + 64 KB.
- Kalıplaşmış tamlama en çok 8 kelime (`MAX_PHRASE_WORDS`). Yazıcı uzununu, okuyucu uzun anahtarlı paketi reddeder. Arama FST'yi kelime kelime gezer; maliyet okunan kelimeyle doğrusal.
- Arama anahtarı `pack_key`: sunum biçimleri, izafet hemzesi (ۀ, هٔ → ه), elif üstü/altı hemze (أ, إ, ٱ → ا) ve sağır kef (ڭ → ک) katlanır. Bulunamazsa sonda izafet `ئ` atılır, sonra ک/گ değişimi denenir; tam eşleşme her zaman önce gelir. Gerçek biçim testi: خانهٔ, خانۀ, مجلهٔ احکام, أمر, إيله, كوزل → گوزل, دڭل → دکل, sunum biçimleri.
- Okuma listesi boş kayıt (latin yok, boş latin/modern öğe) yazıcıda ve okuyucuda reddedilir.
- Manifest en çok 64 dosya listeler; lisans ve `langid.bin` parça parça özetlenir, belleğe alınmaz. `langid_sha256()` eklendi: langid okuyucusu (Task 14) dosyayı okurken özeti yeniden denetlemeli.
- `ota_lex_build`: NC/ND ve listede olmayan lisans reddedilir (izinli: kamu malı, CC0, CC-BY, CC-BY-SA). CC-BY lisansında `LICENSES/` dosyası zorunlu. ASCII olmayan zip adlarında UTF-8 bayrağı var.
- Testler (Mac): `ota::lexicon` 17 geçti / 1 yok sayıldı (ölçüm sondası); `ota::` 94 geçti / 3 yok sayıldı; varsayılan özelliklerle `ota::lexicon` 17; `ota_lex_build` örnek testi 5/5. Kasıtlı bozma denemesi (sınır, izafet katlama, latin denetimi, yuvarlama kaldırıldı) 4 testi kırdı. Clippy kendi dosyalarda temiz. Cihaz testi yok.

### Task 11 düzeltme turu 2
- گ ve ک aynı arama anahtarında (`pack_key`). Basılı ك ile yazılmış گل, گون, گور artık gaf okumasını da bulur; kaf başlığı önce gelir. Kayıt hangi harfle yazıldığını `gaf_mask` ile saklar; basılı گ kaf okumasını eler (`fits_gaf`).
- Yeni yedekler: izafet `ی` (دریای, دریاى → دریا), düşmüş medd (ادم → آدم), ة (مادة → ماده). Tamlama da basılı ك ile bulunur (كوزل صنعت).
- `lookup()` eşleşme türünü verir (tam / yedek). Yedek eşleşmede `safe_replace` Task 13'ün denetimine kalır.
- Testler (Mac): `ota::lexicon` 18 geçti / 1 yok sayıldı; `ota::` 95 geçti / 3 yok sayıldı; varsayılan özelliklerle `ota::lexicon` 18; `ota_lex_build` örnek testi 5/5. Kasıtlı bozma (گ katlaması kapatıldı) gerçek biçim testini kırdı. Cihaz testi yok.
- Bekliyor: `sha2`/`flate2` bağımlılık onayı (denetleyici/kullanıcı).

## 2026-12-25 — Osmanlıca O2 Task 12: sözlük üretimi (Mac; cihaz değil; yayın bekliyor)
- `tools/ota/`: `parse_wiktionary.py` (Vikisözlük dökümü → yazım, okunuş, anlam, köken), `parse_redhouse.py` (sayfa OCR JSON'u → Redhouse maddesi), `merge_sources.py` (S5a ayrımı, kaynak önceliği, bayraklar, lisans, `ota_lex_build` girdisi), `suffixes.tsv` (26 ek), `README.md`.
- Testler (Mac): `pytest tools/ota` 55/55 (önce modül yokken toplama hatası); `tools/eval/ota` + `tools/ota` 64 geçti, 1 xfail.
- Üretim: v1 paketi yalnız Vikisözlük. 4 389 kelime kaydı + 904 tamlama; S5a 1 000 başlık (Vikisözlük'ten, pakete girmez). 100 kayıtlık ajan örneğinde okunuş hata oranı %3 (insan doğrulaması yok). Hedef 20 bindi; ulaşılmadı.
- Redhouse 1890: tek sayfa yoklaması 32 maddeden 1 ayrık baş kelime verdi, o da yanlış. Sıfır atış OCR yolu bu sürümde kullanılamaz (DECISIONS).
- Paket `ota_lex_v1.zip` 146 993 bayt, SHA-256 `e2799d00…05a1`, CC-BY-SA-4.0. İki derleme aynı bayt. Yüklenmedi; `pack_digests.json` değişmedi. Kullanıcı onayı bekliyor.
- Bekliyor: Release onayı; `langid.bin` (Task 14) pakete girince yeni özet; S5a ölçümü (Task 13).
- Düzeltme turu 1 (Mac; cihaz değil): kapalı sınıf listesi (`closed_class.tsv`, 44 satır) Vikisözlük'ün önüne geçer (بو artık "bu", ده "de/da", و "ve"). Harf adları paketten çıktı. Vikisözlük anlamı gösterilir, yerine konmaz: `safe_replace` 3 408 → 33 (hepsi kapalı sınıf). Her okunuş kendi anlamıyla ayrı kayıt; `{{ota-eylem|baş=…|gelmek}}` "baş" okuma hatası düzeldi. S5a kelimesi geçen 130 tamlama da çıktı; S5a yeniden seçildi (1 000 anahtar). Python ve Rust anahtar katlaması ortak vektörle sınanır (`pack_keys.tsv`).
- `verified` yalnız kaynağın editör yazısı olduğunu gösterir; metne karşı denetim değildir. "Doğrulanmamış 0" bir ölçüm değildi.
- Testler: `pytest tools/ota` 77/77 (aynı testler eski kodla 22 kırmızı); Rust `ota::lexicon` 19 geçti / 1 yok sayıldı (`pack_key_matches_shared_tsv` dahil).
- Örnek: son derlemeden 256 kayıt (%5), ajan okuması, insan doğrulaması yok. Okunuş ve anlam hatası birlikte 9/256 = %3,5 (şüpheliler dahil %5,1).
- Sıklık ağırlıklı ölçüm (5 doğru metin sayfası, insan doğrulaması yok, yalnız tam anahtar): kelime kapsamı 131/397 = %33,0. Kapsanan kelimede okunuş hatası %19,1, anlamla birlikte %21,4. %10 sınırının üstünde; hatanın çoğu iki kelime: ماده "mâde" (madde), علی "illî" (alâ). Sık 39 kelimelik listede doğru okunuş 19, yanlış 4, yok 16 (devlet, millet, kanun, hâl, zât, mal dahil).
- Paket `ota_lex_v1.zip` 140 571 bayt, SHA-256 `f0d68670…3813`. Yüklenmedi. Öneri: eşsesli sık kelimeler ayrı bir metnin sıklık listesiyle düzeltilmeden yayınlanmasın (DECISIONS).
- Düzeltme turu 2 (Mac; cihaz değil): paket lisansı listelenen kaynakların en sıkı lisansıdır; kendi verimiz CC-BY-SA olduğu için her paket CC-BY-SA-4.0. Okunuşlarda `&#39;` çözüldü, bilimsel harfler katlandı, yapay hece tiresi silindi. Vikisözlük'ün "kaynaksız" işaretli maddeleri doğrulanmamış sayılır (yayın paketinde madde 5 312'nin 3 783'ü, tamlama 900'ün 659'u; toplam 6 212'nin 4 442'si, %71,5). Kapalı sınıf kelimesi sözlüğün farklı okunuşunu ikinci kayıt olarak taşır (او ev); گه "geh" artık که "ki" değil. Adlar büyük harfle kalır (Beyrut, Araplar).
- Testler: `pytest tools/ota` 106/106 (aynı testler eski kodla 30 kırmızı); `tools/ota` + `tools/eval/ota` 133 geçti, 1 atlandı, 1 xfail.
- Ölçüm iki satır (5 doğru metin sayfası, insan doğrulaması yok): kapalı sınıf 66 kelime, hata 0 (iyimser: liste aynı turda yazıldı). Vikisözlük 65 kelime: okunuş hatası %38,5, anlamla %43,1. Önceki %19,1 iki kaynağı karıştırıyordu. Yayın kapısı Vikisözlük oranıyla: geçmedi.
- İki derleme: ölçüm paketi S5a'sız (`09157fe6…05e3ed`, 141 367 bayt), yayın paketi S5a dahil (`b0eaa15e…3cd9`, 168 493 bayt). Yüklenmedi. Hangisinin yayınlanacağı ve yükleme kullanıcı kararı (`release-pending.md`).

## 2026-12-25 — Tarama Task 15: el yazısı değerlendirme aracı (Mac; cihaz değil)
- `tools/eval/htr/make_synth.py` + `texts_pd_tr.txt` (kamu malı) + `models.sha256`; `examples/htr_eval.rs` (`scan-eval`); CI işi `htr-smoke`.
- Testler: `htr_eval` örnek testleri 9/9 (yeni 4 + ortak metrik 5); mutasyon (ters karışıklık sayımı kapatıldı) testi kırdı. `pytest tools/eval/htr` 3/3 (yazı tipleri testte fontTools ile üretilir; ağ yok).
- Ölçüm (Mac, sentetik, yük altında, `--seed 11` setinin ilk 60 sayfası, manifest köşeleriyle, label "synthetic"): v5 CER 0,066 / WER 0,308 / kalibrasyon 0,862; v6 small CER 0,062 / WER 0,307 / kalibrasyon 0,842. %95 doğruluğa ulaşan Ok eşiği yok; varsayılan eşikler değişmedi (DECISIONS). İlk ölçüm, yarıda kesilmiş manifestsiz setten geldiği için geçersiz sayıldı ve yenilendi.
- Düzeltme turu 1: CI model indirmesi ve yazı tipi indirmesi SSL/TLS hatalarını bekleyerek yeniden dener; takılan indirme süre sınırıyla düşer. Üretici seti yalnız manifest yazılınca yerine koyar; `htr_eval` manifestsiz seti reddeder (`--allow-unlabelled` hariç), bozuk gt sayfasını tek sayfa hatası sayar. `pytest tools/eval/htr` 5/5; `htr_eval` testleri 9/9; manifestsiz set reddi ve bozuk UTF-8 gt (1 başarısız sayfa, koşu sürer, `.work` silinir) elle denendi.
- Park edilen bulgu düzeltmesi (3fccf71d): yazı tipi indirmesinin süre sınırı yavaş damlayan ve takılan sunucuyu artık gerçekten keser. Her okuma tek soket okumasıdır (`read1`), soket süresi sınıra kalan süredir. Önceki turdaki "damlayan sunucu süre sınırıyla durur" iddiası yanlıştı: test okuyucuyu taklit ediyordu; gerçek sunucuyla 3 s sınır 41,6 s sürdü. Yeni testler yerel soketle (1 bayt/0,2 s damlama, başlıktan sonra takılma; 1 s sınır, < 2,5 s'de `TimeoutError`). `pytest tools/eval/htr` 11/11. Kırmızı kanıt: damlama testi düzeltmeden önce ~8 s'de (sunucu kapanınca) düştü.
- Ölçüm durumu: tam 500 sayfa ölçüldü (v5 ve v6 small, `--tune`, 0 başarısız). v5: CER 0,064, WER 0,298, kalibrasyon 0,864; v6 small: CER 0,059, WER 0,288, kalibrasyon 0,848. Ok 0,80 kalır; Okunamaz 0,45 → 0,43 (65c035eb; `scan::` 143/0). Yeni varsayılanla Okunamaz oranı 0,043 → 0,034. Ayrıntı DECISIONS Task 15 (5a).
- Bekliyor: CI `htr-smoke` ilk koşusu ve süresi (push sonrası; 60 dk'ya yaklaşırsa `--limit`). Cihazda gerçek el yazısıyla kullanıcı testi.

## 2026-12-25 — M5–M7 Task 18: bileşen, izin, günlük ve ağ envanteri (birim + emülatör kanıtı; Tab A9 bekliyor)
- Testler: `security/ManifestInventoryTest` (Robolectric, 4 test), `security/LogScanTest` (2), `security/NetworkCallInventoryTest` (1). İlk koşu KIRMIZI 3/7: `FLASHLIGHT` belgesiz, asistan oturum hizmeti izinsiz dışa açık, 14 release günlük satırı URI/dosya adı/metin yazıyor. Düzeltme sonrası 7/7 YEŞİL; `PackDigestTableTest` 4/4, `PackDigestsTest` 6/6. Ters deneme: geçici bir dosyaya envanterde olmayan `URL(...).openConnection()` ve `$fileName` günlüğü eklendi → 2 test kırmızı; dosya silindi.
- Değişiklik: manifestten `FLASHLIGHT` kaldırıldı; `TranslatorVoiceInteractionSessionService` artık `BIND_VOICE_INTERACTION` ister; 13 günlük satırından URI, dosya adı, menü başlığı ve metin çıkarıldı. Tablolar DECISIONS'ta.
- dfki: aynadaki `.mnn` ve `.onnx.json` boyut + md5 + SHA-256 ile `pack_digests.json` ile aynı; tablo değişmedi. Fark yalnız Hugging Face kaynağında (DECISIONS).
- Emülatör (5560, debug): asistan oturumu açıldı (ekran `~/OkumaHane-ekranlar/m5-m7/18-guvenlik/01-asistan-oturumu.png`); ağ turu 13,5 dk okuma + anlatım ve 2,5 dk kamera, UID bayt farkı 0.
- İkinci düzeltme turu: 4 release günlük yolu daha kapatıldı (bütün `TranslatorMessage`, tarayıcı konsolu ve betik adresi, sözlük sözcüğü ve sonucu, kırpılmış görsel URI'si). Paylaşılan akış yalnız `content://` kabul eder. `BootReceiver` başka eylemde bir şey yapmaz. Kanıt: `security.*` 11/11, `BootReceiverTest` 2/2, `SendIntentStreamTest` 2/2, `SharedTextTest` 5/5; ktlint 0.
- Bekliyor: Tab A9 release ile 30 dk ağ turu; gerçek cihazda ışık düğmesi; Osmanlıca sözlük ve sözcük listesi paketlerinin özet tablosuna eklenmesi (kendi görevlerinde); `UserError.PACK_DIGEST_MISMATCH` eşlemesi (Task 12).

## 2026-12-25 — M5–M7 Task 4: pano, paylaşım ve uzun metin (birim + emülatör; Tab A9 bekliyor)
- Yeni testler: `ClipboardShareInstrumentedTest` (7) ve `LongProcessTextTest` (Robolectric, 6).
- Bulgu ve düzeltme 1: 4 000 karakterden uzun çeviri tek seçilebilir TextView'de bütün olarak diziliyordu. 50 000 karakterlik PROCESS_TEXT'te ana iş parçacığı `DynamicLayout.reflow` içinde tutuldu. Çeviri artık en çok 2 000 karakterlik parçalar halinde tembel listede gösterilir (`OutputChunks.kt`, `TranslationField`).
- Bulgu ve düzeltme 2: giriş alanı her yeniden çizimde ipucunu yeniden yazıyordu; bu 50 000 karakteri baştan diziyordu. İpucu yalnız değişince yazılır (`StyledTextField`).
- Kırmızı kanıt: `LongProcessTextTest` eski alanla 1 view içinde 50 004 karakter; giriş testi yeni `DynamicLayout`. Emülatörde uzun metin testi eski kodla 191 ms metin dizilimi yakaladı.
- Yeşil kanıt: `LongProcessTextTest` 6/6; tam birim paketi 1557/1557 (ilk düzeltmede). emulator-5560 (emülatör, cihaz değil): `ClipboardShareInstrumentedTest` 7/7; uzun metinde açılıştan sonra 100 ms üstü ana iş parçacığı beklemesi 0; çeviri 11,5 s (es→tr, ana bilgisayar yükü ~30).
- Bilgi: model 913 cümlede iki sayıyı bozdu (201 → 2011, 913 → 911); parça kaybı yok.
- Tur (`~/OkumaHane-ekranlar/m5-m7/04-pano/`, tablet yatay, yazı 1,3, Türkçe arayüz): çevir, kopyala, temizle, yapıştır; okuyucuda uzun bas → Kopyala/Paylaş, paylaşım sayfası cümleyi gösterdi; 50 000 karakter açılır pencerede çevrildi.
- Tur eksik: telefon dikey turu yapılamadı; ana bilgisayar yükü 60–200 arasında, emülatörde sistem süreci yanıt vermedi ve yeniden başladı.
- Commit'ler: b189ee4c, ad4c71de, 5dcc7c85. Push yok.

### Task 4 düzeltme turu 1 (birim + emülatör; Tab A9 bekliyor)
- Uzun giriş: dışarıdan gelen 4 000+ karakter, okur düzenleyene kadar salt okunur parçalarla gösterilir (`LongInputPreview`). Kart başlığında kalem simgesi, listenin başında "Metni düzenle" düğmesi. Açılışta ve döndürmede 50 000 karakterlik EditText dizilmez.
- Parça kesimi: vekil çifti ve birleşen işaret bölünmez; boşluksuz yazıda 。！？ kesim noktası; ilk yarıdaki satır sonu küçük parça bırakmaz.
- Erişilebilirlik ve seçim: parçalar içerik açıklaması taşımaz (TalkBack metni okur); yeni seçim önceki parçadaki seçimi kaldırır.
- Kırmızı kanıt: `LongProcessTextTest` 4/12 kırmızı (surrogate, satır sonu, açıklama, seçim) ve CJK testi ayrıca kırmızı; enstrümantasyon testi eski giriş alanıyla "views holding the whole text [50030]" ile kırmızı.
- Yeşil kanıt: `LongProcessTextTest` 12/12; emulator-5560 (emülatör, cihaz değil) uzun metin testi açılış + çeviri + döndürme ile yeşil (son koşu: açılış 2,9 s, döndürme 1,8 s; metin diziliminde 100 ms üstü bekleme 0; eksik numara 2/913).
- Bilgi: yüklü ana bilgisayarda (yük 20–120) açılış ve döndürmede 0,8–2,4 s ana iş parçacığı beklemeleri görüldü; örneklerin çoğu metin diziliminde değil. Biri 2 000 karakterlik parçanın dizilimindeydi. Gerçek süre Tab A9'da ölçülecek.
- Tur (`~/OkumaHane-ekranlar/m5-m7/04-pano/duzeltme-1/`, yazı 1,3, Türkçe): tablet yatay ve dikey, telefon dikey ve yatay. Uzun girişte kalem simgesi her ekranda görünür; düğme kısa açılır pencerede kaydırma dışında kalır. Simgeye dokununca düzenleme alanı açılır. Geçersiz ANR ekranı `14-gecersiz-anr-...` adını aldı.

## 2026-12-25 M7.4 Lisans envanteri ve Lisanslar ekranı (Task 19)
- Commit'ler: 412702ac, 999415fd, 320efe74. Ayarlar > Hakkında > Lisanslar; 38 bileşen, lisans metinleri APK asset'i (ağsız). `docs/THIRD_PARTY.md` aynı envanter. Room değişikliği yok.
- Kırmızı → yeşil: `LicenseIndexTest` 5/7 kırmızı (asset yok) → 7/7 yeşil. Ayrık çalışma ağacında licenses + security + ui birim testleri 64/64 ve `detektHardcodedStrings` yeşil; ktlint 0.
- Enstrümantasyon emulator-5560 (emülatör, cihaz değil): `LicensesScreenTest` 2/2 (`opensFromSettingsShowsTurkishTitlesAndText`, `worksOffline` uçak modunda).
- Tur `~/OkumaHane-ekranlar/m5-m7/19-lisanslar/`, uçak modu, Türkçe: tablet yatay (iki bölme), tablet dikey, telefon dikey yazı 1,3. Bulunan iki hata kapatıldı (320efe74): doğrulanamayan satırda "Lisans doğrulanamadı" iki kez yazıyordu; açıklama metinleri telefonda satır ortasında kırılıyordu.
- Doğrulanamayan 5 bileşen (tarkka, mucab-data, docaligner-weights, other-voices, ocr-finetunes) kullanıcıya soruldu; DECISIONS'ta. hunspell-tr lisansı MPL-2.0 çıktı (plan MIT diyordu).
- Bekliyor: Tab A9'da Lisanslar ekranı turu.
- Düzeltme turu 1 (14 bulgu): crate başına lisans dosyaları ve gömülü C/C++ kodu (zstd, FreeType, MNN 3rd_party, slimt/ruy/cpuinfo/sentencepiece/protobuf-lite) `rust-crates.txt`'te; betik libmodel_converter.so kökünü de tarar (333 crate); libc++_shared.so satırı (`llvm-libcxx`); slimt GPL-2.0-or-later (COPYRIGHT asset'i); kaynak bağlantısı çatal deposu; doğrulanamayan satırda lisans alanı boş, durum yalnız `verified`'dan; notlar en+tr; okunamayan asset günlüğe yazılır ve hata satırı gösterir; FreeType kredi satırı yılıyla. `LicenseIndexTest` yeni 4 testle 11 test: eski asset'lerle 6/11 kırmızı → 11/11 yeşil; security 11/11; `detektHardcodedStrings` yeşil; ktlint 0. `LicensesScreenTest` 3/3 emulator-5560 (4 ardışık koşu yeşil; ilk koşuda büyük metin bölmesi hazır olmadan kaydırma → bekleme eklendi). Tur `19-lisanslar/duzeltme-1/` İngilizce tablet yatay: İngilizce notlar, tek durum satırı, slimt COPYRIGHT, crate listesi.
- Yayın engelleyici (DECISIONS): Tarkka lisanssız; APK'nın kaynak commit'i çatal deposunda herkese açık ve etiketli olmalı (push kullanıcı izniyle).
- Düzeltme turu 2 (10 bulgu): AAR yerel kütüphaneleri envanterde (`libjnidispatch.so` → jna, libffi MIT bildirimi `jna.txt`'te; `libimage_processing_util_jni.so` → androidx + libyuv; `libandroidx.graphics.path.so` → androidx); `LicenseIndexTest` çalışma zamanı AAR'larının `jni/` girdilerini Gradle önbelleğinden okur. `rust-crates` notu tarkka istisnasıyla başlar (test). okumahane notu bugünkü durumu söyler. `worksOffline` diğer sesler bölmesinin açıldığını doğrular; eksik index.json için Robolectric testi. Gelişmiş ekleri yorumu düzeltildi (DECISIONS). Room değişikliği yok.
- Düzeltme turu 2 kanıtı: commit c335643d. `LicenseIndexTest` + `LicensesScreenLoadTest` eski envanterle 2 kırmızı (AAR kütüphaneleri, tarkka notu) → licenses + security 24/24 yeşil, `detektHardcodedStrings` yeşil, ktlint 0. emulator-5560 (emülatör) `LicensesScreenTest` 3/3. Türkçe tur telefon dikey: JNA ayrıntısı ve libffi bildirimi, Lisanslar listesi (`~/OkumaHane-ekranlar/m5-m7/19-lisanslar/duzeltme-2/`).
- Düzeltme turu 3 (7 küçük bulgu): `rust-crates` etiketi tüm crate lisanslarını adlandırır (yeni test: eski etiketle kırmızı, 6 eksik kimlik → yeşil); Vikisözlük etiketi "CC-BY-SA-4.0 (GFDL ile çift lisanslı; CC BY-SA seçeneği kullanılır)"; lisans metni IO iş parçacığında okunur, bölmede yükleniyor göstergesi; Asistan > Yönet rol isteğinden önce bileşenleri eşzamanlı açar; DECISIONS önbellek kökü metni koda uyduruldu, eski önbellek sürümlerinin bilerek okunduğu yazıldı. licenses + security + AdvancedComponents 30/30 yeşil, ktlint 0. emulator-5560: `LicensesScreenTest` 3/3, `SettingsAdvancedInstrumentedTest` 3/3. Türkçe tablet yatay tur (iki bölme, 1340×800): crate etiketi ve Vikisözlük ayrıntısı (`~/OkumaHane-ekranlar/m5-m7/19-lisanslar/duzeltme-3/`). Room değişikliği yok.
- Bekliyor (açık): Tab A9 turu (gerçek cihazda crate listesi açılış süresi dahil).

## 2026-12-25 — Osmanlıca O2 Task 13: Latin aktarım motoru (Mac birim + Mac ölçüm; cihaz değil)
- `ota/translit.rs` + `ota/engine.rs`: uniffi `OtaEngine` (`open`, `set_user_lexicon`, `set_placeholder`, `sentence`, `lexicon_version`, `hit_rate`). Katmanlar: kullanıcı → tamlama → sözlük → kök + ek → harf kuralı; izafet ikizi × 0,6; sayı ve Arap noktalaması Latin'e; Arapça/Farsça alıntı olduğu gibi; okunamayan kelimeye aday yok, yer tutucu. `modern = latin` (Task 16 doldurur).
- Testler: `ota::translit` 21 (ilk koşuda 18/18 kırmızı, `todo!`), `ota::` 117 geçti / 3 yok sayıldı; `ota_eval` örneği 25/25; clippy kendi kodunda temiz; `Cargo.lock` `+name` 0.
- `ota_eval --mode translit` (kelime listesi) ve `--mode e2e` (görüntü → şerit yolu → Latin) eklendi; `--limit N`.
- Ölçüm (Mac, ölçüldü):

  | Set | Paket | Boyut | Hatalı OK | CER | CER (katlamalı) | OK / CHECK / GUESS | Kapsam | Etiket |
  |---|---|---|---|---|---|---|---|---|
  | S5a | ölçüm paketi (S5a'sız) | 1 021 kelime | 1/2 (%50); tüm kelimelerin %0,10'u | 0,412 | 0,301 | %0,2 / %3,1 / %96,7 | %3,3 | CC BY-SA, insan doğrulaması yok |
  | S2 Akis uçtan uca | yayın adayı | 298 satır | — | 0,680 | 0,667 | belirteç (noktalama ve sayı dahil) %5,9 / %31,8 / %62,3 | %22,2 belirteç | Apache-2.0; `arabic-v5`; 43 ms/satır |

- S5a kapısı (hatalı OK ≤ %5) geçmedi; katlamalı CER hedefi (≤ %8) tutmadı. S5a kelimeleri ölçüm paketinde yok, OK yalnız ek çözümlemesinden gelebilir. Hata ayıklamayla üç ek kuralı düzeltildi (tek harfli ek OK değil, zamir n iyelik ister, basılı گ ek kefi değil): hatalı OK 9/14 → 1/2. Kalan hata ek tablosunda fiil eki olmamasından (DECISIONS).
- Bekliyor: Kotlin tarafı (Task 15/17), fiil ekleri (Task 12 verisi), gerçek metinde Latin doğru metinli hatalı OK ölçümü, cihazda ölçüm.
- Düzeltme turu 1 (Mac birim + Mac ölçüm; cihaz değil): kanıtsız kayıt (frekans 0, kapalı sınıf değil) ve büyük harfli okunuş OK vermez; iki ünsüzlü Arapça/Farsça köke dar ünlü (şehirde); kapalı sınıf eki önceki kelimenin ünlüsünü alır (kitap da, göre dir); kısa Arapça kaide alıntı (CHECK); aday listesi 4'e kesildikten sonra düzeltme; yön denetim karakterleri ve harfsiz işaretler belirteç değil; uzun girdide doğrusal maliyet. Kapalı sınıf listesi 44 → 70 satır. Testler: `ota::translit` 29 (yeni 8 testin 8'i ilk koşuda kırmızı; ek-fiil sırası mutasyonla kırmızı), `ota::` 125 geçti / 3 yok sayıldı, `ota_eval` 26/26, `pytest tools/ota` 106/106, clippy kendi kodunda temiz.
- Ölçüm (Mac, ölçüldü; yeni paketler, yüklenmedi):

  | Set | Paket | Boyut | Hatalı OK | CER | CER (katlamalı) | OK / CHECK / GUESS | Kapsam | Etiket |
  |---|---|---|---|---|---|---|---|---|
  | S5a (yeni çekiliş, eskiyle 236 ortak) | ölçüm paketi `8609b7e7…2081` | 1 016 kelime | OK kelime yok | 0,405 | 0,295 | %0 / %4,1 / %95,9 | %4,1 | CC BY-SA, insan doğrulaması yok |
  | S2 Akis uçtan uca | yayın adayı `662665df…1388` | 298 satır | — | 0,682 | 0,669 | kelime %2,9 / %33,1 / %63,9 | sözlük %16,2 + ek %7,2 belirteç | Apache-2.0; `arabic-v5`; 302 ms/satır (host yükü ~80) |

- S5a kapısı geçmedi (OK kelime yok); kapının yeniden tanımı kullanıcı/denetleyici kararı bekliyor (DECISIONS).
- Düzeltme turu 2 (Mac birim + Mac ölçüm; cihaz değil): kök sonu ünsüz kümesinde ünlü yalnız Türkçenin bozduğu kümelere (şehirde, bahis), tutulan kümede yok (tahtlar, aşkta, dostlar), ikiz ünsüz tek (fenler, redde); kanıtsız ya da parça sayısı tutmayan tamlama CHECK; alıntı kelimesi en iyi CHECK, Türkçe kelimeli satır alıntı sayılmaz ("الحاصل مسئله حل اولندی", "فی الحقیقه بویله" okunur; "لا ضرر و لا ضرار" alıntı); و iki Türkçe olmayan kelime arasında CHECK + "u/ü"; ایله "ile/eyle", satır sonunda CHECK; bitişik ek-fiil در ek tablosunda (asıldır, değildir); ek vokali kullanıcı düzeltmesine uyar; `ota_eval e2e` alıntı satırı sayar. Testler: `ota::translit` 38 (eski motorda 9 kırmızı: 8 yeni test + alıntı testi; ek-fiil testi veriyle geçer), `ota::` 134 geçti / 3 yok sayıldı, `ota_eval` 26/26, `pytest tools/ota` 106/106, clippy kendi kodunda temiz.
- Ölçüm (Mac, ölçüldü; yeni paketler `0384fe9f…4ba5` / `0e3d216a…2546`, yüklenmedi): S5a 1 016 kelime, OK yok, CER 0,405 / katlamalı 0,295 (değişmedi); S2 298 öğe, CER 0,679 / katlamalı 0,667, kelime OK %2,7 / CHECK %33,6 / GUESS %63,7, alıntı satırı 2/237. Etiket: insan doğrulaması yok.
- S5a kapısı hâlâ açık (kullanıcı kararı bekliyor).

## 2026-12-25 — Osmanlıca O2 Task 14: n-gram dil modeli `langid.bin` (Mac birim + Mac ölçüm; cihaz değil; yayın bekliyor)
- `ota/langid.rs`: `LangId` (`open`, `from_bytes`, `to_bytes`, `classify` → sınıf + n-gram başına fark), `LangIdTrainer`. Biçim spec 19.5 (`OTAI`, 4 sınıf, `f32` önsel, FNV-1a 2^16 kova, `i8` log olasılık; ölçek manifest'te `langid.scale`). `Lexicon::open` modeli özeti denetlenmiş baytlardan okur.
- `ota/detect.rs`: `detect_with_model` (düzey 3) ve `classify_sentence_with_model`. Kural kararı durur; model yalnız `Undecided` metne ve yalnız ـده/ـدن ekine dayanan Osmanlıca etiketine bakar, eşik n-gram başına 0,1 nat. `OtaEngine`: `detect`, `quote_kind`, `has_language_model`; aktarım kararsız cümlede modeli kullanır.
- Araç: `ota_langid_build` (eğitim + `--measure`), `merge_sources.py --langid --langid-sources` (model, ölçek ve eğitim kaynakları pakete). `tools/ota/README.md` adımı eklendi.
- Testler (Mac): `ota::` 146 geçti / 4 yok sayıldı (yeni: `langid_round_trip`, `langid_rejects_bad_magic`, `fuzz_langid_never_panics`, `langid_open_checks_manifest_digest_and_scale`, `undecided_rule_falls_back_to_model`, `rule_decision_not_overridden_by_model`, `undecided_sentence_uses_model`, `decided_sentence_not_overridden_by_model`, `ottoman_label_from_case_endings_only_is_checked_by_model`, sözlük `langid_needs_its_scale_and_a_valid_body`). Önce kırmızı: koçanlı sürümde 3 test, ek kuralı kapatınca 1 test. Yok sayılan kabul testi `acceptance_set_gets_expected_labels` gerçek paketle (`OKUMAHANE_OTA_LEX`) geçti: 13/13 satır beklenen etiketi aldı (`fa-unlisted-de-nozwnj` ve `fa-university-nozwnj` dahil). `ota_eval` 26/26, `ota_lex_build` 5/5, `pytest tools/ota` 108/108. Clippy kendi dosyalarda temiz; `Cargo.lock` yeni paket 0.
- Ölçüm (Mac, ölçüldü; yalnız yerel metin; eğitim/geliştirme/test sayfa düzeyinde ayrık; insan doğrulaması yok). Test: fa/ar/ur Vikipedi 2026-12 dökümünün orta bölümündeki maddeler (eğitimde olmayan sayfalar, kalıp taslaklar yinelenme süzgeciyle ayıklandı), Osmanlıca S1 (60 kelimelik pencereler ve satırlar), S3'ün 5 Arap harfli doğru metin sayfası, İntibâh/Mecelle/Rübâb IA OCR katmanının tek sayfaları (her 10'da biri). Kural tek başına → kural + model:

  | Set | Satır | Doğru | Kararsız | Yanlış |
  |---|---|---|---|---|
  | Paragraf, tümü | 4 171 | %86,6 → %99,4 | %13,0 → %0,2 | %0,4 → %0,4 |
  | Paragraf Farsça | 1 400 | %69,4 → %98,9 | %29,9 → %0,4 | %0,7 → %0,6 |
  | Paragraf Arapça | 1 201 | %97,3 → %100 | %2,7 → %0 | %0 → %0 |
  | Paragraf Urduca | 1 361 | %97,1 → %99,6 | %2,6 → %0,1 | %0,3 → %0,3 |
  | Paragraf Osmanlıca (S1 59, S3 5, IA 145) | 209 | %71,8 → %98,1 | %26,3 → %0 | %1,9 → %1,9 |
  | Tek satır, tümü | 7 436 | %15,9 → %96,7 | %84,0 → %2,6 | %0,1 → %0,7 |
  | Tek satır Osmanlıca (S1 523, S3 49, IA 534) | 1 106 | %0 → %94,6 | %99,9 → %4,4 | %0,1 → %1,0 |
  | — S1 (eğitimde olmayan metin) | 523 | %0 → %90,6 | → %7,8 (41) | → %1,5 (8) |
  | — S3 (eğitimde olmayan sayfalar) | 49 | %0 → %98,0 | → %2,0 | → %0 |
  | — IA tek sayfalar (çift sayfaları eğitimdeydi: aynı kitap, aynı OCR, aynı adlar) | 534 | %0 → %98,1 | → %1,3 | → %0,6 |

  Osmanlıca satırların yarısı (IA) eğitimdeki kitaplardan gelir; %94,6 görülmemiş kitaptaki doğruluğu göstermez. Görülmemiş metin için S1 (%90,6) ve S3 (%98,0, 49 satır) sayıları geçerlidir.

  Kalan paragraf hataları kural kararlarıdır (IA OCR katmanında Arapça/Urduca çıkan 4 Osmanlıca sayfa, Arapça çıkan 9 Farsça madde); model kural kararını ezmez. Paragraf hedefi (≥ %95) tutuldu.
- Alıntı (cümle) yoklaması, aynı test satırları: Osmanlıca satırda alıntı 0 → 4 / 1 106; Farsça satırda alıntı %62,7 → %83,2 (ilk 1 000); Arapça satırda %25,5 → %87,5 (ilk 1 000). S2 Akis uçtan uca (298 öğe, 237 satır) modelli ve modelsiz pakette aynı: CER 0,679 / katlamalı 0,667, alıntı satırı 2.
- Paket (yüklenmedi): `ota_lex_v1.zip` 317 599 bayt, SHA-256 `57eed38c9469ad1052edfdb30ca56034c20e9bcd841133ee870305c39541b39f`, iki derleme aynı bayt, `unzip -t` temiz, açık bellek tahmini 2,04 MB. `langid.bin` 262 169 bayt, `ad53e094…a4d5`. Önceki aday `0384fe9f…4ba5` geçersiz; aynı girdiyle yeniden derlenince bayt bayt aynı çıktı (girdi doğrulandı).
- Bekliyor: Kotlin tarafı `OtaEngine.detect` tüketimi (Task 15/17), Task 10 Step 6 algılama ölçümünün PDF metin katmanlı tam kitap turu, cihazda ölçüm, yayın onayı.

### Task 14 düzeltme turu 1 (Mac birim + Mac ölçüm; cihaz değil; yayın bekliyor)
- Alıntı yolu ayrı ölçüldü ve sıkılaştı. Alıntı aktarılmaz, olduğu gibi kopyalanır; yanlış alıntı Osmanlıca metni Latin katmandan sessizce saklar. Yeni kural: model kararsız cümleyi yalnız en az 2 Arapça/Farsça ipucu kelimesi ve n-gram başına en az 0,2 nat farkla alıntı yapar; tek ipuçlu cümle yalnız Farsça ve en az 0,3 farkla. Tek ipucu hiçbir zaman Arapça model alıntısı olmaz (tek ipucunun Farsça olması şartı düzeltme turu 2'de geldi). Belge etiketi eşiği (0,1) değişmedi.
- Ölçüm (`ota_langid_build --measure` artık alıntı yolunu da sayar; Mac, yerel metin, insan doğrulaması yok). Eşikler bu test satırları ve IA satırları üzerinde seçildi; geliştirme setinde Osmanlıca yanlış alıntı yoktu. Bu yüzden sayılar bağımsız değildir:

  | Set | Kural | Eski model kuralı (1 ipucu, 0,1) | Yeni kural |
  |---|---|---|---|
  | Test satırları, Osmanlıca → alıntı | 0 / 1 106 | 4 | 1 (S1 Sened 1808, 2 ipucu, fark 0,33) |
  | IA tek sayfa satırları (≥ 3 kelime), Osmanlıca → alıntı | 13 / 10 946 (kural alıntısı) | +25 | +5 (3 kelimelik OCR parçaları) |
  | Farsça satırda Farsça alıntı | 1 538 / 2 391 (%64,3) | 2 013 (%84,2) | 1 884 (%78,8) |
  | Arapça satırda Arapça alıntı | 458 / 1 912 (%24,0) | 1 626 (%85,0) | 1 560 (%81,6) |

  Kitap başına (IA, model alıntısı): İntibâh 1 / 4 117, Mecelle 3 / 5 259, Rübâb 1 / 1 570. Kabul setinin 4 alıntı satırı ve 13 etiket satırı gerçek paketle beklenen sonucu verdi.
- Kabul setine 4 alıntı satırı eklendi (`quote:None`): علی الخصوص …, فی الحقیقه …, شیخ الاسلام و مفتی الانام (2 Arapça ipucu, fark 0,12–0,18) ve S1 satırı نظام دین ودولتی … (1 ipucu). Gerçek paketle 13 etiket + 4 alıntı satırı beklenen sonucu verdi.
- Paket açılışı: `langid.bin` bilinmeyen ana sürümdeyse (özeti tutuyorsa) model atlanır, paket kurallarla açılır; bozuk gövde ya da ölçek paketi yine reddeder.
- `merge_sources.py`: `--langid` ve `--langid-sources` birlikte verilmezse durur; sözlüğün kullanmadığı katalog kimliğini taşıyan eğitim kaydı, eğitim kaydının kendi başlığıyla listelenir.
- Kaynak kayıtları tarihli döküm adresleriyle (`fawiki/20261201/…`); Vikipedi özetinin yalnız ilk 31 457 280 baytı, Vikikaynak özetinin bütün dosyayı, IA özetinin PDF dosyasını kapsadığı başlıkta yazılı. Tarihli dosyalar `latest` ile aynı boyut ve tarihte; ilk 1 MB özetleri yerel parçalarla eşleşti.
- Testler (Mac): `ota::` 155 geçti / 5 yok sayıldı (ortak ağaçta; başka şeridin commit edilmemiş aktarım testleri dahil), kabul testi gerçek paketle geçti (yeni: `one_arabic_cue_word_never_makes_a_model_quote`, `two_cue_quote_needs_the_quote_margin`, `one_persian_cue_word_needs_the_higher_margin`, `langid_of_a_later_major_version_is_left_out`); eski eşiklerle (1 ipucu, 0,1) alıntı testleri kırmızı görüldü. Clippy kendi dosyalarda temiz. `pytest tools/ota` 142 (yeni 3; HEAD modülüyle 3 kırmızı).
- Paket (yüklenmedi): `ota_lex_v1.zip` 317 623 bayt, SHA-256 `edf95e49eb01124a65826269ac3a0fc1c59f6050e44ea365e89c14b0eba7c4aa`, iki derleme aynı bayt. Sözlük sayıları 5 302 → 5 296 biçim, 6 279 → 6 278 kayıt: başka şeritteki son hemze katlaması (`b574086b`). `langid.bin` aynı (`ad53e094…a4d5`). `57eed38c…b39f` geçersiz.
- Taşınan (carry): (1) Gerçek paketli kabul testi `acceptance_set_gets_expected_labels` yok sayılı ve yerel pakete bağlı; CI koşmaz. Paket yayınlanınca CI işi paketi özetiyle indirip koşmalı ya da model (262 KB) lisansı uygunsa test verisi olarak eklenmeli. (2) Belge etiketi yolu (`OtaEngine.detect`) uygulamaya bağlı değil; Kotlin hâlâ kurallı `detectOttoman` çağırır. Kısa Osmanlıca başlıklar modelde yanlış etiket alır (قانون اساسی دولت عثمانیه → Farsça, مجلس مبعوثان و مجلس اعیان و هیئت وکلا → Arapça, فهرست مندرجات کتاب → Farsça, ترجمهٔ احوال شعرای عثمانیه → Farsça). Task 15/17 tek satır ya da başlık için kullanmadan önce kitap düzeyinde toplama ya da en az uzunluk eklemeli.


### Task 14 düzeltme turu 2 (Mac birim + Mac ölçüm; cihaz değil; yayın bekliyor)
- Model alıntısı artık üç şart ister: cümle en az 8 kelime; bir Arapça/Farsça ipucu ilk 2 kelimeden sonra; tek ipuçlu Farsça alıntıda ipucu Farsça. Neden: Arapça kalıpla açılan kısa Osmanlıca ibareler (فی الواقع …, علی الخصوص …, بناء علیه … الیوم, المادة الاولی …, فصل اول فی بیان الطهارة) 0,2–0,77 farkla Arapça alıntı oluyordu. Tur 1 eşiği yalnız ince ayarlanan üç ibareyi kurtarıyordu.
- Osmanlıcadaki Farsça birleşikten sonra gelen این/آن (با وجود این …) Farsça ipucu değil.
- Paket açılışı: `langid.bin` ana sürümü ölçekten önce okunur; 1 dışındaki her ana sürüm (0 dahil) ölçeğe bakılmadan atlanır.
- Ölçüm (`ota_langid_build --measure`, aynı `langid.bin` `ad53e094…a4d5`, Mac, yerel metin, insan doğrulaması yok). Tur 1 sayısı commit edilen 3d20fd82 ikilisiyle yeniden koşuldu: Farsça 1 884 (önceki tabloda 1 885 yazıyordu).

  | Set | Tur 1 kuralı | Tur 2 kuralı |
  |---|---|---|
  | Gözden geçiren varyantları (10, ince ayar) Osmanlıca → alıntı | 10 | 0 |
  | Gözden geçiren deneme ibareleri (62, ince ayar) | 12 | 0 |
  | Kural seçilmeden yazılan ayrı ibareler (21, bağımsız; 18'i 8 kelimeden kısa, onlarda 0 tanım gereği; yalnız 3'ü diğer kuralları dener) | 7 | 0 |
  | Test satırları, Osmanlıca → alıntı (1 106) | 1 | 0 |
  | IA tek sayfa satırları (≥ 3 kelime, 10 946) | 5 | 0 |
  | IA cümle birimleri (2 031, yaklaşık bölme) | 0 | 0 |
  | IA kısa satırlar (3–7 kelime, 8 249; başlık yerine) | 5 | 0 (8 kelime şartı gereği) |
  | Farsça satırda Farsça alıntı (2 391) | 1 884 (%78,8) | 1 796 (%75,1) |
  | Arapça satırda Arapça alıntı (1 912) | 1 560 (%81,6) | 1 432 (%74,9) |
  | Geliştirme satırları: Farsça (551) / Arapça (343) | 456 / 295 | 444 / 272 |

  Cümle birimleri yaklaşıktır: sayfa satırları birleştirilip . ! ? … ؟ ۔ : işaretinden sonra bölündü; uygulamanın Segmenter'ı değildir. IA OCR metninde bitiş işareti az olduğundan birimler uzundur ve Osmanlıca ipucu taşır. Kısa satırlar başlıkların yerine sayıldı; 8 kelime şartı yüzünden orada model alıntısı tanım gereği 0'dır. Takvim-i Vekayi OCR metni henüz yok (dosya boş); görülmemiş baskıda cümle düzeyi ölçüm bekliyor.
- Kabul seti: 10 ince ayar satırı (`quote-tuned-*`) ve 21 bağımsız satır (`quote-held-*`) eklendi; başlık, alıntı satırlarının hangi eşiği seçtiğini yazar. Gerçek paketle 13 etiket + 35 alıntı satırı beklenen sonucu verdi.
- Testler (Mac): `ota::` 158 geçti / 5 yok sayıldı; yeni `short_sentence_never_becomes_a_model_quote`, `opening_formula_alone_never_makes_a_model_quote`, `demonstrative_after_ottoman_persian_compound_is_no_cue`; `one_arabic_cue_word_never_makes_a_model_quote` artık modelin Farsça dediği durumu da dener. Eski kodla 6 test kırmızıydı (4 yeni/değişen detect testi, `langid_rejects_bad_magic`, `langid_of_a_later_major_version_is_left_out`); `one_persian_cue_word_needs_the_higher_margin` 8 kelimelik cümleye geçince test modelinin verisi ayarlandı. `ota_eval` 26, `ota_lex_build` 6; clippy kendi dosyalarda temiz.
- Paket değişmedi (`edf95e49…c4aa`, `langid.bin` aynı); yüklenmedi.
- Taşınan (carry): aktarımda Farsça model alıntısı için Türkçe kelime denetimi yok (yalnız Arapça alıntıda var). `translit.rs` başka şeridin commit edilmemiş değişikliklerini taşıdığı için bu turda dokunulmadı; 8 kelime ve açılış şartı bu riski daraltır. (Tur 3'te kapandı.)

### Task 14 düzeltme turu 3 (Mac birim + Mac ölçüm; cihaz değil; yayın bekliyor)
- Osmanlıca unvan kelimeleri (خان, پاشا, افندی, چلبی) cümle içinde Osmanlıca ipucudur. Neden: tuğra/unvan satırı 8 kelimeyi geçince model alıntısı oluyordu (`السلطان ابن السلطان … خان ثانی`, fark 0,35–0,52). Aktarımdaki Türkçe kelime denetimi bunları yakalamıyordu (پ/چ yok, بن Arapça eş yazımlı).
- Arapçanın yazmadığı yazım model Arapça alıntısını engeller: پ چ ژ گ ڭ harfi, ۀ / هٔ izafeti ya da ـیه ile biten nisbe (عثمانیه, رسمیه, ملکیه; ال ile başlamayan, ekten önce en az 3 harf). Farsça alıntıyı engellemez.
- Aktarım: Farsça alıntıda da Türkçe kelime denetimi var. Farsçada da kelime olan kapalı sınıf kelimeleri (که, در, بر, او, نه, اگر, شو, بو …; 31 kelime) sayılmaz; yalnız Türkçeye özgü kapalı sınıf kelimesi (بویله, ایچون, دکل …) alıntıyı kaldırır. Harf denetimi Farsçada yoktur (Farsça پ چ ژ گ yazar).
- Ölçüm (`ota_langid_build --measure`, aynı `langid.bin` `ad53e094…a4d5`, Mac, yerel metin, insan doğrulaması yok; aktarım denetimi bu ölçüme girmez):

  | Set | Tur 2 | Tur 3 |
  |---|---|---|
  | Test satırları, Osmanlıca → alıntı (1 106) | 0 | 0 |
  | IA tek sayfa satırları (10 946) / IA cümle birimleri (2 031) | 0 / 0 | 0 / 0 |
  | Gözden geçiren varyantları (10) / deneme ibareleri (62) | 0 / 0 | 0 / 0 |
  | Farsça satırda Farsça alıntı (2 391) | 1 796 (%75,1) | 1 795 (%75,1) |
  | Arapça satırda Arapça alıntı (1 912) | 1 432 (%74,9) | 1 413 (%73,9) |
  | Geliştirme satırları: Farsça (551) / Arapça (343) | 444 / 272 | 443 / 269 |

- Bağımsızlık (dürüst not): Tur 2'nin 21 ayrı ibaresinden 18'i 8 kelimeden kısadır; 8 kelime şartı onları tanım gereği korur. Bu turda 8 kelime ve üstü, ipucu ortada olan 9 yeni Osmanlıca satır yazıldı. Tur 2 kuralı + unvan kelimeleriyle 6'sı yanlış Arapça alıntıydı. Yazım ve nisbe kuralı bu 6 satır üzerinde seçildi; o satırlar artık `quote-tuned-*`. Bağımsız kalan 3 satır (`quote-held-durer-long`, `-matbaa-long`, `-vakfiye-han`) baştan doğruydu. Hâlâ yanlış: `تاریخ عثمانی انجمنی مجموعه سی العدد الاول فی غرة ربیع الاول` (Osmanlıca ipucu, unvan ve Arapça dışı yazım yok; fark 0,47). Bu sınır kabul setinin başlığında yazılı; satır olarak eklenmedi.
- Kabul seti: 3 tuğra satırı (gözden geçirenin denemesi, ince ayar), 6 yazım/nisbe ince ayar satırı, 3 bağımsız uzun satır. Gerçek paketle (`f5d5a74f…a479a8`, aynı `langid.bin`) 13 etiket + 46 alıntı satırı beklenen sonucu verdi.
- `LangId::open` başlığı iki kez okur ve bu bilerek yapılır: `manifest_scale` argümanı `from_bytes` başlığı okumadan önce çalışır; başka ana sürümdeki dosya önce sürüm hatası vermeli. Kod yorumu bunu yazar.
- Testler (Mac): `ota::` 161 geçti / 5 yok sayıldı; yeni `ottoman_title_word_keeps_a_long_sentence_unquoted` (eski kodda kırmızı: cümle kararsız, 5 ipucu), `non_arabic_spelling_rules_out_a_model_arabic_quote` (denetim kaldırılınca kırmızı), `turkish_word_cancels_a_persian_quote` (eski kodda kırmızı: Persian ≠ None). Gerçek paket: kabul 13 + 46, `real_pack_reads_frequent_short_words_in_real_lines` yeşil. `ota_eval` 26, `ota_lex_build` 6; clippy kendi dosyalarda temiz; varsayılan `check --lib` geçti.
- Paket değişmedi (okuyucu kodu); yüklenmedi.
- Taşınan (carry, Task 15/17 veya kitap turu): (1) Farsça beyit alıntısı: mısra çoğu zaman 5–7 kelimedir; 8 kelime şartı yüzünden model alıntısı olamaz, yalnız kural yolu kalır. Ölçüm Vikipedi düzyazı satırlarındandır; Osmanlıca kitaptaki Farsça beyitlerde kayıp ölçülmedi. Kaçan alıntı işaretli tahminle aktarılır. (2) Kural yolu (model sorulmadan) ة ile yazılmış Osmanlıca ibareyi Arapça alıntı yapar: `دولة علیة عثمانیة`, `مجلة الاحکام العدلیة`, `رحمة الله علیه حضرتلری`. Aktarım denetimi حضرتلری'yi kaçırır (Türkçe ek, kapalı sınıf değil). IA OCR metninde bozuk satırlarda 14 kural alıntısı Farsça/Arapça çıkar, model 0,3–0,88 farkla Osmanlıca der. Seçenek: لری gibi Türkçe ek ya da güçlü Osmanlıca model farkı kural alıntısını kaldırır. (3) Yukarıdaki açık sınır (ipucu, unvan ve Arapça dışı yazım taşımayan 8+ kelimelik Osmanlıca satır).

## 2026-12-25 — M5–M7 Task 5: AIDL kapalı, upstream ekleri Ayarlar > Gelişmiş altında (birim + emülatör kanıtı; Tab A9 bekliyor)
- Değişiklik: `AidlTranslationService` dışa kapalı. Bağlantı açıcı, ekran çevirisi kutucuğu ve üç asistan hizmeti kapalı gelir; Ayarlar > Gelişmiş anahtarları `AdvancedComponents.sync` ile açar. Web çevirmeni, ekran çevirisi ve API sunucusu Gelişmiş kartına taşındı. El yazısı verisi ve Lisanslar üst düzeyde.
- Testler (ilk tur, 332b07bf/f5c626ab/71f3b217): `ManifestExportsTest` KIRMIZI 4/4 → YEŞİL 4/4; `AdvancedComponentsTest` 5/5; `security.*` 11/11; tam birim 1668/1668; ktlint 0. Emülatör 5560 (API 35): `SettingsAdvancedInstrumentedTest` 3/3 + `AidlTranslationServiceInstrumentedTest` 4/4 (kabuk UID'inden başlatma reddedildi).
- Düzeltme turu 1: not ve iki açıklama satırı (kutucuk paneli, asistan rolü); Gelişmiş açık durumu döndürmede korunur; kod paketi sınıftan okunur; dış çağıran testi ret sözcüğüne bağlı değil; envanterde asistan oturum ve tanıma satırları "Gelişmiş'te açılana kadar kapalı" der; görünürlük testi adı `handwritingDataAndLicensesStayVisibleOutsideAdvanced`. Kanıt: `ManifestExportsTest` 4/4, `AdvancedComponentsTest` 5/5, `security.*` 11/11, `SettingsManager*` 9/9; tam birim 1691/1691; ktlint ve detektHardcodedStrings yeşil; 5560'ta iki enstrümante sınıf `OK (7 tests)`.
- Tur `~/OkumaHane-ekranlar/m5-m7/05-gelismis/` (ilk tur) ve `duzeltme-1/`: tablet yatay ve dikey, telefon dikey, yazı 1.3, Türkçe. Kutucuk: kapalı → açık → hızlı ayarlar düzenleme listesinde "Translate screen live — OkumaHane" var → kapalı → yok. Döndürmeden sonra Gelişmiş açık kaldı. Uygulama çökmesi 0.
- Bekliyor: tarayıcı seçici ekranı. Emülatörde Chrome tarayıcı rolü kaldırılsa da bağlantıyı doğrudan Chrome açtı; seçici görünmedi. Kanıt yalnız bileşen durumu (`enabledComponents` açınca `MainActivityBrowser`, kapatınca `disabledComponents`). Tab A9'da "tarayıcı seçicide OkumaHane yok → aç → var" adımı ve kutucuk ekleme adımı bekliyor.
- Düzeltme turu 2: Gelişmiş başlığı altında içerik satırı ("Web çevirmeni, ekran çevirisi, asistan, sunucu"); asistan anahtarı kapalıyken rol hâlâ OkumaHane'deyse not + "Yönet" (sistem asistan ayarı); DECISIONS (1) notu (5)'e bağlandı; AIDL kabuk denetimi "Error:" satırını arar. Kanıt: `AssistantRoleHolderTest` 3/3, `AdvancedComponentsTest` 5/5, `security.*` yeşil, ktlint ve detektHardcodedStrings yeşil; 5560'ta iki enstrümante sınıf `OK (7 tests)`. Tur `duzeltme-2/`: tablet yatay ve dikey, telefon dikey, yazı 1.3. API 35'te Android rolü anahtar kapanınca kendisi Google'a verdi (`cmd role get-role-holders`), rolü uygun olmayan uygulamaya zorla vermeyi reddetti; not çıkmadı (sayı 0). Notun görünür olduğu durum yalnız ilk denemede (rol henüz taşınmadan) görüldü; rolün kaldığı cihazda not + Yönet adımı Tab A9'da bekliyor. Çökme 0.

## 2026-12-25 M7.6 Kullanım kılavuzu (Task 20)
- Commit'ler: c4b6b5cc (md2html), 472f67e6 (Nasıl kullanılır "Kitap okuma" bölümü), 347e0092 (kılavuz + PDF). Room değişikliği yok.
- `docs/KULLANIM.md` + `docs/KULLANIM.pdf` (A4, 24 sayfa, 1,67 MB, gövde 17 pt, başlık ≥ 24 pt, satır aralığı 1,5, her ana bölüm yeni sayfada, Verdana gömülü; fsType 8 gömmeye izin verir). `pdftotext | grep -c ğ` = 52. Üretim: `tools/docs/build_kullanim_pdf.sh` (stdlib md2html + headless Chrome, yerel dosyalar).
- Kırmızı → yeşil: `test_md2html` modül yok → 3/3; sonra liste numarası testi 1 kırmızı → 4/4. `HowToUseScreenTest` 1/2 kırmızı (bölüm yok) → 2/2 yeşil; ktlint 0.
- 16 ekran görüntüsü emulator-5560 (emülatör, cihaz değil), tablet yatay, Türkçe; içerik kamu malı "Alice's Adventures in Wonderland" (1865) örnek PDF'i ve sentetik test kitabı. Kişisel kitap yok.
- Gerçek kullanıcı turu: PDF ekle (sistem seçici) → okuyucu → Görünüm → Sesli oku/Duraklat → Gece modu → kaldığı sayfadan açılış (2 / 4) → Tara → Galeri → Kabul → Sayfalar → PDF yap → PDF hazır → kamera → Ayarlar → Nasıl kullanılır. Nasıl kullanılır telefon dikey yazı 1,3'te kırpılmasız (`~/OkumaHane-ekranlar/m5-m7/20-kilavuz/`). Turda bulunan yanlış: sayfa sola kaydırarak değil yukarı kaydırarak ya da › ile çevrilir; metin düzeltildi.
- [eklenecek] bölümler (son görev doldurur): İçindekiler (Task 8), Osmanlıca kitap, açılış ekranı Task 7 ile kitaplık temelli olunca bölüm 3 ve 4, Depolama ekranı (Task 13), el yazısı tanıma sonucu.
- Bekliyor: dayı ile kılavuz denemesi (TEST_PLAN).

## 2026-12-25 — Tarama Task 17: Metin PDF'i, "doğrulanmadı" notu, yerinde PDF güncelleme (Mac birim + emülatör 5558; cihaz değil; Tab A9 bekliyor)
- Rust (`scan::`): Metin sayfası (izinli sistem yazı tipi, alt küme belgede bir kez, taşan metin yeni sayfaya, isteğe bağlı orijinal sayfa eki), `text_mode_font()`. Mac'te `scan::` 130/0 (6 yok sayılan), `pdf_writer_memory` 1/0; yeni kodda clippy uyarısı yok (uniffi_catalog'daki eski hatalar değişmedi); Cargo.lock `+name` 0. Test yazı tipi: MuPDF kaynağındaki Roboto (Apache-2.0), CI imajında da bulunur.
- Kotlin: `LibraryRepository.replaceScanFile` (+ dinleyiciler), `ScanExporter.rewrite`, Metin seçeneği ve "Orijinal sayfaları ekle", okuyucuda `textRevision` ile yeniden açma, `UnverifiedNote` (sayfa + panel, "İncele"), incelemede "PDF'i güncelle". Birim `library.*` 1394/0.
- Emülatör 5558 (yerel arm64 `.so`): `HandwritingEndToEndTest` 4/4 (not → İncele → düzelt → PDF'i güncelle → not yok, aynı kitap ve konum; yeniden açılış yeni metni okur; Metin PDF'i doğrulanmış metni okur, 2 PDF sayfası; orijinaller `books/<id>_orig` altında kalır, geçici dosya kalmaz). Gerileme: ScanHybridEndToEnd, ScanImagePdfEndToEnd, ReviewScreen, ReaderScreen 34/34.
- Tur (5558, tablet yatay + telefon dikey, yazı 1,3; ekranlar `~/OkumaHane-ekranlar/te/task17/`): Metin çipi, orijinal eki anahtarı ve kapalıyken uyarı; okuyucuda not ve "İncele"; inceleme → "PDF'i güncelle" (2 sayfa, 855 ms, emülatör) → okuyucuya dönüş, konum korundu. Turda düzeltilen: (1) "İkisi" görünümünde aynı sayfa için iki not vardı (telefonda ekranın ~%25'i) → tek not; (2) inceleme ve dışa aktarma ekranı "kitap eski metni korur" diyordu → kitabı olan oturumda "PDF'i güncelle ile kitaba da geçer".
- Ölçülmedi: el yazısı tanıma sayfa başı ms (bu turda tanıma önceden yapılmıştı); Tab A9'da yeniden yazma süresi ve bellek. Push yok.

### Task 17 düzeltme turu 1 (Mac birim + emülatör 5558; cihaz değil; Tab A9 bekliyor)
- Düzeltilen: İncelemeden önce seçilen "Metin + orijinal" "PDF'i güncelle"de kayboluyordu; seçim artık kaynak bilgisinde saklanır ve yeniden yazmada uygulanır. Yazı tipinin çizmediği karakter Metin sayfasını reddeder, sayfa Hibrit yazılır. Değiştirmede eski dosya ikinci adla tutulur; taşıma ya da commit başarısız olursa geri konur. Okuma konumu ve yer imleri aynı tarama sayfasına taşınır (okuyucu açıkken de). İnceleme: yer yoksa ayrı ileti, güncellerken "İptal", başarıda kısa bildirim. Not artık canlı bölge değil.
- Testler: Rust `scan::` 131/0 (6 yok sayılan; yeni: yazı tipinde olmayan karakter reddi). Birim `library.*` 1425/0 + okuyucu 22/22 (yeni testler: seçim korunur ×2, Metin reddinde otomatik kip, taşıma ve commit hatasında eski dosya, yer imi/konum taşıma, belge unutma ×2, `pageFor`, inceleme yer yok/iptal, okuyucuda taşınan yer imi). Okuyucu testi düzeltmeden önce kırmızı görüldü. Emülatör 5558: `HandwritingEndToEndTest` + `ReviewScreenTest` 10/10.
- E1 turu (5558; ekranlar `~/OkumaHane-ekranlar/E1/`): galeriden 3 sentetik el yazısı sayfası (`eval-data/htr/s500` 0008, 0006, 0002) → "Metin + Orijinal sayfaları ekle" → tanıma ilerlemesi → incelemeden dışa aktarma (3 Hibrit) → okuyucuda not → İncele → Sonraki işaret, Doğru, Sözlüğe ekle ("Sözlüğünüzde"), düzeltme ve öneri şeridi ("Yavaşça, önceki düzeltmeniz") → PDF'i güncelle (İptal görünür, bildirim çıkar) → 4 sayfa: incelenen sayfa Metin + orijinal, notsuz; diğerlerinde not sürer → Ayarlar'da sözlükten kelime silme ve "El yazısı verilerini sil". İnceleme tablet yatay (yan yana), tablet dikey, telefon dikey (alt alta) ve telefon yatayda, yazı 1,3.
- Turda bulunan ve düzeltilen: yeniden açılan okuyucu yer imini eski sayfada gösteriyordu (veritabanı doğruydu) → 1e32f7d2. Yeni APK ile ikinci güncellemede doğrulandı: okuyucu açıkken kitap 4 → 5 sayfa oldu, yer imi ve okunan sayfa 4/4'ten 5/5'e, aynı tarama sayfasına taşındı (`E1/44`, `E1/45`).
- Açık bulgu (düzeltilmedi): telefon yatay + yazı 1,3'te inceleme başlığı ekranın yarısından çoğunu alır; "Doğru" kaydırmadan görünmez. Cihazda Os.link SELinux ile reddediliyor (errno 13); eski dosya her zaman kopyalanır.
- Bench (emülatör arm64, cihaz değil): el yazısı tanıma sayfa başı 1242 / 794 / 355 ms (3 sayfa, ort. 797 ms); 3 sayfalık dışa aktarma 2842 ms; yeniden yazma (tanımasız) 1160 ms. Aynı sayfalarda CER/WER: 0008 (dokunulmadı) 0,031 / 0,250, 17 işaret; 0006 (incelendi, düzeltme yok) 0 / 0, 6 işaret; 0002 (2 kelime düzeltildi, değer düzeltmeden sonra) 0,056 / 0,344, 23 işaret. Sentetik CER iyimserdir.
- Task 15 ölçüm tablosu (Mac, sentetik, `--seed 11` setinin ilk 60 sayfası, yük altında, cihaz değil):

  | Paket | CER | WER | Kalibrasyon | Süre | Durum |
  |---|---|---|---|---|---|
  | Latin v5 | 0,066 | 0,308 | 0,862 | ~32 s/sayfa (Mac, yük 110–160) | ölçüldü (60/500) |
  | v6 small | 0,062 | 0,307 | 0,842 | ~32 s/sayfa | ölçüldü (60/500) |
  | Latin v5 / v6 small, 500 sayfa `--tune` | — | — | — | — | bekliyor (Task 20) |
  | Tab A9 sayfa başı tanıma | — | — | — | — | bekliyor |
  | Gerçek el yazısı (kullanıcı) | — | — | — | — | bekliyor |

## 2026-12-25 — Osmanlıca O2 Task 11–13: bekleyen bulgular turu 2 (Mac birim + Mac ölçüm; cihaz değil; yayın bekliyor)
- Commit'ler: b574086b (son hemze katlama, lisans uyum kapısı), 64b0a09b (uyum tüm okunuşlardan, `tr=` başlıkları, yazıma uymayan okunuş doğrulanmamış, ayrı paydalar), c0201d0e (sık kelime listesi, bin/ber/Ali-alâ bağlamı, tamlama bölme). Kararlar DECISIONS 2026-12-25 "bekleyen bulgular turu 2".
- Testler: Rust `ota::lexicon` 21, `ota::translit` 43 (+1 gerçek paket testi, yok sayılır, `OKUMAHANE_OTA_LEX`), `ota_lex_build` 6, `ota_eval` 26; `pytest tools/ota` 171, `tools/eval/ota` ile 195 geçti / 1 atlandı / 1 beklenen hata. Her bulgu önce kırmızı test; gerçek paket testi eski pakette kırmızı (علی "illî"), yeni pakette yeşil. clippy kendi dosyalarında temiz.
- Paket (yerel, yüklenmedi): `ota_lex_v1.zip` 307 155 B, SHA-256 `f5d5a74f04d3ce5deec95e4e377105238ebc13820abab513d6cc7e2044a479a8`; 5 308 biçim, 5 951 kayıt, 558 tamlama; iki derleme aynı bayt. Ölçüm paketi 130 974 B, `30197f06…3dfd5`.
- Ölçüm (ajan okuması, insan doğrulaması yok, örneklem içi): İntibâh 3 970 sık kısa kelime, yanlış 692 → 7; 5 GT sayfası 48 kelime, yanlış 4 → 0; yanlış OK 0. S5a: CER 0,399 / katlanmış 0,293.
- Kalan kapılar: Vikisözlük GT okunuş hatası ~%34 > %10; S5a katlanmış CER %29,3 > %8; S5a yanlış OK örneklemi yok. Paket yüklenmemeli.

## 2026-12-25 — M5–M7 Task 7: kitaplık temelli açılış ekranı (birim + emülatör 5560; cihaz değil; Tab A9 bekliyor)
- Değişiklik: başlatıcı açılış ekranını açar: "Okumaya devam et" kartı (en son açılan, dosyası diskte olan kitap; `OpenGuard` korumalı), "Kitap ekle / Belge tara / El yazısı", yarım kalan taramalar, kitaplık listesi ve arama. Dil paketi yokken ekran yine açılır; kart paketi boyut onayıyla, Türkçe sesi dil yöneticisiyle, başka dili kurulum ekranıyla sunar. Gezinti "Kitaplık | Çevir": dar ekranda alt çubuk, yatayda ray. "Çevir" sekmesi upstream çevirmeni (paket yoksa kurulumu) açar. Kamera kısayolu ve metin paylaşımı kendi ekranlarını korur; açıkken gelen görüntü/belge paylaşımı çevirmeni açar.
- Testler: `HomeViewModelTest` KIRMIZI (derleme) → YEŞİL 3/3; `StartRouteTest` KIRMIZI → YEŞİL 9/9; tam birim 1772/1773 (tek kırmızı `LicenseIndexTest.rustCratesMatchCargoLock`: Cargo.lock d73e4edf'te değişti, lisans dizini yenilenmedi; bu görevden değil). Emülatör 5560 (API 35, tablet): `HomeScreenTest` 12/12 (yazı 2,0 kesilme denetimi kendi öz-testiyle), `LibraryScreenTest` + `NowPlayingBarTest` + `LibraryImportInstrumentedTest` yeşil, `LibraryIntentInstrumentedTest` 8/8 (arama terimi başlık normalleştirmesine uyarlandı). Upstream çevirmen testleri artık önce "Çevir" sekmesine geçer; 5560'ta Türkçe hedef yüzünden "Hola Mundo" bekleyen 4 test önceden de kırmızıydı (Task 1 listesi), CI'da doğrulanacak.
- Tur `~/OkumaHane-ekranlar/m5-m7/07-acilis/` (emülatör, cihaz değil; uçak modunda): ilk açılış paket yok (tablet yatay/dikey, telefon dikey 1,3 ve 2,0) → Kitap ekle → sistem seçici → Alice okuyucuda açıldı → sayfa 3 → Geri açılış ekranı, kart "Sayfa 3 / 4 · %75" → uygulama kapat-aç → "Okumaya devam et" okuyucuyu 3 / 4'te açtı → Belge tara (kamera izni → tarayıcı, Belge seçili) → Geri kitaplık → Geri açılış → El yazısı (El yazısı seçili) → Çevir (paket yok: kurulum) → paket kartı onayı (boyut + mobil veri uyarısı, Vazgeç). Turda bulunan kusur: onay 30 MB, kurulum ekranı aynı paket için 29 MB diyordu (ondalık ve ikili MB); onay artık kurulumun `formatMegabytes` işlevini kullanır, düzeltmeden sonra 29 MB (test `packSizeMatchesTheLanguageSetup`, yeniden çekilen `15-indirme-onayi.png`). Paketler geri yüklendi: Çevir sekmesi upstream çevirmen; dört boyut, yazı 1,3 ve 2,0. Uygulama çökmesi 0. Emülatör 5560 turun sonunda ana makine yükünde kapandı (5556 ile birlikte); yeniden açıldı, uygulama verisi sağlam, düzeltilmiş APK ile `HomeScreenTest` 12/12.
- Bekliyor (Tab A9): kabul ölçütleri (a) yazı 2,0'de ana düğme, (c) TalkBack sekme/düğme okuması ve "Okumaya devam et: <ad>", (e) paket kartında açıklamanın düğmelerden önce okunması (emülatörde yalnız traversalIndex semantiği var, TalkBack ile dinlenmedi). (d) bağlantı türü gösterilmez: `ACCESS_NETWORK_STATE` uygulamada bilerek kaldırılmış (DECISIONS Task 7 (5)), karar kullanıcıda.
- Düzeltme turu 1 (14 bulgu): Kitaplık sekmesi yığına ikinci açılış ekranı eklemiyor (`navigateToLibraryTab`, `navigateToTranslateTab` `StartRoute.kt` içinde; uygulama ve test aynı yardımcıyı çağırır); tek Geri uygulamadan çıkar. Çevirmendeki kitaplık simgesi de Kitaplık sekmesine gider. Soğuk açılışta kitap listesi ve devam kartı gelmeden hoş geldiniz, boş kitaplık ve paket kartı gösterilmez (`LibraryUiState.loaded`, `HomeViewModel.state`). Paket kartı: indirme yüzdesi, belirli ilerleme çubuğu, "İndirmeyi durdur"; hata kartta kalıcı Türkçe metin ve "Yeniden dene". "Türkçe sesi indir" artık boyut onayıyla varsayılan Türkçe sesi doğrudan indirir; Türkçe ses kuruluysa düğme görünmez. "Okumaya devam et" çökme korumasında sessiz kalmaz, bildirimi yeniden açar. Arama odak alınca listenin başına kayar, ekran `imePadding` alır. Ray etiketlerine yazı 2,0 için iç boşluk. `TOP_LEVEL_ROUTES` silindi, `LARGE_TYPE_FONT_SCALE` internal.
- Düzeltme turu 1 testleri: birim hedefli 25/25 (StartRoute 10, HomeViewModel 3, LibraryViewModel 12), tam birim 1786/1787 (tek kırmızı yine `LicenseIndexTest.rustCratesMatchCargoLock`), ktlint 0, detekt + detektHardcodedStrings yeşil. Emülatör 5560: `HomeScreenTest` 16/16 (yeni: yığın biçimi, gecikmeli liste, paket ilerleme/hata, arama odağı, gezinti etiketleri yazı 2,0), LibraryIntent + LibraryScreen + NowPlayingBar 21/21.
- Düzeltme turu 1 turu `~/OkumaHane-ekranlar/m5-m7/07-acilis/duzeltme-1/` (emülatör, cihaz değil): paket klasörü geçici olarak kaldırıldı → uçak modunda çift ve ses indirme onayı (29 MB, 17 MB) → kartta kalıcı hata → bağlantı açık "Yeniden dene" → "%12 iniyor" + İndirmeyi durdur → paket kuruldu (durdurma dokunuşu indirme bitmeden yakalanamadı; yalnız enstrümanlı testte) → paketler geri yüklendi. Çevir → Kitaplık → Kitaplık → tek Geri başlatıcıya döndü. Tablet yatay yazı 2,0 ray "Kitaplık" tam. Telefon dikey arama: emülatörde Gboard yüzen kipte, klavye alanı yok; `imePadding` gerçek klavyeyle Tab A9'da denenecek.
- Açık (taşındı): tarama/dışa aktarma dönüşleri hâlâ `library` rotasına döner (preflight P10: TE satırları yeniden yazılmaz). `scan?lang` ön seçimi Osmanlıca Task 19'a (ROADMAP M6 açık iş).

## 2026-12-25 — Osmanlıca O2 Task 16: Günümüz katmanı (kelime sadeleştirme) ve anlam kartı verisi (Mac birim + Mac ölçüm; cihaz değil)
- Commit'ler: 895bd763 (özellik), 07a06c01 (düzeltme turu 1), eb249951 (düzeltme turu 2). Yeni `ota/simplify.rs`; `OtaEngine::sentence` artık `modern`, `modern_ranges`, `modern_replaced` doldurur; `OtaEngine::lookup` → `LexEntryView` listesi.
- Sıra: Günümüz katmanı düzeltmesi → kullanıcının kendi günümüz karşılığı → `safe_replace` tamlama (ilk kelime tamlamayı gösterir, ötekiler boş) → tam anahtarla bulunan `safe_replace` kelime/kök (ekler yeni köke göre yeniden üretilir) → Latin metin.
- Testler: Rust `ota::simplify` 9 (önce 6 kırmızı; 3 olumsuz test boş taslakla da geçer), `ota::` 170 geçti / 6 yok sayılır, clippy kendi dosyalarında temiz, `Cargo.lock` +name 0. Her ek kuralı ve iki eşleşme koruması için mutasyon kırmızı.
- Ölçüm (gerçek paket `f5d5a74f…a8`, kabul setinin Osmanlıca satırları + 5 S3 GT sayfası, insan doğrulaması yok): 89 satır, 522 kelime belirteci, 6 değiştirildi (%1,1): etdi → etti, edüpte → edipte, etdiki → ettiki (2), olduğı → olduğu, oldukda → olduğunda. Pakette yalnız 33 `safe_replace` kayıt var; bu oran sadeleştirmenin değil paketin sınırıdır.
- Düzeltme turu 1: yukarıdaki ölçümdeki 6 değişimin 3'ü yanlıştı. edüpte → edipte (doğrusu "edip de"), etdiki → ettiki (2; doğrusu "ettiği" ya da "etti ki"). Neden: çekimli fiil kaydı (etdi, oldı) kök sayılıp her ek zinciri kabul ediliyordu; bitişik bağlaç de/ki çekim eki gibi işleniyordu. Şimdi kapalı sınıf kökü ek almaz; yalın `ده` ve bağlaç `کی` içeren zincir Latin metinde kalır; `modern_replaced` harf büyüklüğünü yok sayar. Testler: `ota::simplify` 12 (3 yeni test, düzeltme kapalıyken 3 kırmızı), `ota::` 173 geçti / 6 yok sayılır, clippy kendi dosyalarında temiz.
- Yeni ölçüm (gerçek paket `f5d5a74f…a8`; kabul satırları + 46 GT sayfası + Wikisource `ota.txt` + Mecelle IA OCR; yerel, insan doğrulaması yok): 54 931 satır, 146 852 kelime belirteci. Düzeltmeden önce 187 değişim; 12'si Türkçede olmayan kelime (ettiki 4, olduyu 3, olduna, olduki, ettinnde, ettinin, edipte). Düzeltmeden sonra 169 değişim (%0,12); hepsi kapalı sınıf listesindeki tam kelime: oldı → oldu 65, içün → için 39, oldukda → olduğunda 22, etdi → etti 17, olduğı → olduğu 16, edüp → edip 9, edilür → edilir 1. Ek üreten değişim 0. Kaybedilen doğru değişim 6 (ettiler 3, oldunuz 2, oldum 1). Elle doğrulanmış 10 kelimelik beklenen-çıktı listesi gerçek paket testinde (ایتدیکی, ایتدیکنک, ایتدیکنده, اولدیکی, اولدییی, ایدوبده değişmez; ایتدی → Etti, ایدوب → Edip, اولدیغی → Olduğu, اولدقده → Olduğunda). Tamlama değişimi gerçek pakette 0 (DECISIONS Task 16 (3)). Aralık testi tutarlılık ölçer, doğruluk ölçmez.
- Düzeltme turu 2 (eb249951): ek zincirinin sonraki halkalarında da ünlü + ünlü ve bitişik `ایله` Latin metinde kalır (sentetik test, iki koruma için mutasyon kırmızı). Tutarlılık testleri `turkish_lower` ile karşılaştırır. `ota::simplify` 13, `ota::` 179 geçti / 7 yok sayılır, clippy ve rustfmt kendi dosyalarında temiz.
- Paket yeniden kuruldu (2d21b935 kapalı listesi, `e48949cc…`): `c01a64b5…6eb3`, yüklenmedi. Aynı ölçüm (dosyalar ve SHA-256 DECISIONS Task 16 (9)'da) eski `f5d5a74f` ve yeni `c01a64b5` pakette aynı sonucu verdi: 54 931 satır, 146 852 kelime belirteci, 169 değişim, liste bayt bayt aynı. Beklenen-çıktı listesi iki pakette geçer. Yerel ölçüm, insan doğrulaması yok.
- Taşınan (Task 15/17): anlam kartı ekli kelimede (کتابلر) `lookup(form)` boş döner; kart kökü göstermek için belirtecin `lex_id`'sini kullanmalı. Kart ve "Taslak · sözcük sadeleştirme" etiketi, noktalı alt çizgi Kotlin/UI işidir.

## 2026-12-25 — Tarama Task 18: Türkçe el yazısı sözlüğü paketi ve sözlük kanıtı (Mac birim + emülatör 5558; cihaz değil; Tab A9 ve yayın bekliyor)
- Commit'ler: c6059a43 (özellik), 5b753a65 (cihaz testi), 476d8d3b (silmede eski hata temizlenir), bu belge commit'i.
- Rust: `scan::wordlist` 6 + `lexicon` 2 test geçti; clippy yeni ve dokunulan dosyalarda temiz; `Cargo.lock` +name 0.
- Kotlin: `TurkishWordListPackTest` 8, `HandwritingRecognizerTest` 4, `PackDigestTableTest` 5; lexicon/recognize/review paketlerinde 98/0. ktlint ve minSdk taraması temiz.
- Emülatör 5558: `WordListPackTest` geçti (yerel kaynakla indir → yerel liste açılır → sil). `ReviewScreenTest` 7/8: `copyPasteSelectWorkInTextField` panodan null okur; bu görevin dokunmadığı alan, ekran kilidi açıkken de tekrarlar (ayrı bakılmalı).
- Paket: `tr_words_v1.fst` 16 053 483 bayt, SHA-256 `e8509f2f…8daa`, kaynak hunspell-tr `90d96b05` (MIT). Yerelde hazır; GitHub Release yüklenmedi (kullanıcı onayı bekliyor).
- Ölçüm (500 sentetik sayfa, Mac): Ok 0,80'de kesinlik 0,864 → 0,890, işaret oranı 0,346 → 0,321; eşikler değişmedi. Ayrıntı DECISIONS.
- Tur (5558, tablet yatay + telefon dikey yazı 1,3, `~/OkumaHane-ekranlar/te/task18/`): bölüm boyutu indirmeden önce gösterir; yayın yokken ve uçak modunda indirme takılmadan "indirilemedi" + "Tekrar dene" der; yüklü liste "Yüklü · 16 MB" + Sil; incelemede "yarisı" için listeden "yarısı" önerilir. Bulunan hata: silmeden sonra eski indirme hatası görünüyordu → 476d8d3b.
- Bekliyor: Release yükleme (onay), yüklemeden sonra gerçek indirme turu, Tab A9 turu.
- Düzeltme turu 1 (d6f03410, 2bdc8d6d): şapkalı ünlüler listede şapkasız biçimle eşleşir (`kâğıt` = `kağıt`); kesmeli özel ad (`İstanbul'a`) kökten aranır, listede olmayan ad cezalanmaz; paket yeniden kuruldu (16 050 330 bayt, SHA-256 `5e81fc91…4321`); Release yayımlanana dek satır ve inceleme ipucu gizli (`RELEASED = false`); İndir ve Sil önce sorar; boyut "15 MB"; açık liste bellek azalınca bırakılır; atıf yalnız "hunspell-tr (Turkish Data Depository), MIT" (TS Corpus ibaresinin kaynağı yoktu). Testler: Rust `scan::` 146/0; Kotlin 113/0 (lexicon/recognize/review, PackDigestTable, DownloadManager); RED kanıtı: onay penceresi olmadan `TurkishWordListPackTest` 2 test düşer; 5558 `WordListPackTest` 3/3, `ReviewScreenTest` 12/12. Tur (5558, `~/OkumaHane-ekranlar/te/task18-fr1/`): liste yokken satır gizli; kurulu liste tablet yatay ve telefon dikey yazı 1,3'te "Yüklü · 15 MB" + Sil; Sil onayı, İptal listeyi korur, Sil dosyayı kaldırır ve satır kaybolur. İnceleme ekranındaki öneri şeridi bu turda denenmedi (emülatördeki veritabanı başka bir dalın v4 sürümünde; oturum açılamadı). Bekliyor: Release yükleme (onay), yayından sonra `RELEASED = true`, Tab A9.

### Tarama Task 18 düzeltme turu 2 (Mac birim + emülatör 5558; cihaz değil; Tab A9 ve yayın bekliyor)
- Kesme işaretinden önceki kök listede olsa da sonuç nötr; yanlış okunan ek (`İstanbul'dun`) artık Ok eşiğini geçmez. Kullanıcı sözcükleri şapka katlamasıyla eşleşir (`Nâzım` = `Nazım`); öneriler yazarın şapkasını korur (`kâğıt`).
- Sözcük listesi kiralanır; bırakılan liste kira bitince kapanır (yerel bellek hemen döner). `UI_HIDDEN`'da bırakılmaz.
- Bozuk liste dosyası "Sözlük dosyası bozuk, kullanılmıyor." der; yayın yokken eylem Sil, varken Tekrar dene.
- Kanıt: Rust scan:: 148/0; Kotlin birim 115/0; ktlint temiz; 5558'de WordListPackTest + ReviewScreenTest 15/15; tur `~/OkumaHane-ekranlar/te/task18-fr2` (tablet yatay, telefon dikey 1.3). Release dosyaları (`tr_words_v1.fst` + `.LICENSE.txt`) yerelde hazır, yüklenmedi. İndirme, iptal, döndürme, dolu depolama, %200 yazı ve TalkBack turu yayın onayından sonra Tab A9'da.

## 2026-12-25 — Osmanlıca O6 Task 21: Rika fizibilitesi — desteklenmiyor (Mac ölçüm + model kartı; cihaz ve emülatör işi yok)
- Karar: Rika el yazısı desteklenmiyor. Step 2–5 atlandı; kod, paket ve Release yüklemesi yok.
- APK bedeli (ölçüldü, Mac, NDK arm64 `-Os`): MNN LLM modülünün en küçük deneme `.so`'su 969 776 bayt (alt sınır; görüntü desteği, OpenCV ve dikkat çekirdekleri hariç). Sınır ABI başına 150 KB.
- Model kartı (okundu): Azra-1-Mini-0.8B apache-2.0, taban Qwen3.5-0.8B apache-2.0; eğitim verisi lisansı kartta yok. Bildirilen Rika karakter doğruluğu %67,08.
- Yapılmadı: host dönüşümü, S6 CER (sentetik Rika iyimserdir; gerçek el yazısını temsil etmez), emülatör bellek kapısı. Neden: APK bedeli tek başına kararı verir.
- Bekliyor (Task 15/17): Osmanlıca + El yazısı notu "Yalnız Rika, deneysel. Kurulu değil." ve Ayarlar'da indirmesiz Rika satırı; not ekranları O6 için o turda alınır.

## 2026-12-25 — M5–M7 Task 8: içindekiler ve bölüm gezintisi (birim + emülatör 5560; cihaz değil; Tab A9 bekliyor)
- Değişiklik: okuyucuda "İçindekiler" (tablet üst çubuğu, telefonda taşma menüsü). Alt sayfa PDF anahatını belge sırasında, düzeye göre girintili listeler; okunan bölüm vurgulu (kalın, renkli, "seçili" olarak okunur) ve açılışta görünür. Anahatsız kitapta "Bu kitapta içindekiler yok. Sayfa aralıkları:" notu, aralık satırları ve "Sayfaya git". Okunan bölümün adı kitap adının altında. Sağdan sola başlıklar sağdan dizilir. Her satır ≥ 48 dp.
- Testler: `TocModelTest` KIRMIZI (derleme) → YEŞİL 10/10; `ChapterIndexTest` 12/12; `ReaderViewModelTest` +2 (içindekiler yükleme, okunamayan anahat → aralıklar); okuyucu paketleri 144/144. Tam birim 1800/1802: `LicenseIndexTest.rustCratesMatchCargoLock` (önceden kırmızı, bu görevden değil) ve `NarrationSessionTest` tek koşuda kırmızı, yalnız koşuda yeşil (yük altında zamanlama). Emülatör 5560: `TocSheetTest` 7/7 (2 000 girdili anahat 279 ms'de çizildi, ≤ 500 ms; sağdan sola satır testi önce KIRMIZI), mutasyon denemesi (vurgu ve kaydırma kapalı) 4/7 kırmızı; `ReaderNarrationTest#tocJumpWhileNarratingKeepsNarrationAndOffersToFollow` yeşil. ktlint 0, detektHardcodedStrings yeşil.
- Kullanıcı turu `~/OkumaHane-ekranlar/m5-m7/08-icindekiler` (24 görüntü): anahatlı kamu malı PDF (Jekyll & Hyde, Gutenberg), anahatsız taranmış PDF (Pinocchio 1902, IA), sağdan sola anahatlı PDF (Sindbad, Arapça Vikikaynak); tablet yatay/dikey, telefon dikey/yatay, yazı 1,3 ve 2,0. Tur bulguları düzeltildi: sağdan sola satırda sayfa numarası başlığa yapışıktı; simge yer imleri listesine benziyordu. Osmanlıca anahatlı örnek PDF yok; Arapça örnek sağdan sola yolu gösterdi.
- Bekleyen: Tab A9 gerçek cihaz turu; Room şeması değişmedi.
- Düzeltme turu 1 (a7f32007): PDF anahatı MuPDF'e verilmeden önce özyinelemesiz yürünür; 32 düzeyden derin ya da 20 000 öğeden fazla anahat okunmaz (100 000 düzeylik dosya önce yığın taşmasıyla süreci düşürüyordu). Başlık en çok 300 karakter, yön denetim karakterleri silinir, satır en çok 2 satır. "Anahat yok" ile "şu anda okunamıyor" ayrı not; yalnız ikincisi yeniden okunur. Sayfa anahat okunurken hemen açılır (ilerleme satırı). Kanıt: Rust `book_extract` 26/26 (Mac), sınır kapalı mutasyonda yığın taşması; `TocModelTest` 13/13, `ReaderViewModelTest` 26/26, `ChapterIndexTest` 12/12, mutasyon 2 kırmızı; 5560 `TocSheetTest` 9/9, `ReaderNarrationTest` içindekiler atlaması yeşil. Bekleyen: Tab A9'da okuyucu içi açılış süresi ölçümü.

## 2026-12-25 — M5–M7 Task 10: ekran matrisi (emülatör 5560, API 35; cihaz değil; Tab A9 bekliyor)
- Değişiklik: `dev.davidv.translator.audit` paketi. `ScreenMatrixTest` 27 ekranı (ana sayfa, ilk açılış, kitaplık, silme onayı, okuyucu sayfa/içindekiler/sayfaya git/yer imleri/çıkış sorusu, anlatım çubuğu, ses ayarları, ses paketi sorusu, kitap dili, paket indirme, Ayarlar ve Gelişmiş, dil yöneticisi, dil kurulumu, çevirmen, Nasıl kullanılır, Lisanslar, kamera izni, tarayıcı çekim/yarım taramalar/düzenleyici/dışa aktarma/inceleme) dört pencerede (360×640, 640×360, 600×1006, 1006×600 dp) ve üç yazı ölçeğinde (1,0 / 1,3 / 2,0) Türkçe kurar, ekran görüntüsü alır ve üç kuralı denetler. 7 ekran "bekliyor" (Metin/Çeviri/İkisi, görüntü çevirisi, canlı kamera, açılır pencere, Depolama, Osmanlıca panel, Ayarlar > Osmanlıca). CI: `audit` paketi kapıdır, görüntüler `screen-matrix` artifact'ıdır.
- İlk koşu (kural ayarından sonra): 9/36 kırmızı. Gerçek bulgular: telefon yatay 2,0'de paket ve ses paketi pencerelerinin metni görünmüyor, sesli okumadan çıkışta "Kitapta kal" düğmesi yok, silme penceresi metni kesik; okuyucu bölüm satırı 2,0'de kesik; kitaplık başlığı telefonda 1,3'te "Kita…"; ana sayfa adı 2,0'de "OkumaHa…"; düzenleyici eylemleri "Dönd", "Yenid/en". Düzeltme turu 1 sonrası 7/36, tur 2 (kabul listesi) sonrası 36/36 YEŞİL; koşu 5 dakika (emülatör, cihaz değil).
- `ReaderZeroSizeTest` 1/1 yeşil; boyut koruması kaldırılınca da yeşil kaldı (M1 geri sarması bu yolda yeniden üretilemedi, DECISIONS).
- Gerileme: 5560'ta Home/Library/NarrationExitSetting/TranslationPane/VoiceSettingsSheet/TocSheet/PageEditor/ReaderZeroSize 113/113, `ReaderNarrationTest` 42/42; birim `dev.davidv.translator.library.*` 1507/1507; ktlint 0, detektHardcodedStrings yeşil.
- Kullanıcı turu `~/OkumaHane-ekranlar/m5-m7/10-ekranlar`: `matris/` 324 görüntü (27 ekran × 4 pencere × 3 ölçek), `uygulama/` gerçek uygulama ana sayfa telefon dikey/yatay 2,0, Ayarlar 2,0, tablet yatay 1,3.
- Bekleyen: Tab A9'da dört boyut yerine gerçek cihaz turu; kabul edilen upstream çevirmen bulguları erişilebilirlik görevinde (Task 11). Room şeması değişmedi.
- Düzeltme turu 1: kabul edilen bulgular pencere ve ölçekle sınırlandı, içindekiler eşleşmesi başlık etiketine daraltıldı (`toc-item-title`), ana sayfa adı üç noktayı geri aldı, CI tam koşusu matrisi tekrar koşmaz. 5560: matris 36/36 YEŞİL (14 kabul satırı, önceki koşuyla aynı), TocSheet + HomeScreen 27/27; ktlint yeşil. Sıfır boyut geri sarması için gerçek bölünmüş ekran turu Tab A9'da bekliyor (DECISIONS).

## 2026-12-25 — M5–M7 Task 11: erişilebilirlik denetimi, kontrast, ekran okuyucu sırası (birim + emülatör 5560, API 35; cihaz değil; Tab A9 TalkBack bekliyor)
- Değişiklik: `audit/A11yAudit` birleşik semantik ağaçta üç kural denetler (48 dp dokunma alanı, ad, eylemsiz denetimde "devre dışı"). `A11yAuditTest` ekran matrisinin 27 ekranını telefon dikey ve tablet yatayda yazı 1,0'de kurar; `readerFocusOrderLeftPaneRightPaneBar` Compose'un gerçek geçiş değerlerini okur. `ContrastTest` (Robolectric) sabit ve dinamik şemaları, yüzeyleri ve okuyucu vurgularını ölçer. Ekran matrisi ile ortak sürücü `AuditDriver`'a taşındı.
- İlk koşu (kırmızı): kontrast 3/3 yeşil (bulgu yok; koyu anlatım bandıyla mutasyon kırmızı). Denetim: Ayarlar'da adsız 13 upstream anahtar ve 4 kaydırıcı; çevirmende 36/40 dp araç, kaynak ve dil satırı düğmeleri, 40 dp dil seçicileri, adsız giriş alanı dokunma düğümü; okuyucu sırası tablet yatayda satır satır panelden panele ("Sayfa 1, Çeviri 1, Sayfa 2 …"). İçindekiler alt sayfası telefon dikey 2,0'de tam yükseklikte durum çubuğunun altına giriyordu (test: üst 0 px, çubuk 32 px).
- Düzeltme turu 1: panel geçiş grupları, satır bütünüyle anahtar, adlı kaydırıcılar, 48 dp yuvalar (kart boşluğu geri alındı), giriş alanı dokunma kısayolu semantiksiz, alt sayfalar için ortak `sheetTopInsets`. Sonra: `A11yAuditTest` 4/4, `TocSheetTest` + `VoiceSettingsSheetTest` + `ReaderLayoutTest` + `ReaderScreenTest` + `SettingsAdvancedInstrumentedTest` + `LicensesScreenTest` 65 testten 63 yeşil; `LicensesScreenTest` iki test toplu koşuda "multithreaded access to SnapshotStateObserver" ile düştü, tek başına 3/3 yeşil (bu görevin dosyalarına dokunmuyor; sıra bağımlı test sorunu). Ekran matrisi 36/36 yeşil, kabul satırı 14 → 12 ("eylem kesik: düğüm" kapandı, listeden çıktı). Birim 1824/1825 (kırmızı yalnız önceden bilinen `LicenseIndexTest.rustCratesMatchCargoLock`). ktlint 0.
- Kullanıcı turu `~/OkumaHane-ekranlar/m5-m7/11-talkback` (5560'ta TalkBack, adb ile): odak kutusu ana sayfada ve Ayarlar > Gelişmiş'te tam genişlik anahtar satırında görüldü; uiautomator dökümünde upstream anahtar satırları artık işaretlenebilir, tam genişlik, 48 dp. adb ile verilen kaydırma hareketleri TalkBack'te güvenilir değil (bazıları çift dokunma oldu ve yarım taramalar açıldı); kitap → cümle → anlatım → içindekiler akışı emülatörde elle yürütülemedi. Gerçek TalkBack turu Tab A9'da bekliyor (TEST_PLAN).
- Room şeması değişmedi.

### Task 11 düzeltme turu 1 (birim + emülatör 5560, API 35; cihaz değil)
- Çevirmen kartı boşluğu eski değerinde (üst 8, alt 12 dp); 48 dp yuvalar yalnız düğme satırında kart boşluğuna taşar. Öncesi/sonrası `~/OkumaHane-ekranlar/m5-m7/11-talkback/duzeltme-1` (telefon dikey ve tablet yatay 1,0): kart içi dikey ölçüler aynı (etiket kart üstünden 82 px, kaynak düğmeleri kart altından 89–90 px).
- Ayarlar: 13 anahtar satırı tek `SettingsSwitchRow`; kaydırıcı adı değersiz, değer durum açıklaması. Yeni `SettingsSwitchRowTest` 3/3 (etikete dokunma ayarı değiştirir; bildirim ve dış depolama izin adımları korunur).
- `sheetTopInsets` gözlenen iç boşluklar ve yapılandırmayla yenilenir; `A11yAudit` kural belgesi "yerleşim yuvası"; odak sırası testi Compose iç kancası bulunamazsa sürümü söyleyen hata verir; `ContrastTest` opak satırları yüzey başına tekrarlamaz.
- Kanıt: `ContrastTest` 3/3; 5560'ta `SettingsSwitchRowTest` + `TocSheetTest` + `VoiceSettingsSheetTest` + `VoiceSheetLandscapeTest` + `A11yAuditTest` 34/34; ekran matrisi (çevirmen, ayarlar, gelişmiş, ses ayarları) 36/36; ktlint ve detekt yeşil. Koşu, yalnız bu turun değişikliklerini taşıyan temiz çalışma ağacından derlenen APK ile yapıldı.
- Ortam notu: 2ec5c62a v3 şemasını yerinde değiştirdi; 5560'taki eski veritabanı "Room cannot verify the data integrity" verdi. Eski dosya silinmedi, `databases/okumahane.db.pre-2ec5c62a` adıyla kenara alındı.
- Taşınan: `ScanExporter` "kullanıcı düzeltti" kuralı (güven 1,0) tarayıcı hattına devredildi.
- Bu tur Room şemasını değiştirmedi. v3 şeması ise bu turdan önce, 2ec5c62a'da yerinde değişti (düzeltme turu 2'deki not).

### Task 11 düzeltme turu 2 (birim + emülatör 5560, API 35; cihaz değil)
- Ayarlar: başlık + açıklama anahtarları (`SwitchRow`) `SettingsSwitchRow` kabuğunu kullanır (en az 56 dp). Satır, anahtar rolü ve dokunma tek yerde.
- Çevirmen kartı: kaynak satırının payı hap düğmeye göre kaldı. Araç düğmesine göre pay denendi; ekran matrisinde telefon dikey 2,0'de "Fransızca" satırı kesildi (temel derlemede kesilmiyor). 40 dp araç düğmesinin 2 dp taşması `TranslationCard` belgesinde ve DECISIONS'ta yazılı.
- Yeni `TranslationCardGeometryTest` (normal ve dar yoğunluk): kart kenarından etikete ve düğmelere en az kart boşluğu. Kırmızı → yeşil: araç düğmesi için sınır olmadan normal yoğunlukta 9,77 < 12 dp; kart boşluğu 0 mutasyonunda 2/2 kırmızı.
- DECISIONS: Task 11 TalkBack sapması "kullanıcı onayı bekler" notunu taşır.
- Kanıt: 5560'ta `TranslationCardGeometryTest` + `SettingsSwitchRowTest` + `SettingsAdvancedInstrumentedTest` + `A11yAuditTest` 12/12 (denetim bulgusu yok); ekran matrisi (çevirmen, ayarlar, gelişmiş) 36/36; ktlint ve detekt yeşil. Koşu HEAD 851182e4 + yalnız bu turun dosyalarını taşıyan temiz çalışma ağacından.
- Room uyarısı (bu turun değişikliği değil): v3 şeması sürüm artmadan üç kimlikle yayınlandı (9c277772 `c1cc93b3…`, 10ef41ef `f1061550…`, 2ec5c62a `8986d10a…`). Eski bir v3 derlemesi kurulu cihaz yeni APK ile kitaplığı açamaz ("Room cannot verify the data integrity"). Kalıcı çözüm (v4 + `MIGRATION_3_4`) Tarama şeridine aktarıldı; bu şeritte şema değişikliği yasak.
- Tab A9'a yeni APK kurmadan önce veritabanı yedeklenir (`run-as` yalnız debug yapıda çalışır; release yapı kuruluysa yedek alınamaz, kurulum ertelenir):
  1. `adb -s <TabA9> shell am force-stop dev.aliemree.okumahane`
  2. `adb -s <TabA9> exec-out run-as dev.aliemree.okumahane tar -cf - databases > okumahane-db-yedek.tar`
  3. Yedeğin boş olmadığını denetle (`tar -tf okumahane-db-yedek.tar`), sonra APK'yı kur.
  4. Kitaplık açılmazsa: yedek elde, `adb shell run-as dev.aliemree.okumahane mv databases/okumahane.db databases/okumahane.db.eski-v3` (5560'taki gibi; silme yok). Eski dosyadan veri aktarımı ayrı iştir; denenmedi.

## 2026-12-25 — TE Task 16 inceleme düzeltmeleri, tur 5 (birim + emülatör 5558; cihaz değil; Tab A9 bekliyor)

- Sayım sürerken başlık "Diğer sayfalardaki işaretler sayılıyor…" der; "Sonraki işaret" açık kalır. Sayım sonucu ekrana bir kez gelir; durum satırı sayfa sayfa yeniden okunmaz.
- "Sonraki işaret" her sonucu TalkBack'e bir kez söyler (aynı kelime de, "işaret yok" da). Görünmez 1 dp düğüm kaldırıldı.
- "Geri al" uzun süre ve kapatma düğmesiyle görünür; döndürmeden sonra yeniden sunulur; başarısız geri alma yeniden sunulur.
- Klavye açıkken başlık tek satıra iner, "PDF'i güncelle" gizlenir. 5558 yatay, yazı 1.3 ve 2.0: alan ve "Uygula" klavyenin üstünde (`~/OkumaHane-ekranlar/te/task16-fr5`). Yazı 2.0'da "Uygula"nın alt kenarı klavyeye değiyor; dokunma çalışıyor.
- Dışa aktarma ekranı "Metni incele" sayısını incelemeyle aynı kuralla sayar ve dışa aktarma bitince, durunca ya da hata verince yeniden sayar.
- Room v3 bu turda değişmedi. Önceki turdaki `user_words.display` sütunu yüzünden Tab A9'daki eski v3 veritabanı açılmaz: kurulumdan önce yukarıdaki yedekleme adımları uygulanır. Bekliyor: Tab A9, TalkBack ile kulakla deneme, telefon dikey turu.

## 2026-12-25 — M5–M7 Task 12: hata kataloğu, dize kapsama, park edilen küçükler (birim + emülatör 5560, API 35; cihaz değil; Tab A9 bekliyor)
- Commit'ler: dd51274b (katalog, indirme nedenleri, dize kapsama, iptal temizliği, 2¼ km), a262db93 (tur düzeltmesi: dil satırında tam hata metni).
- Birim: UserErrorsTest 11/11, ErrorViewTest 6/6, StringCoverageTest 3/3, TimeLimitedBookEngineTest 20/20, TurkishSpeechNormalizerTest 15/15, LibraryViewModelTest 14/14. Tam birim 1865/1866; kırmızı tek test önceden kırmızı olan `LicenseIndexTest.rustCratesMatchCargoLock`. RED kanıtı: yeni normalizer ve motor testleri eski kodda 4 hata; Türkçesi eksik 12 anahtar; kamera reddi başlığı testi eski kodda kırmızı.
- Emülatör 5560: CancelLeavesNoPartialFilesTest 5/5, ReaderScreenTest hata görünümü 2/2, MalformedPdfTest geçti. `CameraPermissionGateTest.galleryStaysAvailableWhenDenied` bu görevden önceki kodla da kırmızı (temel commit'le doğrulandı); bu göreve ait değil.
- Kullanıcı turu `~/OkumaHane-ekranlar/m5-m7/12-hatalar/` (tablet yatay; telefon dikey yazı 1,3): bozuk PDF ve parolalı PDF içe aktarma iletileri, dosyası silinmiş kitapta okuyucu hata görünümü (Kapat, Kitaplıktan kaldır çalıştı), uçak modunda indirme, kamera reddi. Turda bulunan kusur: sistem bildirimi metni iki satırda kesiyordu ve dil adı İngilizceydi; a262db93 ile kapandı. Gerçek cihazda (Tab A9) tekrar: bekliyor.
- Düzeltme turu 2: "Sayfa görünümünde kal" bölmeyi yalnız bu açılışta gizler, kitabın ayarını yazmaz. OCR süre aşımı ve bellek yetmemesi "yazı okunamadı" demez, "biraz bekleyip yeniden deneyin" der. Açılmayan arşiv internet önerisi almaz; dil listesi hatası "Paket" demez. Belge çevirisi ham istisna metni göstermez. hunspell-tr Lisanslar satırı MIT (commit 90d96b05), metin `assets/licenses/hunspell-tr.txt`; derleme betiği paketin yanına lisans dosyası yazar (yerel koşuyla görüldü). Birim: UserErrorsTest 15/15, TimeLimitedBookEngineTest 21/21, BookTextViewModelTest 65/65, StringCoverageTest 4/4, ErrorViewTest 6/6, LicenseIndexTest 12/13 (önceden kırmızı `rustCratesMatchCargoLock`). Üç yeni test, kod geri bozulunca kırmızı. Emülatör 5560: TranslationPaneTest 43/43. ktlint temiz. Bekliyor: cihazda belge çevirisini iptal edip hemen yeniden başlatma; Tab A9.

## 2026-12-25 — Osmanlıca O1 Task 8: Room göçü 3 → 4, Osmanlıca şeması (Mac birim/Robolectric + emülatör 5558 enstrümantasyon; cihaz değil; Tab A9 bekliyor)
- Commit: 37a12465. Şema 4: `book_settings.otaLayer` (null) ve `trustTextLayer` (0), `scan_sessions.language` ('tr'), yeni `ota_fixes` (kitap silinince kademeli silinir, `index_ota_fixes_book_page`) ve `ota_user_lexicon`. `PageText` isteğe bağlı `wordLevels` ve `gate` alanlarını taşır; eski JSON okunur, yeni sütun yok.
- `MIGRATION_3_4` CREATE metinleri `4.json` `createSql` ile karakter karakter aynı (betikle karşılaştırıldı). `3.json` değişmedi.
- Testler: `OttomanDaoTest` 5 ve `PageTextJsonTest` 2 önce derleme hatasıyla kırmızı, sonra yeşil; `library.data.*`, `library.text.*`, `library.ottoman.*` birim testleri 342 geçti, 0 hata. `OkumaHaneMigrationTest` emülatör 5558'de 8/8 OK (`migratesToOttomanKeepingRows`, `otaFixesCascadeOnBookDelete`, `migrates1ToLatest` yeni). ktlint 0, minSdk grep boş.
- Yedek: `okumahane.db*` iki yedek kuralında zaten dışlı; yeni tablolar yedeğe girmez, ek iş yok.
- Not: emulator-5556 çalışmıyordu; enstrümantasyon 5558'de koştu. Bu sürümü kuran cihazda v4 olmayan eski bir APK kurulursa Room sürüm düşürmeyi reddeder (uygulama verisi silinmeden açılmaz).
- Düzeltme turu 1: şema 3 sürüm artırılmadan üç kez değişmişti (ilk 3: `scan_pages.quadQuality`, `scan_pages.pendingDeleteAt`, `user_words.display` yok). İlk tarama derlemesini kuran cihaz `MIGRATION_3_4` sonrasında doğrulamada çöküyordu. Göç artık bu üç sütunu yalnız eksikse ekler. Yeni test `migratesFirstV3TablesToOttoman` (ilk 3 tabloları, c1cc93b3) önce KIRMIZI (scan_pages doğrulama hatası), sonra yeşil; `OkumaHaneMigrationTest` emülatör 5558'de 9/9 OK. Sözlük sürümü: her `put` saklanan zamanı en büyük zamandan en az bir fazla yazar; aynı milisaniye veya geri alınan saatte de sürüm artar (`versionRisesOnSameOrEarlierTime`). `library.data.*` birim 30/0, ktlint 0, `4.json` değişmedi.

## 2026-12-25 — Osmanlıca O1 Task 9: Osmanlıca sayfa metni yolu (Mac birim/Robolectric + emülatör 5558 turu; cihaz değil; Tab A9 bekliyor)
- Değişiklik: `OttomanPacks` (paket kimlikleri, tanıyıcı seçimi: kurulu `ota-rec` → katalog Arapça v5 → yok; ölçülen PP-OCRv5 mobil algılayıcı öncelikli), `OttomanPrintedRecognizer` (`ottoman-print`, sürüm `<seçim>:<boyut>`), `OttomanPageOcr` (mantıksal sıra, RTL harf kenarları, `wordLevels`, `ota:<seçim>`). `PageTextSource` Osmanlıca kitapta: metin katmanı `OttomanTextGate`'ten geçer ya da kitap katmana güvenirse `TEXT`; değilse sayfa görüntüsü Osmanlıca tanıyıcıyla okunur (`OCR`, kapı sonucu ve kelime düzeyleriyle). Önbellek anahtarı `:ota:<seçim>`; tanıyıcı kurulunca sayfa yeniden okunur. `recognizeAgain` satırı siler ve OCR'ı zorlar. Pano "Paketi indir" Osmanlıca kitapta Arapça v5 tanıyıcı, anahtar ve ölçülen algılayıcıyı (yaklaşık 3,5 MB) özet tablosuyla doğrulanmış indirmeyle getirir.
- Rust: `ota/ocr.rs` yerel `word_level`, `merge_line_fragments`, `split_tall_boxes` kopyaları silindi; ortak `scan::word_level` ve `merge_and_split_lines` çağrılıyor. Ölçüm (Mac, arabic-v5): S3 CER 0,1678 → 0,1674 (kamu malı, 30 sayfa, insan doğrulaması yok), S1 550 satır 0,1792 → 0,1792, CI duman 0,2255 → 0,2255 (sentetik CER iyimserdir). Fark yok sayılır.
- Testler: birim/Robolectric tam koşu 1922 test, 1 hata (`LicenseIndexTest.rustCratesMatchCargoLock`; `Cargo.lock` d73e4edf'de değişti, lisans dizini yenilenmedi; bu görevle ilgisiz). Osmanlıca yönlendirme testleri bozuk kodla (mutasyon) 10 kırmızı, düzeltilmiş kodla yeşil. Rust `ota::` 179 geçti / 7 yok sayıldı; `ota_eval` 26; `scan::handwriting` 35. ktlint 0, minSdk grep boş, `Cargo.lock` `+name` 0.
- Tur (emülatör 5558, tablet yatay; cihaz değil), `~/OkumaHane-ekranlar/osmanlica/task-9/` 12 görüntü: Rübâb-ı Şikeste (1910, IA) s. 28'in gizli OCR katmanı kapıdan geçmedi (Arap payı 0,81, sayfa görüntüsü üstünde); tanıyıcı yokken katman "OCR paketi kurulursa daha iyi okunur" notuyla kaldı. Mecelle (1887, IA) kitabında "Paketi indir" üç dosyayı indirdi; s. 20–23 Osmanlıca tanıyıcıyla okundu (`ota:arabic-v5`, sayfa başına 110–124 kelime düzeyi). Rübâb s. 28 kurulumdan sonra yeniden okundu. Telefon dikey, `fontScale` 1,3/2,0 ve TalkBack bu görevde yeni arayüz olmadığı için koşulmadı (Task 13/15/17).
- Açık: çok sütunlu sayfada sütun koruması yok (aşağıda DECISIONS); Osmanlıca OCR sayfasında üst bilgi/sayfa numarası ayrılmıyor; kelime düzeyleri henüz panelde gösterilmiyor (Task 13/15).
- Düzeltme 1: Osmanlıca OCR sayfayı 150 dpi'de çiziyor (önce en az 200 dpi, IA taramasında 2600 px). Uygulamanın girdisiyle (renkli JPEG q95, aynı boyut, poppler çizimi) S3'ün İntibâh/Mecelle/Rübâb 25 sayfasında arabic-v5 CER 0,190 → 0,137, birleşik WER 0,564 → 0,491; tepe bellek (Mac, 25 sayfalık koşu) 991 → 430 MB. Ölçek bu 25 sayfada seçildi; ayrı tutulan Hülâsa 5 sayfasında 150 dpi 0,127 (200 dpi ile aynı). Kamu malı, insan doğrulaması yok. Önceki satırdaki 0,1674 S3 değeri 200 dpi gri PNG ile ölçülmüştü; uygulamanın o günkü girdisini yansıtmıyordu. Latin önsöz sayfası artık Arapça tanıyıcıya gitmiyor; "yeniden tanı" isteği OCR hatası ve eşzamanlı okumada kaybolmuyor; Osmanlıca kitapta katalogdaki Arapça OCR önerisi çıkmıyor; indirme boyutu algılayıcıyı içeriyor; açılım sayfasında `OK` → `CHECK`. Testler: yeni testler eski kodla 9 kırmızı, yeni kodla yeşil; text/ottoman/translate/PackDigest 558 test yeşil; ktlint temiz. Emülatör turu bu turda yapılmadı (5556 kapalı); Task 10 turunda bekliyor. Tab A9 bekliyor.
- Düzeltme 2 (birim/Robolectric + emülatör 5558; cihaz değil; Tab A9 bekliyor): resim sayfası tanıyıcısızken eksik paketi `ota` olarak bildirir (önce `ar`; anlatım bu kodu katalogdaki Arapça öneriye, yani yanlış pakete götürüyordu). Osmanlıca kitapta her OCR paketi isteği, gelen kod ne olursa olsun Osmanlıca tanıyıcıyı indirir. Eski Arapça yazı tipiyle dizilmiş PDF (cp1256 baytları cp1252 okunur: `Çíáå ÇäÓÇä`) artık Latin katman sayılmaz: Latin harfi yalnız ASCII, Türkçe/akademik harfler (`çöüâîû`, Latin Genişletilmiş-A, Latin Genişletilmiş Ek) sayılır; böyle sayfa kapıya, oradan OCR'a gider. Güvenilen kitapta "yeniden tanı" sonucu kalıcıdır (`ocr-11-ota-forced`). OCR'ı başlamamış sıradaki okuma "yeniden tanı" ile düşürülür (sayfa iki kez okunmaz). Tanıyıcı yokken bekleyen istekte tutulan katman önbellekten okunur. Önbellek sürümü algılayıcı dosya adını ve boyutunu da içerir (`arabic-v5:<boyut>:<algılayıcı>:<boyut>`); bu yüzden Osmanlıca sayfalar bir kez yeniden okunur. Tanıyıcı hazır mı sorusu artık katalog dizinini ayrıştırmaz. Testler: yeni 6 test önce kırmızı (uygulama HEAD'e döndürülerek, 6 hata), tam birim koşusu 1956/0, ktlint 0. Tur (5558, tablet yatay, `~/OkumaHane-ekranlar/osmanlica/task-9-r2/` 2 görüntü): Rübâb-ı Şikeste s. 28 (IA taraması) 150 dpi yoluyla yeniden okundu; kayıt `ocr-11-ota:ota:arabic-v5:2178136:PP-OCRv5_mobile_det_int8.mnn:1324660` (ölçülmüş algılayıcı). "Yeniden tanı" arayüze bağlı olmadığı için cihazda denenemedi (bekliyor, Task 10/13). Bilinen sınır: arabic-v5 `چ`'yi sık sık `ج` okur (150 dpi koşusunda 104 `چ`'den 64'ü; ayrı tutulan Hülâsa'da 22 karışma): `ایچون` → `ایجون`, `هیچ` → `هیج`; düzeyler kalibre olmadığı için bunlar OK görünebilir. Düzeltme Task 13/15 sözlük adımında öncelikli.

## 2026-12-25 — M5–M7 Task 14: 4 GB bellek bütçesi doğrulaması (birim + emülatör 5560, API 35, 3 GB RAM; cihaz değil; Tab A9 bekliyor)
- Bellek ajanının işi develop'ta: `PageBitmapCache.halve()/restore()` (04fff787), `EngineMemoryGovernor` ve `release_book_ocr_cache`. Önbellek katmanına dokunulmadı.
- `MemoryBudgetTest` 5/5 (Robolectric; `android.util.LruCache` için). Sayfa önbelleği bellek sınıfı 192–512 MB'ta 16–64 MiB arasında kalır; yarılama tam geri gelir, iç içe yarılama aynı sayıda geri alma ister. Mutasyon (üst sınır 96 MiB, geri almada 1 bayt eksik) 4/5 kırmızı. `PageBitmapCacheTest` 3/3.
- `tools/perf/mem_scenarios.sh <cihaz> <paket> [S1..S5]`: saniyede bir `dumpsys meminfo` TOTAL PSS ve Native Heap tepe değeri, CSV. Senaryo bir sürücü betiğiyle (`DRIVER_DIR/S<n>.sh`) ya da elle yürütülür. S5 sistemin reddettiği düzeyi NOT_SENT, hazırlığı başarısız sürücüyü DRIVER_FAILED yazar.
- Ölçüm emülatör 5560'ta (3 GB RAM, `heapgrowthlimit` 192m, x86_64). Değerler yol göstericidir; Tab A9 için üst sınır değildir (DECISIONS). 4 GB AVD çalışmıyordu; RAM yetersizliği yüzünden yenisi açılmadı.

| Senaryo | Ne yapıldı | Tepe TOTAL PSS | Tepe Native | Bütçe | Sonuç |
|---|---|---|---|---|---|
| S1 | Jekyll (81 s.), çeviri paneli açık, anlatım çalıyor, 10 sayfa ileri | 584 MB | 434 MB | 900 MB | uygun |
| S2 | anlatım duraklatılmış, canlı kamera çevirisi 1 dk, "Dondur ve çevir" | 432 MB | 271 MB | 900 MB | uygun |
| S3 | tarayıcı 50 sayfa çekim / "PDF yap" (Resim + metin, 50 sayfa OCR) | 222 / 352 MB | 76 / 197 MB | 900 MB | uygun |
| S4 | Osmanlıca kitap + panel | — | — | 900 MB | bekliyor (Osmanlıca paneli henüz develop'ta değil) |
| S5 | taranmış Pinocchio, OCR yüklü; RUNNING_CRITICAL sonra HOME + BACKGROUND | 687 → 181 → 168 MB | — | düşüş ≥ 5,9 MB | uygun (düşüş 519 MB) |

- S5 günlüğü: RUNNING_CRITICAL'da `Released [OCR]; native heap 200 MiB`, ardından `Released [TRANSLATION, SPEECH]; native heap 55 MiB`. OCR modeli diskte 7,4 MB; bellekteki OCR payı bundan çok büyüktür (çalışma alanı ve sayfa görüntüleri).
- Aşım yok; kod düzeltmesi yok. CSV: `$S/m57/mem.csv`. Ekranlar: `~/OkumaHane-ekranlar/m5-m7/14-bellek` (5 PNG).
- Gözlem: emülatörde S5 hazırlığında süreç ana ekranda açılınca çeviri (es, tr) ve ses motoru da yüklü bulundu (yeni süreçte ~300 MB). Bütçe içinde; nedeni bu görevde araştırılmadı.
- Açık: S4 Osmanlıca lane'i paneli bitirince; Tab A9 değerleri TEST_PLAN'da bekliyor.
- Düzeltme turu 1 (betik; cihaz değil): S1–S4'te erken biten sürücü `DRIVER_FAILED`; S5 OCR boyutu okunamazsa `NO_MODEL_SIZE` (iç dizin `run-as` ile, dış dizin `Documents/<paket>` ve `Android/data/<paket>/files`; ya da `OCR_MODEL_MB`), günlükte OCR bırakma satırı yoksa `NO_OCR_RELEASE`. S5 CSV satırı gerçek örnek sayısını yazar; tepe/bütçe sütunları S5'te boş, değerler notta. Sahte adb ile 5 yol denendi (NO_MODEL_SIZE, NO_OCR_RELEASE, OK ×2, DRIVER_FAILED); 5560'ta `date` + `logcat -T` + etiket araması ve `run-as du` (ocr 1740 KB, ppocr 5844 KB) doğrulandı. Tam S5 koşusu yeniden yapılmadı.
- Düzeltme turu 2 (betik; cihaz değil): ölçüm yoksa ortalama boş kalır (`settled` önce örnek sayısını yazar); S5 başta süreç yoksa `NO_DATA`, RUNNING_CRITICAL ya da BACKGROUND sonrası süreç yoksa `PROCESS_DIED` (önceden 0 MB sayılıp tüm PSS düşüş olarak geçebiliyordu). Aynı günlük penceresinde `Releasing OCR failed` varsa `OCR_RELEASE_FAILED`. Pencere bir sonraki tam cihaz saniyesinden başlar (`date +%s`, `logcat -T <epoch>.000`); aynı saniyedeki önceki bırakma sayılmaz. S1–S4'te sürücü yalnız DURATION dolunca betik durdurduysa (SIGTERM, 143) geçer; başka her sıfır dışı çıkış (sinyal dahil) ve `MIN_SAMPLES` (3) altı örnek `DRIVER_FAILED`. Sahte adb ile 11 yol denendi (S5: OK, NO_DATA, BACKGROUND sonrası ölüm, CRITICAL sonrası ölüm, OCR_RELEASE_FAILED, NO_OCR_RELEASE; S1: çıkış 3, SIGSEGV 139, hemen çıkış 0, DURATION'da durdurma, elle); 5560'ta epoch `-T` ve erken satırın dışarıda kalması doğrulandı. Tam S5 koşusu yeniden yapılmadı.
- Düzeltme turu 3 (betik + `EngineMemoryGovernor` günlük satırı; emülatör 5560): kırpma bırakması artık `Released [OCR] [] on trim level 15; …` yazar, boşta zamanlayıcı bırakması `on …` yazmaz. S5 yalnız `on trim level 15` satırını sayar; önceki betik 20 sn boşta bırakmasını da kanıt sayabiliyordu (sahte adb: eski betik boşta satırıyla `OK`, yeni `NO_OCR_RELEASE`). Cihaz saati okunamazsa `NO_CLOCK` (pencere epoch 1'den açılmaz). PID ölçüm başında ve sonunda okunur; değişirse `PROCESS_DIED` (yeniden başlayan küçük süreç düşüş sayılmaz). `am send-trim-memory` başarıda hiçbir şey yazmaz; her çıktı reddedilme sayılır (`NOT_SENT`). S1–S4 sürücüsü kendi süreç grubunda çalışır; ölçüm bitince bütün grup durdurulur (sahte sürücüyle: eski betikte artık `sleep` çocuğu yaşıyordu, yenisinde ölüyor). `EngineMemoryGovernorTest` 27/27 (yeni test önce kırmızı), bellek paketi 53/53; ktlint kendi dosyalarında temiz. Sahte adb ile 7 yol: S5 OK, NO_OCR_RELEASE (yalnız boşta satırı), NO_CLOCK, PROCESS_DIED (PID 123 → 999), NOT_SENT ("Unknown error: failed to set trim level"); S1 DURATION'da durdurma ve erken çıkış, ikisinde de çocuk süreç kalmadı.
- S5, 5560'ta güncel betik ve yeni APK ile (taranmış Pinocchio, yeni süreç, OCR yüklü): 664,9 → 172,6 (RUNNING_CRITICAL) → 159,2 MB (BACKGROUND), düşüş 505,7 MB, günlük `Released [OCR] [] on trim level 15; native heap 191 MiB`, `Releasing OCR failed` yok → `OK`. İlk deneme `NO_OCR_RELEASE` verdi: sürücü 12 sayfa ilerlemişti, kırpma geldiğinde OCR hâlâ sıradaki sayfaları okuyordu ve meşgul motor doğru olarak bırakılmadı; aynı süreçte OCR 22:12:00'de boşta zamanlayıcıyla `Released [OCR] []; …` yazdı (yeni satır biçiminin cihazda ayrıştığı görüldü). Sürücü (yerel, depoda değil) 2 sayfa ilerleyip OCR 4 sn sessiz kalınca ölçümü başlatır. CSV: `$S/m57/mem-r3.csv`. Tab A9 koşusu bekliyor.

## 2026-12-25 — Tarama Task 19: canlı köşe önizlemesi, otomatik çekim, çizgili kâğıt ayarı (Mac birim + emülatör 5558; cihaz değil; Tab A9 bekliyor)
- Commit'ler: e2a18bae (sabit köşe algılayıcı), 29258ead (canlı önizleme, otomatik çekim, çizgili kâğıt ayarı), bu belge commit'i.
- Bütçe kapısı (`ScanBenchActivity`, 5558 arm64 emülatör, API 35): 640×480 RGBA `detect_quad_rgba` medyan 49 ms, en yavaş 51 ms (50 kare). Sınır 150 ms; kapı geçti. Kare başı PSS değişimi +15 KB (50 karede 160 992 → 161 781 KB; tek koşu, sızıntı olup olmadığı cihazda uzun koşuyla bakılmalı). Emülatör sayısı cihazı temsil etmez.
- Kotlin: `StableQuadDetectorTest` 8/0 (önce 6 kırmızı), `LiveQuadAnalyzerTest` 4/0, `HandwritingRecognizerTest` 6/0, `ScanCaptureViewModelTest` 38/0, `CameraControllerTest` 3/0. Yeni ayar ve sürüm testleri kodsuz kırmızıya düştü (3 test). ktlint ve minSdk taraması temiz.
- Emülatör 5558: `LiveQuadTest` 3/3 (atlama yok: kamera kare verdi), `ScanCaptureScreenTest` 13/13.
- Tur (5558, telefon dikey + tablet yatay, yazı 1,3; `~/OkumaHane-ekranlar/te/task19/`): canlı çerçeve önizlemede çizilir (zayıf çerçeve kesik çizgi); menüde "Otomatik çek" (kapalı) ve El yazısı türünde "Çizgili kâğıt çizgilerini yok say" (açık); otomatik çekim açıkken "Sabit tutun. Fotoğraf kendiliğinden çekilecek." görünür ve sabit sahnede fotoğraf kendiliğinden çekildi. Emülatörün sahte kamera sahnesi kendi kendine kaydığı için kabulden sonra ikinci sayfa da çekildi (sahne değişti); aynı sayfanın iki kez çekilmemesi yalnız birim testiyle kanıtlı. Tur sayfaları silindi, otomatik çekim kapatıldı.
- Bekliyor: gerçek kamerada canlı çerçevenin önizlemeyle hizası, pil/ısı, otomatik çekimin gerçek sayfada davranışı (Tab A9).
- Düzeltme turu 1 (faa867b3): analiz YUV'ye geçti (yalnız kabul edilen karenin Y düzlemi gri RGBA olur); analiz kontrol penceresinin arkasında da çalışır, bu sırada çerçeve çizilmez; çekilen sayfa ancak %1,5'ten çok oynayınca ya da ≥500 ms kadraj dışında kalınca yeni sayılır; kare boşluğu çekilen sayfayı korur; algılayıcı ekran yeniden kurulmasına dayanmak için görünüm modelinde. Birim: `StableQuadDetectorTest` 14/0, `LiveQuadAnalyzerTest` 5/0, `ScanCaptureViewModelTest` 39/0; 5558 `LiveQuadTest` + `ScanCaptureScreenTest` 17/17 iki kez. Tur (`~/OkumaHane-ekranlar/te/task19-fr1/`, yazı 1,3): emülatörün sanal sahnesinde çerçeve dörtgenler arasında atlıyor (genişlik 174–296 px, bir karede yok), 10 sn'de otomatik fotoğraf çekilmedi. Kararsız çerçeve için doğru, ama gerçek kamera yolu emülatörde kanıtlanamadı. Tab A9 gerçek kitap testi bekliyor.
- Düzeltme turu 2 (aa39a584): kalıcı hatada (yer yok, taslak dolu, depolama) otomatik çekim sabit sayfada bir kez dener, sonra "Otomatik çekim şu an çalışmıyor" der; kameranın yazamaması gibi geçebilecek hata arka arkaya en çok iki deneme verir. Yeniden açılan taslak kadrajdaki ilk sayfayı çekilmiş sayar. "Fotoğraf çekildi" bildirimi köşe kontrolü kapandıktan sonra 2,5 sn görünür. "Bu sayfa çekildi" ipucu deklanşörü de anar. Canlı kare kopyası satır tamponu ayırmaz. Birim (temiz çalışma ağacı, yalnız bu commit): `StableQuadDetectorTest` 19/0, `ScanCaptureViewModelTest` 42/0 (dolu depolama + sabit sayfa: 10 sn'de tam 1 deneme; kamera yazma hatası: 2 deneme; yeniden açılan taslak: 0 çekim), `LiveQuadAnalyzerTest` 5/0, `CameraControllerTest` 3/0, `HandwritingRecognizerTest` 6/0; mutasyon (her hata sayfayı geri verir + ilk sayfa harcanmaz) 7 testi kırmızıya düşürdü. ktlint temiz; enstrümanlı test kaynakları derleniyor. Emülatör enstrümanlı koşusu ve tur bu turda yapılmadı (ortak ağaçta başka şeritlerin yarım işi derlemeyi bozuyordu); bekliyor.

## 2026-12-25 — Osmanlıca O1 Task 10: panelde Orijinal katman, işaretler ve notlar (Mac birim/Robolectric + emülatör 5558; cihaz değil; Tab A9 bekliyor)
- Panel: Osmanlıca kitapta Arap harfli her cümle sağdan sola, 1,15× boyut, 1,6 satır aralığı, `LocaleSpan("ar")` ile çizilir. CHECK kelime sarı alt çizgi + "?", UNREADABLE kelime kırmızı kesik çerçeve + "!" taşır; TalkBack kelimeden sonra "kontrol et" / "okunamadı" der. Tanınan sayfada "Otomatik tanıma · N kelime kontrol bekliyor" özeti; kapının reddettiği katmanda not + "Metin katmanını kullan"; Arapça/Farsça alıntıda "… alıntı — aktarılmadı" notu; Görünüm menüsünde "Yeniden tanı". Osmanlıca kitap çeviri motoruna hiç gitmez.
- Testler: `OttomanSegmentViewTest` 7/0 (önce 4 kırmızı), `BookTextViewModelTest` yeni 5 test (mutasyonda 4 kırmızı), translate/reader/ottoman/text paketleri 711/0; `OttomanOriginalLayerTest` 6/6 emülatör 5558 (Compose düzeyi; sentetik sayfa metni segmenter + işaret eşlemesinden geçer, PDF uçtan uca değil). ktlint 0.
- Tur (5558, emülatör, cihaz değil; `~/OkumaHane-ekranlar/osmanlica/O1/`, 10 ekran): Rübâb-ı Şikeste s.28 (IA 1910, gizli OCR katmanı kapıda reddedildi) tablet yatay ve telefon dikey; 82 kelime kontrol bekliyor; "Yeniden tanı" sayfayı yeniden OCR'ladı; yazı 2,0 ve uçak modunda akış çalıştı. Turda bulunan hata: telefonda sabit notlar metne bir satır bırakıyordu → notlar listeyle birlikte kayıyor (ff59a5dd).
- Bekliyor: üç sentetik PDF ve 3 S3 sayfasıyla tam O1 turu, tablet yan yana/telefon alt alta karşılaştırması, TalkBack sesli tur, O1 ölçümleri (algılama doğruluğu, kapı oranları — Step 6), Tab A9.
