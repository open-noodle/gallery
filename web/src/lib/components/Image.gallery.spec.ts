import Image from '#lib/components/Image.svelte';
import { IMAGE_RETRY_DELAYS_MS } from '#lib/gallery/image-retry/image-retry.svelte.ts';
import { tick } from 'svelte';
import { render } from 'vitest-browser-svelte';

vi.mock('#lib/utils/sw-messaging.js', () => ({ cancelImageUrl: vi.fn() }));

// Real, loadable images: the only failures are the ones a test dispatches.
const svg = (id: string) =>
  `data:image/svg+xml,${encodeURIComponent(`<svg xmlns="http://www.w3.org/2000/svg" id="${id}"/>`)}`;

const image = (element: Element) => element.querySelector('img')!;
const fail = (element: Element) => image(element).dispatchEvent(new Event('error'));
const wait = async (ms: number) => {
  vi.advanceTimersByTime(ms);
  await tick();
};

describe('Image retry', () => {
  beforeEach(() => {
    vi.useFakeTimers({ toFake: ['setTimeout', 'clearTimeout'] });
  });

  afterEach(() => {
    vi.useRealTimers();
  });

  it('asks for a failed image again, without reporting an error', async () => {
    const onError = vi.fn();
    const { baseElement } = await render(Image, { src: svg('a'), autoRetry: true, onError });
    const first = image(baseElement);

    fail(baseElement);
    await wait(IMAGE_RETRY_DELAYS_MS[0] - 1);
    expect(image(baseElement)).toBe(first);
    await wait(1);

    expect(image(baseElement)).not.toBe(first);
    expect(image(baseElement).getAttribute('src')).toBe(svg('a'));
    expect(onError).not.toHaveBeenCalled();
  });

  it('reports the error once the retries are used up, and stops asking', async () => {
    const onError = vi.fn();
    const { baseElement } = await render(Image, { src: svg('a'), autoRetry: true, onError });

    for (const delay of IMAGE_RETRY_DELAYS_MS) {
      fail(baseElement);
      expect(onError).not.toHaveBeenCalled();
      await wait(delay);
    }
    const last = image(baseElement);
    fail(baseElement);
    await wait(60_000);

    expect(onError).toHaveBeenCalledOnce();
    expect(image(baseElement)).toBe(last);
  });

  it('drops a pending retry when the image goes away', async () => {
    const cleared = vi.spyOn(globalThis, 'clearTimeout');
    const { baseElement, unmount } = await render(Image, { src: svg('a'), autoRetry: true });
    const scheduled = vi.spyOn(globalThis, 'setTimeout');
    fail(baseElement);
    const timer = scheduled.mock.results.at(-1)!.value;
    await unmount();
    expect(cleared).toHaveBeenCalledWith(timer);
  });

  it('starts over for another image', async () => {
    const { baseElement, rerender } = await render(Image, { src: svg('a'), autoRetry: true });
    fail(baseElement);
    await rerender({ src: svg('b') });
    const next = image(baseElement);
    await wait(60_000);
    expect(image(baseElement)).toBe(next);
    expect(next.getAttribute('src')).toBe(svg('b'));
  });

  it('reports the first failure when not asked to retry', async () => {
    const onError = vi.fn();
    const { baseElement } = await render(Image, { src: svg('a'), onError });
    fail(baseElement);
    expect(onError).toHaveBeenCalledOnce();
  });
});
