package de.opennoodle.gallery.app

import android.Manifest
import android.app.Notification
import android.app.NotificationManager
import android.content.Intent

import android.os.Build
import android.os.ParcelFileDescriptor
import androidx.lifecycle.ViewModelProvider
import androidx.test.platform.app.InstrumentationRegistry
import de.opennoodle.gallery.app.background.AndroidNoticePoster
import de.opennoodle.gallery.core.backup.RunKind
import de.opennoodle.gallery.core.model.Capability
import de.opennoodle.gallery.core.model.RemoteId
import de.opennoodle.gallery.core.model.Route
import de.opennoodle.gallery.core.rest.connect.FindResult
import de.opennoodle.gallery.core.rest.connect.SignInResult
import de.opennoodle.gallery.core.rest.notifications.Destination
import de.opennoodle.gallery.core.rest.notifications.LiveNotificationServer
import de.opennoodle.gallery.core.rest.notifications.NoticeKind
import de.opennoodle.gallery.core.rest.notifications.Opening
import de.opennoodle.gallery.core.rest.notifications.RunOutcome
import de.opennoodle.gallery.core.rest.notifications.SpaceChange
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeNotNull
import org.junit.Test
import java.util.UUID

/**
 * Gallery's notifications against a Gallery server built from this branch (`-e server http://…`, tools/testserver.sh): the device checks
 * in, the settings are the server's, rows an admin makes are posted by the background job, a space's rows are one notification, more
 * than five new ones are one summary, what is dismissed is read on the server, and what was read elsewhere goes from the phone.
 */
class NotificationsOnDeviceTest {
  private val instrumentation = InstrumentationRegistry.getInstrumentation()
  private val context = instrumentation.targetContext
  private val http = OkHttpClient()
  private val type = "application/json".toMediaType()
  private val manager = context.getSystemService(NotificationManager::class.java)

  private fun call(address: String, method: String, path: String, token: String?, body: String? = null): String =
    http.newCall(
      Request.Builder().url("$address/api$path").method(method, body?.toRequestBody(type)).apply { token?.let { header("Authorization", "Bearer $it") } }.build(),
    ).execute().use {
      val text = it.body.string()
      check(it.isSuccessful) { "$method $path ${it.code} $text" }
      text
    }

  private fun json(text: String) = Json.parseToJsonElement(text).jsonObject

  private fun shown() = manager.activeNotifications.filter { it.id == AndroidNoticePoster.ID }

  private fun text(notification: Notification) = notification.extras.getCharSequence(Notification.EXTRA_TEXT).toString()

  private fun unread(address: String, token: String): Set<String> =
    Json.parseToJsonElement(call(address, "GET", "/notifications?unread=true", token)).jsonArray.map { it.jsonObject["id"]!!.jsonPrimitive.content }.toSet()

