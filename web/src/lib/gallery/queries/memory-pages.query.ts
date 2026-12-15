import { createInfiniteQuery, queryClient } from '#lib/queries/client.ts';
import { QueryKeys } from '#lib/queries/query-keys.ts';
import { MemoryType, memoriesStatistics, searchMemories, type MemoryResponseDto } from '@immich/sdk';
import { infiniteQueryOptions, type InfiniteData } from '@tanstack/svelte-query';
import { omit } from 'lodash-es';

// Gallery: the Memories page and the memory viewer read memories a page at a time. Upstream reads
// the whole list in one request, which on a real library is over a thousand memories with every
// photo attached (12 MB). Explore reads only the memories it shows.

type MemoryFilters = Parameters<typeof searchMemories>[0];

export type MemoryPage = {
  memories: MemoryResponseDto[];
  /** How many memories the filters match, fetched with the first page; decides whether another page exists. */
  total?: number;
};

export type MemoryPages = InfiniteData<MemoryPage, number>;

export const MEMORY_PAGE_SIZE = 48;
export const EXPLORE_MEMORY_COUNT = 12;

const listFilters = (filters: MemoryFilters): MemoryFilters => omit(filters, ['size', 'page']);

const birthdaysFirst = (memories: MemoryResponseDto[]) =>
  [...memories].sort((a, b) => Number(b.type === MemoryType.Birthday) - Number(a.type === MemoryType.Birthday));

/**
The loaded pages as one list, each memory once. A memory opened by link is placed among the loaded
pages before its own page arrives (`insertLoadedMemory`); once that page loads, it moves to its place there.
*/
export const flattenMemoryPages = (data: MemoryPages | undefined, filters: MemoryFilters = {}) => {
  const byId = new Map<string, MemoryResponseDto>();
  for (const { memories: page } of data?.pages ?? []) {
    for (const memory of page) {
      byId.delete(memory.id);
      byId.set(memory.id, memory);
    }
  }
  const memories = [...byId.values()];
  return filters.$for ? birthdaysFirst(memories) : memories;
};

export const memoryPagesQuery = (filters: MemoryFilters) => {
  const list = listFilters(filters);
  return infiniteQueryOptions({
    queryKey: [...QueryKeys.memories(list), 'pages'],
    queryFn: async ({ pageParam, signal }): Promise<MemoryPage> => {
      const [memories, total] = await Promise.all([
        searchMemories({ ...list, size: MEMORY_PAGE_SIZE, page: pageParam }, { signal }),
        pageParam === 1 ? memoriesStatistics(list, { signal }).then(({ total }) => total) : undefined,
      ]);
      return { memories, total };
    },
    initialPageParam: 1,
    getNextPageParam: (_lastPage, pages, lastPageParam) =>
      lastPageParam * MEMORY_PAGE_SIZE < (pages[0]?.total ?? 0) ? lastPageParam + 1 : undefined,
    select: (data) => flattenMemoryPages(data, list),
  });
};

/** The memories loaded so far for these filters, fetching the first page if none is. */
export const loadMemoryPages = async (filters: MemoryFilters) =>
  flattenMemoryPages(await queryClient.fetchInfiniteQuery(memoryPagesQuery(filters)), listFilters(filters));

/** The paged list for a component whose loader already fetched it. */
export const createMemoryPagesQuery = (filters: () => MemoryFilters) =>
  createInfiniteQuery(() => {
    const options = memoryPagesQuery(filters());
    return { ...options, initialData: queryClient.getQueryData<MemoryPages>(options.queryKey) };
  });

/** Places a memory fetched by id among the loaded pages, by date, newest first. */
export const insertLoadedMemory = (filters: MemoryFilters, loaded: MemoryResponseDto) =>
  queryClient.setQueryData(memoryPagesQuery(filters).queryKey, (data) => {
    if (!data || data.pages.length === 0) {
      return data;
    }

    const pages = data.pages.map((page) => ({ ...page, memories: [...page.memories] }));
    for (const page of pages) {
      const index = page.memories.findIndex(({ memoryAt }) => memoryAt < loaded.memoryAt);
      if (index !== -1) {
        page.memories.splice(index, 0, loaded);
        return { ...data, pages };
      }
    }
    pages.at(-1)!.memories.push(loaded);
    return { ...data, pages };
  });

const isMemoryPages = (data: unknown): data is MemoryPages =>
  typeof data === 'object' && data !== null && 'pages' in data && Array.isArray(data.pages);

/** Applies a change to every cached memory page, as upstream's `updateCachedMemories` does to its lists. */
export const updateCachedMemoryPages = (update: (memories: MemoryResponseDto[]) => MemoryResponseDto[]) =>
  queryClient.setQueriesData<MemoryPages>(
    { queryKey: QueryKeys.memories(), predicate: ({ state }) => isMemoryPages(state.data) },
    (data) => data && { ...data, pages: data.pages.map((page) => ({ ...page, memories: update(page.memories) })) },
  );

/** Whether the viewer is close enough to the end of the loaded memories to fetch the next page. */
export const isNearLoadedEnd = (memories: MemoryResponseDto[], memoryId: string | undefined, margin = 2) => {
  const index = memories.findIndex(({ id }) => id === memoryId);
  return index !== -1 && index >= memories.length - 1 - margin;
};
