/**
The cover of a space person after faces leave them (#1684).

A cover is a face id on the space person, so it has to follow when that face moves to somebody else, is taken off, or its
photo leaves the space. The real services run against the database; the counts and the cover are repaired together.
*/
import { Kysely } from 'kysely';
import { SharedSpaceRole } from 'src/enum.js';
import { FaceSearchRepository } from 'src/gallery/repositories/face-search.repository.js';
import { GalleryPersonRepository } from 'src/gallery/repositories/gallery-person.repository.js';
import { QueueMaintenanceRepository } from 'src/gallery/repositories/queue-maintenance.repository.js';
import { AccessRepository } from 'src/repositories/access.repository.js';
import { AlbumRepository } from 'src/repositories/album.repository.js';
import { ConfigRepository } from 'src/repositories/config.repository.js';
import { DatabaseRepository } from 'src/repositories/database.repository.js';
import { FaceIdentityRepository } from 'src/repositories/face-identity.repository.js';
import { FacePersonVerdictRepository } from 'src/repositories/face-person-verdict.repository.js';
import { JobRepository } from 'src/repositories/job.repository.js';
import { LoggingRepository } from 'src/repositories/logging.repository.js';
import { PersonRepository } from 'src/repositories/person.repository.js';
import { SharedSpaceRepository } from 'src/repositories/shared-space.repository.js';
import { SystemMetadataRepository } from 'src/repositories/system-metadata.repository.js';
import { DB } from 'src/schema/index.js';
import { SharedSpaceService } from 'src/services/shared-space.service.js';
import { clearConfigCache } from 'src/utils/config.js';
import { newMediumService } from 'test/medium.factory.js';
import { factory } from 'test/small.factory.js';
import { getKyselyDB } from 'test/utils.js';

let defaultDatabase: Kysely<DB>;

beforeAll(async () => {
  defaultDatabase = await getKyselyDB();
});

const setup = () => {
  clearConfigCache();
  const { ctx, sut } = newMediumService(SharedSpaceService, {
    database: defaultDatabase,
    real: [
      AccessRepository,
      AlbumRepository,
      ConfigRepository,
      DatabaseRepository,
      FaceIdentityRepository,
      FacePersonVerdictRepository,
      FaceSearchRepository,
      GalleryPersonRepository,
      PersonRepository,
      SharedSpaceRepository,
    ],
    mock: [JobRepository, LoggingRepository, QueueMaintenanceRepository, SystemMetadataRepository],
  });
  ctx
    .getMock(SystemMetadataRepository)
    .get.mockResolvedValue({ machineLearning: { facialRecognition: { minFaces: 1, maxDistance: 0.5 } } } as never);
  ctx.getMock(QueueMaintenanceRepository).hasInFlightDedupChain.mockResolvedValue(false);
  ctx.getMock(JobRepository).queue.mockResolvedValue();
  ctx.getMock(JobRepository).queueAll.mockResolvedValue();
  return { ctx, sut, spaces: ctx.get(SharedSpaceRepository), identities: ctx.get(FaceIdentityRepository) };
};

type World = ReturnType<typeof setup>;

/** Every photo is newer than the one before it, so the newest face left is a known one. */
let taken = 0;

const newFace = async (
  { ctx, identities }: World,
  ownerId: string,
  personGroupId: string,
  dto: { libraryId?: string; look?: 'a' | 'b' | 'none' } = {},
) => {
  const { look = 'a' } = dto;
  const { asset } = await ctx.newAsset({
    ownerId,
    libraryId: dto.libraryId,
    fileCreatedAt: new Date(Date.UTC(2020, 0, ++taken)),
  });
  const { result: faceId } = await ctx.newAssetFace({ assetId: asset.id, personGroupId });
  if (look !== 'none') {
    // The two looks are at cosine distance 1.
    const embedding = Array.from({ length: 512 }, (_, index) => (index % 2 === (look === 'a' ? 0 : 1) ? 1 : 0));
    await ctx.database
      .insertInto('face_search')
      .values({ faceId, embedding: `[${embedding.join(',')}]` })
      .execute();
  }
  const identity = await identities.ensurePersonIdentity(personGroupId);
  await identities.linkFace({ assetFaceId: faceId, identityId: identity.id, source: 'owner-person' });
  return { faceId, assetId: asset.id };
};

