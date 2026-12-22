# M3 + M4 — Türkçe seslendirme ve ses-vurgu senkronu: tasarım

Durum: kullanıcı yolu Claude'a bıraktı (2026-12-23, DECISIONS.md). Bu belge araştırma notlarına (r2 Türkçe TTS, r3 okuyucu ve senkron), mevcut koda (`SpeechService`, `PcmAudioPlayer`, `TranslatorTtsEngine`, translator-tts, piper-rs) ve M2 tasarımına dayanır. M3 sesin kendisidir (metin, ses seçimi, aday motorlar). M4 okuma hizmetidir (arka plan, kontroller, vurgu, sayfa takibi).

## Amaç ve neden
Okur kitabı dinlerken, okunan cümle iki panelde de mavi görünür. Vurgu sesle aynı anda değişir; kaymaz. Okur ekranı kapatır, kulaklıkla dinler, kilit ekranından duraklatır. Uygulama kapansa bile aynı cümleden devam eder. Türkçe ses sayıları, tarihleri ve kısaltmaları doğru okur. Bu, kullanıcının asıl isteğidir: "okumanın ses kaymaması". Her kitapta çalışmalıdır: Türkçe, yabancı, taranmış, RTL, boş sayfalı.

## Hedefler
### M3 — ses
1. `TurkishSpeechNormalizer`: motordan bağımsız, saf Kotlin, JVM testli. Sayıları, tarihleri, saatleri, para, yüzde, birim, kısaltma, Roma rakamı, kesme ekleri ve aralıkları okunur yazıya çevirir (ayrıntı: Tasarım).
2. Ses seçimi ekranı: kurulu sesler listesi, "Dinle" önizlemesi, cinsiyet etiketi (yalnız biliniyorsa), hız 0,5–2,0. Ayar genel veya kitaba özel.
3. Varsayılan ses: kurulu Türkçe katalog sesi `tr_TR-dfki-medium`. Ekranda lisans notu: "CC BY-NC-SA 4.0 — kişisel, ticari olmayan kullanım".
4. Okuma kaynağı seçimi: "Çeviriyi oku" / "Orijinali oku". Türkçe kitapta seçim yoktur; metin doğrudan okunur.
5. Aday motor kıyası (ayrı, isteğe bağlı iz): Supertonic 3, Okur, Zerre. Yalnız tablet ölçümü kapıyı geçerse kataloğa girer. M3'ün bitiş ölçütü değildir.

### M4 — okuma hizmeti
6. `NarrationService`: Media3 `MediaSessionService`, `foregroundServiceType="mediaPlayback"`. Bildirim, kilit ekranı, Bluetooth ve kablolu kulaklık düğmeleri çalışır.
7. Ses odağı: kalıcı kayıpta durur; geçici kayıpta (arama, sesli arama, başka uygulamanın kısa sesi) durur ve odak dönünce devam eder. Kulaklık çıkınca (`ACTION_AUDIO_BECOMING_NOISY`) durur, kendiliğinden başlamaz.
8. Tek `AudioTrack` akışı üzerinde özel `SimpleBasePlayer`. Tek sentez işçisi 1–3 cümle önden hazırlar.
9. Vurgu yalnız `AudioTrack` oynatma konumundan gelir. Sentez geri çağrısı vurguyu asla değiştirmez.
10. Atlama ve arama: tampon boşaltılır, kuyruk yeniden kurulur. Duraklat/devam oynatma başını korur.
11. Otomatik sayfa çevirme (kapatılabilir). Okur elle kaydırırsa takip durur; "Takip et" düğmesi takibi geri açar.
12. Vurgu iki panelde: sol sayfada `PdfRect` kutuları, sağda `TranslationPane` içinde arka plan rengi. İki panel de etkin cümleye kayar. Sayfa aşan cümle iki sayfada da vurgulanır.
13. Kaldığı yerden devam: her cümle değişiminde ve her duraklatmada `segmentId` + sayfa kaydedilir. Süreç öldürülse de doğru cümleden başlar.
14. Uyku zamanlayıcısı: 15/30/45/60 dk, "sayfa sonunda", "bölüm sonunda" (PDF içindekiler varsa).
15. Hız değişimi oynatmayı yeniden başlatmaz ve vurguyu kaydırmaz.
16. Seçili cümleden başlat; önceki/sonraki cümle ve sayfa.
17. Hata durumları: ses paketi yok → indirme önerisi; bir cümlede TTS hatası → cümle atlanır, görünür not kalır.

