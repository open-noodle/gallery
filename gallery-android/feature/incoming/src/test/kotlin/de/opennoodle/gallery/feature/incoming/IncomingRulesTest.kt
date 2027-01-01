package de.opennoodle.gallery.feature.incoming

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class IncomingRulesTest {
  private val own = setOf("de.opennoodle.gallery.preview.files", "de.opennoodle.gallery.preview.locked")

  @Test
  fun `only a content address of another app is read, never a file path and never this app's own providers`() {
    assertTrue(IncomingRules.mayRead("content", "com.whatsapp.provider.media", own))
    assertTrue(IncomingRules.mayRead("content", "media", own))
    assertTrue(IncomingRules.mayRead("CONTENT", "media", own))
    // From another profile, as the work profile shares.
    assertTrue(IncomingRules.mayRead("content", "10@media", own))
    for ((scheme, authority) in listOf(
      "file" to "",
      "file" to null,
      "content" to "de.opennoodle.gallery.preview.files",
      "content" to "DE.opennoodle.gallery.preview.LOCKED",
      // Android reaches a provider through a user's number before its name: still this app's own.
      "content" to "0@de.opennoodle.gallery.preview.files",
      "content" to "10@de.opennoodle.gallery.preview.locked",
      // Android takes the name after the last '@' (ContentProvider.getAuthorityWithoutUserId), whatever comes before it.
      "content" to "x@0@de.opennoodle.gallery.preview.files",
      "content" to "@@de.opennoodle.gallery.preview.locked",
      "content" to null,
      "content" to "",
      "http" to "evil.com",
      "https" to "evil.com",
      null to null,
      "android.resource" to "de.opennoodle.gallery.preview",
    )) assertFalse("$scheme://$authority", IncomingRules.mayRead(scheme, authority, own))
  }

  @Test
  fun `a photo or a video, as the provider says, and as the sender says only where the provider does not know`() {
    assertEquals("image/jpeg", IncomingRules.typeOf("image/jpeg", null))
    assertEquals("video/mp4", IncomingRules.typeOf("VIDEO/MP4; codecs=x", "image/png"))
    assertEquals("image/png", IncomingRules.typeOf(null, "image/png"))
    assertEquals("image/png", IncomingRules.typeOf("application/octet-stream", "image/png"))
    assertEquals("image/*", IncomingRules.typeOf(null, "image/*"))
    for ((provided, declared) in listOf(
      "application/pdf" to "image/jpeg",
      "text/html" to "image/jpeg",
      null to "application/pdf",
      null to null,
      null to "*/*",
      "image" to null,
      "application/vnd.android.package-archive" to "video/mp4",
    )) assertEquals("$provided $declared", null, IncomingRules.typeOf(provided, declared))
  }

  @Test
  fun `a name is a name, never a path, and cannot hide its extension`() {
    val types = mapOf("jpg" to "image/jpeg", "jpeg" to "image/jpeg", "heic" to "image/heic", "mp4" to "video/mp4", "exe" to "application/x-msdownload")
    val ext = Extensions({ type -> mapOf("image/jpeg" to "jpg", "video/mp4" to "mp4")[type] }, { types[it] })
    assertEquals("IMG_1.jpg", IncomingRules.nameOf("IMG_1.jpg", "image/jpeg", 0, ext))
    assertEquals("passwd.jpg", IncomingRules.nameOf("../../etc/passwd", "image/jpeg", 0, ext))
    assertEquals("b.jpg", IncomingRules.nameOf("a\\b.jpg", "image/jpeg", 0, ext))
    assertEquals("photo.jpg", IncomingRules.nameOf("photo", "image/jpeg", 0, ext))
    assertEquals("photo.JPEG", IncomingRules.nameOf("photo.JPEG", "image/jpeg", 0, ext))
    assertEquals("photo.heic", IncomingRules.nameOf("photo.heic", "image/jpeg", 0, ext))
    assertEquals("clip.mp4.jpg", IncomingRules.nameOf("clip.mp4", "image/jpeg", 0, ext))
    assertEquals("gpj.exe.jpg", IncomingRules.nameOf("‮gpj.exe", "image/jpeg", 0, ext))
    assertEquals("ab.jpg", IncomingRules.nameOf("a\u0000\nb.jpg", "image/jpeg", 0, ext))
    assertEquals("shared-3.mp4", IncomingRules.nameOf(null, "video/mp4", 3, ext))
    assertEquals("shared-3.mp4", IncomingRules.nameOf("  ", "video/mp4", 3, ext))
    assertEquals("shared-3.mp4", IncomingRules.nameOf("..", "video/mp4", 3, ext))
    assertEquals("shared-0", IncomingRules.nameOf(null, "image/*", 0, ext))
    val jxl = Extensions({ type -> mapOf("image/jxl" to "jxl")[type] }, { mapOf("jxl" to "image/jxl")[it.lowercase()] })
    assertEquals("photo.jxl", IncomingRules.nameOf("photo", "image/jxl", 0, jxl))
    assertEquals("photo.JXL", IncomingRules.nameOf("photo.JXL", "image/jxl", 0, jxl))
    assertEquals("photo.bin.jxl", IncomingRules.nameOf("photo.bin", "image/jxl", 0, jxl))
    val long = IncomingRules.nameOf("x".repeat(1000) + ".jpg", "image/jpeg", 0, ext)
    assertEquals(200, long.length)
    assertTrue(long.endsWith(".jpg"))
  }

  @Test
  fun `a copy leaves room on the phone and is never larger than a file can be`() {
    assertEquals(0, IncomingRules.limit(100))
    assertEquals(1, IncomingRules.limit(IncomingRules.KEEP_FREE + 1))
    assertEquals(IncomingRules.MOST_BYTES, IncomingRules.limit(Long.MAX_VALUE))
  }
}
