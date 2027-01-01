export type Channel = 'red' | 'green' | 'blue';
export type Tones = Record<Channel | 'brightness', Uint32Array>;
export const CHANNELS: Channel[] = ['red', 'green', 'blue'];

/** How many pixels have each of the 256 tones, per channel and in brightness. */
export const countTones = (data: Uint8ClampedArray): Tones => {
  const tones: Tones = {
    red: new Uint32Array(256),
    green: new Uint32Array(256),
    blue: new Uint32Array(256),
    brightness: new Uint32Array(256),
  };
  for (let i = 0; i < data.length; i += 4) {
    if (data[i + 3] === 0) {
      continue;
    }
    tones.red[data[i]]++;
    tones.green[data[i + 1]]++;
    tones.blue[data[i + 2]]++;
    tones.brightness[Math.round(0.213 * data[i] + 0.715 * data[i + 1] + 0.072 * data[i + 2])]++;
  }
  return tones;
};

/**
A filled outline of the counts in a box of 256 by `height`. Heights are square roots, so a large even area does not
flatten everything else, and black and white themselves may be cut off for the same reason.
*/
export const tonePath = (counts: Uint32Array, height: number, highest: number) => {
  const points = Array.from(counts, (count, x) => {
    const y = height - Math.min(Math.sqrt(count / highest), 1) * height;
    return `L${x} ${y.toFixed(1)}`;
  });
  return `M0 ${height}${points.join('')}L255 ${height}Z`;
};

export const highestCount = (counts: Uint32Array[]) => Math.max(1, ...counts.flatMap((c) => [...c.slice(1, 255)]));
