/**
Whose names a viewer sees on somebody else's photo that is in a space, a shared album, or both (#917,
specs/2026-11-22-cross-account-identity-joins-design.md §4b).

Runs the real AssetService.get (with and without the space named) and PersonService.getFacesById, the two reads every
client's people strip uses, over every way to reach the photo (a space, a shared album, partner sharing, a space
together with either, none, and a server admin with none), each space role, what the space says about the person (all,
only a name, only a birthday, nothing, hidden there, or no such person), whether the uploader hid the person, and
whether the uploader is in the space with Share person names on or off, left it with either, or never was in it. The expected grid comes from the
truth table below, never from the production helper. Mutation-checked with the album and partner check always true and
always false, and with the Share person names check removed. A second table covers a photo that is in two spaces, and a
third the ways out of a space and back.
*/
import { Kysely } from 'kysely';
import type { AssetResponseDto } from 'src/dtos/asset-response.dto.js';
import type { PersonResponseDto } from 'src/dtos/person.dto.js';
import { AssetVisibility, SharedSpaceRole, SourceType } from 'src/enum.js';
import { GalleryPersonRepository } from 'src/gallery/repositories/gallery-person.repository.js';
import { QueueMaintenanceRepository } from 'src/gallery/repositories/queue-maintenance.repository.js';
import { AccessRepository } from 'src/repositories/access.repository.js';
import { AssetEditRepository } from 'src/repositories/asset-edit.repository.js';
import { AssetRepository } from 'src/repositories/asset.repository.js';
import { ConfigRepository } from 'src/repositories/config.repository.js';
import { DatabaseRepository } from 'src/repositories/database.repository.js';
import { FaceIdentityRepository } from 'src/repositories/face-identity.repository.js';
import { JobRepository } from 'src/repositories/job.repository.js';
import { LoggingRepository } from 'src/repositories/logging.repository.js';
import { PartnerRepository } from 'src/repositories/partner.repository.js';
import { PersonRepository } from 'src/repositories/person.repository.js';
import { SharedSpaceRepository } from 'src/repositories/shared-space.repository.js';
import { SystemMetadataRepository } from 'src/repositories/system-metadata.repository.js';
import { UserRepository } from 'src/repositories/user.repository.js';
import { DB } from 'src/schema/index.js';
import { AssetService } from 'src/services/asset.service.js';
import { PersonService } from 'src/services/person.service.js';
import { SharedSpaceService } from 'src/services/shared-space.service.js';
import { newMediumService } from 'test/medium.factory.js';
import { factory } from 'test/small.factory.js';
import { getKyselyDB } from 'test/utils.js';

const UPLOADER = { name: 'Name the uploader gave', birthDate: '1980-02-03' };
const SPACE = { name: 'Name the space shows', birthDate: '1991-04-05' };

type Outside = 'none' | 'album' | 'partner';
type Actor = { role: SharedSpaceRole | null; outside: Outside; isAdmin?: boolean };
const OUTSIDE: Outside[] = ['none', 'album', 'partner'];
const ACTORS: Actor[] = [
  ...[...Object.values(SharedSpaceRole), null].flatMap((role) => OUTSIDE.map((outside) => ({ role, outside }))),
  { role: null, outside: 'none', isAdmin: true },
];

const PROFILES = ['full', 'name-only', 'birthday-only', 'unnamed', 'hidden-in-space', 'unlisted'] as const;
type Profile = (typeof PROFILES)[number];
/** The uploader's own membership of the space: none, a member with Share person names on or off, or one who left so. */
const UPLOADERS = ['not-a-member', 'shares-names', 'withholds-names', 'left-sharing', 'left-withholding'] as const;
type Uploader = (typeof UPLOADERS)[number];
type Setting = { profile: Profile; hiddenByUploader: boolean; uploader: Uploader };
const SETTINGS: Setting[] = UPLOADERS.flatMap((uploader) =>
  PROFILES.flatMap((profile) => [false, true].map((hiddenByUploader) => ({ profile, hiddenByUploader, uploader }))),
);

