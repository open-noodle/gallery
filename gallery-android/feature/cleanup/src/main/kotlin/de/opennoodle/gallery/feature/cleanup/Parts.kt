package de.opennoodle.gallery.feature.cleanup

import android.text.format.DateFormat
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.ReadOnlyComposable
import de.opennoodle.gallery.core.model.isServerAway
import de.opennoodle.gallery.core.rest.cleanup.Mark
import de.opennoodle.gallery.ui.design.components.EmptyState
import de.opennoodle.gallery.ui.design.components.LargePage
import de.opennoodle.gallery.ui.design.components.QuietButton
import de.opennoodle.gallery.ui.design.components.ToastHost
import de.opennoodle.gallery.ui.design.components.largePageTop
import de.opennoodle.gallery.ui.design.theme.good
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.Stable
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.addPathNodes
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import de.opennoodle.gallery.core.api.CleanupFilterChoice
import de.opennoodle.gallery.core.api.CleanupSettings
import de.opennoodle.gallery.core.model.AppError
import de.opennoodle.gallery.core.model.ServerText
import de.opennoodle.gallery.core.rest.cleanup.BlurReason
import de.opennoodle.gallery.core.rest.cleanup.CleanupFilters
import de.opennoodle.gallery.core.rest.cleanup.CleanupPhoto
import de.opennoodle.gallery.core.rest.cleanup.CleanupQueue
import de.opennoodle.gallery.core.rest.cleanup.HogType
import de.opennoodle.gallery.core.rest.cleanup.Strictness
import de.opennoodle.gallery.core.rest.cleanup.toMonthDay
import de.opennoodle.gallery.ui.design.components.Icons
import de.opennoodle.gallery.ui.design.strings.LocalStrings
import de.opennoodle.gallery.ui.design.strings.S
import de.opennoodle.gallery.ui.design.strings.StringKey
import de.opennoodle.gallery.ui.design.strings.tr
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale

/** Pictures of cleanup photos, which may not have been synced here: named by their id alone. The app makes them of its images. */
@Stable
interface CleanupPictures {
  /** A small one, for a cell or a card until its preview is there. */
  suspend fun cell(photo: CleanupPhoto, side: Int): ImageBitmap?

  suspend fun preview(photo: CleanupPhoto, side: Int): ImageBitmap?

  /** At once, never a fetch: what the photo looks like from far away. */
  fun hash(photo: CleanupPhoto): ImageBitmap?

  /** One kept in memory: a card never waits for a decode it already had. */
  fun known(photo: CleanupPhoto): ImageBitmap? = null

  /** A video to play on its card, as the viewer plays it; null where there is nothing to play now. */
  suspend fun video(photo: CleanupPhoto): CardClip? = null

  companion object {
    /** Nothing ever comes: placeholders. */
    val None = object : CleanupPictures {
      override suspend fun cell(photo: CleanupPhoto, side: Int): ImageBitmap? = null
      override suspend fun preview(photo: CleanupPhoto, side: Int): ImageBitmap? = null
      override fun hash(photo: CleanupPhoto): ImageBitmap? = null
    }
  }
}

/** A photo: its preview where [large], else its small picture; its far look until then, never a blank. */
@Composable
internal fun Photo(photo: CleanupPhoto, pictures: CleanupPictures, modifier: Modifier = Modifier, large: Boolean = false, fit: ContentScale = ContentScale.Crop) {
  val hash = remember(photo.id) { pictures.hash(photo) }
  // Another photo starts over: it never wears the picture of the one before.
  val picture by key(photo.id) {
    produceState(pictures.known(photo), large) {
      if (value == null) value = pictures.cell(photo, CELL)
      if (large) pictures.preview(photo, PREVIEW)?.let { value = it }
    }
  }
  Box(modifier.background(MaterialTheme.colorScheme.surfaceContainerHighest)) {
    val shown = picture ?: hash
    if (shown != null) Image(shown, null, Modifier.fillMaxSize(), contentScale = fit)
  }
}

