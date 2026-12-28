import { queryClient } from '#lib/queries/client.ts';
import { updateCachedMemories } from '#lib/queries/memory.query.ts';
import { QueryKeys } from '#lib/queries/query-keys.ts';
import { getRecap, updateMemory, type MemoryResponseDto } from '@immich/sdk';
import { queryOptions } from '@tanstack/svelte-query';

export const recapQuery = (year: number) =>
  queryOptions({
    queryKey: ['recaps', year],
    queryFn: ({ signal }) => getRecap({ year }, { signal }),
    staleTime: 5 * 60 * 1000,
  });

/** An opened recap no longer goes first. Nobody asked for this, so a failure only leaves it there for the next time. */
export const markRecapSeen = async ({ id, seenAt }: MemoryResponseDto) => {
  if (seenAt) {
    return;
  }
  try {
    const updated = await updateMemory({ id, memoryUpdateDto: { seenAt: new Date().toISOString() } });
    updateCachedMemories((memories) =>
      memories.map((memory) => (memory.id === id ? { ...memory, seenAt: updated.seenAt } : memory)),
    );
    await queryClient.invalidateQueries({ queryKey: QueryKeys.memories(), refetchType: 'none' });
  } catch (error) {
    console.warn('Could not mark the recap as seen', error);
  }
};
