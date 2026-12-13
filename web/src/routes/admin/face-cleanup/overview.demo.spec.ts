import { beforeEach, describe, expect, it, vi } from 'vitest';
import { render } from 'vitest-browser-svelte';
import { page } from 'vitest/browser';
import Page from './+page.svelte';

// Read-only demo notice on the face-repair overview (chooser) page. Both doors are `href` navigation, but the
// header's Re-scan button (shown once a scan exists) starts a scan, so the demo hides it.
// Mirrors the harness in ../maintenance/maintenance-page.spec.ts (also used by
// ./scan/scan-page.demo.spec.ts and ./resolutions/resolutions-page.demo.spec.ts): a hoisted mockAuthManager,
// the auth-manager.svelte mock exposing isReadOnlyDemo via a getter, and the AdminPageLayout stub.

const mockAuthManager = vi.hoisted(() => ({ isReadOnlyDemo: false }));

vi.mock('#lib/managers/auth-manager.svelte.ts', () => ({
  authManager: {
    get isReadOnlyDemo() {
      return mockAuthManager.isReadOnlyDemo;
    },
  },
}));

vi.mock('#lib/components/layouts/AdminPageLayout.svelte', async () => {
  const { default: stub } = await import('#lib/gallery/__mocks__/admin-page-layout.stub.svelte');
  return { default: stub };
});

// Stub Icon to a no-op to avoid undefined-path errors in happy-dom, same as the sibling face-cleanup specs.
vi.mock('@immich/ui', async (original) => {
  const mod = await original<typeof import('@immich/ui')>();
  const noop = await import('#lib/gallery/__mocks__/noop-component.svelte');
  return {
    ...mod,
    Icon: noop.default,
  };
});

// The overview's data comes straight from the page's `load` as props — no client-side fetch, so there is no
// loading branch to wait out; the guided card is present as soon as the component mounts.
const finishedScan = {
  id: 'scan-1',
  status: 'completed',
  progress: null,
  totals: { flaggedFaces: 0, affectedPersons: 0 },
  error: null,
  finishedAt: '2026-12-01T10:00:00.000Z',
};
const makePageData = (scan: typeof finishedScan | null = null) => ({
  users: [],
  scan,
  meta: { title: 'Face cleanup' },
});

const renderOverview = async (scan: typeof finishedScan | null = null) => {
  const result = await render(Page, { props: { data: makePageData(scan) as never } });
  await expect.element(page.getByTestId('chooser-card-guided')).toBeInTheDocument();
  return result;
};

describe('face-cleanup overview page — read-only demo', () => {
  beforeEach(() => {
    mockAuthManager.isReadOnlyDemo = false; // clearMocks resets spies only — this plain object needs its own reset
  });

  it('renders the read-only notice on the overview in demo mode', async () => {
    mockAuthManager.isReadOnlyDemo = true;
    await renderOverview();

    await expect.element(page.getByTestId('read-only-demo-notice')).toBeInTheDocument();
  });

  it('omits the notice for a real admin', async () => {
    await renderOverview();

    await expect.element(page.getByTestId('read-only-demo-notice')).not.toBeInTheDocument();
  });

  it('hides the Re-scan button in demo mode', async () => {
    mockAuthManager.isReadOnlyDemo = true;
    await renderOverview(finishedScan);

    await expect.element(page.getByTestId('face-cleanup-rescan')).not.toBeInTheDocument();
  });

  it('keeps the Re-scan button for a real admin', async () => {
    await renderOverview(finishedScan);

    await expect.element(page.getByTestId('face-cleanup-rescan')).toBeInTheDocument();
  });
});
