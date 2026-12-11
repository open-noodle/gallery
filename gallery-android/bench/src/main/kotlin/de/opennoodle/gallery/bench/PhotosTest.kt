package de.opennoodle.gallery.bench

import android.graphics.Rect
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.BySelector
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.UiObject2
import androidx.test.uiautomator.Until
import org.junit.After
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test

/**
 * Photos in the build that ships, signed in to a real server that has some: they arrive, zoom, turn, are selected, and are there
 * after the process died. Run like [ShellTest], with `-P…runnerArguments.photos=PORT` of a server whose
 * alice has photos.
 */
class PhotosTest {
  private val device = UiDevice.getInstance(InstrumentationRegistry.getInstrumentation())
  private val port = InstrumentationRegistry.getArguments().getString("photos")?.toInt() ?: 0

  private fun shell(command: String) = device.executeShellCommand(command).trim()

  private fun launch() = shell("am start -W -a android.intent.action.MAIN -c android.intent.category.LAUNCHER -n $ACTIVITY")

  private fun find(selector: BySelector): UiObject2 = device.wait(Until.findObject(selector), TIMEOUT).also { assertNotNull("$selector", it) }

  private fun tag(tag: String) = find(By.res(tag))

  private fun type(tag: String, text: String) {
    tag(tag).click()
    tag(tag).text = text
  }

  private fun grid() = find(By.clazz("android.widget.GridView"))

  private val photo = By.clazz("android.widget.ImageView").descStartsWith("Image")

  private fun photos(): List<UiObject2> = device.wait(Until.findObjects(photo), TIMEOUT).orEmpty()

  @Before
  fun signedIn() {
    assumeTrue("no server with photos", port != 0)
    device.wakeUp()
    shell("wm dismiss-keyguard")
    shell("pm clear $APP")
    launch()
    type("address", "http://127.0.0.1:$port")
    tag("next").click()
    type("email", "alice@test.local")
    type("password", "password")
    device.pressEnter()
    tag("confirm").click()
    tag("page:Photos")
  }

  @After
  fun asItWas() {
    device.setOrientationNatural()
    device.unfreezeRotation()
    shell("pm clear $APP")
  }

  private fun kill() {
    device.pressHome()
    device.wait(Until.gone(By.pkg(APP)), TIMEOUT)
    Thread.sleep(2_000)
    val deadline = System.currentTimeMillis() + TIMEOUT
    while (shell("pidof $APP").isNotEmpty() && System.currentTimeMillis() < deadline) {
      shell("am kill $APP")
      Thread.sleep(200)
    }
    launch()
  }

  @Test
  fun photosArriveZoomTurnAndAreThereAgain() {
    val first = photos()
    assertTrue("${first.size} photos", first.size >= 8)
    val newest = first.minWith(compareBy({ it.visibleBounds.top }, { it.visibleBounds.left })).contentDescription
    assertTrue(newest, newest.contains("Favorite"))
    assertTrue("the space's are marked", device.wait(Until.hasObject(By.clazz("android.widget.ImageView").descContains("In a space")), TIMEOUT))
    // Smaller photos, from the menu: the way without two fingers.
    tag("display-options").click()
    find(By.res("display:Smaller photos")).click()
    device.pressBack()
    device.wait(Until.hasObject(photo), TIMEOUT)
    Thread.sleep(1_000)
    assertTrue("${photos().size} at once", photos().size > first.size)
    // Two fingers make them larger again.
    grid().pinchOpen(.6f, 800)
    Thread.sleep(1_500)
    device.setOrientationLandscape()
    assertTrue(photos().isNotEmpty())
    device.setOrientationNatural()
    assertTrue(photos().isNotEmpty())
  }

  @Test
  fun aPlaceIsKeptWhenTheProcessDies() {
    photos()
    repeat(2) {
      grid().fling(androidx.test.uiautomator.Direction.DOWN)
      device.waitForIdle()
    }
    Thread.sleep(1_500)
    val before = photos().associate { it.contentDescription to Rect(it.visibleBounds) }
    kill()
    val deadline = System.currentTimeMillis() + TIMEOUT
    var same = 0
    while (System.currentTimeMillis() < deadline && same == 0) {
      same = photos().count { before[it.contentDescription]?.let { was -> kotlin.math.abs(was.top - it.visibleBounds.top) < 12 } == true }
    }
    assertTrue(
      "$same are where they were.\nbefore ${before.entries.joinToString("\n")}\nnow ${photos().joinToString("\n") { "${it.contentDescription} ${it.visibleBounds}" }}",
      same >= before.size / 2,
    )
  }

  @Test
  fun aSelectionIsMadeAndLeft() {
    val some = photos()
    some[0].longClick()
    tag("clear-selection")
    photos()[1].click()
    find(By.descContains("2 selected"))
    device.pressBack()
    assertTrue(device.wait(Until.gone(By.res("clear-selection")), TIMEOUT))
    tag("dock")
  }

  /** Megabytes, by what Android itself counts. */
  private fun pss(): Int =
    Regex("TOTAL(?: PSS)?:?\\s+(\\d+)").find(shell("dumpsys meminfo $APP"))!!.groupValues[1].toInt() / 1024

  @Test
  fun itTakesLittleInTheBackgroundAndIsThereAgain() {
    val first = photos().map { it.contentDescription }
    repeat(3) {
      grid().fling(androidx.test.uiautomator.Direction.DOWN)
      device.waitForIdle()
    }
    Thread.sleep(2_000)
    val front = pss()
    device.pressHome()
    device.wait(Until.gone(By.pkg(APP)), TIMEOUT)
    Thread.sleep(8_000)
    val back = pss()
    android.util.Log.i("GalleryPhotos", "$front MB in front, $back MB in the background")
    assertTrue("$back MB in the background", back <= 200)
    shell("am send-trim-memory $APP COMPLETE")
    launch()
    assertTrue(photos().isNotEmpty())
    tag("tab:Photos").click()
    assertTrue(device.wait(Until.hasObject(By.desc(first.first())), TIMEOUT))
  }

  private companion object {
    const val APP = "de.opennoodle.gallery.preview"
    const val ACTIVITY = "$APP/de.opennoodle.gallery.app.MainActivity"
    const val TIMEOUT = 20_000L
  }
}
