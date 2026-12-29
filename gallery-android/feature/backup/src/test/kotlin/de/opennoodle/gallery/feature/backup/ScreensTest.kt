package de.opennoodle.gallery.feature.backup

import de.opennoodle.gallery.ui.motion.Haptic
import android.view.View
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performScrollToNode
import androidx.core.view.drawToBitmap
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.opennoodle.gallery.core.api.AlbumSelection
import de.opennoodle.gallery.core.api.BackupCursor
import de.opennoodle.gallery.core.api.DeviceAccess
import de.opennoodle.gallery.core.api.DeviceAlbum
import de.opennoodle.gallery.core.api.DeviceAlbumId
import de.opennoodle.gallery.core.api.MediaAccess
import de.opennoodle.gallery.core.backup.BackupGroup
import de.opennoodle.gallery.core.backup.BackupPhoto
import de.opennoodle.gallery.core.backup.BackupPhotos
import de.opennoodle.gallery.core.backup.GlobalReason
import de.opennoodle.gallery.core.backup.PhotoReason
import de.opennoodle.gallery.core.backup.VerifyGroup
import de.opennoodle.gallery.core.backup.VerifyProgress
import de.opennoodle.gallery.core.backup.VerifyResult
import de.opennoodle.gallery.core.model.DeviceKey
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** What the screens do. */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w1300dp-h1300dp-mdpi")
class ScreensTest {
  @get:Rule val compose = createComposeRule()

  private val done = mutableListOf<String>()
  private lateinit var view: View

  private fun node(tag: String) = compose.onNodeWithTag(tag)
  private fun tap(tag: String) = node(tag).performClick()
  private fun gone(tag: String) = assertEquals(tag, 0, compose.onAllNodesWithTag(tag).fetchSemanticsNodes().size)

  private val status = object : StatusActions {
    override fun open(part: BackupPart) { done += "open $part" }
    override fun remedy(remedy: Remedy) { done += "$remedy" }
    override fun fix(problem: Problem) { done += "fix $problem" }
    override fun back() { done += "back" }
  }

  private var state by mutableStateOf(StatusState(States.getValue("done").first))

  private fun status(name: String, setup: Setup = Setup.Phone, reduced: Boolean = false) {
    state = StatusState(States.getValue(name).first, States.getValue(name).second, canBackUpNow = true)
    compose.setContent { Window(setup, reduced, { view = it }) { BackupScreen(state, status) } }
    compose.waitForIdle()
  }

  // The status

  @Test
  fun `the sentence is read as one, as a heading, and when it changes`() {
    status("uploading")
    val sentence = node("sentence").fetchSemanticsNode().config
    assertEquals("Backing up 132 photos", sentence[SemanticsProperties.ContentDescription].single())
    assertTrue(SemanticsProperties.Heading in sentence && SemanticsProperties.LiveRegion in sentence)
  }

  @Test
  fun `a count is read with its row, and leads to the list`() {
    status("uploading")
    val list = node("body")
    list.performScrollToNode(hasTestTag("group:Waiting"))
    val row = node("group:Waiting").fetchSemanticsNode().config
    assertEquals("132", row[SemanticsProperties.StateDescription])
    assertTrue(row[SemanticsProperties.Text].map { it.text }.containsAll(listOf("Waiting", "Newest first")))
    node("group:Waiting").performScrollTo()
    tap("group:Waiting")
    node("more-waiting").performScrollTo()
    tap("more-waiting")
    assertEquals(List(2) { "open Photos(group=Waiting)" }, done)
    gone("group:Failed")
  }

  @Test
  fun `every remedy and every fix is done`() {
    status("off")
    val wanted = ArrayList<String>()
    for ((name, pair) in States) {
      val (situation, system) = pair
      compose.runOnIdle { state = StatusState(situation, system, canBackUpNow = true) }
      compose.waitForIdle()
      say(situation).remedy?.let {
        node("remedy:$it").performScrollTo().performClick()
        wanted += "$it"
      }
      for (problem in problems(situation, system)) {
        if (problem.words.button == null) continue
        node("body").performScrollToNode(hasTestTag("problem:$problem"))
        node("fix:$problem").performScrollTo().performClick()
        wanted += "fix $problem"
      }
      assertEquals(name, wanted, done)
    }
  }

