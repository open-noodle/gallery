/**
"Unidentified people" (`hasUnidentifiedPeople`, specs/2026-12-26-unidentified-people-filter-design.md): the photos and
videos with at least one visible face the viewer has no name for, on every surface with the filter panel.

One world: an owner with one photo per case below, all in a space except `outside`, and viewers who reach them in
different ways, and a second owner with the same photos (minus `outside`) in an album linked to a space. PHOTOS is the truth table, written from the design's rules, not from the SQL. Every service runs for real.

Mutation-checked: dropping any one of the predicate's conditions (hidden, pet, deleted, invisible, the names of a space,
the nickname, the viewer's own person, the owner's hide, ungrouped faces of others, a space off the timeline, the
spaces of an album) fails at least one row.
*/
import { BadRequestException } from '@nestjs/common';
import { Kysely, sql } from 'kysely';
import { AlbumUserRole, AssetType, AssetVisibility, SharedLinkType, TimeBucketSize } from 'src/enum.js';
import { FilterSuggestionRepository } from 'src/gallery/repositories/filter-suggestion.repository.js';
import { GalleryAssetRepository } from 'src/gallery/repositories/gallery-asset.repository.js';
import { GalleryPersonRepository } from 'src/gallery/repositories/gallery-person.repository.js';
import { SmartFacetRepository } from 'src/gallery/repositories/smart-facet.repository.js';
import { GallerySearchService } from 'src/gallery/services/gallery-search.service.js';
import { AccessRepository } from 'src/repositories/access.repository.js';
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
import { SearchRepository } from 'src/repositories/search.repository.js';
import { SharedSpaceRepository } from 'src/repositories/shared-space.repository.js';
import { SystemMetadataRepository } from 'src/repositories/system-metadata.repository.js';
import { UserRepository } from 'src/repositories/user.repository.js';
import { DB } from 'src/schema/index.js';
import { BaseService } from 'src/services/base.service.js';
import { SearchService } from 'src/services/search.service.js';
import { SharedSpaceService } from 'src/services/shared-space.service.js';
import { TimelineService } from 'src/services/timeline.service.js';
import { newMediumService } from 'test/medium.factory.js';
import { factory } from 'test/small.factory.js';
import { getKyselyDB } from 'test/utils.js';

const embedding = `[${Array.from({ length: 512 }, () => '0.01').join(',')}]`;

type FaceCase = {
  /** The owner's person; left out for a face of no person. */
  person?: { name?: string; isHidden?: boolean; type?: 'pet' };
  /** The space's person for the same identity; left out when the space has none. */
  space?: { name?: string; isHidden?: boolean; type?: 'pet' };
  /** What `member` made of that identity. */
  member?: { nickname?: string; person?: { name?: string; isHidden?: boolean } };
  isPetFace?: boolean;
  isVisible?: boolean;
  deleted?: boolean;
};

type PhotoCase = {
  faces: FaceCase[];
  type?: AssetType;
  outside?: boolean;
  /** Whether it is listed for the owner, for a member with nicknames and people of their own, for any other member. */
  owner: boolean;
  member: boolean;
  plainMember: boolean;
};

const ANN: FaceCase = { person: { name: 'Ann' }, space: { name: 'Ann' } };
const UNNAMED: FaceCase = { person: {}, space: {} };
const nobody = { owner: false, member: false, plainMember: false };
const everybody = { owner: true, member: true, plainMember: true };
const onlyOwner = { owner: true, member: false, plainMember: false };

