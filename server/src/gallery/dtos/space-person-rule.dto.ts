import { createZodDto } from '@immich/nestjs-standard-schema/zod';
import z from 'zod';

const mode = z.enum(['review', 'automatic']).meta({ id: 'SpacePersonMode' });
const source = z.enum(['pending', 'preview']).meta({ id: 'SpacePersonSource' });
const profile = z.object({ personGroupId: z.uuid(), name: z.string() }).meta({ id: 'SpacePersonProfileDto' });
const match = z
  .strictObject({ assetId: z.uuid(), faceId: z.uuid(), faceUpdateId: z.uuid() })
  .meta({ id: 'SpacePersonMatchDto' });
const page = { cursor: z.string().max(512).optional(), limit: z.coerce.number().int().min(1).max(100).optional() };
const revision = z.uuid();
const rule = z
  .object({
    state: z.enum(['off', 'paused', 'active', 'needsSelection']).meta({ id: 'SpacePersonState' }),
    revision: revision.nullable(),
    mode,
    profile: profile.nullable(),
    enabledAt: z.iso.datetime().nullable(),
    pendingCount: z.int().nonnegative(),
    supportsIncludeExisting: z.boolean().optional().describe('This server can include existing photos at activation.'),
    existingRemaining: z.int().nonnegative().optional().describe('Existing photos still awaiting eligibility checks.'),
  })
  .meta({ id: 'SpacePersonRuleDto' });

export class SpacePersonParamDto extends createZodDto(z.object({ spaceId: z.uuid() })) {}
export class SpacePersonRuleDto extends createZodDto(rule) {}
export class SpacePersonRuleSetDto extends createZodDto(
  z
    .strictObject({
      expectedRevision: revision.nullable(),
      personGroupId: z.uuid(),
      includeExisting: z
        .boolean()
        .optional()
        .describe('Also share eligible existing photos once when activating automatic sharing.'),
      mode,
      state: z.literal('active').meta({ id: 'SpacePersonActiveState' }),
    })
    .meta({ id: 'SpacePersonRuleSetDto' }),
) {}
export class SpacePersonRuleRevisionDto extends createZodDto(
  z.strictObject({ expectedRevision: revision }).meta({ id: 'SpacePersonRuleRevisionDto' }),
) {}
export class SpacePersonProfilesQueryDto extends createZodDto(
  z.object({ ...page, search: z.string().trim().max(256).optional() }),
) {}
export class SpacePersonProfilesDto extends createZodDto(
  z.object({ items: z.array(profile), nextCursor: z.string().nullable() }).meta({ id: 'SpacePersonProfilesDto' }),
) {}
export class SpacePersonMatchesQueryDto extends createZodDto(z.object({ ...page, source })) {}
export class SpacePersonMatchesDto extends createZodDto(
  z
    .object({
      revision,
      items: z.array(match),
      nextCursor: z.string().nullable(),
    })
    .meta({ id: 'SpacePersonMatchesDto' }),
) {}
export class SpacePersonDecisionDto extends createZodDto(
  z
    .strictObject({
      expectedRevision: revision,
      source,
      action: z.enum(['approve', 'reject']).meta({ id: 'SpacePersonAction' }),
      items: z
        .array(match)
        .min(1)
        .max(100)
        .refine(
          (items) => new Set(items.map((item) => item.assetId.toLowerCase())).size === items.length,
          'Duplicate asset',
        ),
    })
    .meta({ id: 'SpacePersonDecisionDto' }),
) {}
export class SpacePersonDecisionsDto extends createZodDto(
  z
    .object({
      items: z.array(
        z.object({
          assetId: z.uuid(),
          result: z
            .enum(['published', 'rejected', 'alreadyProcessed', 'covered', 'stale', 'unavailable', 'conflict'])
            .meta({ id: 'SpacePersonResult' }),
        }),
      ),
    })
    .meta({ id: 'SpacePersonDecisionsDto' }),
) {}
export type SpacePersonMatch = z.infer<typeof match>;
export type SpacePersonResult = SpacePersonDecisionsDto['items'][number]['result'];