internal const val CELL = 256
internal const val PREVIEW = 1440

/** Material's, as `Icons` of ui:design has the shared ones. */
internal object CleanupIcons {
  val Broom = icon("M19.36 2.72 20.78 4.14 15.06 9.85C16.13 11.39 16.28 13.24 15.38 14.44L9.06 8.12C10.26 7.22 12.11 7.37 13.65 8.44zM5.93 17.57C3.92 15.56 2.69 13.16 2.35 10.92L7.23 8.83 14.67 16.27 12.58 21.15C10.34 20.81 7.94 19.58 5.93 17.57z")
  val Keep = icon("M9 16.17 4.83 12l-1.42 1.41L9 19 21 7l-1.41-1.41z")
  val Favorite = icon("m12 21.35-1.45-1.32C5.4 15.36 2 12.28 2 8.5 2 5.42 4.42 3 7.5 3c1.74 0 3.41.81 4.5 2.09C13.09 3.81 14.76 3 16.5 3 19.58 3 22 5.42 22 8.5c0 3.78-3.4 6.86-8.55 11.54z")
  val Trash = icon("M6 19c0 1.1.9 2 2 2h8c1.1 0 2-.9 2-2V7H6zM19 4h-3.5l-1-1h-5l-1 1H5v2h14z")
  val Undo = icon("M12.5 8c-2.65 0-5.05.99-6.9 2.6L2 7v9h9l-3.62-3.62c1.39-1.16 3.16-1.88 5.12-1.88 3.54 0 6.55 2.31 7.6 5.5l2.37-.78C21.08 11.03 17.15 8 12.5 8")
  val Grid = icon("M3 3v8h8V3zm6 6H5V5h4zm-6 4v8h8v-8zm6 6H5v-4h4zm4-16v8h8V3zm6 6h-4V5h4zm-6 4v8h8v-8zm6 6h-4v-4h4z")
  val Cards = icon("M4 6H2v14c0 1.1.9 2 2 2h14v-2H4zm16-4H8c-1.1 0-2 .9-2 2v12c0 1.1.9 2 2 2h12c1.1 0 2-.9 2-2V4c0-1.1-.9-2-2-2m0 14H8V4h12z")
  val More = icon("M12 8c1.1 0 2-.9 2-2s-.9-2-2-2-2 .9-2 2 .9 2 2 2m0 2c-1.1 0-2 .9-2 2s.9 2 2 2 2-.9 2-2-.9-2-2-2m0 6c-1.1 0-2 .9-2 2s.9 2 2 2 2-.9 2-2-.9-2-2-2")
  val Info = icon("M11 7h2v2h-2zm0 4h2v6h-2zm1-9C6.48 2 2 6.48 2 12s4.48 10 10 10 10-4.48 10-10S17.52 2 12 2m0 18c-4.41 0-8-3.59-8-8s3.59-8 8-8 8 3.59 8 8-3.59 8-8 8")
  val Open = icon("M19 19H5V5h7V3H5c-1.11 0-2 .9-2 2v14c0 1.1.89 2 2 2h14c1.1 0 2-.9 2-2v-7h-2zM14 3v2h3.59l-9.83 9.83 1.41 1.41L19 6.41V10h2V3z")
  val Stack = icon("M4 18h16v-2H4zm0-5h16v-2H4zm0-7v2h16V6z")
  val Blurry = icon("M6 13c-.55 0-1 .45-1 1s.45 1 1 1 1-.45 1-1-.45-1-1-1m0 4c-.55 0-1 .45-1 1s.45 1 1 1 1-.45 1-1-.45-1-1-1m0-8c-.55 0-1 .45-1 1s.45 1 1 1 1-.45 1-1-.45-1-1-1m4 4.5c.83 0 1.5-.67 1.5-1.5s-.67-1.5-1.5-1.5-1.5.67-1.5 1.5.67 1.5 1.5 1.5m4 3.5c-.55 0-1 .45-1 1s.45 1 1 1 1-.45 1-1-.45-1-1-1m0-4c-.83 0-1.5.67-1.5 1.5s.67 1.5 1.5 1.5 1.5-.67 1.5-1.5-.67-1.5-1.5-1.5m4 4c-.55 0-1 .45-1 1s.45 1 1 1 1-.45 1-1-.45-1-1-1M10 7c.55 0 1-.45 1-1s-.45-1-1-1-1 .45-1 1 .45 1 1 1m4 0c.55 0 1-.45 1-1s-.45-1-1-1-1 .45-1 1 .45 1 1 1m4 2c-.55 0-1 .45-1 1s.45 1 1 1 1-.45 1-1-.45-1-1-1")
  val Screenshot = icon("M17 1.01 7 1c-1.1 0-2 .9-2 2v18c0 1.1.9 2 2 2h10c1.1 0 2-.9 2-2V3c0-1.1-.9-1.99-2-1.99M17 19H7V5h10zM9 7H7v4h2V9h2V7zm6 10h2v-4h-2v2h-2v2z")
  val Storage = icon("M2 20h20v-4H2zm2-3h2v2H4zM2 4v4h20V4zm4 3H4V5h2zm-4 7h20v-4H2zm2-3h2v2H4z")
  val Burst = icon("M22 16V4c0-1.1-.9-2-2-2H8c-1.1 0-2 .9-2 2v12c0 1.1.9 2 2 2h12c1.1 0 2-.9 2-2m-11-4 2.03 2.71L16 11l4 5H8zM2 6v14c0 1.1.9 2 2 2h14v-2H4V6z")
  val Duplicate = icon("M16 1H4c-1.1 0-2 .9-2 2v14h2V3h12zm3 4H8c-1.1 0-2 .9-2 2v14c0 1.1.9 2 2 2h11c1.1 0 2-.9 2-2V7c0-1.1-.9-2-2-2m0 16H8V7h11z")
  val Calendar = icon("M19 4h-1V2h-2v2H8V2H6v2H5c-1.11 0-1.99.9-1.99 2L3 20a2 2 0 0 0 2 2h14c1.1 0 2-.9 2-2V6c0-1.1-.9-2-2-2m0 16H5V10h14zM9 14H7v-2h2zm4 0h-2v-2h2zm4 0h-2v-2h2zm-8 4H7v-2h2zm4 0h-2v-2h2zm4 0h-2v-2h2z")
  val Play = icon("M8 5v14l11-7z")
  val Pause = icon("M6 19h4V5H6zm8-14v14h4V5z")
  val Warning = icon("M1 21h22L12 2zm12-3h-2v-2h2zm0-4h-2v-4h2z")
  val Tune = icon("M3 17v2h6v-2zM3 5v2h10V5zm10 16v-2h8v-2h-8v-2h-2v6zM7 9v2H3v2h4v2h2V9zm14 4v-2H11v2zm-6-4h2V7h4V5h-4V3h-2z")
  val Skip = icon("M6 18l8.5-6L6 6zM16 6v12h2V6z")
  val Previous = icon("M15.41 7.41 14 6l-6 6 6 6 1.41-1.41L10.83 12z")

