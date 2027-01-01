package de.opennoodle.gallery.core.api

import de.opennoodle.gallery.core.model.RemoteId

data class PeopleGroup(val name: String, val personIds: List<String>) {
  val members: Set<String> = personIds.mapNotNull(::personToken).toSet()
  val isValid: Boolean get() = name.trim().length in 1..MAX_NAME && personIds.size in 2..MAX_MEMBERS && members.size == personIds.size

  fun duplicates(existing: List<PeopleGroup>): Boolean = existing.any { it.members == members }

  companion object {
    const val LIMIT = 100
    const val MAX_MEMBERS = 20
    const val MAX_NAME = 100
  }
}

interface PeopleGroups {
  suspend fun read(): List<PeopleGroup>?
  suspend fun replace(groups: List<PeopleGroup>): List<PeopleGroup>?
  suspend fun cover(group: PeopleGroup): RemoteId?
}

fun personToken(id: String): String? {
  val prefix = if (id.startsWith("space-person:")) "space-person:" else "person:"
  return RemoteId.parse(id.removePrefix(prefix))?.let { prefix + it }
}

fun canCreatePeopleGroup(existing: List<PeopleGroup>?, personIds: List<String>, name: String): Boolean {
  if (existing == null || existing.size >= PeopleGroup.LIMIT) return false
  val group = PeopleGroup(name, personIds)
  return group.isValid && !group.duplicates(existing)
}
