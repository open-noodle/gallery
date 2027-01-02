/**
People and private mode (specs/2026-12-27-private-mode-design.md, "Counts and covers"). Marking never changes a
person's chosen face. A reader who can't see its photo gets a crop of the same person's face on a photo they can see:
the largest, then the newest photo, then the face id. A person with no such face is not listed, not found by id and
has no picture, except that the owner still finds their own person by id, as one seen only in their Locked Folder.

The world: the owner's person `ada` has three faces, on `secret` (private, the chosen face, small), `big` (the largest
face, an older photo) and `small` (newer). `zoe`'s only face is on `alone` (private). Every photo is in a Space whose
`member` is a viewer; the Space shows `ada` and `zoe` as Space people chosen the same way. `partner` is the owner's
partner, who sees the photos but never the people.

| Reader                         | ada's picture        | Space ada's picture | zoe (and Space zoe)                     |
| ------------------------------ | -------------------- | ------------------- | --------------------------------------- |
| owner, unlocked                | stored thumbnail     | crop of `secret`    | listed, found, stored thumbnail         |
| owner, locked                  | crop of `big`        | crop of `big`       | not listed, found by id, no picture     |
| member                         | crop of `big`        | crop of `big`       | not listed, not found, no picture       |
| partner                        | refused              | not a member        | refused                                 |
| phones (SharedSpacePeopleV1)   | -                    | names `big`         | not sent, and deleted on marking        |

The Pets tab (`hasPets`) counts only pets the reader may see: with Space zoe a pet, only the unlocked owner gets it;
with Space ada a pet too, everyone does.

Mutation-checked once: with the stand-in turned off (`PersonViewerReads.thumbnail` always serving the stored picture,
`SharedSpaceService.getSpacePersonThumbnail` never taking the stand-in), all eight locked-owner and member cases of ada
and zoe failed; the unlocked owner's still passed. The branch-by-branch cases were checked the same way: judging the
reader's own stored thumbnail by the person's owner instead of the photo's failed the unlocked owner's bea, and letting
the stand-in face be on an offline or Locked photo failed both agreement cases; without the not-found test in
`getSpacePersonStatistics`, Space zoe's locked-owner and member cases failed.
*/
import { BadRequestException, NotFoundException } from '@nestjs/common';
import { Kysely } from 'kysely';
import type { AuthDto } from 'src/dtos/auth.dto.js';
import { AssetVisibility, SharedSpaceRole, SyncEntityType, SyncRequestType, SystemMetadataKey } from 'src/enum.js';
import { FilterSuggestionRepository } from 'src/gallery/repositories/filter-suggestion.repository.js';
import { GalleryAssetRepository } from 'src/gallery/repositories/gallery-asset.repository.js';
import { GalleryPersonRepository } from 'src/gallery/repositories/gallery-person.repository.js';
import { PrivateModeRepository } from 'src/gallery/repositories/private-mode.repository.js';
import { SpaceAlbumRepository } from 'src/gallery/repositories/space-album.repository.js';
import { AccessRepository } from 'src/repositories/access.repository.js';
import { AlbumRepository } from 'src/repositories/album.repository.js';
import { AssetRepository } from 'src/repositories/asset.repository.js';
import { ConfigRepository } from 'src/repositories/config.repository.js';
import { CryptoRepository } from 'src/repositories/crypto.repository.js';
import { DatabaseRepository } from 'src/repositories/database.repository.js';
import { EventRepository } from 'src/repositories/event.repository.js';
import { FaceIdentityRepository } from 'src/repositories/face-identity.repository.js';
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
import { PersonService } from 'src/services/person.service.js';
import { SharedSpaceService } from 'src/services/shared-space.service.js';
import { insertPrivate, unlockSessions } from 'test/gallery/private-mode.js';
import { MediumTestContext, SyncTestContext, newMediumService, updatePersonForTest } from 'test/medium.factory.js';
import { factory, newUuid } from 'test/small.factory.js';
import { getKyselyDB } from 'test/utils.js';

let database: Kysely<DB>;

beforeAll(async () => {
  database = await getKyselyDB();
});

