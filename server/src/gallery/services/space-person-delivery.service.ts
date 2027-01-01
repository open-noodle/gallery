import { Injectable } from '@nestjs/common';
import { OnEvent, OnJob } from 'src/decorators.js';
import { ImmichWorker, JobName, JobStatus, QueueName } from 'src/enum.js';
import { SpacePersonRuleService } from 'src/gallery/services/space-person-rule.service.js';
import { isSpacePersonAutoAddEnabled } from 'src/gallery/utils/space-person-auto-add.js';
import { dispatchSpacePersonEvents } from 'src/gallery/utils/space-person-delivery.js';
import { BaseService } from 'src/services/base.service.js';
import type { JobOf } from 'src/types.js';

@Injectable()
export class SpacePersonDeliveryService extends BaseService {
  private dispatch(): Promise<void> {
    return dispatchSpacePersonEvents(this.spacePersonDeliveryRepository, this.jobRepository, this.logger);
  }

  @OnEvent({ name: 'AppBootstrap', workers: [ImmichWorker.Microservices] })
  async onBootstrap(): Promise<void> {
    this.cronRepository.create({
      name: JobName.SpacePersonDelivery,
      expression: '*/15 * * * * *',
      onTick: () => void this.dispatch(),
    });
    await this.dispatch();
  }

  @OnJob({ name: JobName.SpacePersonDelivery, queue: QueueName.BackgroundTask })
  async handleDelivery({ id }: JobOf<JobName.SpacePersonDelivery>): Promise<JobStatus> {
    const event = await this.spacePersonDeliveryRepository.get(id);
    if (!event) {
      return JobStatus.Skipped;
    }
    if (event.kind === 'evaluate' || event.kind === 'backfill') {
      if (!isSpacePersonAutoAddEnabled()) {
        await this.spacePersonDeliveryRepository.finish(id);
        return JobStatus.Skipped;
      }
      await BaseService.create(SpacePersonRuleService, this).evaluate(id);
      await dispatchSpacePersonEvents(
        this.spacePersonDeliveryRepository,
        this.jobRepository,
        this.logger,
        undefined,
        1,
      );
      return JobStatus.Success;
    }

    if (event.currentLink) {
      await this.jobRepository.queue({
        name: JobName.SharedSpaceFaceMatch,
        data: { spaceId: event.spaceId, assetId: event.assetId },
      });
    }
    await this.spacePersonDeliveryRepository.finish(id);
    return event.currentLink ? JobStatus.Success : JobStatus.Skipped;
  }
}
