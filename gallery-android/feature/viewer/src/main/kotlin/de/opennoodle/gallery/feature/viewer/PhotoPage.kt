package de.opennoodle.gallery.feature.viewer

import android.graphics.Bitmap
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.RectF
import android.os.Build
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.exponentialDecay
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.core.graphics.withSave
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import de.opennoodle.gallery.core.api.AssetDetails
import de.opennoodle.gallery.core.api.AssetVisibility
import de.opennoodle.gallery.core.api.ViewerSettings
import de.opennoodle.gallery.core.image.ImagePurpose
import de.opennoodle.gallery.core.model.RowKey
import de.opennoodle.gallery.core.model.viewer.DetailsPage
import de.opennoodle.gallery.ui.design.strings.LocalStrings
import de.opennoodle.gallery.ui.design.strings.S
import de.opennoodle.gallery.ui.motion.Haptic
import de.opennoodle.gallery.ui.motion.LocalHaptics
import de.opennoodle.gallery.ui.motion.LocalMotionPolicy
import de.opennoodle.gallery.ui.motion.Spring
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** A photo's zoom: its scale and how far its centre is from the screen's. */
@Stable
internal class PageZoom {
  val scale = Animatable(1f)
  val x = Animatable(0f)
  val y = Animatable(0f)
  var fling: Job? = null

  val isZoomed get() = scale.value > 1.01f
}

/** The pictures of one photo so far, sharpest last. */
@Stable
internal class PagePicture(first: Bitmap?, /** What [bitmap] is, where that is known. */ var made: PictureMade? = null) {
  var bitmap by mutableStateOf(first)
  var before by mutableStateOf<Bitmap?>(null)
  val swap = Animatable(1f)

  /** What was asked for came; otherwise another size, kept from before, stands in (offline). */
  var isExact by mutableStateOf(true)
  var failed by mutableStateOf(false)

  /** Its preview came, or could not be had: what is shown now is what it is. */
  var isKnown by mutableStateOf(false)

  /** From the page that showed it in its stack, which leaves [bitmap] to this one. */
  var isHandedOver = false

  /**
   * Loading [purpose] for [side] pixels would gain nothing. Never a less sharp one over what is shown: a preview may be SDR where the
   * original is HDR. Nor the same again for one the window before gave: originals are kept nowhere, so each turn would download it.
   * One made for a smaller window is not enough in a larger one.
   */
  fun has(purpose: ImagePurpose, side: Int, version: Long, isGiven: Boolean): Boolean {
    val made = made?.takeIf { it.version == version && it.side >= side } ?: return false
    return made.purpose > purpose || isGiven && made.purpose == purpose
  }
}