type Photo = 'secret' | 'big' | 'small' | 'alone';
const PRIVATE: Photo[] = ['secret', 'alone'];
/** Each face's box on a 1000×1000 image, and its photo's date: `big` is the largest, `small` the newest. */
const FACES: Record<Photo, { box: number; taken: Date }> = {
  secret: { box: 100, taken: new Date('2024-03-03T00:00:00Z') },
  big: { box: 400, taken: new Date('2024-03-01T00:00:00Z') },
  small: { box: 200, taken: new Date('2024-03-02T00:00:00Z') },
  alone: { box: 300, taken: new Date('2024-03-04T00:00:00Z') },
};
const STORED = '/stored/person-thumbnail.jpeg';

/** Seeds the owner's people, their faces and the Space; then marks the private photos the way the app does. */
const seedPeople = async (ctx: MediumTestContext, owner: { id: string }, member: { id: string }) => {
  const db = ctx.database;
  const faces = {} as Record<Photo, string>;
  const photoOf = new Map<string, string>();
  const { person: ada } = await ctx.newPerson({ ownerId: owner.id, name: 'Ada', thumbnailPath: STORED });
  const { person: zoe } = await ctx.newPerson({ ownerId: owner.id, name: 'Zoe', thumbnailPath: STORED });
  const { space } = await ctx.newSharedSpace({ createdById: owner.id, name: 'Family', faceRecognitionEnabled: true });
  await ctx.newSharedSpaceMember({ spaceId: space.id, userId: owner.id, role: SharedSpaceRole.Owner });
  await ctx.newSharedSpaceMember({ spaceId: space.id, userId: member.id, role: SharedSpaceRole.Viewer });
  const spaceAda = await db
    .insertInto('shared_space_person')
    .values({ spaceId: space.id, name: 'Ada', faceCount: 3, assetCount: 3 })
    .returningAll()
    .executeTakeFirstOrThrow();
  const spaceZoe = await db
    .insertInto('shared_space_person')
    .values({ spaceId: space.id, name: 'Zoe', faceCount: 1, assetCount: 1 })
    .returningAll()
    .executeTakeFirstOrThrow();

  for (const photo of Object.keys(FACES) as Photo[]) {
    const { box, taken } = FACES[photo];
    const assetId = newUuid();
    await ctx.newAsset({ id: assetId, ownerId: owner.id, fileCreatedAt: taken, localDateTime: taken });
    await ctx.newSharedSpaceAsset({ spaceId: space.id, assetId, addedById: owner.id });
    const person = photo === 'alone' ? zoe : ada;
    const { assetFace } = await ctx.newAssetFace({
      assetId,
      personGroupId: person.personGroupId,
      imageWidth: 1000,
      imageHeight: 1000,
      boundingBoxX1: 0,
      boundingBoxY1: 0,
      boundingBoxX2: box,
      boundingBoxY2: box,
    });
    faces[photo] = assetFace.id;
    photoOf.set(assetFace.id, photo);
    const spacePerson = photo === 'alone' ? spaceZoe : spaceAda;
    await db
      .insertInto('shared_space_person_face')
      .values({ personId: spacePerson.id, assetFaceId: assetFace.id })
      .execute();
  }
  await db
    .updateTable('person')
    .set({ faceAssetId: faces.secret })
    .where('personGroupId', '=', ada.personGroupId)
    .execute();
  await db
    .updateTable('person')
    .set({ faceAssetId: faces.alone })
    .where('personGroupId', '=', zoe.personGroupId)
    .execute();
  await db
    .updateTable('shared_space_person')
    .set({ representativeFaceId: faces.secret })
    .where('id', '=', spaceAda.id)
    .execute();
  await db
    .updateTable('shared_space_person')
    .set({ representativeFaceId: faces.alone })
    .where('id', '=', spaceZoe.id)
    .execute();

  const assetOf = async (photo: Photo) => {
    const face = await db
      .selectFrom('asset_face')
      .select('assetId')
      .where('id', '=', faces[photo])
      .executeTakeFirstOrThrow();
    return face.assetId;
  };
  const privateIds = await Promise.all(PRIVATE.map((photo) => assetOf(photo)));
  return { ada, zoe, space, spaceAda, spaceZoe, faces, photoOf, assetOf, privateIds };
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

  // People with one face are listed (Immich's default is three).
  await ctx.get(SystemMetadataRepository).set(SystemMetadataKey.SystemConfig, {
    machineLearning: { facialRecognition: { minFaces: 1 } },
  } as never);
  const { user: owner } = await ctx.newUser();
  const { user: member } = await ctx.newUser();
  const { user: partner } = await ctx.newUser();
  await ctx.newPartner({ sharedById: owner.id, sharedWithId: partner.id, inTimeline: true });
  const world = await seedPeople(ctx, owner, member);

  const before = await ctx.database
    .selectFrom('person')
    .select(['personGroupId', 'faceAssetId', 'updatedAt'])
    .where('personGroupId', 'in', [world.ada.personGroupId, world.zoe.personGroupId])
    .execute();
  await ctx.get(PrivateModeRepository).markPrivate(world.privateIds);

  const { session: locked } = await ctx.newSession({ userId: owner.id });
  const { session: unlocked } = await ctx.newSession({ userId: owner.id });
  await unlockSessions(ctx.database, unlocked.id);
  const { session: memberSession } = await ctx.newSession({ userId: member.id });
  const { session: partnerSession } = await ctx.newSession({ userId: partner.id });
  const auths = {
    ownerUnlocked: factory.auth({ user: { id: owner.id }, session: { id: unlocked.id } }),
    ownerLocked: factory.auth({ user: { id: owner.id }, session: { id: locked.id } }),
    member: factory.auth({ user: { id: member.id }, session: { id: memberSession.id } }),
    partner: factory.auth({ user: { id: partner.id }, session: { id: partnerSession.id } }),
  } satisfies Record<string, AuthDto>;

  // Image work is native code: a crop answers with the face it was cut from, the stored file with its path.
  const people = ctx.getService(PersonService);
  const spaces = ctx.getService(SharedSpaceService);
  for (const service of [people, spaces]) {
    const media = service['backendMedia'];
    vi.spyOn(media, 'getFaceThumbnailSource').mockResolvedValue('/preview.jpeg');
    vi.spyOn(media, 'generateFaceThumbnailResponse').mockImplementation((face) =>
      Promise.resolve({ crop: world.photoOf.get(face.id) } as never),
    );
    vi.spyOn(media, 'serveFromBackend').mockImplementation((path) => Promise.resolve({ stored: path } as never));
  }
  return { ctx, owner, member, partner, auths, people, spaces, before, ...world };
};

