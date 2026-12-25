package dev.davidv.translator.library.ottoman

import android.util.Log
import uniffi.bindings.OcrWordSpan
import uniffi.bindings.OtaEngine
import uniffi.bindings.OtaException
import uniffi.bindings.OtaSentence
import uniffi.bindings.TokenOverride
import uniffi.bindings.UserLexEntry
import java.io.File

/**
 * The app's transliteration engine. It opens the lexicon pack under [baseDir] when one is
 * installed and checks out, and otherwise reads by the spelling rules alone, so the Latin layer
 * always has text; [state] says which. [reload] drops the open engine after the pack was installed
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

  private fun open(): Pair<OtaSentences, LexiconState> {
    val dir = OttomanPacks.lexiconDir(baseDir)
    val state = if (dir == null) LexiconState.MISSING else OttomanLexiconPack.state(dir)
    if (dir != null && state == LexiconState.INSTALLED) {
      try {
        return Native(OtaEngine.open(dir.absolutePath), placeholder) to LexiconState.INSTALLED
      } catch (e: OtaException.PackVersion) {
        Log.w(TAG, "Lexicon pack format is not supported", e)
        return Native(OtaEngine.rulesOnly(), placeholder) to LexiconState.UNSUPPORTED
      } catch (e: OtaException) {
        Log.w(TAG, "Lexicon pack could not be opened", e)
        return Native(OtaEngine.rulesOnly(), placeholder) to LexiconState.CORRUPT
      }
    }
    return Native(OtaEngine.rulesOnly(), placeholder) to state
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

    override val lexiconVersion: String = engine.lexiconVersion()
  }

  private companion object {
    const val TAG = "OttomanLexicon"
  }
}
