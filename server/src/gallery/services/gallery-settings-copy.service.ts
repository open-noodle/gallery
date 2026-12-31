import { Injectable } from '@nestjs/common';
import { OnEvent } from 'src/decorators.js';
import { BootstrapEventPriority, DatabaseLock } from 'src/enum.js';
import { syncGallerySettingsCopy } from 'src/gallery/utils/gallery-settings-copy.js';
import { BaseService } from 'src/services/base.service.js';

@Injectable()
export class GallerySettingsCopyService extends BaseService {
  /**
  Puts back the settings a save in stock Immich erased. In every worker and right after the migrations: the job workers
  start at JobService priority, and the nightly pet job deletes named pets when the model setting has changed.
  */
  @OnEvent({ name: 'AppBootstrap', priority: BootstrapEventPriority.DatabaseService + 1 })
  async onBootstrap() {
    const restored = await this.databaseRepository.withLock(DatabaseLock.GetSystemConfig, () =>
      syncGallerySettingsCopy(this.systemMetadataRepository),
    );
    if (restored) {
      this.logger.log('Restored the Gallery settings that a settings save in Immich had removed');
    }
  }
}
