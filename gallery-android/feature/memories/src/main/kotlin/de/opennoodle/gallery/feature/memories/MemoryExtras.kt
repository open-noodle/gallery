package de.opennoodle.gallery.feature.memories

import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.graphics.scale
import de.opennoodle.gallery.core.model.RemoteId
import de.opennoodle.gallery.ui.design.components.Press
import de.opennoodle.gallery.ui.design.components.focusRing
import de.opennoodle.gallery.ui.design.components.pressed
import de.opennoodle.gallery.ui.design.theme.OnPhoto

/** A card after the memories that is none of them: a suggestion made of photos. [label] is all of it in words. */
class MemoryExtra(val id: RemoteId, val title: String, val label: String, val picture: Bitmap, val icon: ImageVector)

/** What the app has to add to the row. */
interface MemoryExtras {
  @Composable
  fun cards(): List<MemoryExtra>

  fun open(id: RemoteId)
}

val LocalMemoryExtras = staticCompositionLocalOf<MemoryExtras?> { null }

/** All of the picture, over its own colors: one that is cut off to a tall card would not be what is suggested. */
@Composable
internal fun ExtraCard(extra: MemoryExtra, modifier: Modifier, open: () -> Unit) {
  val source = remember { MutableInteractionSource() }
  val shape = RoundedCornerShape(CardRadius)
  val whole = remember(extra.picture) { extra.picture.asImageBitmap() }
  // So few pixels, drawn large, are a blur on every Android.
  val colors = remember(extra.picture) { extra.picture.scale(6, 8).asImageBitmap() }
  Box(
    modifier.testTag("memory-extra:${extra.id}").focusRing(source, shape).pressed(source, Press.Card).clip(shape)
      .clickable(source, null, role = Role.Button, onClick = open)
      .clearAndSetSemantics {
        contentDescription = extra.label
        role = Role.Button
        onClick {
          open()
          true
        }
      },
  ) {
    Image(colors, null, Modifier.fillMaxSize(), contentScale = ContentScale.FillBounds, filterQuality = FilterQuality.High)
    Box(Modifier.fillMaxSize().background(OnPhoto.scrim))
    Column(Modifier.fillMaxSize().padding(14.dp)) {
      Icon(extra.icon, null, tint = OnPhoto.content)
      Box(Modifier.fillMaxWidth().weight(1f).padding(vertical = 8.dp), Alignment.Center) { Image(whole, null, contentScale = ContentScale.Fit) }
      Text(
        extra.title, color = OnPhoto.content, fontWeight = FontWeight.Bold, maxLines = 2, overflow = TextOverflow.Ellipsis,
        style = MaterialTheme.typography.titleMedium,
      )
    }
  }
}
