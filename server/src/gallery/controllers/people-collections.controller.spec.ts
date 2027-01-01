import request from 'supertest';
import { UserAdminController } from 'src/controllers/user-admin.controller.js';
import { UserController } from 'src/controllers/user.controller.js';
import { UserAdminService } from 'src/services/user-admin.service.js';
import { UserService } from 'src/services/user.service.js';
import { AuthFactory } from 'test/factories/auth.factory.js';
import { UserFactory } from 'test/factories/user.factory.js';
import { authStub } from 'test/fixtures/auth.stub.js';
import { newUuid, newUuids } from 'test/small.factory.js';
import { ControllerContext, controllerSetup, newTestService } from 'test/utils.js';

const preferences = '/users/me/preferences';
const alice = newUuid();
const bob = `person:${newUuid()}`;
const carol = `space-person:${newUuid()}`;
const pair = { name: 'Friends', personIds: [alice, bob] };
const group = { name: 'Family', personIds: [alice, bob, carol] };
const maximum = newUuids().map((id, index) => ({ name: `Pair ${index}`, personIds: [alice, id] }));

describe('Saved people collections', () => {
  const owner = UserFactory.create({ id: newUuid() });
  const user = newTestService(UserService);
  const admin = newTestService(UserAdminService);
  let ctx: ControllerContext;

  beforeAll(async () => {
    ctx = await controllerSetup(
      [UserController, UserAdminController],
      [
        { provide: UserService, useValue: user.sut },
        { provide: UserAdminService, useValue: admin.sut },
      ],
    );
    return () => ctx.close();
  });

  beforeEach(() => {
    ctx.reset();
    ctx.authenticate.mockResolvedValue(AuthFactory.create(owner));
    admin.mocks.user.get.mockResolvedValue(owner);
    admin.mocks.user.getAdminIds.mockResolvedValue([authStub.admin.user.id]);
    let metadata: Awaited<ReturnType<typeof user.mocks.user.getMetadata>> = [];
    for (const { mocks } of [user, admin]) {
      mocks.user.getMetadata.mockImplementation(() => Promise.resolve(structuredClone(metadata)));
      mocks.user.upsertMetadata.mockClear().mockImplementation((id, item) => {
        expect(id).toBe(owner.id);
        metadata = [structuredClone(item)];
        return Promise.resolve();
      });
    }
  });

  it('starts empty and round-trips trimmed names and all three forms of Photos filter IDs', async () => {
    const api = request(ctx.getHttpServer());
    const initial = await api.get(preferences).expect(200);
    expect(initial.body).toMatchObject({ people: { collections: [] } });

    const saved = await api
      .patch(preferences)
      .send({ people: { collections: [{ ...group, name: '  Family  ' }] } })
      .expect(200);
    expect(saved.body).toMatchObject({ people: { collections: [group] } });

    const loaded = await api.get(preferences).expect(200);
    expect(loaded.body).toMatchObject({ people: { collections: [group] } });
  });

  it('keeps collections on partial updates and replaces the whole list when supplied, including clearing it', async () => {
    const api = request(ctx.getHttpServer());
    await api
      .patch(preferences)
      .send({ people: { collections: [group, pair] } })
      .expect(200);
    await api
      .patch(preferences)
      .send({ people: { minimumFaces: 7 } })
      .expect(200);
    const loaded = await api.get(preferences).expect(200);
    expect(loaded.body).toMatchObject({ people: { minimumFaces: 7, collections: [group, pair] } });

    for (const collections of [[pair], []]) {
      await api.patch(preferences).send({ people: { collections } }).expect(200);
      const result = await api.get(preferences).expect(200);
      expect(result.body).toMatchObject({ people: { minimumFaces: 7, collections } });
    }
  });

  it('keeps collections private and unchanged when an admin reads or updates the user preferences', async () => {
    const api = request(ctx.getHttpServer());
    const route = `/admin/users/${owner.id}/preferences`;
    await api
      .patch(preferences)
      .send({ people: { collections: [group] } })
      .expect(200);

    ctx.authenticate.mockResolvedValue(authStub.admin);
    const loaded = await api.get(route).expect(200);
    const updated = await api
      .patch(route)
      .send({ people: { minimumFaces: 8, collections: [pair] } })
      .expect(200);
    for (const response of [loaded, updated]) {
      expect(response.body).not.toHaveProperty('people.collections.0');
    }

    ctx.authenticate.mockResolvedValue(AuthFactory.create(owner));
    const result = await api.get(preferences).expect(200);
    expect(result.body).toMatchObject({ people: { minimumFaces: 8, collections: [group] } });
  });

  it('accepts 100 collections, names of 1 and 100 characters and up to 20 people', async () => {
    const collections = [
      { ...pair, name: 'A' },
      { name: 'B'.repeat(100), personIds: newUuids().slice(0, 20) },
      ...maximum.slice(2),
    ];
    const result = await request(ctx.getHttpServer()).patch(preferences).send({ people: { collections } }).expect(200);
    expect(result.body).toMatchObject({ people: { collections } });
  });

  it.each([
    { reason: 'a null list', collections: null },
    { reason: 'a blank name', collections: [{ ...pair, name: ' '.repeat(3) }] },
    { reason: 'a 101-character name', collections: [{ ...pair, name: 'a'.repeat(101) }] },
    { reason: 'one person', collections: [{ ...pair, personIds: [alice] }] },
    { reason: '21 people', collections: [{ ...pair, personIds: newUuids().slice(0, 21) }] },
    { reason: 'a repeated ID', collections: [{ ...pair, personIds: [bob, bob] }] },
    { reason: 'a repeated personal profile', collections: [{ ...pair, personIds: [alice, `person:${alice}`] }] },
    { reason: 'an unknown prefix', collections: [{ ...pair, personIds: [alice, `asset:${newUuid()}`] }] },
    { reason: 'an invalid UUID', collections: [{ ...pair, personIds: [alice, 'space-person:invalid'] }] },
    { reason: 'a reordered duplicate', collections: [pair, { name: 'Twins', personIds: [bob, `person:${alice}`] }] },
    { reason: '101 collections', collections: [...maximum, group] },
  ])('rejects $reason before saving any preferences', async ({ collections }) => {
    await request(ctx.getHttpServer())
      .patch(preferences)
      .send({ people: { minimumFaces: 5, collections } })
      .expect(400);
    expect(user.mocks.user.upsertMetadata).not.toHaveBeenCalled();
  });
});
