package dev.davidv.translator.library.scan.session

import uniffi.bindings.ColorMode

/**
 * Settings a new session of one kind starts with. Printed documents read best in gray and are
 * kept as a PDF only; handwriting keeps colour and its original photos, since the image is the
 * only lossless record of the hand.
 */
data class ScanDefaults(
  val colorMode: ColorMode,
  val recognizerId: String,
  val keepOriginals: Boolean,
)

fun scanDefaults(kind: ScanKind): ScanDefaults =
  when (kind) {
    ScanKind.DOCUMENT -> ScanDefaults(ColorMode.GRAY, "printed-ppocr", keepOriginals = false)
    ScanKind.HANDWRITING -> ScanDefaults(ColorMode.COLOR, "handwriting-tr", keepOriginals = true)
  }