  @Test
  fun `backing up against the rules is only offered where it can be`() {
    status("battery")
    node("remedy:BackUpNow").assertIsDisplayed()
    compose.runOnIdle { state = state.copy(canBackUpNow = false) }
    compose.waitForIdle()
    gone("remedy:BackUpNow")
  }

  @Test
  fun `the rest of the page leads where it says`() {
    status("done")
    for (tag in listOf("albums", "verify", "open-options")) {
      node("body").performScrollToNode(hasTestTag(tag))
      node(tag).performScrollTo().performClick()
    }
    tap("options")
    tap("back")
    assertEquals(listOf("open Albums", "open Verify", "open Options", "open Options", "back"), done)
  }

  @Test
  fun `the end of a backup is felt once, and only when somebody saw it coming`() {
    status("done")
    assertEquals("it was done before", -1, view.lastHaptic)
    for (name in listOf("offline-done", "done", "failed", "done")) {
      compose.runOnIdle { state = StatusState(States.getValue(name).first) }
      compose.waitForIdle()
      assertEquals(name, -1, view.lastHaptic)
    }
    for (name in listOf("uploading", "confirming", "done")) {
      compose.runOnIdle { state = StatusState(States.getValue(name).first) }
      compose.waitForIdle()
    }
    assertEquals(Haptic.Confirm.constant(), view.lastHaptic)
  }

  @Test
  fun `the speed is said while something is on its way`() {
    status("uploading")
    compose.runOnIdle { state = state.copy(speed = 2_400_000) }
    compose.waitForIdle()
    assertEquals("2.4 MB per second.", node("speed").fetchSemanticsNode().config[SemanticsProperties.Text].single().text)
    assertFalse(node("detail").fetchSemanticsNode().config[SemanticsProperties.Text].single().text.contains("per second"))
    compose.runOnIdle { state = StatusState(States.getValue("queued").first, speed = 2_400_000) }
    compose.waitForIdle()
    compose.onNodeWithText("They go next.").assertExists()
    gone("speed")
  }

  @Test
  fun `the speed has a line of its own, so the card keeps its height as it comes and goes`() {
    status("uploading")
    val hero = compose.onNodeWithTag("hero")
    val without = hero.fetchSemanticsNode().size.height
    node("speed").assertExists()
    compose.runOnIdle { state = state.copy(speed = 2_400_000) }
    compose.waitForIdle()
    assertEquals(without, hero.fetchSemanticsNode().size.height)
    compose.runOnIdle { state = state.copy(speed = 987_654_321) }
    compose.waitForIdle()
    assertEquals(without, hero.fetchSemanticsNode().size.height)
  }

  @Test
  fun `how far back the backup is and the dates on the photos keep their height, whatever they say`() {
    for (setup in listOf(Setup.Phone, Setup.Font200)) assertEquals(setup.name, 1, heights(setup).size)
  }

  private var months by mutableStateOf<Pair<Setup, Situation>?>(null)

  /** Of the hero and the photos on their way, with long and short months, and with a photo whose date nobody knows. */
  private fun heights(setup: Setup): Set<Pair<Int, Int>> {
    val uploading = States.getValue("uploading").first
    if (months == null) {
      months = setup to uploading
      compose.setContent { months?.let { (setup, situation) -> key(setup) { Window(setup) { BackupScreen(StatusState(situation), status) } } } }
    }
    return listOf(NOVEMBER, NOVEMBER - 62 * DAY, NOVEMBER - 190 * DAY, null).map { at ->
      months = setup to uploading.copy(
        status = uploading.status!!.let { s -> s.copy(newestLeft = at ?: NOVEMBER, uploading = s.uploading.map { it.copy(createdAt = at) }) },
      )
      compose.waitForIdle()
      val hero = node("hero").fetchSemanticsNode().size.height
      node("body").performScrollToNode(hasTestTag("sending"))
      hero to node("sending").fetchSemanticsNode().size.height
    }.toSet()
  }

