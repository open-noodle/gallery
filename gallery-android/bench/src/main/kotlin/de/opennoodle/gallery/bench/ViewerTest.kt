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
 * The viewer in the build that ships, signed in to a real server whose alice has photos, a stack and a video: a photo opens out of
 * its tile, pages, is made a favorite on the server, plays, and is open again after the process died. Run like [PhotosTest], with
 * `-P…runnerArguments.photos=PORT`.
 */
class ViewerTest {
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

  private fun open(index: Int = 1): UiObject2 {
    photos()[index].click()
    return tag("viewer")
  }

  @Test
  fun aPhotoOpensPagesAndGoesBackToItsTile() {
    open()
    tag("viewer-pages").swipe(androidx.test.uiautomator.Direction.LEFT, .8f)
    Thread.sleep(800)
    tag("bar:Share")
    device.pressBack()
    assertTrue("closed", device.wait(Until.gone(By.res("viewer")), TIMEOUT))
    assertTrue(photos().isNotEmpty())
  }

  @Test
  fun aHeartReachesTheServer() {
    open(index = 5)
    val heart = tag("viewer-favorite")
    val before = heart.contentDescription
    heart.click()
    // The server confirmed it, and the list says so: the heart turns.
    assertTrue("$before stays", device.wait(Until.hasObject(By.res("viewer-favorite").desc(if (before == "Favorite") "Unfavorite" else "Favorite")), TIMEOUT))
    tag("viewer-favorite").click()
    assertTrue(device.wait(Until.hasObject(By.res("viewer-favorite").desc(before)), TIMEOUT))
  }

  @Test
  fun theVideoPlaysWithItsControls() {
    photos()
    find(By.clazz("android.widget.ImageView").descStartsWith("Video")).click()
    tag("viewer")
    // It opens without its controls; a tap brings them.
    Thread.sleep(1_000)
    tag("viewer-pages").click()
    tag("viewer-video")
    tag("viewer-play")
  }

  @Test
  fun theOpenPhotoIsThereAfterTheProcessDied() {
    open(index = 2)
    tag("viewer-pages").swipe(androidx.test.uiautomator.Direction.LEFT, .8f)
    Thread.sleep(1_000)
    kill()
    // What's new may come first after a start, in a window of its own.
    device.wait(Until.findObject(By.text("Ok")), 5_000)?.click()
    tag("viewer")
    device.pressBack()
    assertTrue(device.wait(Until.gone(By.res("viewer")), TIMEOUT))
    tag("page:Photos")
  }

  private companion object {
    const val APP = "de.opennoodle.gallery.preview"
    const val ACTIVITY = "$APP/de.opennoodle.gallery.app.MainActivity"
    const val TIMEOUT = 20_000L
  }
}
