/**
Creations: ACTOR × OPERATION matrix, and which photos may end up in one.

No access check in `checkAccess` covers these: every query of CreationService is scoped to the caller. So this file is the
guarantee that nobody reads, answers or changes the creations and rules of somebody else
(specs/2026-12-24-creations-design.md, "Whose photos").

  actors      the owner; a member of the space their photos are in, once for every SharedSpaceRole; a partner they share
              with; a server admin; somebody unrelated
  operations  read creations, read rules, dismiss, save, save with a photo of the owner, turn a rule off, rewrite a rule,
              delete a rule, write a rule about the owner's person, preview a rule about the owner's person

The expected outcome is written out below and imports nothing from the service. After every refused call the owner's rows
are compared with what they were.

Mutation check: dropping `ownerId` from `answer`, `getRules` or `getPerson` in CreationRepository must fail this spec.
*/
import { sql, type Kysely } from 'kysely';
import type { AuthDto } from 'src/dtos/auth.dto.js';
import {
  AssetFileType,
  AssetType,
  AssetVisibility,
  CreationLook,
  CreationMake,
  CreationOften,
  CreationStatus,
  CreationWhen,
  FilmStatus,
  SharedSpaceRole,
} from 'src/enum.js';
import { CreationRepository } from 'src/gallery/repositories/creation.repository.js';
import { FilmRepository } from 'src/gallery/repositories/film.repository.js';
import { MemoryRuleAssetRepository } from 'src/gallery/repositories/memory-rule-asset.repository.js';
import { CreationService } from 'src/gallery/services/creation.service.js';
import type { ThemeSearchPort } from 'src/gallery/services/memory-rules/theme-search.port.js';
import { FIXED_RULES } from 'src/gallery/utils/creations.js';
import { AssetFavoriteRepository } from 'src/repositories/asset-favorite.repository.js';
import { FaceIdentityRepository } from 'src/repositories/face-identity.repository.js';
import { LoggingRepository } from 'src/repositories/logging.repository.js';
import { SharedSpaceRepository } from 'src/repositories/shared-space.repository.js';
import { UserRepository } from 'src/repositories/user.repository.js';
import type { DB } from 'src/schema/index.js';
import { newMediumService } from 'test/medium.factory.js';
import { factory } from 'test/small.factory.js';
import { getKyselyDB } from 'test/utils.js';

let database: Kysely<DB>;
/** What a search for words finds, in place of machine learning. */
let matches: string[] = [];

class TestCreationService extends CreationService {
  protected override createThemeSearch(): ThemeSearchPort {
    return {
      resolveEmbedding: () => Promise.resolve('[1]'),
      searchByEmbedding: () => Promise.resolve(matches.map((id) => ({ id, localDateTime: new Date() }))),
    };
  }
}

const setup = () =>
  newMediumService(TestCreationService, {
    database,
    real: [
      AssetFavoriteRepository,
      CreationRepository,
      FaceIdentityRepository,
      FilmRepository,
      MemoryRuleAssetRepository,
      SharedSpaceRepository,
      UserRepository,
    ],
    mock: [LoggingRepository],
  });
type Context = ReturnType<typeof setup>['ctx'];

const HOUR = 60 * 60 * 1000;
const DAY = 24 * HOUR;
const daysAgo = (days: number, plus = 0) =>
  new Date(Math.floor(Date.now() / DAY) * DAY - days * DAY + 12 * HOUR + plus);

type PhotoOptions = { people?: string[]; hasPreview?: boolean; exif?: object } & Omit<
  NonNullable<Parameters<Context['newAsset']>[0]>,
  'exif'
>;

const newPhoto = async (
  ctx: Context,
  ownerId: string,
  at: Date,
  { people = [], hasPreview = true, exif, ...asset }: PhotoOptions = {},
) => {
  const created = await ctx.newAsset({
    ownerId,
    type: AssetType.Image,
    localDateTime: at,
    fileCreatedAt: at,
    ...asset,
  });
  const assetId = created.asset.id;
  if (hasPreview) {
    await ctx.newAssetFile({ assetId, type: AssetFileType.Preview, path: `/preview/${assetId}.jpg` });
  }
  if (exif) {
    await ctx.newExif({ assetId, ...exif });
  }
  for (const personGroupId of people) {
    await ctx.newAssetFace({ assetId, personGroupId });
  }
  return assetId;
};

