// #1635: unlinking a library from a Space drops the Space's faces only for photos that leave the Space with it.
import { Kysely } from 'kysely';
import { SharedSpaceRole } from 'src/gallery/enum.js';
import { AlbumRepository } from 'src/repositories/album.repository.js';
import { AssetRepository } from 'src/repositories/asset.repository.js';
import { JobRepository } from 'src/repositories/job.repository.js';
import { LoggingRepository } from 'src/repositories/logging.repository.js';
import { PersonRepository } from 'src/repositories/person.repository.js';
import { SharedSpaceRepository } from 'src/repositories/shared-space.repository.js';
import { DB } from 'src/schema/index.js';
import { SharedSpaceService } from 'src/services/shared-space.service.js';
import { newMediumService } from 'test/medium.factory.js';
import { factory } from 'test/small.factory.js';
import { getKyselyDB } from 'test/utils.js';

let defaultDatabase: Kysely<DB>;

beforeAll(async () => {
  defaultDatabase = await getKyselyDB();
});

const setup = () => {
  const { ctx, sut } = newMediumService(SharedSpaceService, {
    database: defaultDatabase,
    real: [AlbumRepository, AssetRepository, PersonRepository, SharedSpaceRepository],
    mock: [JobRepository, LoggingRepository],
  });
  ctx.getMock(JobRepository).queue.mockResolvedValue();
  return { ctx, sut, sharedSpace: ctx.get(SharedSpaceRepository) };
};

type Context = ReturnType<typeof setup>['ctx'];
type Ids = { assetId: string; spaceId: string; otherSpaceId: string; ownerId: string; otherUserId: string };

const linkAlbum = async (ctx: Context, spaceId: string, ownerId: string, assetIds: string[], deletedAt?: Date) => {
  const { album } = await ctx.newAlbum({ ownerId, deletedAt }, assetIds);
  await ctx.newSharedSpaceAlbum({ spaceId, albumId: album.id });
  return album;
};

const staysThrough: Record<string, (ctx: Context, ids: Ids) => Promise<unknown>> = {
  'it was added directly': (ctx, { assetId, spaceId }) => ctx.newSharedSpaceAsset({ spaceId, assetId }),
  'a linked album holds it': (ctx, { assetId, spaceId, ownerId }) => linkAlbum(ctx, spaceId, ownerId, [assetId]),
  "it was contributed to another user's linked album": async (ctx, { assetId, spaceId, otherUserId }) => {
    const album = await linkAlbum(ctx, spaceId, otherUserId, []);
    await ctx.newAlbumSpaceAsset({ albumId: album.id, assetId, spaceId });
  },
};

const leavesDespite: Record<string, (ctx: Context, ids: Ids) => Promise<unknown>> = {
  'only the library held it': () => Promise.resolve(),
  'an album not linked to the Space holds it': (ctx, { assetId, ownerId }) => ctx.newAlbum({ ownerId }, [assetId]),
  'a linked album in the trash holds it': (ctx, { assetId, spaceId, ownerId }) =>
    linkAlbum(ctx, spaceId, ownerId, [assetId], new Date()),
  'it was added directly to another Space': (ctx, { assetId, otherSpaceId }) =>
    ctx.newSharedSpaceAsset({ spaceId: otherSpaceId, assetId }),
  'it was contributed to the linked album through another Space': async (
    ctx,
    { assetId, spaceId, otherSpaceId, otherUserId },
  ) => {
    const album = await linkAlbum(ctx, spaceId, otherUserId, []);
    await ctx.newSharedSpaceAlbum({ spaceId: otherSpaceId, albumId: album.id });
    await ctx.newAlbumSpaceAsset({ albumId: album.id, assetId, spaceId: otherSpaceId });
  },
};