/** An owner whose Person A is on two photos of a space, `old`, which looks like Person B, and the newer `kept`. */
const seed = async () => {
  const world = setup();
  const { ctx, sut, spaces, identities } = world;
  const { user: owner } = await ctx.newUser();
  const { space } = await ctx.newSharedSpace({ createdById: owner.id });
  await ctx.newSharedSpaceMember({ spaceId: space.id, userId: owner.id, role: SharedSpaceRole.Owner });
  const { person: a } = await ctx.newPerson({ ownerId: owner.id, name: 'Person A' });
  const { person: b } = await ctx.newPerson({ ownerId: owner.id, name: 'Person B' });
  const match = (assetId: string) => sut.handleSharedSpaceFaceMatch({ spaceId: space.id, assetId });
  const share = async (assetId: string) => {
    await ctx.newSharedSpaceAsset({ spaceId: space.id, assetId, addedById: owner.id });
    await match(assetId);
  };

  const old = await newFace(world, owner.id, a.personGroupId, { look: 'b' });
  const kept = await newFace(world, owner.id, a.personGroupId);
  await share(old.assetId);
  await share(kept.assetId);

  const spacePerson = async (personGroupId = a.personGroupId) => {
    const identity = await identities.ensurePersonIdentity(personGroupId);
    const person = await spaces.getSpacePersonByIdentity(space.id, identity.id);
    return (await spaces.getPersonById(person!.id))!;
  };
  /** Makes `faceId` the cover of Person A in the space, as the cover job or an editor does. */
  const setCover = async (faceId: string, source: 'auto' | 'manual') => {
    const { id } = await spacePerson();
    await spaces.updatePerson(id, { representativeFaceId: faceId, representativeFaceSource: source });
  };
  const cover = async (personGroupId?: string) => {
    const person = await spacePerson(personGroupId);
    return [person.representativeFaceId, person.representativeFaceSource];
  };
  /** The owner says a face is Person B, as `FaceAssignmentService.assignFaces` writes it. */
  const moveToB = async (faceId: string) => {
    const identity = await identities.ensurePersonIdentity(b.personGroupId);
    await ctx.get(PersonRepository).reassignFaces({ faceIds: [faceId], newPersonGroupId: b.personGroupId });
    await identities.replaceFaceIdentity({ assetFaceId: faceId, identityId: identity.id, source: 'manual' });
  };
  const auth = factory.auth({ user: { id: owner.id } });
  return { ...world, owner, auth, space, a, b, old, kept, match, share, spacePerson, setCover, cover, moveToB };
};

