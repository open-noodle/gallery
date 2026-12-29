/**
#1227: a face the owner moves, draws or confirms reaches the people of every space that shows the photo.

Each case drives the owner's real service and then runs the jobs it really queued, in order, through their real
handlers. What another member sees is read back the way the app reads it: `GET /faces` for the label on a photo, and
the People page and the space's People for the person.
*/
import { Kysely } from 'kysely';
import { AssetVisibility, JobName, SharedSpaceRole, UserMetadataKey } from 'src/enum.js';
import { FaceSearchRepository } from 'src/gallery/repositories/face-search.repository.js';
import { GalleryAssetRepository } from 'src/gallery/repositories/gallery-asset.repository.js';
import { GalleryPersonRepository } from 'src/gallery/repositories/gallery-person.repository.js';
import { QueueMaintenanceRepository } from 'src/gallery/repositories/queue-maintenance.repository.js';
import { AccessRepository } from 'src/repositories/access.repository.js';
import { AssetRepository } from 'src/repositories/asset.repository.js';
import { ConfigRepository } from 'src/repositories/config.repository.js';
import { DatabaseRepository } from 'src/repositories/database.repository.js';
import { FaceIdentityRepository } from 'src/repositories/face-identity.repository.js';
import { FacePersonVerdictRepository } from 'src/repositories/face-person-verdict.repository.js';
import { FaceRepairDeclineRepository } from 'src/repositories/face-repair-decline.repository.js';
import { FaceRepairScanRepository } from 'src/repositories/face-repair-scan.repository.js';
import { FaceRepairRepository } from 'src/repositories/face-repair.repository.js';
import { JobRepository } from 'src/repositories/job.repository.js';
import { LoggingRepository } from 'src/repositories/logging.repository.js';
import { PersonRepository } from 'src/repositories/person.repository.js';
import { ResourceRepository } from 'src/repositories/resource.repository.js';
import { SharedSpaceRepository } from 'src/repositories/shared-space.repository.js';
import { SystemMetadataRepository } from 'src/repositories/system-metadata.repository.js';
import { UserRepository } from 'src/repositories/user.repository.js';
import { DB } from 'src/schema/index.js';
import { BaseService } from 'src/services/base.service.js';
import { FaceRepairService } from 'src/services/face-repair.service.js';
import { FaceSuggestionService } from 'src/services/face-suggestion.service.js';
import { PersonService } from 'src/services/person.service.js';
import { SharedSpaceService } from 'src/services/shared-space.service.js';
import { JobItem } from 'src/types.js';
import { clearConfigCache } from 'src/utils/config.js';
import { newMediumService } from 'test/medium.factory.js';
import { factory } from 'test/small.factory.js';
import { getKyselyDB } from 'test/utils.js';

let defaultDatabase: Kysely<DB>;

beforeAll(async () => {
  defaultDatabase = await getKyselyDB();
});

// Three looks at cosine distance 1 from each other; faces of one look are identical.
const LOOKS = ['a', 'b', 'c'] as const;
const embeddingOf = (look: (typeof LOOKS)[number]) =>
  `[${Array.from({ length: 512 }, (_, index) => (index % LOOKS.length === LOOKS.indexOf(look) ? 1 : 0)).join(',')}]`;

const byText = (x: string | null, y: string | null) => (x ?? '').localeCompare(y ?? '');

const faceBox = { imageWidth: 200, imageHeight: 200, x: 10, y: 10, width: 50, height: 50 };

