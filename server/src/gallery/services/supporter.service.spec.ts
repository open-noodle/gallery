import { BadRequestException, NotFoundException } from '@nestjs/common';
import { SupporterService } from 'src/gallery/services/supporter.service.js';
import { readKeyFile, writeKeyFile } from 'src/gallery/utils/supporter-key-file.js';
import {
  SUPPORTER_PUBLIC_KEYS,
  dateToDay,
  encodeKey,
  recoveryCode,
  type SupporterKeyPayload,
} from 'src/gallery/utils/supporter-key.js';
import { clearConfigCache } from 'src/utils/config.js';
import { AuthFactory } from 'test/factories/auth.factory.js';
import { ServiceMocks, newTestService } from 'test/utils.js';

vi.mock('src/gallery/utils/supporter-key-file.js', () => ({ readKeyFile: vi.fn(), writeKeyFile: vi.fn() }));

let privateKey: CryptoKey;

/** A build without the built-in production key (a fork that strips it), for the duration of one test. */
const withoutBuiltInKeys = async (run: () => unknown) => {
  const saved = { ...SUPPORTER_PUBLIC_KEYS };
  for (const id of Object.keys(saved)) {
    delete SUPPORTER_PUBLIC_KEYS[Number(id)];
  }
  try {
    await run();
  } finally {
    Object.assign(SUPPORTER_PUBLIC_KEYS, saved);
  }
};

const makeKey = (overrides: Partial<SupporterKeyPayload> = {}) =>
  encodeKey(
    {
      version: 1,
      signingKeyId: 255,
      issuedDay: dateToDay(new Date()),
      months: 2,
      design: 'A',
      flower: 0,
      keyId: crypto.getRandomValues(new Uint8Array(8)),
      ...overrides,
    },
    privateKey,
  );

const view = (overrides = {}) => ({
  userId: 'user-1',
  firstSeenAt: new Date('2020-01-01'),
  notNowAt: null,
  design: 'B',
  flower: 0,
  lastOpenedDay: null,
  lastNudgeAt: null,
  gaveSmall: false,
  ...overrides,
});

