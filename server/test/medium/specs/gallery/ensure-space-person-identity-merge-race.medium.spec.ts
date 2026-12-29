import { Kysely, KyselyPlugin } from 'kysely';
import { DatabaseRepository } from 'src/repositories/database.repository.js';
import { FaceIdentityRepository } from 'src/repositories/face-identity.repository.js';
import { LoggingRepository } from 'src/repositories/logging.repository.js';
import { SharedSpaceRepository } from 'src/repositories/shared-space.repository.js';
import { DB } from 'src/schema/index.js';
import { BaseService } from 'src/services/base.service.js';
import { newMediumService } from 'test/medium.factory.js';
import { getKyselyDB } from 'test/utils.js';

let defaultDatabase: Kysely<DB>;

beforeAll(async () => {
  defaultDatabase = await getKyselyDB();
});

describe('ensureSpacePersonIdentity while a merge commits', () => {
  it('returns the surviving identity when the merge commits between its two reads', async () => {
    const { ctx } = newMediumService(BaseService, {
      database: defaultDatabase,
      real: [DatabaseRepository, FaceIdentityRepository, SharedSpaceRepository],
      mock: [LoggingRepository],
    });
    const faceIdentity = ctx.get(FaceIdentityRepository);
    const { user } = await ctx.newUser();
    // Two spaces: two people of one space would be a profile conflict, and mergeIdentities would do nothing.
    const newSpacePerson = async () => {
      const { space } = await ctx.newSharedSpace({ createdById: user.id });
      return ctx.get(SharedSpaceRepository).createPerson({ spaceId: space.id, name: '', type: 'person' });
    };
    const personA = await newSpacePerson();
    const personB = await newSpacePerson();
    const source = await faceIdentity.ensureSpacePersonIdentity(personA.id);
    const target = await faceIdentity.ensureSpacePersonIdentity(personB.id);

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
      .execute((trx) => faceIdentity.ensureSpacePersonIdentity(personA.id, trx.withPlugin(mergeAfterFirstRead)));

    expect(identity).toEqual(target);
    const remaining = await ctx.database
      .selectFrom('face_identity')
      .select('id')
      .where('id', 'in', [source.id, target.id])
      .execute();
    expect(remaining).toEqual([{ id: target.id }]);
  });
});
