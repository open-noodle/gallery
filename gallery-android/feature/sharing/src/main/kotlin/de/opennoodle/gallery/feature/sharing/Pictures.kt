package de.opennoodle.gallery.feature.sharing

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.unit.Dp
import de.opennoodle.gallery.core.model.RemoteId
import de.opennoodle.gallery.ui.design.components.Avatar
import de.opennoodle.gallery.ui.design.components.Icons

/** Pictures of what is known by its id. Null for what cannot be had now. */
@Stable
interface SharingPictures {
  /** [side]: as many pixels as it is shown in. */
  suspend fun photo(asset: RemoteId, side: Int): ImageBitmap?

  /** [version] changes with the picture. */
  suspend fun avatar(user: RemoteId, version: Long): ImageBitmap?

  object None : SharingPictures {
    override suspend fun photo(asset: RemoteId, side: Int): ImageBitmap? = null
    override suspend fun avatar(user: RemoteId, version: Long): ImageBitmap? = null
  }
}

/** A photo in a box whose size is set. Says nothing by itself. */
@Composable
internal fun Thumbnail(asset: RemoteId?, pictures: SharingPictures, shape: Shape, modifier: Modifier = Modifier) {
  var side by remember { mutableStateOf(0) }
  val picture by produceState<ImageBitmap?>(null, asset, pictures, side > 0) {
    value = if (asset == null || side == 0) null else pictures.photo(asset, side)
  }
  Box(
    modifier.clip(shape).background(MaterialTheme.colorScheme.surfaceContainerHighest).onSizeChanged { side = maxOf(it.width, it.height) }, Alignment.Center,
  ) {
    val shown = picture
    when {
      shown != null -> Image(shown, null, Modifier.matchParentSize(), contentScale = ContentScale.Crop)
      asset == null -> Icon(Icons.PhotosOutline, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
    }
  }
}

@Composable
internal fun UserAvatar(user: RemoteId, name: String, color: String?, hasPicture: Boolean, version: Long, pictures: SharingPictures, size: Dp, modifier: Modifier = Modifier) {
  val picture by produceState<ImageBitmap?>(null, user, version, hasPicture, pictures) {
    value = if (hasPicture) pictures.avatar(user, version) else null
  }
  Avatar(name, color ?: "primary", picture, size, modifier)
}
