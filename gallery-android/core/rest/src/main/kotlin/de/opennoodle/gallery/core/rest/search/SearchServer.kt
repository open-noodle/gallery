package de.opennoodle.gallery.core.rest.search

import de.opennoodle.gallery.core.http.ApiRequest
import de.opennoodle.gallery.core.http.HttpTransport
import de.opennoodle.gallery.core.http.Most
import de.opennoodle.gallery.core.http.ServerJson
import de.opennoodle.gallery.core.model.AppError
import de.opennoodle.gallery.core.model.AppException
import de.opennoodle.gallery.core.model.Capability
import de.opennoodle.gallery.core.model.ServerText
import de.opennoodle.gallery.core.rest.ApiCaller
import de.opennoodle.gallery.core.rest.bool
import de.opennoodle.gallery.core.rest.connect.ServerFacts
import de.opennoodle.gallery.core.rest.connect.ServerFeatures
import de.opennoodle.gallery.core.rest.connect.ServerVersion
import de.opennoodle.gallery.core.rest.int
import de.opennoodle.gallery.core.rest.rows
import de.opennoodle.gallery.core.rest.text
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.time.format.DateTimeParseException
import java.util.Base64

/** Every call search makes. Nothing here holds state. */
interface SearchServer {
  suspend fun capabilities(): SearchCapabilities

  /** [dimensions] empty asks for availability alone. */
  suspend fun options(params: SearchParams, dimensions: Set<SearchDimension> = emptySet()): OptionsPart

  /** An older Gallery: the suggestion lists, without counts, cities or months. */
  suspend fun fallbackOptions(params: SearchParams): OptionsPart

  suspend fun fallbackCities(params: SearchParams, country: String): List<CityOption>

  /** Browse: the months with their counts, whose sum is the total. */
  suspend fun timeBuckets(params: SearchParams, order: SearchOrder, byUpload: Boolean = false): List<SearchBucket>

  /** Browse: one month's photos, in their order. */
  suspend fun timeBucket(params: SearchParams, month: String, order: SearchOrder, byUpload: Boolean = false): List<SearchHit>

  /** A query: one page of smart search. Relevance sends no order. */
  suspend fun smart(params: SearchParams, page: Int, order: SearchOrder, size: Int = PAGE): SearchPage

  /** Pages of what `/timeline/buckets` cannot say (photos without a tag), and every browse on stock Immich. */
  suspend fun metadata(params: SearchParams, page: Int, order: SearchOrder, size: Int = PAGE): SearchPage

  /** The exact total of [metadata], for stock Immich, which has no options. */
  suspend fun statistics(params: SearchParams): Int?

  companion object {
    const val PAGE = 100
  }
}

/**
 * Over the session's transport, with the requests exactly as the Flutter app sends them (`search.repository.dart`), which the
 * recorded contracts hold. Answers are read by hand: older servers leave out what the generated models require.
 */
class LiveSearchServer(private val transport: HttpTransport) : SearchServer {
  override suspend fun capabilities(): SearchCapabilities {
    val version = read(listOf("server", "version"), ServerVersion.serializer()) ?: return SearchCapabilities.Stock
    // A stock server's features lack keys others have; what cannot be read is unknown, and the version decides.
    val answer = try {
      read(listOf("server", "features"), JsonObject.serializer())
    } catch (_: AppException) {
      null
    }
    val features = answer?.let {
      try {
        ApiCaller.json.decodeFromJsonElement(ServerFeatures.serializer(), it)
      } catch (_: SerializationException) {
        null
      }
    }
    val known = ServerFacts(version, features ?: ServerFeatures()).capabilities()
    val isGallery = Capability.SharedSpaces in known
    return SearchCapabilities(
      isGallery = isGallery,
      searchOptions = isGallery && features?.searchOptions == true,
      localTakenRange = features?.localTakenRange == true,
      favoritesAcrossSpaces = isGallery && features?.searchFavoritesAcrossSpaces == true,
      smartSearch = features?.smartSearch == true,
      ocr = features?.ocr == true,
      viewerFavorites = Capability.ViewerFavorites in known,
      features = answer?.filterValues { (it as? JsonPrimitive)?.takeIf { p -> !p.isString }?.booleanOrNull == true }?.keys.orEmpty(),
    )
  }

