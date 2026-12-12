package de.opennoodle.gallery.core.sync

import de.opennoodle.gallery.core.api.CollectionChange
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

/** Partners against what the real servers answered (`tools/record_sharing.py`), and what is here afterwards (`partner_service_test.dart`). */
@RunWith(Parameterized::class)
class PartnerContractTest(private val server: String) {
  @get:Rule val folder = TemporaryFolder()

  private val fixtures = File(System.getProperty("gallery.contracts"), "sharing/$server")
  private val world = Json.parseToJsonElement(File(fixtures, "world.json").readText()).jsonObject.mapValues { RemoteId.parse(it.value.jsonPrimitive.content)!! }
  private fun id(name: String) = world.getValue(name)

  private class Step(val name: String, val change: CollectionChange, val error: AppError? = null, val with: Set<String>, val shown: Boolean = false)

  private fun steps() = listOf(
    Step("partner-add", CollectionChange.AddPartner(id("ben")), with = setOf("ben")),
    Step("partner-add-again", CollectionChange.AddPartner(id("ben")), AppError.Validation("Partner already exists"), setOf()),
    // The old server takes a stranger for a fault of its own.
    Step("partner-add-unknown", CollectionChange.AddPartner(id("stranger")), if (server == "old") AppError.Unreachable else AppError.Validation("Invalid user"), setOf()),
    Step("partner-show", CollectionChange.ShowPartnerInTimeline(id("eve"), true), with = setOf(), shown = true),
    Step("partner-hide", CollectionChange.ShowPartnerInTimeline(id("eve"), false), with = setOf()),
    Step("partner-show-not-mine", CollectionChange.ShowPartnerInTimeline(id("ben"), true), AppError.Validation("Not found or no partner.update access"), setOf()),
    Step("partner-remove", CollectionChange.RemovePartner(id("ben")), with = setOf()),
    Step("partner-remove-again", CollectionChange.RemovePartner(id("ben")), with = setOf()),
  )

  @Test
  fun `each change is sent as the server takes it, answered as it answers, and here when it is done`() {
    for (step in steps()) runBlocking {
      SyncServerModel("${id("me")}").start().use { model ->
        val contract = ContractDispatcher(ContractFixtures.load(fixtures) { it != "world" && it.drop(4) == step.name }, once = true)
        model.other = contract::dispatch
        Rig(folder.newFolder(), model.address, id("me")).use { rig ->
          rig.db.write {
            startSession(rig.session)
            for (name in listOf("me", "ben", "eve", "stranger")) upsert(RemoteTable.User, id(name), name, "", false, 0L, "primary")
            upsert(RemoteTable.Partner, id("eve"), id("me"), false)
            if (step.change is CollectionChange.RemovePartner) upsert(RemoteTable.Partner, id("me"), id("ben"), false)
          }
          val app = CollectionRig(rig)
          val result = app.collections.start(step.change).await()
          assertEquals("${step.name} unmatched", emptyList<String>(), contract.unmatched)
          assertEquals(step.name, 1, contract.served.size)
          assertEquals(step.name, step.error, result.error)
          val partners = app.collections.partners.first()
          assertEquals(step.name, step.with, partners.sharedWith.map { it.user.name }.toSet())
          assertEquals(step.name, step.shown, partners.sharedBy.single().inTimeline)
          // What the server refused may be out of date here.
          assertEquals(step.name, if (step.error == AppError.Unreachable) 0 else 1, app.sync.asked.get())
        }
      }
    }
  }

  @Test
  fun `the recorded requests are all in use`() =
    assertEquals(ContractFixtures.load(fixtures) { "partner" in it }.map { it.name.drop(4) }, steps().map { it.name })

  companion object {
    @JvmStatic
    @Parameterized.Parameters(name = "{0}")
    fun servers() = listOf("gallery", "old", "immich")
  }
}
