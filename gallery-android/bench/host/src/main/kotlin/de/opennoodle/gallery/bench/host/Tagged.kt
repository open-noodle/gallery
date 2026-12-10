package de.opennoodle.gallery.bench.host

import android.annotation.SuppressLint
import android.view.View
import android.view.ViewGroup
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import de.opennoodle.gallery.bench.probe.Point

/**
 * Where something with this test tag is drawn now, in window pixels, found in every Compose view under [root]; null when nothing
 * shows it. Scenes tap what they mean by its tag, not a place worked out once: the search field moved down and the tablet's bar
 * grew a tab after the scenes were written, and their taps went past them (the runs of 2026-12-10 rendered nothing).
 */
internal fun tagged(root: View, tag: String): Point? = nodes(root) { it == tag }.firstOrNull()

/** Every node whose tag passes [test], left to right. */
internal fun taggedAll(root: View, test: (String) -> Boolean): List<Point> = nodes(root, test).sortedBy { it.x }

// The harness reads the semantics tree as tests do; it is never shipped.
@SuppressLint("VisibleForTests")
private fun nodes(root: View, test: (String) -> Boolean): List<Point> {
  // A Compose view inside another is listed by both; the inner one, which draws it, knows where. So inner views first, a tag once.
  val found = LinkedHashMap<String, Point>()
  fun walk(view: View) {
    if (view is ViewGroup) for (i in 0 until view.childCount) walk(view.getChildAt(i))
    if (view is ViewRootForTest) {
      val at = IntArray(2).also(view::getLocationInWindow)
      for (node in view.semanticsOwner.getAllSemanticsNodes(mergingEnabled = false)) {
        val tag = node.config.getOrNull(SemanticsProperties.TestTag)?.takeIf(test) ?: continue
        // A lazy list keeps items it scrolled away from for reuse, with where they were: only what is placed in sight counts.
        val bounds = node.boundsInRoot
        if (!node.layoutInfo.isPlaced || bounds.isEmpty || bounds.right <= 0f || bounds.bottom <= 0f || bounds.left >= view.width || bounds.top >= view.height) continue
        found.getOrPut(tag) { node.centre(at) }
      }
    }
  }
  walk(root)
  return found.values.toList()
}

/**
 * In the view's own pixels, placed where Android has the view now. Compose's own window position is learned at a layout, and the lane
 * above the grid is moved by its translation alone: [SemanticsNode.boundsInWindow] put its cards where the header is, the scenes
 * dragged the header, and "memory lane" rendered nothing.
 */
private fun SemanticsNode.centre(view: IntArray): Point = boundsInRoot.center.let { Point(view[0] + it.x, view[1] + it.y) }
