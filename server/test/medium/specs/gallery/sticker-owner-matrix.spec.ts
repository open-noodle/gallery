/**
Uploaded stickers: ACTOR × STICKER × OPERATION matrix.

The access oracle reaches `checkAccess` only. Stickers have no such check: every query asks for the owner. Putting one on
a photo needs edit access to the photo, and the sticker has to be the caller's own or on that photo already, or an id on
a photo would show someone else's picture (specs/2026-12-25-lenses-and-stickers-design.md, "Whose sticker").

Every combination is enumerated:
  actors    the photo's owner; one actor per SharedSpaceRole who does not own the photo; a partner of the owner; an
            Editor of a shared album holding the photo; a shared link of the owner's holding the photo; a non-member
            user; a non-member server admin
  stickers  the caller's own; someone else's; one that is on the photo already and was deleted by whoever put it there
  operations putting it on the photo, reading its picture, deleting it

The expected outcome is written out below and imports nothing from the production code. Per case the database is read
afterwards: a refused call leaves the drawing and every sticker as they were.

Mutation check: dropping the owner from getStickerPictures or deleteSticker, or the access check from setMarkup, must
fail this spec.
*/
import { Kysely } from 'kysely';
import { createHash } from 'node:crypto';
import { AlbumUserRole, SharedLinkType, SharedSpaceRole } from 'src/enum.js';
import type { MarkupMark } from 'src/gallery/dtos/markup.dto.js';
import { ImageAdjustRepository } from 'src/gallery/repositories/image-adjust.repository.js';
import { GalleryAssetService } from 'src/gallery/services/gallery-asset.service.js';
import { StickerService } from 'src/gallery/services/sticker.service.js';
import { AccessRepository } from 'src/repositories/access.repository.js';
import { AlbumUserRepository } from 'src/repositories/album-user.repository.js';
import { AlbumRepository } from 'src/repositories/album.repository.js';
import { AssetRepository } from 'src/repositories/asset.repository.js';
import { CryptoRepository } from 'src/repositories/crypto.repository.js';
import { JobRepository } from 'src/repositories/job.repository.js';
import { LoggingRepository } from 'src/repositories/logging.repository.js';
import { PartnerRepository } from 'src/repositories/partner.repository.js';
import { SharedLinkRepository } from 'src/repositories/shared-link.repository.js';
import { SharedSpaceRepository } from 'src/repositories/shared-space.repository.js';
import { UserRepository } from 'src/repositories/user.repository.js';
import { DB } from 'src/schema/index.js';
import { newMediumService } from 'test/medium.factory.js';
import { factory } from 'test/small.factory.js';
import { getKyselyDB } from 'test/utils.js';

let defaultDatabase: Kysely<DB>;

beforeAll(async () => {
  defaultDatabase = await getKyselyDB();
});

/** Every SharedSpaceRole maps to an actor who holds it without owning the photo; a new role fails the lookup. */
const ACTOR_FOR_ROLE: Record<SharedSpaceRole, Actor> = {
  [SharedSpaceRole.Owner]: 'space-owner',
  [SharedSpaceRole.Editor]: 'space-editor',
  [SharedSpaceRole.Viewer]: 'space-viewer',
};
const EXTRA_ACTORS = [
  'asset-owner',
  'partner',
  'album-editor',
  'shared-link',
  'non-member',
  'non-member-admin',
] as const;
type Actor = 'space-owner' | 'space-editor' | 'space-viewer' | (typeof EXTRA_ACTORS)[number];
const ACTORS: Actor[] = [...EXTRA_ACTORS, ...Object.values(SharedSpaceRole).map((role) => ACTOR_FOR_ROLE[role])];

const STICKERS = ['own', 'someone-elses', 'on-the-photo'] as const;
type Sticker = (typeof STICKERS)[number];
const OPERATIONS = ['put', 'read', 'delete'] as const;
type Operation = (typeof OPERATIONS)[number];

/** The photo's owner, and an Owner or Editor of a space holding it; nobody else, and never a shared link. */
const MAY_EDIT: ReadonlySet<Actor> = new Set<Actor>(['asset-owner', 'space-owner', 'space-editor']);

type Outcome = 'ok' | 'no-access' | 'not-found';

