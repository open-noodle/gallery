package de.opennoodle.gallery.ui.timeline.overview

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** The pull and the spring are the platform's, which does nothing on a JVM: the benchmark's "years end" is where they are seen. */
@RunWith(AndroidJUnit4::class)
class EndStretchTest {
  @Test fun `untouched it changes nothing`() {
    val end = EndStretch(ApplicationProvider.getApplicationContext<Application>())
    assertEquals(1f, end.advance(), 0f)
    end.size(1080, 2400)
    assertEquals(1f, end.advance(), 0f)
    assertTrue(end.isFinished)
  }

  @Test fun `the curve is the platform's, the more the less further`() {
    assertEquals(1f, EndStretch.scale(0f), 0f)
    assertEquals(1.032f, EndStretch.scale(1f), .0001f)
    assertTrue(EndStretch.scale(.2f) - EndStretch.scale(.1f) < EndStretch.scale(.1f) - 1)
  }
}
