import { Body, Controller, Get, HttpCode, HttpStatus, Patch, Post } from '@nestjs/common';
import { ApiTags } from '@nestjs/swagger';
import { Endpoint, HistoryBuilder } from 'src/decorators.js';
import type { AuthDto } from 'src/dtos/auth.dto.js';
import { ApiTag, Permission } from 'src/enum.js';
import {
  NotificationDeviceCheckInDto,
  NotificationDeviceCheckInResponseDto,
  NotificationPreferencesResponseDto,
  NotificationPreferencesUpdateDto,
} from 'src/gallery/dtos/notification.dto.js';
import { NotificationSettingsService } from 'src/gallery/services/notification-settings.service.js';
import { Auth, Authenticated } from 'src/middleware/auth.guard.js';

// Mobile notification settings and device check-in (specs/2026-12-14-mobile-notifications-design.md, "API contract").
// These are the user's own settings, so they take the user preference permissions.
@ApiTags(ApiTag.Notifications)
@Controller('gallery/notifications')
export class GalleryNotificationController {
  constructor(private service: NotificationSettingsService) {}

  @Post('devices/check-in')
  @HttpCode(HttpStatus.OK)
  @Authenticated({ permission: Permission.UserPreferenceUpdate })
  @Endpoint({
    summary: 'Check in a notification device',
    description:
      "Records the calling session's phone and the notification permission the operating system grants it, or refreshes them. A phone checks in on every background run and foreground start; only users with a phone that allows notifications and checked in within 30 days get notifications. Needs a signed-in session: a request with an API key or a shared link gets a 400.",
    history: new HistoryBuilder().added('v1').beta('v1'),
  })
  checkInNotificationDevice(
    @Auth() auth: AuthDto,
    @Body() dto: NotificationDeviceCheckInDto,
  ): Promise<NotificationDeviceCheckInResponseDto> {
    return this.service.checkIn(auth, dto);
  }

  @Get('preferences')
  @Authenticated({ permission: Permission.UserPreferenceRead })
  @Endpoint({
    summary: 'Get notification preferences',
    description:
      "Lists every notification kind the server sends, with the user's value, the values it accepts and its default.",
    history: new HistoryBuilder().added('v1').beta('v1'),
  })
  getNotificationPreferences(@Auth() auth: AuthDto): Promise<NotificationPreferencesResponseDto> {
    return this.service.getPreferences(auth);
  }

  @Patch('preferences')
  @Authenticated({ permission: Permission.UserPreferenceUpdate })
  @Endpoint({
    summary: 'Update notification preferences',
    description:
      'Sets the given kinds to the given values and leaves the others as they are. An unknown kind or a value the kind does not accept rejects the request and changes nothing.',
    history: new HistoryBuilder().added('v1').beta('v1'),
  })
  updateNotificationPreferences(
    @Auth() auth: AuthDto,
    @Body() dto: NotificationPreferencesUpdateDto,
  ): Promise<NotificationPreferencesResponseDto> {
    return this.service.updatePreferences(auth, dto);
  }
}
