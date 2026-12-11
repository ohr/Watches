package org.ear.watches.data.model

import kotlinx.serialization.Serializable

/**
 * Represents the user's preferred font scaling factor for the application UI.
 */
@Serializable
enum class AppFontSize(val scaleFactor: Float) {
    EXTRA_SMALL(0.7f),
    SMALL(0.85f),
    NORMAL(1.0f),
    LARGE(1.15f),
    EXTRA_LARGE(1.3f)
}