  private fun icon(path: String): ImageVector = ImageVector.Builder(defaultWidth = 24.dp, defaultHeight = 24.dp, viewportWidth = 24f, viewportHeight = 24f)
    .addPath(addPathNodes(path), fill = SolidColor(Color.Black)).build()
}

/** "1.2 GiB", in binary units as the web and Flutter say them. */
internal fun bytes(count: Long, locale: Locale): String {
  if (count < 1024) return "$count B"
  val units = listOf("KiB", "MiB", "GiB", "TiB")
  var value = count / 1024.0
  var unit = 0
  while (value >= 1024 && unit < units.lastIndex) {
    value /= 1024
    unit++
  }
  return String.format(locale, if (value < 10) "%.1f %s" else "%.0f %s", value, units[unit])
}

@Composable
internal fun bytes(count: Long): String = bytes(count, LocalStrings.current.locale.locale)

/** "15 Aug" of a month-day, as the locale writes a day and a month. */
internal fun dayName(monthDay: Int, locale: Locale, long: Boolean = false): String {
  val md = toMonthDay(monthDay)
  val pattern = DateFormat.getBestDateTimePattern(locale, if (long) "dMMMM" else "dMMM")
  return DateTimeFormatter.ofPattern(pattern, locale).format(LocalDate.of(2024, md.month, md.dayOfMonth))
}

