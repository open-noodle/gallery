package de.opennoodle.gallery.app

import android.app.Activity
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import androidx.core.graphics.createBitmap
import androidx.lifecycle.ViewModelProvider
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import de.opennoodle.gallery.core.api.TimelineScope
import de.opennoodle.gallery.core.api.TimelineSource
import de.opennoodle.gallery.core.api.TimelineState
import de.opennoodle.gallery.core.model.GeoPoint
import de.opennoodle.gallery.core.model.Policy
import de.opennoodle.gallery.core.model.RemoteId
import de.opennoodle.gallery.core.model.Route
import de.opennoodle.gallery.core.model.RowKey
import de.opennoodle.gallery.core.rest.connect.FindResult
import de.opennoodle.gallery.core.rest.connect.SignInResult
import de.opennoodle.gallery.core.rest.search.TypingModel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeNotNull
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.time.LocalDate
import java.util.UUID
import kotlin.math.abs

/**
 * A photo opened from a searched page stays open, among the search's results, when the window is made again as after a turn
 * (#1474), against a test server (`-e server http://…`, tools/testserver.sh). The library has four photos: one on 1 March, two on
 * 2 March, one on 3 March, the newest; the search asks for 2 March, which leaves the newest out.
 */
class SearchRotationOnDeviceTest {
  private val instrumentation = InstrumentationRegistry.getInstrumentation()
  private val context = instrumentation.targetContext
  private val http = OkHttpClient()
  private val json = "application/json".toMediaType()

  /** The photos' colours, oldest first. */
  private val names = listOf(Color.RED to "red", Color.GREEN to "green", Color.BLUE to "blue", Color.YELLOW to "yellow")

  private fun call(address: String, method: String, path: String, token: String?, body: okhttp3.RequestBody?): String =
    http.newCall(Request.Builder().url("$address/api$path").method(method, body).apply { token?.let { header("Authorization", "Bearer $it") } }.build()).execute().use {
      val text = it.body.string()
      check(it.isSuccessful) { "$method $path ${it.code} $text" }
      text
    }

  private fun parse(text: String) = Json.parseToJsonElement(text).jsonObject

  private fun jpeg(color: Int): ByteArray = ByteArrayOutputStream().also { out ->
    createBitmap(1200, 900).apply { eraseColor(color) }.compress(Bitmap.CompressFormat.JPEG, 90, out)
  }.toByteArray()

  /** A new account and its photos, oldest first, as the server named them. */
  private class Library(val email: String, val token: String, val ids: List<String>)

  private suspend fun library(address: String): Library {
    val admin = parse(call(address, "POST", "/auth/login", null, """{"email":"alice@test.local","password":"password"}""".toRequestBody(json)))["accessToken"]!!.jsonPrimitive.content
    val email = "rotation-${UUID.randomUUID()}@test.local"
    call(address, "POST", "/admin/users", admin, """{"email":"$email","password":"password","name":"Rotation","shouldChangePassword":false}""".toRequestBody(json))
    val token = parse(call(address, "POST", "/auth/login", null, """{"email":"$email","password":"password"}""".toRequestBody(json)))["accessToken"]!!.jsonPrimitive.content
    val taken = listOf("2024-03-01T12:00:00.000Z", "2024-03-02T11:00:00.000Z", "2024-03-02T13:00:00.000Z", "2024-03-03T12:00:00.000Z")
    val colors = names.map { it.first }
    val ids = taken.mapIndexed { i, at ->
      val form = MultipartBody.Builder().setType(MultipartBody.FORM).addFormDataPart("deviceAssetId", "rotation-$i").addFormDataPart("deviceId", "e2e")
        .addFormDataPart("fileCreatedAt", at).addFormDataPart("fileModifiedAt", at)
        .addFormDataPart("assetData", "rotation-$i.jpg", jpeg(colors[i]).toRequestBody("image/jpeg".toMediaType())).build()
      parse(call(address, "POST", "/assets", token, form))["id"]!!.jsonPrimitive.content
    }
    // Read through by the server, so that what is searched is what was uploaded.
    withTimeout(90_000) { while (ids.any { parse(call(address, "GET", "/assets/$it", token, null))["thumbhash"].toString() == "null" }) delay(500) }
    return Library(email, token, ids)
  }

