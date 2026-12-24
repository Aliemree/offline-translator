/*
 * Copyright (C) 2024 David V
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE. See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this program. If not, see <https://www.gnu.org/licenses/>.
 */

package dev.davidv.translator

sealed interface MainSelection {
  // The catalog always carries English, but until another language is installed there is no
  // pair to translate.
  data object NoLanguages : MainSelection

  data class Ready(
    val source: Language,
    val targets: TargetTabs,
  ) : MainSelection {
    val target: Language get() = targets.active

    fun remembered(targetChosen: Boolean): LanguagePairMemory = LanguagePairMemory(source.code, target.code, targetChosen)
  }
}

/**
 * The main screen's last pair, by language code, restored when the app starts again. The target
 * is restored only when [targetChosen]: a target the app picked on its own (the automatic default)
 * gives way to the current default, so a later-installed Turkish pack is not hidden behind it.
 */
data class LanguagePairMemory(
  val sourceCode: String,
  val targetCode: String,
  val targetChosen: Boolean = true,
) {
  companion object {
    // A pair stored without the flag was stored when every stored target counted as picked.
    fun parse(
      sourceCode: String?,
      targetCode: String?,
      targetChosen: Boolean = true,
    ): LanguagePairMemory? =
      if (sourceCode == null || targetCode == null) null else LanguagePairMemory(sourceCode, targetCode, targetChosen)
  }
}

class MainSelectionRules(
  private val availability: LanguageAvailabilityState,
  private val settings: AppSettings,
  private val metadata: Map<Language, LanguageMetadata>,
  private val canTranslate: (from: Language, to: Language) -> Boolean,
  entry: TranslationEntry = TranslationEntry.MAIN,
) {
  private val sources = availability.sourceLanguages()

  // Resolved once from the shared rule, so the stored code never seeds a pair on its own.
  private val defaultTargetCode = defaultTargetFor(entry, settings, availability)

  fun initial(): MainSelection {
    if (!availability.hasLanguages) return MainSelection.NoLanguages
    remembered()?.let { return it }
    val targets = availability.targetLanguages()
    val defaultTarget = targets.firstOrNull { it.code == defaultTargetCode }
    val candidates = listOfNotNull(defaultTarget) + targets.filter { it.isEnglish } + targets
    val selection =
      candidates.firstNotNullOfOrNull { target ->
        (rememberedSourceFor(target) ?: sourceFor(target))?.let { MainSelection.Ready(it, TargetTabs.of(target)) }
      }
    return checkNotNull(selection) { "languages are installed but no installed pair translates" }
  }

  fun reconciled(current: MainSelection): MainSelection {
    if (current !is MainSelection.Ready || !availability.hasLanguages) return initial()
    val source = current.source.takeIf(availability::canBeSource) ?: sourceFor(current.target)
    val targets = source?.let { reachableTabs(current.targets, it) }
    return if (source != null && targets != null) MainSelection.Ready(source, targets) else initial()
  }

  // A source can never also be a target tab (it would translate to itself) and no tab may name
  // a language the source can't reach, so those leave the tabs, and an emptied tab row gets an
  // alternate target. Callers only pass sources the pickers offered, which always reach one.
  fun normalized(
    source: Language,
    targets: TargetTabs,
  ): MainSelection.Ready {
    val reachable = reachableTabs(targets, source)
    checkNotNull(reachable) { "${source.code} was picked as a source but translates to no installed language" }
    return MainSelection.Ready(source, reachable)
  }

  fun withSource(
    current: MainSelection.Ready,
    source: Language,
    change: FromLangChange,
  ): MainSelection.Ready {
    val carriedTarget =
      current.source.takeIf {
        change == FromLangChange.MovePreviousToTarget && it != source && canTranslate(source, it)
      }
    return normalized(source, carriedTarget?.let(current.targets::select) ?: current.targets)
  }

  // The button's state can lag a catalog publish, so a swap that no longer translates is dropped.
  fun swapped(current: MainSelection.Ready): MainSelection.Ready? {
    if (!canTranslate(current.target, current.source)) return null
    return normalized(current.target, current.targets.select(current.source))
  }

  private fun reachableTabs(
    targets: TargetTabs,
    source: Language,
  ): TargetTabs? {
    val kept = targets.tabs.filter { it != source && canTranslate(source, it) }
    if (kept.isEmpty()) return alternateTarget(source)?.let(TargetTabs::of)
    return (targets.tabs - kept.toSet()).fold(targets, TargetTabs::remove)
  }

  // The last picked target while it is still installed as a target. Its source follows a fixed
  // configured source first, then the remembered one, then any source that reaches the target.
  private fun remembered(): MainSelection.Ready? {
    val memory = settings.lastMainPair?.takeIf { it.targetChosen } ?: return null
    val target = availability.targetLanguages().firstOrNull { it.code == memory.targetCode } ?: return null
    val source = rememberedSourceFor(target) ?: sourceFor(target) ?: return null
    return MainSelection.Ready(source, TargetTabs.of(target))
  }

  // The remembered source while it still reaches [target]; a fixed configured source outranks it.
  private fun rememberedSourceFor(target: Language): Language? {
    if (settings.defaultSource is StoredSource.Fixed) return null
    val code = settings.lastMainPair?.sourceCode ?: return null
    return sources.firstOrNull { it.code == code && it != target && canTranslate(it, target) }
  }

  private fun sourceFor(target: Language): Language? {
    val preferred = sources.firstOrNull { it.code == settings.defaultSource.fixedCode }
    return (listOfNotNull(preferred) + sources).firstOrNull { it != target && canTranslate(it, target) }
  }

  private fun alternateTarget(source: Language): Language? {
    val candidates = availability.targetLanguages().filter { it != source && canTranslate(source, it) }
    return candidates.firstOrNull { it.code == preferredTargetCode(settings) }
      ?: candidates.firstOrNull { metadata[it]?.favorite == true }
      ?: candidates.minByOrNull { it.displayName }
  }
}
