package de.opennoodle.gallery.feature.shell

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.material3.LocalContentColor
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.graphics.BlurEffect
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.platform.LocalView
import androidx.core.view.WindowCompat
import de.opennoodle.gallery.core.model.Tab
import de.opennoodle.gallery.ui.design.components.GalleryMark
import de.opennoodle.gallery.ui.design.components.GalleryMarkSide
import de.opennoodle.gallery.ui.design.components.Swirl
import de.opennoodle.gallery.ui.design.theme.OnPhoto
import kotlinx.coroutines.flow.collectLatest
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.LocalTextStyle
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
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.coerceAtLeast
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import de.opennoodle.gallery.core.api.ServerLink
import de.opennoodle.gallery.core.api.ServerState
import androidx.compose.material3.Typography
import androidx.compose.ui.draw.shadow
import de.opennoodle.gallery.ui.design.components.Notice
import de.opennoodle.gallery.ui.design.components.RoundButton
import de.opennoodle.gallery.ui.design.components.Avatar
import de.opennoodle.gallery.ui.design.components.Icons
import de.opennoodle.gallery.ui.design.components.Press
import de.opennoodle.gallery.ui.design.components.focusRing
import de.opennoodle.gallery.ui.design.components.pressed
import de.opennoodle.gallery.ui.design.shell.TabHost
import de.opennoodle.gallery.ui.design.shell.TabTitle
import de.opennoodle.gallery.ui.design.strings.LocalStrings
import de.opennoodle.gallery.ui.design.strings.S
import de.opennoodle.gallery.ui.design.strings.tr
import de.opennoodle.gallery.ui.motion.Duration
import de.opennoodle.gallery.ui.motion.Haptic
import de.opennoodle.gallery.ui.motion.LocalHaptics
import de.opennoodle.gallery.ui.motion.LocalMotionPolicy
import de.opennoodle.gallery.ui.motion.Spring
import kotlinx.coroutines.delay

/** How the app is doing, besides what its page shows. */
enum class Connection {
  Fine, Offline,

  /** Something else than this account's server answers, or the user has to allow this network. */
  NeedsAttention,
  ;

  companion object {
    /** What is not known yet is not said. */
    fun of(link: ServerLink?): Connection = when {
      link == null -> Fine
      link.state == ServerState.Unreachable -> Offline
      link.notThisServer || link.unverifiedNetwork != null -> NeedsAttention
      else -> Fine
    }
  }
}

/**
 * What backup shows on the account's picture, and in a row of the account sheet. Slice 10 provides it. [trouble]: while the
 * picture has its "!", what the sheet says first, with a button that leads to backup.
 */
class BackupSlot(val badge: BackupBadge, val sentence: String, val trouble: BackupTrouble? = null, val onOpen: () -> Unit)

/** What is wrong with backup, and what the button that leads to it says (iOS `BackupTrouble`). */
class BackupTrouble(val text: String, val action: String)

sealed interface BackupBadge {
  data object Off : BackupBadge

  /** Null [progress]: not known how far. */
  data class Working(val progress: Float?) : BackupBadge
  data object Waiting : BackupBadge
  data object Attention : BackupBadge
  data object Failing : BackupBadge
  data object Done : BackupBadge
}

/** Whom the account's picture stands for. */
class AccountMark(val name: String, val color: String, val picture: ImageBitmap?, val backup: BackupSlot?, val hasNotice: Boolean)

internal val HeaderGap = 24.dp

/** The header's own height, without the status bar. Known before it is drawn, so that pages never move for it. */
@Composable
internal fun headerHeight(): Dp {
  val type = MaterialTheme.typography
  return with(LocalDensity.current) { HeaderTop + ((type.titleStyle().fontSize.toDp() + type.lineStyle().fontSize.toDp()) * LINE).coerceAtLeast(60.dp) }
}

@Composable
internal fun topInset(): Dp = WindowInsets.safeDrawing.asPaddingValues().calculateTopPadding()

