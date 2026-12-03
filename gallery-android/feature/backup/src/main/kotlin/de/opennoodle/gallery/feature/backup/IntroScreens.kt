package de.opennoodle.gallery.feature.backup

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.dp
import de.opennoodle.gallery.core.api.AlbumSelection
import de.opennoodle.gallery.core.api.DeviceAccess
import de.opennoodle.gallery.core.api.DeviceAlbum
import de.opennoodle.gallery.core.api.DeviceAlbumId
import de.opennoodle.gallery.core.api.MediaAccess
import de.opennoodle.gallery.ui.design.components.AnswerCard
import de.opennoodle.gallery.ui.design.components.Appearing
import de.opennoodle.gallery.ui.design.components.Icons
import de.opennoodle.gallery.ui.design.components.MainButton
import de.opennoodle.gallery.ui.design.components.QuietButton
import de.opennoodle.gallery.ui.design.components.RoundButton
import de.opennoodle.gallery.ui.design.components.SecondButton
import de.opennoodle.gallery.ui.design.components.StatusIcons
import de.opennoodle.gallery.ui.design.components.StepArt
import de.opennoodle.gallery.ui.design.components.StepColumn
import de.opennoodle.gallery.ui.design.components.StepSlide
import de.opennoodle.gallery.ui.design.components.StepTitle
import de.opennoodle.gallery.ui.design.shell.BackLayer
import de.opennoodle.gallery.ui.design.shell.OnBack
import de.opennoodle.gallery.ui.design.strings.S
import de.opennoodle.gallery.ui.design.strings.tr
import de.opennoodle.gallery.ui.motion.Duration
import de.opennoodle.gallery.ui.motion.Haptic
import de.opennoodle.gallery.ui.motion.LocalHaptics
import de.opennoodle.gallery.ui.motion.LocalMotionPolicy

/** What the first run asks for, one after the other. */
enum class IntroStep { Photos, Notifications, Location, Albums }

/** The steps that are left for a phone that already allows some of it. */
fun introSteps(access: DeviceAccess, notifications: Boolean): List<IntroStep> = listOfNotNull(
  IntroStep.Photos.takeIf { access.media != MediaAccess.Full }, IntroStep.Notifications.takeIf { !notifications }, IntroStep.Location.takeIf { !access.originals }, IntroStep.Albums,
)

/**
 * The step after [step]. Without any photos there is nothing to ask about backing them up. What Android granted together with
 * something else is not asked for again.
 */
fun nextStep(step: IntroStep, access: DeviceAccess, notifications: Boolean): IntroStep? {
  if (step == IntroStep.Photos && access.media == MediaAccess.None) return null
  return IntroStep.entries.drop(step.ordinal + 1).firstOrNull { next ->
    when (next) {
      IntroStep.Photos -> false
      IntroStep.Notifications -> !notifications
      IntroStep.Location -> !access.originals
      IntroStep.Albums -> true
    }
  }
}

/** The albums as the first run suggests them: the camera, as long as nobody has chosen any. */
fun suggestion(albums: List<DeviceAlbum>): Map<DeviceAlbumId, AlbumSelection> =
  if (albums.any { it.selection != AlbumSelection.None }) emptyMap() else albums.filter { it.isCamera }.associate { it.id to AlbumSelection.Selected }

/** [asked]: Android was asked for photos in this run. [arriving] is how far the first sync is, null when it is done. */
data class IntroState(
  val access: DeviceAccess, val notifications: Boolean, val albums: List<DeviceAlbum>?, val asked: Boolean, val arriving: Boolean = false,
)

interface IntroActions : AlbumActions {
  /** Each asks Android; [then] is called when it was answered. */
  fun askPhotos()
  fun askNotifications(then: () -> Unit)
  fun askLocation(then: () -> Unit)
  fun suggest()
  fun finish(backup: Boolean)
}

