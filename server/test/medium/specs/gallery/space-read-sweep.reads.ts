import { SearchSuggestionType } from 'src/dtos/search.dto.js';
import { AssetType, AssetVisibility, LibraryView, TimeBucketSize, type AssetAspectClass } from 'src/enum.js';
import { SearchOptionsRequestDto, searchOptionsDimensions } from 'src/gallery/dtos/search.dto.js';
import { CleanupService } from 'src/gallery/services/cleanup.service.js';
import { GalleryAlbumService } from 'src/gallery/services/gallery-album.service.js';
import { GalleryAssetService } from 'src/gallery/services/gallery-asset.service.js';
import { GalleryPeopleService } from 'src/gallery/services/gallery-people.service.js';
import { GallerySearchService } from 'src/gallery/services/gallery-search.service.js';
import { GalleryViewService } from 'src/gallery/services/gallery-view.service.js';
import { AlbumService } from 'src/services/album.service.js';
import { AssetService } from 'src/services/asset.service.js';
import { DownloadService } from 'src/services/download.service.js';
import { DuplicateService } from 'src/services/duplicate.service.js';
import { MapService } from 'src/services/map.service.js';
import { MemoryService } from 'src/services/memory.service.js';
import { PersonService } from 'src/services/person.service.js';
import { SearchService } from 'src/services/search.service.js';
import { SharedLinkService } from 'src/services/shared-link.service.js';
import { SharedSpaceService } from 'src/services/shared-space.service.js';
import { StackService } from 'src/services/stack.service.js';
import { TagService } from 'src/services/tag.service.js';
import { TimelineService } from 'src/services/timeline.service.js';
import { ViewService } from 'src/services/view.service.js';
import { SyncTestContext } from 'test/medium.factory.js';
import { SYNC_TYPES, SweepContext, World, streamSync } from 'test/medium/specs/gallery/space-read-sweep.fixtures.js';

export type Reads = Record<string, () => Promise<unknown>>;

const YEAR = 365 * 86_400_000;

type Filter = {
  people?: number;
  after?: Date;
  type?: AssetType;
  isFavorite?: boolean;
  tagIds?: string[];
  country?: string;
  state?: string;
  city?: string;
  make?: string;
  model?: string;
  lensModel?: string;
  rating?: number;
  aspectClasses?: AssetAspectClass[];
  isInAlbum?: boolean;
  isNotInAlbum?: boolean;
  ownerId?: string;
};

/** The filters of the filter panel, alone and in a few combinations. People and dates differ per screen. */
const filters = ({ tagId, ownerId }: World): Record<string, Filter> => ({
  'a person': { people: 1 },
  'two people': { people: 2 },
  favorites: { isFavorite: true },
  'no favorites': { isFavorite: false },
  'a tag': { tagIds: [tagId] },
  'a country': { country: 'country 3' },
  'a state': { state: 'state 3' },
  'a city': { city: 'city 3' },
  'a make': { make: 'make 3' },
  'a model': { model: 'model 3' },
  'a lens': { lensModel: 'lens 3' },
  'a rating': { rating: 5 },
  videos: { type: AssetType.Video },
  panoramas: { aspectClasses: ['panorama-wide'] },
  'the last three years': { after: new Date(Date.now() - 3 * YEAR) },
  'photos in albums': { isInAlbum: true },
  'photos in no album': { isNotInAlbum: true },
  'a contributor': { ownerId },
  'a person and a tag': { people: 1, tagIds: [tagId] },
  'a country, make and rating': { country: 'country 3', make: 'make 3', rating: 4 },
  'the last three years and a person': { after: new Date(Date.now() - 3 * YEAR), people: 1 },
  'nothing that matches': { country: 'nowhere' },
});

