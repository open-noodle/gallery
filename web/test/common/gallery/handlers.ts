import type { MockData } from '#test/common/data.ts';
import { galleryTimeBucketHandlers } from '#test/common/gallery/time-buckets.ts';
import type { Handlers, OperationId } from '#test/common/types.ts';

// Gallery endpoints that use POST to read (a body too large for a query string). The dispatcher treats
// them like upstream's `searchAssets`: not a mutation a spec has to assert.
export const galleryReadOperations: OperationId[] = [
  'getAlbumAddTargets',
  'getAssetSpaces',
  'getCleanupAssetsInSpaces',
  'getEditableAssets',
  'getFaceRepairClusterFaces',
  'getSearchOptions',
  'getSharedSpaceAssetLinkedAlbums',
  'searchSmartFacets',
];

// Default answers for the Gallery endpoints the web app calls on most pages, so upstream's unit and medium specs
// run against Gallery's web unchanged. Registered after upstream's handlers in the shared dispatcher
// (test/common/dispatcher.ts); a spec can override any of them with `api.on(...)`.
export const galleryHandlers = (data: MockData): Handlers => ({
  ...galleryTimeBucketHandlers(data),
  getAllGroups: () => ({ json: [] }),
  getAllSpaces: () => ({ json: [] }),
  // The editor loads the stored image adjustment, and the person page its face suggestions; neither here.
  getAssetAdjust: () => ({ json: { exposure: 0, contrast: 0, saturation: 0, invert: false } }),
  // Gallery merges through the endpoint that asks before a cross-owner merge.
  mergePersonLegacy: ({ params, body }) => ({ json: data.mergePeople([params.id, ...body.ids]) }),
  getPersonFaceSuggestions: () => ({ json: { items: [], total: 0 } }),
  // The top bar's lock ring and the account menu read private mode; off here, so they show nothing.
  getPrivateMode: () => ({
    json: {
      enabled: false,
      hasPinCode: false,
      maxUnlockMinutes: null,
      privateCount: 0,
      unlockMinutes: 15,
      unlocked: false,
      unlockedUntil: null,
    },
  }),
  // The share notices count the private photos of an album; none here.
  getAlbumPrivateCount: () => ({ json: { privateCount: 0 } }),
  // The machine learning settings show how many Spatial Scene choices are stored; none here.
  getSpatialSceneChoices: () => ({ json: { count: 0 } }),
  // Every page asks an admin's server whether it used FUTO Backups; not here.
  getFutoBackupsStatus: () => ({ json: { wasUsed: false } }),
  // Every mounted thumbnail asks which spaces hold its asset (the space badge); none here.
  getAssetSpaces: () => ({ json: { assets: [] } }),
  getFilterSuggestions: () => ({
    json: {
      cameraMakes: [],
      countries: [],
      hasAssetsInAlbum: false,
      hasAssetsNotInAlbum: false,
      hasFavorites: false,
      hasUnnamedPeople: false,
      mediaTypes: [],
      people: [],
      ratings: [],
      tags: [],
    },
  }),
  // Gallery's maps read filtered markers; unfiltered, they are upstream's markers for the same album.
  getFilteredMapMarkers: ({ params = {} }) => ({ json: data.mapMarkers(params.albumId) }),
  // Gallery favorites are per user (asset_favorite), written through PUT /assets/favorites rather than
  // updateAsset's isFavorite; the mock applies them to the same asset state.
  updateAssetFavorites: ({ body }) => {
    data.updateAssets({ ids: body.ids, isFavorite: body.isFavorite });
    return { status: 204 };
  },
});
