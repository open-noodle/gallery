import { IMAGE_RETRY_DELAYS_MS } from '#lib/gallery/image-retry/image-retry.svelte.ts';
import { AdaptiveImageLoader, type QualityList } from '#lib/utils/adaptive-image-loader.svelte.ts';

/** The viewer's chain: thumbnail, then preview, then the original when the preview fails. */
const viewerQualities = (): QualityList => [
  {
    quality: 'thumbnail',
    url: '/thumbnail.jpg',
    onAfterLoad: (loader) => loader.trigger('preview'),
    onAfterError: (loader) => loader.trigger('preview'),
  },
  { quality: 'preview', url: '/preview.jpg', onAfterError: (loader) => loader.trigger('original') },
  { quality: 'original', url: '/original.jpg' },
];

const failEverySize = (loader: AdaptiveImageLoader) => {
  loader.onError('preview');
  loader.onError('original');
};

describe('AdaptiveImageLoader retry', () => {
  beforeEach(() => {
    vi.useFakeTimers();
  });

  afterEach(() => {
    vi.useRealTimers();
  });

  it('asks for the preview again when every size failed, without showing the error', () => {
    const loader = new AdaptiveImageLoader(viewerQualities());
    loader.onLoad('thumbnail');
    failEverySize(loader);

    expect(loader.status.hasError).toBe(false);
    expect(loader.status.urls.preview).toBeUndefined();
    vi.advanceTimersByTime(IMAGE_RETRY_DELAYS_MS[0]);
    expect(loader.status.urls.preview).toBe('/preview.jpg');
    // the viewer only draws a size that is not marked as failed
    expect(loader.status.quality).toEqual({ thumbnail: 'success', preview: 'unloaded', original: 'unloaded' });

    loader.onLoad('preview');
    expect(loader.status.quality.preview).toBe('success');
    expect(loader.status.hasError).toBe(false);
  });

  it('shows the error once the retries are used up, and stops asking', () => {
    const loader = new AdaptiveImageLoader(viewerQualities());
    loader.onError('thumbnail');
    for (const delay of IMAGE_RETRY_DELAYS_MS) {
      failEverySize(loader);
      expect(loader.status.hasError).toBe(false);
      vi.advanceTimersByTime(delay);
    }
    failEverySize(loader);

    expect(loader.status.hasError).toBe(true);
    expect(vi.getTimerCount()).toBe(0);
  });

  it('does not retry after the viewer moved on', () => {
    const loader = new AdaptiveImageLoader(viewerQualities());
    loader.onLoad('thumbnail');
    failEverySize(loader);
    loader.destroy();
    expect(vi.getTimerCount()).toBe(0);
  });

  it('does not retry a preload', () => {
    const loader = new AdaptiveImageLoader(viewerQualities(), undefined, () => vi.fn());
    loader.start();
    loader.onLoad('thumbnail');
    failEverySize(loader);
    expect(vi.getTimerCount()).toBe(0);
  });

  it('clears the error when a size that was already loading arrives after another one failed', () => {
    const loader = new AdaptiveImageLoader(viewerQualities());
    loader.onLoad('thumbnail');
    loader.trigger('original'); // zoomed in while the preview loads
    loader.onError('preview');
    expect(loader.status.hasError).toBe(true);
    loader.onLoad('original');
    expect(loader.status.hasError).toBe(false);
  });
});
