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
   * Engines that the native release of the key also frees. Evicting translation models goes
   * through the catalog's delete planning, which drops the loaded voice as well.
   */
  val ALSO_FREED: Map<HeavyEngine, HeavyEngine> = mapOf(HeavyEngine.TRANSLATION to HeavyEngine.SPEECH)

  /**
   * Engines to free before [next] runs, in [RELEASE_ORDER], so that [nativeBytes] plus the
   * footprint [next] still has to load stays within [budgetBytes]. Only engines in [releasable]
   * are freed; [next] itself never is. An engine that is already loaded adds nothing. An engine
   * whose release also frees another engine ([ALSO_FREED]) is freed only when that one is not
   * [next] and is releasable or not loaded; both then count as freed. The list is empty when the budget holds, and may not
   * reach it when too little is releasable.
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
      if (engine == next || engine in result || engine !in loaded || engine !in releasable) continue
      val coupled = ALSO_FREED[engine]
      if (coupled != null && (coupled == next || (coupled in loaded && coupled !in releasable))) continue
      result += engine
      projected -= engine.footprintBytes
      if (coupled != null && coupled in loaded && coupled !in result) {
        result += coupled
        projected -= coupled.footprintBytes
      }
    }
    return result
  }
}

/** One translation model: it translates [from] into [to]. */
data class TranslationModel(
  val from: String,
  val to: String,
) {
  fun involves(language: String): Boolean = from == language || to == language

  override fun toString(): String = "$from-$to"
}

/**
 * Tracks the translation models that may be loaded and keeps those of one language pair.
 * Translations between two languages other than English pivot through English, so the pair
 * `from`→`to` needs the models `from`→en and en→`to`; a pair with English needs one model.
 *
 * The native engine evicts per language: evicting a language drops every loaded model that
 * translates from or into it. [use] therefore evicts a stale model through one of its languages
 * other than English, and only when no loaded model a kept pair needs involves that language;
 * otherwise the stale model stays tracked until [releaseAll].
 *
 * With `keepPrevious`, [use] and [trim] also keep the models of the pair used before the latest
 * one, so at most two pairs stay loaded. The governor uses this while narration holds the voice,
 * because every eviction drops the voice as well.
 */
class TranslationModelBudget(
  private val pivot: String = PIVOT,
) {
  private val loaded = LinkedHashSet<TranslationModel>()

  // Distinct pairs recorded by [use] and [add], latest first; at most two.
  private val recent = ArrayDeque<Pair<String, String>>()

  /** The models a translation from [from] into [to] loads. */
  fun modelsFor(
    from: String,
    to: String,
  ): List<TranslationModel> =
    when {
      from == to -> emptyList()
      from == pivot || to == pivot -> listOf(TranslationModel(from, to))
      else -> listOf(TranslationModel(from, pivot), TranslationModel(pivot, to))
    }

  /**
   * Records that the pair [from]→[to] is about to translate and returns the languages to evict
   * so that no model outside that pair, and with [keepPrevious] the pair used before it, stays
   * loaded.
   */
  @Synchronized
  fun use(
    from: String,
    to: String,
    keepPrevious: Boolean = false,
  ): List<String> {
    record(from, to)
    val evict = evictOutside(kept(keepPrevious))
    loaded += modelsFor(from, to)
    return evict
  }

  /** Records that the pair [from]→[to] translates without evicting anything. */
  @Synchronized
  fun add(
    from: String,
    to: String,
  ) {
    record(from, to)
    loaded += modelsFor(from, to)
  }

  /**
   * The languages to evict so that only the latest pair, and with [keepPrevious] the pair before
   * it, stays loaded; for models that [add] recorded while eviction had to wait.
   */
  @Synchronized
  fun trim(keepPrevious: Boolean): List<String> = if (recent.isEmpty()) emptyList() else evictOutside(kept(keepPrevious))

  private fun record(
    from: String,
    to: String,
  ) {
    val pair = from to to
    recent.remove(pair)
    recent.addFirst(pair)
    while (recent.size > 2) recent.removeLast()
  }

  private fun kept(keepPrevious: Boolean): Set<TranslationModel> =
    recent
      .take(if (keepPrevious) 2 else 1)
      .flatMapTo(HashSet()) { (from, to) -> modelsFor(from, to) }

  private fun evictOutside(needed: Set<TranslationModel>): List<String> {
    val evict = ArrayList<String>()
    for (model in loaded.toList()) {
      if (model in needed || model !in loaded) continue
      val language =
        listOf(model.from, model.to)
          .filter { it != pivot }
          .firstOrNull { candidate -> loaded.none { it in needed && it.involves(candidate) } }
          ?: continue
      evict += language
      loaded.removeAll { it.involves(language) }
    }
    return evict
  }

  /**
   * Every language other than English with models that may be loaded, now forgotten; evicting
   * them frees every tracked model, since each one involves such a language.
   */
  @Synchronized
  fun releaseAll(): List<String> =
    loaded
      .flatMap { listOf(it.from, it.to) }
      .filter { it != pivot }
      .distinct()
      .also {
        loaded.clear()
        recent.clear()
      }

  /** Models that may be loaded, oldest first; for tests and diagnostics. */
  @Synchronized
  fun loadedModels(): List<TranslationModel> = loaded.toList()

  companion object {
    const val PIVOT = "en"
  }
}

internal const val MIB = 1024L * 1024L
