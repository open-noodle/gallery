import FaceActionsHelpModal from '#lib/components/face-cleanup/FaceActionsHelpModal.svelte';
import FacePhotoModal from '#lib/components/face-cleanup/FacePhotoModal.svelte';
import { Route } from '#lib/route.ts';
import {
  getFaceRepairClusterFaces,
  getFaceRepairPersonFaces,
  getLatestScan,
  resolveFaces,
  type FaceRepairClusterFacesResponseDto,
  type FaceRepairPersonFacesDto,
} from '@immich/sdk';
import { ConfirmModal, modalManager, toastManager } from '@immich/ui';
import { addMessages, locale } from 'svelte-i18n';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { render } from 'vitest-browser-svelte';
import { page, userEvent } from 'vitest/browser';
import { goto } from '$app/navigation';
import { getAll } from '../dom-queries.test-helpers';
import { recordTranslations } from '../i18n-recorder.test-helpers';
import Page from './+page.svelte';
import type { SuspectedOwner } from './destination';

// Mock @immich/sdk before any imports that use it
vi.mock('@immich/sdk', async (importOriginal) => {
  const actual = await importOriginal<typeof import('@immich/sdk')>();
  return {
    ...actual,
    getLatestScan: vi.fn(),
    resolveFaces: vi.fn(),
    getFaceRepairPersonFaces: vi.fn(),
    getFaceRepairClusterFaces: vi.fn(),
    getPeopleThumbnailPath: (id: string) => `/people/${id}/thumbnail`,
    // `getServerErrorMessage` gates on `isHttpError`, whose real implementation is an `instanceof HttpError`
    // check against a class the web package cannot import (it is a transitive dep of the SDK). Same marker
    // stand-in the other web specs that exercise server-error text use.
    isHttpError: (error: unknown) => !!(error as { __http?: boolean })?.__http,
  };
});

// An API failure shaped the way the server actually returns one, tagged for the `isHttpError` stand-in above.
// eslint-disable-next-line unicorn/no-unnecessary-parameters
const httpError = (status: number, data: Record<string, unknown>) =>
  Object.assign(new Error(`HTTP ${status}`), { __http: true, status, data });

vi.mock('@immich/ui', async (original) => {
  const mod = await original<typeof import('@immich/ui')>();
  const noop = await import('#lib/gallery/__mocks__/noop-component.svelte');
  return {
    ...mod,
    Icon: noop.default,
    toastManager: {
      primary: vi.fn(),
      success: vi.fn(),
      danger: vi.fn(),
    },
    IconButton: mod.Button,
    // The person-picker modal itself is covered end-to-end by PersonPicker.spec.ts; here we only need to
    // verify the bulk action opens it with the right props and routes back whatever it resolves with.
    modalManager: { show: vi.fn() },
  };
});

// Every (key, options) pair the page asked to translate, so a test can assert which STRING was chosen and what
// was interpolated into it — the difference between "shows a translated reason" and "echoes English server text"
// is invisible otherwise, since the test locale renders keys verbatim.
const translations = recordTranslations();

// The reason interpolated into the apply banner, or undefined if the banner was never rendered.
const bannerReason = () =>
  translations.findLast((entry) => entry.key === 'admin.face_cleanup_review_apply_error_reason')?.values?.reason;

// Mock $app/navigation
vi.mock('$app/navigation', () => ({
  goto: vi.fn(),
  afterNavigate: vi.fn(),
  beforeNavigate: vi.fn(),
  onNavigate: vi.fn(),
}));

// Mock $app/stores
vi.mock('$app/stores', () => ({
  page: {
    subscribe: vi.fn((run) => {
      run({ url: new URL('http://localhost/admin/face-cleanup/person-1') });
      return () => {};
    }),
  },
  navigating: {
    subscribe: vi.fn((run) => {
      run(null);
      return () => {};
    }),
  },
  updated: {
    subscribe: vi.fn((run) => {
      run(false);
      return () => {};
    }),
  },
}));

// Mock AdminPageLayout to a simple pass-through that renders children
vi.mock('#lib/components/layouts/AdminPageLayout.svelte', async () => {
  const { default: stub } = await import('#lib/gallery/__mocks__/admin-page-layout.stub.svelte');
  return { default: stub };
});

// Mock people-utils thumbnail helper. Keeps the REAL isUsableFaceBox/clampFaceBoxToImage/getBoundingBox/
// getAdminFacePreviewUrl (via `...actual`) rather than dropping them — FacePhotoModal (imported below purely
// for reference-identity assertions against modalManager.show) statically imports those at module-eval time,
// so a mock object missing them would break on import even though this file never renders the modal itself.
vi.mock('#lib/utils/people-utils.js', async (importOriginal) => {
  const actual = await importOriginal<typeof import('#lib/utils/people-utils.ts')>();
  return {
    ...actual,
    getAdminFaceThumbnailUrl: (assetFaceId: string) => `/api/admin/face-repair/faces/${assetFaceId}/thumbnail`,
    getSpacePersonFaceThumbnailUrl: vi.fn(),
  };
});

// ---- helpers ----

const PERSON_ID = 'person-1';
const OWNER_A_ID = 'owner-a';
const OWNER_B_ID = 'owner-b';

// #1061: the source-photo context every face now carries — irrelevant to selection/state tests, so every
// fixture face shares one stub rather than each test inventing its own.
const PHOTO_CONTEXT = {
  localDateTime: '2019-07-04T10:30:00.000Z',
  imageWidth: 400,
  imageHeight: 300,
  boundingBoxX1: 100,
  boundingBoxY1: 75,
  boundingBoxX2: 200,
  boundingBoxY2: 150,
};

// A mixed cluster: two faces suspect owner A, one suspects owner B (E14) — exercises the per-face grouping
// (W1) all the way through the rendered page and into the resolveFaces call (P4).
const makeFlaggedFaces = () => [
  { assetFaceId: 'face-1', suspectedOwnerId: OWNER_A_ID, ...PHOTO_CONTEXT },
  { assetFaceId: 'face-2', suspectedOwnerId: OWNER_A_ID, ...PHOTO_CONTEXT },
  { assetFaceId: 'face-3', suspectedOwnerId: OWNER_B_ID, ...PHOTO_CONTEXT },
];

const makeScanPerson = (
  over: Partial<{
    personId: string;
    personName: string | null;
    faceCount: number;
    suspectedOwners: SuspectedOwner[];
  }> = {},
) => ({
  personId: PERSON_ID,
  ownerId: 'owner-user-1',
  personName: 'Jula',
  faceCount: 10,
  thumbnailFaceId: null,
  eligible: 10,
  flagged: 3,
  flaggedFraction: 0.3,
  suspectedOwners: [
    {
      ownerPersonId: OWNER_A_ID,
      ownerName: 'Armin',
      thumbnailFaceId: 'thumb-a',
      count: 2,
      ownerFaceCount: 1204,
      ownerMissing: false,
    },
    {
      ownerPersonId: OWNER_B_ID,
      ownerName: 'Berta',
      thumbnailFaceId: null,
      count: 1,
      ownerFaceCount: 88,
      ownerMissing: false,
    },
  ],
  recommendation: 'confident' as const,
  reviewReasons: [] as string[],
  ...over,
});

const makeCompletedScan = (persons = [makeScanPerson()]) => ({
  id: 'scan-1',
  status: 'completed' as const,
  progress: { scanned: 100, total: 100 },
  totals: null,
  persons,
  error: null,
  startedAt: new Date().toISOString(),
  finishedAt: new Date().toISOString(),
  createdAt: new Date().toISOString(),
});

// eslint-disable-next-line unicorn/no-unnecessary-parameters
const makePageData = (personId = PERSON_ID) => ({
  personId,
  meta: { title: 'Review person' },
});

const emptyRest = () => ({ faces: [], total: 0, hasMore: false }) as unknown as FaceRepairClusterFacesResponseDto;

// `modalManager.show` is a generic overloaded method (its return type depends on the component passed in),
// so `vi.mocked(modalManager.show)` can't infer a concrete signature at this call site. Cast once to a plain
// mock of the shape the picker's `onClose` actually resolves with (see PersonPicker.svelte). The union also
// covers ConfirmModal (a boolean), the other modal this page opens through the same mock.
const showModal = modalManager.show as unknown as ReturnType<
  typeof vi.fn<
    (...args: unknown[]) => Promise<boolean | { personId: string; name: string; lock?: boolean } | undefined>
  >
>;

