/**
Faces and people on private photos, beyond the pictures (specs/2026-12-27-private-mode-design.md, "Counts and covers"):
the review queues, the admin's face repair console, the Space people counts and the links phones hold. Each case has a
control on an ordinary photo of the same person.

The world: the owner's person `ada` has three faces, on `secret` (private, the chosen face), `big` and `small`. The
Space shows ada as a Space person whose stored counts are 3 faces on 3 photos. Two unassigned faces wait in ada's
review queues (personal and Space): `pendingSecret` on a private photo, `pendingOpen` on an ordinary one. The Space's
`editor` may review the Space queue; `member` only looks.

| Reader          | ada's queues      | Space ada: faces, photos, face | admin face repair        | phone links      |
| --------------- | ----------------- | ------------------------------ | ------------------------ | ---------------- |
| owner, unlocked | both suggestions  | 3, 3, `secret`                 | -                        | -                |
| owner, locked   | `pendingOpen`     | 2, 2, `big`                    | -                        | -                |
| editor, member  | `pendingOpen`     | 2, 2, `big`                    | -                        | no `secret` link |
| admin           | -                 | -                              | `big` and `small` only   | -                |

Mutation-checked once per case: each fails with the private filter it covers removed.
*/
import { NotFoundException } from '@nestjs/common';
import { CompiledQuery, Kysely } from 'kysely';
import type { AuthDto } from 'src/dtos/auth.dto.js';
import { SharedSpaceRole, SyncEntityType, SyncRequestType, SystemMetadataKey } from 'src/enum.js';
import { SharedSpaceActivityType } from 'src/gallery/enum.js';
import { FilterSuggestionRepository } from 'src/gallery/repositories/filter-suggestion.repository.js';
import { GalleryAssetRepository } from 'src/gallery/repositories/gallery-asset.repository.js';
import { GalleryPersonRepository } from 'src/gallery/repositories/gallery-person.repository.js';
import { PrivateModeRepository } from 'src/gallery/repositories/private-mode.repository.js';
import { SpaceAlbumRepository } from 'src/gallery/repositories/space-album.repository.js';
import { PROCESSING } from 'src/gallery/utils/asset-private.js';
import { AccessRepository } from 'src/repositories/access.repository.js';
import { AlbumRepository } from 'src/repositories/album.repository.js';
import { AssetRepository } from 'src/repositories/asset.repository.js';
import { ConfigRepository } from 'src/repositories/config.repository.js';
import { CryptoRepository } from 'src/repositories/crypto.repository.js';
import { DatabaseRepository } from 'src/repositories/database.repository.js';
import { EventRepository } from 'src/repositories/event.repository.js';
import { FaceIdentityRepository } from 'src/repositories/face-identity.repository.js';
import { FacePersonVerdictRepository } from 'src/repositories/face-person-verdict.repository.js';
import { FaceRepairScanRepository } from 'src/repositories/face-repair-scan.repository.js';
import { FaceRepairRepository } from 'src/repositories/face-repair.repository.js';
import { JobRepository } from 'src/repositories/job.repository.js';
import { LoggingRepository } from 'src/repositories/logging.repository.js';
import { PartnerRepository } from 'src/repositories/partner.repository.js';
import { PersonRepository } from 'src/repositories/person.repository.js';
import { ResourceRepository } from 'src/repositories/resource.repository.js';
import { SearchRepository } from 'src/repositories/search.repository.js';
import { SessionRepository } from 'src/repositories/session.repository.js';
import { SharedSpaceRepository } from 'src/repositories/shared-space.repository.js';
import { StorageRepository } from 'src/repositories/storage.repository.js';
import { SystemMetadataRepository } from 'src/repositories/system-metadata.repository.js';
import { UserRepository } from 'src/repositories/user.repository.js';
import { DB } from 'src/schema/index.js';
import { BaseService } from 'src/services/base.service.js';
import { FaceSuggestionService } from 'src/services/face-suggestion.service.js';
import { PersonService } from 'src/services/person.service.js';
import { SharedSpaceService } from 'src/services/shared-space.service.js';
import { unlockSessions } from 'test/gallery/private-mode.js';
import { MediumTestContext, SyncTestContext, newMediumService } from 'test/medium.factory.js';
import { factory, newEmbedding, newUuid } from 'test/small.factory.js';
import { getKyselyDB } from 'test/utils.js';