const setup = () => {
  clearConfigCache();
  const { ctx } = newMediumService(BaseService, {
    database: defaultDatabase,
    real: [
      AccessRepository,
      AssetRepository,
      ConfigRepository,
      DatabaseRepository,
      FaceIdentityRepository,
      FacePersonVerdictRepository,
      FaceRepairDeclineRepository,
      FaceRepairRepository,
      FaceRepairScanRepository,
      FaceSearchRepository,
      GalleryAssetRepository,
      GalleryPersonRepository,
      PersonRepository,
      SharedSpaceRepository,
    ],
    mock: [
      JobRepository,
      LoggingRepository,
      QueueMaintenanceRepository,
      ResourceRepository,
      SystemMetadataRepository,
      UserRepository,
    ],
  });
  ctx.getMock(SystemMetadataRepository).get.mockResolvedValue({
    machineLearning: {
      facialRecognition: { minFaces: 1, maxDistance: 0.5, suggestions: { enabled: true, maxDistance: 0.8 } },
    },
  } as never);
  ctx
    .getMock(UserRepository)
    .getMetadata.mockResolvedValue([{ key: UserMetadataKey.Preferences, value: { people: { minimumFaces: 1 } } }]);
  ctx.getMock(QueueMaintenanceRepository).hasInFlightDedupChain.mockResolvedValue(false);

  const queued: JobItem[] = [];
  const jobs = ctx.getMock(JobRepository);
  jobs.isActive.mockResolvedValue(false);
  jobs.queue.mockImplementation((item) => {
    queued.push(item);
    return Promise.resolve();
  });
  jobs.queueAll.mockImplementation((items) => {
    queued.push(...items);
    return Promise.resolve();
  });

  const spaces = ctx.getService(SharedSpaceService);
  /** Runs everything queued so far, and what those jobs queue, as the workers would. Returns the face-match jobs. */
  const runJobs = async () => {
    const matches: JobItem[] = [];
    for (let job = queued.shift(); job; job = queued.shift()) {
      switch (job.name) {
        case JobName.SharedSpaceFaceMatch: {
          matches.push(job);
          await spaces.handleSharedSpaceFaceMatch(job.data);
          break;
        }
        case JobName.SharedSpacePersonDedup: {
          await spaces.handleSharedSpacePersonDedup(job.data);
          break;
        }
        case JobName.SharedSpaceIdentityReconciliation: {
          await spaces.handleSharedSpaceIdentityReconciliation(job.data);
          break;
        }
        case JobName.SharedSpacePersonMetadataBackfill: {
          await spaces.handleSharedSpacePersonMetadataBackfill(job.data);
          break;
        }
        default: {
          // Thumbnails and suggestion scans do not change who is on a photo.
          break;
        }
      }
    }
    return matches;
  };

  return {
    ctx,
    jobs,
    queued,
    runJobs,
    spaces,
    people: ctx.getService(PersonService),
    suggestions: ctx.getService(FaceSuggestionService),
    repair: ctx.getService(FaceRepairService),
  };
};

type World = ReturnType<typeof setup>;

const newPhoto = async (
  { ctx }: World,
  ownerId: string,
  dto: { libraryId?: string; visibility?: AssetVisibility } = {},
) => {
  const { asset } = await ctx.newAsset({ ownerId, width: 200, height: 200, ...dto });
  await ctx.newExif({ assetId: asset.id, exifImageHeight: 200, exifImageWidth: 200 });
  return asset;
};

const newFace = async ({ ctx }: World, assetId: string, personGroupId: string | null, look: (typeof LOOKS)[number]) => {
  const { result: id } = await ctx.newAssetFace({ assetId, personGroupId });
  await ctx.database
    .insertInto('face_search')
    .values({ faceId: id, embedding: embeddingOf(look) })
    .execute();
  if (personGroupId) {
    const identities = ctx.get(FaceIdentityRepository);
    const identity = await identities.ensurePersonIdentity(personGroupId);
    await identities.linkFace({ assetFaceId: id, identityId: identity.id, source: 'owner-person' });
  }
  return id;
};

