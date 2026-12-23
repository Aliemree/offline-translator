# Devir notu (handoff) — OkumaHane

Son güncelleme: 2026-12-23 gece. Bu dosya bağlam sıkıştırması veya yeni oturum sonrası işin kaldığı yerden sürmesi içindir. Önce bunu, sonra `docs/PROGRESS.md` ve `docs/DECISIONS.md`'yi oku.

## Kullanıcının istediği (özet)
- Dayısı için Galaxy Tab A9 (SM-X110, 4 GB, Android 16, 1340×800) üzerinde offline PDF kitap okuyucu: kitaplık, okuyucu, yabancı kitapları Türkçeye çevirme, sol orijinal / sağ çeviri paneli, doğal Türkçe seslendirme, ses ile cümle vurgusu kaymadan senkron, arka planda okuma, kaldığı yerden devam. Türkçe kitaplar çevrilmez. Tüm diller eşit. Klavye düzeni (F/Q) asla zorlanmaz.
- "Eksiksiz, sağlam, test edilmiş" — her özellik CI + emülatör ekran kontrolüyle doğrulanır; kanıtsız "tamam" yok.
- Push yalnız iş bitince (develop dalına). master'a dokunma, merge yok, force push yok. Kişisel PDF'ler depoya/ağa gitmez.
- Kullanıcı uyurken bile devam et; durma. Cevaplar kısa Türkçe.

## Durum
- M0: CI derlemesi yeşil (run 51155784710). Cihaz testi bekliyor.
- M1 (kitaplık + okuyucu): kod tamam, develop'ta. CI run 51178047482: release imzası doğrulandı (sertifika SHA-256 repo değişkeni `OKUMAHANE_CERT_SHA256` ile eşleşti), emülatör kapısı 38/39, Robolectric ve ktlint kurulum hataları → düzeltildi (bc24f08, fd73424, 8dad32d), CI run 51185892175 sonucu bekleniyor/izlenmeli.
- Yerel emülatör turu (release APK, tr-TR): 13 akış çalışıyor (bkz. PROGRESS). Açık UI maddeleri: UX-2 "sayfayı sığdır" seçeneği, UI-4 OkumaHane simgesi, UI-5 2× yazı boyunda kart sıkışması.
- M2 tasarımı: `docs/superpowers/specs/2026-12-23-m2-text-translation-dual-pane-design.md` (yazıldı; builder-check → plan → subagent uygulama sırası).
- M2 planı: `docs/superpowers/plans/2026-12-23-m2-text-translation-dual-pane.md` (14 görev). Defter: `.superpowers/sdd/2026-12-23-m2-text-translation-dual-pane/progress.md`. Task 1 başladı.
- M1 ek düzeltmeleri: Room eklentisi + şema (6038c89), UI dalgası 2 (sayfayı sığdır, simge, büyük yazı kartları) sürüyor.
- M3/M4: tasarım yazılacak (araştırma notları hazır).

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

## Anlık durum (2026-12-23 ~03:00)
- M1: tamamen yeşil CI (51191442530, 51195710432). Emülatörde doğrulandı: etiketli PDF ekle, üst çubuk sayfa göstergesi, klavye kapanması, OkumaHane simgesi, "Sayfayı sığdır".
- M2 (plan 14 görev, `docs/superpowers/plans/2026-12-23-m2-text-translation-dual-pane.md`, defter `.superpowers/sdd/2026-12-23-m2-text-translation-dual-pane/progress.md`):
  - Tamam + incelendi: Task 1 (4aca9ae), Task 2 (13eecd2), Task 3 (730e359..ac9ce05), Task 4 (3bc0528).
  - Task 1–13 tamam ve incelendi (son: 7dbb2fe). M2 final dal incelemesi sürüyor; ardından tek fix dalgası. Task 14: CI yeşil + APK'yı emülatöre kur, uygulamanın dil yöneticisiyle en→tr ve OCR paketlerini indir, 4 kitapla çift panel turu, PROGRESS/DECISIONS/TEST_PLAN.
  - Defterdeki 'minor (deferred, HIGH ...)' satırları M2 final incelemesinde ele alınmalı (ör. çeviri sürümü için 495 KB JSON'un her istekte okunması).
  - CI 51200128484 (Task 3 Kotlin) izleniyor; sonuç defterde yoksa `gh run view 51200128484` ile bak.
- Kamu malı PDF seti hazır: `scratchpad/corpus/MANIFEST.md` (22 PDF). M3+M4 tasarımı + builder-check kararları: `docs/superpowers/specs/2026-12-23-m3-m4-narration-design.md`. M2 değişiklik notları: `.superpowers/sdd/2026-12-23-m2-text-translation-dual-pane/amendments.md`.
- Ağ kuralı: alt ajan istekleri düz User-Agent; kullanıcı e-postası asla gönderilmez (bir kez sızdı, kullanıcıya bildirildi).
- Çalışma düzeni (bozma): her görev = brief (`scripts/task-brief`) → uygulayıcı alt ajan (opus/sonnet, arka planda) → review-package → incelemeci → gerekirse düzeltme turu + kısa yeniden inceleme → defter satırı → sonraki görev. Uygulayıcılar paralel çalışmaz; belge/araştırma işleri paralel olabilir. Saf Kotlin mantığı Mac'te kotlinc+JUnit ile yerelde koşulur (task-4-report.md'deki komut); Rust `scratchpad/engine-test/mac-check.sh` ile; Android/Gradle yalnız CI.
- Push: görev/dalga bitince develop'a; CI koşarken push etme (concurrency eskiyi iptal eder). Her yeşil CI sonrası APK'yı yerel emülatöre kur ve ekran ekran doğrula (shot.sh / ui.py); kullanıcının 4 PDF'i + corpus.

## Sıradaki adımlar
1. CI run 51185892175 sonucunu al; kırmızıysa düzelt ve yeniden gönder; yeşilse yeni release APK'yı emülatöre kurup M1 düzeltmelerini (etiketli ekle, üst çubuk sayfa göstergesi, klavye) ekran ekran doğrula.
2. UX-2, UI-4, UI-5 düzeltmeleri (tek tur + inceleme).
3. M2: Task 5→14 sırayla; Task 13/14'te corpus + 4 PDF ile emülatörde çift panel/çeviri/OCR doğrulaması.
4. M3/M4: tasarım (yazılıyor) → builder-check → plan → uygulama (normalleştirici, NarrationController, senkron vurgu, arka plan, otomatik sayfa).
5. Her adımda PROGRESS/DECISIONS güncelle; sabah kullanıcıya kanıtlı kısa rapor.
- M2 değişiklik notları: .superpowers/sdd/2026-12-23-m2-text-translation-dual-pane/amendments.md (Görev 6,7,8,10,11 dağıtımlarına eklenmeli).
