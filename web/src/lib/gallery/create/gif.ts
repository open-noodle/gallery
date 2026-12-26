// Writes an animated GIF. The native apps have the same arithmetic (gallery-android/fixtures/creations/creations.json), so a
// saved flipbook is the same file wherever it is made; browsers and Android have no encoder of their own.

/** Colors a GIF can have. */
const MOST_COLORS = 256;
/** Colors are counted and looked up with this many bits each. */
const BITS = 5;
const BINS = 1 << (3 * BITS);

/** Added before a color is looked up, so an even sky becomes a fine pattern instead of stripes. It is the same in every
frame, so what does not move does not flicker. */
const PATTERN = [0, 8, 2, 10, 12, 4, 14, 6, 3, 11, 1, 9, 15, 7, 13, 5].map((step) => step - 7);

type Pixels = { width: number; height: number; data: Uint8ClampedArray };
type Bin = { index: number; count: number; color: [number, number, number] };

const binOf = (red: number, green: number, blue: number) => ((red >> 3) << 10) | ((green >> 3) << 5) | (blue >> 3);

/** At most `size` colors for all frames together, by splitting the group of colors that is furthest from being one. */
export const paletteOf = (frames: Pixels[], size = MOST_COLORS): number[] => {
  const counts = new Float64Array(BINS);
  const sums = [new Float64Array(BINS), new Float64Array(BINS), new Float64Array(BINS)];
  for (const { data } of frames) {
    for (let at = 0; at < data.length; at += 4) {
      const bin = binOf(data[at], data[at + 1], data[at + 2]);
      counts[bin]++;
      sums[0][bin] += data[at];
      sums[1][bin] += data[at + 1];
      sums[2][bin] += data[at + 2];
    }
  }
  const mean = (sum: number, count: number) => Math.floor((2 * sum + count) / (2 * count));
  const all: Bin[] = [];
  for (const [index, count] of counts.entries()) {
    if (count === 0) {
      continue;
    }
    const color = [0, 1, 2].map((channel) => mean(sums[channel][index], count)) as Bin['color'];
    all.push({ index, count, color });
  }

  const boxOf = (bins: Bin[]) => {
    let total = 0;
    let [channel, range] = [0, 0];
    for (const { count } of bins) {
      total += count;
    }
    for (const candidate of [1, 0, 2]) {
      let [low, high] = [255, 0];
      for (const { color } of bins) {
        low = Math.min(low, color[candidate]);
        high = Math.max(high, color[candidate]);
      }
      if (high - low > range) {
        [channel, range] = [candidate, high - low];
      }
    }
    return { bins, total, channel, weight: total * range * range };
  };

  const boxes = [boxOf(all)];
  while (boxes.length < size) {
    let widest = 0;
    for (const [index, { weight }] of boxes.entries()) {
      if (weight > boxes[widest].weight) {
        widest = index;
      }
    }
    const { bins, total, channel, weight } = boxes[widest];
    if (weight === 0) {
      break;
    }
    const sorted = [...bins].sort(
      (left, right) => left.color[channel] - right.color[channel] || left.index - right.index,
    );
    let split = 0;
    let before = 0;
    do {
      before += sorted[split++].count;
    } while (split < sorted.length - 1 && 2 * (before + sorted[split].count) <= total);
    boxes[widest] = boxOf(sorted.slice(0, split));
    boxes.push(boxOf(sorted.slice(split)));
  }

  return boxes.flatMap(({ bins, total }) =>
    [0, 1, 2].map((channel) => {
      let sum = 0;
      for (const { count, color } of bins) {
        sum += count * color[channel];
      }
      return mean(sum, total);
    }),
  );
};

