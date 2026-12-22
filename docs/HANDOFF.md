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

## Sıradaki adımlar
1. CI run 51185892175 sonucunu al; kırmızıysa düzelt ve yeniden gönder; yeşilse yeni release APK'yı emülatöre kurup M1 düzeltmelerini (etiketli ekle, üst çubuk sayfa göstergesi, klavye) ekran ekran doğrula.
2. UX-2, UI-4, UI-5 düzeltmeleri (tek tur + inceleme).
3. M2: builder-check → plan → uygulama → CI → emülatörde 4 PDF ile çift panel/çeviri/OCR doğrulaması.
4. M3/M4 tasarım + uygulama (normalleştirici, NarrationController, senkron vurgu, arka plan, otomatik sayfa).
5. Her adımda PROGRESS/DECISIONS güncelle; sabah kullanıcıya kanıtlı kısa rapor.
