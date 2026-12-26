import { createZodDto } from '@immich/nestjs-standard-schema/zod';
import z from 'zod';

/** The long edge of a drawing. A client draws a larger photo's at this size. */
export const MAX_DRAWING_EDGE = 4096;
/** Each of the two pictures, as base64. Together with the marks they stay under the 10 MB a request may have. */
const MAX_DRAWING_LENGTH = 4_500_000;
const MAX_MARKS = 1000;
const MAX_NUMBERS = 4000;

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
      .describe('How thick the lines are, or how large a text is, in thousandths of the long edge of the photo'),
    opacity: double().min(1).max(100).describe('How opaque it is, 1 to 100'),
    points: numbers(
      'Places as parts of the width and height of the photo before all its edits: x, y, x, y and so on. All points of a line drawn by hand; the two ends of a line or an arrow; two opposite corners of a box, an oval, a star, a bubble or a signature; the middle of a text; the middle of a magnifier and a point on its edge',
    ),
    text: z.string().max(500).optional().describe('What a text says'),
    font: MarkupFontSchema.optional(),
    filled: z.boolean().optional().describe('Whether a shape is filled, or a text has a background'),
    strokes: z
      .array(numbers('A line of the signature, as parts of its box: x, y, x, y and so on'))
      .max(200)
      .optional()
      .describe('The lines of a signature'),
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
  .object({ marks: z.array(MarkupMarkSchema).describe('Everything drawn on the photo, the lowest first') })
  .meta({ id: 'AssetMarkupResponseDto' });

export class AssetMarkupDto extends createZodDto(AssetMarkupSchema) {}
export class AssetMarkupResponseDto extends createZodDto(AssetMarkupResponseSchema) {}

export type MarkupMark = z.infer<typeof MarkupMarkSchema>;

/** What is drawn on a photo, with the pictures of it that the client made. */
export type Markup = { marks: MarkupMark[]; highlight: Buffer | null; ink: Buffer | null };