/** One picture, and over it the scroller of its page once its details are open or on their way: two layers, for a box of the caller's. */
@Composable
internal fun PhotoPage(
  stage: ViewerStage,
  session: ViewerSession,
  m: ViewerMotion,
  actions: PageActions,
  row: RowKey,
  /** The photo the viewer opened on, whose picture [ViewerMotion.first] is. */
  firstRow: RowKey,
  shownAs: AssetDetails?,
  color: Int,
  isCurrent: Boolean,
  isSettled: Boolean,
  settings: ViewerSettings,
  online: Boolean,
  motionPlaying: Boolean,
  player: Player,
  note: PictureNote,
  w: Float,
  h: Float,
  pull: () -> Float,
  spatial: SpatialState,
  faceBox: FaceBox?,
  text: TextState,
  /** It is on the screen, if only in part. */
  isVisible: () -> Boolean,
  /** Nothing moves: what is not on the screen may be made now. */
  isStill: () -> Boolean,
  onCloseDetails: () -> Unit,
  details: @Composable (AssetDetails) -> Unit,
) {
  val scope = rememberCoroutineScope()
  val policy = LocalMotionPolicy.current
  val haptics = LocalHaptics.current
  val photo = shownAs ?: session.details[row]
  // What the finger prepared and what the viewer flew in with are pictures of that row's photo, never of a member of its stack.
  val picture = remember(row, shownAs?.ref) {
    if (shownAs == null) session.handedOver.remove(row)?.let { from ->
      from.isHandedOver = true
      return@remember PagePicture(from.bitmap, from.made).apply {
        isHandedOver = true
        isExact = from.isExact
        isKnown = from.isKnown
      }
    }
    val prepared = if (shownAs == null) stage.prepared(row) else null
    val first = if (shownAs == null && row == firstRow) m.first else null
    if (first != null) m.hasPage = true
    PagePicture(prepared ?: first, if (prepared == null && first != null) m.made else null)
  }
  val zoom = remember(row) { PageZoom() }
  val fit = remember(row) { RectF() }
  fun fitNow(): RectF {
    val b = picture.bitmap
    if (b != null) fitRect(b.width, b.height, w, h, fit) else fitRect(photo?.shownWidth(), photo?.shownHeight(), w, h, fit)
    return fit
  }
  val box = { fitNow().let { ZoomBox(w, h, it.width(), it.height()) } }
  val pixels = LocalDensity.current.density
  val shape = DetailsPage(h, fitNow().height(), pixels)
  val page = remember(row) { PageDetails(shape, m.details.at(row, shape)) }
  SideEffect {
    page.fits(shape)
    if (isCurrent) m.page = page
  }
  DisposableEffect(page) {
    m.details.came(row, page)
    onDispose { m.details.went(row, page) }
  }
  val fling = rememberDetailsFling(page) { if (it) m.details.open() else m.details.close() }
  val wantsOriginal by remember(row, photo) {
    derivedStateOf {
      val f = fitNow()
      photo != null && ImagePurpose.Original in pictures(photo.isVideo(), min(f.width(), f.height()) * zoom.scale.value, settings.loadOriginal)
    }
  }

  // Sharper pictures one after the other; nothing is swapped in while the photo flies.
  LaunchedEffect(picture, photo?.contentVersion, wantsOriginal, online) {
    val details = photo ?: return@LaunchedEffect
    if (!isCurrent) delay(NEIGHBOUR_DELAY_MS)
    val screen = stage.screenSide()
    val wanted = pictures(details.isVideo(), if (wantsOriginal) Float.MAX_VALUE else 0f, false)
    for (purpose in wanted) {
      if (purpose == ImagePurpose.Whole && picture.bitmap != null) continue
      val side = if (purpose == ImagePurpose.Original) screen * ORIGINAL_TIMES else if (purpose == ImagePurpose.Whole) CELL_SIDE else screen
      if (picture.has(purpose, side, details.contentVersion, isGiven = picture.isHandedOver || m.isGiven && picture.bitmap === m.first)) {
        if (purpose != ImagePurpose.Whole) picture.isKnown = true
        continue
      }
      val loaded = try {
        stage.pictures.load(details, purpose, side)
      } catch (e: CancellationException) {
        throw e
      } catch (_: Exception) {
        if (purpose != ImagePurpose.Whole) {
          picture.failed = true
          picture.isKnown = true
        }
        continue
      }
      // The tile's own small picture may come during the flight; larger ones wait until it has landed.
      if (purpose != ImagePurpose.Whole) snapshotFlow { m.landed || !isCurrent }.first { it }
      if (purpose != ImagePurpose.Whole) picture.isExact = loaded.isExact
      picture.made = if (loaded.isExact) PictureMade(purpose, side, details.contentVersion) else null
      if (loaded.bitmap === picture.bitmap) {
        if (purpose != ImagePurpose.Whole) picture.isKnown = true
        continue
      }
      picture.before = picture.bitmap
      picture.bitmap = loaded.bitmap
      if (purpose != ImagePurpose.Whole) picture.isKnown = true
      picture.swap.snapTo(0f)
      policy.fading { picture.swap.animateTo(1f, policy.fade(de.opennoodle.gallery.ui.motion.Duration.Quick)) }
      val gone = picture.before
      picture.before = null
      // The page's own, drawn no more after this frame.
      if (gone != null && gone !== stage.prepared(row) && (gone !== m.first || m.isGiven)) {
        withFrameNanos { }
        if (gone === m.first) m.first = null
        gone.recycle()
      }
    }
  }
  // What a page decoded is its own, and goes with it; the picture a finger prepared is the stage's. That of the open photo goes to the
  // next window when this one is made again; not a member of its stack, as the next one opens on the cover.
  DisposableEffect(picture) {
    if (shownAs != null) session.members[shownAs.ref.row] = picture
    onDispose {
      if (shownAs != null) {
        if (session.members[shownAs.ref.row] === picture) session.members.remove(shownAs.ref.row)
        // The page of its own row has it, or is about to.
        if (picture.isHandedOver || session.handedOver[shownAs.ref.row] === picture) return@onDispose
      }
      val prepared = stage.prepared(row)
      val left = picture.bitmap?.takeIf { shownAs == null && stage.keptPicture != null && stage.isMadeAgain() && stage.opened?.row == row && !it.isRecycled }
      if (left != null) stage.keptPicture?.put(KeptPicture.Kept(row, left, color, picture.made))
      for (b in listOfNotNull(picture.bitmap, picture.before)) {
        if (b === prepared || b === left || b === m.first && !m.isGiven) continue
        if (b === m.first) m.first = null
        b.recycle()
      }
    }
  }
  if (isCurrent) LaunchedEffect(picture) { snapshotFlow { picture.isExact && !picture.failed }.collect { note.isExact = it } }
  // What the window's brightness follows: only the photo at rest, and between two of them neither.
  if (isSettled && photo != null) {
    val isFilm = photo.isVideo()
    LaunchedEffect(picture, isFilm) {
      snapshotFlow { SettledPicture(row, isKnown = isFilm || picture.isKnown, hasGainmap = !isFilm && picture.bitmap?.isHdr() == true) }.collect { note.settled = it }
    }
    DisposableEffect(picture) { onDispose { if (note.settled?.row == row) note.settled = null } }
  }
  LaunchedEffect(isCurrent) {
    if (!isCurrent) {
      page.released()
      zoom.fling?.cancel()
      zoom.scale.snapTo(1f)
      zoom.x.snapTo(0f)
      zoom.y.snapTo(0f)
    }
  }
  LaunchedEffect(isCurrent) {
    if (isCurrent) snapshotFlow { zoom.isZoomed }.collect { actions.onZoomed(it) }
  }

  /**
   * Where the photo is drawn now, as the canvas below draws it once it has landed: zoomed, moved, pulled, and scrolled up with its
   * page. Read where it is drawn or laid out, so that it is always this frame's.
   */
  fun placed(out: RectF): RectF {
    val f = fitNow()
    val drag = if (isCurrent) m.drag.value else Offset.Zero
    val pl = if (isCurrent) pull() else 0f
    val k = zoom.scale.value * (1f - PULL_SHRINK * pl)
    val cx = w / 2 + zoom.x.value + drag.x
    val cy = h / 2 + zoom.y.value + drag.y - page.scroll.value
    return placedRect(cx, cy, f.width(), f.height(), k, out)
  }
  // Its text is the one shown, and over it only where it stands still on the screen: not while it flies in or out.
  val textShown = isCurrent && photo != null && text.has(photo.ref.remote) && !photo.isVideo()
  val textAt = remember { RectF() }
  fun textPlace(out: RectF): RectF? = if (m.open.value < .999f || m.isClosing) null else placed(out)

  val paint = remember { Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG) }
  val source = remember { Rect() }
  val dst = remember { RectF() }
  val moved = remember { RectF() }
  val clip = remember { Path() }
  val strings = LocalStrings.current
  val inDepth = isCurrent && spatial.on == row
  val label = photo?.let { strings.get(if (inDepth) S.spatial_scene else if (it.isVideo()) S.video else S.image) } ?: ""
  val lookAround = strings.get(S.spatial_scene_look_around)

  // Something else than a finger scrolled the page (a screen reader, a wheel): it does not stay between its stops. Where it is counts as well: a
  // key scrolls it in one step, which is over before it is seen to move.
  if (isCurrent) LaunchedEffect(page) {
    snapshotFlow { (page.scroll.isScrollInProgress || page.isPulled) to page.scroll.value }.collect { (moves, _) ->
      if (moves || page.isOpen || page.scroll.value == 0 && !m.details.isOpen) return@collect
      try {
        page.letGo(0f, fling)
      } catch (_: CancellationException) {
        // Scrolled again on its way: it is looked at once more when that has ended.
        currentCoroutineContext().ensureActive()
      }
    }
  }
  // The neighbours' details open and close with those of the picture in front, and are made once nothing moves, or when they are seen.
  var isMade by remember(page) { mutableStateOf(false) }
  LaunchedEffect(page, m.details.isOpen) {
    if (!isCurrent) page.jump(m.details.at(row, page.shape))
    if (m.details.isOpen) snapshotFlow { isVisible() || isStill() }.first { it }
    isMade = m.details.isOpen
  }
  val hasDetails by remember(page, isCurrent) { derivedStateOf { m.landed && (if (isCurrent) page.isUp || m.details.isOpen else isMade) } }

  Box(
    Modifier.fillMaxSize().testTag("viewer-page").semantics {
      contentDescription = label
      // Tilting or a finger moves the scene; this is the way without either.
      if (inDepth) customActions = listOf(CustomAccessibilityAction(lookAround) { spatial.lookAround(System.nanoTime()); true })
    }
      .pointerInput(row, isCurrent) {
        if (!isCurrent) return@pointerInput
        // The finger that began the motion ends it. Not [motionPlaying]: in here it stays what it was at the first touch.
        var holdsMotion = false
        detectTapGestures(
          // With the text shown a tap chooses a box, or lets go of it beside them, and leaves the bars as they are.
          onTap = {
            val place = if (text.on && textShown) textPlace(textAt) else null
            if (place != null) text.choose(lineAt(text.lines, place, it.x, it.y)) else actions.onTap(it.x)
          },
          onDoubleTap = { at ->
            val (s, x, y) = box().doubleTap(zoom.scale.value, at.x, at.y)
            scope.launch { zoom.scale.animateTo(s, policy.movement(Spring.Photo)) }
            scope.launch { zoom.x.animateTo(x, policy.movement(Spring.Photo)) }
            scope.launch { zoom.y.animateTo(y, policy.movement(Spring.Photo)) }
          },
          onLongPress = {
            // In depth a held finger steers the scene instead. A locked one does not play: its button is not there either.
            if (photo?.isMotion == true && !inDepth && photo.visibility != AssetVisibility.Locked) {
              haptics.play(Haptic.LongPress)
              holdsMotion = true
              actions.onMotion(true)
            }
          },
          onPress = {
            tryAwaitRelease()
            if (holdsMotion) actions.onMotion(false)
            holdsMotion = false
          },
        )
      }
      .pointerInput(row, isCurrent) {
        if (!isCurrent) return@pointerInput
        awaitEachGesture {
          val first = awaitFirstDown(requireUnconsumed = false)
          val caught = m.isClosing
          if (caught) actions.onCatch()
          zoom.fling?.cancel()
          // 0 undecided, 1 zoom and pan, 2 down to close the viewer, 3 the pager's, 4 the page's, up to its details.
          var mode = if (caught) 2 else 0
          var total = Offset.Zero
          var fingers = 1
          var lead = first.id
          val tracker = VelocityTracker()
          tracker.addPosition(first.uptimeMillis, first.position)
          var isTakenAway = false
          while (true) {
            val event = awaitPointerEvent()
            val down = event.changes.filter { it.pressed }
            if (down.isEmpty()) {
              // Compose tells of a touch the system took, as for a screenshot with three fingers, by fingers that are up and used already.
              isTakenAway = event.changes.all { it.isConsumed }
              break
            }
            // What the speed is measured on leaps when a finger comes or goes: the middle between them, or in a drag the finger it follows
            // when that is another one. That is no movement: a photo let go would shoot to its edge.
            val leaps = if (mode == 2 || mode == 4) down.first().id != lead else down.size != fingers
            if (leaps) tracker.resetTracking()
            fingers = down.size
            lead = down.first().id
            if (mode == 0 && event.changes.any { it.isConsumed }) mode = 3
            if (mode == 3) break
            if (mode != 2 && mode != 4 && (down.size > 1 || zoom.isZoomed)) {
              if (mode == 0) tracker.resetTracking()
              mode = 1
            }
            val delta = event.calculatePan()
            total += delta
            if (mode == 0 && total.getDistance() > viewConfiguration.touchSlop) {
              mode = if (abs(total.y) <= abs(total.x) * 1.2f) 3 else if (total.y < 0f && m.drag.value == Offset.Zero && m.open.value > .99f) 4 else 2
              if (mode == 4) scope.launch(start = CoroutineStart.UNDISPATCHED) { page.grab(tracker) }
            }
            when (mode) {
              1 -> {
                val b = box()
                val factor = event.calculateZoom()
                val centre = event.calculateCentroid(useCurrent = false).takeIf { it.isFinite() } ?: Offset(w / 2, h / 2)
                val s0 = zoom.scale.value
                val s1 = b.pinched(s0, factor)
                val relX = centre.x - w / 2
                val relY = centre.y - h / 2
                // Zoomed in, two fingers leave the photo within its edges, so that it has nowhere to slide back to once it is let go. One
                // finger pulls it past them against a resistance, and pinched below its size it goes with the fingers.
                val x: Float
                val y: Float
                if (down.size > 1 && s1 >= 1f) {
                  x = b.pinchedX(zoom.x.value, relX, delta.x, s0, s1)
                  y = b.pinchedY(zoom.y.value, relY, delta.y, s0, s1)
                } else {
                  x = b.rubberX((zoom.x.value - relX) * (s1 / s0) + relX, delta.x, s1)
                  y = b.rubberY((zoom.y.value - relY) * (s1 / s0) + relY, delta.y, s1)
                }
                // Nothing from the event in which a finger comes or goes: of one that has just come the middle knows nothing yet.
                if (!leaps) tracker.addPosition(event.changes.first().uptimeMillis, centre)
                scope.launch {
                  zoom.scale.snapTo(s1)
                  zoom.x.snapTo(x)
                  zoom.y.snapTo(y)
                }
                event.changes.forEach { if (it.positionChange() != Offset.Zero) it.consume() }
              }
              2 -> {
                tracker.addPosition(down.first().uptimeMillis, down.first().position)
                actions.onDrag(delta)
                event.changes.forEach { it.consume() }
              }
              4 -> {
                tracker.addPosition(down.first().uptimeMillis, down.first().position)
                page.scroll.dispatchRawDelta(-delta.y)
                event.changes.forEach { it.consume() }
              }
            }
          }
          val speed = tracker.calculateVelocity().let { Offset(it.x, it.y) }.takeIf { it.isFinite() } ?: Offset.Zero
          when (mode) {
            2 -> actions.onDragEnd(speed)
            1 -> settle(zoom, box(), speed, scope, policy)
            4 -> scope.launch {
              try {
                if (isTakenAway) page.goTo(0, policy.ofPage()) else page.letGo(-speed.y, fling)
              } finally {
                page.released(tracker)
              }
            }
          }
        }
      }
      // Innermost, so that it takes the moves before the pager and the drag down do: a held finger steers the scene.
      .then(if (inDepth) Modifier.pointerInput(row) { steering(spatial, w, h) { haptics.play(Haptic.LongPress) } } else Modifier),
  ) {
    Canvas(Modifier.fillMaxSize()) {
      if (isCurrent && !m.started) return@Canvas
      val b = picture.bitmap
      val p = if (isCurrent) m.open.value else 1f
      val pl = if (isCurrent) pull() else 0f
      placed(moved)
      flightRect(if (isCurrent && (m.cell != null || !stage.fromTile)) m.cell else null, moved, p, dst)
      val radius = max(mix(m.corner, 0f, p.coerceIn(0f, 1f)), PULL_CORNER * density * pl)
      drawIntoCanvas { canvas ->
        val native = canvas.nativeCanvas
        native.withSave {
        if (radius > .5f) {
          clip.rewind()
          clip.addRoundRect(dst, radius, radius, Path.Direction.CW)
          native.clipPath(clip)
        }
        val alpha = if (isCurrent && m.cell == null && stage.fromTile.not()) p.coerceIn(0f, 1f) else 1f
        val scene = spatial.scene?.takeIf { inDepth && it.row == row }
        if (scene != null && android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.TIRAMISU) {
          // Read here, so that each frame draws again and composes nothing.
          spatial.frame.longValue
          spatial.painter?.draw(native, scene.image, scene.depth, scene.focus, dst, spatial.x.position, spatial.y.position, alpha)
        } else if (b == null) {
          paint.color = if (color != 0) color else GREY
          paint.alpha = (255 * alpha).roundToInt()
          native.drawRect(dst, paint)
        } else {
          val o = picture.before
          if (o != null && picture.swap.value < 1f) put(native, o, dst, source, paint, alpha)
          put(native, b, dst, source, paint, alpha * if (o != null) picture.swap.value else 1f)
        }
        }
      }
    }
    if (textShown) TextOverlay(text, ::textPlace)
    if (isCurrent && photo != null) {
      VideoLayer(stage, m, photo, isSettled, settings, online, motionPlaying, fitNow(), { placed(it) }, player, faceBox)
    }
  }
  // Beside the picture, not in it: a touch on the details is none on the picture.
  if (hasDetails && photo != null) DetailsScroller(page, fling, onCloseDetails) { details(photo) }
}

