import { Kysely } from 'kysely';
import { vi } from 'vitest';
import { AlbumUserRole, AssetType, AssetVisibility, SharedSpaceRole } from 'src/enum.js';
import { GalleryPersonRepository } from 'src/gallery/repositories/gallery-person.repository.js';
import { VideoFaceRepository } from 'src/gallery/repositories/video-face.repository.js';
import { VideoFaceService } from 'src/gallery/services/video-face.service.js';
import { AccessRepository } from 'src/repositories/access.repository.js';
import { FacePersonVerdictRepository } from 'src/repositories/face-person-verdict.repository.js';
import { LoggingRepository } from 'src/repositories/logging.repository.js';
import { DB } from 'src/schema/index.js';
import { newMediumService } from 'test/medium.factory.js';
import { factory } from 'test/small.factory.js';
import { getKyselyDB } from 'test/utils.js';

let defaultDatabase: Kysely<DB>;

beforeAll(async () => {
  defaultDatabase = await getKyselyDB();
});

const setup = () =>
  newMediumService(VideoFaceService, {
    database: defaultDatabase,
    real: [AccessRepository, GalleryPersonRepository, VideoFaceRepository, FacePersonVerdictRepository],
    mock: [LoggingRepository],
  });

type Context = ReturnType<typeof setup>['ctx'];

const band = { maxDistance: 0.5, suggestionMaxDistance: 0.8, page: 1, size: 10 };

const newVideoFace = async (ctx: Context, ownerId: string, visibility = AssetVisibility.Timeline) => {
  const { asset } = await ctx.newAsset({ ownerId, type: AssetType.Video, visibility });
  const { assetFace } = await ctx.newAssetFace({ assetId: asset.id, personGroupId: null });
  await ctx.database
    .insertInto('asset_face_video_frame')
    .values({ faceId: assetFace.id, path: `thumbs/${assetFace.id}.jpeg`, timeSeconds: 42, quality: 1, version: 1 })
    .execute();
  return { asset, assetFace };
};

const trim = (ctx: Context, assetId: string, startTime: number, endTime: number) =>
  ctx.database
    .insertInto('asset_video_trim')
    .values({ assetId, startTime, endTime, duration: endTime - startTime })
    .execute();

const seed = async (ctx: Context) => {
  const { user } = await ctx.newUser();
  const { assetFace: whole, asset: wholeAsset } = await newVideoFace(ctx, user.id);
  const { assetFace: trimmed, asset: trimmedAsset } = await newVideoFace(ctx, user.id);
  await trim(ctx, trimmedAsset.id, 10, 60);
  const { asset: photoAsset } = await ctx.newAsset({ ownerId: user.id });
  const { assetFace: photo } = await ctx.newAssetFace({ assetId: photoAsset.id, personGroupId: null });
  const faces = [whole.id, trimmed.id, photo.id];
  const expected = [
    { assetFaceId: whole.id, frameTimeSeconds: 42, trimStart: null, trimEnd: null },
    { assetFaceId: trimmed.id, frameTimeSeconds: 42, trimStart: 10, trimEnd: 60 },
    { assetFaceId: photo.id, frameTimeSeconds: null, trimStart: null, trimEnd: null },
  ];
  return { user, assets: [wholeAsset, trimmedAsset, photoAsset], faces, expected };
};

// #1363: the review draws a video face's box on the frame it was found in, so the suggestion says when that was.
describe('suggestions of video faces', () => {
  it('carry the frame time and the trim for a person', async () => {
    const { ctx } = setup();
    const { user, faces, expected } = await seed(ctx);
    const { person } = await ctx.newPerson({ ownerId: user.id, name: 'Alice' });
    const sut = ctx.get(FacePersonVerdictRepository);
    await sut.upsertPending(
      faces.map((assetFaceId, i) => ({ personGroupId: person.personGroupId, assetFaceId, distance: 0.6 + i * 0.05 })),
    );

    const { total, items } = await sut.getPendingForPerson(person.personGroupId, band);

    expect(total).toBe(3);
    expect(items).toEqual(expected.map((item) => expect.objectContaining(item)));
  });

  it('carry the frame time and the trim for a space person', async () => {
    const { ctx } = setup();
    const { user, assets, faces, expected } = await seed(ctx);
    const { space } = await ctx.newSharedSpace({ createdById: user.id, faceRecognitionEnabled: true });
    for (const { id: assetId } of assets) {
      await ctx.newSharedSpaceAsset({ spaceId: space.id, assetId, addedById: user.id });
    }
    const spacePerson = await ctx.database
      .insertInto('shared_space_person')
      .values({ spaceId: space.id, name: 'Alice', type: 'person', isHidden: false })
      .returningAll()
      .executeTakeFirstOrThrow();
    const sut = ctx.get(FacePersonVerdictRepository);
    await sut.upsertPendingForSpacePerson(
      faces.map((assetFaceId, i) => ({ spacePersonId: spacePerson.id, assetFaceId, distance: 0.6 + i * 0.05 })),
    );

    const { total, items } = await sut.getPendingForSpacePerson(space.id, spacePerson.id, band);

    expect(total).toBe(3);
    expect(items).toEqual(expected.map((item) => expect.objectContaining(item)));
  });
});

