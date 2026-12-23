# Devir notu (handoff) — OkumaHane

Son güncelleme: 2026-12-23. Bu dosya bağlam sıkıştırması veya yeni oturum sonrası işin kaldığı yerden sürmesi içindir. Önce bunu, sonra `docs/PROGRESS.md` ve `docs/DECISIONS.md`'yi oku.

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