/** After a held finger, its moves steer the scene, from the middle of the page; letting go gives it back to the tilt. */
private suspend fun androidx.compose.ui.input.pointer.PointerInputScope.steering(spatial: SpatialState, w: Float, h: Float, onStart: () -> Unit) {
  fun at(p: Offset) = spatial.steer((p.x - w / 2) / (w / 2), (p.y - h / 2) / (h / 2), System.nanoTime())
  detectDragGesturesAfterLongPress(
    onDragStart = {
      onStart()
      spatial.isSteered = true
      at(it)
    },
    onDragEnd = { spatial.isSteered = false },
    onDragCancel = { spatial.isSteered = false },
  ) { change, _ ->
    change.consume()
    at(change.position)
  }
}

/** The picture covers the rectangle, cut to its shape: a square cell opens into the whole photo. */
private fun put(canvas: android.graphics.Canvas, bitmap: Bitmap, dst: RectF, source: Rect, paint: Paint, alpha: Float) {
  if (bitmap.isRecycled) return
  val z = max(dst.width() / bitmap.width, dst.height() / bitmap.height)
  val sw = dst.width() / z
  val sh = dst.height() / z
  source.set(((bitmap.width - sw) / 2).roundToInt(), ((bitmap.height - sh) / 2).roundToInt(), ((bitmap.width + sw) / 2).roundToInt(), ((bitmap.height + sh) / 2).roundToInt())
  paint.color = 0xFF000000.toInt()
  paint.alpha = (255 * alpha).roundToInt()
  canvas.drawBitmap(bitmap, source, dst, paint)
}

