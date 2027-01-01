package de.opennoodle.gallery.core.rest.connect

import de.opennoodle.gallery.core.http.ApiRequest
import de.opennoodle.gallery.core.http.HttpTransport
import de.opennoodle.gallery.core.http.Most
import de.opennoodle.gallery.core.model.AppException
import de.opennoodle.gallery.core.model.Capabilities
import de.opennoodle.gallery.core.model.Capability
import de.opennoodle.gallery.core.model.ServerText
import de.opennoodle.gallery.core.rest.ApiCaller
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.serialization.DeserializationStrategy
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.Transient

/** [prerelease] is the number of a release candidate, which comes before its release. */
@Serializable
data class ServerVersion(val major: Int, val minor: Int, val patch: Int, val prerelease: Int? = null) : Comparable<ServerVersion> {
  /**
   * What Immich 4 says it can do, by number (`ServerFeatureLevel`), 0 where it says nothing. Read with the version, and outside
   * equality and order: it says what the server has, not which release it is.
   */
  val featureLevel: Int = 0

  override fun compareTo(other: ServerVersion) =
    compareValuesBy(this, other, { it.major }, { it.minor }, { it.patch }, { it.prerelease ?: Int.MAX_VALUE })

  override fun toString() = "$major.$minor.$patch" + prerelease?.let { "-rc.$it" }.orEmpty()

  enum class Part { Major, Minor, Patch, Prerelease }

  /** The first part the two differ in. */
  fun differenceTo(other: ServerVersion): Part? = when {
    major != other.major -> Part.Major
    minor != other.minor -> Part.Minor
    patch != other.patch -> Part.Patch
    prerelease != other.prerelease -> Part.Prerelease
    else -> null
  }

  companion object {
    private val form = Regex("""v?(\d+)\.(\d+)\.(\d+)(?:-rc\.(\d+))?(?:[-+].*)?""", RegexOption.IGNORE_CASE)

    fun parse(text: String): ServerVersion? {
      val parts = form.matchEntire(text)?.groupValues?.drop(1) ?: return null
      return ServerVersion(
        parts[0].toIntOrNull() ?: return null, parts[1].toIntOrNull() ?: return null, parts[2].toIntOrNull() ?: return null,
        parts[3].toIntOrNull(),
      )
    }
  }
}

/** Every field may be missing: older servers and stock Immich lack some. */
@Serializable
data class ServerFeatures(
  val passwordLogin: Boolean? = null,
  val oauth: Boolean? = null,
  val trash: Boolean? = null,
  val map: Boolean? = null,
  val smartSearch: Boolean? = null,
  val ocr: Boolean? = null,
  /** Absent is not empty: a server that does not declare its types is asked by version. */
  val syncRequestTypes: Set<String>? = null,
  val localTakenRange: Boolean? = null,
  val searchOptions: Boolean? = null,
  /** Favorites may be searched across partners and spaces. */
  val searchFavoritesAcrossSpaces: Boolean? = null,
  val spatialScene: Boolean? = null,
  val dataSaverVideo: Boolean? = null,
  /** Of Gallery's alone, from 5.0 on. */
  val peopleStatistics: Boolean? = null,
  /** Of Immich from 3.0 on, and of Gallery from 5.0 on. */
  val realtimeTranscoding: Boolean? = null,
  val spacePersonAutoAdd: Boolean? = null,
  val facialRecognition: Boolean? = null,
)

@Serializable
data class ServerConfig(
  val oauthButtonText: String? = null,
  val loginPageMessage: String? = null,
  val trashDays: Int? = null,
  val externalDomain: String? = null,
  val mapDarkStyleUrl: String? = null,
  val mapLightStyleUrl: String? = null,
  val minFaces: Int? = null,
) {
  /** As screens show them. */
  val shownOAuthButton: String get() = ServerText.line(oauthButtonText)
  val shownLoginMessage: String get() = ServerText.page(loginPageMessage)
}

