package de.opennoodle.gallery.feature.backup

import android.text.format.DateFormat
import android.text.format.Formatter
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.collapse
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.expand
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.LineBreak
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import de.opennoodle.gallery.core.backup.BackgroundRun
import de.opennoodle.gallery.core.backup.BackupGroup
import de.opennoodle.gallery.core.backup.RunEnded
import de.opennoodle.gallery.core.backup.Source
import de.opennoodle.gallery.core.backup.StandbyBucket
import de.opennoodle.gallery.core.backup.UploadingFile
import de.opennoodle.gallery.core.backup.VerifyGroup
import de.opennoodle.gallery.ui.design.components.ActionRow
import de.opennoodle.gallery.ui.design.components.AnswerCard
import de.opennoodle.gallery.ui.design.components.Group
import de.opennoodle.gallery.ui.design.components.Icons
import de.opennoodle.gallery.ui.design.components.LargePage
import de.opennoodle.gallery.ui.design.components.GroupHeading
import de.opennoodle.gallery.ui.design.components.MainButton
import de.opennoodle.gallery.ui.design.components.QuietButton
import de.opennoodle.gallery.ui.design.components.RoundButton
import de.opennoodle.gallery.ui.design.components.StatusIcons
import de.opennoodle.gallery.ui.design.components.largePageBottom
import de.opennoodle.gallery.ui.design.components.largePageTop
import de.opennoodle.gallery.ui.design.strings.LocalStrings
import de.opennoodle.gallery.ui.design.strings.S
import de.opennoodle.gallery.ui.design.strings.StringKey
import de.opennoodle.gallery.ui.design.strings.tr
import de.opennoodle.gallery.ui.motion.Duration
import de.opennoodle.gallery.ui.motion.Haptic
import de.opennoodle.gallery.ui.motion.LocalHaptics
import de.opennoodle.gallery.ui.motion.LocalMotionPolicy
import de.opennoodle.gallery.ui.motion.Spring

/** Where the status screen leads. */
sealed interface BackupPart {
  data object Albums : BackupPart
  data object Options : BackupPart
  data object Verify : BackupPart
  data class Photos(val group: BackupGroup) : BackupPart

  /** Of the last time every photo was checked. */
  data class Checked(val group: VerifyGroup) : BackupPart

  /** Deleted on the server, still on this phone. */
  data object DeletedOnServer : BackupPart
}

interface StatusActions {
  fun open(part: BackupPart)
  fun remedy(remedy: Remedy)
  fun fix(problem: Problem)
  fun back()

  /** What the card of photos deleted on the server does; none, no card. */
  val deletedOnServer: DeletedOnServerActions? get() = null
}

/** [speed] is in bytes per second. [canBackUpNow]: there is a way to upload against the rules, once. */
data class StatusState(
  val situation: Situation, val system: SystemFacts = SystemFacts(), val speed: Long? = null, val canBackUpNow: Boolean = false, val busy: Boolean = false,
)

@Composable
internal fun rememberMoments(): Moments {
  val strings = LocalStrings.current
  val context = LocalContext.current
  return remember(strings, context) { Moments(strings, DateFormat.is24HourFormat(context)) }
}

@Composable
internal fun amount(count: Int): String {
  val locale = LocalStrings.current.locale.locale
  return remember(locale) { android.icu.text.NumberFormat.getIntegerInstance(locale) }.format(count)
}

/** Wide: what there is to say beside what there is to do. */
internal fun isWide(width: Dp, height: Dp) = width >= 720.dp || width > height && height < 520.dp

@Composable
fun BackupScreen(state: StatusState, actions: StatusActions, modifier: Modifier = Modifier) {
  val policy = LocalMotionPolicy.current
  val situation = state.situation
  val said = remember(situation) { say(situation) }
  AnimatedContent(
    said.case == Case.NotSetUp, modifier.fillMaxSize().background(MaterialTheme.colorScheme.surface),
    transitionSpec = { fadeIn(policy.fade(Duration.Base)) togetherWith fadeOut(policy.fade(Duration.Quick)) },
    label = "first",
  ) { first -> if (first) FirstPage(situation, actions) else Status(state, said, actions) }
}

