package de.opennoodle.gallery.feature.sharing.partners

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import de.opennoodle.gallery.core.api.CollectionAccess
import de.opennoodle.gallery.core.api.CollectionChange
import de.opennoodle.gallery.core.api.CollectionContext
import de.opennoodle.gallery.core.api.CollectionsPort
import de.opennoodle.gallery.core.api.Partner
import de.opennoodle.gallery.core.api.Partners
import de.opennoodle.gallery.core.api.TimelinePort
import de.opennoodle.gallery.core.api.TimelineScope
import de.opennoodle.gallery.core.api.TimelineSource
import de.opennoodle.gallery.core.api.TimelineState
import de.opennoodle.gallery.core.api.partnerAccess
import de.opennoodle.gallery.core.model.RemoteId
import de.opennoodle.gallery.feature.sharing.Note
import de.opennoodle.gallery.feature.sharing.SharingIcons
import de.opennoodle.gallery.feature.sharing.SharingPage
import de.opennoodle.gallery.ui.design.components.SkeletonRows
import de.opennoodle.gallery.feature.sharing.bottomRoom
import de.opennoodle.gallery.ui.design.components.Group
import de.opennoodle.gallery.ui.design.components.Icons
import de.opennoodle.gallery.ui.design.components.SwitchRow
import de.opennoodle.gallery.ui.design.strings.S
import de.opennoodle.gallery.ui.design.strings.tr
import de.opennoodle.gallery.ui.motion.Haptic
import de.opennoodle.gallery.ui.motion.LocalHaptics
import kotlinx.coroutines.launch

/** The photos of one who shares theirs with the viewer. All of it is there without the server, but the choice. */
@Composable
fun PartnerScreen(
  user: RemoteId, collections: CollectionsPort, timelines: TimelinePort, context: CollectionContext, host: TimelineHost, onBack: () -> Unit, modifier: Modifier = Modifier,
) {
  val partners by collections.partners.collectAsStateWithLifecycle(null as Partners?)
  val partner = partners?.sharedBy?.firstOrNull { it.user.id == user }
  val messages = remember { SnackbarHostState() }
  val source = remember(timelines, user) { timelines.open(TimelineScope.Partner(user)) }
  DisposableEffect(source) { onDispose { source?.close() } }
  SharingPage(partner?.user?.name.orEmpty(), onBack, modifier, messages = messages) {
    when {
      partners == null -> SkeletonRows(96.dp)
      partner == null || source == null -> Note(SharingIcons.PersonRemove, tr(S.partner_gone), null, "gone")
      else -> Photos(partner, source, collections, context, host, messages)
    }
  }
}

@Composable
private fun Photos(partner: Partner, source: TimelineSource, collections: CollectionsPort, context: CollectionContext, host: TimelineHost, messages: SnackbarHostState) {
  val state by source.state.collectAsStateWithLifecycle()
  val choice: @Composable () -> Unit = { InTimeline(partner, collections, context, messages) }
  when (val shown = state) {
    TimelineState.Loading -> Column { choice(); SkeletonRows(96.dp) }
    is TimelineState.Failed -> Column { choice(); Note(Icons.Warning, tr(S.failed_to_load_assets), null, "failed") }
    is TimelineState.Ready ->
      if (shown.snapshot.size == 0) Column { choice(); Note(Icons.PhotosOutline, tr(S.nothing_here_yet), null, "empty") }
      else host.Photos(source, shown.snapshot, bottomRoom(), choice)
  }
}

/** Switched when the server has confirmed it, and not before. */
@Composable
private fun InTimeline(partner: Partner, collections: CollectionsPort, context: CollectionContext, messages: SnackbarHostState) {
  val scope = rememberCoroutineScope()
  val haptics = LocalHaptics.current
  var busy by remember { mutableStateOf(false) }
  val failed = tr(S.partner_timeline_failed)
  val access = partnerAccess(context)
  if (access == CollectionAccess.Hidden) return
  val enabled = access == CollectionAccess.Allowed && !busy
  Column(Modifier.fillMaxWidth().padding(start = 14.dp, end = 14.dp, top = 8.dp, bottom = 14.dp), horizontalAlignment = Alignment.CenterHorizontally) {
    Group(Modifier.widthIn(max = 720.dp)) {
      SwitchRow(
        Icons.PhotosOutline, tr(S.show_in_timeline), tr(if (access is CollectionAccess.Disabled) S.sharing_changes_need_server else S.show_in_timeline_setting_description),
        partner.inTimeline, "in-timeline", enabled = enabled,
      ) { on ->
        busy = true
        scope.launch {
          val result = collections.start(CollectionChange.ShowPartnerInTimeline(partner.user.id, on)).await()
          busy = false
          if (!result.isSuccess) {
            haptics.play(Haptic.Reject)
            messages.showSnackbar(failed)
          }
        }
      }
    }
  }
}
