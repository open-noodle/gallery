package de.opennoodle.gallery.feature.widget

import android.appwidget.AppWidgetManager
import android.content.Context
import android.os.Bundle
import androidx.glance.appwidget.GlanceAppWidgetReceiver

/** Asked when a widget is added, after a start of the phone and after an update of the app. */
sealed class PhotoWidgetReceiver(private val kind: WidgetKind) : GlanceAppWidgetReceiver() {
  override val glanceAppWidget = widgetOf(kind)

  override fun onUpdate(context: Context, appWidgetManager: AppWidgetManager, appWidgetIds: IntArray) {
    super.onUpdate(context, appWidgetManager, appWidgetIds)
    appWidgetIds.forEach { WidgetWork.schedule(context, it, kind) }
  }

  override fun onAppWidgetOptionsChanged(context: Context, appWidgetManager: AppWidgetManager, appWidgetId: Int, newOptions: Bundle) {
    super.onAppWidgetOptionsChanged(context, appWidgetManager, appWidgetId, newOptions)
    WidgetWork.now(context, appWidgetId, kind, again = true)
  }

  override fun onDeleted(context: Context, appWidgetIds: IntArray) {
    super.onDeleted(context, appWidgetIds)
    appWidgetIds.forEach { WidgetWork.forget(context, it, kind) }
  }
}

/**
 * A widget of the shelf's facts, without photos of its own to change: drawn when it is added and whenever the app writes what it
 * shows, never by a clock of its own.
 */
sealed class StatusWidgetReceiver(private val kind: WidgetKind) : GlanceAppWidgetReceiver() {
  override val glanceAppWidget = widgetOf(kind)

  override fun onUpdate(context: Context, appWidgetManager: AppWidgetManager, appWidgetIds: IntArray) {
    super.onUpdate(context, appWidgetManager, appWidgetIds)
    appWidgetIds.forEach { WidgetWork.now(context, it, kind) }
  }

  override fun onDeleted(context: Context, appWidgetIds: IntArray) {
    super.onDeleted(context, appWidgetIds)
    appWidgetIds.forEach { WidgetWork.forget(context, it, kind) }
  }
}

// Launchers keep these names: a widget of one that is gone is gone too.

class RandomWidgetReceiver : PhotoWidgetReceiver(WidgetKind.Random)

class MemoriesWidgetReceiver : PhotoWidgetReceiver(WidgetKind.Memories)

class PulseWidgetReceiver : StatusWidgetReceiver(WidgetKind.Pulse)

class BackupWidgetReceiver : StatusWidgetReceiver(WidgetKind.Backup)

class MosaicWidgetReceiver : StatusWidgetReceiver(WidgetKind.Mosaic)

class PersonWidgetReceiver : StatusWidgetReceiver(WidgetKind.Person)

class BirthdaysWidgetReceiver : StatusWidgetReceiver(WidgetKind.Birthdays)

class QuickWidgetReceiver : StatusWidgetReceiver(WidgetKind.Quick)

class CleanupWidgetReceiver : StatusWidgetReceiver(WidgetKind.Cleanup)
