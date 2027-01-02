import { createZodDto } from '@immich/nestjs-standard-schema/zod';
import z from 'zod';

// GET /admin/scattered-people (specs/2026-12-22-scattered-people-design.md).
const ScatteredPersonSchema = z
  .object({
    id: z.string().describe('Person ID'),
    ownerId: z.string().describe('ID of the user whose library the person belongs to'),
    name: z.string().describe('Person name, empty when unnamed'),
    thumbnailFaceId: z.string().nullable().describe('Face to show for the person'),
    faceCount: z.int().min(0).describe('Number of detected faces assigned to the person'),
    averageDistance: z
      .number()
      .meta({ format: 'double' })
      .describe('Average distance of the sampled faces from their own centre'),
    medianFaceSize: z.int().min(0).describe('Median width of the sampled faces, in pixels of the preview image'),
  })
  .meta({ id: 'ScatteredPersonDto' });

const ScatteredPeopleResponseSchema = z
  .object({
    people: z.array(ScatteredPersonSchema).describe('Scattered people, most scattered first'),
    minFaces: z.int().describe('People with fewer detected faces than this are not checked'),
    minAverageDistance: z
      .number()
      .meta({ format: 'double' })
      .describe('A person is listed when their average distance is above this'),
  })
  .meta({ id: 'ScatteredPeopleResponseDto' });

export class ScatteredPeopleResponseDto extends createZodDto(ScatteredPeopleResponseSchema) {}
