package de.opennoodle.gallery.feature.backup

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import de.opennoodle.gallery.core.backup.BackupGroup
import de.opennoodle.gallery.core.backup.BackupPhotos
import de.opennoodle.gallery.core.backup.GlobalReason
import de.opennoodle.gallery.core.backup.VerifyGroup
import de.opennoodle.gallery.core.backup.VerifyOutcome
import de.opennoodle.gallery.core.backup.VerifyProgress
import de.opennoodle.gallery.core.backup.VerifyResult
import de.opennoodle.gallery.core.model.DeviceKey
import de.opennoodle.gallery.ui.design.components.ActionRow
import de.opennoodle.gallery.ui.design.components.AnswerCard
import de.opennoodle.gallery.ui.design.components.BigButton
import de.opennoodle.gallery.ui.design.components.Group
import de.opennoodle.gallery.ui.design.components.Icons
import de.opennoodle.gallery.ui.design.components.LargePage
import de.opennoodle.gallery.ui.design.components.QuietButton
import de.opennoodle.gallery.ui.design.components.StatusIcons
import de.opennoodle.gallery.ui.design.strings.S
import de.opennoodle.gallery.ui.design.strings.StringKey
import de.opennoodle.gallery.ui.design.strings.tr
import de.opennoodle.gallery.ui.motion.Duration
import de.opennoodle.gallery.ui.motion.Haptic
import de.opennoodle.gallery.ui.motion.LocalHaptics
import de.opennoodle.gallery.ui.motion.LocalMotionPolicy
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.launch

sealed interface VerifyState {
  data object Idle : VerifyState

  data class Running(val progress: VerifyProgress) : VerifyState

  data class Done(val result: VerifyResult) : VerifyState

  /** It could not begin or go on. Null [reason]: something unforeseen. */
  data class Refused(val reason: GlobalReason?) : VerifyState
}

/** Checking every photo goes on when its page is left. It belongs to a session and ends with it. */
class VerifyRun(
  private val scope: CoroutineScope,
  sessions: Flow<Any?>,
  private val verify: suspend ((VerifyProgress) -> Unit) -> VerifyOutcome,
) {
  private val current = MutableStateFlow<VerifyState>(VerifyState.Idle)
  val state: StateFlow<VerifyState> = current.asStateFlow()
  private var job: Job? = null

  init {
    scope.launch {
      sessions.distinctUntilChanged().drop(1).collect {
        job?.cancel()
        current.value = VerifyState.Idle
      }
    }
  }

  /** Nothing when it is under way. */
  fun start() {
    if (current.value is VerifyState.Running) return
    current.value = VerifyState.Running(VerifyProgress.Syncing)
    job = scope.launch {
      val state = try {
        when (val outcome = verify { current.value = VerifyState.Running(it) }) {
          is VerifyOutcome.Checked -> VerifyState.Done(outcome.result)
          is VerifyOutcome.NotPossible -> VerifyState.Refused(outcome.reason)
        }
      } catch (e: CancellationException) {
        throw e
      } catch (_: Exception) {
        VerifyState.Refused(null)
      }
      current.value = state
    }
  }
}

interface VerifyActions {
  fun start()
  fun open(group: VerifyGroup)
  fun upload(files: List<DeviceKey>)
  fun back()
}

/** [total] is how many there are to check. [syncing]: the whole list is loading. */
data class VerifyPage(val state: VerifyState, val total: Int, val away: Boolean, val now: Long, val lastAt: Long? = null)

@Composable
fun VerifyScreen(page: VerifyPage, actions: VerifyActions, modifier: Modifier = Modifier) {
  val policy = LocalMotionPolicy.current
  val haptics = LocalHaptics.current
  var before by remember { mutableStateOf(page.state) }
  LaunchedEffect(page.state) {
    if (before is VerifyState.Running && page.state is VerifyState.Done) haptics.play(Haptic.Confirm)
    before = page.state
  }
  LargePage(tr(S.backup_check), actions::back, modifier) {
    Reading {
      AnimatedContent(
        page.state, contentKey = { it::class }, label = "verify",
        transitionSpec = { fadeIn(policy.fade(Duration.Base)) togetherWith fadeOut(policy.fade(Duration.Quick)) },
      ) { state ->
        Column(Modifier.fillMaxWidth().testTag("verify:${state::class.simpleName}")) {
          when (state) {
            VerifyState.Idle -> Before(page, actions)
            is VerifyState.Refused -> {
              Refused(state.reason)
              Before(page, actions)
            }
            is VerifyState.Running -> Running(state.progress, page)
            is VerifyState.Done -> Results(state.result, page, actions)
          }
        }
      }
    }
  }
}

