package de.opennoodle.gallery.bench

import android.graphics.Rect
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.BySelector
import androidx.test.uiautomator.StaleObjectException
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.UiObject2
import androidx.test.uiautomator.Until
import java.util.regex.Pattern
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.Parameterized

/**
 * The shell of the build that ships, signed in to a real server, through what Android does to an app: rotation, another window
 * size, another font, the back gesture, the process killed. Run like [ConnectTest]; changes settings of the device and puts
 * them back, so only on an emulator of one's own.
 */
@RunWith(Parameterized::class)
class ShellTest(private val variant: String, private val server: Int, private val hasSpaces: Boolean) {
  private val device = UiDevice.getInstance(InstrumentationRegistry.getInstrumentation())

  private fun shell(command: String) = device.executeShellCommand(command).trim()

  private fun launch() = shell("am start -W -a android.intent.action.MAIN -c android.intent.category.LAUNCHER -n $ACTIVITY")

  private fun find(selector: BySelector): UiObject2 {
    val found = device.wait(Until.findObject(selector), TIMEOUT)
    assertNotNull("$selector", found)
    return found
  }

  private fun tag(tag: String) = find(By.res(tag))

  /** Where it is once it has come to rest: cards and the keyboard move what is below them. */
  private fun tap(tag: String) {
    device.waitForIdle()
    var before: Rect? = null
    repeat(20) {
      try {
        val found = tag(tag)
        val now = found.visibleBounds
        if (now == before) return found.click()
        before = now
      } catch (_: StaleObjectException) {
        // The page was drawn anew between finding and tapping.
        before = null
      }
      Thread.sleep(150)
    }
    tag(tag).click()
  }

  private fun assertGone(tag: String) = assertTrue(tag, device.wait(Until.gone(By.res(tag)), TIMEOUT))

  /** After the first sign-in the app asks for what backup needs. Not what is tested here. */
  private fun arrive() {
    val shown = device.wait(Until.findObject(By.res(Pattern.compile("signed-in|not-now"))), TIMEOUT)
    assertNotNull("signed in", shown)
    if (shown.resourceName == "not-now") shown.click()
    tag("signed-in")
  }

  /** Only into a field that has the focus: the keyboard moves it while it comes, and its own key acts on the one that has it. */
  private fun type(tag: String, text: String) {
    for (attempt in 1..4) {
      try {
        tap(tag)
        if (device.wait(Until.hasObject(By.res(tag).focused(true)), 3_000) != true) continue
        device.waitForIdle()
        tag(tag).text = text
        return
      } catch (e: StaleObjectException) {
        if (attempt == 4) throw e
      }
    }
    fail("$tag does not take the focus")
  }

  @Before
  fun signedIn() {
    val arguments = InstrumentationRegistry.getArguments()
    assumeTrue("not asked for $variant", variant in arguments.getString("servers").orEmpty().split(','))
    device.wakeUp()
    shell("wm dismiss-keyguard")
    shell("pm clear $APP")
    launch()
    type("address", "http://127.0.0.1:${server + (arguments.getString("offset")?.toInt() ?: 0)}")
    tap("next")
    type("email", "alice@test.local")
    type("password", "password")
    device.pressEnter()
    tap("confirm")
    arrive()
    tag("page:Photos")
  }

  @After
  fun asItWas() {
    device.setOrientationNatural()
    device.unfreezeRotation()
    shell("wm size reset")
    shell("wm density reset")
    shell("settings put system font_scale 1.0")
    shell("cmd uimode night no")
    shell("settings put global animator_duration_scale 1")
    shell("pm clear $APP")
  }

  private fun kill() {
    val before = shell("pidof $APP")
    device.pressHome()
    device.wait(Until.gone(By.pkg(APP)), TIMEOUT)
    Thread.sleep(2_000)
    val deadline = System.currentTimeMillis() + TIMEOUT
    while (shell("pidof $APP").isNotEmpty() && System.currentTimeMillis() < deadline) {
      shell("am kill $APP")
      Thread.sleep(200)
    }
    assertEquals("killed", "", shell("pidof $APP"))
    launch()
    device.wait(Until.hasObject(By.pkg(APP)), TIMEOUT)
    assertNotEquals(before, shell("pidof $APP"))
  }

  private fun width(tag: String) = tag(tag).visibleBounds.width()

  private fun scroll(up: Boolean) {
    val x = device.displayWidth / 2
    val (from, to) = if (up) .6f to .4f else .4f to .6f
    device.swipe(x, (device.displayHeight * from).toInt(), x, (device.displayHeight * to).toInt(), 20)
    device.waitForIdle()
  }

  @Test
  fun tabsFoldingAndBack() {
    val slot = if (hasSpaces) "Spaces" else "Albums"
    tag("tab:$slot")
    assertFalse(device.hasObject(By.res("tab:Search")))
    scroll(up = true)
    assertGone("tab:Library")
    tap("tab:Photos")
    tap("tab:Library")
    tag("page:Library")
    assertGone("page:Photos")
    device.pressBack()
    tag("page:Photos")
    tap("tab:$slot")
    tag("page:$slot")
    device.pressBack()
    tag("page:Photos")
    device.pressBack()
    assertTrue("back on Photos leaves", device.wait(Until.gone(By.pkg(APP)), TIMEOUT))
    launch()
    tag("page:Photos")
  }