  /**
   * What the middle of the screen shows, where the viewer draws the open photo: the name of the photo's colour, or "none" when it
   * is none of them. A photo's colour says which it is: the one on 2 March at 11:00 is green, the newest yellow.
   */
  private fun shown(): String {
    val shot = instrumentation.uiAutomation.takeScreenshot() ?: return "none"
    val pixel = shot.getPixel(shot.width / 2, shot.height / 2)
    val (name, distance) = names.map { (color, name) ->
      name to abs(Color.red(color) - Color.red(pixel)) + abs(Color.green(color) - Color.green(pixel)) + abs(Color.blue(color) - Color.blue(pixel))
    }.minBy { it.second }
    return if (distance < 90) name else "none"
  }

  /** [shown], once it is [wanted] or after ten seconds of something else. */
  private suspend fun shownWhen(wanted: String): String {
    withTimeoutOrNull(10_000) { while (shown() != wanted) delay(300) }
    return shown()
  }

  /** A search row is keyed by the photo's server id. */
  private fun rowOf(id: String): RowKey = RemoteId.parse(id)!!.let { RowKey(it.high, it.low) }

  private fun TimelineSource?.rows(): List<RowKey> =
    (this?.state?.value as? TimelineState.Ready)?.snapshot?.let { list -> (0 until list.size).map(list::key) }.orEmpty()

  private fun modelOf(activity: MainActivity): MainViewModel {
    var model: MainViewModel? = null
    instrumentation.runOnMainSync { model = ViewModelProvider(activity)[MainViewModel::class.java] }
    return model!!
  }

  /**
   * Searches the page on top for 2 March, opens [chosen] in the viewer over it as [scope], makes the window again, and checks that
   * the same photo is open over the same answer.
   */
  private suspend fun keepsItsPhoto(core: AppCore, chosen: RowKey, scope: () -> TimelineScope) {
    val model = modelOf(shownWindow())
    instrumentation.runOnMainSync { model.navigate { now -> startSearch(core, now, Policy(readOnly = false), dayState(LocalDate.of(2024, 3, 2))) } }
    val page = model.state.value!!.navigation.search!!.page
    withTimeout(30_000) { while (chosen !in core.pageTimelines.shownOn(page).rows()) delay(200) }
    val answer = core.pageTimelines.shownOn(page)
    assertEquals("the two photos of 2 March", 2, answer.rows().size)

    instrumentation.runOnMainSync { core.viewer!!.open(scope(), chosen) }
    assertEquals("opened from the search", "green", shownWhen("green"))

    // The window is made again, as after a turn.
    val window = shownWindow()
    val before = core.viewer
    instrumentation.runOnMainSync { window.recreate() }
    withTimeout(10_000) { while (shownWindow() === window) delay(100) }
    instrumentation.waitForIdleSync()
    withTimeout(10_000) { while (core.viewer == null || core.viewer === before) delay(100) }
    // The new window's viewer stays on its photo past the wait for a first list, after which one that found none closes.
    val until = System.nanoTime() + 11_000_000_000L
    while (System.nanoTime() < until) {
      assertEquals("the new window's viewer is open on the photo that was", chosen, openedIn(core))
      delay(500)
    }
    assertEquals("the photo that was open, not another", "green", shownWhen("green"))
    assertSame("the same answer, not asked again", answer, core.pageTimelines.shownOn(page))
  }

  /** The row the viewer of the window shown now has open; null when it is closed. */
  private fun openedIn(core: AppCore): RowKey? {
    var row: RowKey? = null
    instrumentation.runOnMainSync { row = core.viewer?.opened?.row }
    return row
  }

  private suspend fun signedIn(core: AppCore, address: String, library: Library) {
    core.signIn.signOut()
    val server = (core.signIn.find(address) as FindResult.Found).server
    assertEquals(SignInResult.SignedIn, core.signIn.withPassword(server, library.email, "password"))
    core.appSettings.change { it.copy(introduced = true, readOnly = false) }
    check(core.sync.sync())
  }

