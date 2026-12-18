package de.opennoodle.gallery.ui.map

import androidx.compose.runtime.saveable.SaverScope
import de.opennoodle.gallery.core.model.GeoBounds
import de.opennoodle.gallery.core.model.GeoPoint
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class MapStateTest {
  private fun saved(state: MapState) = with(MapState.saver) { SaverScope { true }.save(state) }!!

  @Test
  fun `where it was survives the process, also where it was nowhere`() {
    val state = MapState().apply { settle(MapPosition(GeoPoint(52.5, 13.4), 7.5), GeoBounds.World) }
    assertEquals(MapPosition(GeoPoint(52.5, 13.4), 7.5), MapState.saver.restore(saved(state))!!.position)
    assertNull(MapState.saver.restore(saved(MapState()))!!.position)
  }

  @Test
  fun `zooming stays within the map, and means nothing before there is one`() {
    val state = MapState()
    state.zoomBy(1.0)
    assertNull(state.wanted)
    state.settle(MapPosition(GeoPoint(1.0, 2.0), 19.5), GeoBounds.World)
    state.zoomBy(1.0)
    assertEquals(MapState.Move.To(MapPosition(GeoPoint(1.0, 2.0), 20.0)), state.wanted)
    state.settle(MapPosition(GeoPoint(1.0, 2.0), .5), GeoBounds.World)
    state.zoomBy(-1.0)
    assertEquals(MapState.Move.To(MapPosition(GeoPoint(1.0, 2.0), 0.0)), state.wanted)
  }

  @Test
  fun `a cluster is looked at from nearer, at least a step, at most the deepest, and centred on it`() {
    val state = MapState()
    val around = GeoBounds(48.0, 2.0, 49.0, 3.0)
    state.closer(GeoPoint(48.5, 2.5), around)
    assertNull("before there is a map", state.wanted)
    state.settle(MapPosition(GeoPoint(1.0, 2.0), 16.0), GeoBounds.World)
    state.closer(GeoPoint(48.5, 2.5), around)
    assertEquals(MapState.Move.Closer(GeoPoint(48.5, 2.5), around, 17.0), state.wanted)
    // A fit nearer than a step is taken; one farther (photos a street apart, seen from a street) is not.
    assertEquals(17.0, MapState.closerZoom(16.0, 12.0), 0.0)
    assertEquals(18.5, MapState.closerZoom(16.0, 18.5), 0.0)
    assertEquals(17.0, MapState.closerZoom(16.0, null), 0.0)
    assertEquals(MapState.DEEPEST, MapState.closerZoom(19.5, 25.0), 0.0)
    assertEquals(MapState.DEEPEST, MapState.closerZoom(MapState.DEEPEST, null), 0.0)
  }
}
