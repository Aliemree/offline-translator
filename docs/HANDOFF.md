# Devir notu (handoff) — OkumaHane

Son güncelleme: 2026-12-27 (tur 2 düzeltmeleri, push 5). Bu dosya bağlam sıkıştırması veya yeni oturum sonrası işin kaldığı yerden sürmesi içindir. Önce bunu, sonra `docs/PROGRESS.md` ve `docs/DECISIONS.md`'yi oku.

## EK SESLER — 2026-12-27 (EN GÜNCEL; push yok)
- Anlatım: virgül 200 ms, cümle 500 ms, paragraf 800 ms; her Türkçe ses ayar 1,0'da ~122 kelime/dk (`NarrationPace`). dfki varsayılan.
- İsteğe bağlı sesler Antalia-2 Mini ve EMA Lightning: kod hazır, paketler `~/OkumaHane-release/voices-tr-v1/` (antalia_tr_v1.zip, ema_tr_v1.zip). `ExtraVoices.RELEASED_FILES` boş: yükleme kullanıcı onayı bekliyor; onaydan sonra GitHub Release `voices-tr-v1`'e yükle, `RELEASED_FILES`'a iki dosyayı ekle.
- Ayrıntı: PROGRESS ve DECISIONS 2026-12-27 girdileri. Tab A9'da dinleme ve bellek ölçümü bekliyor.

## MOLA — 2026-12-27 gece (EN GÜNCEL; önce bunu oku)
- CI 52157734981 (74ec55d3) 7/7 yeşil. Çalışma ağacı temiz. Ajan ya da iş akışı çalışmıyor. Diskte 43 GB boş.
- Sesler: dfki varsayılan; Antalia ve EMA yayımlı (voices-tr-v1). Supertonic 3 (erkek/kadın) kodda var, `RELEASED_FILES` dışında. Paket `~/OkumaHane-release/voices-tr-v2/supertonic_tr_v1.zip` (136 991 133 B, SHA-256 85f58b54…6a6298, Open RAIL-M). Yüklemeyi kullanıcı yapar; sonra geri indirip doğrula ve `ExtraVoices.RELEASED_FILES`'a ekle.
- Dönüşte sıra (docs/ROADMAP.md): (1) Tab A9'dan gelen hatalar: dokunulan cümleden okuma ve konumu tutma; paragraf içi okuma sırası (her PDF'e dayanıklı); İbranice ve Farsça paket indirme ve onarma. (2) Lens sekmesi (sol çubuk: Kitaplık · Çevir · Lens). (3) İsteğe bağlı Gemini OCR (kullanıcının anahtarı, bir kez rıza). (4) Osmanlıca ve İbranice eksiksiz geliştirme.
- Kullanıcı test kitapları hazırlayacak; kişisel kitaplar yalnız Mac'te kalır.
- Bekleyen kararlar: çeviri modeli yolu (`~/OkumaHane-ekranlar/ceviri-kalitesi/OZET.md`), el yazısı OCR iyileştirmesi.
- Ekran görüntüleri kullanıcı isteğiyle silindi; raporlar (.md) ve ses örnekleri `~/OkumaHane-ekranlar/` altında duruyor.

## TESLİM — 2026-12-27 akşam (EN GÜNCEL)
- Kod tamam; CI 52116938395 (f57da890) 7/7 yeşil. Yayımlı paketler: wordlist-tr-v1, ota-rec-kraken-v1, voices-tr-v1 (Antalia, EMA). ota_lex_v1 yayımlanmadı (kapılar).
- Sesler: tüm Türkçe sesler ~122 kelime/dk, virgül 200 ms, cümle sonu 500 ms, paragraf 800 ms; dfki varsayılan, Antalia ve EMA isteğe bağlı.
- Bekleyen: gerçek Galaxy Tab A9 testi (dinleme, bellek, pil). Gemini anahtarı yalnız `~/.config/okumahane/gemini_key` dosyasında; depoda yok.

