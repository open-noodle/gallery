package de.opennoodle.gallery.core.model.create

import de.opennoodle.gallery.core.model.RemoteId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CreationTest {
  @Test
  fun `a recipe says all that its kind needs`() {
    assertTrue(CreationRecipe(CreationWhen.Trip).isComplete)
    assertFalse(CreationRecipe(CreationWhen.Person).isComplete)
    assertTrue(CreationRecipe(CreationWhen.Person, person = RemoteId(0, 1)).isComplete)
    assertFalse(CreationRecipe(CreationWhen.Words, words = " ").isComplete)
    assertTrue(CreationRecipe(CreationWhen.Words, words = "snow").isComplete)
  }

  @Test
  fun `another kind of photos can rule out what was to be made`() {
    val recipe = CreationRecipe(CreationWhen.Person, make = CreationMake.ThenAndNow)
    assertEquals(CreationMake.ThenAndNow, recipe.waitingFor(CreationWhen.Place).make)
    assertEquals(CreationMake.Collage, recipe.waitingFor(CreationWhen.Trip).make)
    assertEquals(CreationMake.Strip, recipe.copy(make = CreationMake.Strip).waitingFor(CreationWhen.Trip).make)
  }

  @Test
  fun `only a burst becomes a flipbook`() {
    assertEquals(listOf(CreationWhen.Burst), CreationWhen.entries.filter { CreationMake.Flipbook in CreationMake.of(it) })
    assertEquals(CreationWhen.entries - CreationWhen.Burst, CreationWhen.entries.filter { CreationMake.Film in CreationMake.of(it) })
    val recipe = CreationRecipe(CreationWhen.Burst, make = CreationMake.Flipbook)
    assertEquals(CreationMake.Collage, recipe.waitingFor(CreationWhen.Pet).make)
  }

  @Test
  fun `a single photo and a flipbook have no page`() {
    for (make in listOf(CreationMake.Styled, CreationMake.Flipbook)) {
      assertNull(CreationPicture(make, CreationLook.Film, emptyList()).design(listOf(CollageSize(4.0, 3.0))))
    }
  }

  @Test
  fun `a look keeps what is see-through`() {
    val pixels = intArrayOf(0x40FF0000, 0x00102030)
    CreationLook.Noir.apply(pixels)
    assertEquals(listOf(0x40, 0), pixels.map { it ushr 24 })
  }
}
