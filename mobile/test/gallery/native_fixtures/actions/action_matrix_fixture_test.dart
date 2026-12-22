// Exporter for gallery-android/fixtures/actions/appendix-b.json: the action matrix (which actions each surface offers),
// exported from the real bottom sheets. Each surface's sheet is pumped with a selection and the actions that render are
// read back, so the fixture is what the Dart app offers, not what a table says it should.
import 'package:drift/drift.dart' hide isNull;
import 'package:drift/native.dart';
import 'package:flutter/material.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:immich_mobile/data/db/main/database.dart';
import 'package:immich_mobile/data/store.dart' as data;
import 'package:immich_mobile/domain/models/album/album.model.dart';
import 'package:immich_mobile/domain/models/asset/base_asset.model.dart';
import 'package:immich_mobile/domain/models/config/app_config.dart';
import 'package:immich_mobile/domain/models/store.model.dart';
import 'package:immich_mobile/domain/models/user.model.dart';
import 'package:immich_mobile/domain/services/store.service.dart';
import 'package:immich_mobile/domain/services/timeline.service.dart';
import 'package:immich_mobile/domain/services/user.service.dart';
import 'package:immich_mobile/entities/store.entity.dart';
import 'package:immich_mobile/gallery/remove_from_spaces.action.dart';
import 'package:immich_mobile/gallery/space_remove.provider.dart';
import 'package:immich_mobile/infrastructure/repositories/settings.repository.dart';
import 'package:immich_mobile/infrastructure/repositories/store.repository.dart';
import 'package:immich_mobile/models/albums/album_search.model.dart';
import 'package:immich_mobile/presentation/actions/action.widget.dart';
import 'package:immich_mobile/presentation/actions/archive.action.dart';
import 'package:immich_mobile/presentation/actions/asset_debug.action.dart';
import 'package:immich_mobile/presentation/actions/delete.action.dart';
import 'package:immich_mobile/presentation/actions/delete_from_space.action.dart';
import 'package:immich_mobile/presentation/actions/download.action.dart';
import 'package:immich_mobile/presentation/actions/edit_datetime.action.dart';
import 'package:immich_mobile/presentation/actions/edit_location.action.dart';
import 'package:immich_mobile/presentation/actions/favorite.action.dart';
import 'package:immich_mobile/presentation/actions/lock.action.dart';
import 'package:immich_mobile/presentation/actions/remove_from_album.action.dart';
import 'package:immich_mobile/presentation/actions/remove_from_space.action.dart';
import 'package:immich_mobile/presentation/actions/restore.action.dart';
import 'package:immich_mobile/presentation/actions/set_album_cover.action.dart';
import 'package:immich_mobile/presentation/actions/share.action.dart';
import 'package:immich_mobile/presentation/actions/share_link.action.dart';
import 'package:immich_mobile/presentation/actions/stack.action.dart';
import 'package:immich_mobile/presentation/actions/tag.action.dart';
import 'package:immich_mobile/presentation/actions/upload.action.dart';
import 'package:immich_mobile/presentation/widgets/action_buttons/remove_from_album_action_button.widget.dart';
import 'package:immich_mobile/presentation/widgets/bottom_sheet/archive_bottom_sheet.widget.dart';
import 'package:immich_mobile/presentation/widgets/bottom_sheet/base_bottom_sheet.widget.dart';
import 'package:immich_mobile/presentation/widgets/bottom_sheet/favorite_bottom_sheet.widget.dart';
import 'package:immich_mobile/presentation/widgets/bottom_sheet/general_bottom_sheet.widget.dart';
import 'package:immich_mobile/presentation/widgets/bottom_sheet/local_album_bottom_sheet.widget.dart';
import 'package:immich_mobile/presentation/widgets/bottom_sheet/locked_folder_bottom_sheet.widget.dart';
import 'package:immich_mobile/presentation/widgets/bottom_sheet/partner_detail_bottom_sheet.widget.dart';
import 'package:immich_mobile/presentation/widgets/bottom_sheet/remote_album_bottom_sheet.widget.dart';
import 'package:immich_mobile/presentation/widgets/bottom_sheet/space_bottom_sheet.widget.dart';
import 'package:immich_mobile/presentation/widgets/bottom_sheet/trash_bottom_sheet.widget.dart';
import 'package:immich_mobile/presentation/widgets/collection/collection_picker.widget.dart';
import 'package:immich_mobile/presentation/widgets/spaces/space_album_bottom_sheet.widget.dart';
import 'package:immich_mobile/providers/infrastructure/album.provider.dart';
import 'package:immich_mobile/providers/infrastructure/remote_album.provider.dart';
import 'package:immich_mobile/providers/infrastructure/settings.provider.dart';
import 'package:immich_mobile/providers/infrastructure/timeline.provider.dart';
import 'package:immich_mobile/providers/routes.provider.dart';
import 'package:immich_mobile/providers/server_info.provider.dart';
import 'package:immich_mobile/providers/shared_space.provider.dart';
import 'package:immich_mobile/providers/timeline/multiselect.provider.dart';
import 'package:immich_mobile/providers/user.provider.dart';
import 'package:immich_mobile/services/server_info.service.dart';
import 'package:immich_ui/immich_ui.dart';
import 'package:mocktail/mocktail.dart';
import 'package:openapi/api.dart' hide AssetVisibility;

