// Exporter for gallery-android/fixtures/scroll_drain/scroll_drain.json. Mirrors every case of
// test/presentation/widgets/timeline/scroll_drain_test.dart (that file is not edited): inputs are the ones the Dart test
// uses, `expected` is what the Dart code returns when this test runs. Re-record: NATIVE_FIXTURES_RECORD=1.
import 'package:flutter_test/flutter_test.dart';
import 'package:hooks_riverpod/hooks_riverpod.dart';
import 'package:immich_mobile/domain/models/timeline.model.dart';
import 'package:immich_mobile/domain/models/timeline_grouping.model.dart';
import 'package:immich_mobile/presentation/widgets/timeline/fixed/segment.model.dart';
import 'package:immich_mobile/presentation/widgets/timeline/overview/overview_segment.model.dart';
import 'package:immich_mobile/presentation/widgets/timeline/scroll_drain.dart';
import 'package:immich_mobile/presentation/widgets/timeline/segment.model.dart';

import 'fixture_support.dart';

const _source = 'mobile/test/presentation/widgets/timeline/scroll_drain_test.dart';
const _sourceFile = 'test/presentation/widgets/timeline/scroll_drain_test.dart';
const _maxAttempts = 180;

FixedSegment _fixedSegment() => FixedSegment(
  firstIndex: 0,
  lastIndex: 1,
  startOffset: 0,
  endOffset: 100,
  firstAssetIndex: 0,
  bucket: TimeBucket(date: DateTime(2026, 4, 3), assetCount: 1),
  tileHeight: 100,
  columnCount: 4,
  headerExtent: 40,
  spacing: 2,
  header: HeaderType.day,
);

TimelineOverviewSegment _overviewSegment() => TimelineOverviewSegment(
  firstIndex: 0,
  lastIndex: 0,
  startOffset: 0,
  endOffset: 100,
  firstAssetIndex: 0,
  bucket: TimeBucket(date: DateTime(2026, 1), assetCount: 12),
  mode: TimelineOverviewMode.years,
  header: HeaderType.none,
);

/// Dates are naive local calendar dates, `yyyy-MM-ddTHH:mm:ss`, no zone: only year, month and day are compared.
String _naive(DateTime d) => d.toIso8601String().split('.').first;

Map<String, Object?> _decide({
  bool hasPending = true,
  bool segmentsLoaded = true,
  bool laidOut = true,
  bool segmentMatched = true,
  bool isOverviewTimeline = false,
  int attempts = 0,
  String? pendingSpaceId,
  String? timelineSpaceId,
  String? note,
}) {
  final action = decideScrollDrain(
    hasPending: hasPending,
    segmentsLoaded: segmentsLoaded,
    laidOut: laidOut,
    segmentMatched: segmentMatched,
    isOverviewTimeline: isOverviewTimeline,
    attempts: attempts,
    maxAttempts: _maxAttempts,
    pendingSpaceId: pendingSpaceId,
    timelineSpaceId: timelineSpaceId,
  );
  return step(
    'decideScrollDrain',
    {
      'hasPending': hasPending,
      'segmentsLoaded': segmentsLoaded,
      'laidOut': laidOut,
      'segmentMatched': segmentMatched,
      'isOverviewTimeline': isOverviewTimeline,
      'attempts': attempts,
      'maxAttempts': _maxAttempts,
      'pendingSpaceId': pendingSpaceId,
      'timelineSpaceId': timelineSpaceId,
    },
    {'action': action.name},
    note: note,
  );
}

Map<String, Object?> _find(List<DateTime?> dates, DateTime target) => step(
  'findMatchingSegmentIndex',
  {'segmentDates': dates.map((d) => d == null ? null : _naive(d)).toList(), 'target': _naive(target)},
  {'index': findMatchingSegmentIndex(dates, target)},
);

Map<String, Object?> _overview(List<Segment>? segments, List<String>? kinds) =>
    step('segmentsAreOverview', {'segments': kinds}, {'isOverview': segmentsAreOverview(segments)});

Map<String, Object?> _drainable(String state, AsyncValue<List<Segment>> value, {List<String>? segments, String? note}) {
  final result = drainableSegments(value);
  return step(
    'drainableSegments',
    {'state': state, 'segments': segments},
    {'segments': result == null ? null : segments},
    note: note,
  );
}

Map<String, Object?> _resolve({bool stillMounted = true, bool stillHasClients = true, bool targetUnchanged = true}) {
  final outcome = decideScrollResolve(
    stillMounted: stillMounted,
    stillHasClients: stillHasClients,
    targetUnchanged: targetUnchanged,
  );
  return step(
    'decideScrollResolve',
    {'stillMounted': stillMounted, 'stillHasClients': stillHasClients, 'targetUnchanged': targetUnchanged},
    {'outcome': outcome.name},
  );
}

Map<String, Object?> _case(String group, String name, List<Map<String, Object?>> steps, {String? note}) =>
    fixtureCase(_source, [group], name, steps, note: note);