let database: Kysely<DB>;

beforeAll(async () => {
  database = await getKyselyDB();
});

type Photo = 'secret' | 'big' | 'small' | 'pendingSecret' | 'pendingOpen';
const PRIVATE: Photo[] = ['secret', 'pendingSecret'];
/** Each face's box on a 1000×1000 image and its photo's date: `big` is the largest face. */
const FACES: Record<Photo, { box: number; taken: Date }> = {
  secret: { box: 100, taken: new Date('2024-03-03T00:00:00Z') },
  big: { box: 400, taken: new Date('2024-03-01T00:00:00Z') },
  small: { box: 200, taken: new Date('2024-03-02T00:00:00Z') },
  pendingSecret: { box: 300, taken: new Date('2024-03-04T00:00:00Z') },
  pendingOpen: { box: 300, taken: new Date('2024-03-05T00:00:00Z') },
};
const PENDING = new Set<Photo>(['pendingSecret', 'pendingOpen']);
const STORED = '/stored/person-thumbnail.jpeg';
const SUGGESTION_CONFIG = {
  machineLearning: {
    facialRecognition: { minFaces: 1, maxDistance: 0.5, suggestions: { enabled: true, maxDistance: 0.8 } },
  },
};

const seedFaces = async (
  ctx: MediumTestContext,
  owner: { id: string },
  others: Array<{ id: string; role: SharedSpaceRole }>,
) => {
  const db = ctx.database;
  const faces = {} as Record<Photo, string>;
  const assets = {} as Record<Photo, string>;
  const photoOf = new Map<string, Photo>();
  const { person: ada } = await ctx.newPerson({ ownerId: owner.id, name: 'Ada', thumbnailPath: STORED });
  const { space } = await ctx.newSharedSpace({ createdById: owner.id, name: 'Family', faceRecognitionEnabled: true });
  await ctx.newSharedSpaceMember({ spaceId: space.id, userId: owner.id, role: SharedSpaceRole.Owner });
  for (const { id, role } of others) {
    await ctx.newSharedSpaceMember({ spaceId: space.id, userId: id, role });
  }
  const spaceAda = await db
    .insertInto('shared_space_person')
    .values({ spaceId: space.id, name: 'Ada', faceCount: 3, assetCount: 3 })
    .returningAll()
    .executeTakeFirstOrThrow();

  for (const photo of Object.keys(FACES) as Photo[]) {
    const { box, taken } = FACES[photo];
    const assetId = newUuid();
    await ctx.newAsset({ id: assetId, ownerId: owner.id, fileCreatedAt: taken, localDateTime: taken });
    await ctx.newSharedSpaceAsset({ spaceId: space.id, assetId, addedById: owner.id });
    const pending = PENDING.has(photo);
    const { assetFace } = await ctx.newAssetFace({
      assetId,
      personGroupId: pending ? null : ada.personGroupId,
      imageWidth: 1000,
      imageHeight: 1000,
      boundingBoxX1: 0,
      boundingBoxY1: 0,
      boundingBoxX2: box,
      boundingBoxY2: box,
    });
    await db.insertInto('face_search').values({ faceId: assetFace.id, embedding: newEmbedding() }).execute();
    faces[photo] = assetFace.id;
    assets[photo] = assetId;
    photoOf.set(assetFace.id, photo);
    if (pending) {
      await db
        .insertInto('face_person_verdict')
        .values([
          { personGroupId: ada.personGroupId, assetFaceId: assetFace.id, distance: 0.6 },
          { spacePersonId: spaceAda.id, assetFaceId: assetFace.id, distance: 0.6 },
        ])
        .execute();
    } else {
      await db
        .insertInto('shared_space_person_face')
        .values({ personId: spaceAda.id, assetFaceId: assetFace.id })
        .execute();
    }
  }
  await db
    .updateTable('person')
    .set({ faceAssetId: faces.secret })
    .where('personGroupId', '=', ada.personGroupId)
    .execute();
  await db
    .updateTable('shared_space_person')
    .set({ representativeFaceId: faces.secret })
    .where('id', '=', spaceAda.id)
    .execute();
  const privateIds = PRIVATE.map((photo) => assets[photo]);
  return { ada, space, spaceAda, faces, assets, photoOf, privateIds };
};

