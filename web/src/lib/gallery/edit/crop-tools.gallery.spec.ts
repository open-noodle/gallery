import { CROP_GUIDES, guidePath } from '#lib/gallery/edit/crop-guides.ts';
import { cropTools } from '#lib/gallery/edit/crop-tools.svelte.ts';
import { imageAdjustManager } from '#lib/gallery/edit/image-adjust-manager.svelte.ts';
import { findStraighten, straightenStyle, straightenZoom } from '#lib/gallery/edit/straighten.ts';
import { transformManager } from '#lib/managers/edit/transform-manager.svelte.ts';
import cases from '../../../../../native/crates/native_core/tests/fixtures/straighten.csv?raw';

// The crop's state imports its types from the manager that imports it: without this the test starts in the middle.
vi.mock('#lib/managers/edit/edit-manager.svelte.ts', () => ({}));

/** Black and white halves that meet in a line through the middle, `lean` degrees clockwise from level. */
const horizon = (lean: number) => {
  const [width, height] = [320, 240];
  const image = new ImageData(width, height);
  const slope = Math.tan((lean * Math.PI) / 180);
  for (let i = 0; i < width * height; i++) {
    const [x, y] = [(i % width) - width / 2, Math.floor(i / width) - height / 2];
    // Half-covered pixels are gray, as in a photo.
    const light = 255 * Math.min(Math.max(y - x * slope + 0.5, 0), 1);
    image.data.set([light, light, light, 255], i * 4);
  }
  return image;
};
/** The same from left to right, for a wall. */
const upright = (image: ImageData) => {
  const { width, height, data } = image;
  const turned = new ImageData(height, width);
  for (let i = 0; i < width * height; i++) {
    const [x, y] = [i % width, Math.floor(i / width)];
    turned.data.set(data.subarray(i * 4, i * 4 + 4), (x * height + (height - 1 - y)) * 4);
  }
  return turned;
};

describe('straightenStyle', () => {
  // The server's Rust and TypeScript tests run the same file.
  const rows = cases
    .trim()
    .split('\n')
    .slice(1)
    .map((row) => row.split(',').map(Number));

  it('enlarges a photo as much as the server does', () => {
    expect(rows.length).toBeGreaterThan(40);
    for (const [width, height, degrees, x, y, toX, toY] of rows) {
      const zoom = straightenZoom({ width, height }, degrees);
      const angle = (degrees * Math.PI) / 180;
      const [right, down] = [x - width / 2, y - height / 2];
      expect(zoom * (right * Math.cos(angle) - down * Math.sin(angle)) + width / 2).toBeCloseTo(toX, 4);
      expect(zoom * (right * Math.sin(angle) + down * Math.cos(angle)) + height / 2).toBeCloseTo(toY, 4);
    }
  });

  it('cuts the photo off exactly at its own frame, and nowhere outside the photo', () => {
    const size = { width: 400, height: 300 };
    for (const degrees of [-45, -7.5, 0.1, 12, 45]) {
      const { transform, clipPath } = straightenStyle(size, degrees);
      const matrix = new DOMMatrix(transform);
      const corners = [...clipPath!.matchAll(/([\d.-]+)% ([\d.-]+)%/g)].map(([, x, y]) => [Number(x), Number(y)]);
      const shown = corners.map(([x, y]) =>
        matrix.transformPoint({ x: (x / 100 - 0.5) * size.width, y: (y / 100 - 0.5) * size.height }),
      );
      for (const [index, [x, y]] of [
        [-200, -150],
        [200, -150],
        [200, 150],
        [-200, 150],
      ].entries()) {
        expect(shown[index].x).toBeCloseTo(x, 1);
        expect(shown[index].y).toBeCloseTo(y, 1);
      }
      for (const value of corners.flat()) {
        expect(value).toBeGreaterThanOrEqual(-0.001);
        expect(value).toBeLessThanOrEqual(100.001);
      }
    }
  });

  it('does nothing to a photo that is not straightened', () => {
    expect(straightenStyle({ width: 400, height: 300 }, 0)).toEqual({ transform: '' });
  });
});

describe('findStraighten', () => {
  it.each([-9.3, -2, 1.4, 6, 12.5])('turns a horizon that leans %s degrees back', (lean) => {
    expect(findStraighten(horizon(lean))).toBeCloseTo(-lean, 0);
    expect(Math.abs(findStraighten(horizon(lean))! + lean)).toBeLessThanOrEqual(0.3);
  });

  it.each([-4, 3])('turns a wall that leans %s degrees back', (lean) => {
    expect(Math.abs(findStraighten(upright(horizon(lean)))! + lean)).toBeLessThanOrEqual(0.3);
  });

  it('leaves a level horizon alone', () => {
    expect(Math.abs(findStraighten(horizon(0))!)).toBeLessThan(0.4);
  });

  it('finds nothing in a plain or a round subject', () => {
    expect(findStraighten(new ImageData(320, 240))).toBeUndefined();
    const ball = new ImageData(240, 240);
    for (let i = 0; i < 240 * 240; i++) {
      const light = 255 * Math.min(Math.max(80 - Math.hypot((i % 240) - 120, Math.floor(i / 240) - 120), 0), 1);
      ball.data.set([light, light, light, 255], i * 4);
    }
    expect(findStraighten(ball)).toBeUndefined();
  });
});