const recipe = {
  name: 'About Ada',
  when: CreationWhen.Person,
  make: CreationMake.Collage,
  look: CreationLook.None,
  often: CreationOften.Week,
};

const newOwner = async (ctx: Context, sut: CreationService) => {
  const { user } = await ctx.newUser();
  const auth = factory.auth({ user });
  const { person } = await ctx.newPerson({ ownerId: user.id, name: 'Ada' });
  const personId = person.personGroupId;
  const photos = await Array.fromAsync([1, 2, 3, 4], (index) =>
    newPhoto(ctx, user.id, daysAgo(index), { people: [personId] }),
  );
  const rule = await sut.createRule(auth, { ...recipe, personId });
  const repository = ctx.get(CreationRepository);
  const { when, make, look } = recipe;
  await repository.create({ ownerId: user.id, ruleId: rule.id, when, make, look }, photos);
  const [creation] = await sut.getAll(auth);
  return { auth, personId, photos, rule, creation };
};
type Owner = Awaited<ReturnType<typeof newOwner>>;

const snapshot = async (ownerId: string) => ({
  creations: await database.selectFrom('creation').selectAll().where('ownerId', '=', ownerId).orderBy('id').execute(),
  rules: await database.selectFrom('creation_rule').selectAll().where('ownerId', '=', ownerId).orderBy('id').execute(),
});

const setupPhotos = async () => {
  const { ctx, sut } = setup();
  const { user } = await ctx.newUser();
  const auth = factory.auth({ user });
  const { person } = await ctx.newPerson({ ownerId: user.id, name: 'Ada' });
  const plain = await Array.fromAsync([6, 5, 4], (index) =>
    newPhoto(ctx, user.id, daysAgo(index), { people: [person.personGroupId] }),
  );
  return { ctx, sut, auth, personId: person.personGroupId, plain };
};

const setupOwner = async () => {
  const { ctx, sut } = setup();
  const { user } = await ctx.newUser();
  return { ctx, sut, auth: factory.auth({ user }), userId: user.id };
};

const found = async (sut: CreationService, auth: AuthDto, dto: Parameters<CreationService['preview']>[1]) => {
  const { photos, place } = await sut.preview(auth, dto);
  return { ids: photos.map(({ id }) => id), place };
};

beforeAll(async () => {
  database = await getKyselyDB();
});