// The whole frame is the video's content, so it goes to whoever may view the video, and only while the trim keeps it.
describe('VideoFaceService.getFaceFrame access', () => {
  const spaceRoles = Object.values(SharedSpaceRole).map((role) => `space:${role}`);
  const viewers = new Set([
    'owner',
    'partner',
    'album',
    'space:owner',
    'space:contributor',
    'space:editor',
    'space:viewer',
  ]);
  const actors = ['owner', 'partner', 'album', ...spaceRoles, 'stranger', 'admin'];
  const expected = (actor: string) => viewers.has(actor);

  const createActor = async (ctx: Context, actor: string, ownerId: string, assetId: string) => {
    if (actor === 'owner') {
      return { id: ownerId, isAdmin: false };
    }
    const isAdmin = actor === 'admin';
    const { user } = await ctx.newUser({ isAdmin });
    if (actor === 'partner') {
      await ctx.newPartner({ sharedById: ownerId, sharedWithId: user.id });
    } else if (actor === 'album') {
      const { album } = await ctx.newAlbum({ ownerId });
      await ctx.newAlbumAsset({ albumId: album.id, assetId });
      await ctx.newAlbumUser({ albumId: album.id, userId: user.id, role: AlbumUserRole.Viewer });
    } else if (actor.startsWith('space:')) {
      const { space } = await ctx.newSharedSpace({ createdById: ownerId });
      const role = actor.replace('space:', '') as SharedSpaceRole;
      await ctx.newSharedSpaceMember({ spaceId: space.id, userId: user.id, role });
      await ctx.newSharedSpaceAsset({ spaceId: space.id, assetId, addedById: ownerId });
    }
    return { id: user.id, isAdmin };
  };

  const isServed = async (actor: string, trimWindow?: [number, number], visibility?: AssetVisibility) => {
    const { ctx, sut } = setup();
    const { user: owner } = await ctx.newUser();
    const { asset, assetFace } = await newVideoFace(ctx, owner.id, visibility);
    if (trimWindow) {
      await trim(ctx, asset.id, ...trimWindow);
    }
    const user = await createActor(ctx, actor, owner.id, asset.id);
    const serve = vi.spyOn((sut as any).backendMedia, 'serveFromBackend').mockResolvedValue('frame' as never);
    const served = await sut
      .getFaceFrame(factory.auth({ user }), assetFace.id)
      .then(() => true)
      .catch((error: { status?: number }) => {
        // A denial, not a test that fell over on the way.
        expect([400, 404]).toContain(error.status);
        return false;
      });
    expect(serve).toHaveBeenCalledTimes(served ? 1 : 0);
    if (served) {
      expect(serve).toHaveBeenCalledWith(`thumbs/${assetFace.id}.jpeg`, 'image/jpeg', expect.anything());
    }
    return served;
  };

  it.each(actors)('%s, untrimmed', async (actor) => {
    await expect(isServed(actor)).resolves.toBe(expected(actor));
  });

  it.each(actors)('%s, with the frame inside the trim', async (actor) => {
    await expect(isServed(actor, [10, 60])).resolves.toBe(expected(actor));
  });

  it.each(actors)('%s, with the frame trimmed away: never served', async (actor) => {
    await expect(isServed(actor, [50, 60])).resolves.toBe(false);
  });

  it.each(actors)('%s, on a locked video: never served to a session that is not elevated', async (actor) => {
    await expect(isServed(actor, undefined, AssetVisibility.Locked)).resolves.toBe(false);
  });
});
