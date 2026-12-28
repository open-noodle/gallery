import { CreationLook } from '@immich/sdk';

// The looks of a creation as plain arithmetic on the pixels: Safari has no filters for a canvas.

type Look = {
  /** 1 leaves the colors, 0 is black and white. */
  saturation: number;
  /** 1 leaves it; around the middle gray. */
  contrast: number;
  /** Per channel: red, green, blue. */
  gain: [number, number, number];
  /** Added at the end, out of 255. */
  lift: [number, number, number];
};

export const LOOKS: Record<Exclude<CreationLook, CreationLook.None>, Look> = {
  [CreationLook.Golden]: { saturation: 1.15, contrast: 1.02, gain: [1.08, 1.01, 0.82], lift: [8, 3, 0] },
  [CreationLook.Film]: { saturation: 0.8, contrast: 0.88, gain: [1.02, 1, 0.94], lift: [10, 9, 12] },
  [CreationLook.Noir]: { saturation: 0, contrast: 1.22, gain: [1, 1, 1], lift: [0, 0, 0] },
  [CreationLook.Lively]: { saturation: 1.4, contrast: 1.06, gain: [1, 1, 1], lift: [2, 2, 2] },
  [CreationLook.Candy]: { saturation: 1.3, contrast: 0.97, gain: [1.05, 0.98, 1.07], lift: [14, 6, 14] },
};

/** Changes the pixels (red, green, blue, alpha) in place. */
export const applyLook = (pixels: Uint8ClampedArray, look: CreationLook) => {
  if (look === CreationLook.None) {
    return;
  }
  const { saturation, contrast, gain, lift } = LOOKS[look];
  for (let index = 0; index < pixels.length; index += 4) {
    const gray = pixels[index] * 0.299 + pixels[index + 1] * 0.587 + pixels[index + 2] * 0.114;
    for (let channel = 0; channel < 3; channel++) {
      const colored = gray + (pixels[index + channel] - gray) * saturation;
      pixels[index + channel] = ((colored - 128) * contrast + 128) * gain[channel] + lift[channel];
    }
  }
};
