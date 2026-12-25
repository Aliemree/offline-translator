package dev.davidv.translator.audit

/**
 * A window the screen matrix lays every screen out in, in dp. The display is resized to it with
 * `wm size` and `wm density`, so dialogs, sheets and the system bars take the same size as on the
 * modelled device.
 */
data class AuditWindow(
  val name: String,
  val widthDp: Int,
  val heightDp: Int,
) {
  /** The `wm size` and `wm density` values that give this window on any emulator. */
  val widthPx: Int get() = widthDp * densityDpi / BASELINE_DPI
  val heightPx: Int get() = heightDp * densityDpi / BASELINE_DPI
  val densityDpi: Int get() = if (minOf(widthDp, heightDp) >= TABLET_MIN_DP) TABLET_DPI else PHONE_DPI

  override fun toString(): String = name

  companion object {
    private const val BASELINE_DPI = 160
    private const val TABLET_MIN_DP = 600

    // 480 dpi gives whole pixels for the phone sizes (1080 × 1920). 160 dpi gives whole pixels
    // for 1006 × 600 dp; the density only changes pixel sizes, never the dp layout.
    private const val PHONE_DPI = 480
    private const val TABLET_DPI = 160

    val PHONE_PORTRAIT = AuditWindow("telefon-dikey", 360, 640)
    val PHONE_LANDSCAPE = AuditWindow("telefon-yatay", 640, 360)
    val TABLET_PORTRAIT = AuditWindow("tablet-dikey", 600, 1006)

    /** A Galaxy Tab A9 in landscape. */
    val TABLET_LANDSCAPE = AuditWindow("tablet-yatay", 1006, 600)

    val ALL = listOf(PHONE_PORTRAIT, PHONE_LANDSCAPE, TABLET_PORTRAIT, TABLET_LANDSCAPE)
  }
}

/** The font scales of the matrix; 2.0 is the largest Android 14 and later offer (non-linear). */
val AUDIT_FONT_SCALES = listOf(1.0f, 1.3f, 2.0f)

/**
 * Every screen, dialog and sheet the matrix lays out. [pending] names why a screen is not laid out
 * yet; such a screen is listed in the findings file, never counted as passing.
 */
enum class AuditScreen(
  val fileName: String,
  val pending: String? = null,
) {
  HOME("ana-sayfa"),
  HOME_FIRST_RUN("ana-sayfa-ilk-acilis"),
  LIBRARY("kitaplik"),
  LIBRARY_DELETE_CONFIRM("kitaplik-silme-onayi"),
  READER_PAGE("okuyucu-sayfa"),
  READER_TOC("okuyucu-icindekiler"),
  READER_GO_TO_PAGE("okuyucu-sayfaya-git"),
  READER_BOOKMARKS("okuyucu-yer-imleri"),
  READER_EXIT_PROMPT("okuyucu-cikis-sorusu"),
  NARRATION_BAR("anlatim-cubugu"),
  VOICE_SETTINGS("ses-ayarlari"),
  MISSING_VOICE("ses-paketi-sorusu"),
  BOOK_LANGUAGE("kitap-dili"),
  PACK_DOWNLOAD("paket-indirme"),
  SETTINGS("ayarlar"),
  SETTINGS_ADVANCED("ayarlar-gelismis"),
  LANGUAGE_MANAGER("dil-yoneticisi"),
  LANGUAGE_SETUP("dil-kurulumu"),
  TRANSLATOR("cevirmen"),
  HOW_TO_USE("nasil-kullanilir"),
  LICENSES("lisanslar"),
  CAMERA_PERMISSION("kamera-izni"),
  SCAN_CAPTURE("tarayici-cekim"),
  SCAN_DRAFTS("tarayici-yarim-taramalar"),
  SCAN_EDITOR("tarayici-duzenleyici"),
  SCAN_EXPORT("tarayici-disa-aktarma"),
  SCAN_REVIEW("tarayici-inceleme"),
  READER_TEXT_MODES(
    "okuyucu-metin-ceviri-ikisi",
    pending = "Metin, Çeviri ve İkisi görünümleri dil paketi ve metin modeli ister; matris yalnız sayfa görünümünü kurar.",
  ),
  IMAGE_TRANSLATION("goruntu-cevirisi", pending = "Görüntü çevirisi OCR ve çeviri paketleriyle gerçek bir resim ister."),
  LIVE_CAMERA("kamera", pending = "Canlı kamera ekranı ana uygulama görünüm modelini ve kamera akışını ister."),
  PROCESS_TEXT_POPUP("acilir-ceviri", pending = "Açılır çeviri penceresi ayrı bir etkinliktir ve çeviri paketi ister."),
  STORAGE("depolama", pending = "Depolama ekranı henüz yok."),
  OTTOMAN_PANEL("osmanlica-panel", pending = "Osmanlıca panel katmanları henüz yok."),
  SETTINGS_OTTOMAN("ayarlar-osmanlica", pending = "Ayarlar > Osmanlıca bölümü henüz yok."),
}