type World = Awaited<ReturnType<typeof seed>>;
type Actor = keyof World['auths'];

/** What a picture request answers: the stored file, a crop of the face on `Photo`, or the error's class. */
const picture = (request: Promise<unknown>) =>
  request
    .then((response) => {
      const { crop, stored } = response as { crop?: Photo; stored?: string };
      return crop ? `crop:${crop}` : stored === STORED ? 'stored' : 'other';
    })
    .catch((error: unknown) =>
      error instanceof NotFoundException
        ? 'not found'
        : error instanceof BadRequestException
          ? 'refused'
          : String(error),
    );
/** Whether a by-id read answers: `found`, `not found` for a refusal, or any other error as it is. */
const found = (request: Promise<unknown>) =>
  request
    .then(() => 'found')
    .catch((error: unknown) =>
      error instanceof NotFoundException || error instanceof BadRequestException ? 'not found' : String(error),
    );

type SyncRow = { type: string; data: unknown };
const syncedPeople = (rows: SyncRow[]) =>
  rows
    .filter(({ type }) => type === SyncEntityType.SharedSpacePersonV1)
    .map(({ data }) => data as { id: string; representativeFaceId: string | null });
const syncedDeletes = (rows: SyncRow[]) =>
  rows
    .filter(({ type }) => type === SyncEntityType.SharedSpacePersonDeleteV1)
    .map(({ data }) => (data as { personId: string }).personId);

