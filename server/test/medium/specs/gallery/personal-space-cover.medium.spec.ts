import { Kysely } from 'kysely';
import { writeFile } from 'node:fs/promises';
import { Readable } from 'node:stream';
import { text } from 'node:stream/consumers';
import { AssetFileType, AssetVisibility, CacheControl, SharedSpaceRole } from 'src/enum.js';
import { GalleryPersonRepository } from 'src/gallery/repositories/gallery-person.repository.js';
import { PersonCoverRepository } from 'src/gallery/repositories/person-cover.repository.js';
import { VideoFaceRepository } from 'src/gallery/repositories/video-face.repository.js';
import { GalleryPeopleService } from 'src/gallery/services/gallery-people.service.js';
import { AccessRepository } from 'src/repositories/access.repository.js';
import { AlbumRepository } from 'src/repositories/album.repository.js';
import { AssetEditRepository } from 'src/repositories/asset-edit.repository.js';
import { AssetFileRepository } from 'src/repositories/asset-file.repository.js';
import { AssetRepository } from 'src/repositories/asset.repository.js';
import { ConfigRepository } from 'src/repositories/config.repository.js';
import { DatabaseRepository } from 'src/repositories/database.repository.js';
import { FaceIdentityRepository } from 'src/repositories/face-identity.repository.js';
import { JobRepository } from 'src/repositories/job.repository.js';
import { LoggingRepository } from 'src/repositories/logging.repository.js';
import { MediaRepository } from 'src/repositories/media.repository.js';
import { PersonRepository } from 'src/repositories/person.repository.js';
import { ResourceRepository } from 'src/repositories/resource.repository.js';
import { SharedSpaceRepository } from 'src/repositories/shared-space.repository.js';
import { StorageRepository } from 'src/repositories/storage.repository.js';
import { SystemMetadataRepository } from 'src/repositories/system-metadata.repository.js';
import { DB } from 'src/schema/index.js';
import { PersonService } from 'src/services/person.service.js';
import { SharedSpaceService } from 'src/services/shared-space.service.js';
import type { Bitmap } from 'src/types.js';
import { ImmichFileResponse, ImmichStreamResponse } from 'src/utils/file.js';
import { newMediumService } from 'test/medium.factory.js';
import { factory, newUuid } from 'test/small.factory.js';
import { getKyselyDB } from 'test/utils.js';

let db: Kysely<DB>;

beforeAll(async () => {
  db = await getKyselyDB();
});

afterAll(async () => {
  await db.destroy();
});

const actors = [...Object.values(SharedSpaceRole), 'non-member', 'admin non-member'] as const;
type Actor = (typeof actors)[number];

const observeThumbnail = (service: PersonService | SharedSpaceService) => {
  const media = service['backendMedia'];
  const options = { contentType: 'image/jpeg', cacheControl: CacheControl.PrivateWithoutCache } as const;
  vi.spyOn(media, 'serveFromBackend').mockImplementation((path) =>
    Promise.resolve(new ImmichFileResponse({ path, ...options })),
  );
  vi.spyOn(media, 'getFaceThumbnailSource').mockResolvedValue('upload/preview.jpeg');
  vi.spyOn(media, 'generateFaceThumbnailResponse').mockImplementation(({ id }) =>
    Promise.resolve(new ImmichStreamResponse({ stream: Readable.from([id]), length: id.length, ...options })),
  );
};

const image = async (result: ReturnType<PersonService['getThumbnail']>): Promise<string> => {
  const response = await result;
  if (response instanceof ImmichFileResponse) {
    return response.path;
  }
  if (response instanceof ImmichStreamResponse) {
    return text(response.stream);
  }
  throw new Error('Unexpected redirect from the thumbnail fixture');
};

