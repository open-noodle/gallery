import 'dart:async';

import 'package:hooks_riverpod/hooks_riverpod.dart';
import 'package:immich_mobile/domain/models/timeline.model.dart';
import 'package:immich_mobile/domain/models/timeline_temporal_scope.model.dart';
import 'package:immich_mobile/domain/services/timeline.service.dart';
import 'package:immich_mobile/gallery/search/search.providers.dart';
import 'package:immich_mobile/gallery/search/search_scope.dart';
import 'package:immich_mobile/gallery/search/search_state.model.dart';
import 'package:immich_mobile/gallery/search/search_timeline.dart';
import 'package:openapi/api.dart' as api;

/// A timeline read from the server's month buckets (`/timeline/buckets` and `/timeline/bucket`) instead of the local
/// database, for a Space the super-administrator is not a member of: the phone never syncs those photos. It is
/// search's browse mode with fixed parameters (a Space, a linked album, a Space person), so grouping, the Years/Months
/// zoom, selection and the asset viewer behave as on any other timeline, and the viewer completes an opened photo
/// from `GET /assets/{id}` (completeSearchResultInViewer).
TimelineService serverTimelineService(
  Ref ref,
  SearchParams params, {
  required GroupAssetsBy groupBy,
  required TimelineTemporalScope temporalScope,
}) {
  final repository = ref.watch(gallerySearchRepositoryProvider);
  completeSearchResultInViewer(ref, repository);

  // Registered now, not after the buckets arrive: a provider may be disposed while they are on their way.
  SearchTimelineFeed? feed;
  SearchTimelineSource? timelineSource;
  ref.onDispose(() {
    unawaited(timelineSource?.dispose());
    unawaited(feed?.dispose());
  });

  final source = () async {
    List<api.TimeBucketsResponseDto> buckets;
    try {
      buckets = await repository.timeBuckets(params, sort: SearchSort.newest);
    } catch (_) {
      buckets = const [];
    }
    final results = SearchResults(
      source: SearchResultsSource.timeline,
      buckets: buckets,
      total: buckets.fold<int>(0, (sum, bucket) => sum + bucket.count),
      params: params,
    );
    final created = SearchTimelineFeed(initial: results, repository: repository, loadNextPage: () async {});
    feed = created;
    return timelineSource = SearchTimelineSource(created, groupBy: groupBy, temporalScope: temporalScope);
  }();

  return TimelineService((
    bucketSource: () async* {
      yield* (await source).query.bucketSource();
    },
    assetSource: (offset, count) async => (await source).query.assetSource(offset, count),
    origin: TimelineOrigin.remoteSpace,
  ));
}
