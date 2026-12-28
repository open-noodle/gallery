import { createZodDto } from '@immich/nestjs-standard-schema/zod';
import z from 'zod';

/** The long edge of a sticker. A client shrinks a larger picture first. */
export const MAX_STICKER_EDGE = 512;
export const MAX_STICKERS = 200;
const MAX_STICKER_LENGTH = 1_200_000;

const StickerCreateSchema = z
  .object({
    picture: z
      .base64()
      .max(MAX_STICKER_LENGTH)
      .describe(`A PNG, which may have transparency, at most ${MAX_STICKER_EDGE} pixels wide and high`),
  })
  .meta({ id: 'StickerCreateDto' });

const StickerResponseSchema = z
  .object({
    id: z.uuid().describe('Sticker ID'),
    createdAt: z.string().meta({ format: 'date-time' }).describe('When it was uploaded'),
  })
  .meta({ id: 'StickerResponseDto' });

export class StickerCreateDto extends createZodDto(StickerCreateSchema) {}
export class StickerResponseDto extends createZodDto(StickerResponseSchema) {}