const seed = async (actor: Actor = SharedSpaceRole.Viewer) => {
  const { ctx, sut } = newMediumService(PersonService, {
    database: db,
    real: [
      AccessRepository,
      AlbumRepository,
      AssetEditRepository,
      AssetFileRepository,
      AssetRepository,
      ConfigRepository,
      DatabaseRepository,
      FaceIdentityRepository,
      GalleryPersonRepository,
      PersonCoverRepository,
      PersonRepository,
      SharedSpaceRepository,
      SystemMetadataRepository,
      VideoFaceRepository,
    ],
    mock: [JobRepository, LoggingRepository, MediaRepository, ResourceRepository, StorageRepository],
  });
  ctx.getMock(JobRepository).queue.mockResolvedValue();
  ctx.getMock(JobRepository).queueAll.mockResolvedValue();
  const spaces = ctx.getService(SharedSpaceService);
  const picker = ctx.getService(GalleryPeopleService);
  observeThumbnail(sut);
  observeThumbnail(spaces);

  const { user: contributor } = await ctx.newUser();
  const { user: reader } = await ctx.newUser({ isAdmin: actor === 'admin non-member' });
  const auth = factory.auth({ user: { id: reader.id, isAdmin: reader.isAdmin } });
  const { person } = await ctx.newPerson({ ownerId: contributor.id, name: 'Sam' });
  const identities = ctx.get(FaceIdentityRepository);
  const identity = await identities.ensurePersonIdentity(person.personGroupId);

  const photo = async (ownerId: string, personGroupId: string) => {
    const { asset } = await ctx.newAsset({ ownerId, visibility: AssetVisibility.Timeline });
    await ctx.newExif({ assetId: asset.id, exifImageWidth: 100, exifImageHeight: 100 });
    await ctx.newAssetFile({ assetId: asset.id, type: AssetFileType.Preview, path: `/preview/${asset.id}.jpeg` });
    const { result: faceId } = await ctx.newAssetFace({ assetId: asset.id, personGroupId, isVisible: true });
    await identities.linkFace({ assetFaceId: faceId, identityId: identity.id, source: 'owner-person' });
    return { assetId: asset.id, faceId };
  };

  const personal = async (userId: string) => {
    const { personGroupId } = await ctx
      .get(GalleryPersonRepository)
      .getOrCreateOwnerPersonForIdentity({ ownerId: userId, identityId: identity.id, name: 'Sam', type: 'person' });
    const own = await photo(userId, personGroupId);
    const path = `/thumbs/${own.faceId}.jpeg`;
    await db
      .updateTable('person')
      .set({ faceAssetId: own.faceId, thumbnailPath: path })
      .where('personGroupId', '=', personGroupId)
      .execute();
    const session = factory.auth({ user: { id: userId, isAdmin: userId === reader.id && reader.isAdmin } });
    const read = () => image(sut.getThumbnail(session, personGroupId));
    const pick = () => picker.updateRepresentativeFace(session, personGroupId, { assetFaceId: own.faceId });
    const profile = () =>
      db.selectFrom('person').selectAll().where('personGroupId', '=', personGroupId).executeTakeFirstOrThrow();
    return { ...own, personGroupId, path, read, pick, profile };
  };

  const addSpace = async () => {
    const readerOwns = actor === SharedSpaceRole.Owner;
    const { space } = await ctx.newSharedSpace({
      createdById: readerOwns ? reader.id : contributor.id,
      faceRecognitionEnabled: true,
    });
    const spaceId = space.id;
    await ctx.newSharedSpaceMember({
      spaceId,
      userId: contributor.id,
      role: readerOwns ? SharedSpaceRole.Editor : SharedSpaceRole.Owner,
    });
    if (actor !== 'non-member' && actor !== 'admin non-member') {
      await ctx.newSharedSpaceMember({ spaceId, userId: reader.id, role: actor, showInTimeline: true });
    }
    const first = await photo(contributor.id, person.personGroupId);
    const next = await photo(contributor.id, person.personGroupId);
    const repo = ctx.get(SharedSpaceRepository);
    const { id } = await repo.createPerson({ spaceId, name: 'Sam', identityId: identity.id });
    for (const { assetId, faceId } of [first, next]) {
      await ctx.newSharedSpaceAsset({ spaceId, assetId, addedById: contributor.id });
      await repo.addPersonFaces([{ personId: id, assetFaceId: faceId }]);
    }
    const editor = factory.auth({ user: { id: contributor.id } });
    const choose = (assetFaceId: string | null) =>
      spaces.updateSpacePersonRepresentativeFace(editor, spaceId, id, { assetFaceId });
    const readSpace = () => image(spaces.getSpacePersonThumbnail(auth, spaceId, id));
    return { spaceId, id, first, next, choose, readSpace };
  };
  return {
    ctx,
    contributor,
    reader,
    personal,
    addSpace,
    mine: await personal(reader.id),
    shared: await addSpace(),
  };
};

