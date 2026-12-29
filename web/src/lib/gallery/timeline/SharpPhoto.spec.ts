import { render } from 'vitest-browser-svelte';
import { page } from 'vitest/browser';
import SharpPhoto from './SharpPhoto.svelte';
import { photoSize } from './photo-size.svelte';
import SizedPhoto from './sized-photo.test-wrapper.svelte';

const props = { id: 'photo', cacheKey: null, width: 480, height: 320 };
const sharp = () => page.getByTestId('sharp-photo').query();
const rest = () => new Promise((resolve) => setTimeout(resolve, 300));

describe('SharpPhoto', () => {
  beforeEach(() => {
    photoSize.fit(1600, false);
    photoSize.reset();
    photoSize.set(3);
  });
  afterEach(() => photoSize.reset());

  it('loads the preview of a large photo, once it has been there for a moment', async () => {
    await render(SizedPhoto, props);
    expect(sharp()).toBeNull();
    await expect.poll(sharp).not.toBeNull();
    expect(sharp()!.getAttribute('src')).toContain('size=preview');
  });

  it('loads nothing for a photo a thumbnail is large enough for', async () => {
    await render(SizedPhoto, { ...props, width: 210 });
    await rest();
    expect(sharp()).toBeNull();
  });

  it('loads nothing at the default size', async () => {
    photoSize.reset();
    await render(SizedPhoto, props);
    await rest();
    expect(sharp()).toBeNull();
  });

  it('loads nothing outside the timeline', async () => {
    await render(SharpPhoto, props);
    await rest();
    expect(sharp()).toBeNull();
  });
});