  @Test
  fun `a photo on its way is read with how far it is and when it was taken`() {
    status("uploading")
    node("body").performScrollToNode(hasTestTag("sending"))
    compose.onNodeWithContentDescription("IMG_0.jpg, 25 percent sent, Nov 15, 2025").assertExists()
    assertEquals("Working through November 2025", node("reach").fetchSemanticsNode().config[SemanticsProperties.Text].single().text)
    compose.runOnIdle { state = StatusState(States.getValue("done").first) }
    compose.waitForIdle()
    gone("reach")
  }

  @Test
  fun `the speed's digits are all as wide`() {
    assertTrue(speedStyle(androidx.compose.ui.text.TextStyle()).fontFeatureSettings!!.contains("tnum"))
  }

  private var sentence by mutableStateOf("Backing up 132 photos" to Case.Uploading)

  private fun sentences(reduced: Boolean) {
    compose.setContent { Window(reduced = reduced, onView = { view = it }) { Sentence(sentence.first, sentence.second, Modifier.testTag("sentence")) } }
    compose.waitForIdle()
    compose.mainClock.autoAdvance = false
  }

  private fun drawn() = compose.runOnUiThread { view.drawToBitmap() }

  private fun change(text: String, case: Case, after: Long) {
    compose.runOnIdle { sentence = text to case }
    pass(32)
    pass(after)
  }

  private fun pass(millis: Long) {
    compose.mainClock.advanceTimeBy(millis)
    compose.waitForIdle()
  }

  private fun said() = node("sentence").fetchSemanticsNode().config[SemanticsProperties.ContentDescription].single()

  @Test
  fun `another sentence is said at once, and fades in over the one before`() {
    sentences(reduced = false)
    change("All 12 photos are backed up", Case.Done, 80)
    assertEquals("All 12 photos are backed up", said())
    val before = drawn()
    pass(2_000)
    assertFalse("it was on its way", before.sameAs(drawn()))
  }

  @Test
  fun `an interrupted sentence goes on to the newest one`() {
    sentences(reduced = false)
    change("Making sure", Case.Confirming, 60)
    change("All 12 photos are backed up", Case.Done, 60)
    change("Backing up 1 photo", Case.Uploading, 2_000)
    assertEquals("Backing up 1 photo", said())
    val end = drawn()
    pass(2_000)
    assertTrue("at rest", end.sameAs(drawn()))
  }

  @Test
  fun `a number rolls within its sentence, and only fades without motion`() {
    sentences(reduced = false)
    change("Backing up 131 photos", Case.Uploading, 60)
    val rolling = drawn()
    pass(2_000)
    assertFalse(rolling.sameAs(drawn()))
    assertEquals("Backing up 131 photos", said())
  }

  @Test
  fun `without motion the number is there soon`() {
    sentences(reduced = true)
    change("Backing up 131 photos", Case.Uploading, 200)
    val soon = drawn()
    pass(2_000)
    assertTrue(soon.sameAs(drawn()))
  }

  @Test
  fun `when backup ran can be opened and stays open`() {
    val restoration = StateRestorationTester(compose)
    state = StatusState(States.getValue("background-limits").first, States.getValue("background-limits").second)
    restoration.setContent { Window { BackupScreen(state, status) } }
    node("body").performScrollToNode(hasTestTag("runs"))
    node("runs").performScrollTo().performClick()
    compose.onNodeWithText("Android says").assertExists()
    restoration.emulateSavedInstanceStateRestore()
    node("body").performScrollToNode(hasTestTag("runs"))
    compose.onNodeWithText("Android says").assertExists()
  }

  // Albums

  private var albums by mutableStateOf<List<DeviceAlbum>?>(SomeAlbums)

