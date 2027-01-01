import CoreDB
import CoreModel
import Foundation

/// What a write needs to know besides the line.
struct Viewer: Sendable {
  let id: RemoteId
  let now: Int64
  let zone: TimeZone
}

/// One decoded line.
enum Change: Sendable {
  /// Written together, see `Transaction.upsertAssets`.
  case asset(RemoteAssetRow)
  case write(@Sendable (Transaction, Viewer) throws -> Void)
  /// Nothing to store: an acknowledgement, or a value of a kind this version does not know.
  case none
}

extension Transaction {
  /// A run of changes in order.
  func write(_ changes: [Change], _ viewer: Viewer) throws {
    var assets: [RemoteAssetRow] = []
    func flush() throws {
      try upsertAssets(assets, viewer: viewer.id, now: viewer.now, zone: viewer.zone)
      assets = []
    }
    for change in changes {
      switch change {
      case let .asset(row): assets.append(row)
      case let .write(block):
        try flush()
        try block(self, viewer)
      case .none: break
      }
    }
    try flush()
  }
}

/// Every entity type this app can receive, named as on the wire, with how its line is read. A type has no second place to be
/// forgotten in: without a reader it does not compile.
enum SyncEntity: String, CaseIterable, Sendable {
  case AuthUserV1, AuthUserV2, UserV1, UserDeleteV1, PartnerV1, PartnerDeleteV1

  case AssetV1, AssetV2, AssetDeleteV1, AssetExifV1, AssetEditV1, AssetEditDeleteV1, AssetMetadataV1, AssetMetadataDeleteV1
  case AssetOcrV1, AssetOcrDeleteV1, AssetFavoriteV1, AssetFavoriteDeleteV1
  case PartnerAssetV1, PartnerAssetV2, PartnerAssetBackfillV1, PartnerAssetBackfillV2, PartnerAssetDeleteV1
  case PartnerAssetExifV1, PartnerAssetExifBackfillV1
  case StackV1, StackDeleteV1, PartnerStackV1, PartnerStackBackfillV1, PartnerStackDeleteV1

  case AlbumV1, AlbumV2, AlbumV3, AlbumDeleteV1, AlbumUserV1, AlbumUserBackfillV1, AlbumUserDeleteV1
  case AlbumAssetCreateV1, AlbumAssetCreateV2, AlbumAssetUpdateV1, AlbumAssetUpdateV2, AlbumAssetBackfillV1, AlbumAssetBackfillV2
  case AlbumAssetExifCreateV1, AlbumAssetExifUpdateV1, AlbumAssetExifBackfillV1
  case AlbumToAssetV1, AlbumToAssetBackfillV1, AlbumToAssetDeleteV1

  case MemoryV1, MemoryV2, MemoryDeleteV1, MemoryToAssetV1, MemoryToAssetV2, MemoryToAssetDeleteV1
  case PersonV1, PersonDeleteV1, AssetFaceV1, AssetFaceV2, AssetFaceV3, AssetFaceDeleteV1
  case UserMetadataV1, UserMetadataDeleteV1

  case SharedSpaceV1, SharedSpaceDeleteV1, SharedSpaceMemberV1, SharedSpaceMemberBackfillV1, SharedSpaceMemberDeleteV1
  case SharedSpaceAssetCreateV1, SharedSpaceAssetUpdateV1, SharedSpaceAssetBackfillV1
  case SharedSpaceAssetExifCreateV1, SharedSpaceAssetExifUpdateV1, SharedSpaceAssetExifBackfillV1
  case SharedSpaceToAssetV1, SharedSpaceToAssetBackfillV1, SharedSpaceToAssetDeleteV1
  case SharedSpaceStackV1, SharedSpaceStackBackfillV1, SharedSpaceStackAlbumBackfillV1, SharedSpaceStackLibraryBackfillV1
  case SharedSpaceStackDeleteV1

