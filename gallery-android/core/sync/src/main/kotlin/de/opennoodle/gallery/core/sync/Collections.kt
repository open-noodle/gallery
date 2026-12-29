package de.opennoodle.gallery.core.sync

import de.opennoodle.gallery.core.api.AddResult
import de.opennoodle.gallery.core.api.Album
import de.opennoodle.gallery.core.api.AlbumDetails
import de.opennoodle.gallery.core.api.CollectionChange
import de.opennoodle.gallery.core.api.CollectionLists
import de.opennoodle.gallery.core.api.CollectionResult
import de.opennoodle.gallery.core.api.CollectionTarget
import de.opennoodle.gallery.core.api.CollectionTopics
import de.opennoodle.gallery.core.api.CollectionUploads
import de.opennoodle.gallery.core.api.CollectionsPort
import de.opennoodle.gallery.core.api.HidePreview
import de.opennoodle.gallery.core.api.LogLevel
import de.opennoodle.gallery.core.api.MAX_SPACE_ASSETS
import de.opennoodle.gallery.core.api.Memories
import de.opennoodle.gallery.core.api.MemoryLists
import de.opennoodle.gallery.core.api.MergeRefusal
import de.opennoodle.gallery.core.api.MutationResult
import de.opennoodle.gallery.core.api.NamesakeScope
import de.opennoodle.gallery.core.api.Outcome
import de.opennoodle.gallery.core.api.Partners
import de.opennoodle.gallery.core.api.PendingUpload
import de.opennoodle.gallery.core.api.PhotoInfo
import de.opennoodle.gallery.core.api.PhotoText
import de.opennoodle.gallery.core.api.PhotoTags
import de.opennoodle.gallery.core.api.Tag
import de.opennoodle.gallery.core.api.TagsCollection
import de.opennoodle.gallery.core.api.AssetDetails
import de.opennoodle.gallery.core.api.MapFilter
import de.opennoodle.gallery.core.api.MapMarkers
import de.opennoodle.gallery.core.api.Place
import de.opennoodle.gallery.core.api.PlacesCollection
import de.opennoodle.gallery.core.api.Person
import de.opennoodle.gallery.core.api.PersonRef
import de.opennoodle.gallery.core.api.PersonFaces
import de.opennoodle.gallery.core.api.PersonEdit
import de.opennoodle.gallery.core.api.RemovableSpace
import de.opennoodle.gallery.core.api.ServerLists
import de.opennoodle.gallery.core.api.SessionPort
import de.opennoodle.gallery.core.api.Space
import de.opennoodle.gallery.core.api.SpaceAlbums
import de.opennoodle.gallery.core.api.SpaceRemoval
import de.opennoodle.gallery.core.api.SyncStatusPort
import de.opennoodle.gallery.core.api.unsynced
import de.opennoodle.gallery.core.api.with
import de.opennoodle.gallery.core.db.CoreDatabase
import de.opennoodle.gallery.core.db.DatabaseCollections
import de.opennoodle.gallery.core.db.Transaction
import de.opennoodle.gallery.core.db.belongsTo
import de.opennoodle.gallery.core.db.patchAddedToAlbum
import de.opennoodle.gallery.core.db.patchAddedToSpace
import de.opennoodle.gallery.core.db.patchAlbum
import de.opennoodle.gallery.core.db.patchAlbumCreated
import de.opennoodle.gallery.core.db.patchAlbumDeleted
import de.opennoodle.gallery.core.db.patchAlbumLeft
import de.opennoodle.gallery.core.db.patchAlbumMoved
import de.opennoodle.gallery.core.db.patchAlbumUserRemoved
import de.opennoodle.gallery.core.db.patchAlbumUsersAdded
import de.opennoodle.gallery.core.db.patchFolderCreated
import de.opennoodle.gallery.core.db.patchFolderDeleted
import de.opennoodle.gallery.core.db.patchFolderMoved
import de.opennoodle.gallery.core.db.patchFolderRenamed
import de.opennoodle.gallery.core.db.patchHiddenFromTimeline
import de.opennoodle.gallery.core.db.patchLinked
import de.opennoodle.gallery.core.db.patchMemberAdded
import de.opennoodle.gallery.core.db.patchMemberRemoved
import de.opennoodle.gallery.core.db.patchMemberRole
import de.opennoodle.gallery.core.db.patchPartnerAdded
import de.opennoodle.gallery.core.db.patchPartnerRemoved
import de.opennoodle.gallery.core.db.patchPartnerShown
import de.opennoodle.gallery.core.db.patchPerson
import de.opennoodle.gallery.core.db.patchRemovedFromSpace
import de.opennoodle.gallery.core.db.patchShownInSpace
import de.opennoodle.gallery.core.db.patchShownInTimeline
import de.opennoodle.gallery.core.db.patchSpace
import de.opennoodle.gallery.core.db.patchSpaceCreated
import de.opennoodle.gallery.core.db.patchSpaceGone
import de.opennoodle.gallery.core.db.patchUnlinked
import de.opennoodle.gallery.core.http.ServerConnection
import de.opennoodle.gallery.core.model.AccountKey
import de.opennoodle.gallery.core.model.AppError
import de.opennoodle.gallery.core.model.AppException
import de.opennoodle.gallery.core.model.AssetRef
import de.opennoodle.gallery.core.model.DeviceKey
import de.opennoodle.gallery.core.model.GeoPoint
import de.opennoodle.gallery.core.model.RemoteId
import de.opennoodle.gallery.core.model.RowKey
import de.opennoodle.gallery.core.model.Session
import de.opennoodle.gallery.core.model.SessionState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map

