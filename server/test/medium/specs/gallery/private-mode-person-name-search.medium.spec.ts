/**
The owner's people search by name and private mode (specs/2026-12-27-private-mode-design.md, "Counts and covers";
`personNotOnlyPrivate` in src/gallery/utils/person-private.ts). A person whose visible faces are all on photos the
reader may not see is left out. Whether a photo is private for the reader goes by the photo's owner, not the
person's: a person can hold a face on another user's photo (a Space editor tags it), and the reader's own unlock
never opens someone else's private photo.

| Person    | Only face on                   | Owner, unlocked | Owner, locked |
| --------- | ------------------------------ | --------------- | ------------- |
| `own`     | the owner's private photo      | listed          | not listed    |
| `theirs`  | another user's private photo   | not listed      | not listed    |
| `shown`   | another user's ordinary photo  | listed          | listed        |

Mutation-checked once: judging the photo by the person's owner (`person.ownerId`, no join) listed `theirs` for the
unlocked owner.
*/
import { Kysely } from 'kysely';
import { AssetRepository } from 'src/repositories/asset.repository.js';
import { ConfigRepository } from 'src/repositories/config.repository.js';
import { DatabaseRepository } from 'src/repositories/database.repository.js';
import { JobRepository } from 'src/repositories/job.repository.js';
import { LoggingRepository } from 'src/repositories/logging.repository.js';
import { PersonRepository } from 'src/repositories/person.repository.js';
import { SystemMetadataRepository } from 'src/repositories/system-metadata.repository.js';
import { DB } from 'src/schema/index.js';
import { BaseService } from 'src/services/base.service.js';
import { unlockSessions } from 'test/gallery/private-mode.js';
import { newMediumService } from 'test/medium.factory.js';
import { getKyselyDB } from 'test/utils.js';

let database: Kysely<DB>;

beforeAll(async () => {
  database = await getKyselyDB();
});

describe('people search by name', () => {
  it("judges each face by its photo's owner", async () => {
    const { ctx } = newMediumService(BaseService, {
      database,
      real: [AssetRepository, ConfigRepository, DatabaseRepository, PersonRepository, SystemMetadataRepository],
      mock: [JobRepository, LoggingRepository],
    });
    const { user: owner } = await ctx.newUser();
    const { user: other } = await ctx.newUser();
    const { session: unlocked } = await ctx.newSession({ userId: owner.id });
    const { session: locked } = await ctx.newSession({ userId: owner.id });
    await unlockSessions(ctx.database, unlocked.id);

    const { asset: mine } = await ctx.newAsset({ ownerId: owner.id });
    const { asset: hidden } = await ctx.newAsset({ ownerId: other.id });
    const { asset: plain } = await ctx.newAsset({ ownerId: other.id });
    await ctx.database
      .insertInto('asset_private')
      .values([{ assetId: mine.id }, { assetId: hidden.id }])
      .execute();
    const names = { own: mine.id, theirs: hidden.id, shown: plain.id };
    for (const [name, assetId] of Object.entries(names)) {
      const { person } = await ctx.newPerson({ ownerId: owner.id, name: `Person ${name}` });
      await ctx.newAssetFace({ assetId, personGroupId: person.personGroupId });
    }

    const search = async (sessionId: string) => {
      const people = await ctx.get(PersonRepository).getByName(owner.id, 'Person', {
        withHidden: false,
        privateViewer: { userId: owner.id, sessionId },
      });
      return people.map(({ name }) => name).toSorted();
    };
    await expect(search(unlocked.id)).resolves.toEqual(['Person own', 'Person shown']);
    await expect(search(locked.id)).resolves.toEqual(['Person shown']);
  });
});
