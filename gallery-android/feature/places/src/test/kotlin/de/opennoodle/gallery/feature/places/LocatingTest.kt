package de.opennoodle.gallery.feature.places

import android.Manifest
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.compose.runtime.Composable
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.opennoodle.gallery.core.model.GeoPoint
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf

/** map_utils_location_permission_test.dart, for the one place where it is now. */
@RunWith(AndroidJUnit4::class)
class LocatingTest {
  @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

  private val whereabouts = FakeWhereabouts()
  private var wasAsked = false
  private val found = ArrayList<GeoPoint?>()
  private var asked = 0
  private lateinit var locating: Locating

  @Composable
  private fun Content() = Window {
    locating = rememberLocating(whereabouts, { wasAsked }, { asked++; wasAsked = true }) { found += it }
  }

  private fun begin() {
    compose.setContent { Content() }
    compose.runOnIdle { locating.begin() }
    compose.waitForIdle()
  }

  private fun started() = shadowOf(compose.activity).nextStartedActivity

  @Test
  fun `the steps`() {
    for (isAllowed in listOf(true, false)) for (wasAsked in listOf(true, false)) for (explains in listOf(true, false)) {
      assertEquals("off comes first", LocateStep.TurnOn, locateStep(false, isAllowed, wasAsked, explains))
      val on = locateStep(true, isAllowed, wasAsked, explains)
      assertEquals(
        when {
          isAllowed -> LocateStep.Locating
          wasAsked && !explains -> LocateStep.ExplainAndOpenSettings
          else -> LocateStep.ExplainAndAsk
        },
        on,
      )
    }
  }

  @Test
  fun `allowed, it is told without a word`() {
    begin()
    assertEquals(listOf<GeoPoint?>(GeoPoint(47.0, 8.0)), found)
    compose.onAllNodesWithTag("confirm").assertCountEquals(0)
  }

  @Test
  fun `what cannot be told is said so`() {
    whereabouts.at = null
    begin()
    assertEquals(listOf<GeoPoint?>(null), found)
  }

  @Test
  fun `Android is asked only after it was said why, and only on a yes`() {
    whereabouts.isAllowed = false
    begin()
    assertEquals(0, asked)
    assertNull(started())
    compose.onNodeWithTag("other").performClick()
    compose.waitForIdle()
    assertEquals("no is no", 0, asked)
    compose.runOnIdle { locating.begin() }
    compose.onNodeWithTag("confirm").performClick()
    compose.waitForIdle()
    assertEquals(1, asked)
    val asking = shadowOf(compose.activity).lastRequestedPermission
    assertEquals(setOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION), asking.requestedPermissions.toSet())
    assertEquals(emptyList<GeoPoint?>(), found)
    // It was asked a moment ago, and Android will not ask again.
    compose.runOnIdle { locating.begin() }
    assertEquals(LocateStep.ExplainAndOpenSettings, compose.runOnIdle { locating.step })
  }

  @Test
  fun `where Android asks no more, its settings open, after it was said why and on a yes alone`() {
    whereabouts.isAllowed = false
    wasAsked = true
    begin()
    assertNull(started())
    compose.onNodeWithTag("other").performClick()
    compose.waitForIdle()
    assertNull("no is no", started())
    compose.runOnIdle { locating.begin() }
    compose.onNodeWithTag("confirm").performClick()
    compose.waitForIdle()
    assertEquals(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, started().action)
  }

  @Test
  fun `location that is off for the whole phone leads to its switch, on a yes`() {
    whereabouts.isOn = false
    begin()
    assertNull(started())
    compose.onNodeWithTag("confirm").performClick()
    compose.waitForIdle()
    assertEquals(Settings.ACTION_LOCATION_SOURCE_SETTINGS, started().action)
    assertEquals(0, asked)
  }

  @Test
  fun `a question that was open is open again`() {
    whereabouts.isOn = false
    val restored = StateRestorationTester(compose)
    restored.setContent { Content() }
    compose.runOnIdle { locating.begin() }
    compose.waitForIdle()
    restored.emulateSavedInstanceStateRestore()
    compose.onAllNodesWithTag("confirm").assertCountEquals(1)
    assertTrue(found.isEmpty())
  }
}
