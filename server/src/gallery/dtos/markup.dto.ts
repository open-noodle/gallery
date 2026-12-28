import { createZodDto } from '@immich/nestjs-standard-schema/zod';
import z from 'zod';

/** The long edge of a drawing. A client draws a larger photo's at this size. */
export const MAX_DRAWING_EDGE = 4096;
/** Each of the two pictures, as base64. Together with the marks they stay under the 10 MB a request may have. */
const MAX_DRAWING_LENGTH = 4_500_000;
const MAX_MARKS = 1000;
/** Faces with a lens: each one bends a part of the photo at its full size. */
export const MAX_LENSES = 20;
/** Stickers of people on one photo, which keeps a copy of each. */
export const MAX_PICTURES = 20;
const MAX_NUMBERS = 4000;
/** One lens bends at most the two eyes, the face and the mouth. */
const MAX_BENDS = 4;

const MarkupKindSchema = z
  .enum([
    'pen',
    'highlighter',
    'pencil',
    'line',
    'arrow',
    'box',
    'oval',
    'star',
    'bubble',
    'text',
    'signature',
    'magnifier',
    'picture',
    'lens',
  ])
  .describe('What was drawn')
  .meta({ id: 'MarkupKind' });

const MarkupFontSchema = z
  .enum(['plain', 'round', 'serif', 'hand', 'typed'])
  .describe('The style of a text')
  .meta({ id: 'MarkupFont' });

const double = () => z.number().meta({ format: 'double' });
/** A mark may lie partly outside the photo. */
const numbers = (description: string) =>
  z
    .array(double().min(-4).max(5))
    .min(2)
    .max(MAX_NUMBERS)
    .refine(({ length }) => length % 2 === 0, 'Every place needs an x and a y')
    .describe(description);

const LensBendSchema = z
  .object({
    points: numbers(
      'The middle of the part and a place on its edge, as parts of the width and height of the photo before all its edits: x, y, x, y',
    ),
    across: double()
      .min(0.2)
      .max(4)
      .describe('How much is shown in the middle, towards that place: 0.5 is twice as large'),
    down: double().min(0.2).max(4).describe('The same beside it'),
  })
  .meta({ id: 'MarkupLensBend' });

const MarkupMarkSchema = z
  .object({
    kind: MarkupKindSchema,
    color: z
      .string()
      .regex(/^#[\da-f]{6}$/)
      .describe('The color, as #rrggbb in lower case'),
    width: double()
      .min(0.1)
      .max(1000)
      .describe(
        'How thick the lines are, how large a text is, or how long the longer side of a picture is, in thousandths of the long edge of the photo',
      ),
    opacity: double().min(1).max(100).describe('How opaque it is, 1 to 100'),
    points: numbers(
      'Places as parts of the width and height of the photo before all its edits: x, y, x, y and so on. All points of a line drawn by hand; the two ends of a line or an arrow; two opposite corners of a box, an oval, a star, a bubble or a signature; the middle of a text or a picture; the middle of a magnifier and a point on its edge; the left and the right eye under a lens',
    ),
    text: z.string().max(500).optional().describe('What a text says, or a lens with a text on it'),
    font: MarkupFontSchema.optional(),
    filled: z.boolean().optional().describe('Whether a shape is filled, or a text has a background'),
    strokes: z
      .array(numbers('A line of the signature, as parts of its box: x, y, x, y and so on'))
      .max(200)
      .optional()
      .describe('The lines of a signature'),
    picture: z.uuid().optional().describe('The sticker that a picture shows'),
    lens: z
      .string()
      .regex(/^[a-z][a-z_]{0,39}$/)
      .optional()
      .describe('Which lens is on the face. A client that does not know it must not change the drawing'),
    bends: z
      .array(LensBendSchema)
      .max(MAX_BENDS)
      .optional()
      .describe('The parts of the photo that a lens bends, one after the other. The server draws these'),
  })
  .meta({ id: 'MarkupMark' });

const drawing = (description: string) => z.base64().max(MAX_DRAWING_LENGTH).optional().describe(description);

const AssetMarkupSchema = z
  .object({
    marks: z
      .array(MarkupMarkSchema)
      .max(MAX_MARKS)
      .describe('Everything drawn on the photo, the lowest first, so that it can be changed later. None removes it'),
    highlight: drawing(
      'What the highlighter drew, which darkens the photo: a PNG with transparency that covers the whole photo before all its edits, at most 4096 pixels long',
    ),
    ink: drawing('Everything else that was drawn, without what a magnifier shows: a PNG like `highlight`'),
  })
  .meta({ id: 'AssetMarkupDto' });

const AssetMarkupResponseSchema = z
  .object({
    marks: z.array(MarkupMarkSchema).describe('Everything drawn on the photo, the lowest first'),
    pictures: z
      .array(
        z
          .object({ id: z.uuid().describe('Sticker ID'), data: z.base64().describe('The PNG file') })
          .meta({ id: 'MarkupPictureDto' }),
      )
      .optional()
      .describe('The stickers in the marks. The photo keeps them when their owner deletes them'),
  })
  .meta({ id: 'AssetMarkupResponseDto' });

const AssetMarkupFaceSchema = z
  .object({
    eyes: z
      .array(double())
      .describe(
        'The left and the right eye, as parts of the width and height of the photo before all its edits: x, y, x, y',
      ),
  })
  .meta({ id: 'AssetMarkupFaceDto' });

const AssetMarkupFacesSchema = z
  .object({ faces: z.array(AssetMarkupFaceSchema).describe('The largest first') })
  .meta({ id: 'AssetMarkupFacesResponseDto' });

export class AssetMarkupFacesResponseDto extends createZodDto(AssetMarkupFacesSchema) {}
export class AssetMarkupDto extends createZodDto(AssetMarkupSchema) {}
export class AssetMarkupResponseDto extends createZodDto(AssetMarkupResponseSchema) {}

export type MarkupMark = z.infer<typeof MarkupMarkSchema>;

/** What is drawn on a photo, with the pictures of it that the client made. */
export type Markup = { marks: MarkupMark[]; highlight: Buffer | null; ink: Buffer | null };
/** The stickers in the marks, by their id, as base64. */
export type MarkupPictures = Record<string, string>;
