package org.ear.watches.ui.theme

import androidx.compose.material3.Typography
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.LineHeightStyle
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp

/** The Material 3 type scale (Roboto). */
val Typography = Typography()

/**
 * Times, with tabular digits ("tnum") so that a running time keeps its width and the digits do
 * not jump around.
 */
object TimeTypography {
    /** The big time on a tile; its size adapts to the width between [largeMin] and [largeMax]. */
    val large = TextStyle(
        fontWeight = FontWeight.Medium,
        fontSize = 44.sp,
        // Digits have no descenders: a line exactly as high as the font, without extra space.
        lineHeight = 1.em,
        lineHeightStyle = LineHeightStyle(
            alignment = LineHeightStyle.Alignment.Center,
            trim = LineHeightStyle.Trim.Both
        ),
        letterSpacing = (-0.02).em,
        fontFeatureSettings = "tnum"
    )
    val largeMin = 28.sp
    val largeMax = 56.sp

    val medium = TextStyle(
        fontWeight = FontWeight.Medium,
        fontSize = 22.sp,
        lineHeight = 28.sp,
        fontFeatureSettings = "tnum"
    )

    val small = TextStyle(
        fontSize = 14.sp,
        lineHeight = 18.sp,
        fontFeatureSettings = "tnum"
    )

    val lapList = TextStyle(
        fontSize = 13.sp,
        lineHeight = 21.sp,
        fontFeatureSettings = "tnum"
    )
}
