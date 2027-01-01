import type { Kysely } from 'kysely';
import { AssetType, AssetVisibility, JobName, JobStatus, SharedSpaceRole } from 'src/enum.js';
import { SpacePersonDeliveryRepository } from 'src/gallery/repositories/space-person-delivery.repository.js';
import { SpacePersonRuleRepository } from 'src/gallery/repositories/space-person-rule.repository.js';
import { SpacePersonDeliveryService } from 'src/gallery/services/space-person-delivery.service.js';
import { dispatchSpacePersonEvents } from 'src/gallery/utils/space-person-delivery.js';
import { AssetRepository } from 'src/repositories/asset.repository.js';
import { JobRepository } from 'src/repositories/job.repository.js';
import { LoggingRepository } from 'src/repositories/logging.repository.js';
import { PersonRepository } from 'src/repositories/person.repository.js';
import { SharedSpaceRepository } from 'src/repositories/shared-space.repository.js';
import { UserRepository } from 'src/repositories/user.repository.js';
import type { DB } from 'src/schema/index.js';
import { newMediumService } from 'test/medium.factory.js';
import { factory } from 'test/small.factory.js';
import { getKyselyDB } from 'test/utils.js';

let database: Kysely<DB>;

beforeAll(async () => {
  database = await getKyselyDB();
  vi.stubEnv('GALLERY_SPACE_PERSON_AUTO_ADD', 'true');
});

afterAll(() => vi.unstubAllEnvs());

const setup = async () => {
  const { ctx, sut } = newMediumService(SpacePersonDeliveryService, {
    database,
    real: [
      AssetRepository,
      PersonRepository,
      UserRepository,
      SpacePersonDeliveryRepository,
      SpacePersonRuleRepository,
      SharedSpaceRepository,
    ],
    mock: [LoggingRepository, JobRepository],
  });
  const repo = ctx.get(SpacePersonDeliveryRepository);
  const { user } = await ctx.newUser();
  const { person } = await ctx.newPerson({ ownerId: user.id });
  const { space } = await ctx.newSharedSpace({ createdById: user.id, faceRecognitionEnabled: true });
  const { result: member } = await ctx.newSharedSpaceMember({
    userId: user.id,
    spaceId: space.id,
    role: SharedSpaceRole.Owner,
  });
  const rule = {
    spaceId: space.id,
    userId: user.id,
    personGroupId: person.personGroupId,
    memberCreateId: member.createId,
    revision: factory.uuid(),
    enabledAt: new Date('2026-01-01T12:00:00Z'),
  };
  await database
    .insertInto('space_person_rule')
    .values({ ...rule, state: 'active', mode: 'automatic' })
    .execute();
  const photo = async (overrides: Parameters<typeof ctx.newAsset>[0] = {}) => {
    const { asset } = await ctx.newAsset({
      ownerId: user.id,
      createdAt: new Date('2026-01-01T12:00:01Z'),
      fileCreatedAt: new Date('1999-01-01T12:00:00Z'),
      type: AssetType.Image,
      ...overrides,
    });
    const { result: id } = await ctx.newAssetFace({ assetId: asset.id, isVisible: true });
    const { updateId } = await database
      .selectFrom('asset_face')
      .select('updateId')
      .where('id', '=', id)
      .executeTakeFirstOrThrow();
    return { id, updateId, ownerId: user.id, personGroupId: person.personGroupId };
  };
  return { repo, photo, rule, ctx, sut };
};

