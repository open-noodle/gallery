import { init, register, waitLocale } from 'svelte-i18n';
import { describe, expect, it, vi } from 'vitest';
import { render } from 'vitest-browser-svelte';
import { page, userEvent } from 'vitest/browser';
import ScopedSearch from './scoped-search.svelte';
import type { ScopedSuggestion } from './scoped-search.ts';

beforeAll(async () => {
  register('en-US', () => import('#i18n/en.json'));
  await init({ fallbackLocale: 'en-US' });
  await waitLocale('en-US');
});

const suggestions: ScopedSuggestion[] = [
  { kind: 'person', id: 'p1', label: 'Alice' },
  { kind: 'person', id: 'p2', label: 'Alicia' },
  { kind: 'place', id: 'Alicante', label: 'Alicante' },
  { kind: 'tag', id: 't1', label: 'Alice in the garden' },
  { kind: 'tag', id: 't2', label: 'Beach' },
];

const setup = (props: Partial<{ query: string; loadSuggestions: () => Promise<ScopedSuggestion[]> }> = {}) => {
  const onSubmit = vi.fn();
  const onPick = vi.fn();
  const loadSuggestions = props.loadSuggestions ?? vi.fn(() => Promise.resolve(suggestions));
  return {
    onSubmit,
    onPick,
    loadSuggestions,
    render: () =>
      render(ScopedSearch, {
        placeholder: 'Search in “Summer trip”',
        query: props.query ?? '',
        loadSuggestions,
        onSubmit,
        onPick,
      }),
  };
};

const open = () => userEvent.click(page.getByTestId('scoped-search-button'));
const input = () => page.getByTestId('scoped-search-input');

