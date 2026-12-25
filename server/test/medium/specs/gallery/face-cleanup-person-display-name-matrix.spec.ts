import { Kysely } from 'kysely';
import { FaceRepairRepository } from 'src/repositories/face-repair.repository.js';
import { DB } from 'src/schema/index.js';
import { seedSharedSpaceName } from 'test/gallery/person-name-fixture.js';
import { insertClusterGroup, insertPersonGroup, mediumFactory } from 'test/medium.factory.js';
import { getKyselyDB } from 'test/utils.js';

// Truth table for personDisplayName's visibility guards on the admin Face cleanup surfaces:
// a shared-space name resolves only when the viewer is a member with showInTimeline enabled, the
// profile is visible, its type matches the person's type, and its face is on a live asset.
const memberships = [false, true] as const;
const timelineSwitches = [false, true] as const;
const hiddens = [false, true] as const;
const typeMatches = [false, true] as const;
const assetStates = ['live', 'trashed', 'offline'] as const;

type MatrixCase = {
  member: (typeof memberships)[number];
  showInTimeline: (typeof timelineSwitches)[number];
  hidden: (typeof hiddens)[number];
  typeMatches: (typeof typeMatches)[number];
  assetState: (typeof assetStates)[number];
};

const expectedVisible = (matrixCase: MatrixCase) =>
  matrixCase.member &&
  matrixCase.showInTimeline &&
  !matrixCase.hidden &&
  matrixCase.typeMatches &&
  matrixCase.assetState === 'live';

