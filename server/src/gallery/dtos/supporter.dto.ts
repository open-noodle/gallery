import { createZodDto } from '@immich/nestjs-standard-schema/zod';
import z from 'zod';

// specs/2026-12-21-supporter-program-design.md, "API".
const SupporterStateResponseSchema = z
  .object({
    card: z.enum(['none', 'big', 'small', 'thanks']).describe('Which card the corner shows'),
    badge: z.enum(['none', 'supporter', 'past']).describe('The Storage card badge'),
    until: z.string().nullable().describe('Last covered day (YYYY-MM-DD) while supporter time is active'),
    endedOn: z.string().nullable().describe('Day the supporter time ended (YYYY-MM-DD)'),
    supporters: z.array(z.string()).describe('Names of members who gave, only when members can see each other'),
    anonymousSupporter: z.boolean().describe('Someone gave whose name is not shown'),
    design: z.enum(['A', 'B', 'C']).describe('The design this member sees today'),
    flower: z.int().min(0).max(4).describe('Flower version for design C, 0 otherwise'),
    nudge: z.boolean().describe('Play the nudge now'),
    isMine: z.boolean().describe('This member has given'),
    membersSeeEachOther: z.boolean().describe('Members can see each other (server.publicUsers), so they see who gave'),
    checkoutUrl: z.string().describe('Base URL of the checkout service'),
  })
  .meta({ id: 'SupporterStateResponseDto' });

const SupporterKeySchema = z
  .object({ key: z.string().min(1).max(200).describe('A supporter key, GS1-…') })
  .meta({ id: 'SupporterKeyDto' });

export class SupporterStateResponseDto extends createZodDto(SupporterStateResponseSchema) {}
export class SupporterKeyDto extends createZodDto(SupporterKeySchema) {}