  case LibraryV1, LibraryDeleteV1, LibraryAssetCreateV1, LibraryAssetBackfillV1, LibraryAssetDeleteV1
  case LibraryAssetExifCreateV1, LibraryAssetExifBackfillV1
  case SharedSpaceLibraryV1, SharedSpaceLibraryBackfillV1, SharedSpaceLibraryDeleteV1

  case SharedSpaceAlbumV1, SharedSpaceAlbumBackfillV1, SharedSpaceAlbumDeleteV1
  case SharedSpaceAlbumLinkV1, SharedSpaceAlbumLinkBackfillV1, SharedSpaceAlbumLinkDeleteV1
  case SharedSpaceAlbumFolderV1, SharedSpaceAlbumFolderBackfillV1, SharedSpaceAlbumFolderDeleteV1
  case SharedSpaceAlbumHiddenV1, SharedSpaceAlbumHiddenBackfillV1, SharedSpaceAlbumHiddenDeleteV1
  case SharedSpaceAlbumToAssetV1, SharedSpaceAlbumToAssetBackfillV1, SharedSpaceAlbumToAssetDeleteV1
  case SharedSpaceAlbumAssetCreateV1, SharedSpaceAlbumAssetUpdateV1, SharedSpaceAlbumAssetBackfillV1
  case SharedSpaceAlbumAssetExifCreateV1, SharedSpaceAlbumAssetExifUpdateV1, SharedSpaceAlbumAssetExifBackfillV1

  // Space people (specs/2026-12-04-space-people-sync-design.md): their faces are rows of asset_face like the viewer's own.
  case SharedSpacePersonV1, SharedSpacePersonBackfillV1, SharedSpacePersonDeleteV1
  case SharedSpaceAssetFaceCreateV1, SharedSpaceAssetFaceUpdateV1, SharedSpaceAssetFaceBackfillV1
  case SharedSpacePersonFaceV1, SharedSpacePersonFaceBackfillV1, SharedSpacePersonFaceDeleteV1
  case SharedSpacePersonAliasV1, SharedSpacePersonAliasDeleteV1
  case FaceIdentityFavoriteV1, FaceIdentityFavoriteDeleteV1, PersonIdentityV1, PersonIdentityDeleteV1

  /// A checkpoint after a backfill; there is nothing to store. Its ack names the type it is about.
  case SyncAckV1
  /// Immich 4: this session's rows of one request type are sent again from the start.
  case SyncPendingResetV1
  case SyncResetV1
  case SyncCompleteV1

