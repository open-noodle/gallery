package de.opennoodle.gallery.feature.widget

import android.annotation.SuppressLint
import android.app.PendingIntent
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.drawable.Icon
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import androidx.core.content.edit
import androidx.core.net.toUri
import de.opennoodle.gallery.core.model.SessionState
import de.opennoodle.gallery.ui.design.strings.S
import de.opennoodle.gallery.ui.design.strings.Strings
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/**
 * "Back up" in the quick settings (`specs/2026-12-15-native-widgets-design.md`, "System surfaces"): what waits as its subtitle, active
 * while backup runs. A tap opens the app on backup. It draws what the shelf's backup section says; the app asks it to listen again
 * whenever that changes, since a tile is drawn only while it listens.
 */
class BackupTile : TileService() {
  private var scope: CoroutineScope? = null

  override fun onTileAdded() {
    added(this, true)
  }

  override fun onTileRemoved() {
    added(this, false)
  }

  override fun onStartListening() {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate).also { scope = it }
    scope.launch {
      val widgets = widgetsOf(this@BackupTile) ?: return@launch
      // Listening is the only time a tile is told: the app follows backup from now on.
      if (!isAdded(this@BackupTile)) added(this@BackupTile, true).also { widgets.recheck() }
      val account = (widgets.session.value as? SessionState.Active)?.session?.account?.local
      val backup = account?.let { ((widgets.shelf.contents.value.of(it)) as? ShelfContents.Ready)?.shelf?.backup }
      qsTile?.let { draw(it, tileOf(backup, widgets.strings())) }
    }
  }

  override fun onStopListening() {
    scope?.cancel()
    scope = null
  }

  @SuppressLint("StartActivityAndCollapseDeprecated")
  override fun onClick() {
    val intent = Intent(Intent.ACTION_VIEW, schemed(BackupPlan.LINK).toUri()).setPackage(packageName).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
      startActivityAndCollapse(PendingIntent.getActivity(this, 0, intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT))
    } else {
      @Suppress("DEPRECATION")
      startActivityAndCollapse(intent)
    }
  }

  private fun draw(tile: Tile, shown: TileState) {
    tile.label = shown.label
    tile.subtitle = shown.subtitle
    tile.state = if (shown.active) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
    tile.icon = Icon.createWithResource(this, R.drawable.widget_cloud)
    tile.updateTile()
  }

  companion object {
    private const val PREFERENCES = "widgets"
    private const val ADDED = "backup_tile"

    fun isAdded(context: Context): Boolean = context.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE).getBoolean(ADDED, false)

    private fun added(context: Context, added: Boolean) =
      context.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE).edit { putBoolean(ADDED, added) }

    /** Backup moved: the tile is drawn again the next time it can be. */
    fun ask(context: Context) {
      if (isAdded(context)) requestListeningState(context, ComponentName(context, BackupTile::class.java))
    }
  }
}

/** What the tile shows. */
data class TileState(val label: String, val subtitle: String?, val active: Boolean)

/** "Back up", with what waits ("12 waiting", "All backed up", "Backup is off") under it, active while backup runs. */
fun tileOf(backup: ShelfBackup?, strings: Strings): TileState {
  val subtitle = when {
    backup == null -> null
    backup.stateName == "off" -> strings.get(S.widget_backup_off)
    backup.waiting > 0 -> strings.get(S.widget_backup_waiting, "count" to backup.waiting)
    else -> strings.get(S.widget_backup_all_done)
  }
  return TileState(strings.get(S.widget_backup_tile), subtitle, backup?.stateName == "running")
}
