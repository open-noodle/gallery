import { AssetAspectClass } from '@immich/sdk';
import { describe, expect, it, vi } from 'vitest';
import { render } from 'vitest-browser-svelte';
import AspectFilter from './aspect-filter.svelte';

const { Landscape, Square, Portrait, PanoramaWide, PanoramaTall } = AssetAspectClass;

describe('AspectFilter', () => {
  it('renders All and the five classes in table order inside a labelled group', async () => {
    const screen = await render(AspectFilter, { selected: [], onChange: vi.fn() });

    const group = screen.getByRole('group');
    await expect.element(group).toBeInTheDocument();
    expect(group.element().getAttribute('aria-label')).toBeTruthy();
    const ids = [...group.element().querySelectorAll('button')].map((button) => button.dataset.testid);
    expect(ids).toEqual([
      'aspect-all',
      'aspect-landscape',
      'aspect-square',
      'aspect-portrait',
      'aspect-panorama-wide',
      'aspect-panorama-tall',
    ]);
  });

  it('marks All as pressed while nothing is selected', async () => {
    const screen = await render(AspectFilter, { selected: [], onChange: vi.fn() });

    await expect.element(screen.getByTestId('aspect-all')).toHaveAttribute('aria-pressed', 'true');
    await expect.element(screen.getByTestId('aspect-landscape')).toHaveAttribute('aria-pressed', 'false');
  });

  it('adds a class in table order on click', async () => {
    const onChange = vi.fn();
    const screen = await render(AspectFilter, { selected: [PanoramaTall], onChange });

    await screen.getByTestId('aspect-square').click();

    expect(onChange).toHaveBeenCalledWith([Square, PanoramaTall]);
  });

  it('removes a selected class on click, and clicking the last one reselects All', async () => {
    const onChange = vi.fn();
    const screen = await render(AspectFilter, { selected: [Portrait], onChange });

    await expect.element(screen.getByTestId('aspect-all')).toHaveAttribute('aria-pressed', 'false');
    await screen.getByTestId('aspect-portrait').click();

    expect(onChange).toHaveBeenCalledWith([]);
  });

  it('clears the selection when All is clicked', async () => {
    const onChange = vi.fn();
    const screen = await render(AspectFilter, { selected: [Landscape, Square], onChange });

    await screen.getByTestId('aspect-all').click();

    expect(onChange).toHaveBeenCalledWith([]);
  });

  it('greys and disables an absent class, but keeps a selected absent class clickable and dimmed', async () => {
    const onChange = vi.fn();
    const screen = await render(AspectFilter, {
      selected: [PanoramaWide],
      available: [Landscape, Portrait],
      onChange,
    });

    await expect.element(screen.getByTestId('aspect-panorama-tall')).toBeDisabled();
    await expect.element(screen.getByTestId('aspect-landscape')).not.toBeDisabled();

    const orphan = screen.getByTestId('aspect-panorama-wide');
    await expect.element(orphan).not.toBeDisabled();
    await expect.element(orphan).toHaveAttribute('aria-pressed', 'true');
    expect(orphan.element().className).toContain('opacity-50');
    expect(orphan.element().className).toContain('border-immich-primary');

    await orphan.click();
    expect(onChange).toHaveBeenCalledWith([]);
  });

  it('never disables All', async () => {
    const screen = await render(AspectFilter, { selected: [], available: [], onChange: vi.fn() });

    await expect.element(screen.getByTestId('aspect-all')).not.toBeDisabled();
  });

  it('keeps every class clickable while availability is unknown', async () => {
    const screen = await render(AspectFilter, { selected: [], onChange: vi.fn() });

    for (const id of ['landscape', 'square', 'portrait', 'panorama-wide', 'panorama-tall']) {
      await expect.element(screen.getByTestId(`aspect-${id}`)).not.toBeDisabled();
    }
  });
});