describe('Face cleanup resolved-name visibility matrix', () => {
  let db: Kysely<DB>;

  beforeAll(async () => {
    db = await getKyselyDB();
  });

  it('resolves shared-space names only when every visibility guard passes', async () => {
    const sut = new FaceRepairRepository(db);
    const owner = mediumFactory.userInsert({ clusterGroupId: await insertClusterGroup(db) });
    const viewer = mediumFactory.userInsert({ clusterGroupId: await insertClusterGroup(db) });
    await db.insertInto('user').values([owner, viewer]).execute();

    const rows: { matrixCase: MatrixCase; personGroupId: string; expected: string }[] = [];
    for (const member of memberships) {
      for (const showInTimeline of timelineSwitches) {
        for (const hidden of hiddens) {
          for (const typeMatch of typeMatches) {
            for (const assetState of assetStates) {
              const matrixCase = { member, showInTimeline, hidden, typeMatches: typeMatch, assetState };
              const personGroupId = await insertPersonGroup(db, owner.id);
              const person = mediumFactory.personInsert({ personGroupId, ownerId: owner.id, name: '' });
              await db
                .insertInto('person')
                .values({ ...person, name: '' })
                .execute();
              const asset = mediumFactory.assetInsert({ ownerId: owner.id });
              await db.insertInto('asset').values(asset).execute();
              const face = mediumFactory.assetFaceInsert({ assetId: asset.id, personGroupId });
              await db.insertInto('asset_face').values(face).execute();
              const label = `Matrix ${rows.length}`;
              await seedSharedSpaceName(db, {
                personGroupId,
                ownerId: owner.id,
                viewerId: viewer.id,
                spacePersonName: label,
                assetFaceId: face.id,
                isHidden: hidden,
                type: typeMatch ? 'person' : 'pet',
                assetState,
                member: member ? { userId: viewer.id, showInTimeline } : null,
              });
              rows.push({ matrixCase, personGroupId, expected: expectedVisible(matrixCase) ? label : '' });
            }
          }
        }
      }
    }

    const { people, total } = await sut.searchOwnerPeople(owner.id, { page: 0, size: rows.length }, viewer.id);
    expect(total).toBe(rows.length);
    const pickerNames = new Map(people.map((row) => [row.id, row.name]));

    const grid: string[] = [];
    for (const row of rows) {
      const { matrixCase } = row;
      const label = [
        `member=${Number(matrixCase.member)}`,
        `timeline=${Number(matrixCase.showInTimeline)}`,
        `hidden=${Number(matrixCase.hidden)}`,
        `type=${Number(matrixCase.typeMatches)}`,
        `asset=${matrixCase.assetState}`,
      ].join('/');
      const pickerName = pickerNames.get(row.personGroupId);
      const metadata = await sut.getPersonMetadata(row.personGroupId, viewer.id);
      expect(pickerName, `${label} picker`).toBe(row.expected);
      expect(metadata?.name, `${label} metadata`).toBe(row.expected);
      grid.push(`${label}:${pickerName === '' && metadata?.name === '' ? '0' : '1'}`);
    }

    expect(grid.join('\n')).toMatchInlineSnapshot(`
      "member=0/timeline=0/hidden=0/type=0/asset=live:0
      member=0/timeline=0/hidden=0/type=0/asset=trashed:0
      member=0/timeline=0/hidden=0/type=0/asset=offline:0
      member=0/timeline=0/hidden=0/type=1/asset=live:0
      member=0/timeline=0/hidden=0/type=1/asset=trashed:0
      member=0/timeline=0/hidden=0/type=1/asset=offline:0
      member=0/timeline=0/hidden=1/type=0/asset=live:0
      member=0/timeline=0/hidden=1/type=0/asset=trashed:0
      member=0/timeline=0/hidden=1/type=0/asset=offline:0
      member=0/timeline=0/hidden=1/type=1/asset=live:0
      member=0/timeline=0/hidden=1/type=1/asset=trashed:0
      member=0/timeline=0/hidden=1/type=1/asset=offline:0
      member=0/timeline=1/hidden=0/type=0/asset=live:0
      member=0/timeline=1/hidden=0/type=0/asset=trashed:0
      member=0/timeline=1/hidden=0/type=0/asset=offline:0
      member=0/timeline=1/hidden=0/type=1/asset=live:0
      member=0/timeline=1/hidden=0/type=1/asset=trashed:0
      member=0/timeline=1/hidden=0/type=1/asset=offline:0
      member=0/timeline=1/hidden=1/type=0/asset=live:0
      member=0/timeline=1/hidden=1/type=0/asset=trashed:0
      member=0/timeline=1/hidden=1/type=0/asset=offline:0
      member=0/timeline=1/hidden=1/type=1/asset=live:0
      member=0/timeline=1/hidden=1/type=1/asset=trashed:0
      member=0/timeline=1/hidden=1/type=1/asset=offline:0
      member=1/timeline=0/hidden=0/type=0/asset=live:0
      member=1/timeline=0/hidden=0/type=0/asset=trashed:0
      member=1/timeline=0/hidden=0/type=0/asset=offline:0
      member=1/timeline=0/hidden=0/type=1/asset=live:0
      member=1/timeline=0/hidden=0/type=1/asset=trashed:0
      member=1/timeline=0/hidden=0/type=1/asset=offline:0
      member=1/timeline=0/hidden=1/type=0/asset=live:0
      member=1/timeline=0/hidden=1/type=0/asset=trashed:0
      member=1/timeline=0/hidden=1/type=0/asset=offline:0
      member=1/timeline=0/hidden=1/type=1/asset=live:0
      member=1/timeline=0/hidden=1/type=1/asset=trashed:0
      member=1/timeline=0/hidden=1/type=1/asset=offline:0
      member=1/timeline=1/hidden=0/type=0/asset=live:0
      member=1/timeline=1/hidden=0/type=0/asset=trashed:0
      member=1/timeline=1/hidden=0/type=0/asset=offline:0
      member=1/timeline=1/hidden=0/type=1/asset=live:1
      member=1/timeline=1/hidden=0/type=1/asset=trashed:0
      member=1/timeline=1/hidden=0/type=1/asset=offline:0
      member=1/timeline=1/hidden=1/type=0/asset=live:0
      member=1/timeline=1/hidden=1/type=0/asset=trashed:0
      member=1/timeline=1/hidden=1/type=0/asset=offline:0
      member=1/timeline=1/hidden=1/type=1/asset=live:0
      member=1/timeline=1/hidden=1/type=1/asset=trashed:0
      member=1/timeline=1/hidden=1/type=1/asset=offline:0"
    `);
  });
});