@Composable
private fun Status(state: StatusState, said: Said, actions: StatusActions) {
  // Counts what came to its end while somebody watched: a success that was there before is no news.
  var celebrated by remember { mutableIntStateOf(0) }
  var before by remember { mutableStateOf<Case?>(null) }
  val haptics = LocalHaptics.current
  LaunchedEffect(said.case) {
    val was = before
    before = said.case
    if (said.case == Case.Done && was in FINISHES) {
      celebrated++
      haptics.play(Haptic.Confirm)
    }
  }
  LargePage(tr(S.backup), actions::back, actions = {
    RoundButton(Icons.Tune, tr(S.backup_options), "options") { actions.open(BackupPart.Options) }
  }) {
    BoxWithConstraints(Modifier.fillMaxSize().testTag("case:${said.case}").windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal))) {
      if (said.case == Case.Loading) return@BoxWithConstraints
      val wide = isWide(maxWidth, maxHeight)
      val low = maxHeight < 520.dp
      val top = largePageTop()
      val bottom = largePageBottom()
      if (wide) {
        Row(Modifier.fillMaxSize().padding(start = 24.dp, end = 10.dp)) {
          Column(Modifier.weight(.92f).fillMaxHeight().verticalScroll(rememberScrollState()).padding(top = top, bottom = 24.dp), Arrangement.Center, Alignment.CenterHorizontally) {
            Hero(state, said, celebrated, if (low) 104.dp else 190.dp, actions)
          }
          LazyColumn(Modifier.weight(1.1f).fillMaxHeight().testTag("body"), contentPadding = PaddingValues(18.dp, top, 14.dp, bottom)) { body(state, said, actions) }
        }
      } else {
        LazyColumn(Modifier.fillMaxSize().testTag("body"), contentPadding = PaddingValues(14.dp, top, 14.dp, bottom)) {
          item(key = "hero") { Hero(state, said, celebrated, 156.dp, actions) }
          body(state, said, actions)
        }
      }
    }
  }
}

/** Digits all as wide, so the number does not shift as it changes. */
internal fun speedStyle(base: TextStyle) = base.copy(fontFeatureSettings = "tnum")

private val FINISHES = setOf(Case.Uploading, Case.Preparing, Case.Confirming, Case.Queued)

val Said.sign: ImageVector
  get() = when (case) {
    Case.Loading, Case.Looking, Case.Checking -> StatusIcons.CloudSync
    Case.SignedOut, Case.SessionEnded -> StatusIcons.PersonOff
    Case.NotSetUp, Case.Uploading -> StatusIcons.CloudUpload
    Case.Off, Case.Away, Case.AwayWaiting, Case.AwaySince, Case.AwayDone, Case.QuotaFull, Case.ServerTrouble, Case.WrongServer -> Icons.CloudOff
    Case.NoPhotoAccess, Case.OnlyPicked, Case.NothingChosen, Case.Empty -> StatusIcons.PhotoLibrary
    Case.NeedsLocation -> StatusIcons.LocationOff
    Case.DeviceFull -> StatusIcons.Storage
    Case.LocalNetwork, Case.NewNetwork -> StatusIcons.Router
    Case.CannotRead -> StatusIcons.Update
    Case.IndexFailed, Case.Unread, Case.Failed -> StatusIcons.Failed
    Case.Paused -> StatusIcons.Pause
    Case.Unmetered, Case.PartUnmetered -> StatusIcons.WifiOff
    Case.Charger -> StatusIcons.BatteryCharging
    Case.Battery -> StatusIcons.BatteryAlert
    Case.Stale -> StatusIcons.History
    Case.Preparing -> StatusIcons.Hourglass
    Case.Queued -> Icons.Clock
    Case.Confirming -> StatusIcons.CloudDone
    Case.NeedsAttention -> Icons.Important
    Case.Trashed -> StatusIcons.Trash
    Case.Some, Case.Kept, Case.Done -> Icons.Check
  }

