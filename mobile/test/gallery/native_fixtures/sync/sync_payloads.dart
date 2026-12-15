// Deterministic payloads for every SyncEntityType (the wire JSON of one stream line's `data`).
//
// Each entity type maps to a payload "kind" (the Dart DTO it decodes to); each kind has defaults describing one plausible
// row. Scenarios override fields by name. Nothing here is random: ids and dates are literals, so recording twice gives
// the same bytes.
import 'package:openapi/api.dart';

/// The space people sync types of gallery 1379. Only the native apps request and store them: the Flutter app that records
/// these fixtures never asks for them (`intentionallyUnhandled` in sync_stream_service_test.dart) and drops their lines as
/// unknown, so it cannot compute what they should leave behind. The recordings therefore leave them out, which is what the
/// native runners expect (iOS `SyncFixtureTests.theRecordingsHaveRowsForEveryTableThereIs`); the native apps test them in
/// their own suites (iOS `SyncHeldTests` and `SpacePeopleSyncTests`).
const nativeOnlyRequestTypes = {
  SyncRequestType.sharedSpacePeopleV1,
  SyncRequestType.sharedSpaceAssetFacesV1,
  SyncRequestType.sharedSpacePersonFacesV1,
  SyncRequestType.sharedSpacePersonAliasesV1,
  SyncRequestType.spacePersonFavoritesV1,
};

/// The entity types the [nativeOnlyRequestTypes] bring.
const nativeOnlyEntityTypes = {
  SyncEntityType.sharedSpacePersonV1,
  SyncEntityType.sharedSpacePersonBackfillV1,
  SyncEntityType.sharedSpacePersonDeleteV1,
  SyncEntityType.sharedSpaceAssetFaceCreateV1,
  SyncEntityType.sharedSpaceAssetFaceUpdateV1,
  SyncEntityType.sharedSpaceAssetFaceBackfillV1,
  SyncEntityType.sharedSpacePersonFaceV1,
  SyncEntityType.sharedSpacePersonFaceBackfillV1,
  SyncEntityType.sharedSpacePersonFaceDeleteV1,
  SyncEntityType.sharedSpacePersonAliasV1,
  SyncEntityType.sharedSpacePersonAliasDeleteV1,
  SyncEntityType.faceIdentityFavoriteV1,
  SyncEntityType.faceIdentityFavoriteDeleteV1,
  SyncEntityType.personIdentityV1,
  SyncEntityType.personIdentityDeleteV1,
};

/// The tables the [nativeOnlyEntityTypes] fill. Flutter has none of them, so the committed canonical schema carries them
/// for the native apps on top of what the Dart code exports.
const nativeOnlyTables = [
  'shared_space_person',
  'shared_space_person_face',
  'shared_space_person_alias',
  'face_identity_favorite',
  'person_identity',
];

/// Every entity type the Flutter app records: all of them but the [nativeOnlyEntityTypes].
final recordedEntityTypes = SyncEntityType.values.where((t) => !nativeOnlyEntityTypes.contains(t)).toList();

/// Every request type the Flutter app can be asked about: all of them but the [nativeOnlyRequestTypes].
final recordedRequestTypes = SyncRequestType.values.where((t) => !nativeOnlyRequestTypes.contains(t)).toList();