describe('a chosen space cover on the personal People page (#918)', () => {
  it('requires revalidation of the inherited crop at the unchanged personal thumbnail URL', async () => {
    const { ctx, mine, reader, shared } = await seed();
    await shared.choose(shared.first.faceId);
    const people = ctx.getService(PersonService);
    const cleanup = vi.fn<() => Promise<void>>().mockResolvedValue();
    vi.spyOn(people['backendMedia'], 'ensureLocalFile').mockResolvedValue({
      localPath: '/preview.jpeg',
      cleanup,
      [Symbol.asyncDispose]: cleanup,
    });
    const media = ctx.getMock(MediaRepository);
    const bitmap: Bitmap = {
      width: 100,
      height: 100,
      isTransparent: false,
      save: vi.fn(),
      saveAdjusted: vi.fn(),
      pixels: vi.fn(),
      pixelsAdjusted: vi.fn(),
      close: vi.fn(),
      [Symbol.dispose]: vi.fn(),
    };
    media.decodeImage.mockResolvedValue(bitmap);
    media.generateThumbnail.mockImplementation((_input, _options, output) => writeFile(output, 'shared crop'));

    const response = await people.getThumbnail(factory.auth({ user: { id: reader.id } }), mine.personGroupId);
    if (!(response instanceof ImmichStreamResponse)) {
      throw new TypeError('Expected the inherited face crop');
    }
    expect(await text(response.stream)).toBe('shared crop');
    expect(response.cacheControl).toBe(CacheControl.PrivateWithoutCache);
  });

  it('follows changes for each member until that member picks a personal cover', async () => {
    const { ctx, mine, shared, personal } = await seed();
    const { spaceId, first, next, choose, readSpace } = shared;
    const { user } = await ctx.newUser();
    await ctx.newSharedSpaceMember({ spaceId, userId: user.id, role: SharedSpaceRole.Viewer, showInTimeline: true });
    const other = await personal(user.id);

    await choose(first.faceId);
    expect(await mine.read()).toBe(first.faceId);
    expect(await other.read()).toBe(first.faceId);
    await mine.pick();
    expect(await mine.read()).toBe(mine.path);
    expect(await other.read()).toBe(first.faceId);
    await choose(next.faceId);
    expect(await mine.read()).toBe(mine.path);
    expect(await other.read()).toBe(next.faceId);
    expect(await readSpace()).toBe(next.faceId);
    await choose(null);
    expect(await other.read()).toBe(other.path);
  });

  it.each(['auto', 'unknown', 'stale manual'] as const)('keeps a personal %s cover as a fallback', async (source) => {
    const { mine, shared } = await seed();
    await db
      .insertInto('person_cover')
      .values({
        personGroupId: mine.personGroupId,
        faceId: source === 'stale manual' ? newUuid() : mine.faceId,
        source: source === 'stale manual' ? 'manual' : source,
        candidateCount: null,
        version: null,
      })
      .execute();
    await shared.choose(shared.first.faceId);
    expect(await mine.read()).toBe(shared.first.faceId);
    await shared.choose(null);
    expect(await mine.read()).toBe(mine.path);
  });

  it('serves the space crop while the personal thumbnail is still empty', async () => {
    const { mine, shared } = await seed();
    await db.updateTable('person').set({ thumbnailPath: '' }).where('personGroupId', '=', mine.personGroupId).execute();
    await shared.choose(shared.first.faceId);
    expect(await mine.read()).toBe(shared.first.faceId);
  });

  it('uses the latest accessible pick, even if a newer choice becomes inaccessible', async () => {
    const { mine, shared, addSpace } = await seed();
    const other = await addSpace();
    await shared.choose(shared.first.faceId);
    await other.choose(other.first.faceId);
    await db
      .updateTable('shared_space_person_cover')
      .set({ pickedAt: new Date('2020-01-01') })
      .where('spacePersonId', '=', other.id)
      .execute();
    expect(await mine.read()).toBe(shared.first.faceId);
    await db.deleteFrom('shared_space_asset').where('assetId', '=', shared.first.assetId).execute();
    expect(await mine.read()).toBe(other.first.faceId);
  });
});

