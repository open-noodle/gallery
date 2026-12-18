package de.opennoodle.gallery.bench

import androidx.benchmark.macro.junit4.BaselineProfileRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** `./gradlew :app:generateReleaseBaselineProfile`, on a device. Journeys are added as screens arrive. */
@RunWith(AndroidJUnit4::class)
class ProfileGenerator {
  @get:Rule val rule = BaselineProfileRule()

  @Test
  fun startup() = rule.collect("de.opennoodle.gallery.preview", includeInStartupProfile = true) {
    pressHome()
    startActivityAndWait()
  }
}
