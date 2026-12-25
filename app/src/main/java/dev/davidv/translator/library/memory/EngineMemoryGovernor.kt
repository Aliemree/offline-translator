package dev.davidv.translator.library.memory

import android.content.ComponentCallbacks2
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import java.util.EnumMap
import java.util.EnumSet

/** Frees the native engines; every call may block until a running call of that engine returns. */
interface EngineReleaser {
  fun releaseOcr()

  fun releaseSpeech()

  /**
   * Drops at least every translation model that translates from or into [languageCode]. The
   * native eviction starts a new translation engine, so it drops the other loaded models and the
   * loaded voice too ([EngineBudget.ALSO_FREED]).
   */
  fun releaseTranslationLanguage(languageCode: String)

  /** Drops every loaded translation model, including those of languages the governor never saw. */
  fun releaseAllTranslationModels()
}

/**
 * Keeps the native OCR, translation and speech engines within a memory budget.
 *
 * Callers wrap each engine call in [use] (or [useTranslation]). Before the call starts, loaded
 * engines that are not in use are freed in [EngineBudget.RELEASE_ORDER] until the native heap
 * ([nativeBytes]) plus the footprint of the engine about to run fits [budgetBytes]. An engine
 * that stays unused for its idle time is freed as well: OCR after [ocrIdleMillis], speech after
 * [speechIdleMillis], translation after [translationIdleMillis]. Only the models of the language
 * pair in use are kept loaded ([TranslationModelBudget]). [hold] keeps an engine loaded between
 * calls, for example the voice while narration plays.
 *
 * Guarantees:
 * - An engine is never freed while a call to it runs or while it is held.
 * - Translation models are never evicted during a speech call, because the native eviction drops
 *   the voice too. While narration holds a loaded voice, a pair switch keeps the pair used before
 *   it and evicts older pairs between speech calls, so at most two pairs stay loaded and the voice
 *   is reloaded once per eviction. A held voice that is not loaded yet costs nothing to drop.
 * - A call to an engine that is being freed waits until the release has finished, so the release
 *   never frees models that call loaded and the loaded set matches the native state.
 * - Releases run outside the governor's lock, so a release that waits for a native call never
 *   blocks callers of other engines.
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
  private val lock = Object()
  private val loaded = EnumSet.noneOf(HeavyEngine::class.java)
  private val calls = EnumMap<HeavyEngine, Int>(HeavyEngine::class.java)
  private val holds = EnumMap<HeavyEngine, Int>(HeavyEngine::class.java)
  private val releasing = EnumSet.noneOf(HeavyEngine::class.java)
  private val idleJobs = EnumMap<HeavyEngine, Job>(HeavyEngine::class.java)
  private val models = TranslationModelBudget()

  // True once a translation ran whose models the governor could not name (detected source).
  private var untrackedModels = false

  // True while a pair switch evicts models; other translations wait so they never load models
  // the eviction then drops.
  private var evictingModels = false

  /** Engines to free outside the lock; every engine in [engines] is marked releasing. */
  private class Release(
    val engines: Set<HeavyEngine>,
    val languages: List<String>,
    val all: Boolean,
    val pairSwitch: Boolean = false,
  )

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

  /**
   * As [use] for a translation from [from] into [to]; models of other languages are evicted first.
   * With an unknown [from] (detected per text) nothing is evicted, and the next release of
   * translation drops every model.
   */
  inline fun <T> useTranslation(
    from: String?,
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
        enter(engine)
        planBudget(engine).also { loaded += engine }
      }
    execute(plan)
  }

  /** As [begin] for a translation from [from] (null when detected) into [to]. */
  fun beginTranslation(
    from: String?,
    to: String,
  ) {
    val evict =
      synchronized(lock) {
        enter(HeavyEngine.TRANSLATION)
        when {
          from == null -> {
            untrackedModels = true
            null
          }
          // Another translation or a speech call still needs what an eviction would drop; the
          // stale models stay tracked and go when both calls have ended ([planTrim]).
          calls.getValue(HeavyEngine.TRANSLATION) > 1 || !voiceIdle() -> {
            models.add(from, to)
            null
          }
          else -> models.use(from, to, keepPrevious = !voiceDroppable()).takeIf { it.isNotEmpty() }?.let { planEviction(it) }
        }
      }
    execute(evict)
    execute(synchronized(lock) { planBudget(HeavyEngine.TRANSLATION).also { loaded += HeavyEngine.TRANSLATION } })
  }

  /**
   * Ends one call started with [begin]; the engine is freed once it stays idle long enough. Models
   * kept while this call ran are evicted now beyond the latest two pairs.
   */
  fun end(engine: HeavyEngine) {
    val trim =
      synchronized(lock) {
        val left = (calls[engine] ?: 1) - 1
        if (left > 0) calls[engine] = left else calls.remove(engine)
        if (!busy(engine)) scheduleIdle(engine)
        if (engine == HeavyEngine.OCR) null else planTrim()
      }
    execute(trim)
  }

  /** Keeps [engine] loaded until a matching [unhold]; it is then freed after its idle time. */
  fun hold(engine: HeavyEngine) {
    synchronized(lock) {
      holds[engine] = (holds[engine] ?: 0) + 1
      idleJobs.remove(engine)?.cancel()
    }
  }

  /** Ends one [hold] of [engine]. */
  fun unhold(engine: HeavyEngine) {
    synchronized(lock) {
      val left = (holds[engine] ?: 1) - 1
      if (left > 0) holds[engine] = left else holds.remove(engine)
      if (!busy(engine)) scheduleIdle(engine)
    }
  }

  /** Holds [engine] while [active] emits true, until [scope] ends; see [hold]. */
  fun holdWhile(
    engine: HeavyEngine,
    active: Flow<Boolean>,
  ): Job =
    scope.launch {
      var held = false
      try {
        active.collect { now ->
          if (now && !held) {
            hold(engine)
          } else if (!now && held) {
            unhold(engine)
          }
          held = now
        }
      } finally {
        if (held) unhold(engine)
      }
    }

  /** Frees [engine] now unless it is in use or held; for callers that know it is no longer needed. */
  fun releaseIfIdle(engine: HeavyEngine) {
    execute(synchronized(lock) { planIdleRelease(engine) })
  }

  /**
   * Responds to [ComponentCallbacks2.onTrimMemory], freeing only engines that are neither in use
   * nor held: from [ComponentCallbacks2.TRIM_MEMORY_BACKGROUND] on every engine; when the system
   * runs critically low while the app is in front, OCR and translation; when it runs low, or the
   * UI is hidden, OCR only. The voice of playing narration is held, so no level frees it.
   */
  @Suppress("DEPRECATION")
  fun onTrimMemory(level: Int) {
    val engines =
      when {
        level >= ComponentCallbacks2.TRIM_MEMORY_BACKGROUND -> HeavyEngine.entries
        level == ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL -> listOf(HeavyEngine.OCR, HeavyEngine.TRANSLATION)
        level == ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW || level >= ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN ->
          listOf(HeavyEngine.OCR)
        else -> emptyList()
      }
    // The trim level in the log line tells a trim release apart from an idle-timer release.
    if (engines.isNotEmpty()) {
      scope.launch { engines.forEach { engine -> execute(synchronized(lock) { planIdleRelease(engine) }, "trim level $level") } }
    }
  }

  /** Engines that may hold memory now; for tests and diagnostics. */
  fun loadedEngines(): Set<HeavyEngine> = synchronized(lock) { loaded.toSet() }

  /** Translation models that may be loaded; for tests and diagnostics. */
  fun loadedModels(): List<TranslationModel> = synchronized(lock) { models.loadedModels() }

  // The helpers below run with the lock held.

  private fun enter(engine: HeavyEngine) {
    while (engine in releasing || (engine == HeavyEngine.TRANSLATION && evictingModels)) lock.wait()
    idleJobs.remove(engine)?.cancel()
    calls[engine] = (calls[engine] ?: 0) + 1
  }

  private fun inCall(engine: HeavyEngine): Boolean = (calls[engine] ?: 0) > 0

  private fun busy(engine: HeavyEngine): Boolean = inCall(engine) || (holds[engine] ?: 0) > 0

  // Evicting translation models drops the voice, so it may run only between speech calls.
  private fun voiceIdle(): Boolean = !inCall(HeavyEngine.SPEECH) && HeavyEngine.SPEECH !in releasing

  // A voice that is not held, or held but not loaded, loses nothing when an eviction drops it.
  private fun voiceDroppable(): Boolean = voiceIdle() && ((holds[HeavyEngine.SPEECH] ?: 0) == 0 || HeavyEngine.SPEECH !in loaded)

  private fun releasable(engine: HeavyEngine): Boolean =
    !busy(engine) && engine !in releasing && (engine != HeavyEngine.TRANSLATION || voiceDroppable())

  private fun planBudget(engine: HeavyEngine): Release? {
    val releasable = HeavyEngine.entries.filterTo(EnumSet.noneOf(HeavyEngine::class.java), ::releasable)
    val engines = EngineBudget.toRelease(engine, loaded, releasable, nativeBytes(), budgetBytes)
    return if (engines.isEmpty()) null else planRelease(engines)
  }

  private fun planIdleRelease(engine: HeavyEngine): Release? {
    val holdsModels = engine == HeavyEngine.TRANSLATION && (untrackedModels || models.loadedModels().isNotEmpty())
    if (engine !in loaded && !holdsModels) return null
    if (!releasable(engine)) {
      // Translation waits for the voice to go idle; it is tried again after its idle time.
      if (!busy(engine) && engine !in releasing) scheduleIdle(engine)
      return null
    }
    return planRelease(listOf(engine))
  }

  private fun planRelease(engines: Collection<HeavyEngine>): Release {
    val set = EnumSet.copyOf(engines)
    var languages = emptyList<String>()
    var all = false
    if (HeavyEngine.TRANSLATION in set) {
      languages = models.releaseAll()
      all = untrackedModels
      untrackedModels = false
      if (languages.isNotEmpty() || all) set += HeavyEngine.SPEECH
    }
    return mark(set, languages, all)
  }

  // Evicts the models that [beginTranslation] kept while a call was in flight, once no
  // translation or speech call runs and no eviction is under way.
  private fun planTrim(): Release? {
    if (inCall(HeavyEngine.TRANSLATION) || evictingModels || HeavyEngine.TRANSLATION in releasing || !voiceIdle()) return null
    return models.trim(keepPrevious = true).takeIf { it.isNotEmpty() }?.let { planEviction(it) }
  }

  // Evicts [languages] for a pair switch while a translation call is in flight.
  private fun planEviction(languages: List<String>): Release {
    evictingModels = true
    return mark(EnumSet.of(HeavyEngine.SPEECH), languages, all = false, pairSwitch = true)
  }

  private fun mark(
    engines: Set<HeavyEngine>,
    languages: List<String>,
    all: Boolean,
    pairSwitch: Boolean = false,
  ): Release {
    for (engine in engines) {
      // The engine whose call is in flight stays loaded; only the engines it drops are forgotten,
      // a held voice included, so its next call waits for the release and loads it again.
      if (!inCall(engine)) loaded.remove(engine)
      idleJobs.remove(engine)?.cancel()
    }
    // A translation call in flight keeps translation out of [releasing]; it marks itself busy.
    val marked = engines.filterTo(EnumSet.noneOf(HeavyEngine::class.java)) { !inCall(it) }
    releasing += marked
    return Release(marked, languages, all, pairSwitch)
  }

  private fun scheduleIdle(engine: HeavyEngine) {
    if (engine !in loaded) return
    idleJobs.remove(engine)?.cancel()
    idleJobs[engine] =
      scope.launch {
        delay(idleMillis(engine))
        onIdleTimeout(engine, coroutineContext.job)
      }
  }

  private fun onIdleTimeout(
    engine: HeavyEngine,
    timer: Job,
  ) {
    val plan =
      synchronized(lock) {
        // A call that started and ended after this timer fired has scheduled a newer timer.
        if (idleJobs[engine] !== timer) return
        idleJobs.remove(engine)
        planIdleRelease(engine)
      }
    execute(plan)
  }

  private fun idleMillis(engine: HeavyEngine): Long =
    when (engine) {
      HeavyEngine.OCR -> ocrIdleMillis
      HeavyEngine.SPEECH -> speechIdleMillis
      HeavyEngine.TRANSLATION -> translationIdleMillis
    }

  private fun execute(
    plan: Release?,
    cause: String? = null,
  ) {
    if (plan == null) return
    try {
      if (HeavyEngine.OCR in plan.engines) attempt("OCR") { releaser.releaseOcr() }
      if (plan.all) {
        attempt("every translation model") { releaser.releaseAllTranslationModels() }
      } else {
        plan.languages.forEach { code -> attempt("the translation models of $code") { releaser.releaseTranslationLanguage(code) } }
      }
      // A translation eviction already dropped the voice.
      if (HeavyEngine.SPEECH in plan.engines && plan.languages.isEmpty() && !plan.all) attempt("SPEECH") { releaser.releaseSpeech() }
      val on = if (cause == null) "" else " on $cause"
      log("Released ${plan.engines} ${plan.languages}$on; native heap ${nativeBytes() / MIB} MiB", null)
    } finally {
      synchronized(lock) {
        releasing -= plan.engines
        if (plan.pairSwitch) evictingModels = false
        lock.notifyAll()
      }
    }
  }

  private inline fun attempt(
    what: String,
    block: () -> Unit,
  ) {
    try {
      block()
    } catch (e: Exception) {
      // A failed release only keeps memory longer; the engine still works.
      log("Releasing $what failed", e)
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
