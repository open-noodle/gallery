import { describe, expect, it } from 'vitest';
import {
  coverage,
  dateToDay,
  dayToDate,
  decodeKey,
  encodeKey,
  importPublicKey,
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
