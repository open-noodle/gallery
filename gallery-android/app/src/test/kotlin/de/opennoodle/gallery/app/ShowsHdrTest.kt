package de.opennoodle.gallery.app

import android.content.res.Configuration
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ShowsHdrTest {
  private fun screen(mode: Int) = Configuration().apply { colorMode = mode }

  @Test
  fun `full HDR is offered from Android 14 on, on a screen that has it`() {
    val hdr = screen(Configuration.COLOR_MODE_HDR_YES)
    assertTrue(showsHdr(hdr, sdk = 34))
    assertFalse("Android 13 reads no gain map", showsHdr(hdr, sdk = 33))
    assertFalse(showsHdr(screen(Configuration.COLOR_MODE_HDR_NO), sdk = 36))
    assertFalse("not known", showsHdr(Configuration(), sdk = 36))
  }
}