describe('+page.svelte (face-cleanup review — Model B)', () => {
  beforeEach(() => {
    vi.clearAllMocks();
    translations.length = 0;
    vi.mocked(getLatestScan).mockResolvedValue(makeCompletedScan() as unknown as object);
    vi.mocked(getFaceRepairPersonFaces).mockResolvedValue({
      personId: PERSON_ID,
      flaggedFaces: makeFlaggedFaces(),
    } as unknown as FaceRepairPersonFacesDto);
    vi.mocked(resolveFaces).mockResolvedValue({
      moved: 0,
      declined: 0,
      locked: 0,
      detached: 0,
      unknown: 0,
      skipped: 0,
    });
    vi.mocked(getFaceRepairClusterFaces).mockResolvedValue(emptyRest());
    showModal.mockResolvedValue(undefined);
  });

  afterEach(() => {
    vi.useRealTimers();
  });

  it('renders one flagged-grid tile per flagged face, defaulting to the owner state', async () => {
    await render(Page, { props: { data: makePageData() } });

    await vi.waitFor(() => {
      expect(page.getByTestId('flagged-grid').element()).toBeInTheDocument();
      const tiles = getAll(page.getByTestId('face-tile'));
      expect(tiles).toHaveLength(3);
      for (const tile of tiles) {
        expect(tile).toHaveAttribute('data-state', 'owner');
      }
    });
  });

  // #1061. T7.3 and T7.6 are the load-bearing tests of the whole change: opening a photo must never be
  // mistaken for staging a decision, on either grid.
  describe('source-photo access', () => {
    it('T7.1/T7.4: every flagged tile carries a labelled magnifier and a date pill', async () => {
      await render(Page, { props: { data: makePageData() } });
      await vi.waitFor(() => expect(getAll(page.getByTestId('face-tile'))).toHaveLength(3));
      const tiles = getAll(page.getByTestId('face-tile'));

      expect(getAll(page.getByTestId('face-tile-view-photo'))).toHaveLength(tiles.length);
      expect(getAll(page.getByTestId('face-tile-date'))).toHaveLength(tiles.length);
    });

    it('T7.2: clicking the magnifier opens the photo modal at that face', async () => {
      await render(Page, { props: { data: makePageData() } });
      await vi.waitFor(() => expect(getAll(page.getByTestId('face-tile'))).toHaveLength(3));

      await userEvent.click(getAll(page.getByTestId('face-tile-view-photo'))[1]);

      expect(modalManager.show).toHaveBeenCalledWith(FacePhotoModal, expect.objectContaining({ index: 1 }));
    });

    it('T7.3: clicking the magnifier changes NO selection or state on the flagged grid', async () => {
      await render(Page, { props: { data: makePageData() } });
      await vi.waitFor(() => expect(getAll(page.getByTestId('face-tile'))).toHaveLength(3));
      const tile = getAll(page.getByTestId('face-tile'))[0];
      const stateBefore = tile.dataset.state;

      await userEvent.click(page.elementLocator(tile.parentElement!).getByTestId('face-tile-view-photo').element());

      // Two probes, deliberately: `data-state` catches a state mutation on THIS tile, and the bulk bar catches
      // a selection anywhere. `face-bulk-bar` (not `face-dock`) is the selection-gated element — the dock's
      // outer div is mounted whenever there are flagged faces at all, regardless of selection (R13).
      expect(tile.dataset.state).toBe(stateBefore);
      expect(page.getByTestId('face-bulk-bar').query()).not.toBeInTheDocument();

      // Positive control: the bulk-bar probe must actually respond to a real selection, or its absence above
      // is meaningless — click the tile itself (not the magnifier) and confirm the bar appears.
      await userEvent.click(tile);
      await vi.waitFor(() => expect(page.getByTestId('face-bulk-bar').element()).toBeInTheDocument());
    });

    it('T7.5/T7.6: the rest grid’s magnifier opens the modal and stages nothing, with no destination chosen', async () => {
      vi.mocked(getFaceRepairClusterFaces).mockResolvedValue({
        faces: [
          { assetFaceId: 'rest-1', ...PHOTO_CONTEXT },
          { assetFaceId: 'rest-2', ...PHOTO_CONTEXT },
        ],
        total: 2,
        hasMore: false,
      } as unknown as FaceRepairClusterFacesResponseDto);

      await render(Page, { props: { data: makePageData() } });
      await vi.waitFor(() => expect(getAll(page.getByTestId('rest-tile'))).toHaveLength(2));
      const tile = getAll(page.getByTestId('rest-tile'))[0];
      expect(tile.dataset.selected).toBe('false'); // positive control

      await userEvent.click(page.elementLocator(tile.parentElement!).getByTestId('face-tile-view-photo').element());

      expect(modalManager.show).toHaveBeenCalledWith(FacePhotoModal, expect.anything());
      expect(tile.dataset.selected).toBe('false');
    });

    // The modal is mocked here, so rendering it proves nothing about the wiring. These call the callbacks the
    // PAGE actually handed it and assert the grid reacted — without them, a refactor could drop the selection
    // props entirely and every test above would stay green.
    it('hands the flagged grid a working selection toggle', async () => {
      await render(Page, { props: { data: makePageData() } });
      await vi.waitFor(() => expect(getAll(page.getByTestId('face-tile'))).toHaveLength(3));
      const tile = getAll(page.getByTestId('face-tile'))[0];
      const faceId = tile.dataset.faceid!;

      await userEvent.click(page.elementLocator(tile.parentElement!).getByTestId('face-tile-view-photo').element());
      const props = vi.mocked(modalManager.show).mock.calls.at(-1)![1] as unknown as {
        isSelected: (id: string) => boolean;
        onToggleSelect: (id: string) => void;
      };

      expect(props.isSelected(faceId)).toBe(false); // positive control: nothing staged by opening
      props.onToggleSelect(faceId);
      await vi.waitFor(() => expect(page.getByTestId('face-bulk-bar').element()).toBeInTheDocument());
      expect(props.isSelected(faceId)).toBe(true);
    });

    it('hands the rest grid a working toggle plus the destination gate it lives under', async () => {
      vi.mocked(getFaceRepairClusterFaces).mockResolvedValue({
        faces: [{ assetFaceId: 'rest-1', ...PHOTO_CONTEXT }],
        total: 1,
        hasMore: false,
      } as unknown as FaceRepairClusterFacesResponseDto);

      await render(Page, { props: { data: makePageData() } });
      await vi.waitFor(() => expect(getAll(page.getByTestId('rest-tile'))).toHaveLength(1));
      const tile = getAll(page.getByTestId('rest-tile'))[0];

      await userEvent.click(page.elementLocator(tile.parentElement!).getByTestId('face-tile-view-photo').element());
      const props = vi.mocked(modalManager.show).mock.calls.at(-1)![1] as unknown as {
        isSelected: (id: string) => boolean;
        canSelect: (id: string) => boolean;
        onToggleSelect: (id: string) => void;
      };

      // This fixture's scan supplies a suspected owner, so `canBulkMove` is true and adding is permitted —
      // the page must report that faithfully rather than hardcoding a gate. The REFUSAL half of the gate, and
      // the deliberate asymmetry that removal is never blocked, are pinned in FacePhotoModal.spec.ts, where
      // both directions were proven red.
      expect(props.canSelect('rest-1')).toBe(true);
      expect(props.isSelected('rest-1')).toBe(false); // positive control

      props.onToggleSelect('rest-1');
      await vi.waitFor(() => expect(tile.dataset.selected).toBe('true'));
      expect(props.isSelected('rest-1')).toBe(true);

      // And back out again — the shared toggleRestSelection handles both directions.
      props.onToggleSelect('rest-1');
      await vi.waitFor(() => expect(tile.dataset.selected).toBe('false'));
    });

    it('T7.7: the magnifier is a SIBLING of the tile button, never nested inside it', async () => {
      await render(Page, { props: { data: makePageData() } });
      await vi.waitFor(() => expect(getAll(page.getByTestId('face-tile'))).toHaveLength(3));
      const magnifier = getAll(page.getByTestId('face-tile-view-photo'))[0];

      // A button inside a button is invalid HTML and browsers recover from it unpredictably.
      expect(magnifier.closest('[data-testid="face-tile"]')).toBeNull();
    });
  });

  // ---- P1: selection — click toggle, shift-click range, select-all, clear ----

  describe('P1 selection', () => {
    it('click toggles a single tile selected, and toggling again deselects it', async () => {
      await render(Page, { props: { data: makePageData() } });
      await vi.waitFor(() => expect(getAll(page.getByTestId('face-tile'))).toHaveLength(3));

      const tiles = getAll(page.getByTestId('face-tile'));
      await userEvent.click(tiles[0]);
      await vi.waitFor(() => expect(page.getByTestId('face-bulk-bar').element()).toBeInTheDocument());

      await userEvent.click(tiles[0]);
      await vi.waitFor(() => expect(page.getByTestId('face-bulk-bar').query()).not.toBeInTheDocument());
    });

    it('shift-click selects the whole range between the last click and this one', async () => {
      await render(Page, { props: { data: makePageData() } });
      await vi.waitFor(() => expect(getAll(page.getByTestId('face-tile'))).toHaveLength(3));

      const tiles = getAll(page.getByTestId('face-tile'));
      await userEvent.click(tiles[0]);
      await userEvent.click(tiles[2], { modifiers: ['Shift'] });

      await vi.waitFor(() => {
        expect(page.getByTestId('face-bulk-bar').element()).toMatchTextContent('3');
      });
    });

    it('Select all selects every tile', async () => {
      await render(Page, { props: { data: makePageData() } });
      await vi.waitFor(() => expect(getAll(page.getByTestId('face-tile'))).toHaveLength(3));

      await userEvent.click(page.getByTestId('select-all').element());

      await vi.waitFor(() => {
        expect(page.getByTestId('face-bulk-bar').element()).toMatchTextContent('3');
      });
    });

    it('Clear empties the selection and swaps the dock back to the summary', async () => {
      await render(Page, { props: { data: makePageData() } });
      await vi.waitFor(() => expect(getAll(page.getByTestId('face-tile'))).toHaveLength(3));

      await userEvent.click(page.getByTestId('select-all').element());
      await vi.waitFor(() => expect(page.getByTestId('face-bulk-bar').element()).toBeInTheDocument());

      await userEvent.click(page.getByTestId('face-bulk-clear').element());

      await vi.waitFor(() => {
        expect(page.getByTestId('face-bulk-bar').query()).not.toBeInTheDocument();
        expect(page.getByTestId('tally').element()).toBeInTheDocument();
      });
    });

    it('Reset returns every tile to the owner state and clears the selection', async () => {
      await render(Page, { props: { data: makePageData() } });
      await vi.waitFor(() => expect(getAll(page.getByTestId('face-tile'))).toHaveLength(3));

      await userEvent.click(page.getByTestId('select-all').element());
      await vi.waitFor(() => expect(page.getByTestId('face-bulk-bar').element()).toBeInTheDocument());

      await userEvent.click(page.getByTestId('reset').element());

      await vi.waitFor(() => {
        expect(page.getByTestId('face-bulk-bar').query()).not.toBeInTheDocument();
        for (const tile of getAll(page.getByTestId('face-tile'))) {
          expect(tile).toHaveAttribute('data-state', 'owner');
        }
      });
    });
  });

  // ---- P2: dock swaps summary ↔ bulk bar on selection count ----

  describe('P2 dock swap', () => {
    it('shows the summary (tally + apply-btn) when nothing is selected', async () => {
      await render(Page, { props: { data: makePageData() } });

      await vi.waitFor(() => {
        expect(page.getByTestId('face-dock').element()).toBeInTheDocument();
        expect(page.getByTestId('tally').element()).toBeInTheDocument();
        expect(page.getByTestId('apply-btn').element()).toBeInTheDocument();
        expect(page.getByTestId('face-bulk-bar').query()).not.toBeInTheDocument();
      });
    });

    it('swaps to the bulk bar once at least one tile is selected, hiding the summary', async () => {
      await render(Page, { props: { data: makePageData() } });
      await vi.waitFor(() => expect(getAll(page.getByTestId('face-tile'))).toHaveLength(3));

      await userEvent.click(getAll(page.getByTestId('face-tile'))[0]);

      await vi.waitFor(() => {
        expect(page.getByTestId('face-bulk-bar').element()).toBeInTheDocument();
        expect(page.getByTestId('apply-btn').query()).not.toBeInTheDocument();
      });
    });

    it('swaps back to the summary once the selection is cleared', async () => {
      await render(Page, { props: { data: makePageData() } });
      await vi.waitFor(() => expect(getAll(page.getByTestId('face-tile'))).toHaveLength(3));

      await userEvent.click(getAll(page.getByTestId('face-tile'))[0]);
      await vi.waitFor(() => expect(page.getByTestId('face-bulk-bar').element()).toBeInTheDocument());

      await userEvent.click(page.getByTestId('face-bulk-clear').element());

      await vi.waitFor(() => {
        expect(page.getByTestId('apply-btn').element()).toBeInTheDocument();
        expect(page.getByTestId('face-bulk-bar').query()).not.toBeInTheDocument();
      });
    });
  });

  // ---- P4: Apply posts { faceRepairResolveRequestDto } matching on-screen state ----

  describe('P4 Apply', () => {
    it('posts resolveFaces with every flagged face grouped by its own suspected owner (default, untouched state)', async () => {
      await render(Page, { props: { data: makePageData() } });
      await vi.waitFor(() => expect(getAll(page.getByTestId('face-tile'))).toHaveLength(3));

      await userEvent.click(page.getByTestId('apply-btn').element());

      await vi.waitFor(() => {
        expect(resolveFaces).toHaveBeenCalledWith({
          faceRepairResolveRequestDto: {
            personId: PERSON_ID,
            // owner-state groups never auto-lock (Slice 3, move-and-lock).
            moveToPerson: [
              { destinationPersonId: OWNER_A_ID, faceIds: ['face-1', 'face-2'], lock: false },
              { destinationPersonId: OWNER_B_ID, faceIds: ['face-3'], lock: false },
            ],
            stay: [],
            lock: [],
            detach: [],
            unknown: [],
          },
        });
      });
    });

    it('never calls resolveFaces with an undefined body', async () => {
      await render(Page, { props: { data: makePageData() } });
      await vi.waitFor(() => expect(getAll(page.getByTestId('face-tile'))).toHaveLength(3));

      await userEvent.click(page.getByTestId('apply-btn').element());

      await vi.waitFor(() => expect(resolveFaces).toHaveBeenCalledTimes(1));
      const [arg] = vi.mocked(resolveFaces).mock.calls[0];
      expect(arg).toBeDefined();
      expect(arg.faceRepairResolveRequestDto).toBeDefined();
    });

    // Regression guard for the onMount-awaits-rejected-promise anti-pattern (advanced-scan notes): the
    // rejection is only produced once the test explicitly triggers it, well after the click — never as an
    // immediately-rejected promise handed to a fire-and-forget onMount await.
    it('shows a conflict message on 409 without navigating away, preserving on-screen state', async () => {
      let rejectApply!: () => void;
      vi.mocked(resolveFaces).mockReturnValueOnce(
        new Promise((_, reject) => {
          rejectApply = () => reject(Object.assign(new Error('conflict'), { status: 409 }));
        }),
      );

      await render(Page, { props: { data: makePageData() } });
      await vi.waitFor(() => expect(getAll(page.getByTestId('face-tile'))).toHaveLength(3));

      const applyBtn = page.getByTestId('apply-btn').element();
      await userEvent.click(applyBtn);
      expect(applyBtn).toBeDisabled();

      rejectApply();

      await vi.waitFor(() => {
        expect(
          page.getByText('admin.face_cleanup_review_apply_conflict', { exact: true }).element(),
        ).toBeInTheDocument();
      });
      expect(getAll(page.getByTestId('face-tile'))).toHaveLength(3);
    });

    // Every non-409 failure used to collapse into one reason-less sentence, so a PERMANENT failure (the resolve
    // DTO's face ceiling, which no retry can ever satisfy) was indistinguishable from a transient one. A real
    // 2382-face cluster hit exactly that and the admin was left retrying a request that could never succeed.
    it('surfaces the server validation reason on a 400 instead of the reason-less banner', async () => {
      vi.mocked(resolveFaces).mockRejectedValueOnce(
        httpError(400, {
          message: 'Validation failed',
          statusCode: 400,
          errors: [
            {
              code: 'too_big',
              maximum: 25_000,
              path: ['moveToPerson', 0, 'faceIds'],
              message: 'Too big: expected array to have <=25000 items',
            },
          ],
        }),
      );

      await render(Page, { props: { data: makePageData() } });
      await vi.waitFor(() => expect(getAll(page.getByTestId('face-tile'))).toHaveLength(3));

      await userEvent.click(page.getByTestId('apply-btn').element());

      await vi.waitFor(() => {
        expect(
          page.getByText('admin.face_cleanup_review_apply_error_reason', { exact: true }).element(),
        ).toBeInTheDocument();
      });
      // The reason is a translation key, NOT the server's English Zod text — this is exactly what makes a
      // German admin see a German sentence. The server's own limit is carried through as a value.
      expect(bannerReason()).toBe('admin.face_cleanup_review_apply_reason_too_many');
      expect(
        translations.find((entry) => entry.key === 'admin.face_cleanup_review_apply_reason_too_many')?.values,
      ).toEqual({ max: 25_000 });
      expect(page.getByText('admin.face_cleanup_review_apply_error', { exact: true }).query()).not.toBeInTheDocument();
      expect(goto).not.toHaveBeenCalled();
    });

    // A stale page is the likeliest 400 in normal use, so its reason must be translated rather than echoed as
    // the server's developer-facing English. The `code` is the stable contract that makes that possible.
    it.each([
      ['face-repair:faces-not-in-snapshot', 'Some faces are not in the flagged snapshot for this person'],
      ['face-repair:faces-not-eligible', 'Some faces are not eligible for this person'],
      ['face-repair:person-not-found', 'Reviewed person not found'],
      ['face-repair:destination-missing', 'Destination person x does not exist'],
    ])('translates the %s failure instead of echoing the server text', async (code, message) => {
      vi.mocked(resolveFaces).mockRejectedValueOnce(httpError(400, { message, code, statusCode: 400 }));

      await render(Page, { props: { data: makePageData() } });
      await vi.waitFor(() => expect(getAll(page.getByTestId('face-tile'))).toHaveLength(3));

      await userEvent.click(page.getByTestId('apply-btn').element());

      await vi.waitFor(() => {
        expect(
          page.getByText('admin.face_cleanup_review_apply_error_reason', { exact: true }).element(),
        ).toBeInTheDocument();
      });
      // A translation key, not the server's English sentence: the code is what buys the translated banner.
      expect(bannerReason()).toMatch(/^admin\.face_cleanup_review_apply_reason_/);
      expect(bannerReason()).not.toBe(message);
    });

    // No code and no recognisable issue: the raw server message is still better than a reason-less banner, even
    // though it stays English. Reachable only via failures the UI itself cannot produce.
    it('falls back to the raw server message when the failure carries no code', async () => {
      const message = 'entireCluster cannot be combined with per-face resolution buckets';
      vi.mocked(resolveFaces).mockRejectedValueOnce(httpError(400, { message, statusCode: 400 }));

      await render(Page, { props: { data: makePageData() } });
      await vi.waitFor(() => expect(getAll(page.getByTestId('face-tile'))).toHaveLength(3));

      await userEvent.click(page.getByTestId('apply-btn').element());

      await vi.waitFor(() => {
        expect(
          page.getByText('admin.face_cleanup_review_apply_error_reason', { exact: true }).element(),
        ).toBeInTheDocument();
      });
      expect(bannerReason()).toBe(message);
    });

    // A failure the server did not explain (a dropped connection, a proxy 502) has no reason to show, so the
    // generic banner has to stay reachable rather than rendering an empty "…: ." sentence.
    it('falls back to the generic banner when the failure carries no server message', async () => {
      vi.mocked(resolveFaces).mockRejectedValueOnce(new Error('network down'));

      await render(Page, { props: { data: makePageData() } });
      await vi.waitFor(() => expect(getAll(page.getByTestId('face-tile'))).toHaveLength(3));

      await userEvent.click(page.getByTestId('apply-btn').element());

      await vi.waitFor(() => {
        expect(page.getByText('admin.face_cleanup_review_apply_error', { exact: true }).element()).toBeInTheDocument();
      });
      expect(
        page.getByText('admin.face_cleanup_review_apply_error_reason', { exact: true }).query(),
      ).not.toBeInTheDocument();
    });
  });

  // ---- Slice 2: "Keep here" bulk action (soft-stay) — W1/W2 exercised through the rendered page ----

  describe('Bulk actions — Keep here (stay)', () => {
    it('tags the selected tile stay (green ribbon) and updates the tally, clearing the selection', async () => {
      await render(Page, { props: { data: makePageData() } });
      await vi.waitFor(() => expect(getAll(page.getByTestId('face-tile'))).toHaveLength(3));

      const tiles = getAll(page.getByTestId('face-tile'));
      await userEvent.click(tiles[0]);
      await vi.waitFor(() => expect(page.getByTestId('face-bulk-bar').element()).toBeInTheDocument());

      await userEvent.click(page.getByTestId('bulk-stay').element());

      await vi.waitFor(() => {
        // Bulk actions clear the selection, swapping the dock back to the summary.
        expect(page.getByTestId('face-bulk-bar').query()).not.toBeInTheDocument();
        expect(page.getByTestId('tally').element()).toBeInTheDocument();
      });

      const refreshedTiles = getAll(page.getByTestId('face-tile'));
      expect(refreshedTiles[0]).toHaveAttribute('data-state', 'stay');
      expect(
        page.getByText('admin.face_cleanup_review_tile_stay_ribbon', { exact: true }).element(),
      ).toBeInTheDocument();

      // The tally's "Keep" chip now reads 1 and is no longer dimmed (opacity-40 = zero-count).
      const tally = page.getByTestId('tally').element();
      const stayLabel = page
        .elementLocator(tally)
        .getByText('admin.face_cleanup_review_tally_stay', { exact: true })
        .element();
      const stayChip = stayLabel.parentElement!;
      expect(stayChip).not.toHaveClass('opacity-40');
      expect(stayChip).toMatchTextContent('1');
    });

    it('includes the kept face in `stay` and excludes it from `moveToPerson` on Apply', async () => {
      await render(Page, { props: { data: makePageData() } });
      await vi.waitFor(() => expect(getAll(page.getByTestId('face-tile'))).toHaveLength(3));

      const tiles = getAll(page.getByTestId('face-tile'));
      await userEvent.click(tiles[0]); // face-1, suspected owner-a
      await userEvent.click(page.getByTestId('bulk-stay').element());

      await userEvent.click(page.getByTestId('apply-btn').element());

      await vi.waitFor(() => {
        expect(resolveFaces).toHaveBeenCalledWith({
          faceRepairResolveRequestDto: {
            personId: PERSON_ID,
            moveToPerson: [
              { destinationPersonId: OWNER_A_ID, faceIds: ['face-2'], lock: false },
              { destinationPersonId: OWNER_B_ID, faceIds: ['face-3'], lock: false },
            ],
            stay: ['face-1'],
            lock: [],
            detach: [],
            unknown: [],
          },
        });
      });
    });
  });

  // ---- Slice 3: "Confirm / lock" bulk action (owner-agnostic lock) — mirrors the Keep here (stay) wiring ----

  describe('Bulk actions — Confirm / lock', () => {
    it('tags the selected tile lock (violet ribbon) and updates the tally, clearing the selection', async () => {
      await render(Page, { props: { data: makePageData() } });
      await vi.waitFor(() => expect(getAll(page.getByTestId('face-tile'))).toHaveLength(3));

      const tiles = getAll(page.getByTestId('face-tile'));
      await userEvent.click(tiles[0]);
      await vi.waitFor(() => expect(page.getByTestId('face-bulk-bar').element()).toBeInTheDocument());

      await userEvent.click(page.getByTestId('bulk-lock').element());

      await vi.waitFor(() => {
        // Bulk actions clear the selection, swapping the dock back to the summary.
        expect(page.getByTestId('face-bulk-bar').query()).not.toBeInTheDocument();
        expect(page.getByTestId('tally').element()).toBeInTheDocument();
      });

      const refreshedTiles = getAll(page.getByTestId('face-tile'));
      expect(refreshedTiles[0]).toHaveAttribute('data-state', 'lock');
      expect(
        page.getByText('admin.face_cleanup_review_tile_lock_ribbon', { exact: true }).element(),
      ).toBeInTheDocument();

      // The tally's "Locked" chip now reads 1 and is no longer dimmed (opacity-40 = zero-count).
      const tally = page.getByTestId('tally').element();
      const lockLabel = page
        .elementLocator(tally)
        .getByText('admin.face_cleanup_review_tally_lock', { exact: true })
        .element();
      const lockChip = lockLabel.parentElement!;
      expect(lockChip).not.toHaveClass('opacity-40');
      expect(lockChip).toMatchTextContent('1');
    });

    it('includes the locked face in `lock` and excludes it from `moveToPerson` on Apply', async () => {
      await render(Page, { props: { data: makePageData() } });
      await vi.waitFor(() => expect(getAll(page.getByTestId('face-tile'))).toHaveLength(3));

      const tiles = getAll(page.getByTestId('face-tile'));
      await userEvent.click(tiles[0]); // face-1, suspected owner-a
      await userEvent.click(page.getByTestId('bulk-lock').element());

      await userEvent.click(page.getByTestId('apply-btn').element());

      await vi.waitFor(() => {
        expect(resolveFaces).toHaveBeenCalledWith({
          faceRepairResolveRequestDto: {
            personId: PERSON_ID,
            moveToPerson: [
              { destinationPersonId: OWNER_A_ID, faceIds: ['face-2'], lock: false },
              { destinationPersonId: OWNER_B_ID, faceIds: ['face-3'], lock: false },
            ],
            stay: [],
            lock: ['face-1'],
            detach: [],
            unknown: [],
          },
        });
      });
    });
  });

  // ---- Slice 4: "Move → person…" bulk action (owner-scoped picker) ----
  // The picker component itself (list/search/create-new/E8) is covered by PersonPicker.spec.ts; here we
  // verify the bulk-bar action opens it with the right props and routes whatever it resolves with into the
  // review model, matching the "Keep here"/"Confirm / lock" wiring above.

  describe('Bulk actions — Move to person (other)', () => {
    it('opens the picker with the owner id, selection count and the scan-suggested owner', async () => {
      await render(Page, { props: { data: makePageData() } });
      await vi.waitFor(() => expect(getAll(page.getByTestId('face-tile'))).toHaveLength(3));

      const tiles = getAll(page.getByTestId('face-tile'));
      await userEvent.click(tiles[0]);
      await vi.waitFor(() => expect(page.getByTestId('face-bulk-bar').element()).toBeInTheDocument());

      await userEvent.click(page.getByTestId('bulk-other').element());

      await vi.waitFor(() => {
        expect(showModal).toHaveBeenCalledWith(
          expect.anything(),
          expect.objectContaining({ ownerId: 'owner-user-1', faceCount: 1, suggestedPersonId: OWNER_A_ID }),
        );
      });
    });

    it('tags the selected tile "other" (amber ribbon) with the chosen destination, and tallies it under "→ other"', async () => {
      showModal.mockResolvedValueOnce({ personId: 'chosen-1', name: 'Chosen Person' });

      await render(Page, { props: { data: makePageData() } });
      await vi.waitFor(() => expect(getAll(page.getByTestId('face-tile'))).toHaveLength(3));

      const tiles = getAll(page.getByTestId('face-tile'));
      await userEvent.click(tiles[0]);
      await vi.waitFor(() => expect(page.getByTestId('face-bulk-bar').element()).toBeInTheDocument());

      await userEvent.click(page.getByTestId('bulk-other').element());

      await vi.waitFor(() => {
        expect(page.getByTestId('face-bulk-bar').query()).not.toBeInTheDocument();
        expect(page.getByTestId('tally').element()).toBeInTheDocument();
      });

      const refreshedTiles = getAll(page.getByTestId('face-tile'));
      expect(refreshedTiles[0]).toHaveAttribute('data-state', 'other');
      // Scoped to the tile itself: the 'owner'-state tiles reuse the same `..._tile_dest` key, so an
      // unscoped query would match more than one element.
      expect(
        page
          .elementLocator(refreshedTiles[0])
          .getByText('admin.face_cleanup_review_tile_dest', { exact: true })
          .element(),
      ).toBeInTheDocument();

      const tally = page.getByTestId('tally').element();
      const otherLabel = page
        .elementLocator(tally)
        .getByText('admin.face_cleanup_review_tally_other', { exact: true })
        .element();
      const otherChip = otherLabel.parentElement!;
      expect(otherChip).not.toHaveClass('opacity-40');
      expect(otherChip).toMatchTextContent('1');
    });

    it('groups the chosen destination into its own moveToPerson entry on Apply', async () => {
      showModal.mockResolvedValueOnce({ personId: 'chosen-1', name: 'Chosen Person' });

      await render(Page, { props: { data: makePageData() } });
      await vi.waitFor(() => expect(getAll(page.getByTestId('face-tile'))).toHaveLength(3));

      const tiles = getAll(page.getByTestId('face-tile'));
      await userEvent.click(tiles[0]); // face-1, suspected owner-a
      await userEvent.click(page.getByTestId('bulk-other').element());
      await vi.waitFor(() => expect(page.getByTestId('face-bulk-bar').query()).not.toBeInTheDocument());

      await userEvent.click(page.getByTestId('apply-btn').element());

      await vi.waitFor(() => {
        expect(resolveFaces).toHaveBeenCalledWith({
          faceRepairResolveRequestDto: {
            personId: PERSON_ID,
            // The mock resolves without `lock` — same as an unchecked picker toggle — so the chosen-person
            // group defaults to lock:false, same as the untouched owner-state groups (Slice 3).
            moveToPerson: [
              { destinationPersonId: 'chosen-1', faceIds: ['face-1'], lock: false },
              { destinationPersonId: OWNER_A_ID, faceIds: ['face-2'], lock: false },
              { destinationPersonId: OWNER_B_ID, faceIds: ['face-3'], lock: false },
            ],
            stay: [],
            lock: [],
            detach: [],
            unknown: [],
          },
        });
      });
    });

    // ---- Slice 3 (move-and-lock): the picker's lock toggle rides through +page.svelte's wiring ----
    it("W1: threads the picker's lock:true onto the chosen-person group only, never onto owner-state groups", async () => {
      showModal.mockResolvedValueOnce({ personId: 'chosen-1', name: 'Chosen Person', lock: true });

      await render(Page, { props: { data: makePageData() } });
      await vi.waitFor(() => expect(getAll(page.getByTestId('face-tile'))).toHaveLength(3));

      const tiles = getAll(page.getByTestId('face-tile'));
      await userEvent.click(tiles[0]); // face-1, suspected owner-a
      await userEvent.click(page.getByTestId('bulk-other').element());
      await vi.waitFor(() => expect(page.getByTestId('face-bulk-bar').query()).not.toBeInTheDocument());

      await userEvent.click(page.getByTestId('apply-btn').element());

      await vi.waitFor(() => {
        expect(resolveFaces).toHaveBeenCalledWith({
          faceRepairResolveRequestDto: {
            personId: PERSON_ID,
            moveToPerson: [
              { destinationPersonId: 'chosen-1', faceIds: ['face-1'], lock: true },
              { destinationPersonId: OWNER_A_ID, faceIds: ['face-2'], lock: false },
              { destinationPersonId: OWNER_B_ID, faceIds: ['face-3'], lock: false },
            ],
            stay: [],
            lock: [],
            detach: [],
            unknown: [],
          },
        });
      });
    });

    it('leaves the selection untouched if the picker is closed without choosing a destination', async () => {
      showModal.mockResolvedValueOnce(undefined);

      await render(Page, { props: { data: makePageData() } });
      await vi.waitFor(() => expect(getAll(page.getByTestId('face-tile'))).toHaveLength(3));

      const tiles = getAll(page.getByTestId('face-tile'));
      await userEvent.click(tiles[0]);
      await userEvent.click(page.getByTestId('bulk-other').element());

      await vi.waitFor(() => expect(showModal).toHaveBeenCalled());

      // Selection (and its "owner" state) survives an uncommitted picker — the bulk bar is still showing.
      expect(page.getByTestId('face-bulk-bar').element()).toBeInTheDocument();
      expect(getAll(page.getByTestId('face-tile'))[0]).toHaveAttribute('data-state', 'owner');
    });
  });

  // ---- Slice 5: "Not a face" bulk action (detach) — mirrors the Keep here (stay) / Confirm-lock wiring ----

  describe('Bulk actions — Not a face (detach)', () => {
    it('tags the selected tile detach (slate ribbon, grayscale) and updates the tally, clearing the selection', async () => {
      await render(Page, { props: { data: makePageData() } });
      await vi.waitFor(() => expect(getAll(page.getByTestId('face-tile'))).toHaveLength(3));

      const tiles = getAll(page.getByTestId('face-tile'));
      await userEvent.click(tiles[0]);
      await vi.waitFor(() => expect(page.getByTestId('face-bulk-bar').element()).toBeInTheDocument());

      await userEvent.click(page.getByTestId('bulk-detach').element());

      await vi.waitFor(() => {
        // Bulk actions clear the selection, swapping the dock back to the summary.
        expect(page.getByTestId('face-bulk-bar').query()).not.toBeInTheDocument();
        expect(page.getByTestId('tally').element()).toBeInTheDocument();
      });

      const refreshedTiles = getAll(page.getByTestId('face-tile'));
      expect(refreshedTiles[0]).toHaveAttribute('data-state', 'detach');
      expect(
        page.getByText('admin.face_cleanup_review_tile_detach_ribbon', { exact: true }).element(),
      ).toBeInTheDocument();

      // The tile's thumbnail is grayed out (mockup: filter: grayscale(1) opacity(0.55)). alt="" gives the
      // image role="presentation" (no accessible name), so query it directly rather than via getByRole.
      const image = refreshedTiles[0].querySelector('img');
      expect(image).not.toBeNull();
      expect(image?.getAttribute('style')).toContain('grayscale(1)');
      expect(image?.getAttribute('style')).toContain('opacity(0.55)');

      // The tally's "Detach" chip now reads 1 and is no longer dimmed (opacity-40 = zero-count).
      const tally = page.getByTestId('tally').element();
      const detachLabel = page
        .elementLocator(tally)
        .getByText('admin.face_cleanup_review_tally_detach', { exact: true })
        .element();
      const detachChip = detachLabel.parentElement!;
      expect(detachChip).not.toHaveClass('opacity-40');
      expect(detachChip).toMatchTextContent('1');
    });

    it('includes the detached face in `detach` and excludes it from `moveToPerson` on Apply', async () => {
      await render(Page, { props: { data: makePageData() } });
      await vi.waitFor(() => expect(getAll(page.getByTestId('face-tile'))).toHaveLength(3));

      const tiles = getAll(page.getByTestId('face-tile'));
      await userEvent.click(tiles[0]); // face-1, suspected owner-a
      await userEvent.click(page.getByTestId('bulk-detach').element());

      // Detaching is irreversible, so Apply routes through the confirmation first.
      showModal.mockResolvedValueOnce(true);
      await userEvent.click(page.getByTestId('apply-btn').element());

      await vi.waitFor(() => {
        expect(resolveFaces).toHaveBeenCalledWith({
          faceRepairResolveRequestDto: {
            personId: PERSON_ID,
            moveToPerson: [
              { destinationPersonId: OWNER_A_ID, faceIds: ['face-2'], lock: false },
              { destinationPersonId: OWNER_B_ID, faceIds: ['face-3'], lock: false },
            ],
            stay: [],
            lock: [],
            detach: ['face-1'],
            unknown: [],
          },
        });
      });
    });
  });

  // "Not a face" is the only action on this page that cannot be undone — it retires the detected face for good,
  // and nothing in the app brings it back. It also sits one button away from "Unknown person", which means the
  // OPPOSITE thing. These tests pin the guard against that slip.
  //
  // S12.4: the confirmation is a real `modalManager.show(ConfirmModal, …)` dialog, not a hand-rolled overlay —
  // Escape/backdrop dismissal and focus handling are ConfirmModal's own responsibility (covered where that
  // component is itself tested); what this page owns and must prove is: it opens the dialog with the right
  // copy, a decline (`onClose(false)` — exactly what Escape and the Cancel button both produce) issues no
  // `resolveFaces` call, and a confirm (`onClose(true)`) issues exactly one with the expected payload.
  describe('Destructive Apply — confirmation before discarding faces', () => {
    const stageDetach = async () => {
      await render(Page, { props: { data: makePageData() } });
      await vi.waitFor(() => expect(getAll(page.getByTestId('face-tile'))).toHaveLength(3));
      await userEvent.click(getAll(page.getByTestId('face-tile'))[0]);
      await userEvent.click(page.getByTestId('bulk-detach').element());
    };

    it('does NOT commit anything when Apply carries a detached face — it asks first, with the right copy', async () => {
      let settleConfirm!: (confirmed: boolean) => void;
      showModal.mockReturnValueOnce(
        new Promise((resolve) => {
          settleConfirm = resolve as (confirmed: boolean) => void;
        }) as never,
      );
      await stageDetach();

      await userEvent.click(page.getByTestId('apply-btn').element());

      await vi.waitFor(() =>
        expect(showModal).toHaveBeenCalledWith(
          ConfirmModal,
          expect.objectContaining({
            title: 'admin.face_cleanup_review_detach_confirm_title',
            prompt: 'admin.face_cleanup_review_detach_confirm_body',
            confirmText: 'admin.face_cleanup_review_detach_confirm_cta',
            confirmColor: 'danger',
          }),
        ),
      );
      // The whole point: the destructive resolve has NOT been sent yet — the dialog is still pending.
      expect(resolveFaces).not.toHaveBeenCalled();
      expect(goto).not.toHaveBeenCalled();

      // F31 item 4: this message doesn't reference {count} at all — it must not be handed one, the exact
      // "argument the message never interpolates" defect the item calls out.
      const bodyTranslation = translations.findLast((t) => t.key === 'admin.face_cleanup_review_detach_confirm_body');
      expect(bodyTranslation?.values?.count).toBeUndefined();

      settleConfirm(false);
      await vi.waitFor(() => expect(resolveFaces).not.toHaveBeenCalled());
    });

    it('cancelling (Escape/backdrop/Cancel all resolve false) commits nothing and leaves the staged review intact', async () => {
      showModal.mockResolvedValueOnce(false);
      await stageDetach();

      await userEvent.click(page.getByTestId('apply-btn').element());

      await vi.waitFor(() => expect(showModal).toHaveBeenCalledWith(ConfirmModal, expect.anything()));
      expect(resolveFaces).not.toHaveBeenCalled();
      // The staged decision survives the cancel — the admin returns to their review, not to a blank slate.
      expect(getAll(page.getByTestId('face-tile'))[0]).toHaveAttribute('data-state', 'detach');
    });

    it('confirming issues exactly one resolveFaces call carrying the detached face', async () => {
      showModal.mockResolvedValueOnce(true);
      await stageDetach();

      await userEvent.click(page.getByTestId('apply-btn').element());

      await vi.waitFor(() => expect(resolveFaces).toHaveBeenCalledTimes(1));
      expect(resolveFaces).toHaveBeenCalledWith({
        faceRepairResolveRequestDto: {
          personId: PERSON_ID,
          moveToPerson: [
            { destinationPersonId: OWNER_A_ID, faceIds: ['face-2'], lock: false },
            { destinationPersonId: OWNER_B_ID, faceIds: ['face-3'], lock: false },
          ],
          stay: [],
          lock: [],
          detach: ['face-1'],
          unknown: [],
        },
      });
      // S11 (slice 12d): a successful apply on the GUIDED page navigates back to the scan console — its OWN
      // destination, Route.faceCleanupScan(), which differs from the manual sibling's Route.faceCleanupPeople().
      // Every other goto assertion on this page is negative (error/pending paths); this is the positive control.
      await vi.waitFor(() => expect(goto).toHaveBeenCalledWith(Route.faceCleanupScan()));
    });

    it('does NOT ask when nothing is being discarded — a routine Apply goes straight through', async () => {
      await render(Page, { props: { data: makePageData() } });
      await vi.waitFor(() => expect(getAll(page.getByTestId('face-tile'))).toHaveLength(3));

      // Every face stays in the default `owner` state: nothing destructive, so no confirmation. Prompting on
      // every Apply would train the admin to click past the one prompt that matters.
      await userEvent.click(page.getByTestId('apply-btn').element());

      await vi.waitFor(() => expect(resolveFaces).toHaveBeenCalled());
      expect(showModal).not.toHaveBeenCalledWith(ConfirmModal, expect.anything());
    });

    it('does NOT ask for the Unknown person action — parking a stranger is reversible', async () => {
      await render(Page, { props: { data: makePageData() } });
      await vi.waitFor(() => expect(getAll(page.getByTestId('face-tile'))).toHaveLength(3));
      await userEvent.click(getAll(page.getByTestId('face-tile'))[0]);
      await userEvent.click(page.getByTestId('bulk-unknown').element());

      await userEvent.click(page.getByTestId('apply-btn').element());

      await vi.waitFor(() => expect(resolveFaces).toHaveBeenCalled());
      expect(showModal).not.toHaveBeenCalledWith(ConfirmModal, expect.anything());
    });
  });

  // ---- "Unknown person": a real face the admin cannot name (the case that made the review unfinishable) ----

  describe('Bulk actions — Unknown person', () => {
    it('tags the selected tile unknown WITHOUT graying it out (it is a real face) and updates the tally', async () => {
      await render(Page, { props: { data: makePageData() } });
      await vi.waitFor(() => expect(getAll(page.getByTestId('face-tile'))).toHaveLength(3));

      await userEvent.click(getAll(page.getByTestId('face-tile'))[0]);
      await vi.waitFor(() => expect(page.getByTestId('face-bulk-bar').element()).toBeInTheDocument());

      await userEvent.click(page.getByTestId('bulk-unknown').element());

      await vi.waitFor(() => expect(page.getByTestId('face-bulk-bar').query()).not.toBeInTheDocument());

      const refreshedTiles = getAll(page.getByTestId('face-tile'));
      expect(refreshedTiles[0]).toHaveAttribute('data-state', 'unknown');
      expect(
        page.getByText('admin.face_cleanup_review_tile_unknown_ribbon', { exact: true }).element(),
      ).toBeInTheDocument();

      // Unlike "Not a face", the crop is NOT desaturated — this face is a real person, just an unnamed one.
      const image = refreshedTiles[0].querySelector('img');
      expect(image?.getAttribute('style') ?? '').not.toContain('grayscale(1)');

      const tally = page.getByTestId('tally').element();
      const unknownChip = page
        .elementLocator(tally)
        .getByText('admin.face_cleanup_review_tally_unknown', { exact: true })
        .element().parentElement!;
      expect(unknownChip).not.toHaveClass('opacity-40');
      expect(unknownChip).toMatchTextContent('1');
    });

    it('sends the face in `unknown` and excludes it from `moveToPerson` on Apply', async () => {
      await render(Page, { props: { data: makePageData() } });
      await vi.waitFor(() => expect(getAll(page.getByTestId('face-tile'))).toHaveLength(3));

      await userEvent.click(getAll(page.getByTestId('face-tile'))[0]); // face-1, suspected owner-a
      await userEvent.click(page.getByTestId('bulk-unknown').element());
      await userEvent.click(page.getByTestId('apply-btn').element());

      await vi.waitFor(() => {
        expect(resolveFaces).toHaveBeenCalledWith({
          faceRepairResolveRequestDto: {
            personId: PERSON_ID,
            moveToPerson: [
              { destinationPersonId: OWNER_A_ID, faceIds: ['face-2'], lock: false },
              { destinationPersonId: OWNER_B_ID, faceIds: ['face-3'], lock: false },
            ],
            stay: [],
            lock: [],
            detach: [],
            unknown: ['face-1'],
          },
        });
      });
    });
  });

  // ---- Rest-of-cluster (own self-contained flow, now also posting through `resolve` — Slice 6) ----

  describe('Rest-of-cluster via resolve', () => {
    // S12.5: same three assertions as the detach confirmation (S12.4) — a real ConfirmModal, a decline that
    // posts nothing, a confirm that posts exactly once with the expected payload.
    it('Move entire cluster: opens a ConfirmModal with the right copy and posts nothing until confirmed', async () => {
      let settleConfirm!: (confirmed: boolean) => void;
      showModal.mockReturnValueOnce(
        new Promise((resolve) => {
          settleConfirm = resolve as (confirmed: boolean) => void;
        }) as never,
      );

      await render(Page, { props: { data: makePageData() } });
      await vi.waitFor(() => expect(getAll(page.getByTestId('face-tile'))).toHaveLength(3));

      await userEvent.click(page.getByTestId('move-entire-btn').element());

      await vi.waitFor(() =>
        expect(showModal).toHaveBeenCalledWith(
          ConfirmModal,
          expect.objectContaining({
            title: 'admin.face_cleanup_review_move_entire_confirm_title',
            prompt: 'admin.face_cleanup_review_move_entire_confirm_body',
            confirmText: 'admin.face_cleanup_review_move_entire_confirm_cta',
          }),
        ),
      );
      expect(resolveFaces).not.toHaveBeenCalled();

      settleConfirm(false);
      await vi.waitFor(() => expect(resolveFaces).not.toHaveBeenCalled());
    });

    it('Move entire cluster: confirming the modal calls resolveFaces exactly once with entireCluster', async () => {
      showModal.mockResolvedValueOnce(true);
      await render(Page, { props: { data: makePageData() } });
      await vi.waitFor(() => expect(getAll(page.getByTestId('face-tile'))).toHaveLength(3));

      await userEvent.click(page.getByTestId('move-entire-btn').element());

      await vi.waitFor(() => expect(resolveFaces).toHaveBeenCalledTimes(1));
      expect(resolveFaces).toHaveBeenCalledWith({
        faceRepairResolveRequestDto: {
          personId: PERSON_ID,
          entireCluster: { destinationPersonId: OWNER_A_ID },
        },
      });
    });

    // The rest-of-cluster section used to COMMIT its own independent resolve, which drained the person from the
    // console while every staged flagged decision was silently discarded (and came back on the next scan).
    // Ticking a rest face now only STAGES it into the one terminal Apply.
    it('has no separate rest-move commit button — the rest selection is staged, not committed', async () => {
      vi.mocked(getFaceRepairClusterFaces).mockResolvedValue({
        faces: [{ assetFaceId: 'rest-1' }, { assetFaceId: 'rest-2' }],
        total: 2,
        hasMore: false,
      } as unknown as FaceRepairClusterFacesResponseDto);

      await render(Page, { props: { data: makePageData() } });
      await vi.waitFor(() => expect(getAll(page.getByTestId('rest-tile'))).toHaveLength(2));

      await userEvent.click(getAll(page.getByTestId('rest-tile'))[0]);

      expect(resolveFaces).not.toHaveBeenCalled();
    });

    it('folds the staged rest faces into the single Apply, in ONE resolve alongside the flagged faces', async () => {
      vi.mocked(getFaceRepairClusterFaces).mockResolvedValue({
        faces: [{ assetFaceId: 'rest-1' }, { assetFaceId: 'rest-2' }],
        total: 2,
        hasMore: false,
      } as unknown as FaceRepairClusterFacesResponseDto);

      await render(Page, { props: { data: makePageData() } });
      await vi.waitFor(() => expect(getAll(page.getByTestId('rest-tile'))).toHaveLength(2));

      await userEvent.click(getAll(page.getByTestId('rest-tile'))[0]);

      // The dock now tells the admin the added face is part of what Apply will do — it swaps to the
      // "+ N added" label and tallies the addition (this spec's t() echoes keys, so the count itself is
      // asserted on the chip, which renders it literally).
      await vi.waitFor(() => {
        expect(page.getByTestId('apply-btn').element()).toMatchTextContent(
          'admin.face_cleanup_review_apply_label_added',
        );
        expect(page.getByTestId('tally-added').element()).toMatchTextContent('+1');
      });

      await userEvent.click(page.getByTestId('apply-btn').element());

      await vi.waitFor(() => expect(resolveFaces).toHaveBeenCalledTimes(1));
      const request = vi.mocked(resolveFaces).mock.calls[0][0].faceRepairResolveRequestDto;
      // face-1/face-2 (flagged, suspecting owner A) and the staged rest face all ride the owner-A group.
      const ownerAGroup = request.moveToPerson?.find((group) => group.destinationPersonId === OWNER_A_ID);
      expect(ownerAGroup?.faceIds.sort()).toEqual(['face-1', 'face-2', 'rest-1'].sort());
      // ...and the mixed cluster's owner-B face still rides its own group — the rest face never lands there.
      const ownerBGroup = request.moveToPerson?.find((group) => group.destinationPersonId === OWNER_B_ID);
      expect(ownerBGroup?.faceIds).toEqual(['face-3']);
    });

    // The bug that ate a whole-cluster move: the server refuses a resolve while a scan is running (409), and
    // the client swallowed it — no banner, nothing moved, and the admin believed it had worked.
    it('surfaces a rejected Move entire cluster instead of swallowing it, and does not navigate away', async () => {
      vi.mocked(resolveFaces).mockRejectedValue({ status: 409 });
      showModal.mockResolvedValueOnce(true);

      await render(Page, { props: { data: makePageData() } });
      await vi.waitFor(() => expect(getAll(page.getByTestId('face-tile'))).toHaveLength(3));

      await userEvent.click(page.getByTestId('move-entire-btn').element());

      await vi.waitFor(() => {
        expect(
          page.getByText('admin.face_cleanup_review_apply_conflict', { exact: true }).element(),
        ).toBeInTheDocument();
      });
      expect(goto).not.toHaveBeenCalled();
    });

    it('reports what the server actually did after a successful apply', async () => {
      vi.mocked(resolveFaces).mockResolvedValue({
        moved: 2,
        declined: 1,
        locked: 0,
        detached: 0,
        unknown: 0,
        skipped: 0,
      });

      await render(Page, { props: { data: makePageData() } });
      await vi.waitFor(() => expect(getAll(page.getByTestId('face-tile'))).toHaveLength(3));

      await userEvent.click(page.getByTestId('apply-btn').element());

      await vi.waitFor(() => {
        expect(toastManager.primary).toHaveBeenCalledWith(
          expect.stringContaining('admin.face_cleanup_review_apply_summary'),
        );
      });
    });
  });

  // ---- F25: a failed rest-of-cluster load must not leave "Move entire cluster" naming a count it can't back up ----
  describe('Rest-load failure disables the whole-cluster action (F25)', () => {
    it('S11.9: with the rest-load failed, the whole-cluster action is disabled with an explanation, and the flagged grid still renders', async () => {
      vi.mocked(getFaceRepairClusterFaces).mockRejectedValue(new Error('network blip'));

      await render(Page, { props: { data: makePageData() } });
      await vi.waitFor(() => expect(getAll(page.getByTestId('face-tile'))).toHaveLength(3));

      await vi.waitFor(() => expect(page.getByTestId('move-entire-btn').element()).toBeDisabled());
      expect(page.getByTestId('rest-load-error').element()).toBeInTheDocument();
      // Positive control: the flagged grid (unrelated to the rest-of-cluster load) still renders normally —
      // the failure is scoped to the rest section, not a full-page failure.
      expect(getAll(page.getByTestId('face-tile'))).toHaveLength(3);
    });

    it('retrying a failed rest-load re-enables the whole-cluster action once it succeeds', async () => {
      vi.mocked(getFaceRepairClusterFaces)
        .mockRejectedValueOnce(new Error('network blip'))
        .mockResolvedValueOnce({
          faces: [{ assetFaceId: 'rest-1' }],
          total: 1,
          hasMore: false,
        } as unknown as FaceRepairClusterFacesResponseDto);

      await render(Page, { props: { data: makePageData() } });
      await vi.waitFor(() => expect(page.getByTestId('rest-load-error').element()).toBeInTheDocument());
      expect(page.getByTestId('move-entire-btn').element()).toBeDisabled();

      await userEvent.click(page.getByTestId('rest-load-error-retry').element());

      await vi.waitFor(() => expect(page.getByTestId('rest-load-error').query()).not.toBeInTheDocument());
      expect(page.getByTestId('move-entire-btn').element()).toBeEnabled();
    });

    // S11.10 (pin): with a successful rest load, the confirm copy's count is restTotal + flagged.length (2 rest
    // + 3 flagged = 5) — not just the flagged count alone. Mutated/reverted below to prove this can fail.
    it('S11.10 (pin): with a successful rest load, the confirm copy shows restTotal + flagged.length', async () => {
      vi.mocked(getFaceRepairClusterFaces).mockResolvedValue({
        faces: [{ assetFaceId: 'rest-1' }, { assetFaceId: 'rest-2' }],
        total: 2,
        hasMore: false,
      } as unknown as FaceRepairClusterFacesResponseDto);
      showModal.mockResolvedValueOnce(true);

      await render(Page, { props: { data: makePageData() } });
      await vi.waitFor(() => expect(page.getByTestId('move-entire-btn').element()).toBeEnabled());

      await userEvent.click(page.getByTestId('move-entire-btn').element());

      await vi.waitFor(() =>
        expect(
          translations.some(
            // B3: a NUMBER, not '5'. The count used to be pre-formatted with toLocaleString(), which made
            // ICU compute `#` as `"2,952" - 0` = NaN on any cluster past a thousand faces.
            (t) => t.key === 'admin.face_cleanup_review_move_entire_confirm_body' && t.values?.count === 5,
          ),
        ).toBe(true),
      );
    });

    it('says the Hungarian article of its number', async () => {
      vi.mocked(getFaceRepairClusterFaces).mockResolvedValue({
        faces: [{ assetFaceId: 'rest-1' }, { assetFaceId: 'rest-2' }],
        total: 2,
        hasMore: false,
      } as unknown as FaceRepairClusterFacesResponseDto);
      showModal.mockResolvedValueOnce(false);
      addMessages('hu', {
        admin: { face_cleanup_review_move_entire_confirm_body: 'Mind a(z) {count} arc átkerül ide: {owner}' },
      });
      await locale.set('hu');

      await render(Page, { props: { data: makePageData() } });
      await vi.waitFor(() => expect(page.getByTestId('move-entire-btn').element()).toBeEnabled());
      await userEvent.click(page.getByTestId('move-entire-btn').element());

      await vi.waitFor(() =>
        expect(showModal).toHaveBeenCalledWith(
          ConfirmModal,
          expect.objectContaining({ prompt: expect.stringMatching(/^Mind az 5 arc átkerül ide: /) }),
        ),
      );
      await locale.set('dev');
    });
  });

  // ---- Actions help: two entry points, one modal ----
  // The bulk bar only exists once a face is selected, so the banner (i) is the one a confused admin finds
  // before touching anything; the bulk-bar (i) is the one they reach for mid-task. The modal's own content is
  // covered by FaceActionsHelpModal.spec.ts — here we only verify both buttons open it.

  describe('Actions help modal', () => {
    it('opens the help modal from the review banner, before anything is selected', async () => {
      await render(Page, { props: { data: makePageData() } });
      await vi.waitFor(() => expect(getAll(page.getByTestId('face-tile'))).toHaveLength(3));

      expect(page.getByTestId('face-bulk-bar').query()).not.toBeInTheDocument();
      await userEvent.click(page.getByTestId('banner-help').element());

      expect(showModal).toHaveBeenCalledWith(FaceActionsHelpModal, expect.objectContaining({ mode: 'guided' }));
    });

    it('opens the same help modal from the bulk bar once a face is selected', async () => {
      await render(Page, { props: { data: makePageData() } });
      await vi.waitFor(() => expect(getAll(page.getByTestId('face-tile'))).toHaveLength(3));

      await userEvent.click(getAll(page.getByTestId('face-tile'))[0]);
      await vi.waitFor(() => expect(page.getByTestId('face-bulk-bar').element()).toBeInTheDocument());

      await userEvent.click(page.getByTestId('face-bulk-help').element());

      expect(showModal).toHaveBeenCalledWith(FaceActionsHelpModal, expect.objectContaining({ mode: 'guided' }));
    });

    it('keeps the selection intact when the help modal is dismissed', async () => {
      await render(Page, { props: { data: makePageData() } });
      await vi.waitFor(() => expect(getAll(page.getByTestId('face-tile'))).toHaveLength(3));

      await userEvent.click(getAll(page.getByTestId('face-tile'))[0]);
      await vi.waitFor(() => expect(page.getByTestId('face-bulk-bar').element()).toBeInTheDocument());
      await userEvent.click(page.getByTestId('face-bulk-help').element());

      // The bar only renders while something is selected, so its survival IS the selection surviving.
      expect(page.getByTestId('face-bulk-bar').element()).toBeInTheDocument();
      expect(page.getByTestId('face-bulk-bar').element()).toMatchTextContent('1');
      expect(getAll(page.getByTestId('face-tile'))[0]).toHaveAttribute('data-state', 'owner');
    });
  });

  // ---- bonus: existing graceful empty state preserved (design §8.5 P5) ----

  it('gracefully shows "no flagged faces" when getFaceRepairPersonFaces returns empty', async () => {
    vi.mocked(getFaceRepairPersonFaces).mockResolvedValue({
      personId: PERSON_ID,
      flaggedFaces: [],
    } as unknown as FaceRepairPersonFacesDto);

    await render(Page, { props: { data: makePageData() } });

    await vi.waitFor(() => {
      expect(page.getByText('admin.face_cleanup_review_no_flagged', { exact: true }).element()).toBeInTheDocument();
    });
    expect(page.getByTestId('face-tile').elements()).toHaveLength(0);
    expect(page.getByTestId('face-dock').query()).not.toBeInTheDocument();

    // S11 (slice 12d): the empty state's back button is the OTHER goto call site on this page (handleCancel) —
    // unconditional, unlike the Apply success path above.
    await userEvent.click(page.getByRole('button', { name: 'admin.face_cleanup_mode_guided', exact: true }).element());
    expect(goto).toHaveBeenCalledWith(Route.faceCleanupScan());
  });

  // ---- D17: a failed INITIAL load must not render as the reassuring "no flagged faces" empty state ----

  it('shows a load-error state (not the graceful empty state) when the initial load fails, and Retry re-fetches', async () => {
    vi.mocked(getFaceRepairPersonFaces).mockRejectedValueOnce(new Error('network down'));

    await render(Page, { props: { data: makePageData() } });

    await vi.waitFor(() => {
      expect(page.getByTestId('load-error-banner').element()).toBeInTheDocument();
    });
    expect(page.getByText('admin.face_cleanup_review_no_flagged', { exact: true }).query()).not.toBeInTheDocument();

    vi.mocked(getFaceRepairPersonFaces).mockResolvedValueOnce({
      personId: PERSON_ID,
      flaggedFaces: makeFlaggedFaces(),
    } as unknown as FaceRepairPersonFacesDto);
    await userEvent.click(page.getByTestId('load-error-retry').element());

    await vi.waitFor(() => {
      expect(getAll(page.getByTestId('face-tile'))).toHaveLength(3);
      expect(page.getByTestId('load-error-banner').query()).not.toBeInTheDocument();
    });
  });

  describe('Destination identity', () => {
    const cards = () => getAll(page.getByTestId('destination-card'));

    it('identifies each destination by thumbnail, name and its own face count', async () => {
      await render(Page, { props: { data: makePageData() } });

      await vi.waitFor(() => expect(cards()).toHaveLength(2));
      const first = cards()[0];
      // Not getByRole('img'): every other person/face thumbnail in this admin console (ConfidentLane,
      // people/+page, the reviewed-person header on this very page) pairs an `alt=""` decorative <img> with
      // adjacent visible text, which the accessibility tree maps to role "presentation", not "img" — querying
      // the element directly matches that established convention instead of asserting an accessible name this
      // thumbnail was never meant to have.
      const image = first.querySelector('img');
      expect(image).toHaveAttribute('src', '/api/admin/face-repair/faces/thumb-a/thumbnail');
      expect(page.elementLocator(first).getByText('Armin', { exact: true }).element()).toBeInTheDocument();
      expect(
        translations.some((t) => t.key === 'admin.face_cleanup_review_dest_size' && t.values?.count === 1204),
      ).toBe(true);
    });

    it('states the routing share separately from the destination size', async () => {
      await render(Page, { props: { data: makePageData() } });

      await vi.waitFor(() => expect(cards()).toHaveLength(2));
      expect(translations.some((t) => t.key === 'admin.face_cleanup_review_dest_routes' && t.values?.count === 2)).toBe(
        true,
      );
    });

    it('links each destination to its cluster page in a new tab, so staged decisions survive', async () => {
      await render(Page, { props: { data: makePageData() } });

      await vi.waitFor(() => expect(cards()).toHaveLength(2));
      const link = page.elementLocator(cards()[0]).getByTestId('destination-open').element();
      expect(link).toHaveAttribute('href', `/admin/face-cleanup/people/${OWNER_A_ID}`);
      expect(link).toHaveAttribute('target', '_blank');
      expect(link).toHaveAttribute('rel', expect.stringContaining('noopener'));
    });

    it('lists the largest routing share first and collapses past the third', async () => {
      const many = makeScanPerson({
        suspectedOwners: Array.from({ length: 5 }, (_, i) => ({
          ownerPersonId: `owner-${i}`,
          ownerName: `Owner ${i}`,
          thumbnailFaceId: null,
          count: i + 1,
          ownerFaceCount: 10,
          ownerMissing: false,
        })),
      });
      vi.mocked(getLatestScan).mockResolvedValue(makeCompletedScan([many]) as unknown as object);

      await render(Page, { props: { data: makePageData() } });

      await vi.waitFor(() => expect(cards()).toHaveLength(3));
      expect(page.elementLocator(cards()[0]).getByText('Owner 4', { exact: true }).element()).toBeInTheDocument();

      await userEvent.click(page.getByTestId('destination-more').element());
      await vi.waitFor(() => expect(cards()).toHaveLength(5));
    });

    it('orders two equally-sized destinations deterministically', async () => {
      const tied = makeScanPerson({
        suspectedOwners: [
          {
            ownerPersonId: 'zzz',
            ownerName: 'Zoe',
            thumbnailFaceId: null,
            count: 5,
            ownerFaceCount: 1,
            ownerMissing: false,
          },
          {
            ownerPersonId: 'aaa',
            ownerName: 'Ada',
            thumbnailFaceId: null,
            count: 5,
            ownerFaceCount: 1,
            ownerMissing: false,
          },
        ],
      });
      vi.mocked(getLatestScan).mockResolvedValue(makeCompletedScan([tied]) as unknown as object);

      await render(Page, { props: { data: makePageData() } });

      await vi.waitFor(() => expect(cards()).toHaveLength(2));
      expect(page.elementLocator(cards()[0]).getByText('Ada', { exact: true }).element()).toBeInTheDocument();
    });

    it('names no destination at all when the scan could not attribute the faces', async () => {
      const orphan = makeScanPerson({ suspectedOwners: [] });
      vi.mocked(getLatestScan).mockResolvedValue(makeCompletedScan([orphan]) as unknown as object);

      await render(Page, { props: { data: makePageData() } });

      await vi.waitFor(() => expect(page.getByTestId('destination-none').element()).toBeInTheDocument());
      expect(page.getByTestId('destination-card').elements()).toHaveLength(0);
      // No card means no destination is named. Do NOT assert that the "unnamed cluster" KEY went untranslated:
      // the page's ownerName/destinationName derivations still fall back to it for the tile ribbons, so that
      // assertion would fail for a reason unrelated to what this test is about.
    });

    it('warns that a destination no longer exists instead of rendering it as usable', async () => {
      const gone = makeScanPerson({
        suspectedOwners: [
          {
            ownerPersonId: OWNER_A_ID,
            ownerName: null,
            thumbnailFaceId: null,
            count: 2,
            ownerFaceCount: 0,
            ownerMissing: true,
          },
        ],
      });
      vi.mocked(getLatestScan).mockResolvedValue(makeCompletedScan([gone]) as unknown as object);

      await render(Page, { props: { data: makePageData() } });

      await vi.waitFor(() => expect(page.getByTestId('destination-gone').element()).toBeInTheDocument());
      expect(page.getByTestId('destination-open').query()).not.toBeInTheDocument();
    });

    it('renders a placeholder rather than a broken image when a destination has no thumbnail', async () => {
      await render(Page, { props: { data: makePageData() } });

      await vi.waitFor(() => expect(cards()).toHaveLength(2));
      // Owner B has thumbnailFaceId: null. The person-scoped fallback 403s for a cluster the admin does not
      // own, so there must be no <img> at all. Not getByRole('img'): an <img alt=""> (this component's own
      // placeholder-less thumbnail markup, and the convention used everywhere else in this admin console) maps
      // to role "presentation", not "img" — getByRole('img') finds nothing whether or not an <img> is
      // present, so it can never catch a broken image slipping back in here. A direct DOM query has teeth.
      expect(cards()[1].querySelector('img')).toBeNull();
      expect(page.elementLocator(cards()[1]).getByTestId('destination-placeholder').element()).toBeInTheDocument();
    });
  });

  describe('Destination chooser', () => {
    const chooser = () => page.getByTestId('destination-select').element() as HTMLSelectElement;
    const restFace = (id: string) => ({ assetFaceId: id });

    beforeEach(() => {
      vi.mocked(getFaceRepairClusterFaces).mockResolvedValue({
        faces: [restFace('rest-1'), restFace('rest-2')],
        total: 2,
        hasMore: false,
      } as unknown as FaceRepairClusterFacesResponseDto);
    });

    it('defaults to the destination most flagged faces route to', async () => {
      await render(Page, { props: { data: makePageData() } });
      await vi.waitFor(() => expect(chooser().value).toBe(OWNER_A_ID));
    });

    it("sends staged rest-of-cluster faces to the chosen destination, not the scan's first guess", async () => {
      await render(Page, { props: { data: makePageData() } });
      await vi.waitFor(() => expect(page.getByTestId('select-all-btn').element()).toBeEnabled());

      await userEvent.selectOptions(chooser(), OWNER_B_ID);
      await userEvent.click(page.getByTestId('select-all-btn').element());
      await userEvent.click(page.getByTestId('apply-btn').element());

      await vi.waitFor(() => expect(resolveFaces).toHaveBeenCalled());
      const request = vi.mocked(resolveFaces).mock.calls[0][0].faceRepairResolveRequestDto;
      const group = request.moveToPerson!.find((g) => g.faceIds.includes('rest-1'))!;
      expect(group.destinationPersonId).toBe(OWNER_B_ID);
    });

    it('re-routes already-staged faces when the destination changes, and says so on the dock chip', async () => {
      await render(Page, { props: { data: makePageData() } });
      await vi.waitFor(() => expect(page.getByTestId('select-all-btn').element()).toBeEnabled());

      await userEvent.click(page.getByTestId('select-all-btn').element());
      await vi.waitFor(() => expect(page.getByTestId('tally-added').element()).toBeInTheDocument());
      await userEvent.selectOptions(chooser(), OWNER_B_ID);

      await vi.waitFor(() =>
        expect(
          translations.some((t) => t.key === 'admin.face_cleanup_review_tally_added' && t.values?.name === 'Berta'),
        ).toBe(true),
      );
    });

    it('names the chosen destination in the move-entire confirmation', async () => {
      showModal.mockResolvedValueOnce(true);
      await render(Page, { props: { data: makePageData() } });
      await vi.waitFor(() => expect(page.getByTestId('move-entire-btn').element()).toBeEnabled());

      await userEvent.selectOptions(chooser(), OWNER_B_ID);
      await userEvent.click(page.getByTestId('move-entire-btn').element());

      await vi.waitFor(() => expect(resolveFaces).toHaveBeenCalled());
      const request = vi.mocked(resolveFaces).mock.calls[0][0].faceRepairResolveRequestDto;
      expect(request.entireCluster).toEqual({ destinationPersonId: OWNER_B_ID });
      expect(
        translations.some(
          (t) => t.key === 'admin.face_cleanup_review_move_entire_confirm_body' && t.values?.owner === 'Berta',
        ),
      ).toBe(true);
    });

    it('offers no destination that no longer exists', async () => {
      const gone = makeScanPerson({
        suspectedOwners: [
          {
            ownerPersonId: OWNER_A_ID,
            ownerName: 'Armin',
            thumbnailFaceId: null,
            count: 2,
            ownerFaceCount: 0,
            ownerMissing: true,
          },
          {
            ownerPersonId: OWNER_B_ID,
            ownerName: 'Berta',
            thumbnailFaceId: null,
            count: 1,
            ownerFaceCount: 88,
            ownerMissing: false,
          },
        ],
      });
      vi.mocked(getLatestScan).mockResolvedValue(makeCompletedScan([gone]) as unknown as object);

      await render(Page, { props: { data: makePageData() } });

      await vi.waitFor(() => expect(chooser()).toBeInTheDocument());
      const values = [...chooser().options].map((o) => o.value);
      expect(values).not.toContain(OWNER_A_ID);
      // …and the default moved on to the surviving suggestion rather than a doomed one.
      expect(chooser().value).toBe(OWNER_B_ID);
    });

    it('leaves both bulk actions disabled until a destination is picked, when none survives', async () => {
      const allGone = makeScanPerson({
        suspectedOwners: [
          {
            ownerPersonId: OWNER_A_ID,
            ownerName: 'Armin',
            thumbnailFaceId: null,
            count: 2,
            ownerFaceCount: 0,
            ownerMissing: true,
          },
        ],
      });
      vi.mocked(getLatestScan).mockResolvedValue(makeCompletedScan([allGone]) as unknown as object);

      await render(Page, { props: { data: makePageData() } });

      await vi.waitFor(() => expect(page.getByTestId('move-entire-btn').element()).toBeDisabled());
      expect(page.getByTestId('select-all-btn').element()).toBeDisabled();
    });

    it('enables the bulk actions on an unattributable cluster once a person is chosen', async () => {
      const orphan = makeScanPerson({ suspectedOwners: [] });
      vi.mocked(getLatestScan).mockResolvedValue(makeCompletedScan([orphan]) as unknown as object);
      showModal.mockResolvedValue({ personId: 'chosen-1', name: 'Chosen', lock: false });

      await render(Page, { props: { data: makePageData() } });

      await vi.waitFor(() => expect(page.getByTestId('move-entire-btn').element()).toBeDisabled());
      await userEvent.click(page.getByTestId('destination-choose-other').element());
      await vi.waitFor(() => expect(page.getByTestId('move-entire-btn').element()).toBeEnabled());
    });

    it('refuses to move a cluster into itself, explaining why', async () => {
      showModal.mockResolvedValue({ personId: PERSON_ID, name: 'Jula', lock: false });

      await render(Page, { props: { data: makePageData() } });
      await vi.waitFor(() => expect(page.getByTestId('move-entire-btn').element()).toBeEnabled());

      await userEvent.click(page.getByTestId('destination-choose-other').element());

      await vi.waitFor(() => expect(page.getByTestId('move-entire-btn').element()).toBeDisabled());
      expect(page.getByTestId('destination-self-warning').element()).toBeInTheDocument();
    });

    // A self-move is refused, but individual rest tiles (unlike select-all-btn) were never gated on the same
    // guard — ticking one staged a face the ribbon and the dock chip both named a real destination for, even
    // though buildApplyRequest's own guard would drop it from the resolve. The UI must never affirmatively
    // claim a destination Apply will not honour. This covers the ADD-only half of the gate: the tile was never
    // selected to begin with, so there is nothing to un-stage — only new staging is at stake here.
    it('refuses to newly stage a rest-of-cluster face while the chosen destination cannot be honoured', async () => {
      vi.mocked(getFaceRepairClusterFaces).mockResolvedValue({
        faces: [restFace('rest-1'), restFace('rest-2')],
        total: 2,
        hasMore: false,
      } as unknown as FaceRepairClusterFacesResponseDto);
      showModal.mockResolvedValue({ personId: PERSON_ID, name: 'Jula', lock: false });

      await render(Page, { props: { data: makePageData() } });
      await vi.waitFor(() => expect(getAll(page.getByTestId('rest-tile'))).toHaveLength(2));

      await userEvent.click(page.getByTestId('destination-choose-other').element());
      await vi.waitFor(() => expect(page.getByTestId('destination-self-warning').element()).toBeInTheDocument());

      // The tile now also carries its own inert affordance (disabled + dimmed) — before this, the clicks at
      // least appeared to work even though they silently did nothing.
      await vi.waitFor(() => expect(getAll(page.getByTestId('rest-tile'))[0]).toBeDisabled());

      // A real click cannot reach a disabled tile; dispatch one at it to prove nothing is wired around that.
      getAll(page.getByTestId('rest-tile'))[0].dispatchEvent(new MouseEvent('click', { bubbles: true }));

      expect(getAll(page.getByTestId('rest-tile'))[0]).toHaveAttribute('data-selected', 'false');
      expect(page.getByTestId('tally-added').query()).not.toBeInTheDocument();
    });

    // Reproduces the exact sequence the review found live: stage rest faces onto a VALID destination first,
    // then invalidate that destination (self-move). A prior version of this test asserted the faces got
    // silently un-staged — that contract was rejected outright (a mis-click into a self-move must not destroy
    // a page of deliberate selection), so the faces now stay staged, the chip stops naming the (unusable)
    // destination, and Apply refuses to proceed until the admin resolves the mismatch.
    it('keeps already-staged rest faces when their destination becomes invalid, and blocks Apply instead of dropping them', async () => {
      vi.mocked(getFaceRepairClusterFaces).mockResolvedValue({
        faces: [restFace('rest-1'), restFace('rest-2')],
        total: 2,
        hasMore: false,
      } as unknown as FaceRepairClusterFacesResponseDto);

      await render(Page, { props: { data: makePageData() } });
      await vi.waitFor(() => expect(page.getByTestId('select-all-btn').element()).toBeEnabled());

      await userEvent.click(page.getByTestId('select-all-btn').element());
      await vi.waitFor(() => expect(page.getByTestId('tally-added').element()).toMatchTextContent('+2'));

      showModal.mockResolvedValue({ personId: PERSON_ID, name: 'Jula', lock: false });
      await userEvent.click(page.getByTestId('destination-choose-other').element());

      await vi.waitFor(() => expect(page.getByTestId('destination-self-warning').element()).toBeInTheDocument());

      // Kept, not discarded.
      expect(page.getByTestId('tally-added').element()).toMatchTextContent('+2');
      // ...and the chip stops affirmatively naming a destination Apply will not use.
      expect(
        page
          .elementLocator(page.getByTestId('tally-added').element())
          .getByText('admin.face_cleanup_review_tally_added_pending', { exact: true })
          .element(),
      ).toBeInTheDocument();

      // Closes a gap where this test passed on EITHER guard alone: handleApply's own early return on
      // restBlocked, or the button's `disabled` attribute. A click never reaches the handler on a disabled
      // button, so deleting only `disabled` would ship a visually-enabled Apply that silently does nothing —
      // and this test would still stay green without this assertion.
      expect(page.getByTestId('apply-btn').element()).toBeDisabled();

      page
        .getByTestId('apply-btn')
        .element()
        .dispatchEvent(new MouseEvent('click', { bubbles: true }));

      expect(resolveFaces).not.toHaveBeenCalled();
      expect(page.getByTestId('apply-blocked-reason').element()).toBeInTheDocument();
    });

    // The gate only ever blocks NEW staging — deselecting must always work, or the admin would be stranded
    // with no way out of a blocked state short of finding a valid destination.
    it('still allows un-staging an already-added rest face while destination staging is blocked', async () => {
      vi.mocked(getFaceRepairClusterFaces).mockResolvedValue({
        faces: [restFace('rest-1'), restFace('rest-2')],
        total: 2,
        hasMore: false,
      } as unknown as FaceRepairClusterFacesResponseDto);

      await render(Page, { props: { data: makePageData() } });
      await vi.waitFor(() => expect(page.getByTestId('select-all-btn').element()).toBeEnabled());
      await userEvent.click(page.getByTestId('select-all-btn').element());
      await vi.waitFor(() => expect(getAll(page.getByTestId('rest-tile'))[0]).toHaveAttribute('data-selected', 'true'));

      showModal.mockResolvedValue({ personId: PERSON_ID, name: 'Jula', lock: false });
      await userEvent.click(page.getByTestId('destination-choose-other').element());
      await vi.waitFor(() => expect(page.getByTestId('destination-self-warning').element()).toBeInTheDocument());

      // Already-selected tiles are never disabled — only staging NEW ones is gated.
      expect(getAll(page.getByTestId('rest-tile'))[0]).toBeEnabled();

      await userEvent.click(getAll(page.getByTestId('rest-tile'))[0]);

      await vi.waitFor(() =>
        expect(getAll(page.getByTestId('rest-tile'))[0]).toHaveAttribute('data-selected', 'false'),
      );
    });

    // Item 5 from the review: the no-destination path (an orphan cluster, or every suggestion ownerMissing)
    // used to leave the rest grid looking exactly as clickable as normal while silently doing nothing, with no
    // explanation anywhere. The self-move warning slot now also covers this distinct case.
    it('explains why staging is blocked, and disables the tiles, when no destination has been picked yet', async () => {
      const orphan = makeScanPerson({ suspectedOwners: [] });
      vi.mocked(getLatestScan).mockResolvedValue(makeCompletedScan([orphan]) as unknown as object);
      vi.mocked(getFaceRepairClusterFaces).mockResolvedValue({
        faces: [restFace('rest-1')],
        total: 1,
        hasMore: false,
      } as unknown as FaceRepairClusterFacesResponseDto);

      await render(Page, { props: { data: makePageData() } });

      await vi.waitFor(() => expect(page.getByTestId('destination-pick-warning').element()).toBeInTheDocument());
      expect(page.getByTestId('destination-self-warning').query()).not.toBeInTheDocument();
      expect(page.getByTestId('rest-tile').element()).toBeDisabled();
    });

    // The Promise.all in loadPersonData can land getFaceRepairPersonFaces on one scan and getLatestScan on
    // another, and withCurrentNames drops a person whose live flagged count is 0 while the frozen flaggedFaces
    // snapshot still lists it — either way scanPerson can be null even though there ARE flagged faces to
    // review. handleChooseOtherDestination early-returns with no scanPerson.ownerId to scope the picker to, so
    // the button must stop looking clickable rather than silently doing nothing while the page tells the admin
    // to pick a destination.
    it('disables "Choose someone else..." when scanPerson failed to resolve, even with flagged faces present', async () => {
      vi.mocked(getLatestScan).mockResolvedValue(makeCompletedScan([]) as unknown as object);

      await render(Page, { props: { data: makePageData() } });

      await vi.waitFor(() => expect(page.getByTestId('destination-pick-warning').element()).toBeInTheDocument());
      expect(page.getByTestId('destination-choose-other').element()).toBeDisabled();
    });

    // A prior version of this test only re-chose the default (OWNER_A_ID) after a dismiss with nothing ever
    // chosen first — that passes even with the dismiss-guard deleted, because `destinationId` falls back to
    // `selectable[0]` regardless. This version establishes a destination the fallback would NOT reproduce
    // (`chosen-1`, not one of the scan's own suggestions) before dismissing a second picker, so only a real
    // "leave it exactly as it was" guard can keep the assertion true.
    it('leaves an already-chosen destination in place when a later picker is dismissed', async () => {
      showModal.mockResolvedValueOnce({ personId: 'chosen-1', name: 'Chosen', lock: false });

      await render(Page, { props: { data: makePageData() } });
      await vi.waitFor(() => expect(chooser().value).toBe(OWNER_A_ID));

      await userEvent.click(page.getByTestId('destination-choose-other').element());
      await vi.waitFor(() => expect(chooser().value).toBe('chosen-1'));

      showModal.mockResolvedValueOnce(undefined);
      await userEvent.click(page.getByTestId('destination-choose-other').element());

      await vi.waitFor(() => expect(chooser().value).toBe('chosen-1'));
    });

    it('opens the destination picker without the re-flag lock it cannot honour', async () => {
      await render(Page, { props: { data: makePageData() } });
      await vi.waitFor(() => expect(page.getByTestId('move-entire-btn').element()).toBeEnabled());

      await userEvent.click(page.getByTestId('destination-choose-other').element());

      await vi.waitFor(() => expect(showModal).toHaveBeenCalled());
      const props = showModal.mock.calls.at(-1)![1] as { showLock?: boolean };
      expect(props.showLock).toBe(false);
    });

    it('labels the tally generically when faces are bound for several destinations', async () => {
      await render(Page, { props: { data: makePageData() } });

      await vi.waitFor(() => expect(page.getByTestId('tally').element()).toBeInTheDocument());
      expect(translations.some((t) => t.key === 'admin.face_cleanup_review_tally_owner_multi')).toBe(true);
    });

    it('keeps naming the owner in the tally when there is only one destination', async () => {
      const single = makeScanPerson({
        suspectedOwners: [
          {
            ownerPersonId: OWNER_A_ID,
            ownerName: 'Armin',
            thumbnailFaceId: null,
            count: 3,
            ownerFaceCount: 12,
            ownerMissing: false,
          },
        ],
      });
      vi.mocked(getLatestScan).mockResolvedValue(makeCompletedScan([single]) as unknown as object);

      await render(Page, { props: { data: makePageData() } });

      await vi.waitFor(() => expect(page.getByTestId('tally').element()).toBeInTheDocument());
      expect(
        translations.some((t) => t.key === 'admin.face_cleanup_review_tally_owner' && t.values?.name === 'Armin'),
      ).toBe(true);
    });
  });

  describe('shared dock', () => {
    const renderAndLoad = async () => {
      await render(Page, { props: { data: makePageData() } });
      await vi.waitFor(() => expect(getAll(page.getByTestId('face-tile'))).toHaveLength(3));
    };

    const selectFirstTile = async () => {
      await userEvent.click(getAll(page.getByTestId('face-tile'))[0]);
      await vi.waitFor(() => expect(page.getByTestId('face-bulk-bar').element()).toBeInTheDocument());
    };

    // G5 — the one button in either bar that had no testid before this change.
    it('routes the owner action from its own testid', async () => {
      await renderAndLoad();
      await selectFirstTile();

      await userEvent.click(page.getByTestId('bulk-owner').element());

      expect(getAll(page.getByTestId('face-tile'))[0]).toHaveAttribute('data-state', 'owner');
    });

    // G1
    it('explains an action on hover, in the bar itself', async () => {
      await renderAndLoad();
      await selectFirstTile();

      await userEvent.hover(page.getByTestId('bulk-lock').element());

      expect(page.getByTestId('face-bulk-popover').element()).toMatchTextContent('admin.face_cleanup_action_lock_tip');
      expect(page.getByTestId('face-bulk-hint').element()).toMatchTextContent(
        'admin.face_cleanup_review_bulk_hint_effect',
      );
    });

    // G4 — the page passes guided mode. Paired with the manual page's M5, this is what proves the two pages
    // diverge; the component spec alone would pass even if both pages hard-coded one mode.
    it('opens the help modal in guided mode, with guided’s six actions', async () => {
      await renderAndLoad();

      await userEvent.click(page.getByTestId('banner-help').element());

      expect(showModal).toHaveBeenCalledWith(
        FaceActionsHelpModal,
        expect.objectContaining({
          mode: 'guided',
          actions: ['owner', 'stay', 'lock', 'other', 'unknown', 'detach'],
        }),
      );
    });

    // G2 + G3
    it('opens the same modal from the bulk bar as from the banner', async () => {
      await renderAndLoad();

      await userEvent.click(page.getByTestId('banner-help').element());
      const fromBanner = showModal.mock.calls.at(-1);

      await selectFirstTile();
      await userEvent.click(page.getByTestId('face-bulk-help').element());
      const fromBar = showModal.mock.calls.at(-1);

      // `.at(-1)` alone can't tell "the bar's launcher opened its own call" from "the bar's launcher is
      // dead and this is still the banner's call" — pin down the call count too.
      expect(showModal).toHaveBeenCalledTimes(2);
      expect(fromBar).toEqual(fromBanner);
    });

    // R11 at the level where testids actually live — the registry has none.
    it('gives every dock action a distinct testid', async () => {
      await renderAndLoad();
      await selectFirstTile();

      const ids = ['bulk-owner', 'bulk-stay', 'bulk-lock', 'bulk-other', 'bulk-unknown', 'bulk-detach'];
      for (const id of ids) {
        expect(getAll(page.getByTestId(id))).toHaveLength(1);
      }
    });
  });

  it('renders a three-level breadcrumb trail with a working root and guided link', async () => {
    vi.mocked(getLatestScan).mockResolvedValue(
      makeCompletedScan([makeScanPerson({ personName: 'Aurelia' })]) as unknown as object,
    );

    await render(Page, { props: { data: makePageData() } });

    const trail = () => page.getByTestId('breadcrumbs');

    await vi.waitFor(() => {
      expect(trail().getByText('Aurelia', { exact: true }).element()).toBeInTheDocument();
    });

    // The root must go to the landing page — it used to be labelled "Face cleanup" while pointing at /scan.
    expect(trail().getByRole('link', { name: 'admin.face_cleanup', exact: true }).element()).toHaveAttribute(
      'href',
      Route.faceCleanup(),
    );
    // The guided level used to be missing from this trail entirely.
    expect(
      trail().getByRole('link', { name: 'admin.face_cleanup_mode_guided', exact: true }).element(),
    ).toHaveAttribute('href', Route.faceCleanupScan());
    expect(getAll(trail().getByRole('link'))).toHaveLength(2);
  });

  it.each([
    ['an empty name', ''],
    // `' '.repeat(3)` rather than a literal '   ' — the zero-warnings lint gate's unicorn/prefer-string-repeat.
    ['a whitespace-only name', ' '.repeat(3)],
  ])('falls back to the unnamed label for %s rather than a blank crumb', async (_label, personName) => {
    vi.mocked(getLatestScan).mockResolvedValue(
      makeCompletedScan([makeScanPerson({ personName })]) as unknown as object,
    );

    await render(Page, { props: { data: makePageData() } });

    // Wait for the scan to RESOLVE before asserting. `waitFor` runs its first attempt synchronously, so an
    // assertion made straight after `render` is satisfied by the transient pre-resolution fallback (what the
    // loading-state test below pins) and would pass whether or not the name guard exists at all.
    await vi.waitFor(() => expect(page.getByTestId('flagged-grid').element()).toBeInTheDocument());

    expect(
      page.getByTestId('breadcrumbs').getByText('admin.face_cleanup_review_unnamed', { exact: true }).element(),
    ).toBeInTheDocument();
  });

  it('shows the unnamed fallback in the trail until the scan resolves', async () => {
    const { promise, resolve } = Promise.withResolvers<object>();
    vi.mocked(getLatestScan).mockReturnValue(promise);

    await render(Page, { props: { data: makePageData() } });

    // Accepted pre-existing behaviour, pinned so a later refactor cannot turn the transient leaf into an
    // empty crumb. Mirrors the sibling assertion on people/[personId].
    expect(
      page.getByTestId('breadcrumbs').getByText('admin.face_cleanup_review_unnamed', { exact: true }).element(),
    ).toBeInTheDocument();

    resolve(makeCompletedScan([makeScanPerson({ personName: 'Aurelia' })]));

    await vi.waitFor(() => {
      expect(page.getByTestId('breadcrumbs').getByText('Aurelia', { exact: true }).element()).toBeInTheDocument();
    });
  });

  // Not `async`: the back link is rendered unconditionally, so nothing here awaits, and the zero-warnings
  // lint gate's @typescript-eslint/require-await rejects an async function with no await.
  it('labels the in-page back link with where it actually goes', async () => {
    vi.mocked(getLatestScan).mockResolvedValue(
      makeCompletedScan([makeScanPerson({ personName: 'Aurelia' })]) as unknown as object,
    );

    await render(Page, { props: { data: makePageData() } });

    // Two links share this name and href by design — the crumb and the in-page back link. Exclude the trail
    // and assert on what is left, so this test is about the in-page link specifically.
    const backLinks = getAll(page.getByRole('link', { name: 'admin.face_cleanup_mode_guided', exact: true })).filter(
      (link) => !page.getByTestId('breadcrumbs').element().contains(link),
    );

    expect(backLinks).toHaveLength(1);
    expect(backLinks[0]).toHaveAttribute('href', Route.faceCleanupScan());
  });
});
