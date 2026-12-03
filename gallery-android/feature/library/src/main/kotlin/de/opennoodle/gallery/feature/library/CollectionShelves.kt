package de.opennoodle.gallery.feature.library

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import de.opennoodle.gallery.core.api.Album
import de.opennoodle.gallery.core.api.Space
import de.opennoodle.gallery.core.model.Route
import de.opennoodle.gallery.ui.design.components.Press
import de.opennoodle.gallery.ui.design.components.focusRing
import de.opennoodle.gallery.ui.design.components.pressed
import de.opennoodle.gallery.ui.design.strings.S
import de.opennoodle.gallery.ui.design.strings.tr
import kotlinx.coroutines.flow.Flow

/**
 * The albums shelf (5.3, A): those the database has, in their list's order, and the way to all of them where [all] is a page. Nothing
 * while there are none.
 */
fun albumsShelf(albums: Flow<List<Album>>, pictures: LibraryPictures, all: Route? = null): LibraryShelf = LibraryShelf { scope ->
  val known by albums.collectAsStateWithLifecycle(emptyList())
  if (known.isEmpty()) return@LibraryShelf
  Column(Modifier.testTag("albums-shelf")) {
    ShelfTitle(tr(S.albums), action = all?.let { tr(S.all) }) { all?.let(scope.open) }
    LazyRow(contentPadding = PaddingValues(horizontal = 14.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
      items(known.take(SHELF), { it.id.toString() }) { album ->
        val count = tr(S.items_count, "count" to album.photos)
        Column(Modifier.width(if (scope.isWide) 196.dp else 150.dp)) {
          Card("album:${album.id}", "${album.name}, $count", 26.dp, Modifier.fillMaxWidth().aspectRatio(1f), { scope.open(Route.Album(album.id)) }) {
            Cover(album.cover, pictures, Modifier.fillMaxSize())
          }
          Text(album.name, Modifier.padding(start = 4.dp, top = 8.dp), style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
          Text(count, Modifier.padding(start = 4.dp), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
        }
      }
    }
  }
}

/** The spaces shelf: large cards, each with its color. */
fun spacesShelf(spaces: Flow<List<Space>>, pictures: LibraryPictures, all: Route? = null): LibraryShelf = LibraryShelf { scope ->
  val known by spaces.collectAsStateWithLifecycle(emptyList())
  if (known.isEmpty()) return@LibraryShelf
  Column(Modifier.testTag("spaces-shelf")) {
    ShelfTitle(tr(S.spaces), action = all?.let { tr(S.all) }) { all?.let(scope.open) }
    LazyRow(contentPadding = PaddingValues(horizontal = 14.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
      items(known.take(SHELF), { it.id.toString() }) { space ->
        val count = tr(S.items_count, "count" to space.photos)
        Card(
          "space:${space.id}", "${space.name}, $count", 28.dp,
          Modifier.size(if (scope.isWide) 340.dp else 276.dp, if (scope.isWide) 208.dp else 172.dp), { scope.open(Route.Space(space.id)) },
        ) {
          Cover(space.cover ?: space.recent.firstOrNull(), pictures, Modifier.fillMaxSize())
          Box(Modifier.fillMaxSize().background(Brush.verticalGradient(.25f to Color.Transparent, 1f to Color.Black.copy(alpha = .7f))))
          Row(Modifier.align(Alignment.BottomStart).padding(start = 18.dp, end = 14.dp, bottom = 15.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(11.dp).background(Color.White, CircleShape).padding(2.dp).background(spaceColor(space.color), CircleShape))
            Column(Modifier.padding(start = 8.dp)) {
              Text(space.name, color = Color.White, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
              Text(count, color = Color.White.copy(alpha = .85f), style = MaterialTheme.typography.bodyMedium, maxLines = 1)
            }
          }
        }
      }
    }
  }
}

@Composable
private fun Card(tag: String, said: String, radius: androidx.compose.ui.unit.Dp, modifier: Modifier, onOpen: () -> Unit, content: @Composable androidx.compose.foundation.layout.BoxScope.() -> Unit) {
  val source = remember { MutableInteractionSource() }
  Box(
    modifier.testTag(tag).pressed(source, Press.Card).focusRing(source, RoundedCornerShape(radius)).clip(RoundedCornerShape(radius))
      .clickable(source, null, role = Role.Button, onClick = onOpen).clearAndSetSemantics {
        contentDescription = said
        role = Role.Button
      },
    content = content,
  )
}

/** As the server names it; one this version does not know is the theme's. */
@Composable
private fun spaceColor(name: String?): Color = when (name?.lowercase()) {
  "red" -> Color(0xFFE53935)
  "orange" -> Color(0xFFFB8C00)
  "yellow" -> Color(0xFFFDD835)
  "green" -> Color(0xFF43A047)
  "blue" -> Color(0xFF1E88E5)
  "purple" -> Color(0xFF8E24AA)
  "pink" -> Color(0xFFD81B60)
  "gray", "grey" -> Color(0xFF757575)
  else -> MaterialTheme.colorScheme.primary
}

private const val SHELF = 12
