import { JobName } from 'src/enum.js';
import type { SpacePersonDeliveryRepository } from 'src/gallery/repositories/space-person-delivery.repository.js';
import { isSpacePersonAutoAddEnabled } from 'src/gallery/utils/space-person-auto-add.js';
import type { JobRepository } from 'src/repositories/job.repository.js';
import type { LoggingRepository } from 'src/repositories/logging.repository.js';

export const dispatchSpacePersonEvents = async (
  repository: SpacePersonDeliveryRepository,
  jobs: Pick<JobRepository, 'queueAll'>,
  logger: Pick<LoggingRepository, 'error' | 'warn'>,
  ids?: string[],
  limit = 100,
): Promise<void> => {
  try {
    const events = await repository.claim(isSpacePersonAutoAddEnabled(), ids, limit);
    if (events.length === 0) {
      return;
    }
    if (events.some(({ attempts }) => attempts >= 5)) {
      logger.warn('Space person delivery backlog contains events with five or more attempts');
    }
    await jobs.queueAll(events.map(({ id }) => ({ name: JobName.SpacePersonDelivery, data: { id } })));
  } catch (error) {
    logger.error('Space person delivery failed. Unconsumed events will be retried.', error);
  }
};
