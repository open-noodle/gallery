import { asMutation, queryClient } from '#lib/queries/client.ts';
import { getEstimate, getStatus, rollback, start } from '@immich/sdk';
import { queryOptions } from '@tanstack/svelte-query';

/** What the keys of all estimates begin with. */
export const storageMigrationEstimateKey = ['storage-migration', 'estimate'];

/** The files that can move in one direction. Counted again each time something shows them: a migration changes them. */
export const getStorageMigrationEstimateQuery = (params: Parameters<typeof getEstimate>[0]) =>
  queryOptions({
    queryKey: [...storageMigrationEstimateKey, params],
    queryFn: ({ signal }) => getEstimate(params, { signal }),
    refetchOnMount: 'always',
  });

/** Nothing is pushed while a migration runs, so this asks again and again. */
export const getStorageMigrationStatusQuery = () =>
  queryOptions({
    queryKey: ['storage-migration', 'status'],
    queryFn: ({ signal }) => getStatus({ signal }),
    refetchInterval: 5000,
    // a visit must not begin with what an earlier one saw
    gcTime: 0,
  });

// The page shows what went wrong where it happened, with the server's own words, instead of in a toast.
export const startStorageMigrationMutation = () =>
  asMutation(start, {
    meta: { error: { toast: false } },
    // the server refuses when no file is left to move, and the page still shows the files it knew of
    onError: () => void queryClient.invalidateQueries({ queryKey: storageMigrationEstimateKey }),
  });

export const rollbackStorageMigrationMutation = () => asMutation(rollback, { meta: { error: { toast: false } } });
