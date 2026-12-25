package dev.davidv.translator.library.scan.engine

import uniffi.bindings.CancelToken
import uniffi.bindings.CancelTokenInterface
import uniffi.bindings.PageEncoding
import uniffi.bindings.PdfMeta
import uniffi.bindings.ProcessRequest
import uniffi.bindings.ProcessedPageInfo
import uniffi.bindings.QuadDetection
import uniffi.bindings.QualityPreset
import uniffi.bindings.ScanException
import uniffi.bindings.ScanPdfWriterInterface
import uniffi.bindings.detectQuadRgba

/**
 * The native scan operations the scanner screens use: page outline detection, page processing,
 * PDF writing and checking. Every call blocks and may take seconds, so callers run it on a
 * background thread (the heavy-work queue). Errors are [ScanException]s.
 *
 * Cancel tokens come from [newCancelToken], so a token always matches the engine that polls it.
 */
interface ScanEngine {
  /** A fresh token for one [processPage] call or one PDF writer's pages. */
  fun newCancelToken(): CancelToken

  /** Finds the page outline in the upright image at [imagePath]; with [useModel] the learned detector runs first. */
  @Throws(ScanException::class)
  fun detectQuad(
    imagePath: String,
    useModel: Boolean,
  ): QuadDetection

  /**
   * Finds the page outline in one [width] × [height] RGBA camera frame with the classic detector,
   * for the live preview; fast enough to run a few times a second on a 640 × 480 frame.
   */
  fun detectLiveQuad(
    rgba: ByteArray,
    width: Int,
    height: Int,
  ): QuadDetection = detectQuadRgba(rgba, width.toUInt(), height.toUInt())

  /** Writes the processed page described by [request] to its output path, whole or not at all. */
  @Throws(ScanException::class)
  fun processPage(
    request: ProcessRequest,
    cancel: CancelTokenInterface,
  ): ProcessedPageInfo

  /** Bytes the processed page at [path] would add to a PDF made with [preset]. */
  @Throws(ScanException::class)
  fun estimatePageBytes(
    path: String,
    encoding: PageEncoding,
    preset: QualityPreset,
  ): Long

  /** Starts a PDF at [outputPath]; pages are added one at a time and the file appears on finish. */
  @Throws(ScanException::class)
  fun openWriter(
    outputPath: String,
    meta: PdfMeta,
    preset: QualityPreset,
  ): ScanPdfWriterInterface

  /** Throws [ScanException] unless the PDF at [path] opens, has [expectedPages] pages and shows content. */
  @Throws(ScanException::class)
  fun verifyPdf(
    path: String,
    expectedPages: Int,
  )
}