const seed = async () => {
  const { ctx } = newMediumService(BaseService, {
    database,
    real: [
      AccessRepository,
      AlbumRepository,
      AssetRepository,
      ConfigRepository,
      CryptoRepository,
      DatabaseRepository,
      FaceIdentityRepository,
      FacePersonVerdictRepository,
      FaceRepairRepository,
      FaceRepairScanRepository,
      FilterSuggestionRepository,
      GalleryAssetRepository,
      GalleryPersonRepository,
      PartnerRepository,
      PersonRepository,
      PrivateModeRepository,
      SearchRepository,
      SessionRepository,
      SharedSpaceRepository,
      SpaceAlbumRepository,
      SystemMetadataRepository,
      UserRepository,
    ],
    mock: [EventRepository, JobRepository, LoggingRepository, ResourceRepository, StorageRepository],
  });
  ctx.getMock(EventRepository).emit.mockResolvedValue();
  ctx.getMock(JobRepository).queue.mockResolvedValue();
  ctx.getMock(JobRepository).queueAll.mockResolvedValue();
  await ctx.get(SystemMetadataRepository).set(SystemMetadataKey.SystemConfig, SUGGESTION_CONFIG as never);

  const { user: owner } = await ctx.newUser();
  const { user: editor } = await ctx.newUser();
  const { user: member } = await ctx.newUser();
  const world = await seedFaces(ctx, owner, [
    { id: editor.id, role: SharedSpaceRole.Editor },
    { id: member.id, role: SharedSpaceRole.Viewer },
  ]);
  await ctx.get(PrivateModeRepository).markPrivate(world.privateIds);

  const { session: locked } = await ctx.newSession({ userId: owner.id });
  const { session: unlocked } = await ctx.newSession({ userId: owner.id });
  await unlockSessions(ctx.database, unlocked.id);
  const { session: editorSession } = await ctx.newSession({ userId: editor.id });
  const { session: memberSession } = await ctx.newSession({ userId: member.id });
  const auths = {
    ownerUnlocked: factory.auth({ user: { id: owner.id }, session: { id: unlocked.id } }),
    ownerLocked: factory.auth({ user: { id: owner.id }, session: { id: locked.id } }),
    editor: factory.auth({ user: { id: editor.id }, session: { id: editorSession.id } }),
    member: factory.auth({ user: { id: member.id }, session: { id: memberSession.id } }),
  } satisfies Record<string, AuthDto>;

  const people = ctx.getService(PersonService);
  const spaces = ctx.getService(SharedSpaceService);
  const suggestions = ctx.getService(FaceSuggestionService);
  const media = people['backendMedia'];
  vi.spyOn(media, 'getFaceThumbnailSource').mockResolvedValue('/preview.jpeg');
  vi.spyOn(media, 'generateFaceThumbnailResponse').mockImplementation((face) =>
    Promise.resolve({ crop: world.photoOf.get(face.id) } as never),
  );
  vi.spyOn(media, 'serveFromBackend').mockImplementation((path) => Promise.resolve({ stored: path } as never));
  return { ctx, owner, auths, people, spaces, suggestions, ...world };
};

type World = Awaited<ReturnType<typeof seed>>;
type Actor = keyof World['auths'];

const picture = (request: Promise<unknown>) =>
  request
    .then((response) => {
      const { crop, stored } = response as { crop?: Photo; stored?: string };
      return crop ? `crop:${crop}` : stored === STORED ? 'stored' : 'other';
    })
    .catch((error: unknown) => (error instanceof NotFoundException ? 'not found' : String(error)));