/**
 * Albums, spaces and people: read from the database, changed on the server, and then in the database so that a sync under way cannot take
 * it back (`CollectionPatches.kt`). [scope] is the app's, so leaving a screen ends nothing.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class Collections(
  private val scope: CoroutineScope,
  private val sessions: SessionPort,
  private val connection: ServerConnection,
  private val db: CoreDatabase,
  override val lists: CollectionLists,
  private val registry: ServerLists,
  private val sync: SyncStatusPort,
  private val uploads: CollectionUploads = NoUploads,
  private val log: (LogLevel, String, Throwable?) -> Unit = { _, _, _ -> },
  private val now: () -> Long = System::currentTimeMillis,
  private val step: Int = STEP,
  memories: MemoryLists? = null,
) : CollectionsPort {
  private val read = DatabaseCollections(db)
  private val account: Flow<AccountKey?> = sessions.state.map { it.account }.distinctUntilChanged()

  private fun <T> ofAccount(none: T, flow: (AccountKey) -> Flow<T>): Flow<T> =
    account.flatMapLatest { if (it == null) flowOf(none) else flow(it) }

  private fun accountNow() = sessions.state.value.account

  // Reading

  override val albums: Flow<List<Album>> = ofAccount(emptyList()) { read.albums(it) }

  override fun album(id: RemoteId): Flow<AlbumDetails?> = ofAccount(null) { read.album(it, id) }

  override suspend fun rowsOf(album: RemoteId): Set<RowKey> = if (accountNow() == null) emptySet() else read.rowsOfAlbum(album)

  override suspend fun albumsWith(asset: RemoteId): List<Album> = accountNow()?.let { read.albumsWith(it, asset) }.orEmpty()

  override fun photoInfo(asset: RemoteId): Flow<PhotoInfo?> = ofAccount(null) { read.photoInfo(it, asset) }

  override fun photoText(asset: RemoteId): Flow<List<PhotoText>> = ofAccount(emptyList()) { read.photoText(it, asset) }

  override val tags: TagsCollection = object : TagsCollection {
    override suspend fun on(asset: RemoteId): PhotoTags {
      val session = (sessions.state.value as? SessionState.Active)?.session ?: return PhotoTags.Failed(AppError.Unauthorized)
      var found = emptyList<Tag>()
      return Changing(session).ask({ tagsOn(asset) }) { found = it }?.let { PhotoTags.Failed(it) } ?: PhotoTags.Known(found)
    }

    override suspend fun all(): List<Tag>? {
      val session = (sessions.state.value as? SessionState.Active)?.session ?: return null
      var found: List<Tag>? = null
      Changing(session).ask({ allTags() }) { found = it }?.let { log(LogLevel.Info, "tags: $it", null) }
      return found
    }
  }

  /** Until a whole stream has come, the server may know of more than is here. */
  private val isWhole: Flow<Boolean> = sync.status.map { it.completedAt != null }.distinctUntilChanged()

  override val spaces: Flow<List<Space>> = ofAccount(emptyList()) { account ->
    combine(read.spaces(account), lists.spaces.state, isWhole) { synced, server, whole ->
      val known = server.value?.associateBy { it.id }.orEmpty()
      val here = synced.map { it.with(known[it.id]) }
      if (whole) here else here + known.values.filter { one -> synced.none { it.id == one.id } }.map { it.unsynced(account.userId) }
    }
  }

  override fun space(id: RemoteId): Flow<Space?> = ofAccount(null) { account ->
    combine(read.space(account, id), lists.space(id).state, lists.members(id).state, lists.spaces.state, isWhole) { synced, server, members, all, whole ->
      val listed = all.value?.firstOrNull { it.id == id }
      synced?.with(listed ?: server.value, members.value, server.value) ?: if (whole) null else (server.value ?: listed)?.unsynced(account.userId)
    }
  }

  override fun spaceAlbums(space: RemoteId): Flow<SpaceAlbums> = ofAccount(SpaceAlbums.None) { read.spaceAlbums(it, space) }

  override suspend fun removableSpaces(assets: Collection<RemoteId>): List<RemovableSpace> = accountNow()?.let { read.removableSpaces(it, assets) }.orEmpty()

  override suspend fun spaceOf(asset: RemoteId): RemoteId? = accountNow()?.let { read.spaceOf(it, asset) }

  override val partners: Flow<Partners> = ofAccount(Partners.None) { read.partners(it) }

  override val people = People(scope, account, read, lists, registry, sync, ::peopleOn, ::facesOf, ::namesakeOf)

  override val places = object : PlacesCollection {
    override val list: Flow<List<Place>> = ofAccount(emptyList()) { read.places(it) }
    override fun markers(filter: MapFilter): Flow<MapMarkers> = ofAccount(MapMarkers.None) { read.markers(it, filter, now) }
    override suspend fun details(rows: Collection<RowKey>): List<AssetDetails> = accountNow()?.let { read.details(it, rows) }.orEmpty()
    override suspend fun locationOf(asset: RemoteId): GeoPoint? = accountNow()?.let { read.locationOf(it, asset) }
  }

  override val memories: Memories = if (memories == null) Memories.None else LiveMemories(scope, account, read, memories, registry, sync)

  private suspend fun peopleOn(asset: RemoteId, owner: RemoteId?): List<Person> {
    val session = (sessions.state.value as? SessionState.Active)?.session ?: return emptyList()
    if (owner == session.account.userId) return read.peopleOn(session.account, asset)
    var found = emptyList<Person>()
    // Beside the photo, so it is left out rather than said to have failed.
    Changing(session).peopleOn(asset) { found = it }?.let { log(LogLevel.Info, "people on a photo: $it", null) }
    return found
  }

  private suspend fun facesOf(person: PersonRef, page: Int): PersonFaces {
    val session = (sessions.state.value as? SessionState.Active)?.session ?: return PersonFaces(error = AppError.Unauthorized)
    var found = PersonFaces()
    return Changing(session).ask({ facesOf(person, page) }) { found = it }?.let { PersonFaces(error = it) } ?: found
  }

  private suspend fun namesakeOf(person: PersonRef, name: String, among: NamesakeScope): Person? {
    val session = (sessions.state.value as? SessionState.Active)?.session ?: return null
    var found: Person? = null
    Changing(session).ask({ namesakeOf(person, name, among) }) { found = it }?.let { log(LogLevel.Info, "who has the name: $it", null) }
    return found
  }

  override fun pendingUploads(target: CollectionTarget): Flow<List<PendingUpload>> = uploads.pending(target)

  // Changing

  private class Running(val what: Any, val about: Set<RemoteId>, val job: Deferred<*>)

  private val lock = Any()
  private val running = ArrayList<Running>()

  /** What is about the same things waits for what is under way; the very same thing is under way already. */
  private fun <T> inTurn(what: Any, about: Set<RemoteId>, block: suspend (Session?) -> T): Deferred<T> {
    // The session that asked, even if it is over by the time this runs.
    val session = (sessions.state.value as? SessionState.Active)?.session
    return synchronized(lock) {
      val before = running.filter { one -> one.about.any { it in about } }
      // Not one further back: something was changed again since.
      (before.lastOrNull() ?: running.lastOrNull { about.isEmpty() && it.what == what })?.takeIf { it.what == what }?.let {
        @Suppress("UNCHECKED_CAST")
        return it.job as Deferred<T>
      }
      val deferred = scope.async {
        before.forEach { it.job.join() }
        block(session)
      }
      val entry = Running(what, about, deferred)
      running += entry
      deferred.invokeOnCompletion { synchronized(lock) { running -= entry } }
      deferred
    }
  }

  override fun start(change: CollectionChange): Deferred<CollectionResult> = inTurn(change, change.about()) { session ->
    if (session == null) return@inTurn CollectionResult(AppError.Unauthorized)
    val result = try {
      Changing(session).change(change)
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      CollectionResult(AppError.Bug(e))
    }
    (listOfNotNull(result.error) + result.failed.values).firstOrNull()?.let { error ->
      val cause = (error as? AppError.Bug)?.cause
      log(if (cause != null) LogLevel.Error else LogLevel.Warning, "${change.javaClass.simpleName}: $error", cause)
    }
    // Where some of it failed the rest was done; and where the server refused, what is here may be out of date.
    if (result.isSuccess || result.created != null || result.done.isNotEmpty() || (result.failed.values + result.error).any(::isAboutOne)) {
      registry.invalidate(CollectionTopics.of(change))
      sync.request()
    }
    result
  }

  private inner class Changing(private val session: Session) {
    private val server = CollectionServer(connection.transport(session))
    private val viewer = session.account.userId

    suspend fun change(change: CollectionChange): CollectionResult = when (change) {
      is CollectionChange.CreateAlbum -> createAlbum(change)
      is CollectionChange.EditAlbum -> editAlbum(change)
      is CollectionChange.DeleteAlbum -> gone({ server.deleteAlbum(change.album) }) { patchAlbumDeleted(change.album, now()) }
      is CollectionChange.LeaveAlbum -> gone({ server.removeAlbumUser(change.album, viewer) }) { patchAlbumLeft(change.album, now()) }
      is CollectionChange.AddAlbumUsers -> done({ server.addAlbumUsers(change.album, change.users) }) {
        patchAlbumUsersAdded(change.album, change.users, "editor", now())
      }
      is CollectionChange.RemoveAlbumUser -> done({ server.removeAlbumUser(change.album, change.user) }) { patchAlbumUserRemoved(change.album, change.user, now()) }

      is CollectionChange.CreateSpace -> {
        var created: RemoteId? = null
        val error = attempt({ server.createSpace(change.name.trim(), change.description) }) { space ->
          if (space != null) patchSpaceCreated(space, viewer, now())
          created = space?.id
        }
        CollectionResult(error, created)
      }
      is CollectionChange.EditSpace -> done({ server.editSpace(change.space, change.name?.trim(), change.description, change.color, change.cover) }) {
        patchSpace(change.space, change.name?.trim(), change.description, change.color, now(), change.cover)
      }
      is CollectionChange.DeleteSpace -> gone({ server.deleteSpace(change.space) }) { patchSpaceGone(change.space, viewer, now()) }
      is CollectionChange.LeaveSpace -> gone({ server.removeMember(change.space, viewer) }) { patchSpaceGone(change.space, viewer, now()) }
      is CollectionChange.ShowSpaceInTimeline -> done({ server.showInTimeline(change.space, change.show) }) {
        patchShownInTimeline(change.space, viewer, change.show, now())
      }
      // Not synced: the members are read again.
      is CollectionChange.SetMemberPreference -> done({ server.setPreference(change.space, change.preference, change.on) }) { }
      is CollectionChange.SpaceViewed -> done({ server.viewed(change.space) }) { }
      is CollectionChange.AddSpaceMembers -> each(change.users, { server.addMember(change.space, it) }) { user, (role, joined) ->
        patchMemberAdded(change.space, user, role, joined ?: now(), now())
      }
      is CollectionChange.RemoveSpaceMember -> done({ server.removeMember(change.space, change.user) }) { patchMemberRemoved(change.space, change.user, now()) }
      is CollectionChange.SetSpaceRole -> done({ server.setRole(change.space, change.user, change.role) }) {
        patchMemberRole(change.space, change.user, change.role.name.lowercase(), now())
      }
      is CollectionChange.SetMemberPermission -> done({ server.setPermission(change.space, change.permission, change.allowed) }) { }

      is CollectionChange.LinkAlbums -> each(change.albums, { server.link(change.space, it, change.folder) }) { album, _ ->
        patchLinked(change.space, album, change.folder, viewer, now())
      }
      is CollectionChange.UnlinkAlbum -> gone({ server.unlink(change.space, change.album) }) { patchUnlinked(change.space, change.album, now()) }
      is CollectionChange.CreateSpaceAlbum -> createSpaceAlbum(change)
      is CollectionChange.ShowAlbumInSpace -> done({ server.showInSpace(change.space, change.album, change.show) }) {
        patchShownInSpace(change.space, change.album, change.show, now())
      }
      is CollectionChange.HideAlbumFromMyTimeline -> done({ server.hideFromMyTimeline(change.space, change.album, change.hide) }) {
        patchHiddenFromTimeline(change.space, change.album, viewer, change.hide, now())
      }
      is CollectionChange.CreateFolder -> {
        var created: RemoteId? = null
        val error = attempt({ server.createFolder(change.space, change.name.trim(), change.parent) }) { folder ->
          if (folder != null) patchFolderCreated(change.space, folder, change.name.trim(), change.parent, now())
          created = folder
        }
        CollectionResult(error, created)
      }
      is CollectionChange.RenameFolder -> done({ server.renameFolder(change.space, change.folder, change.name.trim()) }) {
        patchFolderRenamed(change.folder, change.name.trim(), now())
      }
      is CollectionChange.MoveFolder -> done({ server.moveFolder(change.space, change.folder, change.parent) }) {
        patchFolderMoved(change.folder, change.parent, now())
      }
      is CollectionChange.DeleteFolder -> done({ server.deleteFolder(change.space, change.folder) }) { patchFolderDeleted(change.space, change.folder, now()) }
      is CollectionChange.EditPerson -> editPerson(change)
      is CollectionChange.SetPersonPicture -> setPicture(change)
      is CollectionChange.MergePerson -> mergePerson(change)
      is CollectionChange.MoveSpaceAlbum -> done({ server.moveAlbum(change.space, change.album, change.folder) }) {
        patchAlbumMoved(change.space, change.album, change.folder, now())
      }

      is CollectionChange.AddPartner -> done({ server.addPartner(change.user) }) { patchPartnerAdded(change.user, viewer, now()) }
      is CollectionChange.RemovePartner -> done({ server.removePartner(change.user) }) { patchPartnerRemoved(change.user, viewer, now()) }
      is CollectionChange.ShowPartnerInTimeline -> done({ server.showPartner(change.user, change.show) }) {
        patchPartnerShown(change.user, viewer, change.show, now())
      }
    }

    private suspend fun editAlbum(change: CollectionChange.EditAlbum): CollectionResult {
      val createdAt = change.createdAt
      var isDated = true
      val error = attempt({
        server.editAlbum(
          change.album, change.name?.trim(), change.description?.trim(), createdAt, change.order, change.isActivityEnabled, change.cover, change.isPinned,
        )
      }) { made ->
        isDated = createdAt == null || made == null || made == createdAt
        patchAlbum(
          change.album, change.name?.trim(), change.description?.trim(), if (createdAt == null) null else made ?: createdAt, change.order?.let(CollectionServer::wire),
          change.isActivityEnabled, change.cover, now(), change.isPinned,
        )
      }
      return CollectionResult(error ?: AppError.Unsupported.takeIf { !isDated })
    }

    private suspend fun editPerson(change: CollectionChange.EditPerson): CollectionResult {
      val name = change.name?.trim()
      val space = change.person.space
      val error = attempt({
        if (space == null) server.editPerson(change.person.id, name, change.birthDate) else server.editSpacePerson(space, change.person.id, name, change.birthDate)
      }) {
        // One of a space has no row here.
        if (space == null) patchPerson(change.person.id, name, change.birthDate?.toEpochDay()?.times(DAY), now())
      }
      if (error == null) people.edited(change.person, PersonEdit(now(), name, change.birthDate))
      return CollectionResult(error)
    }

    /** Nothing is written here either: their faces come as the other's with the next sync, and until then who is gone is left out. */
    private suspend fun mergePerson(change: CollectionChange.MergePerson): CollectionResult {
      var refusal: MergeRefusal? = null
      val error = ask({ mergePerson(change.person, change.into, change.isConfirmed) }) { refusal = it }
      if (error == null && refusal == null) people.merged(change.person, change.into)
      return CollectionResult(error, refusal = refusal)
    }

    /** Nothing is written here: the new picture comes with the person's next `updatedAt`, and until then whoever draws faces knows of it. */
    private suspend fun setPicture(change: CollectionChange.SetPersonPicture): CollectionResult {
      var face = change.face
      val asset = change.asset
      if (face == null && asset != null) ask({ faceOn(asset, change.person) }) { face = it }?.let { return CollectionResult(it) }
      val chosen = face ?: return CollectionResult(AppError.Gone)
      var version: Long? = null
      val error = ask({ setPicture(change.person, chosen) }) { version = it }
      return CollectionResult(error, chosen, version = version)
    }

    suspend fun peopleOn(asset: RemoteId, found: (List<Person>) -> Unit): AppError? = attempt({ server.peopleOn(asset) }) { found(it) }

    /** What only the server knows, and nothing is written of. */
    suspend fun <T> ask(question: suspend CollectionServer.() -> T, found: (T) -> Unit): AppError? = attempt({ server.question() }) { found(it) }

    private suspend fun createAlbum(change: CollectionChange.CreateAlbum): CollectionResult {
      var created: RemoteId? = null
      val error = attempt({ server.createAlbum(change.name.trim(), change.description, change.assets) }) { album ->
        if (album != null) patchAlbumCreated(album, viewer, change.assets, now())
        created = album?.id
      }
      val album = created
      if (error != null || change.device.isEmpty()) return CollectionResult(error, album)
      // Without knowing the album its photos can only be uploaded by themselves.
      val taken = if (album == null) emptySet() else uploads.request(change.device, CollectionTarget.Album(album))
      return CollectionResult(if (taken.size == change.device.toSet().size) null else AppError.Gone, album)
    }

    private suspend fun createSpaceAlbum(change: CollectionChange.CreateSpaceAlbum): CollectionResult {
      var created: RemoteId? = null
      val error = attempt({ server.createAlbum(change.name.trim(), "", emptyList()) }) { album ->
        if (album != null) patchAlbumCreated(album, viewer, emptyList(), now())
        created = album?.id
      }
      val album = created ?: return CollectionResult(error ?: AppError.Unreachable)
      return CollectionResult(
        attempt({ server.link(change.space, album, change.folder) }) { patchLinked(change.space, album, change.folder, viewer, now()) }, album,
      )
    }

    private suspend fun done(ask: suspend () -> Unit, patch: Transaction.() -> Unit) = CollectionResult(attempt(ask) { patch() })

    /** What somebody else has already done away with is as it was to be. */
    private suspend fun gone(ask: suspend () -> Unit, patch: Transaction.() -> Unit): CollectionResult = done({
      try {
        ask()
      } catch (e: AppException) {
        if (e.error != AppError.Gone) throw e
      }
    }, patch)

    /** One after the other; one that fails takes no other with it, unless the server cannot be asked. */
    private suspend fun <T> each(ids: List<RemoteId>, ask: suspend (RemoteId) -> T, patch: Transaction.(RemoteId, T) -> Unit): CollectionResult {
      val done = ArrayList<RemoteId>()
      val failed = LinkedHashMap<RemoteId, AppError>()
      val all = ids.distinct()
      for ((i, id) in all.withIndex()) {
        val error = attempt({ ask(id) }) { patch(id, it) }
        if (error == null) done += id else failed[id] = error
        if (error != null && !isAboutOne(error)) {
          all.drop(i + 1).forEach { failed[it] = error }
          break
        }
      }
      return CollectionResult(if (done.isEmpty()) failed.values.firstOrNull() else null, done = done, failed = failed)
    }

    /** Null when the server did it. Nothing is written of a session that has ended, nor into another account's tables. */
    suspend fun <T> attempt(ask: suspend () -> T, patch: Transaction.(T) -> Unit): AppError? = try {
      val outcome = sessions.run(session, ask) { answer -> db.write(urgent = true) { if (belongsTo(session.account)) patch(answer) } }
      if (outcome == Outcome.Committed) null else AppError.Unauthorized
    } catch (e: CancellationException) {
      throw e
    } catch (e: AppException) {
      e.error
    }

    suspend fun addToAlbum(album: RemoteId, assets: List<RemoteId>): CollectionServer.Added {
      val added = ArrayList<RemoteId>()
      val already = ArrayList<RemoteId>()
      val failed = LinkedHashMap<RemoteId, AppError>()
      val parts = assets.chunked(step)
      for ((i, part) in parts.withIndex()) {
        val error = attempt({ server.addToAlbum(album, part) }) { answer ->
          added += answer.added
          already += answer.already
          failed += answer.failed
          patchAddedToAlbum(album, answer.added, now())
        }
        if (error != null) {
          parts.drop(i).flatten().forEach { failed[it] = error }
          break
        }
      }
      return CollectionServer.Added(added, already, failed)
    }

    /** In as few requests as the server takes: each is all or nothing. */
    suspend fun addToSpace(space: RemoteId, assets: List<RemoteId>): CollectionServer.Added {
      val added = ArrayList<RemoteId>()
      val failed = LinkedHashMap<RemoteId, AppError>()
      val parts = assets.chunked(MAX_SPACE_ASSETS)
      for ((i, part) in parts.withIndex()) {
        val error = attempt({ server.addToSpace(space, part) }) { }
        if (error != null) {
          parts.drop(i).flatten().forEach { failed[it] = error }
          break
        }
        added += part
        // Many at once would hold the writer for long.
        for (some in part.chunked(step)) attempt({ }) { patchAddedToSpace(space, some, now()) }
      }
      return CollectionServer.Added(added, emptyList(), failed)
    }

    suspend fun removeFromSpace(space: RemoteId, assets: List<RemoteId>): SpaceRemoval {
      var removed: List<RemoteId>? = emptyList()
      attempt({ server.removeFromSpace(space, assets) }) { answer ->
        removed = answer
        // A server that does not say which: the next sync does.
        patchRemovedFromSpace(space, answer.orEmpty(), now())
      }?.let { throw AppException(it) }
      val gone = removed ?: return SpaceRemoval(assets, 0, emptyList())
      val left = assets - gone.toSet()
      if (left.isEmpty()) return SpaceRemoval(gone, 0, emptyList())
      var albums: List<String>? = null
      attempt({ server.albumsHolding(space, left) }) { albums = it }?.let { log(LogLevel.Warning, "the albums that hold photos of a space: $it", null) }
      return SpaceRemoval(gone, left.size, albums)
    }

    suspend fun hidePreview(space: RemoteId, album: RemoteId?): HidePreview? {
      var preview: HidePreview? = null
      attempt({ server.hidePreview(space, album) }) { preview = it }
      return preview
    }
  }

  // Photos

  override fun add(target: CollectionTarget, photos: List<AssetRef>): Deferred<AddResult> = inTurn(target to photos.map { it.row }, target.about()) { session ->
    val remote = photos.mapNotNull { it.remote }.distinct()
    val device = photos.filter { it.remote == null }.mapNotNull { it.device }.distinct()
    if (session == null) return@inTurn AddResult(emptyList(), emptyList(), emptyList(), emptyMap(), photos, AppError.Unauthorized)
    val done = if (remote.isEmpty()) NOTHING else {
      val changing = Changing(session)
      when (target) {
        is CollectionTarget.Album -> changing.addToAlbum(target.album, remote)
        is CollectionTarget.SpaceAlbum -> changing.addToAlbum(target.album, remote)
        is CollectionTarget.Space -> changing.addToSpace(target.space, remote)
      }
    }
    // What cannot be put there is not worth uploading for it: the rest would only fail later, out of sight.
    val isRefused = done.added.isEmpty() && done.already.isEmpty() && done.failed.values.firstOrNull().let { it == AppError.Gone || it == AppError.Forbidden } &&
      target is CollectionTarget.Space
    val taken = if (device.isEmpty() || isRefused) emptySet() else uploads.request(device, target)
    val left = photos.filter { photo -> if (photo.remote != null) photo.remote in done.failed else photo.device !in taken }
    done.failed.values.firstOrNull()?.let { log(LogLevel.Warning, "${done.failed.size} of ${remote.size} photos were not added: $it", null) }
    if (done.added.isNotEmpty()) {
      registry.invalidate(topics(target))
      sync.request()
    }
    AddResult(
      done.added, done.already, device.filter { it in taken }, done.failed, left,
      done.failed.values.firstOrNull() ?: AppError.Gone.takeIf { left.isNotEmpty() },
    )
  }

  private suspend fun topics(target: CollectionTarget): Set<String> = when (target) {
    is CollectionTarget.Space -> CollectionTopics.photosOf(target.space)
    is CollectionTarget.SpaceAlbum -> CollectionTopics.photosOf(target.space)
    is CollectionTarget.Album -> read.spacesOf(target.album).flatMapTo(HashSet()) { CollectionTopics.photosOf(it) }
  }

  override suspend fun addToSpace(space: RemoteId, assets: List<RemoteId>): MutationResult {
    val done = inTurn(Triple("add", space, assets), setOf(space)) { session ->
      if (session == null) CollectionServer.Added(emptyList(), emptyList(), assets.associateWith { AppError.Unauthorized })
      else Changing(session).addToSpace(space, assets.distinct())
    }.await()
    if (done.added.isNotEmpty()) {
      registry.invalidate(CollectionTopics.photosOf(space))
      sync.request()
    }
    return MutationResult(done.added, done.failed)
  }

  override suspend fun removeFromSpace(space: RemoteId, assets: List<RemoteId>): SpaceRemoval {
    val removal = inTurn(Triple("remove", space, assets), setOf(space)) { session ->
      runCatching { Changing(session ?: throw AppException(AppError.Unauthorized)).removeFromSpace(space, assets.distinct()) }
    }.await().getOrThrow()
    if (removal.removed.isNotEmpty()) {
      registry.invalidate(CollectionTopics.photosOf(space))
      sync.request()
    }
    return removal
  }

  override suspend fun hidePreview(space: RemoteId, album: RemoteId?): HidePreview? =
    (sessions.state.value as? SessionState.Active)?.let { Changing(it.session).hidePreview(space, album) }

  /** No uploader yet: what is only on this phone stays selected. */
  private object NoUploads : CollectionUploads {
    override suspend fun request(files: Collection<DeviceKey>, into: CollectionTarget): Set<DeviceKey> = emptySet()
    override fun pending(into: CollectionTarget): Flow<List<PendingUpload>> = flowOf(emptyList())
    override suspend fun retry(into: CollectionTarget) = Unit
    override suspend fun dismissFailed(into: CollectionTarget) = Unit
  }

  private companion object {
    const val STEP = 500
    const val DAY = 86_400_000L
    val NOTHING = CollectionServer.Added(emptyList(), emptyList(), emptyMap())

    /** The next one may go well. */
    fun isAboutOne(error: AppError?) = error == AppError.Forbidden || error == AppError.Gone || error is AppError.Validation

    val SessionState.account: AccountKey?
      get() = (this as? SessionState.Active)?.session?.account

    fun CollectionTarget.about(): Set<RemoteId> = when (this) {
      is CollectionTarget.Album -> setOf(album)
      is CollectionTarget.Space -> setOf(space)
      is CollectionTarget.SpaceAlbum -> setOf(space, album)
    }

    /** What else is about one of these has to wait. */
    fun CollectionChange.about(): Set<RemoteId> = when (this) {
      is CollectionChange.CreateAlbum, is CollectionChange.CreateSpace -> emptySet()
      is CollectionChange.EditAlbum -> setOf(album)
      is CollectionChange.DeleteAlbum -> setOf(album)
      is CollectionChange.LeaveAlbum -> setOf(album)
      is CollectionChange.AddAlbumUsers -> setOf(album)
      is CollectionChange.RemoveAlbumUser -> setOf(album)
      is CollectionChange.EditSpace -> setOf(space)
      is CollectionChange.DeleteSpace -> setOf(space)
      is CollectionChange.LeaveSpace -> setOf(space)
      is CollectionChange.ShowSpaceInTimeline -> setOf(space)
      is CollectionChange.SetMemberPreference -> setOf(space)
      is CollectionChange.SpaceViewed -> setOf(space)
      is CollectionChange.AddSpaceMembers -> setOf(space)
      is CollectionChange.RemoveSpaceMember -> setOf(space)
      is CollectionChange.SetSpaceRole -> setOf(space)
      is CollectionChange.SetMemberPermission -> setOf(space)
      is CollectionChange.LinkAlbums -> albums.toSet() + space
      is CollectionChange.UnlinkAlbum -> setOf(space, album)
      is CollectionChange.CreateSpaceAlbum -> setOf(space)
      is CollectionChange.ShowAlbumInSpace -> setOf(space, album)
      is CollectionChange.HideAlbumFromMyTimeline -> setOf(space, album)
      is CollectionChange.CreateFolder -> setOf(space)
      is CollectionChange.RenameFolder -> setOf(space)
      is CollectionChange.MoveFolder -> setOf(space)
      is CollectionChange.DeleteFolder -> setOf(space)
      is CollectionChange.EditPerson -> setOf(person.id)
      is CollectionChange.SetPersonPicture -> setOf(person.id)
      is CollectionChange.MergePerson -> setOf(person.id, into.id)
      is CollectionChange.MoveSpaceAlbum -> setOf(space, album)
      is CollectionChange.AddPartner -> setOf(user)
      is CollectionChange.RemovePartner -> setOf(user)
      is CollectionChange.ShowPartnerInTimeline -> setOf(user)
    }
  }
}