  private val albumActions = object : AlbumActions {
    override fun choose(choices: Map<DeviceAlbumId, AlbumSelection>) {
      done += choices.map { "${it.key.bucketId} ${it.value}" }.joinToString(prefix = "choose ")
      albums = albums?.map { album -> choices[album.id]?.let { album.copy(selection = it) } ?: album }
    }

    override fun view(album: DeviceAlbum) { done += "view ${album.name}" }
    override fun done() { done += "done" }
    override fun back() { done += "back" }
  }

  private fun albums(turnsOn: Boolean = true) = compose.setContent { Window { AlbumsScreen(AlbumsState(albums, turnsOn), albumActions) } }

  @Test
  fun `each album has three choices, all of them in sight`() {
    albums()
    node("choice:Camera:On").assertIsSelected()
    tap("choice:Screenshots:On")
    tap("choice:Camera:Out")
    tap("choice:Camera:Out")
    tap("choice:Screenshots:Off")
    assertEquals(listOf("choose Screenshots Selected", "choose Camera Excluded", "choose Screenshots None"), done)
    assertEquals("Camera: Leave out, of backup and of the timeline", node("choice:Camera:Out").fetchSemanticsNode().config[SemanticsProperties.ContentDescription].single())
  }

  @Test
  fun `all at once, one by one from the chips, and what was left out stays so`() {
    albums()
    gone("chips")
    tap("select-all")
    assertEquals("choose Screenshots Selected, WhatsApp Images Selected, WhatsApp Video Selected, Instagram Selected", done.single())
    node("chip:Instagram").performClick()
    tap("deselect-all")
    assertEquals(listOf("choose Instagram None", "choose Camera None, Screenshots None, WhatsApp Images None, WhatsApp Video None"), done.drop(1))
    node("select-all").assertIsEnabled()
    node("deselect-all").assertIsNotEnabled()
  }

  @Test
  fun `turning backup on needs an album, changing the choice does not`() {
    albums = SomeAlbums.map { it.copy(selection = AlbumSelection.None) }
    var turnsOn by mutableStateOf(true)
    compose.setContent { Window { AlbumsScreen(AlbumsState(albums, turnsOn), albumActions) } }
    node("albums-done").assertIsNotEnabled()
    turnsOn = false
    compose.waitForIdle()
    tap("albums-done")
    tap("view:Camera")
    assertEquals(listOf("done", "view Camera"), done)
  }

  @Test
  fun `a phone without albums says so`() {
    albums = emptyList()
    albums()
    node("no-albums").assertIsDisplayed()
    gone("select-all")
  }

  // Options

  private val optionActions = object : OptionsActions {
    override fun setEnabled(on: Boolean) { done += "on $on" }
    override fun setPhotosOnMobileData(on: Boolean) { done += "photos $on" }
    override fun setVideosOnMobileData(on: Boolean) { done += "videos $on" }
    override fun setChargingOnly(on: Boolean) { done += "charging $on" }
    override fun setDelay(seconds: Int) { done += "delay $seconds" }
    override fun setStaleNotice(on: Boolean) { done += "stale $on" }
    override fun openAlbums() { done += "albums" }
    override fun setSyncAlbums(on: Boolean) { done += "sync albums $on" }
    override fun organizeNow() { done += "organize" }
    override fun allowNotifications() { done += "allow" }
    override fun openChannel(channel: NoticeChannel) { done += "$channel" }
    override fun back() { done += "back" }
  }

  private val options = BackupOptions(true, false, true, BackgroundRules(false, 30), "Camera", staleNotice = true, notifications = true)

  @Test
  fun `every option is set`() {
    compose.setContent { Window { OptionsScreen(options, optionActions) } }
    node("mobile-photos").assertIsOff()
    node("mobile-videos").assertIsOn()
    node("delay:30").assertIsSelected()
    for (tag in listOf("enabled", "mobile-photos", "mobile-videos", "charging", "delay:600", "albums", "stale-notice", "channel:Progress", "channel:Problems")) node(tag).performScrollTo().performClick()
    assertEquals(listOf("on false", "photos true", "videos false", "charging true", "delay 600", "albums", "stale false", "Progress", "Problems"), done)
    gone("allow-notifications")
  }