describe('person stand-ins', () => {
  let world: World;

  beforeAll(async () => {
    world = await seed();
  });

  it("marking keeps every person's chosen face, and touches the people pictured on the photos", async () => {
    const after = await world.ctx.database
      .selectFrom('person')
      .select(['personGroupId', 'faceAssetId', 'updatedAt'])
      .where('personGroupId', 'in', [world.ada.personGroupId, world.zoe.personGroupId])
      .execute();
    expect(after).toHaveLength(2);
    for (const row of after) {
      const was = world.before.find(({ personGroupId }) => personGroupId === row.personGroupId)!;
      expect(row.faceAssetId).toBe(was.faceAssetId);
      expect(new Date(row.updatedAt).getTime()).toBeGreaterThan(new Date(was.updatedAt).getTime());
    }
    const spacePeople = await world.ctx.database
      .selectFrom('shared_space_person')
      .select(['id', 'representativeFaceId'])
      .where('spaceId', '=', world.space.id)
      .execute();
    expect(Object.fromEntries(spacePeople.map(({ id, representativeFaceId }) => [id, representativeFaceId]))).toEqual({
      [world.spaceAda.id]: world.faces.secret,
      [world.spaceZoe.id]: world.faces.alone,
    });
  });

  const ADA: Record<Actor, string> = {
    ownerUnlocked: 'stored',
    ownerLocked: 'crop:big',
    member: 'crop:big',
    partner: 'refused',
  };
  it.each(Object.keys(ADA) as Actor[])('GET /people/:id/thumbnail for ada, as %s', async (actor) => {
    await expect(picture(world.people.getThumbnail(world.auths[actor], world.ada.personGroupId))).resolves.toBe(
      ADA[actor],
    );
  });

  const SPACE_ADA: Partial<Record<Actor, string>> = {
    ownerUnlocked: 'crop:secret',
    ownerLocked: 'crop:big',
    member: 'crop:big',
  };
  it.each(Object.keys(SPACE_ADA) as Actor[])(
    'GET /shared-spaces/:id/people/:id/thumbnail for ada, as %s',
    async (actor) => {
      await expect(
        picture(world.spaces.getSpacePersonThumbnail(world.auths[actor], world.space.id, world.spaceAda.id)),
      ).resolves.toBe(SPACE_ADA[actor]);
    },
  );

  it('takes the stand-in by size, then by date: with `big` private too, the newer `small`', async () => {
    const big = await world.assetOf('big');
    await insertPrivate(world.ctx.database, big);
    try {
      await expect(picture(world.people.getThumbnail(world.auths.member, world.ada.personGroupId))).resolves.toBe(
        'crop:small',
      );
      await expect(
        picture(world.spaces.getSpacePersonThumbnail(world.auths.ownerLocked, world.space.id, world.spaceAda.id)),
      ).resolves.toBe('crop:small');
    } finally {
      await world.ctx.database.deleteFrom('asset_private').where('assetId', '=', big).execute();
    }
  });

  const ZOE: Record<Actor, { listed: string[]; byId: string; picture: string }> = {
    ownerUnlocked: { listed: ['Ada', 'Zoe'], byId: 'found', picture: 'stored' },
    ownerLocked: { listed: ['Ada'], byId: 'found', picture: 'not found' },
    // A member's own people page lists only their own people; the Space's list is the next test.
    member: { listed: [], byId: 'not found', picture: 'refused' },
    partner: { listed: [], byId: 'not found', picture: 'refused' },
  };
  it.each(Object.keys(ZOE) as Actor[])('zoe, seen only on a private photo, as %s', async (actor) => {
    const auth = world.auths[actor];
    const list = await world.people.getAll(auth, { withHidden: false, page: 1, size: 500 } as never);
    const listed = list.people.map(({ name }) => name ?? '').toSorted((a, b) => a.localeCompare(b));
    expect({
      listed,
      byId: await found(world.people.getById(auth, world.zoe.personGroupId)),
      picture: await picture(world.people.getThumbnail(auth, world.zoe.personGroupId)),
    }).toEqual(ZOE[actor]);
  });

  const SPACE_ZOE: Partial<Record<Actor, { listed: boolean; byId: string; statistics: string; picture: string }>> = {
    ownerUnlocked: { listed: true, byId: 'found', statistics: 'found', picture: 'crop:alone' },
    ownerLocked: { listed: false, byId: 'not found', statistics: 'not found', picture: 'not found' },
    member: { listed: false, byId: 'not found', statistics: 'not found', picture: 'not found' },
  };
  it.each(Object.keys(SPACE_ZOE) as Actor[])('Space zoe, seen only on a private photo, as %s', async (actor) => {
    const auth = world.auths[actor];
    const list = await world.spaces.getSpacePeople(auth, world.space.id);
    expect({
      listed: list.some(({ id }) => id === world.spaceZoe.id),
      byId: await found(world.spaces.getSpacePerson(auth, world.space.id, world.spaceZoe.id)),
      statistics: await found(world.spaces.getSpacePersonStatistics(auth, world.space.id, world.spaceZoe.id)),
      picture: await picture(world.spaces.getSpacePersonThumbnail(auth, world.space.id, world.spaceZoe.id)),
    }).toEqual(SPACE_ZOE[actor]);
  });

  it('after unmarking, everyone who sees ada gets the stored picture again', async () => {
    const secret = await world.assetOf('secret');
    await world.ctx.get(PrivateModeRepository).unmarkPrivate([secret]);
    try {
      for (const actor of ['ownerUnlocked', 'ownerLocked', 'member'] as Actor[]) {
        await expect(picture(world.people.getThumbnail(world.auths[actor], world.ada.personGroupId))).resolves.toBe(
          'stored',
        );
      }
      // The Space person's picture is always cut from its chosen face.
      await expect(
        picture(world.spaces.getSpacePersonThumbnail(world.auths.member, world.space.id, world.spaceAda.id)),
      ).resolves.toBe('crop:secret');
    } finally {
      await world.ctx.get(PrivateModeRepository).markPrivate([secret]);
    }
  });
});

