import { isNewYearRecap, laneOrder } from '#lib/gallery/recap/year-recap.ts';
import { createInfiniteQuery, queryClient } from '#lib/queries/client.ts';
import { QueryKeys } from '#lib/queries/query-keys.ts';
import { memoriesStatistics, searchMemories, type MemoryResponseDto } from '@immich/sdk';
import { InfiniteQueryObserver, infiniteQueryOptions, type InfiniteData } from '@tanstack/svelte-query';
import { omit } from 'lodash-es';
import { DateTime } from 'luxon';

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
  return filters.$for ? laneOrder(memories) : memories;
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

// The server's order (`MemoryRepository.searchAccessible`): newest first a new year recap after what is still to come,
// then `showAt` (nulls last), then `memoryAt`, then `id`.
const compareMemories = (a: MemoryResponseDto, b: MemoryResponseDto, order: MemoryFilters['order']) => {
  if (order !== 'asc') {
    // `showAt` holds a calendar date as UTC midnight, so "now" is the wall clock read as UTC
    const now = DateTime.now().setZone('utc', { keepLocalTime: true }).toMillis();
    const rank = (memory: MemoryResponseDto) =>
      memory.showAt && new Date(memory.showAt).getTime() > now ? 2 : Number(isNewYearRecap(memory));
    if (rank(a) !== rank(b)) {
      return rank(b) - rank(a);
    }
  }
  if ((a.showAt ?? null) !== (b.showAt ?? null)) {
    if (!a.showAt) {
      return 1;
    }
    if (!b.showAt) {
      return -1;
    }
  }
  const direction = order === 'asc' ? 1 : -1;
  for (const key of ['showAt', 'memoryAt', 'id'] as const) {
    const left = a[key] ?? '';
    const right = b[key] ?? '';
    if (left !== right) {
      return left < right ? -direction : direction;
    }
  }
  return 0;
};

/** Places a memory among the loaded pages by the server's order. */
export const insertLoadedMemory = (filters: MemoryFilters, loaded: MemoryResponseDto) =>
  queryClient.setQueryData(memoryPagesQuery(filters).queryKey, (data) => {
    if (!data || data.pages.length === 0) {
      return data;
    }

    const pages = data.pages.map((page) => ({ ...page, memories: [...page.memories] }));
    for (const page of pages) {
      const index = page.memories.findIndex((memory) => compareMemories(memory, loaded, filters.order) > 0);
      if (index !== -1) {
        page.memories.splice(index, 0, loaded);
        return { ...data, pages };
      }
    }
    pages.at(-1)!.memories.push(loaded);
    return { ...data, pages };
  });

/**
Places a memory opened by link, after the caller fetched it by id. Loads the following pages until one
holds it, or the loaded ones already pass its place in the order (the filters exclude it), so it sits
between its real neighbours; in the second case it is inserted where it would be.
*/
export const placeLoadedMemory = async (filters: MemoryFilters, loaded: MemoryResponseDto) => {
  const list = listFilters(filters);
  if (list.order !== 'random') {
    let data = await queryClient.fetchInfiniteQuery(memoryPagesQuery(list));
    // Created after the first page, so its result knows whether a next page exists.
    const observer = new InfiniteQueryObserver(queryClient, memoryPagesQuery(list));
    for (;;) {
      const memories = flattenMemoryPages(data, list);
      const found = memories.find(({ id }) => id === loaded.id);
      if (found) {
        return found;
      }
      const last = memories.at(-1);
      const passed = last && compareMemories(last, loaded, list.order) > 0;
      if (passed || !observer.getCurrentResult().hasNextPage) {
        break;
      }
      const result = await observer.fetchNextPage();
      if (result.isError) {
        break;
      }
      data = queryClient.getQueryData<MemoryPages>(memoryPagesQuery(list).queryKey)!;
    }
  }

  insertLoadedMemory(list, loaded);
  return loaded;
};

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