describe('the cover of a space person after its face leaves', () => {
  describe.each(['auto', 'manual'] as const)('%s cover', (source) => {
    it('moves to another person', async () => {
      const { b, old, kept, match, setCover, cover, moveToB } = await seed();
      await setCover(old.faceId, source);

      await moveToB(old.faceId);
      await match(old.assetId);

      expect(await cover()).toEqual([kept.faceId, 'auto']);
      expect(await cover(b.personGroupId)).toEqual([old.faceId, 'auto']);
    });

    it('is taken off by an editor', async () => {
      const { sut, auth, space, old, kept, spacePerson, setCover, cover } = await seed();
      await setCover(old.faceId, source);

      const { id } = await spacePerson();
      await sut.detachFaceFromSpacePerson(auth, space.id, id, old.faceId);

      expect(await cover()).toEqual([kept.faceId, 'auto']);
    });

    it('is on a photo removed from the space', async () => {
      const { sut, auth, space, old, kept, setCover, cover } = await seed();
      await setCover(old.faceId, source);

      await sut.removeAssets(auth, space.id, { assetIds: [old.assetId] });

      expect(await cover()).toEqual([kept.faceId, 'auto']);
    });

    it('is on a photo of a library that is unlinked', async () => {
      const world = await seed();
      const { ctx, sut, owner, space, a, kept, match, setCover, cover } = world;
      const { library } = await ctx.newLibrary({ ownerId: owner.id });
      const photo = await newFace(world, owner.id, a.personGroupId, { libraryId: library.id });
      await ctx.newSharedSpaceLibrary({ spaceId: space.id, libraryId: library.id, addedById: owner.id });
      await match(photo.assetId);
      await setCover(photo.faceId, source);

      const admin = factory.auth({ user: { id: owner.id, isAdmin: true } });
      await sut.unlinkLibrary(admin, space.id, library.id);

      expect(await cover()).toEqual([kept.faceId, 'auto']);
    });

    it('is on a photo of an album that is unlinked', async () => {
      const world = await seed();
      const { ctx, sut, auth, owner, space, a, kept, match, setCover, cover } = world;
      const photo = await newFace(world, owner.id, a.personGroupId);
      const { album } = await ctx.newAlbum({ ownerId: owner.id }, [photo.assetId]);
      await ctx.database
        .insertInto('shared_space_album')
        .values({ spaceId: space.id, albumId: album.id, addedById: owner.id })
        .execute();
      await match(photo.assetId);
      await setCover(photo.faceId, source);

      await sut.unlinkAlbum(auth, space.id, album.id);

      expect(await cover()).toEqual([kept.faceId, 'auto']);
    });

    it('is moved by the identity backfill', async () => {
      const { identities, b, old, kept, setCover, cover, moveToB } = await seed();
      await setCover(old.faceId, source);

      await moveToB(old.faceId);
      let cursor: string | undefined;
      do {
        const page = await identities.backfillSpacePersonIdentities({ cursor, limit: 100 });
        cursor = page.nextCursor;
      } while (cursor);

      expect(await cover()).toEqual([kept.faceId, 'auto']);
      expect(await cover(b.personGroupId)).toEqual([old.faceId, 'auto']);
    });

    it('was already wrong before the update, once dedup runs', async () => {
      const { sut, space, old, kept, match, setCover, cover, moveToB } = await seed();
      await moveToB(old.faceId);
      await match(old.assetId);
      await setCover(old.faceId, source);

      await sut.handleSharedSpacePersonDedup({ spaceId: space.id });

      expect(await cover()).toEqual([kept.faceId, 'auto']);
    });
  });

  it.each(['auto', 'manual'] as const)('leaves a good %s cover alone when another face leaves', async (source) => {
    const { old, kept, match, setCover, cover, moveToB } = await seed();
    await setCover(old.faceId, source);

    await moveToB(kept.faceId);
    await match(kept.assetId);

    expect(await cover()).toEqual([old.faceId, source]);
  });

  it('prefers a face dedup can compare over a newer one drawn by hand', async () => {
    const world = await seed();
    const { owner, a, old, kept, match, share, setCover, cover, moveToB } = world;
    const drawn = await newFace(world, owner.id, a.personGroupId, { look: 'none' });
    await share(drawn.assetId);
    await setCover(old.faceId, 'auto');

    await moveToB(old.faceId);
    await match(old.assetId);

    expect(await cover()).toEqual([kept.faceId, 'auto']);
  });

  it("keeps the owner's feature photo as the cover while its own match is still to come", async () => {
    const world = await seed();
    const { ctx, owner, space, b, match, cover } = world;
    const first = await newFace(world, owner.id, b.personGroupId);
    const feature = await newFace(world, owner.id, b.personGroupId);
    await newFace(world, owner.id, b.personGroupId);
    await ctx.database
      .updateTable('person')
      .set({ faceAssetId: feature.faceId, thumbnailPath: '/thumbs/b.jpeg' })
      .where('personGroupId', '=', b.personGroupId)
      .execute();
    for (const { assetId } of [first, feature]) {
      await ctx.newSharedSpaceAsset({ spaceId: space.id, assetId, addedById: owner.id });
    }

    await match(first.assetId);
    expect(await cover(b.personGroupId)).toEqual([feature.faceId, 'auto']);

    await match(feature.assetId);
    expect(await cover(b.personGroupId)).toEqual([feature.faceId, 'auto']);
  });

  it('does not write a person again whose photos are all in the trash', async () => {
    const { ctx, sut, space, old, kept, spacePerson, setCover } = await seed();
    await setCover(old.faceId, 'auto');
    await ctx.database
      .updateTable('asset')
      .set({ deletedAt: new Date() })
      .where('id', 'in', [old.assetId, kept.assetId])
      .execute();
    const before = await spacePerson();

    await sut.handleSharedSpacePersonDedup({ spaceId: space.id });
    await sut.handleSharedSpacePersonDedup({ spaceId: space.id });

    expect(await spacePerson()).toEqual(before);
  });
});
