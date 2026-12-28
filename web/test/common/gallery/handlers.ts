import type { MockData } from '#test/common/data.ts';
import { galleryTimeBucketHandlers } from '#test/common/gallery/time-buckets.ts';
import type { Handlers, OperationId } from '#test/common/types.ts';

// Gallery endpoints that use POST to read (a body too large for a query string). The dispatcher treats
// them like upstream's `searchAssets`: not a mutation a spec has to assert.
export const galleryReadOperations: OperationId[] = [
  'describePhotos',
  'getAlbumAddTargets',
  'getAssetSpaces',
  'getCleanupAssetsInSpaces',
  'getEditableAssets',
  'getFaceRepairClusterFaces',
  'getSearchOptions',
  'getSharedSpaceAssetLinkedAlbums',
  'previewCreationRule',
  'searchSmartFacets',
];

// Default answers for the Gallery endpoints the web app calls on most pages, so upstream's unit and medium specs
// run against Gallery's web unchanged. Registered after upstream's handlers in the shared dispatcher
// (test/common/dispatcher.ts); a spec can override any of them with `api.on(...)`.
export const galleryHandlers = (data: MockData): Handlers => ({
  ...galleryTimeBucketHandlers(data),
  describePhotos: () => ({ json: { title: '', parts: [], assets: [] } }),
  getCreationRules: () => ({ json: [] }),
  getCreations: () => ({ json: [] }),
  previewCreationRule: () => ({ json: { photos: [], place: null } }),
  // The Create page shows the films being made; none here.
  getFilms: () => ({ json: [] }),
  // The Memories page starts with the recaps; none here.
  getRecaps: () => ({ json: { years: [], allTimeCount: 0, since: null } }),
  getAllGroups: () => ({ json: [] }),
  getAllSpaces: () => ({ json: [] }),
  // The editor loads the stored image adjustment, and the person page its face suggestions; neither here.
  getAssetAdjust: () => ({ json: { exposure: 0, contrast: 0, saturation: 0, invert: false } }),
  // Gallery merges through the endpoint that asks before a cross-owner merge.
  mergePersonLegacy: ({ params, body }) => ({ json: data.mergePeople([params.id, ...body.ids]) }),
  getPersonFaceSuggestions: () => ({ json: { items: [], total: 0 } }),
  // The machine learning settings show how many Spatial Scene choices are stored; none here.
  getSpatialSceneChoices: () => ({ json: { count: 0 } }),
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