const filteredReads = (ctx: SweepContext, world: World): Reads => {
  const { auth, spaceId, month } = world;
  const timeline = ctx.getService(TimelineService);
  const search = ctx.getService(SearchService);
  const spaces = ctx.getService(SharedSpaceService);
  const spacePeople = [world.personId, world.otherPersonId];
  const scopedPeople = spacePeople.map((id) => `space-person:${id}`);

  const result: Reads = {};
  for (const [name, { people, after, type, ...rest }] of Object.entries(filters(world))) {
    const takenAfter = after && { takenAfter: after };
    const screens = {
      space: {
        timeline: { spaceId },
        search: { spaceId },
        timelinePeople: people && { spacePersonIds: spacePeople.slice(0, people) },
        searchPeople: people && { spacePersonIds: spacePeople.slice(0, people) },
        panelPeople: people && { personIds: spacePeople.slice(0, people) },
      },
      both: {
        timeline: { userId: auth.user.id, withSharedSpaces: true, visibility: AssetVisibility.Timeline },
        search: { withSharedSpaces: true },
        timelinePeople: people && { personIds: scopedPeople.slice(0, people) },
        searchPeople: people && { personIds: scopedPeople.slice(0, people) },
        panelPeople: people && { personIds: scopedPeople.slice(0, people) },
      },
    };
    for (const [scope, screen] of Object.entries(screens)) {
      const timelineDto = {
        ...screen.timeline,
        ...rest,
        ...screen.timelinePeople,
        ...(after && { takenAfter: after.toISOString() }),
        ...(type && { type }),
      };
      const searchDto = { ...screen.search, ...rest, ...screen.searchPeople, ...takenAfter, ...(type && { type }) };
      const panelDto = {
        ...screen.search,
        ...rest,
        ...screen.panelPeople,
        ...takenAfter,
        ...(type && { mediaType: type }),
      };
      result[`${scope}: buckets of ${name}`] = () => timeline.getTimeBuckets(auth, timelineDto);
      result[`${scope}: one month of ${name}`] = () =>
        timeline.getTimeBucket(auth, { ...timelineDto, bucketSize: TimeBucketSize.Month, timeBucket: month });
      result[`${scope}: filter suggestions of ${name}`] = () => search.getFilterSuggestions(auth, panelDto);
      result[`${scope}: search of ${name}`] = () => search.searchMetadata(auth, { ...searchDto, size: 100 });
      result[`${scope}: search statistics of ${name}`] = () => search.searchStatistics(auth, searchDto);
      result[`${scope}: filtered map of ${name}`] = () => spaces.getFilteredMapMarkers(auth, panelDto);
    }
  }
  return result;
};

/** What a phone downloads: each stream from nothing, then all of them with nothing new. */
const syncReads = (sync: SyncTestContext, { newSession, syncedSession }: World): Reads => ({
  ...Object.fromEntries(SYNC_TYPES.map((type) => [`sync: ${type}`, () => streamSync(sync, newSession, [type])])),
  'sync: nothing new': () => streamSync(sync, syncedSession, SYNC_TYPES),
});

const detailReads = (ctx: SweepContext, { auth, spaceId, albumId, personId, assetIds }: World): Reads => {
  const spaces = ctx.getService(SharedSpaceService);
  const search = ctx.getService(SearchService);
  const albums = ctx.getService(AlbumService);
  const assets = ctx.getService(AssetService);
  const download = ctx.getService(DownloadService);
  const timeline = ctx.getService(TimelineService);
  const cleanup = ctx.getService(CleanupService);
  const suggest = (type: SearchSuggestionType, scope: object) => () =>
    search.getSearchSuggestions(auth, { ...scope, type });
  const [assetId] = assetIds;
  const both = { withSharedSpaces: true };

  return {
    ...Object.fromEntries(
      Object.values(SearchSuggestionType).flatMap((type) => [
        [`space: ${type} list`, suggest(type, { spaceId })],
        [`both: ${type} list`, suggest(type, both)],
        [`album: ${type} list`, suggest(type, { albumId })],
      ]),
    ),
    'asset: detail': () => assets.get(auth, assetId),
    'asset: detail in the space': () => assets.get(auth, assetId, spaceId),
    'asset: statistics': () => assets.getStatistics(auth, {}),
    'asset: albums of it': () => albums.getAll(auth, { assetId }),
    'asset: faces in the space': () => spaces.getSpaceAssetFaces(auth, spaceId, assetId),
    'asset: spaces of 1000': () => ctx.getService(GalleryAssetService).getSpaces(auth, { assetIds }),
    'asset: access to 1000': () => download.getDownloadInfo(auth, { assetIds }),
    'asset: linked albums of 1000': () => spaces.getAssetLinkedAlbums(auth, spaceId, { assetIds }),
    'space: activities': () => spaces.getActivities(auth, spaceId, { limit: 50 }),
    'space: album folders': () => spaces.getAlbumFolders(auth, spaceId),
    'space: person detail': () => spaces.getSpacePerson(auth, spaceId, personId),
    'space: person faces': () => spaces.getSpacePersonFaces(auth, spaceId, personId, { page: 1, size: 50 }),
    'space: person face suggestions': () =>
      spaces.getSpacePersonFaceSuggestions(auth, spaceId, personId, { page: 1, size: 50 }),
    'space: people by name': () => spaces.getSpacePeople(auth, spaceId, { name: 'person 1', limit: 50 }),
    'space: search page 20': () => search.searchMetadata(auth, { spaceId, size: 100, page: 20 }),
    'space: search by file name': () => search.searchMetadata(auth, { spaceId, size: 100, originalFileName: '123' }),
    'space: search by description': () => search.searchMetadata(auth, { spaceId, size: 100, description: 'beach' }),
    'space: buckets with stacks': () => timeline.getTimeBuckets(auth, { spaceId, withStacked: true }),
    'album: detail': () => albums.get(auth, albumId),
    'album: names': () => albums.getNames(auth),
    'album: statistics': () => albums.getStatistics(auth),
    'album: download info': () => download.getDownloadInfo(auth, { albumId }),
    'album: add targets': () =>
      ctx.getService(GalleryAlbumService).getAddTargets(auth, { albumIds: [albumId], assetIds }),
    'both: search page 20': () => search.searchMetadata(auth, { ...both, size: 100, page: 20 }),
    'both: search by file name': () => search.searchMetadata(auth, { ...both, size: 100, originalFileName: '123' }),
    'both: search by description': () => search.searchMetadata(auth, { ...both, size: 100, description: 'beach' }),
    'own: duplicates': () => ctx.getService(DuplicateService).getDuplicates(auth),
    'own: stacks': () => ctx.getService(StackService).search(auth, {}),
    'own: shared links': () => ctx.getService(SharedLinkService).getAll(auth, {}),
    'own: cleanup calendar': () => cleanup.getCalendar(auth, 'UTC'),
    'own: cleanup trash': () => cleanup.getTrash(auth),
    'own: cleanup in spaces': () => cleanup.getAssetsInSpaces(auth, { assetIds }),
  };
};