List<Map<String, Object?>> buildScrollDrainCases() {
  const g1 = 'decideScrollDrain';
  const g2 = 'findMatchingSegmentIndex';
  const g3 = 'segmentsAreOverview';
  const g4 = 'drainableSegments';
  const g5 = 'decideScrollResolve';
  final searchSegments = [_fixedSegment()];
  final refreshing = const AsyncLoading<List<Segment>>().copyWithPrevious(AsyncData(searchSegments));

  return [
    _case(g1, 'leaves a Space-scoped request alone on the personal timeline', [_decide(pendingSpaceId: 'space-1')]),
    _case(g1, 'leaves a personal-timeline request alone on a Space timeline', [_decide(timelineSpaceId: 'space-1')]),
    _case(g1, 'leaves a Space-scoped request alone on a different Space timeline', [
      _decide(pendingSpaceId: 'space-1', timelineSpaceId: 'space-2'),
    ]),
    _case(g1, 'scrolls on the Space timeline the request names', [
      _decide(pendingSpaceId: 'space-1', timelineSpaceId: 'space-1'),
    ]),
    _case(g1, 'never gives up a request addressed to another timeline, however long it sits', [
      _decide(pendingSpaceId: 'space-1', attempts: _maxAttempts + 5),
    ]),
    _case(g1, 'does nothing when there is no pending request', [_decide(hasPending: false)]),
    _case(g1, 'scrolls only when segments are loaded, laid out, and a segment matches', [_decide()]),
    _case(g1, 'retries instead of scrolling while the scroll view is not laid out yet', [_decide(laidOut: false)]),
    _case(g1, 'retries while segments are still loading', [_decide(segmentsLoaded: false)]),
    _case(g1, 'retries while no matching segment has appeared yet', [_decide(segmentMatched: false)]),
    _case(g1, 'keeps retrying right up to the attempt budget', [_decide(laidOut: false, attempts: _maxAttempts - 1)]),
    _case(g1, 'gives up once the attempt budget is exhausted so a stale request cannot leak', [
      _decide(laidOut: false, attempts: _maxAttempts),
      _decide(segmentMatched: false, attempts: _maxAttempts + 5),
    ]),
    _case(g1, 'a ready request still scrolls even past the budget (never needed to give up)', [
      _decide(attempts: _maxAttempts + 5),
    ]),
    _case(g1, 'is idle with no pending request regardless of grouping or attempts', [
      _decide(hasPending: false, isOverviewTimeline: true),
      _decide(hasPending: false, isOverviewTimeline: true, laidOut: false, attempts: _maxAttempts + 1),
    ]),
    _case(g1, 'never scrolls while the timeline renders overview cards', [_decide(isOverviewTimeline: true)]),
    _case(g1, 'switches to day grouping while an overview timeline is still loading', [
      _decide(isOverviewTimeline: true, segmentsLoaded: false),
      _decide(isOverviewTimeline: true, laidOut: false),
    ]),
    _case(g1, 'keeps switching right up to the attempt budget', [
      _decide(isOverviewTimeline: true, attempts: _maxAttempts - 1),
    ]),
    _case(g1, 'gives up rather than switching forever when the grouping write never lands', [
      _decide(isOverviewTimeline: true, attempts: _maxAttempts),
      _decide(isOverviewTimeline: true, attempts: _maxAttempts + 5),
    ]),
    _case(g2, 'returns null for an empty timeline', [_find(const [], DateTime(2026, 5, 30))]),
    _case(g2, 'returns null when no segment shares the target month', [
      _find([DateTime(2026, 4, 1), DateTime(2026, 6, 1)], DateTime(2026, 5, 30)),
    ]),
    _case(g2, 'matches a monthly bucket via the month fallback for a mid-month asset', [
      _find([DateTime(2026, 6, 1), DateTime(2026, 5, 1), DateTime(2026, 4, 1)], DateTime(2026, 5, 30, 14, 22)),
    ]),
    _case(g2, 'prefers an exact day match over a same-month bucket', [
      _find([DateTime(2026, 5, 1), DateTime(2026, 5, 30)], DateTime(2026, 5, 30)),
    ]),
    _case(g2, 'returns the first matching segment when several share the month', [
      _find([DateTime(2026, 5, 1), DateTime(2026, 5, 1)], DateTime(2026, 5, 15)),
    ]),
    _case(g2, 'skips non-time-bucket segments (null dates)', [
      _find([null, DateTime(2026, 5, 1), null], DateTime(2026, 5, 30)),
    ]),
    _case(g2, 'matches the same month across day/time but not across year', [
      _find([DateTime(2025, 5, 1), DateTime(2026, 5, 1)], DateTime(2026, 5, 9)),
    ]),
    _case(g3, 'null segments are not an overview', [_overview(null, null)]),
    _case(g3, 'an empty segment list is not an overview', [_overview(const [], const [])]),
    _case(g3, 'fixed segments only are not an overview', [
      _overview([_fixedSegment(), _fixedSegment()], ['fixed', 'fixed']),
    ]),
    _case(g3, 'a list of overview segments is an overview', [
      _overview([_overviewSegment(), _overviewSegment()], ['overview', 'overview']),
    ]),
    _case(g3, 'a mixed list containing one overview segment is an overview', [
      _overview([_fixedSegment(), _overviewSegment()], ['fixed', 'overview']),
    ]),
    _case(g4, 'serves the segments of a settled stream', [
      _drainable('data', AsyncData(searchSegments), segments: ['fixed']),
    ]),
    _case(g4, 'has nothing to drain before the first segments arrive', [_drainable('loading', const AsyncLoading())]),
    _case(g4, 'withholds the previous timeline segments while the stream is refreshing', [
      _drainable(
        'loading_with_previous',
        refreshing,
        segments: ['fixed'],
        note: 'The stale value is still served by the framework; the drain must not act on it (#898).',
      ),
    ]),
    _case(g4, 'has nothing to drain when the stream failed', [
      _drainable('error', AsyncError(Exception('boom'), StackTrace.empty)),
    ]),
    _case(g5, 'proceeds when nothing changed during the await', [_resolve()]),
    _case(g5, 'abandons when the widget unmounted during the await', [_resolve(stillMounted: false)]),
    _case(g5, 'abandons when the scroll controller lost its clients during the await', [
      _resolve(stillHasClients: false),
    ]),
    _case(g5, 'abandons a stale resolution when a newer request replaced the target', [
      _resolve(targetUnchanged: false),
    ]),
    _case(g5, 'unmounting dominates staleness so nothing touches a dead controller', [
      _resolve(stillMounted: false, targetUnchanged: false),
      _resolve(stillHasClients: false, targetUnchanged: false),
    ]),
  ];
}