const PHOTOS: Record<string, PhotoCase> = {
  noFace: { faces: [], ...nobody },
  named: { faces: [ANN], ...nobody },
  unnamed: { faces: [UNNAMED], ...everybody },
  blankName: { faces: [{ person: { name: '  ' }, space: { name: ' ' } }], ...everybody },
  // Only the owner is shown a face of no person.
  ungrouped: { faces: [{}], ...onlyOwner },
  namedAndUnnamed: { faces: [ANN, UNNAMED], ...everybody },
  namedAndUngrouped: { faces: [ANN, {}], ...onlyOwner },
  hidden: { faces: [{ person: { isHidden: true }, space: { isHidden: true } }], ...nobody },
  hiddenByOwner: { faces: [{ person: { isHidden: true }, space: {} }], ...nobody },
  hiddenInSpace: { faces: [{ person: {}, space: { isHidden: true } }], ...onlyOwner },
  hiddenAndUnnamed: { faces: [{ person: { isHidden: true }, space: { isHidden: true } }, UNNAMED], ...everybody },
  pet: { faces: [{ person: { type: 'pet' }, space: { type: 'pet' } }], ...nobody },
  // The owner said it is a pet; the space still takes it for a person.
  petOfOwnerOnly: { faces: [{ person: { type: 'pet' }, space: {} }], owner: false, member: true, plainMember: true },
  ungroupedPet: { faces: [{ isPetFace: true }], ...nobody },
  deletedFace: { faces: [{ ...UNNAMED, deleted: true }, { deleted: true }], ...nobody },
  invisibleFace: { faces: [{ ...UNNAMED, isVisible: false }, { isVisible: false }], ...nobody },
  videoUnnamed: { type: AssetType.Video, faces: [UNNAMED], ...everybody },
  videoUngrouped: { type: AssetType.Video, faces: [{}], ...onlyOwner },
  // A name the viewer sees anywhere is a name.
  namedInSpace: { faces: [{ person: {}, space: { name: 'Bea' } }], ...nobody },
  namedByOwnerOnly: { faces: [{ person: { name: 'Cy' }, space: {} }], owner: false, member: true, plainMember: true },
  nicknamed: {
    faces: [{ ...UNNAMED, member: { nickname: 'Dee' } }],
    owner: true,
    member: false,
    plainMember: true,
  },
  namedByMember: {
    faces: [{ ...UNNAMED, member: { person: { name: 'Eve' } } }],
    owner: true,
    member: false,
    plainMember: true,
  },
  hiddenByMember: {
    faces: [{ ...UNNAMED, member: { person: { isHidden: true } } }],
    owner: true,
    member: false,
    plainMember: true,
  },
  outside: { faces: [UNNAMED], outside: true, ...onlyOwner },
};

const listed = (viewer: 'owner' | 'member' | 'plainMember', { spaceOnly = false } = {}) =>
  Object.entries(PHOTOS)
    .filter(([, photo]) => photo[viewer] && !(spaceOnly && photo.outside))
    .map(([label]) => label)
    .toSorted();

let db: Kysely<DB>;

