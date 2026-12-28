import { createRawSnippet } from 'svelte';
import { render } from 'vitest-browser-svelte';
import { page, userEvent } from 'vitest/browser';
import FilterDrawer from '../filter-drawer.svelte';

vi.mock('#lib/elements/Portal.svelte', async () => {
  const { default: MockComponent } = await import('#lib/gallery/__mocks__/portal-passthrough.stub.svelte');
  return { default: MockComponent };
});

const content = createRawSnippet(() => ({
  render: () => `<div data-testid="drawer-content"><button type="button">inside</button></div>`,
}));

describe('FilterDrawer', () => {
  it('covers the whole page, its top bar too', async () => {
    await render(FilterDrawer, { onClose: () => {}, children: content });
    const overlay = page.getByTestId('filter-drawer-overlay').element();
    expect(overlay).toHaveClass('fixed', 'inset-0', 'z-50');
    await expect.element(page.getByTestId('drawer-content')).toBeVisible();
  });

  it('closes on a touch outside the panel', async () => {
    const onClose = vi.fn();
    await render(FilterDrawer, { onClose, children: content });
    await page.getByLabelText('Close filters').click({ force: true });
    expect(onClose).toHaveBeenCalledOnce();
  });

  it('closes on Escape, without letting the page act on it', async () => {
    const onClose = vi.fn();
    const pageHandler = vi.fn();
    document.addEventListener('keydown', pageHandler);
    await render(FilterDrawer, { onClose, children: content });
    await userEvent.keyboard('{Escape}');
    document.removeEventListener('keydown', pageHandler);
    expect(onClose).toHaveBeenCalledOnce();
    expect(pageHandler).not.toHaveBeenCalled();
  });

  it('moves the focus into the panel', async () => {
    await render(FilterDrawer, { onClose: () => {}, children: content });
    await expect.element(page.getByRole('button', { name: 'inside' })).toHaveFocus();
  });
});
