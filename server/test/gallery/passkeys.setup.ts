// Gallery forces passkeys off (src/gallery/utils/passkeys.ts). Upstream's specs test the passkey and config code with
// passkeys on, so they run without the policy; src/gallery/utils/passkeys.spec.ts unmocks it and tests it.
vi.mock('src/gallery/utils/passkeys.js', async (importOriginal) => ({
  ...(await importOriginal<typeof import('src/gallery/utils/passkeys.js')>()),
  applyGalleryPasskeyPolicy: () => {},
}));
