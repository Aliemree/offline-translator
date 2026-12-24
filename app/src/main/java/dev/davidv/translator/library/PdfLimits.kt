package dev.davidv.translator.library

/** Largest file the library imports; a bigger PDF is refused before it is copied. */
const val MAX_IMPORT_BYTES = 1L shl 30

/** Page count above which an imported book carries a warning that it may be slow. */
const val PAGE_WARN_COUNT = 10_000

/** Longest edge of any page bitmap; a larger request is scaled down to fit, keeping the aspect ratio. */
const val MAX_BITMAP_EDGE = 4096

/** Time a page's text-layer extraction may take before the page is reported unreadable. */
const val EXTRACT_TIMEOUT_MS = 10_000L

/** Time OCR of one page may take before the page is reported unreadable. */
const val OCR_TIMEOUT_MS = 30_000L