  @Test
  fun `with backup off there is nothing to choose, and without notifications nothing to hear`() {
    var shown by mutableStateOf(options.copy(enabled = false))
    compose.setContent { Window { OptionsScreen(shown, optionActions) } }
    for (tag in listOf("mobile-photos", "mobile-videos", "charging", "delay:5", "stale-notice")) node(tag).assertIsNotEnabled()
    node("enabled").assertIsEnabled()
    shown = options.copy(notifications = false, background = null)
    compose.waitForIdle()
    gone("charging")
    gone("delay:30")
    node("stale-notice").assertIsNotEnabled()
    node("allow-notifications").performScrollTo().performClick()
    assertEquals(listOf("allow"), done)
  }

  @Test
  fun `albums go into server albums only when chosen, and organizing says how far it came`() {
    var shown by mutableStateOf(options)
    compose.setContent { Window { OptionsScreen(shown, optionActions) } }
    node("sync-albums").performScrollTo().assertIsOff()
    gone("organize")
    node("sync-albums").performClick()
    shown = options.copy(syncAlbums = true)
    compose.waitForIdle()
    node("organize").performScrollTo().performClick()
    assertEquals(listOf("sync albums true", "organize"), done)
    shown = shown.copy(organizing = Organizing.Running)
    compose.waitForIdle()
    node("organize").assertIsNotEnabled()
    compose.onNodeWithTag("organizing", useUnmergedTree = true).assertExists()
    shown = shown.copy(organizing = Organizing.Done(3))
    compose.waitForIdle()
    compose.onNodeWithText("Added 3 photos to their albums").assertExists()
    node("organize").assertIsEnabled()
    shown = shown.copy(organizing = Organizing.Failed(away = true))
    compose.waitForIdle()
    compose.onNodeWithText("Offline. This needs your server.").assertExists()
  }

  // Lists

  private fun photoActions(pages: (BackupCursor?) -> BackupPhotos) = object : PhotoActions {
    override suspend fun load(after: BackupCursor?) = pages(after)
    override fun retry(photos: List<BackupPhoto>) { done += "retry " + photos.joinToString { it.item.name } }
    override fun leaveOut(photo: BackupPhoto) { done += "leave out ${photo.item.name}" }
    override fun restore(photo: BackupPhoto) { done += "restore ${photo.item.name}" }
    override fun back() { done += "back" }
  }

  private fun list(group: BackupGroup, photos: List<BackupPhoto>, away: Boolean = false, busy: Set<Any> = emptySet()) =
    compose.setContent { Window { PhotosScreen(PhotosState(group, 0, SomeAlbums, NOW, away, busy = busy), remembered(photos)) } }

  private fun remembered(photos: List<BackupPhoto>) = photoActions { BackupPhotos(photos, null) }.let { actions -> androidActions ?: actions.also { androidActions = it } }
  private var androidActions: PhotoActions? = null

  @Test
  fun `the remainder says album, date and checksum of each, and why it waits`() {
    list(BackupGroup.Waiting, listOf(photo(1), photo(2, reason = PhotoReason.Hashing, hashed = false), photo(3, reason = PhotoReason.NoRoom)))
    compose.onNodeWithText("SHA-1 0102030405060708090a0b0c0d0e0f1011121314").assertExists()
    val texts = compose.onNodeWithTag("photo:IMG_2.jpg", useUnmergedTree = true).fetchSemanticsNode()
    assertTrue(texts.children.isNotEmpty())
    for (text in listOf("Goes next", "Being prepared", "No space left for it on your server")) compose.onNodeWithText(text).assertExists()
    assertEquals(3, compose.onAllNodesWithText("Camera").size)
  }

  private fun androidx.compose.ui.test.junit4.ComposeContentTestRule.onAllNodesWithText(text: String) =
    onAllNodes(SemanticsMatcher("has $text") { node -> node.config.getOrElseNullable(SemanticsProperties.Text) { null }.orEmpty().any { text in it.text } }).fetchSemanticsNodes()

