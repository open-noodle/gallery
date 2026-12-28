import { PhoneBar } from '#lib/components/filter-panel/phone-bar.svelte.ts';
import { init, register, waitLocale } from 'svelte-i18n';
import { describe, expect, it, vi } from 'vitest';
import { render } from 'vitest-browser-svelte';
import { page } from 'vitest/browser';
import PhoneFloatingBarHost from './phone-floating-bar.test-host.svelte';

beforeAll(async () => {
  register('en-US', () => import('#i18n/en.json'));
  await init({ fallbackLocale: 'en-US' });
  await waitLocale('en-US');
});

const setWidth = (value: number) => Object.defineProperty(globalThis, 'innerWidth', { configurable: true, value });
afterEach(() => setWidth(1024));

const search = { placeholder: 'x', loadSuggestions: () => Promise.resolve([]), onSubmit: () => {}, onPick: () => {} };

describe('PhoneFloatingBar', () => {
  it('puts the filters button left of Years / Months / All and the magnifier right, on a phone', async () => {
    setWidth(390);
    const bar = new PhoneBar(() => ({ filters: { active: true, onOpen: vi.fn() }, search }));
    await render(PhoneFloatingBarHost, { bar, grouping: 'day' });
    const f = page.getByTestId('filter-toggle-btn').element();
    const p = page.getByTestId('timeline-grouping-control').element();
    const m = page.getByTestId('scoped-search-button').element();
    // Left to right in the row (the unit run has no stylesheet: the height is checked in Playwright).
    expect(f.compareDocumentPosition(p) & Node.DOCUMENT_POSITION_FOLLOWING).toBeTruthy();
    expect(p.compareDocumentPosition(m) & Node.DOCUMENT_POSITION_FOLLOWING).toBeTruthy();
    expect(f.classList).toContain('size-11');
    expect(m.classList).toContain('size-11');
    // The dot of an active filter.
    expect(page.getByTestId('filter-toggle-btn').element().querySelector('span')).not.toBeNull();
  });

  it('shows only what the page offers', async () => {
    setWidth(390);
    const bar = new PhoneBar(() => ({}));
    await render(PhoneFloatingBarHost, { bar, grouping: 'day' });
    expect(page.getByTestId('filter-toggle-btn').query()).toBeNull();
    expect(page.getByTestId('scoped-search-button').query()).toBeNull();
    await expect.element(page.getByTestId('timeline-grouping-control')).toBeVisible();
  });

  it('keeps the two round buttons without the pill, during a text search', async () => {
    setWidth(390);
    const bar = new PhoneBar(() => ({ filters: { active: false, onOpen: vi.fn() }, search }));
    await render(PhoneFloatingBarHost, { bar });
    expect(page.getByTestId('timeline-grouping-control').query()).toBeNull();
    await expect.element(page.getByTestId('filter-toggle-btn')).toBeVisible();
    await expect.element(page.getByTestId('scoped-search-button')).toBeVisible();
  });

  it('is replaced by the search field while it is open', async () => {
    setWidth(390);
    const bar = new PhoneBar(() => ({ search }));
    bar.searchOpen = true;
    await render(PhoneFloatingBarHost, { bar, grouping: 'day' });
    expect(page.getByTestId('timeline-mobile-grouping-control-shell').query()).toBeNull();
  });

  it('leaves out the size buttons on a phone, where pinch does it, and keeps them from 640 px up', async () => {
    setWidth(390);
    const bar = new PhoneBar(() => ({ search }));
    const { unmount } = await render(PhoneFloatingBarHost, { bar, grouping: 'day', sizeControl: true });
    await expect.element(page.getByTestId('timeline-grouping-control')).toBeVisible();
    expect(page.getByTestId('overview-size-control').query()).toBeNull();
    await unmount();

    setWidth(700);
    await render(PhoneFloatingBarHost, { bar, grouping: 'day', sizeControl: true });
    await expect.element(page.getByTestId('overview-size-control')).toBeVisible();
  });

  it('leaves out our two buttons from 640 px up', async () => {
    setWidth(700);
    const bar = new PhoneBar(() => ({ filters: { active: false, onOpen: vi.fn() }, search }));
    await render(PhoneFloatingBarHost, { bar, grouping: 'day' });
    expect(page.getByTestId('filter-toggle-btn').query()).toBeNull();
    expect(page.getByTestId('scoped-search-button').query()).toBeNull();
    await expect.element(page.getByTestId('timeline-grouping-control')).toBeVisible();
  });
});