/// The DTO each entity type decodes to, by regular expression on the enum name. First match wins.
final _kindRules = <(RegExp, String)>[
  (RegExp(r'^sync(Ack|Reset|Complete)V1$'), 'empty'),
  (RegExp(r'^syncPendingResetV1$'), 'pendingReset'),
  (RegExp(r'^authUserV1$'), 'authUserV1'),
  (RegExp(r'^authUserV2$'), 'authUser'),
  (RegExp(r'^userV1$'), 'user'),
  (RegExp(r'^userDeleteV1$'), 'userDelete'),
  (RegExp(r'^partnerV1$'), 'partner'),
  (RegExp(r'^partnerDeleteV1$'), 'partnerDelete'),
  (RegExp(r'^(asset|partnerAsset)DeleteV1$'), 'assetDelete'),
  (RegExp(r'^libraryAssetDeleteV1$'), 'libraryAssetDelete'),
  (RegExp(r'^assetEditDeleteV1$'), 'assetEditDelete'),
  (RegExp(r'^assetMetadataDeleteV1$'), 'assetMetadataDelete'),
  (RegExp(r'^assetOcrDeleteV1$'), 'assetOcrDelete'),
  (RegExp(r'^assetFavoriteDeleteV1$'), 'assetFavoriteDelete'),
  (RegExp(r'^assetFaceDeleteV1$'), 'assetFaceDelete'),
  (RegExp(r'Exif(Create|Update|Backfill)?V1$'), 'exif'),
  (RegExp(r'^assetEditV1$'), 'assetEdit'),
  (RegExp(r'^assetMetadataV1$'), 'assetMetadata'),
  (RegExp(r'^assetOcrV1$'), 'assetOcr'),
  (RegExp(r'^assetFavoriteV1$'), 'assetFavorite'),
  (RegExp(r'^assetFaceV1$'), 'assetFaceV1'),
  (RegExp(r'^assetFaceV[23]$'), 'assetFaceV3'),
  (RegExp(r'^sharedSpaceAlbumAsset(Create|Update|Backfill)V1$'), 'assetV2'),
  (RegExp(r'^(asset|partnerAsset|albumAsset|sharedSpaceAsset|libraryAsset)(Create|Update|Backfill)?V1$'), 'assetV1'),
  (RegExp(r'^(asset|partnerAsset|albumAsset)(Create|Update|Backfill)?V2$'), 'assetV2'),
  (RegExp(r'^albumV1$'), 'albumV1'),
  (RegExp(r'^(album|sharedSpaceAlbum(Backfill)?)V[12]$'), 'albumV2'),
  (RegExp(r'^albumV3$'), 'albumV3'),
  (RegExp(r'^(album|sharedSpaceAlbum)DeleteV1$'), 'albumDelete'),
  (RegExp(r'^albumUserDeleteV1$'), 'albumUserDelete'),
  (RegExp(r'^albumUser(Backfill)?V1$'), 'albumUser'),
  (RegExp(r'^(album|sharedSpaceAlbum)ToAssetDeleteV1$'), 'albumToAssetDelete'),
  (RegExp(r'^(album|sharedSpaceAlbum)ToAsset(Backfill)?V1$'), 'albumToAsset'),
  (RegExp(r'^memoryV[12]$'), 'memory'),
  (RegExp(r'^memoryDeleteV1$'), 'memoryDelete'),
  (RegExp(r'^memoryToAssetV[12]$'), 'memoryAsset'),
  (RegExp(r'^memoryToAssetDeleteV1$'), 'memoryAssetDelete'),
  (RegExp(r'^(stack|partnerStack(Backfill)?|sharedSpaceStack(Backfill|AlbumBackfill|LibraryBackfill)?)V1$'), 'stack'),
  (RegExp(r'^(stack|partnerStack|sharedSpaceStack)DeleteV1$'), 'stackDelete'),
  (RegExp(r'^userMetadataV1$'), 'userMetadata'),
  (RegExp(r'^userMetadataDeleteV1$'), 'userMetadataDelete'),
  (RegExp(r'^personV1$'), 'person'),
  (RegExp(r'^personDeleteV1$'), 'personDelete'),
  (RegExp(r'^sharedSpaceV1$'), 'sharedSpace'),
  (RegExp(r'^sharedSpaceDeleteV1$'), 'sharedSpaceDelete'),
  (RegExp(r'^sharedSpaceMember(Backfill)?V1$'), 'sharedSpaceMember'),
  (RegExp(r'^sharedSpaceMemberDeleteV1$'), 'sharedSpaceMemberDelete'),
  (RegExp(r'^sharedSpaceToAsset(Backfill)?V1$'), 'sharedSpaceToAsset'),
  (RegExp(r'^sharedSpaceToAssetDeleteV1$'), 'sharedSpaceToAssetDelete'),
  (RegExp(r'^libraryV1$'), 'library'),
  (RegExp(r'^libraryDeleteV1$'), 'libraryDelete'),
  (RegExp(r'^sharedSpaceLibrary(Backfill)?V1$'), 'sharedSpaceLibrary'),
  (RegExp(r'^sharedSpaceLibraryDeleteV1$'), 'sharedSpaceLibraryDelete'),
  (RegExp(r'^sharedSpaceAlbumLink(Backfill)?V1$'), 'albumLink'),
  (RegExp(r'^sharedSpaceAlbumLinkDeleteV1$'), 'albumLinkDelete'),
  (RegExp(r'^sharedSpaceAlbumHidden(Backfill)?V1$'), 'albumHidden'),
  (RegExp(r'^sharedSpaceAlbumHiddenDeleteV1$'), 'albumHiddenDelete'),
  (RegExp(r'^sharedSpaceAlbumFolder(Backfill)?V1$'), 'albumFolder'),
  (RegExp(r'^sharedSpaceAlbumFolderDeleteV1$'), 'albumFolderDelete'),
];