@Composable
internal fun Header(
  host: TabHost,
  name: String,
  connection: Connection,
  account: AccountMark,
  onAccount: () -> Unit,
  onReadOnly: () -> Unit,
  modifier: Modifier = Modifier,
  castingTo: String? = null,
  onCast: () -> Unit = {},
  onHome: () -> Unit = {},
  readOnly: Boolean = false,
  /** What stands in the title while the tab's first page is searched: the count (search spec O1). */
  slot: (@Composable () -> Unit)? = null,
) {
  val policy = LocalMotionPolicy.current
  val height = headerHeight()
  // On the darkened photos the title, its line and the buttons are white, in light and dark alike.
  val white by animateFloatAsState(if (host.overPhotos) 1f else 0f, policy.fade(Duration.Base), label = "white")
  LightStatusIcons(host.overPhotos && host.isShown)
  val colors = MaterialTheme.colorScheme
  val surface = colors.surface
  val ink = colors.copy(onSurface = lerp(colors.onSurface, OnPhoto.content, white), onSurfaceVariant = lerp(colors.onSurfaceVariant, OnPhoto.content.copy(alpha = .8f), white))
  MaterialTheme(ink, MaterialTheme.shapes, MaterialTheme.typography) {
    CompositionLocalProvider(LocalContentColor provides ink.onSurface) {
      Box(modifier.fillMaxWidth()) {
        Box(
          Modifier.fillMaxWidth().height(topInset() + height + 32.dp).graphicsLayer { alpha = 1 - white }
            .background(Brush.verticalGradient(0f to surface, .76f to surface, 1f to surface.copy(alpha = 0f))),
        )
        // One height whatever the tab and its title: the mark, the name, the icons and the picture never move.
        Row(
          Modifier.windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.End))
            .padding(start = 18.dp, end = 14.dp, top = HeaderTop).fillMaxWidth().height(height - HeaderTop),
          verticalAlignment = Alignment.CenterVertically,
        ) {
          if (slot != null) Box(Modifier.weight(1f).fillMaxHeight().testTag("title"), contentAlignment = Alignment.CenterStart) { slot() }
          else TitleSide(host, name, onHome, Modifier.weight(1f).fillMaxHeight())
          ConnectionMark(connection, onAccount)
          // While photos are on a television, every main bar says so and leads to it (`immich_sliver_app_bar.dart`).
          if (castingTo != null) CastMark(castingTo, onCast)
          host.actions?.invoke(this)
          // Where the account is at home, as on iOS; the other tabs have their own buttons there.
          if (host.tab == Tab.Photos || host.tab == Tab.Library) AccountButton(account, readOnly, onAccount, onReadOnly)
        }
      }
    }
  }
}

/**
 * The mark and the tab's name, or what the page says. One value goes from the mark (1) to the page's title (0): the mark swirls
 * into its centre as the title comes in, and back; a turn halfway goes back from where it stands. The first look is placed.
 */
@Composable
private fun TitleSide(host: TabHost, name: String, onHome: () -> Unit, modifier: Modifier) {
  val policy = LocalMotionPolicy.current
  val title = host.title
  val stands = title == null || host.markStands
  val current by rememberUpdatedState(stands)
  // Below 0 until the page's first frame has said what it shows.
  val reveal = remember(host) { Animatable(-1f) }
  LaunchedEffect(host) {
    withFrameNanos { }
    reveal.snapTo(if (current) 1f else 0f)
    snapshotFlow { current }.collectLatest { on -> policy.fading { reveal.animateTo(if (on) 1f else 0f, if (on) policy.swirlHome() else policy.swirl()) } }
  }
  val p = if (reveal.value < 0f) (if (stands) 1f else 0f) else reveal.value
  val mark = Swirl.mark(p)
  val reduced = policy.reduced
  val start = if (LocalLayoutDirection.current == LayoutDirection.Rtl) TransformOrigin(1f, .5f) else TransformOrigin(0f, .5f)
  Box(modifier) {
    // One thing to read, whatever rolls or swirls.
    val said = if (stands) name else listOfNotNull(title.text.ifEmpty { null }, title.line).joinToString(", ").ifEmpty { name }
    Box(
      Modifier.fillMaxSize().testTag("title").semantics(mergeDescendants = true) {
        contentDescription = said
        heading()
      },
      contentAlignment = Alignment.CenterStart,
    ) {
      if (title != null) {
        val dates = Swirl.dates(p)
        Column(
          Modifier.clearAndSetSemantics { }.graphicsLayer {
            alpha = dates
            if (!reduced) {
              scaleX = .94f + .06f * dates
              scaleY = scaleX
              transformOrigin = start
              val blur = (1 - dates) * 4.dp.toPx()
              renderEffect = if (blur > .5f) BlurEffect(blur, blur) else null
            }
          },
        ) {
          Rolling(title.text, title, MaterialTheme.typography.titleStyle(), MaterialTheme.colorScheme.onSurface)
          title.line?.let { Rolling(it, title, MaterialTheme.typography.lineStyle(), MaterialTheme.colorScheme.onSurfaceVariant) }
        }
      }
      if (mark > 0f) {
        val named = Swirl.name(p)
        val type = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold)
        BasicText(
          name, Modifier.padding(start = NAME_START).testTag("title-name").clearAndSetSemantics { }.graphicsLayer {
            alpha = named
            if (!reduced) {
              scaleX = .94f + .06f * named
              scaleY = scaleX
              transformOrigin = start
              val blur = (1 - named) * 4.dp.toPx()
              renderEffect = if (blur > .5f) BlurEffect(blur, blur) else null
            }
          },
          style = LocalTextStyle.current.merge(type).merge(TextStyle(color = MaterialTheme.colorScheme.onSurface)),
          maxLines = 1, overflow = TextOverflow.Ellipsis, autoSize = TextAutoSize.StepBased(type.fontSize * .7f, type.fontSize, 1.sp),
        )
      }
    }
    if (mark > 0f) HomeMark(mark, !reduced, onHome, Modifier.align(Alignment.CenterStart))
  }
}