  func read(_ p: Payload) throws -> Change {
    switch self {
    case .AuthUserV1, .AuthUserV2: try authUser(p)
    case .UserV1: try user(p)
    case .UserDeleteV1: try remove(p, "userId") { try $0.deleteUser($1) }
    case .PartnerV1: try put(.partner, p.id("sharedById"), p.id("sharedWithId"), p.bool("inTimeline"))
    case .PartnerDeleteV1: try drop(p, .partner, "sharedById", "sharedWithId")

    case .AssetV1, .PartnerAssetV1, .PartnerAssetBackfillV1, .AlbumAssetCreateV1, .AlbumAssetUpdateV1, .AlbumAssetBackfillV1,
         .SharedSpaceAssetCreateV1, .SharedSpaceAssetUpdateV1, .SharedSpaceAssetBackfillV1, .LibraryAssetCreateV1,
         .LibraryAssetBackfillV1:
      try asset(p, p.textOrNil("duration").flatMap(parseDuration) ?? 0)
    case .AssetV2, .PartnerAssetV2, .PartnerAssetBackfillV2, .AlbumAssetCreateV2, .AlbumAssetUpdateV2, .AlbumAssetBackfillV2,
         .SharedSpaceAlbumAssetCreateV1, .SharedSpaceAlbumAssetUpdateV1, .SharedSpaceAlbumAssetBackfillV1:
      try asset(p, p.intOrNil("duration"))
    // The user's own: remembered when this device has the bytes, for the offer to delete them here too.
    case .AssetDeleteV1: try remove(p, "assetId") { try $0.deleteAssets([$1], gone: true) }
    case .PartnerAssetDeleteV1, .LibraryAssetDeleteV1: try remove(p, "assetId") { try $0.deleteAssets([$1]) }
    case .AssetExifV1, .PartnerAssetExifV1, .PartnerAssetExifBackfillV1, .AlbumAssetExifCreateV1, .AlbumAssetExifUpdateV1,
         .AlbumAssetExifBackfillV1, .SharedSpaceAssetExifCreateV1, .SharedSpaceAssetExifUpdateV1,
         .SharedSpaceAssetExifBackfillV1, .LibraryAssetExifCreateV1, .LibraryAssetExifBackfillV1,
         .SharedSpaceAlbumAssetExifCreateV1, .SharedSpaceAlbumAssetExifUpdateV1, .SharedSpaceAlbumAssetExifBackfillV1:
      try exif(p)
    case .AssetEditV1: try edit(p)
    case .AssetEditDeleteV1: try drop(p, .assetEdit, "editId")
    case .AssetMetadataV1: try metadata(p)
    case .AssetMetadataDeleteV1: try metadataGone(p)
    case .AssetOcrV1: try ocr(p)
    case .AssetOcrDeleteV1: try remove(p, "assetId") { try $0.deleteOcr($1) }
    case .AssetFavoriteV1: try remove(p, "assetId") { try $0.setFavorite($1, true) }
    case .AssetFavoriteDeleteV1: try remove(p, "assetId") { try $0.setFavorite($1, false) }
    case .StackV1, .PartnerStackV1, .PartnerStackBackfillV1, .SharedSpaceStackV1, .SharedSpaceStackBackfillV1,
         .SharedSpaceStackAlbumBackfillV1, .SharedSpaceStackLibraryBackfillV1:
      try stack(p)
    case .StackDeleteV1, .PartnerStackDeleteV1, .SharedSpaceStackDeleteV1: try drop(p, .stack, "stackId")

    case .AlbumV1, .AlbumV2, .AlbumV3: try album(p)
    case .AlbumDeleteV1: try remove(p, "albumId") { try $0.deleteAlbum($1) }
    case .AlbumUserV1, .AlbumUserBackfillV1:
      try put(.remoteAlbumUser, p.id("albumId"), p.id("userId"), known(p.text("role"), ["owner", "editor"], or: "viewer"))
    case .AlbumUserDeleteV1: try drop(p, .remoteAlbumUser, "albumId", "userId")
    case .AlbumToAssetV1, .AlbumToAssetBackfillV1: try link(p, .remoteAlbumAsset, "albumId", "assetId")
    case .AlbumToAssetDeleteV1: try drop(p, .remoteAlbumAsset, "albumId", "assetId")

    case .MemoryV1, .MemoryV2: try memory(p)
    case .MemoryDeleteV1: try remove(p, "memoryId") { try $0.deleteMemory($1) }
    case .MemoryToAssetV1, .MemoryToAssetV2: try link(p, .memoryAsset, "memoryId", "assetId")
    case .MemoryToAssetDeleteV1: try drop(p, .memoryAsset, "memoryId", "assetId")
    case .PersonV1: try person(p)
    case .PersonDeleteV1: try drop(p, .person, "personId")
    case .AssetFaceV1, .AssetFaceV2, .AssetFaceV3, .SharedSpaceAssetFaceCreateV1, .SharedSpaceAssetFaceUpdateV1,
         .SharedSpaceAssetFaceBackfillV1:
      try face(p)
    case .AssetFaceDeleteV1: try drop(p, .assetFace, "assetFaceId")
    case .UserMetadataV1: try put(.userMetadata, p.id("userId"), p.text("key"), p.jsonText("value"))
    case .UserMetadataDeleteV1: try deletion(.userMetadata, p.id("userId"), p.text("key"))

    case .SharedSpaceV1: try space(p)
    case .SharedSpaceDeleteV1: try remove(p, "spaceId") { try $0.deleteSpace($1) }
    // A role this version does not know is kept as it is, and grants nothing.
    case .SharedSpaceMemberV1, .SharedSpaceMemberBackfillV1:
      try put(
        .sharedSpaceMember, p.id("spaceId"), p.id("userId"), p.text("role", "viewer"), p.time("joinedAt"),
        p.bool("showInTimeline", true)
      )
    case .SharedSpaceMemberDeleteV1: try drop(p, .sharedSpaceMember, "spaceId", "userId")
    case .SharedSpaceToAssetV1, .SharedSpaceToAssetBackfillV1: try link(p, .sharedSpaceAsset, "spaceId", "assetId")
    case .SharedSpaceToAssetDeleteV1: try drop(p, .sharedSpaceAsset, "spaceId", "assetId")

    case .LibraryV1: try put(.library, p.id("id"), p.text("name"), p.id("ownerId"), p.time("createdAt"), p.time("updatedAt"))
    case .LibraryDeleteV1: try libraryGone(p)
    case .SharedSpaceLibraryV1, .SharedSpaceLibraryBackfillV1:
      try put(.sharedSpaceLibrary, p.id("spaceId"), p.id("libraryId"), p.idOrNil("addedById"), p.time("createdAt"))
    case .SharedSpaceLibraryDeleteV1: try drop(p, .sharedSpaceLibrary, "spaceId", "libraryId")

    case .SharedSpaceAlbumV1, .SharedSpaceAlbumBackfillV1:
      try put(
        .sharedSpaceAlbum, p.id("id"), p.text("name"), p.textOrNil("description"), p.idOrNil("thumbnailAssetId"),
        p.time("createdAt"), p.time("updatedAt"), p.bool("isActivityEnabled", true), order(p)
      )
    case .SharedSpaceAlbumDeleteV1: try remove(p, "albumId") { try $0.deleteSpaceAlbum($1) }
    case .SharedSpaceAlbumLinkV1, .SharedSpaceAlbumLinkBackfillV1:
      try put(
        .sharedSpaceAlbumLink, p.id("spaceId"), p.id("albumId"), p.bool("showInTimeline", true), p.idOrNil("folderId"),
        p.idOrNil("addedById"), p.time("createdAt"), p.time("updatedAt")
      )
    case .SharedSpaceAlbumLinkDeleteV1: try drop(p, .sharedSpaceAlbumLink, "spaceId", "albumId")
    case .SharedSpaceAlbumFolderV1, .SharedSpaceAlbumFolderBackfillV1:
      try put(
        .sharedSpaceAlbumFolder, p.id("id"), p.id("spaceId"), p.idOrNil("parentId"), p.text("name"), p.time("createdAt"),
        p.time("updatedAt")
      )
    case .SharedSpaceAlbumFolderDeleteV1: try drop(p, .sharedSpaceAlbumFolder, "folderId")
    case .SharedSpaceAlbumHiddenV1, .SharedSpaceAlbumHiddenBackfillV1:
      try link(p, .sharedSpaceAlbumHidden, "spaceId", "albumId", "userId")
    case .SharedSpaceAlbumHiddenDeleteV1: try drop(p, .sharedSpaceAlbumHidden, "spaceId", "albumId", "userId")
    case .SharedSpaceAlbumToAssetV1, .SharedSpaceAlbumToAssetBackfillV1: try link(p, .sharedSpaceAlbumAsset, "albumId", "assetId")
    case .SharedSpaceAlbumToAssetDeleteV1: try drop(p, .sharedSpaceAlbumAsset, "albumId", "assetId")

    case .SharedSpacePersonV1, .SharedSpacePersonBackfillV1: try spacePerson(p)
    // No deletes of their links or of the viewer's nickname for them come with it.
    case .SharedSpacePersonDeleteV1: try remove(p, "personId") { try $0.deleteSpacePerson($1) }
    case .SharedSpacePersonFaceV1, .SharedSpacePersonFaceBackfillV1:
      try put(.sharedSpacePersonFace, p.id("personId"), p.id("assetFaceId"), p.id("spaceId"))
    case .SharedSpacePersonFaceDeleteV1: try drop(p, .sharedSpacePersonFace, "personId", "assetFaceId")
    case .SharedSpacePersonAliasV1: try put(.sharedSpacePersonAlias, p.id("personId"), p.id("userId"), p.text("alias"))
    case .SharedSpacePersonAliasDeleteV1: try drop(p, .sharedSpacePersonAlias, "personId")
    case .FaceIdentityFavoriteV1: try link(p, .faceIdentityFavorite, "identityId")
    case .FaceIdentityFavoriteDeleteV1: try drop(p, .faceIdentityFavorite, "identityId")
    case .PersonIdentityV1: try link(p, .personIdentity, "personId", "identityId")
    case .PersonIdentityDeleteV1: try drop(p, .personIdentity, "personId", "identityId")

    case .SyncAckV1, .SyncResetV1, .SyncCompleteV1: .none
    case .SyncPendingResetV1: try pendingReset(p)
    }
  }
}