/// The payload kind of [type], or null when no rule covers it (the exporter test fails on that).
String? kindOf(SyncEntityType type) {
  for (final (pattern, kind) in _kindRules) {
    if (pattern.hasMatch(type.name)) {
      return kind;
    }
  }
  return null;
}

/// A date-time distinct from every other `d(n)`: another day, hour, minute, second and millisecond. Every date field of every
/// payload below takes its own `n`, so swapping two of them can always be seen.
String d(int n) {
  final t = DateTime.utc(2026, 1, 1).add(
    Duration(
      days: n * 3 + 1,
      hours: (n * 7 + 5) % 24,
      minutes: (n * 13 + 11) % 60,
      seconds: (n * 17 + 3) % 60,
      milliseconds: (n * 113 + 29) % 1000,
    ),
  );
  return t.toIso8601String();
}

final _assetDefaults = <String, Object?>{
  'id': 'asset-1',
  'checksum': 'Y2hlY2tzdW0tYXNzZXQtMQ==',
  'originalFileName': 'Café ☕ 日本語 🌅 \u202eלא.jpg',
  'type': 'VIDEO',
  'visibility': 'archive',
  'ownerId': 'user-1',
  'isFavorite': true,
  'isEdited': false,
  // createdAt is when the asset was uploaded; the file dates are the camera's. localDateTime is the wall-clock time at the
  // place the photo was taken: here two hours after fileCreatedAt, across midnight.
  'createdAt': '2026-02-03T09:08:07.123Z',
  'deletedAt': '2026-05-06T21:22:23.456Z',
  'fileCreatedAt': '2026-03-14T23:30:15.482Z',
  'fileModifiedAt': '2026-03-16T04:05:06.789Z',
  'localDateTime': '2026-03-15T01:30:15.482Z',
  'duration': 12345,
  'height': 3024,
  'width': 4032,
  'libraryId': 'library-1',
  'livePhotoVideoId': 'asset-live',
  'stackId': 'stack-1',
  'thumbhash': 'dGh1bWJoYXNoMQ==',
};

final _albumDefaults = <String, Object?>{
  'id': 'album-1',
  'name': 'Wanderung durch die Sächsische Schweiz — Frühling 2026 (ganz lang: ${'x' * 60})',
  'description': 'Ωmega ✨',
  'isActivityEnabled': true,
  'order': 'asc',
  'thumbnailAssetId': 'asset-1',
  'createdAt': d(21),
  'updatedAt': d(22),
};

final _faceDefaults = <String, Object?>{
  'id': 'face-1',
  'assetId': 'asset-1',
  'personId': 'person-1',
  'imageWidth': 4032,
  'imageHeight': 3024,
  'boundingBoxX1': 12,
  'boundingBoxY1': 34,
  'boundingBoxX2': 567,
  'boundingBoxY2': 890,
  'sourceType': 'manual',
};

