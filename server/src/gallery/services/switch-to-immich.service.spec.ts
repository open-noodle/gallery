import { QueueMaintenanceRepository } from 'src/gallery/repositories/queue-maintenance.repository.js';
import { SwitchToImmichRepository } from 'src/gallery/repositories/switch-to-immich.repository.js';
import { SwitchRefusedError, SwitchToImmichService } from 'src/gallery/services/switch-to-immich.service.js';
import { getShippedMigrations } from 'src/gallery/utils/database-compatibility.js';
import { ConfigRepository } from 'src/repositories/config.repository.js';
import { ProcessRepository } from 'src/repositories/process.repository.js';
import { StorageRepository } from 'src/repositories/storage.repository.js';
import { DatabaseBackupService } from 'src/services/database-backup.service.js';

describe(SwitchToImmichService.name, () => {
  const counts = { assets: 1, spaces: 0, userGroups: 0, pets: 0, videoTrims: 0, imageAdjustments: 0 };
  const repository = {
    countOtherConnections: vitest.fn(),
    getRecordedMigrations: vitest.fn(),
    countS3Files: vitest.fn(),
    countGalleryData: vitest.fn(),
  };
  const service = new SwitchToImmichService(
    repository as unknown as SwitchToImmichRepository,
    {} as QueueMaintenanceRepository,
    {} as ConfigRepository,
    {} as ProcessRepository,
    {} as StorageRepository,
    {} as DatabaseBackupService,
  );

  beforeEach(async () => {
    repository.countOtherConnections.mockResolvedValue(0);
    repository.getRecordedMigrations.mockResolvedValue(await getShippedMigrations());
    repository.countS3Files.mockResolvedValue(0);
    repository.countGalleryData.mockResolvedValue(counts);
  });

  it('counts what it removes when nothing stands in the way', async () => {
    await expect(service.check()).resolves.toEqual(counts);
  });

  it('refuses while Gallery runs', async () => {
    repository.countOtherConnections.mockResolvedValue(3);
    await expect(service.check()).rejects.toThrow(SwitchRefusedError);
    await expect(service.check()).rejects.toThrow('docker compose stop');
  });

  it('refuses a database of another Gallery version', async () => {
    const { upstream, gallery } = await getShippedMigrations();
    repository.getRecordedMigrations.mockResolvedValue({ upstream, gallery: gallery.slice(0, -1) });
    await expect(service.check()).rejects.toThrow('last used by another Gallery version');
  });

  it('refuses a database that a newer Immich used since', async () => {
    const { upstream, gallery } = await getShippedMigrations();
    repository.getRecordedMigrations.mockResolvedValue({ upstream: [...upstream, '1899999999999-New'], gallery });
    await expect(service.check()).rejects.toThrow('Keep using that Immich');
  });

  it('refuses while files are in S3', async () => {
    repository.countS3Files.mockResolvedValue(7);
    await expect(service.check()).rejects.toThrow('7 files are stored in S3');
  });
});
