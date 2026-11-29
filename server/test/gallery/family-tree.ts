import { Kysely } from 'kysely';
import { randomUUID } from 'node:crypto';
import type { AuthDto } from 'src/dtos/auth.dto.js';
import { SystemMetadataKey } from 'src/enum.js';
import { FamilyTreeController } from 'src/gallery/controllers/family-tree.controller.js';
import type { FamilyOperationDto } from 'src/gallery/dtos/family-tree.dto.js';
import { FamilyTreeRole, FamilyOperationType as Op, SharedSpaceRole } from 'src/gallery/enum.js';
import { FamilyTreeRepository } from 'src/gallery/repositories/family-tree.repository.js';
import { GalleryPersonRepository } from 'src/gallery/repositories/gallery-person.repository.js';
import { FamilyTreeService } from 'src/gallery/services/family-tree.service.js';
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
import { PersonRepository } from 'src/repositories/person.repository.js';
import { SharedSpaceRepository } from 'src/repositories/shared-space.repository.js';
import { StorageRepository } from 'src/repositories/storage.repository.js';
import { SystemMetadataRepository } from 'src/repositories/system-metadata.repository.js';
import { UserRepository } from 'src/repositories/user.repository.js';
import { DB } from 'src/schema/index.js';
import { BaseService } from 'src/services/base.service.js';
import { clearConfigCache } from 'src/utils/config.js';
import { newMediumService } from 'test/medium.factory.js';
import { factory } from 'test/small.factory.js';

export const setupFamily = (database: Kysely<DB>) => {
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
      FamilyTreeRepository,
      GalleryPersonRepository,
      PersonRepository,
      SharedSpaceRepository,
      SystemMetadataRepository,
      UserRepository,
    ],
    mock: [EventRepository, JobRepository, LoggingRepository, StorageRepository],
  });
  ctx.getMock(EventRepository).emit.mockResolvedValue();
  ctx.getMock(JobRepository).queue.mockResolvedValue();
  ctx.getMock(JobRepository).queueAll.mockResolvedValue();
  return ctx;
};

export type FamilyCtx = ReturnType<typeof setupFamily>;
export type TestUser = { id: string; isAdmin: boolean; email?: string };

export const authOf = (user: TestUser): AuthDto =>
  factory.auth({ user: { id: user.id, isAdmin: user.isAdmin, ...(user.email ? { email: user.email } : {}) } });

export const setFeature = async (ctx: FamilyCtx, enabled: boolean) => {
  await ctx
    .get(SystemMetadataRepository)
    .set(SystemMetadataKey.SystemConfig, { server: { familyTrees: enabled } } as never);
  clearConfigCache();
};

export const familyService = (ctx: FamilyCtx) => ctx.getService(FamilyTreeService);
export const familyController = (ctx: FamilyCtx) => new FamilyTreeController(familyService(ctx));

export const personAdd = (name: string, rest: Partial<FamilyOperationDto> = {}): FamilyOperationDto => ({
  type: Op.PersonAdd,
  memberId: randomUUID(),
  name,
  ...rest,
});

/** A tree with these people, made by the service. Returns member ids by name. */
export const newTree = async (ctx: FamilyCtx, owner: TestUser, names: string[], name = 'Tree') => {
  const service = familyService(ctx);
  const tree = await service.create(authOf(owner), { name });
  const operations = names.map((person) => personAdd(person));
  if (operations.length > 0) {
    await service.change(authOf(owner), tree.id, { operations });
  }
  return { id: tree.id, ids: Object.fromEntries(names.map((person, index) => [person, operations[index].memberId!])) };
};

export const share = (
  ctx: FamilyCtx,
  treeId: string,
  user: TestUser,
  role: FamilyTreeRole.Viewer | FamilyTreeRole.Editor,
) => ctx.get(FamilyTreeRepository).shareWithUser(treeId, user.id, role);

export const newSpace = async (
  ctx: FamilyCtx,
  creator: TestUser,
  members: [TestUser, SharedSpaceRole][] = [],
  name = 'Space',
) => {
  const { space } = await ctx.newSharedSpace({ createdById: creator.id, name });
  await ctx.newSharedSpaceMember({ spaceId: space.id, userId: creator.id, role: SharedSpaceRole.Owner });
  for (const [user, role] of members) {
    await ctx.newSharedSpaceMember({ spaceId: space.id, userId: user.id, role });
  }
  return space;
};

