import { describe, expect, it } from 'vitest';
import {
  SUPPORTER_PUBLIC_KEYS,
  coverage,
  dateToDay,
  dayToDate,
  decodeKey,
  encodeKey,
  importPublicKey,
  importPublicKeys,
  monthsFor,
  recoveryCode,
  type SupporterKeyPayload,
} from 'src/gallery/utils/supporter-key.js';

const day = (iso: string) => dateToDay(new Date(`${iso}T00:00:00Z`));

const makeKeys = async () => {
  const pair = (await crypto.subtle.generateKey({ name: 'Ed25519' }, true, ['sign', 'verify'])) as CryptoKeyPair;
  const raw = new Uint8Array(await crypto.subtle.exportKey('raw', pair.publicKey));
  return { privateKey: pair.privateKey, publicKeys: { 1: await importPublicKey(raw) } };
};

const payload = (overrides: Partial<SupporterKeyPayload> = {}): SupporterKeyPayload => ({
  version: 1,
  signingKeyId: 1,
  issuedDay: day('2027-01-10'),
  months: 2,
  design: 'C',
  flower: 3,
  keyId: new Uint8Array([1, 2, 3, 4, 5, 6, 7, 8]),
  ...overrides,
});

describe('monthsFor', () => {
  it.each([
    [3, 0],
    [4, 0],
    [5, 1],
    [10, 2],
    [30, 6],
    [49, 9],
    [50, 12],
    [100, 24],
  ])('%i euros gives %i months', (amount, months) => {
    expect(monthsFor(amount)).toBe(months);
  });
});

// The same fixed key is checked by the checkout that signs keys (open-noodle/platform,
// apps/supporter-checkout/test/compat.test.ts). If this fails, keys from the checkout would not verify here:
// change the format in both repos together.
describe('shared test vector', () => {
  const TEST_PRIVATE_KEY = 'MC4CAQAwBQYDK2VwBCIEICfWN+kChfFoDYaJJlIUjfjQ0zZMjL/eo0WVT34P1h84';
  const TEST_PUBLIC_KEY = 'X+tttLh/ti8NnvdLp5nYk3RyNznBKsUB78d4EUjolI8=';
  const VECTOR =
    'GS1-07ZG32R66C0G40R40M30E22AGG6YFJA5KZM05FDN2C9K6VDXM379RH4Z9RMD6V3V8X8RZMY642DRCYY26JYN1ZWY2SZ68ZSFARAJ7X4TBGFVTPEEHX13A98J8ER0A';
  const bytes = (base64: string) => Uint8Array.from(atob(base64), (c) => c.codePointAt(0)!);
  const payload: SupporterKeyPayload = {
    version: 1,
    signingKeyId: 255,
    issuedDay: day('2027-01-31'),
    months: 6,
    design: 'C',
    flower: 3,
    keyId: Uint8Array.from([1, 2, 3, 4, 5, 6, 7, 8]),
  };

  it('matches the shared test vector when signing', async () => {
    const privateKey = await crypto.subtle.importKey('pkcs8', bytes(TEST_PRIVATE_KEY), { name: 'Ed25519' }, false, [
      'sign',
    ]);
    expect(await encodeKey(payload, privateKey)).toBe(VECTOR);
  });

  it('reads the shared test vector', async () => {
    const decoded = await decodeKey(VECTOR, { 255: await importPublicKey(bytes(TEST_PUBLIC_KEY)) });
    expect(decoded).toEqual(payload);
  });
});

