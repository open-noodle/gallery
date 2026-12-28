import { init, register, waitLocale } from 'svelte-i18n';
import { render } from 'vitest-browser-svelte';
import { userEvent } from 'vitest/browser';
import type { TagOption } from '../filter-panel';
import TagsFilter from '../tags-filter.svelte';

beforeAll(async () => {
  register('en-US', () => import('#i18n/en.json'));
  await init({ fallbackLocale: 'en-US' });
  await waitLocale('en-US');
});

// The demo library of the round-2 mockups: six levels deep, every level listed, as the server lists them (#891).
const library: TagOption[] = [
  { id: 'family', name: 'Family' },
  { id: 'travel', name: 'Travel' },
  { id: 'europe', name: 'Travel/Europe' },
  { id: 'greece', name: 'Travel/Europe/Greece' },
  { id: 'cyclades', name: 'Travel/Europe/Greece/Cyclades' },
  { id: 'santorini', name: 'Travel/Europe/Greece/Cyclades/Santorini' },
  { id: 'fira', name: 'Travel/Europe/Greece/Cyclades/Santorini/Fira' },
  { id: 'oia', name: 'Travel/Europe/Greece/Cyclades/Santorini/Oia' },
];

const shown = (screen: Awaited<ReturnType<typeof render>>) =>
  [...screen.container.querySelectorAll<HTMLElement>('[data-testid^="tags-item-"]')].map((row) =>
    row.dataset.testid?.replace('tags-item-', ''),
  );

describe('TagsFilter as a tree (#891)', () => {
  it('shows the top levels first, a closed level with the number of tags inside it', async () => {
    const screen = await render(TagsFilter, { tags: library, selectedIds: [], onSelectionChange: () => {} });

    expect(shown(screen)).toEqual(['family', 'travel']);
    expect(screen.getByTestId('tags-item-travel').element().textContent).toContain('Travel');
    expect(screen.getByTestId('tags-inside-travel').element().textContent).toBe('6 inside');
    expect(screen.getByTestId('tags-inside-family').query()).toBeNull();
    expect(screen.getByTestId('tags-chevron-family').query()).toBeNull();
  });

  it('opens a level in place and names each row by its own level', async () => {
    const screen = await render(TagsFilter, { tags: library, selectedIds: [], onSelectionChange: () => {} });

    await userEvent.click(screen.getByTestId('tags-chevron-travel'));

    expect(shown(screen)).toEqual(['family', 'travel', 'europe']);
    expect(screen.getByTestId('tags-item-europe').element().textContent?.trim()).toMatch(/^Europe/);
    expect(screen.getByTestId('tags-chevron-travel').element().getAttribute('aria-expanded')).toBe('true');
    expect(screen.getByTestId('tags-inside-travel').query()).toBeNull();
  });

  it('indents each level by 12px, six levels deep', async () => {
    const screen = await render(TagsFilter, { tags: library, selectedIds: ['oia'], onSelectionChange: () => {} });

    const indent = (id: string) =>
      screen.getByTestId(`tags-item-${id}`).element().closest('[style]')?.getAttribute('style') ?? '';
    expect(indent('europe')).toContain('12px');
    expect(indent('oia')).toContain('60px');
  });

  it('picks a parent like any tag', async () => {
    const onSelectionChange = vi.fn();
    const screen = await render(TagsFilter, { tags: library, selectedIds: [], onSelectionChange });

    await userEvent.click(screen.getByTestId('tags-item-travel'));

    expect(onSelectionChange).toHaveBeenCalledWith(['travel']);
  });

  it('opens the branches above a selected tag, so the selection is in view', async () => {
    const screen = await render(TagsFilter, { tags: library, selectedIds: ['fira'], onSelectionChange: () => {} });

    expect(shown(screen)).toEqual(['family', 'travel', 'europe', 'greece', 'cyclades', 'santorini', 'fira', 'oia']);
    expect(screen.getByTestId('tags-item-fira').element().getAttribute('aria-pressed')).toBe('true');
  });

  it('lets the reader close a branch that holds the selection', async () => {
    const screen = await render(TagsFilter, { tags: library, selectedIds: ['fira'], onSelectionChange: () => {} });

    await userEvent.click(screen.getByTestId('tags-chevron-travel'));

    expect(shown(screen)).toEqual(['family', 'travel']);
  });

  it('searches each tag’s own name at every level and shows its path under it', async () => {
    const screen = await render(TagsFilter, { tags: library, selectedIds: [], onSelectionChange: () => {} });

    await userEvent.type(screen.getByTestId('tags-search-input'), 'santo');

    expect(shown(screen)).toEqual(['santorini']);
    expect(screen.getByTestId('tags-path-santorini').element().textContent?.trim()).toBe(
      'Travel/Europe/Greece/Cyclades',
    );
  });

  it('pins a selected tag the page leaves out above the tree, with its full path', async () => {
    const many: TagOption[] = [
      ...Array.from({ length: 12 }, (_, i) => ({ id: `a${i}`, name: `A${String(i).padStart(2, '0')}` })),
      { id: 'z', name: 'Z' },
      { id: 'zz', name: 'Z/Last' },
    ];
    const screen = await render(TagsFilter, { tags: many, selectedIds: ['zz'], onSelectionChange: () => {} });

    const rows = shown(screen);
    expect(rows[0]).toBe('zz');
    expect(screen.getByTestId('tags-item-zz').element().textContent).toContain('Z/Last');
    expect(rows).toHaveLength(11);
    await expect.element(screen.getByTestId('tags-show-more')).toBeInTheDocument();
  });

  it('keeps a library without levels flat: no chevrons, whole paths matched', async () => {
    const tags = [
      { id: 'rome', name: 'Events/2024/Rome' },
      { id: 'oslo', name: 'Events/2025/Oslo' },
    ];
    const screen = await render(TagsFilter, { tags, selectedIds: [], onSelectionChange: () => {} });

    expect(screen.container.querySelector('[data-testid^="tags-chevron-"]')).toBeNull();
    await userEvent.type(screen.getByTestId('tags-search-input'), '2024');
    expect(shown(screen)).toEqual(['rome']);
  });
});
