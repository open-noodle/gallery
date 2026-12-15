import { createMemoryPagesQuery, isNearLoadedEnd } from '#lib/gallery/queries/memory-pages.query.ts';
import type { searchMemories } from '@immich/sdk';

type MemoryFilters = Parameters<typeof searchMemories>[0];

/**
The memory viewer's list. The viewer offers the next memory only when it is loaded, so the next page is
fetched while the viewer is still a couple of memories away from the end of the loaded ones.
*/
export const createViewerMemoryPages = (filters: () => MemoryFilters, memoryId: () => string | undefined) => {
  const query = createMemoryPagesQuery(filters);

  $effect(() => {
    if (query.hasNextPage && !query.isFetchingNextPage && isNearLoadedEnd(query.data ?? [], memoryId())) {
      void query.fetchNextPage();
    }
  });

  return query;
};
