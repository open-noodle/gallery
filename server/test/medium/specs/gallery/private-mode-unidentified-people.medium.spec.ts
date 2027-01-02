/**
"Unidentified people" (`hasUnidentifiedPeople`, specs/2026-12-26-unidentified-people-filter-design.md) and private mode
(specs/2026-12-27-private-mode-design.md, "Counts and covers"): a Space profile seen only on photos hidden from the viewer
names nobody for them, so it does not make a face "named" either.

The world: the owner's unnamed person, one identity, is in two Spaces both users read in their timeline. In `seen` it has
a nameless profile on the photo `seen`; in `secret` a profile named `Secret` whose only face is on the photo `secret`.
The filter lists, on every surface:

| Viewer          | `secret` private | `secret` not private (control) |
| --------------- | ---------------- | ------------------------------ |
| member          | `seen`           | nothing                        |
| owner, locked   | `seen`           | nothing                        |
| owner, unlocked | nothing          | nothing                        |

Mutation-checked once: without the private check in `isNamedInSpace`, the member was listed nothing while `secret` was
private, on every surface; without `privateViewer` in search's filter, the unlocked owner was listed both photos there.
*/
import { Kysely, sql } from 'kysely';
import { AssetVisibility, SharedSpaceRole, TimeBucketSize } from 'src/enum.js';
import { FilterSuggestionRepository } from 'src/gallery/repositories/filter-suggestion.repository.js';
import { GalleryPersonRepository } from 'src/gallery/repositories/gallery-person.repository.js';
import { PrivateModeRepository } from 'src/gallery/repositories/private-mode.repository.js';
import { SmartFacetRepository } from 'src/gallery/repositories/smart-facet.repository.js';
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
import { SessionRepository } from 'src/repositories/session.repository.js';
import { SharedSpaceRepository } from 'src/repositories/shared-space.repository.js';
import { SystemMetadataRepository } from 'src/repositories/system-metadata.repository.js';
import { UserRepository } from 'src/repositories/user.repository.js';
import { DB } from 'src/schema/index.js';
import { BaseService } from 'src/services/base.service.js';
import { SearchService } from 'src/services/search.service.js';
import { SharedSpaceService } from 'src/services/shared-space.service.js';
import { TimelineService } from 'src/services/timeline.service.js';
import { sessionAuth } from 'test/gallery/private-mode.js';
import { newMediumService } from 'test/medium.factory.js';
import { getKyselyDB } from 'test/utils.js';

const embedding = `[${Array.from({ length: 512 }, () => '0.01').join(',')}]`;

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
      GalleryPersonRepository,
      PartnerRepository,
      PersonRepository,
      SearchRepository,
      SessionRepository,
      SharedSpaceRepository,
      SmartFacetRepository,
      SystemMetadataRepository,
      UserRepository,
    ],
    mock: [EventRepository, JobRepository, LoggingRepository],
  });
  const identities = ctx.get(FaceIdentityRepository);
  const spaces = ctx.get(SharedSpaceRepository);
  const { user: owner } = await ctx.newUser();
  const { user: member } = await ctx.newUser();
  const { person } = await ctx.newPerson({ ownerId: owner.id, name: '' });
  const identity = await identities.ensurePersonIdentity(person.personGroupId);
  const labels = new Map<string, string>();

  const newPhoto = async (label: string, ownerId: string, index: number) => {
    const taken = new Date(Date.UTC(2024, index, 10));
    const { asset } = await ctx.newAsset({
      ownerId,
      visibility: AssetVisibility.Timeline,
      fileCreatedAt: taken,
      localDateTime: taken,
    });
    labels.set(asset.id, label);
    await ctx.newExif({ assetId: asset.id, country: `country-${label}`, latitude: 10, longitude: 10 });
    await ctx.database.insertInto('smart_search').values({ assetId: asset.id, embedding }).execute();
    return asset.id;
  };

  /** A Space both read in their timeline, holding one owner photo with the person's face and a profile named `name`. */
  const profileIn = async (label: string, name: string, index: number) => {
    const { space } = await ctx.newSharedSpace({ createdById: owner.id, faceRecognitionEnabled: true });
    for (const [userId, role] of [
      [owner.id, SharedSpaceRole.Owner],
      [member.id, SharedSpaceRole.Viewer],
    ]) {
      await ctx.newSharedSpaceMember({ spaceId: space.id, userId, role, showInTimeline: true });
    }
    const assetId = await newPhoto(label, owner.id, index);
    await ctx.newSharedSpaceAsset({ spaceId: space.id, assetId });
    const { assetFace } = await ctx.newAssetFace({ assetId, personGroupId: person.personGroupId });
    await identities.linkFace({ assetFaceId: assetFace.id, identityId: identity.id, source: 'owner-person' });
    const profile = await spaces.createPerson({
      spaceId: space.id,
      name,
      identityId: identity.id,
      representativeFaceId: assetFace.id,
    });
    await spaces.addPersonFaces([{ personId: profile.id, assetFaceId: assetFace.id }]);
    return assetId;
  };

  const seen = await profileIn('seen', '', 0);
  const secret = await profileIn('secret', 'Secret', 1);
  const memberOwn = await newPhoto('memberOwn', member.id, 2);
  const auths = {
    member: await sessionAuth(ctx, member.id),
    ownerLocked: await sessionAuth(ctx, owner.id),
    ownerUnlocked: await sessionAuth(ctx, owner.id, { unlocked: true }),
  };
  await sql`analyze`.execute(db);
  return { ctx, labels, seen, secret, memberOwn, auths };
};

