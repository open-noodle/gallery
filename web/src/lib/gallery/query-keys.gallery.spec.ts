import { getFilteredAlbumMapMarkersQuery } from '#lib/gallery/album/album-map.query.ts';
import { getSpaceAssetFacesQuery } from '#lib/gallery/queries/face.query.ts';
import {
  getStorageMigrationEstimateQuery,
  getStorageMigrationStatusQuery,
} from '#lib/gallery/queries/storage-migration.query.ts';
import { getAllSpacesQuery, getSpaceAlbumsQuery, getSpaceMapMarkersQuery } from '#lib/gallery/spaces/space.query.ts';
import { getAlbumStackStripIdsQuery } from '#lib/gallery/stack/album-stack-strip.ts';
import { StorageMigrationDirection } from '@immich/sdk';

/**
Upstream's resource events refetch every query on the branch of a changed API path (resource-manager.svelte.ts), so a
Gallery key has to start with a path whose changes it should follow. `follows` is that path: its own endpoint, or the
upstream resource it is part of.
*/
const id = 'resource-id';

const queries: Record<string, { query: { queryKey: readonly unknown[] }; follows: string }> = {
  getAllSpacesQuery: { query: getAllSpacesQuery(), follows: '/shared-spaces' },
  getSpaceAlbumsQuery: { query: getSpaceAlbumsQuery(id), follows: `/shared-spaces/${id}/albums` },
  getSpaceMapMarkersQuery: { query: getSpaceMapMarkersQuery(id), follows: '/map/markers' },
  getFilteredAlbumMapMarkersQuery: {
    query: getFilteredAlbumMapMarkersQuery(id, {}),
    follows: `/albums/${id}/map-markers`,
  },
  getSpaceAssetFacesQuery: { query: getSpaceAssetFacesQuery(id, 'asset-id'), follows: '/faces' },
  getAlbumStackStripIdsQuery: { query: getAlbumStackStripIdsQuery(id, 'album-id'), follows: `/stacks/${id}` },
  getStorageMigrationEstimateQuery: {
    query: getStorageMigrationEstimateQuery({ direction: StorageMigrationDirection.ToS3 }),
    follows: '/storage-migration/estimate',
  },
  getStorageMigrationStatusQuery: { query: getStorageMigrationStatusQuery(), follows: '/storage-migration/status' },
};

const queryModules = import.meta.glob<Record<string, unknown>>(['./**/*.query.ts', './stack/album-stack-strip.ts'], {
  eager: true,
});

describe('Gallery query keys', () => {
  it.each(Object.entries(queries))('%s follows its API path', (_, { query, follows }) => {
    const path = follows.split('/').filter(Boolean);

    expect(query.queryKey.slice(0, path.length)).toEqual(path);
  });

  it('covers every Gallery query', () => {
    const exported = Object.values(queryModules)
      .flatMap((module) => Object.keys(module))
      .filter((name) => /^(get|search).*Query$/.test(name));

    expect(Object.keys(queries).sort()).toEqual(exported.sort());
  });
});
