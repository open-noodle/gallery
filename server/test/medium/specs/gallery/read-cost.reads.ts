import { createHash } from 'node:crypto';
import { SearchSuggestionType } from 'src/dtos/search.dto.js';
import { AssetVisibility, CalendarHeatmapType, SharingDirection, SyncRequestType, TimeBucketSize } from 'src/enum.js';
import { searchOptionsDimensions } from 'src/gallery/dtos/search.dto.js';
import { CleanupService } from 'src/gallery/services/cleanup.service.js';
import { GalleryAssetService } from 'src/gallery/services/gallery-asset.service.js';
import { GalleryPeopleService } from 'src/gallery/services/gallery-people.service.js';
import { GallerySearchService } from 'src/gallery/services/gallery-search.service.js';
import { ActivityService } from 'src/services/activity.service.js';
import { AlbumService } from 'src/services/album.service.js';
import { AssetFileService } from 'src/services/asset-file.service.js';
import { AssetMediaService } from 'src/services/asset-media.service.js';
import { AssetService } from 'src/services/asset.service.js';
import { DownloadService } from 'src/services/download.service.js';
import { DuplicateService } from 'src/services/duplicate.service.js';
import { LibraryManifestService } from 'src/services/library-manifest.service.js';
import { MapService } from 'src/services/map.service.js';
import { MemoryService } from 'src/services/memory.service.js';
import { NotificationService } from 'src/services/notification.service.js';
import { PartnerService } from 'src/services/partner.service.js';
import { PersonService } from 'src/services/person.service.js';
import { SearchService } from 'src/services/search.service.js';
import { SharedLinkService } from 'src/services/shared-link.service.js';
import { SharedSpaceService } from 'src/services/shared-space.service.js';
import { StackService } from 'src/services/stack.service.js';
import { TagService } from 'src/services/tag.service.js';
import { TimelineService } from 'src/services/timeline.service.js';
import { UserService } from 'src/services/user.service.js';
import { ViewService } from 'src/services/view.service.js';
import { SyncTestContext } from 'test/medium.factory.js';
import { DAY, LibraryWorld, MONTH, taken } from 'test/medium/specs/gallery/read-cost.fixtures.js';
import { SYNC_TYPES, SweepContext, streamSync } from 'test/medium/specs/gallery/space-read-sweep.fixtures.js';
import { Reads, filters } from 'test/medium/specs/gallery/space-read-sweep.reads.js';

// What each viewer of read-cost.fixtures.ts can open. The Space member's reads are the ones of the Space read sweep.

const Month = TimeBucketSize.Month;
const Day = TimeBucketSize.Day;
const Timeline = AssetVisibility.Timeline;

const syncReads = (
  sync: SyncTestContext,
  { newSession, syncedSession }: Pick<LibraryWorld['personal'], 'newSession' | 'syncedSession'>,
  types: SyncRequestType[],
): Reads => ({
  ...Object.fromEntries(types.map((type) => [`sync: ${type}`, () => streamSync(sync, newSession, [type])])),
  'sync: progress': () => sync.sut.getAcks(syncedSession),
  'sync: nothing new': () => streamSync(sync, syncedSession, types),
});

