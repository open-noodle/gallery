// Exporter for gallery-android/fixtures/collection_sort/collection_sort.json. Mirrors every case of
// test/pages/library/spaces/collection_sort_test.dart (not edited; its sample lists are imported, so they cannot drift).
// `expected` is computed by running filterAndSortSpaceAlbums / filterAndSortSpaces. Re-record: NATIVE_FIXTURES_RECORD=1.
import 'package:flutter_test/flutter_test.dart';
import 'package:immich_mobile/domain/models/space_album.model.dart';
import 'package:immich_mobile/pages/library/spaces/collection_sort.dart';
import 'package:openapi/api.dart';

import '../../pages/library/spaces/collection_sort_test.dart' show sample, spacesSample;
import 'fixture_support.dart';

const _source = 'mobile/test/pages/library/spaces/collection_sort_test.dart';
const _sourceFile = 'test/pages/library/spaces/collection_sort_test.dart';

String _iso(DateTime d) => d.toUtc().toIso8601String();

Map<String, Object?> _albumJson(SpaceAlbum a) => {
  'id': a.id,
  'name': a.name,
  'description': a.description,
  'assetCount': a.assetCount,
  'linkedAt': _iso(a.linkedAt),
  'updatedAt': _iso(a.updatedAt),
  'createdAt': _iso(a.createdAt),
  'startDate': a.startDate == null ? null : _iso(a.startDate!),
  'endDate': a.endDate == null ? null : _iso(a.endDate!),
};

// A key that is absent means Optional.absent(); a key that is null means Optional.present(null).
Map<String, Object?> _spaceJson(SharedSpaceResponseDto s) => {
  'id': s.id,
  'name': s.name,
  'createdAt': s.createdAt,
  'updatedAt': s.updatedAt,
  if (s.lastActivityAt.isPresent) 'lastActivityAt': s.lastActivityAt.value,
  if (s.memberCount.isPresent) 'memberCount': s.memberCount.value,
  if (s.assetCount.isPresent) 'assetCount': s.assetCount.value,
};

SpaceAlbum _album({
  required String id,
  required String name,
  String? description,
  int assetCount = 0,
  DateTime? linkedAt,
  DateTime? updatedAt,
  DateTime? createdAt,
  DateTime? startDate,
  DateTime? endDate,
}) => SpaceAlbum(
  id: id,
  name: name,
  description: description,
  assetCount: assetCount,
  showInTimeline: true,
  linkedAt: linkedAt ?? DateTime.utc(2026, 1, 1),
  updatedAt: updatedAt ?? DateTime.utc(2026, 1, 1),
  createdAt: createdAt ?? DateTime.utc(2026, 1, 1),
  startDate: startDate,
  endDate: endDate,
);

SharedSpaceResponseDto _space({
  required String id,
  required String name,
  required String createdAt,
  required String updatedAt,
  Optional<String?> lastActivityAt = const Optional.absent(),
  Optional<int?> memberCount = const Optional.absent(),
}) => SharedSpaceResponseDto(
  id: id,
  name: name,
  createdAt: createdAt,
  updatedAt: updatedAt,
  createdById: 'user-1',
  lastActivityAt: lastActivityAt,
  memberCount: memberCount,
);

/// Runs the album sort. [dataset] names a top-level dataset instead of inlining [items].
Map<String, Object?> _albums(
  List<SpaceAlbum> items,
  String query,
  SpaceAlbumSortMode mode,
  bool reverse, {
  String? dataset,
}) {
  final result = filterAndSortSpaceAlbums(items, query, mode, reverse);
  return step(
    'filterAndSortSpaceAlbums',
    {
      'items': dataset != null ? {'dataset': dataset} : items.map(_albumJson).toList(),
      'query': query,
      'mode': mode.name,
      'reverse': reverse,
    },
    {'ids': result.map((a) => a.id).toList(), 'names': result.map((a) => a.name).toList()},
  );
}

