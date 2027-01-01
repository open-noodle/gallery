package de.opennoodle.gallery.feature.collections.spaces

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.dropbox.differ.SimpleImageComparator
import com.github.takahirom.roborazzi.ExperimentalRoborazziApi
import com.github.takahirom.roborazzi.RoborazziOptions
import com.github.takahirom.roborazzi.captureScreenRoboImage
import de.opennoodle.gallery.core.model.RemoteId
import de.opennoodle.gallery.core.model.SpaceRole
import de.opennoodle.gallery.core.rest.collections.SpacePersonProfile
import de.opennoodle.gallery.core.rest.collections.SpacePersonProfiles
import de.opennoodle.gallery.core.rest.collections.SpacePersonRule
import de.opennoodle.gallery.core.rest.collections.SpacePersonRules
import de.opennoodle.gallery.core.rest.model.SpacePersonProfileDto
import de.opennoodle.gallery.core.rest.model.SpacePersonRuleDto
import de.opennoodle.gallery.feature.collections.NoPictures
import de.opennoodle.gallery.feature.collections.Window
import de.opennoodle.gallery.feature.collections.space
import kotlinx.serialization.json.Json
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w412dp-h915dp-mdpi")
class PersonRuleSheetTest {
  @get:Rule val compose = createComposeRule()

  @OptIn(ExperimentalRoborazziApi::class)
  @Test
  fun `the owner chooses whether to share existing photos before confirming`() {
    val calls = object : SpacePersonRules {
      override suspend fun get(space: RemoteId): SpacePersonRule {
        val off = """{"state":"off","mode":"review","profile":null,"revision":null,"enabledAt":null,"pendingCount":0,"supportsIncludeExisting":true}"""
        return SpacePersonRule(Json.decodeFromString<SpacePersonRuleDto>(off))
      }

      override suspend fun people(space: RemoteId, search: String, cursor: String?): SpacePersonProfiles {
        val ann = """{"personGroupId":"22222222-2222-4222-8222-222222222222","name":"Ann"}"""
        return SpacePersonProfiles(listOf(SpacePersonProfile(Json.decodeFromString<SpacePersonProfileDto>(ann))), null)
      }

      override suspend fun save(space: RemoteId, rule: SpacePersonRule, person: RemoteId, includeExisting: Boolean): SpacePersonRule = error("Not confirmed")
      override suspend fun resume(space: RemoteId, rule: SpacePersonRule): SpacePersonRule = error("No rule")
      override suspend fun pause(space: RemoteId, revision: RemoteId): SpacePersonRule = error("No rule")
      override suspend fun delete(space: RemoteId, revision: RemoteId): SpacePersonRule = error("No rule")
    }
    val family = space("Family", SpaceRole.Owner)
    compose.setContent {
      Window { PersonRuleSheet(family, calls, NoPictures, recognition = true, onChanged = { error("Not confirmed") }, onDismiss = {}) }
    }
    compose.waitUntil(10_000) { compose.onAllNodesWithText("Ann").fetchSemanticsNodes().isNotEmpty() }
    compose.onNodeWithText("Ann").performClick()
    compose.onNodeWithText("New photos only").assertIsDisplayed()
    compose.onNodeWithText("Existing and new photos").assertIsDisplayed()
    compose.waitForIdle()
    val compare = RoborazziOptions.CompareOptions(changeThreshold = .003f, imageComparator = SimpleImageComparator(maxDistance = .1f, hShift = 1, vShift = 1))
    captureScreenRoboImage("src/test/pictures/space-person-rule.png", RoborazziOptions(compareOptions = compare))
    compose.onNodeWithText("Existing and new photos").performClick()
    compose.onNodeWithText("Enable").performClick()
    compose.onNodeWithText("Confirm").assertIsDisplayed()
  }
}