  override suspend fun options(params: SearchParams, dimensions: Set<SearchDimension>): OptionsPart {
    val answer = post(listOf("search", "options"), optionsBody(params, dimensions)) as? JsonObject ?: throw unreadable()
    return optionsPart(answer)
  }

  override suspend fun fallbackOptions(params: SearchParams): OptionsPart {
    val r = get(listOf("search", "suggestions", "filters"), suggestionQuery(params)) as? JsonObject ?: throw unreadable()
    val space = params.spaceId != null
    val types = strings(r["mediaTypes"])
    return OptionsPart(
      availability = SearchAvailability(
        hasAssets = true, hasPeople = r.rows("people").isNotEmpty(), hasTags = r.rows("tags").isNotEmpty(),
        hasPlaces = strings(r["countries"]).isNotEmpty(), hasCameras = strings(r["cameraMakes"]).isNotEmpty(),
        hasRatings = (r["ratings"] as? JsonArray).orEmpty().isNotEmpty(), hasImages = "IMAGE" in types, hasVideos = "VIDEO" in types,
        hasFavorites = r.bool("hasFavorites") == true, hasAssetsInAlbum = r.bool("hasAssetsInAlbum") == true,
        hasAssetsNotInAlbum = r.bool("hasAssetsNotInAlbum") == true, hasAiStars = r.bool("hasAiStars") == true,
        hasSharedFavorites = r.bool("hasSharedFavorites") == true,
      ),
      people = r.rows("people").mapNotNull { person ->
        val id = person.text("id") ?: return@mapNotNull null
        val profile = person["primaryProfile"] as? JsonObject
        PersonOption(
          fallbackFilterId(id, profile, space), ServerText.line(person.text("name")), profileId = profile?.text("id"),
          profileType = profile?.text("type"), profileSpaceId = profile?.text("spaceId"),
        )
      },
      hasUnnamedPeople = r.bool("hasUnnamedPeople"),
      tags = r.rows("tags").mapNotNull { tag -> TagOption(tag.text("id") ?: return@mapNotNull null, ServerText.line(tag.text("value"))) },
      countries = strings(r["countries"]).map { CountryOption(it) },
      cameras = strings(r["cameraMakes"]).map { CameraMakeOption(it) },
      ratings = (r["ratings"] as? JsonArray).orEmpty().mapNotNull { (it as? JsonPrimitive)?.content?.toIntOrNull() }.map { RatingOption(it) },
      mediaTypes = types.mapNotNull(::kind).map { MediaTypeOption(it) },
    )
  }

  override suspend fun fallbackCities(params: SearchParams, country: String): List<CityOption> =
    strings(get(listOf("search", "suggestions"), listOf("type" to "city", "country" to country) + suggestionQuery(params).filter { it.first !in setOf("country", "city", "state") }))
      .map { CityOption(it) }

  override suspend fun timeBuckets(params: SearchParams, order: SearchOrder, byUpload: Boolean): List<SearchBucket> =
    (get(listOf("timeline", "buckets"), timelineQuery(params, order, byUpload)) as? JsonArray ?: throw unreadable())
      .filterIsInstance<JsonObject>().mapNotNull { bucket -> SearchBucket(bucket.text("timeBucket") ?: return@mapNotNull null, bucket.int("count") ?: 0) }