/**
An owner whose person A is on three photos of a space, already matched there, and their person B, who is on none. The
last photo shows B: recognition put that face on A by mistake.
*/
const seed = async () => {
  const world = setup();
  const { ctx, queued, runJobs, spaces, people } = world;
  const { user: owner } = await ctx.newUser();
  const { user: editor } = await ctx.newUser();
  const { space } = await ctx.newSharedSpace({ createdById: owner.id });
  await ctx.newSharedSpaceMember({ spaceId: space.id, userId: owner.id, role: SharedSpaceRole.Owner });
  await ctx.newSharedSpaceMember({ spaceId: space.id, userId: editor.id, role: SharedSpaceRole.Editor });
  const { person: a } = await ctx.newPerson({ ownerId: owner.id, name: 'Person A' });
  const { person: b } = await ctx.newPerson({ ownerId: owner.id, name: 'Person B' });

  /** A photo of person A in the space, already matched there. */
  const newMatchedPhoto = async (look: (typeof LOOKS)[number]) => {
    const asset = await newPhoto(world, owner.id);
    await ctx.newSharedSpaceAsset({ spaceId: space.id, assetId: asset.id, addedById: owner.id });
    const faceId = await newFace(world, asset.id, a.personGroupId, look);
    queued.push({ name: JobName.SharedSpaceFaceMatch, data: { spaceId: space.id, assetId: asset.id } });
    await runJobs();
    return { assetId: asset.id, faceId };
  };
  const right = await newMatchedPhoto('a');
  await newMatchedPhoto('a');
  const wrong = await newMatchedPhoto('b');

  const editorAuth = factory.auth({ user: { id: editor.id } });
  /** What the space's editor sees: the label on each face of a photo, and each person with their photo count. */
  const seen = async (assetId: string) => {
    const faces = await people.getFacesById(editorAuth, { id: assetId });
    const page = await people.getAll(editorAuth, { withHidden: false, withSharedSpaces: true, page: 1, size: 50 });
    const inSpace = await spaces.getSpacePeople(editorAuth, space.id);
    return {
      labels: faces.map((face) => face.person?.name ?? null).toSorted(byText),
      peoplePage: page.people.map((person) => person.name).toSorted(byText),
      spacePeople: inSpace.map((person) => `${person.name}: ${person.assetCount}`).toSorted(byText),
    };
  };
  expect(await seen(wrong.assetId)).toEqual({
    labels: ['Person A'],
    peoplePage: ['Person A'],
    spacePeople: ['Person A: 3'],
  });
  const ownerAuth = factory.auth({ user: { id: owner.id } });
  return { ...world, owner, ownerAuth, space, a, b, right, wrong, newMatchedPhoto, seen };
};

const matchJob = (spaceId: string, assetId: string) =>
  expect.objectContaining({ name: JobName.SharedSpaceFaceMatch, data: expect.objectContaining({ spaceId, assetId }) });

const corrected = {
  labels: ['Person B'],
  peoplePage: ['Person A', 'Person B'],
  spacePeople: ['Person A: 2', 'Person B: 1'],
};

/** A face nobody is on yet, with B as its pending suggestion, on a new photo of the space. */
const newSuggestion = async (world: Awaited<ReturnType<typeof seed>>) => {
  const { ctx, owner, space, b } = world;
  const asset = await newPhoto(world, owner.id);
  await ctx.newSharedSpaceAsset({ spaceId: space.id, assetId: asset.id, addedById: owner.id });
  const faceId = await newFace(world, asset.id, null, 'c');
  await ctx
    .get(FacePersonVerdictRepository)
    .upsertPending([{ personGroupId: b.personGroupId, assetFaceId: faceId, distance: 0.6 }]);
  return { assetId: asset.id, faceId };
};

