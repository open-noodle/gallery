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
internal fun tagged(root: View, tag: String): Point? = nodes(root) { it == tag }.firstOrNull()?.centre()

/** Every node whose tag passes [test], left to right. */
internal fun taggedAll(root: View, test: (String) -> Boolean): List<Point> = nodes(root, test).map { it.centre() }.sortedBy { it.x }

// The harness reads the semantics tree as tests do; it is never shipped.
@SuppressLint("VisibleForTests")
private fun nodes(root: View, test: (String) -> Boolean): List<SemanticsNode> = buildList {
  fun walk(view: View) {
    if (view is ViewRootForTest) {
      addAll(view.semanticsOwner.getAllSemanticsNodes(mergingEnabled = false).filter { it.config.getOrNull(SemanticsProperties.TestTag)?.let(test) == true })
    }
    if (view is ViewGroup) for (i in 0 until view.childCount) walk(view.getChildAt(i))
  }
  walk(root)
}

private fun SemanticsNode.centre(): Point = boundsInWindow.center.let { Point(it.x, it.y) }