import '../../../widget_tester_extensions.dart';
import '../fixture_support.dart';

class _MockUserService extends Mock implements UserService {}

class _MockServerInfoService extends Mock implements ServerInfoService {}

class _StubCurrentUserNotifier extends CurrentUserProvider {
  _StubCurrentUserNotifier(super.service, UserDto? user) {
    state = user;
  }
}

class _StubRemoteAlbumNotifier extends RemoteAlbumNotifier {
  @override
  RemoteAlbumState build() => const RemoteAlbumState(albums: []);

  @override
  Future<void> refresh() async {}

  @override
  List<RemoteAlbum> searchAlbums(
    List<RemoteAlbum> albums,
    String query,
    String? userId, [
    QuickFilterMode filterMode = QuickFilterMode.all,
  ]) => albums;
}

const _me = 'me';
const _someoneElse = 'someone-else';
const String _deleteFromSpace = 'deleteFromSpace';

/// The kinds of asset a selection is made of. Each is one deterministic asset.
final _archetypes = <String, BaseAsset>{
  'own': _remote('own'),
  'own_merged': _remote('own_merged', localId: 'local-own_merged'),
  'own_archived': _remote('own_archived', visibility: AssetVisibility.archive),
  'own_locked': _remote('own_locked', visibility: AssetVisibility.locked),
  'own_trashed': _remote('own_trashed', deletedAt: DateTime.utc(2026, 1, 2)),
  'own_favorite': _remote('own_favorite', isFavorite: true),
  'own_stacked': _remote('own_stacked', stackId: 'stack-1'),
  'other': _remote('other', ownerId: _someoneElse),
  'local': LocalAsset(
    id: 'local-only',
    name: 'local-only',
    type: AssetType.image,
    createdAt: DateTime.utc(2026, 1, 1),
    updatedAt: DateTime.utc(2026, 1, 1),
    playbackStyle: AssetPlaybackStyle.image,
    isEdited: false,
  ),
};

RemoteAsset _remote(
  String id, {
  String ownerId = _me,
  String? localId,
  AssetVisibility visibility = AssetVisibility.timeline,
  DateTime? deletedAt,
  bool isFavorite = false,
  String? stackId,
}) => RemoteAsset(
  id: id,
  name: id,
  ownerId: ownerId,
  checksum: 'checksum-$id',
  type: AssetType.image,
  createdAt: DateTime.utc(2026, 1, 1),
  updatedAt: DateTime.utc(2026, 1, 1),
  localId: localId,
  visibility: visibility,
  deletedAt: deletedAt,
  isFavorite: isFavorite,
  stackId: stackId,
  isEdited: false,
);

/// Every selection: each archetype alone, then each unordered pair of different archetypes in archetype order.
List<List<String>> _selections() {
  final names = _archetypes.keys.toList();
  return [
    // Nothing selected: the sheet is still mounted while the selection is cleared.
    <String>[],
    for (final n in names) [n],
    for (var i = 0; i < names.length; i++)
      for (var j = i + 1; j < names.length; j++) [names[i], names[j]],
  ];
}

class _Surface {
  const _Surface(this.id, this.spec, this.sheet, {this.locked = false});
  final String id;

  /// The row of the action matrix this sheet is the Flutter implementation of.
  final String spec;
  final Widget Function() sheet;
  final bool locked;
}