## SON DURUM — 2026-12-27 (EN GÜNCEL; önce bunu oku)
- Push 5: `81dd3424..42a3bce4` develop; CI 52049235806. Push 4 (52039601764) sonucu: emülatör testleri ve release derlemeleri yeşil; kırmızılar giderildi (UnicodeScripts Unicode 15 Arapça aralıkları, ota_eval `*_reason` alanları). `htr-smoke` zaman aşımı ağdan: git alt modül indirmesi 55 dk sürdü; kod hatası değil.
- Tur 2 (400 satır, `~/OkumaHane-ekranlar/tur-2/`): kritik + önemli bulgular kapandı ya da DECISIONS'ta kabul edilen sınır. Denetim: `OZET-duzeltme.md`; sonradan kapanan kanıtlar `duzeltme-kanit.md`, bellek `duzeltme-bellek.md`, ses silme onayı `duzeltme-ses-sil/`.
- Bellek (55abf7c3): algılayıcı en çok 1225×1225 px okur, sınıflandırıcı 16 şeritlik gruplar, kitap ve Osmanlıca OCR motorları birlikte tutulmaz. Takvîm tepe PSS 1296 → ~516 MB; anlatım sınırlı, sızıntı yok.
- Paketler (2026-12-27, kullanıcı onayı): Türkçe kelime listesi ve Kraken tanıyıcı GitHub Release'te yayında, uygulama ikisini de teklif eder (334367e8, 533f568b). B-G4-12 emülatör 5558'de kapandı. Osmanlıca sözlük paketi yayımlanmaz (kapılar geçmedi).
- Sonraki adımlar: (1) CI tam yeşil; kırmızı varsa kök nedenle düzelt, tekrar push. (2) tabA9 (5554): CI imzalı release APK'yı `install -r` ile kur (kaldırma yok); v2 kitaplığın v4'e geçişte korunduğunu ve kritik akışları kontrol et. (3) Kullanıcıya tek mesaj: GitHub Release yüklemeleri (ota_rec_kraken_v1.zip, Türkçe kelime listesi; sözlük paketi kapıdan geçmediği için önerilmez) dosya adı, boyut, SHA-256, kaynak ve lisansla; kişisel test PDF'lerinin geri konması. (4) Ek Türkçe sesler en son (kullanıcı dinler).
- Yük kuralı: en çok 2 ajan + 2 emülatör; worktree ve yeni cargo target yok; diski 15 GB üstünde tut.

## SON DÜZELTMELER — 2026-12-26
- Sözlük isabeti kapıya bağlandı, yer tutucu dil değişimini izler, tanıyıcı silme metni düzeldi, kitapta arama klavyeyi kapatır ve yatay tablette 3 sonuç gösterir, okuma düzeltme sayfasında Kaydet klavyenin üstüne kayar. Birim 2 448/0; 5558 `ReaderToolsTest` 7/7, `library.ottoman` 48/48. Ayrıntı PROGRESS "Kilometre taşı öncesi son düzeltmeler".
- Sonraki adım: tek push (`git push origin develop`) ve CI; Tab A9 listeleri bekliyor.

## SON TEMİZLİK — 2026-12-26 (push yok)
- HEAD 0ff73ab3: rustfmt ve clippy temiz, release NewApi lint'i temiz (30 API 24 çağrısı giderildi), birim 2 443/0, Rust 519/0 ve 508/0 (`ota`), emülatör 5558 `library` 398/398. Ayrıntı PROGRESS "Kilometre taşı öncesi son temizlik".
- Sonraki adım: tek push (`git push origin develop`) ve CI; Tab A9 listeleri bekliyor.

## SÜRÜM 1.0.0 HAZIR — 2026-12-26 (M5–M7 Task 21; push yok; EN GÜNCEL)
- `versionCode 34`, `versionName 1.0.0`; `CHANGELOG.md`; teslim raporu `docs/TESLIM_RAPORU.md`; kabul matrisi ve `21-kabul` turu `docs/TEST_PLAN.md` sonunda.
- Yerel kanıt: birim 2 365/0, Rust 510/0, ktlint/detekt geçti; emülatör 5560 `security` 5/5, `audit` düzeldi, `library` 392/394 (2 bilinen). Ayrıntı PROGRESS "Task 21".
- Sonraki adımlar (sırayla): (1) son inceleme; (2) tek push (`git push origin develop`) + `gh run watch --exit-status`; APK boyut kapısını ölç (TE bitiş notu); (3) release APK imza SHA-256 = `OKUMAHANE_CERT_SHA256`; (4) güncelleme testi release APK ile (Task 21 Step 7); (5) GitHub Release sorusu kullanıcıya (STOP); (6) Task 22 ek Türkçe sesler (kullanıcı dinler); (7) Tab A9 turu, `docs/TEST_PLAN.md` listeleri.
- Kullanıcıya sorulacak: "yok" maddeleri bu sürümde mi sonra mı (favori, not, EPUB, otomatik kaydırma, okuyucu içi sözlük, kadın/erkek ses); doğrulanamayan lisanslar (THIRD_PARTY); katalog JSON ana iş parçacığı kararı.
- Kılavuz bölüm 13 (Osmanlıca) Osmanlıca hattı bitince yazılır; `tools/docs/build_kullanim_pdf.sh` ile PDF yeniden üretilir.