describe('personal thumbnail access by role, timeline preference, profile and photo', () => {
  const members: Record<Actor, boolean> = {
    owner: true,
    editor: true,
    viewer: true,
    'non-member': false,
    'admin non-member': false,
  };

  it.each(actors)('%s', async (actor) => {
    const { mine, shared, reader } = await seed(actor);
    const { id, spaceId, first, choose } = shared;
    await choose(first.faceId);
    const before = await mine.profile();
    const grid: string[] = [];
    for (const showInTimeline of [true, false]) {
      await db
        .updateTable('shared_space_member')
        .set({ showInTimeline })
        .where('spaceId', '=', spaceId)
        .where('userId', '=', reader.id)
        .execute();
      for (const isHidden of [false, true]) {
        await db.updateTable('shared_space_person').set({ isHidden }).where('id', '=', id).execute();
        const results: string[] = [];
        for (const [label, change] of Object.entries({
          visible: {},
          locked: { visibility: AssetVisibility.Locked },
          hidden: { visibility: AssetVisibility.Hidden },
          trashed: { deletedAt: new Date() },
          offline: { isOffline: true },
        })) {
          await db
            .updateTable('asset')
            .set({ visibility: AssetVisibility.Timeline, deletedAt: null, isOffline: false, ...change })
            .where('id', '=', first.assetId)
            .execute();
          const inherited = members[actor] && showInTimeline && !isHidden && label === 'visible';
          const picture = await mine.read();
          expect(picture, `timeline=${showInTimeline} hidden=${isHidden} photo=${label}`).toBe(
            inherited ? first.faceId : mine.path,
          );
          results.push(picture === first.faceId ? 'space' : 'own');
        }
        grid.push(results.join(' '));
      }
    }
    expect(await mine.profile()).toEqual(before);
    if (members[actor]) {
      expect(grid).toMatchInlineSnapshot(`
        [
          "space own own own own",
          "own own own own own",
          "own own own own own",
          "own own own own own",
        ]
      `);
    } else {
      expect(grid).toMatchInlineSnapshot(`
        [
          "own own own own own",
          "own own own own own",
          "own own own own own",
          "own own own own own",
        ]
      `);
    }
  });

  it('stops using the chosen face when membership ends', async () => {
    const { mine, shared, reader } = await seed();
    await shared.choose(shared.first.faceId);
    expect(await mine.read()).toBe(shared.first.faceId);
    await db
      .deleteFrom('shared_space_member')
      .where('spaceId', '=', shared.spaceId)
      .where('userId', '=', reader.id)
      .execute();
    expect(await mine.read()).toBe(mine.path);
  });

  it('uses a photo shared only through a linked album until the album is deleted', async () => {
    const { ctx, contributor, mine, shared } = await seed();
    const { spaceId, first, choose } = shared;
    const { album } = await ctx.newAlbum({ ownerId: contributor.id }, [first.assetId]);
    await ctx.newSharedSpaceAlbum({ spaceId, albumId: album.id, showInTimeline: true });
    await db.deleteFrom('shared_space_asset').where('assetId', '=', first.assetId).execute();
    await choose(first.faceId);
    expect(await mine.read()).toBe(first.faceId);
    await db.updateTable('album').set({ deletedAt: new Date() }).where('id', '=', album.id).execute();
    expect(await mine.read()).toBe(mine.path);
  });

  it('requires the chosen face to still belong to the space person', async () => {
    const { mine, shared } = await seed();
    await shared.choose(shared.first.faceId);
    expect(await mine.read()).toBe(shared.first.faceId);
    await db
      .deleteFrom('shared_space_person_face')
      .where('personId', '=', shared.id)
      .where('assetFaceId', '=', shared.first.faceId)
      .execute();
    expect(await mine.read()).toBe(mine.path);
  });
});
