import { SUPPORTER_PUBLIC_KEYS, importPublicKeys } from 'src/gallery/utils/supporter-key.js';

/** The only id GALLERY_SUPPORTER_TEST_PUBLIC_KEYS may add: it must never stand in for a production key. */
const TEST_KEY_ID = 255;

/**
The programme is on only when it is switched on (validated by GalleryStorageEnvExtension, read straight from the
environment so the switch costs no upstream line) and this build can verify a key. Without a key every payment
would be refused at redeem, so the corner never asks.
*/
export const supporterEnabled = () =>
  process.env.GALLERY_SUPPORTER_ENABLED === 'true' &&
  (Object.keys(SUPPORTER_PUBLIC_KEYS).length > 0 || Object.keys(testPublicKeys()).length > 0);

export const supporterUrl = () => process.env.GALLERY_SUPPORTER_URL || 'https://supporter.opennoodle.de';

/**
The public keys this Gallery accepts. GALLERY_SUPPORTER_TEST_PUBLIC_KEYS ({"255":"<base64>"}) adds the test key for
the e2e and dev stacks only; it is never set in a release compose file. A key that will not import is skipped, so one
bad entry cannot take the endpoints down.
*/
export const supporterPublicKeys = async (): Promise<Record<number, CryptoKey>> => {
  const out: Record<number, CryptoKey> = {};
  for (const [id, base64] of Object.entries({ ...testPublicKeys(), ...SUPPORTER_PUBLIC_KEYS })) {
    try {
      Object.assign(out, await importPublicKeys({ [id]: base64 }));
    } catch {
      warnOnce(`supporter public key ${id} could not be imported; ignoring it`);
    }
  }
  return out;
};

const isRawPublicKey = (base64: unknown): base64 is string => {
  try {
    return typeof base64 === 'string' && atob(base64).length === 32;
  } catch {
    return false;
  }
};

const testPublicKeys = (): Record<number, string> => {
  const extra = process.env.GALLERY_SUPPORTER_TEST_PUBLIC_KEYS;
  if (!extra) {
    return {};
  }
  let parsed: unknown;
  try {
    parsed = JSON.parse(extra);
  } catch {
    warnOnce('GALLERY_SUPPORTER_TEST_PUBLIC_KEYS is not valid JSON; ignoring it');
    return {};
  }
  const key = (parsed as Record<string, unknown> | null)?.[TEST_KEY_ID];
  if (!isRawPublicKey(key)) {
    warnOnce(`GALLERY_SUPPORTER_TEST_PUBLIC_KEYS has no valid key ${TEST_KEY_ID}; ignoring it`);
    return {};
  }
  return { [TEST_KEY_ID]: key };
};

const warned = new Set<string>();
const warnOnce = (message: string) => {
  if (warned.has(message)) {
    return;
  }

  warned.add(message);
  console.warn(message);
};