/** The mark leads to the Library; on the Library it is the Library tapped again. */
@Composable
private fun HomeMark(shown: Float, turns: Boolean, onHome: () -> Unit, modifier: Modifier) {
  val source = remember { MutableInteractionSource() }
  val label = tr(S.library)
  // 4 dp in from where the title starts, as on iOS, in a target of 48.
  Box(
    modifier.offset(x = -(MARK_TARGET - GalleryMarkSide) / 2 + 4.dp).size(MARK_TARGET).testTag("home-mark")
      .clickable(source, null, role = Role.Button, onClick = onHome).semantics { contentDescription = label }
      .focusRing(source, CircleShape).pressed(source, Press.Control),
    Alignment.Center,
  ) { GalleryMark(Modifier.size(GalleryMarkSide).testTag("home-mark-picture"), shown, turns) }
}

private val MARK_TARGET = 48.dp

/** Where the tab's name starts: beside the mark, 10 dp from it. */
private val NAME_START = 4.dp + GalleryMarkSide + 10.dp

/** The status bar's icons light while photos lie under them, and as they were after. */
@Composable
private fun LightStatusIcons(on: Boolean) {
  if (!on) return
  val view = LocalView.current
  DisposableEffect(view) {
    val window = view.context.activity()?.window ?: return@DisposableEffect onDispose { }
    val bars = WindowCompat.getInsetsController(window, view)
    val was = bars.isAppearanceLightStatusBars
    bars.isAppearanceLightStatusBars = false
    onDispose { bars.isAppearanceLightStatusBars = was }
  }
}

private tailrec fun Context.activity(): Activity? = when (this) {
  is Activity -> this
  is ContextWrapper -> baseContext.activity()
  else -> null
}

/** One line, as large as it may be and fits. It rolls the way its order goes, and only when the words change. */
@Composable
private fun Rolling(text: String, title: TabTitle, style: TextStyle, color: Color) {
  val size = style.fontSize
  val policy = LocalMotionPolicy.current
  // Words of the app's language read its way, dates in another one theirs.
  val direction = if (LocalStrings.current.locale.isRightToLeft) TextDirection.ContentOrRtl else TextDirection.ContentOrLtr
  // The page's side, whichever way the words read: a name that is not translated stands there too.
  val align = if (LocalLayoutDirection.current == LayoutDirection.Rtl) TextAlign.Right else TextAlign.Left
  AnimatedContent(
    title.copy(text = text),
    contentKey = { it.text to it.kind },
    transitionSpec = {
      val up = targetState.order <= initialState.order
      val rolls = !policy.reduced && targetState.kind == initialState.kind
      val enter = fadeIn(policy.fade())
      val exit = fadeOut(policy.fade())
      if (!rolls) {
        enter togetherWith exit using SizeTransform(clip = true) { _, _ -> snap() }
      } else {
        (slideInVertically(policy.movement<IntOffset>(Spring.Snappy)) { if (up) it else -it } + enter) togetherWith
          (slideOutVertically(policy.movement<IntOffset>(Spring.Snappy)) { if (up) -it else it } + exit) using SizeTransform(clip = true) { _, _ -> snap() }
      }
    },
    label = "title",
  ) {
    BasicText(
      it.text.ifEmpty { " " }, Modifier.fillMaxWidth(),
      style = LocalTextStyle.current.merge(style).merge(TextStyle(color = color, lineHeight = LINE.em, textDirection = direction, textAlign = align)),
      maxLines = 1, overflow = TextOverflow.Ellipsis, autoSize = TextAutoSize.StepBased(size * .5f, size, 1.sp),
    )
  }
}

