package de.opennoodle.gallery.feature.widget

import android.content.Context
import android.content.Intent
import android.content.pm.ShortcutManager
import androidx.core.content.pm.ShortcutManagerCompat
import androidx.core.net.toUri
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.opennoodle.gallery.core.model.RemoteId
import de.opennoodle.gallery.ui.design.strings.AppLocale
import de.opennoodle.gallery.ui.design.strings.StringsLoader
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows

/** The app's shortcuts as the launcher is given them: in order, in words, at their links, as many as it takes, and gone at sign-out. */
@RunWith(AndroidJUnit4::class)
class ShortcutsTest {
  private val context: Context = ApplicationProvider.getApplicationContext()
  private val manager = context.getSystemService(ShortcutManager::class.java)
  private val strings = StringsLoader(context).load(AppLocale("en"))
  private val family = RemoteId.parse("50000000-0000-4000-8000-000000000001")!!

  private val publisher = ShortcutPublisher(context) { link -> Intent("app").setClassName("app", "Main").apply { if (link != null) setAction(Intent.ACTION_VIEW).setData(link.toUri()) } }

  private val shelf = ShelfContents.Ready(
    Shelf(
      writtenAt = 1, account = "a",
      collections = listOf(ShelfCollection("space:$family", "Family", ShelfCollection.SPACE)),
      facts = mapOf("space:$family" to ShelfFacts(name = "Family", newCount = 23)),
    ),
  )

  private val dynamic get() = ShortcutManagerCompat.getDynamicShortcuts(context).sortedBy { it.rank }

  @Test
  fun `search, the busiest Space, back up now and on this day, each at its link, back up now starting a run`() {
    publisher.publish(QuickPlanner.shortcuts(shelf), strings)
    assertEquals(listOf("search", "space", "backup", "memories"), dynamic.map { it.id })
    assertEquals(listOf("Search", "Family", "Back up now", "On this day"), dynamic.map { "${it.shortLabel}" })
    assertEquals("Family · 23 new photos", "${dynamic[1].longLabel}")
    assertEquals(
      listOf("noodle-gallery://search", "noodle-gallery://space?id=$family", "noodle-gallery://backup?now=1", "noodle-gallery://memory"),
      dynamic.map { it.intent.dataString },
    )
    assertEquals(listOf(Intent.ACTION_VIEW, Intent.ACTION_VIEW, Widgets.BACK_UP_NOW, Intent.ACTION_VIEW), dynamic.map { it.intent.action })
    assertTrue(dynamic.all { it.intent.component?.className == "Main" })
  }

  @Test
  fun `no more than the launcher takes, the first ones`() {
    Shadows.shadowOf(manager).setMaxShortcutCountPerActivity(2)
    publisher.publish(QuickPlanner.shortcuts(shelf), strings)
    assertEquals(listOf("search", "space"), dynamic.map { it.id })
  }

  @Test
  fun `the Space follows the newest facts, and a list that did not change is not published again`() {
    publisher.publish(QuickPlanner.shortcuts(shelf), strings)
    val quiet = ShelfContents.Ready(shelf.shelf.copy(facts = mapOf("space:$family" to ShelfFacts(name = "Family", newCount = 0))))
    publisher.publish(QuickPlanner.shortcuts(quiet), strings)
    assertEquals(listOf("search", "backup", "memories"), dynamic.map { it.id })
    ShortcutManagerCompat.removeAllDynamicShortcuts(context)
    publisher.publish(QuickPlanner.shortcuts(quiet), strings)
    assertEquals("the same list again: nothing asked of the launcher", emptyList<String>(), dynamic.map { it.id })
  }

  @Test
  fun `signed out, none, and a pinned copy is turned off until the next account names it again`() {
    Shadows.shadowOf(manager).setIsRequestPinShortcutSupported(true)
    publisher.publish(QuickPlanner.shortcuts(shelf), strings)
    val space = manager.dynamicShortcuts.single { it.id == "space" }
    ShortcutManagerCompat.requestPinShortcut(context, ShortcutManagerCompat.getDynamicShortcuts(context).single { it.id == "space" }, null)
    publisher.clear(strings)
    assertEquals(emptyList<String>(), dynamic.map { it.id })
    assertEquals(listOf("space"), manager.pinnedShortcuts.map { it.id })
    // Robolectric's way of saying a shortcut is off: it is refused.
    assertThrows("it names a Space of the account that left, and is off", IllegalArgumentException::class.java) { manager.createShortcutResultIntent(space) }
    publisher.publish(QuickPlanner.shortcuts(shelf), strings)
    // Robolectric keeps a pinned one apart from the list.
    assertEquals(setOf("search", "space", "backup", "memories"), (manager.dynamicShortcuts + manager.pinnedShortcuts).map { it.id }.toSet())
    manager.createShortcutResultIntent(space)
  }

  @Test
  fun `before the first shelf, none`() {
    publisher.publish(QuickPlanner.shortcuts(shelf), strings)
    publisher.publish(QuickPlanner.shortcuts(ShelfContents.SignedOut), strings)
    assertEquals(emptyList<String>(), dynamic.map { it.id })
  }
}