const personalReads = (ctx: SweepContext, sync: SyncTestContext, world: LibraryWorld['personal']): Reads => {
  const { auth, library } = world;
  const { assetIds, personIds, tagId, albumId, memoryId, stackId, userId } = library;
  const [assetId] = assetIds;
  const [personId] = personIds;
  const timeline = ctx.getService(TimelineService);
  const search = ctx.getService(SearchService);
  const spaces = ctx.getService(SharedSpaceService);
  const albums = ctx.getService(AlbumService);
  const assets = ctx.getService(AssetService);
  const people = ctx.getService(PersonService);
  const galleryPeople = ctx.getService(GalleryPeopleService);
  const memories = ctx.getService(MemoryService);
  const tags = ctx.getService(TagService);
  const view = ctx.getService(ViewService);
  const stacks = ctx.getService(StackService);
  const cleanup = ctx.getService(CleanupService);
  const galleryAssets = ctx.getService(GalleryAssetService);
  const own = { userId, visibility: Timeline };

  const filtered: Reads = {};
  for (const [name, { people: count, after, type, ...rest }] of Object.entries(filters({ tagId, ownerId: userId }))) {
    const who = count && { personIds: personIds.slice(0, count) };
    const timelineDto = {
      ...own,
      ...rest,
      ...who,
      ...(after && { takenAfter: after.toISOString() }),
      ...(type && { type }),
    };
    const searchDto = { ...rest, ...who, ...(after && { takenAfter: after }), ...(type && { type }) };
    const panelDto = { ...rest, ...who, ...(after && { takenAfter: after }), ...(type && { mediaType: type }) };
    Object.assign(filtered, {
      [`own: buckets of ${name}`]: () => timeline.getTimeBuckets(auth, timelineDto),
      [`own: one month of ${name}`]: () =>
        timeline.getTimeBucket(auth, { ...timelineDto, bucketSize: Month, timeBucket: MONTH }),
      [`own: filter suggestions of ${name}`]: () => search.getFilterSuggestions(auth, panelDto),
      [`own: search of ${name}`]: () => search.searchMetadata(auth, { ...searchDto, size: 100 }),
      [`own: search statistics of ${name}`]: () => search.searchStatistics(auth, searchDto),
      [`own: filtered map of ${name}`]: () => spaces.getFilteredMapMarkers(auth, panelDto),
    });
  }

  return {
    'own: buckets by month': () => timeline.getTimeBuckets(auth, { ...own, bucketSize: Month, withStacked: true }),
    'own: buckets by day': () => timeline.getTimeBuckets(auth, { ...own, bucketSize: Day, withStacked: true }),
    'own: one month': () => timeline.getTimeBucket(auth, { ...own, bucketSize: Month, timeBucket: MONTH }),
    'own: one day': () => timeline.getTimeBucket(auth, { ...own, bucketSize: Day, timeBucket: DAY }),
    'own: covers': () => timeline.getTimeBucketCovers(auth, { ...own, bucketSize: Month, timeBuckets: [MONTH] }),
    'own: archive': () => timeline.getTimeBuckets(auth, { userId, visibility: AssetVisibility.Archive }),
    'own: trash': () => timeline.getTimeBuckets(auth, { userId, isTrashed: true }),
    ...filtered,
    'own: filter suggestions': () => search.getFilterSuggestions(auth, {}),
    'own: tag suggestions': () => search.getTagSuggestions(auth, {}),
    // A new service per call, as in the Space sweep: it caches unfiltered results.
    'own: search options': () =>
      ctx.getService(GallerySearchService).getSearchOptions(auth, {
        visibility: Timeline,
        dimensions: [...searchOptionsDimensions],
      }),
    'own: search options availability': () =>
      ctx.getService(GallerySearchService).getSearchOptions(auth, { visibility: Timeline }),
    ...Object.fromEntries(
      Object.values(SearchSuggestionType).map((type) => [
        `own: ${type} list`,
        () => search.getSearchSuggestions(auth, { type }),
      ]),
    ),
    'own: search': () => search.searchMetadata(auth, { size: 100 }),
    'own: search V3': () => search.searchMetadata(auth, { size: 100, filter: {} }),
    'own: search page 10': () => search.searchMetadata(auth, { size: 100, page: 10 }),
    'own: search by file name': () => search.searchMetadata(auth, { size: 100, originalFileName: '123' }),
    'own: search by description': () => search.searchMetadata(auth, { size: 100, description: 'beach' }),
    'own: search by text in photos': () => search.searchMetadata(auth, { size: 100, ocr: 'receipt 100' }),
    'own: search statistics': () => search.searchStatistics(auth, {}),
    'own: search random': () => search.searchRandom(auth, { size: 100 }),
    'own: search large files': () => search.searchLargeAssets(auth, { size: 100, minFileSize: 0 }),
    'own: search people': () => search.searchPerson(auth, { name: 'person 1' }),
    'own: explore': () => search.getExploreData(auth),
    'own: places': () => search.getAssetsByCity(auth),
    'own: map': () => ctx.getService(MapService).getMapMarkers(auth, {}),
    'own: people': () => people.getAll(auth, { page: 1, size: 500 }),
    'own: people statistics': () => galleryPeople.getPeopleStatistics(auth, { page: 1, size: 500 }),
    'own: people face statistics': () => galleryPeople.getPeopleFaceStatistics(auth, { page: 1, size: 500 }),
    'own: person detail': () => people.getById(auth, personId),
    'own: person statistics': () => people.getStatistics(auth, personId),
    'own: person faces': () => galleryPeople.getFacesForPicker(auth, personId, { page: 1, size: 50 }),
    'own: tags': () => tags.getAll(auth),
    'own: tag detail': () => tags.get(auth, tagId),
    'own: tags of all photos': () => tags.getAllForAssets(auth, assetIds),
    'own: folders': () => view.getUniqueOriginalPaths(auth),
    'own: one folder': () => view.getAssetsByOriginalPath(auth, '/personal/5'),
    'own: memories': () => memories.search(auth, {}),
    'own: memory statistics': () => memories.statistics(auth, {}),
    'own: memory detail': () => memories.get(auth, memoryId),
    'own: stacks': () => stacks.search(auth, {}),
    'own: stack detail': () => stacks.get(auth, stackId),
    'own: duplicates': () => ctx.getService(DuplicateService).getDuplicates(auth),
    'own: albums': () => albums.getAll(auth, {}),
    'own: album names': () => albums.getNames(auth),
    'own: album statistics': () => albums.getStatistics(auth),
    'own: album detail': () => albums.get(auth, albumId),
    'own: album buckets': () => timeline.getTimeBuckets(auth, { albumId, withStacked: true }),
    'own: album filter suggestions': () => search.getFilterSuggestions(auth, { albumId }),
    'own: photo detail': () => assets.get(auth, assetId),
    'own: photo text': () => assets.getOcr(auth, assetId),
    'own: photo metadata': () => assets.getMetadata(auth, assetId),
    'own: photo files': () => ctx.getService(AssetFileService).search(auth, { assetId }),
    'own: photo adjustments': () => galleryAssets.getAdjust(auth, assetId),
    'own: photo edits': () => assets.getAssetEdits(auth, assetId),
    'own: photo faces': () => people.getFacesById(auth, { id: assetId }),
    'own: photo statistics': () => assets.getStatistics(auth, {}),
    'own: photo albums': () => albums.getAll(auth, { assetId }),
    'own: editable of all photos': () => galleryAssets.getEditable(auth, { assetIds }),
    'own: spaces of all photos': () => galleryAssets.getSpaces(auth, { assetIds }),
    'own: download everything': () => ctx.getService(DownloadService).getDownloadInfo(auth, { userId }),
    'own: download by id': () => ctx.getService(DownloadService).getDownloadInfo(auth, { assetIds }),
    'own: calendar heatmap': () =>
      ctx.getService(UserService).getCalendarHeatmap(auth, { type: CalendarHeatmapType.Taken }),
    'own: upload check of all photos': () =>
      ctx.getService(AssetMediaService).bulkUploadCheck(auth, {
        assets: assetIds.map((id) => ({ id, checksum: createHash('sha1').update(id).digest('hex') })),
      }),
    'own: library manifest': () => ctx.getService(LibraryManifestService).getManifest(auth, userId),
    'own: notifications': () => ctx.getService(NotificationService).search(auth, {}),
    'own: shared links': () => ctx.getService(SharedLinkService).getAll(auth, {}),
    'own: partners': () => ctx.getService(PartnerService).search(auth, { direction: SharingDirection.SharedWith }),
    'own: shared spaces': () => spaces.getAll(auth),
    'own: cleanup large files': () => cleanup.getQueue(auth, 'space_hogs', { minSize: 0 }),
    'own: cleanup screenshots': () => cleanup.getQueue(auth, 'screenshots', {}),
    'own: cleanup blurry photos': () => cleanup.getQueue(auth, 'blurry', {}),
    'own: cleanup bursts': () => cleanup.getQueue(auth, 'bursts', {}),
    'own: cleanup large files count': () => cleanup.getQueueCount(auth, 'space_hogs', { minSize: 0 }),
    'own: cleanup bursts count': () => cleanup.getQueueCount(auth, 'bursts', {}),
    'own: cleanup duplicates count': () => cleanup.getQueueCount(auth, 'duplicates', {}),
    'own: cleanup trash': () => cleanup.getTrash(auth),
    'own: cleanup calendar': () => cleanup.getCalendar(auth, 'UTC'),
    'own: cleanup rewind photos': () => cleanup.getRewindAssets(auth, 615, new Date(taken).getUTCFullYear()),
    'own: cleanup rewind': () => cleanup.getRewindYears(auth, 615),
    ...syncReads(sync, world, SYNC_TYPES),
  };
};

