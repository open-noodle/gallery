package de.opennoodle.gallery.feature.people

import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import de.opennoodle.gallery.core.api.AssetDetails
import de.opennoodle.gallery.core.api.PersonRef
import de.opennoodle.gallery.core.api.TileFlags
import de.opennoodle.gallery.core.api.TimelineScope
import de.opennoodle.gallery.core.image.ImagePurpose
import de.opennoodle.gallery.core.image.ImageRequest
import de.opennoodle.gallery.core.image.ImageSubject
import de.opennoodle.gallery.core.model.RowKey
import de.opennoodle.gallery.ui.design.theme.OnPhoto
import de.opennoodle.gallery.ui.design.strings.LocalStrings
import de.opennoodle.gallery.ui.design.strings.S
import de.opennoodle.gallery.ui.design.strings.tr
import kotlinx.coroutines.CancellationException
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

/**
 * Somebody's videos, where the viewer shows the moments they are seen in. [mayShow]: the server lists moments and the
 * person is the viewer's own (a space's profile has faces of others' photos, which are no faces of theirs). [open] opens one in the
 * viewer with them chosen. [picture] fails with an exception.
 */
class PersonVideos(
  val mayShow: (PersonRef) -> Boolean,
  val picture: suspend (ImageRequest) -> Bitmap,
  val open: (scope: TimelineScope, row: RowKey, person: PersonRef) -> Unit,
)

/** Of a long list, the first: the newest, as the page lists them. */
private const val MOST = 40

/**
 * The person's videos from what is synced, newest first, each opening with their moments. Nothing where they have none, nor where a
 * search has left only videos ([isSearched]), which the photos below show already.
 */
@Composable
internal fun VideosShelf(person: PersonRef, photos: PhotosState.Photos, videos: PersonVideos, details: suspend (List<RowKey>) -> List<AssetDetails>, isSearched: Boolean = false) {
  val scope = photos.scope ?: return
  if (person.space != null || !videos.mayShow(person)) return
  val snapshot = photos.snapshot
  val rows = remember(snapshot) {
    buildList {
      for (i in 0 until snapshot.size) {
        if (snapshot.flags[i] and TileFlags.VIDEO != 0) add(i)
        if (size == MOST) break
      }
    }
  }
  if (rows.isEmpty() || isSearched && rows.size == minOf(snapshot.size, MOST)) return
  val known = remember(snapshot) { mutableStateMapOf<RowKey, AssetDetails>() }
  LaunchedEffect(snapshot) { for (one in details(rows.map(snapshot::key))) known[one.ref.row] = one }
  Column(Modifier.padding(bottom = 16.dp).testTag("person-videos")) {
    Row(Modifier.padding(horizontal = 16.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
      Icon(PeopleIcons.Movie, null, Modifier.size(18.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
      Text(tr(S.person_in_videos), Modifier.padding(start = 8.dp).semantics { heading() }, style = MaterialTheme.typography.titleSmall)
    }
    LazyRow(contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
      items(rows, key = { snapshot.key(it).let { key -> "${key.high} ${key.low}" } }) { i ->
        val row = snapshot.key(i)
        VideoTile(known[row], snapshot.colors[i], snapshot.days[i], videos) { videos.open(scope, row, person) }
      }
    }
  }
}

@Composable
private fun VideoTile(details: AssetDetails?, color: Int, day: Int, videos: PersonVideos, onClick: () -> Unit) {
  val side = with(LocalDensity.current) { 112.dp.roundToPx() }
  val subject = details?.let(ImageSubject.Photo::of)
  var poster by remember(subject?.key) { mutableStateOf<Bitmap?>(null) }
  LaunchedEffect(subject) {
    if (subject == null) return@LaunchedEffect
    poster = try {
      videos.picture(ImageRequest(subject, ImagePurpose.Cell, side))
    } catch (e: CancellationException) {
      throw e
    } catch (_: Exception) {
      // The colour stays.
      null
    }
  }
  val locale = LocalStrings.current.locale.locale
  val date = remember(day, locale) { DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM).withLocale(locale).format(LocalDate.ofEpochDay(day.toLong())) }
  val label = "${tr(S.video)}, $date"
  Box(
    Modifier.size(112.dp).clip(MaterialTheme.shapes.medium).background(Color(color)).clickable(role = Role.Button, onClick = onClick)
      .semantics { contentDescription = label }.testTag("person-video"),
  ) {
    poster?.let { Image(it.asImageBitmap(), null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop) }
    val length = details?.durationMs
    Row(
      Modifier.align(Alignment.BottomStart).padding(6.dp).background(OnPhoto.scrim, MaterialTheme.shapes.small).padding(horizontal = 6.dp, vertical = 2.dp),
      verticalAlignment = Alignment.CenterVertically,
    ) {
      Icon(PeopleIcons.Movie, null, Modifier.size(14.dp), tint = OnPhoto.content)
      if (length != null) Text(clock(length), Modifier.padding(start = 4.dp), color = OnPhoto.content, style = MaterialTheme.typography.labelSmall)
    }
  }
}

private fun clock(ms: Long): String {
  val seconds = ms / 1000
  return if (seconds >= 3600) "%d:%02d:%02d".format(seconds / 3600, seconds / 60 % 60, seconds % 60) else "%d:%02d".format(seconds / 60, seconds % 60)
}
