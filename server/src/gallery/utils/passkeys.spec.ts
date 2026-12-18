import { SystemConfigService } from 'src/services/system-config.service.js';
import { mockEnvData } from 'test/repositories/config.repository.mock.js';
import { ServiceMocks, newTestService } from 'test/utils.js';

// The test setup lets upstream's specs run with passkeys on (test/gallery/passkeys.setup.ts); this spec checks the
// real policy.
vi.unmock('src/gallery/utils/passkeys.js');

describe('Gallery passkey policy', () => {
  let sut: SystemConfigService;
  let mocks: ServiceMocks;

  beforeEach(() => {
    ({ sut, mocks } = newTestService(SystemConfigService));
  });

  it('keeps passkeys off by default', async () => {
    mocks.systemMetadata.get.mockResolvedValue({});
    await expect(sut.getAdminConfig()).resolves.toMatchObject({ passkey: { enabled: false } });
  });

  it('keeps passkeys off when the database turns them on', async () => {
    mocks.systemMetadata.get.mockResolvedValue({ passkey: { enabled: true } });
    await expect(sut.getAdminConfig()).resolves.toMatchObject({ passkey: { enabled: false } });
  });

  it('keeps passkeys off when a config file turns them on', async () => {
    mocks.config.getEnv.mockReturnValue(mockEnvData({ configFile: 'immich-config.json' }));
    mocks.systemMetadata.readFile.mockResolvedValue(JSON.stringify({ passkey: { enabled: true } }));
    await expect(sut.getAdminConfig()).resolves.toMatchObject({ passkey: { enabled: false } });
  });

  it('keeps passkeys off when an environment variable turns them on', async () => {
    mocks.config.getEnv.mockReturnValue(mockEnvData({ configOverrides: { IMMICH_CONFIG_PASSKEY_ENABLED: 'true' } }));
    mocks.systemMetadata.get.mockResolvedValue({});
    await expect(sut.getAdminConfig()).resolves.toMatchObject({ passkey: { enabled: false } });
  });

  it('tells clients through the public config', async () => {
    mocks.systemMetadata.get.mockResolvedValue({ passkey: { enabled: true } });
    const config = await sut.getConfig({ withCache: false });
    expect(config.passkey.enabled).toBe(false);
  });
});
