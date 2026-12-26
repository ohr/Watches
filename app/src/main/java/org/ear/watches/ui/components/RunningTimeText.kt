package org.ear.watches.ui.components

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.withStyle
import org.ear.watches.data.util.TimeFormatter

private const val PLACEHOLDER_ALPHA = 0.35f

/**
 * The time with its placeholder digits (see [TimeFormatter.PLACEHOLDER]) dimmed, so they read as
 * "not shown yet" rather than as part of the time; [color] is the color of the time itself.
 */
fun String.withDimmedPlaceholders(color: Color): AnnotatedString {
    val start = indexOf(TimeFormatter.PLACEHOLDER)
    if (start < 0) {
        return AnnotatedString(this)
    }
    return buildAnnotatedString {
        append(this@withDimmedPlaceholders.substring(0, start))
        withStyle(SpanStyle(color = color.copy(alpha = color.alpha * PLACEHOLDER_ALPHA))) {
            append(this@withDimmedPlaceholders.substring(start))
        }
    }
}
