import { SUPPORTER_PUBLIC_KEYS, importPublicKeys } from 'src/gallery/utils/supporter-key.js';

// Read straight from the environment (validated by GalleryStorageEnvExtension) so the switch costs no upstream line.
export const supporterEnabled = () => process.env.GALLERY_SUPPORTER_ENABLED === 'true';
export const supporterUrl = () => process.env.GALLERY_SUPPORTER_URL || 'https://supporter.opennoodle.de';

/**
The public keys this Gallery accepts. GALLERY_SUPPORTER_TEST_PUBLIC_KEYS ({"255":"<base64>"}) adds keys for the e2e
stack only; it is never set in a release compose file.
*/
export const supporterPublicKeys = () => {
  const extra = process.env.GALLERY_SUPPORTER_TEST_PUBLIC_KEYS;
  return importPublicKeys({ ...SUPPORTER_PUBLIC_KEYS, ...(extra && (JSON.parse(extra) as Record<number, string>)) });
};
