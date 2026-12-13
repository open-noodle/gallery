package de.opennoodle.gallery.core.sync

import de.opennoodle.gallery.core.db.DatabaseTimelines
import de.opennoodle.gallery.testing.conformance.MutationConformance
import de.opennoodle.gallery.testing.conformance.MutationCoreUnderTest
import de.opennoodle.gallery.testing.conformance.MutationWorld
import kotlinx.coroutines.flow.MutableStateFlow
import okhttp3.HttpUrl
import java.io.File
import java.time.ZoneId

/** This core's changes, over its own sync and timelines. */
class MutationConformanceTest : MutationConformance() {
  override fun core(folder: File, server: HttpUrl, world: MutationWorld) = object : MutationCoreUnderTest {
    private val rig = Rig(folder, server)
    private val zone = MutableStateFlow(ZoneId.of("UTC"))
    override val session get() = rig.sessions
    override val sync = SyncCoordinator(rig.scope, rig.sessions, rig.connection, rig.db, rig.cache, rig.foreground, zone, { _, _, _ -> })
    override val timelines = DatabaseTimelines(rig.scope, rig.db, rig.sessions.state, zone)
    override val mutations = AssetMutations(
      rig.scope, rig.sessions, rig.connection, rig.db, { world.capabilities }, world.tasks, world.device,
      log = { _, text, e -> rig.logged += "$text $e" }, step = world.step,
    )

    override fun close() = rig.close()
  }
}