private let mobileMetadata = "mobile-app"

private func put(_ table: RemoteTable, _ values: (any Bindable)?...) -> Change { .write { tx, _ in try tx.upsert(table, values) } }

private func stack(_ p: Payload) throws -> Change {
  let id = try p.id("id"), created = try p.time("createdAt"), updated = try p.time("updatedAt"), owner = try p.id("ownerId")
  let cover = try p.id("primaryAssetId")
  return .write { tx, _ in try tx.putStack(id, created, updated, owner: owner, cover: cover) }
}

private func deletion(_ table: RemoteTable, _ key: any Bindable...) -> Change { .write { tx, _ in try tx.delete(table, key: key) } }

private func link(_ p: Payload, _ table: RemoteTable, _ ids: String...) throws -> Change {
  let values: [(any Bindable)?] = try ids.map { try p.id($0) }
  return .write { tx, _ in try tx.upsert(table, values) }
}

private func drop(_ p: Payload, _ table: RemoteTable, _ ids: String...) throws -> Change {
  let key: [any Bindable] = try ids.map { try p.id($0) }
  return .write { tx, _ in try tx.delete(table, key: key) }
}

/// Something about one row, by its id.
private func remove(_ p: Payload, _ name: String, _ block: @escaping @Sendable (Transaction, RemoteId) throws -> Void) throws -> Change {
  let id = try p.id(name)
  return .write { tx, _ in try block(tx, id) }
}