  @Test
  fun `a long list is read as it is scrolled to, also past pages with nothing on them`() {
    val loads = ArrayList<BackupCursor?>()
    val actions = photoActions { after ->
      loads += after
      val at = after?.row ?: 0L
      val photos = if (at in 60..120) emptyList() else List(30) { photo(at + it) }
      BackupPhotos(photos, if (at >= 180) null else BackupCursor(0, at + 30))
    }
    compose.setContent { Window { PhotosScreen(PhotosState(BackupGroup.Waiting, 0, SomeAlbums, NOW, false), actions) } }
    compose.waitForIdle()
    assertEquals(1, loads.size)
    node("photos").performScrollToIndex(25)
    compose.waitForIdle()
    node("photos").performScrollToIndex(58)
    compose.waitForIdle()
    assertEquals(listOf(null, 30L, 60L, 90L, 120L, 150L), loads.map { it?.row })
    node("photos").performScrollToNode(hasTestTag("photo:IMG_209.jpg"))
    assertEquals(180L, loads.last()?.row)
  }

  @Test
  fun `one that failed says why, and can be tried again or left out`() {
    list(
      BackupGroup.Failed,
      listOf(
        photo(1, reason = PhotoReason.TooLarge(0)), photo(2, reason = PhotoReason.Rejected("too blurry", 0)), photo(3, reason = PhotoReason.Rejected(null, 0)), photo(4, reason = PhotoReason.Unreadable),
        photo(5, reason = PhotoReason.Changed(0)), photo(6, reason = PhotoReason.Failed(0)),
      ),
    )
    compose.onNodeWithText("It said: too blurry").assertExists()
    tap("retry:IMG_1.jpg")
    tap("leave-out:IMG_2.jpg")
    tap("try-all")
    assertEquals(listOf("retry IMG_1.jpg", "leave out IMG_2.jpg", "retry IMG_1.jpg, IMG_2.jpg, IMG_3.jpg, IMG_4.jpg, IMG_5.jpg, IMG_6.jpg"), done)
  }

  @Test
  fun `without the server nothing that needs it is offered, and leaving out is`() {
    list(BackupGroup.Failed, listOf(photo(1, reason = PhotoReason.TooLarge(0)), photo(2, reason = PhotoReason.Unreadable)), away = true)
    node("retry:IMG_1.jpg").assertIsNotEnabled()
    node("try-all").assertIsNotEnabled()
    node("leave-out:IMG_1.jpg").assertIsEnabled()
  }

  @Test
  fun `what is in the trash and what needs attention can be restored, once, with the server`() {
    list(BackupGroup.InServerTrash, listOf(photo(1), photo(2), photo(3, remote = null)), busy = setOf(photo(2).item.row))
    node("restore:IMG_2.jpg").assertIsNotEnabled()
    gone("restore:IMG_3.jpg")
    tap("restore:IMG_1.jpg")
    assertEquals(listOf("restore IMG_1.jpg"), done)
  }

  @Test
  fun `restoring needs the server`() {
    list(BackupGroup.NeedsAttention, listOf(photo(1)), away = true)
    node("offline").assertIsDisplayed()
    node("restore:IMG_1.jpg").assertIsNotEnabled()
  }

  @Test
  fun `what was left out can be taken back, and an empty list says so`() {
    list(BackupGroup.LeftOut, listOf(photo(1)))
    tap("take-back:IMG_1.jpg")
    assertEquals(listOf("retry IMG_1.jpg"), done)
  }

  @Test
  fun `what was kept off the server says no reason, and can be uploaded again`() {
    list(BackupGroup.KeptOff, listOf(photo(1, reason = null)))
    node("photo:IMG_1.jpg").assertIsDisplayed()
    tap("upload-again:IMG_1.jpg")
    assertEquals(listOf("retry IMG_1.jpg"), done)
  }