describe('ScopedSearch', () => {
  it('starts as the magnifier only', async () => {
    await setup().render();

    await expect.element(page.getByTestId('scoped-search-button')).toBeInTheDocument();
    expect(input().query()).toBeNull();
  });

  it('opens in place, focused, with a placeholder and a name that say what is searched', async () => {
    await setup().render();

    await open();

    await expect.element(input()).toHaveAttribute('placeholder', 'Search in “Summer trip”');
    await expect.element(input()).toHaveAttribute('aria-label', 'Search in “Summer trip”');
    await expect.element(input()).toHaveAttribute('role', 'combobox');
    await expect.element(input()).toHaveFocus();
    expect(page.getByTestId('scoped-search-button').query()).toBeNull();
  });

  it('starts with the query the page already runs', async () => {
    await setup({ query: 'sunset' }).render();

    await open();

    await expect.element(input()).toHaveValue('sunset');
  });

  it('shows nothing until something is typed, then only matches, grouped, a few per kind', async () => {
    await setup().render();
    await open();
    expect(page.getByTestId('scoped-search-option').elements()).toHaveLength(0);

    await userEvent.type(input(), 'alic');

    await expect.poll(() => page.getByTestId('scoped-search-option').elements().length).toBe(4);
    await expect.element(page.getByRole('group', { name: 'People' })).toBeInTheDocument();
    await expect.element(page.getByRole('group', { name: 'Places' })).toBeInTheDocument();
    await expect.element(page.getByRole('group', { name: 'Tags' })).toBeInTheDocument();
    await expect.element(page.getByText('Beach')).not.toBeInTheDocument();
  });

  it('loads the suggestions once per opening', async () => {
    const sut = setup();
    await sut.render();

    await open();
    await userEvent.type(input(), 'al');
    await userEvent.type(input(), 'i');

    expect(sut.loadSuggestions).toHaveBeenCalledTimes(1);
  });

  it('still searches when the suggestions fail to load', async () => {
    const sut = setup({ loadSuggestions: () => Promise.reject(new Error('down')) });
    await sut.render();
    await open();

    await userEvent.type(input(), 'sunset{Enter}');

    expect(sut.onSubmit).toHaveBeenCalledWith('sunset');
  });

  it('Enter with nothing highlighted runs the page search and closes, focus back on the magnifier', async () => {
    const sut = setup();
    await sut.render();
    await open();

    await userEvent.type(input(), 'sunset{Enter}');

    expect(sut.onSubmit).toHaveBeenCalledWith('sunset');
    expect(sut.onPick).not.toHaveBeenCalled();
    await expect.element(page.getByTestId('scoped-search-button')).toHaveFocus();
  });

  it('arrow keys move through the suggestions and Enter applies the highlighted one', async () => {
    const sut = setup();
    await sut.render();
    await open();
    await userEvent.type(input(), 'alic');
    await expect.poll(() => page.getByTestId('scoped-search-option').elements().length).toBe(4);

    await userEvent.keyboard('{ArrowDown}{ArrowDown}');
    await expect.poll(() => input().element().getAttribute('aria-activedescendant')).toMatch(/option-1$/);
    await userEvent.keyboard('{Enter}');

    expect(sut.onPick).toHaveBeenCalledWith(suggestions[1]);
    expect(sut.onSubmit).not.toHaveBeenCalled();
  });

  it('ArrowUp from the field goes to the last suggestion', async () => {
    await setup().render();
    await open();
    await userEvent.type(input(), 'alic');
    await expect.poll(() => page.getByTestId('scoped-search-option').elements().length).toBe(4);

    await userEvent.keyboard('{ArrowUp}');

    await expect.poll(() => input().element().getAttribute('aria-activedescendant')).toMatch(/option-3$/);
  });

  it('clicking a suggestion applies it', async () => {
    const sut = setup();
    await sut.render();
    await open();
    await userEvent.type(input(), 'beach');

    await userEvent.click(page.getByTestId('scoped-search-option'));

    expect(sut.onPick).toHaveBeenCalledWith(suggestions[4]);
  });

  it('Escape closes the field, runs nothing and puts focus back on the magnifier', async () => {
    const sut = setup();
    await sut.render();
    await open();
    await userEvent.type(input(), 'sunset');

    await userEvent.keyboard('{Escape}');

    expect(input().query()).toBeNull();
    expect(sut.onSubmit).not.toHaveBeenCalled();
    await expect.element(page.getByTestId('scoped-search-button')).toHaveFocus();
  });

  it('Escape does not reach the page behind', async () => {
    await setup().render();
    const onKey = vi.fn();
    document.addEventListener('keydown', onKey);
    await open();

    await userEvent.keyboard('{Escape}');

    document.removeEventListener('keydown', onKey);
    expect(onKey).not.toHaveBeenCalled();
  });

  it('a click outside closes it without running anything', async () => {
    const sut = setup();
    await sut.render();
    await open();
    await userEvent.type(input(), 'sunset');

    document.body.dispatchEvent(new MouseEvent('mousedown', { bubbles: true }));

    await expect.poll(() => input().query()).toBeNull();
    expect(sut.onSubmit).not.toHaveBeenCalled();
  });

  it('announces how many suggestions there are', async () => {
    await setup().render();
    await open();

    await userEvent.type(input(), 'alic');

    await expect.element(page.getByRole('status')).toHaveTextContent('Suggestions: 4');
  });
});