@Composable
internal fun dayName(monthDay: Int, long: Boolean = false): String = dayName(monthDay, LocalStrings.current.locale.locale, long)

internal fun monthName(month: Int, locale: Locale): String =
  DateTimeFormatter.ofPattern(DateFormat.getBestDateTimePattern(locale, "LLLL"), locale).format(LocalDate.of(2024, month, 1))

/** The wall-clock time a cleanup photo was taken, as the server writes it. */
internal fun takenAt(photo: CleanupPhoto): LocalDateTime? = try {
  LocalDateTime.parse(photo.localDateTime.removeSuffix("Z").substringBefore('+'))
} catch (_: Exception) {
  null
}

@Composable
internal fun takenLine(photo: CleanupPhoto): String {
  val at = takenAt(photo) ?: return ""
  val locale = LocalStrings.current.locale.locale
  return DateTimeFormatter.ofPattern(DateFormat.getBestDateTimePattern(locale, "yMMMdjmm"), locale).format(at)
}

internal fun CleanupQueue.nameKey(): StringKey = when (this) {
  CleanupQueue.Rewind -> S.cleanup_rewind
  CleanupQueue.SpaceHogs -> S.cleanup_queue_space_hogs
  CleanupQueue.Bursts -> S.cleanup_queue_bursts
  CleanupQueue.Screenshots -> S.cleanup_queue_screenshots
  CleanupQueue.Blurry -> S.cleanup_queue_blurry
  CleanupQueue.Duplicates -> S.cleanup_queue_duplicates
}

internal fun CleanupQueue.icon(): ImageVector = when (this) {
  CleanupQueue.Rewind -> CleanupIcons.Calendar
  CleanupQueue.SpaceHogs -> CleanupIcons.Storage
  CleanupQueue.Bursts -> CleanupIcons.Burst
  CleanupQueue.Screenshots -> CleanupIcons.Screenshot
  CleanupQueue.Blurry -> CleanupIcons.Blurry
  CleanupQueue.Duplicates -> CleanupIcons.Duplicate
}

internal fun BlurReason.key(): StringKey = when (this) {
  BlurReason.All, BlurReason.Blurry -> S.cleanup_reason_blurry
  BlurReason.Dark -> S.cleanup_reason_dark
  BlurReason.Bright -> S.cleanup_reason_bright
}

/** What is kept on the phone, as the server's words for them. */
fun CleanupSettings.filtersOf(queue: CleanupQueue): CleanupFilters? {
  val choice = when (queue) {
    CleanupQueue.Blurry -> blurry
    CleanupQueue.SpaceHogs -> spaceHogs
    else -> return null
  }
  val defaults = CleanupFilters()
  return CleanupFilters(
    Strictness.of(choice.strictness) ?: defaults.strictness, BlurReason.of(choice.reason) ?: defaults.reason, choice.hideFaces,
    HogType.of(choice.type) ?: defaults.type, choice.minSize.takeIf { it >= 0 } ?: defaults.minSize,
  )
}

fun CleanupSettings.withFilters(queue: CleanupQueue, filters: CleanupFilters): CleanupSettings {
  val choice = CleanupFilterChoice(filters.strictness.wire, filters.reason.wire, filters.hideFaces, filters.type.wire, filters.minSize)
  return when (queue) {
    CleanupQueue.Blurry -> copy(blurry = choice)
    CleanupQueue.SpaceHogs -> copy(spaceHogs = choice)
    else -> this
  }
}


/**
 * Every cleanup page: the large title with back and what can be done, [line] under it, and the page's toasts. [content] starts below the
 * title and keeps clear of the bars.
 */