Map<String, Object?> _spaces(
  List<SharedSpaceResponseDto> items,
  String query,
  SpaceSortMode mode,
  bool reverse, {
  String? dataset,
}) {
  final result = filterAndSortSpaces(items, query, mode, reverse);
  return step(
    'filterAndSortSpaces',
    {
      'items': dataset != null ? {'dataset': dataset} : items.map(_spaceJson).toList(),
      'query': query,
      'mode': mode.name,
      'reverse': reverse,
    },
    {'ids': result.map((s) => s.id).toList(), 'names': result.map((s) => s.name).toList()},
  );
}

Map<String, Object?> _albumMode(SpaceAlbumSortMode m, {bool reverse = false}) => step(
  'spaceAlbumSortMode',
  {'mode': m.name, 'reverse': reverse},
  {
    'storeIndex': m.storeIndex,
    'label': m.label,
    'defaultOrder': m.defaultOrder.name,
    'effectiveOrder': m.effectiveOrder(reverse).name,
  },
);

Map<String, Object?> _spaceMode(SpaceSortMode m, {bool reverse = false}) => step(
  'spaceSortMode',
  {'mode': m.name, 'reverse': reverse},
  {
    'storeIndex': m.storeIndex,
    'label': m.label,
    'defaultOrder': m.defaultOrder.name,
    'effectiveOrder': m.effectiveOrder(reverse).name,
  },
);

