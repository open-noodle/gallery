import { Kysely, KyselyPlugin } from 'kysely';
import { DatabaseRepository } from 'src/repositories/database.repository.js';
import { FaceIdentityRepository } from 'src/repositories/face-identity.repository.js';
import { LoggingRepository } from 'src/repositories/logging.repository.js';
import { DB } from 'src/schema/index.js';
import { BaseService } from 'src/services/base.service.js';
import { newMediumService } from 'test/medium.factory.js';
import { getKyselyDB } from 'test/utils.js';

let defaultDatabase: Kysely<DB>;

const setup = () => {
  const { ctx } = newMediumService(BaseService, {
    database: defaultDatabase,
    real: [DatabaseRepository, FaceIdentityRepository],
    mock: [LoggingRepository],
  });
  return { ctx, faceIdentity: ctx.get(FaceIdentityRepository) };
};

beforeAll(async () => {
  defaultDatabase = await getKyselyDB();
});

describe('ensurePersonIdentity while a merge commits', () => {
  it('returns the surviving identity when the merge commits between its two reads (#1550)', async () => {
    const { ctx, faceIdentity } = setup();
    // Two owners: two people of one owner would be a profile conflict, and mergeIdentities would do nothing.
    const { user: ownerA } = await ctx.newUser();
    const { user: ownerB } = await ctx.newUser();
    const { person: personA } = await ctx.newPerson({ ownerId: ownerA.id });
    const { person: personB } = await ctx.newPerson({ ownerId: ownerB.id });
    const source = await faceIdentity.ensurePersonIdentity(personA.personGroupId);
    const target = await faceIdentity.ensurePersonIdentity(personB.personGroupId);

    // Holds the caller's first read until a merge has committed on another connection of the pool.
    let reads = 0;
    const mergeAfterFirstRead: KyselyPlugin = {
      transformQuery: ({ node }) => node,
      transformResult: async ({ result }) => {
        if (++reads === 1) {
          expect(result.rows).toEqual([expect.objectContaining({ identityId: source.id })]);
          await faceIdentity.mergeIdentities({
            targetIdentityId: target.id,
            sourceIdentityIds: [source.id],
            source: 'manual',
          });
        }
        return result;
      },
    };

    const identity = await ctx.database
      .transaction()
      .execute((trx) => faceIdentity.ensurePersonIdentity(personA.personGroupId, trx.withPlugin(mergeAfterFirstRead)));

    expect(identity).toEqual(target);
    const remaining = await ctx.database
      .selectFrom('face_identity')
      .select('id')
      .where('id', 'in', [source.id, target.id])
      .execute();
    expect(remaining).toEqual([{ id: target.id }]);
  });
});