describe('ScopedSearch, phone full page form', () => {
  const renderPage = async () => {
    const { onSubmit, onPick, loadSuggestions } = setup();
    const screen = await render(ScopedSearch, {
      placeholder: 'Search in “Summer trip”',
      query: 'old',
      variant: 'page',
      loadSuggestions,
      onSubmit,
      onPick,
    });
    return { screen, onSubmit, onPick };
  };

  it('has no magnifier of its own and keeps its field in the page, hidden', async () => {
    await renderPage();
    expect(page.getByTestId('scoped-search-button').query()).toBeNull();
    await expect.element(input()).toBeInTheDocument();
    expect(page.getByTestId('scoped-search').element().getAttribute('aria-hidden')).toBe('true');
  });

  it('show() focuses the field in the same call, with the current query, at 16 px or more', async () => {
    const { screen } = await renderPage();
    void (screen.component as unknown as { show: () => Promise<void> }).show();
    // Synchronously after the call: the field already has the focus.
    expect(document.activeElement).toBe(input().element());
    await expect.element(input()).toHaveValue('old');
    // 16 px (`text-base`): below that iOS Safari zooms the page on focus. (The unit run has no stylesheet.)
    expect(input().element().classList).toContain('text-base');
  });

  it('takes the whole page: field first, suggestions under it, and a cross that closes it', async () => {
    const { screen } = await renderPage();
    void (screen.component as unknown as { show: () => Promise<void> }).show();
    await userEvent.fill(input(), 'Alic');
    const list = page.getByTestId('scoped-search-suggestions').element();
    await expect.element(page.getByTestId('scoped-search-option').first()).toBeVisible();
    expect(input().element().compareDocumentPosition(list)).toBe(Node.DOCUMENT_POSITION_FOLLOWING);
    // Opaque and edge to edge (the unit run has no stylesheet to measure).
    expect([...page.getByTestId('scoped-search').element().classList]).toEqual(
      expect.arrayContaining(['fixed', 'inset-0', 'bg-light']),
    );
    await userEvent.click(page.getByRole('button', { name: 'Close' }));
    expect(page.getByTestId('scoped-search').element().getAttribute('aria-hidden')).toBe('true');
  });

  it('Enter searches and lowers the keyboard', async () => {
    const { screen, onSubmit } = await renderPage();
    void (screen.component as unknown as { show: () => Promise<void> }).show();
    await userEvent.fill(input(), 'beach');
    await userEvent.keyboard('{Enter}');
    expect(onSubmit).toHaveBeenCalledWith('beach');
    await vi.waitFor(() => expect(document.activeElement).not.toBe(input().element()));
  });

  const isHidden = () => page.getByTestId('scoped-search').element().getAttribute('aria-hidden');

  it('closes with the keyboard, however the keyboard goes', async () => {
    const { screen } = await renderPage();
    const show = () => (screen.component as unknown as { show: () => Promise<void> }).show();
    await show();
    expect(isHidden()).toBe('false');
    (input().element() as HTMLInputElement).blur();
    await vi.waitFor(() => expect(isHidden()).toBe('true'));
    await show();
    expect(isHidden()).toBe('false');
  });

  it('searches new text when the iPhone check lowers the keyboard, and not when the cross is tapped', async () => {
    const { screen, onSubmit } = await renderPage();
    const show = () => (screen.component as unknown as { show: () => Promise<void> }).show();
    await show();
    await userEvent.fill(input(), 'beach');
    (page.getByTestId('scoped-search-close').element() as HTMLButtonElement).click();
    await vi.waitFor(() => expect(isHidden()).toBe('true'));
    expect(onSubmit).not.toHaveBeenCalled();

    await show();
    await userEvent.fill(input(), 'beach');
    (input().element() as HTMLInputElement).blur();
    await vi.waitFor(() => expect(isHidden()).toBe('true'));
    expect(onSubmit).toHaveBeenCalledExactlyOnceWith('beach');
  });

  it('offers the page’s own choices before anything is typed; a press beside them keeps the keyboard up', async () => {
    const { onSubmit, onPick, loadSuggestions } = setup();
    const screen = await render(ScopedSearch, {
      placeholder: 'Search in “Summer trip”',
      variant: 'page',
      loadSuggestions,
      onSubmit,
      onPick,
    });
    await (screen.component as unknown as { show: () => Promise<void> }).show();
    await expect.element(page.getByTestId('scoped-search-option').first()).toBeVisible();
    const press = new MouseEvent('mousedown', { bubbles: true, cancelable: true });
    page.getByTestId('scoped-search').element().dispatchEvent(press);
    expect(press.defaultPrevented).toBe(true);
    expect(isHidden()).toBe('false');
  });
});
