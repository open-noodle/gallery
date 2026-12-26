import {
  ADJUST_VALUES,
  NEUTRAL_IMAGE_ADJUST,
  type AdjustValue,
  type ImageAdjust,
} from '#lib/gallery/edit/image-adjust.ts';

type LookValues = Partial<Record<AdjustValue, number>>;

/**
One-tap looks. A look is only a set of slider values, so the server stores and draws nothing new, and every look can be
changed by hand afterwards. The names are the keys `editor_look_<id>`.
*/
export const LOOKS = {
  vivid: { contrast: 12, vibrance: 45, saturation: 8, shadows: 12 },
  warm: { warmth: 40, exposure: 4, vibrance: 12 },
  cool: { warmth: -38, contrast: 6, tint: 4 },
  golden: { warmth: 62, tint: 10, highlights: -25, shadows: 25, vignette: 18 },
  soft: { contrast: -16, shadows: 28, highlights: -18, fade: 22, exposure: 5 },
  film: { fade: 34, warmth: 14, contrast: 10, saturation: -14, highlights: -20 },
  faded: { fade: 68, saturation: -28, contrast: -8 },
  dramatic: { contrast: 34, highlights: -30, shadows: -10, saturation: -12, vignette: 38 },
  mono: { saturation: -100, contrast: 10 },
  noir: { saturation: -100, contrast: 46, shadows: -30, vignette: 55 },
} satisfies Record<string, LookValues>;

export type LookId = keyof typeof LOOKS;
export const LOOK_IDS = Object.keys(LOOKS) as LookId[];

/** A look at `strength` percent. It takes the place of the other sliders; a negative stays inverted. */
export const lookAdjust = (id: LookId, strength: number, invert = false): ImageAdjust => {
  const values: LookValues = LOOKS[id];
  const adjust: ImageAdjust = { ...NEUTRAL_IMAGE_ADJUST, invert };
  for (const key of Object.keys(ADJUST_VALUES) as AdjustValue[]) {
    // `+ 0` because -0 would count as a change.
    adjust[key] = Math.round(((values[key] ?? 0) * strength) / 100) + 0;
  }
  return adjust;
};