## Hedef dışı
Kelime düzeyinde vurgu; ses dosyası dışa aktarma; çevrimiçi ses; ses klonlama; Türkçe dışı diller için ayrı normalleştirici (motorun kendi kuralları kullanılır); EPUB; sesi diske önceden işleme.

## Anti-hedefler
- Vurgunun sesten önde veya geride kalması; sentez bitince vurgunun ilerlemesi.
- Yeniden açılışta yanlış cümleden başlamak.
- Uyku zamanlayıcısının kelime ortasında kesmesi.
- OCR, çeviri ve TTS ağır işlerinin aynı anda çalışıp 4 GB'ı taşırması.
- Normalleştiricinin anlamı değiştirmesi veya metin düşürmesi. Emin değilse metni olduğu gibi bırakır.
- Sessiz hata: atlanan cümle görünmeden kaybolmaz.
- Kişisel kitap metninin veya sesin depoya ya da ağa gitmesi.

## Kısıtlar
- Cihaz: Galaxy Tab A9, 4 GB RAM, Android 16, `targetSdk 36`, `minSdk 23` (Media3 minSdk 21 ile uyumlu).
- Upstream translator-rs fork'lanmaz. TTS mevcut `catalog.planSpeechChunks` + `catalog.synthesizeSpeechPcm` üzerinden çağrılır. Hız sentezde uygulanır (Piper `length_scale = 1/hız`, 0,5–2,0 sınırı translator-tts'te).
- Mevcut `SpeechService`, `PcmAudioPlayer` ve sistem TTS hizmeti (`TranslatorTtsService`) korunur. Yeni kod `library/narration/` altındadır.
- Ağır iş: M2 `HeavyWorkQueue` tek kuyruk kalır. M4 onu uygulama düzeyine taşır (aynı örnek okuyucu ve hizmet tarafından paylaşılır).
- Ön plan hizmeti yalnız kullanıcı eylemiyle (oynat) başlar. İzinler: `FOREGROUND_SERVICE`, `FOREGROUND_SERVICE_MEDIA_PLAYBACK`. Medya oturumu bildirimi `POST_NOTIFICATIONS` izninden muaftır; izin istenmez.
- Lisans: dfki CC-BY-NC-SA (kişisel kullanım). fahrettin/fettah sesleri katkıcı isteğiyle kaldırıldı; kullanılmaz. Kikiri (gerçek seslendirmen adları, rıza riski) kullanılmaz. Her aday modelin lisansı ayrıca doğrulanır ve DECISIONS'a yazılır.
- Klavye düzenine dokunulmaz; UI metinleri tr + en kaynak dosyalarında.

## Yaklaşımlar
1. **Seçilen — Media3 `MediaSessionService` + `AudioTrack` üzerinde özel `SimpleBasePlayer`.** PCM tek akışa yazılır. Her cümlenin başlangıç karesi yazma anında kaydedilir. Vurgu, oynatma başının hangi aralıkta olduğuna bakar. Neden: konum gerçek çalan sesten gelir; sentez hızı ve gecikme vurguyu etkilemez. Media3 bildirim, kilit ekranı, kulaklık düğmesi ve oturum sürdürmeyi hazır verir. Mevcut `PcmAudioPlayer` deneyimi yeniden kullanılır.
2. ExoPlayer + önceden işlenmiş WAV dosyaları: Cümleler diske yazılır, oynatma listesi olarak çalınır. Elendi. Neden: hız, ses ve kaynak değişiminde dosyaların yeniden üretilmesi gerekir; disk ve pil harcar; ilk ses gecikir; kişisel kitap sesi diske kalır; cümle başına öğe geçişlerinde boşluk ve vurgu atlaması olur.
3. Platform `TextToSpeech` + `UtteranceProgressListener`: Elendi. Neden: `onStart`/`onDone` sentez ve kuyruk olaylarıdır, gerçek çalma anı değildir; Bluetooth gecikmesinde vurgu kayar. Ses motoru seçimi kullanıcının sistem ayarına bağlı kalır; hız ve duraklatma (gerçek pause yok) zayıftır.

