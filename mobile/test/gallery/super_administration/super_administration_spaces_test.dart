import 'package:flutter/material.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:hooks_riverpod/hooks_riverpod.dart';
import 'package:immich_mobile/domain/models/space_album.model.dart';
import 'package:immich_mobile/domain/utils/background_sync.dart';
import 'package:immich_mobile/gallery/super_administration/super_administration.providers.dart';
import 'package:immich_mobile/gallery/super_administration/super_administration.repository.dart';
import 'package:immich_mobile/gallery/super_administration/super_administration_spaces.page.dart';
import 'package:immich_mobile/infrastructure/repositories/space_album.repository.dart';
import 'package:immich_mobile/presentation/widgets/spaces/space_detail_kebab.widget.dart';
import 'package:immich_mobile/providers/api.provider.dart';
import 'package:immich_mobile/providers/background_sync.provider.dart';
import 'package:immich_mobile/providers/infrastructure/space_album.provider.dart';
import 'package:immich_mobile/providers/infrastructure/space_album_actions.dart';
import 'package:immich_mobile/repositories/album_api_repository.dart';
import 'package:immich_mobile/repositories/shared_space_api.repository.dart';
import 'package:immich_mobile/services/api.service.dart';
import 'package:mocktail/mocktail.dart';
import 'package:openapi/api.dart';

import '../../widget_tester_extensions.dart';

class _MockApiService extends Mock implements ApiService {}

class _MockSharedSpacesApi extends Mock implements SharedSpacesApi {}

class _MockSpaceAlbumRepository extends Mock implements SpaceAlbumRepository {}

class _MockSharedSpaceApiRepository extends Mock implements SharedSpaceApiRepository {}

class _MockAlbumApiRepository extends Mock implements AlbumApiRepository {}

class _MockBackgroundSyncManager extends Mock implements BackgroundSyncManager {}

final _linkedAt = DateTime.utc(2026, 11, 1);

SharedSpaceLinkedAlbumDto _albumDto(String id, String name) => SharedSpaceLinkedAlbumDto(
  id: id,
  albumName: name,
  addedById: 'bob',
  albumThumbnailAssetId: 'thumb-$id',
  assetCount: 4,
  createdAt: _linkedAt,
  description: '',
  folderId: null,
  hasSharedLink: false,
  hiddenFromMyTimeline: false,
  isActivityEnabled: true,
  isPinned: false,
  linkedAt: _linkedAt,
  ownerId: 'bob',
  shared: false,
  showInTimeline: true,
  updatedAt: _linkedAt,
  startDate: Optional.present(DateTime.utc(2024, 5, 3, 22, 15)),
);