type Shown = { name: string; birthDate: string | null };
type Read = 'denied' | 'nobody' | { name: string | null; birthDate: string | null };
type Reads = { detail: Read; detailInSpace: Read; face: Read };

const spaceSays = (profile: Profile): Shown => ({
  name: profile === 'full' || profile === 'name-only' ? SPACE.name : '',
  birthDate: profile === 'full' || profile === 'birthday-only' ? SPACE.birthDate : null,
});

/** The truth table. */
const expected = ({ role, outside }: Actor, { profile, hiddenByUploader, uploader }: Setting): Reads => {
  if (!role) {
    // No space: an album or a partner shows what the uploader set, minus whom the uploader hid (#796). What the
    // uploader shares with a space the viewer is not in changes nothing.
    const read: Read = outside === 'none' ? 'denied' : hiddenByUploader ? 'nobody' : UPLOADER;
    return { detail: read, detailInSpace: 'denied', face: read };
  }

  const space = spaceSays(profile);
  // Hidden in the space means hidden, however else the viewer reaches the photo.
  if (profile === 'hidden-in-space') {
    return { detail: 'nobody', detailInSpace: 'nobody', face: 'nobody' };
  }
  // The uploader's own values come in only through an album or a partner, never for a person they hid, and never when
  // they turned off Share person names in the space, whether or not they are still in it.
  const withholds = uploader === 'withholds-names' || uploader === 'left-withholding';
  const fills = outside !== 'none' && !hiddenByUploader && !withholds;
  const read: Read =
    profile === 'unlisted'
      ? fills
        ? UPLOADER
        : 'nobody'
      : fills
        ? { name: space.name || UPLOADER.name, birthDate: space.birthDate ?? UPLOADER.birthDate }
        : space;
  return {
    detail: read,
    detailInSpace: read,
    // GET /faces drops the faces of a person the uploader hid, whatever the space says; the asset's detail follows the
    // space. That difference predates #917.
    face: hiddenByUploader ? 'nobody' : read,
  };
};

let defaultDatabase: Kysely<DB>;

beforeAll(async () => {
  defaultDatabase = await getKyselyDB();
});

afterAll(async () => {
  await defaultDatabase.destroy();
});

const setup = () => {
  const options = {
    database: defaultDatabase,
    real: [
      AccessRepository,
      AssetEditRepository,
      AssetRepository,
      ConfigRepository,
      DatabaseRepository,
      FaceIdentityRepository,
      GalleryPersonRepository,
      PartnerRepository,
      PersonRepository,
      SharedSpaceRepository,
      SystemMetadataRepository,
    ],
    mock: [JobRepository, LoggingRepository],
  };
  const { sut: assets, ctx } = newMediumService(AssetService, options);
  const { sut: people } = newMediumService(PersonService, options);
  return { assets, people, ctx };
};

const setupSpaces = () => {
  const { sut, ctx } = newMediumService(SharedSpaceService, {
    database: defaultDatabase,
    real: [
      AccessRepository,
      ConfigRepository,
      DatabaseRepository,
      FaceIdentityRepository,
      PersonRepository,
      SharedSpaceRepository,
      SystemMetadataRepository,
      UserRepository,
    ],
    mock: [JobRepository, LoggingRepository, QueueMaintenanceRepository],
  });
  ctx.getMock(JobRepository).queue.mockResolvedValue();
  ctx.getMock(JobRepository).queueAll.mockResolvedValue();
  ctx.getMock(QueueMaintenanceRepository).hasInFlightDedupChain.mockResolvedValue(false);
  return sut;
};

const joinSpace = async (
  ctx: ReturnType<typeof setup>['ctx'],
  spaceId: string,
  userId: string,
  sharePersonMetadata: boolean,
) => {
  await ctx.newSharedSpaceMember({ spaceId, userId, role: SharedSpaceRole.Editor });
  await ctx.get(SharedSpaceRepository).updateMember(spaceId, userId, { sharePersonMetadata });
};