const expectedOutcome = (actor: Actor, sticker: Sticker, operation: Operation): Outcome => {
  switch (operation) {
    case 'put': {
      if (!MAY_EDIT.has(actor)) {
        return 'no-access';
      }
      return sticker === 'someone-elses' ? 'not-found' : 'ok';
    }
    case 'read': {
      return sticker === 'own' ? 'ok' : 'not-found';
    }
    // Deleting what is not there, or not yours, is answered alike and removes nothing.
    case 'delete': {
      return 'ok';
    }
  }
};

/** 2 x 1 pixels: opaque red, and nothing. */
const PNG = 'iVBORw0KGgoAAAANSUhEUgAAAAIAAAABCAYAAAD0In+KAAAAD0lEQVR4nGP4z8AARAwMAAz8Af9c/RSVAAAAAElFTkSuQmCC';
const KEPT_ID = '6f0f0a52-7a0b-4bfb-8a41-0d3f7c1f0a01';
const KEPT = Buffer.from('kept with the photo').toString('base64');

const mark = (picture: string): MarkupMark => ({
  kind: 'picture',
  color: '#000000',
  width: 200,
  opacity: 100,
  points: [0.5, 0.5],
  picture,
});

const setup = async () => {
  const repositories = {
    database: defaultDatabase,
    real: [
      AccessRepository,
      AlbumRepository,
      AlbumUserRepository,
      AssetRepository,
      CryptoRepository,
      ImageAdjustRepository,
      PartnerRepository,
      SharedLinkRepository,
      SharedSpaceRepository,
      UserRepository,
    ],
    mock: [JobRepository, LoggingRepository],
  };
  const { sut: assets, ctx } = newMediumService(GalleryAssetService, repositories);
  const { sut: stickers } = newMediumService(StickerService, repositories);
  ctx.getMock(JobRepository).queue.mockResolvedValue();

  const { user: owner } = await ctx.newUser();
  const { user: spaceOwner } = await ctx.newUser();
  const { user: spaceEditor } = await ctx.newUser();
  const { user: spaceViewer } = await ctx.newUser();
  const { user: partner } = await ctx.newUser();
  const { user: albumEditor } = await ctx.newUser();
  const { user: nonMember } = await ctx.newUser();
  const { user: admin } = await ctx.newUser({ isAdmin: true });

  const { asset } = await ctx.newAsset({ ownerId: owner.id });
  await ctx.newExif({ assetId: asset.id, exifImageWidth: 400, exifImageHeight: 300 });

  const { space } = await ctx.newSharedSpace({ createdById: owner.id });
  await ctx.newSharedSpaceMember({ spaceId: space.id, userId: owner.id, role: SharedSpaceRole.Owner });
  await ctx.newSharedSpaceMember({ spaceId: space.id, userId: spaceOwner.id, role: SharedSpaceRole.Owner });
  await ctx.newSharedSpaceMember({ spaceId: space.id, userId: spaceEditor.id, role: SharedSpaceRole.Editor });
  await ctx.newSharedSpaceMember({ spaceId: space.id, userId: spaceViewer.id, role: SharedSpaceRole.Viewer });
  await ctx.newSharedSpaceAsset({ spaceId: space.id, assetId: asset.id, addedById: owner.id });

  await ctx.newPartner({ sharedById: owner.id, sharedWithId: partner.id });

  const { result: album } = await ctx.newAlbum({ ownerId: owner.id, albumName: 'shared' }, [asset.id]);
  await ctx.newAlbumUser({ albumId: album.id, userId: albumEditor.id, role: AlbumUserRole.Editor });

  const { sharedLink } = await ctx.newSharedLink({
    userId: owner.id,
    type: SharedLinkType.Individual,
    assetIds: [asset.id],
  });

  const user = (u: { id: string; email: string; isAdmin: boolean }) =>
    factory.auth({ user: { id: u.id, email: u.email, isAdmin: u.isAdmin } });
  const auths: Record<Actor, ReturnType<typeof factory.auth>> = {
    'asset-owner': user(owner),
    'space-owner': user(spaceOwner),
    'space-editor': user(spaceEditor),
    'space-viewer': user(spaceViewer),
    partner: user(partner),
    'album-editor': user(albumEditor),
    'shared-link': factory.auth({ user: { id: owner.id }, sharedLink: { id: sharedLink.id } }),
    'non-member': user(nonMember),
    'non-member-admin': user(admin),
  };

  return { assets, stickers, ctx, asset, auths };
};

