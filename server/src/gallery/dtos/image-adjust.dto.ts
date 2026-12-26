import { createZodDto } from '@immich/nestjs-standard-schema/zod';
import z from 'zod';

// -100..100 with 0 as "unchanged", the slider range of the web editor's Adjust panel. Each maps onto the CSS filter
// function of the same name (see src/gallery/utils/image-adjust.ts), which is what the editor previews with.
// The newer values below have no CSS function; the editor draws those itself.
const amount = (description: string) => z.number().meta({ format: 'double' }).min(-100).max(100).describe(description);

// Optional both ways: an app that does not send one of these keeps what is stored (see `mergeImageAdjust`), and an app
// that does not get one from an older server reads it as 0.
const newer = {
  highlights: amount('Highlights, -100 to 100 (0 = unchanged)').optional(),
  shadows: amount('Shadows, -100 to 100 (0 = unchanged)').optional(),
  warmth: amount('Warmth, -100 (blue) to 100 (yellow), 0 = unchanged').optional(),
  tint: amount('Tint, -100 (green) to 100 (magenta), 0 = unchanged').optional(),
  vibrance: amount('Vibrance, -100 to 100: saturation that spares strong colours (0 = unchanged)').optional(),
  fade: amount('Fade, 0 to 100: lifts black and dims white (0 = unchanged)').min(0).optional(),
  vignette: amount('Vignette, -100 (light corners) to 100 (dark corners), 0 = unchanged').optional(),
  straighten: z
    .number()
    .meta({ format: 'double' })
    .min(-45)
    .max(45)
    .describe('Degrees the photo is turned clockwise before its crop, enlarged to still fill its frame (0 = unchanged)')
    .optional(),
};

const AssetImageAdjustSchema = z
  .object({
    exposure: amount('Exposure, -100 to 100 (CSS brightness, 0 = unchanged)').default(0),
    contrast: amount('Contrast, -100 to 100 (CSS contrast, 0 = unchanged)').default(0),
    saturation: amount('Saturation, -100 to 100 (CSS saturate, 0 = unchanged)').default(0),
    invert: z.boolean().default(false).describe('Invert the colours, for scanned film negatives'),
    ...newer,
  })
  .meta({ id: 'AssetImageAdjustDto' });

const AssetImageAdjustResponseSchema = z
  .object({
    exposure: amount('Exposure, -100 to 100 (CSS brightness, 0 = unchanged)'),
    contrast: amount('Contrast, -100 to 100 (CSS contrast, 0 = unchanged)'),
    saturation: amount('Saturation, -100 to 100 (CSS saturate, 0 = unchanged)'),
    invert: z.boolean().describe('Invert the colours, for scanned film negatives'),
    ...newer,
  })
  .meta({ id: 'AssetImageAdjustResponseDto' });

export class AssetImageAdjustDto extends createZodDto(AssetImageAdjustSchema) {}
export class AssetImageAdjustResponseDto extends createZodDto(AssetImageAdjustResponseSchema) {}

export type ImageAdjust = Required<z.infer<typeof AssetImageAdjustResponseSchema>>;

export const NEUTRAL_IMAGE_ADJUST: ImageAdjust = Object.freeze({
  exposure: 0,
  contrast: 0,
  saturation: 0,
  invert: false,
  highlights: 0,
  shadows: 0,
  warmth: 0,
  tint: 0,
  vibrance: 0,
  fade: 0,
  vignette: 0,
  straighten: 0,
});

const keys = Object.keys(NEUTRAL_IMAGE_ADJUST) as (keyof ImageAdjust)[];

export const isNeutralImageAdjust = (adjust: ImageAdjust) =>
  keys.every((key) => adjust[key] === NEUTRAL_IMAGE_ADJUST[key]);

/** Whether the adjustment changes no pixel's colour: straightening alone keeps an HDR photo HDR. */
export const isNeutralColor = (adjust: ImageAdjust) => isNeutralImageAdjust({ ...adjust, straighten: 0 });

/**
What a PUT stores. Installed apps know only exposure, contrast, saturation and invert: a value they do not send keeps
what the web editor stored, so changing the exposure on a phone does not take the rest of a look away.
*/
export const mergeImageAdjust = (stored: ImageAdjust | undefined, dto: AssetImageAdjustDto): ImageAdjust => {
  const sent = Object.fromEntries(Object.entries(dto).filter(([, value]) => value !== undefined));
  return { ...NEUTRAL_IMAGE_ADJUST, ...stored, ...sent };
};
