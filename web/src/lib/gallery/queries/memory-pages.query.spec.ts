import {
  MEMORY_PAGE_SIZE,
  flattenMemoryPages,
  insertLoadedMemory,
  isNearLoadedEnd,
  memoryPagesQuery,
  placeLoadedMemory,
  updateCachedMemoryPages,
  type MemoryPages,
} from '#lib/gallery/queries/memory-pages.query.ts';
import { queryClient } from '#lib/queries/client.ts';
import type { MockData } from '#test/common/data.ts';
import { factory as commonFactory } from '#test/common/factories.ts';
import { factory } from '#test/unit/factories.ts';
import { test } from '#test/unit/fixtures.ts';
import { MemoryType, type MemoryResponseDto } from '@immich/sdk';
import { afterEach, describe, expect, it } from 'vitest';

const memory = (id: string, memoryAt: string, type = MemoryType.OnThisDay): MemoryResponseDto => ({
  id,
  ownerId: 'user-1',
  assets: [factory.asset({ id: `${id}-asset` })],
  createdAt: memoryAt,
  updatedAt: memoryAt,
  type,
  data: { year: 2020 },
  isSaved: false,
  memoryAt,
  showAt: memoryAt,
});

const pages = (...lists: MemoryResponseDto[][]): MemoryPages => ({
  pages: lists.map((memories, index) => ({ memories, total: index === 0 ? 100 : undefined })),
  pageParams: lists.map((_, index) => index + 1),
});

const ids = (memories: MemoryResponseDto[]) => memories.map(({ id }) => id);
const cachedIds = () => ids(flattenMemoryPages(queryClient.getQueryData(memoryPagesQuery({}).queryKey)));

const a = memory('a', '2024-05-01T00:00:00.000Z');
const b = memory('b', '2023-05-01T00:00:00.000Z');
const c = memory('c', '2022-05-01T00:00:00.000Z');
const d = memory('d', '2021-05-01T00:00:00.000Z');

afterEach(() => {
  queryClient.clear();
});

describe('flattenMemoryPages', () => {
  it('lists the pages in order', () => {
    expect(ids(flattenMemoryPages(pages([a, b], [c, d])))).toEqual(['a', 'b', 'c', 'd']);
  });

  it('keeps a memory opened by link at its own place once its page has loaded', () => {
    // `d` was opened by link and placed in the first page, then its page arrived.
    expect(ids(flattenMemoryPages(pages([a, b, d], [c, d])))).toEqual(['a', 'b', 'c', 'd']);
  });

  it('puts birthdays first in the memory lane, like upstream', () => {
    const birthday = memory('birthday', '2020-05-01T00:00:00.000Z', MemoryType.Birthday);
    expect(ids(flattenMemoryPages(pages([a, birthday]), { $for: '2026-05-01' }))).toEqual(['birthday', 'a']);
    expect(ids(flattenMemoryPages(pages([a, birthday])))).toEqual(['a', 'birthday']);
  });
});

describe('memoryPagesQuery', () => {
  const nextPage = (data: MemoryPages) =>
    memoryPagesQuery({}).getNextPageParam!(data.pages.at(-1)!, data.pages, data.pageParams.at(-1)!, data.pageParams);

  it('has another page while fewer memories are loaded than the total', () => {
    const data: MemoryPages = { pages: [{ memories: [], total: MEMORY_PAGE_SIZE + 1 }], pageParams: [1] };
    expect(nextPage(data)).toBe(2);
  });

  it('stops at the total, even when hidden types left the pages short', () => {
    const data: MemoryPages = {
      pages: [
        { memories: [a], total: MEMORY_PAGE_SIZE * 2 },
        { memories: [b], total: undefined },
      ],
      pageParams: [1, 2],
    };
    expect(nextPage(data)).toBeUndefined();
  });

  it('ignores a page size in the filters, so every caller shares the same pages', () => {
    expect(memoryPagesQuery({ size: 250, isSaved: true }).queryKey).toEqual(
      memoryPagesQuery({ isSaved: true }).queryKey,
    );
  });
});

describe('insertLoadedMemory', () => {
  it('places a memory by date among the loaded pages', () => {
    queryClient.setQueryData(memoryPagesQuery({}).queryKey, pages([a, c], [d]));

    insertLoadedMemory({}, b);

    expect(cachedIds()).toEqual(['a', 'b', 'c', 'd']);
  });

  it('appends a memory older than every loaded one to the last page', () => {
    queryClient.setQueryData(memoryPagesQuery({}).queryKey, pages([a], [b]));

    insertLoadedMemory({}, d);

    expect(queryClient.getQueryData(memoryPagesQuery({}).queryKey)?.pages.map((page) => ids(page.memories))).toEqual([
      ['a'],
      ['b', 'd'],
    ]);
  });
});

describe('updateCachedMemoryPages', () => {
  it('changes the memories in every page', () => {
    queryClient.setQueryData(memoryPagesQuery({}).queryKey, pages([a, b], [c]));

    updateCachedMemoryPages((memories) => memories.filter(({ id }) => id !== 'b'));

    expect(cachedIds()).toEqual(['a', 'c']);
  });
});

describe('isNearLoadedEnd', () => {
  it('is true for the last few loaded memories only', () => {
    const memories = [a, b, c, d];
    expect(isNearLoadedEnd(memories, 'a', 1)).toBe(false);
    expect(isNearLoadedEnd(memories, 'c', 1)).toBe(true);
    expect(isNearLoadedEnd(memories, 'd', 1)).toBe(true);
    expect(isNearLoadedEnd(memories, 'unknown', 1)).toBe(false);
  });
});

describe('placeLoadedMemory', () => {
  const addMemories = (data: MockData, count: number) => {
    data.addMemories(
      Array.from({ length: count }, (_, index) => {
        const at = new Date(Date.UTC(2025, 0, 1) - index * 86_400_000).toISOString();
        return commonFactory.memory({ memoryAt: at, showAt: at });
      }),
    );
    return data.memoryList({ size: count });
  };

  test('loads the pages up to a linked memory, and no further', async ({ data, api }) => {
    const memories = addMemories(data, MEMORY_PAGE_SIZE * 3);
    const target = memories[MEMORY_PAGE_SIZE + 5];

    const placed = await placeLoadedMemory({}, target);

    expect(placed.id).toBe(target.id);
    expect(api.searchMemories.calls.map(({ params }) => params?.page)).toEqual([1, 2]);
    const list = flattenMemoryPages(queryClient.getQueryData(memoryPagesQuery({}).queryKey));
    expect(ids(list.slice(MEMORY_PAGE_SIZE + 4, MEMORY_PAGE_SIZE + 7))).toEqual(
      ids(memories.slice(MEMORY_PAGE_SIZE + 4, MEMORY_PAGE_SIZE + 7)),
    );
  });

  test('stops once the loaded pages pass its place, and inserts it there', async ({ data, api }) => {
    addMemories(data, MEMORY_PAGE_SIZE * 3);
    // Excluded by the filters, so no page holds it; it would sit near the top of the order.
    const at = new Date(Date.UTC(2024, 11, 31, 12)).toISOString();
    const excluded = memory('excluded', at);

    await placeLoadedMemory({}, excluded);

    expect(api.searchMemories.calls.map(({ params }) => params?.page)).toEqual([1]);
    expect(ids(flattenMemoryPages(queryClient.getQueryData(memoryPagesQuery({}).queryKey))).indexOf('excluded')).toBe(
      1,
    );
  });
});
