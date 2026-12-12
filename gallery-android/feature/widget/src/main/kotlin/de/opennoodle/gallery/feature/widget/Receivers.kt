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

// Launchers keep these names: a widget of one that is gone is gone too.

class RandomWidgetReceiver : PhotoWidgetReceiver(WidgetKind.Random)

class MemoriesWidgetReceiver : PhotoWidgetReceiver(WidgetKind.Memories)
