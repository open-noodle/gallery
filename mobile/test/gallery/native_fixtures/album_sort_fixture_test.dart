// Exporter for gallery-android/fixtures/album_sort/album_sort.json (specs/2026-12-15-native-album-pinning-design.md).
// Every `expected` is what upstream's real RemoteAlbumService.sortAlbums returned, over a real in-memory database for the
// two modes that read photo dates. Mirrors the sortAlbums tests of test/unit/services/remote_album_service_test.dart (not
// edited) and adds fixture-only cases: every sort mode in both directions, with pinned and unpinned albums, with and
// without ties. Re-record: NATIVE_FIXTURES_RECORD=1.
import 'package:flutter_test/flutter_test.dart';
import 'package:immich_mobile/domain/models/album/album.model.dart';
import 'package:immich_mobile/domain/services/remote_album.service.dart';
import 'package:immich_mobile/infrastructure/repositories/remote_album.repository.dart';
import 'package:immich_mobile/providers/album/album_sort_by_options.provider.dart';
import 'package:immich_mobile/services/foreground_upload.service.dart';
import 'package:mocktail/mocktail.dart';

import '../../infrastructure/repository.mock.dart';
import '../../medium/repository_context.dart';
import 'fixture_support.dart';

const _source = 'mobile/test/unit/services/remote_album_service_test.dart';
const _sourceFile = 'test/unit/services/remote_album_service_test.dart';

/// Tests of the source file that are not about sorting, so have no case here.
const _notSorting = {'persists only the assets the server actually removed, not the whole request'};

class _Uploads extends Mock implements ForegroundUploadService {}

String _iso(DateTime d) => d.toUtc().toIso8601String();

String _id(int n) => '00000000-0000-4000-8000-${n.toRadixString(16).padLeft(12, '0')}';

/// One album of a dataset. Its photos are [count] of them, the first taken at [first], one at [last], the rest at [first].
class _Album {
  final int n;
  final String name;
  final bool pinned;
  final DateTime created;
  final DateTime updated;
  final int count;
  final DateTime? first;
  final DateTime? last;

  const _Album(this.n, this.name, this.pinned, this.created, this.updated, this.count, this.first, this.last);

  String get id => _id(n);

  Map<String, Object?> toJson() => {
    'id': id,
    'name': name,
    'isPinned': pinned,
    'createdAt': _iso(created),
    'updatedAt': _iso(updated),
    'assetCount': count,
    'firstAt': first == null ? null : _iso(first!),
    'lastAt': last == null ? null : _iso(last!),
  };
}

DateTime _d(int year, [int month = 1, int day = 1]) => DateTime.utc(year, month, day);

// Every mode ranks these six differently, and the pinned ones (Beach, City, Forest) are not first in any of them.
final _mixed = [
  _Album(1, 'Alps', false, _d(2021, 3), _d(2022, 5), 4, _d(2015), _d(2017)),
  _Album(2, 'Beach', true, _d(2021, 6), _d(2022, 4), 2, _d(2012), _d(2020)),
  _Album(3, 'City', true, _d(2021, 1), _d(2022, 3), 6, _d(2011), _d(2019)),
  _Album(4, 'Desert', false, _d(2021, 5), _d(2022, 2), 3, _d(2010), _d(2021)),
  _Album(5, 'Forest', true, _d(2021, 2), _d(2022, 6), 5, _d(2013), _d(2016)),
  _Album(6, 'Garden', false, _d(2021, 4), _d(2022, 1), 7, _d(2014), _d(2018)),
];

// Three pairs that are equal in every mode: two pinned, two unpinned, and one of each.
final _ties = [
  _Album(11, 'River', false, _d(2021, 3), _d(2022, 3), 5, _d(2013), _d(2019)),
  _Album(12, 'Lake', true, _d(2021, 1), _d(2022, 1), 2, _d(2011), _d(2017)),
  _Album(13, 'Park', true, _d(2021, 2), _d(2022, 2), 3, _d(2012), _d(2018)),
  _Album(14, 'River', false, _d(2021, 3), _d(2022, 3), 5, _d(2013), _d(2019)),
  _Album(15, 'Lake', true, _d(2021, 1), _d(2022, 1), 2, _d(2011), _d(2017)),
  _Album(16, 'Park', false, _d(2021, 2), _d(2022, 2), 3, _d(2012), _d(2018)),
];