final _surfaces = <_Surface>[
  _Surface('photos', 'Photos, person, place, map', () => const GeneralBottomSheet(minChildSize: 0.23)),
  _Surface('favorites', 'Favorites', () => const FavoriteBottomSheet()),
  _Surface('archive', 'Archive', () => const ArchiveBottomSheet()),
  _Surface('album_owner', 'Album, owner', () => RemoteAlbumBottomSheet(album: _album(_me))),
  _Surface('album_not_owner', 'Album, not owner', () => RemoteAlbumBottomSheet(album: _album(_someoneElse))),
  _Surface(
    'space_owner',
    'Space',
    () => const SpaceBottomSheet(spaceId: 'space-1', currentUserRole: SharedSpaceRole.owner),
  ),
  _Surface(
    'space_editor',
    'Space',
    () => const SpaceBottomSheet(spaceId: 'space-1', currentUserRole: SharedSpaceRole.editor),
  ),
  _Surface(
    'space_viewer',
    'Space',
    () => const SpaceBottomSheet(spaceId: 'space-1', currentUserRole: SharedSpaceRole.viewer),
  ),
  _Surface('space_album_editor', 'Space album', () => const SpaceAlbumBottomSheet(canEdit: true, albumId: 'album-1')),
  _Surface('space_album_viewer', 'Space album', () => const SpaceAlbumBottomSheet(canEdit: false, albumId: 'album-1')),
  _Surface('partner', 'Partner', () => const PartnerDetailBottomSheet()),
  _Surface('device_album', 'Device album', () => const LocalAlbumBottomSheet()),
  _Surface('trash', 'Trash', () => const TrashBottomBar()),
  _Surface('locked', 'Locked', () => const LockedFolderBottomSheet(), locked: true),
];

RemoteAlbum _album(String ownerId) => RemoteAlbum(
  id: 'album-1',
  name: 'Album',
  ownerId: ownerId,
  description: '',
  createdAt: DateTime.utc(2026, 1, 1),
  updatedAt: DateTime.utc(2026, 1, 1),
  isActivityEnabled: false,
  order: AlbumAssetOrder.desc,
  assetCount: 0,
  ownerName: 'owner',
  isShared: false,
  isPinned: false,
);

/// The action matrix's letter of each action, or null for actions the matrix does not letter.
const _letters = <Type, String>{
  ShareAction: 'S',
  ShareLinkAction: 'L',
  DownloadAction: 'D',
  DeleteAction: 'X',
  FavoriteAction: 'F',
  ArchiveAction: 'A',
  TagAction: 'T',
  EditDateTimeAction: 'E',
  EditLocationAction: 'E',
  LockAction: 'K',
  StackAction: 'G',
  CleanupLocalAction: 'C',
  UploadAction: 'U',
};

const _names = <Type, String>{
  ShareAction: 'share',
  ShareLinkAction: 'shareLink',
  DownloadAction: 'download',
  DeleteAction: 'delete',
  FavoriteAction: 'favorite',
  ArchiveAction: 'archive',
  TagAction: 'tag',
  EditDateTimeAction: 'editDateTime',
  EditLocationAction: 'editLocation',
  LockAction: 'lock',
  StackAction: 'stack',
  CleanupLocalAction: 'removeDeviceCopy',
  UploadAction: 'upload',
  AssetDebugAction: 'troubleshoot',
  RemoveFromSpacesAction: 'removeFromSpaces',
  RemoveFromSpaceAction: 'removeFromSpace',
  DeleteFromSpaceAction: _deleteFromSpace,
  RemoveFromAlbumAction: 'removeFromAlbum',
  SetAlbumCoverAction: 'setAlbumCover',
  RestoreAction: 'restore',
};

/// Actions a sheet adds without asking the selection.
const _alwaysOffered = <String, Set<String>>{
  'space_album_editor': {'removeFromAlbum'},
};

