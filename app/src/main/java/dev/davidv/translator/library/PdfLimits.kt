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

/** Pages a book may have; a PDF declaring more is refused as unreadable. */
const val MAX_PAGE_COUNT = 50_000

/**
 * Time opening a PDF and reading its page sizes may take before the file is refused as
 * unreadable, plus [OPEN_MS_PER_PAGE] for each page, so a long book on a slow or busy device is
 * not refused for its length.
 */
const val OPEN_TIMEOUT_MS = 30_000L

/** Extra open time per page; 50 000 pages add 100 s to [OPEN_TIMEOUT_MS]. */
const val OPEN_MS_PER_PAGE = 2L

/** Time drawing a book's cover, or reading its title, may take during import before it is skipped. */
const val IMPORT_STEP_TIMEOUT_MS = 10_000L

/**
 * Largest ratio between the long and the short edge of a page. Laid out at most
 * [dev.davidv.translator.library.reader.MAX_LAYOUT_WIDTH_PX] wide, a page this narrow stays below
 * the 262 143 px height that Compose constraints allow at that width; a more extreme page box is
 * widened to it.
 */
const val MAX_PAGE_ASPECT = 15f
