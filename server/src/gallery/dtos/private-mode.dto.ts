import { createZodDto } from '@immich/nestjs-standard-schema/zod';
import z from 'zod';
import { pinCodeRegex } from 'src/dtos/auth.dto.js';

// Private mode (specs/2026-12-27-private-mode-design.md, "Settings and API"). All fork endpoints and fields: no
// upstream schema changes, and every field a client reads is additive (rule 6).

/** The unlock choices, in minutes; null is "until I lock". */
export const PRIVATE_UNLOCK_CHOICES = [5, 15, 60] as const;
const UnlockMinutesSchema = z
  .int()
  .refine((value) => (PRIVATE_UNLOCK_CHOICES as readonly number[]).includes(value), 'Must be 5, 15 or 60')
  .nullable()
  .describe('How long an unlock lasts, in minutes (5, 15 or 60); null means until locked');

const AssetPrivateUpdateSchema = z
  .object({
    ids: z.array(z.uuidv4()).min(1).max(5000).describe('Asset IDs; the caller must own every one'),
    isPrivate: z.boolean().describe('Mark (true) or unmark (false)'),
  })
  .meta({ id: 'AssetPrivateUpdateDto' });

const PrivateModeResponseSchema = z
  .object({
    enabled: z.boolean().describe('Whether private mode is on for this user'),
    unlockMinutes: UnlockMinutesSchema,
    maxUnlockMinutes: UnlockMinutesSchema.describe(
      'The longest unlock the server allows, in minutes; null allows every choice, "until I lock" included',
    ),
    unlocked: z.boolean().describe('Whether this session currently shows private photos'),
    unlockedUntil: z
      .string()
      .nullable()
      .describe('When this session locks again (ISO 8601); null while locked or when unlocked until locked'),
    privateCount: z
      .int()
      .min(0)
      .nullable()
      .describe("Number of the user's photos marked private; null for an API key, which gets no count"),
    hasPinCode: z.boolean().describe('Whether the user has a PIN, which turning private mode on and unlocking need'),
  })
  .meta({ id: 'PrivateModeResponseDto' });

const PrivateModeUpdateSchema = z
  .object({
    enabled: z.boolean().optional().describe('Turn private mode on or off; off is refused while photos are private'),
    unlockMinutes: UnlockMinutesSchema.optional(),
  })
  .meta({ id: 'PrivateModeUpdateDto' });

const PrivateModeUnlockSchema = z
  .object({
    pinCode: z.string().regex(pinCodeRegex).describe('The Locked Folder PIN (6 digits)').meta({ example: '123456' }),
  })
  .meta({ id: 'PrivateModeUnlockDto' });

export enum PrivateModeReleaseTarget {
  Ordinary = 'ordinary',
  Locked = 'locked',
}

const PrivateModeReleaseSchema = z
  .object({
    to: z
      .enum(PrivateModeReleaseTarget)
      .describe(
        'ordinary: mark every private photo as not private; locked: move every private photo to the Locked Folder',
      )
      .meta({ id: 'PrivateModeReleaseTarget' }),
  })
  .meta({ id: 'PrivateModeReleaseDto' });

const PrivateModeAlbumResponseSchema = z
  .object({
    privateCount: z
      .int()
      .min(0)
      .describe(
        "How many of the caller's own private photos are in the album: a shared link to it, and the users it is shared with, never see them",
      ),
  })
  .meta({ id: 'PrivateModeAlbumResponseDto' });

export class AssetPrivateUpdateDto extends createZodDto(AssetPrivateUpdateSchema) {}
export class PrivateModeAlbumResponseDto extends createZodDto(PrivateModeAlbumResponseSchema) {}
export class PrivateModeResponseDto extends createZodDto(PrivateModeResponseSchema) {}
export class PrivateModeUpdateDto extends createZodDto(PrivateModeUpdateSchema) {}
export class PrivateModeUnlockDto extends createZodDto(PrivateModeUnlockSchema) {}
export class PrivateModeReleaseDto extends createZodDto(PrivateModeReleaseSchema) {}