describe(SupporterService.name, () => {
  let sut: SupporterService;
  let mocks: ServiceMocks;
  const auth = AuthFactory.create({ id: 'user-1' });

  beforeAll(async () => {
    const pair = (await crypto.subtle.generateKey({ name: 'Ed25519' }, true, ['sign', 'verify'])) as CryptoKeyPair;
    const raw = new Uint8Array(await crypto.subtle.exportKey('raw', pair.publicKey));
    privateKey = pair.privateKey;
    process.env.GALLERY_SUPPORTER_TEST_PUBLIC_KEYS = JSON.stringify({ 255: btoa(String.fromCodePoint(...raw)) });
  });

  beforeEach(() => {
    process.env.GALLERY_SUPPORTER_ENABLED = 'true';
    clearConfigCache();
    ({ sut, mocks } = newTestService(SupporterService));
    mocks.systemMetadata.get.mockResolvedValue({ server: { publicUsers: true } });
    mocks.supporter.getKeys.mockResolvedValue([]);
    mocks.supporter.getView.mockResolvedValue(view() as never);
    mocks.supporter.createView.mockImplementation((value) => Promise.resolve(view(value) as never));
    mocks.supporter.insertKey.mockResolvedValue(true);
    mocks.user.getList.mockResolvedValue([]);
    vi.mocked(readKeyFile).mockResolvedValue([]);
    vi.mocked(writeKeyFile).mockResolvedValue();
  });

  afterAll(() => {
    delete process.env.GALLERY_SUPPORTER_ENABLED;
    delete process.env.GALLERY_SUPPORTER_TEST_PUBLIC_KEYS;
  });

  it('is not found when switched off', async () => {
    process.env.GALLERY_SUPPORTER_ENABLED = 'false';
    await expect(sut.getState(auth)).rejects.toBeInstanceOf(NotFoundException);
    await expect(sut.redeem(auth, { key: 'x' })).rejects.toBeInstanceOf(NotFoundException);
    await expect(sut.notNow(auth)).rejects.toBeInstanceOf(NotFoundException);
    await expect(sut.opened(auth)).rejects.toBeInstanceOf(NotFoundException);
  });

  it('creates the view on the first visit with a random design', async () => {
    mocks.supporter.getView.mockResolvedValue(undefined);
    const state = await sut.getState(auth);
    expect(mocks.supporter.createView).toHaveBeenCalledWith(expect.objectContaining({ userId: 'user-1' }));
    expect(['A', 'B', 'C']).toContain(state.design);
    expect(state.checkoutUrl).toBe('https://supporter.opennoodle.de');
  });

  it('records the nudge so the next visit within two weeks has none', async () => {
    const state = await sut.getState(auth);
    expect(state.nudge).toBe(true);
    expect(mocks.supporter.updateView).toHaveBeenCalledWith('user-1', { lastNudgeAt: expect.any(Date) });
  });

  it('redeems a key, stores it with the member and writes the key file', async () => {
    const key = await makeKey();
    mocks.supporter.getKeys.mockResolvedValue([{ keyId: 'k', key, userId: 'user-1' }]);
    const state = await sut.redeem(auth, { key: ` ${key.toLowerCase()} ` });
    expect(mocks.supporter.insertKey).toHaveBeenCalledWith({
      keyId: expect.stringMatching(/^[0-9A-Z]{13}$/),
      key,
      userId: 'user-1',
    });
    expect(writeKeyFile).toHaveBeenCalledWith([key]);
    expect(state.badge).toBe('supporter');
  });

  it('redeem is idempotent', async () => {
    const key = await makeKey();
    mocks.supporter.insertKey.mockResolvedValue(false);
    await expect(sut.redeem(auth, { key })).resolves.toBeDefined();
  });

  it('invalid key is a 400 and writes nothing', async () => {
    await expect(sut.redeem(auth, { key: 'GS1-NOPE' })).rejects.toBeInstanceOf(BadRequestException);
    expect(mocks.supporter.insertKey).not.toHaveBeenCalled();
    expect(writeKeyFile).not.toHaveBeenCalled();
  });

  it('a gift under five euros counts as Not now for the giver', async () => {
    await sut.redeem(auth, { key: await makeKey({ months: 0 }) });
    expect(mocks.supporter.updateView).toHaveBeenCalledWith('user-1', { gaveSmall: true, notNowAt: expect.any(Date) });
  });

  it('not now is recorded for the caller only', async () => {
    await sut.notNow(auth);
    expect(mocks.supporter.updateView).toHaveBeenCalledWith('user-1', { notNowAt: expect.any(Date) });
  });

  it('opening the page on a new day moves to the next design', async () => {
    mocks.supporter.getView.mockResolvedValue(view({ design: 'B', lastOpenedDay: '2020-01-01' }) as never);
    await sut.opened(auth);
    expect(mocks.supporter.updateView).toHaveBeenCalledWith('user-1', {
      design: 'C',
      flower: expect.any(Number),
      lastOpenedDay: expect.any(String),
    });
  });

  it('opening the page again the same day keeps the design', async () => {
    const today = new Date().toISOString().slice(0, 10);
    mocks.supporter.getView.mockResolvedValue(view({ lastOpenedDay: today }) as never);
    await sut.opened(auth);
    expect(mocks.supporter.updateView).not.toHaveBeenCalled();
  });

  it('a key file that cannot be written does not fail a stored redeem', async () => {
    const key = await makeKey();
    mocks.supporter.getKeys.mockResolvedValue([{ keyId: 'k', key, userId: 'user-1' }]);
    vi.mocked(writeKeyFile).mockRejectedValue(new Error('S3 is down'));
    const state = await sut.redeem(auth, { key });
    expect(state.badge).toBe('supporter');
    expect(mocks.logger.warn).toHaveBeenCalled();
  });

  it('a key file that cannot be read does not stop the server starting', async () => {
    vi.mocked(readKeyFile).mockRejectedValue(new Error('S3 is down'));
    await expect(sut.onBootstrap()).resolves.toBeUndefined();
    expect(mocks.logger.warn).toHaveBeenCalled();
  });

  it('malformed test public keys are ignored, not thrown: with no other key the programme is simply off', async () => {
    const saved = process.env.GALLERY_SUPPORTER_TEST_PUBLIC_KEYS;
    process.env.GALLERY_SUPPORTER_TEST_PUBLIC_KEYS = '{not json';
    try {
      await withoutBuiltInKeys(() =>
        expect(sut.redeem(auth, { key: 'GS1-NOPE' })).rejects.toBeInstanceOf(NotFoundException),
      );
    } finally {
      process.env.GALLERY_SUPPORTER_TEST_PUBLIC_KEYS = saved;
    }
  });

  it('a test public key that is valid JSON but not a key is ignored, not a 500', async () => {
    const saved = process.env.GALLERY_SUPPORTER_TEST_PUBLIC_KEYS;
    const good = JSON.parse(saved!) as Record<string, string>;
    process.env.GALLERY_SUPPORTER_TEST_PUBLIC_KEYS = JSON.stringify({ ...good, 254: 'abc' });
    try {
      mocks.supporter.getKeys.mockResolvedValue([]);
      await expect(sut.redeem(auth, { key: await makeKey() })).resolves.toBeDefined();
    } finally {
      process.env.GALLERY_SUPPORTER_TEST_PUBLIC_KEYS = saved;
    }
  });

  it('the test variable only adds key 255: it cannot stand in for the production key id 1', async () => {
    const saved = process.env.GALLERY_SUPPORTER_TEST_PUBLIC_KEYS;
    const good = JSON.parse(saved!) as Record<string, string>;
    process.env.GALLERY_SUPPORTER_TEST_PUBLIC_KEYS = JSON.stringify({ ...good, 1: good['255'] });
    try {
      await expect(sut.redeem(auth, { key: await makeKey({ signingKeyId: 1 }) })).rejects.toThrow(
        'This is not a valid supporter key',
      );
    } finally {
      process.env.GALLERY_SUPPORTER_TEST_PUBLIC_KEYS = saved;
    }
  });

  it('is off (404) when switched on but no supporter key is configured, so no one is asked to pay', async () => {
    const saved = process.env.GALLERY_SUPPORTER_TEST_PUBLIC_KEYS;
    delete process.env.GALLERY_SUPPORTER_TEST_PUBLIC_KEYS;
    try {
      await withoutBuiltInKeys(() => expect(sut.getState(auth)).rejects.toBeInstanceOf(NotFoundException));
    } finally {
      process.env.GALLERY_SUPPORTER_TEST_PUBLIC_KEYS = saved;
    }
  });

  it('imports keys from file on boot', async () => {
    const good1 = await makeKey();
    const good2 = await makeKey();
    vi.mocked(readKeyFile).mockResolvedValue([good1, 'garbage', good2]);
    await sut.onBootstrap();
    expect(mocks.supporter.insertKey).toHaveBeenCalledTimes(2);
    expect(mocks.supporter.insertKey).toHaveBeenCalledWith(expect.objectContaining({ key: good1, userId: null }));
  });

  it('names supporters by member name when members can see each other', async () => {
    const key = await makeKey();
    mocks.supporter.getKeys.mockResolvedValue([{ keyId: 'k', key, userId: 'user-2' }]);
    mocks.user.getList.mockResolvedValue([{ id: 'user-2', name: 'Anna' }] as never);
    await expect(sut.getState(auth)).resolves.toMatchObject({ supporters: ['Anna'] });
    clearConfigCache();
    mocks.systemMetadata.get.mockResolvedValue({ server: { publicUsers: false } });
    await expect(sut.getState(auth)).resolves.toMatchObject({ supporters: [] });
  });

  it('uses the recovery code as key id', async () => {
    const keyId = new Uint8Array([9, 9, 9, 9, 9, 9, 9, 9]);
    await sut.redeem(auth, { key: await makeKey({ keyId }) });
    expect(mocks.supporter.insertKey).toHaveBeenCalledWith(expect.objectContaining({ keyId: recoveryCode(keyId) }));
  });
});
