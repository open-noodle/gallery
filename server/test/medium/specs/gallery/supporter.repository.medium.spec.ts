import { Kysely } from 'kysely';
import { SupporterRepository } from 'src/gallery/repositories/supporter.repository.js';
import { LoggingRepository } from 'src/repositories/logging.repository.js';
import { UserRepository } from 'src/repositories/user.repository.js';
import { DB } from 'src/schema/index.js';
import { BaseService } from 'src/services/base.service.js';
import { newMediumService } from 'test/medium.factory.js';
import { getKyselyDB } from 'test/utils.js';

// specs/2026-12-21-supporter-program-design.md, "Gallery data", against a real database.
let defaultDatabase: Kysely<DB>;

const setup = () => {
  const { ctx } = newMediumService(BaseService, {
    database: defaultDatabase,
    real: [SupporterRepository, UserRepository],
    mock: [LoggingRepository],
  });
  return { ctx, sut: ctx.get(SupporterRepository) };
};

beforeAll(async () => {
  defaultDatabase = await getKyselyDB();
});

describe(SupporterRepository.name, () => {
  it('inserts a key once', async () => {
    const { ctx, sut } = setup();
    const { user } = await ctx.newUser();
    const keyId = `K${Date.now()}`;
    expect(await sut.insertKey({ keyId, key: 'GS1-A', userId: user.id })).toBe(true);
    expect(await sut.insertKey({ keyId, key: 'GS1-A', userId: user.id })).toBe(false);
    const keys = await sut.getKeys();
    expect(keys.filter((k) => k.keyId === keyId)).toHaveLength(1);
  });

  it('keeps the key when its member is deleted, without the member', async () => {
    const { ctx, sut } = setup();
    const { user } = await ctx.newUser();
    const keyId = `D${Date.now()}`;
    await sut.insertKey({ keyId, key: 'GS1-B', userId: user.id });
    await sut.createView({ userId: user.id, firstSeenAt: new Date(), design: 'A', flower: 0 });
    await defaultDatabase.deleteFrom('user').where('id', '=', user.id).execute();
    const keys = await sut.getKeys();
    expect(keys.find((k) => k.keyId === keyId)?.userId).toBeNull();
    expect(await sut.getView(user.id)).toBeUndefined();
  });

  it('creates a view once and updates it', async () => {
    const { ctx, sut } = setup();
    const { user } = await ctx.newUser();
    const first = await sut.createView({
      userId: user.id,
      firstSeenAt: new Date('2027-01-01'),
      design: 'B',
      flower: 0,
    });
    const again = await sut.createView({
      userId: user.id,
      firstSeenAt: new Date('2027-05-01'),
      design: 'C',
      flower: 2,
    });
    expect(again).toEqual(first);
    await sut.updateView(user.id, { notNowAt: new Date('2027-02-01'), gaveSmall: true });
    expect(await sut.getView(user.id)).toMatchObject({ design: 'B', gaveSmall: true });
  });

  // The service compares this with today's 'YYYY-MM-DD'; a Date back from the driver never matched, so the
  // design moved on at every opening instead of once a day.
  it('returns lastOpenedDay as the YYYY-MM-DD it stored', async () => {
    const { ctx, sut } = setup();
    const { user } = await ctx.newUser();
    await sut.createView({ userId: user.id, firstSeenAt: new Date(), design: 'A', flower: 0 });
    await sut.updateView(user.id, { lastOpenedDay: '2027-03-04' });
    const view = await sut.getView(user.id);
    expect(view?.lastOpenedDay).toBe('2027-03-04');
  });
});
