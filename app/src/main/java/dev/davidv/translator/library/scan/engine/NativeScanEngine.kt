package dev.davidv.translator.library.scan.engine

import dev.davidv.translator.LanguageCatalog
import uniffi.bindings.CancelToken
import uniffi.bindings.CancelTokenInterface
import uniffi.bindings.PageEncoding
import uniffi.bindings.PdfMeta
import uniffi.bindings.ProcessRequest
import uniffi.bindings.ProcessedPageInfo
import uniffi.bindings.QuadDetection
import uniffi.bindings.QualityPreset
import uniffi.bindings.ScanPdfWriter
import uniffi.bindings.ScanPdfWriterInterface

/**
 * [ScanEngine] backed by the Rust scan module. [catalog] gives the catalog published at call
 * time, whose installed document-detection pack the learned detector uses; null runs the classic
 * detector only.
 */
class NativeScanEngine(
  private val catalog: () -> LanguageCatalog?,
) : ScanEngine {
  override fun newCancelToken(): CancelToken = CancelToken()

  override fun detectQuad(
    imagePath: String,
    useModel: Boolean,
  ): QuadDetection {
    val current = if (useModel) catalog() else null
    return current?.detectPageQuad(imagePath, useModel = true)
      ?: uniffi.bindings.detectPageQuad(null, imagePath, false)
  }

  override fun processPage(
    request: ProcessRequest,
    cancel: CancelTokenInterface,
  ): ProcessedPageInfo = uniffi.bindings.processPage(request, nativeToken(cancel))

  override fun estimatePageBytes(
    path: String,
    encoding: PageEncoding,
    preset: QualityPreset,
  ): Long = uniffi.bindings.estimatePageBytes(path, encoding, preset).toLong()

  override fun openWriter(
    outputPath: String,
    meta: PdfMeta,
    preset: QualityPreset,
  ): ScanPdfWriterInterface = ScanPdfWriter.create(outputPath, meta, preset)

  override fun verifyPdf(
    path: String,
    expectedPages: Int,
  ) {
    require(expectedPages > 0) { "A scan PDF has at least one page" }
    uniffi.bindings.verifyScanPdf(path, expectedPages.toUInt())
  }

  private fun nativeToken(cancel: CancelTokenInterface): CancelToken =
    requireNotNull(cancel as? CancelToken) { "Cancel token must come from newCancelToken()" }
}
