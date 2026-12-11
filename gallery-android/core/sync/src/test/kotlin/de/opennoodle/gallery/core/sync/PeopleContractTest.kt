package de.opennoodle.gallery.core.sync

import de.opennoodle.gallery.core.api.CollectionChange
import de.opennoodle.gallery.core.api.PersonRef
import de.opennoodle.gallery.core.db.RemoteTable
import de.opennoodle.gallery.core.db.startSession
import de.opennoodle.gallery.core.db.upsert
import de.opennoodle.gallery.core.model.AppError
import de.opennoodle.gallery.core.model.RemoteId
import de.opennoodle.gallery.testing.ContractDispatcher
import de.opennoodle.gallery.testing.ContractFixtures
import de.opennoodle.gallery.testing.conformance.SyncServerModel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.junit.runners.Parameterized
import java.io.File
import java.time.LocalDate

/** Every change of a person against what the real servers answered (`tools/record_people.py`), and who they say is on a photo. */
@RunWith(Parameterized::class)
class PeopleContractTest(private val server: String) {
  @get:Rule val folder = TemporaryFolder()

  private val fixtures = File(System.getProperty("gallery.contracts"), "people/$server")
  private val world = Json.parseToJsonElement(File(fixtures, "world.json").readText()).jsonObject.mapValues { RemoteId.parse(it.value.jsonPrimitive.content)!! }
  private fun id(name: String) = world.getValue(name)
  private val hasSpaces get() = server != "immich"

  private fun answering(fixture: String, block: suspend (CollectionRig) -> Unit) = runBlocking {
    SyncServerModel("${id("me")}").start().use { model ->
      val contract = ContractDispatcher(ContractFixtures.load(fixtures) { it.drop(4) == fixture }, once = true)
      model.other = contract::dispatch
      Rig(folder.newFolder(), model.address, id("me")).use { rig ->
        rig.db.write {
          startSession(rig.session)
          upsert(RemoteTable.Person, id("ann"), 0L, 0L, id("me"), "Ann", null, false, false, null, null)
        }
        block(CollectionRig(rig))
        assertEquals(fixture, emptyList<String>(), contract.unmatched)
        assertEquals(fixture, 1, contract.served.size)
      }
    }
  }

  private class Step(val name: String, val person: PersonRef, val title: String? = null, val day: LocalDate? = null, val error: AppError? = null)

  private val noUpdate = AppError.Validation("Not found or no person.update access")
  private val ann get() = PersonRef(id("ann"))
  private fun inFamily(name: String) = PersonRef(id(name), id("family"))

  private fun steps() = listOf(
    Step("own-name", ann, "Anna "),
    Step("own-birthday", ann, day = LocalDate.of(1991, 2, 3)),
    Step("own-name-taken", ann, " "),
    Step("own-birthday-to-come", ann, day = LocalDate.of(2190, 1, 1), error = AppError.Validation("Validation failed")),
  ) + listOf(
    // The endpoint for the viewer's own refuses the profile of a space.
    Step("own-of-a-space", PersonRef(id("bella")), "No", error = noUpdate),
    Step("space-name", inFamily("bella"), "Isabella"),
    Step("space-birthday", inFamily("bella"), day = LocalDate.of(1991, 2, 3)),
    Step("space-name-long", inFamily("bella"), "x".repeat(101), error = AppError.Validation("Validation failed")),
    Step("space-as-viewer", PersonRef(id("carl"), id("watched")), "No", error = AppError.Forbidden),
    Step("space-of-another", inFamily("carl"), "No", error = AppError.Validation("Person not found")),
  ).filter { hasSpaces }

  @Test
  fun `the app sends what each server takes, and says why it did not`() {
    for (step in steps()) answering(step.name) { app ->
      val result = app.collections.start(CollectionChange.EditPerson(step.person, step.title, step.day)).await()
      assertEquals(step.name, step.error, result.error)
      if (step.person != ann) return@answering
      val person = app.collections.people.person(ann).first().person!!
      val name = step.title?.trim().takeIf { step.error == null } ?: "Ann"
      assertEquals(step.name, name to step.day.takeIf { step.error == null }, person.name to person.birthDate)
    }
  }

  @Test
  fun `on a photo of another's are the people of the space it is seen through`() = answering("on") { app ->
    val found = app.collections.people.on(id("bens"), id("ben"))
    if (!hasSpaces) return@answering assertEquals(emptyList<Any>(), found)
    // The server says through which of the viewer's spaces, and only its people.
    val spaces = found.mapNotNull { it.ref.space }.distinct()
    assertEquals(1, spaces.size)
    val named = found.filter { it.ref.space != null }.map { it.name }.toSet()
    assertEquals(named, if (spaces.single() == id("family")) named.intersect(setOf("Bella", "Spaniel", "")) else named.intersect(setOf("Bella of Watched", "Carl")))
    assertEquals(true, named.isNotEmpty())
    assertEquals("nobody hidden", emptyList<Any>(), found.filter { it.ref.id == id("secret") })
  }

  companion object {
    @JvmStatic
    @Parameterized.Parameters(name = "{0}")
    fun servers() = listOf("gallery", "old", "immich")
  }
}
