package de.opennoodle.gallery.ui.timeline

import android.annotation.SuppressLint
import android.content.Context
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.widget.FrameLayout
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionContext
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewCompositionStrategy
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * The grid and what is pinned above its first photo, such as the memories. That keeps its own size, rides on the photos, and
 * answers taps and sideways drags itself; anything else that begins on it is the grid's.
 */
@SuppressLint("ViewConstructor")
internal class TimelineHost(context: Context, fontScale: Float) : FrameLayout(context) {
  val grid = TimelineView(context, fontScale)
  private var lane: ComposeView? = null
  private val content = mutableStateOf<@Composable () -> Unit>({})
  private var edge = 0f
  private val slop = ViewConfiguration.get(context).scaledTouchSlop
  var onLaneHeight: (Int) -> Unit = {}
  var onEdge: (Float) -> Unit = {}

  private val scrubber = ScrubberLayer(context, grid)

  init {
    addView(grid, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
    addView(scrubber, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
    grid.scrubberLayer = scrubber
    clipChildren = true
  }

  fun setLane(parent: CompositionContext, lane: (@Composable () -> Unit)?) {
    val known = this.lane
    if (lane == null) {
      if (known == null) return
      removeView(known)
      this.lane = null
      onLaneHeight(0)
      return
    }
    content.value = lane
    if (known != null) return
    val view = ComposeView(context).apply {
      setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnDetachedFromWindow)
      setParentCompositionContext(parent)
      setContent { content.value() }
      addOnLayoutChangeListener { _, _, top, _, bottom, _, oldTop, _, oldBottom ->
        if (bottom - top != oldBottom - oldTop) onLaneHeight(bottom - top)
        place()
      }
    }
    this.lane = view
    // Below the scrubber, which goes over it.
    addView(view, indexOfChild(scrubber), LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
  }

  fun moveEdge(to: Float) {
    edge = to
    place()
    onEdge(to)
  }

  private fun place() {
    val view = lane ?: return
    view.translationY = (edge - view.height).roundToInt().toFloat()
    // Nothing is drawn, or found by a screen reader, that cannot be seen.
    val shown = if (edge <= 0f) View.INVISIBLE else View.VISIBLE
    if (view.visibility != shown) view.visibility = shown
  }

  private val laneHeight: Int get() = lane?.height ?: 0

  // ---- a touch that begins on the lane

  private var down: MotionEvent? = null

  override fun onInterceptTouchEvent(event: MotionEvent): Boolean {
    when (event.actionMasked) {
      MotionEvent.ACTION_DOWN -> {
        forget()
        if (laneHeight > 0 && event.y < edge && event.y > edge - laneHeight) {
          down = MotionEvent.obtain(event)
          // The scrubber's handle over the memories is the grid's from the first touch.
          if (grid.scrubber.isOnHandle(event.x, event.y)) return takeOver()
        }
      }
      // Two fingers zoom the grid wherever they are.
      MotionEvent.ACTION_POINTER_DOWN -> if (down != null) {
        takeOver()
        // What is intercepted is not handed on.
        grid.onTouchEvent(event)
        return true
      }
      MotionEvent.ACTION_MOVE -> down?.let {
        val dy = abs(event.y - it.y)
        if (dy > slop && dy > abs(event.x - it.x)) return takeOver()
      }
      MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> forget()
    }
    return false
  }

  private fun takeOver(): Boolean {
    down?.let(grid::takeOver)
    return true
  }

  @SuppressLint("ClickableViewAccessibility")
  override fun onTouchEvent(event: MotionEvent): Boolean {
    if (down == null) return false
    grid.onTouchEvent(event)
    if (event.actionMasked == MotionEvent.ACTION_UP || event.actionMasked == MotionEvent.ACTION_CANCEL) forget()
    return true
  }

  private fun forget() {
    down?.recycle()
    down = null
  }
}

/** Draws the grid's scrubber above everything over the grid, such as the memories. Touches pass through it. */
@SuppressLint("ViewConstructor")
internal class ScrubberLayer(context: Context, private val grid: TimelineView) : View(context) {
  init {
    importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    setWillNotDraw(false)
  }

  override fun onDraw(canvas: android.graphics.Canvas) = grid.paintScrubber(canvas)
}