private func known(_ value: String, _ values: Set<String>, or other: String) -> String { values.contains(value) ? value : other }

private let colors: Set<String> = ["primary", "pink", "red", "yellow", "blue", "green", "purple", "orange", "gray", "amber"]

private func color(_ p: Payload) -> String { known(p.text("avatarColor"), colors, or: "primary") }

private func authUser(_ p: Payload) throws -> Change {
  try put(
    .authUser, p.id("id"), p.text("name"), p.text("email"), p.bool("isAdmin"), p.bool("hasProfileImage"),
    p.time("profileChangedAt"), color(p), p.int("quotaSizeInBytes"), p.int("quotaUsageInBytes"), p.textOrNil("pinCode")
  )
}

private func user(_ p: Payload) throws -> Change {
  try put(.user, p.id("id"), p.text("name"), p.text("email"), p.bool("hasProfileImage"), p.time("profileChangedAt"), color(p))
}

private func asset(_ p: Payload, _ durationMs: Int64?) throws -> Change {
  let id = try p.id("id")
  let type = switch p.text("type") {
  case "IMAGE": "image"
  case "VIDEO": "video"
  case "AUDIO": "audio"
  default: "other"
  }
  var row = RemoteAssetRow(
    id: id, ownerId: try p.id("ownerId"),
    // Always there; without it the asset still shows, and is nobody's duplicate.
    checksum: p.bytesOrNil("checksum") ?? id.bytes, name: p.text("originalFileName"), type: type,
    // One this version does not know may well be a private one.
    visibility: known(p.text("visibility", "timeline"), ["timeline", "archive", "locked"], or: "hidden"),
    createdAt: p.timeOrNil("fileCreatedAt"), updatedAt: p.timeOrNil("fileModifiedAt")
  )
  row.uploadedAt = p.timeOrNil("createdAt")
  row.localDateTime = p.timeOrNil("localDateTime")
  row.deletedAt = p.timeOrNil("deletedAt")
  row.width = p.intOrNil("width").map(Int.init)
  row.height = p.intOrNil("height").map(Int.init)
  row.durationMs = durationMs
  row.isFavorite = p.bool("isFavorite")
  row.isEdited = p.bool("isEdited")
  row.livePhotoVideoId = p.idOrNil("livePhotoVideoId")
  row.stackId = p.idOrNil("stackId")
  row.libraryId = p.idOrNil("libraryId")
  row.thumbHash = p.bytesOrNil("thumbhash")
  return .asset(row)
}