describe('whose creations', () => {
  const ROLES = Object.values(SharedSpaceRole);
  const STRANGERS = [...ROLES.map((role) => `space ${role}`), 'partner', 'server admin', 'unrelated user'];

  const newActor = async (ctx: Context, name: string, owner: Owner): Promise<AuthDto> => {
    if (name === 'owner') {
      return owner.auth;
    }
    const { user } = await ctx.newUser({ isAdmin: name === 'server admin' });
    const ownerId = owner.auth.user.id;
    if (name === 'partner') {
      await ctx.newPartner({ sharedById: ownerId, sharedWithId: user.id, inTimeline: true });
    }
    const role = ROLES.find((role) => name === `space ${role}`);
    if (role) {
      const { space } = await ctx.newSharedSpace({ createdById: ownerId });
      await ctx.newSharedSpaceMember({ spaceId: space.id, userId: ownerId, role: SharedSpaceRole.Owner });
      await ctx.newSharedSpaceMember({ spaceId: space.id, userId: user.id, role });
      for (const assetId of owner.photos) {
        await ctx.newSharedSpaceAsset({ spaceId: space.id, assetId });
      }
    }
    return factory.auth({ user: { id: user.id, isAdmin: user.isAdmin } });
  };

  const OPERATIONS: Record<string, (sut: CreationService, actor: AuthDto, owner: Owner) => Promise<unknown>> = {
    'read creations': async (sut, actor, { creation }) => {
      const listed = await sut.getAll(actor);
      return listed.some(({ id }) => id === creation.id) || Promise.reject(new Error('not listed'));
    },
    'read rules': async (sut, actor, { rule }) => {
      const listed = await sut.getRules(actor);
      return listed.some(({ id }) => id === rule.id) || Promise.reject(new Error('not listed'));
    },
    dismiss: (sut, actor, { creation }) => sut.update(actor, creation.id, { status: CreationStatus.Dismissed }),
    save: (sut, actor, { creation }) => sut.update(actor, creation.id, { status: CreationStatus.Saved }),
    "save with the owner's photo": (sut, actor, { creation, photos }) =>
      sut.update(actor, creation.id, { status: CreationStatus.Saved, assetId: photos[0] }),
    'turn a rule off': (sut, actor, { rule }) => sut.updateRule(actor, rule.id, { isEnabled: false }),
    'rewrite a rule': (sut, actor, { rule }) => sut.updateRule(actor, rule.id, { name: 'Mine now' }),
    'delete a rule': (sut, actor, { rule }) => sut.deleteRule(actor, rule.id),
    "write a rule about the owner's person": (sut, actor, { personId }) =>
      sut.createRule(actor, { ...recipe, personId }),
    "preview a rule about the owner's person": async (sut, actor, { personId }) => {
      const { photos } = await sut.preview(actor, { ...recipe, personId });
      return photos.length > 0 || Promise.reject(new Error('no photos'));
    },
  };

  const cases = ['owner', ...STRANGERS].flatMap((actor) =>
    Object.keys(OPERATIONS).map((operation) => [actor, operation, actor === 'owner'] as const),
  );

  it.each(cases)('%s: %s: %s', async (name, operation, isAllowed) => {
    const { ctx, sut } = setup();
    const owner = await newOwner(ctx, sut);
    const actor = await newActor(ctx, name, owner);
    const before = await snapshot(owner.auth.user.id);

    const outcome = await OPERATIONS[operation](sut, actor, owner)
      .then(() => true)
      .catch(() => false);

    expect(outcome).toBe(isAllowed);
    if (!isAllowed) {
      await expect(snapshot(owner.auth.user.id)).resolves.toEqual(before);
    }
  });
});

