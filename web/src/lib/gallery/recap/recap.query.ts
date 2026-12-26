import { getAllTimeRecap, getRecap, getRecaps } from '@immich/sdk';
import { queryOptions } from '@tanstack/svelte-query';

/** A year, or null for the all-time recap. */
export type RecapId = number | null;

export const recapsQuery = () =>
  queryOptions({ queryKey: ['recaps'], queryFn: ({ signal }) => getRecaps({ signal }), staleTime: 5 * 60 * 1000 });

export const recapQuery = (year: RecapId) =>
  queryOptions({
    queryKey: ['recaps', year ?? 'all-time'],
    queryFn: ({ signal }) => (year === null ? getAllTimeRecap({ signal }) : getRecap({ year }, { signal })),
    staleTime: 5 * 60 * 1000,
  });