describe('guidePath', () => {
  it.each(CROP_GUIDES)('keeps "%s" inside the crop, whatever its shape', (guide) => {
    for (const [width, height] of [
      [400, 300],
      [90, 500],
      [250, 250],
    ]) {
      const path = document.createElementNS('http://www.w3.org/2000/svg', 'path');
      path.setAttribute('d', guidePath(guide, width, height));
      const svg = document.createElementNS('http://www.w3.org/2000/svg', 'svg');
      svg.append(path);
      document.body.append(svg);
      const box = path.getBBox();
      svg.remove();
      expect(guidePath(guide, width, height)).not.toContain('NaN');
      expect(box.x).toBeGreaterThanOrEqual(-0.5);
      expect(box.y).toBeGreaterThanOrEqual(-0.5);
      expect(box.x + box.width).toBeLessThanOrEqual(width + 0.5);
      expect(box.y + box.height).toBeLessThanOrEqual(height + 0.5);
    }
  });
});

describe('cropTools', () => {
  beforeEach(() => {
    transformManager.cropImageSize = { width: 400, height: 300 };
    transformManager.cropImageScale = 1;
    transformManager.region = { x: 0, y: 0, width: 400, height: 300 };
    transformManager.hasChanges = false;
    transformManager.mirrorHorizontal = false;
    transformManager.mirrorVertical = false;
    imageAdjustManager.reset();
    cropTools.reset();
  });

  it.each([
    { name: 'from corner to corner', from: [50, 40], to: [250, 200], box: [50, 40, 200, 160] },
    { name: 'drawn backwards', from: [250, 200], to: [50, 40], box: [50, 40, 200, 160] },
    { name: 'past the edges', from: [300, 200], to: [900, -50], box: [300, 0, 100, 200] },
    { name: 'too thin', from: [100, 100], to: [300, 105], box: [100, 100, 200, 50] },
    { name: 'too thin at the edge', from: [390, 290], to: [399, 299], box: [350, 250, 50, 50] },
  ])('makes a box $name the crop', ({ from, to, box }) => {
    transformManager.cropAspectRatio = '1:1';
    const drawn = cropTools.drawBox({ mouseX: from[0], mouseY: from[1] }, { mouseX: to[0], mouseY: to[1] });

    expect(drawn).toBe(true);
    const [x, y, width, height] = box;
    expect(transformManager.region).toEqual({ x, y, width, height });
    expect(transformManager.cropAspectRatio).toBe('free');
    expect(transformManager.hasChanges).toBe(true);
  });

  it('ignores a tap', () => {
    expect(cropTools.drawBox({ mouseX: 100, mouseY: 100 }, { mouseX: 103, mouseY: 98 })).toBe(false);
    expect(transformManager.hasChanges).toBe(false);
  });

  it('turns a mirrored photo the way it is seen', () => {
    cropTools.straighten(4);
    expect(imageAdjustManager.current.straighten).toBe(4);

    transformManager.mirrorVertical = true;
    expect(cropTools.degrees).toBe(-4);
    cropTools.straighten(3);
    expect(imageAdjustManager.current.straighten).toBe(-3);

    transformManager.mirrorHorizontal = true;
    expect(cropTools.degrees).toBe(-3);
  });

  it('straightens by itself, and says so when there is nothing to do or to go by', () => {
    imageAdjustManager.levelSample = horizon(5);
    cropTools.straightenAutomatically();
    expect(imageAdjustManager.current.straighten).toBeCloseTo(-5, 0);
    expect(imageAdjustManager.step.control).toBe('straighten');
    expect(cropTools.autoResult).toBeUndefined();

    imageAdjustManager.levelSample = horizon(0);
    cropTools.straightenAutomatically();
    expect(imageAdjustManager.current.straighten).toBe(0);
    expect(cropTools.autoResult).toBe('straight');

    cropTools.straighten(2);
    imageAdjustManager.levelSample = new ImageData(320, 240);
    cropTools.straightenAutomatically();
    expect(imageAdjustManager.current.straighten).toBe(2);
    expect(cropTools.autoResult).toBe('unclear');
  });
});

describe('straightening beside the colors', () => {
  beforeEach(() => imageAdjustManager.reset());

  it('stays when a look is chosen or taken off, and goes with a full reset', () => {
    imageAdjustManager.current.straighten = 3;
    imageAdjustManager.commit('straighten');
    expect(imageAdjustManager.hasColors).toBe(false);
    expect(imageAdjustManager.hasChanges).toBe(true);
    expect(imageAdjustManager.canReset).toBe(true);

    imageAdjustManager.applyLook('noir');
    expect(imageAdjustManager.current.straighten).toBe(3);
    imageAdjustManager.removeLook();
    expect(imageAdjustManager.current).toEqual(expect.objectContaining({ straighten: 3, saturation: 0 }));

    imageAdjustManager.resetAllChanges();
    expect(imageAdjustManager.current.straighten).toBe(0);
    imageAdjustManager.undo();
    expect(imageAdjustManager.current.straighten).toBe(3);
  });
});