private func exif(_ p: Payload) throws -> Change {
  let values: [(any Bindable)?] = [
    try p.id("assetId"), p.textOrNil("city"), p.textOrNil("state"), p.textOrNil("country"), p.timeOrNil("dateTimeOriginal"),
    p.textOrNil("description"), p.intOrNil("exifImageHeight"), p.intOrNil("exifImageWidth"), p.textOrNil("exposureTime"),
    p.realOrNil("fNumber"), p.intOrNil("fileSizeInByte"), p.realOrNil("focalLength"), p.realOrNil("latitude"),
    p.realOrNil("longitude"), p.intOrNil("iso"), p.textOrNil("make"), p.textOrNil("model"), p.textOrNil("lensModel"),
    p.textOrNil("orientation"), p.textOrNil("timeZone"), p.intOrNil("rating"), p.textOrNil("projectionType"),
  ]
  return .write { tx, _ in try tx.upsertExif(values) }
}

/// An action this version does not know, such as a trim of a Gallery before 5.8, is nothing it could show or undo.
private func edit(_ p: Payload) throws -> Change {
  guard let row = try editRow(p) else { return .none }
  return .write { tx, _ in try tx.upsert(.assetEdit, row) }
}

private func editRow(_ p: Payload) throws -> [(any Bindable)?]? {
  let id = try p.id("id")
  let asset = try p.id("assetId")
  let action = p.text("action")
  guard ["crop", "rotate", "mirror"].contains(action) else { return nil }
  return [id, asset, action, p.jsonText("parameters"), p.int("sequence")]
}

/// All edits of `asset`, as an event brings them.
func edits(_ asset: RemoteId, _ edits: [Payload]) throws -> Change {
  let rows = try edits.compactMap(editRow)
  return .write { tx, _ in try tx.replaceEdits(asset, rows) }
}

/// Where the app keeps the iCloud id of a photo. What other apps keep is theirs.
private func metadata(_ p: Payload) throws -> Change {
  let asset = try p.id("assetId")
  guard p.text("key") == mobileMetadata, let value = p.objectOrNil("value").map({ Payload($0) }) else { return .none }
  return put(
    .remoteAssetCloudId, asset, value.textOrNil("iCloudId"), value.timeOrNil("createdAt"), value.timeOrNil("adjustmentTime"),
    value.realOrNil("latitude"), value.realOrNil("longitude")
  )
}

private func metadataGone(_ p: Payload) throws -> Change {
  let asset = try p.id("assetId")
  return p.text("key") == mobileMetadata ? deletion(.remoteAssetCloudId, asset) : .none
}

private func ocr(_ p: Payload) throws -> Change {
  try put(
    .assetOcr, p.id("id"), p.id("assetId"), p.real("x1"), p.real("y1"), p.real("x2"), p.real("y2"), p.real("x3"), p.real("y3"),
    p.real("x4"), p.real("y4"), p.real("boxScore"), p.real("textScore"), p.text("text"), p.bool("isVisible", true)
  )
}