@Composable
internal fun CleanupPage(
  title: String, onBack: () -> Unit, host: SnackbarHostState, line: String? = null, actions: @Composable RowScope.() -> Unit = {},
  content: @Composable ColumnScope.() -> Unit,
) {
  LargePage(title, onBack, actions = actions) {
    Column(Modifier.fillMaxSize().padding(top = largePageTop()).windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal + WindowInsetsSides.Bottom))) {
      if (line != null) {
        Text(
          line, Modifier.padding(start = 24.dp, end = 24.dp, bottom = 8.dp).testTag("line"), style = MaterialTheme.typography.bodyMedium,
          color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2,
        )
      }
      content()
    }
    ToastHost(host, Modifier.align(Alignment.BottomCenter).windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom)))
  }
}

/** Swipe or Grid, one control on every cleanup page, also while loading so that nothing jumps. */
@Composable
internal fun ViewSwitch(grid: Boolean, onChange: (Boolean) -> Unit) {
  SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp).testTag("view")) {
    SegmentedButton(!grid, { onChange(false) }, SegmentedButtonDefaults.itemShape(0, 2), Modifier.testTag("view-swipe"), icon = { Icon(CleanupIcons.Cards, null, Modifier.size(18.dp)) }) {
      Text(tr(S.cleanup_menu_swipe))
    }
    SegmentedButton(grid, { onChange(true) }, SegmentedButtonDefaults.itemShape(1, 2), Modifier.testTag("view-grid"), icon = { Icon(CleanupIcons.Grid, null, Modifier.size(18.dp)) }) {
      Text(tr(S.cleanup_mode_grid))
    }
  }
}

/** Done, with how many marks wait. */
@Composable
internal fun DoneButton(pending: Int, onDone: () -> Unit, enabled: Boolean = true) {
  // The count is read with Done, not after it.
  BadgedBox(badge = { if (pending > 0) Badge(Modifier.testTag("pending").clearAndSetSemantics {}) { Text("$pending") } }) {
    QuietButton(tr(S.done), "done", Modifier.semantics { if (pending > 0) stateDescription = "$pending" }, enabled = enabled, onClick = onDone)
  }
}

/** What a mark looks like: Keep is good, Trash is red, Favourite is the theme's own. */
@Composable
@ReadOnlyComposable
internal fun Mark.tone(): Color = when (this) {
  Mark.Keep -> MaterialTheme.colorScheme.good
  Mark.Trash -> MaterialTheme.colorScheme.error
  Mark.Favorite -> MaterialTheme.colorScheme.primary
}

/** What reads on [tone]. */
@Composable
@ReadOnlyComposable
internal fun Mark.onTone(): Color = when (this) {
  Mark.Keep -> MaterialTheme.colorScheme.surface
  Mark.Trash -> MaterialTheme.colorScheme.onError
  Mark.Favorite -> MaterialTheme.colorScheme.onPrimary
}

/** Instead of what cannot be shown: why, and what can be done. */
@Composable
internal fun Note(icon: ImageVector, title: String, tag: String, text: String? = null, action: String? = null, onAction: (() -> Unit)? = null) {
  EmptyState(
    icon, title, text, Modifier.testTag(tag).semantics { liveRegion = LiveRegionMode.Polite },
    action = action?.takeIf { onAction != null }, actionTag = "retry", onAction = onAction ?: {},
  )
}

/** Why something is missing: the server away, or it failed. */
@Composable
internal fun Missing(error: AppError, onRetry: () -> Unit) {
  if (error.isServerAway) Note(Icons.CloudOff, tr(S.cleanup_needs_server), "needs-server", action = tr(S.retry), onAction = onRetry)
  else Note(Icons.Warning, tr(S.cleanup_overview_load_failed), "failed", action = tr(S.retry), onAction = onRetry)
}

/** A city from the server, as it may be shown. */
internal fun city(photo: CleanupPhoto): String? = photo.city?.let(ServerText::line)?.ifBlank { null }
