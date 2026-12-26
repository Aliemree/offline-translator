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

package dev.davidv.translator.ui.theme

import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.TextUnit
import dev.davidv.translator.TranslatorApplication

internal val DarkColorScheme =
  darkColorScheme(
    primary = Purple80,
    secondary = PurpleGrey80,
    tertiary = Pink80,
  )

internal val LightColorScheme =
  lightColorScheme(
    primary = Purple40,
    secondary = PurpleGrey40,
    tertiary = Pink40,
  )

@Immutable
data class AppSurfaces(
  val screen: Color,
  val card: Color,
)

val LocalAppSurfaces = staticCompositionLocalOf<AppSurfaces> { error("AppSurfaces read outside TranslatorTheme") }

// Cards must read as raised above the screen: in light that means whiter, in dark it means lighter than a near-black screen.
private const val DARK_CARD_LIFT = 0.06f

internal fun appSurfacesFor(
  colorScheme: ColorScheme,
  darkTheme: Boolean,
): AppSurfaces =
  if (darkTheme) {
    // Derived from the background rather than taken from surfaceContainer: ROM "pure black" modes (LineageOS) blacken
    // only some container roles, which put black cards on a grey screen.
    AppSurfaces(
      screen = colorScheme.background,
      card = colorScheme.onSurface.copy(alpha = DARK_CARD_LIFT).compositeOver(colorScheme.background),
    )
  } else {
    AppSurfaces(screen = colorScheme.surfaceContainer, card = colorScheme.surfaceContainerLowest)
  }

@Composable
fun TranslatorTheme(
  darkTheme: Boolean = isSystemInDarkTheme(),
  // Dynamic color is available on Android 12+
  dynamicColor: Boolean = true,
  content: @Composable () -> Unit,
) {
  val colorScheme =
    when {
      dynamicColor && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S -> {
        val context = LocalContext.current
        if (darkTheme) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
      }

      darkTheme -> DarkColorScheme
      else -> LightColorScheme
    }

  val configuration = LocalConfiguration.current
  val layoutDensity = layoutDensityFor(configuration.screenWidthDp)
  val density = LocalDensity.current
  val appScale = appTextScaleSetting()

  CompositionLocalProvider(
    LocalDensity provides Density(density.density, AppTextScale.effectiveFontScale(density.fontScale, appScale)),
    LocalLayoutDensity provides layoutDensity,
    LocalAppSurfaces provides appSurfacesFor(colorScheme, darkTheme),
  ) {
    MaterialTheme(
      colorScheme = colorScheme,
      typography = Typography,
      content = content,
    )
  }
}

/** The text size step chosen in Settings; 1.0 where no settings exist (previews, test hosts). */
@Composable
private fun appTextScaleSetting(): Float {
  val settings = (LocalContext.current.applicationContext as? TranslatorApplication)?.settingsOrNull ?: return 1.0f
  val current by settings.collectAsState()
  return current.fontFactor
}

/**
 * A text size in sp for an Android View inside Compose. A View scales sp by the system font scale
 * only, so the app-wide text size the theme adds to [LocalDensity] is applied here.
 */
@Composable
fun viewTextSizeSp(fontSize: TextUnit): Float {
  val systemScale = LocalContext.current.resources.configuration.fontScale
  return fontSize.value * LocalDensity.current.fontScale / systemScale
}
