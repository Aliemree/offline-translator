package dev.davidv.translator.library.ottoman

import dev.davidv.translator.library.scan.recognize.Availability
import dev.davidv.translator.library.scan.recognize.PageRecognizer
import dev.davidv.translator.library.scan.recognize.ProcessedPage
import uniffi.bindings.CancelToken
import uniffi.bindings.OtaOcrModels
import uniffi.bindings.RecognizedPage
import uniffi.bindings.ScanException
import uniffi.bindings.recognizeOttomanPage
import java.io.File

/**
 * Printed Ottoman (Naskh) recognition of a page image with the strip recognizer, read by the
 * model [choice] names (see [OttomanPacks.recognizer]). Words come back in logical order with
 * their boxes and levels.
 *
 * [version] is `<choice id>:<recognizer file size>`, so a page read by another model is told
 * apart; the returned page carries the same version. Without a choice the Arabic OCR pack is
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
) : PageRecognizer {
  override val id: String = ID

  override val version: String
    get() = choice()?.let(::versionOf) ?: UNAVAILABLE_VERSION

  override fun availability(): Availability =
    if (choice() != null) Availability.Ready else Availability.NeedsPack(OttomanPacks.CATALOG_ARABIC_PACK_ID, arabicPackBytes())

  /** @throws ScanException.Model when no recognizer is installed. */
  override suspend fun recognize(
    page: ProcessedPage,
    cancel: CancelToken,
  ): RecognizedPage {
    val current = choice() ?: throw ScanException.Model("no Ottoman recognizer is installed")
    val version = versionOf(current)
    return governed { native(current.models, page.path, ID, cancel) }.copy(recognizerVersion = version)
  }

  private fun versionOf(choice: RecognizerChoice): String = choice.id + ":" + File(choice.models.recognizer).length()

  companion object {
    /** Recognizer id stored with every printed Ottoman result. */
    const val ID = "ottoman-print"

    /** [version] while no recognizer is installed. */
    const val UNAVAILABLE_VERSION = "none"
  }
}