describe('faces on private photos', () => {
  let world: World;
  const page = { page: 1, size: 50 };
  const photos = (items: Array<{ assetFaceId: string }>) =>
    items.map(({ assetFaceId }) => world.photoOf.get(assetFaceId)).toSorted((a, b) => (a ?? '').localeCompare(b ?? ''));

  beforeAll(async () => {
    world = await seed();
  });

  const PERSONAL: Partial<Record<Actor, Photo[]>> = {
    ownerUnlocked: ['pendingOpen', 'pendingSecret'],
    ownerLocked: ['pendingOpen'],
  };
  it.each(Object.keys(PERSONAL) as Actor[])("ada's own review queue, as %s", async (actor) => {
    const result = await world.suggestions.getFaceSuggestions(
      world.auths[actor],
      world.ada.personGroupId,
      page as never,
    );
    expect({ total: result.total, photos: photos(result.items) }).toEqual({
      total: PERSONAL[actor]!.length,
      photos: PERSONAL[actor],
    });
  });

  const SPACE: Partial<Record<Actor, Photo[]>> = {
    ownerUnlocked: ['pendingOpen', 'pendingSecret'],
    ownerLocked: ['pendingOpen'],
    editor: ['pendingOpen'],
  };
  it.each(Object.keys(SPACE) as Actor[])("Space ada's review queue, as %s", async (actor) => {
    const result = await world.spaces.getSpacePersonFaceSuggestions(
      world.auths[actor],
      world.space.id,
      world.spaceAda.id,
      page as never,
    );
    expect({ total: result.total, photos: photos(result.items) }).toEqual({
      total: SPACE[actor]!.length,
      photos: SPACE[actor],
    });
  });

  it('an editor cannot confirm a suggestion on a private photo; one on an ordinary photo is still pending', async () => {
    await expect(
      world.spaces.confirmSpacePersonFaceSuggestion(
        world.auths.editor,
        world.space.id,
        world.spaceAda.id,
        world.faces.pendingSecret,
      ),
    ).resolves.toBe(false);
    const verdicts = world.ctx.get(FacePersonVerdictRepository);
    const band = { maxDistance: 0.5, suggestionMaxDistance: 0.8 };
    await expect(
      verdicts.hasPendingForSpacePerson(world.space.id, world.spaceAda.id, world.faces.pendingSecret, band),
    ).resolves.toBe(false);
    await expect(
      verdicts.hasPendingForSpacePerson(world.space.id, world.spaceAda.id, world.faces.pendingOpen, band),
    ).resolves.toBe(true);
    // The row is untouched, and the owner's unlocked session still sees it.
    await expect(
      verdicts.hasPendingForSpacePerson(world.space.id, world.spaceAda.id, world.faces.pendingSecret, {
        ...band,
        privateViewer: { userId: world.owner.id, sessionId: world.auths.ownerUnlocked.session!.id },
      }),
    ).resolves.toBe(true);
  });

  it("the owner's locked session cannot claim a suggestion on a private photo; the unlocked one can", async () => {
    const verdicts = world.ctx.get(FacePersonVerdictRepository);
    const band = { maxDistance: 0.5, suggestionMaxDistance: 0.8 };
    const claim = (auth: AuthDto) =>
      verdicts.claimPending(world.ada.personGroupId, world.faces.pendingSecret, {
        ...band,
        privateViewer: { userId: world.owner.id, sessionId: auth.session!.id },
      });
    await expect(claim(world.auths.ownerLocked)).resolves.toBe(0);
    // Control: the same suggestion is claimable unlocked. Claiming deletes it, so it is put back.
    await expect(claim(world.auths.ownerUnlocked)).resolves.toBe(1);
    await world.ctx.database
      .insertInto('face_person_verdict')
      .values({ personGroupId: world.ada.personGroupId, assetFaceId: world.faces.pendingSecret, distance: 0.6 })
      .execute();
  });

  it("the admin's face repair never reads the face on the private photo", async () => {
    const repair = world.ctx.get(FaceRepairRepository);
    const cluster = await repair.getClusterFacePage(world.ada.personGroupId, {
      excludeFaceIds: [],
      limit: 10,
      offset: 0,
    });
    expect({ total: cluster.total, photos: photos(cluster.faces) }).toEqual({ total: 2, photos: ['big', 'small'] });
    await expect(repair.countEligibleFaces({ personGroupId: world.ada.personGroupId })).resolves.toBe(2);
    const eligible = await repair.getEligibleFaceIdsForPerson(world.ada.personGroupId, [
      world.faces.secret,
      world.faces.big,
    ]);
    expect([...eligible]).toEqual([world.faces.big]);
    const streamed: string[] = [];
    for await (const row of repair.streamEligibleFaces({ personGroupId: world.ada.personGroupId })) {
      streamed.push(world.photoOf.get(row.assetFaceId)!);
    }
    expect(streamed.toSorted((a, b) => a.localeCompare(b))).toEqual(['big', 'small']);
  });

  it("the admin's stored scan snapshot leaves out a face whose photo is now private", async () => {
    const scans = world.ctx.get(FaceRepairScanRepository);
    const scan = await scans.createScan({
      requestedBy: null,
      params: {
        maxDistance: 0.5,
        minFaces: 1,
        voteWindow: 5,
        voteMargin: 1,
        maxAttributionDistance: 0.5,
        maxFlaggedFraction: 1,
        largeClusterThreshold: 100,
      },
    });
    const flagged = (['secret', 'big'] as Photo[]).map((photo) => ({
      assetFaceId: world.faces[photo],
      personGroupId: world.ada.personGroupId,
      suspectedOwnerId: world.owner.id,
    }));
    await scans.replaceScanFlaggedFaces(scan.id, flagged);
    try {
      expect(photos(await scans.getScanFlaggedFaces(scan.id, world.ada.personGroupId))).toEqual(['big']);
      expect(photos(await scans.getScanFlaggedFacesForPersons(scan.id, [world.ada.personGroupId]))).toEqual(['big']);
    } finally {
      await world.ctx.database.deleteFrom('face_repair_scan').where('id', '=', scan.id).execute();
    }
  });

  const COUNTS: Record<Actor, { faceCount: number; assetCount: number; face: Photo }> = {
    ownerUnlocked: { faceCount: 3, assetCount: 3, face: 'secret' },
    ownerLocked: { faceCount: 2, assetCount: 2, face: 'big' },
    editor: { faceCount: 2, assetCount: 2, face: 'big' },
    member: { faceCount: 2, assetCount: 2, face: 'big' },
  };
  it.each(Object.keys(COUNTS) as Actor[])("Space ada's counts and face, listed and by id, as %s", async (actor) => {
    const auth = world.auths[actor];
    const list = await world.spaces.getSpacePeople(auth, world.space.id);
    const listed = list.find(({ id }) => id === world.spaceAda.id)!;
    const byId = await world.spaces.getSpacePerson(auth, world.space.id, world.spaceAda.id);
    for (const person of [listed, byId]) {
      expect({
        faceCount: person.faceCount,
        assetCount: person.assetCount,
        face: world.photoOf.get(person.representativeFaceId!),
      }).toEqual(COUNTS[actor]);
    }
  });

  it("the owner's locked session gets a stand-in even when the chosen face's private photo is in the trash", async () => {
    await world.ctx.database
      .updateTable('asset')
      .set({ deletedAt: new Date(), status: 'trashed' as never })
      .where('id', '=', world.assets.secret)
      .execute();
    try {
      await expect(picture(world.people.getThumbnail(world.auths.ownerLocked, world.ada.personGroupId))).resolves.toBe(
        'crop:big',
      );
      // Control: unlocked, the owner gets the stored picture.
      await expect(
        picture(world.people.getThumbnail(world.auths.ownerUnlocked, world.ada.personGroupId)),
      ).resolves.toBe('stored');
    } finally {
      await world.ctx.database
        .updateTable('asset')
        .set({ deletedAt: null, status: 'active' as never })
        .where('id', '=', world.assets.secret)
        .execute();
    }
  });

  const setFacesConfig = (current: World, minFaces: number) =>
    current.ctx.get(SystemMetadataRepository).set(SystemMetadataKey.SystemConfig, {
      machineLearning: {
        ...SUGGESTION_CONFIG.machineLearning,
        facialRecognition: { ...SUGGESTION_CONFIG.machineLearning.facialRecognition, minFaces },
      },
    } as never);

  describe('unnamed Space people, counted as the viewer sees them', () => {
    // u1: faces on `secret` and `pendingSecret` (private) and `small`, so 3 photos stored, 1 for a member.
    // u2: faces on `big` and `pendingOpen`, so 2 photos for everyone.
    const extra: string[] = [];
    const extraFaces: string[] = [];
    let u1: string;
    let u2: string;

    beforeAll(async () => {
      const db = world.ctx.database;
      const addPerson = async (photos: Photo[]) => {
        const person = await db
          .insertInto('shared_space_person')
          .values({ spaceId: world.space.id, name: '', faceCount: photos.length, assetCount: photos.length })
          .returning('id')
          .executeTakeFirstOrThrow();
        extra.push(person.id);
        for (const photo of photos) {
          const { assetFace } = await world.ctx.newAssetFace({ assetId: world.assets[photo], personGroupId: null });
          extraFaces.push(assetFace.id);
          await db
            .insertInto('shared_space_person_face')
            .values({ personId: person.id, assetFaceId: assetFace.id })
            .execute();
        }
        return person.id;
      };
      u1 = await addPerson(['secret', 'pendingSecret', 'small']);
      u2 = await addPerson(['big', 'pendingOpen']);
    });

    afterAll(async () => {
      await world.ctx.database.deleteFrom('shared_space_person').where('id', 'in', extra).execute();
      await world.ctx.database.deleteFrom('asset_face').where('id', 'in', extraFaces).execute();
      await setFacesConfig(world, 1);
    });

    const unnamed = async (actor: Actor) => {
      const people = await world.spaces.getSpacePeople(world.auths[actor], world.space.id);
      return people.map(({ id }) => (id === u1 ? 'u1' : id === u2 ? 'u2' : 'ada')).filter((label) => label !== 'ada');
    };

    type PlanNode = {
      'Node Type': string;
      'Actual Loops'?: number;
      'Subplan Name'?: string;
      'Group Key'?: string[];
      Plans?: PlanNode[];
    };
    const nodes = (plan: PlanNode): PlanNode[] => [plan, ...(plan.Plans ?? []).flatMap((child) => nodes(child))];

    it.each([
      ['a member', 'member'],
      ['the unlocked owner', 'ownerUnlocked'],
    ] as const)('reads the private rows once per query, not once per person (%s)', async (_label, actor) => {
      const auth = world.auths[actor];
      // The production queries that join the hidden counts, as the service runs them: the people list and both people
      // counts (SharedSpaceRepository), and the list's viewer fields (GalleryPersonRepository).
      const executor = world.ctx.database.getExecutor();
      const ran = vi.spyOn(executor, 'executeQuery');
      await world.spaces.getSpacePeople(auth, world.space.id);
      await world.spaces.getSpacePeopleStatistics(auth, world.space.id);
      await world.spaces.getSpacePeopleFaceStatistics(auth, world.space.id);
      const queries = ran.mock.calls.map(([query]) => query).filter(({ sql }) => /as "hidden"/i.test(sql));
      ran.mockRestore();
      expect(queries).toHaveLength(4);
      // The grouped counts are built once for the whole list: what feeds their aggregate (below a Sort, if any) runs one
      // loop; rescanning the aggregate's finished output is no re-read.
      const inputOf = (node: PlanNode): PlanNode => {
        const outer = (node.Plans ?? []).find((child) => !child['Subplan Name']) as PlanNode;
        return outer['Node Type'] === 'Sort' ? inputOf(outer) : outer;
      };
      for (const query of queries) {
        const { rows } = await world.ctx.database.executeQuery<{ 'QUERY PLAN': [{ Plan: PlanNode }] }>(
          CompiledQuery.raw(`EXPLAIN (ANALYZE, FORMAT JSON) ${query.sql}`, [...query.parameters]),
        );
        const counts = nodes(rows[0]['QUERY PLAN'][0].Plan).filter(
          (node) =>
            node['Node Type'] === 'Aggregate' &&
            node['Group Key']?.some((key) => key.includes('shared_space_person_face')),
        );
        const loops = counts.map((node) => inputOf(node)['Actual Loops']);
        expect(loops.length).toBeGreaterThan(0);
        expect(loops.filter((count) => count !== 1)).toEqual([]);
      }
    });

    it('orders them by the photos the viewer sees', async () => {
      await setFacesConfig(world, 1);
      await expect(unnamed('ownerUnlocked')).resolves.toEqual(['u1', 'u2']);
      await expect(unnamed('member')).resolves.toEqual(['u2', 'u1']);
      await expect(unnamed('ownerLocked')).resolves.toEqual(['u2', 'u1']);
    });

    it('lists them only past the threshold the viewer sees, and the totals agree', async () => {
      await setFacesConfig(world, 2);
      await expect(unnamed('ownerUnlocked')).resolves.toEqual(['u1', 'u2']);
      await expect(unnamed('member')).resolves.toEqual(['u2']);
      const total = async (actor: Actor) => {
        const statistics = await world.spaces.getSpacePeopleStatistics(world.auths[actor], world.space.id);
        return statistics.total;
      };
      await expect(total('ownerUnlocked')).resolves.toBe(3);
      await expect(total('member')).resolves.toBe(2);
      // A member's photos: big, small, pendingOpen. Their faces: ada's two (named, assigned), u2's two (2 photos,
      // assigned), the pending face (nobody's) and u1's face on `small` (u1 has 1 photo for them: below 2).
      const faces = await world.spaces.getSpacePeopleFaceStatistics(world.auths.member, world.space.id);
      expect({ assigned: faces.assignedVisibleFaceCount, unassigned: faces.unassignedFaceCount }).toEqual({
        assigned: 4,
        unassigned: 2,
      });
    });
  });

  it('the activity feed withholds the name of a Space person seen only on private photos', async () => {
    const db = world.ctx.database;
    const spaces = world.ctx.get(SharedSpaceRepository);
    // zoe and zed: Space people whose only face is on `secret`.
    const faces: string[] = [];
    const privateOnlyPerson = async (name: string) => {
      const person = await db
        .insertInto('shared_space_person')
        .values({ spaceId: world.space.id, name, faceCount: 1, assetCount: 1 })
        .returning('id')
        .executeTakeFirstOrThrow();
      const { assetFace } = await world.ctx.newAssetFace({ assetId: world.assets.secret, personGroupId: null });
      faces.push(assetFace.id);
      await db
        .insertInto('shared_space_person_face')
        .values({ personId: person.id, assetFaceId: assetFace.id })
        .execute();
      return person.id;
    };
    const zoe = await privateOnlyPerson('Zoe');
    const zed = await privateOnlyPerson('Zed');
    const log = (type: SharedSpaceActivityType, data: Record<string, unknown>) =>
      spaces.logActivity({ spaceId: world.space.id, userId: world.owner.id, type, data });
    const before = await db
      .selectFrom('shared_space_activity')
      .select('id')
      .where('spaceId', '=', world.space.id)
      .execute();
    try {
      await log(SharedSpaceActivityType.PersonUpdate, { personId: world.spaceAda.id, personName: 'Ada' });
      await log(SharedSpaceActivityType.PersonUpdate, { personId: zoe, personName: 'Zoe' });
      await log(SharedSpaceActivityType.PersonMerge, { personId: zoe, personName: 'Zoe', count: 2 });
      await log(SharedSpaceActivityType.PersonFaceAssign, { personId: zoe, personName: 'Zoe', count: 1 });
      await world.spaces.deleteSpacePerson(world.auths.ownerUnlocked, world.space.id, zed);

      const feed = async (actor: Actor) => {
        const activities = await world.spaces.getActivities(world.auths[actor], world.space.id, {});
        return activities
          .filter(({ type }) => type.startsWith('person_'))
          .map(({ type, data }) => `${type}:${String((data as Record<string, unknown>).personName ?? '-')}`)
          .toSorted((a, b) => a.localeCompare(b));
      };
      await expect(feed('member')).resolves.toEqual([
        'person_delete:-',
        'person_face_assign:-',
        'person_merge:-',
        'person_update:-',
        'person_update:Ada',
      ]);
      // The unlocked owner sees zoe; zed, deleted, can no longer be looked up and stays withheld.
      await expect(feed('ownerUnlocked')).resolves.toEqual([
        'person_delete:-',
        'person_face_assign:Zoe',
        'person_merge:Zoe',
        'person_update:Ada',
        'person_update:Zoe',
      ]);
      const raw = await world.spaces.getActivities(world.auths.ownerUnlocked, world.space.id, {});
      expect(raw.some(({ data }) => 'privateOnly' in (data as object))).toBe(false);
    } finally {
      await db
        .deleteFrom('shared_space_activity')
        .where('spaceId', '=', world.space.id)
        .$if(before.length > 0, (qb) =>
          qb.where(
            'id',
            'not in',
            before.map(({ id }) => id),
          ),
        )
        .execute();
      await db.deleteFrom('shared_space_person').where('id', 'in', [zoe, zed]).execute();
      await db.deleteFrom('asset_face').where('id', 'in', faces).execute();
    }
  });

  it('jobs still read every face (PROCESSING)', async () => {
    const result = await world.ctx.get(FacePersonVerdictRepository).getPendingForPerson(world.ada.personGroupId, {
      maxDistance: 0.5,
      suggestionMaxDistance: 0.8,
      ...page,
      privateViewer: PROCESSING,
    });
    expect(result.total).toBe(2);
  });
});