/** Let go: back within limits, or gliding on and giving a little at the edge. */
private fun settle(zoom: PageZoom, box: ZoomBox, speed: Offset, scope: kotlinx.coroutines.CoroutineScope, policy: de.opennoodle.gallery.ui.motion.MotionPolicy) {
  val scale = zoom.scale.value
  if (scale < 1.05f) {
    scope.launch { zoom.scale.animateTo(1f, policy.movement(Spring.Recoil)) }
    scope.launch { zoom.x.animateTo(0f, policy.movement(Spring.Recoil)) }
    scope.launch { zoom.y.animateTo(0f, policy.movement(Spring.Recoil)) }
    return
  }
  val to = box.settled(scale)
  if (to != scale) {
    val k = to / scale
    scope.launch { zoom.scale.animateTo(to, policy.movement(Spring.Recoil)) }
    scope.launch { zoom.x.animateTo(box.boundX(zoom.x.value * k, to), policy.movement(Spring.Recoil)) }
    scope.launch { zoom.y.animateTo(box.boundY(zoom.y.value * k, to), policy.movement(Spring.Recoil)) }
    return
  }
  zoom.fling = scope.launch {
    launch { glide(zoom.x, speed.x, box.boundX(Float.MAX_VALUE, to), policy) }
    launch { glide(zoom.y, speed.y, box.boundY(Float.MAX_VALUE, to), policy) }
  }
}

