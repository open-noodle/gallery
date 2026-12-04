package de.opennoodle.gallery.feature.collections

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.remember
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Immutable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.core.view.WindowCompat
import de.opennoodle.gallery.core.api.AssetDetails
import de.opennoodle.gallery.core.model.RemoteId
import de.opennoodle.gallery.ui.design.shell.BackLayer
import de.opennoodle.gallery.ui.design.shell.OnBack
import de.opennoodle.gallery.ui.design.strings.S
import de.opennoodle.gallery.ui.design.strings.tr
import de.opennoodle.gallery.ui.design.theme.OnPhoto

/**
 * What a page that opens on its cover shows there (`HeroHeader` of the iOS app): [photo], or [ground]'s gradient without one,
 * shaded towards the bottom in [shade], with [words] in white over it. [lane] is what comes under it, above the photos.
 */
@Immutable
class PageCover(
  val photo: RemoteId?,
  val shade: Color,
  val ground: Color,
  val pictures: CollectionPictures,
  val lane: @Composable () -> Unit = {},
  val words: @Composable ColumnScope.() -> Unit,
)

/** The cover's height: 320 dp, or less of a short window. Its photo drifts at this part of the scroll. */
internal val COVER = 320.dp
internal const val PARALLAX = .35f

/** Of a photo, the colour under white words: its own average, dark enough (`captionShade`). */
internal fun coverShade(photo: AssetDetails?): Color = shadeOf(averageOf(photo?.thumbHash))

/** The average colour of a thumbhash (its first numbers), or null without one. */
internal fun averageOf(hash: ByteArray?): Color? {
  if (hash == null || hash.size < 5) return null
  fun at(i: Int) = hash[i].toInt() and 0xff
  val header = at(0) or (at(1) shl 8) or (at(2) shl 16)
  val l = (header and 63) / 63f
  val p = ((header shr 6) and 63) / 31.5f - 1f
  val q = ((header shr 12) and 63) / 31.5f - 1f
  val b = l - 2f / 3f * p
  val r = (3f * l - b + q) / 2f
  val g = r - q
  return Color(r.coerceIn(0f, 1f), g.coerceIn(0f, 1f), b.coerceIn(0f, 1f))
}

/** [color] with its brightness held at 0.2 at most, as the iOS app has it; a dark grey without one. */
internal fun shadeOf(color: Color?): Color {
  val c = color ?: return Color(.2f, .2f, .2f)
  val most = maxOf(c.red, c.green, c.blue)
  if (most <= .2f) return c
  val k = .2f / most
  return Color(c.red * k, c.green * k, c.blue * k)
}

/** The cover at the top of a page, [scrolled] by the photos (pixels, read where drawn). Touches pass through to the photos. */
@Composable
internal fun CoverHeader(cover: PageCover, height: Dp, scrolled: () -> Float, modifier: Modifier = Modifier) {
  Box(
    modifier.fillMaxWidth().height(height).graphicsLayer { translationY = -scrolled() }.clipToBounds().testTag("cover"),
  ) {
    val photo = cover.photo
    if (photo == null) {
      Box(Modifier.fillMaxSize().background(Brush.linearGradient(listOf(cover.ground, cover.ground.copy(alpha = .55f)))).testTag("cover-ground"))
    } else {
      Thumbnail(photo, cover.pictures, RectangleShape, Modifier.fillMaxSize().graphicsLayer { translationY = scrolled() * PARALLAX }.testTag("cover-photo"), cover.shade)
    }
    // Dark enough at the top for the bar's buttons, and towards the bottom for the words, in the photo's own colour.
    Box(
      Modifier.fillMaxSize().background(
        Brush.verticalGradient(0f to OnPhoto.scrim.copy(alpha = .3f), .3f to Color.Transparent, .5f to Color.Transparent, 1f to cover.shade.copy(alpha = .92f)),
      ),
    )
    CompositionLocalProvider(LocalContentColor provides OnPhoto.content) {
      Column(Modifier.align(Alignment.BottomStart).fillMaxWidth().padding(20.dp), Arrangement.spacedBy(3.dp), content = cover.words)
    }
  }
}

/** The name on a cover. */
@Composable
internal fun CoverName(name: String) = Text(
  name, Modifier.semantics { heading() }, color = OnPhoto.content,
  style = MaterialTheme.typography.displaySmall.copy(fontWeight = FontWeight.Bold), maxLines = 2, overflow = TextOverflow.Ellipsis,
)

/** A line under the name: what is in it, when. */
@Composable
internal fun CoverLine(text: String, modifier: Modifier = Modifier, strength: Float = .88f, lines: Int = 1) = Text(
  text, modifier.alpha(strength), color = OnPhoto.content, style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium), maxLines = lines,
  overflow = TextOverflow.Ellipsis,
)

/** Faces over a cover, ringed in white. */
@Composable
internal fun CoverFaces(content: @Composable () -> Unit, modifier: Modifier = Modifier) =
  Row(modifier, Arrangement.spacedBy((-9).dp), Alignment.CenterVertically) { content() }

internal fun Modifier.coverRing() = border(1.5.dp, OnPhoto.content.copy(alpha = .9f), CircleShape)

/** The photos of a page, one of which becomes its cover with a tap. Back leaves it as it was. */
@Composable
internal fun CoverPicker(photos: ScopePhotos, grid: PhotoGrid, onBack: () -> Unit, onChosen: (RemoteId) -> Unit) {
  val messages = remember { SnackbarHostState() }
  OnBack(BackLayer.Selection, true, onBack)
  PhotosPage(tr(S.change_cover_photo), photos, grid, onBack, messages, Modifier.testTag("cover-picker"), canSelect = false, onOpen = onChosen) { }
}

/** The status bar's icons light while a photo is under them. */
@Composable
internal fun LightStatusIcons(on: Boolean) {
  val view = LocalView.current
  DisposableEffect(on, view) {
    val window = view.context.activity()?.window
    if (!on || window == null || view.isInEditMode) return@DisposableEffect onDispose { }
    val controller = WindowCompat.getInsetsController(window, view)
    val was = controller.isAppearanceLightStatusBars
    controller.isAppearanceLightStatusBars = false
    onDispose { controller.isAppearanceLightStatusBars = was }
  }
}

private tailrec fun Context.activity(): Activity? = when (this) {
  is Activity -> this
  is ContextWrapper -> baseContext.activity()
  else -> null
}