@Composable
private fun Hero(state: StatusState, said: Said, celebrated: Int, ring: Dp, actions: StatusActions) {
  val policy = LocalMotionPolicy.current
  val strings = LocalStrings.current
  val moments = rememberMoments()
  val haptics = LocalHaptics.current
  val now = state.situation.now
  Column(Modifier.fillMaxWidth().padding(horizontal = 10.dp).testTag("hero"), horizontalAlignment = Alignment.CenterHorizontally) {
    StatusRing(said.tone, said.progress, said.sign, ring, celebrated, Modifier.padding(top = 8.dp))
    Spacer(Modifier.height(22.dp))
    Sentence(strings.sentence(said, moments, now), said.case, Modifier.widthIn(max = 460.dp).testTag("sentence"))
    val detail = strings.detail(said, moments, now, state.situation.background.carriesOn).orEmpty()
    AnimatedContent(
      said.case to detail, Modifier.padding(top = 8.dp).widthIn(max = 400.dp), contentKey = { it.first },
      transitionSpec = {
        (fadeIn(policy.fade(Duration.Base)) togetherWith fadeOut(policy.fade(Duration.Quick))).using(SizeTransform(false) { _, _ -> policy.movement(Spring.ChromeOut) })
      },
      contentAlignment = Alignment.TopCenter, label = "detail",
    ) { (_, text) ->
      Text(
        text, Modifier.fillMaxWidth().testTag("detail"), color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center,
        style = MaterialTheme.typography.bodyLarge.copy(lineBreak = LineBreak.Heading, textDirection = TextDirection.Content),
      )
    }
    // On a line of its own, kept while uploading: beside the detail it wrapped and unwrapped as the number changed, and it came
    // and went whenever the speed fell to nothing for a moment. Either way the card jumped.
    if (said.case == Case.Uploading) {
      val speed = state.speed?.takeIf { it > 0 }
      val text = speed?.let { tr(S.backup_speed, "speed" to Formatter.formatShortFileSize(LocalContext.current, it)) }
      Text(
        text ?: " ", Modifier.fillMaxWidth().padding(top = 4.dp).testTag("speed").then(if (text == null) Modifier.clearAndSetSemantics { } else Modifier),
        color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center, maxLines = 1,
        style = speedStyle(MaterialTheme.typography.bodyMedium),
      )
    }
    reach(said, state.situation.status)?.let { reach ->
      // As many lines for every month, or the page would move from one to the next.
      val lines = if (LocalDensity.current.fontScale > 1.3f) 2 else 1
      Text(
        strings.reach(reach, moments), Modifier.fillMaxWidth().padding(top = 4.dp).testTag("reach"), color = MaterialTheme.colorScheme.onSurfaceVariant,
        textAlign = TextAlign.Center, minLines = lines, maxLines = lines, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyMedium,
      )
    }
    val remedy = said.remedy?.takeIf { it != Remedy.BackUpNow || state.canBackUpNow }
    AnimatedVisibility(
      remedy != null, enter = fadeIn(policy.fade(Duration.Base)) + expandVertically(policy.movement(Spring.ChromeOut)),
      exit = fadeOut(policy.fade()) + shrinkVertically(policy.movement(Spring.ChromeOut)),
    ) {
      var kept by remember { mutableStateOf(remedy) }
      if (remedy != null) kept = remedy
      kept?.let { one ->
        MainButton(
          tr(one.label),
          {
            haptics.play(Haptic.Tick)
            actions.remedy(one)
          },
          Modifier.padding(top = 18.dp).testTag("remedy:$one"), fill = false,
        )
      }
    }
    Spacer(Modifier.height(18.dp))
  }
}

