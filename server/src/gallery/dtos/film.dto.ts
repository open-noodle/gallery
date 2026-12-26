import { createZodDto } from '@immich/nestjs-standard-schema/zod';
import z from 'zod';
import { FilmShapeSchema, FilmStatusSchema } from 'src/enum.js';
import { MAX_FILM_PHOTOS, MAX_HOLD, MIN_FILM_PHOTOS, MIN_HOLD } from 'src/gallery/utils/film.js';
import { JsonParsed } from 'src/validation.js';

export enum FilmFieldName {
  Music = 'music',
  Title = 'titlePicture',
}

const filePart = (description: string) =>
  z.any().optional().describe(description).meta({ type: 'string', format: 'binary' });

const FilmCreateSchema = z
  .object({
    // Sent as the text of a JSON array: a form has no arrays.
    assetIds: JsonParsed.pipe(z.array(z.uuidv4()).min(MIN_FILM_PHOTOS).max(MAX_FILM_PHOTOS)).describe(
      'The photos, in the order they are shown',
    ),
    shape: FilmShapeSchema,
    hold: z.coerce
      .number()
      .min(MIN_HOLD)
      .max(MAX_HOLD)
      .meta({ format: 'double' })
      .describe('Seconds each photo stays. With music, a whole number of its bars keeps the changes on the beat'),
    loopSamples: z.coerce
      .number()
      .int()
      .min(44_100)
      .max(44_100 * 600)
      .optional()
      .describe(
        'For music that is a loop: the length of one round in samples at 44.1 kHz. Without it a song plays once',
      ),
    title: z.string().trim().max(100).optional().describe('Names the file. What the film shows is the title picture'),
    // File parts never reach the request body; they are here for the API docs and the clients.
    [FilmFieldName.Music]: filePart('The music: an MP3, M4A, OGG, FLAC, WAV or AAC file'),
    [FilmFieldName.Title]: filePart('The title as a PNG with a transparent background, in the shape of the film'),
  })
  .meta({ id: 'FilmCreateDto' });

const FilmResponseSchema = z
  .object({
    id: z.uuidv4(),
    title: z.string(),
    status: FilmStatusSchema,
    assetId: z.uuidv4().nullable().describe('The finished film. Null until it is ready, and when it was deleted since'),
    createdAt: z.string().meta({ format: 'date-time' }),
  })
  .meta({ id: 'FilmResponseDto' });

export class FilmCreateDto extends createZodDto(FilmCreateSchema) {}
export class FilmResponseDto extends createZodDto(FilmResponseSchema) {}