const kindDefaultsAuthUser = <String, Object?>{
  'id': 'user-1',
  'email': 'user.one+tag@example.com',
  'name': 'Ünï Çödé 用户 🙂',
  'isAdmin': true,
  'hasProfileImage': false,
  'deletedAt': null,
  'oauthId': 'oauth|123',
  'pinCode': r'$argon2id$v=19$m=1',
  'profileChangedAt': '2026-04-05T06:07:08.901Z',
  'quotaSizeInBytes': 5368709120,
  'quotaUsageInBytes': 1073741825,
  'storageLabel': 'label-ü',
  'avatarColor': 'amber',
};

/// Default `data` of each kind. A scenario overrides fields by name. Every field has its own value, so a field mapped to
/// the wrong column changes the exported tables (see `sync_mutation_test.dart`).
final Map<String, Map<String, Object?>> kindDefaults = {
  'empty': {},
  // A control line (immich-32812): resets one request type; the app handles only AssetOcrV1.
  'pendingReset': {'type': 'AssetOcrV1'},
  'authUser': kindDefaultsAuthUser,
  'authUserV1': {...kindDefaultsAuthUser, 'oauthId': 'oauth|v1'},
  'user': {
    'id': 'user-2',
    'email': 'user.two@example.org',
    'name': 'مستخدم اثنان',
    'hasProfileImage': true,
    'deletedAt': '2026-06-07T08:09:10.111Z',
    'profileChangedAt': '2026-04-06T07:08:09.222Z',
    'avatarColor': 'pink',
  },
  'userDelete': {'userId': 'user-2'},
  'partner': {'sharedById': 'user-2', 'sharedWithId': 'user-1', 'inTimeline': true},
  'partnerDelete': {'sharedById': 'user-2', 'sharedWithId': 'user-1'},
  'assetV1': {..._assetDefaults, 'duration': '0:00:12.345000'},
  'assetV2': _assetDefaults,
  'assetDelete': {'assetId': 'asset-1'},
  'libraryAssetDelete': {'assetId': 'asset-1'},
  'exif': {
    'assetId': 'asset-1',
    'city': 'Köln',
    'country': 'Deutschland',
    'state': 'Nordrhein-Westfalen',
    'dateTimeOriginal': '2026-03-14T23:30:15.000Z',
    'modifyDate': '2026-03-16T04:05:06.000Z',
    'description': 'Sonnenuntergang 🌇',
    'exifImageHeight': 3024,
    'exifImageWidth': 4032,
    'exposureTime': '1/250',
    'fNumber': 1.8,
    'fileSizeInByte': 5242881,
    'focalLength': 24.5,
    'fps': 29.97,
    'iso': 400,
    'latitude': -33.8688,
    'longitude': 151.2093,
    'lensModel': 'Lens 24-70mm f/2.8',
    'make': 'Acme',
    'model': 'Cam 1 Pro',
    'orientation': '6',
    'profileDescription': 'sRGB IEC61966-2.1',
    'projectionType': 'EQUIRECTANGULAR',
    'rating': 4,
    'timeZone': 'Europe/Berlin',
  },
  'assetEdit': {
    'id': 'edit-1',
    'assetId': 'asset-1',
    'action': 'rotate',
    'sequence': 3,
    'parameters': {'angle': 90},
  },
  'assetEditDelete': {'editId': 'edit-1'},
  'assetMetadata': {
    'assetId': 'asset-1',
    'key': 'mobile-app',
    'value': {
      'iCloudId': 'icloud-ü-1',
      'createdAt': '2026-01-02T03:04:05.678Z',
      'adjustmentTime': '2026-02-03T04:05:06.789Z',
      'latitude': '12.5',
      'longitude': '-45.25',
    },
  },
  'assetMetadataDelete': {'assetId': 'asset-1', 'key': 'mobile-app'},
  'assetOcr': {
    'id': 'ocr-1',
    'assetId': 'asset-1',
    'x1': 0.11,
    'y1': 0.12,
    'x2': 0.93,
    'y2': 0.14,
    'x3': 0.95,
    'y3': 0.26,
    'x4': 0.13,
    'y4': 0.28,
    'boxScore': 0.97,
    'textScore': 0.83,
    'text': 'Straße 12 — ЗАО «Ромашка»',
    'isVisible': false,
  },
  'assetOcrDelete': {'id': 'ocr-1', 'assetId': 'asset-1', 'deletedAt': d(30)},
  'assetFavorite': {'assetId': 'asset-1'},
  'assetFavoriteDelete': {'assetId': 'asset-1'},
  'albumV1': {..._albumDefaults, 'ownerId': 'user-1'},
  'albumV2': _albumDefaults,
  // AlbumV3 (immich-30893, album pinning) is V2 plus isPinned.
  'albumV3': {..._albumDefaults, 'isPinned': false},
  'albumDelete': {'albumId': 'album-1'},
  'albumUser': {'albumId': 'album-1', 'userId': 'user-2', 'role': 'viewer'},
  'albumUserDelete': {'albumId': 'album-1', 'userId': 'user-2'},
  'albumToAsset': {'albumId': 'album-1', 'assetId': 'asset-1'},
  'albumToAssetDelete': {'albumId': 'album-1', 'assetId': 'asset-1'},
  'memory': {
    'id': 'memory-1',
    'ownerId': 'user-1',
    'type': 'birthday',
    'data': {'year': 2019, 'title': 'Überraschung 🎂'},
    'isSaved': true,
    'memoryAt': d(40),
    'createdAt': d(41),
    'updatedAt': d(42),
    'deletedAt': d(43),
    'hideAt': d(44),
    'seenAt': d(45),
    'showAt': d(46),
  },
  'memoryDelete': {'memoryId': 'memory-1'},
  'memoryAsset': {'memoryId': 'memory-1', 'assetId': 'asset-1'},
  'memoryAssetDelete': {'memoryId': 'memory-1', 'assetId': 'asset-1'},
  'stack': {'id': 'stack-1', 'ownerId': 'user-1', 'primaryAssetId': 'asset-2', 'createdAt': d(50), 'updatedAt': d(51)},
  'stackDelete': {'stackId': 'stack-1'},
  'userMetadata': {
    'userId': 'user-1',
    'key': 'preferences',
    'value': {
      'albums': {'defaultAssetOrder': 'asc'},
      'tags': {'enabled': true},
    },
  },
  'userMetadataDelete': {'userId': 'user-1', 'key': 'preferences'},
  'person': {
    'id': 'person-1',
    'ownerId': 'user-1',
    'name': 'Zoë Ålesund 😀',
    'birthDate': '1990-07-21T00:00:00.000Z',
    'color': '#c0ffee',
    'faceAssetId': 'face-1',
    'isFavorite': true,
    'isHidden': false,
    'createdAt': d(60),
    'updatedAt': d(61),
  },
  'personDelete': {'personId': 'person-1'},
  'assetFaceV1': _faceDefaults,
  'assetFaceV3': {..._faceDefaults, 'deletedAt': d(70), 'isVisible': false},
  'assetFaceDelete': {'assetFaceId': 'face-1'},
  'sharedSpace': {
    'id': 'space-1',
    'name': 'Familie ❤️ Müller',
    'description': 'Fotos von allen',
    'color': 'amber',
    'createdById': 'user-1',
    'createdAt': d(80),
    'updatedAt': d(81),
    'lastActivityAt': d(82),
    'faceRecognitionEnabled': false,
    'petsEnabled': true,
    'thumbnailAssetId': 'asset-2',
    'thumbnailCropY': 37,
  },
  'sharedSpaceDelete': {'spaceId': 'space-1'},
  'sharedSpaceMember': {
    'spaceId': 'space-1',
    'userId': 'user-1',
    'role': 'viewer',
    'joinedAt': d(90),
    'showInTimeline': false,
  },
  'sharedSpaceMemberDelete': {'spaceId': 'space-1', 'userId': 'user-1'},
  'sharedSpaceToAsset': {'spaceId': 'space-1', 'assetId': 'asset-1'},
  'sharedSpaceToAssetDelete': {'spaceId': 'space-1', 'assetId': 'asset-1'},
  'library': {
    'id': 'library-1',
    'ownerId': 'user-2',
    'name': 'Bibliothek № 1',
    'createdAt': d(100),
    'updatedAt': d(101),
  },
  'libraryDelete': {'libraryId': 'library-1'},
  'sharedSpaceLibrary': {
    'spaceId': 'space-1',
    'libraryId': 'library-1',
    'addedById': 'user-2',
    'createdAt': d(110),
    'updatedAt': d(111),
  },
  'sharedSpaceLibraryDelete': {'spaceId': 'space-1', 'libraryId': 'library-1'},
  'albumLink': {
    'spaceId': 'space-1',
    'albumId': 'album-1',
    'addedById': 'user-2',
    'folderId': 'folder-1',
    'showInTimeline': false,
    'createdAt': d(120),
    'updatedAt': d(121),
  },
  'albumLinkDelete': {'spaceId': 'space-1', 'albumId': 'album-1'},
  'albumHidden': {'spaceId': 'space-1', 'albumId': 'album-1', 'userId': 'user-1'},
  'albumHiddenDelete': {'spaceId': 'space-1', 'albumId': 'album-1', 'userId': 'user-1'},
  'albumFolder': {
    'id': 'folder-1',
    'spaceId': 'space-1',
    'parentId': 'folder-0',
    'name': 'Reisen/2026 — 日本',
    'createdAt': d(130),
    'updatedAt': d(131),
  },
  'albumFolderDelete': {'folderId': 'folder-1'},
};

