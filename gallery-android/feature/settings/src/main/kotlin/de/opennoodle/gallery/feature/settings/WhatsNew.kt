package de.opennoodle.gallery.feature.settings

import android.graphics.BitmapFactory
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import de.opennoodle.gallery.core.model.Capabilities
import de.opennoodle.gallery.core.model.Capability
import de.opennoodle.gallery.ui.design.components.FormPage
import de.opennoodle.gallery.ui.design.components.MainButton
import de.opennoodle.gallery.ui.design.components.QuietButton
import de.opennoodle.gallery.ui.design.components.Sheet
import de.opennoodle.gallery.ui.design.strings.S
import de.opennoodle.gallery.ui.design.strings.StringKey
import de.opennoodle.gallery.ui.design.strings.tr
import de.opennoodle.gallery.ui.motion.LocalMotionPolicy
import de.opennoodle.gallery.ui.motion.Spring
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.IOException

/** Something to announce. [image] is one of the Flutter app's (`mobile/assets/feature_message`). */
enum class Highlight(val title: StringKey, val body: StringKey, val image: String?, val needs: Capability?) {
  SpacesInNav(S.spaces_in_nav_title, S.spaces_in_nav_body, "spaces_in_nav.webp", Capability.SharedSpaces),
  PersonPicture(S.person_picture_title, S.person_picture_body, "person_picture.webp", Capability.SharedSpaces),
  PersonSearch(S.person_search_title, S.person_search_body, "person_search.webp", null),
  CreateCollages(S.create_collages_title, S.create_collages_body, "create_collages.webp", Capability.SharedSpaces),
  MadeForYou(S.made_for_you_title, S.made_for_you_body, "made_for_you.webp", Capability.SharedSpaces),
  PlaceSearch(S.place_search_title, S.place_search_body, "place_search.webp", null),
  BackupPictures(S.backup_pictures_title, S.backup_pictures_body, "backup_pictures.webp", null),
  LargeDuplicates(S.large_duplicates_title, S.large_duplicates_body, "large_duplicates.webp", null),
  AndroidFixes(S.android_fixes_title, S.android_fixes_body, "android_fixes.webp", null),
}

/** The Gallery release this batch was written for, and the batch: as in `feature_message_gallery.model.dart`, which a test compares. */
object WhatsNew {
  const val RELEASE = "6.1.0"
  val highlights = listOf(Highlight.PersonPicture, Highlight.PersonSearch, Highlight.PlaceSearch, Highlight.BackupPictures, Highlight.LargeDuplicates, Highlight.AndroidFixes, Highlight.CreateCollages, Highlight.MadeForYou)

  fun of(server: Capabilities, batch: List<Highlight> = highlights): List<Highlight> = batch.filter { it.needs == null || it.needs in server }

  /** Once, and of a later release than was [seen]. Not before it is known what the server can do. */
  fun isDue(seen: String, server: Capabilities): Boolean = server.loaded && isNewer(RELEASE, seen) && of(server).isNotEmpty()

  /** By number, not by letter. What is no version is older than any. */
  fun isNewer(one: String, other: String): Boolean {
    val (a, b) = listOf(one, other).map { text -> text.split('.').map { it.toIntOrNull() ?: -1 } }
    for (i in 0 until maxOf(a.size, b.size)) {
      val (x, y) = a.getOrElse(i) { 0 } to b.getOrElse(i) { 0 }
      if (x != y) return x > y
    }
    return false
  }
}

@Composable
fun WhatsNewScreen(onBack: (() -> Unit)?, modifier: Modifier = Modifier, highlights: List<Highlight> = WhatsNew.highlights) {
  FormPage(modifier, tr(S.whats_new), onBack) {
    for (one in highlights) Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
      Picture(one, Modifier.height(220.dp))
      Words(one)
    }
  }
}

@Composable
private fun Words(one: Highlight) {
  Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
    Text(tr(one.title), Modifier.semantics { heading() }, style = MaterialTheme.typography.titleMedium)
    Text(tr(one.body), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
  }
}

@Composable
private fun Picture(one: Highlight, modifier: Modifier) {
  val assets = LocalContext.current.assets
  val picture by produceState<ImageBitmap?>(null, one) {
    value = withContext(Dispatchers.IO) {
      try {
        one.image?.let { name -> assets.open("feature_message/$name").use { BitmapFactory.decodeStream(it) }?.asImageBitmap() }
      } catch (_: IOException) {
        null
      }
    }
  }
  Box(modifier.fillMaxWidth().clip(MaterialTheme.shapes.medium).background(MaterialTheme.colorScheme.surfaceContainerHighest), Alignment.Center) {
    val shown = picture
    if (shown != null) Image(shown, null, Modifier.fillMaxSize().testTag("feature-picture"), contentScale = ContentScale.Fit)
    else Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
      Icon(SettingsIcons.News, null, Modifier.size(56.dp), tint = MaterialTheme.colorScheme.primary)
      Text(tr(S.new_feature), style = MaterialTheme.typography.titleMedium)
    }
  }
}

/** The same, once, when it is new: a sheet, as it confirms nothing. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun WhatsNewDialog(highlights: List<Highlight>, onClose: () -> Unit) {
  val pages = rememberPagerState { highlights.size }
  val scope = rememberCoroutineScope()
  val motion = LocalMotionPolicy.current
  val title = tr(S.whats_new)
  Sheet(title, onClose, Modifier.semantics { paneTitle = title }.testTag("whats-new"), rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
    Column(Modifier.verticalScroll(rememberScrollState()), Arrangement.spacedBy(16.dp)) {
      Text(tr(S.whats_new_version, "version" to WhatsNew.RELEASE), style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
      HorizontalPager(pages, verticalAlignment = Alignment.Top, pageSpacing = 24.dp) { page ->
        Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
          Picture(highlights[page], Modifier.height(220.dp))
          Words(highlights[page])
        }
      }
      if (highlights.size > 1) Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally)) {
        repeat(highlights.size) { i ->
          Box(Modifier.size(7.dp).background(if (i == pages.currentPage) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceContainerHighest, CircleShape))
        }
      }
      val last = pages.currentPage == highlights.lastIndex
      Column {
        MainButton(
          tr(if (last) S.done else S.next),
          { if (last) onClose() else scope.launch { pages.animateScrollToPage(pages.currentPage + 1, animationSpec = motion.movement(Spring.Snappy)) } },
          Modifier.testTag("next"),
        )
        if (!last) QuietButton(tr(S.skip), "skip", Modifier.fillMaxWidth(), onClick = onClose)
      }
    }
  }
}
