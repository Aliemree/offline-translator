package dev.davidv.translator.library.memory

/**
 * Native engine families whose models and inference buffers dominate the app's memory.
 *
 * [footprintBytes] is the native heap one family keeps after use, measured on an emulator with the
 * production packs (heapprofd, 1340x800 tablet): book OCR after a 1536x2624 page (312 MB), one
 * pivot translation pair without the per-worker scratch that stays with slimt's threads (230 MB)
 * and a Piper voice after a long sentence (440 MB). The values steer release decisions only; they
 * are rounded up so the budget errs towards freeing.
 */
enum class HeavyEngine(
  val footprintBytes: Long,
) {
  OCR(320L * MIB),
  TRANSLATION(240L * MIB),
  SPEECH(450L * MIB),
}

/** Decides which loaded engines to free so the next engine fits a native memory budget. */
object EngineBudget {
  /**
   * Order in which loaded engines are freed: the cheapest to load again first. OCR models load
   * in well under a second, a translation pair in about a second, a voice in about two seconds.
   */
  val RELEASE_ORDER: List<HeavyEngine> = listOf(HeavyEngine.OCR, HeavyEngine.TRANSLATION, HeavyEngine.SPEECH)

  /** Share of the device RAM the app's native heap may hold: 1/4, about 930 MB on a 4 GB tablet. */
  private const val BUDGET_DIVISOR = 4L

  /** Native heap budget for a device with [totalMemBytes] of RAM. */
  fun budgetBytes(totalMemBytes: Long): Long = totalMemBytes / BUDGET_DIVISOR

  /**
   * Engines to free before [next] runs, in [RELEASE_ORDER], so that [nativeBytes] plus the
   * footprint [next] still has to load stays within [budgetBytes]. Only engines in [releasable]
   * are freed; [next] itself never is. An engine that is already loaded adds nothing. The list is
   * empty when the budget holds, and may not reach it when too little is releasable.
   */
  fun toRelease(
    next: HeavyEngine,
    loaded: Set<HeavyEngine>,
    releasable: Set<HeavyEngine>,
    nativeBytes: Long,
    budgetBytes: Long,
  ): List<HeavyEngine> {
    var projected = nativeBytes + if (next in loaded) 0L else next.footprintBytes
    val result = ArrayList<HeavyEngine>()
    for (engine in RELEASE_ORDER) {
      if (projected <= budgetBytes) break
      if (engine == next || engine !in loaded || engine !in releasable) continue
      result += engine
      projected -= engine.footprintBytes
    }
    return result
  }
}

/**
 * Keeps the translation models of one language pair. Translations into and out of Turkish pivot
 * through English, so the pair `from`→`to` needs the models of `from`, `to` and English; every
 * other language used earlier is handed back by [use] for eviction.
 *
 * Eviction works per language: evicting a language drops every model that translates from or
 * into it, which never touches a model of the current pair because each of those involves only
 * the pair's languages and English.
 */
class TranslationModelBudget(
  private val pivot: String = PIVOT,
) {
  private val loaded = LinkedHashSet<String>()

  /** Records that the pair [from]→[to] is about to translate; returns the languages to evict. */
  @Synchronized
  fun use(
    from: String,
    to: String,
  ): List<String> {
    val keep = setOf(from, to, pivot)
    val evict = loaded.filter { it !in keep }
    loaded.removeAll(evict.toSet())
    loaded += from
    loaded += to
    return evict
  }

  /** Every language with models that may be loaded, now forgotten; evicting them frees all models. */
  @Synchronized
  fun releaseAll(): List<String> = loaded.toList().also { loaded.clear() }

  /** Languages whose models may be loaded, oldest first; for tests and diagnostics. */
  @Synchronized
  fun loadedLanguages(): List<String> = loaded.toList()

  companion object {
    const val PIVOT = "en"
  }
}

internal const val MIB = 1024L * 1024L