final _dateShape = RegExp(r'^\d{4}-\d\d-\d\dT');

/// A value that differs from [v] and still decodes: another enum member, a later date, a bigger number, a flipped flag, a
/// changed string. Used to build the Update line of an entity and to prove each field is stored.
const enumAlternatives = {
  'IMAGE': 'VIDEO',
  'VIDEO': 'IMAGE',
  'archive': 'timeline',
  'timeline': 'archive',
  'viewer': 'editor',
  'editor': 'viewer',
  'owner': 'editor',
  'asc': 'desc',
  'desc': 'asc',
  'crop': 'rotate',
  'rotate': 'mirror',
  'birthday': 'on_this_day',
  'on_this_day': 'birthday',
  'manual': 'machine-learning',
  'machine-learning': 'manual',
  'amber': 'blue',
  'pink': 'red',
};

Object? changedValue(String field, Object? v) {
  if (v is String && enumAlternatives.containsKey(v)) {
    return enumAlternatives[v];
  }
  if (field == 'duration' && v is String) {
    return '0:01:02.000000';
  }
  if (v is String && _dateShape.hasMatch(v)) {
    return DateTime.parse(
      v,
    ).add(const Duration(days: 1, hours: 2, minutes: 3, milliseconds: 7)).toUtc().toIso8601String();
  }
  if (v is String) {
    return '$v~';
  }
  if (v is int) {
    return v + 13;
  }
  if (v is double) {
    return v + 2.5;
  }
  if (v is bool) {
    return !v;
  }
  if (v is Map) {
    return {for (final e in v.entries) e.key: changedValue(e.key as String, e.value)};
  }
  return v;
}

final _identity = RegExp(r'^(id|key)$|Id$');

/// The Update of [type]'s default payload: every field that is not part of the entity's identity takes a new value.
Map<String, Object?> updatedPayload(SyncEntityType type) {
  final base = payloadFor(type);
  return {for (final e in base.entries) e.key: _identity.hasMatch(e.key) ? e.value : changedValue(e.key, e.value)};
}

/// The `data` object of a line of [type]: the kind's defaults with [overrides] on top.
Map<String, Object?> payloadFor(SyncEntityType type, [Map<String, Object?> overrides = const {}]) {
  final kind = kindOf(type);
  if (kind == null) {
    throw StateError('no payload kind for ${type.name}');
  }
  final base = kindDefaults[kind];
  if (base == null) {
    throw StateError('no defaults for kind $kind (${type.name})');
  }
  return {...base, ...overrides};
}
