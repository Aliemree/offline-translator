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

/** Time reading a book's title may take during import before it is skipped. */
const val IMPORT_STEP_TIMEOUT_MS = 10_000L

/**
 * Largest ratio between the long and the short edge of a page. Laid out at most
 * [dev.davidv.translator.library.reader.MAX_LAYOUT_WIDTH_PX] wide, a page this narrow stays below
 * the 262 143 px height that Compose constraints allow at that width; a more extreme page box is
 * widened to it.
 */
const val MAX_PAGE_ASPECT = 15f

/** Widest cover the library draws; a cover is a small picture beside the title, not a page. */
const val COVER_WIDTH_PX = 320

/** Largest cover file; a picture that does not fit is drawn smaller until it does. */
const val COVER_MAX_BYTES = 200 * 1024

/**
 * Time drawing a cover may take. A cover not ready by then leaves the placeholder for good; the
 * book is never held back for it and the drawing is not tried again.
 */
const val COVER_TIMEOUT_MS = 5_000L

/**
 * A page whose drawing takes longer than this is heavy: the reader says the page is being drawn,
 * and the book stops drawing pages ahead of the reader so the visible page is not kept waiting.
 */
const val HEAVY_PAGE_MS = 2_000L

/** Width of the quick first picture of a page, as a fraction of its full width. */
const val LOW_RES_FRACTION = 0.25f

/**
 * Time after a document opens during which text recognition waits for the reader's first picture
 * of it. The renderer draws one page at a time, so a page drawn for OCR first would hold the page
 * on screen back; with no reader (narration alone) recognition starts once this time is up.
 */
const val FIRST_PICTURE_WAIT_MS = 1_000L