const PARTNER_SYNC = SYNC_TYPES.filter((type) => type.startsWith('Partner'));
const ALBUM_SYNC = SYNC_TYPES.filter((type) => type.startsWith('Album'));

const partnerReads = (ctx: SweepContext, sync: SyncTestContext, world: LibraryWorld['partner']): Reads => {
  const { auth, library, shared } = world;
  const timeline = ctx.getService(TimelineService);
  const assets = ctx.getService(AssetService);
  const together = { userId: library.userId, visibility: Timeline, withPartners: true };
  const theirs = { userId: shared.userId, visibility: Timeline };
  const [assetId] = shared.assetIds;

  return {
    'partner: buckets by month': () =>
      timeline.getTimeBuckets(auth, { ...together, bucketSize: Month, withStacked: true }),
    'partner: buckets by day': () => timeline.getTimeBuckets(auth, { ...together, bucketSize: Day, withStacked: true }),
    'partner: one month': () => timeline.getTimeBucket(auth, { ...together, bucketSize: Month, timeBucket: MONTH }),
    'partner: one day': () => timeline.getTimeBucket(auth, { ...together, bucketSize: Day, timeBucket: DAY }),
    'partner: buckets of the partner': () => timeline.getTimeBuckets(auth, { ...theirs, bucketSize: Month }),
    'partner: one month of the partner': () =>
      timeline.getTimeBucket(auth, { ...theirs, bucketSize: Month, timeBucket: MONTH }),
    'partner: search': () => ctx.getService(SearchService).searchMetadata(auth, { size: 100 }),
    'partner: search statistics': () => ctx.getService(SearchService).searchStatistics(auth, {}),
    'partner: filter suggestions': () => ctx.getService(SearchService).getFilterSuggestions(auth, {}),
    'partner: explore': () => ctx.getService(SearchService).getExploreData(auth),
    'partner: search options': () =>
      ctx.getService(GallerySearchService).getSearchOptions(auth, {
        withPartners: true,
        visibility: Timeline,
        dimensions: [...searchOptionsDimensions],
      }),
    'partner: map': () => ctx.getService(MapService).getMapMarkers(auth, { withPartners: true }),
    'partner: photo detail': () => assets.get(auth, assetId),
    'partner: photo faces': () => ctx.getService(PersonService).getFacesById(auth, { id: assetId }),
    'partner: download by id': () =>
      ctx.getService(DownloadService).getDownloadInfo(auth, { assetIds: shared.assetIds }),
    'partner: list': () => ctx.getService(PartnerService).search(auth, { direction: SharingDirection.SharedWith }),
    ...syncReads(sync, world, PARTNER_SYNC),
  };
};

