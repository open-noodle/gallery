import 'package:flutter/material.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:hooks_riverpod/hooks_riverpod.dart';
import 'package:immich_mobile/gallery/search/search.providers.dart';
import 'package:immich_mobile/gallery/search/search_filter_prefs.dart';
import 'package:immich_mobile/gallery/search/search_scope.dart';
import 'package:immich_mobile/gallery/search/search_state.model.dart';
import 'package:immich_mobile/gallery/search/widgets/search_header.widget.dart';
import 'package:immich_mobile/presentation/widgets/timeline/scrubber.widget.dart';

import 'search_mode_harness.dart';
import 'search_test_utils.dart';

// Slice 4 behaviours (specs/2026-10-23-mobile-search-redesign-design.md, "Slice 4 — Mobile: the Filters sheet
// (preview)"), on the real Photos page with the real search providers and widgets, over the fake library of
// search_mode_harness.dart (favourites, ratings, cameras, albums, OCR text and an archived photo).

void main() {
  final database = SearchModeDatabase();

  setUpAll(database.setUpAll);
  tearDownAll(database.tearDownAll);

  late FakeSearchRepository repository;
  late ProviderContainer container;

  Future<void> pump(WidgetTester tester, {FakeLibrary? library, List<Override> extra = const []}) async {
    await database.setUp(timelineAssets: 0);
    repository = FakeSearchRepository(library ?? FakeLibrary.standard);
    container = searchModeContainer(db: database.db, repository: repository, extra: extra);
    await pumpPhotosPage(tester, container);
    await enterSearchMode(tester, container);
  }

  SearchFilters filters() => container.read(searchStateProvider).filters;
  String totalText(WidgetTester tester) => tester.widget<Text>(find.byKey(const Key('search-mode-total'))).data!;

  Future<void> tapKey(WidgetTester tester, String key) async {
    await revealPlaceCity(tester, key);
    await tester.ensureVisible(find.byKey(Key(key)));
    await tester.pump();
    await tester.tap(find.byKey(Key(key)));
    await settleFrames(tester);
  }

  Future<void> openFilters(WidgetTester tester) => tapKey(tester, 'search-chip-filters');

  Future<void> closeSheet(WidgetTester tester) => tapKey(tester, 'search-sheet-show');

  Finder section(String name) => find.byKey(Key('search-filter-section-$name'));

  double sectionOpacity(WidgetTester tester, String name) =>
      tester.widget<Opacity>(find.descendant(of: section(name), matching: find.byType(Opacity)).first).opacity;

  bool sectionIgnored(WidgetTester tester, String name) => tester
      .widget<IgnorePointer>(find.descendant(of: section(name), matching: find.byType(IgnorePointer)).first)
      .ignoring;

  testWidgets('the sections show in order: Favorites, Photo or video, Rating, Camera, Albums, Text, Date range, '
      'Archived only, Untagged only', (tester) async {
    await pump(tester);
    await openFilters(tester);

    const order = ['favorites', 'mediaType', 'rating', 'camera', 'albums', 'text', 'dateRange', 'archived', 'untagged'];
    final tops = <double>[];
    for (final name in order) {
      await tester.ensureVisible(section(name));
      await tester.pump();
      tops.add(tester.getTopLeft(section(name)).dy + _scrolled(tester));
    }
    expect(tops, orderedEquals([...tops]..sort()), reason: 'top to bottom in the spec order');

    await disposePhotosPage(tester, container);
  });

  group('Favorites', () {
    testWidgets('the switch narrows the results and a "♥ Favorites ✕" chip appears; ✕ turns it off', (tester) async {
      await pump(tester);
      expect(totalText(tester), '7 photos and videos');
      await openFilters(tester);

      await tapKey(tester, 'search-filter-favorites');
      expect(filters().favoritesOnly, isTrue);
      await closeSheet(tester);

      expect(totalText(tester), '2 matches');
      final chip = find.byKey(const Key('search-extra-chip-favorites'));
      expect(chip, findsOneWidget);
      expect(find.descendant(of: chip, matching: find.text('Favorites')), findsOneWidget);
      expect(find.descendant(of: chip, matching: find.byIcon(Icons.favorite_rounded)), findsOneWidget);
      expect(find.descendant(of: chip, matching: find.byIcon(Icons.close_rounded)), findsOneWidget);

      await tapKey(tester, 'search-extra-chip-favorites');
      expect(filters().favoritesOnly, isFalse);
      expect(find.byKey(const Key('search-extra-chip-favorites')), findsNothing);
      expect(totalText(tester), '7 photos and videos');

      await disposePhotosPage(tester, container);
    });

    // specs/2026-12-05-shared-favorites-design.md, "Mobile": a member's heart shared with me in a space.
    testWidgets('once a member shares their favourites, three choices; Shared favorites adds theirs to mine', (
      tester,
    ) async {
      await pump(
        tester,
        library: FakeLibrary.standard.withAssets([
          ...FakeLibrary.standard.assets,
          FakeAsset(
            'space-heart',
            DateTime(2024, 6, 5, 10),
            country: 'Japan',
            city: 'Kyoto',
            owner: 'member',
            sharedFavorite: true,
          ),
        ]),
      );
      expect(totalText(tester), '8 photos and videos');
      await openFilters(tester);

      expect(find.byKey(const Key('search-filter-favorites')), findsNothing, reason: 'no switch: three choices');
      await tapKey(tester, 'search-filter-favorites-shared');
      expect(filters().favorites, SearchFavorites.shared);
      await closeSheet(tester);

      expect(totalText(tester), '3 matches');
      expect(repository.resultParams.last.withSharedFavorites, isTrue);
      final chip = find.byKey(const Key('search-extra-chip-favorites'));
      expect(find.descendant(of: chip, matching: find.text('Shared favorites')), findsOneWidget);

      await openFilters(tester);
      await tapKey(tester, 'search-filter-favorites-mine');
      await closeSheet(tester);
      expect(totalText(tester), '2 matches');
      expect(repository.resultParams.last.withSharedFavorites, isNull);

      await openFilters(tester);
      await tapKey(tester, 'search-filter-favorites-shared');
      await closeSheet(tester);
      await tapKey(tester, 'search-extra-chip-favorites');
      expect(filters().favorites, SearchFavorites.all);
      expect(totalText(tester), '8 photos and videos');

      await disposePhotosPage(tester, container);
    });
  });

  group('Photo or video', () {
    testWidgets('All, Photos and Videos always show; with every result a photo, Videos still shows and is not greyed', (
      tester,
    ) async {
      await pump(tester);
      // Kyoto: three photos, no video.
      container.read(searchStateProvider.notifier).setPlace(const SearchPlace(country: 'Japan', city: 'Kyoto'));
      await settleFrames(tester);
      expect(totalText(tester), '3 matches');
      await openFilters(tester);

      for (final option in ['all', 'image', 'video']) {
        expect(find.byKey(Key('search-filter-media-$option')), findsOneWidget, reason: option);
      }
      expect(sectionOpacity(tester, 'mediaType'), 1);
      expect(sectionIgnored(tester, 'mediaType'), isFalse);
      final videos = find.byKey(const Key('search-filter-media-video'));
      expect(
        find.ancestor(of: videos, matching: find.byType(Opacity)).evaluate().map((e) => (e.widget as Opacity).opacity),
        everyElement(1),
      );

      await tapKey(tester, 'search-filter-media-video');
      expect(filters().mediaType, SearchMediaType.video);
      await tapKey(tester, 'search-filter-media-image');
      expect(filters().mediaType, SearchMediaType.image);
      await closeSheet(tester);
      expect(find.byKey(const Key('search-extra-chip-mediaType')), findsOneWidget);

      await disposePhotosPage(tester, container);
    });
  });

  group('Rating', () {
    testWidgets(
      'all five stars show; with the options reporting ratings [5] only, the fourth star selects "at least 4"',
      (tester) async {
        // Only kyoto-1 is rated (5 stars).
        final library = FakeLibrary.standard.withAssets([
          for (final a in FakeLibrary.standard.assets) a.copyWith(rating: () => a.id == 'kyoto-1' ? 5 : null),
        ]);
        await pump(tester, library: library);
        expect(container.read(searchOptionsProvider).ratings!.map((r) => r.rating), [5]);
        await openFilters(tester);

        for (var star = 1; star <= 5; star++) {
          expect(find.byKey(Key('search-filter-star-$star')), findsOneWidget, reason: 'star $star');
        }
        await tapKey(tester, 'search-filter-star-4');

        expect(filters().minRating, 4);
        expect(repository.resultParams.last.minRating, 4);
        expect(find.text('≥ 4 stars'), findsWidgets);
        // Still five stars, the first four filled.
        for (var star = 1; star <= 5; star++) {
          expect(tester.widget<IconButton>(find.byKey(Key('search-filter-star-$star'))).isSelected, star <= 4);
        }
        expect(totalText(tester), '1 match');

        await disposePhotosPage(tester, container);
      },
    );
  });

  group('Camera', () {
    testWidgets('a make opens its models at once; "Any Apple" selects the make and a model selects that model', (
      tester,
    ) async {
      await pump(tester);
      await openFilters(tester);
      expect(find.byKey(const Key('search-filter-camera-any-Apple')), findsNothing);
      final calls = repository.calls.length;

      await tapKey(tester, 'search-filter-make-Apple');
      expect(find.byKey(const Key('search-filter-camera-any-Apple')), findsOneWidget);
      expect(find.text('Any Apple'), findsOneWidget);
      expect(find.byKey(const Key('search-filter-model-Apple-iPhone 15')), findsOneWidget);
      expect(repository.calls.length, calls, reason: 'the models come from options already loaded');
      expect(filters().camera, isNull, reason: 'opening a make selects nothing');

      await tapKey(tester, 'search-filter-camera-any-Apple');
      expect(filters().camera, const SearchCamera(make: 'Apple'));
      expect(repository.resultParams.last.make, 'Apple');
      expect(repository.resultParams.last.model, isNull);
      expect(totalText(tester), '2 matches');

      await tapKey(tester, 'search-filter-make-Fujifilm');
      await tapKey(tester, 'search-filter-model-Fujifilm-X-T5');
      expect(filters().camera, const SearchCamera(make: 'Fujifilm', model: 'X-T5'));
      expect(repository.resultParams.last.model, 'X-T5');
      expect(totalText(tester), '2 matches');

      await disposePhotosPage(tester, container);
    });
  });

  group('Albums', () {
    testWidgets('offers Any, In an album and Not in one', (tester) async {
      await pump(tester);
      await openFilters(tester);
      for (final option in ['any', 'inAlbum', 'notInAlbum']) {
        expect(find.byKey(Key('search-filter-album-$option')), findsOneWidget, reason: option);
      }
      await tapKey(tester, 'search-filter-album-inAlbum');
      expect(filters().album, SearchAlbumFilter.inAlbum);
      expect(totalText(tester), '1 match');
      await tapKey(tester, 'search-filter-album-notInAlbum');
      expect(totalText(tester), '6 matches');

      await disposePhotosPage(tester, container);
    });

    testWidgets('is hidden on an album scope', (tester) async {
      await pump(tester, extra: [searchScopeProvider.overrideWithValue(const AlbumSearchScope('trip'))]);
      await openFilters(tester);
      expect(section('favorites'), findsOneWidget);
      expect(section('albums'), findsNothing);

      await disposePhotosPage(tester, container);
    });
  });

  group('Text', () {
    testWidgets("a filled field's floating label is not cut off by the section", (tester) async {
      await pump(tester);
      await openFilters(tester);
      final field = find.byKey(const Key('search-filter-text-ocr'));
      await tester.ensureVisible(field);
      await tester.enterText(field, 'menu');
      await settleFrames(tester);

      // The label is the field's only Text (what is typed is an EditableText); filled, it floats over the border.
      final label = tester.getRect(find.descendant(of: field, matching: find.byType(Text)).first);
      final clip = tester.getRect(find.ancestor(of: field, matching: find.byType(SizeTransition)).first);
      expect(label.top, greaterThanOrEqualTo(clip.top), reason: 'the label sits inside the clip of its section');

      await disposePhotosPage(tester, container);
    });

    testWidgets('OCR and file name together send both and narrow to photos matching both', (tester) async {
      await pump(tester);
      await openFilters(tester);

      await tester.enterText(find.byKey(const Key('search-filter-text-ocr')), 'menu');
      await settleFrames(tester);
      expect(totalText(tester), '2 matches', reason: 'kyoto-1 and kyoto-2 say "menu"');
      await tester.enterText(find.byKey(const Key('search-filter-text-fileName')), 'kyoto-1');
      await settleFrames(tester);

      expect(filters().text, const SearchText(ocr: 'menu', fileName: 'kyoto-1'));
      final sent = repository.resultParams.last;
      expect(sent.ocr, 'menu');
      expect(sent.originalFileName, 'kyoto-1');
      expect(totalText(tester), '1 match');

      await closeSheet(tester);
      expect(find.byKey(const Key('search-extra-chip-text')), findsOneWidget);

      await disposePhotosPage(tester, container);
    });

    testWidgets('with a text search active, file name and description are read-only and the sheet says why', (
      tester,
    ) async {
      await pump(tester);
      container.read(searchStateProvider.notifier).submitText('beach');
      await settleFrames(tester);
      await openFilters(tester);

      expect(find.byKey(const Key('search-filter-text-query-hint')), findsOneWidget);
      TextField field(String key) => tester.widget<TextField>(find.byKey(Key('search-filter-text-$key')));
      expect(field('ocr').enabled, isTrue);
      expect(field('fileName').enabled, isFalse);
      expect(field('description').enabled, isFalse);

      await disposePhotosPage(tester, container);
    });
  });

  group('Date range', () {
    testWidgets('one end alone is open-ended: From only means that day onward, To only up to and including that day', (
      tester,
    ) async {
      await pump(tester);
      await openFilters(tester);

      await tapKey(tester, 'search-filter-date-from');
      await tester.tap(find.text('5'));
      await tester.pump();
      await tester.tap(find.text('OK'));
      await settleFrames(tester);
      expect(filters().date, SearchDate.custom(from: DateTime(2026, 10, 5)));
      var params = repository.resultParams.last;
      expect(params.takenAfter, DateTime.utc(2026, 10, 5));
      expect(params.takenBefore, isNull, reason: 'From only sends no end');

      await tapKey(tester, 'search-filter-date-clear');
      await tapKey(tester, 'search-filter-date-to');
      await tester.tap(find.text('20'));
      await tester.pump();
      await tester.tap(find.text('OK'));
      await settleFrames(tester);
      expect(filters().date, SearchDate.custom(to: DateTime(2026, 10, 20)));
      params = repository.resultParams.last;
      expect(params.takenAfter, isNull, reason: 'To only sends no start');
      expect(params.takenBefore, DateTime.utc(2026, 10, 21), reason: 'the 20th is included');
      await closeSheet(tester);
      expect(
        find.descendant(
          of: find.byKey(const Key('search-extra-chip-dateRange')),
          matching: find.text('Until Oct 20, 2026'),
        ),
        findsOneWidget,
      );

      await disposePhotosPage(tester, container);
    });

    testWidgets('a from/to range replaces a When selection, and the reverse', (tester) async {
      await pump(tester);
      final notifier = container.read(searchStateProvider.notifier)..setDate(const SearchDate.year(2024));
      await settleFrames(tester);
      expect(
        find.descendant(of: find.byKey(const Key('search-chip-when')), matching: find.text('2024')),
        findsOneWidget,
      );

      await openFilters(tester);
      await tapKey(tester, 'search-filter-date-from');
      await tester.tap(find.text('5'));
      await tester.pump();
      await tester.tap(find.text('OK'));
      await settleFrames(tester);
      // The clock says 2026-10-23. From alone is open-ended: that day onward, not a one-day range.
      expect(filters().date, SearchDate.custom(from: DateTime(2026, 10, 5)));
      await tapKey(tester, 'search-filter-date-to');
      await tester.tap(find.text('20'));
      await tester.pump();
      await tester.tap(find.text('OK'));
      await settleFrames(tester);
      expect(filters().date, SearchDate.custom(from: DateTime(2026, 10, 5), to: DateTime(2026, 10, 20)));
      await closeSheet(tester);

      expect(find.byKey(const Key('search-extra-chip-dateRange')), findsOneWidget);
      expect(find.descendant(of: find.byKey(const Key('search-chip-when')), matching: find.text('2024')), findsNothing);

      // The reverse: a year in the When sheet replaces the range.
      await tapKey(tester, 'search-chip-when');
      await tapKey(tester, 'search-when-year-2024');
      await closeSheet(tester);
      expect(filters().date, const SearchDate.year(2024));
      expect(find.byKey(const Key('search-extra-chip-dateRange')), findsNothing);
      notifier.setDate(null);
      await settleFrames(tester);

      await disposePhotosPage(tester, container);
    });
  });

  group('Archived only, Untagged only', () {
    testWidgets('Archived only narrows the results to archived photos', (tester) async {
      await pump(tester);
      await openFilters(tester);
      await tapKey(tester, 'search-filter-archived');

      expect(filters().archivedOnly, isTrue);
      expect(repository.resultParams.last.visibility, SearchVisibility.archive);
      expect(totalText(tester), '1 match');

      await disposePhotosPage(tester, container);
    });

    testWidgets('Untagged only narrows the results and clears the tags, and choosing a tag turns it off', (
      tester,
    ) async {
      await pump(tester);
      final notifier = container.read(searchStateProvider.notifier)
        ..toggleTag(const SearchTagRef(id: 'beach', value: 'beach'));
      await settleFrames(tester);
      await openFilters(tester);

      await tapKey(tester, 'search-filter-untagged');
      expect(filters().untagged, isTrue);
      expect(filters().tags, isEmpty);
      expect(repository.resultParams.last.untagged, isTrue);
      // Untagged timeline photos: kyoto-2, kyoto-3, lisbon-1, berlin-1, alex-1.
      expect(totalText(tester), '5 matches');

      notifier.toggleTag(const SearchTagRef(id: 'food', value: 'food'));
      await settleFrames(tester);
      expect(filters().untagged, isFalse);
      expect(
        tester
            .widget<SwitchListTile>(
              find.descendant(
                of: find.byKey(const Key('search-filter-untagged')),
                matching: find.byType(SwitchListTile),
              ),
            )
            .value,
        isFalse,
      );

      await disposePhotosPage(tester, container);
    });
  });

  group('#910 per section', () {
    testWidgets('a section empty for the whole scope is hidden', (tester) async {
      // No favourites, no ratings, no cameras anywhere.
      final library = FakeLibrary.standard.withAssets([
        for (final a in FakeLibrary.standard.assets)
          FakeAsset(a.id, a.taken, people: a.people, tags: a.tags, country: a.country, city: a.city, video: a.video),
      ]);
      await pump(tester, library: library);
      await openFilters(tester);

      expect(section('favorites'), findsNothing);
      expect(section('rating'), findsNothing);
      expect(section('camera'), findsNothing);
      expect(section('mediaType'), findsOneWidget);
      expect(section('text'), findsOneWidget);

      await disposePhotosPage(tester, container);
    });

    testWidgets('a section empty only because of the current filters is greyed and ignores taps', (tester) async {
      await pump(tester);
      // Germany: no favourites, no ratings, no cameras, nothing in an album.
      container.read(searchStateProvider.notifier).setPlace(const SearchPlace(country: 'Germany'));
      await settleFrames(tester);
      await openFilters(tester);

      for (final name in ['favorites', 'rating', 'camera', 'albums']) {
        expect(section(name), findsOneWidget, reason: '$name is greyed, not hidden');
        expect(sectionOpacity(tester, name), lessThan(1), reason: name);
        expect(sectionIgnored(tester, name), isTrue, reason: name);
      }
      expect(sectionOpacity(tester, 'mediaType'), 1);
      // Greyed, yet all five stars still show.
      for (var star = 1; star <= 5; star++) {
        expect(find.byKey(Key('search-filter-star-$star')), findsOneWidget);
      }

      await disposePhotosPage(tester, container);
    });
  });

  testWidgets('the badge counts the active extra filters, and each shows as its own chip', (tester) async {
    await pump(tester);
    expect(find.byKey(const Key('search-chip-filters-badge')), findsNothing);
    container.read(searchStateProvider.notifier)
      ..setFavoritesOnly(true)
      ..setMinRating(3)
      ..setCamera(const SearchCamera(make: 'Fujifilm'));
    await settleFrames(tester);

    final badge = find.byKey(const Key('search-chip-filters-badge'));
    expect(find.descendant(of: badge, matching: find.text('3')), findsOneWidget);
    for (final extra in ['favorites', 'rating', 'camera']) {
      expect(find.byKey(Key('search-extra-chip-$extra')), findsOneWidget, reason: extra);
    }
    expect(find.text('≥ 3 stars'), findsOneWidget);
    expect(find.text('Fujifilm'), findsOneWidget);

    await tapKey(tester, 'search-extra-chip-rating');
    expect(find.descendant(of: badge, matching: find.text('2')), findsOneWidget);
    expect(filters().minRating, isNull);

    await disposePhotosPage(tester, container);
  });

  group('stale answers', () {
    // The server's cached options still predate the only favourites (stale), and refresh in the background.
    final before = FakeLibrary.standard.withAssets([
      for (final a in FakeLibrary.standard.assets)
        FakeAsset(
          a.id,
          a.taken,
          people: a.people,
          tags: a.tags,
          country: a.country,
          city: a.city,
          video: a.video,
          rating: a.rating,
          make: a.make,
          model: a.model,
          inAlbum: a.inAlbum,
          ocr: a.ocr,
          description: a.description,
          archived: a.archived,
        ),
    ]);

    Future<void> pumpStale(WidgetTester tester) async {
      await database.setUp(timelineAssets: 0);
      repository = FakeSearchRepository(FakeLibrary.standard)..staleLibrary = before;
      container = searchModeContainer(db: database.db, repository: repository);
      await pumpPhotosPage(tester, container);
      await enterSearchMode(tester, container);
    }

    testWidgets('a stale answer is asked again: a favourite added since the last search shows without reopening', (
      tester,
    ) async {
      await pumpStale(tester);
      await openFilters(tester);
      expect(section('favorites'), findsNothing, reason: 'the stale answer has no favourites');

      // The refresh lands; the app asks again on its own.
      repository.staleLibrary = null;
      await tester.pump(const Duration(seconds: 3));
      await settleFrames(tester);
      expect(section('favorites'), findsOneWidget);

      await disposePhotosPage(tester, container);
    });

    testWidgets('the app keeps asking for as long as the answers stay stale', (tester) async {
      await pumpStale(tester);
      await openFilters(tester);

      // A busy library: the server keeps answering stale for a while, through many rounds.
      for (var i = 0; i < 12; i++) {
        await tester.pump(const Duration(seconds: 10));
      }
      await settleFrames(tester);
      expect(section('favorites'), findsNothing);

      repository.staleLibrary = null;
      await tester.pump(const Duration(seconds: 31));
      await settleFrames(tester);
      expect(section('favorites'), findsOneWidget);

      await disposePhotosPage(tester, container);
    });

    testWidgets('a filter picked before the refresh lands still gets the fresh answer for the whole screen', (
      tester,
    ) async {
      await pumpStale(tester);
      // A filter at once: the stale unfiltered answer is the one remembered as "the whole screen".
      container.read(searchStateProvider.notifier).setPlace(const SearchPlace(country: 'Japan', city: 'Kyoto'));
      await settleFrames(tester);
      await openFilters(tester);
      expect(section('favorites'), findsNothing, reason: 'hidden as empty for the whole screen, from the stale answer');

      repository.staleLibrary = null;
      await tester.pump(const Duration(seconds: 3));
      await settleFrames(tester);
      // Kyoto holds a favourite (kyoto-1), so the section shows, filter still set.
      expect(filters().place, const SearchPlace(country: 'Japan', city: 'Kyoto'));
      expect(section('favorites'), findsOneWidget);

      await disposePhotosPage(tester, container);
    });
  });

  group('collapsing and hiding sections', () {
    // Reads the saved choices again, as the next app start would.
    Future<void> reopen(WidgetTester tester) async {
      await closeSheet(tester);
      container.invalidate(searchFilterSectionPrefsProvider);
      await openFilters(tester);
    }

    testWidgets('tapping a section title collapses it, and it stays collapsed the next time the sheet opens', (
      tester,
    ) async {
      await pump(tester);
      await openFilters(tester);
      expect(find.byKey(const Key('search-filter-make-Apple')), findsOneWidget);

      await tapKey(tester, 'search-filter-toggle-camera');
      expect(find.byKey(const Key('search-filter-make-Apple')), findsNothing);
      expect(section('camera'), findsOneWidget, reason: 'the title stays, to expand it again');

      await reopen(tester);
      expect(find.byKey(const Key('search-filter-make-Apple')), findsNothing);

      await tapKey(tester, 'search-filter-toggle-camera');
      expect(find.byKey(const Key('search-filter-make-Apple')), findsOneWidget);
      await reopen(tester);
      expect(find.byKey(const Key('search-filter-make-Apple')), findsOneWidget);

      await disposePhotosPage(tester, container);
    });

    testWidgets("each title's arrow sits at the right edge of the sheet", (tester) async {
      await pump(tester);
      await openFilters(tester);

      final width = tester.getSize(find.byKey(const Key('search-filters-list'))).width;
      for (final name in ['mediaType', 'camera', 'albums']) {
        final toggle = find.byKey(Key('search-filter-toggle-$name'));
        final arrow = find.descendant(of: toggle, matching: find.byIcon(Icons.expand_more_rounded));
        expect(tester.getTopRight(arrow).dx, greaterThan(width - 40), reason: name);
      }

      await disposePhotosPage(tester, container);
    });

    testWidgets('a collapsed section with an active filter shows a dot on its title', (tester) async {
      await pump(tester);
      await openFilters(tester);
      await tapKey(tester, 'search-filter-toggle-camera');
      expect(find.byKey(const Key('search-filter-active-camera')), findsNothing);

      container.read(searchStateProvider.notifier).setCamera(const SearchCamera(make: 'Apple'));
      await settleFrames(tester);
      expect(find.byKey(const Key('search-filter-active-camera')), findsOneWidget);

      await disposePhotosPage(tester, container);
    });

    testWidgets('a long camera list shows the first five makes and "Show 4 more"; Show less folds it again', (
      tester,
    ) async {
      final makes = ['A1', 'A2', 'A3', 'A4', 'A5', 'A6', 'A7', 'A8', 'A9'];
      final library = FakeLibrary.standard.withAssets([
        for (final (i, make) in makes.indexed)
          // More photos for earlier makes, so the server's count order is the list order.
          for (var n = 0; n < makes.length - i; n++)
            FakeAsset('$make-$n', DateTime(2024, 1, 1 + n), make: make, model: 'M'),
      ]);
      await pump(tester, library: library);
      await openFilters(tester);

      for (final make in makes.take(5)) {
        expect(find.byKey(Key('search-filter-make-$make')), findsOneWidget, reason: make);
      }
      for (final make in makes.skip(5)) {
        expect(find.byKey(Key('search-filter-make-$make')), findsNothing, reason: make);
      }
      expect(find.text('Show 4 more'), findsOneWidget);

      await tapKey(tester, 'search-filter-camera-more');
      for (final make in makes) {
        expect(find.byKey(Key('search-filter-make-$make')), findsOneWidget, reason: make);
      }

      await tapKey(tester, 'search-filter-camera-more');
      expect(find.byKey(const Key('search-filter-make-A9')), findsNothing);

      await disposePhotosPage(tester, container);
    });

    testWidgets('a selected camera past the first five still shows while folded', (tester) async {
      final makes = ['A1', 'A2', 'A3', 'A4', 'A5', 'A6', 'A7'];
      final library = FakeLibrary.standard.withAssets([
        for (final (i, make) in makes.indexed)
          for (var n = 0; n < makes.length - i; n++)
            FakeAsset('$make-$n', DateTime(2024, 1, 1 + n), make: make, model: 'M'),
      ]);
      await pump(tester, library: library);
      container.read(searchStateProvider.notifier).setCamera(const SearchCamera(make: 'A7'));
      await settleFrames(tester);
      await openFilters(tester);

      expect(find.byKey(const Key('search-filter-make-A7')), findsOneWidget);
      expect(find.byKey(const Key('search-filter-make-A6')), findsNothing);

      await disposePhotosPage(tester, container);
    });

    testWidgets('the cog hides a section, and it stays hidden the next time; showing it again brings it back', (
      tester,
    ) async {
      await pump(tester);
      await openFilters(tester);

      await tapKey(tester, 'search-filters-manage');
      await tapKey(tester, 'search-filters-manage-camera');
      await tapKey(tester, 'search-filters-manage-done');
      expect(section('camera'), findsNothing);
      expect(section('rating'), findsOneWidget);

      await reopen(tester);
      expect(section('camera'), findsNothing);

      await tapKey(tester, 'search-filters-manage');
      await tapKey(tester, 'search-filters-manage-camera');
      await tapKey(tester, 'search-filters-manage-done');
      expect(section('camera'), findsOneWidget);

      await disposePhotosPage(tester, container);
    });

    testWidgets('a hidden section with an active filter still shows, so the filter can be changed', (tester) async {
      await pump(tester);
      await openFilters(tester);
      await tapKey(tester, 'search-filters-manage');
      await tapKey(tester, 'search-filters-manage-camera');
      await tapKey(tester, 'search-filters-manage-done');
      expect(section('camera'), findsNothing);

      container.read(searchStateProvider.notifier).setCamera(const SearchCamera(make: 'Apple'));
      await settleFrames(tester);
      expect(section('camera'), findsOneWidget);

      await disposePhotosPage(tester, container);
    });
  });

  testWidgets('in search mode the timeline scrubber starts below the taller search header', (tester) async {
    tester.view.padding = const FakeViewPadding(top: 66);
    addTearDown(tester.view.resetPadding);
    await database.setUp(timelineAssets: 200);
    repository = FakeSearchRepository(FakeLibrary.standard);
    container = searchModeContainer(db: database.db, repository: repository);
    await pumpPhotosPage(tester, container);
    final statusBar = MediaQuery.paddingOf(tester.element(timelineFinder)).top;
    final outside = tester.widget<Scrubber>(find.byType(Scrubber)).topPadding;

    await enterSearchMode(tester, container);

    // The header itself still starts right under the status bar.
    expect(tester.getTopLeft(find.byKey(const Key('search-mode-back'))).dy, lessThan(statusBar + 10));
    final headerBottom =
        tester.getBottomLeft(find.byKey(const Key('search-chip-row'))).dy + SearchHeader.resultsRowHeight;
    final topPadding = tester.widget<Scrubber>(find.byType(Scrubber)).topPadding;
    expect(topPadding, greaterThanOrEqualTo(headerBottom));
    expect(topPadding, greaterThan(outside));

    await disposePhotosPage(tester, container);
  });
}

double _scrolled(WidgetTester tester) {
  final list = find.byKey(const Key('search-filters-list'));
  return tester
      .state<ScrollableState>(find.descendant(of: list, matching: find.byType(Scrollable)).first)
      .position
      .pixels;
}
