package de.opennoodle.gallery.core.rest.collections

import de.opennoodle.gallery.core.model.AppError
import de.opennoodle.gallery.core.model.AppException
import de.opennoodle.gallery.core.model.RemoteId
import de.opennoodle.gallery.core.rest.ApiCaller
import de.opennoodle.gallery.core.rest.api.SharedSpacesApi
import de.opennoodle.gallery.core.rest.model.SpacePersonActiveState
import de.opennoodle.gallery.core.rest.model.SpacePersonMode
import de.opennoodle.gallery.core.rest.model.SpacePersonProfileDto
import de.opennoodle.gallery.core.rest.model.SpacePersonRuleDto
import de.opennoodle.gallery.core.rest.model.SpacePersonRuleRevisionDto
import de.opennoodle.gallery.core.rest.model.SpacePersonRuleSetDto
import de.opennoodle.gallery.core.rest.model.SpacePersonState

class SpacePersonProfile(profile: SpacePersonProfileDto) {
  val personGroupId: RemoteId = RemoteId.parse(profile.personGroupId) ?: throw AppException(AppError.Gone)
  val name: String = profile.name
}

class SpacePersonProfiles(val items: List<SpacePersonProfile>, val nextCursor: String?)

class SpacePersonRule(rule: SpacePersonRuleDto) {
  val state: SpacePersonState = rule.state
  val mode: SpacePersonMode = rule.mode
  val revision: RemoteId? = rule.revision?.let(RemoteId::parse)
  val profile: SpacePersonProfile? = rule.profile?.let(::SpacePersonProfile)
  val supportsIncludeExisting: Boolean = rule.supportsIncludeExisting == true
  val existingRemaining: Long = rule.existingRemaining ?: 0L

  init {
    if (!state.isKnown || !mode.isKnown || (state == SpacePersonState.Off) != (revision == null)) throw AppException(AppError.Unsupported)
  }
}

interface SpacePersonRules {
  suspend fun get(space: RemoteId): SpacePersonRule
  suspend fun people(space: RemoteId, search: String, cursor: String?): SpacePersonProfiles
  suspend fun save(space: RemoteId, rule: SpacePersonRule, person: RemoteId, includeExisting: Boolean = false): SpacePersonRule
  suspend fun resume(space: RemoteId, rule: SpacePersonRule): SpacePersonRule
  suspend fun pause(space: RemoteId, revision: RemoteId): SpacePersonRule
  suspend fun delete(space: RemoteId, revision: RemoteId): SpacePersonRule
}

class SpacePersonRuleCalls(caller: ApiCaller) : SpacePersonRules {
  private val api = SharedSpacesApi(caller)

  override suspend fun get(space: RemoteId): SpacePersonRule = SpacePersonRule(api.getSpacePersonRule(space.toString()))

  override suspend fun people(space: RemoteId, search: String, cursor: String?): SpacePersonProfiles {
    val page = api.listSpacePersonProfiles(space.toString(), cursor = cursor, search = search.ifEmpty { null })
    return SpacePersonProfiles(page.items.map(::SpacePersonProfile), page.nextCursor)
  }

  override suspend fun save(space: RemoteId, rule: SpacePersonRule, person: RemoteId, includeExisting: Boolean): SpacePersonRule =
    activate(space, rule, person, SpacePersonMode.Automatic, includeExisting)

  override suspend fun resume(space: RemoteId, rule: SpacePersonRule): SpacePersonRule {
    val person = rule.profile?.takeIf { rule.state == SpacePersonState.Paused } ?: throw AppException(AppError.Gone)
    return activate(space, rule, person.personGroupId, rule.mode, false)
  }

  private suspend fun activate(
    space: RemoteId, rule: SpacePersonRule, person: RemoteId, mode: SpacePersonMode, includeExisting: Boolean,
  ): SpacePersonRule {
    val body = SpacePersonRuleSetDto(
      expectedRevision = rule.revision?.toString(),
      personGroupId = person.toString(),
      mode = mode,
      state = SpacePersonActiveState.Active,
      includeExisting = includeExisting.takeIf { rule.supportsIncludeExisting },
    )
    return SpacePersonRule(api.setSpacePersonRule(space.toString(), body))
  }

  override suspend fun pause(space: RemoteId, revision: RemoteId): SpacePersonRule =
    SpacePersonRule(api.pauseSpacePersonRule(space.toString(), SpacePersonRuleRevisionDto(revision.toString())))

  override suspend fun delete(space: RemoteId, revision: RemoteId): SpacePersonRule =
    SpacePersonRule(api.deleteSpacePersonRule(space.toString(), SpacePersonRuleRevisionDto(revision.toString())))
}
