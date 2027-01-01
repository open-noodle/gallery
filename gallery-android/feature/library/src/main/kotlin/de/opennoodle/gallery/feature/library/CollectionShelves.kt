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
import de.opennoodle.gallery.ui.design.theme.OnPhoto
import de.opennoodle.gallery.ui.timeline.SpaceColors
import de.opennoodle.gallery.ui.design.components.Press
import de.opennoodle.gallery.ui.design.components.focusRing
import de.opennoodle.gallery.ui.design.components.pressed
import de.opennoodle.gallery.ui.design.strings.S
import de.opennoodle.gallery.ui.design.strings.tr
import kotlinx.coroutines.flow.Flow

/**
 * The albums shelf: those the database has, in their list's order, and the way to all of them where [all] is a page. Nothing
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
          Card("album:${album.id}", "${album.name}, $count", Modifier.fillMaxWidth().aspectRatio(1f), { scope.open(Route.Album(album.id)) }) {
            Cover(album.cover, pictures, Modifier.fillMaxSize())
          }
          Text(album.name, Modifier.padding(start = 4.dp, top = 8.dp), style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
          Text(count, Modifier.padding(start = 4.dp), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
        }
      }
    }
  }
}

/** Albums and spaces in the pinned row: each by its name and cover, and those there are to pin, as their lists have them. */
fun collectionPins(albums: Flow<List<Album>>, spaces: Flow<List<Space>>): PinFaces = object : PinFaces {
  @Composable
  override fun face(route: Route): PinFace? = when (route) {
    is Route.Album -> {
      val known by albums.collectAsStateWithLifecycle(emptyList())
      known.firstOrNull { it.id == route.id }?.let { PinFace(it.name, it.cover) }
    }
    is Route.Space -> {
      val known by spaces.collectAsStateWithLifecycle(emptyList())
      known.firstOrNull { it.id == route.id }?.let { PinFace(it.name, it.cover ?: it.recent.firstOrNull()) }
    }
    else -> null
  }

  @Composable
  override fun candidates(): List<Pair<Route, String>> {
    val albumList by albums.collectAsStateWithLifecycle(emptyList())
    val spaceList by spaces.collectAsStateWithLifecycle(emptyList())
    return albumList.map { Route.Album(it.id) to it.name } + spaceList.map { Route.Space(it.id) to it.name }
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
          "space:${space.id}", "${space.name}, $count",
          Modifier.size(if (scope.isWide) 340.dp else 276.dp, if (scope.isWide) 208.dp else 172.dp), { scope.open(Route.Space(space.id)) },
        ) {
          Cover(space.cover ?: space.recent.firstOrNull(), pictures, Modifier.fillMaxSize())
          Box(Modifier.fillMaxSize().background(Brush.verticalGradient(.25f to Color.Transparent, 1f to OnPhoto.scrim)))
          Row(Modifier.align(Alignment.BottomStart).padding(start = 18.dp, end = 14.dp, bottom = 15.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(11.dp).background(OnPhoto.content, CircleShape).padding(2.dp).background(Color(SpaceColors.of(space.color)), CircleShape))
            Column(Modifier.padding(start = 8.dp)) {
              Text(space.name, color = OnPhoto.content, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
              Text(count, color = OnPhoto.content.copy(alpha = .85f), style = MaterialTheme.typography.bodyMedium, maxLines = 1)
            }
          }
        }
      }
    }
  }
}

@Composable
internal fun Card(tag: String, said: String, modifier: Modifier, onOpen: () -> Unit, content: @Composable androidx.compose.foundation.layout.BoxScope.() -> Unit) {
  val source = remember { MutableInteractionSource() }
  val shape = MaterialTheme.shapes.medium
  Box(
    modifier.testTag(tag).pressed(source, Press.Card).focusRing(source, shape).clip(shape)
      .clickable(source, null, role = Role.Button, onClick = onOpen).clearAndSetSemantics {
        contentDescription = said
        role = Role.Button
      },
    content = content,
  )
}

private const val SHELF = 12
