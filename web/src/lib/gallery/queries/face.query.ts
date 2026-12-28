import { QueryKeys } from '#lib/queries/query-keys.ts';
import { getSpaceAssetFaces } from '@immich/sdk';
import { queryOptions } from '@tanstack/svelte-query';

/** An asset's faces as a space shows them to its editors. Keyed under the asset's faces, so it is refreshed with them. */
export const getSpaceAssetFacesQuery = (spaceId: string, assetId: string) =>
  queryOptions({
    queryKey: [...QueryKeys.faces({ id: assetId }), { spaceId }],
    queryFn: ({ signal }) => getSpaceAssetFaces({ id: spaceId, assetId }, { signal }),
    staleTime: 0,
  });