describe('Space person face links on the phones', () => {
  type Row = { type: string; data: unknown };
  const links = (rows: Row[], type: SyncEntityType) =>
    rows.filter((row) => row.type === type).map(({ data }) => (data as { assetFaceId: string }).assetFaceId);

  it('sends no link to a face on a private photo, deletes it on marking and sends it back on unmarking', async () => {
    const ctx = new SyncTestContext(database);
    const { user: owner } = await ctx.newSyncAuthUser();
    const { auth: memberAuth, user: member } = await ctx.newSyncAuthUser();
    const world = await seedFaces(ctx, owner, [{ id: member.id, role: SharedSpaceRole.Viewer }]);
    const types = [
      SyncRequestType.SharedSpacesV1,
      SyncRequestType.SharedSpacePeopleV1,
      SyncRequestType.SharedSpacePersonFacesV1,
    ];
    const linked = (rows: Row[]) =>
      [
        ...links(rows, SyncEntityType.SharedSpacePersonFaceV1),
        ...links(rows, SyncEntityType.SharedSpacePersonFaceBackfillV1),
      ]
        .map((id) => world.photoOf.get(id))
        .toSorted((a, b) => (a ?? '').localeCompare(b ?? ''));

    // Before marking: every link (the control).
    const first = await ctx.syncStream(memberAuth, types);
    expect(linked(first)).toEqual(['big', 'secret', 'small']);
    await ctx.syncAckAll(memberAuth, first);

    const privateMode = ctx.get(PrivateModeRepository);
    await privateMode.markPrivate([world.assets.secret]);
    const second = await ctx.syncStream(memberAuth, types);
    expect(links(second, SyncEntityType.SharedSpacePersonFaceDeleteV1).map((id) => world.photoOf.get(id))).toEqual([
      'secret',
    ]);
    expect(linked(second)).toEqual([]);
    await ctx.syncAckAll(memberAuth, second);

    // A phone set up after marking never gets the link.
    const fresh = await ctx.syncStream(memberAuth, types, true);
    expect(linked(fresh)).toEqual(['big', 'small']);
    await ctx.syncAckAll(memberAuth, fresh);

    await privateMode.unmarkPrivate([world.assets.secret]);
    const third = await ctx.syncStream(memberAuth, types);
    expect(linked(third)).toEqual(['secret']);
  });
});

