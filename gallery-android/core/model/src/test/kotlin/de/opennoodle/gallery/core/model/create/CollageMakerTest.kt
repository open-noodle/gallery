package de.opennoodle.gallery.core.model.create

import de.opennoodle.gallery.core.model.RemoteId
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** `web/src/lib/gallery/create/collage-editor.spec.ts`. */
class CollageMakerTest {
  private fun id(n: Int) = RemoteId(0, n.toLong())

  private fun make(available: Int, count: Int) = CollageMaker.of((1..available).map { CreatePhoto(id(it), 3000, 4000) }, count)!!

  @Test
  fun `starts with the first photos and leaves the others to choose from`() {
    val maker = make(10, 4)
    assertEquals((1..4).map(::id).toSet(), maker.chosen.toSet())
    assertEquals(4 to 10, maker.frames.size to maker.photos.size)
  }

  @Test
  fun `adds and removes photos within the limits`() {
    var maker = make(8, 5).choose(id(7))
    assertTrue(id(7) in maker.chosen)
    assertEquals(Collage.MAX_PHOTOS, maker.chosen.size)
    assertEquals(maker, maker.choose(id(8)))
    for (id in maker.chosen) maker = maker.choose(id)
    assertEquals(Collage.MIN_PHOTOS to Collage.MIN_PHOTOS, maker.chosen.size to maker.frames.size)
  }

  @Test
  fun `puts a new photo in the selected frame and leaves the others`() {
    val before = make(6, 3)
    val maker = before.select(1).choose(id(6))
    assertEquals(listOf(before.chosen[0], id(6), before.chosen[2]), maker.chosen)
    assertNull(maker.selected)
  }

  @Test
  fun `swaps two photos that are both on the page`() {
    val before = make(3, 3)
    assertEquals(before.chosen.reversed(), before.select(0).choose(before.chosen[2]).chosen)
  }

  @Test
  fun `keeps the zoom with the photo, not the frame`() {
    val before = make(3, 3)
    val maker = before.zoom(0, 99.0).select(0).choose(before.chosen[2])
    assertEquals(Collage.MAX_ZOOM, maker.viewOf(before.chosen[0]).zoom, 0.0)
    assertEquals(CollageView.Start, maker.viewOf(before.chosen[2]))
  }

  @Test
  fun `a second tap on a frame lets go of it, and a photo can be dragged`() {
    val maker = make(3, 3)
    assertNull(maker.select(1).select(1).selected)
    val dragged = maker.zoom(0, 2.0).drag(0, 40.0, 0.0)
    assertTrue(dragged.viewOf(maker.chosen[0]).x < CollageView.Start.x)
  }

  @Test
  fun `a change of the page keeps the photos where they are, a new layout may not`() {
    val maker = make(4, 4)
    val titled = maker.with(maker.design.copy(title = "Oslo", layout = CollageLayout.Booth))
    assertEquals(maker.chosen to maker.design.layout, titled.chosen to titled.design.layout)
    assertTrue(titled.design.page.hasTitle)
    assertEquals(CollageLayout.Booth, maker.withLayout(CollageLayout.Booth).design.layout)
  }

  @Test
  fun `a line returns to its place, and is held before a photo gets too narrow`() {
    val maker = make(4, 4).withLayout(CollageLayout.Grid1)
    val line = maker.lines.first()
    val moved = maker.move(line, 0.7)
    assertEquals(0.7, moved.design.cuts.getValue(line.id), 0.0)
    assertNotEquals(maker.frames, moved.frames)
    assertEquals(line.max, moved.move(line, 5.0).design.cuts.getValue(line.id), 0.0)
    assertEquals(maker.frames, moved.move(line, line.start + 0.01).frames)
  }

  @Test
  fun `moved lines are forgotten with another layout or number of photos`() {
    val maker = make(6, 4).withLayout(CollageLayout.Grid1)
    val moved = maker.move(maker.lines.first(), 0.7)
    val replaced = moved.select(0).choose(id(6))
    assertEquals("another photo in the same place leaves them", moved.design.cuts, replaced.design.cuts)
    val added = replaced.choose(id(5))
    assertEquals(5, added.chosen.size)
    assertTrue(added.design.cuts.isEmpty() && moved.withLayout(CollageLayout.Grid2).design.cuts.isEmpty())
  }

  @Test
  fun `a title that is moved is on the photos and cannot be lost`() {
    val maker = make(3, 3).let { it.with(it.design.copy(title = "Oslo")) }
    assertEquals(90.0, maker.design.page.titleBox.height, 1e-9)
    val moved = maker.moveTitle(CollagePoint(0.51, 3.0))
    assertEquals(CollageTitlePlace.Free to CollagePoint(0.5, 0.96), moved.design.titlePlace to moved.design.titleAt)
    assertEquals("a title on the photos takes no room from them", moved.with(moved.design.copy(title = " ")).frames, moved.frames)
  }

  @Test
  fun `a page of an earlier version is read, and a new one is kept as it is`() {
    val old = Json.decodeFromString<CollageDesign>("""{"layout":"Booth","title":"Oslo"}""")
    assertEquals(CollageDesign(CollageLayout.Booth, title = "Oslo"), old)
    val new = old.copy(titleFont = CollageFont.Hand, titleColor = 0xC2410C, cuts = mapOf("x50" to 0.7), titleAt = CollagePoint(0.2, 0.3), titlePlace = CollageTitlePlace.Free)
    assertEquals(new, Json.decodeFromString<CollageDesign>(Json.encodeToString(new)))
  }

  @Test
  fun `works with photos whose size is not known`() {
    val photos = listOf(CreatePhoto(id(1), null, null), CreatePhoto(id(2), 0, 5))
    assertEquals(listOf(id(1), id(2)), CollageMaker.of(photos)!!.chosen)
  }

  @Test
  fun `starts with as many as asked, within the limits`() {
    assertEquals(4, make(24, 4).chosen.size)
    assertEquals(Collage.MAX_PHOTOS, make(24, 99).chosen.size)
    assertEquals(Collage.MIN_PHOTOS, make(24, 1).chosen.size)
    assertEquals(3, make(3, 6).chosen.size)
  }

  @Test
  fun `is none of one photo, or of the same one twice`() {
    val one = CreatePhoto(id(1))
    assertNull(CollageMaker.of(listOf(one)))
    assertNull(CollageMaker.of(listOf(one, one)))
  }

  @Test
  fun `what is not there changes nothing`() {
    val maker = make(4, 3)
    assertEquals(maker, maker.choose(id(99)).select(7).remove(7).zoom(7, 2.0).drag(7, 1.0, 1.0))
  }
}