/** Status of a refused call, or 'ok'. Anything but an HTTP refusal fails the test. */
export const outcomeOf = async (call: () => unknown): Promise<string> => {
  try {
    await call();
    return 'ok';
  } catch (error) {
    const status = (error as { getStatus?: () => number }).getStatus?.();
    if (!status) {
      throw error;
    }
    return String(status);
  }
};

export const refusalOf = async (call: () => unknown) => {
  try {
    await call();
  } catch (error) {
    const http = error as { getStatus?: () => number; getResponse?: () => unknown };
    if (!http.getStatus) {
      throw error;
    }
    return { status: http.getStatus(), body: http.getResponse!() };
  }
  throw new Error('expected a refusal');
};

const FAMILY_TABLES = [
  'family_tree',
  'family_tree_opening',
  'family_tree_space',
  'family_tree_user',
  'family_member',
  'family_member_photo',
  'family_member_portrait',
  'family_member_sync',
  'family_partnership',
  'family_parent',
  'family_self',
  'family_tree_change',
  'family_tree_change_photo',
  'family_tree_change_portrait',
] as const;

/** Every family row in the database, for "a refusal writes nothing". */
export const dumpFamily = async (ctx: FamilyCtx) => {
  const dump: Record<string, string[]> = {};
  for (const table of FAMILY_TABLES) {
    const rows = await ctx.database.selectFrom(table).selectAll().execute();
    dump[table] = rows.map((row) => JSON.stringify(row)).toSorted();
  }
  return dump;
};

// ---------- recognised people ----------

/** A personal person with one face on a Timeline photo of theirs, and an identity. */
export const newRecognised = async (
  ctx: FamilyCtx,
  owner: TestUser,
  options: { name?: string; visibility?: string; isHidden?: boolean; type?: 'person' | 'pet' } = {},
) => {
  const { asset } = await ctx.newAsset({
    ownerId: owner.id,
    ...(options.visibility ? { visibility: options.visibility as never } : {}),
  });
  const { person } = await ctx.newPerson({
    ownerId: owner.id,
    name: options.name ?? 'Person',
    isHidden: options.isHidden ?? false,
  });
  const { result: faceId } = await ctx.newAssetFace({ assetId: asset.id, personGroupId: person.personGroupId });
  const identity = await ctx.get(FaceIdentityRepository).ensurePersonIdentity(person.personGroupId);
  await ctx.get(FaceIdentityRepository).linkFace({
    identityId: identity.id,
    assetFaceId: faceId,
    source: 'owner-person',
  } as never);
  if (options.type === 'pet') {
    await ctx.database.updateTable('face_identity').set({ type: 'pet' }).where('id', '=', identity.id).execute();
  }
  return { asset, faceId, personId: person.personGroupId, identityId: identity.id };
};

export type Recognised = Awaited<ReturnType<typeof newRecognised>>;

/** Shows a recognised person in a space: the photo is added to it, with a space person over the same identity. */
export const showInSpace = async (
  ctx: FamilyCtx,
  recognised: Recognised,
  space: { id: string },
  addedBy: TestUser,
  options: { name?: string; isHidden?: boolean; type?: 'person' | 'pet' } = {},
) => {
  await ctx.newSharedSpaceAsset({ spaceId: space.id, assetId: recognised.asset.id, addedById: addedBy.id });
  const person = await ctx.database
    .insertInto('shared_space_person')
    .values({
      spaceId: space.id,
      identityId: recognised.identityId,
      name: options.name ?? 'Space person',
      isHidden: options.isHidden ?? false,
      type: options.type ?? 'person',
      representativeFaceId: recognised.faceId,
      faceCount: 1,
      assetCount: 1,
    })
    .returningAll()
    .executeTakeFirstOrThrow();
  await ctx.database
    .insertInto('shared_space_person_face')
    .values({ personId: person.id, assetFaceId: recognised.faceId })
    .execute();
  return person;
};

export const ownRef = (recognised: Recognised) => ({ type: 'person' as const, id: recognised.personId });
export const spaceRef = (person: { id: string; spaceId: string }) => ({
  type: 'space-person' as const,
  id: person.id,
  spaceId: person.spaceId,
});

/** Every string anywhere in a reply, keys included. */
export const allStrings = (value: unknown): string[] => {
  if (typeof value === 'string') {
    return [value];
  }
  if (Array.isArray(value)) {
    return value.flatMap((item) => allStrings(item));
  }
  if (value && typeof value === 'object') {
    return Object.entries(value).flatMap(([key, item]) => [key, ...allStrings(item)]);
  }
  return [];
};
