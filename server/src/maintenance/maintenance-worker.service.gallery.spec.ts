import { MaintenanceAction } from 'src/enum.js';
import { MaintenanceHealthRepository } from 'src/maintenance/maintenance-health.repository.js';
import { MaintenanceWebsocketRepository } from 'src/maintenance/maintenance-websocket.repository.js';
import { MaintenanceWorkerService } from 'src/maintenance/maintenance-worker.service.js';
import { DatabaseBackupService } from 'src/services/database-backup.service.js';
import { automock, getMocks } from 'test/utils.js';

describe(`${MaintenanceWorkerService.name} (gallery)`, () => {
  it('ends a FUTO Backups rollback in an error and restores nothing', async () => {
    const mocks = getMocks();
    const websocket = automock(MaintenanceWebsocketRepository, { args: [mocks.logger], strict: false });
    const databaseBackup = { restoreDatabaseBackup: vitest.fn() };
    const sut = new MaintenanceWorkerService(
      mocks.logger as never,
      mocks.app,
      mocks.config,
      mocks.systemMetadata as never,
      websocket,
      automock(MaintenanceHealthRepository, { args: [mocks.logger], strict: false }),
      mocks.storage as never,
      mocks.process,
      mocks.database as never,
      databaseBackup as unknown as DatabaseBackupService,
    );
    sut.mock({ active: true, action: MaintenanceAction.Start });

    await sut.setAction({
      action: MaintenanceAction.Rollback,
      rollbackRepositoryId: 'repository',
      rollbackSnapshotId: 'snapshot',
    });

    expect(websocket.clientSend).toHaveBeenLastCalledWith(
      'MaintenanceStatusV1',
      'public',
      expect.objectContaining({ action: MaintenanceAction.Rollback, task: 'error', error: expect.any(String) }),
    );
    expect(mocks.logger.error).toHaveBeenCalledOnce();
    expect(databaseBackup.restoreDatabaseBackup).not.toHaveBeenCalled();
  });
});
