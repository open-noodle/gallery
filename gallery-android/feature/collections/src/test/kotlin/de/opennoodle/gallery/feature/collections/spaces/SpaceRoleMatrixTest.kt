package de.opennoodle.gallery.feature.collections.spaces

import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.opennoodle.gallery.core.api.CollectionChange
import de.opennoodle.gallery.core.api.MemberManagement
import de.opennoodle.gallery.core.api.Space
import de.opennoodle.gallery.core.model.SpaceRole
import de.opennoodle.gallery.feature.collections.FakeCollections
import de.opennoodle.gallery.feature.collections.FakeTimelines
import de.opennoodle.gallery.feature.collections.NoPictures
import de.opennoodle.gallery.feature.collections.PlainGrid
import de.opennoodle.gallery.feature.collections.Window
import de.opennoodle.gallery.feature.collections.albums.CollectionHooks
import de.opennoodle.gallery.feature.collections.context
import de.opennoodle.gallery.feature.collections.id
import de.opennoodle.gallery.feature.collections.FakeList
import de.opennoodle.gallery.feature.collections.member
import de.opennoodle.gallery.feature.collections.serverMember
import de.opennoodle.gallery.feature.collections.space
import de.opennoodle.gallery.feature.collections.syncDone
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/**
 * Every role, every setting that changes the answer and the server there or not, against every control of a space's page and of its
 * members' page (CLAUDE.md rule 7, the action matrix, `space_permissions.dart`, `space_member_permissions.dart`). The expectations are
 * [TRUTH], written from the space roles' rules, not from `spaceAccess`. A control that is off or not there starts nothing.
 */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w800dp-h1280dp-mdpi")
class SpaceRoleMatrixTest {
  @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

  enum class Actor(val role: SpaceRole?) { Owner(SpaceRole.Owner), Editor(SpaceRole.Editor), Viewer(SpaceRole.Viewer), NotMember(null) }

  /** What the owner chose for editors, as the server answers for the viewer. Null: a server without the setting. */
  enum class Setting(val editors: Boolean?) { NoSetting(null), EditorsMay(true), EditorsMayNot(false) }

  private val controls = listOf(
    "space-view-people", "space-add", "menu-preferences", "menu-members", "menu-albums", "menu-edit", "menu-cover", "menu-leave", "menu-delete",
    "add-member", "change-role", "remove-member", "permissions", "timeline", "person-names", "favorites",
  )

  /**
   * on: offered; off: shown, but without the server it does nothing; -: not there. Members are managed only with the server,
   * so offline those are not there at all. Owners manage members always; editors where the owner let them; a server
   * that does not know the setting lets owners alone. Permissions are the owner's, where the server has them.
   */
  private fun truth(actor: Actor, setting: Setting, online: Boolean, control: String): String {
    val member = actor.role != null
    val writer = actor == Actor.Owner || actor == Actor.Editor
    val owner = actor == Actor.Owner
    val editorsMay = actor == Actor.Editor && setting.editors == true
    fun needsServer(offered: Boolean) = when {
      !offered -> "-"
      online -> "on"
      else -> "off"
    }
    fun managed(offered: Boolean) = if (offered && online) "on" else "-"
    return when (control) {
      "space-add", "menu-edit", "menu-cover" -> needsServer(writer)
      // Their own, whatever their role: nobody's but theirs.
      "menu-preferences", "timeline", "person-names", "favorites" -> needsServer(member)
      "space-view-people", "menu-members", "menu-albums" -> if (member) "on" else "-"
      "menu-leave" -> needsServer(member && !owner)
      "menu-delete" -> needsServer(owner)
      "add-member", "change-role" -> managed(owner || editorsMay)
      "remove-member" -> managed(owner)
      "permissions" -> managed(owner && setting.editors != null)
      else -> error(control)
    }
  }

  private fun management(actor: Actor, setting: Setting): MemberManagement? = setting.editors?.let { editors ->
    val owner = actor == Actor.Owner
    val decided = owner || actor == Actor.Editor && editors
    MemberManagement(editors, editors, false, false, decided, decided)
  }

  private fun spaceFor(actor: Actor, setting: Setting): Space {
    val members = listOf(member(if (actor == Actor.Owner) "me" else "ann", SpaceRole.Owner), member("ben", SpaceRole.Editor), member("cleo", SpaceRole.Viewer)) +
      if (actor == Actor.Owner || actor == Actor.NotMember) emptyList() else listOf(member("me", actor.role))
    return space("Family", actor.role, owner = if (actor == Actor.Owner) "me" else "ann", members = members, management = management(actor, setting))
  }

  private var shown by mutableStateOf<Pair<Space, Boolean>?>(null)
  private val collections = FakeCollections()

