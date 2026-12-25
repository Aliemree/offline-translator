package dev.davidv.translator.library.scan.engine

import uniffi.bindings.CancelToken
import uniffi.bindings.CancelTokenInterface
import uniffi.bindings.PageEncoding
import uniffi.bindings.PdfMeta
import uniffi.bindings.ProcessRequest
import uniffi.bindings.ProcessedPageInfo
import uniffi.bindings.QuadDetection
import uniffi.bindings.QualityPreset
import uniffi.bindings.ScanPdfWriterInterface

/**
 * A [ScanEngine] that forwards every call to the engine [current] returns at that moment, so a
 * long-lived owner follows an engine that is replaced later (an instrumented test's fake).
 * A cancel token is only valid with the engine that made it; owners that replace the engine do
 * so between exports.
 */
class DelegatingScanEngine(
  private val current: () -> ScanEngine,
) : ScanEngine {
  override fun newCancelToken(): CancelToken = current().newCancelToken()

  override fun detectQuad(
    imagePath: String,
    useModel: Boolean,
  ): QuadDetection = current().detectQuad(imagePath, useModel)

  override fun detectLiveQuad(
    rgba: ByteArray,
    width: Int,
    height: Int,
  ): QuadDetection = current().detectLiveQuad(rgba, width, height)

  override fun processPage(
    request: ProcessRequest,
    cancel: CancelTokenInterface,
  ): ProcessedPageInfo = current().processPage(request, cancel)

  override fun estimatePageBytes(
    path: String,
    encoding: PageEncoding,
    preset: QualityPreset,
  ): Long = current().estimatePageBytes(path, encoding, preset)

  override fun openWriter(
    outputPath: String,
    meta: PdfMeta,
    preset: QualityPreset,
  ): ScanPdfWriterInterface = current().openWriter(outputPath, meta, preset)

  override fun verifyPdf(
    path: String,
    expectedPages: Int,
  ) = current().verifyPdf(path, expectedPages)
}
