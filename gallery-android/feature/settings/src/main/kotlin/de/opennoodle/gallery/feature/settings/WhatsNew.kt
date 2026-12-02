package de.opennoodle.gallery.feature.settings

import android.graphics.BitmapFactory
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import de.opennoodle.gallery.core.model.Capabilities
import de.opennoodle.gallery.core.model.Capability
import de.opennoodle.gallery.ui.design.components.FormPage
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
}

/** The Gallery release this batch was written for, and the batch: as in `feature_message_gallery.model.dart`, which a test compares. */
object WhatsNew {
  const val RELEASE = "5.6.0"
  val highlights = listOf(Highlight.SpacesInNav)

  fun of(server: Capabilities): List<Highlight> = highlights.filter { it.needs == null || it.needs in server }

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
      Picture(one, Modifier.height(256.dp))
      Words(one)
    }
  }
}

@Composable
private fun Words(one: Highlight) {
  Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
    Text(tr(one.title), Modifier.semantics { heading() }, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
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
  Box(modifier.fillMaxWidth().clip(MaterialTheme.shapes.large).background(MaterialTheme.colorScheme.surfaceContainerHighest), Alignment.Center) {
    val shown = picture
    if (shown != null) Image(shown, null, Modifier.fillMaxSize().testTag("feature-picture"), contentScale = ContentScale.Fit)
    else Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
      Icon(SettingsIcons.News, null, Modifier.size(56.dp), tint = MaterialTheme.colorScheme.primary)
      Text(tr(S.new_feature), style = MaterialTheme.typography.titleMedium)
    }
  }
}

/** The same, once, when it is new. */
@Composable
fun WhatsNewDialog(highlights: List<Highlight>, onClose: () -> Unit) {
  val pages = rememberPagerState { highlights.size }
  val scope = rememberCoroutineScope()
  val motion = LocalMotionPolicy.current
  val title = tr(S.whats_new)
  Dialog(onClose, DialogProperties(usePlatformDefaultWidth = false)) {
    Surface(
      Modifier.padding(16.dp).widthIn(max = 480.dp).fillMaxWidth().semantics {
        testTagsAsResourceId = true
        paneTitle = title
      }.testTag("whats-new"),
      MaterialTheme.shapes.extraLarge, MaterialTheme.colorScheme.surfaceContainerLow,
    ) {
      Column(Modifier.padding(vertical = 20.dp).verticalScroll(rememberScrollState())) {
        Column(Modifier.padding(horizontal = 24.dp)) {
          Text(title, Modifier.semantics { heading() }, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
          Text(tr(S.whats_new_version, "version" to WhatsNew.RELEASE), style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        HorizontalPager(pages, Modifier.padding(top = 20.dp), verticalAlignment = Alignment.Top) { page ->
          Column(Modifier.padding(horizontal = 24.dp), Arrangement.spacedBy(16.dp)) {
            Picture(highlights[page], Modifier.height(220.dp))
            Words(highlights[page])
          }
        }
        if (highlights.size > 1) Row(Modifier.fillMaxWidth().padding(top = 16.dp), Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally)) {
          repeat(highlights.size) { i ->
            Box(Modifier.size(7.dp).background(if (i == pages.currentPage) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceContainerHighest, CircleShape))
          }
        }
        val last = pages.currentPage == highlights.lastIndex
        FlowRow(Modifier.fillMaxWidth().padding(start = 20.dp, end = 20.dp, top = 18.dp), Arrangement.spacedBy(8.dp, Alignment.End), Arrangement.Center) {
          if (!last) TextButton(onClose, Modifier.heightIn(min = 48.dp).testTag("skip")) { Text(tr(S.skip)) }
          Button(
            { if (last) onClose() else scope.launch { pages.animateScrollToPage(pages.currentPage + 1, animationSpec = motion.movement(Spring.Snappy)) } },
            Modifier.heightIn(min = 52.dp).testTag("next"),
          ) { Text(tr(if (last) S.ok else S.next)) }
        }
      }
    }
  }
}