describe("a Space person's picture, branch by branch", () => {
  let world: World;
  let spaceBea: { id: string };

  beforeAll(async () => {
    world = await seed();
    const db = world.ctx.database;
    const newIdentity = () =>
      db.insertInto('face_identity').values({ type: 'person' }).returningAll().executeTakeFirstOrThrow();

    // The Space's ada is the owner's ada, whose stored thumbnail is cut from the owner's own private `secret`.
    const adaIdentity = await newIdentity();
    await updatePersonForTest(db, world.ada.personGroupId, { identityId: adaIdentity.id });
    await db
      .updateTable('shared_space_person')
      .set({ identityId: adaIdentity.id })
      .where('id', '=', world.spaceAda.id)
      .execute();

    // The owner's bea has her stored thumbnail cut from `theirs`, the member's private photo (a Space editor may tag a
    // face on another member's photo), and is seen on the owner's `seen`, the Space's bea's chosen face.
    const beaIdentity = await newIdentity();
    const { person: bea } = await world.ctx.newPerson({ ownerId: world.owner.id, name: 'Bea', thumbnailPath: STORED });
    await updatePersonForTest(db, bea.personGroupId, { identityId: beaIdentity.id });
    spaceBea = await db
      .insertInto('shared_space_person')
      .values({ spaceId: world.space.id, name: 'Bea', identityId: beaIdentity.id, faceCount: 2, assetCount: 2 })
      .returningAll()
      .executeTakeFirstOrThrow();
    const faces: Record<string, string> = {};
    for (const [photo, ownerId] of [
      ['theirs', world.member.id],
      ['seen', world.owner.id],
    ]) {
      const { asset } = await world.ctx.newAsset({ ownerId });
      await world.ctx.newSharedSpaceAsset({ spaceId: world.space.id, assetId: asset.id, addedById: ownerId });
      const { assetFace } = await world.ctx.newAssetFace({ assetId: asset.id, personGroupId: bea.personGroupId });
      await db
        .insertInto('shared_space_person_face')
        .values({ personId: spaceBea.id, assetFaceId: assetFace.id })
        .execute();
      world.photoOf.set(assetFace.id, photo);
      faces[photo] = assetFace.id;
    }
    await updatePersonForTest(db, bea.personGroupId, { faceAssetId: faces.theirs });
    await db
      .updateTable('shared_space_person')
      .set({ representativeFaceId: faces.seen })
      .where('id', '=', spaceBea.id)
      .execute();
    const { assetId: theirs } = await db
      .selectFrom('asset_face')
      .select('assetId')
      .where('id', '=', faces.theirs)
      .executeTakeFirstOrThrow();
    await world.ctx.get(PrivateModeRepository).markPrivate([theirs]);
  });

  const READERS: Actor[] = ['ownerUnlocked', 'ownerLocked', 'member'];
  const thumbnail = (actor: Actor, personId: string) =>
    picture(world.spaces.getSpacePersonThumbnail(world.auths[actor], world.space.id, personId));

  const OWN_THUMBNAIL: Record<string, string> = {
    ownerUnlocked: 'stored',
    ownerLocked: 'crop:big',
    member: 'crop:big',
  };
  it.each(READERS)("the reader's own stored thumbnail, cut from their own private photo, as %s", async (actor) => {
    await expect(thumbnail(actor, world.spaceAda.id)).resolves.toBe(OWN_THUMBNAIL[actor]);
  });

  it.each(READERS)("never the reader's own stored thumbnail cut from another's private photo, as %s", async (actor) => {
    await expect(thumbnail(actor, spaceBea.id)).resolves.toBe('crop:seen');
  });

  const CHOSEN: Record<string, string> = { ownerUnlocked: 'crop:secret', ownerLocked: 'crop:big', member: 'crop:big' };
  it.each(READERS)('a face chosen by hand on a private photo, as %s', async (actor) => {
    await world.ctx.database
      .updateTable('shared_space_person')
      .set({ representativeFaceSource: 'manual' })
      .where('id', '=', world.spaceAda.id)
      .execute();
    try {
      await expect(thumbnail(actor, world.spaceAda.id)).resolves.toBe(CHOSEN[actor]);
    } finally {
      await world.ctx.database
        .updateTable('shared_space_person')
        .set({ representativeFaceSource: 'auto' })
        .where('id', '=', world.spaceAda.id)
        .execute();
    }
  });

  it.each([
    ['offline', { isOffline: true }],
    ['in the Locked Folder', { visibility: AssetVisibility.Locked }],
  ] as const)(
    'the picture and representativeFaceId agree when the largest face is %s: both `small`',
    async (_, change) => {
      const big = await world.assetOf('big');
      await world.ctx.database.updateTable('asset').set(change).where('id', '=', big).execute();
      try {
        const { representativeFaceId } = await world.spaces.getSpacePerson(
          world.auths.member,
          world.space.id,
          world.spaceAda.id,
        );
        expect(world.photoOf.get(representativeFaceId!)).toBe('small');
        await expect(thumbnail('member', world.spaceAda.id)).resolves.toBe('crop:small');
      } finally {
        await world.ctx.database
          .updateTable('asset')
          .set({ isOffline: false, visibility: AssetVisibility.Timeline })
          .where('id', '=', big)
          .execute();
      }
    },
  );
});