const seed = async () => {
  const { ctx } = newMediumService(BaseService, {
    database: db,
    real: [
      AccessRepository,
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
      SearchRepository,
      SharedSpaceRepository,
      SmartFacetRepository,
      SystemMetadataRepository,
      UserRepository,
    ],
    mock: [EventRepository, JobRepository, LoggingRepository],
  });
  const newUser = async (isAdmin = false) => {
    const { user } = await ctx.newUser({ isAdmin });
    return user.id;
  };
  const users = {
    owner: await newUser(),
    member: await newUser(),
    plainMember: await newUser(),
    /** A member who took the space off their timeline. */
    quietMember: await newUser(),
    partner: await newUser(),
    albumViewer: await newUser(),
    /** Their album is linked to a space of its own; no photo is in that space any other way. */
    albumOwner: await newUser(),
    albumMember: await newUser(),
    /** A member who took the album's space off their timeline. */
    quietAlbumMember: await newUser(),
    admin: await newUser(true),
  };
  const { space } = await ctx.newSharedSpace({ createdById: users.owner });
  await ctx.newSharedSpaceMember({ spaceId: space.id, userId: users.owner, role: 'owner' });
  await ctx.newSharedSpaceMember({ spaceId: space.id, userId: users.member, role: 'editor' });
  await ctx.newSharedSpaceMember({ spaceId: space.id, userId: users.plainMember, role: 'viewer' });
  await ctx.newSharedSpaceMember({
    spaceId: space.id,
    userId: users.quietMember,
    role: 'viewer',
    showInTimeline: false,
  });
  const { space: albumSpace } = await ctx.newSharedSpace({ createdById: users.albumOwner });
  await ctx.newSharedSpaceMember({ spaceId: albumSpace.id, userId: users.albumOwner, role: 'owner' });
  await ctx.newSharedSpaceMember({ spaceId: albumSpace.id, userId: users.albumMember, role: 'viewer' });
  await ctx.newSharedSpaceMember({
    spaceId: albumSpace.id,
    userId: users.quietAlbumMember,
    role: 'viewer',
    showInTimeline: false,
  });
  await ctx.newPartner({ sharedById: users.owner, sharedWithId: users.partner, inTimeline: true });

  const labels = new Map<string, string>();
  const people: Record<string, string> = {};
  const faceIdentity = ctx.get(FaceIdentityRepository);

  const newPhoto = async (
    label: string,
    ownerId: string,
    index: number,
    photo: Pick<PhotoCase, 'faces' | 'type'>,
    spaceId = space.id,
  ) => {
    // Two photos a month, so the timeline has several pages.
    const taken = new Date(Date.UTC(2024, Math.floor(index / 2), 10 + index));
    const { asset } = await ctx.newAsset({
      ownerId,
      type: photo.type ?? AssetType.Image,
      visibility: AssetVisibility.Timeline,
      fileCreatedAt: taken,
      localDateTime: taken,
    });
    labels.set(asset.id, label);
    await ctx.newExif({ assetId: asset.id, country: `country-${label}`, latitude: 10, longitude: 10 });
    await ctx.database.insertInto('smart_search').values({ assetId: asset.id, embedding }).execute();

    for (const [faceIndex, face] of photo.faces.entries()) {
      let personGroupId: string | undefined;
      let identityId: string | undefined;
      if (face.person) {
        const { person } = await ctx.newPerson({ ownerId, name: '', ...face.person });
        personGroupId = person.personGroupId;
        if (ownerId === users.owner) {
          people[`${label}-${faceIndex}`] = personGroupId;
        }
        const identity = await faceIdentity.ensurePersonIdentity(personGroupId);
        identityId = identity.id;
      }
      const { assetFace } = await ctx.newAssetFace({
        assetId: asset.id,
        personGroupId,
        isVisible: face.isVisible ?? true,
        deletedAt: face.deleted ? new Date() : null,
      });
      if (face.isPetFace) {
        await ctx.database.insertInto('pet_search').values({ faceId: assetFace.id, embedding }).execute();
      }
      if (!identityId) {
        continue;
      }
      await faceIdentity.linkFace({ assetFaceId: assetFace.id, identityId, source: 'owner-person' });
      if (face.space) {
        const spacePerson = await ctx.database
          .insertInto('shared_space_person')
          .values({ spaceId, identityId, name: '', type: 'person', ...face.space })
          .returning('id')
          .executeTakeFirstOrThrow();
        await ctx.database
          .insertInto('shared_space_person_face')
          .values({ personId: spacePerson.id, assetFaceId: assetFace.id })
          .execute();
        if (face.member?.nickname) {
          await ctx.database
            .insertInto('shared_space_person_alias')
            .values({ personId: spacePerson.id, userId: users.member, alias: face.member.nickname })
            .execute();
        }
      }
      if (face.member?.person) {
        await ctx.newPerson({ ownerId: users.member, name: '', ...face.member.person, identityId });
      }
    }
    return asset.id;
  };

  const ownerPhotoIds: string[] = [];
  for (const [index, [label, photo]] of Object.entries(PHOTOS).entries()) {
    const assetId = await newPhoto(label, users.owner, index, photo);
    ownerPhotoIds.push(assetId);
    if (!photo.outside) {
      await ctx.newSharedSpaceAsset({ spaceId: space.id, assetId });
    }
  }
  // Every other viewer has one photo of their own, with one unnamed person only they can see.
  const own: Record<string, string> = {};
  const { owner: _, ...others } = users;
  for (const [index, [name, id]] of Object.entries(others).entries()) {
    // The space names that person of the quiet members, who do not see its names outside the space or its album.
    const space = name.startsWith('quiet') ? { name: 'Fay' } : undefined;
    const spaceId = name === 'quietAlbumMember' ? albumSpace.id : undefined;
    own[name] = await newPhoto(`${name}Own`, id, index, { faces: [{ person: {}, space }] }, spaceId);
  }
  const { album } = await ctx.newAlbum({ ownerId: users.owner }, ownerPhotoIds);
  await ctx.newAlbumUser({ albumId: album.id, userId: users.albumViewer, role: AlbumUserRole.Viewer });

  const spaceAlbumPhotoIds = [own.quietAlbumMember];
  for (const [index, [label, photo]] of Object.entries(PHOTOS).entries()) {
    if (!photo.outside) {
      spaceAlbumPhotoIds.push(await newPhoto(label, users.albumOwner, index, photo, albumSpace.id));
    }
  }
  const { album: spaceAlbum } = await ctx.newAlbum({ ownerId: users.albumOwner }, spaceAlbumPhotoIds);
  await ctx.newSharedSpaceAlbum({ spaceId: albumSpace.id, albumId: spaceAlbum.id, addedById: users.albumOwner });
  // These two are shared the album itself: `albumViewer` is in no space, `plainMember` only in the other one.
  await ctx.newAlbumUser({ albumId: spaceAlbum.id, userId: users.albumViewer, role: AlbumUserRole.Viewer });
  await ctx.newAlbumUser({ albumId: spaceAlbum.id, userId: users.plainMember, role: AlbumUserRole.Viewer });

  await sql`analyze`.execute(db);
  return {
    ctx,
    users,
    own,
    people,
    labels,
    spaceId: space.id,
    albumId: album.id,
    spaceAlbumId: spaceAlbum.id,
    spaceAlbumSize: spaceAlbumPhotoIds.length,
  };
};