private fun LazyListScope.body(state: StatusState, said: Said, actions: StatusActions) {
  val situation = state.situation
  items(problems(situation, state.system), key = { "problem:$it" }) { problem ->
    val policy = LocalMotionPolicy.current
    ProblemCard(problem, situation, Modifier.animateItem(policy.fade(), policy.movement(Spring.ChromeOut), policy.fade()).padding(bottom = 10.dp)) { actions.fix(problem) }
  }
  val deleted = situation.status?.totals?.deletedOnServer ?: 0
  val card = actions.deletedOnServer
  if (deleted > 0 && card != null && said.case !in setOf(Case.NoPhotoAccess, Case.SignedOut, Case.SessionEnded)) item(key = "deleted-on-server") {
    val policy = LocalMotionPolicy.current
    DeletedOnServerCard(
      DeletedOnServerState(deleted, situation.link?.isAvailable == false, state.busy), card, { actions.open(BackupPart.DeletedOnServer) },
      Modifier.animateItem(policy.fade(), policy.movement(Spring.ChromeOut), policy.fade()).padding(bottom = 10.dp),
    )
  }
  val uploading = situation.status?.uploading.orEmpty()
  if (uploading.isNotEmpty()) item(key = "sending") {
    val policy = LocalMotionPolicy.current
    Sending(uploading, situation, Modifier.animateItem(policy.fade(), policy.movement(Spring.ChromeOut), policy.fade())) { actions.open(BackupPart.Photos(BackupGroup.Waiting)) }
  }
  // Without access there is nothing to count.
  if (situation.status?.totals != null && said.case !in setOf(Case.NoPhotoAccess, Case.SignedOut, Case.SessionEnded)) item(key = "groups") {
    val policy = LocalMotionPolicy.current
    Groups(situation, said, Modifier.animateItem(policy.fade(), policy.movement(Spring.ChromeOut), policy.fade()).padding(bottom = 10.dp), actions)
  }
  item(key = "more") {
    val policy = LocalMotionPolicy.current
    Column(Modifier.animateItem(policy.fade(), policy.movement(Spring.ChromeOut), policy.fade()), Arrangement.spacedBy(10.dp)) {
      More(state, actions)
      if (situation.background.runs.isNotEmpty()) Runs(situation, state.system)
    }
  }
}

@Composable
internal fun ProblemCard(problem: Problem, situation: Situation, modifier: Modifier = Modifier, onFix: () -> Unit) {
  val words = problem.words
  val moments = rememberMoments()
  val now = situation.now
  val text = when (problem) {
    Problem.Server -> tr(
      words.text, "server" to situation.link?.address.orEmpty(), "time" to (situation.status?.checkedAt?.let { moments.past(it, now) } ?: tr(S.backup_time_never)),
    )
    Problem.NewNetwork -> tr(words.text, "server" to situation.link?.address.orEmpty())
    Problem.Interrupted -> tr(
      if (situation.background.forceStopped) S.backup_problem_interrupted_text else S.backup_problem_interrupted_unknown_text,
      "day" to moments.weekday(situation.background.interruptedAt ?: now, now),
    )
    else -> tr(words.text)
  }
  val title = if (problem == Problem.OnlyPicked) tr(words.title, "count" to situation.albums.orEmpty().sumOf { it.count }) else tr(words.title)
  AnswerCard(problem.sign, color(if (problem.bad) Tone.Bad else Tone.Warn), title, text, modifier.testTag("problem:$problem"), buttons = words.button?.let { label ->
    { QuietButton(tr(label), "fix:$problem", onClick = onFix) }
  })
}

private val Problem.sign: ImageVector
  get() = when (this) {
    Problem.SignedOut -> StatusIcons.PersonOff
    Problem.NoPhotos, Problem.OnlyPicked, Problem.Index -> StatusIcons.PhotoLibrary
    Problem.Location -> StatusIcons.LocationOff
    Problem.StorageFull -> StatusIcons.Storage
    Problem.LocalNetwork, Problem.NewNetwork -> StatusIcons.Router
    Problem.WrongServer, Problem.Server -> Icons.Server
    Problem.UpdateApp, Problem.HeldPart -> StatusIcons.Update
    Problem.Quota -> Icons.CloudOff
    Problem.CardOut -> StatusIcons.SdCard
    Problem.Interrupted -> StatusIcons.Pause
    Problem.Battery -> StatusIcons.BatteryAlert
    Problem.Standby -> StatusIcons.History
    Problem.Hibernation -> StatusIcons.Pause
    Problem.Notifications -> StatusIcons.NotificationsOff
  }

