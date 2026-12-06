package de.opennoodle.gallery.ui.design.shell

import android.app.Activity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The bars' icons are decided in one place for the window (owner, 2026-12-06: a space's dark cover left them light on the light
 * People page opened above it, and on the album's photo picker): the deepest page that says anything wins, a page that says nothing
 * has the theme's, and pages may go in any order.
 */
@RunWith(AndroidJUnit4::class)
class BarIconsTest {
  @get:Rule val compose = createComposeRule()

  private lateinit var bars: WindowInsetsControllerCompat
  private lateinit var activity: Activity

  /** A tab whose header is over photos, and the pages of the stack above it: what each one asks for. */
  private var tabOverPhotos by mutableStateOf(false)
  private var pages by mutableStateOf(listOf<Boolean>())
  private var viewer by mutableStateOf(false)
  private var extra by mutableStateOf(false)

  private fun show() = compose.setContent {
    val view = LocalView.current
    activity = view.context as Activity
    bars = WindowCompat.getInsetsController(activity.window, view)
    LightBarIcons(tabOverPhotos)
    if (extra) LightBarIcons()
    pages.forEachIndexed { index, dark ->
      CompositionLocalProvider(LocalBackDepth provides index + 1) {
        PageBarIcons()
        LightBarIcons(dark)
      }
    }
    if (viewer) CompositionLocalProvider(LocalBackDepth provides 1000) { LightBarIcons(navigation = true) }
  }

  /** Dark icons: what is behind the bar is light. */
  private fun darkIcons() = compose.runOnIdle { bars.isAppearanceLightStatusBars }
  private fun darkNavigationIcons() = compose.runOnIdle { bars.isAppearanceLightNavigationBars }

  @Test
  fun `a light page opened above a dark cover has dark icons, and the cover's come back when it goes`() {
    show()
    compose.runOnIdle { SystemBarLooks.of(activity.window).theme(dark = false) }
    assertEquals("the theme's", true, darkIcons())
    // Given a space whose page opens on its dark cover.
    pages = listOf(true)
    assertEquals(false, darkIcons())
    // When its People page, light, opens above it.
    pages = listOf(true, false)
    assertEquals("the page on top decides", true, darkIcons())
    // When it goes, the cover's look is back.
    pages = listOf(true)
    assertEquals(false, darkIcons())
    // And with the space's page gone too, the theme's.
    pages = emptyList()
    assertEquals(true, darkIcons())
  }

  @Test
  fun `the header over photos of a tab is under any page above it`() {
    show()
    compose.runOnIdle { SystemBarLooks.of(activity.window).theme(dark = false) }
    tabOverPhotos = true
    assertEquals(false, darkIcons())
    pages = listOf(false)
    assertEquals(true, darkIcons())
    pages = emptyList()
    assertEquals(false, darkIcons())
  }

  @Test
  fun `asked twice and let go in either order, nothing is left behind`() {
    show()
    compose.runOnIdle { SystemBarLooks.of(activity.window).theme(dark = false) }
    tabOverPhotos = true
    extra = true
    assertEquals(false, darkIcons())
    // The first one goes first: what it found when it came must not be put back.
    tabOverPhotos = false
    assertEquals(false, darkIcons())
    extra = false
    assertEquals(true, darkIcons())
  }

  @Test
  fun `the viewer over everything has light icons on both bars, and a theme that changes meanwhile is had after`() {
    show()
    compose.runOnIdle { SystemBarLooks.of(activity.window).theme(dark = false) }
    pages = listOf(false)
    viewer = true
    assertEquals(false, darkIcons())
    assertEquals(false, darkNavigationIcons())
    compose.runOnIdle { SystemBarLooks.of(activity.window).theme(dark = true) }
    assertEquals(false, darkIcons())
    viewer = false
    assertEquals("the dark theme's", false, darkIcons())
    assertEquals(false, darkNavigationIcons())
    compose.runOnIdle { SystemBarLooks.of(activity.window).theme(dark = false) }
    assertEquals(true, darkIcons())
    assertEquals(true, darkNavigationIcons())
  }
}