const buildWorld = async (ctx: ReturnType<typeof setup>['ctx'], actor: Actor, setting: Setting) => {
  const { user: uploader } = await ctx.newUser();
  // The space belongs to somebody else. An uploader who is not in it is the report's case.
  const { user: creator } = await ctx.newUser();
  const { user: viewer } = await ctx.newUser({ isAdmin: actor.isAdmin ?? false });
  const { person } = await ctx.newPerson({
    ownerId: uploader.id,
    ...UPLOADER,
    isHidden: setting.hiddenByUploader,
    isFavorite: true,
    color: '#123456',
    thumbnailPath: 'upload/thumbs/private.jpeg',
  });
  const identity = await ctx.get(FaceIdentityRepository).ensurePersonIdentity(person.personGroupId);
  const { asset } = await ctx.newAsset({ ownerId: uploader.id, visibility: AssetVisibility.Timeline });
  await ctx.newExif({ assetId: asset.id, exifImageWidth: 100, exifImageHeight: 100 });
  const { assetFace } = await ctx.newAssetFace({
    assetId: asset.id,
    personGroupId: person.personGroupId,
    sourceType: SourceType.MachineLearning,
  });
  await ctx
    .get(FaceIdentityRepository)
    .linkFace({ assetFaceId: assetFace.id, identityId: identity.id, source: 'owner-person' });

  const { space } = await ctx.newSharedSpace({ createdById: creator.id });
  await ctx.newSharedSpaceMember({ spaceId: space.id, userId: creator.id, role: SharedSpaceRole.Owner });
  // The photo is in the space through a linked album, which alone gives the viewer no album access.
  const { album: linked } = await ctx.newAlbum({ ownerId: creator.id }, [asset.id]);
  await ctx.newSharedSpaceAlbum({ spaceId: space.id, albumId: linked.id, addedById: creator.id });
  if (actor.role) {
    await ctx.newSharedSpaceMember({ spaceId: space.id, userId: viewer.id, role: actor.role });
  }
  if (setting.uploader !== 'not-a-member') {
    const isSharing = setting.uploader === 'shares-names' || setting.uploader === 'left-sharing';
    await joinSpace(ctx, space.id, uploader.id, isSharing);
  }
  if (setting.uploader === 'left-sharing' || setting.uploader === 'left-withholding') {
    await setupSpaces().removeMember(factory.auth({ user: { id: uploader.id } }), space.id, uploader.id);
  }
  if (actor.outside === 'album') {
    await ctx.newAlbumUser({ albumId: linked.id, userId: viewer.id });
  } else if (actor.outside === 'partner') {
    await ctx.newPartner({ sharedById: uploader.id, sharedWithId: viewer.id, inTimeline: true });
  }

  if (setting.profile !== 'unlisted') {
    const { id } = await ctx.database
      .insertInto('shared_space_person')
      .values({
        spaceId: space.id,
        identityId: identity.id,
        representativeFaceId: assetFace.id,
        ...spaceSays(setting.profile === 'hidden-in-space' ? 'full' : setting.profile),
        isHidden: setting.profile === 'hidden-in-space',
        type: 'person',
      })
      .returning('id')
      .executeTakeFirstOrThrow();
    await ctx.database
      .insertInto('shared_space_person_face')
      .values({ personId: id, assetFaceId: assetFace.id })
      .execute();
  }

  return {
    auth: factory.auth({
      user: { id: viewer.id, name: viewer.name, email: viewer.email, isAdmin: actor.isAdmin ?? false },
    }),
    assetId: asset.id,
    spaceId: space.id,
    creatorId: creator.id,
    uploaderId: uploader.id,
    viewerId: viewer.id,
  };
};

const read = async (
  actor: Actor,
  call: () => Promise<(PersonResponseDto | null | undefined)[] | undefined>,
): Promise<Read> => {
  let people;
  try {
    people = await call();
  } catch {
    return 'denied';
  }
  const [person] = people ?? [];
  if (!person) {
    return 'nobody';
  }
  if (actor.role) {
    // Whoever's name it is, a space member never gets the uploader's file path.
    expect(person.thumbnailPath).toBe('');
  }
  return { name: person.name, birthDate: person.birthDate };
};

