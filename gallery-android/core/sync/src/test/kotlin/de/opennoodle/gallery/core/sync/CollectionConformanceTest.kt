package de.opennoodle.gallery.core.sync

import de.opennoodle.gallery.core.api.ServerLists
import de.opennoodle.gallery.testing.conformance.CollectionConformance
import de.opennoodle.gallery.testing.conformance.CollectionCoreUnderTest
import de.opennoodle.gallery.testing.conformance.SaidLists
import kotlinx.coroutines.flow.MutableStateFlow
import okhttp3.HttpUrl
import java.io.File
import java.time.ZoneId

/** This core's albums and spaces, over its own sync. */
class CollectionConformanceTest : CollectionConformance() {
  override fun core(folder: File, server: HttpUrl, lists: SaidLists) = object : CollectionCoreUnderTest {
    private val rig = Rig(folder, server)
    override val session get() = rig.sessions
    override val sync = SyncCoordinator(rig.scope, rig.sessions, rig.connection, rig.db, rig.cache, rig.foreground, MutableStateFlow(ZoneId.of("UTC")), { _, _, _ -> })
    override val collections = Collections(
      rig.scope, rig.sessions, rig.connection, rig.db, lists, ServerLists(rig.scope, rig.sessions, rig.connection.link, rig.cache), sync,
      log = { _, text, e -> rig.logged += "$text $e" },
    )

    override fun close() = rig.close()
  }
}
