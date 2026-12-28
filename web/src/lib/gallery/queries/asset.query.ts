import { executeOrThrow } from '#lib/gallery/queries/execute-or-throw.ts';
import { asMutation } from '#lib/queries/client.ts';
import { updateAsset } from '@immich/sdk';

/** The importer reports item failures itself and must keep its pending journal on a failed write. */
export const updateTakeoutMetadata = (variables: Parameters<typeof updateAsset>[0]) =>
  executeOrThrow(() => asMutation(updateAsset), [variables]);