const screenReads = (ctx: SweepContext, { auth, spaceId, albumId, personId, month, day }: World): Reads => {
  const timeline = ctx.getService(TimelineService);
  const search = ctx.getService(SearchService);
  // A new service per call: it caches unfiltered results, and the cost to measure is the one behind that cache.
  const searchOptions = (dto: SearchOptionsRequestDto) =>
    ctx.getService(GallerySearchService).getSearchOptions(auth, dto);
  const spaces = ctx.getService(SharedSpaceService);
  const albums = ctx.getService(AlbumService);
  const map = ctx.getService(MapService);
  const view = ctx.getService(ViewService);
  const download = ctx.getService(DownloadService);
  const people = ctx.getService(PersonService);
  const galleryPeople = ctx.getService(GalleryPeopleService);

  const { Month, Year } = TimeBucketSize;
  const Day = TimeBucketSize.Day;
  const both = { userId: auth.user.id, withSharedSpaces: true, visibility: AssetVisibility.Timeline };
  const dimensions = [...searchOptionsDimensions];
  const shared = { withSharedSpaces: true };
  const make = SearchSuggestionType.CAMERA_MAKE;

  return {
    'space: buckets by month': () => timeline.getTimeBuckets(auth, { spaceId, bucketSize: Month }),
    'space: buckets by day': () => timeline.getTimeBuckets(auth, { spaceId, bucketSize: Day }),
    'space: one month': () => timeline.getTimeBucket(auth, { spaceId, bucketSize: Month, timeBucket: month }),
    'space: one day': () => timeline.getTimeBucket(auth, { spaceId, bucketSize: Day, timeBucket: day }),
    'space: covers': () => timeline.getTimeBucketCovers(auth, { spaceId, bucketSize: Month, timeBuckets: [month] }),
    'space: highlights': () =>
      timeline.getTimeBucketHighlights(auth, { spaceId, bucketSize: Month, timeBuckets: [month], limit: 60 }),
    'space: highlights of a year': () =>
      timeline.getTimeBucketHighlights(auth, {
        spaceId,
        bucketSize: Year,
        timeBuckets: [`${month.slice(0, 4)}-01-01`],
        limit: 12,
      }),
    'space: filter suggestions': () => search.getFilterSuggestions(auth, { spaceId }),
    'space: make suggestions': () => search.getSearchSuggestions(auth, { spaceId, type: make }),
    'space: tag suggestions': () => search.getTagSuggestions(auth, { spaceId }),
    'space: search options': () => searchOptions({ spaceId, dimensions }),
    'space: search options availability': () => searchOptions({ spaceId }),
    'space: search': () => search.searchMetadata(auth, { spaceId, size: 100 }),
    'space: search statistics': () => search.searchStatistics(auth, { spaceId }),
    'space: search random': () => search.searchRandom(auth, { spaceId, size: 100 }),
    'space: search large files': () => search.searchLargeAssets(auth, { spaceId, size: 100, minFileSize: 0 }),
    'space: map': () => spaces.getMapMarkers(auth, spaceId),
    'space: filtered map': () => spaces.getFilteredMapMarkers(auth, { spaceId }),
    'space: download info': () => download.getDownloadInfo(auth, { spaceId }),
    'space: detail': () => spaces.get(auth, spaceId),
    'space: list': () => spaces.getAll(auth),
    'space: members': () => spaces.getMembers(auth, spaceId),
    'space: linked albums': () => spaces.getLinkedAlbums(auth, spaceId),
    'space: people': () => spaces.getSpacePeople(auth, spaceId),
    'space: people statistics': () => spaces.getSpacePeopleStatistics(auth, spaceId),
    'space: people face statistics': () => spaces.getSpacePeopleFaceStatistics(auth, spaceId),
    'space: person assets': () => spaces.getSpacePersonAssets(auth, spaceId, personId),
    'space: person statistics': () => spaces.getSpacePersonStatistics(auth, spaceId, personId),
    'space: hide preview': () => spaces.getTimelineHidePreview(auth, spaceId),
    'space: album hide preview': () => spaces.getAlbumTimelineHidePreview(auth, spaceId, albumId),
    'album: buckets': () => timeline.getTimeBuckets(auth, { albumId, withStacked: true }),
    'album: filter suggestions': () => search.getFilterSuggestions(auth, { albumId }),
    'album: search options': () => searchOptions({ albumIds: [albumId], dimensions }),
    'album: list': () => albums.getAll(auth, {}),
    'album: map': () => albums.getMapMarkers(auth, albumId),
    'both: buckets by month': () => timeline.getTimeBuckets(auth, { ...both, bucketSize: Month }),
    'both: one month': () => timeline.getTimeBucket(auth, { ...both, bucketSize: Month, timeBucket: month }),
    'both: one day': () => timeline.getTimeBucket(auth, { ...both, bucketSize: Day, timeBucket: day }),
    'spaces view: buckets': () => timeline.getTimeBuckets(auth, { ...both, libraryView: LibraryView.Spaces }),
    'personal view: buckets': () => timeline.getTimeBuckets(auth, { ...both, libraryView: LibraryView.Personal }),
    'both: filter suggestions': () => search.getFilterSuggestions(auth, shared),
    'both: make suggestions': () => search.getSearchSuggestions(auth, { ...shared, type: make }),
    'both: tag suggestions': () => search.getTagSuggestions(auth, shared),
    'both: search options': () => searchOptions({ ...shared, visibility: AssetVisibility.Timeline, dimensions }),
    'both: search options availability': () => searchOptions({ ...shared, visibility: AssetVisibility.Timeline }),
    'both: search': () => search.searchMetadata(auth, { ...shared, size: 100 }),
    'both: search V3': () => search.searchMetadata(auth, { ...shared, size: 100, filter: {} }),
    'both: search statistics': () => search.searchStatistics(auth, shared),
    'both: search statistics V3': () => search.searchStatistics(auth, { ...shared, filter: {} }),
    'both: search random': () => search.searchRandom(auth, { ...shared, size: 100 }),
    'both: map': () => map.getMapMarkers(auth, shared),
    'both: filtered map': () => spaces.getFilteredMapMarkers(auth, shared),
    'both: explore': () => search.getExploreData(auth),
    'both: places': () => search.getAssetsByCity(auth),
    'both: folders': () => view.getUniqueOriginalPaths(auth),
    'both: one folder': () => view.getAssetsByOriginalPath(auth, '/sweep/50'),
    'both: a whole folder': () => ctx.getService(GalleryViewService).getFolderAssetIds(auth, { path: '/sweep' }),
    'both: tags': () => ctx.getService(TagService).getAll(auth),
    'both: memories': () => ctx.getService(MemoryService).search(auth, {}),
    'both: people': () => people.getAll(auth, { ...shared, page: 1, size: 500 }),
    'both: people statistics': () => galleryPeople.getPeopleStatistics(auth, { ...shared, page: 1, size: 500 }),
    'both: people face statistics': () =>
      galleryPeople.getPeopleFaceStatistics(auth, { ...shared, page: 1, size: 500 }),
  };
};

export const sweepReads = (ctx: SweepContext, sync: SyncTestContext, world: World): Reads => ({
  ...screenReads(ctx, world),
  ...filteredReads(ctx, world),
  ...detailReads(ctx, world),
  ...syncReads(sync, world),
});
