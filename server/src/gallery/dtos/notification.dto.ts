import { createZodDto } from '@immich/nestjs-standard-schema/zod';
import z from 'zod';
import { NotificationDevicePermissionSchema, NotificationDevicePlatformSchema } from 'src/enum.js';

// Mobile notification settings and device check-in (specs/2026-12-14-mobile-notifications-design.md, "API contract").

const NotificationDeviceCheckInSchema = z
  .object({
    platform: NotificationDevicePlatformSchema,
    permission: NotificationDevicePermissionSchema,
  })
  .meta({ id: 'NotificationDeviceCheckInDto' });

const NotificationDeviceCheckInResponseSchema = z
  .object({
    registeredAt: z
      .string()
      .meta({ format: 'date-time' })
      .describe('When this session first checked in. A phone posts only notifications created after it.'),
  })
  .meta({ id: 'NotificationDeviceCheckInResponseDto' });

// Plain strings, not enums: a newer server may add kinds and values, and an older app must still read the list.
const NotificationPreferenceItemSchema = z
  .object({
    kind: z.string().describe('Notification kind, for example spaceNewAssets or memory'),
    value: z.string().describe("The user's value for this kind (the default when they never changed it)"),
    allowedValues: z.array(z.string()).describe('Values this kind accepts'),
    default: z.string().describe('Value of this kind for a user who never changed it'),
  })
  .meta({ id: 'NotificationPreferenceItemDto' });

const NotificationPreferencesResponseSchema = z
  .object({
    kinds: z.array(NotificationPreferenceItemSchema).describe('Every server-sourced notification kind'),
  })
  .meta({ id: 'NotificationPreferencesResponseDto' });

const NotificationPreferencesUpdateSchema = z
  .object({
    values: z
      .record(z.string(), z.string())
      .describe(
        'Kind to new value. Kinds left out keep their value. An unknown kind or a value the kind does not allow rejects the whole request.',
      ),
  })
  .meta({ id: 'NotificationPreferencesUpdateDto' });

export class NotificationDeviceCheckInDto extends createZodDto(NotificationDeviceCheckInSchema) {}
export class NotificationDeviceCheckInResponseDto extends createZodDto(NotificationDeviceCheckInResponseSchema) {}
export class NotificationPreferencesResponseDto extends createZodDto(NotificationPreferencesResponseSchema) {}
export class NotificationPreferencesUpdateDto extends createZodDto(NotificationPreferencesUpdateSchema) {}
