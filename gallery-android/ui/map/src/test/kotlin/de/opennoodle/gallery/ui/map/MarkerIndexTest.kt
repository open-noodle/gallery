package de.opennoodle.gallery.ui.map

import de.opennoodle.gallery.bench.pure.PureBenchmark
import de.opennoodle.gallery.core.api.MapMarkers
import de.opennoodle.gallery.core.model.GeoBounds
import de.opennoodle.gallery.core.model.GeoPoint
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.SplittableRandom
import kotlin.math.abs
import kotlin.math.hypot

class MarkerIndexTest {
  private fun markers(points: List<GeoPoint>, own: (Int) -> Boolean = { true }) = MapMarkers(
    points.size, LongArray(points.size) { it + 1L }, DoubleArray(points.size) { points[it].latitude }, DoubleArray(points.size) { points[it].longitude },
    BooleanArray(points.size, own),
  )

  private fun index(vararg points: GeoPoint) = MarkerIndex(markers(points.toList()))
  private val berlin = GeoPoint(52.52, 13.405)
  private val potsdam = GeoPoint(52.39, 13.06)
  private val fiji = GeoPoint(-18.1, 178.4)
  private val samoa = GeoPoint(-13.8, -172.1)

  @Test
  fun `photos near each other are one, and are told apart further in`() {
    val index = index(berlin, potsdam, fiji)
    val far = index.clusters(GeoBounds.World, 3.0)
    assertEquals(listOf(2, 1), far.map { it.count })
    assertEquals("it shows its newest", 0, far[0].newest)
    assertEquals(GeoBounds(52.39, 13.06, 52.52, 13.405), far[0].bounds)
    assertTrue(far[0].at.latitude in 52.39..52.52 && far[0].at.longitude in 13.06..13.405)
    assertEquals(listOf(1, 1, 1), index.clusters(GeoBounds.World, 12.0).map { it.count })
    assertEquals("one alone is where it was taken", fiji, far[1].at)
  }

  @Test
  fun `only what the map shows is there, also across the date line`() {
    val index = index(berlin, fiji, samoa)
    assertEquals(listOf(0), index.clusters(GeoBounds(50.0, 10.0, 55.0, 15.0), 8.0).map { it.newest })
    assertEquals(listOf(1, 2), index.clusters(GeoBounds(-30.0, 170.0, 0.0, -160.0), 6.0).map { it.newest })
    assertEquals(emptyList<Int>(), index.clusters(GeoBounds(0.0, -60.0, 10.0, -50.0), 6.0).map { it.newest })
  }

  @Test
  fun `one at the edge of what is shown is there before it is reached`() {
    assertEquals(1, index(berlin).clusters(GeoBounds(52.0, 13.41, 53.0, 14.0), 10.0).size)
  }

  @Test
  fun `many of one place stay one however far in`() {
    val index = MarkerIndex(markers(List(500) { berlin }))
    assertEquals(listOf(500), index.clusters(GeoBounds.World, 22.0).map { it.count })
    assertEquals(GeoBounds(52.52, 13.405, 52.52, 13.405), index.clusters(GeoBounds.World, 22.0).single().bounds)
  }

  @Test
  fun `every photo is in one cluster, no two clusters begin near each other, and where the map is changes nothing`() {
    val random = SplittableRandom(7)
    val points = List(3_000) {
      if (it % 3 == 0) GeoPoint(random.nextDouble(-85.0, 85.0), random.nextDouble(-180.0, 180.0))
      else GeoPoint(52 + random.nextDouble(.5), 13 + random.nextDouble(.5))
    }
    for (zoom in listOf(0, 2, 5, 9, 14)) {
      val index = MarkerIndex(markers(points))
      val all = index.clusters(GeoBounds.World, zoom.toDouble())
      assertEquals(points.size, all.sumOf { it.count })
      val radius = 44.0 / (512 * (1 shl zoom))
      val centers = all.map { MarkerIndex.worldX(points[it.newest].longitude) to MarkerIndex.worldY(points[it.newest].latitude) }
      for (i in centers.indices) for (j in 0 until i) {
        assertTrue("$zoom", hypot(centers[i].first - centers[j].first, centers[i].second - centers[j].second) > radius)
      }
      val near = GeoBounds(52.1, 13.1, 52.4, 13.4)
      val part = index.clusters(near, zoom + .9)
      val byNewest = all.associateBy { it.newest }
      for (one in part) assertEquals(byNewest.getValue(one.newest).count, one.count)
      assertTrue(all.filter { it.at in near }.all { whole -> part.any { it.newest == whole.newest } })
    }
  }

  @Test
  fun `home is where most of my own photos are, and nothing without any`() {
    val points = List(10) { GeoPoint(52.5 + it * .01, 13.4) } + List(4) { GeoPoint(-18.0, 178.0) } + List(50) { GeoPoint(40.0, -74.0) }
    val home = MarkerIndex(markers(points) { it < 14 }).home()!!
    assertTrue("$home", abs(home.latitude - 52.545) < .01 && abs(home.longitude - 13.4) < 1e-9)
    assertNull(MarkerIndex(markers(points) { false }).home())
    assertNull(MarkerIndex(MapMarkers.None).home())
  }

  @Test
  fun `the world's edges hold together`() {
    val index = index(GeoPoint(90.0, 180.0), GeoPoint(-90.0, -180.0), GeoPoint(90.0, -180.0))
    assertEquals(3, index.clusters(GeoBounds.World, 2.0).sumOf { it.count })
    assertEquals(GeoBounds(-90.0, -180.0, 90.0, 180.0), index.bounds)
    assertNull(MarkerIndex(MapMarkers.None).bounds)
    assertEquals(emptyList<MapCluster>(), MarkerIndex(MapMarkers.None).clusters(GeoBounds.World, 2.0))
  }

  /** A library's shape: a few places with nearly everything, and the rest anywhere. */
  private fun library(size: Int): MapMarkers {
    val random = SplittableRandom(1)
    return markers(List(size) {
      if (it % 10 == 0) GeoPoint(random.nextDouble(-60.0, 70.0), random.nextDouble(-180.0, 180.0))
      else GeoPoint(random.nextInt(20) * 2.0 + random.nextDouble(.1), random.nextInt(20) * 5.0 + random.nextDouble(.1))
    })
  }

  @Test
  fun `200,000 photos, at a zoom that was never asked for`() {
    val markers = library(200_000)
    for (zoom in listOf(0.0, 5.0, 10.0, 16.0)) PureBenchmark().assertWithin("zoom $zoom", 1_000.0) { MarkerIndex(markers).clusters(GeoBounds.World, zoom) }
    val index = MarkerIndex(markers)
    PureBenchmark().assertWithin("another part of it", 50.0) { index.clusters(GeoBounds(10.0, 10.0, 12.0, 12.0), 12.0) }
    PureBenchmark().assertGrowth("photos of one place", 20_000, 200_000, 40.0) { size -> MarkerIndex(markers(List(size) { berlin })).clusters(GeoBounds.World, 5.0) }
  }

  @Test
  fun `latitude there and back`() {
    for (latitude in listOf(-85.0, -33.8, 0.0, 12.5, 85.0)) assertEquals(latitude, MarkerIndex.latitudeOf(MarkerIndex.worldY(latitude)), 1e-9)
    for (longitude in listOf(-180.0, -1.5, 0.0, 180.0)) assertEquals(longitude, MarkerIndex.longitudeOf(MarkerIndex.worldX(longitude)), 1e-9)
  }
}
