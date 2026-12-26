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

/**
 * The app's transliteration engine. It opens the lexicon pack under [baseDir] when one is
 * installed and checks out, and otherwise reads by the built-in closed-class list and the spelling
 * rules, so the Latin layer always has text; [state] says which. A pack found damaged is deleted. [reload] drops the open engine after the pack was installed
 * or deleted, and the next [engine] call opens what is on disk then.
 */
class OttomanLexicon(
  private val baseDir: File,
  private val placeholder: String,
) {
  @Volatile private var current: Pair<OtaSentences, LexiconState>? = null

  /** The engine; null only when the native library cannot run. */
  fun engine(): OtaSentences? = load()?.first

  /** The lexicon pack's state as last opened. */
  fun state(): LexiconState = load()?.second ?: OttomanPacks.lexiconState(baseDir)

  /** Forgets the open engine; call after the pack was installed or removed. */
  fun reload() {
    current = null
  }

  @Synchronized
  private fun load(): Pair<OtaSentences, LexiconState>? {
    current?.let { return it }
    val loaded =
      try {
        open()
      } catch (e: UnsatisfiedLinkError) {
        Log.w(TAG, "The transliteration engine is not available", e)
        return null
      }
    current = loaded
    return loaded
  }

  // The native open checks every file of the pack against its manifest (size and SHA-256) while it
  // reads them, so the pack is read once. A pack whose files do not match is deleted, as a mismatch
  // never heals; a pack of an unknown format is kept, so the reader can ask for an app update.
  private fun open(): Pair<OtaSentences, LexiconState> {
    val dir = OttomanPacks.lexiconDir(baseDir) ?: return Native(OtaEngine.rulesOnly(), placeholder) to LexiconState.MISSING
    return try {
      Native(OtaEngine.open(dir.absolutePath), placeholder) to LexiconState.INSTALLED
    } catch (e: OtaException.PackVersion) {
      Log.w(TAG, "Lexicon pack format is not supported")
      Native(OtaEngine.rulesOnly(), placeholder) to LexiconState.UNSUPPORTED
    } catch (e: OtaException.PackCorrupt) {
      Log.w(TAG, "Lexicon pack does not match its manifest; it is removed")
      OttomanPacks.deleteLexicon(baseDir)
      Native(OtaEngine.rulesOnly(), placeholder) to LexiconState.CORRUPT
    } catch (e: OtaException) {
      Log.w(TAG, "Lexicon pack could not be read", e)
      Native(OtaEngine.rulesOnly(), placeholder) to LexiconState.CORRUPT
    }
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
  }
}