/// Cases that exist only in the fixture: the exhaustive grids that prove the source cases can fail.
List<Map<String, Object?>> buildScrollDrainGrid() {
  const spaces = <(String?, String?)>[
    (null, null),
    ('space-1', 'space-1'),
    ('space-1', 'space-2'),
    ('space-1', null),
    (null, 'space-1'),
  ];
  final bools = [false, true];
  final drain = [
    for (final pending in bools)
      for (final loaded in bools)
        for (final laidOut in bools)
          for (final matched in bools)
            for (final overview in bools)
              for (final attempts in [0, _maxAttempts - 1, _maxAttempts, _maxAttempts + 5])
                for (final (pendingSpace, timelineSpace) in spaces)
                  _decide(
                    hasPending: pending,
                    segmentsLoaded: loaded,
                    laidOut: laidOut,
                    segmentMatched: matched,
                    isOverviewTimeline: overview,
                    attempts: attempts,
                    pendingSpaceId: pendingSpace,
                    timelineSpaceId: timelineSpace,
                  ),
  ];
  final resolve = [
    for (final mounted in bools)
      for (final clients in bools)
        for (final unchanged in bools)
          _resolve(stillMounted: mounted, stillHasClients: clients, targetUnchanged: unchanged),
  ];
  return [
    fixtureCase('[fixture-only]', ['decideScrollDrain'], 'every input combination', drain),
    fixtureCase('[fixture-only]', ['decideScrollResolve'], 'every input combination', resolve),
  ];
}

void main() {
  final cases = buildScrollDrainCases();
  final grid = buildScrollDrainGrid();

  test('the exhaustive grid reaches every outcome and every input decides some outcome', () {
    final steps = (grid[0]['steps']! as List).cast<Map<String, Object?>>();
    final actions = steps.map((s) => (s['expected']! as Map)['action']).toSet();
    expect(
      actions,
      ScrollDrainAction.values.map((a) => a.name).toSet(),
      reason: 'an action no step produces cannot fail',
    );

    String key(Map input, String skip) =>
        (input.entries.where((e) => e.key != skip).map((e) => '${e.key}=${e.value}').toList()..sort()).join('|');
    final inputs = (steps.first['input']! as Map).keys.where((k) => k != 'maxAttempts');
    for (final name in inputs) {
      final seen = <String, Set<Object?>>{};
      for (final s in steps) {
        (seen[key(s['input']! as Map, name)] ??= {}).add((s['expected']! as Map)['action']);
      }
      expect(
        seen.values.any((outcomes) => outcomes.length > 1),
        isTrue,
        reason: 'no step pair shows that $name matters',
      );
    }
    final resolve = (grid[1]['steps']! as List).cast<Map<String, Object?>>();
    expect(
      resolve.map((s) => (s['expected']! as Map)['outcome']).toSet(),
      ScrollResolveOutcome.values.map((o) => o.name).toSet(),
    );
  });

  test('every test of scroll_drain_test.dart has exactly one fixture case', () {
    expectEveryTestRepresented(_sourceFile, cases);
  });

  test('the committed scroll_drain fixture equals what the Dart code computes', () {
    expectFixture('scroll_drain/scroll_drain.json', {
      'format': fixtureFormat,
      'suite': 'scroll_drain',
      'source': _source,
      'notes': 'Dates are naive local calendar dates (no zone); enums are their Dart names.',
      'cases': [...cases, ...grid],
    });
  });
}
