package de.opennoodle.gallery.feature.create

import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.opennoodle.gallery.core.api.Person
import de.opennoodle.gallery.core.api.PersonRef
import de.opennoodle.gallery.core.model.AppError
import de.opennoodle.gallery.core.model.create.Creation
import de.opennoodle.gallery.core.model.create.CreationLook
import de.opennoodle.gallery.core.model.create.CreationMake
import de.opennoodle.gallery.core.model.create.CreationOften
import de.opennoodle.gallery.core.model.create.CreationPicture
import de.opennoodle.gallery.core.model.create.CreationRecipe
import de.opennoodle.gallery.core.model.create.CreationRule
import de.opennoodle.gallery.core.model.create.CreationWhen
import de.opennoodle.gallery.feature.create.RuleEditor.Preview
import de.opennoodle.gallery.ui.design.strings.AppLocale
import de.opennoodle.gallery.ui.design.strings.S
import de.opennoodle.gallery.ui.design.strings.Strings
import de.opennoodle.gallery.ui.design.strings.StringsLoader
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** The same cases as the iPhone app's `RulesModelTests`. */
@RunWith(AndroidJUnit4::class)
class RulesModelTest {
  private lateinit var ports: FakeCreations
  private val fixed = CreationRule(
    id(1), CreationRecipe(CreationWhen.Words, words = "sunset", make = CreationMake.Styled, look = CreationLook.Golden), fixedKey = "golden_hour",
  )
  private val own = CreationRule(id(2), CreationRecipe(CreationWhen.Words, words = "Flowers", look = CreationLook.Candy), "Garden", CreationOften.Month)

  private suspend fun CoroutineScope.rules(): RulesModel {
    ports = FakeCreations(this).apply { ruleList = listOf(fixed, own) }
    val model = RulesModel(ports)
    assertNull(model.rules)
    model.load()
    return model
  }

  private fun CoroutineScope.editor(rule: CreationRule? = null, pause: Long = 0): RuleEditor {
    ports = FakeCreations(this)
    return RuleEditor(ports, rule, pause = pause)
  }

  @Test
  fun `the user's own are apart from the ones everybody has`() = runBlocking {
    val model = rules()
    assertEquals(listOf(fixed), model.fixed)
    assertEquals(listOf(own), model.own)
    assertNull(model.problem)
  }

  @Test
  fun `a switch that the server did not take goes back`() = runBlocking {
    val model = rules()
    model.turn(fixed, false)
    assertEquals(listOf(false), model.fixed.map { it.isOn })
    ports.refuses = AppError.Offline
    model.turn(model.fixed[0], true)
    assertEquals(listOf(false), model.fixed.map { it.isOn })
    assertEquals(S.backup_say_away, model.problem)
  }

  @Test
  fun `deleted elsewhere is deleted`() = runBlocking {
    val model = rules()
    ports.refuses = AppError.Offline
    model.delete(own)
    assertEquals(listOf(own), model.own)
    assertEquals(S.backup_say_away, model.problem)
    ports.refuses = AppError.Forbidden
    model.delete(own)
    assertEquals(S.errors_something_went_wrong, model.problem)
    ports.refuses = AppError.Gone
    model.delete(own)
    assertTrue(model.own.isEmpty())
    assertEquals(listOf(fixed), model.fixed)
    assertNull(model.problem)
  }

  @Test
  fun `a new rule comes first and a changed one keeps its place`() = runBlocking {
    val model = rules()
    model.put(own.copy(name = "Roses"))
    model.put(CreationRule(id(3), CreationRecipe(CreationWhen.Trip), "New"))
    assertEquals(listOf("New", "Roses"), model.own.map { it.name })
  }

  @Test
  fun `a rule says what it needs before it is looked up or saved`() = runBlocking {
    val editor = editor()
    assertTrue(editor.isNew && editor.canSave)
    assertEquals(Preview.Looking, editor.preview)
    editor.recipe = editor.recipe.waitingFor(CreationWhen.Person)
    assertFalse(editor.canSave)
    assertNull(editor.wanted)
    assertEquals(Preview.None, editor.preview)
    editor.look()
    assertNull(editor.save("When"))
    assertTrue(ports.said.isEmpty())
    editor.choose(id(5), "Ada")
    editor.look()
    assertEquals(listOf("preview person - person collage none"), ports.said)
    assertTrue(editor.canSave)
    // Another kind forgets nothing, but asks only for what it needs.
    editor.recipe = editor.recipe.copy(words = "  Snow ").waitingFor(CreationWhen.Words)
    editor.look()
    assertEquals("preview words Snow - collage none", ports.said.last())
  }

