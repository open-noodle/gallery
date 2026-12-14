import { Injectable } from '@nestjs/common';
import { OnEvent, OnJob } from 'src/decorators.js';
import { mapNotification } from 'src/dtos/notification.dto.js';
import { JobName, JobStatus, QueueName } from 'src/enum.js';
import { NotificationKind } from 'src/gallery/utils/notification-kinds.js';
import {
  getEffectiveNotificationPreference,
  isUserEligibleForNotifications,
} from 'src/gallery/utils/notification-recipients.js';
import {
  queueSpaceNewAssetsNotifications,
  spaceNewAssetsNotification,
  wantsSpaceNewAssets,
} from 'src/gallery/utils/space-notifications.js';
import type { ArgOf } from 'src/repositories/event.repository.js';
import { BaseService } from 'src/services/base.service.js';
import type { JobOf } from 'src/types.js';

type Recipient = {
  userId: string;
  joinedAt: Date | string;
  lastViewedAt: Date | string | null;
  notifiedUpTo: Date | string | null;
  notifyNewAssets: boolean;
  notifyMutedUntil: Date | string | null;
};

const toDate = (value: Date | string | null): Date | null => (value ? new Date(value) : null);

/** greatest(notifiedUpTo, lastViewedAt), floored at joining so a new member hears about new photos, not the archive. */
const unseenSince = ({ joinedAt, lastViewedAt, notifiedUpTo }: Recipient): Date => {
  const times = [joinedAt, lastViewedAt, notifiedUpTo]
    .map((time) => toDate(time))
    .filter((time): time is Date => !!time);
  return new Date(Math.max(...times.map((time) => time.getTime())));
};

/**
New photos in a space (specs/2026-12-14-mobile-notifications-design.md, "Producers"). Adds with a human actor queue one
debounced job per space (QueueMaintenanceRepository.armSpaceNewAssetsJob); when it fires, each member who wants it and
has something new from others gets one immutable row in upstream's `notification` table, and the open web bell is
told through `on_notification`. Invites, opening a space, and leaving or deleting it are hooked in SharedSpaceService.
*/
@Injectable()
export class SpaceNotificationService extends BaseService {
  /** Adding photos to an album (owned ones, through upstream's album add) reaches each space showing that album. */
  @OnEvent({ name: 'AlbumAssetsAdd' })
  async onAlbumAssetsAdd({ albumId, assetIds }: ArgOf<'AlbumAssetsAdd'>): Promise<void> {
    if (assetIds.length === 0) {
      return;
    }
    try {
      const links = await this.sharedSpaceRepository.getSpacesLinkedToAlbum(albumId);
      await queueSpaceNewAssetsNotifications(
        this.jobRepository,
        links.filter((link) => link.showInTimeline).map((link) => link.spaceId),
      );
    } catch (error) {
      // A notification must never fail the album add.
      this.logger.error(`Failed to queue new-photo notifications for album ${albumId}: ${error}`);
    }
  }

  @OnJob({ name: JobName.SpaceNewAssetsNotify, queue: QueueName.Notification })
  async handleSpaceNewAssets({ spaceId }: JobOf<JobName.SpaceNewAssetsNotify>): Promise<JobStatus> {
    const space = await this.sharedSpaceRepository.getById(spaceId);
    if (!space) {
      return JobStatus.Skipped;
    }

    const now = new Date();
    // Current members only: someone removed between the add and this pass gets nothing.
    const recipients = await this.spaceNotificationRepository.getNewAssetsRecipients(spaceId);
    let failed = false;
    for (const recipient of recipients) {
      try {
        await this.notifyNewAssets({ id: space.id, name: space.name }, recipient, now);
      } catch (error) {
        failed = true;
        this.logger.error(`Failed to notify ${recipient.userId} about new photos in space ${spaceId}: ${error}`);
      }
    }
    return failed ? JobStatus.Failed : JobStatus.Success;
  }

  private async notifyNewAssets(space: { id: string; name: string }, recipient: Recipient, now: Date) {
    const { userId } = recipient;
    if (!wantsSpaceNewAssets(recipient, now)) {
      return;
    }
    if (!(await isUserEligibleForNotifications(this.notificationSettingsRepository, userId, now))) {
      return;
    }
    const kindValue = await getEffectiveNotificationPreference(
      this.notificationSettingsRepository,
      userId,
      NotificationKind.SpaceNewAssets,
    );
    if (kindValue !== 'on') {
      return;
    }

    const unseen = await this.spaceNotificationRepository.getUnseenAdditions(space.id, userId, unseenSince(recipient));
    if (unseen.count === 0 || !unseen.lastAddedAt) {
      // The member has already looked (or only they added): nothing to say.
      return;
    }

    const claimed = await this.spaceNotificationRepository.advanceNotifiedUpTo(
      space.id,
      userId,
      toDate(recipient.notifiedUpTo),
      unseen.lastAddedAt,
    );
    if (!claimed) {
      return;
    }

    const row = await this.notificationRepository.create(
      spaceNewAssetsNotification({
        userId,
        space,
        count: unseen.count,
        actors: unseen.actors,
        actorCount: unseen.actorCount,
      }),
    );
    this.websocketRepository.clientSend('on_notification', userId, mapNotification(row));
  }
}