/** On like a list, then the rubber band back to the edge: it gives a little where it stops. */
private suspend fun glide(value: Animatable<Float, *>, speed: Float, limit: Float, policy: de.opennoodle.gallery.ui.motion.MotionPolicy) {
  if (value.value !in -limit..limit || policy.reduced) {
    value.animateTo(value.value.coerceIn(-limit, limit), policy.movement(Spring.Recoil), speed * RUBBER_SPEED)
    return
  }
  value.updateBounds(-limit, limit)
  val result = try {
    value.animateDecay(speed, exponentialDecay())
  } finally {
    value.updateBounds(null, null)
  }
  if (result.endReason == androidx.compose.animation.core.AnimationEndReason.BoundReached) {
    value.animateTo(value.value, policy.movement(Spring.Recoil), result.endState.velocity * RUBBER_SPEED)
  }
}

private fun Offset.isFinite() = x.isFinite() && y.isFinite()

/** As it is shown: a device file turned on its side has its sides the other way. */
/** As it is seen: the phone's list is read upright already, and the server's sizes are as seen. */
internal fun AssetDetails.shownWidth(): Int? = width
internal fun AssetDetails.shownHeight(): Int? = height

private const val NEIGHBOUR_DELAY_MS = 90L
/** An original is decoded at most twice the screen: 25 MB on a phone, where three times took 56. */
private const val ORIGINAL_TIMES = 2
private const val PULL_SHRINK = .3f
private const val PULL_CORNER = 28f
private const val RUBBER_SPEED = .3f
private const val GREY = 0xFF303030.toInt()

/** It is brighter than SDR in places. Asked of a recycled one, Android throws. */
internal fun Bitmap.isHdr(): Boolean = Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE && !isRecycled && hasGainmap()
