package de.opennoodle.gallery.feature.create

import android.graphics.Bitmap
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.Dp
import de.opennoodle.gallery.core.api.Person
import de.opennoodle.gallery.core.model.AppError
import de.opennoodle.gallery.core.model.AppException
import de.opennoodle.gallery.core.model.RemoteId
import de.opennoodle.gallery.core.model.create.Creation
import de.opennoodle.gallery.core.model.create.CreationOften
import de.opennoodle.gallery.core.model.create.CreationPhoto
import de.opennoodle.gallery.core.model.create.CreationPicture
import de.opennoodle.gallery.core.model.create.CreationRecipe
import de.opennoodle.gallery.core.model.create.CreationRule
import de.opennoodle.gallery.core.model.create.Creations
import java.io.File
import java.security.MessageDigest
import java.util.Base64
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow

/** An app and its server that answer as they are told to, and keep what was [said]. */
class FakeCreations(override val scope: CoroutineScope) : CreationPorts, Creations {
  override val creations: Creations get() = this
  val said = ArrayList<String>()
  var refuses: AppError? = null

  var list = emptyList<Creation>()
  var listFails: AppError? = null
  var ruleList = emptyList<CreationRule>()
  var previewed = 2

  val pictured = ArrayList<CreatePictureSize>()
  var isLargeGone = false
  val files = ArrayList<Pair<String, ByteArray>>()
  var outcome = CollageOutcome.Uploaded

  /** The photos of the server, by checksum. */
  val has = HashMap<String, RemoteId>()
  override var saved = SavedCreations(File.createTempFile("saved", null).apply { delete() })
  var saveFails: Throwable? = null
  val stacked = ArrayList<String>()
  var stackFails: AppError? = null

  fun sha1(jpeg: ByteArray): String = Base64.getEncoder().encodeToString(MessageDigest.getInstance("SHA-1").digest(jpeg))

  private fun say(text: String) {
    said += text
    refuses?.let { throw AppException(it) }
  }

  private val RemoteId.short get() = low.toString()

  override suspend fun creations(): List<Creation> {
    listFails?.let { throw AppException(it) }
    return list
  }

  override suspend fun saved(creation: RemoteId, photo: RemoteId?) = say("saved ${creation.short} as ${photo?.short ?: "-"}")

  override suspend fun dismiss(creation: RemoteId) = say("dismiss ${creation.short}")

  override suspend fun photo(checksum: ByteArray): RemoteId? = has[Base64.getEncoder().encodeToString(checksum)]

  override suspend fun rules(): List<CreationRule> {
    say("rules")
    return ruleList
  }

  override suspend fun preview(recipe: CreationRecipe): CreationPicture {
    say("preview ${recipe.kind.id} ${recipe.words ?: "-"} ${if (recipe.person == null) "-" else "person"} ${recipe.make.id} ${recipe.look.id}")
    return CreationPicture(recipe.make, recipe.look, List(previewed) { CreationPhoto(id(100 + it), 2026) })
  }

  override suspend fun add(name: String, recipe: CreationRecipe, often: CreationOften): CreationRule {
    say("add $name")
    return CreationRule(id(9), recipe, name, often)
  }

  override suspend fun change(rule: CreationRule): CreationRule {
    say("change ${rule.name}")
    return rule
  }

  override suspend fun turn(rule: RemoteId, isOn: Boolean): CreationRule {
    say("turn ${rule.short} $isOn")
    return ruleList.first { it.id == rule }.copy(isOn = isOn)
  }

  override suspend fun delete(rule: RemoteId) = say("delete ${rule.short}")

  override suspend fun picture(photo: CreationPhoto, size: CreatePictureSize): Bitmap {
    pictured += size
    if (isLargeGone && size is CreatePictureSize.Saved) throw AppException(AppError.Gone)
    return picture(40, 30, FakePorts.COLORS[(photo.id.low % FakePorts.COLORS.size).toInt()])
  }

  override val hasMemories = MutableStateFlow(true)
  var persons = emptyList<Person>()
  var peopleFail: AppError? = null

  override suspend fun people(): List<Person> {
    peopleFail?.let { throw AppException(it) }
    return persons
  }

  @Composable
  override fun Face(person: Person, size: Dp) =
    Box(Modifier.size(size).background(Color(CollageDrawing.opaque(FakePorts.COLORS[(person.ref.id.low % FakePorts.COLORS.size).toInt()])), CircleShape))

  override suspend fun save(file: ByteArray, name: String): CollageOutcome {
    saveFails?.let { throw it }
    files += name to file
    if (outcome == CollageOutcome.Uploaded) has[sha1(file)] = id(50)
    return outcome
  }

  override suspend fun stack(original: RemoteId, copy: RemoteId) {
    stackFails?.let { throw AppException(it) }
    stacked += "${original.short} over ${copy.short}"
  }
}