describe('which photos', () => {
  // Each of these is about the same person, taken in the last days; only the plain ones may be shown.
  const KEPT_OUT = [
    'archived',
    'locked',
    'hidden',
    'in the trash',
    'without a preview',
    'a video',
    'of somebody else',
    'with a hidden person',
    'in a space kept off the timeline',
    'a saved creation',
  ];

  const add = async (ctx: Context, userId: string, personId: string, what: string) => {
    const at = daysAgo(3, KEPT_OUT.indexOf(what) * HOUR);
    const people = [personId];
    switch (what) {
      case 'archived': {
        return newPhoto(ctx, userId, at, { people, visibility: AssetVisibility.Archive });
      }
      case 'locked': {
        return newPhoto(ctx, userId, at, { people, visibility: AssetVisibility.Locked });
      }
      case 'hidden': {
        return newPhoto(ctx, userId, at, { people, visibility: AssetVisibility.Hidden });
      }
      case 'in the trash': {
        return newPhoto(ctx, userId, at, { people, deletedAt: new Date() });
      }
      case 'without a preview': {
        return newPhoto(ctx, userId, at, { people, hasPreview: false });
      }
      case 'a video': {
        return newPhoto(ctx, userId, at, { people, type: AssetType.Video });
      }
      case 'of somebody else': {
        const { user } = await ctx.newUser();
        await ctx.newPartner({ sharedById: user.id, sharedWithId: userId, inTimeline: true });
        return newPhoto(ctx, user.id, at, { people });
      }
      case 'with a hidden person': {
        const { person } = await ctx.newPerson({ ownerId: userId, name: 'Hidden', isHidden: true });
        return newPhoto(ctx, userId, at, { people: [personId, person.personGroupId] });
      }
      case 'in a space kept off the timeline': {
        const assetId = await newPhoto(ctx, userId, at, { people });
        const { space } = await ctx.newSharedSpace({ createdById: userId });
        const role = SharedSpaceRole.Owner;
        await ctx.newSharedSpaceMember({ spaceId: space.id, userId, role, showInTimeline: false });
        await ctx.newSharedSpaceAsset({ spaceId: space.id, assetId });
        return assetId;
      }
      default: {
        const assetId = await newPhoto(ctx, userId, at, { people });
        const { when, make, look } = recipe;
        const saved = { ownerId: userId, when, make, look, status: CreationStatus.Saved, savedAssetId: assetId };
        await ctx.get(CreationRepository).create(saved, [assetId]);
        return assetId;
      }
    }
  };

  it.each(KEPT_OUT)('leaves out one that is %s, when it is made and when it is read', async (what) => {
    const { ctx, sut, auth, personId, plain } = await setupPhotos();
    const other = await add(ctx, auth.user.id, personId, what);

    const preview = await sut.preview(auth, { ...recipe, personId });
    expect(preview.photos.map(({ id }) => id)).toEqual(plain);

    // It was fine the night the creation was made, and is not anymore.
    const { when, make, look } = recipe;
    await ctx.get(CreationRepository).create({ ownerId: auth.user.id, when, make, look }, [other, ...plain]);
    const [creation] = await sut.getAll(auth);
    expect(creation.photos.map(({ id }) => id)).toEqual(plain);
  });

  // What a film may show is the same, but for the videos.
  it.each(KEPT_OUT.filter((what) => what !== 'a video'))('leaves one that is %s out of a film too', async (what) => {
    const { ctx, sut, auth, personId } = await setupPhotos();
    const userId = auth.user.id;
    const plain = await Array.fromAsync([16, 15, 14, 13, 12, 11, 10], (index) =>
      newPhoto(ctx, userId, daysAgo(index), { people: [personId] }),
    );
    const other = await add(ctx, userId, personId, what);
    const { when, look } = recipe;
    const make = CreationMake.Film;
    const { photos } = await sut.preview(auth, { when, make, look, personId });
    expect(photos).toHaveLength(plain.length + 3);
    expect(photos.map(({ id }) => id)).not.toContain(other);

    await ctx
      .get(CreationRepository)
      .create({ ownerId: userId, when, make, look }, [other, ...plain, photos.at(-1)!.id]);
    const [creation] = await sut.getAll(auth);
    expect(creation.photos.map(({ id }) => id)).toEqual([...plain, photos.at(-1)!.id]);
  });

  it('shows videos in a film, but never a film', async () => {
    const { ctx, sut, auth, personId } = await setupPhotos();
    const people = [personId];
    const plain = await Array.fromAsync([14, 13, 12, 11], (index) =>
      newPhoto(ctx, auth.user.id, daysAgo(index), { people }),
    );
    const video = await newPhoto(ctx, auth.user.id, daysAgo(2), { people, type: AssetType.Video, duration: 9500 });
    const film = await newPhoto(ctx, auth.user.id, daysAgo(1), { people, type: AssetType.Video, duration: 60_000 });
    const { id } = await ctx.database
      .insertInto('film')
      .values({ ownerId: auth.user.id, status: FilmStatus.Ready, assetId: film })
      .returning('id')
      .executeTakeFirstOrThrow();
    const dto = { ...recipe, make: CreationMake.Film, personId };
    const { photos } = await sut.preview(auth, dto);
    expect(photos.slice(0, 4).map(({ id }) => id)).toEqual(plain);
    expect(photos).toHaveLength(8);
    expect(photos.at(-1)).toMatchObject({ id: video, duration: 9500 });

    // It is known as one for as long as it is there, not only while the list shows it.
    await ctx.database
      .updateTable('film')
      .set({ createdAt: daysAgo(30) })
      .where('id', '=', id)
      .execute();
    const films = ctx.get(FilmRepository);
    await expect(films.deleteBefore(auth.user.id, daysAgo(7))).resolves.toEqual([]);
    await expect(films.getAll(auth.user.id, daysAgo(7))).resolves.toEqual([]);
    const later = await sut.preview(auth, dto);
    expect(later.photos.map(({ id }) => id)).not.toContain(film);
  });

  it('finds words only among the photos of the owner', async () => {
    const { ctx, sut, auth, personId, plain } = await setupPhotos();
    const theirs = await add(ctx, auth.user.id, personId, 'of somebody else');
    matches = [theirs, plain[2], plain[0]];
    const words = { when: CreationWhen.Words, words: 'snow', make: CreationMake.Styled, look: CreationLook.Golden };
    const { photos } = await sut.preview(auth, words);
    expect(photos.map(({ id }) => id)).toEqual([plain[2]]);
  });
});