/** The photos on their way, and when they were taken. A photo keeps its place until it is through. */
@Composable
private fun Sending(files: List<UploadingFile>, situation: Situation, modifier: Modifier, onMore: () -> Unit) {
  val colors = MaterialTheme.colorScheme
  val policy = LocalMotionPolicy.current
  val moments = rememberMoments()
  val places = remember { arrayOfNulls<Source>(PLACES) }
  for (k in places.indices) if (files.none { it.source == places[k] }) places[k] = null
  for (file in files) if (file.source !in places) places.indexOf(null).let { if (it >= 0) places[it] = file.source }
  Column(modifier.padding(bottom = 14.dp).testTag("sending")) {
    GroupHeading(tr(S.backup_on_their_way), Modifier.padding(start = 4.dp))
    BoxWithConstraints {
      // As many lines for every date, or the page would move from one photo to the next.
      val place = ((maxWidth - 10.dp * PLACES) / (PLACES + 1)).coerceAtMost(120.dp)
      val lines = if (place < 84.dp * LocalDensity.current.fontScale) 2 else 1
      Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(10.dp)) {
        for (k in places.indices) Column(Modifier.weight(1f).widthIn(max = 120.dp)) {
          val taken = files.firstOrNull { it.source == places[k] }?.createdAt?.takeIf { it != 0L }
          val day = remember(taken, moments) { taken?.let(moments::shortDay) }
          Box(Modifier.fillMaxWidth().aspectRatio(1f).clip(MaterialTheme.shapes.medium).background(colors.surfaceContainerHigh)) {
            AnimatedContent(places[k], transitionSpec = { fadeIn(policy.fade(Duration.Base)) togetherWith fadeOut(policy.fade(Duration.Base)) }, label = "place") { source ->
              if (source == null) return@AnimatedContent Spacer(Modifier.fillMaxSize())
              val file = files.firstOrNull { it.source == source }
              val sent = tr(S.backup_sending_file, "file" to (file?.name ?: ""), "percent" to ((file?.part ?: 1f) * 100).toInt())
              val label = listOfNotNull(sent, day).joinToString(", ")
              val part by animateFloatAsState(file?.part ?: 1f, policy.movement(Spring.Gentle), label = "part")
              Box(Modifier.fillMaxSize().clearAndSetSemantics { contentDescription = label }) {
                Thumb((source as? Source.Device)?.let { Picture(it.key, file?.isVideo == true) }, Modifier.fillMaxSize())
                SendingRing({ part }, 17.dp, Modifier.fillMaxSize())
              }
            }
          }
          // The picture says it too.
          Text(
            day ?: " ", Modifier.fillMaxWidth().padding(top = 4.dp).testTag("taken").clearAndSetSemantics { }, color = colors.onSurfaceVariant, textAlign = TextAlign.Center,
            minLines = lines, maxLines = lines, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.labelSmall,
          )
        }
        val rest = ((situation.status?.totals?.pending ?: 0) - files.size).coerceAtLeast(0)
        val label = tr(S.backup_more_waiting, "count" to rest)
        Column(
          Modifier.weight(1f).widthIn(max = 120.dp).aspectRatio(1f).clip(MaterialTheme.shapes.medium).background(colors.surfaceContainerHigh).testTag("more-waiting")
            .clickable(role = Role.Button, onClick = onMore).clearAndSetSemantics {
              contentDescription = label
              role = Role.Button
              onClick {
                onMore()
                true
              }
            },
          Arrangement.Center, Alignment.CenterHorizontally,
        ) {
          Rolling("+" + amount(rest), MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold), colors.onSurface)
        }
      }
    }
  }
}

private const val PLACES = 3

private val UploadingFile.part: Float get() = if (size <= 0) 0f else (sent.toFloat() / size).coerceIn(0f, 1f)

