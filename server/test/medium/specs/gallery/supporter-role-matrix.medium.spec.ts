/**
Supporter programme ACTOR × SETTING × OPERATION matrix (CLAUDE.md rule 7). Expectations come from the truth table in
specs/2026-12-21-supporter-program-design.md, "Appendix: who can do what", not from the service. Goes through
SupporterService against a real database and checks the rows afterwards, so a refused call leaves no partial write.
Mutation-checked once: with the publicUsers check removed from computeSupporterState, the "names" column changes.
*/
import { Kysely } from 'kysely';
import { SystemMetadataKey } from 'src/enum.js';
import { SupporterRepository } from 'src/gallery/repositories/supporter.repository.js';
import { SupporterService } from 'src/gallery/services/supporter.service.js';
import { dateToDay, encodeKey } from 'src/gallery/utils/supporter-key.js';
import { ConfigRepository } from 'src/repositories/config.repository.js';
import { LoggingRepository } from 'src/repositories/logging.repository.js';
import { SystemMetadataRepository } from 'src/repositories/system-metadata.repository.js';
import { UserRepository } from 'src/repositories/user.repository.js';
import { DB } from 'src/schema/index.js';
import { clearConfigCache } from 'src/utils/config.js';
import { newMediumService } from 'test/medium.factory.js';
import { factory } from 'test/small.factory.js';
import { getKyselyDB } from 'test/utils.js';

vi.mock('src/gallery/utils/supporter-key-file.js', () => ({
  readKeyFile: vi.fn().mockResolvedValue([]),
  writeKeyFile: vi.fn().mockResolvedValue(undefined),
}));

let db: Kysely<DB>;
let privateKey: CryptoKey;

beforeAll(async () => {
  db = await getKyselyDB();
  const pair = (await crypto.subtle.generateKey({ name: 'Ed25519' }, true, ['sign', 'verify'])) as CryptoKeyPair;
  const raw = new Uint8Array(await crypto.subtle.exportKey('raw', pair.publicKey));
  privateKey = pair.privateKey;
  process.env.GALLERY_SUPPORTER_TEST_PUBLIC_KEYS = JSON.stringify({ 255: btoa(String.fromCodePoint(...raw)) });
});

afterAll(() => {
  delete process.env.GALLERY_SUPPORTER_ENABLED;
  delete process.env.GALLERY_SUPPORTER_TEST_PUBLIC_KEYS;
});

const ACTORS = ['admin', 'member', 'never signed in'] as const;
const OPERATIONS = ['state', 'redeem', 'redeem invalid', 'not now', 'opened'] as const;

const run = async (enabled: boolean, publicUsers: boolean) => {
  process.env.GALLERY_SUPPORTER_ENABLED = enabled ? 'true' : 'false';
  const { sut, ctx } = newMediumService(SupporterService, {
    database: db,
    real: [ConfigRepository, SupporterRepository, UserRepository, SystemMetadataRepository],
    mock: [LoggingRepository],
  });
  await db.deleteFrom('supporter_key').execute();
  await db.deleteFrom('supporter_view').execute();
  await ctx.get(SystemMetadataRepository).set(SystemMetadataKey.SystemConfig, { server: { publicUsers } } as never);
  clearConfigCache();

  const { user: admin } = await ctx.newUser({ isAdmin: true, name: 'Ada' });
  const { user: member } = await ctx.newUser({ name: 'Bea' });
  const { user: fresh } = await ctx.newUser({ name: 'Cid' });
  const { user: bystander } = await ctx.newUser({ name: 'Dee' });
  const users = { admin, member, 'never signed in': fresh };
  const grid: Record<string, Record<string, string>> = {};

  for (const actor of ACTORS) {
    grid[actor] = {};
    const auth = factory.auth({ user: users[actor] });
    for (const operation of OPERATIONS) {
      const before = await db.selectFrom('supporter_key').select('keyId').execute();
      try {
        switch (operation) {
          case 'state': {
            const state = await sut.getState(auth);
            grid[actor][operation] = `ok names=${state.supporters.join('+') || '-'}`;

            break;
          }
          case 'redeem': {
            const key = await encodeKey(
              {
                version: 1,
                signingKeyId: 255,
                issuedDay: dateToDay(new Date()),
                months: 1,
                design: 'A',
                flower: 0,
                keyId: crypto.getRandomValues(new Uint8Array(8)),
              },
              privateKey,
            );
            const state = await sut.redeem(auth, { key });
            grid[actor][operation] = `ok badge=${state.badge}`;

            break;
          }
          case 'redeem invalid': {
            await sut.redeem(auth, { key: 'GS1-INVALID' });
            grid[actor][operation] = 'ok';

            break;
          }
          case 'not now': {
            await sut.notNow(auth);
            grid[actor][operation] = 'ok';

            break;
          }
          default: {
            await sut.opened(auth);
            grid[actor][operation] = 'ok';
          }
        }
      } catch (error: any) {
        grid[actor][operation] = String(error?.status ?? error);
        const after = await db.selectFrom('supporter_key').select('keyId').execute();
        expect(after).toEqual(before);
      }
    }
  }

  // Writes touch only the caller's own row: the bystander never gets one, and notNowAt is set only for callers.
  expect(await db.selectFrom('supporter_view').select('userId').where('userId', '=', bystander.id).execute()).toEqual(
    [],
  );
  const views = await db.selectFrom('supporter_view').select(['userId', 'notNowAt']).execute();
  for (const row of views) {
    expect(Object.values(users).map((user) => user.id)).toContain(row.userId);
    expect(row.notNowAt).not.toBeNull();
  }
  return grid;
};

describe('supporter matrix', () => {
  it.each([
    [true, true],
    [true, false],
    [false, true],
  ])('enabled=%s publicUsers=%s', async (enabled, publicUsers) => {
    expect(await run(enabled, publicUsers)).toMatchSnapshot();
  });
});