  @Test
  fun rotationAndResizeKeepThePlace() {
    tap("tab:Library")
    tag("page:Library")
    device.setOrientationLandscape()
    tag("rail")
    tag("page:Library")
    tap("tab:Photos")
    tag("grouping:Years")
    tap("grouping:Months")
    device.setOrientationNatural()
    tag("dock")
    assertTrue("grouping is kept", tag("grouping:Months").isSelected)
    if (hasSpaces) tap("tab:Spaces")
    // A tablet's window, as a fold opens.
    shell("wm size 1600x2560")
    shell("wm density 320")
    if (hasSpaces) tag("tab:Spaces") else assertFalse(device.hasObject(By.res("tab:Spaces")))
    tag("tab:Albums")
    if (hasSpaces) tag("page:Spaces")
    tap("tab:Photos")
    scroll(up = true)
    tag("tab:Library")
    shell("wm size reset")
    shell("wm density reset")
    tag("page:Photos")
  }

  @Test
  fun everythingIsThereAfterTheProcessDied() {
    tap("tab:Library")
    tag("page:Library")
    tap("account")
    tap("settings")
    tap("preferences")
    tag("theme-system")
    kill()
    tag("theme-system")
    device.pressBack()
    tag("advanced")
    device.pressBack()
    tag("page:Library")
    device.pressBack()
    tag("page:Photos")
  }

  @Test
  fun readOnlyModeOutlivesTheProcessAndIsLeftByHolding() {
    tap("tab:Library")
    tag("account").longClick()
    tag("read-only")
    tag("page:Photos")
    assertFalse(tag("tab:Library").isEnabled)
    kill()
    tag("read-only")
    tap("tab:Library")
    tag("page:Photos")
    tag("account").longClick()
    assertGone("read-only")
    tap("tab:Library")
    tag("page:Library")
  }

  @Test
  fun theThemeAndTheBarAreChosen() {
    tap("account")
    tap("settings")
    tap("preferences")
    tag("theme-system")
    assertEquals("only where there are spaces", hasSpaces, device.hasObject(By.res("spaces-in-dock")) || scrolledTo("spaces-in-dock"))
    if (hasSpaces) {
      tap("spaces-in-dock")
      device.pressBack()
      device.pressBack()
      tag("tab:Albums")
      assertFalse(device.hasObject(By.res("tab:Spaces")))
      kill()
      tag("tab:Albums")
    }
  }

  private fun scrolledTo(tag: String): Boolean {
    scroll(up = true)
    return device.hasObject(By.res(tag))
  }

  @Test
  fun theBackGestureFollowsAndCanBeLetGo() {
    tap("account")
    tap("logs")
    tag("page:Logs")
    val y = device.displayHeight / 2
    // Out and back to the edge: nothing is left.
    val out = (0..20).map { android.graphics.Point(it * 20, y) }
    device.swipe((out + out.reversed() + List(5) { android.graphics.Point(0, y) }).toTypedArray(), 5)
    tag("page:Logs")
    assertEquals("whole again", device.displayWidth, width("page:Logs"))
    // The system lets the edge rest between two gestures, longer on a busy machine.
    Thread.sleep(2_000)
    device.swipe(0, y, device.displayWidth / 2, y, 20)
    assertGone("page:Logs")
    tag("page:Photos")
  }

  @Test
  fun theLargestFontInTheDark() {
    shell("settings put system font_scale 2.0")
    shell("cmd uimode night yes")
    for (tab in listOf("Photos", if (hasSpaces) "Spaces" else "Albums", "Library")) {
      tap("tab:$tab")
      tag("page:$tab")
      val bounds = tag("tab:$tab").visibleBounds
      assertTrue("$bounds", bounds.left >= 0 && bounds.right <= device.displayWidth)
    }
    tap("account")
    tag("account-sheet").scroll(androidx.test.uiautomator.Direction.DOWN, 3f)
    tag("licenses")
    tap("licenses")
    tag("licenses-list")
    find(By.textContains("Apache"))
  }

  @Test
  fun settingsHaveTwoPanesInAWideWindow() {
    shell("wm size 1600x2560")
    shell("wm density 320")
    tap("account")
    tap("settings")
    tag("detail")
    tag("theme-system")
    tap("advanced")
    tag("read-only-switch")
    tag("preferences")
    device.pressBack()
    tag("page:Photos")
  }

  @Test
  fun withAnimationsRemovedEverythingIsThereAtOnce() {
    shell("settings put global animator_duration_scale 0")
    tap("tab:Library")
    tag("page:Library")
    scroll(up = true)
    assertGone("tab:Photos")
    tap("tab:Library")
    tap("tab:Photos")
    tag("page:Photos")
    tap("account")
    tap("logs")
    tag("page:Logs")
    device.pressBack()
    tag("page:Photos")
  }

  companion object {
    private const val APP = "de.opennoodle.gallery.preview"
    private const val ACTIVITY = "$APP/de.opennoodle.gallery.app.MainActivity"
    private const val TIMEOUT = 15_000L

    @JvmStatic
    @Parameterized.Parameters(name = "{0}")
    fun variants() = listOf(arrayOf<Any>("gallery", 24_811, true), arrayOf<Any>("immich", 24_813, false))
  }
}