  @Test
  fun `an empty list says so`() {
    list(BackupGroup.Failed, emptyList())
    node("nothing-left").assertIsDisplayed()
  }

  @Test
  fun `a list that is read anew keeps what it shows until then`() {
    var version by mutableStateOf(0)
    val actions = photoActions { BackupPhotos(if (version == 0) listOf(photo(1), photo(2)) else listOf(photo(2)), null) }
    compose.setContent { Window { PhotosScreen(PhotosState(BackupGroup.Failed, version, SomeAlbums, NOW, false), actions) } }
    node("photo:IMG_1.jpg").assertExists()
    version = 1
    compose.waitForIdle()
    gone("photo:IMG_1.jpg")
    node("photo:IMG_2.jpg").assertExists()
  }

  // Verify

  private val verifyActions = object : VerifyActions {
    override fun start() { done += "start" }
    override fun open(group: VerifyGroup) { done += "open $group" }
    override fun upload(files: List<DeviceKey>) { done += "upload ${files.size}" }
    override fun back() { done += "back" }
  }

  private var page by mutableStateOf(VerifyPage(VerifyState.Idle, 1_248, away = false, now = NOW, lastAt = NOW - 28 * DAY))

  private fun verify() = compose.setContent { Window(onView = { view = it }) { VerifyScreen(page, verifyActions) } }

  @Test
  fun `checking begins, runs, loads the whole list again and says what it found`() {
    verify()
    tap("start")
    for (progress in listOf(VerifyProgress.Syncing, VerifyProgress.Checking(500), VerifyProgress.LoadingAgain)) {
      page = page.copy(state = VerifyState.Running(progress))
      compose.waitForIdle()
      if (progress is VerifyProgress.Checking) compose.onNodeWithText("500", substring = true).assertExists() else compose.onNodeWithTag("phase", useUnmergedTree = true).assertExists()
    }
    page = page.copy(
      state = VerifyState.Done(
        VerifyResult(
          VerifyGroup.entries.associateWith { it.ordinal + 1 }, mapOf(VerifyGroup.Missing to List(6) { DeviceKey("external_primary", "v1", it.toLong()) }), NOW, resynced = true,
        ),
      ),
    )
    compose.waitForIdle()
    assertEquals(Haptic.Confirm.constant(), view.lastHaptic)
    assertEquals("3 of 36 photos are on your server", node("result").fetchSemanticsNode().config[SemanticsProperties.ContentDescription].single())
    node("resynced").assertExists()
    for (group in VerifyGroup.entries) node("result:$group").performScrollTo().performClick()
    node("upload-missing").performScrollTo().performClick()
    node("again").performScrollTo().performClick()
    assertEquals(listOf("start") + VerifyGroup.entries.drop(1).map { "open $it" } + listOf("upload 6", "start"), done)
  }

  @Test
  fun `all of them are only said to be there when all are`() {
    fun result(vararg counts: Pair<VerifyGroup, Int>) = VerifyResult(mapOf(*counts), emptyMap(), NOW, false).safe()
    assertEquals(10 to 10, result(VerifyGroup.BackedUp to 8, VerifyGroup.BackedUpNotCheckable to 2, VerifyGroup.NotSupported to 4))
    for (group in VerifyGroup.entries.drop(2) - VerifyGroup.NotSupported) assertEquals("$group", 8 to 9, result(VerifyGroup.BackedUp to 8, group to 1))
  }

  @Test
  fun `checking needs the server and something to check, and says when it did not come to its end`() {
    page = page.copy(away = true)
    verify()
    node("start").assertIsNotEnabled()
    node("offline").assertIsDisplayed()
    page = page.copy(away = false, total = 0)
    compose.waitForIdle()
    node("start").assertIsNotEnabled()
    page = page.copy(total = 5, state = VerifyState.Refused(GlobalReason.Offline))
    compose.waitForIdle()
    node("refused").assertIsDisplayed()
    node("start").assertIsEnabled()
  }

  // First run

