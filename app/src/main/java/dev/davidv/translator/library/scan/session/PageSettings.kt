package dev.davidv.translator.library.scan.session

import dev.davidv.translator.library.data.ScanPageEntity
import dev.davidv.translator.library.data.ScanSessionEntity
import org.json.JSONException
import org.json.JSONObject
import uniffi.bindings.ColorMode
import uniffi.bindings.FilterParams
import uniffi.bindings.ProcessRequest

/**
 * The stored form of a page's adjustments (`scan_pages.filterJson`). A missing or unreadable field
 * takes its value from [DEFAULT], so `{}` (the value of a new page) means the defaults and a row
 * written by an older version still processes.
 */
object FilterJson {
  /** Neutral brightness and contrast, light sharpening, shadow and noise removal, fine deskew. */
  val DEFAULT =
    FilterParams(
      brightness = 0f,
      contrast = 1f,
      sharpness = 0.5f,
      shadowRemoval = true,
      denoise = true,
      deskew = true,
    )

  fun encode(params: FilterParams): String =
    JSONObject()
      .put(BRIGHTNESS, params.brightness.toDouble())
      .put(CONTRAST, params.contrast.toDouble())
      .put(SHARPNESS, params.sharpness.toDouble())
      .put(SHADOW_REMOVAL, params.shadowRemoval)
      .put(DENOISE, params.denoise)
      .put(DESKEW, params.deskew)
      .toString()

  fun decode(json: String): FilterParams {
    val root =
      try {
        JSONObject(json)
      } catch (_: JSONException) {
        return DEFAULT
      }
    return FilterParams(
      brightness = root.float(BRIGHTNESS, DEFAULT.brightness),
      contrast = root.float(CONTRAST, DEFAULT.contrast),
      sharpness = root.float(SHARPNESS, DEFAULT.sharpness),
      shadowRemoval = root.optBoolean(SHADOW_REMOVAL, DEFAULT.shadowRemoval),
      denoise = root.optBoolean(DENOISE, DEFAULT.denoise),
      deskew = root.optBoolean(DESKEW, DEFAULT.deskew),
    )
  }

  private fun JSONObject.float(
    key: String,
    fallback: Float,
  ): Float {
    val value = optDouble(key, Double.NaN).toFloat()
    return if (value.isFinite()) value else fallback
  }

  private const val BRIGHTNESS = "brightness"
  private const val CONTRAST = "contrast"
  private const val SHARPNESS = "sharpness"
  private const val SHADOW_REMOVAL = "shadowRemoval"
  private const val DENOISE = "denoise"
  private const val DESKEW = "deskew"
}

/** The page's colour mode; an unknown stored value reads as the session kind's default. */
fun ScanPageEntity.colorModeOr(fallback: ColorMode): ColorMode = ColorMode.entries.firstOrNull { it.name == colorMode } ?: fallback

/** File extension of the processed image in [mode]: black and white pages are bilevel PNGs. */
fun processedExtension(mode: ColorMode): String = if (mode == ColorMode.BLACK_WHITE) "png" else "jpg"

/**
 * The processing request for [page] with its stored outline, rotation, mode and adjustments, or
 * null while the page has no readable outline. The output goes to the name of the page's current
 * settings version ([ScanFiles.processedName]); the returned name is what
 * [ScanRepository.setProcessed] records.
 */
fun processRequest(
  files: ScanFiles,
  session: ScanSessionEntity,
  page: ScanPageEntity,
): Pair<ProcessRequest, String>? {
  val quad = page.quadJson?.let(QuadJson::decode) ?: return null
  val mode = page.colorModeOr(scanDefaults(session.scanKind).colorMode)
  val name = ScanFiles.processedName(page.id, page.processedVersion, processedExtension(mode))
  val request =
    ProcessRequest(
      originalPath = files.original(session, page.originalName).path,
      quad = quad,
      rotationQuarters = page.rotation.mod(4).toUByte(),
      mode = mode,
      params = FilterJson.decode(page.filterJson),
      outputPath = files.processed(session.id, name).path,
    )
  return request to name
}