  @Test
  fun `another look is drawn from the same photos`() = runBlocking {
    val editor = editor()
    editor.look()
    editor.recipe = editor.recipe.copy(look = CreationLook.Noir)
    editor.look()
    assertEquals(1, ports.said.size)
    val picture = (editor.preview as Preview.Found).picture
    assertEquals(CreationLook.Noir, picture.look)
    assertEquals(2, picture.photos.size)
    assertEquals(300, editor.draw(picture, 300)?.first?.width)
    editor.recipe = editor.recipe.copy(make = CreationMake.Strip)
    assertEquals(Preview.Looking, editor.preview)
  }

  @Test
  fun `a film has no look`() = runBlocking {
    val editor = editor()
    editor.recipe = CreationRecipe(CreationWhen.Trip, look = CreationLook.Noir)
    assertTrue(editor.hasLook)
    editor.recipe = editor.recipe.copy(make = CreationMake.Film)
    assertFalse(editor.hasLook)
    editor.look()
    assertEquals(CreationLook.None, (editor.preview as Preview.Found).picture.look)
    assertEquals(CreationLook.None, editor.save("Trips")?.recipe?.look)
    editor.recipe = editor.recipe.copy(make = CreationMake.Collage)
    assertEquals("what was chosen is not forgotten", CreationLook.Noir, editor.recipe.look)
  }

  @Test
  fun `only what the server makes is offered`() = runBlocking {
    val model = rules()
    assertEquals(setOf(CreationMake.Styled), model.makes)
    val editor = RuleEditor(ports, null, setOf(CreationMake.Collage, CreationMake.Styled))
    assertEquals(setOf(CreationMake.Collage, CreationMake.Styled), editor.makes.toSet())
    val film = CreationRule(id(3), CreationRecipe(CreationWhen.Trip, make = CreationMake.Film), "Trips")
    val kept = RuleEditor(ports, film, setOf(CreationMake.Collage))
    assertTrue("what a rule has already stays", CreationMake.Film in kept.makes)
    val saver = RuleEditor.saver(ports)
    assertEquals(kept.makes, saver.restore(with(saver) { Savable.save(kept) }!!)!!.makes)
  }

  @Test
  fun `what is not found is said and what failed is asked again`() = runBlocking {
    val editor = editor()
    ports.refuses = AppError.Offline
    editor.look()
    assertEquals(Preview.None, editor.preview)
    ports.refuses = null
    ports.previewed = 0
    editor.look()
    assertEquals(Preview.Nothing, editor.preview)
    assertEquals(2, ports.said.size)
  }

  @Test
  fun `typing is looked up when it pauses`() = runBlocking {
    val editor = editor(own, pause = 60_000)
    launch(start = CoroutineStart.UNDISPATCHED) { editor.look() }.cancelAndJoin()
    assertTrue(ports.said.isEmpty())
    assertEquals(Preview.Looking, editor.preview)
  }

  @Test
  fun `a rule without a name is called what it waits for`() = runBlocking {
    val editor = editor()
    assertEquals("Pets", editor.finalName("Pets"))
    editor.choose(id(5), "Ada")
    editor.recipe = editor.recipe.waitingFor(CreationWhen.Person)
    assertEquals("Ada", editor.finalName("Person"))
    editor.recipe = editor.recipe.copy(words = " Flowers ").waitingFor(CreationWhen.Words)
    assertEquals("Flowers", editor.finalName("Words"))
    editor.name = " Garden "
    assertEquals("Garden", editor.finalName("Words"))
    editor.name = "a".repeat(80)
    assertEquals(60, editor.finalName("Words").length)
  }