@Composable
fun IntroScreen(state: IntroState, actions: IntroActions, modifier: Modifier = Modifier) {
  val haptics = LocalHaptics.current
  var step by rememberSaveable { mutableStateOf(introSteps(state.access, state.notifications).first()) }
  fun advance() {
    val next = nextStep(step, state.access, state.notifications)
    if (next == null) actions.finish(false) else step = next
  }
  // Also when the answer was given in Android's settings.
  LaunchedEffect(step, state.access.media) { if (step == IntroStep.Photos && state.access.media == MediaAccess.Full) advance() }
  val before = IntroStep.entries.take(step.ordinal).lastOrNull { it in introSteps(state.access, state.notifications) }
  OnBack(BackLayer.Page, before != null) { before?.let { step = it } }
  Surface(modifier.fillMaxSize().testTag("intro:$step"), color = MaterialTheme.colorScheme.surface) { Box(Modifier.fillMaxSize()) {
    StepSlide(step, { it.ordinal }) { shown ->
      when (shown) {
        IntroStep.Photos -> StepColumn(0.dp) { Photos(state, actions) { advance() } }
        IntroStep.Notifications -> StepColumn(0.dp) {
          Ask(StatusIcons.NotificationsActive, tr(S.backup_intro_notifications), tr(S.backup_intro_notifications_text), tr(S.backup_allow_notifications), { actions.askNotifications { advance() } }) { advance() }
        }
        IntroStep.Location -> StepColumn(0.dp) {
          Ask(StatusIcons.Place, tr(S.backup_intro_location), tr(S.backup_intro_location_text), tr(S.backup_allow_location), { actions.askLocation { advance() } }) { advance() }
        }
        IntroStep.Albums -> {
          LaunchedEffect(state.albums != null) { if (state.albums != null) actions.suggest() }
          AlbumsStep(
            AlbumsState(state.albums, turnsOn = true, onlyPicked = state.access.media == MediaAccess.Partial),
            object : AlbumActions by actions {
              override fun done() = actions.finish(true)
            },
          ) { actions.finish(false) }
        }
      }
    }
    if (before != null) Box(Modifier.windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal)).padding(start = 6.dp, top = 4.dp)) {
      RoundButton(Icons.Back, tr(S.back), "back", Modifier.background(MaterialTheme.colorScheme.surface.copy(alpha = .72f), CircleShape)) {
        haptics.play(Haptic.Tick)
        step = before
      }
    }
    Arriving(state.arriving, Modifier.align(Alignment.TopCenter))
  } }
}

/** Nothing waits for this; it only tells that the library is already on its way. */
@Composable
private fun Arriving(arriving: Boolean, modifier: Modifier) {
  val policy = LocalMotionPolicy.current
  val colors = MaterialTheme.colorScheme
  val shown by animateFloatAsState(if (arriving) 1f else 0f, policy.fade(Duration.Slow), label = "arriving")
  if (shown == 0f) return
  Column(
    modifier.windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top)).padding(top = 18.dp).graphicsLayer { alpha = shown }.clearAndSetSemantics { },
    horizontalAlignment = Alignment.CenterHorizontally,
  ) {
    Canvas(Modifier.size(120.dp, 4.dp)) {
      val radius = CornerRadius(size.height / 2)
      drawRoundRect(colors.surfaceContainerHighest, size = size, cornerRadius = radius)
      drawRoundRect(colors.primary, size = Size(size.width * .3f, size.height), cornerRadius = radius)
    }
    Text(tr(S.backup_intro_arriving), Modifier.padding(top = 6.dp), color = colors.onSurfaceVariant, fontSize = with(LocalDensity.current) { 12.dp.toSp() })
  }
}

@Composable
private fun Ask(icon: ImageVector, title: String, text: String, button: String, onAsk: () -> Unit, onLater: () -> Unit) {
  StepArt(icon)
  StepTitle(title, text)
  MainButton(button, onAsk, Modifier.testTag("allow"))
  QuietButton(tr(S.backup_not_now), "not-now", Modifier.padding(top = 6.dp).fillMaxWidth(), onClick = onLater)
}

@Composable
private fun Photos(state: IntroState, actions: IntroActions, onGoOn: () -> Unit) {
  val media = state.access.media
  val some = media == MediaAccess.Partial
  val none = media == MediaAccess.None && state.asked
  StepArt(if (none) Icons.Hide else StatusIcons.PhotoLibrary)
  StepTitle(tr(S.backup_intro_photos), tr(S.backup_intro_photos_text))
  Appearing(if (some) tr(S.backup_intro_picked, "count" to state.albums.orEmpty().sumOf { it.count }) to tr(S.backup_intro_picked_text) else null) { (title, text) ->
    AnswerCard(StatusIcons.PhotoLibrary, color(Tone.Warn), title, text, Modifier.padding(bottom = 12.dp).testTag("picked"))
  }
  Appearing(if (none) tr(S.backup_intro_none) to tr(S.backup_intro_none_text) else null) { (title, text) ->
    AnswerCard(Icons.Hide, color(Tone.Warn), title, text, Modifier.padding(bottom = 12.dp).testTag("none"))
  }
  MainButton(tr(if (some) S.backup_allow_all_photos else if (none) S.backup_ask_again else S.backup_intro_choose_access), actions::askPhotos, Modifier.testTag("allow"))
  if (some || none) {
    Spacer(Modifier.height(10.dp))
    SecondButton(tr(if (some) S.backup_intro_go_on else S.backup_intro_go_without), onGoOn, Modifier.testTag("go-on"))
  } else {
    QuietButton(tr(S.backup_not_now), "not-now", Modifier.padding(top = 6.dp).fillMaxWidth(), onClick = onGoOn)
  }
}
