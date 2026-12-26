package dev.davidv.translator.library.ottoman

import android.util.Log
import uniffi.bindings.LexEntryView
import uniffi.bindings.OcrWordSpan
import uniffi.bindings.OtaEngine
import uniffi.bindings.OtaException
import uniffi.bindings.OtaSentence
import uniffi.bindings.TokenOverride
import uniffi.bindings.UserLexEntry
import java.io.File
import java.util.concurrent.atomic.AtomicLong

/** Opens the transliteration engine with the lexicon pack's state. */
internal fun interface LexiconOpener {
  fun open(): Pair<OtaSentences, LexiconState>
}

/**
 * The app's transliteration engine. It opens the lexicon pack under [baseDir] when one is
 * installed and checks out, and otherwise reads by the built-in closed-class list and the spelling
 * rules, so the Latin layer always has text; [state] says which. A pack found damaged is deleted
 * and then reported as [LexiconState.MISSING], since nothing is left on disk. [reload] drops the
 * open engine after the pack was installed or deleted, or after the app's language changed, and
 * the next [engine] call opens what is on disk then. [opener] opens the engine and is replaced in
 * tests only.
 */
class OttomanLexicon internal constructor(
  private val baseDir: File,
  private val opener: LexiconOpener,
) {
  /**
   * [placeholder] gives the text shown for an unreadable word; it is read each time the engine
   * opens, so a [reload] after a language change brings the new language's text.
   */
  constructor(baseDir: File, placeholder: () -> String) : this(baseDir, LexiconOpener { openNative(baseDir, placeholder()) })

  constructor(baseDir: File, placeholder: String) : this(baseDir, placeholder = { placeholder })

  @Volatile private var current: Pair<OtaSentences, LexiconState>? = null

  // Counts [reload] calls; an engine opened across a reload is used once but not kept, since the
  // pack it read may be gone or replaced.
  private val generation = AtomicLong()

  /** The engine; null only when the native library cannot run. */
  fun engine(): OtaSentences? = load()?.first

  /** The lexicon pack's state as last opened. */
  fun state(): LexiconState = load()?.second ?: OttomanPacks.lexiconState(baseDir)

  /**
   * The share of a page's words the installed lexicon pack reads, for the text gate; null while no
   * pack is installed, since the rules alone say nothing about whether a word is real.
   */
  fun installedHitRate(): ((List<String>) -> Float)? {
    val (engine, state) = load() ?: return null
    return if (state == LexiconState.INSTALLED) engine::hitRate else null
  }

  /** Forgets the open engine; call after the pack was installed or removed, or the language changed. */
  fun reload() {
    generation.incrementAndGet()
    current = null
  }

  @Synchronized
  private fun load(): Pair<OtaSentences, LexiconState>? {
    current?.let { return it }
    val opened = generation.get()
    val loaded =
      try {
        opener.open()
      } catch (e: UnsatisfiedLinkError) {
        Log.w(TAG, "The transliteration engine is not available", e)
        return null
      }
    if (generation.get() == opened) current = loaded
    return loaded
  }

  private class Native(
    private val engine: OtaEngine,
    placeholder: String,
  ) : OtaSentences {
    init {
      engine.setPlaceholder(placeholder)
    }

    override fun sentence(
      text: String,
      ocr: List<OcrWordSpan>,
      overrides: List<TokenOverride>,
      quoteOff: Boolean,
    ): OtaSentence = engine.sentence(text, ocr, overrides, quoteOff)

    override fun setUserLexicon(entries: List<UserLexEntry>) = engine.setUserLexicon(entries)

    // The pack's content identity, not its data version: a rebuilt pack keeps the version string
    // while its record ids move.
    override val lexiconVersion: String = engine.lexiconId()

    override fun lookup(form: String): List<LexEntryView> = engine.lookup(form)

    override fun lookupRecord(lexId: UInt): LexEntryView? = engine.lookupRecord(lexId)

    override fun hitRate(words: List<String>): Float = engine.hitRate(words)
  }

  private companion object {
    const val TAG = "OttomanLexicon"

    // The native open checks every file of the pack against its manifest (size and SHA-256) while
    // it reads them, so the pack is read once. A pack whose files do not match is deleted, as a
    // mismatch never heals; a pack of an unknown format is kept, so the reader can ask for an app
    // update.
    fun openNative(
      baseDir: File,
      placeholder: String,
    ): Pair<OtaSentences, LexiconState> {
      val dir = OttomanPacks.lexiconDir(baseDir) ?: return Native(OtaEngine.rulesOnly(), placeholder) to LexiconState.MISSING
      return try {
        Native(OtaEngine.open(dir.absolutePath), placeholder) to LexiconState.INSTALLED
      } catch (e: OtaException.PackVersion) {
        Log.w(TAG, "Lexicon pack format is not supported")
        Native(OtaEngine.rulesOnly(), placeholder) to LexiconState.UNSUPPORTED
      } catch (e: OtaException.PackCorrupt) {
        Log.w(TAG, "Lexicon pack does not match its manifest; it is removed")
        OttomanPacks.deleteLexicon(baseDir)
        Native(OtaEngine.rulesOnly(), placeholder) to LexiconState.MISSING
      } catch (e: OtaException) {
        Log.w(TAG, "Lexicon pack could not be read", e)
        Native(OtaEngine.rulesOnly(), placeholder) to LexiconState.CORRUPT
      }
    }
  }
}