describe('encodeKey / decodeKey', () => {
  it('round trips and has the fixed length and prefix', async () => {
    const { privateKey, publicKeys } = await makeKeys();
    const text = await encodeKey(payload(), privateKey);
    expect(text).toHaveLength(129);
    expect(text.startsWith('GS1-')).toBe(true);
    expect(await decodeKey(text, publicKeys)).toEqual(payload());
  });

  it('is deterministic', async () => {
    const { privateKey } = await makeKeys();
    expect(await encodeKey(payload(), privateKey)).toBe(await encodeKey(payload(), privateKey));
  });

  it('rejects any changed character', async () => {
    const { privateKey, publicKeys } = await makeKeys();
    const text = await encodeKey(payload(), privateKey);
    for (const index of [4, 10, 20, 60, 128]) {
      const swapped = text[index] === '0' ? '1' : '0';
      expect(await decodeKey(text.slice(0, index) + swapped + text.slice(index + 1), publicKeys)).toBeNull();
    }
  });

  it('rejects an unknown signing key, bad prefix and garbage', async () => {
    const { privateKey, publicKeys } = await makeKeys();
    const text = await encodeKey(payload({ signingKeyId: 2 }), privateKey);
    expect(await decodeKey(text, publicKeys)).toBeNull();
    expect(await decodeKey('XX1-' + text.slice(4), publicKeys)).toBeNull();
    expect(await decodeKey('GS1-hello', publicKeys)).toBeNull();
    expect(await decodeKey('', publicKeys)).toBeNull();
  });

  it('accepts lower case and surrounding spaces when pasted', async () => {
    const { privateKey, publicKeys } = await makeKeys();
    const text = await encodeKey(payload(), privateKey);
    expect(await decodeKey(`  ${text.toLowerCase()}\n`, publicKeys)).toEqual(payload());
  });
});

describe('recoveryCode', () => {
  it('is 13 characters', () => {
    expect(recoveryCode(new Uint8Array(8))).toHaveLength(13);
  });
});

const endOf = (keys: Array<{ issuedDay: number; months: number }>) => coverage(keys).end?.toISOString().slice(0, 10);

describe('coverage', () => {
  it('stacks a gift given while active onto the end', () => {
    const result = coverage([
      { issuedDay: day('2027-01-10'), months: 2 },
      { issuedDay: day('2027-02-01'), months: 1 },
    ]);
    expect(result.end?.toISOString().slice(0, 10)).toBe('2027-04-10');
    expect(result.totalMonths).toBe(3);
  });

  it('starts a gift given after the end from its own date', () => {
    const result = coverage([
      { issuedDay: day('2027-05-01'), months: 1 },
      { issuedDay: day('2027-01-10'), months: 1 },
    ]);
    expect(result.end?.toISOString().slice(0, 10)).toBe('2027-06-01');
  });

  it('clamps to the end of a shorter month', () => {
    expect(
      coverage([{ issuedDay: day('2027-01-31'), months: 1 }])
        .end?.toISOString()
        .slice(0, 10),
    ).toBe('2027-02-28');
  });

  it('stacking short keys over a month end loses no days: two 1-month keys end like one 2-month key', () => {
    const jan31 = day('2027-01-31');
    expect(endOf([{ issuedDay: jan31, months: 2 }])).toBe('2027-03-31');
    expect(
      endOf([
        { issuedDay: jan31, months: 1 },
        { issuedDay: jan31, months: 1 },
      ]),
    ).toBe('2027-03-31');
    expect(
      endOf([
        { issuedDay: jan31, months: 1 },
        { issuedDay: day('2027-02-10'), months: 1 },
      ]),
    ).toBe('2027-03-31');
  });

  it('a key given on the last covered day stacks onto it', () => {
    const result = coverage([
      { issuedDay: day('2027-01-10'), months: 1 },
      { issuedDay: day('2027-02-10'), months: 1 },
    ]);
    expect(result.end?.toISOString().slice(0, 10)).toBe('2027-03-10');
  });

  it('ignores gifts under five euros', () => {
    expect(coverage([{ issuedDay: day('2027-01-10'), months: 0 }])).toEqual({ end: null, totalMonths: 0 });
  });

  it('converts days and dates both ways', () => {
    expect(dayToDate(day('2027-03-04')).toISOString().slice(0, 10)).toBe('2027-03-04');
  });
});

describe('production public key', () => {
  it('ships id 1 as a 32-byte Ed25519 key that imports for verify', async () => {
    expect(SUPPORTER_PUBLIC_KEYS[1]).toBe('oF+at8MQCz/oMLSQ5gMNMIrzz6Ky8xPUEAf7vcpG3P8=');
    expect(Buffer.from(SUPPORTER_PUBLIC_KEYS[1], 'base64')).toHaveLength(32);
    const keys = await importPublicKeys(SUPPORTER_PUBLIC_KEYS);
    expect(Object.keys(keys)).toEqual(['1']);
  });

  it('does not accept a key signed by the test key 255 as a production key', () => {
    expect(SUPPORTER_PUBLIC_KEYS[255]).toBeUndefined();
  });
});
