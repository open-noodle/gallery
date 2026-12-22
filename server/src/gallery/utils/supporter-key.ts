// Supporter keys (specs/2026-12-21-supporter-program-design.md, "The supporter key").
// The checkout that signs keys (open-noodle/platform, apps/supporter-checkout) keeps a copy of this file; the
// shared test vector in supporter-key.spec.ts pins the two together, so change the format in both repos.
// It must import nothing and use only Web APIs (no Buffer).

export type SupporterDesign = 'A' | 'B' | 'C';
export type SupporterFlower = 0 | 1 | 2 | 3 | 4;

export interface SupporterKeyPayload {
  version: 1;
  signingKeyId: number;
  /** Days since 2026-01-01 (UTC). */
  issuedDay: number;
  months: number;
  design: SupporterDesign;
  /** 0 = none (designs A and B), 1–4 = flower version in design C. */
  flower: SupporterFlower;
  /** 8 random bytes made at checkout; its base32 form is the recovery code. */
  keyId: Uint8Array;
}

/** Raw Ed25519 public keys (base64), by signing key id. Id 1 is the production key. */
export const SUPPORTER_PUBLIC_KEYS: Record<number, string> = {
  1: 'oF+at8MQCz/oMLSQ5gMNMIrzz6Ky8xPUEAf7vcpG3P8=',
};

export const KEY_PREFIX = 'GS1-';
const BODY_BYTES = 14;
const SIGNATURE_BYTES = 64;
const KEY_BYTES = BODY_BYTES + SIGNATURE_BYTES;
const EPOCH_MS = Date.UTC(2026, 0, 1);
const DAY_MS = 86_400_000;
const ALPHABET = '0123456789ABCDEFGHJKMNPQRSTVWXYZ';
const DESIGNS: SupporterDesign[] = ['A', 'B', 'C'];

export const monthsFor = (amountEur: number): number => {
  if (amountEur < 5) {
    return 0;
  }
  return amountEur < 50 ? Math.floor(amountEur / 5) : Math.floor((amountEur * 12) / 50);
};

export const dateToDay = (date: Date): number => Math.floor((date.getTime() - EPOCH_MS) / DAY_MS);
export const dayToDate = (day: number): Date => new Date(EPOCH_MS + day * DAY_MS);

/** Calendar months on UTC dates, the day clamped to the end of a shorter month. */
export const addMonths = (date: Date, months: number): Date => {
  const year = date.getUTCFullYear();
  const month = date.getUTCMonth() + months;
  const lastDay = new Date(Date.UTC(year, month + 1, 0)).getUTCDate();
  return new Date(Date.UTC(year, month, Math.min(date.getUTCDate(), lastDay)));
};

/**
The last day supporter time covers (UTC midnight; the whole of that day is covered), or null without any. A key given
on or before that day stacks: its months are added to the run's own start, not to an already clamped end, so 31 Jan +
1 month + 1 month ends on 31 Mar like 31 Jan + 2 months. A key given after a gap starts a new run on its own day.
*/
export const coverage = (keys: Array<{ issuedDay: number; months: number }>) => {
  let start: Date | null = null;
  let runMonths = 0;
  let end: Date | null = null;
  let totalMonths = 0;
  for (const key of [...keys].filter((k) => k.months > 0).sort((a, b) => a.issuedDay - b.issuedDay)) {
    const issued = dayToDate(key.issuedDay);
    if (!start || !end || issued > end) {
      start = issued;
      runMonths = 0;
    }
    runMonths += key.months;
    end = addMonths(start, runMonths);
    totalMonths += key.months;
  }
  return { end, totalMonths };
};

export const base32Encode = (bytes: Uint8Array): string => {
  let bits = 0;
  let value = 0;
  let out = '';
  for (const byte of bytes) {
    value = (value << 8) | byte;
    bits += 8;
    while (bits >= 5) {
      out += ALPHABET[(value >>> (bits - 5)) & 31];
      bits -= 5;
    }
  }
  if (bits > 0) {
    out += ALPHABET[(value << (5 - bits)) & 31];
  }
  return out;
};