## TARAMA (TE) BİTİŞ — 2026-12-25 (Tarama Task 20; push yok)
- TE Task 1–20 kodu yerelde; push yapılmadı. Kanıt: PROGRESS "Tarama Task 20"; cihaz listesi TEST_PLAN "TE Task 20".
- Push öncesi zorunlu: (1) APK boyut kapısı sınırın üstünde (sınır 409 600 B; taban 33 174 224 + kabul 396 752 = 33 570 976 B). İki yerel ölçüm, strip edilmiş arm64 `libbindings.so`: d256f2a7 derlemesi 34 362 920 B → +791 944 B; f13ab753 derlemesi 34 362 232 B → +791 256 B. Osmanlıca hattının 2026-12-26 01:17 yerel derlemesi (OTA katmanıyla) 34 384 760 B → +813 784 B. `scan`/`ota` özellikleriyle ve özelliksiz strip edilmiş arm64 `libbindings.so` ölç; `docs/apk-size-baseline.txt` kabul satırını ölçümle güncelle ya da küçült. (2) Derleme: f13ab753'te `compileFullDebugKotlin`, `compileFullDebugUnitTestKotlin` ve `ktlintCheck` yeşil (`BookTextServices.kt` hatası 4b785069'da, `OttomanTextGateTest.kt` ktlint'i 5b93013d'de giderildi; ad0c5902'de yalnız bu ktlint kırmızıydı). (3) Tüm dal incelemesi ve temizlik dalgası (kullanıcı kuralı). (4) Push sonrası ilk `htr-smoke` CI süresi/sonucu PROGRESS'e (Task 15 devri).
- T20-1 kapandı (f13ab753, düzeltme turu 1; 346787fe, düzeltme turu 2): telefon yatayda yazarken üst çubuk, başlık ve sayfa görüntüsü çekilir; "Klavyeyi kapat" alanın yanındadır; kelime alanı, Uygula ve "Klavyeyi kapat" klavyenin üstünde kalır (emülatör, yazı 1,3 ve 2,0; gerçek telefonda bekliyor). "Sözlüğe ekle" yazılan kelimeyi koyar ve onu ekler.
- T20-3 açık (tasarım kararı bekliyor): kısa pencerede yazı 2,0'de yazmıyorken başlık 360 dp yüksekliğin ~190 dp'sini alır; sayfa ve metin ~130 dp kalır (`~/OkumaHane-ekranlar/te/task20-fr2/20`).
- Enstrümantasyon f13ab753, 5558: `dev.davidv.translator.library` 334 test → 323 geçti, 8 atlandı (model/bench varsayımı), 3 kırmızı. Tek tek yeniden koşuda `ScanHybridEndToEndTest.processDeathKeepsDraft` ve `LibraryIntentInstrumentedTest.backFromReaderReturnsToLibrary` yeşil (ortak emülatör durumu); `ReaderToolsTest.searchListsPagesWithTheWordsAndGoesToTheChosenOne` kalıcı kırmızı (kitapta arama, 8c7d21c7, G dalgası hattının işi; çalışma ağacında o hat değişiklik yapıyor).
- Sonraki adım: Osmanlıca tasarımı ve kalan Osmanlıca görevleri. M5–M7 ilişkisi: `CameraPermissionGate`, `TempFileJanitor` ve paket özet tablosu (`pack_digests.json`) M5.3/M7.3'te yeniden kullanılır; yeni tarama ekranları (tarayıcı, düzenleyici, dışa aktarma, inceleme, yarım kalan taramalar) M6.1 ekran matrisine, yeni bileşenler (hunspell-tr sözlüğü, Latin v5 tanıyıcı kullanımı) M7.4 lisans envanterine girer.
- Emülatör notu: 5558 birden çok hat tarafından kilitsiz sürülebiliyor; UI turu için boş bir AVD (t14 → 5556) açıp `emu-lock.sh` ile tutmak daha güvenli. t14'e Latin v5 modelleri `exec-in run-as` ile kopyalandı (özet doğrulandı).

