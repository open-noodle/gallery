package de.opennoodle.gallery.ui.timeline

import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.View
import androidx.core.view.NestedScrollingChildHelper
import androidx.core.view.ViewCompat
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Shares a finger's scroll with the sheet [view] lies in ([LocalGridInSheet]), as a list of Compose's does by itself. Nothing at all
 * where the view's nested scrolling is off, as it is on every other page.
 */
internal class SheetDrag(private val view: View) {
  private val parents = NestedScrollingChildHelper(view).apply { isNestedScrollingEnabled = true }
  private val taken = IntArray(2)
  private var hasTaken = false

  /** From a place in the view to one on the screen: the view moves with the sheet, and the finger would seem to stand still. */
  fun offset(e: MotionEvent): Float = if (view.isNestedScrollingEnabled) e.rawY - e.y else 0f

  fun track(e: MotionEvent, tracker: VelocityTracker) {
    val at = MotionEvent.obtain(e)
    at.offsetLocation(0f, offset(e))
    tracker.addMovement(at)
    at.recycle()
  }

  /** The finger is down: its movements come to the view first, and the sheet has what the view hands on. */
  fun begin() {
    hasTaken = false
    if (!view.isNestedScrollingEnabled) return
    view.parent?.requestDisallowInterceptTouchEvent(true)
    parents.startNestedScroll(ViewCompat.SCROLL_AXIS_VERTICAL)
  }

  /** Before the view scrolls by [by]: what the sheet leaves of it. */
  fun before(by: Double): Double {
    // Hardly a movement: whose the last one was still counts.
    val whole = by.roundToInt()
    if (whole == 0 || !parents.hasNestedScrollingParent()) return by
    hasTaken = false
    taken.fill(0)
    parents.dispatchNestedPreScroll(0, whole, taken, null)
    return left(by)
  }

  /** The view scrolled as far as it could, and [over] is left: what the sheet leaves of that. */
  fun after(over: Double): Double {
    if (over == 0.0 || !parents.hasNestedScrollingParent()) return over
    taken.fill(0)
    parents.dispatchNestedScroll(0, 0, 0, over.roundToInt(), null, ViewCompat.TYPE_TOUCH, taken)
    return left(over)
  }

  private fun left(of: Double): Double {
    if (taken[1] == 0) return of
    hasTaken = true
    // The sheet moves by whole pixels.
    return (of - taken[1]).takeIf { abs(it) >= 1 } ?: 0.0
  }

  /** The finger is gone at [velocity], and the sheet settles. True: it is the sheet that was thrown, not the photos. */
  fun end(velocity: Float): Boolean {
    if (parents.hasNestedScrollingParent()) {
      parents.dispatchNestedFling(0f, velocity, !hasTaken)
      parents.stopNestedScroll()
    }
    return hasTaken.also { hasTaken = false }
  }
}