const albumReads = (ctx: SweepContext, sync: SyncTestContext, world: LibraryWorld['album']): Reads => {
  const { auth, shared } = world;
  const { albumId } = shared;
  const timeline = ctx.getService(TimelineService);
  const search = ctx.getService(SearchService);
  const albums = ctx.getService(AlbumService);
  const activities = ctx.getService(ActivityService);

  return {
    'shared album: list': () => albums.getAll(auth, {}),
    'shared album: names': () => albums.getNames(auth),
    'shared album: statistics': () => albums.getStatistics(auth),
    'shared album: detail': () => albums.get(auth, albumId),
    'shared album: contributions': () => albums.getContributions(auth, albumId),
    'shared album: map': () => albums.getMapMarkers(auth, albumId),
    'shared album: buckets by month': () =>
      timeline.getTimeBuckets(auth, { albumId, bucketSize: Month, withStacked: true }),
    'shared album: buckets by day': () =>
      timeline.getTimeBuckets(auth, { albumId, bucketSize: Day, withStacked: true }),
    'shared album: one month': () => timeline.getTimeBucket(auth, { albumId, bucketSize: Month, timeBucket: MONTH }),
    'shared album: filter suggestions': () => search.getFilterSuggestions(auth, { albumId }),
    'shared album: tag suggestions': () => search.getTagSuggestions(auth, {}),
    'shared album: search options': () =>
      ctx.getService(GallerySearchService).getSearchOptions(auth, {
        albumIds: [albumId],
        dimensions: [...searchOptionsDimensions],
      }),
    'shared album: search': () => search.searchMetadata(auth, { albumIds: [albumId], size: 100 }),
    'shared album: search statistics': () => search.searchStatistics(auth, { albumIds: [albumId] }),
    'shared album: activities': () => activities.getAll(auth, { albumId }),
    'shared album: activity statistics': () => activities.getStatistics(auth, { albumId }),
    'shared album: download info': () => ctx.getService(DownloadService).getDownloadInfo(auth, { albumId }),
    'shared album: world map': () => ctx.getService(MapService).getMapMarkers(auth, { withSharedAlbums: true }),
    ...syncReads(sync, world, ALBUM_SYNC),
  };
};