  @Test
  fun `saves a new rule and a changed one`() = runBlocking {
    val new = editor()
    new.often = CreationOften.Day
    assertEquals(CreationRule(id(9), CreationRecipe(CreationWhen.Pet), "Pets", CreationOften.Day), new.save("Pets"))
    val changed = editor(own)
    assertFalse(changed.isNew)
    assertEquals("Garden" to CreationOften.Month, changed.name to changed.often)
    changed.name = ""
    assertEquals("Flowers", changed.save("Words")?.name)
    ports.refuses = AppError.Offline
    assertNull(changed.save("Words"))
    assertEquals(S.backup_say_away, changed.problem)
    assertTrue(changed.canSave)
    assertEquals(listOf("change Flowers", "change Flowers"), ports.said)
  }

  @Test
  fun `what was written outlives the process`() = runBlocking {
    val editor = editor(own)
    editor.name = "Roses"
    editor.often = CreationOften.Day
    editor.recipe = editor.recipe.copy(look = CreationLook.Noir).waitingFor(CreationWhen.Person)
    editor.choose(id(5), "Ada")
    val saver = RuleEditor.saver(ports)
    val again = saver.restore(with(saver) { Savable.save(editor) }!!)!!
    assertEquals(own, again.rule)
    assertEquals(listOf("Roses", CreationOften.Day, editor.recipe, "Ada"), listOf(again.name, again.often, again.recipe, again.personName))
    assertNull(with(saver) { Savable.save(null) })
  }

  @Test
  fun `people are read once, and found by name`() = runBlocking {
    ports = FakeCreations(this).apply { peopleFail = AppError.Offline }
    val people = RulePeople(ports)
    people.load()
    assertNull(people.all)
    assertEquals(S.backup_say_away, people.problem)
    val ada = Person(PersonRef(id(5)), "Ada")
    val rex = Person(PersonRef(id(6)), "Rex", isPet = true)
    ports.peopleFail = null
    ports.persons = listOf(ada, rex)
    people.load()
    assertNull(people.problem)
    ports.persons = emptyList()
    people.load()
    assertEquals(listOf(ada, rex), people.named(" "))
    assertEquals(listOf(rex), people.named("rE"))
    assertEquals(rex, people.find(id(6)))
    assertNull(people.find(null))
  }

  private fun strings(language: String): Strings = StringsLoader(ApplicationProvider.getApplicationContext()).load(AppLocale(language))

  @Test
  fun `the words`() {
    val words = strings("en")
    assertEquals("Golden hour" to "Garden", words.nameOf(fixed) to words.nameOf(own))
    assertEquals("A burst of similar photos", words.nameOf(CreationRule(id(4), CreationRecipe(CreationWhen.Burst), fixedKey = "of_later")))
    assertEquals("A sunset in your new photos · Photo with a look · Golden · At most once a week", words.lineOf(fixed))
    assertEquals("Flowers · Collage · Candy · At most once a month", words.lineOf(own))
    val trip = CreationRule(id(5), CreationRecipe(CreationWhen.Trip), fixedKey = "trip_collage")
    assertEquals("A trip that just ended · Collage · At most once a week", words.lineOf(trip))
    assertEquals("Golden", words.titleOf(CreationPicture(CreationMake.Styled, CreationLook.Golden, emptyList())))
    assertEquals("Collage", words.titleOf(CreationPicture(CreationMake.Collage, CreationLook.Candy, emptyList())))
    fun reason(rule: CreationRule?, place: String? = null) =
      words.reasonOf(Creation(id(8), rule, CreationWhen.Trip, CreationPicture(CreationMake.Collage, CreationLook.None, emptyList(), place)))
    assertEquals("Your rule “Garden”", reason(own))
    assertEquals("A sunset in your new photos", reason(fixed))
    assertEquals("A trip that just ended · Porto", reason(trip, "Porto"))
    assertEquals("A trip that just ended", reason(null))
  }

  @Test
  fun `every rule reads in every language`() {
    for (language in listOf("de", "fr", "it", "nl", "pl", "es", "ru", "zh-Hans", "zh-Hant")) {
      val words = strings(language)
      for (kind in CreationWhen.entries) for (make in CreationMake.entries) {
        val line = words.lineOf(CreationRule(id(1), CreationRecipe(kind, make = make, look = CreationLook.Film)))
        assertEquals("$language $line", 4, line.split(" · ").size)
        assertFalse("$language $line", "creation_" in line)
      }
    }
  }
}