let world: Awaited<ReturnType<typeof seed>>;
type User = keyof Awaited<ReturnType<typeof seed>>['users'];
type Auth = ReturnType<typeof factory.auth>;
type Scope = { spaceId?: string; withSharedSpaces?: boolean; albumId?: string };
type Filter = { hasUnidentifiedPeople?: boolean; personIds?: string[]; country?: string };

const authOf = (name: User) => factory.auth({ user: { id: world.users[name], isAdmin: name === 'admin' } });
const toLabels = (ids: string[]) => ids.map((id) => world.labels.get(id) ?? `unknown:${id}`).toSorted();
const fromCountries = (countries: string[]) => countries.map((value) => value.replace(/^country-/, '')).toSorted();

const timeline = async (auth: Auth, scope: Scope, filter: Filter) => {
  const sut = world.ctx.getService(TimelineService);
  const personal = scope.spaceId || scope.albumId ? {} : { userId: auth.user.id, withPartners: true };
  const dto = {
    ...personal,
    visibility: AssetVisibility.Timeline,
    bucketSize: TimeBucketSize.Month,
    ...scope,
    ...filter,
  };
  const found: string[] = [];
  const buckets = await sut.getTimeBuckets(auth, dto);
  for (const { timeBucket, count } of buckets) {
    const { id } = JSON.parse(await sut.getTimeBucket(auth, { ...dto, timeBucket })) as { id: string[] };
    // Paging relies on it: a page holds exactly what its bucket announced.
    expect(id).toHaveLength(count);
    found.push(...id);
  }
  // The Years and Months cards show the same photos. The library is small enough for them to show all.
  const timeBuckets = buckets.map(({ timeBucket }) => timeBucket);
  const cards = await sut.getTimeBucketHighlights(auth, { ...dto, timeBuckets, limit: 100 });
  expect(toLabels(cards.flatMap(({ assets }) => assets.map(({ id }) => id)))).toEqual(toLabels(found));
  return toLabels(found);
};