## DURAKLATMA — 2026-12-24 ~11:30 (kullanıcı interneti kesti; EN GÜNCEL — önce bunu oku)
- Her şey güvenli durduruldu: iki iş akışı TaskStop ile durdu, cron silindi, emülatörler (5556/5558) ve Gradle/cargo kapatıldı. Push yok (son push a49eb7d).
- Devam komutu (aynı oturumda): `Workflow({scriptPath, resumeFromRunId})` — biten ajanlar önbellekten gelir, yarım kalan ajan baştan koşar.
  - TE (tarama 10 kapanış + 11–20): script `~/.claude/projects/-Users-ali-ali-workplace-offline-translator/93ff8a29-7334-4936-96ba-0feef714402c/workflows/scripts/okumahane-te-11-20-wf_7bc624f8-25d.js`, runId `wf_7bc624f8-25d`. Durduğu yer: Task 11 fix round 2 (fix-11-r2) başlamıştı; Task 10 kapanışı bitti. Son commit 938d9fdc.
  - Osmanlıca (görev 1–3 bitti, 4–7 sürüyordu): script `.../workflows/scripts/okumahane-ottoman-o0-wf_06e194f1-f1e.js`, runId `wf_06e194f1-f1e`. Durduğu yer: Task 4 fix round 1 (fix-4-r1). Commit edilmemiş yarım iş: `app/src/main/bindings/src/ota/detect.rs` (Task 4 düzeltmesi) — sürdürülen ajan bunu görür; silme.
  - Yeni oturumda resume çalışmazsa: aynı script dosyasını `scriptPath` ile yeniden başlat; defterlerdeki "complete" satırlarına göre biten görevleri atla.