@Composable
private fun Lead(text: String) = Text(
  text, Modifier.padding(start = 6.dp, end = 6.dp, bottom = 14.dp), color = MaterialTheme.colorScheme.onSurfaceVariant,
  style = MaterialTheme.typography.bodyLarge.copy(fontSize = 15.sp, lineHeight = 21.sp),
)

@Composable
private fun Before(page: VerifyPage, actions: VerifyActions) {
  val haptics = LocalHaptics.current
  Lead(tr(S.backup_verify_lead))
  page.lastAt?.let { Lead(tr(S.backup_check_last, "time" to rememberMoments().past(it, page.now))) }
  if (page.away) Text(tr(S.backup_verify_offline), Modifier.padding(start = 6.dp, bottom = 10.dp).testTag("offline"), style = MaterialTheme.typography.bodyMedium)
  BigButton(
    tr(S.backup_verify_start),
    {
      haptics.play(Haptic.Tick)
      actions.start()
    },
    Modifier.testTag("start"), enabled = !page.away && page.total > 0,
  )
  if (page.total == 0) Text(tr(S.backup_nothing_chosen), Modifier.padding(6.dp), style = MaterialTheme.typography.bodyMedium)
}

@Composable
private fun Refused(reason: GlobalReason?) {
  val text = when (reason) {
    GlobalReason.Offline, GlobalReason.ServerUnreachable, GlobalReason.NotThisServer -> tr(S.backup_verify_offline)
    GlobalReason.NoPhotoAccess -> tr(S.backup_detail_no_access)
    GlobalReason.NeedsLocation -> tr(S.backup_detail_location)
    GlobalReason.CannotReadServer -> tr(S.backup_detail_cannot_read)
    else -> tr(S.backup_verify_stopped)
  }
  AnswerCard(StatusIcons.Failed, color(Tone.Bad), tr(S.backup_verify_not_done), text, Modifier.padding(bottom = 14.dp).testTag("refused"))
}

@Composable
private fun Running(progress: VerifyProgress, page: VerifyPage) {
  Column(Modifier.fillMaxWidth().padding(top = 30.dp).semantics(mergeDescendants = true) { }, horizontalAlignment = Alignment.CenterHorizontally) {
    val checked = (progress as? VerifyProgress.Checking)?.checked
    if (checked != null) {
      // Too fast to roll: it just runs.
      Text(amount(checked), fontSize = 44.sp, lineHeight = 52.sp, fontWeight = FontWeight.Bold, letterSpacing = (-1).sp, style = MaterialTheme.typography.displaySmall.copy(fontFeatureSettings = "tnum"))
      Text(tr(S.backup_verify_of, "count" to maxOf(page.total, checked)), color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyLarge)
      LinearProgressIndicator(
        { checked / maxOf(page.total, checked, 1).toFloat() }, Modifier.padding(top = 24.dp).widthIn(max = 420.dp).fillMaxWidth().height(8.dp), drawStopIndicator = { }, gapSize = 0.dp,
      )
    } else {
      Text(
        tr(if (progress == VerifyProgress.LoadingAgain) S.backup_verify_loading_again else S.backup_verify_syncing), Modifier.semantics { liveRegion = LiveRegionMode.Polite }.testTag("phase"),
        style = MaterialTheme.typography.titleMedium, textAlign = TextAlign.Center,
      )
      LinearProgressIndicator(Modifier.padding(top = 24.dp).widthIn(max = 420.dp).fillMaxWidth().height(8.dp), gapSize = 0.dp)
    }
    Text(
      tr(if (page.away) S.backup_verify_waits else S.backup_verify_leave), Modifier.padding(top = 14.dp), color = MaterialTheme.colorScheme.onSurfaceVariant,
      style = MaterialTheme.typography.bodyMedium, textAlign = TextAlign.Center,
    )
  }
}

private class ResultWords(val icon: ImageVector, val title: StringKey, val sub: StringKey, val tone: Tone?)