/// The two albums of each upstream test, as they make them (`DateTime(2019)` there; UTC here, so the file is the same in
/// every time zone: only their order matters).
final _upstream = [
  _Album(21, 'Unpinned Old', false, _d(2019), _d(2020), 0, null, null),
  _Album(22, 'Pinned Old', true, _d(2020), _d(2020), 0, null, null),
  _Album(23, 'Unpinned New', false, _d(2023), _d(2020), 0, null, null),
  _Album(24, 'Pinned New', true, _d(2024), _d(2020), 0, null, null),
];

/// The key the mode sorts by, to find the runs of equal albums the native apps may order otherwise.
Object? _key(RemoteAlbum album, AlbumSortMode mode, Map<String, _Album> byId) => switch (mode) {
  AlbumSortMode.title => album.name,
  AlbumSortMode.assetCount => album.assetCount,
  AlbumSortMode.lastModified => album.updatedAt,
  AlbumSortMode.created => album.createdAt,
  AlbumSortMode.mostRecent => byId[album.id]!.last,
  AlbumSortMode.mostOldest => byId[album.id]!.first,
};

class _Exporter {
  final MediumRepositoryContext ctx = MediumRepositoryContext();
  late final RemoteAlbumService service = RemoteAlbumService(
    RemoteAlbumRepository(ctx.db),
    MockAlbumApiRepository(),
    _Uploads(),
  );

  /// The albums as the app reads them, in the dataset's order, which is the order sortAlbums is given.
  Future<List<RemoteAlbum>> seed(List<_Album> dataset) async {
    final owner = await ctx.newUser();
    for (final a in dataset) {
      await ctx.newRemoteAlbum(
        id: a.id,
        name: a.name,
        ownerId: owner.id,
        createdAt: a.created,
        updatedAt: a.updated,
        isPinned: a.pinned,
      );
      for (var i = 0; i < a.count; i++) {
        final asset = await ctx.newRemoteAsset(ownerId: owner.id, localDateTime: i == 1 ? a.last : a.first);
        await ctx.newRemoteAlbumAsset(albumId: a.id, assetId: asset.id);
      }
    }
    final all = {for (final album in await RemoteAlbumRepository(ctx.db).getAll()) album.id: album};
    return [for (final a in dataset) all[a.id]!];
  }

  Future<Map<String, Object?>> sort(
    List<RemoteAlbum> albums,
    List<_Album> dataset,
    AlbumSortMode mode,
    bool reverse, {
    String? name,
  }) async {
    final byId = {for (final a in dataset) a.id: a};
    final sorted = await service.sortAlbums(albums, mode, isReverse: reverse);
    final ties = <List<String>>[];
    for (var i = 0; i < sorted.length;) {
      var end = i + 1;
      while (end < sorted.length &&
          sorted[end].isPinned == sorted[i].isPinned &&
          _key(sorted[end], mode, byId) == _key(sorted[i], mode, byId)) {
        end++;
      }
      if (end - i > 1) {
        ties.add([for (final a in sorted.sublist(i, end)) a.id]);
      }
      i = end;
    }
    return step(
      'sortAlbums',
      {
        'items': name != null ? {'dataset': name} : dataset.map((a) => a.toJson()).toList(),
        'mode': mode.name,
        'reverse': reverse,
      },
      {
        'ids': [for (final a in sorted) a.id],
        'names': [for (final a in sorted) a.name],
        'ties': ties,
      },
    );
  }

  Future<void> dispose() => ctx.dispose();
}