describe('owner face edits reach the space people (#1227)', () => {
  it('moves the face to the new person in the space after a single reassign', async () => {
    const { people, ownerAuth, b, wrong, runJobs, seen, space } = await seed();

    await people.reassignFacesById(ownerAuth, b.personGroupId, { id: wrong.faceId });

    expect(await runJobs()).toEqual([matchJob(space.id, wrong.assetId)]);
    expect(await seen(wrong.assetId)).toEqual(corrected);
  });

  it('queues one match per photo, not per face, for a bulk reassign', async () => {
    const world = await seed();
    const { people, ownerAuth, a, b, wrong, newMatchedPhoto, runJobs, seen, space } = world;
    const alsoWrong = await newMatchedPhoto('b');
    await newFace(world, wrong.assetId, a.personGroupId, 'b');

    await people.reassignFaces(ownerAuth, b.personGroupId, {
      data: [wrong, alsoWrong].map(({ assetId }) => ({ assetId, personId: a.personGroupId })),
    });

    const matches = await runJobs();
    expect(matches).toHaveLength(2);
    expect(matches).toEqual(
      expect.arrayContaining([matchJob(space.id, wrong.assetId), matchJob(space.id, alsoWrong.assetId)]),
    );
    expect(await seen(wrong.assetId)).toEqual({
      labels: ['Person B', 'Person B'],
      peoplePage: ['Person A', 'Person B'],
      spacePeople: ['Person A: 2', 'Person B: 2'],
    });
  });

  it('gives a drawn face its person in the space', async () => {
    const { people, ownerAuth, b, right, runJobs, seen } = await seed();

    await people.createFace(ownerAuth, { ...faceBox, assetId: right.assetId, personId: b.personGroupId });

    await runJobs();
    expect(await seen(right.assetId)).toEqual({
      labels: ['Person A', 'Person B'],
      peoplePage: ['Person A', 'Person B'],
      spacePeople: ['Person A: 3', 'Person B: 1'],
    });
  });

  it('gives a confirmed suggestion its person in the space', async () => {
    const world = await seed();
    const { suggestions, ownerAuth, b, runJobs, seen } = world;
    const face = await newSuggestion(world);

    await expect(suggestions.confirmFaceSuggestion(ownerAuth, b.personGroupId, face.faceId)).resolves.toBe(true);

    await runJobs();
    expect(await seen(face.assetId)).toEqual({
      labels: ['Person B'],
      peoplePage: ['Person A', 'Person B'],
      spacePeople: ['Person A: 3', 'Person B: 1'],
    });
  });

  it('moves the face in the space after a face cleanup move', async () => {
    const { repair, a, b, wrong, runJobs, seen } = await seed();

    const { moved } = await repair.executeRepair({
      toRepair: [{ assetFaceId: wrong.faceId, currentPersonId: a.personGroupId, suspectedOwnerId: b.personGroupId }],
      reviewOnlyFaces: [],
      reviewOnlyPersonIds: [],
      unAttributableFaces: [],
      perPerson: [],
    });

    expect(moved).toBe(1);
    await runJobs();
    expect(await seen(wrong.assetId)).toEqual(corrected);
  });

  // A wrongly recognized face usually looks like the person it was on, and every match also runs the space's dedup.
  it.each([
    { photos: 2, moved: 1, spacePeople: ['Person A: 4', 'Person B: 1'] },
    { photos: 5, moved: 4, spacePeople: ['Person A: 4', 'Person B: 4'] },
  ])('keeps look-alikes apart: $moved of $photos photos moved', async ({ photos, moved, spacePeople }) => {
    const { people, ownerAuth, a, b, newMatchedPhoto, runJobs, seen } = await seed();
    const alike: { assetId: string }[] = [];
    for (let index = 0; index < photos; index++) {
      alike.push(await newMatchedPhoto('c'));
    }

    await people.reassignFaces(ownerAuth, b.personGroupId, {
      data: alike.slice(0, moved).map(({ assetId }) => ({ assetId, personId: a.personGroupId })),
    });
    await runJobs();

    expect(await seen(alike[0].assetId)).toEqual({
      labels: ['Person B'],
      peoplePage: ['Person A', 'Person B'],
      spacePeople,
    });
    const untouched = await seen(alike.at(-1)!.assetId);
    expect(untouched.labels).toEqual(['Person A']);
  });

  it('queues nothing when face cleanup confirms a face where it is', async () => {
    const { repair, owner, a, wrong, runJobs } = await seed();

    const { locked } = await repair.resolveFaces(
      { personId: a.personGroupId, moveToPerson: [], stay: [], lock: [wrong.faceId], detach: [], unknown: [] },
      owner.id,
    );

    expect(locked).toBe(1);
    expect(await runJobs()).toEqual([]);
  });

  it('keeps the move when the match cannot be queued', async () => {
    const { ctx, jobs, people, ownerAuth, b, wrong } = await seed();
    jobs.queueAll.mockRejectedValueOnce(new Error('no queue'));

    await people.reassignFacesById(ownerAuth, b.personGroupId, { id: wrong.faceId });

    const faces = await people.getFacesById(ownerAuth, { id: wrong.assetId });
    expect(faces.map((face) => face.person?.name)).toEqual(['Person B']);
    expect(ctx.getMock(LoggingRepository).error).toHaveBeenCalledWith(
      expect.stringContaining('no queue'),
      expect.anything(),
    );
  });

  // The jobs run the moment they are queued, on another connection: a job queued before the commit reads the old person.
  it.each(['reassign', 'suggestion confirm'] as const)(
    'queues the match only after a %s has committed',
    async (edit) => {
      const world = await seed();
      const { jobs, spaces, people, suggestions, ownerAuth, b, seen } = world;
      const face = edit === 'reassign' ? world.wrong : await newSuggestion(world);
      jobs.queueAll.mockImplementation(async (items) => {
        for (const item of items) {
          if (item.name === JobName.SharedSpaceFaceMatch) {
            await spaces.handleSharedSpaceFaceMatch(item.data);
          }
        }
      });

      await (edit === 'reassign'
        ? people.reassignFacesById(ownerAuth, b.personGroupId, { id: face.faceId })
        : suggestions.confirmFaceSuggestion(ownerAuth, b.personGroupId, face.faceId));

      const { labels } = await seen(face.assetId);
      expect(labels).toEqual(['Person B']);
    },
  );

  it('targets every space that shows the photo, however it does, and only those with face recognition', async () => {
    const world = setup();
    const { ctx } = world;
    const { user } = await ctx.newUser();
    const spaceOf = async (dto: { faceRecognitionEnabled?: boolean } = {}) => {
      const { space } = await ctx.newSharedSpace({ createdById: user.id, ...dto });
      return space.id;
    };
    const { library } = await ctx.newLibrary({ ownerId: user.id });
    const { person } = await ctx.newPerson({ ownerId: user.id });
    const asset = await newPhoto(world, user.id, { libraryId: library.id });
    const other = await newPhoto(world, user.id);
    const locked = await newPhoto(world, user.id, { visibility: AssetVisibility.Locked });
    const { album } = await ctx.newAlbum({ ownerId: user.id }, [asset.id]);

    const direct = await spaceOf();
    const viaLibrary = await spaceOf();
    const viaAlbum = await spaceOf();
    const recognitionOff = await spaceOf({ faceRecognitionEnabled: false });
    const unrelated = await spaceOf();
    await ctx.newSharedSpaceAsset({ spaceId: direct, assetId: asset.id });
    await ctx.newSharedSpaceAsset({ spaceId: direct, assetId: locked.id });
    // Shown twice in this space: still one job.
    await ctx.newSharedSpaceAlbum({ spaceId: direct, albumId: album.id });
    await ctx.newSharedSpaceLibrary({ spaceId: viaLibrary, libraryId: library.id });
    await ctx.newSharedSpaceAlbum({ spaceId: viaAlbum, albumId: album.id });
    await ctx.newSharedSpaceAsset({ spaceId: recognitionOff, assetId: asset.id });
    await ctx.newSharedSpaceAsset({ spaceId: unrelated, assetId: other.id });
    const faces = [
      await newFace(world, locked.id, person.personGroupId, 'a'),
      await newFace(world, asset.id, person.personGroupId, 'a'),
      await newFace(world, asset.id, person.personGroupId, 'a'),
    ];

    const targets = await ctx.get(SharedSpaceRepository).getFaceMatchTargets(faces);

    expect(targets.toSorted((x, y) => byText(x.spaceId, y.spaceId))).toEqual(
      [direct, viaLibrary, viaAlbum].toSorted(byText).map((spaceId) => ({ spaceId, assetId: asset.id })),
    );
  });
});
