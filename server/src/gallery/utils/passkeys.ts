import { SystemConfig } from 'src/dtos/config.dto.js';

/**
Gallery keeps passkeys off until its apps support them, as Immich did in v3.4 (immich-33133): the native iOS and
Android apps have no passkey login yet. Forced off after every config layer, so neither the database, a config
file nor an environment variable turns them on. Existing passkeys stay stored and work again once this is true.
*/
export const galleryPasskeysEnabled = false;

export const applyGalleryPasskeyPolicy = (config: SystemConfig): void => {
  if (!galleryPasskeysEnabled) {
    config.passkey.enabled = false;
  }
};