List<Map<String, Object?>> buildCollectionSortCases() {
  Map<String, Object?> c(String group, String name, List<Map<String, Object?>> steps) =>
      fixtureCase(_source, [group], name, steps);
  const aFilter = 'filterAndSortSpaceAlbums — filter';
  const aDesc = 'filterAndSortSpaceAlbums — description search';
  const aSort = 'filterAndSortSpaceAlbums — sort';
  const sFilter = 'filterAndSortSpaces — filter';
  const sSort = 'filterAndSortSpaces — sort';
  const parity = 'space-album sort parity (#966)';
  const shape = 'sort-mode enum shape';
  const name = SpaceAlbumSortMode.name;
  const sname = SpaceSortMode.name;

  final described = <SpaceAlbum>[
    _album(id: 'd-alps', name: 'Alps Weekend', description: 'Hiking above Chamonix'),
    _album(id: 'd-city', name: 'City Break'),
    _album(id: 'd-market', name: 'Chamonix Market', description: 'Sunday stalls'),
  ];
  final accented = [_album(id: 'd-a', name: 'Trip', description: 'Sächsische Schweiz')];
  final single = [_album(id: 'only', name: 'Solo')];

  SpaceAlbum a({
    required String id,
    required String name,
    DateTime? createdAt,
    DateTime? linkedAt,
    DateTime? startDate,
    DateTime? endDate,
  }) => _album(id: id, name: name, createdAt: createdAt, linkedAt: linkedAt, startDate: startDate, endDate: endDate);

  final presentNull = _space(
    id: 'present-null',
    name: 'Present Null',
    createdAt: '2026-01-01T00:00:00Z',
    updatedAt: '2026-01-05T00:00:00Z',
    lastActivityAt: const Optional.present(null),
    memberCount: const Optional.present(null),
  );
  final hasMembers = _space(
    id: 'has-members',
    name: 'Has Members',
    createdAt: '2026-01-01T00:00:00Z',
    updatedAt: '2026-01-02T00:00:00Z',
    lastActivityAt: const Optional.present('2026-02-01T00:00:00Z'),
    memberCount: const Optional.present(3),
  );

  final oldNew = [
    a(id: 'old', name: 'Old', createdAt: DateTime.utc(2026, 1, 1), linkedAt: DateTime.utc(2026, 3, 1)),
    a(id: 'new', name: 'New', createdAt: DateTime.utc(2026, 2, 1), linkedAt: DateTime.utc(2026, 2, 2)),
  ];
  final recentOldest = [
    a(id: 'a', name: 'A', startDate: DateTime.utc(2026, 1, 5), endDate: DateTime.utc(2026, 1, 10)),
    a(id: 'b', name: 'B', startDate: DateTime.utc(2026, 1, 1), endDate: DateTime.utc(2026, 1, 20)),
  ];
  final emptyFull = [
    a(id: 'empty', name: 'Empty'),
    a(id: 'full', name: 'HasPhotos', startDate: DateTime.utc(2026, 1, 1), endDate: DateTime.utc(2026, 1, 10)),
  ];
  final none = [a(id: '1', name: 'One'), a(id: '2', name: 'Two'), a(id: '3', name: 'Three')];
  final sameDay = [
    a(id: 'z', name: 'Zebra', endDate: DateTime.utc(2026, 1, 10)),
    a(id: 'a', name: 'Antelope', endDate: DateTime.utc(2026, 1, 10)),
  ];
  final linked = DateTime.utc(2026, 4, 1);
  final bulk = [
    a(id: 'c', name: 'Charlie', linkedAt: linked),
    a(id: 'a', name: 'Alpha', linkedAt: linked),
    a(id: 'b', name: 'Bravo', linkedAt: linked),
  ];
  final one = [a(id: 'only', name: 'Only')];
  final filterItems = [
    a(id: '1', name: 'Italy 2022', endDate: DateTime.utc(2026, 1, 20)),
    a(id: '2', name: 'Alps Weekend', endDate: DateTime.utc(2026, 1, 10)),
  ];

  const sampleA = 'sample';
  const sampleS = 'spacesSample';
  return [
    c(aFilter, 'empty query returns all', [_albums(sample, '', name, false, dataset: sampleA)]),
    c(aFilter, 'whitespace-only query returns all', [_albums(sample, '   ', name, false, dataset: sampleA)]),
    c(aFilter, 'case-insensitive substring', [
      _albums(sample, 'ITA', name, false, dataset: sampleA),
      _albums(sample, '  2022  ', name, false, dataset: sampleA),
    ]),
    c(aFilter, 'diacritics are NOT folded', [
      _albums(sample, 'säch', name, false, dataset: sampleA),
      _albums(sample, 'SÄCH', name, false, dataset: sampleA),
      _albums(sample, 'sach', name, false, dataset: sampleA),
    ]),
    c(aFilter, 'no match on a non-empty list returns empty, source untouched', [
      _albums(sample, 'zzz-no-such-album', name, false, dataset: sampleA),
    ]),
    c(aFilter, 'query matching every item returns full list', [_albums(sample, 'a', name, false, dataset: sampleA)]),
    c(aFilter, 'regex-meta characters are treated literally, never as a pattern', [
      for (final q in ['.*', '(', r'\', '*', '.', '[a-z]']) _albums(sample, q, name, false, dataset: sampleA),
    ]),
    c(aDesc, 'matches a description when the name does not', [_albums(described, 'hiking', name, false)]),
    c(aDesc, 'description matching is case-insensitive and trimmed, like the name', [
      _albums(described, '  SUNDAY  ', name, false),
    ]),
    c(aDesc, 'name and description hits union without duplicating a row', [
      _albums(described, 'chamonix', name, false),
    ]),
    c(aDesc, 'a null description is skipped, not matched or thrown on', [
      _albums(described, 'city', name, false),
      _albums(described, 'zzz-no-such-text', name, false),
    ]),
    c(aDesc, 'descriptions are not diacritic-folded either', [
      _albums(accented, 'sächsische', name, false),
      _albums(accented, 'sachsische', name, false),
    ]),
    c(aSort, 'name: default asc, reversed desc', [
      _albums(sample, '', name, false, dataset: sampleA),
      _albums(sample, '', name, true, dataset: sampleA),
    ]),
    c(aSort, 'photoCount desc by default, reversed asc', [
      _albums(sample, '', SpaceAlbumSortMode.photoCount, false, dataset: sampleA),
      _albums(sample, '', SpaceAlbumSortMode.photoCount, true, dataset: sampleA),
    ]),
    c(aSort, 'recentlyLinked uses linkedAt, recentlyUpdated uses updatedAt (not swapped)', [
      _albums(sample, '', SpaceAlbumSortMode.recentlyLinked, false, dataset: sampleA),
      _albums(sample, '', SpaceAlbumSortMode.recentlyUpdated, false, dataset: sampleA),
      _albums(sample, '', SpaceAlbumSortMode.recentlyLinked, true, dataset: sampleA),
      _albums(sample, '', SpaceAlbumSortMode.recentlyUpdated, true, dataset: sampleA),
    ]),
    c(aSort, 'ties break deterministically by name then id', [
      _albums(sample, 'italy', SpaceAlbumSortMode.photoCount, false, dataset: sampleA),
      _albums(sample, 'duplicate', SpaceAlbumSortMode.photoCount, false, dataset: sampleA),
      _albums(sample, 'duplicate', SpaceAlbumSortMode.photoCount, false, dataset: sampleA),
    ]),
    c(aSort, 'search + sort compose: sort applies within the filtered subset', [
      _albums(sample, 'italy', SpaceAlbumSortMode.recentlyUpdated, false, dataset: sampleA),
      _albums(sample, '', SpaceAlbumSortMode.recentlyUpdated, false, dataset: sampleA),
    ]),
    c(aSort, 'empty list and single-item list do not throw', [
      _albums(<SpaceAlbum>[], '', name, false),
      _albums(single, '', SpaceAlbumSortMode.photoCount, true),
    ]),
    c(sFilter, 'empty query returns all', [_spaces(spacesSample, '', sname, false, dataset: sampleS)]),
    c(sFilter, 'whitespace-only query returns all', [_spaces(spacesSample, '   ', sname, false, dataset: sampleS)]),
    c(sFilter, 'case-insensitive substring', [_spaces(spacesSample, 'family', sname, false, dataset: sampleS)]),
    c(sFilter, 'no match on a non-empty list returns empty, source untouched', [
      _spaces(spacesSample, 'zzz-no-such-space', sname, false, dataset: sampleS),
    ]),
    c(sFilter, 'regex-meta characters are treated literally, never as a pattern', [
      for (final q in ['.*', '(', r'\', '*']) _spaces(spacesSample, q, sname, false, dataset: sampleS),
    ]),
    c(sSort, 'name: default asc, reversed desc', [
      _spaces(spacesSample, '', sname, false, dataset: sampleS),
      _spaces(spacesSample, '', sname, true, dataset: sampleS),
    ]),
    c(sSort, 'recentActivity: falls back updatedAt -> createdAt, reversed flips', [
      _spaces(spacesSample, '', SpaceSortMode.recentActivity, false, dataset: sampleS),
      _spaces(spacesSample, '', SpaceSortMode.recentActivity, true, dataset: sampleS),
    ]),
    c(sSort, 'dateCreated desc by default, reversed asc', [
      _spaces(spacesSample, '', SpaceSortMode.dateCreated, false, dataset: sampleS),
      _spaces(spacesSample, '', SpaceSortMode.dateCreated, true, dataset: sampleS),
    ]),
    c(sSort, 'members desc by default (absent treated as 0), ties break by name, reversed flips', [
      _spaces(spacesSample, '', SpaceSortMode.members, false, dataset: sampleS),
      _spaces(spacesSample, '', SpaceSortMode.members, true, dataset: sampleS),
    ]),
    c(sSort, 'photos desc by default (absent treated as 0), ties break by name, reversed flips', [
      _spaces(spacesSample, '', SpaceSortMode.photos, false, dataset: sampleS),
      _spaces(spacesSample, '', SpaceSortMode.photos, true, dataset: sampleS),
    ]),
    c(sSort, 'space with absent lastActivityAt/memberCount/assetCount does not throw and sorts stably', [
      for (final mode in SpaceSortMode.values)
        for (final reverse in [false, true]) _spaces(spacesSample, '', mode, reverse, dataset: sampleS),
    ]),
    c(sSort, 'empty list and single-item list do not throw', [
      _spaces(<SharedSpaceResponseDto>[], '', sname, false),
      _spaces([spacesSample.first], '', SpaceSortMode.photos, true),
    ]),
    c(
      sSort,
      'memberCount/lastActivityAt Optional.present(null) (explicit null, not absent) sorts as 0 / falls back '
      'without throwing',
      [
        for (final mode in SpaceSortMode.values) _spaces([presentNull, hasMembers], '', mode, false),
      ],
    ),
    c(parity, 'offers the seven contract options in order with the contract labels', [
      step('spaceAlbumSortModes', {}, {
        'order': SpaceAlbumSortMode.values.map((m) => m.name).toList(),
        'labels': SpaceAlbumSortMode.values.map((m) => m.label).toList(),
      }),
    ]),
    c(parity, 'defaults Title to ascending and every other option to descending', [
      for (final m in SpaceAlbumSortMode.values) _albumMode(m),
    ]),
    c(parity, 'Date created and Recently linked read different fields', [
      _albums(oldNew, '', SpaceAlbumSortMode.dateCreated, false),
      _albums(oldNew, '', SpaceAlbumSortMode.recentlyLinked, false),
    ]),
    c(parity, 'Most recent photo and Oldest photo read different fields', [
      _albums(recentOldest, '', SpaceAlbumSortMode.mostRecentPhoto, false),
      _albums(recentOldest, '', SpaceAlbumSortMode.oldestPhoto, false),
      _albums(recentOldest, '', SpaceAlbumSortMode.mostRecentPhoto, true),
      _albums(recentOldest, '', SpaceAlbumSortMode.oldestPhoto, true),
    ]),
    c(parity, 'albums with no photo dates sort last regardless of direction', [
      for (final mode in [SpaceAlbumSortMode.mostRecentPhoto, SpaceAlbumSortMode.oldestPhoto])
        for (final reverse in [false, true]) _albums(emptyFull, '', mode, reverse),
    ]),
    c(parity, 'keeps every album when none has photo dates', [
      _albums(none, '', SpaceAlbumSortMode.mostRecentPhoto, false),
    ]),
    c(parity, 'same-day albums fall through to the tie-break', [
      _albums(sameDay, '', SpaceAlbumSortMode.mostRecentPhoto, false),
    ]),
    c(parity, 'bulk-linked albums sharing a linkedAt tie-break by name then id', [
      _albums(bulk, '', SpaceAlbumSortMode.recentlyLinked, false),
    ]),
    c(parity, 'handles empty and single-item lists for every mode and direction', [
      for (final mode in SpaceAlbumSortMode.values)
        for (final reverse in [false, true]) ...[_albums(const [], '', mode, reverse), _albums(one, '', mode, reverse)],
    ]),
    c(parity, 'filters by query before sorting', [
      _albums(filterItems, 'alps', SpaceAlbumSortMode.mostRecentPhoto, false),
    ]),
    c(shape, 'SpaceAlbumSortMode carries storeIndex/label/defaultOrder and effectiveOrder', [
      for (final m in SpaceAlbumSortMode.values) ...[_albumMode(m), _albumMode(m, reverse: true)],
    ]),
    c(shape, 'SpaceSortMode carries storeIndex/label/defaultOrder and effectiveOrder', [
      for (final m in SpaceSortMode.values) ...[_spaceMode(m), _spaceMode(m, reverse: true)],
    ]),
  ];
}

/// Albums whose every field ranks differently, so no two sort modes (or a mode and its reverse) can give the same order.
final _modeAlbums = <SpaceAlbum>[
  // name, then the rank of the asset count, linked, updated, created, newest photo and oldest photo
  for (final (i, a) in [
    ('Delta', 2, 1, 3, 7, 1, 2),
    ('Alpha', 3, 7, 2, 3, 5, 4),
    ('Golf', 1, 4, 1, 2, 3, 3),
    ('Bravo', 4, 3, 7, 5, 4, 1),
    ('Echo', 7, 6, 5, 4, 6, 5),
    ('Charlie', 5, 5, 4, 6, 7, 7),
    ('Foxtrot', 6, 2, 6, 1, 2, 6),
  ].indexed)
    SpaceAlbum(
      id: 'm$i',
      name: a.$1,
      assetCount: a.$2 * 5,
      showInTimeline: true,
      linkedAt: DateTime.utc(2026, 1, a.$3),
      updatedAt: DateTime.utc(2026, 2, a.$4),
      createdAt: DateTime.utc(2026, 3, a.$5),
      endDate: DateTime.utc(2026, 4, a.$6),
      startDate: DateTime.utc(2026, 5, a.$7),
    ),
];

SharedSpaceResponseDto _modeSpace(String id, String name, int created, String? activity, int? members, int? assets) =>
    SharedSpaceResponseDto(
      id: id,
      name: name,
      createdAt: '2026-01-0${created}T00:00:00Z',
      updatedAt: '2026-02-0${created}T00:00:00Z',
      createdById: 'user-1',
      lastActivityAt: activity == null ? const Optional.absent() : Optional.present(activity),
      memberCount: members == null ? const Optional.absent() : Optional.present(members),
      assetCount: assets == null ? const Optional.absent() : Optional.present(assets),
    );

/// name, then the rank of created, last activity, members and photos
final _modeSpaces = <SharedSpaceResponseDto>[
  for (final (i, a) in [
    ('Delta', 1, 3, 4, 1),
    ('Alpha', 6, 5, 6, 6),
    ('Golf', 5, 2, 3, 3),
    ('Bravo', 2, 6, 5, 2),
    ('Echo', 4, 1, 2, 4),
    ('Charlie', 3, 4, 1, 5),
  ].indexed)
    _modeSpace('s$i', a.$1, a.$2, '2026-03-0${a.$3}T00:00:00Z', a.$4 * 3, a.$5 * 10),
];

/// Cases that exist only in the fixture: every mode and direction on one dataset, to prove the source cases can fail.
List<Map<String, Object?>> buildCollectionSortModeCases() => [
  fixtureCase(
    '[fixture-only]',
    ['filterAndSortSpaceAlbums'],
    'every sort mode and direction on one dataset',
    [
      for (final mode in SpaceAlbumSortMode.values)
        for (final reverse in [false, true]) _albums(_modeAlbums, '', mode, reverse),
    ],
  ),
  fixtureCase(
    '[fixture-only]',
    ['filterAndSortSpaces'],
    'every sort mode and direction on one dataset',
    [
      for (final mode in SpaceSortMode.values)
        for (final reverse in [false, true]) _spaces(_modeSpaces, '', mode, reverse),
    ],
  ),
];

void main() {
  final cases = buildCollectionSortCases();
  final modeCases = buildCollectionSortModeCases();

  test('no two sort modes, and no mode and its reverse, give the same order on the mode dataset', () {
    for (final c in modeCases) {
      final orders = <String, String>{};
      for (final s in (c['steps']! as List).cast<Map<String, Object?>>()) {
        final input = s['input']! as Map;
        final order = ((s['expected']! as Map)['ids']! as List).join(',');
        final who = '${input['mode']}${input['reverse'] == true ? ' reversed' : ''}';
        expect(
          orders[order],
          isNull,
          reason: '$who sorts exactly like ${orders[order]}: the fixture cannot tell them apart',
        );
        orders[order] = who;
      }
    }
  });

  test('every test of collection_sort_test.dart has exactly one fixture case', () {
    expectEveryTestRepresented(_sourceFile, cases);
  });

  test('the committed collection_sort fixture equals what the Dart code computes', () {
    expectFixture('collection_sort/collection_sort.json', {
      'format': fixtureFormat,
      'suite': 'collection_sort',
      'source': _source,
      'notes':
          'Strings sort case-insensitively with no diacritic folding. Dates are ISO-8601 UTC. In a space, an absent '
          'key is Optional.absent() and null is Optional.present(null). {"dataset": name} refers to datasets[name].',
      'datasets': {'sample': sample.map(_albumJson).toList(), 'spacesSample': spacesSample.map(_spaceJson).toList()},
      'cases': [...cases, ...modeCases],
    });
  });
}