const classify = (error: unknown): Outcome | string => {
  const message = error instanceof Error ? error.message : String(error);
  if (message.startsWith('Not found or no')) {
    return 'no-access';
  }
  return message === 'Sticker not found' ? 'not-found' : `unexpected:${message}`;
};

describe('uploaded stickers: actor × sticker × operation', () => {
  it('maps every SharedSpaceRole to an actor', () => {
    for (const role of Object.values(SharedSpaceRole)) {
      expect(ACTOR_FOR_ROLE[role]).toBeDefined();
    }
  });

  it('allows exactly the truth table, and a refused call changes nothing', async () => {
    const { assets, stickers, ctx, asset, auths } = await setup();
    const repository = ctx.get(ImageAdjustRepository);
    const { user: stranger } = await ctx.newUser();
    const allStickers = async () => {
      const rows = await ctx.database.selectFrom('user_sticker').select('id').orderBy('id').execute();
      return rows.map(({ id }) => id);
    };

    const grid: Record<string, string> = {};
    const mismatches: string[] = [];

    for (const actor of ACTORS) {
      for (const sticker of STICKERS) {
        for (const operation of OPERATIONS) {
          const key = `${actor}|${sticker}|${operation}`;
          await repository.upsertMarkup(
            asset.id,
            { marks: [mark(KEPT_ID)], highlight: null, ink: Buffer.from(PNG, 'base64') },
            { [KEPT_ID]: KEPT },
          );
          await ctx.database.deleteFrom('user_sticker').execute();
          const { id: own } = await stickers.create(auths[actor], { picture: PNG });
          const other = await repository.addSticker(
            stranger.id,
            Buffer.from(PNG, 'base64'),
            createHash('sha1').update('x').digest(),
          );
          const id = { own, 'someone-elses': other.id, 'on-the-photo': KEPT_ID }[sticker];

          let actual: Outcome | string = 'ok';
          try {
            switch (operation) {
              case 'put': {
                await assets.setMarkup(auths[actor], asset.id, { marks: [mark(id)], ink: PNG });
                break;
              }
              case 'read': {
                await stickers.getPicture(auths[actor], id);
                break;
              }
              case 'delete': {
                await stickers.delete(auths[actor], id);
                break;
              }
            }
          } catch (error) {
            actual = classify(error);
          }

          const expected = expectedOutcome(actor, sticker, operation);
          if (actual !== expected) {
            mismatches.push(`${key}: outcome ${actual}, expected ${expected}`);
          }

          const { pictures } = await repository.getMarks(asset.id);
          const wantPictures =
            operation === 'put' && expected === 'ok' && sticker === 'own' ? { [own]: PNG } : { [KEPT_ID]: KEPT };
          if (JSON.stringify(pictures) !== JSON.stringify(wantPictures)) {
            mismatches.push(`${key}: the photo has ${Object.keys(pictures).join(', ')}`);
          }
          const wantStickers = operation === 'delete' && sticker === 'own' ? [other.id] : [own, other.id].toSorted();
          const left = await allStickers();
          if (JSON.stringify(left) !== JSON.stringify(wantStickers)) {
            mismatches.push(`${key}: ${left.length} stickers left, expected ${wantStickers.length}`);
          }
          grid[key] = actual;
        }
      }
    }

    expect(mismatches).toEqual([]);
    expect(Object.keys(grid)).toHaveLength(ACTORS.length * STICKERS.length * OPERATIONS.length);
    expect(Object.fromEntries(Object.entries(grid).toSorted(([a], [b]) => a.localeCompare(b)))).toMatchSnapshot();
  });

  it('keeps one of the same picture, and lists the newest first', async () => {
    const { stickers, auths } = await setup();
    const auth = auths['asset-owner'];
    const other = Buffer.from(PNG, 'base64');
    other.writeUInt32BE(3, 16);

    const first = await stickers.create(auth, { picture: PNG });
    const second = await stickers.create(auth, { picture: other.toString('base64') });
    await expect(stickers.getAll(auth)).resolves.toMatchObject([{ id: second.id }, { id: first.id }]);

    const again = await stickers.create(auth, { picture: PNG });
    expect(again.id).toBe(first.id);
    await expect(stickers.getAll(auth)).resolves.toMatchObject([{ id: first.id }, { id: second.id }]);
  });
});