const readAll = async (
  { assets, people }: Pick<ReturnType<typeof setup>, 'assets' | 'people'>,
  actor: Actor,
  { auth, assetId, spaceId }: Pick<Awaited<ReturnType<typeof buildWorld>>, 'auth' | 'assetId' | 'spaceId'>,
): Promise<Reads> => ({
  detail: await read(actor, async () => ((await assets.get(auth, assetId)) as AssetResponseDto).people),
  detailInSpace: await read(actor, async () => ((await assets.get(auth, assetId, spaceId)) as AssetResponseDto).people),
  face: await read(actor, async () => {
    const faces = await people.getFacesById(auth, { id: assetId });
    return faces.map((face) => face.person);
  }),
});

const label = ({ role, outside, isAdmin }: Actor) =>
  `${isAdmin ? 'admin, ' : ''}space=${role ?? 'none'} outside=${outside}`;

describe('names on a photo in a space and a shared album (#917)', () => {
  const grid: Record<string, Reads> = {};

  describe.each(ACTORS.map((actor) => ({ actor, title: label(actor) })))('$title', ({ actor }) => {
    it.each(SETTINGS)('profile=$profile hiddenByUploader=$hiddenByUploader uploader=$uploader', async (setting) => {
      const { ctx, ...services } = setup();
      const world = await buildWorld(ctx, actor, setting);

      const actual = await readAll(services, actor, world);

      expect(actual).toEqual(expected(actor, setting));
      const { profile, hiddenByUploader, uploader } = setting;
      grid[`${label(actor)} profile=${profile} hiddenByUploader=${hiddenByUploader} uploader=${uploader}`] = actual;
    });
  });

  // Every case above fills the grid, so a filtered run of this file fails here rather than writing a partial snapshot.
  it('matches the recorded grid', () => {
    expect(Object.keys(grid)).toHaveLength(ACTORS.length * SETTINGS.length);
    expect(grid).toMatchSnapshot();
  });
});

/*
The first space has no name for the person and the uploader is not in it, so the uploader's name fills in. A second
space, where the uploader is a member, takes it away only when it also gives this viewer the photo and the uploader
turned off Share person names there. It does so whichever of the two spaces the photo is read in.
*/
describe('names on a photo that is also in a second space (#917)', () => {
  const actor: Actor = { role: SharedSpaceRole.Viewer, outside: 'album' };
  const FILLED: Read = UPLOADER;
  const BLANK: Read = { name: '', birthDate: null };

  it.each([
    { holds: 'direct', viewerIsMember: true, shares: false, shown: BLANK },
    { holds: 'library', viewerIsMember: true, shares: false, shown: BLANK },
    { holds: 'album', viewerIsMember: true, shares: false, shown: BLANK },
    { holds: 'direct', viewerIsMember: true, shares: true, shown: FILLED },
    { holds: 'direct', viewerIsMember: false, shares: false, shown: FILLED },
    { holds: 'nothing', viewerIsMember: true, shares: false, shown: FILLED },
  ])(
    'second space holds=$holds viewerIsMember=$viewerIsMember uploaderShares=$shares',
    async ({ holds, viewerIsMember, shares, shown }) => {
      const { ctx, ...services } = setup();
      const world = await buildWorld(ctx, actor, {
        profile: 'unnamed',
        hiddenByUploader: false,
        uploader: 'not-a-member',
      });
      const { assetId, creatorId, uploaderId, viewerId } = world;

      const { space: second } = await ctx.newSharedSpace({ createdById: creatorId });
      await joinSpace(ctx, second.id, uploaderId, shares);
      if (viewerIsMember) {
        // Off the viewer's timeline, so a read that names no space resolves to the first one.
        await ctx.newSharedSpaceMember({
          spaceId: second.id,
          userId: viewerId,
          role: SharedSpaceRole.Viewer,
          showInTimeline: false,
        });
      }
      switch (holds) {
        case 'direct': {
          await ctx.newSharedSpaceAsset({ spaceId: second.id, assetId, addedById: uploaderId });

          break;
        }
        case 'library': {
          const { library } = await ctx.newLibrary({ ownerId: uploaderId });
          await ctx.database.updateTable('asset').set({ libraryId: library.id }).where('id', '=', assetId).execute();
          await ctx.newSharedSpaceLibrary({ spaceId: second.id, libraryId: library.id, addedById: uploaderId });

          break;
        }
        case 'album': {
          const { album } = await ctx.newAlbum({ ownerId: uploaderId }, [assetId]);
          await ctx.newSharedSpaceAlbum({ spaceId: second.id, albumId: album.id, addedById: uploaderId });

          break;
        }
        // No default
      }

      expect(await readAll(services, actor, world)).toEqual({ detail: shown, detailInSpace: shown, face: shown });
    },
  );
});

