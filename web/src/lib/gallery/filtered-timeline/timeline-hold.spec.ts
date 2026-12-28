import { createRawSnippet, flushSync } from 'svelte';
import { render } from 'vitest-browser-svelte';
import TimelineHold from './TimelineHold.svelte';

const content = createRawSnippet(() => ({
  render: () =>
    `<div style="height: 40px; overflow: auto" data-testid="grid"><div style="height: 200px"><a href="/x" data-asset="a1">old photos</a></div></div>`,
}));

const setup = async (props: { loading?: boolean } = {}) => {
  const screen = await render(TimelineHold, { changeKey: 'all', loading: false, children: content, ...props });
  const ghosts = () => screen.container.querySelectorAll<HTMLElement>('.gallery-held-view');
  const grid = () => screen.container.querySelector<HTMLElement>('[data-testid="grid"]')!;
  return { screen, ghosts, grid };
};

const frames = () => new Promise((resolve) => setTimeout(resolve, 100));

describe('TimelineHold', () => {
  it('keeps the old view up until the new one has loaded', async () => {
    const { screen, ghosts, grid } = await setup();
    grid().scrollTop = 25;

    await screen.rerender({ changeKey: 'italy' });
    grid().textContent = '';
    await screen.rerender({ loading: true });
    await frames();

    expect(ghosts()).toHaveLength(1);
    expect(ghosts()[0].textContent).toContain('old photos');
    expect(ghosts()[0].querySelector('div')!.scrollTop).toBe(25);

    await screen.rerender({ loading: false });
    await vi.waitFor(() => expect(ghosts()).toHaveLength(0));
  });

  it('hides the copy from queries and the keyboard', async () => {
    const { screen, ghosts } = await setup();

    await screen.rerender({ changeKey: 'italy', loading: false });
    flushSync();
    const ghost = ghosts()[0];

    expect(ghost.getAttribute('aria-hidden')).toBe('true');
    expect(ghost.querySelector('[data-testid], [data-asset]')).toBeNull();
    expect(ghost.querySelector('a')!.getAttribute('tabindex')).toBe('-1');
  });

  it('lets go when the change reloads nothing', async () => {
    const { screen, ghosts } = await setup();

    await screen.rerender({ changeKey: 'italy' });

    await vi.waitFor(() => expect(ghosts()).toHaveLength(0));
  });

  it('keeps the first copy when the filters change again mid-load', async () => {
    const { screen, ghosts, grid } = await setup();
    await screen.rerender({ changeKey: 'italy' });
    grid().textContent = '';
    await screen.rerender({ loading: true });

    await screen.rerender({ changeKey: 'rome' });

    expect(ghosts()).toHaveLength(1);
    expect(ghosts()[0].textContent).toContain('old photos');
  });

  it('copies nothing while the first load is still running', async () => {
    const { screen, ghosts } = await setup({ loading: true });

    await screen.rerender({ changeKey: 'italy' });

    expect(ghosts()).toHaveLength(0);
  });
});
