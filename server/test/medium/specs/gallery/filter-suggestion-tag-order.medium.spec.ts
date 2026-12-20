import { Kysely, sql } from 'kysely';
import { FilterSuggestionRepository } from 'src/gallery/repositories/filter-suggestion.repository.js';
import { LoggingRepository } from 'src/repositories/logging.repository.js';
import { DB } from 'src/schema/index.js';
import { BaseService } from 'src/services/base.service.js';
import { newMediumService } from 'test/medium.factory.js';
import { getKyselyDB } from 'test/utils.js';

// Tag names are unique per user only, so the photos of a Space can carry several tags with one name.
describe('order of tags with equal names', () => {
  let sut: FilterSuggestionRepository;
  let ownerId: string;
  let expected: string[];

  beforeAll(async () => {
    const db: Kysely<DB> = await getKyselyDB();
    sut = new FilterSuggestionRepository(db);
    const { ctx } = newMediumService(BaseService, { database: db, real: [], mock: [LoggingRepository] });
    const { user: owner } = await ctx.newUser();
    ownerId = owner.id;
    for (let n = 0; n < 12; n++) {
      const { user } = await ctx.newUser();
      await ctx.newTag({ userId: user.id, value: 'same' });
    }
    // Many photos for few tags: Postgres then removes the duplicates by hashing, which leaves them in no order.
    await sql`
      INSERT INTO asset ("ownerId", type, "originalPath", "fileCreatedAt", "fileModifiedAt", "localDateTime", checksum,
        "checksumAlgorithm", "originalFileName", visibility)
      SELECT ${ownerId}::uuid, 'IMAGE', '/tagged/' || i, now(), now(), now(), decode(md5(i::text), 'hex'), 'sha1',
        i || '.jpg', 'timeline'
      FROM generate_series(1, 500) AS i
    `.execute(db);
    await sql`INSERT INTO tag_asset ("tagId", "assetId") SELECT tag.id, asset.id FROM tag CROSS JOIN asset`.execute(db);
    await sql`ANALYZE`.execute(db);
    const tags = await db.selectFrom('tag').select('id').execute();
    expected = tags.map(({ id }) => id).toSorted();
  });

  it('is fixed in the filter panel', async () => {
    const { tags } = await sut.getFilterSuggestions([ownerId], {});

    expect(tags.map(({ id }) => id)).toEqual(expected);
  });

  it('is fixed in the tag suggestions', async () => {
    const tags = await sut.getAccessibleTags([ownerId]);

    expect(tags.map(({ id }) => id)).toEqual(expected);
  });
});