/** What a server says about itself. A part that could not be read is null, which is not the same as "no". */
@Serializable
data class ServerFacts(
  val version: ServerVersion? = null,
  val features: ServerFeatures? = null,
  val config: ServerConfig? = null,
  /** The newest release the server has heard of. Not kept: it only says so while its administrator lets it look. */
  @Transient val latest: ServerVersion? = null,
) {
  val isComplete: Boolean get() = version != null && features != null && config != null

  /** Not a Gallery, whose versions are counted on their own. Gallery 4, which is older than its marks, has what Immich 4 has not. */
  val isStockImmich: Boolean
    get() = version != null && features != null && features.peopleStatistics == null && features.syncRequestTypes == null &&
      (version.major < 4 || features.realtimeTranscoding != null)

  /** Keeps what was known where [newer] could not be read. */
  fun updatedBy(newer: ServerFacts) =
    ServerFacts(newer.version ?: version, newer.features ?: features, newer.config ?: config, newer.latest ?: latest)

  fun capabilities(): Capabilities {
    val features = features
    val version = version
    if (features == null || version == null) return Capabilities.Unknown
    val declared = features.syncRequestTypes
    // Fork servers count from 5.0; stock Immich is below. 5.0.0 itself has no spaces.
    val gallery = version > ServerVersion(5, 0, 0)
    fun syncs(type: String) = declared?.contains(type) ?: gallery
    val available = buildSet {
      add(Capability.Memories)
      if (features.trash == true) add(Capability.Trash)
      if (features.map == true) add(Capability.Map)
      if (features.smartSearch == true) add(Capability.SmartSearch)
      if (features.spacePersonAutoAdd == true) add(Capability.SpacePersonAutoAdd)
      if (features.facialRecognition == true) add(Capability.FacialRecognition)
      if (declared != null) add(Capability.DeclaredSyncTypes)
      // The endpoint and the stream came together; a version says nothing (release candidates carry others).
      if (declared != null && "AssetFavoritesV1" in declared) add(Capability.ViewerFavorites)
      if (version >= ServerVersion(2, 6, 2)) add(Capability.AlbumEditors)
      if (version >= ServerVersion(1, 133, 0)) add(Capability.LockedFolder)
      if (syncs("SharedSpacesV1")) add(Capability.SharedSpaces)
      // Undeclared, they came with 5.2.0 and hiding with 5.6.0; folders are younger than the declaration.
      if (declared?.contains("SharedSpaceAlbumsV1") ?: (version >= ServerVersion(5, 2, 0))) add(Capability.SpaceAlbums)
      if (declared != null && "SharedSpaceAlbumFoldersV1" in declared) add(Capability.SpaceAlbumFolders)
      if (declared?.contains("SharedSpaceAlbumHiddensV1") ?: (version >= ServerVersion(5, 6, 0))) add(Capability.SpaceAlbumHiding)
      // Declared nowhere. A server without it takes the space and leaves it out.
      if (Capability.SharedSpaces in this && version >= ServerVersion(5, 5, 0)) add(Capability.SpaceLinks)
      if (features.dataSaverVideo == true) add(Capability.DataSaverVideo)
      if (features.spatialScene == true) add(Capability.SpatialScene)
      if (declared?.contains("AssetEditsV1") ?: (version >= ServerVersion(2, 6, 0))) add(Capability.AssetEdits)
      // By the level alone, as the Flutter app (`supportsAlbumPinning`) and the sync request (`AlbumsV3`) go.
      if (version.featureLevel >= ALBUM_PINNING) add(Capability.AlbumPinning)
    }
    return Capabilities(available, loaded = true)
  }

  companion object {
    /** `ServerFeatureLevel.albumPinning` of Immich 4. */
    private const val ALBUM_PINNING = 4

    /** Each part on its own: one that fails takes nothing with it. */
    suspend fun load(transport: HttpTransport): ServerFacts = coroutineScope {
      val version = async { transport.read("version", ServerVersion.serializer()) }
      val features = async { transport.read("features", ServerFeatures.serializer()) }
      val config = async { transport.read("config", ServerConfig.serializer()) }
      ServerFacts(version.await(), features.await()?.bounded(), config.await()?.bounded())
    }

    // It is kept with the form, and the system ends an app that keeps too much.
    private fun ServerFeatures.bounded() =
      copy(syncRequestTypes = syncRequestTypes?.asSequence()?.filter { it.length <= 100 }?.take(500)?.toSet())

    private fun ServerConfig.bounded() = copy(
      oauthButtonText = oauthButtonText?.take(LONGEST), loginPageMessage = loginPageMessage?.take(LONGEST), externalDomain = externalDomain?.take(LONGEST),
      mapDarkStyleUrl = mapDarkStyleUrl?.take(LONGEST), mapLightStyleUrl = mapLightStyleUrl?.take(LONGEST),
    )

    private const val LONGEST = 4_000

    private suspend fun <T> HttpTransport.read(what: String, form: DeserializationStrategy<T>): T? = try {
      ApiCaller.json.decodeFromString(form, execute(ApiRequest("GET", listOf("server", what), most = Most.ONE)))
    } catch (_: AppException) {
      null
    } catch (_: SerializationException) {
      null
    }
  }
}

/** What this app is made for: a Gallery, and the Immich it is based on. Each counts its own versions. */
data class AppVersions(val gallery: ServerVersion, val immich: ServerVersion) {
  /** The one a server of these [facts] compares with. */
  fun of(facts: ServerFacts): ServerVersion = if (facts.isStockImmich) immich else gallery
}

/**
 * Warned about, never enforced. `version_compatibility.dart`, which compares with Gallery's number only and so calls every stock
 * Immich too old, although those work.
 */
enum class VersionMismatch {
  AppTooOld, ServerTooOld;

  companion object {
    /** Null also while it is not known what kind of server it is. */
    fun of(facts: ServerFacts, app: AppVersions): VersionMismatch? =
      facts.version?.takeIf { facts.features != null }?.let { of(it, app.of(facts)) }

    fun of(server: ServerVersion, app: ServerVersion): VersionMismatch? = when {
      app.major < server.major -> AppTooOld
      app.major > server.major + 1 -> ServerTooOld
      else -> null
    }
  }
}

/** What the account sheet says about versions (`server_info.provider.dart`). */
enum class VersionNotice {
  AppOutOfDate, ServerOutOfDate, Unknown;

  companion object {
    fun of(facts: ServerFacts, versions: AppVersions, isAdmin: Boolean): VersionNotice? {
      val app = versions.of(facts)
      // Unknown when the server says other things. Before it says any it is only not read yet, or offline.
      val server = facts.version ?: return Unknown.takeIf { facts.features != null || facts.config != null }
      val latest = facts.latest
      return when {
        // Only who can update the server is told, and only of a release there is. A server behind the app is not enough: the apps are
        // released apart from it, so there may be nothing newer to install (changed from `server_info.provider.dart`).
        latest != null && server < latest -> ServerOutOfDate.takeIf { isAdmin }
        // A server past the newest release runs a build of its own: no app has been released for it, so none is offered (changed from
        // `server_info.provider.dart`, which offers one).
        latest != null && latest < server -> null
        // A newer Immich is ahead of the one this app is based on, whatever the user does about it.
        app < server && app.differenceTo(server).let { if (facts.isStockImmich) it == ServerVersion.Part.Major else it != ServerVersion.Part.Patch } -> AppOutOfDate
        else -> null
      }
    }
  }
}
