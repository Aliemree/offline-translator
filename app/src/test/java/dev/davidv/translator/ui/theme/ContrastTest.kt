package dev.davidv.translator.ui.theme

import android.app.Application
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.ui.graphics.Color
import androidx.test.core.app.ApplicationProvider
import dev.davidv.translator.library.reader.NARRATION_HIGHLIGHT
import dev.davidv.translator.library.reader.PENDING_NARRATION_ALPHA
import dev.davidv.translator.library.reader.SELECTION_HIGHLIGHT
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.Locale

/**
 * WCAG contrast of the colors the app draws text and controls in: the fixed light and dark schemes
 * (Android 11 and older), the dynamic schemes Android 12 and newer derive from the wallpaper (here
 * from the default system palette), the app's own screen and card surfaces, and the reader's
 * sentence highlights as they are blended into the page.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class ContrastTest {
  private class Scheme(
    val name: String,
    val colors: ColorScheme,
    val dark: Boolean,
  ) {
    val surfaces = appSurfacesFor(colors, dark)
  }

  private fun schemes(): List<Scheme> {
    val context = ApplicationProvider.getApplicationContext<Application>()
    return listOf(
      Scheme("açık", LightColorScheme, dark = false),
      Scheme("koyu", DarkColorScheme, dark = true),
      Scheme("dinamik açık", dynamicLightColorScheme(context), dark = false),
      Scheme("dinamik koyu", dynamicDarkColorScheme(context), dark = true),
    )
  }

  private class Pair(
    val name: String,
    val fg: Color,
    val bg: Color,
  )

  private fun failures(
    pairs: List<Pair>,
    minimum: Double,
  ): List<String> =
    pairs.mapNotNull { p ->
      val ratio = contrastRatio(p.fg, p.bg)
      if (ratio + EPSILON < minimum) String.format(Locale.ROOT, "%s: %.2f:1 < %.1f:1", p.name, ratio, minimum) else null
    }

  @Test
  fun textPairsMeetAaInLightAndDark() {
    val failed =
      schemes().flatMap { s ->
        val c = s.colors
        val surfaces =
          listOf(
            "surface" to c.surface,
            "background" to c.background,
            "surfaceVariant" to c.surfaceVariant,
            "surfaceContainerLowest" to c.surfaceContainerLowest,
            "surfaceContainerLow" to c.surfaceContainerLow,
            "surfaceContainer" to c.surfaceContainer,
            "surfaceContainerHigh" to c.surfaceContainerHigh,
            "surfaceContainerHighest" to c.surfaceContainerHighest,
            "ekran" to s.surfaces.screen,
            "kart" to s.surfaces.card,
          )
        val pairs =
          listOf(
            Pair("onPrimary/primary", c.onPrimary, c.primary),
            Pair("onPrimaryContainer/primaryContainer", c.onPrimaryContainer, c.primaryContainer),
            Pair("onSecondary/secondary", c.onSecondary, c.secondary),
            Pair("onSecondaryContainer/secondaryContainer", c.onSecondaryContainer, c.secondaryContainer),
            Pair("onTertiary/tertiary", c.onTertiary, c.tertiary),
            Pair("onTertiaryContainer/tertiaryContainer", c.onTertiaryContainer, c.tertiaryContainer),
            Pair("onError/error", c.onError, c.error),
            Pair("onErrorContainer/errorContainer", c.onErrorContainer, c.errorContainer),
            Pair("onBackground/background", c.onBackground, c.background),
            Pair("inverseOnSurface/inverseSurface", c.inverseOnSurface, c.inverseSurface),
          ) +
            surfaces.flatMap { (name, bg) ->
              listOf(
                Pair("onSurface/$name", c.onSurface, bg),
                Pair("onSurfaceVariant/$name", c.onSurfaceVariant, bg),
                Pair("primary/$name", c.primary, bg),
                Pair("error/$name", c.error, bg),
              )
            }
        failures(pairs, AA_TEXT).map { "${s.name}: $it" }
      }
    assertTrue("4,5:1 altında metin:\n" + failed.joinToString("\n"), failed.isEmpty())
  }

  @Test
  fun largeTextAndIconsMeet3() {
    val failed =
      schemes().flatMap { s ->
        val c = s.colors
        val backgrounds = listOf("surface" to c.surface, "ekran" to s.surfaces.screen, "kart" to s.surfaces.card)
        val pairs =
          backgrounds.flatMap { (name, bg) ->
            listOf(
              // Edges of outlined buttons, text fields and chips.
              Pair("outline/$name", c.outline, bg),
              // Filled buttons, switches, sliders and progress bars stand out from the screen.
              Pair("primary/$name", c.primary, bg),
              Pair("onSurfaceVariant/$name", c.onSurfaceVariant, bg),
            )
          }
        failures(pairs, AA_LARGE).map { "${s.name}: $it" }
      }
    assertTrue("3:1 altında simge veya kenar:\n" + failed.joinToString("\n"), failed.isEmpty())
  }

  @Test
  fun highlightColorsKeepTextReadable() {
    // By day the band is multiplied into white paper with black glyphs; at night it is screened
    // onto the inverted page, black paper with white glyphs.
    val paperDay = Color.White
    val inkDay = Color.Black
    val paperNight = Color.Black
    val inkNight = Color.White
    val page =
      listOf(
        NARRATION_HIGHLIGHT to "anlatım (turuncu)",
        SELECTION_HIGHLIGHT to "seçim (mavi)",
      ).flatMap { (style, name) ->
        val dayBand = multiply(style.day, paperDay)
        val nightBand = screen(style.night, paperNight)
        listOf(
          Pair("sayfa gündüz $name: yazı/bant", multiply(style.day, inkDay), dayBand),
          Pair("sayfa gece $name: yazı/bant", screen(style.night, inkNight), nightBand),
        )
      }
    val pane =
      schemes().flatMap { s ->
        val c = s.colors
        // The narrated and selected rows paint an opaque container, so the surface under them
        // does not change their contrast; the pending row is translucent and is checked per surface.
        val opaque =
          listOf(
            Pair("${s.name} metin anlatılan", c.onTertiaryContainer, c.tertiaryContainer),
            Pair("${s.name} metin seçili", c.onSecondaryContainer, c.secondaryContainer),
          )
        opaque +
          listOf("surface" to c.surface, "ekran" to s.surfaces.screen, "kart" to s.surfaces.card).flatMap { (name, bg) ->
            val pending = c.tertiaryContainer.copy(alpha = PENDING_NARRATION_ALPHA).compositeOverOpaque(bg)
            listOf(
              Pair("${s.name} metin hazırlanan/$name", c.onSurface, pending),
              Pair("${s.name} metin hazırlanan ikincil/$name", c.onSurfaceVariant, pending),
            )
          }
      }
    // The narrated band itself must show on the paper without telling colors apart.
    val visible =
      listOf(
        Pair("anlatım bandı gündüz/kâğıt", multiply(NARRATION_HIGHLIGHT.day, paperDay), paperDay),
        Pair("anlatım bandı gece/kâğıt", screen(NARRATION_HIGHLIGHT.night, paperNight), paperNight),
      )
    val failed = failures(page + pane, AA_TEXT) + failures(visible, AA_LARGE)
    assertTrue("okunmayan vurgu:\n" + failed.joinToString("\n"), failed.isEmpty())
  }

  private fun Color.compositeOverOpaque(bg: Color): Color {
    val a = alpha
    return Color(red * a + bg.red * (1 - a), green * a + bg.green * (1 - a), blue * a + bg.blue * (1 - a))
  }

  private companion object {
    const val EPSILON = 0.005
  }
}