  private fun stateOf(tag: String): String {
    val nodes = compose.onAllNodesWithTag(tag).fetchSemanticsNodes()
    if (nodes.isEmpty()) return "-"
    return if (SemanticsProperties.Disabled in nodes.first().config) "off" else "on"
  }

  private fun look(actor: Actor, setting: Setting, online: Boolean): Map<String, String> {
    val space = spaceFor(actor, setting)
    collections.showSpace(space)
    collections.memberLists[space.id] = FakeList(space.members.map { serverMember(it, person = false, favorites = false) })
    collections.changes.clear()
    val seen = HashMap<String, String>()
    // The space's page and its menu.
    page = Page.Space
    shown = space to online
    compose.waitForIdle()
    seen["space-view-people"] = stateOf("space-view-people")
    seen["space-add"] = stateOf("space-add")
    if (stateOf("space-menu") != "-") {
      compose.onNodeWithTag("space-menu").performClick()
      compose.waitForIdle()
    }
    for (tag in listOf("menu-preferences", "menu-members", "menu-albums", "menu-edit", "menu-cover", "menu-leave", "menu-delete")) seen[tag] = stateOf(tag)
    // Whatever is off does nothing when tapped.
    for (tag in seen.filterValues { it == "off" }.keys) if (tag.startsWith("menu-")) compose.onNodeWithTag(tag).performClick()
    compose.waitForIdle()
    // Its members.
    page = Page.Members
    shown = null
    compose.waitForIdle()
    shown = space to online
    compose.waitForIdle()
    seen["add-member"] = stateOf("add-member")
    seen["remove-member"] = stateOf("remove:${id("cleo")}")
    seen["permissions"] = stateOf("permissions")
    val cleo = "member:${id("cleo")}"
    seen["change-role"] = if (compose.onAllNodesWithTag(cleo).fetchSemanticsNodes().firstOrNull()?.config?.contains(androidx.compose.ui.semantics.SemanticsActions.OnClick) == true) {
      compose.onNodeWithTag(cleo).performClick()
      compose.waitForIdle()
      stateOf("choice:make:Editor")
    } else "-"
    compose.waitForIdle()
    // What the viewer chooses for themselves.
    page = Page.Preferences
    shown = null
    compose.waitForIdle()
    shown = space to online
    compose.waitForIdle()
    for ((control, tag) in listOf("timeline" to "Timeline", "person-names" to "PersonNames", "favorites" to "Favorites")) {
      seen[control] = stateOf("preference:$tag")
      if (seen[control] == "off") compose.onNodeWithTag("preference:$tag").performClick()
    }
    compose.waitForIdle()
    assertEquals("nothing that is off or missing was asked for: $actor $setting $online", emptyList<CollectionChange>(), collections.changes.filter { it !is CollectionChange.SpaceViewed })
    return seen
  }

  private enum class Page { Space, Members, Preferences }

  private var page by mutableStateOf(Page.Space)

  @Test
  fun `every role, setting and connection against every control`() {
    compose.setContent {
      Window {
        val scope = rememberCoroutineScope()
        val now = shown
        if (now != null) {
          val (space, online) = now
          val model = androidx.compose.runtime.remember(space, online) {
            SpaceModel(scope, collections, FakeTimelines(), MutableStateFlow(context(online)), syncDone(), space.id)
          }
          when (page) {
            Page.Space -> SpacePage(model, collections, PlainGrid, NoPictures, CollectionHooks({}), {})
            Page.Members -> MembersPage(model, NoPictures, {}, {})
            Page.Preferences -> PreferencesPage(model) {}
          }
        }
      }
    }
    val grid = StringBuilder()
    val wrong = ArrayList<String>()
    for (actor in Actor.entries) for (setting in Setting.entries) for (online in listOf(true, false)) {
      val seen = look(actor, setting, online)
      grid.append("${actor.name.padEnd(9)} ${setting.name.padEnd(13)} ${if (online) "online " else "offline"}")
      for (control in controls) {
        val expected = truth(actor, setting, online, control)
        val actual = seen.getValue(control)
        grid.append(" ").append(actual.padEnd(3))
        if (expected != actual) wrong += "$actor $setting online=$online $control: expected $expected, was $actual"
      }
      grid.append('\n')
    }
    assertEquals(wrong.joinToString("\n"), 0, wrong.size)
    val snapshot = javaClass.getResource("/space-role-matrix.txt")?.readText()
    val header = "actor     setting       server  " + controls.joinToString(" ") + "\n"
    if (snapshot != header + grid) java.io.File("build/space-role-matrix.txt").writeText(header + grid)
    assertEquals("the grid changed; if on purpose, copy build/space-role-matrix.txt to src/test/resources", snapshot, header + grid.toString())
  }
}
