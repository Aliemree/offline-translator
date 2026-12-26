package dev.davidv.translator.library.ottoman

import dev.davidv.translator.library.scan.recognize.Availability
import dev.davidv.translator.library.scan.recognize.PageRecognizer
import dev.davidv.translator.library.scan.recognize.ProcessedPage
import uniffi.bindings.CancelToken
import uniffi.bindings.OtaOcrModels
import uniffi.bindings.RecognizedPage
import uniffi.bindings.ScanException
import uniffi.bindings.recognizeOttomanPage
import uniffi.bindings.recognizeOttomanPageKraken
import java.io.File

/**
 * Printed Ottoman (Naskh) recognition of a page image, read by the model [choice] names (see
 * [OttomanPacks.recognizer]): the Kraken line recognizer ([nativeKraken]) for
 * [OttomanPacks.KRAKEN_ID], the strip recognizer ([native]) otherwise. The Kraken path gets the
 * choice's fallback models and reads a weak or unreadable page with them itself. Words come back in
 * logical order with their boxes and levels.
 *
 * [version] is `<choice id>:<recognizer file size>:<detector file name>:<detector file size>`, so
 * a page read by another recognizer or detector is told apart. With a fallback the id is
 * `<choice id>+<fallback id>` and the fallback's recognizer file size follows, since either
 * recognizer may read a page. A returned page carries the version of the recognizer that read it:
 * the choice's own without the fallback, or the fallback's when the Kraken path handed the page to
 * the strip path (its native version does not start with [KRAKEN_NATIVE_VERSION]). Without a choice the Arabic OCR pack is
 * needed ([Availability.NeedsPack], [arabicPackBytes] its download size, 0 when unknown).
 * [governed] wraps the native call, so the app's engine memory budget counts the loaded models.
 *
 * Word levels are not calibrated for Ottoman: measured on public-domain print, far fewer than
 * 95 % of `OK` words are right. Callers keep review styling on `OK` words too.
 */
class OttomanPrintedRecognizer(
  private val choice: () -> RecognizerChoice?,
  private val arabicPackBytes: () -> Long,
  private val governed: (() -> RecognizedPage) -> RecognizedPage = { it() },
  private val native: (OtaOcrModels, String, String, CancelToken) -> RecognizedPage = ::recognizeOttomanPage,
  private val nativeKraken: (OtaOcrModels, OtaOcrModels?, String, String, CancelToken) -> RecognizedPage =
    ::recognizeOttomanPageKraken,
) : PageRecognizer {
  override val id: String = ID

  override val version: String
    get() = choice()?.let(::versionOf) ?: UNAVAILABLE_VERSION

  /** True when a recognizer is installed; unlike [availability] it never reads the pack's download size. */
  fun isReady(): Boolean = choice() != null

  override fun availability(): Availability =
    if (isReady()) Availability.Ready else Availability.NeedsPack(OttomanPacks.CATALOG_ARABIC_PACK_ID, arabicPackBytes())

  /** @throws ScanException.Model when no recognizer is installed. */
  override suspend fun recognize(
    page: ProcessedPage,
    cancel: CancelToken,
  ): RecognizedPage {
    val current = choice() ?: throw ScanException.Model("no Ottoman recognizer is installed")
    if (current.id != OttomanPacks.KRAKEN_ID) {
      return governed { native(current.models, page.path, ID, cancel) }.copy(recognizerVersion = versionOf(current))
    }
    val fallback = current.fallback
    val read = governed { nativeKraken(current.models, fallback?.models, page.path, ID, cancel) }
    val byKraken = fallback == null || read.recognizerVersion.startsWith(KRAKEN_NATIVE_VERSION)
    val reader = if (byKraken) current.copy(fallback = null) else fallback
    return read.copy(recognizerVersion = versionOf(reader))
  }

  private fun versionOf(choice: RecognizerChoice): String {
    val detector = File(choice.models.detector)
    val fallback = choice.fallback
    val id = if (fallback == null) choice.id else choice.id + "+" + fallback.id
    val version = id + ":" + File(choice.models.recognizer).length() + ":" + detector.name + ":" + detector.length()
    return if (fallback == null) version else version + ":" + File(fallback.models.recognizer).length()
  }

  companion object {
    /** Recognizer id stored with every printed Ottoman result. */
    const val ID = "ottoman-print"

    /** Start of the native version of a page the Kraken path read itself (`KRAKEN_OCR_VERSION` in Rust). */
    const val KRAKEN_NATIVE_VERSION = "ota-kraken-1:"

    /** [version] while no recognizer is installed. */
    const val UNAVAILABLE_VERSION = "none"
  }
}
