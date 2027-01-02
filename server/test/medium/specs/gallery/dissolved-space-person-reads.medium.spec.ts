/**
What the owner of a photo reads about another member's person on it, once no space shows them that person (#1790).

A space editor may put their own person on a member's photo (#992), so the photo's face points at a person its owner can
read only through a space. Every way the owner loses that (the space is deleted, they are removed, the photo is taken
out of the space, the person is hidden or has no profile there) has to leave the face without a person: naming it would show the other
account's private row, and its id leads only to reads that refuse the owner.

WAYS x "the photo is in an album of its owner" x each read (`GET /faces`, `GET /assets/:id`, `GET /people/:id`).
*/
import { Kysely } from 'kysely';
import type { AssetResponseDto } from 'src/dtos/asset-response.dto.js';
import { AssetVisibility, SharedSpaceRole } from 'src/enum.js';
import { GalleryAssetRepository } from 'src/gallery/repositories/gallery-asset.repository.js';
import { GalleryPersonRepository } from 'src/gallery/repositories/gallery-person.repository.js';
import { SpatialSceneRepository } from 'src/gallery/repositories/spatial-scene.repository.js';
import { AccessRepository } from 'src/repositories/access.repository.js';
import { AlbumRepository } from 'src/repositories/album.repository.js';
import { AssetEditRepository } from 'src/repositories/asset-edit.repository.js';
import { AssetRepository } from 'src/repositories/asset.repository.js';
import { ConfigRepository } from 'src/repositories/config.repository.js';
import { DatabaseRepository } from 'src/repositories/database.repository.js';
import { EventRepository } from 'src/repositories/event.repository.js';
import { FaceIdentityRepository } from 'src/repositories/face-identity.repository.js';
import { FacePersonVerdictRepository } from 'src/repositories/face-person-verdict.repository.js';
import { JobRepository } from 'src/repositories/job.repository.js';
import { LoggingRepository } from 'src/repositories/logging.repository.js';
import { PersonRepository } from 'src/repositories/person.repository.js';
import { ResourceRepository } from 'src/repositories/resource.repository.js';
import { SharedSpaceRepository } from 'src/repositories/shared-space.repository.js';
import { StorageRepository } from 'src/repositories/storage.repository.js';
import { SystemMetadataRepository } from 'src/repositories/system-metadata.repository.js';
import { UserRepository } from 'src/repositories/user.repository.js';
import { DB } from 'src/schema/index.js';
import { AssetService } from 'src/services/asset.service.js';
import { PersonService } from 'src/services/person.service.js';
import { SharedSpaceService } from 'src/services/shared-space.service.js';
import { insertPrivate, sessionAuth } from 'test/gallery/private-mode.js';
import { newMediumService } from 'test/medium.factory.js';
import { factory } from 'test/small.factory.js';
import { getKyselyDB } from 'test/utils.js';

let db: Kysely<DB>;
beforeAll(async () => {
  db = await getKyselyDB();
});

const options = () => ({
  database: db,
  real: [
    AccessRepository,
    AlbumRepository,
    AssetEditRepository,
    AssetRepository,
    ConfigRepository,
    DatabaseRepository,
    FaceIdentityRepository,
    FacePersonVerdictRepository,
    GalleryAssetRepository,
    GalleryPersonRepository,
    PersonRepository,
    SharedSpaceRepository,
    SpatialSceneRepository,
    SystemMetadataRepository,
    UserRepository,
  ],
  mock: [ResourceRepository, EventRepository, JobRepository, LoggingRepository, StorageRepository],
});

const setup = () => {
  const { sut: people, ctx } = newMediumService(PersonService, options());
  const { sut: spaces, ctx: spacesCtx } = newMediumService(SharedSpaceService, options());
  const { sut: assets, ctx: assetsCtx } = newMediumService(AssetService, options());
  for (const c of [ctx, spacesCtx, assetsCtx]) {
    c.getMock(JobRepository).queue.mockResolvedValue();
    c.getMock(JobRepository).queueAll.mockResolvedValue();
    c.getMock(EventRepository).emit.mockResolvedValue();
  }
  return { people, spaces, assets, ctx };
};

const PRIVATE_NAME = 'Name only the editor sees';
const SPACE_NAME = 'Name the space shows';
const faceBox = { imageWidth: 200, imageHeight: 200, x: 10, y: 10, width: 50, height: 50 };

/** `editor` owns the space and a person; `owner` is a member whose photo is in it, with that person drawn on it. */
const buildWorld = async ({ inAlbum }: { inAlbum: boolean }) => {
  const { people, spaces, assets, ctx } = setup();
  const { user: editor } = await ctx.newUser();
  const { user: owner } = await ctx.newUser();
  const { space } = await ctx.newSharedSpace({ createdById: editor.id });
  await ctx.newSharedSpaceMember({ spaceId: space.id, userId: editor.id, role: SharedSpaceRole.Owner });
  await ctx.newSharedSpaceMember({ spaceId: space.id, userId: owner.id, role: SharedSpaceRole.Editor });
  const { asset } = await ctx.newAsset({
    ownerId: owner.id,
    width: 200,
    height: 200,
    visibility: AssetVisibility.Timeline,
  });
  await ctx.newExif({ assetId: asset.id, exifImageHeight: 200, exifImageWidth: 200 });
  await ctx.newSharedSpaceAsset({ spaceId: space.id, assetId: asset.id, addedById: owner.id });
  const { user: albumMember } = await ctx.newUser();
  if (inAlbum) {
    const { album } = await ctx.newAlbum({ ownerId: owner.id });
    await ctx.newAlbumAsset({ albumId: album.id, assetId: asset.id });
    await ctx.newAlbumUser({ albumId: album.id, userId: albumMember.id });
  }

  const asEditor = factory.auth({ user: { id: editor.id } });
  const { person } = await ctx.newPerson({ ownerId: editor.id, name: PRIVATE_NAME });
  await people.createFace(asEditor, { ...faceBox, assetId: asset.id, personId: person.personGroupId });
  const face = await ctx.database
    .selectFrom('asset_face')
    .select('id')
    .where('assetId', '=', asset.id)
    .executeTakeFirstOrThrow();

  // What the space's face matching writes.
  const identity = await ctx.get(FaceIdentityRepository).ensurePersonIdentity(person.personGroupId);
  const spacePerson = await ctx.database
    .insertInto('shared_space_person')
    .values({ spaceId: space.id, identityId: identity.id, name: SPACE_NAME, type: 'person' })
    .returning('id')
    .executeTakeFirstOrThrow();
  await ctx.database
    .insertInto('shared_space_person_face')
    .values({ personId: spacePerson.id, assetFaceId: face.id })
    .execute();

  return { people, spaces, assets, ctx, editor, owner, albumMember, asEditor, space, asset, person, spacePerson };
};
type World = Awaited<ReturnType<typeof buildWorld>>;

