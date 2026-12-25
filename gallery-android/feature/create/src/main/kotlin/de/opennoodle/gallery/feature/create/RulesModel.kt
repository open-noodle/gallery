package de.opennoodle.gallery.feature.create

import android.graphics.Bitmap
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import de.opennoodle.gallery.core.model.AppError
import de.opennoodle.gallery.core.model.AppException
import de.opennoodle.gallery.core.model.RemoteId
import de.opennoodle.gallery.core.model.create.CreationLook
import de.opennoodle.gallery.core.model.create.CreationOften
import de.opennoodle.gallery.core.model.create.CreationPicture
import de.opennoodle.gallery.core.model.create.CreationRecipe
import de.opennoodle.gallery.core.model.create.CreationRule
import de.opennoodle.gallery.core.model.create.CreationWhen
import de.opennoodle.gallery.ui.design.strings.S
import de.opennoodle.gallery.ui.design.strings.StringKey
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay

/** The rules everybody has, and the user's own. */
class RulesModel(val ports: CreationPorts) {
  /** Null until the server answered once. */
  var rules by mutableStateOf<List<CreationRule>?>(null)
    private set
  var problem by mutableStateOf<StringKey?>(null)
    private set

  val own: List<CreationRule> get() = rules.orEmpty().filter { it.fixedKey == null }
  val fixed: List<CreationRule> get() = rules.orEmpty().filter { it.fixedKey != null }

  suspend fun load() = trying { rules = ports.creations.rules() }

  /** The switch moves at once, and back when the server did not take it. */
  suspend fun turn(rule: CreationRule, isOn: Boolean) {
    put(rule.copy(isOn = isOn))
    if (!trying { put(ports.creations.turn(rule.id, isOn)) }) put(rule)
  }

  suspend fun delete(rule: CreationRule) {
    trying {
      try {
        ports.creations.delete(rule.id)
      } catch (e: AppException) {
        // Deleted elsewhere is deleted.
        if (e.error != AppError.Gone) throw e
      }
      rules = rules?.filter { it.id != rule.id }
    }
  }

  /** One that was changed takes its place; a new one comes first. */
  fun put(rule: CreationRule) {
    val all = rules.orEmpty()
    rules = if (all.any { it.id == rule.id }) all.map { if (it.id == rule.id) rule else it } else listOf(rule) + all
  }

  private suspend fun trying(work: suspend () -> Unit): Boolean = try {
    work()
    problem = null
    true
  } catch (e: CancellationException) {
    throw e
  } catch (e: Exception) {
    problem = CreateModel.wordsOf(e, S.errors_something_went_wrong)
    false
  }
}

/** One rule while it is written, with what it would make now. */
class RuleEditor(private val ports: CreationPorts, private val rule: CreationRule? = null, private val pause: Long = 600) {
  sealed interface Preview {
    /** The rule does not say yet what it needs, or the server cannot be had. */
    data object None : Preview
    data object Looking : Preview

    /** Nothing from the last year fits. */
    data object Nothing : Preview
    data class Found(val picture: CreationPicture) : Preview
  }

  val isNew: Boolean get() = rule == null
  var name by mutableStateOf(rule?.name.orEmpty())
  var recipe by mutableStateOf(rule?.recipe ?: CreationRecipe(CreationWhen.Pet))
  var often by mutableStateOf(rule?.often ?: CreationOften.Week)

  /** Of the chosen person, for the rule's own name. */
  var personName by mutableStateOf<String?>(null)
    private set
  var isSaving by mutableStateOf(false)
    private set
  var problem by mutableStateOf<StringKey?>(null)
    private set

  /** What was found, by the recipe it was found for: changing the look asks for nothing again. */
  private var found by mutableStateOf<Pair<CreationRecipe, CreationPicture?>?>(null)

  fun choose(person: RemoteId, name: String?) {
    recipe = recipe.copy(person = person)
    personName = name?.trim()?.ifEmpty { null }
  }

  val canSave: Boolean get() = recipe.isComplete && !isSaving

  /** What has to be looked up. The look changes only the drawing. Null while something is missing. */
  val wanted: CreationRecipe?
    get() = recipe.takeIf { it.isComplete }?.copy(
      person = recipe.person.takeIf { recipe.kind == CreationWhen.Person },
      words = recipe.words?.trim().takeIf { recipe.kind == CreationWhen.Words },
      look = CreationLook.None,
    )

  val preview: Preview
    get() {
      val wanted = wanted ?: return Preview.None
      val (recipe, picture) = found ?: return Preview.Looking
      return when {
        recipe != wanted -> Preview.Looking
        picture == null -> Preview.None
        picture.photos.isEmpty() -> Preview.Nothing
        else -> Preview.Found(picture.copy(look = this.recipe.look))
      }
    }

  /** Looks up [wanted]. Start it again whenever that changed: words are looked up once the typing pauses, not letter by letter. */
  suspend fun look() {
    val asked = wanted ?: return
    if (found?.first == asked && found?.second != null) return
    if (asked.kind == CreationWhen.Words) delay(pause)
    found = asked to orNull { ports.creations.preview(asked) }
  }

  suspend fun draw(picture: CreationPicture, width: Int = 900): Bitmap? = ports.imageOrNull(picture, width)

  /** Left empty, a rule is called what it waits for; [kind] is the words for that. */
  fun finalName(kind: String): String {
    val waitsFor = when (recipe.kind) {
      CreationWhen.Words -> recipe.words?.trim()
      CreationWhen.Person -> personName
      else -> null
    }
    return name.trim().ifEmpty { waitsFor.orEmpty() }.ifEmpty { kind }.take(CreationRule.LONGEST_NAME)
  }

  /** Null when it could not be saved; the page stays open then. */
  suspend fun save(kind: String): CreationRule? {
    if (!canSave) return null
    isSaving = true
    try {
      val name = finalName(kind)
      val saved = if (rule == null) ports.creations.add(name, recipe, often) else ports.creations.change(rule.copy(name = name, recipe = recipe, often = often))
      problem = null
      return saved
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      problem = CreateModel.wordsOf(e, S.errors_something_went_wrong)
      return null
    } finally {
      isSaving = false
    }
  }
}
