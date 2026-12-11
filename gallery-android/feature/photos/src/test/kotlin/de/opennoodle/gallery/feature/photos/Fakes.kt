package de.opennoodle.gallery.feature.photos

import de.opennoodle.gallery.core.api.AssetDetails
import de.opennoodle.gallery.core.api.RowChange
import de.opennoodle.gallery.core.api.TimelineCapability
import de.opennoodle.gallery.core.api.TimelinePort
import de.opennoodle.gallery.core.api.TimelineScope
import de.opennoodle.gallery.core.api.TimelineSource
import de.opennoodle.gallery.core.api.TimelineState
import de.opennoodle.gallery.core.model.RemoteId
import de.opennoodle.gallery.core.model.RowKey
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emptyFlow

internal class FakeTimelines : TimelinePort {
  val opened = ArrayList<FakeSource>()
  override val hasTimelineSpace = MutableStateFlow(false)
  override fun open(scope: TimelineScope): TimelineSource = FakeSource(scope).also { opened += it }
  override suspend fun rowOf(asset: RemoteId): RowKey? = null
}

internal class FakeSource(override val scope: TimelineScope) : TimelineSource {
  override val capabilities = setOf(TimelineCapability.Days)
  override val state = MutableStateFlow<TimelineState>(TimelineState.Loading)
  override val changes: Flow<RowChange> = emptyFlow()
  var closes = 0
  var refreshes = 0
  var asked = 0

  override suspend fun details(rows: Collection<RowKey>): List<AssetDetails> = emptyList<AssetDetails>().also { asked++ }

  override fun refresh() {
    refreshes++
  }

  override fun close() {
    closes++
  }
}
