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

private const val JAPANESE_CODE = "ja"

enum class OverlayLanguageSide { SOURCE, TARGET }

sealed interface OverlaySource {
  val readingOrder: ReadingOrder?

  // OCR applies a requested order to the whole page whatever it detects; the main screen asks
  // for one while auto-detecting because its last detection was Japanese.
  data class Auto(
    override val readingOrder: ReadingOrder?,
  ) : OverlaySource

  data class Fixed(
    val language: Language,
    override val readingOrder: ReadingOrder? = null,
  ) : OverlaySource {
    init {
      // Only the Japanese OCR model reads a reading order; on any other source it would be
      // silently dropped while the toolbar kept showing it.
      require(readingOrder == null || language.code == JAPANESE_CODE) {
        "reading order $readingOrder set for non-Japanese source ${language.code}"
      }
    }
  }
}

data class OverlayLanguageSelection(
  val source: OverlaySource,
  val target: Language,
) {
  val sourceLanguage: Language? get() = (source as? OverlaySource.Fixed)?.language

  val readingOrder: ReadingOrder? get() = source.readingOrder

  val isAutoSource: Boolean get() = source is OverlaySource.Auto

  val offersReadingOrder: Boolean get() = sourceLanguage?.code == JAPANESE_CODE

  fun withSource(language: Language): OverlayLanguageSelection =
    copy(source = OverlaySource.Fixed(language, readingOrder.takeIf { sourceLanguage == language }))

  fun withAutoSource(): OverlayLanguageSelection = copy(source = OverlaySource.Auto(readingOrder = null))

  fun withTarget(language: Language): OverlayLanguageSelection = copy(target = language)

  // Auto has no concrete language to move to the target side, so only a fixed pair swaps.
  fun swapped(canSwap: (from: Language, to: Language) -> Boolean): OverlayLanguageSelection? {
    val from = sourceLanguage ?: return null
    if (!canSwap(from, target)) return null
    return OverlayLanguageSelection(OverlaySource.Fixed(target), from)
  }

  fun withNextReadingOrder(): OverlayLanguageSelection {
    val fixed = source as? OverlaySource.Fixed
    check(fixed != null && offersReadingOrder) { "reading order toggled for source $source" }
    return copy(source = fixed.copy(readingOrder = nextReadingOrder(fixed.readingOrder)))
  }

  fun remembered(targetChosen: Boolean = true): OverlayLanguageMemory =
    OverlayLanguageMemory(
      source = sourceLanguage?.let { StoredSource.Fixed(it.code) } ?: StoredSource.Auto,
      targetCode = target.code,
      targetChosen = targetChosen,
    )

  /**
   * The memory stored after a pick moved the overlay from [previous] to this selection. The
   * target counts as chosen when the pick changed it or it was already the chosen [stored] one;
   * a source pick never turns an automatic target into a chosen one.
   */
  fun rememberedAfter(
    previous: OverlayLanguageSelection,
    stored: OverlayLanguageMemory?,
  ): OverlayLanguageMemory = remembered(target != previous.target || (stored?.targetChosen == true && stored.targetCode == target.code))

  /**
   * The memory stored after the app moved the target to a new default on its own. The target
   * stays chosen only when it is the chosen [stored] one, so an automatic default never becomes
   * a remembered pick.
   */
  fun rememberedAfterDefaultChange(stored: OverlayLanguageMemory?): OverlayLanguageMemory =
    remembered(stored?.targetChosen == true && stored.targetCode == target.code)

  companion object {
    // The last pair picked in any overlay, while both of its languages are still installed on the
    // side they were picked for; otherwise the defaults. A target the user never picked follows
    // the current default target, so it never hides a later-installed Turkish pack.
    fun initial(
      availability: LanguageAvailabilityState,
      settings: AppSettings,
      entry: TranslationEntry,
    ): OverlayLanguageSelection {
      val defaults = defaults(availability, settings, entry)
      val memory = settings.overlayLanguages ?: return defaults
      val target =
        if (memory.targetChosen) {
          availability.targetLanguages().firstOrNull { it.code == memory.targetCode } ?: return defaults
        } else {
          defaults.target
        }
      val source =
        when (val remembered = memory.source) {
          StoredSource.Auto -> OverlaySource.Auto(readingOrder = null)
          is StoredSource.Fixed ->
            availability.sourceLanguages().firstOrNull { it.code == remembered.code && it != target }?.let { OverlaySource.Fixed(it) }
              ?: return defaults
        }
      return OverlayLanguageSelection(source, target)
    }

    // Overlays start on auto-detect; the stored default source only seeds live screen translate,
    // which can't run the per-frame script classifier. The stored target code can name a
    // language a newer catalog dropped; English is the pivot every catalog carries.
    fun defaults(
      availability: LanguageAvailabilityState,
      settings: AppSettings,
      entry: TranslationEntry,
    ): OverlayLanguageSelection {
      val english = availability.allLanguages().first { it.isEnglish }
      val code = defaultTargetFor(entry, settings, availability)
      val target = availability.targetLanguages().firstOrNull { it.code == code } ?: english
      return OverlayLanguageSelection(OverlaySource.Auto(readingOrder = null), target)
    }
  }
}

/** The last overlay pair; [targetChosen] is false when the target was the automatic default. */
data class OverlayLanguageMemory(
  val source: StoredSource,
  val targetCode: String,
  val targetChosen: Boolean = true,
) {
  companion object {
    // A pair stored without the flag was stored when every stored target counted as picked.
    fun parse(
      storedSource: String?,
      targetCode: String?,
      targetChosen: Boolean = true,
    ): OverlayLanguageMemory? {
      if (storedSource == null || targetCode == null) return null
      return OverlayLanguageMemory(StoredSource.parse(storedSource), targetCode, targetChosen)
    }
  }
}

fun nextReadingOrder(current: ReadingOrder?): ReadingOrder? =
  when (current) {
    null -> ReadingOrder.TOP_TO_BOTTOM_RIGHT_TO_LEFT
    ReadingOrder.TOP_TO_BOTTOM_RIGHT_TO_LEFT -> ReadingOrder.LEFT_TO_RIGHT
    ReadingOrder.LEFT_TO_RIGHT -> null
  }

// Overlay sources are always read through OCR, so a source without OCR models can't be offered.
fun overlayPickerLanguages(
  availability: LanguageAvailabilityState,
  metadata: Map<Language, LanguageMetadata>,
  side: OverlayLanguageSide,
): List<Language> {
  val languages =
    when (side) {
      OverlayLanguageSide.SOURCE -> availability.sourceLanguages(requireOcr = true)
      OverlayLanguageSide.TARGET -> availability.targetLanguages()
    }
  return languages.sortedWith(
    compareByDescending<Language> { metadata[it]?.favorite ?: false }
      .thenBy(languageNameComparator()) { it.localizedName() },
  )
}
