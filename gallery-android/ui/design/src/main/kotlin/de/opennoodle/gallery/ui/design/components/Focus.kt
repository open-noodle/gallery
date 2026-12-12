package de.opennoodle.gallery.ui.design.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.border
import androidx.compose.foundation.interaction.InteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.unit.dp

/** Where the keyboard is. A touch gives no focus, so it is not seen then. */
@Composable
fun Modifier.focusRing(source: InteractionSource, shape: Shape): Modifier {
  val focused by source.collectIsFocusedAsState()
  return if (focused) border(BorderStroke(2.dp, MaterialTheme.colorScheme.primary), shape) else this
}
