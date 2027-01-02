import { Kysely } from 'kysely';
import { AssetVisibility, SourceType } from 'src/enum.js';
import { FaceReviewRepository } from 'src/gallery/repositories/face-review.repository.js';
import { FaceSearchRepository } from 'src/gallery/repositories/face-search.repository.js';
import { GalleryAssetRepository } from 'src/gallery/repositories/gallery-asset.repository.js';
import { FaceReviewService } from 'src/gallery/services/face-review.service.js';
import { AccessRepository } from 'src/repositories/access.repository.js';
import { AlbumRepository } from 'src/repositories/album.repository.js';
import { AssetRepository } from 'src/repositories/asset.repository.js';
import { ConfigRepository } from 'src/repositories/config.repository.js';
import { DatabaseRepository } from 'src/repositories/database.repository.js';
import { EventRepository } from 'src/repositories/event.repository.js';
import { FaceIdentityRepository } from 'src/repositories/face-identity.repository.js';
import { FacePersonVerdictRepository } from 'src/repositories/face-person-verdict.repository.js';
import { JobRepository } from 'src/repositories/job.repository.js';
import { LoggingRepository } from 'src/repositories/logging.repository.js';
import { PartnerRepository } from 'src/repositories/partner.repository.js';
import { PersonRepository } from 'src/repositories/person.repository.js';
import { ResourceRepository } from 'src/repositories/resource.repository.js';
import { SearchRepository } from 'src/repositories/search.repository.js';
import { SharedSpaceRepository } from 'src/repositories/shared-space.repository.js';
import { StorageRepository } from 'src/repositories/storage.repository.js';
import { SystemMetadataRepository } from 'src/repositories/system-metadata.repository.js';
import { UserRepository } from 'src/repositories/user.repository.js';
import { DB } from 'src/schema/index.js';
import { clearConfigCache } from 'src/utils/config.js';
import { newMediumService } from 'test/medium.factory.js';

/**
Two embeddings that differ in `flips` of their 512 signs are flips / 256 apart (cosine), so tests can name exact
distances. `axis` moves a person far (1.0) from the others.
*/
export const embedding = (axis: number, distance = 0) => {
  const flips = Math.round(distance * 256);
  const sign = (index: number) => (((index >> 1) & (1 << axis)) === 0 || axis === 0 ? 1 : -1);
  return '[' + Array.from({ length: 512 }, (_, i) => (i < flips ? -sign(i) : sign(i))).join(',') + ']';
};

export const setupFaceReview = (database: Kysely<DB>, { enabled = true, mergePeopleAcrossOwners = false } = {}) => {
  clearConfigCache();
  const { sut, ctx } = newMediumService(FaceReviewService, {
    database,
    real: [
      AccessRepository,
      AlbumRepository,
      AssetRepository,
      ConfigRepository,
      DatabaseRepository,
      FaceIdentityRepository,
      FacePersonVerdictRepository,
      FaceReviewRepository,
      FaceSearchRepository,
      GalleryAssetRepository,
      PartnerRepository,
      PersonRepository,
      SearchRepository,
      SharedSpaceRepository,
      UserRepository,
    ],
    mock: [
      EventRepository,
      JobRepository,
      LoggingRepository,
      ResourceRepository,
      StorageRepository,
      SystemMetadataRepository,
    ],
  });
  ctx.getMock(SystemMetadataRepository).get.mockResolvedValue({
    server: { mergePeopleAcrossOwners },
    machineLearning: {
      facialRecognition: { maxDistance: 0.5, minFaces: 3, suggestions: { enabled, maxDistance: 0.7 } },
    },
  } as never);
  ctx.getMock(EventRepository).emit.mockResolvedValue();
  ctx.getMock(JobRepository).queue.mockResolvedValue();
  ctx.getMock(JobRepository).queueAll.mockResolvedValue();
  return { sut, ctx };
};

export type FaceReviewContext = ReturnType<typeof setupFaceReview>['ctx'];

type AssetState = { visibility?: AssetVisibility; isOffline?: boolean; deletedAt?: Date };

export const newFace = async (
  ctx: FaceReviewContext,
  {
    ownerId,
    personId,
    vector,
    asset: state,
  }: { ownerId: string; personId?: string; vector: string; asset?: AssetState },
) => {
  const { asset } = await ctx.newAsset({ ownerId, width: 200, height: 200, ...state });
  const { result: id } = await ctx.newAssetFace({
    assetId: asset.id,
    personGroupId: personId ?? null,
    sourceType: SourceType.MachineLearning,
    imageWidth: 200,
    imageHeight: 200,
    boundingBoxX1: 10,
    boundingBoxY1: 10,
    boundingBoxX2: 60,
    boundingBoxY2: 60,
  });
  await ctx.database.insertInto('face_search').values({ faceId: id, embedding: vector }).execute();
  return { id, assetId: asset.id };
};

/** A person with `count` identical faces, each on its own photo. */
export const newGroup = async (
  ctx: FaceReviewContext,
  {
    count = 3,
    vector,
    asset,
    ...person
  }: {
    ownerId: string;
    count?: number;
    vector: string;
    name?: string;
    isHidden?: boolean;
    type?: string;
    asset?: AssetState;
  },
) => {
  const { person: created } = await ctx.newPerson({ name: '', ...person } as never);
  const id = created.personGroupId!;
  const faces = [];
  for (let i = 0; i < count; i++) {
    faces.push(await newFace(ctx, { ownerId: person.ownerId, personId: id, vector, asset }));
  }
  await ctx.database
    .updateTable('person')
    .set({ faceAssetId: faces[0]?.id ?? null })
    .where('personGroupId', '=', id)
    .execute();
  return { id, faces };
};

export const suggest = (ctx: FaceReviewContext, personId: string, assetFaceId: string, distance: number) =>
  ctx.database
    .insertInto('face_person_verdict')
    .values({ personGroupId: personId, assetFaceId, distance, status: 'pending', source: 'suggestion' } as never)
    .execute();

export const personOfFaces = async (ctx: FaceReviewContext, faceIds: string[]) => {
  const rows = await ctx.database
    .selectFrom('asset_face')
    .select(['id', 'personGroupId'])
    .where('id', 'in', faceIds)
    .execute();
  return [...new Set(rows.map(({ personGroupId }) => personGroupId))];
};

export const verdictsOf = (ctx: FaceReviewContext, faceIds: string[]) =>
  ctx.database
    .selectFrom('face_person_verdict')
    .select(['assetFaceId', 'personGroupId', 'status', 'identityId'])
    .where('assetFaceId', 'in', faceIds)
    .execute();