private func order(_ p: Payload) -> String { p.text("order") == "asc" ? "asc" : "desc" }

/// The first version names the owner here, the second among the album's users. Only the third says whether it is pinned.
private func album(_ p: Payload) throws -> Change {
  let id = try p.id("id")
  let owner = p.idOrNil("ownerId")
  let values: [(any Bindable)?] = [
    id, p.text("name"), p.text("description"), p.time("createdAt"), p.time("updatedAt"), p.idOrNil("thumbnailAssetId"),
    p.bool("isActivityEnabled", true), p.bool("isPinned", false), order(p),
  ]
  return .write { tx, _ in
    try tx.upsert(.remoteAlbum, values)
    if let owner { try tx.upsert(.remoteAlbumUser, id, owner, "owner") }
  }
}

private func memory(_ p: Payload) throws -> Change {
  let type = switch p.text("type") {
  case "on_this_day": "onThisDay"
  case "birthday": "birthday"
  case "rule": "rule"
  default: "unknown"
  }
  return try put(
    .memory, p.id("id"), p.time("createdAt"), p.timeOrNil("deletedAt"), p.id("ownerId"), type, p.jsonText("data"),
    p.bool("isSaved"), p.time("memoryAt"), p.timeOrNil("seenAt"), p.timeOrNil("showAt"), p.timeOrNil("hideAt")
  )
}

private func person(_ p: Payload) throws -> Change {
  try put(
    .person, p.id("id"), p.time("createdAt"), p.time("updatedAt"), p.id("ownerId"), p.text("name"), p.idOrNil("faceAssetId"),
    p.bool("isFavorite"), p.bool("isHidden"), p.textOrNil("color"), p.timeOrNil("birthDate")
  )
}

private func face(_ p: Payload) throws -> Change {
  try put(
    .assetFace, p.id("id"), p.id("assetId"), p.idOrNil("personId"), p.int("imageWidth"), p.int("imageHeight"),
    p.int("boundingBoxX1"), p.int("boundingBoxY1"), p.int("boundingBoxX2"), p.int("boundingBoxY2"), p.text("sourceType"),
    p.bool("isVisible", true), p.timeOrNil("deletedAt")
  )
}

/// A kind this version does not know is a person: it shows in the list as people do.
private func spacePerson(_ p: Payload) throws -> Change {
  try put(
    .sharedSpacePerson, p.id("id"), p.id("spaceId"), p.text("name"), p.timeOrNil("birthDate"), p.bool("isHidden"),
    p.text("type") == "pet" ? "pet" : "person", p.idOrNil("identityId"), p.idOrNil("representativeFaceId"), p.int("faceCount"),
    p.int("assetCount"), p.time("createdAt"), p.time("updatedAt")
  )
}

private func space(_ p: Payload) throws -> Change {
  try put(
    .sharedSpace, p.id("id"), p.text("name"), p.textOrNil("description"), p.textOrNil("color"), p.id("createdById"),
    p.idOrNil("thumbnailAssetId"), p.intOrNil("thumbnailCropY"), p.bool("faceRecognitionEnabled", true),
    p.bool("petsEnabled", true), p.timeOrNil("lastActivityAt"), p.time("createdAt"), p.time("updatedAt")
  )
}

private func libraryGone(_ p: Payload) throws -> Change {
  let id = try p.id("libraryId")
  return .write { tx, viewer in try tx.deleteLibrary(id, viewer: viewer.id) }
}

/// The only one there is so far; another would have to be refused, or its rows would stay beside the new ones.
private func pendingReset(_ p: Payload) throws -> Change {
  guard p.text("type") == "AssetOcrV1" else { throw Undecodable(why: "a reset of \(p.text("type"))") }
  return .write { tx, _ in try tx.clearOcr() }
}