## Tasarım
### M3 — `TurkishSpeechNormalizer` (`library/narration/text/`)
- Girdi tek cümledir (M2 `Segment.text`). Çıktı motora giden yazıdır. Vurgu cümle düzeyinde olduğu için çıktı uzunluğu önemsizdir.
- Yalnız okuma dili `tr` iken uygulanır (Türkçe kitap veya Türkçe çeviri). Diğer dillerde motorun kuralları kalır.
- Sıra (her adım bir saf fonksiyon, ayrı test): kısaltma → Roma rakamı → tarih ve saat → para, yüzde, birim → kesme ekli sayı → sıra sayısı → aralık → kalan sayılar.
- `TurkishNumberSpeller`: asıl sayı 0..10^15, sıra sayısı ("dokuzuncu"), ondalık ("3,5" → "üç virgül beş"), binlik ayırıcı ("1.250.000"). Noktadan sonra tam 3 hane gruplanıyorsa binliktir; değilse ondalıktır ("1.5" → "bir nokta beş"). Başında sıfır olan veya 15 haneden uzun dizi (ISBN, telefon) hane hane okunur.
- Yıl: Türkçede asıl sayı gibi okunur ("1923" → "bin dokuz yüz yirmi üç").
- Tarih: "29.10.1923" ve "29/10/1923" → "yirmi dokuz Ekim bin dokuz yüz yirmi üç". Gün ≤ 31 ve ay ≤ 12 değilse dokunulmaz.
- Saat: "14:30" → "on dört otuz"; "14.30" yalnız önünde "saat" varsa.
- Para: "50 TL", "₺50" → "elli lira"; "$20" → "yirmi dolar"; "€" → "avro"; "£" → "sterlin"; kuruşlu "12,50 TL" → "on iki lira elli kuruş".
- Yüzde: "%25" → "yüzde yirmi beş"; "%25'i" → "yüzde yirmi beşi".
- Birim (yalnız sayıdan sonra): km, m, cm, mm, kg, g, lt, °C, °, sn, dk, sa → tam ad.
- Kısaltma tablosu (bağlam şartlı): Dr. → Doktor, Prof. → Profesör, Doç. → Doçent, vb. → ve benzeri, vs. → vesaire, bkz. → bakınız, örn. → örneğin, T.C. → Türkiye Cumhuriyeti, M.Ö./M.S. → milattan önce/sonra, Hz. → Hazreti, yy. → yüzyıl, s. → sayfa (yalnız sayıdan önce), No. → numara (yalnız sayıdan önce). Büyük/küçük harf ve kesme eki korunur ("Dr.'a" → "Doktora").
- Roma rakamı yalnız bağlamda: ardından "." ve büyük harfli ad ("II. Abdülhamit" → "İkinci Abdülhamit"), ardından "yüzyıl"/"yy."/"bölüm"/"cilt" ("XIX. yüzyıl" → "on dokuzuncu yüzyıl"), önünde "Bölüm/Cilt/Kısım" ("Bölüm IV" → "Bölüm dört"). Tek harf "I", "V", "X" ve "C", "D", "M" bu bağlam yoksa dokunulmaz.
- Sıra sayısı: "N." ardından kelime geliyorsa ve cümlenin son belirteci değilse sıra sayısıdır ("1. Dünya Savaşı" → "Birinci Dünya Savaşı", "19. yüzyıl"). Cümle sonundaki "1923." asıl sayıdır.
- Kesme ekli sayı: sayı kelimesi + ek, kesme atılarak birleşir ("1923'te" → "bin dokuz yüz yirmi üçte", "3'ü" → "üçü"). Ünsüz yumuşaması küçük tabloyla: "dört" + ünlü → "dörd" ("4'e" → "dörde"). Ek yazarın yazdığı gibidir; ünlü uyumu yeniden hesaplanmaz.
- Aralık: "1914-1918" ardından "arası/arasında/yılları" gelirse → "X ile Y"; aksi halde "X'den Y'ye" (son sayı kelimesine göre ek tablosu: "kırk beşten elliye").
- Genelleme kuralı: kural eşleşmezse metin aynen kalır. Harf içeren hiçbir kelime silinmez. `normalize(normalize(x)) == normalize(x)`.
- M2 bağımlılığı: `Segmenter`, 1–2 haneli sayı veya Roma rakamı + "." + kelime durumunda cümle bölmez ("1. Dünya", "XIX. yüzyıl"). 4 haneli sayıdan sonra bölmeye devam eder. Bu değişiklik `extractorVersion` artırır; dayanıklılık setinde cümle sayısı farkı raporlanır.

