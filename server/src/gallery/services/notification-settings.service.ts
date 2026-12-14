import { BadRequestException, Injectable } from '@nestjs/common';
import type { AuthDto } from 'src/dtos/auth.dto.js';
import type {
  NotificationDeviceCheckInDto,
  NotificationDeviceCheckInResponseDto,
  NotificationPreferencesResponseDto,
  NotificationPreferencesUpdateDto,
} from 'src/gallery/dtos/notification.dto.js';
import {
  planNotificationPreferencePatch,
  resolveNotificationPreferences,
} from 'src/gallery/utils/notification-kinds.js';
import {
  getEffectiveNotificationPreference,
  isUserEligibleForNotifications,
} from 'src/gallery/utils/notification-recipients.js';
import { BaseService } from 'src/services/base.service.js';

/**
Mobile notification settings (specs/2026-12-14-mobile-notifications-design.md): the phones' check-in, each user's
setting per kind, and the two questions every producer asks before writing a row for a user.
*/
@Injectable()
export class NotificationSettingsService extends BaseService {
  async checkIn(auth: AuthDto, dto: NotificationDeviceCheckInDto): Promise<NotificationDeviceCheckInResponseDto> {
    // A device is a signed-in session: an API key or a shared link has nothing that signing out would remove.
    if (!auth.session) {
      throw new BadRequestException('Notification check-in needs a signed-in session');
    }
    const { registeredAt } = await this.notificationSettingsRepository.checkIn(
      auth.session.id,
      dto.platform,
      dto.permission,
    );
    return { registeredAt: new Date(registeredAt).toISOString() };
  }

  async getPreferences(auth: AuthDto): Promise<NotificationPreferencesResponseDto> {
    const stored = await this.notificationSettingsRepository.getPreferences(auth.user.id);
    return { kinds: resolveNotificationPreferences(stored) };
  }

  /** Per key: kinds left out keep their value, so an older app never resets a kind it does not know. */
  async updatePreferences(
    auth: AuthDto,
    dto: NotificationPreferencesUpdateDto,
  ): Promise<NotificationPreferencesResponseDto> {
    const { errors, upserts, deletes } = planNotificationPreferencePatch(dto.values);
    if (errors.length > 0) {
      throw new BadRequestException(errors.join('; '));
    }
    await this.notificationSettingsRepository.updatePreferences(auth.user.id, upserts, deletes);
    return this.getPreferences(auth);
  }

  /**
  Whether a producer may write notification rows for this user: one of their sessions has a phone that allows
  notifications (or delivers them quietly) and checked in within the last 30 days.
  */
  isUserEligible(userId: string, now = new Date()): Promise<boolean> {
    return isUserEligibleForNotifications(this.notificationSettingsRepository, userId, now);
  }

  /** The user's value for a registered kind: the stored one, or the kind's default. */
  getEffectivePreference(userId: string, kind: string): Promise<string> {
    return getEffectiveNotificationPreference(this.notificationSettingsRepository, userId, kind);
  }
}