/** What is not simply backed up, with how many of each. */
@Composable
private fun Groups(situation: Situation, said: Said, modifier: Modifier, actions: StatusActions) {
  val totals = situation.status?.totals ?: return
  val failing = totals.failingCount
  val ready = totals.waiting - failing - totals.hashing
  val none = listOf(
    failing + totals.unreadable, totals.needsAttention, totals.waiting - failing, totals.confirming, totals.keptAsDuplicate, totals.inServerTrash, totals.notSupported, totals.leftOut, totals.keptOff,
  ).all { it == 0 }
  if (none) return
  Group(modifier.testTag("groups")) {
    CountRow(StatusIcons.Failed, S.backup_group_failed, tr(S.backup_group_failed_sub), failing + totals.unreadable, Tone.Bad, BackupGroup.Failed, actions)
    CountRow(Icons.Important, S.backup_group_attention, tr(S.backup_group_attention_sub), totals.needsAttention, Tone.Warn, BackupGroup.NeedsAttention, actions)
    val parts = if (totals.hashing > 0 && ready > 0) tr(S.backup_group_parts, "ready" to ready, "preparing" to totals.hashing) else null
    CountRow(Icons.Clock, S.backup_group_waiting, parts ?: waitsFor(said, totals.hashing > 0), totals.waiting - failing, null, BackupGroup.Waiting, actions)
    CountRow(StatusIcons.CloudDone, S.backup_group_confirming, tr(S.backup_group_confirming_sub), totals.confirming, null, BackupGroup.Confirming, actions)
    CountRow(StatusIcons.Copy, S.backup_group_kept, tr(S.backup_group_kept_sub), totals.keptAsDuplicate, null, BackupGroup.KeptAsDuplicate, actions)
    CountRow(StatusIcons.Trash, S.backup_group_trash, tr(S.backup_group_trash_sub), totals.inServerTrash, null, BackupGroup.InServerTrash, actions)
    CountRow(Icons.CloudOff, S.backup_group_kept_off, tr(S.backup_group_kept_off_sub), totals.keptOff, null, BackupGroup.KeptOff, actions)
    CountRow(StatusIcons.Block, S.backup_group_unsupported, tr(S.backup_group_outside), totals.notSupported, null, BackupGroup.NotSupported, actions)
    CountRow(Icons.Close, S.backup_group_left_out, tr(S.backup_group_outside), totals.leftOut, null, BackupGroup.LeftOut, actions)
  }
}

/** The reason that holds for all of them, where there is one. */
@Composable
private fun waitsFor(said: Said, hashing: Boolean): String? = when (said.cause ?: said.case) {
  Case.Uploading, Case.Queued -> tr(S.backup_waits_newest)
  Case.Unmetered, Case.PartUnmetered -> tr(S.backup_waits_unmetered)
  Case.Charger -> tr(S.backup_waits_charger)
  Case.Battery -> tr(S.backup_waits_battery)
  Case.QuotaFull -> tr(S.backup_waits_room)
  Case.Away, Case.AwayWaiting, Case.AwaySince, Case.ServerTrouble, Case.WrongServer -> tr(S.backup_waits_server)
  Case.NeedsLocation, Case.LocalNetwork, Case.NewNetwork -> tr(S.backup_waits_permission)
  Case.Off -> tr(S.backup_say_off)
  Case.Preparing -> if (hashing) tr(S.backup_why_preparing) else null
  Case.Unread -> tr(S.backup_waits_readable)
  else -> null
}

@Composable
private fun CountRow(
  icon: ImageVector, label: StringKey, sub: String?, count: Int, tone: Tone?, group: BackupGroup, actions: StatusActions,
) {
  val policy = LocalMotionPolicy.current
  val colors = MaterialTheme.colorScheme
  AnimatedVisibility(
    count > 0, enter = fadeIn(policy.fade()) + expandVertically(policy.movement(Spring.ChromeOut)),
    exit = fadeOut(policy.fade()) + shrinkVertically(policy.movement(Spring.ChromeOut)),
  ) {
    val tint = tone?.let { color(it) } ?: colors.onSurfaceVariant
    val said = amount(count)
    ActionRow(
      icon, tr(label), "group:$group", Modifier.semantics { stateDescription = said }, sub, tint = tint,
      trailing = {
        Rolling(
          said, MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.SemiBold), if (tone != null) tint else colors.onSurface, Modifier.clearAndSetSemantics { },
        )
        Icon(Icons.Forward, null, Modifier.padding(start = 2.dp), tint = colors.outline)
      },
    ) { actions.open(BackupPart.Photos(group)) }
  }
}

@Composable
private fun More(state: StatusState, actions: StatusActions) {
  val situation = state.situation
  val away = situation.link?.isAvailable == false
  val moments = rememberMoments()
  Group {
    ActionRow(StatusIcons.PhotoAlbum, tr(S.backup_what), "albums", sub = albumsLine(situation)) { actions.open(BackupPart.Albums) }
    val verified = situation.status?.verifiedAt
    ActionRow(
      StatusIcons.FactCheck, tr(S.backup_check), "verify",
      sub = if (away) tr(S.backup_needs_server) else if (verified == null) tr(S.backup_check_sub) else tr(S.backup_check_last, "time" to moments.past(verified, situation.now)),
    ) { actions.open(BackupPart.Verify) }
    ActionRow(Icons.Tune, tr(S.backup_options), "open-options", sub = tr(S.backup_options_sub)) { actions.open(BackupPart.Options) }
  }
}

