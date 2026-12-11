package org.ear.watches.ui

import androidx.compose.material3.ColorScheme
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import org.ear.watches.data.model.StopwatchItem
import org.ear.watches.ui.theme.DarkColorScheme
import org.ear.watches.ui.theme.DarkWatchesColors
import org.ear.watches.ui.theme.LightColorScheme
import org.ear.watches.ui.theme.LightWatchesColors
import org.ear.watches.ui.theme.WatchesColors
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * Guards WCAG AA contrast (4.5:1 for normal text) on the tiles: their background is the surface
 * with some of the watch's color mixed in, in the light and the dark theme (the app's own color
 * schemes; dynamic system colors are outside the app's control).
 */
class TileContrastTest {

    private fun contrast(a: Color, b: Color): Double {
        val [light, dark] = listOf(a.luminance(), b.luminance()).sortedDescending()
        return (light + 0.05) / (dark + 0.05)
    }

    private val watchColors = StopwatchItem.DEFAULT_PASTEL_COLORS.map { Color(it) }

    private class Theme(val name: String, val scheme: ColorScheme, val extra: WatchesColors)

    private val themes = listOf(
        Theme("light", LightColorScheme, LightWatchesColors),
        Theme("dark", DarkColorScheme, DarkWatchesColors)
    )

    private fun tileBackground(theme: Theme, watchColor: Color) =
        lerp(theme.scheme.surface, watchColor, theme.extra.tileTint)

    @Test
    fun textOnTiles_meetsAA() {
        themes.forEach { theme ->
            val foregrounds = mapOf(
                "content" to theme.scheme.onSurface,
                "secondary text" to theme.scheme.onSurfaceVariant,
                "focus label" to theme.scheme.primary,
                "pace faster" to theme.extra.paceFaster,
                "pace slower" to theme.extra.paceSlower
            )
            foregrounds.forEach { [name, fg] ->
                watchColors.forEach { watchColor ->
                    val bg = tileBackground(theme, watchColor)
                    val ratio = contrast(fg, bg)
                    assertTrue(ratio >= 4.5, "${theme.name}: $name on tile ${watchColor.value.toString(16)}: $ratio")
                }
            }
        }
    }

    @Test
    fun buttonLabels_meetAA() {
        themes.forEach { theme ->
            val scheme = theme.scheme
            listOf(
                "filled" to (scheme.onPrimary to scheme.primary),
                "tonal" to (scheme.onSecondaryContainer to scheme.secondaryContainer)
            ).forEach { [name, colors] ->
                val ratio = contrast(colors.first, colors.second)
                assertTrue(ratio >= 4.5, "${theme.name}: $name button: $ratio")
            }
            watchColors.forEach { watchColor ->
                val ratio = contrast(scheme.onSurfaceVariant, tileBackground(theme, watchColor))
                assertTrue(ratio >= 4.5, "${theme.name}: outlined button on ${watchColor.value.toString(16)}: $ratio")
            }
        }
    }
}