- Defterler: tarama `.superpowers/sdd/2026-12-23-scanner-handwriting/progress.md` (tüm Ruling: ve carry satırları), Osmanlıca `.superpowers/sdd/2026-12-24-ottoman/progress.md`, Osmanlıca soru listesi `.superpowers/sdd/2026-12-24-ottoman/user-questions.md`.
- Elle ekran turu 1: `~/OkumaHane-ekranlar/manuel-tur-1/BULGULAR.md` (B1–B22). Kapanan: B2–B13 (tour-fix), B19/B20 (9908e90), B21 Arapça çöp çeviri (kök neden slimt önbelleği; f1af2d4 + 1ee64c8, iki mercek onaylı). Açık: B1/B5 (açılış ekranı → M5–M7), B14–B18 tarama (Task 10 kapanışına verildi; doğrula), B22 '‹' işareti.
- Sıra (değişmedi): TE 11–20 → tek push + CI + elle ekran turu 2 (vurgu gece/gündüz, ses hazırlanıyor, tarama İleri düğmesi, Arapça tekrar, kamera çevirisi, taranmış İtalyanca OCR, ayarlar) → Osmanlıca 8–22 (Room göçü TE bitince) → M5–M7 → ek sesler.
- Kullanıcıya sorulacaklar (en sonda): GitHub Release paket yüklemesi (TE Task 18) onayı; slimt fork kararı (kalıcı önbellek düzeltmesi); Osmanlıca 10 soru (varsayılanlarla gidiliyor); seslerin dinlenmesi.
- BİLGİSAYAR KAPATILIRSA (yeniden başlatma /private/tmp'yi siler):
  1. Scratchpad yedeği `~/OkumaHane-scratch-yedek/` (2,7 GB; derleme klasörleri hariç). Betikler eski mutlak yolu kullanır; aynı yola geri koy: `S=/private/tmp/claude-501/-Users-ali-ali-workplace-offline-translator/93ff8a29-7334-4936-96ba-0feef714402c/scratchpad; mkdir -p $S && rsync -a ~/OkumaHane-scratch-yedek/ $S/`. Rust hedef klasörleri ilk derlemede yeniden oluşur (yerel .so ~8 dk; mac-check ilk koşu uzun).
  2. Yeni oturumda iş akışı önbelleği (resumeFromRunId) çalışmaz. Script dosyaları `~/.claude/projects/.../workflows/scripts/` altında kalır: TE script'inde Close-T10 adımını sil ve döngüyü `n = 11`'den başlat (Task 11 fix-round 2'den itibaren; önce `git log` ve `task-11-report.md` oku); Osmanlıca script'inde döngüyü `[4, 5, 6, 7]` yap ve preflight adımını atla (preflight.md hazır).
  3. Emülatörleri başlat: `emulator -avd t14 -no-window -no-audio -no-snapshot-save -gpu swiftshader_indirect -port 5556` ve aynı şekilde `t15 -port 5558`. tabA9 (5554) kullanıcının; artık serbest ama release uygulaması kaldırılmaz.
- Disk: boş ~28 GB (temizlik 3: tüm Rust target, app/build ve mac-check hedefleri silindi; ilk yerel .so derlemesi ~8 dk, mac-check ilk koşu ~10 dk yeniden oluşturur; jniLibs/arm64-v8a/libbindings.so duruyor). 12 GB altına inerse defterdeki listeye göre temizle.

## ANLIK DURUM — 2026-12-24 (compact öncesi, EN GÜNCEL; yukarıdakilerden önce bunu oku)
- Ultracode AÇIK (kullanıcı): her önemli iş Workflow ile (uygula → 2–3 mercekli inceleme → düzeltme → doğrulama).
- Push YOK: kullanıcı kuralı — milestone bitince TEK push, sonra tek tek kontrol, düzeltme, tekrar push. Son push: a49eb7d (CI 51397352725 kırmızıydı; nedeni bda51fe ile çözüldü, push bekliyor).
- Aktif defter: `.superpowers/sdd/2026-12-23-scanner-handwriting/progress.md` (tüm Ruling: satırları, emülatör kuralları, kullanıcı kararları). M3/M4 defteri: `.superpowers/sdd/2026-12-23-m3-m4-narration/progress.md`.
- Çalışan/bekleyen iş akışları (session dizini .../subagents/workflows/): 
  - wf_aa277729-a37 — TE Task 6 incelemesi → yerel NDK Rust derleme kurulumu (`scratchpad/te/build-local-rust.sh`) → TE Task 7–20 sırayla (uygula→2 mercek inceleme→≤3 düzeltme turu→gerçek kullanıcı turu). Takılırsa `resumeFromRunId` ile devam.
  - wf_f03e83e9-d16 — R2–R7 çok dilli düzeltmelerin incelemesi/düzeltmesi.
  - wf_8bddc079-7b0 — R1 bellek yöneticisinin incelemesi/düzeltmesi (TTS okuma sürerken asla atılmaz kuralı).
- Biten (yerel commit, push yok): TE Task 1–5 (+6 inceleniyor), CI çökme düzeltmesi bda51fe, R1 bellek (1492→935 MB tepe), R2–R7 (ar/he/fa/ja bölünme, RTL hizalama, furigana/niqqud, sayı/başlık koruma, OCR süsleri, bozuk font uyarısı), çıkış uyarısı (a49eb7d'de pushlandı).
- Planlar: TE `docs/superpowers/plans/2026-12-23-scanner-handwriting.md` (20 görev); Osmanlıca spec `docs/superpowers/specs/2026-12-24-ottoman-design.md` + plan `docs/superpowers/plans/2026-12-24-ottoman.md` (22 görev); M5–M7 plan `docs/superpowers/plans/2026-12-24-m5-m7-finish.md` (22 görev). Eleştiri düzeltmeleri 91340b5.
- Sıra: TE bitir → tek push + CI + ekran ekran tur (emülatör, gerçek kullanıcı gibi; ~/OkumaHane-ekranlar/) → düzelt → Osmanlıca (Workflow) → M5–M7 (Workflow; açılış ekranı + İçindekiler + AIDL kapatma + ekstraları Gelişmiş'e gizleme + kullanım kılavuzu PDF + teslim raporu) → ek Türkçe sesler (kullanıcı dinler) en son.
- Kullanıcı kararları: Osmanlıca→günümüz = sözlük+sadeleştirme; Osmanlıca doğruluk doğrulayıcısı yok (ajan, "insan doğrulaması yok" etiketi); Vikisözlük CC-BY-SA ok; ilk katman Latin harfli; paketler fork GitHub Release (yüklemeden ÖNCE sor); HTR değerlendirme yalnız sentetik; tasarım bana devredildi (ui-ux-pro-max + adaptive-ui skill'leri); AIDL kapalı; ekstralar gizli.
- Emülatörler: 5554 = kullanıcının tabA9 (izin vermedikçe dokunma), 5556 = t14, 5558 = t15; her kurulum/test `scratchpad/emu-lock.sh <serial> <cmd>`. Bilgisayar yükünü izle (kullanıcı emülatör kullanırken tek ağır iş).
- Açık riskler: Rust tarafı bellek (oturum sıfırlama, OCR algılama boyutu) yerel NDK derlemesi gelince; DocAligner ağırlık lisansı doğrulanmadı → klasik köşe bulucu üretimde; çeviri kalitesi ar/he/fa/ja 1–2/5.

## Kullanıcının istediği (özet)
- Dayısı için Galaxy Tab A9 (SM-X110, 4 GB, Android 16, 1340×800) üzerinde offline PDF kitap okuyucu: kitaplık, okuyucu, yabancı kitapları Türkçeye çevirme, sol orijinal / sağ çeviri paneli, doğal Türkçe seslendirme, ses ile cümle vurgusu kaymadan senkron, arka planda okuma, kaldığı yerden devam. Türkçe kitaplar çevrilmez. Tüm diller eşit. Klavye düzeni (F/Q) asla zorlanmaz.
- "Eksiksiz, sağlam, test edilmiş" — her özellik CI + emülatör ekran kontrolüyle doğrulanır; kanıtsız "tamam" yok.
- Push yalnız iş bitince (develop dalına). master'a dokunma, merge yok, force push yok. Kişisel PDF'ler depoya/ağa gitmez.
- Kullanıcı uyurken bile devam et; durma. Cevaplar kısa Türkçe.

## Durum
- Son güncelleme: 2026-12-23. M0–M4 kodu tamam; kanıtlar CI ve emülatör turlarıdır. Cihaz (Tab A9) testi hiçbir aşamada yapılmadı: hepsi "bekliyor".
- Dal: `develop` (master ve upstream'e dokunulmadı). Push yalnız iş bitince.
- CI: son tamamen yeşil run 51322145646 (ab2f43a; emülatör kütüphane 155/155, birim 908 sonrası düzeltmelerle). Sonraki düzeltmeler (D1 çökme, tur düzeltmeleri, dokunma hedefi) run 51354892766'da: sonuç bekleniyor. Bağlantılar ve tablo: `docs/PROGRESS.md`.
- M3/M4 belgeleri: PROGRESS (M3/M4 bölümü), DECISIONS, TEST_PLAN ("M2" ve "M3/M4 Galaxy Tab A9 kontrol listesi"), ROADMAP (kod kutuları kanıtlı, cihaz kabulü açık).
- Açık karar: `tr_TR-dfki-medium` katalog kaydı yayındakinden farklı (DECISIONS, "Katalog bakımı"). Doğrulanmadan dosya değişmez.

## Süreç (superpowers)
- Her milestone: tasarım (spec) → builder-check alt ajanı → `writing-plans` → `subagent-driven-development` (görev başına uygulayıcı + incelemeci, düzeltme turu, en sonda tüm dal incelemesi) → push → CI → emülatör turu → PROGRESS/DECISIONS.
- Görev defteri (ledger): `.superpowers/sdd/<plan>/progress.md` (git-ignored). M1 defteri: `.superpowers/sdd/2026-12-22-m1-pdf-library-reader/` (constraints.md, reviewer-instructions.md, rereview-instructions.md şablonları burada).
- Kendini uyandırma: oturumda cron işi her saat :13 ve :43 (CronCreate, oturumla ölür). Yeni oturumda yeniden kur.

## Araçlar ve yollar (Mac)
- Scratchpad: `/private/tmp/claude-501/-Users-ali-ali-workplace-offline-translator/93ff8a29-7334-4936-96ba-0feef714402c/scratchpad` (oturuma özel; kaybolabilir).
  - `ktlint` 1.0.1 CLI (varsayılan stil = Gradle eklentisi): `scratchpad/ktlint <dosyalar>`.
  - `shot.sh <ad>` ekran görüntüsü, `ui.py dump|tap <regex> [i]` uiautomator yardımcıları.
  - `research/` (r1 PDF çıkarma, r2 Türkçe TTS, r3 okuyucu/senkron), `engine-test/` (translator-rs macOS harness, yamalar, REPORT-summary.md — kitap alıntıları içerir, depoya girmez), `test-matrix.md`, `ui-issues.md`.
- Android SDK: `~/Library/Android/sdk` (emulator, platform-tools). AVD `tabA9` (1340×800, 213 dpi, 4 GB, API 35 arm64). Başlat: `emulator -avd tabA9 -no-window -no-audio -gpu swiftshader_indirect`. Root var (`adb root`), dil tr-TR.
- Test PDF'leri: `/Users/ali/Downloads/Test_ceviri` (Druid tr dijital 557s; Odysseus tr AES-256 sahip-parolalı 340s; İlyada tr taranmış çift sayfa 312s 72 MB; blackmagicrl en RC4 315s). Emülatörde `/sdcard/Download/`.
- Rust: `export PATH=/opt/homebrew/opt/rustup/bin:$HOME/.cargo/bin:$PATH` (1.88.0). cmake/ninja Homebrew. translator-rs klonu `scratchpad/research/translator-rs` (rev 3f0c4d1).
- İmza anahtarı: `~/OkumaHane-keys/` (kullanıcı yedeklemeli; asla commit/yazdırma). GitHub secret'ları ayarlı.
- JAVA_HOME: `/Users/ali/Library/Java/JavaVirtualMachines/jdk-17.0.18+8/Contents/Home`.

## Genelleme kuralı (kullanıcı, 2026-12-23)
- Tek kitaba göre ayar yok; kurallar sayfaya oranlı ve muhafazakâr; emin değilse metni koru. Yerel dayanıklılık seti: `scratchpad/corpus/MANIFEST.md` (kamu malı/açık lisans; depoya girmez). Her metin/OCR/çeviri görevi bu setle de sınanır.

## Ölçülmüş gerçekler (M2–M4 girdisi)
- Şifreli ama parolasız PDF'ler (Odysseus, blackmagic) açılıyor ve metin çıkıyor.
- Okuma sırası pdftotext ile uyumlu; mupdf DEHYPHENATE etkisiz; Odysseus başlıklarında Ġ/ġ/Ģ bozuk eşleme; dipnot üst simgeleri cümle bölüyor; sayfa numarası son blok; cümleler sayfa aşıyor.
- Dil: Türkçe kitaplar tüm metinli sayfalarda `tr`; blackmagic `en`; boş sayfalar `None`.
- OCR: v6 tiny CER %6,2 (ı→i, ç→c), v5 Latin CER %1,4 → Türkçe için v5 Latin. Doğal çözünürlükte (≥200 dpi) render şart.
- Çeviri en→tr: zorunlu kaynak + sıra eşleme ile kayıpsız; otomatik kaynak kısa cümleleri düşürüyor; kalite orta (olumsuzluk kaybı örnekleri).
- TTS: katalogda yalnız `tr_TR-dfki-medium` (CC-BY-NC-SA, kişisel kullanım). Adaylar: Supertonic 3 (piper-rs'te MNN motoru var), Okur v1.0 (CC-BY-4.0, 23 MB), Zerre (Apache). Türkçe metin normalleştirici gerekli.
- Senkron: tek AudioTrack akışı, cümle başlangıç kare ofsetleri, `getPlaybackHeadPosition` ~50 ms yoklama; sentez geri çağrısı asla. Media3 MediaSessionService + özel SimpleBasePlayer önerisi.

## Anlık durum
- M1: CI yeşil (51191442530, 51195710432).
- M2: CI 51245667879 yeşil (emülatör 93/93). UI-6/7/8 ve emülatör turları: PROGRESS.
- M3/M4: 15 görev tamam ve incelendi; son dal incelemesi ve düzeltmeler tamam; emülatör anlatım turu bulguları D1–D8 düzeltildi. Yeniden tur: CI 51354892766 APK'sı ile bekliyor.
- Ölçümler emülatörde (cihaz değil): yükleme 2095 ms, TTFA 41 ms, RTF 0,040, PSS +114 MB, sayfa boşluğu 0 ms, en büyük vurgu gecikmesi ≈67 ms.
- Park edilenler: DECISIONS son satırları (artıklar), `.superpowers/sdd/2026-12-23-m3-m4-narration/progress.md` "Parked" satırları, D9 (ses sayfası yatayda alta kadar uzuyor).
- Ağ kuralı: alt ajan istekleri düz User-Agent; kullanıcı e-postası asla gönderilmez.

## Nasıl çalışılır
- SDD defteri: `.superpowers/sdd/<plan>/progress.md` (git-ignored). M3/M4: `.superpowers/sdd/2026-12-23-m3-m4-narration/` (brief, rapor, inceleme talimatları). Her görev: brief → uygulayıcı → inceleme → düzeltme turu → defter satırı. Plan: `docs/superpowers/plans/2026-12-23-m3-m4-narration.md`.
- Yerel Gradle derlemesi (Rust olmadan): task-13 ve task-14 raporlarındaki yöntem. Sahte NDK `source.properties` içeren geçici SDK, native görevler hariç, önbellekteki uniffi bağları (Mac ana makine Rust derlemesinden), `.so` dosyaları CI artifact `apk-debug-arm64` içinden `app/src/main/jniLibs/arm64-v8a` (git-ignored). Betikler scratchpad'de (`t13n/gcompile.sh`, `t14/gbuild.sh`, `t14/run.sh`); kaybolduysa raporlardan yeniden kur.
- Saf Kotlin mantığı: kotlinc + JUnit; Rust: `engine-test/mac-check.sh`; Compose ve androidTest'in kesin kanıtı CI.
- İki AVD: `emulator-5554` = `tabA9`, release uygulama (kullanıcı kitapları, Türkçe ses ve en→tr paketi kurulu); `emulator-5556` = `t14`, debug uygulama, enstrümantasyon testleri için (`adb -s emulator-5556 emu kill` ile kapanır). 5554'e debug kurma: imza çakışır.
- CI sırası: iş bitince push; CI koşarken yeniden push etme (eski run iptal olur). Her yeşil CI sonrası APK'yı 5554'e kur ve turla.

## Sıradaki adımlar
1. CI 51354892766 sonucunu al (`gh run view 51354892766`). Kırmızıysa düzelt ve yeniden gönder. Yeşilse APK ile anlatım turunu D1–D8 için yinele.
2. Katalog: dfki kaydı farkını doğrula (yeni md5 ve boyutla paket indir), sonra ayrı commit ile yenile.
3. M5: kamera ve clipboard; mevcut çeviri işlevlerinin regresyonu.
4. M6: uyarlanabilir ekranlar, erişilebilirlik, kotalar, performans (PERF-1 büyük vektör sayfa ilk çizimi dahil).
5. M7: güvenlik ve lisans kontrolü, tam kabul, imzalı APK, kullanım belgesi.
6. Kullanıcı Tab A9 ile `docs/TEST_PLAN.md` listelerini yürütür; sonuçlar PROGRESS'e yazılır.
7. Her adımda PROGRESS ve DECISIONS güncelle.

## Osmanlıca kilometre taşı devri (2026-12-26, Task 22)
- Durum: Osmanlıca Task 1–21 ve park edilmiş bulgular yerelde commit edildi; push yok. Task 22 turu ve çözünürlük ölçümü PROGRESS'te; 150 dpi kararı DECISIONS'ta.
- Sonraki adım: tüm dal incelemesi, sonra tek push ve CI (`build`, APK boyut kapısı, `rust-host`, `htr-smoke`, `ota-smoke`, `emulator-tests`). Ardından M5–M7.
- Açık: `OttomanNarrationTest` iki testi emülatör 5556'da kırmızı (düzeltmesiz derlemede de); 500 sayfa ölçümü; Tab A9 listesi (TEST_PLAN "Osmanlıca kilometre taşı"); paket yayınları kullanıcı onayında.
- İlişki notları: hızlı eylemler tarayıcı dil seçimini kullanır; `scan` rotasına `kind`/`lang` argümanı M5–M7 Task 7 işidir (ROADMAP açık iş). `flatten_outline` başlıkları RTL döner. AIDL hizmeti `ota`'yı dışa açmaz. Ayarlar > Osmanlıca bölümü M6.1 ekran matrisine, alt alta görünüm ve anlam kartı da öyle; Osmanlıca lisans listesi (DECISIONS, Task 22) M7.4 envanterine girer.
