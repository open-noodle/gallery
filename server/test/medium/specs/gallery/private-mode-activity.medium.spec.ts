/**
Private mode on album comments and likes (specs/2026-12-27-private-mode-design.md, "A photo the caller cannot see is a
photo that is not there"). A comment or like names a photo of the album. A private photo the caller may not see
answers exactly as a photo that is not in the album, so the answer tells nobody which ids are private, and nothing is
written.

| Photo named, by a comment or a like       | A member          | Its owner, locked | Its owner, unlocked |
| ----------------------------------------- | ----------------- | ----------------- | ------------------- |
| an ordinary photo of the album (control)  | written           | written           | written             |
| the owner's private photo in the album    | "Asset not found" | "Asset not found" | written             |
| a photo that is not in the album          | "Asset not found" | "Asset not found" | "Asset not found"   |

A second like of the private photo by its unlocked owner is a duplicate, as for any photo.

Mutation-checked: with the album lookup taken out of `requireAlbumPhotoFor`, the "not in the album" rows fail; with
the private viewer taken out of the like's duplicate search, the second like is written again.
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
import { insertPrivate } from 'test/gallery/private-mode.js';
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
  await insertPrivate(database, secret.id);
  const { asset: elsewhere } = await ctx.newAsset({ ownerId: owner.id });

  const { session } = await ctx.newSession({ userId: owner.id });
  await database
    .insertInto('session_private_unlock')
    .values({ sessionId: session.id, expiresAt: new Date(Date.now() + 60_000) })
    .execute();
  const { session: locked } = await ctx.newSession({ userId: owner.id });
  const unlockedOwner = factory.auth({ user: owner, session: { id: session.id } });
  const lockedOwner = factory.auth({ user: owner, session: { id: locked.id } });
  const member = factory.auth({ user: sharedWith });

  const react = (auth: AuthDto, assetId: string, type: ReactionType) =>
    sut.create(auth, { albumId: album.id, assetId, type, ...(type === ReactionType.COMMENT && { comment: 'hi' }) });
  const written = () =>
    database.selectFrom('activity').select('assetId').where('albumId', '=', album.id).orderBy('createdAt').execute();
  return { album, ordinary, secret, elsewhere, unlockedOwner, lockedOwner, member, react, written };
};

/** The answer to a request, as the caller sees it: its error's class and message, or that it was written. */
const answer = (request: Promise<unknown>) =>
  request.then(() => 'written').catch((error: Error) => `${error.constructor.name}: ${error.message}`);

describe('album comments and likes under private mode', () => {
  it.each([ReactionType.COMMENT, ReactionType.LIKE])(
    "a member's or the locked owner's %s on a private photo answers as one on a photo not in the album",
    async (type) => {
      const { ordinary, secret, elsewhere, member, lockedOwner, react, written } = await setup();

      for (const auth of [member, lockedOwner]) {
        await expect(answer(react(auth, ordinary.id, type))).resolves.toBe('written');
        const onSecret = await answer(react(auth, secret.id, type));
        const onElsewhere = await answer(react(auth, elsewhere.id, type));

        expect(onSecret).toBe('BadRequestException: Asset not found');
        expect(onElsewhere).toBe(onSecret);
      }
      await expect(written()).resolves.toEqual([{ assetId: ordinary.id }, { assetId: ordinary.id }]);
    },
  );

  it.each([ReactionType.COMMENT, ReactionType.LIKE])(
    'the unlocked owner may %s the private photo, and not a photo outside the album',
    async (type) => {
      const { secret, elsewhere, unlockedOwner, react, written } = await setup();

      await expect(answer(react(unlockedOwner, secret.id, type))).resolves.toBe('written');
      await expect(answer(react(unlockedOwner, elsewhere.id, type))).resolves.toBe(
        'BadRequestException: Asset not found',
      );
      await expect(written()).resolves.toEqual([{ assetId: secret.id }]);
    },
  );

  it("the unlocked owner's second like of the private photo is a duplicate", async () => {
    const { secret, unlockedOwner, react, written } = await setup();

    await expect(react(unlockedOwner, secret.id, ReactionType.LIKE)).resolves.toMatchObject({ duplicate: false });
    await expect(react(unlockedOwner, secret.id, ReactionType.LIKE)).resolves.toMatchObject({ duplicate: true });
    await expect(written()).resolves.toEqual([{ assetId: secret.id }]);
  });
});