void main() {
  final user = UserDto(
    id: _me,
    email: 'me@example.com',
    name: 'Me',
    isAdmin: false,
    updatedAt: DateTime.utc(2026),
    profileChangedAt: DateTime.utc(2026),
    avatarColor: AvatarColor.primary,
  );
  late Drift db;

  setUpAll(() async {
    db = Drift(DatabaseConnection(NativeDatabase.memory(), closeStreamsSynchronously: true));
    await StoreService.init(storeRepository: StoreRepository(db), listenUpdates: false);
    await SettingsRepository.ensureInitialized(db);
  });

  tearDownAll(() async => db.close());

  Future<Map<String, Object?>> offered(
    WidgetTester tester,
    _Surface surface,
    List<String> selection, {
    bool troubleshoot = false,
    TimelineOrigin? origin,
    int? spaces,
  }) async {
    await Store.put(StoreKey.advancedTroubleshooting, troubleshoot);
    final userService = _MockUserService();
    when(() => userService.tryGetMyUser()).thenReturn(user);
    when(() => userService.watchMyUser()).thenAnswer((_) => const Stream.empty());
    // A fresh ProviderScope per row: reusing the element would keep the first row's overrides.
    await tester.pumpWidget(const SizedBox.shrink());
    await tester.pumpConsumerWidget(
      Scaffold(body: surface.sheet()),
      overrides: [
        currentUserProvider.overrideWith((ref) => _StubCurrentUserNotifier(userService, user)),
        remoteAlbumProvider.overrideWith(() => _StubRemoteAlbumNotifier()),
        appConfigProvider.overrideWithValue(const AppConfig()),
        sharedSpacesProvider.overrideWith((ref) async => const []),
        serverInfoProvider.overrideWith((ref) => ServerInfoNotifier(_MockServerInfoService())),
        inLockedViewProvider.overrideWithValue(surface.locked),
        if (spaces != null)
          removableSpacesProvider.overrideWith(
            (ref) => [
              for (var i = 1; i <= spaces; i++)
                (
                  id: 'space-$i',
                  name: 'Space $i',
                  color: null,
                  assetIds: [for (final n in selection) _archetypes[n]!.remoteId!],
                ),
            ],
          ),
        if (origin != null)
          timelineServiceProvider.overrideWithValue(
            TimelineService((
              assetSource: (_, _) async => const [],
              bucketSource: () => Stream.value(const []),
              origin: origin,
            )),
          ),
        data.Store.db.overrideWithValue(db),
        data.Store.userMetadata.preferences().overrideWith((ref) => Stream.value(const .new(tagsEnabled: true))),
        multiSelectProvider.overrideWith(
          () => MultiSelectNotifier(
            MultiSelectState(
              selectedAssets: {for (final name in selection) _archetypes[name]!},
              lockedSelectionAssets: const {},
            ),
          ),
        ),
      ],
    );
    await tester.pump();
    final visible = <String>[];
    for (final element in find.byType(ActionColumnButton).evaluate()) {
      final button = element.widget as ActionColumnButton;
      final rendered = find.descendant(of: find.byWidget(button), matching: find.byType(ImmichColumnButton));
      if (rendered.evaluate().isEmpty) {
        continue;
      }
      visible.add(_names[button.action.runtimeType] ?? button.action.runtimeType.toString());
    }
    // This one is a plain button the sheet adds without asking the selection.
    if (find.byType(RemoveFromAlbumActionButton).evaluate().isNotEmpty) {
      visible.add('removeFromAlbum');
    }
    final letters = {
      for (final name in visible)
        if (_letters.entries.where((e) => _names[e.key] == name).firstOrNull case final entry?) entry.value,
    }.toList()..sort();
    // The picker sliver is built lazily, so read the sheet's own list instead of looking for the rendered widget.
    final picker = find
        .byType(BaseBottomSheet)
        .evaluate()
        .any((e) => (e.widget as BaseBottomSheet).slivers?.any((w) => w is CollectionPicker) ?? false);
    return {'offers': visible, 'letters': letters.join(), 'picker': picker};
  }

  testWidgets('a Contributor can trash an asset owned by another Space member', (tester) async {
    final _Surface contributor = _Surface(
      'space_contributor',
      'Space',
      () => const SpaceBottomSheet(spaceId: 'space-1', currentUserRole: SharedSpaceRole.contributor),
    );
    final Map<String, Object?> remoteSelection = await offered(tester, contributor, ['other', 'local']);
    expect(remoteSelection['offers'], containsAllInOrder(['removeFromSpace', _deleteFromSpace]));

    final Map<String, Object?> localSelection = await offered(tester, contributor, ['local']);
    expect(localSelection['offers'], isNot(contains(_deleteFromSpace)));
  });

  testWidgets('the committed action matrix equals what the real sheets offer', (tester) async {
    final rows = <Map<String, Object?>>[];
    for (final surface in _surfaces) {
      for (final selection in _selections()) {
        rows.add({
          'surface': surface.id,
          'env': <String, Object?>{},
          'selection': selection,
          ...await offered(tester, surface, selection),
        });
      }
    }
    // Troubleshoot is a setting and shows for exactly one selected asset: every single archetype and three pairs.
    final troubleshootSelections = [
      for (final n in _archetypes.keys) [n],
      ['own', 'other'],
      ['own', 'local'],
      ['own_merged', 'own'],
    ];
    for (final surface in _surfaces) {
      for (final selection in troubleshootSelections) {
        rows.add({
          'surface': surface.id,
          'env': {'troubleshoot': true},
          'selection': selection,
          ...await offered(tester, surface, selection, troubleshoot: true),
        });
      }
    }
    // Remove from spaces: Photos only, on the main timeline only, and only when the selection is in a space. Whether it is in
    // one comes from a query that is faked here, so the rows vary the answer: no space, one space, two spaces.
    final photos = _surfaces.firstWhere((s) => s.id == 'photos');
    for (final origin in [
      TimelineOrigin.main,
      TimelineOrigin.person,
      TimelineOrigin.place,
      TimelineOrigin.map,
      TimelineOrigin.search,
    ]) {
      for (final spaces in [0, 1, 2]) {
        for (final selection in [
          ['own'],
          ['other'],
          ['own', 'other'],
        ]) {
          rows.add({
            'surface': photos.id,
            'env': {'origin': origin.name, 'spaces': spaces},
            'selection': selection,
            ...await offered(tester, photos, selection, origin: origin, spaces: spaces),
          });
        }
      }
    }
    await Store.put(StoreKey.advancedTroubleshooting, false);
    // Can this fixture fail? Every action must be offered in some rows and withheld in others on each surface that ever
    // offers it, apart from the ones a sheet shows unconditionally (listed with the reason).
    final problems = <String>[];
    final everOffered = <String>{};
    for (final surface in _surfaces) {
      final mine = rows.where((r) => r['surface'] == surface.id).toList();
      final names = {for (final r in mine) ...(r['offers']! as List).cast<String>()};
      everOffered.addAll(names);
      for (final name in names) {
        final withheld = mine.any((r) => !(r['offers']! as List).contains(name));
        if (!withheld && !(_alwaysOffered[surface.id]?.contains(name) ?? false)) {
          problems.add('${surface.id}: $name is offered in every row');
        }
      }
      for (final name in _alwaysOffered[surface.id] ?? const <String>{}) {
        if (mine.any((r) => !(r['offers']! as List).contains(name))) {
          problems.add('${surface.id}: $name is listed as always offered but some row withholds it');
        }
      }
    }
    for (final name in _names.values) {
      if (!everOffered.contains(name)) {
        problems.add('$name is never offered on any surface');
      }
    }
    expect(problems, isEmpty, reason: problems.join('\n'));

    expectFixture('actions/appendix-b.json', {
      'format': fixtureFormat,
      'suite': 'actions',
      'source': 'mobile/lib/presentation/widgets/bottom_sheet/*.dart',
      'notes':
          'Exported from the real bottom sheets. `selection` lists archetypes from `archetypes`; `offers` are the action names that render, in sheet order. `env` is empty for the base rows; otherwise it names the setting (`troubleshoot`) or the timeline `origin` and the number of `spaces` the fake space query returns.',
      'surfaces': {for (final s in _surfaces) s.id: s.spec},
      'archetypes': {
        for (final e in _archetypes.entries)
          e.key: {
            'storage': e.value.storage.name,
            'owner': e.value is RemoteAsset ? ((e.value as RemoteAsset).ownerId == _me ? 'me' : 'other') : null,
            'visibility': e.value is RemoteAsset ? (e.value as RemoteAsset).visibility.name : null,
            'trashed': e.value is RemoteAsset ? (e.value as RemoteAsset).isTrashed : false,
            'favorite': e.value.isFavorite,
            'stacked': e.value is RemoteAsset ? (e.value as RemoteAsset).isStacked : false,
          },
      },
      'rows': rows,
    });
  });
}
