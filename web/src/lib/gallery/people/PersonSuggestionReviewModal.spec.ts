import { reactivePageMock } from '#lib/gallery/__mocks__/reactive-page.mock.svelte.ts';
import PersonSuggestionReviewModal from '#lib/gallery/people/PersonSuggestionReviewModal.svelte';
import { faceSuggestionContextExpanded } from '#lib/gallery/people/face-suggestion-context.store.ts';
import { frameAroundFace } from '#lib/gallery/utils/face-frame.ts';
import ShortcutsModal from '#lib/modals/ShortcutsModal.svelte';
import { handleError } from '#lib/utils/handle-error.ts';
import type { PersonFaceSuggestionPageResponseDto, PersonResponseDto } from '@immich/sdk';
import { modalManager, toastManager } from '@immich/ui';
import { get } from 'svelte/store';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { render } from 'vitest-browser-svelte';
import { page, userEvent } from 'vitest/browser';

vi.mock('svelte-i18n', () => ({
  t: { subscribe: (run: (f: (k: string) => string) => void) => (run((k) => k), () => {}) },
  locale: { subscribe: (run: (v: string) => void) => (run('en-US'), () => {}) },
}));

vi.mock('$app/state', async () => {
  const { reactivePageMock } = await import('#lib/gallery/__mocks__/reactive-page.mock.svelte.ts');
  return { page: reactivePageMock };
});

vi.mock('#lib/utils/handle-error.js', () => ({ handleError: vi.fn() }));

// The Details panel loads the asset; nothing here is about its rows (asset-context/asset-context-details.spec.ts is).
const getAssetMock = vi.hoisted(() => vi.fn());
vi.mock('#lib/managers/AssetCacheManager.svelte.js', () => ({ assetCacheManager: { getAsset: getAssetMock } }));

// `MediaQuery` reads matchMedia once at mount; stub it to the screen width a test is about.
function screenIsWide(wide: boolean) {
  vi.spyOn(globalThis, 'matchMedia').mockImplementation(
    (query: string) =>
      ({
        matches: wide,
        media: query,
        addEventListener: () => {},
        removeEventListener: () => {},
      }) as unknown as MediaQueryList,
  );
}

vi.mock('@immich/ui', async (importOriginal: () => Promise<typeof import('@immich/ui')>) => {
  const actual = await importOriginal();
  return {
    ...actual,
    toastManager: {
      primary: vi.fn(),
      danger: vi.fn(),
    },
    modalManager: { ...actual.modalManager, show: vi.fn() },
  };
});

// F24: the server states explicitly whether an action endpoint acted or was a no-op — see
// person.controller.ts / shared-space.controller.ts. S11b moved that signal out of the status code and into
// the response BODY (`{ acted }`, always under 200), because @oazapfts/runtime's ok() resolves to the body
// and discards the status for every success code, so a 200-vs-204 contract cannot be read by the generated
// SDK at all. The modal's confirm/dismiss/ignore props resolve to `{ acted: boolean }` on success and
// REJECT for every 4xx/5xx (including what
// used to be misread as "already resolved": a 400 is now always a genuine failure — see access.ts
// requireAccess).
const acted = (): { acted: boolean } => ({ acted: true });
const noOp = (): { acted: boolean } => ({ acted: false });
const authFailure = () => Object.assign(new Error('Not found or no access'), { status: 400 });
const serverError = () => Object.assign(new Error('Internal Server Error'), { status: 500 });

const person = { id: 'p1', name: 'Alice', updatedAt: '2026-01-01T00:00:00.000Z' } as PersonResponseDto;

function item(id: string) {
  return {
    assetFaceId: id,
    assetId: `asset-${id}`,
    distance: 0.6,
    imageWidth: 100,
    imageHeight: 100,
    boundingBoxX1: 10,
    boundingBoxX2: 40,
    boundingBoxY1: 10,
    boundingBoxY2: 40,
    fileCreatedAt: '2015-08-12T14:32:00.000Z',
  };
}
const page1: PersonFaceSuggestionPageResponseDto = { total: 2, items: [item('f1'), item('f2')] };

async function setup(
  overrides: Partial<{
    loadPage: ReturnType<typeof vi.fn>;
    confirm: ReturnType<typeof vi.fn>;
    dismiss: ReturnType<typeof vi.fn>;
    ignore: ReturnType<typeof vi.fn>;
    onClose: ReturnType<typeof vi.fn>;
  }> = {},
) {
  const props = {
    person,
    referenceThumbnailUrl: '/api/people/p1/thumbnail',
    loadPage: overrides.loadPage ?? vi.fn().mockResolvedValue(page1),
    confirm: overrides.confirm ?? vi.fn().mockResolvedValue(acted()),
    dismiss: overrides.dismiss ?? vi.fn().mockResolvedValue(acted()),
    ignore: overrides.ignore ?? vi.fn().mockResolvedValue(acted()),
    onClose: overrides.onClose ?? vi.fn(),
  };
  await render(PersonSuggestionReviewModal, { props });
  return props;
}