/** One quiet mark: no toast, no dialog, and nothing when it is over (4.12). */
@Composable
private fun ConnectionMark(connection: Connection, onAccount: () -> Unit) {
  val policy = LocalMotionPolicy.current
  AnimatedVisibility(connection == Connection.Offline, enter = fadeIn(policy.fade(Duration.Base)), exit = fadeOut(policy.fade(Duration.Base))) {
    Row(Modifier.padding(end = 10.dp).testTag("offline").semantics(mergeDescendants = true) { }, verticalAlignment = Alignment.CenterVertically) {
      Icon(Icons.CloudOff, null, Modifier.size(16.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
      Text(
        tr(S.offline), Modifier.padding(start = 5.dp).widthIn(max = 120.dp), color = MaterialTheme.colorScheme.onSurfaceVariant,
        style = MaterialTheme.typography.labelLarge, maxLines = 1, overflow = TextOverflow.Ellipsis,
      )
    }
  }
  AnimatedVisibility(connection == Connection.NeedsAttention, enter = fadeIn(policy.fade(Duration.Base)), exit = fadeOut(policy.fade(Duration.Base))) {
    val source = remember { MutableInteractionSource() }
    val label = tr(S.connect_needs_attention)
    Box(
      Modifier.size(48.dp).testTag("attention").combinedClickable(source, null, role = Role.Button, onClick = onAccount)
        .semantics { contentDescription = label }.focusRing(source, CircleShape).pressed(source, Press.Control),
      Alignment.Center,
    ) { Icon(Icons.Warning, null, Modifier.size(22.dp), tint = MaterialTheme.colorScheme.error) }
  }
}

@Composable
private fun AccountButton(account: AccountMark, readOnly: Boolean, onAccount: () -> Unit, onReadOnly: () -> Unit) {
  val haptics = LocalHaptics.current
  val source = remember { MutableInteractionSource() }
  val label = tr(S.logged_in_as, "user" to account.name)
  val state = listOfNotNull(account.backup?.sentence, if (account.hasNotice) tr(S.new_version_available) else null).joinToString(". ")
  Box(
    Modifier.size(48.dp).testTag("account").combinedClickable(
      source, null, role = Role.Button, onLongClickLabel = tr(S.advanced_settings_readonly_mode_title),
      onLongClick = {
        haptics.play(Haptic.LongPress)
        onReadOnly()
      },
      onClick = onAccount,
    ).semantics {
      contentDescription = label
      if (state.isNotEmpty()) stateDescription = state
    }.focusRing(source, CircleShape).pressed(source, Press.Control),
    Alignment.Center,
  ) { BackupMark(account.backup?.badge, readOnly) { Avatar(account.name, account.color, account.picture, 40.dp, muted = readOnly) } }
}

/**
 * The picture, with a ring while backup works and a sign when it has something to say: off, waiting, attention (failing too:
 * what fails needs looking at), done (a check). In view-only mode the picture is grey and the sign an eye (iOS `AvatarButton`).
 */
@Composable
private fun BackupMark(badge: BackupBadge?, readOnly: Boolean, content: @Composable () -> Unit) {
  val policy = LocalMotionPolicy.current
  val colors = MaterialTheme.colorScheme
  val working = (badge as? BackupBadge.Working)?.takeIf { !readOnly }
  val ring by animateFloatAsState(if (working != null) 1f else 0f, policy.movement(Spring.Snappy), label = "ring")
  val sign = when {
    readOnly -> Icons.Show
    else -> when (badge) {
      null, is BackupBadge.Working -> null
      BackupBadge.Attention, BackupBadge.Failing -> Icons.Important
      BackupBadge.Off -> Icons.CloudOff
      BackupBadge.Waiting -> Icons.Clock
      BackupBadge.Done -> Icons.Check
    }
  }
  Box(Modifier.size(48.dp), Alignment.Center) {
    Box(Modifier.graphicsLayer {
      scaleX = 1 - .12f * ring
      scaleY = 1 - .12f * ring
    }) { content() }
    if (ring > 0f) Canvas(Modifier.size(44.dp)) {
      val stroke = 2.5.dp.toPx()
      val shown = ring.coerceIn(0f, 1f)
      drawCircle(colors.surfaceContainerHighest, size.width / 2 - stroke / 2, style = Stroke(stroke), alpha = shown)
      drawArc(
        colors.primary, -90f, 360 * (working?.progress ?: .25f).coerceIn(0f, 1f), false, Offset(stroke / 2, stroke / 2),
        Size(size.width - stroke, size.height - stroke), style = Stroke(stroke, cap = StrokeCap.Round), alpha = shown,
      )
    }
    if (sign != null) {
      val bad = !readOnly && (badge == BackupBadge.Failing || badge == BackupBadge.Attention)
      val named = if (readOnly) "read-only" else if (bad) "attention" else badge.toString()
      Box(
        Modifier.align(Alignment.BottomEnd).testTag("account-sign:$named").size(18.dp).background(colors.surface, CircleShape).padding(1.5.dp)
          .background(if (bad) colors.error else colors.surfaceContainerHighest, CircleShape),
        Alignment.Center,
      ) { Icon(sign, null, Modifier.size(11.dp), tint = if (bad) colors.onError else colors.onSurfaceVariant) }
    }
  }
}

/** Fades in once a sync has lasted a moment, at the very top, and moves nothing (6.3). */
@Composable
internal fun SyncLine(syncing: Boolean, modifier: Modifier = Modifier) {
  val policy = LocalMotionPolicy.current
  var late by remember { mutableStateOf(false) }
  LaunchedEffect(syncing) {
    late = false
    if (syncing) {
      delay(Duration.Slow.millis.toLong())
      late = true
    }
  }
  val label = tr(S.sync)
  AnimatedVisibility(syncing && late, modifier, enter = fadeIn(policy.fade(Duration.Base)), exit = fadeOut(policy.fade(Duration.Slow))) {
    // Material makes a progress bar larger for screen readers; this one lies over the page and takes no room.
    Box(Modifier.fillMaxWidth().height(2.dp).testTag("sync-line").semantics(mergeDescendants = true) { contentDescription = label }) {
      LinearProgressIndicator(Modifier.fillMaxWidth().height(2.dp), trackColor = Color.Transparent, gapSize = 0.dp)
    }
  }
}

/** Says that the mode is on and how to leave it, and for a moment that it is off again. */
@Composable
internal fun ReadOnlyBanner(readOnly: Boolean, modifier: Modifier = Modifier) {
  val policy = LocalMotionPolicy.current
  var was by remember { mutableStateOf(readOnly) }
  var left by remember { mutableStateOf(false) }
  LaunchedEffect(readOnly) {
    if (was && !readOnly) {
      left = true
      was = false
      delay(STAYS)
    }
    was = readOnly
    left = false
  }
  var said by remember { mutableStateOf("") }
  val on = tr(S.profile_drawer_readonly_mode)
  val off = tr(S.readonly_mode_disabled)
  if (readOnly) said = on else if (left) said = off
  AnimatedVisibility(
    readOnly || left, modifier,
    enter = fadeIn(policy.fade()) + slideInVertically(policy.movement(Spring.ChromeIn)) { -it },
    exit = fadeOut(policy.fade()) + slideOutVertically(policy.movement(Spring.ChromeOut)) { -it },
  ) {
    // The banner of the design language, lifted over the page it floats on.
    Notice(said, Modifier.padding(horizontal = 20.dp).widthIn(max = 420.dp).shadow(4.dp, MaterialTheme.shapes.medium).testTag("read-only"), warning = false)
  }
}

private val HeaderTop = 8.dp
/** The tab's title and its line: the large title's type, a step larger, and a title's. */
private fun Typography.titleStyle() = headlineLarge
private fun Typography.lineStyle() = titleMedium.copy(fontWeight = FontWeight.Medium)
private const val LINE = 1.2f
private const val STAYS = 2_000L

@Composable
private fun CastMark(receiver: String, onCast: () -> Unit) {
  val label = tr(S.casting_to, "name" to de.opennoodle.gallery.core.model.ServerText.line(receiver))
  RoundButton(Icons.CastConnected, label, "header-cast", tint = MaterialTheme.colorScheme.primary, onClick = onCast)
}