  override suspend fun timeBucket(params: SearchParams, month: String, order: SearchOrder, byUpload: Boolean): List<SearchHit> {
    val columns = get(listOf("timeline", "bucket"), timelineQuery(params, order, byUpload) + ("timeBucket" to month)) as? JsonObject ?: return emptyList()
    val ids = columns["id"] as? JsonArray ?: return emptyList()
    fun column(name: String, i: Int): JsonPrimitive? = ((columns[name] as? JsonArray)?.getOrNull(i) as? JsonPrimitive)?.takeIf { it !is JsonNull }
    return ids.indices.mapNotNull { i ->
      val id = (ids[i] as? JsonPrimitive)?.content ?: return@mapNotNull null
      // An elevated session (the locked folder open) answers with locked photos too: never shown here.
      if (column("visibility", i)?.content == LOCKED) return@mapNotNull null
      val taken = column("fileCreatedAt", i)?.content?.let(::instant)
      // The wall clock where it was taken is the instant moved by the offset there (`localDateTime - fileCreatedAt`).
      val offset = column("localOffsetHours", i)?.content?.toDoubleOrNull()?.takeIf { it.isFinite() }
      SearchHit(
        id = id, owner = column("ownerId", i)?.content, isVideo = column("isImage", i)?.content == "false",
        localTime = if (taken != null && offset != null) taken + Math.round(offset * 3_600_000) else null,
        isFavorite = column("isFavorite", i)?.content == "true",
        thumbHash = column("thumbhash", i)?.content?.let(::base64), durationMs = column("duration", i)?.content?.let(::duration),
        livePhoto = column("livePhotoVideoId", i)?.content, visibility = column("visibility", i)?.content,
        ratio = column("ratio", i)?.content?.toFloatOrNull(), takenAt = taken, uploadedAt = column("createdAt", i)?.content?.let(::instant),
        isAiStarred = column("isAiStarred", i)?.content == "true",
      )
    }
  }

  override suspend fun smart(params: SearchParams, page: Int, order: SearchOrder, size: Int): SearchPage =
    page(post(listOf("search", "smart"), smartBody(params, page, order, size)))

  override suspend fun metadata(params: SearchParams, page: Int, order: SearchOrder, size: Int): SearchPage =
    page(post(listOf("search", "metadata"), metadataBody(params, page, order, size)))

  override suspend fun statistics(params: SearchParams): Int? = (post(listOf("search", "statistics"), statisticsBody(params)) as? JsonObject)?.int("total")

  private suspend fun get(path: List<String>, query: List<Pair<String, Any?>>): JsonElement? = ServerJson.parseOrNull(transport.execute(ApiRequest("GET", path, query)))

  private suspend fun post(path: List<String>, body: JsonObject): JsonElement? = ServerJson.parseOrNull(transport.execute(ApiRequest("POST", path, body = body.toString())))

  private suspend fun <T> read(path: List<String>, form: kotlinx.serialization.DeserializationStrategy<T>): T? = try {
    ApiCaller.json.decodeFromString(form, transport.execute(ApiRequest("GET", path, most = Most.ONE)))
  } catch (_: SerializationException) {
    null
  }

  private fun page(answer: JsonElement?): SearchPage {
    val assets = (answer as? JsonObject)?.get("assets") as? JsonObject ?: throw unreadable()
    return SearchPage(assets.rows("items").mapNotNull(::hit), assets.text("nextPage")?.toIntOrNull())
  }

