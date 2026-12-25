package dev.davidv.translator.library.scan

/**
 * Decides whether the learned document-corner detector may run and be offered for download.
 * The classical detector stays the default until the model weights carry an explicit license
 * compatible with GPL-3.0 (see docs/DECISIONS.md).
 */
class DetectorPolicy(val weightsLicenseVerified: Boolean) {
  fun useModel(packInstalled: Boolean): Boolean = weightsLicenseVerified && packInstalled

  fun offerPack(): Boolean = weightsLicenseVerified

  companion object {
    /** Catalog kind of the document outline detector pack. */
    const val DOC_DETECT_KIND = "doc_detect"

    const val DOC_ALIGNER_WEIGHTS_LICENSE_VERIFIED: Boolean = false

    val PRODUCTION = DetectorPolicy(DOC_ALIGNER_WEIGHTS_LICENSE_VERIFIED)
  }
}
