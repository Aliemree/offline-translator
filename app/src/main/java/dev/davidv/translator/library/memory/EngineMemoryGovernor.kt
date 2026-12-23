package dev.davidv.translator.library.memory

import android.content.ComponentCallbacks2
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.util.EnumMap
import java.util.EnumSet

/** Frees the native engines; every call may block until a running call of that engine returns. */
interface EngineReleaser {
  fun releaseOcr()

  fun releaseSpeech()

  /** Drops every translation model that translates from or into [languageCode]. */
  fun releaseTranslationLanguage(languageCode: String)
}

/**
 * Keeps the native OCR, translation and speech engines within a memory budget.
 *
 * Callers wrap each engine call in [use] (or [useTranslation]). Before the call starts, loaded
 * engines that are not in use are freed in [EngineBudget.RELEASE_ORDER] until the native heap
 * ([nativeBytes]) plus the footprint of the engine about to run fits [budgetBytes]. An engine
 * that stays unused for its idle time is freed as well: OCR after [ocrIdleMillis], speech after
 * [speechIdleMillis], translation after [translationIdleMillis]. Only the models of the language
 * pair in use are kept loaded ([TranslationModelBudget]).
 *
 * An engine is never freed while a call to it runs. Releases run outside the governor's lock,
 * so a release that waits for a native call never blocks callers of other engines.
 */
class EngineMemoryGovernor(
  private val releaser: EngineReleaser,
  private val scope: CoroutineScope,
  private val budgetBytes: Long,
  private val nativeBytes: () -> Long,
  private val ocrIdleMillis: Long = OCR_IDLE_MILLIS,
  private val speechIdleMillis: Long = SPEECH_IDLE_MILLIS,
  private val translationIdleMillis: Long = TRANSLATION_IDLE_MILLIS,
  private val log: (message: String, error: Throwable?) -> Unit = ::logToAndroid,
) {
  private val lock = Any()
  private val loaded = EnumSet.noneOf(HeavyEngine::class.java)
  private val inUse = EnumMap<HeavyEngine, Int>(HeavyEngine::class.java)
  private val idleJobs = EnumMap<HeavyEngine, Job>(HeavyEngine::class.java)
  private val languages = TranslationModelBudget()

  /** Runs [block] as a call to [engine], after freeing what the budget needs. */
  inline fun <T> use(
    engine: HeavyEngine,
    block: () -> T,
  ): T {
    begin(engine)
    try {
      return block()
    } finally {
      end(engine)
    }
  }

  /** As [use] for a translation from [from] into [to]; models of other languages are evicted first. */
  inline fun <T> useTranslation(
    from: String,
    to: String,
    block: () -> T,
  ): T {
    beginTranslation(from, to)
    try {
      return block()
    } finally {
      end(HeavyEngine.TRANSLATION)
    }
  }

  /** Marks [engine] in use and frees other engines the budget cannot hold; pair it with [end]. */
  fun begin(engine: HeavyEngine) {
    val plan =
      synchronized(lock) {
        idleJobs.remove(engine)?.cancel()
        inUse[engine] = (inUse[engine] ?: 0) + 1
        val releasable = HeavyEngine.entries.filterTo(EnumSet.noneOf(HeavyEngine::class.java)) { (inUse[it] ?: 0) == 0 }
        EngineBudget.toRelease(engine, loaded, releasable, nativeBytes(), budgetBytes).onEach { forget(it) }
      }
    plan.forEach(::release)
    synchronized(lock) { loaded += engine }
  }

  /** As [begin] for a translation from [from] into [to]. */
  fun beginTranslation(
    from: String,
    to: String,
  ) {
    languages.use(from, to).forEach(::evictLanguage)
    begin(HeavyEngine.TRANSLATION)
  }

  /** Ends one call started with [begin]; the engine is freed once it stays idle long enough. */
  fun end(engine: HeavyEngine) {
    synchronized(lock) {
      val left = (inUse[engine] ?: 1) - 1
      if (left > 0) {
        inUse[engine] = left
        return
      }
      inUse.remove(engine)
      idleJobs.remove(engine)?.cancel()
      idleJobs[engine] =
        scope.launch {
          delay(idleMillis(engine))
          releaseIfIdle(engine)
        }
    }
  }

  /** Frees [engine] now unless a call to it runs; for callers that know it is no longer needed. */
  fun releaseIfIdle(engine: HeavyEngine) {
    val free =
      synchronized(lock) {
        if ((inUse[engine] ?: 0) > 0) return
        idleJobs.remove(engine)?.cancel()
        forget(engine)
        true
      }
    if (free) release(engine)
  }

  /**
   * Responds to [ComponentCallbacks2.onTrimMemory]: from [ComponentCallbacks2.TRIM_MEMORY_BACKGROUND]
   * on, and when the system runs low while the app is in front, every idle engine is freed. Hidden
   * UI alone frees only OCR, since narration may still be playing.
   */
  @Suppress("DEPRECATION")
  fun onTrimMemory(level: Int) {
    val engines =
      when {
        level >= ComponentCallbacks2.TRIM_MEMORY_BACKGROUND -> HeavyEngine.entries
        level == ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW || level == ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL ->
          HeavyEngine.entries
        level >= ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN -> listOf(HeavyEngine.OCR)
        else -> emptyList()
      }
    if (engines.isNotEmpty()) scope.launch { engines.forEach(::releaseIfIdle) }
  }

  /** Engines that may hold memory now; for tests and diagnostics. */
  fun loadedEngines(): Set<HeavyEngine> = synchronized(lock) { loaded.toSet() }

  /** Languages whose translation models may be loaded; for tests and diagnostics. */
  fun loadedLanguages(): List<String> = languages.loadedLanguages()

  // Called with the lock held.
  private fun forget(engine: HeavyEngine) {
    loaded.remove(engine)
  }

  private fun idleMillis(engine: HeavyEngine): Long =
    when (engine) {
      HeavyEngine.OCR -> ocrIdleMillis
      HeavyEngine.SPEECH -> speechIdleMillis
      HeavyEngine.TRANSLATION -> translationIdleMillis
    }

  private fun release(engine: HeavyEngine) {
    try {
      when (engine) {
        HeavyEngine.OCR -> releaser.releaseOcr()
        HeavyEngine.SPEECH -> releaser.releaseSpeech()
        HeavyEngine.TRANSLATION -> languages.releaseAll().forEach(::evictLanguage)
      }
      log("Released $engine; native heap ${nativeBytes() / MIB} MiB", null)
    } catch (e: Exception) {
      // A failed release only keeps memory longer; the engine still works.
      log("Releasing $engine failed", e)
    }
  }

  private fun evictLanguage(code: String) {
    try {
      releaser.releaseTranslationLanguage(code)
    } catch (e: Exception) {
      log("Evicting the models of $code failed", e)
    }
  }

  companion object {
    private const val TAG = "EngineMemoryGovernor"

    private fun logToAndroid(
      message: String,
      error: Throwable?,
    ) {
      if (error == null) Log.i(TAG, message) else Log.w(TAG, message, error)
    }

    const val OCR_IDLE_MILLIS = 20_000L
    const val SPEECH_IDLE_MILLIS = 90_000L
    const val TRANSLATION_IDLE_MILLIS = 180_000L
  }
}