/** For every pixel the place of its color in the palette. */
export const indexPixels = (
  { width, height, data }: Pixels,
  palette: number[],
  /** Colors looked up before with this palette, to be used again for the next frame. */
  known = new Int16Array(BINS).fill(-1),
): Uint8Array => {
  const nearest = (bin: number) => {
    const [red, green, blue] = [((bin >> 10) << 3) + 4, (((bin >> 5) & 31) << 3) + 4, ((bin & 31) << 3) + 4];
    let [best, least] = [0, Number.MAX_SAFE_INTEGER];
    for (let color = 0; color * 3 < palette.length; color++) {
      const [r, g, b] = [red - palette[color * 3], green - palette[color * 3 + 1], blue - palette[color * 3 + 2]];
      const distance = 3 * r * r + 6 * g * g + b * b;
      if (distance < least) {
        [best, least] = [color, distance];
      }
    }
    return best;
  };
  const clamp = (value: number) => Math.max(0, Math.min(255, value));
  const indices = new Uint8Array(width * height);
  for (let index = 0; index < indices.length; index++) {
    const step = PATTERN[(Math.floor(index / width) % 4) * 4 + ((index % width) % 4)];
    const at = index * 4;
    const bin = binOf(clamp(data[at] + step), clamp(data[at + 1] + step), clamp(data[at + 2] + step));
    if (known[bin] < 0) {
      known[bin] = nearest(bin);
    }
    indices[index] = known[bin];
  }
  return indices;
};

/** The compression of GIF: codes of 9 to 12 bits for runs of colors seen before, in blocks of up to 255 bytes. */
export const compress = (indices: Uint8Array): Uint8Array => {
  const [clear, end] = [256, 257];
  // The code of a run with one more color, or 0.
  const longer = new Uint16Array(4096 * 256);
  // A code takes 12 bits at most and stands for one pixel at least; the rest is for clearing and the lengths of the blocks.
  const out = new Uint8Array(Math.ceil(indices.length * 1.6) + 64);
  let [size, block] = [1, 0];
  let [bits, held] = [0, 0];
  let [width, free] = [9, end + 1];

  const push = (byte: number) => {
    out[size++] = byte;
    if (size - block === 256) {
      out[block] = 255;
      block = size++;
    }
  };
  const put = (code: number) => {
    bits |= code << held;
    held += width;
    while (held >= 8) {
      push(bits & 255);
      bits >>>= 8;
      held -= 8;
    }
  };

  put(clear);
  let run = indices[0];
  for (let at = 1; at < indices.length; at++) {
    const color = indices[at];
    const key = run * 256 + color;
    if (longer[key] > 0) {
      run = longer[key];
      continue;
    }
    put(run);
    if (free === 4096) {
      put(clear);
      longer.fill(0);
      [width, free] = [9, end + 1];
    } else {
      longer[key] = free;
      if (free === 1 << width) {
        width++;
      }
      free++;
    }
    run = color;
  }
  put(run);
  if (free === 1 << width && width < 12) {
    width++;
  }
  put(end);
  if (held > 0) {
    push(bits & 255);
  }
  // An empty block is the end.
  out[block] = size - block - 1;
  return out.slice(0, out[block] === 0 ? size : size + 1);
};

/** The file: `order` says which frame is shown when, each for `delay` hundredths of a second, over and over. */
export const encodeGif = (frames: Pixels[], order: number[], delay: number): Uint8Array<ArrayBuffer> => {
  const [{ width, height }] = frames;
  const palette = paletteOf(frames);
  const known = new Int16Array(BINS).fill(-1);
  // A frame that is shown twice is compressed once.
  const images = frames.map((frame) => compress(indexPixels(frame, palette, known)));

  const short = (value: number) => [value & 255, value >> 8];
  const text = (value: string) => [...value].map((letter) => letter.codePointAt(0)!);
  const size = [...short(width), ...short(height)];
  const colors = [...palette, ...Array.from({ length: MOST_COLORS * 3 - palette.length }, () => 0)];
  const parts: ArrayLike<number>[] = [
    [...text('GIF89a'), ...size, 0xf7, 0, 0, ...colors],
    [0x21, 0xff, 11, ...text('NETSCAPE2.0'), 3, 1, 0, 0, 0],
  ];
  for (const frame of order) {
    parts.push([0x21, 0xf9, 4, 4, ...short(delay), 0, 0, 0x2c, 0, 0, 0, 0, ...size, 0, 8], images[frame]);
  }
  parts.push([0x3b]);

  const file = new Uint8Array(parts.reduce((sum, { length }) => sum + length, 0));
  let at = 0;
  for (const part of parts) {
    file.set(part, at);
    at += part.length;
  }
  return file;
};
