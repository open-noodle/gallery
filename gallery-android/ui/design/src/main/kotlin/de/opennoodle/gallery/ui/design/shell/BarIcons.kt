package de.opennoodle.gallery.ui.design.shell

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.view.Window
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.platform.LocalView
import androidx.core.view.WindowCompat
import java.util.WeakHashMap

/**
 * Whether the system bars' icons are light, decided in one place for a window (owner, 2026-12-06). Each page said it on the way in
 * and put back what it had found on the way out, so a page left composed beneath another (the stack keeps the upper two) kept its
 * light icons over the light page above it, and two that went in another order than they came put back the wrong one.
 *
 * Every page says what lies behind the bars at its depth ([LocalBackDepth]): the deepest that says anything wins, and with nobody
 * saying anything the bars follow the theme. Main thread.
 */
class SystemBarLooks private constructor(private val window: Window) {
  /** Light icons, unless the theme is dark. */
  private var dark: Boolean? = null
  private val wanted = ArrayList<Want>()
  private var order = 0L

  /** What lies behind the bars where nobody says anything. */
  fun theme(dark: Boolean) {
    this.dark = dark
    apply()
  }

  internal fun add(depth: Int, status: Look?, navigation: Look?, isPage: Boolean): Any {
    if (dark == null) dark = !WindowCompat.getInsetsController(window, window.decorView).isAppearanceLightStatusBars
    return Want(depth, isPage, order++, status, navigation).also {
      wanted += it
      apply()
    }
  }

  internal fun remove(want: Any) {
    wanted -= want as Want
    apply()
  }

  private fun apply() {
    val dark = dark ?: return
    val bars = WindowCompat.getInsetsController(window, window.decorView)
    val status = top { it.status }
    val navigation = top { it.navigation }
    bars.isAppearanceLightStatusBars = status != Look.Dark && !dark
    bars.isAppearanceLightNavigationBars = navigation != Look.Dark && !dark
  }

  /** Of those that say something about a bar, the deepest; at one depth what a page says over the page's own default. */
  private fun top(of: (Want) -> Look?): Look? = wanted.filter { of(it) != null }.maxWithOrNull(compareBy<Want> { it.depth }.thenBy { !it.isPage }.thenBy { it.order })?.let(of)

  internal enum class Look { Theme, Dark }

  private class Want(val depth: Int, val isPage: Boolean, val order: Long, val status: Look?, val navigation: Look?)

  companion object {
    private val all = WeakHashMap<Window, SystemBarLooks>()

    fun of(window: Window): SystemBarLooks = all.getOrPut(window) { SystemBarLooks(window) }
  }
}

/** While [on], what lies behind the status bar (and the navigation bar too, with [navigation]) is dark: its icons are light. */
@Composable
fun LightBarIcons(on: Boolean = true, navigation: Boolean = false) {
  if (on) BarLook(SystemBarLooks.Look.Dark, if (navigation) SystemBarLooks.Look.Dark else null, isPage = false)
}

/** A page of the stack: at its depth the bars follow the theme, unless the page says otherwise, whatever lies beneath it. */
@Composable
fun PageBarIcons() = BarLook(SystemBarLooks.Look.Theme, SystemBarLooks.Look.Theme, isPage = true)

@Composable
private fun BarLook(status: SystemBarLooks.Look?, navigation: SystemBarLooks.Look?, isPage: Boolean) {
  val view = LocalView.current
  val depth = LocalBackDepth.current
  DisposableEffect(view, depth, status, navigation, isPage) {
    val window = view.context.activity()?.window
    if (window == null || view.isInEditMode) return@DisposableEffect onDispose { }
    val looks = SystemBarLooks.of(window)
    val want = looks.add(depth, status, navigation, isPage)
    onDispose { looks.remove(want) }
  }
}

private tailrec fun Context.activity(): Activity? = when (this) {
  is Activity -> this
  is ContextWrapper -> baseContext.activity()
  else -> null
}