  @Test
  fun rows_of_the_server_are_posted_collapsed_capped_and_read_both_ways(): Unit = runBlocking {
    val address = InstrumentationRegistry.getArguments().getString("server")
    assumeNotNull(address)
    address!!
    val admin = json(call(address, "POST", "/auth/login", null, """{"email":"alice@test.local","password":"password"}"""))["accessToken"]!!.jsonPrimitive.content
    val email = "notices-${UUID.randomUUID()}@test.local"
    val userId = json(call(address, "POST", "/admin/users", admin, """{"email":"$email","password":"password","name":"Notices","shouldChangePassword":false}"""))["id"]!!
      .jsonPrimitive.content
    val token = json(call(address, "POST", "/auth/login", null, """{"email":"$email","password":"password"}"""))["accessToken"]!!.jsonPrimitive.content
    val space = json(call(address, "POST", "/shared-spaces", token, """{"name":"Family"}"""))["id"]!!.jsonPrimitive.content

    fun row(title: String, gallery: String): String =
      json(call(address, "POST", "/admin/notifications", admin, """{"userId":"$userId","type":"Custom","title":"$title","data":{"gallery":$gallery}}"""))["id"]!!
        .jsonPrimitive.content

    if (Build.VERSION.SDK_INT >= 33) instrumentation.uiAutomation.grantRuntimePermission(context.packageName, Manifest.permission.POST_NOTIFICATIONS)
    val core = (context.applicationContext as GalleryApp).graph.core.await()
    core.signIn.signOut()
    val server = (core.signIn.find(address) as FindResult.Found).server
    assertEquals(SignInResult.SignedIn, core.signIn.withPassword(server, email, "password"))
    // All day: what this test posts does not wait for the delivery hours.
    core.appSettings.change { it.copy(introduced = true, readOnly = false, notifications = it.notifications.copy(deliverFrom = 0, deliverUntil = 0, cardSeen = true)) }
    core.health.refresh()
    try {
      core.facts.refresh()
      withTimeout(30_000) { while (Capability.Notifications !in core.facts.state.value.capabilities()) delay(200) }

      // Checks in; nothing to post yet.
      assertEquals(RunOutcome.Delivered, core.galleryNotices.run())
      assertEquals(emptyList<Any>(), shown())

      // The settings are the server's, read and written through the app's client.
      val notices = LiveNotificationServer { core.connection.transport(core.session!!) }
      assertEquals("on", notices.preferences().value(NoticeKind.SpaceNewAssets))
      notices.setPreference(NoticeKind.Cleanup, "on")
      val stored = json(call(address, "GET", "/gallery/notifications/preferences", token))
      assertTrue("$stored", stored.toString().contains(""""kind":"cleanup","value":"on""""))
      val family = notices.spaces().single { it.space.toString() == space }
      assertTrue(family.on)
      notices.setSpace(family.space, SpaceChange.Off)
      assertFalse(notices.spaces().single { it.space.toString() == space }.on)
      notices.setSpace(family.space, SpaceChange.On)

      // Two rows of one space, through the real background job: one notification.
      val first = row("Anna added 23 photos", """{"v":1,"kind":"spaceNewAssets","spaceId":"$space","spaceName":"Family","actorNames":["Anna"],"actorCount":1,"count":23}""")
      delay(1_100)
      val second = row("Tom added 17 photos", """{"v":1,"kind":"spaceNewAssets","spaceId":"$space","spaceName":"Family","actorNames":["Tom"],"actorCount":1,"count":17}""")
      val ran = CompletableDeferred<Boolean>()
      core.background.started(RunKind.Periodic) { again -> ran.complete(again) }
      withTimeout(60_000) { ran.await() }
      withTimeout(10_000) { while (shown().isEmpty()) delay(100) }
      val posted = shown().single()
      assertEquals("space:$space", posted.tag)
      assertEquals("Family", posted.notification.extras.getCharSequence(Notification.EXTRA_TITLE).toString())
      assertEquals("Tom and 1 other added 40 photos to Family", text(posted.notification))
      assertEquals(Notification.VISIBILITY_PRIVATE, posted.notification.visibility)
      assertEquals("New photos in a space", posted.notification.publicVersion.extras.getCharSequence(Notification.EXTRA_TITLE).toString())

      // Dismissed: both rows are read on the server, and it is not posted again.
      core.galleryNotices.dismissed(posted.tag)
      assertEquals(emptySet<String>(), unread(address, token).intersect(setOf(first, second)))
      assertEquals(RunOutcome.Delivered, core.galleryNotices.run())
      assertEquals(emptyList<Any>(), shown())

      // Read on another device: withdrawn here at the next run.
      val cleanup = row("12 new photos to tidy up", """{"v":1,"kind":"cleanup","newCount":12}""")
      core.galleryNotices.run()
      assertEquals(listOf("12 new photos to tidy up"), shown().map { text(it.notification) })
      call(address, "PUT", "/notifications", token, """{"ids":["$cleanup"],"readAt":"2026-01-01T00:00:00.000Z"}""")
      core.galleryNotices.run()
      assertEquals(emptyList<Any>(), shown())

      // More than five new at once: one summary.
      val invites = (1..6).map {
        row("Anna invited you", """{"v":1,"kind":"spaceInvite","spaceId":"${UUID.randomUUID()}","spaceName":"Space $it","inviterName":"Anna"}""")
      }
      core.galleryNotices.run()
      val summary = shown().single()
      assertEquals("You have 6 updates", text(summary.notification))

      // Opened, but the space is not there for this user: unavailable, and its row is read all the same.
      core.galleryNotices.dismissed(summary.tag)
      assertEquals(emptySet<String>(), unread(address, token).intersect(invites.toSet()))
      val elsewhere = UUID.randomUUID().toString()
      val gone = row("Anna invited you", """{"v":1,"kind":"spaceInvite","spaceId":"$elsewhere","spaceName":"Elsewhere","inviterName":"Anna"}""")
      core.galleryNotices.run()
      val invite = shown().single()
      assertEquals("Anna invited you to Elsewhere", text(invite.notification))
      assertEquals(Opening.Unavailable, core.galleryNotices.opened(invite.tag, Destination.Space(RemoteId.parse(elsewhere)!!)))
      assertFalse(gone in unread(address, token))
      assertEquals(emptyList<Any>(), shown())

      // The screen, as it is with this server: shown for the record.
      val activity = instrumentation.startActivitySync(Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as MainActivity
      instrumentation.runOnMainSync {
        ViewModelProvider(activity.viewModelStore, activity.defaultViewModelProviderFactory)[MainViewModel::class.java].navigate { it.push(Route.NotificationSettings) }
      }
      core.appSettings.change { it.copy(notifications = it.notifications.copy(deliverFrom = 8 * 60, deliverUntil = 21 * 60)) }
      // Where the shell writes, so that it outlives the test's app.
      fun shell(command: String) = instrumentation.uiAutomation.executeShellCommand(command).use { ParcelFileDescriptor.AutoCloseInputStream(it).readBytes() }
      for (night in listOf(false, true)) {
        shell("cmd uimode night ${if (night) "yes" else "no"}")
        delay(4_000)
        val look = if (night) "dark" else "light"
        shell("screencap -p /data/local/tmp/notifications-$look-top.png")
        shell("input swipe 540 1900 540 500 600")
        delay(1_500)
        shell("screencap -p /data/local/tmp/notifications-$look-bottom.png")
      }
      instrumentation.uiAutomation.executeShellCommand("cmd uimode night no").close()
      instrumentation.runOnMainSync { activity.finish() }

      // Signing out takes every one of them along.
      row("12 new photos to tidy up", """{"v":1,"kind":"cleanup","newCount":12}""")
      val outcome = core.galleryNotices.run()
      val log = context.noBackupFilesDir.resolve("log").walk().filter { it.isFile }.flatMap { it.readLines() }.filter { "notif" in it }.toList().takeLast(10)
      assertEquals("$outcome $log", 1, shown().size)
    } finally {
      core.signIn.signOut()
    }
    withTimeout(10_000) { while (shown().isNotEmpty()) delay(100) }
  }
}
