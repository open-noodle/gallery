package de.opennoodle.gallery.feature.photos

import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import de.opennoodle.gallery.core.api.EmptyTimeline
import de.opennoodle.gallery.core.api.LibraryView
import de.opennoodle.gallery.ui.design.components.Icons
import de.opennoodle.gallery.ui.design.strings.S
import de.opennoodle.gallery.ui.design.strings.tr
import de.opennoodle.gallery.ui.motion.Duration
import de.opennoodle.gallery.ui.motion.LocalMotionPolicy

/** What to do about there being no photos. Null: there is nothing to do here yet. */
class EmptyActions(val showEverything: () -> Unit, val retry: () -> Unit, val setUpBackup: (() -> Unit)? = null)

@Composable
internal fun EmptyPhotos(content: PhotosContent, view: LibraryView, actions: EmptyActions, modifier: Modifier = Modifier) = when (content) {
  PhotosContent.Failed -> Message(Icons.Warning, tr(S.timeline_failed_title), tr(S.timeline_failed_subtitle), "failed", modifier, tr(S.retry) to actions.retry)
  is PhotosContent.Empty -> when (content.why) {
    EmptyTimeline.Arriving ->
      Message(Icons.Photos, tr(S.timeline_arriving_title), tr(S.timeline_arriving_subtitle, "count" to content.received), "arriving", modifier)
    EmptyTimeline.Unreachable -> Message(Icons.CloudOff, tr(S.timeline_unreachable_title), tr(S.timeline_unreachable_subtitle), "unreachable", modifier)
    EmptyTimeline.NothingInView -> Message(
      if (view == LibraryView.Personal) Icons.Person else Icons.Spaces, tr(S.timeline_empty_filtered_title),
      tr(if (view == LibraryView.Personal) S.library_view_personal_description else S.library_view_spaces_description), "nothing-in-view", modifier,
      tr(S.library_view_show_everything) to actions.showEverything,
    )
    EmptyTimeline.NothingHere -> Message(
      Icons.Camera, tr(S.timeline_empty_title), tr(S.timeline_empty_subtitle), "nothing-here", modifier, actions.setUpBackup?.let { tr(S.enable_backup) to it },
    )
  }
  PhotosContent.Loading, is PhotosContent.Photos -> Unit
}

/** Comes in once, with a fade and a small rise, and then stays still. */
@Composable
private fun Message(icon: ImageVector, title: String, text: String, tag: String, modifier: Modifier, action: Pair<String, () -> Unit>? = null) {
  val policy = LocalMotionPolicy.current
  val colors = MaterialTheme.colorScheme
  val shown = remember(tag) { Animatable(0f) }
  LaunchedEffect(tag) { policy.fading { shown.animateTo(1f, policy.fade(Duration.Base)) } }
  Box(modifier.fillMaxSize().testTag("empty:$tag").verticalScroll(rememberScrollState()).padding(horizontal = 32.dp), Alignment.Center) {
    Column(
      Modifier.widthIn(max = 340.dp).padding(vertical = 24.dp).graphicsLayer {
        alpha = shown.value
        translationY = if (policy.reduced) 0f else (1 - shown.value) * 8.dp.toPx()
      },
      Arrangement.spacedBy(6.dp), Alignment.CenterHorizontally,
    ) {
      Box(Modifier.padding(bottom = 16.dp).size(88.dp).background(colors.surfaceContainerHigh, RoundedCornerShape(30.dp)), Alignment.Center) {
        Icon(icon, null, Modifier.size(38.dp), tint = colors.primary)
      }
      Text(title, Modifier.semantics { heading() }, style = MaterialTheme.typography.headlineSmall, textAlign = TextAlign.Center)
      Text(
        text, Modifier.semantics { liveRegion = LiveRegionMode.Polite }, color = colors.onSurfaceVariant, textAlign = TextAlign.Center,
        style = MaterialTheme.typography.bodyMedium,
      )
      action?.let { (name, act) -> Button(act, Modifier.padding(top = 14.dp).testTag("empty:action")) { Text(name) } }
    }
  }
}