/** "Camera and 2 more, 12,480 photos". */
@Composable
fun albumsLine(situation: Situation): String {
  val chosen = situation.chosen
  if (chosen.isEmpty()) return tr(S.backup_nothing_chosen)
  val first = chosen.first().title()
  val count = chosen.filter { it.mounted }.sumOf { it.count }
  return tr(S.backup_albums_line, "album" to first, "more" to chosen.size - 1, "photos" to tr(S.backup_photos, "count" to count))
}

/** When it ran by itself, and what Android allows. Closed until somebody asks. */
@Composable
private fun Runs(situation: Situation, system: SystemFacts) {
  val policy = LocalMotionPolicy.current
  val colors = MaterialTheme.colorScheme
  val moments = rememberMoments()
  val now = situation.now
  var open by rememberSaveable { mutableStateOf(false) }
  val turn by animateFloatAsState(if (open) 180f else 0f, policy.movement(Spring.Snappy), label = "turn")
  val runs = situation.background.runs
  Group {
    ActionRow(
      StatusIcons.History, tr(S.backup_runs), "runs", sub = "${moments.past(runs.first().beganAt, now)}, ${runEnd(runs.first())}",
      trailing = { Icon(StatusIcons.ExpandMore, null, Modifier.graphicsLayer { rotationZ = turn }, tint = colors.onSurfaceVariant) },
      modifier = Modifier.semantics {
        if (open) collapse { open = false; true } else expand { open = true; true }
      },
    ) { open = !open }
    AnimatedVisibility(
      open, enter = fadeIn(policy.fade(Duration.Base)) + expandVertically(policy.movement(Spring.ChromeOut)),
      exit = fadeOut(policy.fade()) + shrinkVertically(policy.movement(Spring.ChromeOut)),
    ) {
      Column(Modifier.padding(start = 60.dp, end = 18.dp, bottom = 16.dp), Arrangement.spacedBy(10.dp)) {
        for (run in runs.take(8)) Fact(moments.past(run.beganAt, now), listOfNotNull(if (run.uploaded > 0) tr(S.backup_photos, "count" to run.uploaded) else null, runEnd(run)).joinToString(", "))
        Fact(
          tr(S.backup_android_says),
          tr(
            when (system.bucket) {
              StandbyBucket.Rare -> S.backup_bucket_rare
              StandbyBucket.Restricted -> S.backup_bucket_restricted
              else -> S.backup_bucket_normal
            },
          ),
        )
      }
    }
  }
}

@Composable
private fun runEnd(run: BackgroundRun): String = tr(
  when (run.end?.why) {
    null -> S.backup_run_going
    RunEnded.Done -> S.backup_run_finished
    RunEnded.Blocked -> S.backup_run_waiting
    RunEnded.Stopped -> S.backup_run_stopped
    RunEnded.Died, RunEnded.Failed -> S.backup_run_ended
    RunEnded.SignedOut -> S.backup_detail_signed_out
  },
)

@Composable
private fun Fact(label: String, value: String) {
  Column(Modifier.semantics(mergeDescendants = true) { }) {
    Text(label, color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
    Text(value, style = MaterialTheme.typography.bodyMedium)
  }
}

// Before it was ever set up

@Composable
private fun FirstPage(situation: Situation, actions: StatusActions) {
  LargePage(tr(S.backup), actions::back) {
    BoxWithConstraints(Modifier.fillMaxSize().testTag("case:NotSetUp")) {
      val short = maxHeight < 520.dp
      Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal))
          .padding(horizontal = 24.dp).padding(top = largePageTop() - 8.dp, bottom = largePageBottom()),
        Arrangement.Center, Alignment.CenterHorizontally,
      ) {
        if (short) {
          Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(40.dp), Alignment.CenterVertically) {
            Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
              FirstWords()
              FirstButtons(actions)
            }
            Column(Modifier.weight(1f)) { BackupPoints() }
          }
        } else {
          BackupArt(situation, Modifier.padding(bottom = 26.dp))
          FirstWords()
          Column(Modifier.widthIn(max = 440.dp)) { BackupPoints() }
          Spacer(Modifier.height(30.dp))
          FirstButtons(actions)
        }
      }
    }
  }
}

