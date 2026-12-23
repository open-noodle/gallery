/**
Whose names a viewer sees on somebody else's photo that is in a space, a shared album, or both (#917,
specs/2026-11-22-cross-account-identity-joins-design.md §4b).

Runs the real AssetService.get (with and without the space named) and PersonService.getFacesById, the two reads every
client's people strip uses, over every way to reach the photo (a space, a shared album, partner sharing, a space
together with either, none, and a server admin with none), each space role, what the space says about the person (all,
only a name, only a birthday, nothing, hidden there, or no such person), and whether the uploader hid the person. The
expected grid comes from the truth table below, never from the production helper. Mutation-checked once with the
album and partner check always true and once always false.
*/
import { Kysely } from 'kysely';
import type { AssetResponseDto } from 'src/dtos/asset-response.dto.js';
import type { PersonResponseDto } from 'src/dtos/person.dto.js';
import { AssetVisibility, SharedSpaceRole, SourceType } from 'src/enum.js';
import { GalleryPersonRepository } from 'src/gallery/repositories/gallery-person.repository.js';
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
import { DB } from 'src/schema/index.js';
import { AssetService } from 'src/services/asset.service.js';
import { PersonService } from 'src/services/person.service.js';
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
type Setting = { profile: Profile; hiddenByUploader: boolean };
const SETTINGS: Setting[] = PROFILES.flatMap((profile) =>
  [false, true].map((hiddenByUploader) => ({ profile, hiddenByUploader })),
);

type Shown = { name: string; birthDate: string | null };
type Read = 'denied' | 'nobody' | { name: string | null; birthDate: string | null };
type Reads = { detail: Read; detailInSpace: Read; face: Read };

const spaceSays = (profile: Profile): Shown => ({
  name: profile === 'full' || profile === 'name-only' ? SPACE.name : '',
  birthDate: profile === 'full' || profile === 'birthday-only' ? SPACE.birthDate : null,
});

/** The truth table. */
const expected = ({ role, outside }: Actor, { profile, hiddenByUploader }: Setting): Reads => {
  if (!role) {
    // No space: an album or a partner shows what the uploader set, minus whom the uploader hid (#796).
    const read: Read = outside === 'none' ? 'denied' : hiddenByUploader ? 'nobody' : UPLOADER;
    return { detail: read, detailInSpace: 'denied', face: read };
  }

  const space = spaceSays(profile);
  // Hidden in the space means hidden, however else the viewer reaches the photo.
  if (profile === 'hidden-in-space') {
    return { detail: 'nobody', detailInSpace: 'nobody', face: 'nobody' };
  }
  // The uploader's own values come in only through an album or a partner, and never for a person they hid.
  const fills = outside !== 'none' && !hiddenByUploader;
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

const buildWorld = async (ctx: ReturnType<typeof setup>['ctx'], actor: Actor, setting: Setting) => {
  const { user: uploader } = await ctx.newUser();
  // The space belongs to somebody else, and the uploader is not in it: the report's case.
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

const label = ({ role, outside, isAdmin }: Actor) =>
  `${isAdmin ? 'admin, ' : ''}space=${role ?? 'none'} outside=${outside}`;

describe('names on a photo in a space and a shared album (#917)', () => {
  const grid: Record<string, Reads> = {};

  describe.each(ACTORS.map((actor) => ({ actor, title: label(actor) })))('$title', ({ actor }) => {
    it.each(SETTINGS)('profile=$profile hiddenByUploader=$hiddenByUploader', async (setting) => {
      const { assets, people, ctx } = setup();
      const { auth, assetId, spaceId } = await buildWorld(ctx, actor, setting);

      const actual: Reads = {
        detail: await read(actor, async () => ((await assets.get(auth, assetId)) as AssetResponseDto).people),
        detailInSpace: await read(
          actor,
          async () => ((await assets.get(auth, assetId, spaceId)) as AssetResponseDto).people,
        ),
        face: await read(actor, async () => {
          const faces = await people.getFacesById(auth, { id: assetId });
          return faces.map((face) => face.person);
        }),
      };

      expect(actual).toEqual(expected(actor, setting));
      grid[`${label(actor)} profile=${setting.profile} hiddenByUploader=${setting.hiddenByUploader}`] = actual;
    });
  });

  // Every case above fills the grid, so a filtered run of this file fails here rather than writing a partial snapshot.
  it('matches the recorded grid', () => {
    expect(Object.keys(grid)).toHaveLength(ACTORS.length * SETTINGS.length);
    expect(grid).toMatchSnapshot();
  });
});
