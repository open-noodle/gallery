/**
Who a websocket push carrying photos may reach (specs/2026-12-27-private-mode-design.md, "Where it applies", live
pushes): `AssetPrivateAccess.getPrivatePushRecipients`, against the database. `private-outbound.spec.ts` tests the
routing on top of it with a mocked repository; this pins the query itself.

| Push to   | Photos                         | Private | Owned by the receiver | Sessions that may get it |
| --------- | ------------------------------ | ------- | --------------------- | ------------------------ |
| the owner | an ordinary photo              | none    | none                  | (no private photo)       |
| the owner | ordinary + private             | private | private               | the unlocked one only    |
| the owner | a Live Photo's video half      | half    | half                  | the unlocked one only    |
| the owner | another user's private photo   | it      | none                  | none                     |
| another   | the owner's private photo      | it      | none                  | none                     |

The owner has three sessions: unlocked until locked, locked, and one whose unlock has expired.

Mutation-checked: with the owner filter taken out of the owned-photo query, both rows about another user's photo fail.
*/
import { Kysely } from 'kysely';
import { AssetVisibility } from 'src/enum.js';
import { AccessRepository } from 'src/repositories/access.repository.js';
import { DB } from 'src/schema/index.js';
import { insertClusterGroup, mediumFactory } from 'test/medium.factory.js';
import { getKyselyDB } from 'test/utils.js';

let db: Kysely<DB>;

beforeAll(async () => {
  db = await getKyselyDB();
});

const seed = async () => {
  const owner = mediumFactory.userInsert({ clusterGroupId: await insertClusterGroup(db) });
  const other = mediumFactory.userInsert({ clusterGroupId: await insertClusterGroup(db) });
  await db.insertInto('user').values([owner, other]).execute();
  const [unlocked, locked, expired] = [0, 1, 2].map(() => mediumFactory.sessionInsert({ userId: owner.id }));
  const otherSession = mediumFactory.sessionInsert({ userId: other.id });
  await db.insertInto('session').values([unlocked, locked, expired, otherSession]).execute();
  await db
    .insertInto('session_private_unlock')
    .values([
      { sessionId: unlocked.id, expiresAt: null },
      { sessionId: expired.id, expiresAt: new Date(Date.now() - 60_000) },
      { sessionId: otherSession.id, expiresAt: null },
    ])
    .execute();

  const ordinary = mediumFactory.assetInsert({ ownerId: owner.id });
  const privatePhoto = mediumFactory.assetInsert({ ownerId: owner.id });
  const videoHalf = mediumFactory.assetInsert({ ownerId: owner.id, visibility: AssetVisibility.Hidden });
  const still = mediumFactory.assetInsert({ ownerId: owner.id, livePhotoVideoId: null });
  const othersPrivate = mediumFactory.assetInsert({ ownerId: other.id });
  await db.insertInto('asset').values([ordinary, privatePhoto, videoHalf, still, othersPrivate]).execute();
  await db
    .insertInto('asset_private')
    .values([privatePhoto, still, othersPrivate].map(({ id }) => ({ assetId: id })))
    .execute();
  // Linking a video half to a private still makes it private (the asset_live_photo_private trigger).
  await db.updateTable('asset').set({ livePhotoVideoId: videoHalf.id }).where('id', '=', still.id).execute();

  return { owner, other, unlocked, ordinary, privatePhoto, videoHalf, othersPrivate };
};

const recipients = async (userId: string, assetIds: string[]) => {
  const result = await new AccessRepository(db).assetPrivate.getPrivatePushRecipients(userId, new Set(assetIds));
  return {
    privateIds: [...result.privateIds].toSorted(),
    ownedIds: [...result.ownedIds].toSorted(),
    sessionIds: result.sessionIds.toSorted(),
  };
};

describe('who a push carrying photos may reach', () => {
  it('an ordinary photo needs no session check', async () => {
    const { owner, ordinary } = await seed();
    await expect(recipients(owner.id, [ordinary.id])).resolves.toEqual({
      privateIds: [],
      ownedIds: [],
      sessionIds: [],
    });
  });

  it("the owner's private photo goes to the unlocked session only", async () => {
    const { owner, unlocked, ordinary, privatePhoto } = await seed();
    await expect(recipients(owner.id, [ordinary.id, privatePhoto.id])).resolves.toEqual({
      privateIds: [privatePhoto.id],
      ownedIds: [privatePhoto.id],
      sessionIds: [unlocked.id],
    });
  });

  it("a Live Photo's video half follows its private still", async () => {
    const { owner, unlocked, videoHalf } = await seed();
    await expect(recipients(owner.id, [videoHalf.id])).resolves.toEqual({
      privateIds: [videoHalf.id],
      ownedIds: [videoHalf.id],
      sessionIds: [unlocked.id],
    });
  });

  it("another user's private photo goes to none of the owner's sessions", async () => {
    const { owner, othersPrivate } = await seed();
    await expect(recipients(owner.id, [othersPrivate.id])).resolves.toEqual({
      privateIds: [othersPrivate.id],
      ownedIds: [],
      sessionIds: [],
    });
  });

  it("the owner's private photo goes to none of another user's sessions, unlocked or not", async () => {
    const { other, privatePhoto } = await seed();
    await expect(recipients(other.id, [privatePhoto.id])).resolves.toEqual({
      privateIds: [privatePhoto.id],
      ownedIds: [],
      sessionIds: [],
    });
  });
});