private val VerifyGroup.words: ResultWords
  get() = when (this) {
    VerifyGroup.BackedUp -> ResultWords(Icons.Check, S.backup_result_safe, S.backup_result_safe_sub, Tone.Good)
    VerifyGroup.BackedUpNotCheckable -> ResultWords(StatusIcons.Lock, S.backup_result_locked, S.backup_result_locked_sub, null)
    VerifyGroup.Missing -> ResultWords(Icons.CloudOff, S.backup_result_missing, S.backup_result_missing_sub, Tone.Bad)
    VerifyGroup.NeedsAttention -> ResultWords(Icons.Important, S.backup_group_attention, S.backup_group_attention_sub, Tone.Warn)
    VerifyGroup.InServerTrash -> ResultWords(StatusIcons.Trash, S.backup_group_trash, S.backup_group_trash_sub, Tone.Warn)
    VerifyGroup.KeptAsDuplicate -> ResultWords(StatusIcons.Copy, S.backup_group_kept, S.backup_group_kept_sub, null)
    VerifyGroup.NotHashed -> ResultWords(StatusIcons.Hourglass, S.backup_why_preparing, S.backup_result_unhashed_sub, null)
    VerifyGroup.Unreadable -> ResultWords(StatusIcons.Failed, S.backup_result_unreadable, S.backup_result_unreadable_sub, Tone.Bad)
    VerifyGroup.NotSupported -> ResultWords(StatusIcons.Block, S.backup_group_unsupported, S.backup_group_outside, null)
  }

private val ORDER = listOf(
  VerifyGroup.BackedUp, VerifyGroup.BackedUpNotCheckable, VerifyGroup.Missing, VerifyGroup.Unreadable, VerifyGroup.NotHashed, VerifyGroup.NeedsAttention, VerifyGroup.KeptAsDuplicate,
  VerifyGroup.InServerTrash, VerifyGroup.NotSupported,
)

/** How many of those that should be there are, as the server itself said. */
internal fun VerifyResult.safe(): Pair<Int, Int> {
  fun of(group: VerifyGroup) = counts[group] ?: 0
  return of(VerifyGroup.BackedUp) + of(VerifyGroup.BackedUpNotCheckable) to counts.values.sum() - of(VerifyGroup.NotSupported)
}

@Composable
private fun Results(result: VerifyResult, page: VerifyPage, actions: VerifyActions) {
  val (safe, all) = result.safe()
  Sentence(
    if (safe == all) tr(S.backup_verify_all, "count" to all) else tr(S.backup_verify_some, "safe" to safe, "count" to all), "done",
    Modifier.padding(start = 6.dp, end = 6.dp, bottom = 6.dp).testTag("result"), center = false,
  )
  Lead(tr(S.backup_detail_checked, "time" to rememberMoments().past(result.checkedAt, page.now)))
  Group {
    for (group in ORDER) {
      val count = result.counts[group] ?: continue
      val words = group.words
      val tint = words.tone?.let { color(it) } ?: MaterialTheme.colorScheme.onSurfaceVariant
      val amount = amount(count)
      val opens = group != VerifyGroup.BackedUp
      ActionRow(
        words.icon, tr(words.title), "result:$group", Modifier.semantics { stateDescription = amount }, tr(words.sub), tint = tint,
        trailing = {
          Text(amount, Modifier.clearAndSetSemantics { }, color = if (words.tone != null) tint else MaterialTheme.colorScheme.onSurface, fontSize = 17.sp, fontWeight = FontWeight.Bold)
          if (opens) Icon(Icons.Forward, null, Modifier.padding(start = 2.dp), tint = MaterialTheme.colorScheme.outline)
        },
      ) { if (opens) actions.open(group) }
      if (group == VerifyGroup.Missing) QuietButton(tr(S.backup_now), "upload-missing", Modifier.padding(start = 48.dp, bottom = 8.dp), enabled = !page.away) {
        actions.upload(result.files[VerifyGroup.Missing].orEmpty())
      }
    }
  }
  if (result.resynced) {
    Spacer(Modifier.height(10.dp))
    Group(Modifier.testTag("resynced")) {
      Row(Modifier.padding(18.dp)) {
        Icon(StatusIcons.Sync, null, Modifier.size(24.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(tr(S.backup_verify_disagreed), Modifier.padding(start = 18.dp), color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)
      }
    }
  }
  QuietButton(tr(S.backup_verify_again), "again", Modifier.padding(top = 10.dp), enabled = !page.away, onClick = actions::start)
}

/** The photos of one group of the last check. */
@Composable
fun CheckedScreen(group: VerifyGroup, files: List<DeviceKey>, state: PhotosState, load: suspend (List<DeviceKey>) -> BackupPhotos, actions: PhotoActions, modifier: Modifier = Modifier) {
  val pages = remember(group, files) { PhotoPages { load(files) } }
  LaunchedEffect(pages) { pages.reload() }
  PhotoListPage(tr(group.words.title), state.copy(group = BackupGroup.Confirming, lead = tr(group.words.sub)), pages, actions, modifier)
}
