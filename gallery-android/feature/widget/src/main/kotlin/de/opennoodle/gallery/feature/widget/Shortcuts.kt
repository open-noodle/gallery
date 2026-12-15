package de.opennoodle.gallery.feature.widget

import android.content.Context
import android.content.Intent
import android.content.pm.ShortcutManager
import androidx.core.content.pm.ShortcutInfoCompat
import androidx.core.content.pm.ShortcutManagerCompat
import androidx.core.graphics.drawable.IconCompat
import de.opennoodle.gallery.ui.design.strings.S
import de.opennoodle.gallery.ui.design.strings.Strings

/**
 * Puts the app's shortcuts ([QuickPlanner.shortcuts]) on its icon (`specs/2026-12-15-native-widgets-design.md`, "Android app
 * shortcuts"), as many as the launcher takes. Only a change is published, since the system limits how often an app in the background
 * may publish. [open]: the app at a link, as the widgets open it.
 */
class ShortcutPublisher(private val context: Context, private val open: (String?) -> Intent) {
  /** What was published last, in words; null: nothing since the process started, or cleared since. */
  private var published: List<Shown>? = null

  /** Cleared since the last list: nobody is signed in. */
  private var cleared = false

  private data class Shown(val id: String, val label: String, val longLabel: String, val link: String)

  /** [shortcuts] in the viewer's language, in their order, the first as many as the launcher takes. */
  fun publish(shortcuts: List<AppShortcut>, strings: Strings) {
    val taken = shortcuts.take(ShortcutManagerCompat.getMaxShortcutCountPerActivity(context).coerceAtLeast(0))
    val shown = taken.map { shortcut ->
      val title = shortcut.title.text(strings, 0)
      // "Family · 23 new photos" where the launcher has room for it.
      Shown(shortcut.type, title, listOfNotNull(title, shortcut.subtitle?.text(strings, 0)).joinToString(" · "), shortcut.link)
    }
    if (shown == published) return
    // A copy pinned to the home screen was turned off when the last account left: those this list names again come back, as it.
    val again = pinned().filter { id -> shown.any { it.id == id } }
    if (again.isNotEmpty()) context.getSystemService(ShortcutManager::class.java)?.enableShortcuts(again)
    val infos = taken.zip(shown).mapIndexed { rank, (shortcut, words) ->
      ShortcutInfoCompat.Builder(context, shortcut.type)
        .setShortLabel(words.label)
        .setLongLabel(words.longLabel)
        .setIcon(IconCompat.createWithResource(context, shortcutIconOf(shortcut.type)))
        .setIntent(intentOf(shortcut))
        .setRank(rank)
        .build()
    }
    if (ShortcutManagerCompat.setDynamicShortcuts(context, infos)) {
      published = shown
      cleared = false
    }
  }

  /**
   * Nobody is signed in: the shortcuts go, and a copy pinned to the home screen is turned off, since the Space one names a Space of the
   * account that left. The next account's list turns on again those it names.
   */
  fun clear(strings: Strings) {
    if (cleared) return
    ShortcutManagerCompat.removeAllDynamicShortcuts(context)
    val pinned = pinned()
    if (pinned.isNotEmpty()) ShortcutManagerCompat.disableShortcuts(context, pinned, strings.get(S.widget_sign_in))
    published = null
    cleared = true
  }

  /** The ids of the copies pinned to the home screen, turned off or not. */
  private fun pinned(): List<String> = context.getSystemService(ShortcutManager::class.java)?.pinnedShortcuts.orEmpty().map { it.id }

  /** The app at the shortcut's link; Back up now with the Backup widget's action, which starts a run as well. */
  private fun intentOf(shortcut: AppShortcut): Intent =
    open(schemed(shortcut.link)).apply { if (shortcut.type == QuickPlanner.BACKUP) action = Widgets.BACK_UP_NOW }
}

/** A shortcut's icon: the widgets' glyph on a disc, as launchers draw shortcuts. */
internal fun shortcutIconOf(type: String): Int = when (type) {
  QuickPlanner.SEARCH -> R.drawable.shortcut_search
  QuickPlanner.SPACE -> R.drawable.shortcut_spaces
  QuickPlanner.BACKUP -> R.drawable.shortcut_backup
  else -> R.drawable.shortcut_memories
}