describe('Space person counts on the phones', () => {
  type Row = { type: string; data: unknown };
  const counted = (rows: Row[]) =>
    rows
      .filter(
        (row) =>
          row.type === SyncEntityType.SharedSpacePersonV1 || row.type === SyncEntityType.SharedSpacePersonBackfillV1,
      )
      .map(({ data }) => {
        const { faceCount, assetCount } = data as { faceCount: number; assetCount: number };
        return { faceCount, assetCount };
      });

  it('sends a member the counts without the private photo, after marking and on a new phone, and back on unmarking', async () => {
    const ctx = new SyncTestContext(database);
    const { user: owner } = await ctx.newSyncAuthUser();
    const { auth: memberAuth, user: member } = await ctx.newSyncAuthUser();
    const world = await seedFaces(ctx, owner, [{ id: member.id, role: SharedSpaceRole.Viewer }]);
    const types = [SyncRequestType.SharedSpacesV1, SyncRequestType.SharedSpacePeopleV1];

    // Before marking: the stored counts (the control).
    const first = await ctx.syncStream(memberAuth, types);
    expect(counted(first)).toEqual([{ faceCount: 3, assetCount: 3 }]);
    await ctx.syncAckAll(memberAuth, first);

    const privateMode = ctx.get(PrivateModeRepository);
    await privateMode.markPrivate([world.assets.secret]);
    const second = await ctx.syncStream(memberAuth, types);
    expect(counted(second)).toEqual([{ faceCount: 2, assetCount: 2 }]);
    await ctx.syncAckAll(memberAuth, second);

    const fresh = await ctx.syncStream(memberAuth, types, true);
    expect(counted(fresh)).toEqual([{ faceCount: 2, assetCount: 2 }]);
    await ctx.syncAckAll(memberAuth, fresh);

    await privateMode.unmarkPrivate([world.assets.secret]);
    const third = await ctx.syncStream(memberAuth, types);
    expect(counted(third)).toEqual([{ faceCount: 3, assetCount: 3 }]);
  });
});
