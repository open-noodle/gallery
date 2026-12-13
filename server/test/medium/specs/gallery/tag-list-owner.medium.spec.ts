/**
`GET /tags` says whose each tag is (#915).

The tag list holds the caller's own tags plus tags on assets shared with them through a space (#647), so two tags can
carry the same name: a member's own empty `Strand` and the space owner's `Strand` on every photo. The search palette
told them apart by nothing and the member picked the empty one. Each listed tag now carries `ownerId`.

No permission changes: the same tags are listed as before, checked here for the member, the space owner and a user
outside the space. Mutation-checked: without `tag.userId` in the repository's select every `ownerId` is undefined.
*/
import { Kysely } from 'kysely';
import { AccessRepository } from 'src/repositories/access.repository.js';
import { DatabaseRepository } from 'src/repositories/database.repository.js';
import { EventRepository } from 'src/repositories/event.repository.js';
import { LoggingRepository } from 'src/repositories/logging.repository.js';
import { TagRepository } from 'src/repositories/tag.repository.js';
import { DB } from 'src/schema/index.js';
import { TagService } from 'src/services/tag.service.js';
import { newMediumService } from 'test/medium.factory.js';
import { factory } from 'test/small.factory.js';
import { getKyselyDB } from 'test/utils.js';

let defaultDatabase: Kysely<DB>;

beforeAll(async () => {
  defaultDatabase = await getKyselyDB();
});

const setup = async () => {
  const { sut, ctx } = newMediumService(TagService, {
    database: defaultDatabase,
    real: [AccessRepository, DatabaseRepository, TagRepository],
    mock: [EventRepository, LoggingRepository],
  });

  const { user: owner } = await ctx.newUser();
  const { user: member } = await ctx.newUser();
  const { user: outsider } = await ctx.newUser();
  const { space } = await ctx.newSharedSpace({ createdById: owner.id });
  await ctx.newSharedSpaceMember({ spaceId: space.id, userId: owner.id, role: 'owner' });
  await ctx.newSharedSpaceMember({ spaceId: space.id, userId: member.id, role: 'viewer' });

  const { asset } = await ctx.newAsset({ ownerId: owner.id });
  await ctx.newSharedSpaceAsset({ spaceId: space.id, assetId: asset.id, addedById: owner.id });

  const { tag: ownersTag } = await ctx.newTag({ userId: owner.id, value: 'Strand' });
  await ctx.newTagAsset({ tagIds: [ownersTag.id], assetIds: [asset.id] });
  const { tag: membersTag } = await ctx.newTag({ userId: member.id, value: 'Strand' });
  const { tag: outsidersTag } = await ctx.newTag({ userId: outsider.id, value: 'Strand' });

  return { sut, owner, member, outsider, ownersTag, membersTag, outsidersTag };
};

const listed = (tags: { id: string; value: string; ownerId?: string }[]) =>
  tags.map(({ id, value, ownerId }) => ({ id, value, ownerId })).sort((a, b) => a.id.localeCompare(b.id));

describe('GET /tags owner', () => {
  it("lists the member's own tag and the space owner's same-named tag, each with its owner", async () => {
    const { sut, owner, member, ownersTag, membersTag } = await setup();

    const tags = await sut.getAll(factory.auth({ user: { id: member.id } }));

    expect(listed(tags)).toEqual(
      listed([
        { id: ownersTag.id, value: 'Strand', ownerId: owner.id },
        { id: membersTag.id, value: 'Strand', ownerId: member.id },
      ]),
    );
  });

  it("lists only the space owner's own tag for the space owner: the member's empty tag is on no shared asset", async () => {
    const { sut, owner, ownersTag } = await setup();

    const tags = await sut.getAll(factory.auth({ user: { id: owner.id } }));

    expect(listed(tags)).toEqual([{ id: ownersTag.id, value: 'Strand', ownerId: owner.id }]);
  });

  it('lists only their own tag for a user outside the space', async () => {
    const { sut, outsider, outsidersTag } = await setup();

    const tags = await sut.getAll(factory.auth({ user: { id: outsider.id } }));

    expect(listed(tags)).toEqual([{ id: outsidersTag.id, value: 'Strand', ownerId: outsider.id }]);
  });
});