/*
The uploader's choice outlives their membership, whoever ended it, and comes back with them. The real SharedSpaceService
ends and begins the membership; the table is read afterwards, so a row is there only for somebody who is not a member.
*/
describe('names after the uploader left the space (#917)', () => {
  const actor: Actor = { role: SharedSpaceRole.Viewer, outside: 'album' };
  const FILLED: Read = UPLOADER;
  const BLANK: Read = { name: '', birthDate: null };
  const WAYS = ['leaves', 'is-removed'] as const;

  const leave = async (sharesNames: boolean, way: (typeof WAYS)[number]) => {
    const { ctx, ...services } = setup();
    const spaces = setupSpaces();
    const world = await buildWorld(ctx, actor, {
      profile: 'unnamed',
      hiddenByUploader: false,
      uploader: sharesNames ? 'shares-names' : 'withholds-names',
    });
    const { spaceId, uploaderId, creatorId } = world;
    const creator = factory.auth({ user: { id: creatorId } });
    const by = way === 'leaves' ? factory.auth({ user: { id: uploaderId } }) : creator;
    await spaces.removeMember(by, spaceId, uploaderId);

    const shown = async () => {
      const { detail } = await readAll(services, actor, world);
      return detail;
    };
    const kept = () =>
      ctx.database.selectFrom('shared_space_withheld_names').select('userId').where('spaceId', '=', spaceId).execute();
    return { ctx, spaces, creator, spaceId, uploaderId, shown, kept };
  };

  it.each(WAYS.flatMap((way) => [true, false].map((sharesNames) => ({ way, sharesNames }))))(
    'uploader $way, sharesNames=$sharesNames, and joins again',
    async ({ way, sharesNames }) => {
      const { ctx, spaces, creator, spaceId, uploaderId, shown, kept } = await leave(sharesNames, way);
      const expectedNames = sharesNames ? FILLED : BLANK;
      expect(await shown()).toEqual(expectedNames);
      expect(await kept()).toEqual(sharesNames ? [] : [{ userId: uploaderId }]);

      await spaces.addMember(creator, spaceId, { userId: uploaderId });

      const member = await ctx.get(SharedSpaceRepository).getMember(spaceId, uploaderId);
      expect(member?.sharePersonMetadata).toBe(sharesNames);
      expect(await shown()).toEqual(expectedNames);
      expect(await kept()).toEqual([]);
    },
  );

  it('follows a new choice after the uploader joined again', async () => {
    const { ctx, spaces, creator, spaceId, uploaderId, shown, kept } = await leave(false, 'leaves');
    await spaces.addMember(creator, spaceId, { userId: uploaderId });
    await ctx.get(SharedSpaceRepository).updateMember(spaceId, uploaderId, { sharePersonMetadata: true });
    await spaces.removeMember(creator, spaceId, uploaderId);

    expect(await shown()).toEqual(FILLED);
    expect(await kept()).toEqual([]);
  });
});
