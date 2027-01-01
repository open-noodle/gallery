import { Kysely } from 'kysely';
import { AssetOrder, AssetVisibility, TimeBucketSize } from 'src/enum.js';
import { AccessRepository } from 'src/repositories/access.repository.js';
import { AssetRepository } from 'src/repositories/asset.repository.js';
import { DatabaseRepository } from 'src/repositories/database.repository.js';
import { FaceIdentityRepository } from 'src/repositories/face-identity.repository.js';
import { LoggingRepository } from 'src/repositories/logging.repository.js';
import { PartnerRepository } from 'src/repositories/partner.repository.js';
import { PersonRepository } from 'src/repositories/person.repository.js';
import { ResourceRepository } from 'src/repositories/resource.repository.js';
import { SearchRepository } from 'src/repositories/search.repository.js';
import { SharedSpaceRepository } from 'src/repositories/shared-space.repository.js';
import { UserRepository } from 'src/repositories/user.repository.js';
import { DB } from 'src/schema/index.js';
import { SearchService } from 'src/services/search.service.js';
import { TimelineService } from 'src/services/timeline.service.js';
import { UserService } from 'src/services/user.service.js';
import { newMediumService } from 'test/medium.factory.js';
import { SPACE_BUCKET, SPACE_DATE, createTwoOwnerSpace } from 'test/medium/fixtures/two-owner-space.js';
import { factory } from 'test/small.factory.js';
import { getKyselyDB } from 'test/utils.js';

type Photo = { id: string; ownerId: string };
type Profile = { personGroupId: string; identityId: string };

let database: Kysely<DB>;

beforeAll(async () => {
  database = await getKyselyDB();
});

it('reopens a saved pair as a live Photos filter that respects sharing and allows other faces', async () => {
  const { sut: timeline, ctx } = newMediumService(TimelineService, {
    database,
    real: [
      AccessRepository,
      AssetRepository,
      DatabaseRepository,
      FaceIdentityRepository,
      PartnerRepository,
      PersonRepository,
      SearchRepository,
      SharedSpaceRepository,
      UserRepository,
    ],
    mock: [LoggingRepository, ResourceRepository],
  });
  const users = ctx.getService(UserService);
  const search = ctx.getService(SearchService);
  const identities = ctx.get(FaceIdentityRepository);
  const { space, anna, ben, annaAsset, benAsset } = await createTwoOwnerSpace(ctx);
  const auth = factory.auth({ user: anna });

  const profile = async (name: string): Promise<Profile> => {
    const { result } = await ctx.newPerson({ ownerId: anna.id, name });
    const { personGroupId } = result;
    const { id: identityId } = await identities.ensurePersonIdentity(personGroupId);
    return { personGroupId, identityId };
  };
  const addFaces = async (asset: Photo, people: Profile[]): Promise<void> => {
    for (const person of people) {
      const personGroupId = asset.ownerId === anna.id ? person.personGroupId : null;
      const { result: assetFaceId } = await ctx.newAssetFace({ assetId: asset.id, personGroupId });
      await identities.linkFace({ assetFaceId, identityId: person.identityId, source: 'manual' });
    }
  };
  const photo = async (ownerId: string, takenAt: Date = SPACE_DATE): Promise<Photo> => {
    const { asset } = await ctx.newAsset({ ownerId, fileCreatedAt: takenAt, localDateTime: takenAt });
    await ctx.newExif({ assetId: asset.id, timeZone: 'UTC' });
    return asset;
  };

  const pair = [await profile('Alice'), await profile('Bob')];
  const privatePhoto = await photo(ben.id, new Date('2026-01-16T10:00:00Z'));
  await addFaces(annaAsset, [pair[1]]);
  await addFaces(benAsset, [pair[0]]);
  await addFaces(privatePhoto, pair);

  const collection = { name: 'Friends', personIds: pair.map(({ personGroupId }) => `person:${personGroupId}`) };
  await users.updateMyPreferences(auth, { people: { collections: [collection] } });

  const cover = async (): Promise<string[]> => {
    const { people } = await users.getMyPreferences(auth);
    const { assets } = await search.searchMetadata(auth, {
      personIds: people.collections?.[0].personIds,
      withSharedSpaces: true,
      visibility: AssetVisibility.Timeline,
      order: AssetOrder.Desc,
      size: 1,
      page: 1,
    });
    return assets.items.map(({ id }) => id);
  };

  const expectCollection = async (ids: string[]): Promise<void> => {
    const { people } = await users.getMyPreferences(auth);
    expect(people.collections).toEqual([collection]);
    const filters = {
      userId: anna.id,
      withSharedSpaces: true,
      visibility: AssetVisibility.Timeline,
      bucketSize: TimeBucketSize.Month,
      personIds: people.collections?.[0].personIds,
    };
    const buckets = await timeline.getTimeBuckets(auth, { ...filters });
    expect(buckets).toEqual([{ timeBucket: SPACE_BUCKET, count: ids.length }]);
    const bucket = await timeline.getTimeBucket(auth, { ...filters, timeBucket: SPACE_BUCKET });
    expect((JSON.parse(bucket) as { id: string[] }).id.toSorted()).toEqual(ids.toSorted());
  };

  expect(await cover()).toEqual([]);
  await addFaces(annaAsset, [pair[0]]);
  expect(await cover()).toEqual([annaAsset.id]);
  await expectCollection([annaAsset.id]);
  const groupPhoto = await photo(anna.id);
  await addFaces(groupPhoto, [...pair, await profile('Carol')]);
  await expectCollection([annaAsset.id, groupPhoto.id]);

  await ctx.newSharedSpaceAsset({ spaceId: space.id, assetId: privatePhoto.id, addedById: ben.id });
  expect(await cover()).toEqual([privatePhoto.id]);
  await expectCollection([annaAsset.id, groupPhoto.id, privatePhoto.id]);
});