/** The search endpoints take the album in a list. */
const searchScope = ({ albumId, ...scope }: Scope) => ({ ...scope, ...(albumId && { albumIds: [albumId] }) });

const optionPlaces = async (auth: Auth, scope: Scope, filter: Filter & { queryAssetId?: string }) => {
  const { total, countries } = await world.ctx
    .getService(GallerySearchService)
    .getSearchOptions(auth, { ...searchScope(scope), ...filter, dimensions: ['total', 'places'] });
  expect(total).toBe(countries!.length);
  return fromCountries(countries!.map(({ country }) => country));
};

const surfaces = {
  timeline,
  searchMetadata: async (auth: Auth, scope: Scope, filter: Filter) => {
    const { assets } = await world.ctx
      .getService(SearchService)
      .searchMetadata(auth, { size: 1000, ...searchScope(scope), ...filter });
    return toLabels(assets.items.map(({ id }) => id));
  },
  searchSmart: async (auth: Auth, scope: Scope, filter: Filter) => {
    const queryAssetId = queryAsset(auth);
    const { assets } = await world.ctx
      .getService(SearchService)
      .searchSmart(auth, { queryAssetId, size: 1000, ...searchScope(scope), ...filter });
    return toLabels(assets.items.map(({ id }) => id));
  },
  suggestions: async (auth: Auth, scope: Scope, filter: Filter) => {
    const { countries } = await world.ctx.getService(SearchService).getFilterSuggestions(auth, { ...scope, ...filter });
    return fromCountries(countries);
  },
  smartFacets: async (auth: Auth, scope: Scope, filter: Filter) => {
    const result = await world.ctx
      .getService(SearchService)
      .searchSmartFacets(auth, { queryAssetId: queryAsset(auth), ...searchScope(scope), ...filter });
    expect(result.total).toBe(result.countries.length);
    return fromCountries(result.countries);
  },
  // What the phone apps ask, once beside the timeline and once beside smart search.
  searchOptions: async (auth: Auth, scope: Scope, filter: Filter) => optionPlaces(auth, scope, filter),
  searchOptionsSmart: async (auth: Auth, scope: Scope, filter: Filter) =>
    optionPlaces(auth, scope, { queryAssetId: queryAsset(auth), ...filter }),
  map: async (auth: Auth, scope: Scope, filter: Filter) => {
    const markers = await world.ctx.getService(SharedSpaceService).getFilteredMapMarkers(auth, { ...scope, ...filter });
    return toLabels(markers.map(({ id }) => id));
  },
};

/** A photo the viewer owns, for smart search to rank by. */
const queryAsset = (auth: Auth) => {
  const name = Object.entries(world.users).find(([, id]) => id === auth.user.id)![0];
  return name === 'owner' ? [...world.labels].find(([, label]) => label === 'named')![0] : world.own[name];
};

const unidentified = { hasUnidentifiedPeople: true };
const surfaceNames = Object.keys(surfaces) as Array<keyof typeof surfaces>;

beforeAll(async () => {
  db = await getKyselyDB();
  world = await seed();
}, 60_000);

