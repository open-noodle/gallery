package de.opennoodle.gallery.core.sync

import de.opennoodle.gallery.core.api.StoredSession
import de.opennoodle.gallery.core.db.DatabaseTimelines
import de.opennoodle.gallery.testing.conformance.TimelineConformance
import de.opennoodle.gallery.testing.conformance.TimelineCoreUnderTest
import kotlinx.coroutines.flow.MutableStateFlow
import okhttp3.HttpUrl
import java.io.File
import java.time.ZoneId

/** This core's timelines, filled by its own sync. */
class TimelineConformanceTest : TimelineConformance() {
  private val stored = HashMap<File, StoredSession>()

  private inner class Core(private val folder: File, server: HttpUrl) : TimelineCoreUnderTest {
    private val rig = Rig(folder, server, stored = stored[folder] ?: StoredSession())
    private val zone = MutableStateFlow(ZoneId.of("UTC"))
    override val session get() = rig.sessions
    override val sync = SyncCoordinator(rig.scope, rig.sessions, rig.connection, rig.db, rig.cache, rig.foreground, zone, { _, _, _ -> })
    override val lockedFolder = MutableStateFlow(false)
    override val timelines = DatabaseTimelines(rig.scope, rig.db, rig.sessions.state, zone, lockedFolder = lockedFolder)

    override fun close() {
      stored[folder] = rig.stored
      rig.close()
    }
  }

  override fun core(folder: File, server: HttpUrl): TimelineCoreUnderTest = Core(folder, server)
}