### M3 — ses ayarları ve seçim
- Genel ayar mevcut `SettingsManager` alanlarıdır: `ttsVoiceOverrides[lang]` (`packId|voice`), `ttsPlaybackSpeedOverrides`, `ttsPlaybackSpeed`. Yeni alan eklenmez.
- Kitaba özel ayar: `book_settings` tablosuna boş olabilen sütunlar (Room göçü, sürüm M2 sonrası +1): `narrationVoice`, `narrationSpeed`, `narrationSource` (`TRANSLATION` | `ORIGINAL`), `autoPageTurn` (varsayılan açık). Boş sütun genel ayarı kullanır.
- `VoiceSettingsSheet` (okuyucudan ve Ayarlar'dan açılır): ses listesi `SpeechService.installedTtsVoices`, "Dinle" düğmesi, hız kaydırıcısı (0,5–2,0, 0,1 adım, sesli önizleme), "Yalnız bu kitap için" anahtarı, lisans satırı.
- Önizleme sabit bir Türkçe örnek okur. Örnek normalleştirici özelliklerini içerir (ör. "Dr. Ayşe, 29 Ekim 1923'te II. kitabın %75'ini okudu."). Önizleme mevcut `PcmAudioPlayer` ile çalar. Anlatım çalıyorsa önce duraklatılır.
- Cinsiyet etiketi `VoiceTraits` tablosundan gelir. Kaynak model kartıdır (`MODEL_CARD`). Kart belirtmiyorsa etiket gösterilmez; tahmin edilmez.
- Kaynak dil sesi: "Orijinali oku" yalnız `catalog.hasTtsVoices(sourceLang)` doğruysa etkindir. Değilse seçenek açıklamayla ("Bu dil için ses yok — indir") indirme ekranına gider.
- Katalog bakımı: r2 notuna göre dfki modeli upstream'de 2026-12-11'de yeniden eğitildi. `data_sources/piper_voices.json` md5 değerleri yayındaki dosyayla karşılaştırılır. Fark varsa `catalog_tts.py` ile yenilenir; ayrı commit.

### M3 — aday motor kıyası (isteğe bağlı iz)
- Adaylar: Supertonic 3 (piper-rs `supertonic3_mnn`, `tr` listede; ~400 MB fp32, OpenRAIL-M), Okur v1.0 (CC-BY-4.0, 23 MB ONNX, 48 kHz; MNN dönüşümü veya Piper uyumu doğrulanacak), Zerre (Apache-2.0, 8,5 MB int8, espeak).
- Yöntem: yalnız debug yapısında `TtsBenchActivity`. Model dosyaları `adb push` ile uygulamanın dış dosya dizinine konur; kataloğa girmez.
- Ölçüm (Tab A9): yükleme süresi; ilk ses gecikmesi (TTFA); RTF (sentez süresi ÷ ses süresi); ek PSS; 30 dk sürekli okumada ısı durumu (`PowerManager.getCurrentThermalStatus`) ve pil.
- Kapı: TTFA ≤ 400 ms (tek kısa cümle), RTF ≤ 0,5, ek PSS ≤ 300 MB, 30 dk'da kısıtlama yok. Kalite: Whisper ile CER (Mac'te, kayıtlı WAV'lardan), en az 5 ana dil konuşucusuyla kör dinleme; dfki'den belirgin iyi olmalı. Lisans uygun olmalı.
- Kapıyı geçen aday kullanıcı onayıyla kataloğa girer. Geçmezse sonuç PROGRESS'e sayıyla yazılır.

### M4 — bileşenler (`library/narration/`)
- `NarrationScript`: M2 segmentlerinden okunacak öğeler. `NarrationItem(segmentId, pageIndex, spokenText, language)`. Kaynak kararı `NarrationSourceResolver`'dadır:
  - Kitap `tr` → kaynak metin, `tr` ses, normalleştirici açık.
  - Yabancı + `TRANSLATION` → `TranslationRepository` çıktısı, `tr` ses, normalleştirici açık.
  - Yabancı + `ORIGINAL` → kaynak metin, kaynak dil sesi.
  - Boş, yalnız şekil veya süs içeren sayfa atlanır. Ardışık boş sayfalar tek notla bildirilir ("Sayfa 12–14: okunacak metin yok").
  - Sayfa aşan cümle başladığı sayfaya aittir (M2 kimliği `p{başlangıç}:s{i}`); bir kez okunur.
- `NarrationSynth` (arayüz): `suspend fun synthesize(text, language, voice, speed): List<PcmAudio>`. Gerçek uygulama `SpeechService` planlayıcı + sentez çağrılarını kullanır. Uzun cümle planlayıcıda parçalara bölünür. Parçalar aynı öğeye aittir; vurgu tek kalır. Parça arası sessizlik (`pauseAfterMs`) öğenin karelerine dahildir. Test için `FakeNarrationSynth` bilinen uzunlukta PCM üretir.
- `AudioSink` (arayüz): `write`, `play`, `pause`, `flush`, `headFrames()`, `sampleRate`. Gerçek uygulama `AudioTrackSink` (MODE_STREAM, mono 16 bit, `USAGE_MEDIA` + `CONTENT_TYPE_SPEECH`, tampon ~0,5 s). Test için sanal saatli `FakeAudioSink`.
- `FrameTimeline` (saf): her öğenin ilk karesi yazıldığı anda `(segmentId, startFrame)` kaydedilir. Kareler `Long`; `playbackHeadPosition` 32 bit işaretsiz okunur ve taşma sayılır. `segmentAt(head)` ikili arama. `reset(baseFrame)` yeni dönem açar; taban kare cihazdan okunur, sıfır varsayılmaz.
- `NarrationEngine` (durum makinesi, coroutine): `Idle`, `Preparing`, `Playing`, `Buffering`, `Paused`, `Ended`, `Error`.
  - Sentez işçisi: tek coroutine. Önde en fazla 3 öğe ve en fazla 60 s PCM tutar.
  - Yazıcı: öğeleri sırayla ~100 ms dilimlerle yazar. Bir öğe yazılmaya başladıysa o öğe sonuna kadar aynı PCM ile yazılır.
  - Yoklayıcı: oynarken ~50 ms'de bir `headFrames()` okur, `FrameTimeline.segmentAt` ile etkin öğeyi bulur. Değişince `activeSegment` yayınlar ve konumu kaydeder.
  - Yetersiz besleme: baş, yazılan son kareye ulaştı ve kuyruk boşsa `Buffering`. Vurgu son öğede kalır.
  - Duraklat: `pause()`; tampon ve baş korunur. Devam: `play()`.
  - Atla/ara (cümle, sayfa, dokunulan cümle): `pause` → `flush` → sentez işi iptal → `timeline.reset(head)` → kuyruk hedef öğeden kurulur → ilk PCM hazır olunca `play`.
  - Hız/ses/kaynak değişimi: yazılmaya başlamamış PCM atılır ve yeni ayarla yeniden sentezlenir. Çalan öğe eski hızla biter. Yeni hız en geç bir cümle sonra duyulur. Kareler yazma anında kaydedildiği için vurgu kaymaz. Örnekleme hızı değişirse yeni `AudioTrack` ve yeni dönem açılır.
  - TTS hatası: öğe atlanır, `skippedSegments` listesine eklenir, not gösterilir. Art arda 3 hata → `Error` ve durdur.
  - Çeviri hatası (sayfa): sayfa okunmaz; durdurulur; mesaj + "Yeniden dene" + "Orijinali oku".
- `PlaybackClock`: varsayılan kaynak `playbackHeadPosition`. Bluetooth kulaklıkta cihaz testi sesi belirgin geride bulursa (> 150 ms) `AudioTrack.getTimestamp` tabanlı saat aynı arayüzle seçilir. İkisi de `AudioTrack` oynatma konumudur; sentez olayı değildir.
- Ön hazırlık: etkin öğe sayfanın son 3 öğesindeyse sonraki sayfanın metni ve çevirisi istenir. Hizmet okuyucu ekranından bağımsızdır. Bu yüzden `PageTextSource` ve `TranslationRepository` uygulama düzeyinde bir `BookTextServices` kaydına taşınır; okuyucu ViewModel'i de aynı örneği kullanır.

### M4 — ağır iş paylaşımı (`HeavyWorkQueue`)
- Tek kuyruk, tek işçi kalır. Aynı anda tek ağır iş (OCR, çeviri veya TTS sentezi) çalışır.
- Öncelikler: 0 = anlatım TTS sentezi; 1 = anlatılan sayfanın metni/çevirisi; 2 = görünen sayfa (okuyucu); 3 = ön hazırlık sayfaları.
- Kabul kapısı: anlatım çalarken öncelik 2–3 işleri yalnız önde hazır ses ≥ 10 s ise başlar. Neden: bir sayfa çevirisi veya OCR birkaç saniye sürer; bu sürede ses kesilmemeli.
- TTS işi bir parça kadar kısadır; uzun işler arasına girer.
- Bellek: anlatım çalarken TTS modeli serbest bırakılmaz. `onTrimMemory` M2 kuralıyla önce OCR önbelleğini boşaltır. Sentez öncesi `ActivityManager.MemoryInfo.lowMemory` doğruysa OCR önbelleği boşaltılır.

### M4 — Media3 katmanı
- `NarrationPlayer : SimpleBasePlayer`: durum `NarrationEngine`'den. Medya öğesi tek kitaptır; başlık = kitap adı, alt başlık = "Sayfa N", süre bilinmez (`C.TIME_UNSET`), ilerleme çubuğu kapalı.
- Komutlar: oynat/duraklat, `SEEK_TO_NEXT`/`SEEK_TO_PREVIOUS` = sonraki/önceki cümle, `SET_SPEED_AND_PITCH` = hız (sentez hızına eşlenir), durdur. Bildirimde ek düğmeler: önceki/sonraki sayfa (`CommandButton` + özel oturum komutu).
- `NarrationService : MediaSessionService`: `MediaSession` sahibi. Oynatma durunca ön plandan çıkar; boşta 10 dk sonra kapanır.
- Ses odağı `AudioFocusRequest(AUDIOFOCUS_GAIN)` + `setWillPauseWhenDucked(true)`. Kayıp → duraklat. Geçici kayıp → duraklat, kazanınca devam (yalnız odağı kaybetmeden önce çalıyorsa). Eski API'de mevcut `SpeechAudioFocus.Legacy` deseni.
- `BECOMING_NOISY` alıcısı yalnız çalarken kayıtlıdır.
- `onPlaybackResumption`: süreç ölüyken kulaklık "oynat" düğmesi son kitabı son cümleden açar.
- UI zengin durumu (etkin `segmentId`, notlar, atlananlar) aynı süreçte `NarrationStateHub` (uygulama tekili `StateFlow`) ile alır. Kontrol komutları `MediaController` üzerinden gider.

### M4 — okuyucu UI
- `NarrationBar` (okuyucu altında): oynat/duraklat, önceki/sonraki cümle, önceki/sonraki sayfa, hız çipi, ses ve kaynak menüsü, uyku zamanlayıcısı, "Takip et" çipi. Dokunma alanları ≥ 48 dp; TalkBack etiketleri.
- Vurgu: sol panelde etkin öğenin her sayfa aralığındaki `PdfRect` kutuları `highlights` katmanında; sağ panelde satır arka plan rengi. Anlatım çalarken anlatım vurgusu dokunma seçiminin önündedir.
- `FollowController` (saf): takip açıkken etkin öğe görünür değilse iki panel ona kayar (`animateScrollToItem` ve sol panel kaydırma). Etkin öğenin başladığı sayfa `currentPage` değilse ve `autoPageTurn` açıksa `requestPage`. Kullanıcının kaydırma, yakınlaştırma veya elle sayfa değişimi takibi kapatır; "Takip et" açar. `autoPageTurn` kapalıysa çip "Okunan sayfaya git" olur.
- Seçili cümleden başlat: sağ panelde veya sol kutuda seçili cümle varken çubukta "Bu cümleden oku".
- Kaldığı yerden: `ReadingPosition(pageIndex, segmentId)` her öğe değişiminde ve duraklatmada yazılır (anlatımda geciktirme yok). Açılışta `segmentId` sayfada yoksa (ör. bölücü sürümü değişti) sayfa başından başlanır.
- Uyku zamanlayıcısı: süre dolunca etkin öğe bitince durur. "Sayfa sonunda": sayfanın son öğesinden sonra. "Bölüm sonunda": yeni `book_outline(path)` dışa aktarımı (mupdf `outlines`) ile bölüm sınırları; içindekiler yoksa seçenek gizlenir.
- Eksik ses paketi: oynat'a basınca iletişim kutusu (boyut ve lisans) → `DownloadManager.enqueue` Türkçe TTS paketi. İndirme bitince aynı cümleden başlar.

### Genelleme
- Türkçe kitap: çeviri yok, kaynak metin okunur. Yabancı kitap: çeviri veya orijinal.
- Taranmış kitap: OCR segmentleri aynı yoldan; OCR metni normalleştiriciden geçer, bilinmeyen biçim aynen kalır.
- RTL kaynak: M2 mantıksal sırayı verir; orijinal o dilin sesiyle, çeviri Türkçe okunur.
- Boş ve şekil sayfaları atlanır. Çok uzun cümle parçalanır, tek vurgu kalır.
- Dayanıklılık seti (`scratchpad/corpus`) her sayfası için normalleştirici çökmez ve harfli kelime kaybetmez.

## Test
- JVM:
  - `TurkishNumberSpeller`: 0–1000 tam tablo, seçili büyük sayılar, sıra ve ondalık.
  - `TurkishSpeechNormalizer`: kategori başına tablo testi (en az 150 durum); olumsuz durumlar (bağlamsız "I", "V", sayısız "s."); idempotans; harfli kelime korunumu; dayanıklılık seti üzerinde çökme yok.
  - `FrameTimeline`: sınırda tam kare, 32 bit taşma, dönem sıfırlama, çok parçalı öğe.
  - `NarrationEngine` (`FakeNarrationSynth` + `FakeAudioSink` + `StandardTestDispatcher`): oynat, duraklat/devam baş korunur, atla/ara, hız değişimi sonrası sınırlar doğru, yetersiz besleme, TTS hatası atlama, 3 hata durdurma, sayfa sonu, boş sayfa atlama, uyku zamanlayıcısı cümle sonunda durur.
  - `HeavyWorkQueue` kabul kapısı ve öncelik; `NarrationSourceResolver`; `FollowController`.
- Robolectric: `NarrationPlayer` durum eşlemesi ve komutları; Room göçü; `BECOMING_NOISY` alıcısı; ses odağı geçişleri.
- Enstrümantasyon (emülatör, CI): debug yapısında `FakeNarrationSynth` enjekte edilir; öğe k için bilinen uzunlukta ton PCM'i.
  - Vurgu senkronu: her değişimde baş karesi kaydedilir. Değişim, beklenen sınır karesi ile sınır + 1 yoklama aralığı arasında olmalı.
  - `MediaController` ile oynat/duraklat/sonraki/önceki; `adb shell input keyevent` ile medya tuşları; `dumpsys activity services` ile `mediaPlayback` ön plan hizmeti.
  - Süreç öldür → yeniden aç → aynı `segmentId`.
  - Risk: CI emülatörü `-no-audio` ile başlar. Baş ilerlemezse gerçek `AudioTrack` testi yerel emülatörde (ses açık) koşar; CI'da sanal saatli sink kullanılır. Bu ilk görevde doğrulanır.
- Emülatör elle tur (yerel, depoya girmez): Druid (tr), Odysseus (tr, şifreli), İlyada (tr, taranmış çift sayfa), blackmagic (en; çeviri ve orijinal) + dayanıklılık setinden RTL ve boş sayfalı PDF. Ekran görüntüleri: iki panel vurgu, sayfa aşan cümle, otomatik sayfa, takip çipi, hata notları.
- Cihaz kontrol listesi (Tab A9 gelene kadar **bekliyor**):
  - Dinleme: en az 5 ana dil konuşucusu; normalleştirici örnek listesi; duraklama doğallığı; vurgu-ses uyumu (hoparlör ve Bluetooth).
  - Ölçüm: TTFA, RTF, PSS (okuma + çeviri birlikte), 30 dk ısı ve pil, 60 dk uyku zamanlayıcısı.
  - Kontroller: kilit ekranı, bildirim, Bluetooth düğmeleri, sesli arama kesintisi, kulaklık çıkarma, süreç öldürme sonrası devam.

## Uygulayıcıya bırakılanlar
Yoklama aralığının kesin değeri (40–60 ms), `AudioTrack` tampon boyu, önden hazırlık ayarı, bildirim simgesi, vurgu renk tonu, kısaltma ve birim tablolarının genişliği, parça uzunluğu, Media3 sürümü (en son kararlı, `compileSdk 36` uyumlu).

## Builder-check kararları (2026-12-23, uygulayıcı kararı)
1. Ağır iş kuyruğu uygulama düzeyinde tek kopya (`BookTextServices`). Öncelikler: 0 anlatım TTS, 1 anlatılan sayfa, 2 görünen sayfa, 3 ön hazırlık. `admit` kapısı var. M2 Görev 8–11 bu şekilde uygulanır.
2. OCR çizimi için kitap başına referans sayımlı ortak belge tanıtıcısı kullanılır. Okuyucu ve hizmet bu tanıtıcıyı paylaşır.
3. Sıra sayısı ve Romen rakamı kuralı ("1. Dünya", "XIX. yüzyıl") M2 Görev 6'da uygulanır.
4. Anlatım sütunları (`voiceName`, `speechSpeed`, `readMode`) Room v2'ye girer, v3 göçü gerekmez.
5. `NarrationSynth`, `catalog.synthesizeSpeechPcm`'i ses ve hızı açıkça vererek çağırır. `SpeechService` davranışı değişmez.
6. Ön hazırlık, önde ≤ 30 sn ses kaldığında veya sayfanın son 3 cümlesine gelindiğinde (hangisi önce olursa) başlar. Sayfa geçişinde ses boşluğu bütçesi < 300 ms.
7. Tek TTS model yuvası kabul edilir. Farklı paket önizlenirse anlatım duraklar.
8. Vurgu senkron testi CI'da sanal saatli ses çıkışıyla, gerçek AudioTrack ile yerel emülatörde yapılır.
