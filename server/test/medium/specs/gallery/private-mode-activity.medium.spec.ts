/**
Private mode on album comments and likes (specs/2026-12-27-private-mode-design.md, "A photo the caller cannot see is a
photo that is not there"). A comment or like names a photo of the album. A private photo the caller may not see
answers exactly as a photo that is not in the album, so the answer tells nobody which ids are private, and nothing is
written.

| Photo named                               | A member's comment    | Its unlocked owner's comment |
| ----------------------------------------- | --------------------- | ---------------------------- |
| an ordinary photo of the album (control)  | written               | written                      |
| the owner's private photo in the album    | "Asset not found"     | written                      |
| a photo that is not in the album          | "Asset not found"     | "Asset not found"            |

Mutation-checked: with the album lookup taken out of `requireAlbumPhotoFor`, the "not in the album" rows fail.
*/
import { Kysely } from 'kysely';
import { ReactionType } from 'src/dtos/activity.dto.js';
import { AuthDto } from 'src/dtos/auth.dto.js';
import { AccessRepository } from 'src/repositories/access.repository.js';
import { ActivityRepository } from 'src/repositories/activity.repository.js';
import { AlbumUserRepository } from 'src/repositories/album-user.repository.js';
import { AlbumRepository } from 'src/repositories/album.repository.js';
import { AssetRepository } from 'src/repositories/asset.repository.js';
import { LoggingRepository } from 'src/repositories/logging.repository.js';
import { ResourceRepository } from 'src/repositories/resource.repository.js';
import { SessionRepository } from 'src/repositories/session.repository.js';
import { UserRepository } from 'src/repositories/user.repository.js';
import { DB } from 'src/schema/index.js';
import { ActivityService } from 'src/services/activity.service.js';
import { newMediumService } from 'test/medium.factory.js';
import { factory } from 'test/small.factory.js';
import { getKyselyDB } from 'test/utils.js';

let database: Kysely<DB>;

beforeAll(async () => {
  database = await getKyselyDB();
});

const setup = async () => {
  const { sut, ctx } = newMediumService(ActivityService, {
    database,
    real: [
      AccessRepository,
      ActivityRepository,
      AlbumRepository,
      AlbumUserRepository,
      AssetRepository,
      SessionRepository,
      UserRepository,
    ],
    mock: [LoggingRepository, ResourceRepository],
  });
  const { album, asset: ordinary, owner, sharedWith } = await ctx.newSharedAlbum();
  const { asset: secret } = await ctx.newAsset({ ownerId: owner.id });
  await ctx.newAlbumAsset({ albumId: album.id, assetId: secret.id });
  await database.insertInto('asset_private').values({ assetId: secret.id }).execute();
  const { asset: elsewhere } = await ctx.newAsset({ ownerId: owner.id });

  const { session } = await ctx.newSession({ userId: owner.id });
  await database
    .insertInto('session_private_unlock')
    .values({ sessionId: session.id, expiresAt: new Date(Date.now() + 60_000) })
    .execute();
  const unlockedOwner = factory.auth({ user: owner, session: { id: session.id } });
  const member = factory.auth({ user: sharedWith });

  const comment = (auth: AuthDto, assetId: string) =>
    sut.create(auth, { albumId: album.id, assetId, type: ReactionType.COMMENT, comment: 'hi' });
  const written = () =>
    database.selectFrom('activity').select('assetId').where('albumId', '=', album.id).orderBy('createdAt').execute();
  return { album, ordinary, secret, elsewhere, unlockedOwner, member, comment, written };
};

/** The answer to a request, as the caller sees it: its error's class and message, or that it was written. */
const answer = (request: Promise<unknown>) =>
  request.then(() => 'written').catch((error: Error) => `${error.constructor.name}: ${error.message}`);

describe('album comments under private mode', () => {
  it("a member's comment on a private photo answers as one on a photo not in the album, and writes nothing", async () => {
    const { ordinary, secret, elsewhere, member, comment, written } = await setup();

    await expect(answer(comment(member, ordinary.id))).resolves.toBe('written');
    const onSecret = await answer(comment(member, secret.id));
    const onElsewhere = await answer(comment(member, elsewhere.id));

    expect(onSecret).toBe('BadRequestException: Asset not found');
    expect(onElsewhere).toBe(onSecret);
    await expect(written()).resolves.toEqual([{ assetId: ordinary.id }]);
  });

  it('the unlocked owner may comment on the private photo, and not on a photo outside the album', async () => {
    const { secret, elsewhere, unlockedOwner, comment, written } = await setup();

    await expect(answer(comment(unlockedOwner, secret.id))).resolves.toBe('written');
    await expect(answer(comment(unlockedOwner, elsewhere.id))).resolves.toBe('BadRequestException: Asset not found');
    await expect(written()).resolves.toEqual([{ assetId: secret.id }]);
  });
});