  companion object {
    private fun unreadable() = AppException(AppError.Bug(IllegalStateException("undecodable search answer")))

    // ---- requests, as search.repository.dart sends them

    internal fun optionsBody(p: SearchParams, dimensions: Set<SearchDimension>) = buildJsonObject {
      p.albumId?.let { putJsonArray("albumIds") { add(JsonPrimitive(it)) } }
      list("personIds", p.personIds)
      list("spacePersonIds", p.spacePersonIds)
      tags(p)
      filters(p)
      p.description?.let { put("description", it) }
      p.originalFileName?.let { put("originalFileName", it) }
      p.withPartners?.let { put("withPartners", it) }
      p.libraryView?.wire?.let { put("libraryView", it) }
      p.query?.let { put("query", it) }
      p.queryAssetId?.let { put("queryAssetId", it) }
      putJsonArray("dimensions") {
        if (dimensions.isEmpty()) add(JsonPrimitive("availability"))
        SearchDimension.entries.filter { it in dimensions }.forEach { add(JsonPrimitive(it.wire)) }
      }
    }

    internal fun smartBody(p: SearchParams, page: Int, order: SearchOrder, size: Int) = buildJsonObject {
      p.albumId?.let { putJsonArray("albumIds") { add(JsonPrimitive(it)) } }
      list("personIds", p.personIds)
      list("spacePersonIds", p.spacePersonIds)
      tags(p)
      filters(p)
      p.query?.let { put("query", it) }
      p.queryAssetId?.let { put("queryAssetId", it) }
      order.wire?.let { put("order", it) }
      put("page", page)
      put("size", size)
    }

    internal fun metadataBody(p: SearchParams, page: Int, order: SearchOrder, size: Int) = buildJsonObject {
      p.albumId?.let { putJsonArray("albumIds") { add(JsonPrimitive(it)) } }
      list("personIds", p.personIds)
      list("spacePersonIds", p.spacePersonIds)
      tags(p)
      filters(p)
      p.description?.let { put("description", it) }
      p.originalFileName?.let { put("originalFileName", it) }
      p.libraryView?.wire?.let { put("libraryView", it) }
      put("order", order.wire ?: "desc")
      put("page", page)
      put("size", size)
    }

    internal fun statisticsBody(p: SearchParams) = buildJsonObject {
      p.albumId?.let { putJsonArray("albumIds") { add(JsonPrimitive(it)) } }
      list("personIds", p.personIds)
      list("spacePersonIds", p.spacePersonIds)
      tags(p)
      filters(p)
      p.description?.let { put("description", it) }
      p.libraryView?.wire?.let { put("libraryView", it) }
    }

    /** What every body carries alike. */
    private fun kotlinx.serialization.json.JsonObjectBuilder.filters(p: SearchParams) {
      p.country?.let { put("country", it) }
      p.state?.let { put("state", it) }
      p.city?.let { put("city", it) }
      p.make?.let { put("make", it) }
      p.model?.let { put("model", it) }
      p.minRating?.let { put("rating", it) }
      p.type?.let { put("type", it.wire) }
      p.isFavorite?.let { put("isFavorite", it) }
      p.isAiStarred?.let { put("isAiStarred", it) }
      p.isInAlbum?.let { put("isInAlbum", it) }
      p.isNotInAlbum?.let { put("isNotInAlbum", it) }
      p.visibility?.let { put("visibility", it.wire) }
      p.ocr?.let { put("ocr", it) }
      p.takenAfter?.let { put("takenAfter", SearchParams.instant(it)) }
      p.takenBefore?.let { put("takenBefore", SearchParams.instant(it)) }
      p.ownerId?.let { put("ownerId", it) }
      p.spaceId?.let { put("spaceId", it) }
      p.withSharedFavorites?.let { put("withSharedFavorites", it) }
      p.withSharedSpaces?.let { put("withSharedSpaces", it) }
    }

    private fun kotlinx.serialization.json.JsonObjectBuilder.list(name: String, values: List<String>?) {
      if (!values.isNullOrEmpty()) putJsonArray(name) { values.forEach { add(JsonPrimitive(it)) } }
    }

    /** Untagged is a null list, which only a body can say. */
    private fun kotlinx.serialization.json.JsonObjectBuilder.tags(p: SearchParams) {
      if (p.untagged) put("tagIds", JsonNull) else list("tagIds", p.tagIds)
    }

    internal fun timelineQuery(p: SearchParams, order: SearchOrder, byUpload: Boolean): List<Pair<String, Any?>> = listOf(
      "albumId" to p.albumId, "city" to p.city, "country" to p.country, "description" to p.description, "isFavorite" to p.isFavorite,
      "isInAlbum" to p.isInAlbum, "isNotInAlbum" to p.isNotInAlbum, "make" to p.make, "model" to p.model, "ocr" to p.ocr,
      "isAiStarred" to p.isAiStarred,
      // Newest first is the default and not sent.
      "order" to (if (order == SearchOrder.Oldest) "asc" else null), "orderBy" to (if (byUpload) "createdAt" else null),
      "originalFileName" to p.originalFileName, "ownerId" to p.ownerId, "personIds" to p.personIds.orEmpty(), "rating" to p.minRating,
      "spaceId" to p.spaceId, "spacePersonIds" to p.spacePersonIds.orEmpty(), "state" to p.state, "tagIds" to p.tagIds.orEmpty(),
      "takenAfter" to p.takenAfter?.let(SearchParams::instant), "takenBefore" to p.takenBefore?.let(SearchParams::instant),
      "type" to p.type?.wire, "visibility" to p.visibility?.wire, "withPartners" to p.withPartners, "withSharedSpaces" to p.withSharedSpaces,
      "withSharedFavorites" to p.withSharedFavorites, "libraryView" to p.libraryView?.wire,
    )

    /** The suggestion endpoints take the album as `albumId` and, in a space, space people as `personIds`. */
    internal fun suggestionQuery(p: SearchParams): List<Pair<String, Any?>> = listOf(
      "albumId" to p.albumId, "city" to p.city, "country" to p.country, "isFavorite" to p.isFavorite, "isInAlbum" to p.isInAlbum,
      "isNotInAlbum" to p.isNotInAlbum, "make" to p.make, "mediaType" to p.type?.wire, "model" to p.model, "ownerId" to p.ownerId,
      "personIds" to (p.personIds ?: p.spacePersonIds).orEmpty(), "rating" to p.minRating, "spaceId" to p.spaceId, "state" to p.state,
      "isAiStarred" to p.isAiStarred, "tagIds" to p.tagIds.orEmpty(), "takenAfter" to p.takenAfter?.let(SearchParams::instant),
      "takenBefore" to p.takenBefore?.let(SearchParams::instant), "withSharedSpaces" to p.withSharedSpaces,
    )

    private val SearchOrder.wire: String? get() = when (this) {
      SearchOrder.Newest -> "desc"
      SearchOrder.Oldest -> "asc"
      SearchOrder.Relevance -> null
    }

    // ---- answers

    internal fun optionsPart(r: JsonObject): OptionsPart {
      val a = r["availability"] as? JsonObject
      return OptionsPart(
        stale = r.bool("stale") == true,
        availability = a?.let {
          SearchAvailability(
            it.bool("hasAssets") == true, it.bool("hasPeople") == true, it.bool("hasTags") == true, it.bool("hasPlaces") == true,
            it.bool("hasCameras") == true, it.bool("hasRatings") == true, it.bool("hasImages") == true, it.bool("hasVideos") == true,
            it.bool("hasFavorites") == true, it.bool("hasAssetsInAlbum") == true, it.bool("hasAssetsNotInAlbum") == true,
            hasAiStars = it.bool("hasAiStars") == true,
            hasSharedFavorites = it.bool("hasSharedFavorites") == true,
          )
        },
        total = r.int("total"),
        months = (r["timeBuckets"] as? JsonArray)?.filterIsInstance<JsonObject>()?.mapNotNull { month(it.text("timeBucket"), it.int("count") ?: 0) },
        people = (r["people"] as? JsonArray)?.filterIsInstance<JsonObject>()?.mapNotNull { p ->
          val profile = p["primaryProfile"] as? JsonObject
          PersonOption(
            p.text("filterId") ?: return@mapNotNull null, ServerText.line(p.text("name")), p.int("count"), p.bool("isSelected") == true,
            profile?.text("id"), profile?.text("type"), profile?.text("spaceId"), p.bool("isPet"),
          )
        },
        hasUnnamedPeople = r.bool("hasUnnamedPeople"),
        tags = (r["tags"] as? JsonArray)?.filterIsInstance<JsonObject>()?.mapNotNull { t ->
          TagOption(t.text("id") ?: return@mapNotNull null, ServerText.line(t.text("value")), t.int("count"), t.bool("isSelected") == true)
        },
        countries = (r["countries"] as? JsonArray)?.filterIsInstance<JsonObject>()?.mapNotNull { c ->
          CountryOption(
            c.text("country") ?: return@mapNotNull null, c.int("count"),
            c.rows("cities").mapNotNull { city -> CityOption(city.text("city") ?: return@mapNotNull null, city.int("count")) },
          )
        },
        cameras = (r["cameraMakes"] as? JsonArray)?.filterIsInstance<JsonObject>()?.mapNotNull { m ->
          CameraMakeOption(
            m.text("make") ?: return@mapNotNull null, m.int("count"),
            m.rows("models").mapNotNull { model -> CameraModelOption(model.text("model") ?: return@mapNotNull null, model.int("count")) },
          )
        },
        ratings = (r["ratings"] as? JsonArray)?.filterIsInstance<JsonObject>()?.mapNotNull { x -> RatingOption(x.int("rating") ?: return@mapNotNull null, x.int("count")) },
        mediaTypes = (r["mediaTypes"] as? JsonArray)?.filterIsInstance<JsonObject>()?.mapNotNull { x -> MediaTypeOption(kind(x.text("type")) ?: return@mapNotNull null, x.int("count")) },
      )
    }

    /** The profile's token, never the answer's `id`, an identity (web `getPhotosPersonFilterId`). In a space: the bare space person. */
    internal fun fallbackFilterId(id: String, profile: JsonObject?, space: Boolean): String {
      val profileId = profile?.text("id") ?: return id
      if (space) return profileId
      return if (profile.text("type") == "space-person") "space-person:$profileId" else "person:$profileId"
    }

    private fun kind(wire: String?) = SearchKind.entries.firstOrNull { it.wire == wire }

    private fun strings(json: JsonElement?): List<String> =
      (json as? JsonArray).orEmpty().mapNotNull { (it as? JsonPrimitive)?.takeIf { p -> p.isString }?.content }

    internal fun month(bucket: String?, count: Int): MonthCount? = try {
      bucket?.take(10)?.let(LocalDate::parse)?.let { MonthCount(it.year, it.monthValue, count) }
    } catch (_: DateTimeParseException) {
      null
    }

    /** Base64 characters of a thumbhash at most, as iOS takes them. */
    const val HASH_MOST = 100

    /** Never in search, whatever the session may see. */
    private const val LOCKED = "locked"

    internal fun hit(a: JsonObject): SearchHit? {
      val id = a.text("id") ?: return null
      if (a.text("visibility") == LOCKED) return null
      val width = a.int("width")
      val height = a.int("height")
      return SearchHit(
        id = id, owner = a.text("ownerId"), isVideo = a.text("type") == "VIDEO",
        localTime = a.text("localDateTime")?.let(::wallClock), isFavorite = a.bool("isFavorite") == true,
        thumbHash = a.text("thumbhash")?.let(::base64), durationMs = a.text("duration")?.let(::duration), livePhoto = a.text("livePhotoVideoId"),
        visibility = a.text("visibility"), ratio = if (width != null && height != null && height > 0) width.toFloat() / height else null,
        name = a.text("originalFileName")?.let(ServerText::line), takenAt = a.text("fileCreatedAt")?.let(::instant),
        uploadedAt = a.text("createdAt")?.let(::instant), isAiStarred = a.bool("isAiStarred") == true,
      )
    }

    /** A wall clock with or without a zone, kept as it reads, as if it were UTC. */
    internal fun wallClock(text: String): Long? = try {
      val local = if (text.endsWith('Z') || text.contains('+') || text.lastIndexOf('-') > 9) OffsetDateTime.parse(text).toLocalDateTime() else LocalDateTime.parse(text)
      local.toInstant(ZoneOffset.UTC).toEpochMilli()
    } catch (_: DateTimeParseException) {
      null
    }

    /** An instant with a zone; one without is taken as UTC, as the server writes them. */
    internal fun instant(text: String): Long? = try {
      if (text.endsWith('Z') || text.contains('+') || text.lastIndexOf('-') > 9) OffsetDateTime.parse(text).toInstant().toEpochMilli()
      else LocalDateTime.parse(text).toInstant(ZoneOffset.UTC).toEpochMilli()
    } catch (_: DateTimeParseException) {
      null
    }

    /** Milliseconds, and before Immich 3 `H:MM:SS.ffffff`. */
    internal fun duration(text: String): Long? {
      text.toLongOrNull()?.let { ms -> return ms.takeIf { it > 0 } }
      val parts = text.split(':')
      if (parts.size != 3) return null
      val hours = parts[0].toLongOrNull() ?: return null
      val minutes = parts[1].toLongOrNull() ?: return null
      val seconds = parts[2].toDoubleOrNull() ?: return null
      return ((hours * 3600 + minutes * 60) * 1000 + seconds * 1000).toLong().takeIf { it > 0 }
    }

    /** A thumbhash is never long: more than [HASH_MOST] characters is not one. */
    private fun base64(text: String): ByteArray? = if (text.length > HASH_MOST) null else try {
      Base64.getDecoder().decode(text).takeIf { it.size >= 5 }
    } catch (_: IllegalArgumentException) {
      null
    }
  }
}
