/**
Marking a photo of a stack while another photo of the same stack is being written
(specs/2026-12-27-private-mode-design.md, "Counts and covers"). `markPrivate` touches the stack, then its other
members; the other write's trigger (`asset_private_stand_in_touch`) holds its member and touches the stack. Both
must commit: the mark skips a member another transaction holds, whose own write re-sends it anyway.

Mutation-checked once: with `SKIP LOCKED` taken out of `touchStacksOf`'s member touch, Postgres aborts one of the two
with "deadlock detected".
*/
import { Kysely, sql } from 'kysely';
import { PrivateModeRepository } from 'src/gallery/repositories/private-mode.repository.js';
import { PrivateModeService } from 'src/gallery/services/private-mode.service.js';
import { AssetRepository } from 'src/repositories/asset.repository.js';
import { EventRepository } from 'src/repositories/event.repository.js';
import { JobRepository } from 'src/repositories/job.repository.js';
import { LoggingRepository } from 'src/repositories/logging.repository.js';
import { ResourceRepository } from 'src/repositories/resource.repository.js';
import { DB } from 'src/schema/index.js';
import { insertPrivate } from 'test/gallery/private-mode.js';
import { newMediumService } from 'test/medium.factory.js';
import { getKyselyDB } from 'test/utils.js';

let database: Kysely<DB>;

beforeAll(async () => {
  database = await getKyselyDB();
});

describe('marking a photo of a stack', () => {
  it('while another photo of the stack is being written: neither waits for the other', async () => {
    const { ctx } = newMediumService(PrivateModeService, {
      database,
      real: [AssetRepository, PrivateModeRepository],
      mock: [EventRepository, JobRepository, LoggingRepository, ResourceRepository],
    });
    const { user } = await ctx.newUser();
    const assets = await Promise.all([0, 1, 2].map(() => ctx.newAsset({ ownerId: user.id })));
    const [p, a, b] = assets.map(({ asset }) => asset.id);
    await ctx.newStack({ ownerId: user.id }, [p, a, b]);
    // A private photo in the stack, so the other write's trigger touches the stack.
    await insertPrivate(database, p);

    let release!: () => void;
    const released = new Promise<void>((resolve) => (release = resolve));
    let hold!: () => void;
    const held = new Promise<void>((resolve) => (hold = resolve));
    const other = database.transaction().execute(async (tx) => {
      await sql`SELECT 1 FROM "asset" WHERE "id" = ${b} FOR NO KEY UPDATE`.execute(tx);
      hold();
      await released;
      await tx
        .updateTable('asset')
        .set({ fileCreatedAt: new Date('2020-01-01') })
        .where('id', '=', b)
        .execute();
    });
    await held;
    const mark = ctx.get(PrivateModeRepository).markPrivate([a]);
    // Long enough for the mark to hold the stack before the other write asks for it.
    setTimeout(release, 1000);

    const results = await Promise.allSettled([mark, other]);
    expect(results.map((result) => (result.status === 'rejected' ? String(result.reason) : 'done'))).toEqual([
      'done',
      'done',
    ]);
    const flags = await database.selectFrom('asset_private').select('assetId').where('assetId', '=', a).execute();
    expect(flags).toHaveLength(1);
  });
});