@Composable
private fun FirstWords() {
  Text(
    tr(S.backup_first_title), textAlign = TextAlign.Center,
    style = MaterialTheme.typography.headlineLarge.copy(lineBreak = LineBreak.Heading),
  )
  Text(
    tr(S.backup_first_text), Modifier.padding(top = 6.dp, bottom = 22.dp), color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center,
    style = MaterialTheme.typography.bodyLarge,
  )
}

@Composable
private fun FirstButtons(actions: StatusActions) {
  val haptics = LocalHaptics.current
  MainButton(
    tr(S.backup_choose),
    {
      haptics.play(Haptic.Tick)
      actions.remedy(Remedy.ChooseAlbums)
    },
    Modifier.widthIn(max = 440.dp).testTag("remedy:${Remedy.ChooseAlbums}"),
  )
  QuietButton(tr(S.backup_not_now), "not-now", Modifier.padding(top = 6.dp), onClick = actions::back)
}

@Composable
internal fun BackupPoints() {
  Column(verticalArrangement = Arrangement.spacedBy(18.dp)) {
    Point(Icons.Camera, tr(S.backup_point_new), tr(S.backup_point_new_text))
    Point(StatusIcons.Wifi, tr(S.backup_point_unmetered), tr(S.backup_point_unmetered_text))
    Point(StatusIcons.Phone, tr(S.backup_point_kept), tr(S.backup_point_kept_text))
  }
}

@Composable
private fun Point(icon: ImageVector, title: String, text: String) {
  val colors = MaterialTheme.colorScheme
  Row(Modifier.semantics(mergeDescendants = true) { }, verticalAlignment = Alignment.CenterVertically) {
    Box(Modifier.size(46.dp).background(colors.secondaryContainer, MaterialTheme.shapes.medium), Alignment.Center) { Icon(icon, null, Modifier.size(23.dp), tint = colors.onSecondaryContainer) }
    Column(Modifier.padding(start = 16.dp)) {
      Text(title, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.SemiBold)
      Text(text, color = colors.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)
    }
  }
}

/** The newest photos of three albums, fanned out once. */
@Composable
private fun BackupArt(situation: Situation, modifier: Modifier = Modifier) {
  val policy = LocalMotionPolicy.current
  val covers = situation.albums.orEmpty().mapNotNull { album -> album.newest?.let { Picture(it, album.newestIsVideo) } }.take(3)
  val fan = remember { Animatable(0f) }
  LaunchedEffect(Unit) { fan.animateTo(1f, policy.movement(Spring.Gentle)) }
  val card = MaterialTheme.shapes.large
  Box(modifier.size(260.dp, 190.dp).clearAndSetSemantics { }, Alignment.Center) {
    for (k in listOf(0, 2, 1)) {
      val side = k - 1
      Box(
        Modifier.graphicsLayer {
          rotationZ = side * 11f * fan.value
          translationX = side * 74.dp.toPx() * fan.value
          translationY = if (k == 1) 0f else 12.dp.toPx() * fan.value
          val scale = if (k == 1) 1f else .86f
          scaleX = scale
          scaleY = scale
          shadowElevation = 10.dp.toPx()
          shape = card
          clip = true
        }.size(124.dp, 160.dp),
        // The first album, the camera's, is in the middle.
      ) { Thumb(covers.getOrNull(listOf(1, 0, 2)[k]), Modifier.fillMaxSize()) }
    }
    val colors = MaterialTheme.colorScheme
    Box(
      Modifier.align(Alignment.BottomCenter).graphicsLayer {
        val scale = ((fan.value - .3f) / .7f).coerceIn(0f, 1.2f)
        scaleX = scale
        scaleY = scale
        shadowElevation = 8.dp.toPx()
        shape = CircleShape
        clip = true
      }.size(58.dp).background(colors.primary, CircleShape),
      Alignment.Center,
    ) { Icon(StatusIcons.CloudUpload, null, Modifier.size(28.dp), tint = colors.onPrimary) }
  }
}