// `mixed` has a face on the photo under test and on a library-only photo; `single` only on the photo under test.
const unlinkWith = async (arrange: (ctx: Context, ids: Ids) => Promise<unknown>) => {
  const { ctx, sut, sharedSpace } = setup();
  const { user: owner } = await ctx.newUser();
  const { user: otherUser } = await ctx.newUser();
  const { space } = await ctx.newSharedSpace({ createdById: owner.id });
  const { space: otherSpace } = await ctx.newSharedSpace({ createdById: owner.id });
  await ctx.newSharedSpaceMember({ spaceId: space.id, userId: owner.id, role: SharedSpaceRole.Owner });
  const { library } = await ctx.newLibrary({ ownerId: owner.id });
  await ctx.newSharedSpaceLibrary({ spaceId: space.id, libraryId: library.id });

  const { asset } = await ctx.newAsset({ ownerId: owner.id, libraryId: library.id });
  const { asset: libraryOnly } = await ctx.newAsset({ ownerId: owner.id, libraryId: library.id });
  await arrange(ctx, {
    assetId: asset.id,
    spaceId: space.id,
    otherSpaceId: otherSpace.id,
    ownerId: owner.id,
    otherUserId: otherUser.id,
  });

  const newPerson = async (assetIds: string[]) => {
    const person = await sharedSpace.createPerson({ spaceId: space.id, name: '', type: 'person' });
    for (const assetId of assetIds) {
      const { assetFace } = await ctx.newAssetFace({ assetId });
      await sharedSpace.addPersonFaces([{ personId: person.id, assetFaceId: assetFace.id }]);
    }
    return person.id;
  };
  const mixed = await newPerson([asset.id, libraryOnly.id]);
  const single = await newPerson([asset.id]);
  await expect(sharedSpace.getPersonById(mixed)).resolves.toMatchObject({ faceCount: 2, assetCount: 2 });

  await sut.unlinkLibrary(factory.auth({ user: { id: owner.id, isAdmin: true } }), space.id, library.id);

  return { assetId: asset.id, mixed, single, sharedSpace };
};

describe('SharedSpaceService.unlinkLibrary face retention', () => {
  it.each(Object.entries(staysThrough))('keeps the faces of a photo when %s', async (_, arrange) => {
    const { assetId, mixed, single, sharedSpace } = await unlinkWith(arrange);

    for (const personId of [mixed, single]) {
      await expect(sharedSpace.getPersonAssetIds(personId)).resolves.toEqual([{ assetId }]);
      await expect(sharedSpace.getPersonById(personId)).resolves.toMatchObject({ faceCount: 1, assetCount: 1 });
    }
  });

  it.each(Object.entries(leavesDespite))('removes faces and orphaned people when %s', async (_, arrange) => {
    const { mixed, single, sharedSpace } = await unlinkWith(arrange);

    await expect(sharedSpace.getPersonById(mixed)).resolves.toBeUndefined();
    await expect(sharedSpace.getPersonById(single)).resolves.toBeUndefined();
  });
});

describe('SharedSpaceService.unlinkAlbum face retention', () => {
  it('removes the faces when the library with the same photo is unlinked while the album is', async () => {
    const { ctx, sut, sharedSpace } = setup();
    const { user: owner } = await ctx.newUser();
    const { space } = await ctx.newSharedSpace({ createdById: owner.id });
    await ctx.newSharedSpaceMember({ spaceId: space.id, userId: owner.id, role: SharedSpaceRole.Owner });
    const { library } = await ctx.newLibrary({ ownerId: owner.id });
    await ctx.newSharedSpaceLibrary({ spaceId: space.id, libraryId: library.id });
    const { asset } = await ctx.newAsset({ ownerId: owner.id, libraryId: library.id });
    const album = await linkAlbum(ctx, space.id, owner.id, [asset.id]);
    const { assetFace } = await ctx.newAssetFace({ assetId: asset.id });
    const person = await sharedSpace.createPerson({ spaceId: space.id, name: '', type: 'person' });
    await sharedSpace.addPersonFaces([{ personId: person.id, assetFaceId: assetFace.id }]);
    const auth = factory.auth({ user: { id: owner.id, isAdmin: true } });

    const removeAlbum = sharedSpace.removeAlbum.bind(sharedSpace);
    vi.spyOn(sharedSpace, 'removeAlbum').mockImplementation(async (spaceId, albumId) => {
      await sut.unlinkLibrary(auth, space.id, library.id);
      await removeAlbum(spaceId, albumId);
    });
    await sut.unlinkAlbum(auth, space.id, album.id);

    await expect(sharedSpace.getPersonById(person.id)).resolves.toBeUndefined();
  });
});