/** Strict: unknown characters or non-zero padding bits return null. */
export const base32Decode = (text: string, byteLength: number): Uint8Array | null => {
  if (text.length !== Math.ceil((byteLength * 8) / 5)) {
    return null;
  }
  const out = new Uint8Array(byteLength);
  let bits = 0;
  let value = 0;
  let index = 0;
  for (const char of text) {
    const digit = ALPHABET.indexOf(char);
    if (digit === -1) {
      return null;
    }
    value = ((value << 5) | digit) & 0xff_ff;
    bits += 5;
    if (!(bits >= 8)) {
      continue;
    }

    if (index < byteLength) {
      out[index++] = (value >>> (bits - 8)) & 0xff;
    }
    bits -= 8;
  }
  return (value & ((1 << bits) - 1)) === 0 ? out : null;
};

export const recoveryCode = (keyId: Uint8Array): string => base32Encode(keyId);
export const keyIdFromRecoveryCode = (code: string): Uint8Array | null => base32Decode(code.trim().toUpperCase(), 8);

const body = (payload: SupporterKeyPayload): Uint8Array => {
  const bytes = new Uint8Array(BODY_BYTES);
  bytes[0] = payload.version;
  bytes[1] = payload.signingKeyId;
  bytes[2] = (payload.issuedDay >> 8) & 0xff;
  bytes[3] = payload.issuedDay & 0xff;
  bytes[4] = payload.months;
  bytes[5] = ((DESIGNS.indexOf(payload.design) + 1) << 4) | payload.flower;
  bytes.set(payload.keyId, 6);
  return bytes;
};

export const importPublicKey = (raw: Uint8Array): Promise<CryptoKey> =>
  crypto.subtle.importKey('raw', raw as BufferSource, { name: 'Ed25519' }, false, ['verify']);

export const importPublicKeys = async (keys: Record<number, string>): Promise<Record<number, CryptoKey>> => {
  const out: Record<number, CryptoKey> = {};
  for (const [id, base64] of Object.entries(keys)) {
    out[Number(id)] = await importPublicKey(Uint8Array.from(atob(base64), (c) => c.codePointAt(0)!));
  }
  return out;
};

export const encodeKey = async (payload: SupporterKeyPayload, privateKey: CryptoKey): Promise<string> => {
  const head = body(payload);
  const signature = new Uint8Array(await crypto.subtle.sign({ name: 'Ed25519' }, privateKey, head as BufferSource));
  const all = new Uint8Array(KEY_BYTES);
  all.set(head);
  all.set(signature, BODY_BYTES);
  return KEY_PREFIX + base32Encode(all);
};

export const decodeKey = async (
  text: string,
  publicKeys: Record<number, CryptoKey>,
): Promise<SupporterKeyPayload | null> => {
  const clean = text.trim().toUpperCase();
  if (!clean.startsWith(KEY_PREFIX)) {
    return null;
  }
  const all = base32Decode(clean.slice(KEY_PREFIX.length), KEY_BYTES);
  if (!all || all[0] !== 1) {
    return null;
  }
  const publicKey = publicKeys[all[1]];
  const designIndex = (all[5] >> 4) - 1;
  const flower = all[5] & 0x0f;
  if (!publicKey || designIndex < 0 || designIndex > 2 || flower > 4) {
    return null;
  }
  const head = all.slice(0, BODY_BYTES);
  const valid = await crypto.subtle.verify(
    { name: 'Ed25519' },
    publicKey,
    all.slice(BODY_BYTES) as BufferSource,
    head as BufferSource,
  );
  if (!valid) {
    return null;
  }
  return {
    version: 1,
    signingKeyId: all[1],
    issuedDay: (all[2] << 8) | all[3],
    months: all[4],
    design: DESIGNS[designIndex],
    flower: flower as SupporterFlower,
    keyId: head.slice(6, 14),
  };
};