  private var intro by mutableStateOf(IntroState(DeviceAccess.None, notifications = false, albums = null, asked = false))

  private val introActions = object : IntroActions, AlbumActions by albumActions {
    override fun askPhotos() { done += "ask photos" }
    override fun askNotifications(then: () -> Unit) { done += "ask notifications"; then() }
    override fun askLocation(then: () -> Unit) { done += "ask location"; then() }
    override fun suggest() { done += "suggest" }
    override fun finish(backup: Boolean) { done += "finish $backup" }
  }

  @Test
  fun `the first run asks for one thing after the other and ends with backup on`() {
    compose.setContent { Window { IntroScreen(intro, introActions) } }
    tap("allow")
    intro = intro.copy(access = DeviceAccess(MediaAccess.Full, originals = false), asked = true, albums = SomeAlbums)
    compose.waitForIdle()
    node("intro:Notifications").assertExists()
    tap("allow")
    compose.waitForIdle()
    node("intro:Location").assertExists()
    tap("not-now")
    compose.waitForIdle()
    node("intro:Albums").assertExists()
    tap("albums-done")
    assertEquals(listOf("ask photos", "ask notifications", "suggest", "finish true"), done)
  }

  @Test
  fun `without photos there is nothing more to ask, with some of them it goes on`() {
    compose.setContent { Window { IntroScreen(intro, introActions) } }
    intro = intro.copy(asked = true)
    compose.waitForIdle()
    node("none").assertIsDisplayed()
    tap("go-on")
    assertEquals(listOf("finish false"), done)
    intro = intro.copy(access = DeviceAccess(MediaAccess.Partial, true), albums = SomeAlbums)
    compose.waitForIdle()
    node("picked").assertIsDisplayed()
    tap("go-on")
    compose.waitForIdle()
    node("intro:Notifications").assertExists()
  }

  @Test
  fun `the step outlives the process, and back goes one back`() {
    val restoration = StateRestorationTester(compose)
    intro = IntroState(DeviceAccess(MediaAccess.Partial, false), notifications = false, albums = SomeAlbums, asked = true)
    restoration.setContent { Window { IntroScreen(intro, introActions) } }
    tap("go-on")
    compose.waitForIdle()
    tap("not-now")
    compose.waitForIdle()
    node("intro:Location").assertExists()
    restoration.emulateSavedInstanceStateRestore()
    node("intro:Location").assertExists()
    tap("back")
    compose.waitForIdle()
    node("intro:Notifications").assertExists()
  }

  @Test
  fun `what Android allows already is not asked for`() {
    fun steps(media: MediaAccess, originals: Boolean, notifications: Boolean) = introSteps(DeviceAccess(media, originals), notifications).joinToString { it.name.take(1) }
    assertEquals("P, N, L, A", steps(MediaAccess.None, originals = false, notifications = false))
    assertEquals("P, A", steps(MediaAccess.Partial, originals = true, notifications = true))
    assertEquals("A", steps(MediaAccess.Full, originals = true, notifications = true))
    val full = DeviceAccess(MediaAccess.Full, true)
    assertEquals(IntroStep.Albums, nextStep(IntroStep.Photos, full, true))
    assertEquals(IntroStep.Location, nextStep(IntroStep.Photos, full.copy(originals = false), true))
    assertEquals(null, nextStep(IntroStep.Photos, DeviceAccess.None, true))
    assertEquals(null, nextStep(IntroStep.Albums, full, true))
  }

  @Test
  fun `the camera is suggested as long as nobody has chosen`() {
    val untouched = SomeAlbums.map { it.copy(selection = AlbumSelection.None) }
    assertEquals(listOf("Camera" to AlbumSelection.Selected), suggestion(untouched).map { it.key.bucketId to it.value })
    assertEquals(emptyMap<DeviceAlbumId, AlbumSelection>(), suggestion(SomeAlbums))
    assertEquals(emptyMap<DeviceAlbumId, AlbumSelection>(), suggestion(listOf(album("Camera", 1, AlbumSelection.Excluded))))
  }
}
