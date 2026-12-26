import { createZodDto } from '@immich/nestjs-standard-schema/zod';
import z from 'zod';
import { AssetResponseSchema } from 'src/dtos/asset-response.dto.js';

const DescribeRequestSchema = z
  .object({
    text: z
      .string()
      .trim()
      .min(1)
      .max(300)
      .describe('What the photos should show: people, places, dates and anything else'),
    language: z
      .string()
      .max(35)
      .optional()
      .describe('Language the text is written in; English is always understood too'),
    look: z
      .string()
      .trim()
      .min(1)
      .max(300)
      .optional()
      .describe('Words of the text that say what can be seen, to search for in place of all that is left of it'),
    size: z.int().min(1).max(60).default(24).describe('Number of photos to return at most'),
  })
  .meta({ id: 'DescribeRequestDto' });

export enum DescribePartKind {
  Person = 'person',
  Place = 'place',
  Time = 'time',
  Favorite = 'favorite',
  Search = 'search',
}

const DescribePartSchema = z
  .object({
    kind: z.enum(DescribePartKind).describe('What was found').meta({ id: 'DescribePartKind' }),
    text: z.string().describe('The words it was found in'),
    label: z.string().describe('What they were taken for'),
    isUsed: z.boolean().describe('Whether the photos were chosen by it'),
    options: z.array(z.string()).optional().describe('The people it could be, when there is more than one'),
  })
  .meta({ id: 'DescribePartDto' });

const DescribeResponseSchema = z
  .object({
    title: z.string().describe('A name for what is made of the photos. Empty when nothing was understood'),
    parts: z.array(DescribePartSchema).describe('What was understood, in the order of the text'),
    assets: z
      .array(AssetResponseSchema)
      .describe('Photos that fit, the best first: any number of them from the start is spread over the whole time'),
  })
  .meta({ id: 'DescribeResponseDto' });

export class DescribeRequestDto extends createZodDto(DescribeRequestSchema) {}
export class DescribeResponseDto extends createZodDto(DescribeResponseSchema) {}