  /** The app's window shown now: the app makes its first one again itself when it applies its language. */
  private suspend fun shownWindow(): MainActivity {
    var found: MainActivity? = null
    withTimeout(10_000) {
      while (found == null) {
        instrumentation.runOnMainSync { found = ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(Stage.RESUMED).filterIsInstance<MainActivity>().firstOrNull() }
        if (found == null) delay(100)
      }
    }
    return found!!
  }

  /** Starts the app and waits until its window stays the same for a second and a half, past any it makes again itself. */
  private suspend fun startSteady() {
    start()
    var last: MainActivity? = null
    var since = System.nanoTime()
    withTimeout(20_000) {
      while (true) {
        val now = shownWindow()
        if (now !== last) {
          last = now
          since = System.nanoTime()
        } else if (System.nanoTime() - since > 1_500_000_000L) {
          break
        }
        delay(100)
      }
    }
  }

  private fun start(): Activity = instrumentation.startActivitySync(Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))

  private fun finish() {
    instrumentation.runOnMainSync { ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(Stage.RESUMED).forEach { it.finish() } }
  }

  @Test
  fun a_result_opened_from_a_searched_photos_tab_stays_open_when_the_window_is_made_again(): Unit = runBlocking {
    val address = InstrumentationRegistry.getArguments().getString("server")
    assumeNotNull(address)
    val library = library(address!!)
    val core = (context.applicationContext as GalleryApp).graph.core.await()
    signedIn(core, address, library)
    try {
      startSteady()
      withTimeout(20_000) { while (core.viewer == null) delay(100) }
      keepsItsPhoto(core, rowOf(library.ids[1])) { TimelineScope.Main(core.photos.state.value.view) }
    } finally {
      finish()
      core.signIn.signOut()
    }
  }

  @Test
  fun a_window_that_is_gone_leaves_none_of_its_moves_with_the_search_the_session_keeps(): Unit = runBlocking {
    val address = InstrumentationRegistry.getArguments().getString("server")
    assumeNotNull(address)
    val library = library(address!!)
    val core = (context.applicationContext as GalleryApp).graph.core.await()
    signedIn(core, address, library)
    try {
      startSteady()
      withTimeout(20_000) { while (core.viewer == null) delay(100) }
      val session = core.session!!
      var typing: TypingModel? = null
      instrumentation.runOnMainSync { typing = core.searches.of(session).typing }
      var wired = false
      instrumentation.runOnMainSync { wired = typing!!.back != null }
      assertTrue("typing moves through the window while it is drawn", wired)

      val window = shownWindow()
      instrumentation.runOnMainSync { window.finish() }
      withTimeout(10_000) { while (!window.isDestroyed) delay(100) }
      instrumentation.waitForIdleSync()
      var kept = false
      var left: List<Any?> = emptyList()
      instrumentation.runOnMainSync {
        kept = core.searches.of(session).typing === typing
        left = typing!!.let { listOf(it.back, it.moveScope) }
      }
      assertTrue("the session still keeps its search", kept)
      assertEquals("nothing that leads to the window that is gone", listOf(null, null), left)
    } finally {
      finish()
      core.signIn.signOut()
    }
  }

  @Test
  fun selected_place_and_map_photos_keep_their_actions_when_the_window_is_made_again(): Unit = runBlocking {
    val address = InstrumentationRegistry.getArguments().getString("server")
    assumeNotNull(address)
    val library = library(address!!)
    val location = GeoPoint(38.7223, -9.1393)
    val point = """{"latitude":${location.latitude},"longitude":${location.longitude}}""".toRequestBody(json)
    val cities = library.ids.map { id ->
      parse(call(address, "PUT", "/assets/$id", library.token, point)).getValue("exifInfo").jsonObject.getValue("city").jsonPrimitive.content
    }
    val core = (context.applicationContext as GalleryApp).graph.core.await()
    signedIn(core, address, library)
    val device = UiDevice.getInstance(instrumentation)
    val tile = By.pkg(context.packageName).clazz("android.widget.ImageView").longClickable(true)
    fun photos() = device.findObjects(tile).sortedWith(compareBy({ it.visibleCenter.y }, { it.visibleCenter.x }))
    fun button(tag: String) = checkNotNull(device.wait(Until.findObject(By.res(tag)), 15_000)) { "Missing $tag" }
    try {
      device.setOrientationPortrait()
      startSteady()
      for (route in listOf(Route.Place(cities.distinct().single()), Route.Map(location))) {
        val model = modelOf(shownWindow())
        instrumentation.runOnMainSync { model.navigate { it.push(route) } }
        if (route is Route.Map) {
          val top = button("map-count").visibleCenter
          device.swipe(top.x, top.y, top.x, device.displayHeight / 5, 30)
        }
        check(device.wait(Until.hasObject(tile), 30_000)) { "Missing photos in $route" }
        device.waitForIdle()
        val page = model.state.value!!.navigation.pages.last().id
        suspend fun chosen(count: Int): Set<RemoteId?> {
          val state = checkNotNull(core.pageSelections[page]).selection.state
          val ready = withTimeoutOrNull(5_000) { state.first { it.facts.size == count } }
          checkNotNull(ready) {
            "$route expected $count, selected ${state.value.size} photos: ${photos().map { it.visibleCenter to it.isSelected }}"
          }
          return ready.facts.map { it.ref.remote }.toSet()
        }
        photos().first().longClick()
        button("stop-selecting")
        assertEquals("$route long press", setOf(RemoteId.parse(library.ids.last())), chosen(1))
        photos()[1].click()
        val expected = library.ids.takeLast(2).map { RemoteId.parse(it)!! }.toSet()
        assertEquals("$route before recreation", expected, chosen(2))
        val window = shownWindow()
        instrumentation.runOnMainSync { window.recreate() }
        withTimeout(10_000) { while (shownWindow() === window) delay(100) }
        assertTrue(button("action:Share").isEnabled)
        assertTrue(button("action:AddTo").isEnabled)
        assertEquals("$route after recreation", expected, chosen(2))
        if (route is Route.Map) {
          assertTrue(device.displayHeight > device.displayWidth)
          device.setOrientationLandscape()
          device.waitForIdle()
          assertTrue(device.displayWidth > device.displayHeight)
          assertTrue(button("action:Share").isEnabled)
          assertTrue(button("action:AddTo").isEnabled)
          assertEquals("$route in landscape", expected, chosen(2))
        }
        button("action:Favorite").click()
        check(device.wait(Until.gone(By.res("selection-bar")), 15_000)) { "Selection stayed open in $route" }
        val favorites = library.ids.filter { id -> parse(call(address, "GET", "/assets/$id", library.token, null)).getValue("isFavorite").jsonPrimitive.content == "true" }
        assertEquals("$route", if (route is Route.Place) library.ids.takeLast(2) else emptyList<String>(), favorites)
      }
    } finally {
      finish()
      device.setOrientationNatural()
      device.unfreezeRotation()
      core.signIn.signOut()
    }
  }

  @Test
  fun a_result_opened_from_a_searched_album_stays_open_when_the_window_is_made_again(): Unit = runBlocking {
    val address = InstrumentationRegistry.getArguments().getString("server")
    assumeNotNull(address)
    val library = library(address!!)
    val album = parse(
      call(address, "POST", "/albums", library.token, """{"albumName":"Rotation","assetIds":[${library.ids.joinToString(",") { "\"$it\"" }}]}""".toRequestBody(json)),
    )["id"]!!.jsonPrimitive.content.let { RemoteId.parse(it)!! }
    val core = (context.applicationContext as GalleryApp).graph.core.await()
    signedIn(core, address, library)
    try {
      startSteady()
      withTimeout(20_000) { while (core.viewer == null) delay(100) }
      val model = modelOf(shownWindow())
      instrumentation.runOnMainSync { model.navigate { it.push(Route.Album(album)) } }
      delay(1_000)
      keepsItsPhoto(core, rowOf(library.ids[1])) { TimelineScope.Album(album) }
    } finally {
      finish()
      core.signIn.signOut()
    }
  }
}