let world: Awaited<ReturnType<typeof seed>>;
type Viewer = keyof Awaited<ReturnType<typeof seed>>['auths'];
type Auth = Awaited<ReturnType<typeof seed>>['auths'][Viewer];

const unidentified = { hasUnidentifiedPeople: true, withSharedSpaces: true };
const toLabels = (ids: string[]) => ids.map((id) => world.labels.get(id) ?? `unknown:${id}`).toSorted();
const fromCountries = (countries: string[]) => countries.map((value) => value.replace(/^country-/, '')).toSorted();
const queryAsset = (viewer: Viewer) => (viewer === 'member' ? world.memberOwn : world.seen);

const surfaces = {
  timeline: async (auth: Auth) => {
    const sut = world.ctx.getService(TimelineService);
    const dto = {
      userId: auth.user.id,
      withPartners: true,
      visibility: AssetVisibility.Timeline,
      bucketSize: TimeBucketSize.Month,
      ...unidentified,
    };
    const found: string[] = [];
    for (const { timeBucket } of await sut.getTimeBuckets(auth, dto)) {
      const { id } = JSON.parse(await sut.getTimeBucket(auth, { ...dto, timeBucket })) as { id: string[] };
      found.push(...id);
    }
    return toLabels(found);
  },
  searchMetadata: async (auth: Auth) => {
    const { assets } = await world.ctx.getService(SearchService).searchMetadata(auth, { size: 100, ...unidentified });
    return toLabels(assets.items.map(({ id }) => id));
  },
  searchSmart: async (auth: Auth, viewer: Viewer) => {
    const { assets } = await world.ctx
      .getService(SearchService)
      .searchSmart(auth, { queryAssetId: queryAsset(viewer), size: 100, ...unidentified });
    return toLabels(assets.items.map(({ id }) => id));
  },
  suggestions: async (auth: Auth) => {
    const { countries } = await world.ctx.getService(SearchService).getFilterSuggestions(auth, unidentified);
    return fromCountries(countries);
  },
  smartFacets: async (auth: Auth, viewer: Viewer) => {
    const { countries } = await world.ctx
      .getService(SearchService)
      .searchSmartFacets(auth, { queryAssetId: queryAsset(viewer), ...unidentified });
    return fromCountries(countries);
  },
  map: async (auth: Auth) => {
    const markers = await world.ctx.getService(SharedSpaceService).getFilteredMapMarkers(auth, unidentified);
    return toLabels(markers.map(({ id }) => id));
  },
};

const surfaceNames = Object.keys(surfaces) as Array<keyof typeof surfaces>;
const run = (surface: keyof typeof surfaces, viewer: Viewer) => surfaces[surface](world.auths[viewer], viewer);

beforeAll(async () => {
  db = await getKyselyDB();
  world = await seed();
}, 60_000);

describe.each(surfaceNames)('unidentified people and a profile seen only on a private photo: %s', (surface) => {
  it('counts the face as unnamed for whoever may not see that photo', async () => {
    await new PrivateModeRepository(db).markPrivate([world.secret]);
    await expect(run(surface, 'member')).resolves.toEqual(['seen']);
    await expect(run(surface, 'ownerLocked')).resolves.toEqual(['seen']);
    await expect(run(surface, 'ownerUnlocked')).resolves.toEqual([]);
  });

  it('counts it as named again once the photo is unmarked', async () => {
    await new PrivateModeRepository(db).unmarkPrivate([world.secret]);
    await expect(run(surface, 'member')).resolves.toEqual([]);
    await expect(run(surface, 'ownerLocked')).resolves.toEqual([]);
    await expect(run(surface, 'ownerUnlocked')).resolves.toEqual([]);
  });
});