describe('what the rules find', () => {
  const porto = { country: 'Portugal', city: 'Porto', latitude: 41.15, longitude: -8.61 };
  const lisbon = { country: 'Portugal', city: 'Lisbon', latitude: 38.72, longitude: -9.14 };
  const look = CreationLook.None;

  it('a trip that is over, seen from home', async () => {
    const { ctx, sut, auth, userId } = await setupOwner();
    for (let index = 0; index < 10; index++) {
      // Home is where the photos of the months before are from; the preview looks at a whole year.
      await newPhoto(ctx, userId, daysAgo(400 + index), { exif: porto });
    }
    const trip: string[] = [];
    for (let index = 0; index < 8; index++) {
      trip.push(await newPhoto(ctx, userId, daysAgo(12 - Math.floor(index / 2), index * HOUR), { exif: lisbon }));
    }
    const { ids, place } = await found(sut, auth, { when: CreationWhen.Trip, make: CreationMake.Collage, look });
    expect(place).toBe('Lisbon');
    expect(ids).toHaveLength(5);
    expect(ids).toEqual(trip.filter((id) => ids.includes(id)));
  });

  it('a film of a trip, and of a city over the years', async () => {
    const { ctx, sut, auth, userId } = await setupOwner();
    for (let index = 0; index < 10; index++) {
      await newPhoto(ctx, userId, daysAgo(400 + index), { exif: porto });
    }
    const film = { make: CreationMake.Film, look };
    const trip = await Array.fromAsync(Array.from({ length: 9 }).keys(), (index) => {
      const type = index === 4 ? AssetType.Video : AssetType.Image;
      return newPhoto(ctx, userId, daysAgo(12 - Math.floor(index / 3), index * HOUR), { exif: lisbon, type });
    });
    await expect(found(sut, auth, { ...film, when: CreationWhen.Trip })).resolves.toEqual({
      ids: trip,
      place: 'Lisbon',
    });
    const before = await newPhoto(ctx, userId, daysAgo(1500), { exif: lisbon });
    await expect(found(sut, auth, { ...film, when: CreationWhen.Place })).resolves.toEqual({
      ids: [before, ...trip],
      place: 'Lisbon',
    });
  });

  it('the same spot, years apart', async () => {
    const { ctx, sut, auth, userId } = await setupOwner();
    const nearby = { ...lisbon, latitude: lisbon.latitude + 0.001 };
    const elsewhere = { ...lisbon, latitude: lisbon.latitude + 0.02 };
    await newPhoto(ctx, userId, daysAgo(3000), { exif: elsewhere });
    const then = await newPhoto(ctx, userId, daysAgo(2000), { exif: nearby });
    await newPhoto(ctx, userId, daysAgo(100), { exif: lisbon });
    const now = await newPhoto(ctx, userId, daysAgo(5), { exif: lisbon });
    await expect(found(sut, auth, { when: CreationWhen.Place, make: CreationMake.ThenAndNow, look })).resolves.toEqual({
      ids: [then, now],
      place: 'Lisbon',
    });
  });

  it('a person, then and now', async () => {
    const { ctx, sut, auth, userId } = await setupOwner();
    const { person } = await ctx.newPerson({ ownerId: userId, name: 'Ada' });
    const personId = person.personGroupId;
    const then = await newPhoto(ctx, userId, daysAgo(4000), { people: [personId] });
    await newPhoto(ctx, userId, daysAgo(4100));
    await newPhoto(ctx, userId, daysAgo(50), { people: [personId] });
    const now = await newPhoto(ctx, userId, daysAgo(2), { people: [personId] });
    const dto = { when: CreationWhen.Person, personId, make: CreationMake.ThenAndNow, look };
    await expect(found(sut, auth, dto)).resolves.toMatchObject({ ids: [then, now] });
  });

  it('a pet, a favorite and a burst', async () => {
    const { ctx, sut, auth, userId } = await setupOwner();
    const { person } = await ctx.newPerson({ ownerId: userId, name: 'Rex', type: 'pet' });
    const pet = await newPhoto(ctx, userId, daysAgo(9), { people: [person.personGroupId] });
    const favorite = await newPhoto(ctx, userId, daysAgo(8));
    await ctx.get(AssetFavoriteRepository).addAll(userId, [favorite]);
    const burst: string[] = [];
    const exif = { make: 'Apple', model: 'iPhone 17' };
    for (let index = 0; index < 7; index++) {
      burst.push(await newPhoto(ctx, userId, daysAgo(7, index * 1000), { exif }));
      // Saved together, longer than the burst, but taken by no camera.
      await newPhoto(ctx, userId, daysAgo(6, index * 2000));
      await newPhoto(ctx, userId, daysAgo(6, index * 2000 + 1000), { exif: { make: null, model: null } });
    }
    const make = CreationMake.Styled;
    await expect(found(sut, auth, { when: CreationWhen.Pet, make, look })).resolves.toMatchObject({ ids: [pet] });
    await expect(found(sut, auth, { when: CreationWhen.Favorite, make, look })).resolves.toMatchObject({
      ids: [favorite],
    });
    await expect(found(sut, auth, { when: CreationWhen.Burst, make: CreationMake.Strip, look })).resolves.toMatchObject(
      { ids: [burst[0], burst[2], burst[4], burst[6]] },
    );
    const flipbook = { when: CreationWhen.Burst, make: CreationMake.Flipbook, look };
    await expect(found(sut, auth, flipbook)).resolves.toMatchObject({ ids: burst });
  });

  it('something new every time, one a day, until it is answered or turned off', async () => {
    const { ctx, sut, auth, userId } = await setupOwner();
    const older = await newPhoto(ctx, userId, daysAgo(3));
    const newer = await newPhoto(ctx, userId, daysAgo(2));
    await ctx.get(AssetFavoriteRepository).addAll(userId, [older, newer]);
    const daily = { name: 'Favorites', when: CreationWhen.Favorite, make: CreationMake.Styled, look };
    const rule = await sut.createRule(auth, { ...daily, often: CreationOften.Day });
    const shown = async () => {
      const creations = await sut.getAll(auth);
      return creations.map(({ photos }) => photos[0].id);
    };
    const aDayPasses = () =>
      database
        .updateTable('creation')
        .set({ createdAt: sql`"createdAt" - interval '1 day'` })
        .where('ownerId', '=', userId)
        .execute();

    await sut.handleGenerate();
    await sut.handleGenerate();
    await expect(shown()).resolves.toEqual([newer]);
    await expect(sut.getRules(auth)).resolves.toHaveLength(Object.keys(FIXED_RULES).length + 1);

    await aDayPasses();
    await sut.handleGenerate();
    await expect(shown()).resolves.toEqual([older, newer]);

    const [first] = await sut.getAll(auth);
    await sut.update(auth, first.id, { status: CreationStatus.Dismissed });
    await expect(shown()).resolves.toEqual([newer]);
    await expect(sut.update(auth, first.id, { status: CreationStatus.Saved })).rejects.toThrow();

    await sut.updateRule(auth, rule.id, { isEnabled: false });
    await expect(shown()).resolves.toEqual([]);
    await sut.updateRule(auth, rule.id, { isEnabled: true });
    await expect(shown()).resolves.toEqual([newer]);
    await sut.deleteRule(auth, rule.id);
    await expect(shown()).resolves.toEqual([]);
  });
});