const readAs = async ({ people, assets, asset, person }: World, userId: string) => {
  const auth = factory.auth({ user: { id: userId } });
  const faces = await people.getFacesById(auth, { id: asset.id });
  const detail = (await assets.get(auth, asset.id)) as AssetResponseDto;
  const opened = await people
    .getById(auth, person.personGroupId)
    .then(({ name }) => name)
    .catch((error: Error) => error.message);
  return {
    faces: faces.map(({ person }) => person?.name ?? null),
    detail: (detail.people ?? []).map(({ name, thumbnailPath }) => ({ name, thumbnailPath })),
    opened,
  };
};

const WAYS: Record<string, (world: World) => Promise<unknown>> = {
  'the space is deleted': ({ spaces, asEditor, space }) => spaces.remove(asEditor, space.id),
  'the owner is removed from the space': ({ spaces, asEditor, space, owner }) =>
    spaces.removeMember(asEditor, space.id, owner.id),
  'the photo is taken out of the space': ({ spaces, asEditor, space, asset }) =>
    spaces.removeAssets(asEditor, space.id, { assetIds: [asset.id] }),
  'the person is hidden in the space': ({ ctx, spacePerson }) =>
    ctx.database.updateTable('shared_space_person').set({ isHidden: true }).where('id', '=', spacePerson.id).execute(),
  'the space has no profile for the person': ({ ctx, spacePerson }) =>
    ctx.database.deleteFrom('shared_space_person').where('id', '=', spacePerson.id).execute(),
};

const DENIED = 'Not found or no person.read access';

describe("another member's person on the viewer's own photo (#1790)", () => {
  describe.each([false, true])('photo in an album of its owner: %s', (inAlbum) => {
    it('shows the name the space shows while a space shows the person', async () => {
      const world = await buildWorld({ inAlbum });
      await expect(readAs(world, world.owner.id)).resolves.toEqual({
        faces: [SPACE_NAME],
        detail: [{ name: SPACE_NAME, thumbnailPath: '' }],
        opened: SPACE_NAME,
      });
    });

    it.each(Object.keys(WAYS))('leaves the face without a person when %s', async (way) => {
      const world = await buildWorld({ inAlbum });
      await WAYS[way](world);
      await expect(readAs(world, world.owner.id)).resolves.toEqual({ faces: [null], detail: [], opened: DENIED });
    });
  });

  it("keeps the owner's own person after the space is deleted", async () => {
    const world = await buildWorld({ inAlbum: false });
    const { ctx, people, owner, asset } = world;
    const { person: own } = await ctx.newPerson({ ownerId: owner.id, name: 'Own person' });
    await people.createFace(factory.auth({ user: { id: owner.id } }), {
      ...faceBox,
      x: 100,
      assetId: asset.id,
      personId: own.personGroupId,
    });
    await WAYS['the space is deleted'](world);

    const { faces, detail } = await readAs(world, owner.id);
    expect(faces).toEqual([null, 'Own person']);
    expect(detail.map(({ name }) => name)).toEqual(['Own person']);
  });

  it('leaves what a shared album member reads as it was (#796)', async () => {
    const world = await buildWorld({ inAlbum: true });
    await WAYS['the space is deleted'](world);
    const { faces, detail } = await readAs(world, world.albumMember.id);
    expect(faces).toEqual([PRIVATE_NAME]);
    expect(detail.map(({ name }) => name)).toEqual([PRIVATE_NAME]);
  });

  // Private mode: the unlocked owner reads their own private photo with the viewer it asks as, not the strict form
  // that hides every private photo's faces.
  it("shows the name the space shows on the owner's own private photo while unlocked", async () => {
    const world = await buildWorld({ inAlbum: false });
    await insertPrivate(world.ctx.database, world.asset.id);
    const auth = await sessionAuth(world.ctx, world.owner.id, { unlocked: true });

    const detail = (await world.assets.get(auth, world.asset.id)) as AssetResponseDto;
    expect((detail.people ?? []).map(({ name }) => name)).toEqual([SPACE_NAME]);
  });

  // The issue's own explanation: two owners' rows in one group, which `getByGroupIdOnly` could not tell apart.
  it('cannot hold two person rows in one group', async () => {
    const { ctx, owner, person } = await buildWorld({ inAlbum: false });
    await expect(ctx.newPerson({ ownerId: owner.id, personGroupId: person.personGroupId })).rejects.toThrow(
      'person_personGroupId_key',
    );
  });
});
