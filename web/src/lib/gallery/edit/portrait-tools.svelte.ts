import { imageAdjustManager } from '#lib/gallery/edit/image-adjust-manager.svelte.ts';
import {
  depthAt,
  findAim,
  hasPortrait,
  unstraightened,
  type Aim,
  type Depth,
  type PortraitKey,
} from '#lib/gallery/edit/portrait.ts';
import { transformManager } from '#lib/managers/edit/transform-manager.svelte.ts';
import { PortraitLight, getAssetAdjustDepth, getFaces } from '@immich/sdk';

/** What a first tap on the photo blurs with: enough to see, and short of the most. */
const FIRST_BLUR = 50;

const decode = async (file: Blob): Promise<Depth> => {
  const image = await createImageBitmap(file);
  const { width, height } = image;
  const context = new OffscreenCanvas(width, height).getContext('2d', { willReadFrequently: true })!;
  context.drawImage(image, 0, 0);
  image.close();
  const { data } = context.getImageData(0, 0, width, height);
  return { data: new Uint8ClampedArray(width * height).map((_, i) => data[i * 4]), width, height };
};

/** The Portrait tab: a blur and a light by how near things are. Its values are part of the adjustment. */
class PortraitTools {
  /** Of the photo as it was taken, whatever its edits. */
  depth = $state.raw<Depth | null>(null);
  status = $state<'idle' | 'loading' | 'ready' | 'failed'>('idle');
  /** Where the photo was last tapped, as parts of what is on screen. */
  tapped = $state.raw<{ x: number; y: number }>();
  /** What stays sharp and is lit until someone chooses. */
  aim = $state.raw<Aim>();

  /** Asks for the depth map, which the server makes the first time. */
  async open() {
    const id = imageAdjustManager.assetId;
    if (!id || this.status === 'loading' || this.status === 'ready') {
      return;
    }
    this.status = 'loading';
    try {
      const [file, faces] = await Promise.all([
        getAssetAdjustDepth({ id }),
        // Without the faces the nearest thing is the subject.
        imageAdjustManager.isUncropped ? getFaces({ id }).catch(() => []) : [],
      ]);
      const depth = await decode(file);
      if (id !== imageAdjustManager.assetId) {
        return;
      }
      this.aim = findAim(depth, imageAdjustManager.current.straighten === 0 ? faces : []);
      this.depth = depth;
      this.status = 'ready';
    } catch (error) {
      if (id === imageAdjustManager.assetId) {
        console.error('Failed to load the depth map', error);
        this.status = 'failed';
      }
    }
  }

  change(key: Exclude<PortraitKey, 'light'>, value: number) {
    this.#begin();
    imageAdjustManager.current[key] = value;
  }

  chooseLight(light: PortraitLight) {
    this.#begin();
    const { lightStrength } = imageAdjustManager.current;
    imageAdjustManager.current.light = light;
    imageAdjustManager.current.lightStrength = light === PortraitLight.Natural ? 0 : lightStrength || 100;
    imageAdjustManager.commit('light');
  }

  /** What was tapped stays sharp and gets the light. */
  tap(event: MouseEvent) {
    const { width, height } = transformManager.previewImageSize;
    if (!this.depth || !(width > 0 && height > 0)) {
      return;
    }
    const { mouseX, mouseY } = transformManager.getMousePosition(event);
    this.tapped = { x: mouseX / width, y: mouseY / height };
    const { x, y } = unstraightened(
      {
        x: transformManager.mirrorHorizontal ? 1 - this.tapped.x : this.tapped.x,
        y: transformManager.mirrorVertical ? 1 - this.tapped.y : this.tapped.y,
      },
      { width, height },
      imageAdjustManager.current.straighten,
    );
    const place = { lightX: Math.min(Math.max(x, 0), 1), lightY: Math.min(Math.max(y, 0), 1) };
    this.#begin();
    if (!hasPortrait(imageAdjustManager.current)) {
      imageAdjustManager.current.blur = FIRST_BLUR;
    }
    Object.assign(imageAdjustManager.current, place, { focus: depthAt(this.depth, place.lightX, place.lightY) });
    imageAdjustManager.commit('focus');
  }

  reset() {
    this.depth = null;
    this.status = 'idle';
    this.tapped = undefined;
    this.aim = undefined;
  }

  /** The first change needs something to stay sharp. */
  #begin() {
    imageAdjustManager.isShowingDepth = false;
    if (this.aim && !hasPortrait(imageAdjustManager.current)) {
      Object.assign(imageAdjustManager.current, this.aim);
    }
  }
}

export const portraitTools = new PortraitTools();