/**
 * A finding the matrix reports but does not fail on: [screen]'s finding lines that contain
 * [match], only in [windows] at [scales], where the finding was seen. Each one is recorded with its
 * reason in docs/DECISIONS.md; a new finding in another window, scale or node still fails.
 */
data class AcceptedFinding(
  val screen: AuditScreen,
  val match: String,
  val windows: List<AuditWindow>,
  val scales: List<Float>,
  val reason: String,
)

private val PHONES = listOf(AuditWindow.PHONE_PORTRAIT, AuditWindow.PHONE_LANDSCAPE)

val ACCEPTED_FINDINGS =
  listOf(
    AcceptedFinding(
      AuditScreen.TRANSLATOR,
      "\"Fransızca\" taşıyor",
      listOf(AuditWindow.PHONE_LANDSCAPE),
      AUDIT_FONT_SCALES,
      "Upstream çevirmen: yatay telefonda giriş kartı kısa kalır; erişilebilirlik görevinde ele alınır.",
    ),
    AcceptedFinding(
      AuditScreen.TRANSLATOR,
      "\"Şu dilden çevir\" taşıyor",
      listOf(AuditWindow.PHONE_LANDSCAPE),
      AUDIT_FONT_SCALES,
      "Upstream çevirmen: yatay telefonda giriş kartı kısa kalır; erişilebilirlik görevinde ele alınır.",
    ),
    AcceptedFinding(
      AuditScreen.TRANSLATOR,
      "eylem kesik: düğüm",
      listOf(AuditWindow.PHONE_PORTRAIT, AuditWindow.TABLET_LANDSCAPE),
      listOf(2.0f),
      "Upstream çevirmen: büyük yazıda giriş alanı kartın içinde kesilir; erişilebilirlik görevinde ele alınır.",
    ),
    AcceptedFinding(
      AuditScreen.TRANSLATOR,
      "\"İSPANYOLCA\" satır sığmadı",
      listOf(AuditWindow.PHONE_PORTRAIT),
      listOf(2.0f),
      "Upstream çevirmen: dil etiketi telefonda 2,0 yazıda üç noktayla kısalır.",
    ),
    AcceptedFinding(
      AuditScreen.READER_TOC,
      "#toc-item-title",
      listOf(AuditWindow.PHONE_PORTRAIT),
      listOf(2.0f),
      "Kitaptan gelen uzun bölüm başlıkları iki satırda üç noktayla kısalır; tam başlık ekran okuyucuda okunur.",
    ),
    AcceptedFinding(
      AuditScreen.SCAN_EDITOR,
      "#editor-title",
      PHONES,
      listOf(2.0f),
      "Telefonda 2,0 yazıda \"Sayfalar (n)\" başlığı ekleme ve PDF düğmelerine yer bırakmak için üç noktayla kısalır; iki satır kelimeyi böler.",
    ),
    AcceptedFinding(
      AuditScreen.SCAN_REVIEW,
      "\"?\" taşıyor",
      listOf(AuditWindow.PHONE_PORTRAIT),
      listOf(1.3f, 2.0f),
      "İnceleme ekranındaki \"?\" rozeti 1,3 ve üstünde dairesinden taşar; ekran tarayıcı ekibinin dosyasındadır.",
    ),
  )