const linkReads = (ctx: SweepContext, { albumAuth, photosAuth, shared, photoIds }: LibraryWorld['link']): Reads => {
  const { albumId } = shared;
  const timeline = ctx.getService(TimelineService);
  const links = ctx.getService(SharedLinkService);
  const albums = ctx.getService(AlbumService);
  const download = ctx.getService(DownloadService);

  return {
    'album link: open': () => links.getMine(albumAuth, []),
    'album link: detail': () => albums.get(albumAuth, albumId),
    'album link: buckets': () => timeline.getTimeBuckets(albumAuth, { albumId, bucketSize: Month }),
    'album link: one month': () => timeline.getTimeBucket(albumAuth, { albumId, bucketSize: Month, timeBucket: MONTH }),
    'album link: map': () => albums.getMapMarkers(albumAuth, albumId),
    'album link: activities': () => ctx.getService(ActivityService).getAll(albumAuth, { albumId }),
    'album link: download info': () => download.getDownloadInfo(albumAuth, { albumId }),
    'photos link: open': () => links.getMine(photosAuth, []),
    'photos link: photo detail': () => ctx.getService(AssetService).get(photosAuth, photoIds[0]),
    'photos link: download info': () => download.getDownloadInfo(photosAuth, { assetIds: photoIds }),
  };
};

/** Reads per viewer, for the servers of `seedLibraries`. */
export const libraryReads = (ctx: SweepContext, sync: SyncTestContext, world: LibraryWorld): Record<string, Reads> => ({
  personal: personalReads(ctx, sync, world.personal),
  partner: partnerReads(ctx, sync, world.partner),
  album: albumReads(ctx, sync, world.album),
  link: linkReads(ctx, world.link),
});
