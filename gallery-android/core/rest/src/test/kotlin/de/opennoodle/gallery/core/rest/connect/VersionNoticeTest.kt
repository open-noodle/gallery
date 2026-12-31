package de.opennoodle.gallery.core.rest.connect

import de.opennoodle.gallery.core.rest.connect.ServerVersion.Part
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** `semver_test.dart` and `server_info.provider.dart`. */
class VersionNoticeTest {
  private fun v(text: String) = checkNotNull(ServerVersion.parse(text))

  @Test
  fun `the first part two versions differ in`() {
    for ((a, b, part) in listOf(
      Triple("1.2.3", "2.2.3", Part.Major), Triple("2.0.0", "1.9.9", Part.Major),
      Triple("1.2.3", "1.3.3", Part.Minor), Triple("1.2.3", "1.1.9", Part.Minor),
      Triple("1.2.3", "1.2.4", Part.Patch), Triple("1.2.3-rc.1", "1.2.4", Part.Patch),
      Triple("1.2.3-rc.1", "1.2.3", Part.Prerelease), Triple("1.2.3-rc.1", "1.2.3-rc.2", Part.Prerelease),
      Triple("1.2.3", "1.2.3", null), Triple("1.2.3-rc.1", "v1.2.3-RC.1", null),
    )) assertEquals("$a $b", part, v(a).differenceTo(v(b)))
  }

  private fun notice(server: String?, latest: String?, admin: Boolean, app: String = "5.11.1") =
    VersionNotice.of(ServerFacts(version = server?.let(::v), latest = latest?.let(::v)), AppVersions(v(app), v("3.4.2")), admin)

  @Test
  fun `an outdated server is the administrator's business, and only when there is a release`() {
    for (admin in listOf(true, false)) {
      val told = VersionNotice.ServerOutOfDate.takeIf { admin }
      assertEquals(told, notice("5.11.1", "5.11.2", admin))
      assertEquals(told, notice("5.10.0", "5.11.1", admin))
      assertEquals(told, notice("5.12.0-rc.1", "5.12.0", admin))
      assertNull("older than the app, with no release known", notice("5.10.0", null, admin))
      assertNull(notice("5.11.1", "5.11.1", admin))
      assertNull("a release the server is past", notice("5.11.1", "5.11.0", admin))
    }
  }

  @Test
  fun `an app ahead of the newest server release says nothing, as there is no server update to get`() {
    for (admin in listOf(true, false)) {
      assertNull(notice("6.0.0", "6.0.0", admin, app = "6.0.1"))
      assertNull(notice("6.0.0", "6.0.0", admin, app = "6.1.0"))
      assertNull(notice("6.0.0", "5.12.0", admin, app = "6.0.1"))
      // A release there is still is.
      assertEquals(VersionNotice.ServerOutOfDate.takeIf { admin }, notice("5.12.0", "6.0.0", admin, app = "6.0.1"))
    }
  }

  @Test
  fun `an outdated app is everybody's, except by a patch`() {
    for (admin in listOf(true, false)) {
      assertEquals(VersionNotice.AppOutOfDate, notice("5.12.0", null, admin))
      assertEquals(VersionNotice.AppOutOfDate, notice("6.0.0", "6.0.0", admin))
      assertEquals(VersionNotice.AppOutOfDate, notice("5.12.0", null, admin, app = "5.12.0-rc.1"))
      assertNull(notice("5.11.2", null, admin))
      assertNull(notice("5.11.1", null, admin))
    }
  }

  @Test
  fun `a server ahead of the newest release says nothing of the app, as there is no newer app to get`() {
    for (admin in listOf(true, false)) {
      // The owner's: a 5.12.0 build while 5.11.1 is the newest release, and this app 5.11.1. Flutter's rule calls the app outdated.
      assertNull(notice("5.12.0", "5.11.1", admin))
      assertNull(notice("6.0.0-rc.1", "5.11.1", admin))
      // A release there is still is.
      assertEquals(VersionNotice.AppOutOfDate, notice("5.12.0", "5.12.0", admin))
    }
  }

  @Test
  fun `a stock Immich is compared with the Immich the app is based on`() {
    val stock = ServerFeatures(passwordLogin = true, realtimeTranscoding = false)
    fun notice(server: String, latest: String?) = VersionNotice.of(ServerFacts(v(server), stock, latest = latest?.let(::v)), AppVersions(v("5.11.1"), v("3.4.2")), isAdmin = true)
    assertNull("its newest", notice("3.4.2", "3.4.2"))
    assertNull(notice("3.5.0", "3.5.0"))
    assertEquals(VersionNotice.ServerOutOfDate, notice("3.4.2", "3.5.0"))
    assertEquals(VersionNotice.AppOutOfDate, notice("4.0.0", null))
  }

  @Test
  fun `a version that cannot be read is said, except offline, which has its own mark`() {
    for (facts in listOf(ServerFacts(features = ServerFeatures()), ServerFacts(config = ServerConfig()))) {
      assertEquals(VersionNotice.Unknown, VersionNotice.of(facts, AppVersions(v("5.11.1"), v("3.4.2")), isAdmin = false))
    }
    assertNull(VersionNotice.of(ServerFacts(), AppVersions(v("5.11.1"), v("3.4.2")), isAdmin = true))
  }

  @Test
  fun `the newest release is not kept for the next start, and is not lost to a reload`() {
    val known = ServerFacts(version = v("5.11.1"), latest = v("5.12.0"))
    assertNull(Json.decodeFromString<ServerFacts>(Json.encodeToString(known)).latest)
    assertEquals(v("5.12.0"), known.updatedBy(ServerFacts(version = v("5.11.2"))).latest)
  }
}
