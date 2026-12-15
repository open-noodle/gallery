import { Kysely } from 'kysely';
import { AssetOrderWithRandom } from 'src/enum.js';
import { LoggingRepository } from 'src/repositories/logging.repository.js';
import { MemoryRepository } from 'src/repositories/memory.repository.js';
import { DB } from 'src/schema/index.js';
import { BaseService } from 'src/services/base.service.js';
import { newMediumService } from 'test/medium.factory.js';
import { getKyselyDB } from 'test/utils.js';

let defaultDatabase: Kysely<DB>;

const setup = () => {
  const { ctx } = newMediumService(BaseService, {
    database: defaultDatabase,
    real: [],
    mock: [LoggingRepository],
  });
  return { ctx, sut: ctx.get(MemoryRepository) };
};

beforeAll(async () => {
  defaultDatabase = await getKyselyDB();
});

// The web Memories page walks `GET /memories` page by page. Memories that share `showAt` and
// `memoryAt` (rule memories generated together, or one `on_this_day` per year shown the same day)
// must still fall into exactly one page each, or a page repeats one memory and skips its twin.
describe('MemoryRepository.searchAccessible paging', () => {
  it('returns every memory exactly once when pages split memories with the same dates', async () => {
    const { ctx, sut } = setup();
    const { user } = await ctx.newUser();
    const showAt = new Date('2026-06-13T00:00:00.000Z');
    const memoryAt = new Date('2020-06-13T00:00:00.000Z');

    const created: string[] = [];
    for (let index = 0; index < 6; index++) {
      const { asset } = await ctx.newAsset({ ownerId: user.id });
      const { memory } = await ctx.newMemory({ ownerId: user.id, showAt, memoryAt });
      await ctx.newMemoryAsset({ memoryId: memory.id, assetId: asset.id });
      created.push(memory.id);
    }

    const seen: string[] = [];
    for (let page = 1; page <= 3; page++) {
      const memories = await sut.searchAccessible(user.id, { order: AssetOrderWithRandom.Desc, size: 2, page });
      seen.push(...memories.map(({ id }) => id));
    }

    expect(seen.toSorted()).toEqual(created.toSorted());
  });
});
