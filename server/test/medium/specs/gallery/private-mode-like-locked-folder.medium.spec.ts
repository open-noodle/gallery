/**
Never stricter than the Locked Folder (specs/2026-12-27-private-mode-design.md, the owner's rule of 2026-12-27): where a
Locked Folder photo gets through, a private photo does too. The test counts both, so a change that drops either fails.
The admin's takeout is pinned by the canary sweep (`private-mode-canary-sweep.medium.spec.ts`); the heatmap by the RBAC
oracle.
*/
import { Kysely } from 'kysely';
import { AssetVisibility } from 'src/enum.js';
import { AssetRepository } from 'src/repositories/asset.repository.js';
import { LoggingRepository } from 'src/repositories/logging.repository.js';
import { UserRepository } from 'src/repositories/user.repository.js';
import { DB } from 'src/schema/index.js';
import { UserAdminService } from 'src/services/user-admin.service.js';
import { insertPrivate } from 'test/gallery/private-mode.js';
import { newMediumService } from 'test/medium.factory.js';
import { factory } from 'test/small.factory.js';
import { getKyselyDB } from 'test/utils.js';

let database: Kysely<DB>;

beforeAll(async () => {
  database = await getKyselyDB();
});

describe("the admin's per-user photo counts", () => {
  it('count private photos, as they count the Locked Folder', async () => {
    const { sut, ctx } = newMediumService(UserAdminService, {
      database,
      real: [AssetRepository, UserRepository],
      mock: [LoggingRepository],
    });
    const { user: admin } = await ctx.newUser({ isAdmin: true });
    const { user } = await ctx.newUser();
    await ctx.newAsset({ ownerId: user.id });
    // Two private photos and one Locked, so that counting the Locked one in place of the private ones shows.
    for (let index = 0; index < 2; index++) {
      const { asset: secret } = await ctx.newAsset({ ownerId: user.id });
      await insertPrivate(database, secret.id);
    }
    await ctx.newAsset({ ownerId: user.id, visibility: AssetVisibility.Locked });
    const auth = factory.auth({ user: { id: admin.id, isAdmin: true } });

    await expect(sut.getStatistics(auth, user.id, {})).resolves.toMatchObject({ images: 3 });
    await expect(sut.getStatistics(auth, user.id, { visibility: AssetVisibility.Locked })).resolves.toMatchObject({
      images: 1,
    });
  });
});