describe.each(surfaceNames)('unidentified people: %s', (surface) => {
  const run = (user: User, scope: Scope, filter: Filter = unidentified) =>
    surfaces[surface](authOf(user), scope, filter);

  it('lists the owner’s photos with a face the owner has no name for', async () => {
    await expect(run('owner', { withSharedSpaces: true })).resolves.toEqual(listed('owner'));
    await expect(run('owner', {})).resolves.toEqual(listed('owner'));
  });

  it('lists another member’s photos by what that member can see', async () => {
    await expect(run('member', { withSharedSpaces: true })).resolves.toEqual(
      [...listed('member'), 'memberOwn'].toSorted(),
    );
    await expect(run('plainMember', { withSharedSpaces: true })).resolves.toEqual(
      [...listed('plainMember'), 'plainMemberOwn'].toSorted(),
    );
  });

  it('answers the same inside the space', async () => {
    const scope = { spaceId: world.spaceId };
    await expect(run('owner', scope)).resolves.toEqual(listed('owner', { spaceOnly: true }));
    await expect(run('member', scope)).resolves.toEqual(listed('member', { spaceOnly: true }));
    await expect(run('plainMember', scope)).resolves.toEqual(listed('plainMember', { spaceOnly: true }));
  });

  it('counts a space off the viewer’s timeline only while they browse it', async () => {
    await expect(run('quietMember', { withSharedSpaces: true })).resolves.toEqual(['quietMemberOwn']);
    await expect(run('quietMember', { spaceId: world.spaceId })).resolves.toEqual(
      listed('plainMember', { spaceOnly: true }),
    );
  });

  it('answers the same in an album linked to a space, on the viewer’s timeline or not', async () => {
    const scope = { albumId: world.spaceAlbumId };
    await expect(run('albumOwner', scope)).resolves.toEqual(listed('owner', { spaceOnly: true }));
    await expect(run('albumMember', scope)).resolves.toEqual(listed('plainMember', { spaceOnly: true }));
    await expect(run('quietAlbumMember', scope)).resolves.toEqual(listed('plainMember', { spaceOnly: true }));
    await expect(run('quietAlbumMember', scope, {})).resolves.toHaveLength(world.spaceAlbumSize);
  });

  it('tells a viewer of that album who is not in its space nothing', async () => {
    const scope = { albumId: world.spaceAlbumId };
    await expect(run('albumViewer', scope)).resolves.toEqual([]);
    await expect(run('plainMember', scope)).resolves.toEqual([]);
  });

  it('refuses a stranger to the album, a server admin and a member of another space included', async () => {
    const scope = { albumId: world.spaceAlbumId };
    for (const user of ['admin', 'member', 'partner'] as const) {
      await expect(run(user, scope)).rejects.toBeInstanceOf(BadRequestException);
    }
  });

  it.each(['partner', 'albumViewer', 'admin'] as const)('tells a %s nothing about the owner’s faces', async (user) => {
    await expect(run(user, { withSharedSpaces: true })).resolves.toEqual([`${user}Own`]);
  });

  it('refuses a stranger to the space, a server admin included', async () => {
    await expect(run('admin', { spaceId: world.spaceId })).rejects.toBeInstanceOf(BadRequestException);
  });

  it('combines with a named person: the photos that show both', async () => {
    const personIds = [world.people['namedAndUnnamed-0']];
    await expect(run('owner', {}, { ...unidentified, personIds })).resolves.toEqual(['namedAndUnnamed']);
    await expect(run('owner', {}, { ...unidentified, personIds: [world.people['named-0']] })).resolves.toEqual([]);
  });

  it('does nothing when false', async () => {
    const all = await run('owner', {}, {});
    expect(all).toHaveLength(Object.keys(PHOTOS).length);
    await expect(run('owner', {}, { hasUnidentifiedPeople: false })).resolves.toEqual(all);
  });
});

describe('unidentified people: a shared album', () => {
  it('shows the owner their own faces and a viewer none', async () => {
    const scope = { albumId: world.albumId };
    await expect(timeline(authOf('owner'), scope, unidentified)).resolves.toEqual(listed('owner'));
    await expect(timeline(authOf('albumViewer'), scope, unidentified)).resolves.toEqual([]);
  });

  it('is refused to a shared link, whose session is the link owner’s', async () => {
    const { sharedLink } = await world.ctx.newSharedLink({
      userId: world.users.owner,
      type: SharedLinkType.Album,
      albumId: world.albumId,
    });
    const auth = factory.auth({
      user: { id: world.users.owner },
      sharedLink: { id: sharedLink.id, albumId: world.albumId, showExif: true },
    });
    await expect(timeline(auth, { albumId: world.albumId }, unidentified)).rejects.toBeInstanceOf(BadRequestException);
    await expect(
      world.ctx
        .getService(SearchService)
        .searchMetadata(auth, { size: 10, albumIds: [world.albumId], ...unidentified }),
    ).rejects.toBeInstanceOf(BadRequestException);
  });
});

