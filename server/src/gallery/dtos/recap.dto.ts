import { createZodDto } from '@immich/nestjs-standard-schema/zod';
import z from 'zod';
import { AssetTypeSchema } from 'src/enum.js';

const double = z.number().meta({ format: 'double' });
const day = z.string().describe('Local date, YYYY-MM-DD');

export class RecapYearParamDto extends createZodDto(
  z.object({ year: z.coerce.number().int().min(1800).max(9999) }).meta({ id: 'RecapYearParamDto' }),
) {}

const RecapAssetSchema = z
  .object({ id: z.uuid(), type: AssetTypeSchema, date: day, thumbhash: z.string().nullable() })
  .meta({ id: 'RecapAssetDto' });

const RecapPlaceSchema = z
  .object({
    country: z.string().nullable(),
    city: z.string().nullable(),
    latitude: double,
    longitude: double,
    count: z.int().describe('Photos taken there'),
    days: z.int().describe('Days with a photo there'),
    firstDate: day,
    years: z.array(z.int()).describe('Years with a photo there, oldest first'),
    distanceKm: z.int().nullable().describe('Distance from that year’s home, if known'),
    asset: RecapAssetSchema.nullable(),
  })
  .meta({ id: 'RecapPlaceDto' });

const RecapPersonSchema = z
  .object({
    id: z.uuid(),
    name: z.string(),
    isPet: z.boolean(),
    count: z.int().describe('Photos they are in'),
    days: z.int().describe('Days with a photo of them'),
    firstDate: day.describe('Date of the first photo of them in the whole library, YYYY-MM-DD'),
  })
  .meta({ id: 'RecapPersonDto' });

const RecapSpanSchema = z.object({ start: day, end: day, days: z.int() }).meta({ id: 'RecapSpanDto' });
const RecapPeriodSchema = z
  .object({
    period: z.int().describe('Month (1-12) in a year recap, year in the all-time recap'),
    count: z.int(),
    asset: RecapAssetSchema.nullable(),
  })
  .meta({ id: 'RecapPeriodDto' });

const RecapResponseSchema = z
  .object({
    year: z.int().nullable().describe('Null for the all-time recap'),
    pages: z
      .array(z.string())
      .describe('The pages worth showing, in order. Skip a name you do not know: later versions add pages'),
    count: z.int().describe('Photos and videos'),
    previousCount: z.int().nullable().describe('Count of the year before, or null when it has none'),
    videoCount: z.int(),
    videoSeconds: double,
    periods: z.array(RecapPeriodSchema).describe('Every month, or every year with a photo'),
    dayCount: z.int().describe('Days with a photo'),
    days: z.array(day).describe('The days with a photo. Empty in the all-time recap'),
    longestStreak: RecapSpanSchema.nullable(),
    longestBreak: RecapSpanSchema.nullable(),
    busiestDay: z
      .object({ date: day, count: z.int(), city: z.string().nullable(), asset: RecapAssetSchema.nullable() })
      .meta({ id: 'RecapBusiestDayDto' })
      .nullable(),
    hours: z.array(z.int()).describe('Photos per hour of the day, 24 numbers'),
    countries: z.array(z.string()).describe('Countries, the most photographed first'),
    cityCount: z.int(),
    distanceKm: z.int().describe('Straight-line distance between the places, in order'),
    tripCount: z.int(),
    home: RecapPlaceSchema.nullable(),
    places: z.array(RecapPlaceSchema).describe('The places with the most days, for the map'),
    furthest: RecapPlaceSchema.nullable(),
    newPlaces: z.array(RecapPlaceSchema).describe('Places never photographed before this year'),
    newPlaceCount: z.int(),
    returnedPlaces: z.array(RecapPlaceSchema).describe('Places photographed in several years. All-time recap only'),
    people: z.array(RecapPersonSchema).describe('Named people, the most photographed first'),
    peopleCount: z.int(),
    pets: z.array(RecapPersonSchema).describe('Named pets, the most photographed first'),
    newPeople: z.array(RecapPersonSchema).describe('People and pets first photographed this year'),
    newPeopleCount: z.int(),
    pair: z
      .object({ people: z.array(RecapPersonSchema), count: z.int(), asset: RecapAssetSchema.nullable() })
      .meta({ id: 'RecapPairDto' })
      .nullable(),
    biggestGroup: z.object({ people: z.int(), asset: RecapAssetSchema }).meta({ id: 'RecapGroupDto' }).nullable(),
    cameras: z.array(z.object({ name: z.string(), count: z.int() }).meta({ id: 'RecapCameraDto' })),
    milestones: z.array(z.object({ number: z.int(), asset: RecapAssetSchema }).meta({ id: 'RecapMilestoneDto' })),
    firstAsset: RecapAssetSchema.nullable(),
    lastAsset: RecapAssetSchema.nullable(),
    colors: z.array(z.string()).describe('Average colours of the period photos, #rrggbb'),
  })
  .meta({ id: 'RecapResponseDto' });

const RecapSummarySchema = z
  .object({ year: z.int(), count: z.int(), asset: RecapAssetSchema.nullable() })
  .meta({ id: 'RecapSummaryDto' });
const RecapListResponseSchema = z
  .object({
    years: z.array(RecapSummarySchema).describe('Years with enough photos for a recap, newest first'),
    allTimeCount: z.int().describe('Photos in the all-time recap, 0 when there is none'),
    since: day.nullable().describe('Date of the first photo, YYYY-MM-DD'),
  })
  .meta({ id: 'RecapListResponseDto' });

export class RecapResponseDto extends createZodDto(RecapResponseSchema) {}
export class RecapListResponseDto extends createZodDto(RecapListResponseSchema) {}
export type RecapAssetDto = z.infer<typeof RecapAssetSchema>;
export type RecapPlaceDto = z.infer<typeof RecapPlaceSchema>;