describe('the Pets tab', () => {
  it('shows only for a pet the reader may see', async () => {
    const { ctx, spaces, auths, space, spaceAda, spaceZoe } = await seed();
    const makePet = (id: string) =>
      ctx.database.updateTable('shared_space_person').set({ type: 'pet' }).where('id', '=', id).execute();
    const hasPets = async () => {
      const [ownerUnlocked, ownerLocked, member] = await Promise.all(
        [auths.ownerUnlocked, auths.ownerLocked, auths.member].map((auth) => spaces.get(auth, space.id)),
      );
      return { ownerUnlocked: ownerUnlocked.hasPets, ownerLocked: ownerLocked.hasPets, member: member.hasPets };
    };

    await makePet(spaceZoe.id);
    await expect(hasPets()).resolves.toEqual({ ownerUnlocked: true, ownerLocked: false, member: false });

    await makePet(spaceAda.id);
    await expect(hasPets()).resolves.toEqual({ ownerUnlocked: true, ownerLocked: true, member: true });
  });
});

describe('Space people on the phones', () => {
  it('names a stand-in face, leaves out a person seen only on private photos, and deletes them on marking', async () => {
    const ctx = new SyncTestContext(database);
    const { user: owner } = await ctx.newSyncAuthUser();
    const { auth: memberAuth, user: member } = await ctx.newSyncAuthUser();
    const world = await seedPeople(ctx, owner, member);
    const types = [SyncRequestType.SharedSpacesV1, SyncRequestType.SharedSpacePeopleV1];
    const people = syncedPeople;
    const deletes = syncedDeletes;

    // Before marking: both people, each with its chosen face.
    const first = await ctx.syncStream(memberAuth, types);
    expect(people(first).map(({ id, representativeFaceId }) => [id, world.photoOf.get(representativeFaceId!)])).toEqual(
      expect.arrayContaining([
        [world.spaceAda.id, 'secret'],
        [world.spaceZoe.id, 'alone'],
      ]),
    );
    await ctx.syncAckAll(memberAuth, first);

    await ctx.get(PrivateModeRepository).markPrivate(world.privateIds);
    const second = await ctx.syncStream(memberAuth, types);
    expect(
      people(second).map(({ id, representativeFaceId }) => [id, world.photoOf.get(representativeFaceId!)]),
    ).toEqual([[world.spaceAda.id, 'big']]);
    expect(deletes(second)).toEqual([world.spaceZoe.id]);

    // A phone set up after marking never gets zoe.
    const fresh = await ctx.syncStream(memberAuth, types, true);
    expect(people(fresh).map(({ id }) => id)).toEqual([world.spaceAda.id]);
  });
});
