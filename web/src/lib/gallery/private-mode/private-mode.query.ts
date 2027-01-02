import { getPrivateMode } from '@immich/sdk';
import { queryOptions } from '@tanstack/svelte-query';

/**
Private mode (specs/2026-12-27-private-mode-design.md): the user's setting and this session's unlock. The key follows
`/private-mode`, so the server's resource events for it refetch it in the other tabs.
*/
export const privateModeQueryKey = ['private-mode'] as const;

export const getPrivateModeQuery = () =>
  queryOptions({
    queryKey: privateModeQueryKey,
    queryFn: ({ signal }) => getPrivateMode({ signal }),
  });
