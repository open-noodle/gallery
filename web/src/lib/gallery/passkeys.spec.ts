import { galleryShowsPasskeySettings } from '#lib/gallery/passkeys.ts';
import { render } from 'vitest-browser-svelte';
import { page } from 'vitest/browser';
import AuthSettings from '../../routes/admin/system-settings/AuthSettings.svelte';

// The server forces passkeys off (server/src/gallery/utils/passkeys.ts); the admin form must not offer a switch that
// does nothing.

const mocks = vi.hoisted(() => {
  const config = {
    oauth: {
      enabled: false,
      autoLaunch: false,
      autoRegister: true,
      allowInsecureRequests: false,
      buttonText: 'Login with OAuth',
      clientId: '',
      clientSecret: '',
      defaultStorageQuota: null,
      issuerUrl: '',
      mobileOverrideEnabled: false,
      mobileRedirectUri: '',
      profileSigningAlgorithm: 'none',
      prompt: '',
      roleClaim: 'immich_role',
      scope: 'openid email profile',
      signingAlgorithm: 'RS256',
      storageLabelClaim: 'preferred_username',
      storageQuotaClaim: 'immich_quota',
      timeout: 30_000,
      tokenEndpointAuthMethod: 'client_secret_post',
      endSessionEndpoint: '',
      accountManagementUrl: '',
    },
    passkey: { enabled: false, domain: null, additionalDomains: [] },
    passwordLogin: { enabled: true },
  };
  return { config };
});

vi.mock(import('#lib/queries/client.js'), async (importOriginal) => ({
  ...(await importOriginal()),
  createPreloadedQuery: (() => ({
    get data() {
      return mocks.config;
    },
  })) as never,
}));

describe('passkey settings', () => {
  it('are switched off', () => {
    expect(galleryShowsPasskeySettings).toBe(false);
  });

  it('are not offered in the authentication settings', async () => {
    await render(AuthSettings);
    await expect.element(page.getByText('admin.password_settings')).toBeVisible();
    expect(page.getByText('admin.passkey_settings').all()).toHaveLength(0);
  });
});