const offered = async (user: User, scope: Scope, filter: Filter = {}) => {
  const search = world.ctx.getService(SearchService);
  const auth = authOf(user);
  const suggestions = await search.getFilterSuggestions(auth, { ...scope, ...filter });
  const facets = await search.searchSmartFacets(auth, {
    queryAssetId: queryAsset(auth),
    ...searchScope(scope),
    ...filter,
  });
  expect(facets.hasUnidentifiedPeople).toBe(suggestions.hasUnidentifiedPeople);
  for (const query of [{}, { queryAssetId: queryAsset(auth) }]) {
    const { availability } = await world.ctx
      .getService(GallerySearchService)
      .getSearchOptions(auth, { ...query, ...searchScope(scope), ...filter });
    expect(availability!.hasUnidentifiedPeople).toBe(suggestions.hasUnidentifiedPeople);
  }
  return suggestions.hasUnidentifiedPeople;
};

describe('unidentified people: whether the panel offers it', () => {
  it('follows the other filters and ignores itself', async () => {
    await expect(offered('owner', {})).resolves.toBe(true);
    await expect(offered('owner', {}, { country: 'country-ungrouped' })).resolves.toBe(true);
    await expect(offered('owner', {}, { country: 'country-named' })).resolves.toBe(false);
    await expect(offered('owner', {}, { country: 'country-named', ...unidentified })).resolves.toBe(false);
    await expect(offered('owner', {}, unidentified)).resolves.toBe(true);
  });

  it('follows the viewer', async () => {
    const country = 'country-nicknamed';
    await expect(offered('member', { spaceId: world.spaceId }, { country })).resolves.toBe(false);
    await expect(offered('plainMember', { spaceId: world.spaceId }, { country })).resolves.toBe(true);
  });
});

describe('unidentified people: whether the panel offers it in an album linked to a space', () => {
  it.each(['albumMember', 'quietAlbumMember'] as const)('%s', async (user) => {
    const scope = { albumId: world.spaceAlbumId };
    await expect(offered(user, scope)).resolves.toBe(true);
    await expect(offered(user, scope, { country: 'country-unnamed' })).resolves.toBe(true);
    await expect(offered(user, scope, { country: 'country-named' })).resolves.toBe(false);
  });

  it('not to a viewer who is not in its space', async () => {
    await expect(offered('albumViewer', { albumId: world.spaceAlbumId })).resolves.toBe(false);
  });
});

describe('unidentified people: the search branch of a stock client', () => {
  it.each(['searchMetadata', 'searchSmart'] as const)('%s', async (surface) => {
    const auth = { ...authOf('owner'), stockClient: true as const };
    await expect(surfaces[surface](auth, {}, unidentified)).resolves.toEqual(listed('owner'));
    const quiet = { ...authOf('quietAlbumMember'), stockClient: true as const };
    await expect(surfaces[surface](quiet, { albumId: world.spaceAlbumId }, unidentified)).resolves.toEqual(
      listed('plainMember', { spaceOnly: true }),
    );
  });
});

describe('unidentified people: naming', () => {
  it('drops a photo with the name of its last unidentified person, and brings it back without', async () => {
    const auth = authOf('owner');
    const personGroupId = world.people['videoUnnamed-0'];
    const rename = (name: string) =>
      db.updateTable('person').set({ name }).where('personGroupId', '=', personGroupId).execute();

    await rename('Zoe');
    await expect(timeline(auth, {}, unidentified)).resolves.toEqual(
      listed('owner').filter((label) => label !== 'videoUnnamed'),
    );
    await rename('');
    await expect(timeline(auth, {}, unidentified)).resolves.toEqual(listed('owner'));
  });
});
