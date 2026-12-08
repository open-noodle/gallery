import 'package:flutter_test/flutter_test.dart';
import 'package:hooks_riverpod/hooks_riverpod.dart';
import 'package:immich_mobile/gallery/search/search.providers.dart';
import 'package:immich_mobile/gallery/search/search_options.model.dart';
import 'package:immich_mobile/gallery/search/search_scope.dart';
import 'package:immich_mobile/gallery/search/search_state.model.dart';
import 'package:immich_mobile/gallery/search/search_ui.providers.dart';
import 'package:openapi/api.dart';

import 'search_test_utils.dart';

// The Shared favorites filter in search mode (specs/2026-12-05-shared-favorites-design.md, "Mobile"): offered on Photos
// and in a space, sent as `isFavorite` plus `withSharedFavorites` on every call search mode makes.

const _space = '33333333-3333-4333-8333-333333333333';
const _album = '22222222-2222-4222-8222-222222222222';

SearchAvailability _availability({required bool favorites, required bool shared}) => SearchAvailability(
  hasAssets: true,
  hasPeople: false,
  hasTags: false,
  hasPlaces: false,
  hasCameras: false,
  hasRatings: false,
  hasImages: true,
  hasVideos: false,
  hasFavorites: favorites,
  hasSharedFavorites: shared,
  hasAssetsInAlbum: false,
  hasAssetsNotInAlbum: true,
);

void main() {
  final now = DateTime(2026, 12, 8);
  SearchState state(SearchFavorites favorites, {bool archivedOnly = false}) => SearchState(
    filters: SearchFilters(
      favoritesOnly: favorites != SearchFavorites.all,
      sharedFavorites: favorites == SearchFavorites.shared,
      archivedOnly: archivedOnly,
    ),
  );
  SearchParams params(SearchScope scope, SearchState state) =>
      buildSearchParams(scope, state, now: now, localTakenRange: true);

  group('parameters', () {
    test('Photos and a space send isFavorite and withSharedFavorites', () {
      for (final scope in [const PhotosSearchScope(), const SpaceSearchScope(_space)]) {
        final p = params(scope, state(SearchFavorites.shared));
        expect((p.isFavorite, p.withSharedFavorites), (true, true), reason: '$scope');
      }
    });

    test('My favorites sends isFavorite alone', () {
      final p = params(const PhotosSearchScope(), state(SearchFavorites.mine));
      expect((p.isFavorite, p.withSharedFavorites), (true, null));
    });

    test('a screen that does not offer it never sends it', () {
      for (final scope in [
        const AlbumSearchScope(_album),
        const VideosSearchScope(),
        const PlaceSearchScope('Kyoto'),
        const SpacePersonSearchScope(spaceId: _space, spacePersonId: 'sp'),
      ]) {
        expect(params(scope, state(SearchFavorites.shared)).withSharedFavorites, isNull, reason: '$scope');
      }
    });

    test('Archived only drops it with the shared spaces', () {
      final p = params(const PhotosSearchScope(), state(SearchFavorites.shared, archivedOnly: true));
      expect((p.isFavorite, p.withSharedFavorites, p.withSharedSpaces), (true, null, null));
    });
  });

  group('on the wire', () {
    final shared = buildSearchParams(
      const SpaceSearchScope(_space),
      state(SearchFavorites.shared),
      now: now,
      localTakenRange: true,
    );

    test('options, /timeline/buckets and /timeline/bucket', () async {
      final api = RecordingApi(
        respond: (method, path) =>
            path == '/api/timeline/bucket' ? TimeBucketAssetResponseDto().toJson() : defaultResponse(method, path),
      );
      await api.repository.options(shared);
      await api.repository.timeBuckets(shared, sort: SearchSort.newest);
      await api.repository.timeBucket(shared, '2024-06-01', sort: SearchSort.newest);

      expect(api.requests[0].body, {
        'spaceId': _space,
        'isFavorite': true,
        'withSharedFavorites': true,
        'dimensions': ['availability'],
      });
      for (final request in api.requests.skip(1)) {
        expect(request.query['isFavorite'], ['true']);
        expect(request.query['withSharedFavorites'], ['true']);
      }
    });

    test('query mode: /search/smart, and the metadata search', () async {
      final api = RecordingApi();
      await api.repository.smart(shared, page: 1, sort: SearchSort.relevance);
      await api.repository.metadata(shared, page: 1, sort: SearchSort.newest);

      for (final request in api.requests) {
        expect(request.body, containsPair('withSharedFavorites', true));
      }
    });

    test('availability reads hasSharedFavorites, and its absence (an older server) as false', () async {
      Map<String, Object?> body(bool? shared) => {
        'availability': {
          'hasAssets': true,
          'hasPeople': false,
          'hasTags': false,
          'hasPlaces': false,
          'hasCameras': false,
          'hasRatings': false,
          'hasImages': true,
          'hasVideos': false,
          'hasFavorites': false,
          'hasSharedFavorites': ?shared,
          'hasAssetsInAlbum': false,
          'hasAssetsNotInAlbum': true,
        },
      };
      final sharing = await RecordingApi(respond: (_, _) => body(true)).repository.options(const SearchParams());
      final older = await RecordingApi(respond: (_, _) => body(null)).repository.options(const SearchParams());

      expect(sharing.availability!.hasSharedFavorites, isTrue);
      expect(older.availability!.hasSharedFavorites, isFalse);
    });
  });

  group('state', () {
    late ProviderContainer container;
    SearchFilters filters() => container.read(searchStateProvider).filters;

    setUp(() => container = ProviderContainer());
    tearDown(() => container.dispose());

    test('the three choices, and the switch and the chip ✕ leaving Shared favorites', () {
      final notifier = container.read(searchStateProvider.notifier);

      notifier.setFavorites(SearchFavorites.shared);
      expect((filters().favoritesOnly, filters().sharedFavorites), (true, true));
      notifier.setFavoritesOnly(true);
      expect(filters().favorites, SearchFavorites.mine);
      notifier.setFavorites(SearchFavorites.shared);
      notifier.setFavoritesOnly(false);
      expect(filters().favorites, SearchFavorites.all);
      expect(filters().isEmpty, isTrue);
    });

    test('Archived only and Shared favorites: the last chosen wins, so the chip never names a dropped filter', () {
      final notifier = container.read(searchStateProvider.notifier);

      notifier.setFavorites(SearchFavorites.shared);
      notifier.setArchivedOnly(true);
      expect((filters().favorites, filters().archivedOnly), (SearchFavorites.mine, true));

      notifier.setFavorites(SearchFavorites.shared);
      expect((filters().favorites, filters().archivedOnly), (SearchFavorites.shared, false));
    });
  });

  group('the Favorites section (#910)', () {
    SearchSectionState section(SearchScope scope, SearchAvailability a) => searchSectionState(
      SearchSection.favorites,
      scope: scope,
      filters: const SearchFilters(),
      scopeAvailability: a,
      current: a,
    );

    test('stays on Photos and in a space when only someone else shares favourites', () {
      final onlyShared = _availability(favorites: false, shared: true);
      expect(section(const PhotosSearchScope(), onlyShared), SearchSectionState.available);
      expect(section(const SpaceSearchScope(_space), onlyShared), SearchSectionState.available);
    });

    test('is hidden where Shared favorites is not offered, and when nobody shares and I have none', () {
      expect(
        section(const AlbumSearchScope(_album), _availability(favorites: false, shared: true)),
        SearchSectionState.hidden,
      );
      expect(
        section(const PhotosSearchScope(), _availability(favorites: false, shared: false)),
        SearchSectionState.hidden,
      );
    });
  });
}