Future<List<Map<String, Object?>>> _cases() async {
  // One database: each sortAlbums call is given one dataset's albums, and reads the dates of those alone.
  final db = _Exporter();
  try {
    final mixedAlbums = await db.seed(_mixed);
    final tiedAlbums = await db.seed(_ties);
    final upstreamAlbums = await db.seed(_upstream);
    // The upstream tests give the albums in this order.
    final given = [upstreamAlbums[0], upstreamAlbums[1], upstreamAlbums[2], upstreamAlbums[3]];
    return [
      fixtureCase(
        _source,
        ['RemoteAlbumService', 'sortAlbums'],
        'intermixed pinned and unpinned albums group pinned first while preserving relative order',
        [await db.sort(given, _upstream, AlbumSortMode.created, false)],
      ),
      fixtureCase(
        _source,
        ['RemoteAlbumService', 'sortAlbums'],
        'intermixed albums keep pinned grouping when the sort order is reversed',
        [await db.sort(given, _upstream, AlbumSortMode.created, true)],
      ),
      fixtureCase(
        '[fixture-only]',
        ['sortAlbums'],
        'every sort mode and direction puts the pinned albums first',
        [
          for (final mode in AlbumSortMode.values)
            for (final reverse in [false, true]) await db.sort(mixedAlbums, _mixed, mode, reverse, name: 'mixed'),
        ],
      ),
      fixtureCase(
        '[fixture-only]',
        ['sortAlbums'],
        'equal albums stay pinned first, in every sort mode and direction',
        [
          for (final mode in AlbumSortMode.values)
            for (final reverse in [false, true]) await db.sort(tiedAlbums, _ties, mode, reverse, name: 'ties'),
        ],
        tags: ['native-differs'],
        note:
            'Dart keeps equal albums in the order it was given them, turned round with the direction (and, for the photo '
            'dates, in the order SQLite groups them); the native apps order them by name, then id, whichever the direction '
            '(AlbumListsTest). Compare without the order inside each run of `ties`.',
      ),
    ];
  } finally {
    await db.dispose();
  }
}

List<Map<String, Object?>> _steps(Map<String, Object?> c) => (c['steps']! as List).cast<Map<String, Object?>>();

Map<String, Object?> _expected(Map<String, Object?> s) => s['expected']! as Map<String, Object?>;

void main() {
  late List<Map<String, Object?>> cases;

  setUpAll(() async {
    cases = await _cases();
  });

  test('every step lists the pinned albums first', () {
    final pinned = {
      for (final a in [..._mixed, ..._ties, ..._upstream]) a.id: a.pinned,
    };
    for (final c in cases) {
      for (final s in _steps(c)) {
        final flags = [for (final id in (_expected(s)['ids']! as List).cast<String>()) pinned[id]!];
        expect(flags, [...flags.where((p) => p), ...flags.where((p) => !p)], reason: '${c['id']} ${s['input']}');
        expect(flags, containsAll([true, false]), reason: 'a step without both kinds tests no grouping');
      }
    }
  });

  test('no two sort modes, and no mode and its reverse, give the same order on the mixed dataset', () {
    final c = cases.singleWhere((c) => (c['id']! as String).contains('puts the pinned albums first'));
    final orders = <String, String>{};
    for (final s in _steps(c)) {
      final input = s['input']! as Map;
      final order = (_expected(s)['ids']! as List).join(',');
      final who = '${input['mode']}${input['reverse'] == true ? ' reversed' : ''}';
      expect(
        orders[order],
        isNull,
        reason: '$who sorts exactly like ${orders[order]}: the fixture cannot tell them apart',
      );
      orders[order] = who;
      expect(_expected(s)['ties'], isEmpty, reason: 'the mixed dataset must have no ties, so its order is exact');
    }
  });

  test('every step of the tie case has ties to compare without their order', () {
    final c = cases.singleWhere((c) => (c['tags']! as List).contains('native-differs'));
    for (final s in _steps(c)) {
      expect((_expected(s)['ties']! as List).length, 2, reason: '${s['input']}: one pinned pair and one unpinned pair');
    }
  });

  test('every sortAlbums test of remote_album_service_test.dart has exactly one fixture case', () {
    final declared = declaredTestNames(_sourceFile).where((n) => !_notSorting.contains(n)).toList()..sort();
    final represented = [
      for (final c in cases)
        if (!(c['id']! as String).startsWith('[fixture-only]')) (c['id']! as String).split(' > ').last,
    ]..sort();
    expect(represented, declared);
  });

  test('the committed album_sort fixture equals what the Dart code computes', () {
    expectFixture('album_sort/album_sort.json', {
      'format': fixtureFormat,
      'suite': 'album_sort',
      'source': _source,
      'notes':
          'What RemoteAlbumService.sortAlbums returns: the sort, its reversal, then pinned albums first. firstAt and lastAt '
          'are the dates of the first and last photo (local time, written as UTC). An album without photos is left out: '
          'Dart appends those after the sort and before the reversal, so they come first in a descending photo-date order, '
          'where the native apps keep them last (suspected Flutter quirk, not copied). {"dataset": name} refers to '
          'datasets[name]; ties lists the runs of albums equal in the mode, in Dart\'s order.',
      'datasets': {'mixed': _mixed.map((a) => a.toJson()).toList(), 'ties': _ties.map((a) => a.toJson()).toList()},
      'cases': cases,
    });
  });
}
