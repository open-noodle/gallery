/**
Private mode on the names the admin's Face cleanup console inherits from Space profiles (`personDisplayName`,
src/gallery/utils/person-display-name.ts). A person with no name of its own shows the name of a Space profile of the
same face identity, when that profile has a face on a photo the admin can reach. A face on a private photo is one
the admin cannot see, as one in the Locked Folder (the console reads no Locked photo): it gives no name.

| The profile's only face is on   | Name shown |
| ------------------------------- | ---------- |
| an ordinary photo               | the name   |
| a private photo                 | none       |
| a private photo, then unmarked  | the name   |

The person search of the same console (`FaceRepairRepository.searchOwnerPeople`) copies the name rule inline and is
held to the same table.

Mutation-checked: with the check taken out of `personDisplayName`, the private row fails; with it taken out of
`searchOwnerPeople`'s named-profile step, the search's private row fails.
*/
import { Kysely } from 'kysely';
import { FaceRepairRepository } from 'src/repositories/face-repair.repository.js';
import { DB } from 'src/schema/index.js';
import { seedSharedSpaceName } from 'test/gallery/person-name-fixture.js';
import { insertClusterGroup, insertPersonGroup, mediumFactory } from 'test/medium.factory.js';
import { getKyselyDB } from 'test/utils.js';

let db: Kysely<DB>;

beforeAll(async () => {
  db = await getKyselyDB();
});

/** An unnamed person of `owner` whose face identity has a Space profile named `name`, its face on `owner`'s photo. */
const namedThroughSpace = async (name: string) => {
  const owner = mediumFactory.userInsert({ clusterGroupId: await insertClusterGroup(db) });
  const admin = mediumFactory.userInsert({ clusterGroupId: await insertClusterGroup(db), isAdmin: true });
  await db.insertInto('user').values([owner, admin]).execute();
  const personGroupId = await insertPersonGroup(db, owner.id);
  await db
    .insertInto('person')
    .values({ ...mediumFactory.personInsert({ personGroupId, ownerId: owner.id }), name: '' })
    .execute();
  const asset = mediumFactory.assetInsert({ ownerId: owner.id });
  await db.insertInto('asset').values(asset).execute();
  const face = mediumFactory.assetFaceInsert({ assetId: asset.id, personGroupId });
  await db.insertInto('asset_face').values(face).execute();
  await seedSharedSpaceName(db, {
    personGroupId,
    ownerId: owner.id,
    viewerId: admin.id,
    spacePersonName: name,
    assetFaceId: face.id,
  });
  return { personGroupId, adminId: admin.id, ownerId: owner.id, assetId: asset.id };
};

const shownName = async (personGroupId: string, adminId: string) => {
  const row = await new FaceRepairRepository(db).getPersonMetadata(personGroupId, adminId);
  return row?.name;
};

describe("the admin's Face cleanup names", () => {
  it('come from a Space profile whose face is on an ordinary photo', async () => {
    const { personGroupId, adminId } = await namedThroughSpace('Alice');
    await expect(shownName(personGroupId, adminId)).resolves.toBe('Alice');
  });

  it('do not come from a profile whose only face is on a private photo, and come back when it is unmarked', async () => {
    const { personGroupId, adminId, assetId } = await namedThroughSpace('Bea');
    await db.insertInto('asset_private').values({ assetId }).execute();
    await expect(shownName(personGroupId, adminId)).resolves.toBe('');

    await db.deleteFrom('asset_private').where('assetId', '=', assetId).execute();
    await expect(shownName(personGroupId, adminId)).resolves.toBe('Bea');
  });
});

/** The name the console's person search gives the person, among the owner's people. */
const searchedName = async (ownerId: string, personGroupId: string, adminId: string) => {
  const { people } = await new FaceRepairRepository(db).searchOwnerPeople(ownerId, { page: 0, size: 50 }, adminId);
  return people.find((person) => person.id === personGroupId)?.name;
};

describe("the admin's Face cleanup person search", () => {
  it('names a person from a Space profile whose face is on an ordinary photo', async () => {
    const { personGroupId, adminId, ownerId } = await namedThroughSpace('Cleo');
    await expect(searchedName(ownerId, personGroupId, adminId)).resolves.toBe('Cleo');
  });

  it('does not name one from a profile whose only face is on a private photo, until it is unmarked', async () => {
    const { personGroupId, adminId, ownerId, assetId } = await namedThroughSpace('Dora');
    await db.insertInto('asset_private').values({ assetId }).execute();
    await expect(searchedName(ownerId, personGroupId, adminId)).resolves.not.toBe('Dora');

    await db.deleteFrom('asset_private').where('assetId', '=', assetId).execute();
    await expect(searchedName(ownerId, personGroupId, adminId)).resolves.toBe('Dora');
  });
});