void main() {
  group('Space albums of a Space the super-administrator is not a member of', () {
    late _MockSharedSpacesApi spacesApi;
    late _MockSpaceAlbumRepository localAlbums;

    ProviderContainer container({required bool readFromServer}) {
      final apiService = _MockApiService();
      when(() => apiService.sharedSpacesApi).thenReturn(spacesApi);
      final c = ProviderContainer(
        overrides: [
          apiServiceProvider.overrideWithValue(apiService),
          spaceAlbumRepositoryProvider.overrideWithValue(localAlbums),
          spaceReadFromServerProvider.overrideWith((ref, spaceId) => readFromServer),
        ],
      );
      addTearDown(c.dispose);
      return c;
    }

    setUp(() {
      spacesApi = _MockSharedSpacesApi();
      localAlbums = _MockSpaceAlbumRepository();
      when(
        () => spacesApi.getSharedSpaceAlbums('garden'),
      ).thenAnswer((_) async => [_albumDto('b', 'Roses'), _albumDto('a', 'Bulbs')]);
      when(() => spacesApi.getSharedSpaceAlbumFolders('garden')).thenAnswer(
        (_) async => [
          SharedSpaceAlbumFolderDto(
            id: 'f1',
            name: 'Spring',
            parentId: null,
            spaceId: 'garden',
            createdAt: _linkedAt,
            updatedAt: _linkedAt,
            createdById: 'bob',
          ),
        ],
      );
      when(() => localAlbums.watchLinkedAlbums(any())).thenAnswer((_) => Stream.value(const <SpaceAlbum>[]));
      when(() => localAlbums.watchFolders(any())).thenAnswer((_) => const Stream.empty());
    });

    test('come from the server, ordered by name like the local list', () async {
      final c = container(readFromServer: true);

      final albums = await c.read(spaceAlbumsProvider('garden').future);
      final folders = await c.read(spaceAlbumFoldersProvider('garden').future);

      expect(
        [for (final a in albums) (a.id, a.name, a.assetCount, a.showInTimeline)],
        [('a', 'Bulbs', 4, true), ('b', 'Roses', 4, true)],
      );
      expect(albums.first.startDate, DateTime.utc(2024, 5, 3));
      expect(albums.first.description, isNull);
      expect([for (final f in folders) (f.id, f.name, f.parentId)], [('f1', 'Spring', null)]);
      verifyNever(() => localAlbums.watchLinkedAlbums(any()));
    });

    test('a member reads the synced local list and never asks the server', () async {
      final c = container(readFromServer: false);

      expect(await c.read(spaceAlbumsProvider('garden').future), isEmpty);
      verify(() => localAlbums.watchLinkedAlbums('garden')).called(1);
      verifyNever(() => spacesApi.getSharedSpaceAlbums(any()));
    });
  });

  group('SpaceAlbumActions after a change', () {
    late _MockSharedSpaceApiRepository repo;
    late _MockBackgroundSyncManager sync;
    late _MockSharedSpacesApi spacesApi;

    ProviderContainer container({required bool readFromServer}) {
      final apiService = _MockApiService();
      when(() => apiService.sharedSpacesApi).thenReturn(spacesApi);
      final c = ProviderContainer(
        overrides: [
          apiServiceProvider.overrideWithValue(apiService),
          sharedSpaceApiRepositoryProvider.overrideWithValue(repo),
          albumApiRepositoryProvider.overrideWithValue(_MockAlbumApiRepository()),
          backgroundSyncProvider.overrideWithValue(sync),
          spaceReadFromServerProvider.overrideWith((ref, spaceId) => readFromServer),
        ],
      );
      addTearDown(c.dispose);
      return c;
    }

    setUp(() {
      repo = _MockSharedSpaceApiRepository();
      sync = _MockBackgroundSyncManager();
      spacesApi = _MockSharedSpacesApi();
      when(() => repo.unlinkAlbum(any(), any())).thenAnswer((_) async {});
      when(() => sync.syncRemote()).thenAnswer((_) async => true);
      when(() => spacesApi.getSharedSpaceAlbums(any())).thenAnswer((_) async => [_albumDto('a', 'Bulbs')]);
    });

    test('re-reads the albums of a Space read from the server', () async {
      final c = container(readFromServer: true);
      final sub = c.listen(spaceAlbumsProvider('garden'), (_, _) {});
      addTearDown(sub.close);
      await c.read(spaceAlbumsProvider('garden').future);
      verify(() => spacesApi.getSharedSpaceAlbums('garden')).called(1);

      await c.read(spaceAlbumActionsProvider).unlink('garden', 'a');
      await c.read(spaceAlbumsProvider('garden').future);

      verify(() => spacesApi.getSharedSpaceAlbums('garden')).called(1);
      verify(() => sync.syncRemote()).called(1);
    });
  });

  group('SpaceDetailKebab', () {
    testWidgets('offers no "show in my timeline" to a super-administrator who is not a member', (tester) async {
      await tester.pumpConsumerWidget(
        SpaceDetailKebab(
          canEdit: true,
          canDelete: true,
          showInTimeline: false,
          showTimelineToggle: false,
          timelineBusy: false,
          showPeople: true,
          onToggleTimeline: () {},
          onPeople: () {},
          onMembers: () {},
          onEdit: () {},
          onDelete: () {},
        ),
      );
      await tester.tap(find.byKey(const Key('space-detail-kebab')));
      await tester.pumpAndSettle();

      expect(find.byKey(const Key('space-detail-kebab-timeline')), findsNothing);
      expect(find.text('Members'), findsOneWidget);
      expect(find.text('Edit Space'), findsOneWidget);
      expect(find.text('Delete Space'), findsOneWidget);
    });
  });

  group('All Spaces', () {
    const spaces = [
      SuperAdministrationSpace(id: 'garden', name: 'Garden club', ownerName: 'Bob', memberCount: 2, isMember: false),
      SuperAdministrationSpace(id: 'family', name: 'Family', ownerName: 'Alice', memberCount: 3, isMember: true),
    ];

    testWidgets('the button is hidden from everyone without the role', (tester) async {
      await tester.pumpConsumerWidget(
        const SuperAdministrationSpacesButton(),
        overrides: [superAdministratorProvider.overrideWith((ref) async => false)],
      );

      expect(find.byKey(const Key('super-administration-spaces-button')), findsNothing);
    });

    testWidgets('a super-administrator opens every Space, members and not', (tester) async {
      await tester.pumpConsumerWidget(
        const SuperAdministrationSpacesButton(),
        overrides: [
          superAdministratorProvider.overrideWith((ref) async => true),
          superAdministrationSpacesProvider.overrideWith((ref) async => spaces),
        ],
      );

      await tester.tap(find.byKey(const Key('super-administration-spaces-button')));
      await tester.pumpAndSettle();

      expect(find.text('All Spaces'), findsOneWidget);
      expect(find.text('Garden club'), findsOneWidget);
      expect(find.text('Owner: Bob · 2 members'), findsOneWidget);
      expect(find.text('Family'), findsOneWidget);
      expect(find.text("You're a member"), findsOneWidget);
    });
  });
}