describe(SpacePersonDeliveryRepository.name, () => {
  it('recovers a lost evaluation and a failed face-match enqueue without duplicating publication', async () => {
    const { ctx, sut, repo, photo, rule } = await setup();
    const { spaceId } = rule;
    const jobs = ctx.getMock(JobRepository);
    jobs.queueAll.mockResolvedValue();
    const ids = await repo.assign(await photo());
    const eventId = ids?.[0];
    assert.isDefined(eventId);
    const dispatch = () => dispatchSpacePersonEvents(repo, jobs, ctx.getMock(LoggingRepository), ids);
    await dispatch();
    await dispatch();
    expect(jobs.queueAll).toHaveBeenCalledExactlyOnceWith([
      { name: JobName.SpacePersonDelivery, data: { id: eventId } },
    ]);
    await database
      .updateTable('space_person_outbox')
      .set({ nextAttemptAt: rule.enabledAt })
      .where('id', '=', eventId)
      .execute();
    await dispatch();
    expect(jobs.queueAll).toHaveBeenCalledTimes(2);
    await Promise.all([sut.handleDelivery({ id: eventId }), sut.handleDelivery({ id: eventId })]);
    const links = await database
      .selectFrom('shared_space_asset')
      .select('assetId')
      .where('spaceId', '=', spaceId)
      .execute();
    expect(links).toHaveLength(1);
    expect(
      await database.selectFrom('shared_space_activity').select('type').where('spaceId', '=', spaceId).execute(),
    ).toHaveLength(1);
    const event = await database
      .selectFrom('space_person_outbox')
      .select(['id', 'kind'])
      .where('spaceId', '=', spaceId)
      .executeTakeFirstOrThrow();
    expect(event.kind).toBe('matchSpace');
    expect(jobs.queueAll).toHaveBeenCalledWith(
      expect.arrayContaining([{ name: JobName.SpacePersonDelivery, data: { id: event.id } }]),
    );
    jobs.queue.mockRejectedValueOnce(new Error('Redis unavailable')).mockResolvedValueOnce(undefined);
    await expect(sut.handleDelivery({ id: event.id })).rejects.toThrow('Redis unavailable');
    expect(await repo.get(event.id)).toBeDefined();
    await expect(sut.handleDelivery({ id: event.id })).resolves.toBe(JobStatus.Success);
    await expect(sut.handleDelivery({ id: event.id })).resolves.toBe(JobStatus.Skipped);
    expect(jobs.queue).toHaveBeenCalledTimes(2);
    expect(jobs.queue).toHaveBeenCalledWith({
      name: JobName.SharedSpaceFaceMatch,
      data: { spaceId, assetId: links[0].assetId },
    });
    expect(await repo.get(event.id)).toBeUndefined();
  });

  it('emits the new face version once and leases the event to only one dispatcher at a time', async () => {
    const { repo, photo, rule } = await setup();
    const face = await photo();
    const ids = await repo.assign(face);
    expect(ids).toHaveLength(1);
    expect(await repo.assign(face)).toBeUndefined();
    const { updateId } = await database
      .selectFrom('asset_face')
      .select('updateId')
      .where('id', '=', face.id)
      .executeTakeFirstOrThrow();
    expect(updateId).not.toBe(face.updateId);
    const event = await database
      .selectFrom('space_person_outbox')
      .selectAll()
      .where('faceId', '=', face.id)
      .executeTakeFirstOrThrow();
    expect(event).toMatchObject({ kind: 'evaluate', revision: rule.revision, faceUpdateId: updateId });
    expect(await repo.claim(false, ids)).toEqual([]);
    const leases = await Promise.all([repo.claim(true, ids), repo.claim(true, ids)]);
    expect(leases.flat()).toEqual([{ id: event.id, attempts: 1 }]);
    await database
      .updateTable('space_person_outbox')
      .set({ nextAttemptAt: rule.enabledAt })
      .where('id', '=', event.id)
      .execute();
    expect(await repo.claim(true, ids)).toEqual([{ id: event.id, attempts: 2 }]);
  });

  it('preserves recognition but excludes existing photos, exact boundaries, archives and standalone video', async () => {
    const { repo, photo, rule } = await setup();
    for (const overrides of [
      { createdAt: new Date('2025-12-31T12:00:00Z') },
      { createdAt: rule.enabledAt },
      { visibility: AssetVisibility.Archive },
      { type: AssetType.Video },
    ]) {
      expect(await repo.assign(await photo(overrides))).toEqual([]);
    }
  });

  it('does not turn a manual reassignment and subsequent detachment into an ML event', async () => {
    const { repo, photo } = await setup();
    const face = await photo();
    await database
      .updateTable('asset_face')
      .set({ personGroupId: face.personGroupId })
      .where('id', '=', face.id)
      .execute();
    await database.updateTable('asset_face').set({ personGroupId: null }).where('id', '=', face.id).execute();
    expect(await repo.assign(face)).toBeUndefined();
    expect(
      await database.selectFrom('space_person_outbox').select('id').where('faceId', '=', face.id).execute(),
    ).toEqual([]);
  });
});
