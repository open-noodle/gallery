package de.opennoodle.gallery.ui.design.theme

import androidx.compose.material3.ColorScheme
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance

/** For what is well. Material has no role for it. */
val ColorScheme.good: Color get() = if (surface.luminance() < .5f) Color(0xFF7BD6A6) else Color(0xFF1F7A51)

/** For what needs a look, and is not wrong. */
val ColorScheme.caution: Color get() = if (surface.luminance() < .5f) Color(0xFFF0BE6A) else Color(0xFF94590A)