describe('PersonSuggestionReviewModal', () => {
  beforeEach(() => {
    vi.mocked(handleError).mockClear();
    vi.mocked(toastManager.primary).mockClear();
  });

  it('loads page 1 and shows the first candidate + reference + counter', async () => {
    await setup();
    await expect.element(page.getByTestId('suggestion-progress')).toMatchTextContent('face_suggestion_progress');
    await expect.element(page.getByTestId('suggestion-full-photo')).toBeInTheDocument();
    // Before the full photo has loaded (the test server answers its URL with a 404, so `load` never fires on
    // its own), only the placeholder renders. The REAL overlay (`suggestion-highlight`) and its computed geometry
    // are covered by the dedicated test below, once `load` is dispatched explicitly.
    await expect.element(page.getByTestId('suggestion-highlight-placeholder')).toBeInTheDocument();
    await expect.element(page.getByTestId('suggestion-highlight')).not.toBeInTheDocument();
    // reference image uses getPeopleThumbnailUrl output, NOT an asset media url
    const ref = page.getByTestId('suggestion-reference').element() as HTMLImageElement;
    expect(ref.getAttribute('src')).toContain('/api/people/p1/thumbnail');
  });

  it('renders the real highlight overlay (not the placeholder) with geometry computed from the loaded photo', async () => {
    await setup();
    await expect.element(page.getByTestId('suggestion-full-photo')).toBeInTheDocument();
    const img = page.getByTestId('suggestion-full-photo').element() as HTMLImageElement;

    // A 1000x500 natural image rendered into a 400x300 box: scaleToFit picks the narrower-fitting axis
    // (400/1000 = 0.4 vs 300/500 = 0.6, so 0.4 wins), so the photo is horizontally full-bleed (400 wide) and
    // letterboxed top/bottom (200 tall, centered with a 50px offset on each side). The photo never loads in a
    // unit test (its URL 404s), so both the rendered size and the natural size are pinned on the element:
    // own properties shadow HTMLImageElement's layout-backed getters.
    Object.defineProperties(img, {
      width: { value: 400, configurable: true },
      height: { value: 300, configurable: true },
      naturalWidth: { value: 1000, configurable: true },
      naturalHeight: { value: 500, configurable: true },
    });

    img.dispatchEvent(new Event('load'));

    await expect.element(page.getByTestId('suggestion-highlight')).toBeInTheDocument();
    await expect.element(page.getByTestId('suggestion-highlight-placeholder')).not.toBeInTheDocument();

    // f1's box is (10,10)-(40,40) in a 100x100 metadata space, i.e. normalized 0.1..0.4 on both axes.
    // Expected pixel geometry, worked out independently of the component's own arithmetic:
    //   contentWidth = 1000 * 0.4 = 400, contentHeight = 500 * 0.4 = 200
    //   offsetX = (400 - 400) / 2 = 0,    offsetY = (300 - 200) / 2 = 50
    //   left = 0.1 * 400 + 0 = 40,   top    = 0.1 * 200 + 50 = 70
    //   width = 0.4 * 400 - 40 = 120, height = 0.4 * 200 + 50 - 70 = 60
    // The overlay is the frame around that box (face-frame.spec.ts covers the frame itself).
    const { style } = page.getByTestId('suggestion-highlight').element() as HTMLElement;
    const placed = { left: style.left, top: style.top, width: style.width, height: style.height };
    const frame = frameAroundFace({ left: 40, top: 70, width: 120, height: 60 });
    expect(placed).toEqual({
      left: `${frame.left}px`,
      top: `${frame.top}px`,
      width: `${frame.width}px`,
      height: `${frame.height}px`,
    });
  });

  // #1363: whole-video face detection finds faces at moments the poster does not show.
  describe('video faces', () => {
    const load = () => {
      const img = page.getByTestId('suggestion-full-photo').element() as HTMLImageElement;
      Object.defineProperties(img, {
        width: { value: 400, configurable: true },
        height: { value: 400, configurable: true },
        naturalWidth: { value: 100, configurable: true },
        naturalHeight: { value: 100, configurable: true },
      });
      img.dispatchEvent(new Event('load'));
    };
    const review = (videoFrameTime?: number | null) =>
      setup({ loadPage: vi.fn().mockResolvedValue({ total: 1, items: [{ ...item('f1'), videoFrameTime }] }) });

    it('shows the frame the face was found in, with the face framed and the time', async () => {
      await review(42);
      const photo = page.getByTestId('suggestion-full-photo');
      await expect.element(photo).toHaveAttribute('src', expect.stringContaining('/faces/f1/frame?'));
      await expect
        .element(page.getByTestId('face-crop'))
        .toHaveAttribute('style', expect.stringContaining('/faces/f1/thumbnail?'));
      await expect.element(page.getByTestId('suggestion-context-video-time')).toBeInTheDocument();
      load();
      await expect.element(page.getByTestId('suggestion-highlight')).toBeInTheDocument();
    });

    it('asks for a new frame when a rescan moved the face', async () => {
      await setup({
        loadPage: vi.fn().mockResolvedValue({
          total: 2,
          items: [
            { ...item('f1'), videoFrameTime: 42 },
            { ...item('f2'), assetFaceId: 'f1x', boundingBoxX2: 41, videoFrameTime: 43 },
          ],
        }),
      });
      const version = () =>
        new URL((page.getByTestId('suggestion-full-photo').element() as HTMLImageElement).src).searchParams.get('c');
      await expect.element(page.getByTestId('suggestion-full-photo')).toBeInTheDocument();
      const first = version();
      await userEvent.keyboard('{ArrowRight}');
      await expect
        .element(page.getByTestId('suggestion-full-photo'))
        .toHaveAttribute('src', expect.stringContaining('/faces/f1x/frame?'));
      expect(first).toBeTruthy();
      expect(version()).not.toBe(first);
    });

    it('shows the poster without a frame around it when the moment is trimmed away', async () => {
      await review(null);
      const photo = page.getByTestId('suggestion-full-photo');
      await expect.element(photo).toHaveAttribute('src', expect.stringContaining('/assets/asset-f1/thumbnail'));
      load();
      await new Promise((resolve) => setTimeout(resolve, 50));
      await expect.element(page.getByTestId('suggestion-highlight')).not.toBeInTheDocument();
      await expect.element(page.getByTestId('suggestion-context-video-time')).not.toBeInTheDocument();
    });

    it('leaves a photo, and any face of an older server, as it was', async () => {
      await review();
      const photo = page.getByTestId('suggestion-full-photo');
      await expect.element(photo).toHaveAttribute('src', expect.stringContaining('/assets/asset-f1/thumbnail'));
      load();
      await expect.element(page.getByTestId('suggestion-highlight')).toBeInTheDocument();
      await expect.element(page.getByTestId('suggestion-context-video-time')).not.toBeInTheDocument();
    });
  });

  it('Same person calls confirm then advances; last item closes with confirmed count', async () => {
    const confirm = vi.fn().mockResolvedValue(acted());
    const onClose = vi.fn();
    await setup({ confirm, onClose });
    await expect.element(page.getByTestId('suggestion-same-btn')).toBeInTheDocument();

    await userEvent.click(page.getByTestId('suggestion-same-btn'));
    expect(confirm).toHaveBeenCalledWith('f1');
    await userEvent.click(page.getByTestId('suggestion-same-btn'));
    expect(confirm).toHaveBeenCalledWith('f2');

    await vi.waitFor(() => expect(onClose).toHaveBeenCalledWith({ confirmed: 2 }));
  });

  it('Different person calls dismiss and advances', async () => {
    const dismiss = vi.fn().mockResolvedValue(acted());
    await setup({ dismiss });
    await expect.element(page.getByTestId('suggestion-different-btn')).toBeInTheDocument();
    await userEvent.click(page.getByTestId('suggestion-different-btn'));
    expect(dismiss).toHaveBeenCalledWith('f1');
  });

  it('Ignore face calls ignore and advances without counting a confirmation', async () => {
    const ignore = vi.fn().mockResolvedValue(acted());
    const onClose = vi.fn();
    await setup({ ignore, onClose });
    await expect.element(page.getByTestId('suggestion-ignore-btn')).toBeInTheDocument();

    await userEvent.click(page.getByTestId('suggestion-ignore-btn'));
    expect(ignore).toHaveBeenCalledWith('f1');
    await userEvent.click(page.getByTestId('suggestion-ignore-btn'));

    await vi.waitFor(() => expect(onClose).toHaveBeenCalledWith({ confirmed: 0 }));
  });

  it('Next then Prev step the queue WITHOUT confirm/dismiss; Prev disabled at start', async () => {
    const confirm = vi.fn();
    const dismiss = vi.fn();
    await setup({ confirm, dismiss });
    await expect.element(page.getByTestId('suggestion-progress')).toBeInTheDocument();

    // at index 0 → Prev disabled
    await expect.element(page.getByTestId('suggestion-prev-btn')).toBeDisabled();

    await userEvent.click(page.getByTestId('suggestion-next-btn'));
    await expect.element(page.getByTestId('suggestion-progress')).toHaveAttribute('data-current', '2'); // moved to 2 of 2
    await userEvent.click(page.getByTestId('suggestion-prev-btn'));
    await expect.element(page.getByTestId('suggestion-progress')).toHaveAttribute('data-current', '1');

    expect(confirm).not.toHaveBeenCalled();
    expect(dismiss).not.toHaveBeenCalled();
  });

  // #1079: letters judge, arrows move — the arrows used to be verdicts, which made "look at the next one" and
  // "this is the same person" the same reach.
  it('keyboard: s confirms, d dismisses, i ignores', async () => {
    const confirm = vi.fn().mockResolvedValue(acted());
    const dismiss = vi.fn().mockResolvedValue(acted());
    const ignore = vi.fn().mockResolvedValue(acted());
    await setup({
      confirm,
      dismiss,
      ignore,
      loadPage: vi.fn().mockResolvedValue({ total: 3, items: [item('f1'), item('f2'), item('f3')] }),
    });
    await expect.element(page.getByTestId('suggestion-same-btn')).toBeInTheDocument();
    await userEvent.keyboard('s'); // f1 → confirm
    expect(confirm).toHaveBeenCalledWith('f1');
    await userEvent.keyboard('d'); // f2 → dismiss
    expect(dismiss).toHaveBeenCalledWith('f2');
    await userEvent.keyboard('i'); // f3 → ignore
    expect(ignore).toHaveBeenCalledWith('f3');
  });

  it('keyboard: arrows move through the queue without judging', async () => {
    const confirm = vi.fn().mockResolvedValue(acted());
    const dismiss = vi.fn().mockResolvedValue(acted());
    await setup({ confirm, dismiss });
    await expect.element(page.getByTestId('suggestion-same-btn')).toBeInTheDocument();

    await userEvent.keyboard('{ArrowRight}');
    await expect.element(page.getByTestId('suggestion-progress')).toHaveAttribute('data-current', '2');
    await userEvent.keyboard('{ArrowLeft}');
    await expect.element(page.getByTestId('suggestion-progress')).toHaveAttribute('data-current', '1');

    expect(confirm).not.toHaveBeenCalled();
    expect(dismiss).not.toHaveBeenCalled();
  });

  it('keyboard: modified letters are left to the browser', async () => {
    const confirm = vi.fn().mockResolvedValue(acted());
    await setup({ confirm });
    await expect.element(page.getByTestId('suggestion-same-btn')).toBeInTheDocument();
    await userEvent.keyboard('{Meta>}s{/Meta}{Control>}s{/Control}');
    expect(confirm).not.toHaveBeenCalled();
  });

  it('keyboard: m toggles the photo details', async () => {
    faceSuggestionContextExpanded.set(false);
    await setup();
    await expect.element(page.getByTestId('suggestion-same-btn')).toBeInTheDocument();
    await userEvent.keyboard('m');
    expect(get(faceSuggestionContextExpanded)).toBe(true);
    await userEvent.keyboard('m');
    expect(get(faceSuggestionContextExpanded)).toBe(false);
  });

  it('keyboard: o opens the current photo in a new tab, through the space when in one', async () => {
    reactivePageMock.reset('https://gallery.test/spaces/s1/people/p1', { params: { spaceId: 's1' } });
    const open = vi.spyOn(globalThis, 'open').mockReturnValue(null);
    await setup();
    await expect.element(page.getByTestId('suggestion-same-btn')).toBeInTheDocument();
    await userEvent.keyboard('o');
    expect(open).toHaveBeenCalledWith('/spaces/s1/photos/asset-f1', '_blank', 'noopener');
    open.mockRestore();
  });

  // #1079 user feedback: with Details open, the stacked panel pushed the two face crops (the comparison
  // itself) below the fold. A wide screen now puts the panel beside the photo, which shrinks to keep the crops
  // under it in view.
  describe('Details layout', () => {
    afterEach(() => {
      vi.restoreAllMocks();
      faceSuggestionContextExpanded.set(false);
    });

    it('collapsed: no panel, and nothing is loaded for it', async () => {
      faceSuggestionContextExpanded.set(false);
      getAssetMock.mockClear();
      await setup();
      await expect.element(page.getByTestId('suggestion-full-photo')).toBeInTheDocument();

      await expect.element(page.getByTestId('suggestion-context-details')).not.toBeInTheDocument();
      expect(getAssetMock).not.toHaveBeenCalled();
    });

    it('open on a wide screen: the panel sits beside the photo, and the face crops stay under it', async () => {
      screenIsWide(true);
      faceSuggestionContextExpanded.set(true);
      await setup();
      await expect.element(page.getByTestId('suggestion-full-photo')).toBeInTheDocument();

      const layout = page.getByTestId('suggestion-layout');
      await expect.element(layout).toHaveAttribute('data-beside', 'true');
      const [photoColumn, sideColumn] = [...layout.element().children];
      const photo = page.elementLocator(photoColumn);
      await expect.element(photo.getByTestId('suggestion-full-photo')).toBeInTheDocument();
      await expect.element(photo.getByTestId('suggestion-reference')).toBeInTheDocument();
      await expect
        .element(page.elementLocator(sideColumn))
        .toHaveAttribute('data-testid', 'suggestion-context-details');
      await expect.element(page.getByTestId('suggestion-reference')).toHaveLength(1);
    });

    it('open on a narrow screen: everything stays stacked under the photo', async () => {
      screenIsWide(false);
      faceSuggestionContextExpanded.set(true);
      await setup();
      await expect.element(page.getByTestId('suggestion-full-photo')).toBeInTheDocument();

      const layout = page.getByTestId('suggestion-layout');
      await expect.element(layout).toHaveAttribute('data-beside', 'false');
      expect(layout.element().children).toHaveLength(1);
      await expect.element(layout.getByTestId('suggestion-context-details')).toBeInTheDocument();
    });
  });

  it('shows each verdict’s key on its button', async () => {
    await setup();
    await expect.element(page.getByTestId('suggestion-same-btn')).toBeInTheDocument();
    await expect.element(page.getByTestId('suggestion-same-btn')).toMatchTextContent(/s$/);
    await expect.element(page.getByTestId('suggestion-different-btn')).toMatchTextContent(/d$/);
    await expect.element(page.getByTestId('suggestion-ignore-btn')).toMatchTextContent(/i$/);
  });

  it('? lists the shortcuts, and the verdict keys pause while that list covers the face', async () => {
    let closeOverlay!: () => void;
    vi.mocked(modalManager.show).mockImplementation(
      // `show` is typed by the modal it opens; ShortcutsModal closes with no result, so `never` is honest here.
      () => new Promise<never>((resolve) => (closeOverlay = () => resolve(undefined as never))),
    );
    const confirm = vi.fn().mockResolvedValue(acted());
    await setup({ confirm });
    await expect.element(page.getByTestId('suggestion-same-btn')).toBeInTheDocument();

    await userEvent.keyboard('{Shift>}?{/Shift}'); // what a real keyboard sends
    expect(modalManager.show).toHaveBeenCalledWith(
      ShortcutsModal,
      expect.objectContaining({
        shortcuts: expect.objectContaining({
          actions: [
            { key: ['s'], action: 'face_suggestion_same' },
            { key: ['d'], action: 'face_suggestion_different' },
            { key: ['i'], action: 'face_suggestion_ignore' },
          ],
        }),
      }),
    );

    await userEvent.keyboard('s');
    expect(confirm).not.toHaveBeenCalled();

    closeOverlay();
    await new Promise((resolve) => setTimeout(resolve, 0)); // let showShortcuts' `finally` run
    await userEvent.keyboard('s');
    expect(confirm).toHaveBeenCalledWith('f1');
    vi.mocked(modalManager.show).mockReset();
  });

  // S11.1/F24: the modal must stop inferring "already resolved" from a status code that ALSO means "you're
  // not allowed to do this" — a 400 (or any 4xx/5xx) is now ALWAYS a genuine failure: handleError fires, the
  // face is NOT marked acted, and the modal does not advance (positive control: the same click DOES advance
  // and mark acted on a real acted() resolution — see "Same person calls confirm..." above).
  it('S11.1: confirm rejected with { status: 400 } surfaces via handleError, does not mark acted, does not advance', async () => {
    const confirm = vi.fn().mockRejectedValue(authFailure());
    const onClose = vi.fn();
    await setup({ confirm, onClose });
    await expect.element(page.getByTestId('suggestion-same-btn')).toBeInTheDocument();

    await userEvent.click(page.getByTestId('suggestion-same-btn'));
    await vi.waitFor(() => expect(handleError).toHaveBeenCalledTimes(1));
    expect(onClose).not.toHaveBeenCalled();
    // still on f1: not advanced, not acted (buttons stay enabled — currentActed is false)
    await expect.element(page.getByTestId('suggestion-progress')).toHaveAttribute('data-current', '1');
    await expect.element(page.getByTestId('suggestion-same-btn')).not.toBeDisabled();
    await expect.element(page.getByTestId('suggestion-reviewed-badge')).not.toBeInTheDocument();
  });

  // S11.4: the same three cases (400 fails, acted:false no-op, acted:true) for dismiss and ignore.
  it('S11.4: dismiss rejected with { status: 400 } surfaces via handleError, does not mark acted, does not advance', async () => {
    const dismiss = vi.fn().mockRejectedValue(authFailure());
    const onClose = vi.fn();
    await setup({ dismiss, onClose });
    await expect.element(page.getByTestId('suggestion-different-btn')).toBeInTheDocument();

    await userEvent.click(page.getByTestId('suggestion-different-btn'));
    await vi.waitFor(() => expect(handleError).toHaveBeenCalledTimes(1));
    expect(onClose).not.toHaveBeenCalled();
    await expect.element(page.getByTestId('suggestion-progress')).toHaveAttribute('data-current', '1');
    await expect.element(page.getByTestId('suggestion-different-btn')).not.toBeDisabled();
  });

  it('S11.4: ignore rejected with { status: 400 } surfaces via handleError, does not mark acted, does not advance', async () => {
    const ignore = vi.fn().mockRejectedValue(authFailure());
    const onClose = vi.fn();
    await setup({ ignore, onClose });
    await expect.element(page.getByTestId('suggestion-ignore-btn')).toBeInTheDocument();

    await userEvent.click(page.getByTestId('suggestion-ignore-btn'));
    await vi.waitFor(() => expect(handleError).toHaveBeenCalledTimes(1));
    expect(onClose).not.toHaveBeenCalled();
    await expect.element(page.getByTestId('suggestion-progress')).toHaveAttribute('data-current', '1');
    await expect.element(page.getByTestId('suggestion-ignore-btn')).not.toBeDisabled();
  });

  // S11.2: an acted:false (no-op) resolution still marks the face acted and advances — but shows no toast and does not
  // increment `confirmed` (positive control: the default acted() resolution in "Same person calls confirm..."
  // above DOES increment/close with confirmed:2 via the identical click path).
  it('S11.2: confirm resolving acted:false marks acted and advances without a toast or incrementing the counter', async () => {
    const confirm = vi.fn().mockResolvedValue(noOp());
    const onClose = vi.fn();
    await setup({ confirm, onClose });
    await expect.element(page.getByTestId('suggestion-same-btn')).toBeInTheDocument();

    await userEvent.click(page.getByTestId('suggestion-same-btn')); // f1 -> acted:false
    await userEvent.click(page.getByTestId('suggestion-same-btn')); // f2 -> acted:false
    await vi.waitFor(() => expect(onClose).toHaveBeenCalledWith({ confirmed: 0 }));
    expect(handleError).not.toHaveBeenCalled();
    expect(toastManager.primary).not.toHaveBeenCalled();
  });

  it('S11.4: dismiss resolving acted:false marks acted and advances', async () => {
    const dismiss = vi.fn().mockResolvedValue(noOp());
    await setup({ dismiss });
    await expect.element(page.getByTestId('suggestion-different-btn')).toBeInTheDocument();
    await userEvent.click(page.getByTestId('suggestion-different-btn'));
    await expect.element(page.getByTestId('suggestion-progress')).toHaveAttribute('data-current', '2');
    expect(handleError).not.toHaveBeenCalled();
  });

  it('S11.4: ignore resolving acted:false marks acted and advances', async () => {
    const ignore = vi.fn().mockResolvedValue(noOp());
    await setup({ ignore });
    await expect.element(page.getByTestId('suggestion-ignore-btn')).toBeInTheDocument();
    await userEvent.click(page.getByTestId('suggestion-ignore-btn'));
    await expect.element(page.getByTestId('suggestion-progress')).toHaveAttribute('data-current', '2');
    expect(handleError).not.toHaveBeenCalled();
  });

  // S11.3: confirm resolving acted:true increments the counter AND shows the success toast (positive control on
  // the toast call itself — the acted:false case above asserts it is NOT called under identical conditions).
  it('S11.3: confirm resolving acted:true increments the counter and shows the success toast', async () => {
    const confirm = vi.fn().mockResolvedValue(acted());
    const onClose = vi.fn();
    await setup({ confirm, onClose });
    await expect.element(page.getByTestId('suggestion-same-btn')).toBeInTheDocument();

    await userEvent.click(page.getByTestId('suggestion-same-btn')); // f1 -> acted:true
    await vi.waitFor(() => expect(toastManager.primary).toHaveBeenCalledTimes(1));
    expect(toastManager.primary).toHaveBeenCalledWith('face_suggestion_confirmed_toast');

    await userEvent.click(page.getByTestId('suggestion-same-btn')); // f2 -> acted:true
    await vi.waitFor(() => expect(onClose).toHaveBeenCalledWith({ confirmed: 2 }));
    expect(toastManager.primary).toHaveBeenCalledTimes(2);
  });

  it('closes immediately with confirmed:0 when the first page is empty', async () => {
    const onClose = vi.fn();
    await setup({ loadPage: vi.fn().mockResolvedValue({ total: 0, items: [] }), onClose });
    await vi.waitFor(() => expect(onClose).toHaveBeenCalledWith({ confirmed: 0 }));
  });

  // S11.6: reviewing the last candidate drains the queue to zero — the modal renders the all-done state
  // (positive control: it is absent while a candidate is still showing, in the same test body) and still
  // calls onClose with the final count.
  it('S11.6: the all-done state renders when the queue drains to zero', async () => {
    const confirm = vi.fn().mockResolvedValue(acted());
    const onClose = vi.fn();
    // loadPage keeps returning the single row unconditionally — the modal itself filters it out of `items`
    // once actedFaceIds has it (D8 head-refetch semantics), so the queue still drains to empty.
    const loadPage = vi.fn().mockResolvedValue({ total: 1, items: [item('f1')] });
    await setup({ loadPage, confirm, onClose });

    await expect.element(page.getByTestId('suggestion-same-btn')).toBeInTheDocument();
    // Positive control: the all-done panel is absent while a candidate is showing.
    await expect.element(page.getByTestId('suggestion-all-done')).not.toBeInTheDocument();

    await userEvent.click(page.getByTestId('suggestion-same-btn')); // confirms the only item, queue drains
    await expect.element(page.getByTestId('suggestion-all-done')).toBeInTheDocument();
    await expect.element(page.getByTestId('suggestion-all-done')).toMatchTextContent('face_suggestion_all_done');
    await vi.waitFor(() => expect(onClose).toHaveBeenCalledWith({ confirmed: 1 }));
  });

  // D8: the server drains a face's row the moment it's acted on, so a fixed-offset "page 2" walks a moving
  // target and silently drops whatever shifted out from under it. The only stable cursor is the HEAD of the
  // list — every refetch re-reads page 1, and newly-seen rows are appended (not a wholesale replace, so the
  // buffer the user is currently stepping through never reorders or drops what they haven't acted on yet).
  it('re-fetches page 1 (not page 2) as the queue nears its end, and appends only genuinely-new rows', async () => {
    const loadPage = vi
      .fn()
      .mockResolvedValueOnce({ total: 4, items: [item('f1'), item('f2'), item('f3')] })
      .mockResolvedValueOnce({ total: 4, items: [item('f1'), item('f2'), item('f3'), item('f4')] });
    await setup({ loadPage });
    await expect.element(page.getByTestId('suggestion-same-btn')).toBeInTheDocument();
    await userEvent.click(page.getByTestId('suggestion-same-btn')); // advance to index 1 (within PREFETCH of end)
    await vi.waitFor(() => expect(loadPage).toHaveBeenCalledTimes(2));
    expect(loadPage).toHaveBeenLastCalledWith({ page: 1, size: 50 });

    // f4 was appended (not lost) even though the second response repeated f1-f3.
    await userEvent.click(page.getByTestId('suggestion-next-btn'));
    await userEvent.click(page.getByTestId('suggestion-next-btn'));
    await expect.element(page.getByTestId('suggestion-progress')).toHaveAttribute('data-current', '4');
  });

  it('a top-up fetch failure once the buffer is exhausted surfaces via handleError and does NOT close', async () => {
    const confirm = vi.fn().mockResolvedValue(acted());
    const onClose = vi.fn();
    // onMount's fetch succeeds (2 items); every top-up refetch triggered by advance() thereafter rejects.
    const loadPage = vi.fn().mockResolvedValueOnce(page1).mockRejectedValue(new Error('network blip'));
    await setup({ loadPage, confirm, onClose });
    await expect.element(page.getByTestId('suggestion-same-btn')).toBeInTheDocument();

    // confirm f1 -> advance to f2. This also triggers a top-up (PREFETCH > buffer size) that fails, but the
    // buffer still has a valid next item (f2), so that failure is swallowed silently, same as before.
    await userEvent.click(page.getByTestId('suggestion-same-btn'));
    await expect.element(page.getByTestId('suggestion-progress')).toHaveAttribute('data-current', '2');
    expect(handleError).not.toHaveBeenCalled();

    // confirm f2 -> buffer is now exhausted; the top-up fetch fails too. Must NOT report a false "complete".
    await userEvent.click(page.getByTestId('suggestion-same-btn'));
    await vi.waitFor(() => expect(handleError).toHaveBeenCalledTimes(1));
    expect(onClose).not.toHaveBeenCalled();
    // left on the last valid item, not out-of-bounds
    await expect.element(page.getByTestId('suggestion-progress')).toHaveAttribute('data-current', '2');
  });

  it('shows every face exactly once across a shrinking server list and closes only on an empty fresh fetch', async () => {
    // Models the server draining acted rows: loadPage always returns the next unacted rows off a shared
    // `remaining` queue (regardless of the `page` argument — head-refetch semantics), and `confirm` drains
    // the confirmed id from that queue, same as the server would.
    const TOTAL = 120;
    let remaining = Array.from({ length: TOTAL }, (_, i) => `f${i}`);
    const confirm = vi.fn((id: string) => {
      remaining = remaining.filter((x) => x !== id);
      return Promise.resolve(acted());
    });
    const loadPage = vi.fn(({ size }: { page: number; size: number }) =>
      Promise.resolve({
        total: remaining.length,
        items: remaining.slice(0, size).map((id) => item(id)),
      }),
    );
    const onClose = vi.fn();
    await setup({ loadPage, confirm, onClose });

    await expect.element(page.getByTestId('suggestion-same-btn')).toBeInTheDocument();

    for (let i = 0; i < TOTAL; i++) {
      // D8 counter-denominator regression: the server's `total` SHRINKS as rows drain server-side while the
      // numerator (`index + 1`) walks the append-only `items` buffer and only grows. Rendering the raw
      // server `total` as the denominator lets the numerator overtake it mid-session (e.g. "74 of 73"). The
      // displayed denominator must stay >= the numerator at every step (waitFor rides out the in-flight
      // top-up refetch settling between clicks).
      await vi.waitFor(() => {
        const progress = page.getByTestId('suggestion-progress').element() as HTMLElement;
        expect(Number(progress.dataset.total)).toBeGreaterThanOrEqual(Number(progress.dataset.current));
      });
      await userEvent.click(page.getByTestId('suggestion-same-btn'));
    }

    await vi.waitFor(() => expect(onClose).toHaveBeenCalledWith({ confirmed: TOTAL }));
    expect(onClose).toHaveBeenCalledTimes(1);
    const confirmedIds = confirm.mock.calls.map(([id]: [string]) => id);
    expect(confirmedIds).toHaveLength(TOTAL); // every face acted on exactly once — no repeats, none skipped
    expect(new Set(confirmedIds).size).toBe(TOTAL);
    expect(remaining).toHaveLength(0);
    // 120 real clicks: about 6 s alone, longer when the whole suite shares the machine.
  }, 60_000);

  // S11.5 (pin): a 500 — like any 4xx/5xx now — surfaces via handleError and leaves the current face selected
  // and retryable. Mutated/reverted below (see "S11.5 pin mutation") to prove this can actually fail.
  it('S11.5 (pin): surfaces a 500 from an action via handleError, does NOT mark the row acted, and allows retry', async () => {
    const confirm = vi.fn().mockRejectedValueOnce(serverError()).mockResolvedValueOnce(acted());
    const onClose = vi.fn();
    await setup({ confirm, onClose });
    await expect.element(page.getByTestId('suggestion-same-btn')).toBeInTheDocument();

    await userEvent.click(page.getByTestId('suggestion-same-btn')); // f1 500s
    await vi.waitFor(() => expect(handleError).toHaveBeenCalledTimes(1));
    // still on f1: not marked acted, not advanced
    await expect.element(page.getByTestId('suggestion-progress')).toHaveAttribute('data-current', '1');
    await expect.element(page.getByTestId('suggestion-same-btn')).not.toBeDisabled(); // busy cleared — retry is possible

    await userEvent.click(page.getByTestId('suggestion-same-btn')); // retry succeeds
    expect(confirm).toHaveBeenCalledTimes(2);
    await expect.element(page.getByTestId('suggestion-progress')).toHaveAttribute('data-current', '2');
    expect(onClose).not.toHaveBeenCalled();
  });

  // F24: the mixed-sequence property the OLD 400-based "already resolved" test used to cover, now expressed
  // with the real signal (acted:false no-op, then a genuine acted:true) — a no-op must not inflate `confirmed`.
  it('an acted:false no-op followed by a real acted:true confirm only counts the real one', async () => {
    const confirm = vi.fn().mockResolvedValueOnce(noOp()).mockResolvedValueOnce(acted());
    const onClose = vi.fn();
    await setup({ confirm, onClose });
    await expect.element(page.getByTestId('suggestion-same-btn')).toBeInTheDocument();

    await userEvent.click(page.getByTestId('suggestion-same-btn')); // f1 -> acted:false, advance silently
    await expect.element(page.getByTestId('suggestion-progress')).toHaveAttribute('data-current', '2');
    expect(handleError).not.toHaveBeenCalled();
    expect(toastManager.primary).not.toHaveBeenCalled();

    await userEvent.click(page.getByTestId('suggestion-same-btn')); // f2 -> acted:true, confirms for real
    // Only the real confirm counts — the no-op on f1 must not inflate the confirmed count.
    await vi.waitFor(() => expect(onClose).toHaveBeenCalledWith({ confirmed: 1 }));
    expect(toastManager.primary).toHaveBeenCalledTimes(1);
  });

  it('marks acted rows read-only on back-navigation (no re-invocation of confirm/dismiss/ignore)', async () => {
    const confirm = vi.fn().mockResolvedValue(acted());
    await setup({ confirm });
    await expect.element(page.getByTestId('suggestion-same-btn')).toBeInTheDocument();

    await userEvent.click(page.getByTestId('suggestion-same-btn')); // confirm f1, advance to f2
    await expect.element(page.getByTestId('suggestion-progress')).toHaveAttribute('data-current', '2');

    await userEvent.click(page.getByTestId('suggestion-prev-btn')); // back to f1 (already acted)
    await expect.element(page.getByTestId('suggestion-progress')).toHaveAttribute('data-current', '1');

    await expect.element(page.getByTestId('suggestion-same-btn')).toBeDisabled();
    await expect.element(page.getByTestId('suggestion-different-btn')).toBeDisabled();
    await expect.element(page.getByTestId('suggestion-ignore-btn')).toBeDisabled();
    await expect.element(page.getByTestId('suggestion-reviewed-badge')).toBeInTheDocument();

    // Bypass the disabled DOM attribute entirely — this exercises act()'s own internal guard, not just the
    // button's `disabled`.
    await userEvent.keyboard('s');
    expect(confirm).toHaveBeenCalledTimes(1); // still just the original confirm, no re-invocation
  });

  // A unit test does not size the viewport per case, so this pins the STRUCTURE that makes the footer reflow, not the reflow
  // itself: the verdict buttons must be free to stack full-width below `sm` and only line up as a row from `sm`
  // up. Without it the row is a single non-wrapping line and the modal's `overflow-hidden` Card clips the
  // primary "Same person" button off-screen on a phone. The layout itself is asserted for real, at a 390px
  // viewport, in e2e/src/specs/web/person-face-suggestions.e2e-spec.ts.
  it('lets the verdict buttons stack below sm and line up from sm up', async () => {
    await setup();
    await expect.element(page.getByTestId('suggestion-same-btn')).toBeInTheDocument();

    for (const testId of ['suggestion-different-btn', 'suggestion-ignore-btn', 'suggestion-same-btn']) {
      await expect.element(page.getByTestId(testId)).toHaveClass('w-full', 'sm:w-auto');
    }

    const group = page.getByTestId('suggestion-actions');
    await expect.element(group).toHaveClass('flex-col', 'grow');
    await expect.element(group).toHaveClass('sm:flex-row', 'sm:grow-0');
  });

  // #1039 — "this is sometimes difficult to tell if a face is the good person": the reviewer had to
  // right-click and open the photo in a new tab to place it. The context row below the photo does that
  // without leaving the queue. The block's own behaviour is covered in
  // asset-context/asset-context-details.spec.ts; these two pin that the MODAL feeds it the right candidate and the
  // right surface.
  it('shows the current candidate’s date and a link to its photo', async () => {
    reactivePageMock.reset('https://gallery.test/people/p1');
    await setup();
    await expect.element(page.getByTestId('suggestion-full-photo')).toBeInTheDocument();

    await expect.element(page.getByTestId('suggestion-context-date')).toMatchTextContent('Aug 12, 2015');
    await expect.element(page.getByTestId('suggestion-context-open')).toHaveAttribute('href', '/photos/asset-f1');
  });

  it('links into the space when the review is opened from a space person', async () => {
    reactivePageMock.reset('https://gallery.test/spaces/s1/people/p1', { params: { spaceId: 's1' } });
    await setup();
    await expect.element(page.getByTestId('suggestion-full-photo')).toBeInTheDocument();

    // A space viewer reaching this asset through the space would get a 403 from /photos/{id}.
    await expect
      .element(page.getByTestId('suggestion-context-open'))
      .toHaveAttribute('href', '/spaces/s1/photos/asset-f1');
  });
});
